package app.metanotes.pictures

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.room.withTransaction
import app.metanotes.backend.BackendException
import app.metanotes.backend.ServerInfo
import app.metanotes.data.Clock
import app.metanotes.data.db.AttachmentEntity
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.PictureState
import app.metanotes.data.db.StoredText
import app.metanotes.sync.AutoNetwork
import app.metanotes.sync.BackendProvider
import app.metanotes.sync.whileAllowed
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What adding a picture gave. */
sealed interface AddResult {
    /** Stored; [link] goes into the note's text. */
    data class Added(val link: String) : AddResult

    /** Over [PictureSizes.MAX_BYTES]. */
    data object TooBig : AddResult

    /** Not a picture the phone can read (or nothing could be read). */
    data object NotAPicture : AddResult

    /** The note is gone. */
    data object NoNote : AddResult
}

/** A picture to show: its file, or why there is none. */
sealed interface PictureResult {
    data class Ready(val file: File, val mimeType: String) : PictureResult
    data class Missing(val reason: MissingReason) : PictureResult
}

enum class MissingReason {
    /** The server has no such file (deleted, or the link is wrong). */
    NOT_ON_SERVER,
    /** Not downloaded yet, and the server can't be reached now. */
    OFFLINE,
    /** Not downloaded yet, and "Only on Wi-Fi" is on without Wi-Fi: a tap loads it, or it comes with Wi-Fi. */
    WAITS_FOR_WIFI,
    /** The note has no server (kept on the phone only, or not sent yet) and the phone has no such picture. */
    NO_SERVER,
    /** The server's Notes app is older than 4.12.3 (Notes API 1.4) and serves no pictures. */
    NOT_SUPPORTED,
    /** A web address or similar: not loaded (it would tell that web server when you read the note). */
    NOT_A_FILE,
    /** Anything else (the server's answer was not understood); tried again next time. */
    FAILED,
}

/**
 * The pictures of notes on this phone: adding one (made smaller or kept as it is), finding the file a link
 * shows, and copying a picture from the server the first time it is shown. Sending and clean-up are part of
 * sync ([app.metanotes.sync.PictureSync]).
 */
@Singleton
class PictureStore @Inject constructor(
    private val db: NotesDatabase,
    private val files: PictureFiles,
    private val backends: BackendProvider,
    private val clock: Clock,
    private val auto: AutoNetwork = AutoNetwork.Always,
) {
    private val downloads = ConcurrentHashMap<String, Mutex>()

    /**
     * Adds a picture to the note [noteId] and returns the link to put into its text. [open] gives the picture's
     * bytes; [mimeType] is what the source says it is (the bytes decide when they tell). With [shrink], the
     * picture is made at most [PictureSizes.MAX_SIDE] pixels on its longest side, turned upright, and written
     * anew, which also leaves out the photo's hidden details (place, camera); animated GIFs are kept as they are.
     */
    suspend fun add(noteId: Long, mimeType: String?, shrink: Boolean, open: () -> InputStream?): AddResult = withContext(Dispatchers.IO) {
        val note = db.notes().get(noteId) ?: return@withContext AddResult.NoNote
        val part = files.partFile()
        var made: File? = null
        try {
            val copied = try {
                open()?.use { copyLimited(it, part) } ?: return@withContext AddResult.NotAPicture
            } catch (e: IOException) {
                return@withContext AddResult.NotAPicture
            }
            if (!copied) return@withContext AddResult.TooBig
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(part.path, bounds)
            var type = bounds.outMimeType ?: mimeType
            PictureNames.extensionFor(type) ?: return@withContext AddResult.NotAPicture
            var source = part
            if (shrink && type != "image/gif" && bounds.outWidth > 0 && bounds.outHeight > 0) {
                makeSmaller(part, bounds.outWidth, bounds.outHeight, type)?.let { (file, newType) ->
                    made = file
                    source = file
                    type = newType
                }
            }
            val extension = PictureNames.extensionFor(type)!!
            val name = files.newName(extension)
            val target = files.file(name)
            if (!source.renameTo(target)) {
                source.copyTo(target, overwrite = true)
            }
            val time = LocalDateTime.ofInstant(Instant.ofEpochMilli(clock.now()), ZoneId.systemDefault())
            val link = db.withTransaction {
                val taken = db.attachments().forNote(noteId)
                    .flatMap { listOfNotNull(it.target, it.serverTarget) }
                    .mapTo(HashSet()) { PictureLinks.fileName(it) }
                val fileName = PictureNames.next(time, extension) { it in taken }
                val link = PictureLinks.linkFor(note.remoteId, fileName)
                db.attachments().insert(
                    AttachmentEntity(
                        accountId = note.accountId,
                        noteId = noteId,
                        target = link,
                        file = name,
                        state = PictureState.PENDING,
                        mimeType = type!!,
                        size = target.length(),
                        created = clock.now(),
                    ),
                )
                link
            }
            AddResult.Added(link)
        } finally {
            part.delete()
            made?.delete()
        }
    }

    /**
     * The picture [link] of the note [noteId]: the phone's copy, or else (for a file next to the note on the
     * server) a copy downloaded now and kept. Never throws for a server problem: the reason comes back instead.
     * [asked]: the user tapped for this picture, so it loads without Wi-Fi too ("Only on Wi-Fi").
     */
    suspend fun get(noteId: Long, link: String, asked: Boolean = false): PictureResult = withContext(Dispatchers.IO) {
        val note = db.notes().get(noteId) ?: return@withContext PictureResult.Missing(MissingReason.NO_SERVER)
        known(note.accountId, noteId, link)?.let { return@withContext it }
        if (!PictureLinks.isServerFile(link)) return@withContext PictureResult.Missing(MissingReason.NOT_A_FILE)
        val account = db.accounts().get(note.accountId) ?: return@withContext PictureResult.Missing(MissingReason.NO_SERVER)
        // A conflict copy has no server id of its own: its pictures are those of its note.
        val remoteId = note.remoteId ?: note.conflictOf?.let { db.notes().get(it)?.remoteId }
            ?: return@withContext PictureResult.Missing(MissingReason.NO_SERVER)
        if (account.apiVersion != null && !ServerInfo.supportsPictures(account.apiVersion)) {
            return@withContext PictureResult.Missing(MissingReason.NOT_SUPPORTED)
        }
        val backend = backends.backendFor(account) ?: return@withContext PictureResult.Missing(MissingReason.NO_SERVER)
        downloads.getOrPut("$noteId\n$link") { Mutex() }.withLock {
            known(note.accountId, noteId, link)?.let { return@withLock it }
            if (!asked && !auto.allowedNow()) {
                return@withLock PictureResult.Missing(if (auto.waitingNow()) MissingReason.WAITS_FOR_WIFI else MissingReason.OFFLINE)
            }
            val part = files.partFile()
            try {
                try {
                    part.outputStream().use { backend.downloadAttachment(remoteId, PictureLinks.serverPath(link), it) }
                } catch (e: BackendException) {
                    return@withLock PictureResult.Missing(
                        when (e) {
                            is BackendException.NotFound -> MissingReason.NOT_ON_SERVER
                            is BackendException.Unsupported -> MissingReason.NOT_SUPPORTED
                            is BackendException.Unreachable -> MissingReason.OFFLINE
                            else -> MissingReason.FAILED
                        },
                    )
                } catch (e: IOException) {
                    return@withLock PictureResult.Missing(MissingReason.FAILED) // the phone's storage is full, say
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(part.path, bounds)
                val type = bounds.outMimeType ?: PictureNames.mimeTypeFor(PictureLinks.fileName(link))
                val name = files.newName(PictureNames.extensionFor(type) ?: PictureLinks.fileName(link).substringAfterLast('.', "bin"))
                val file = files.file(name)
                if (!part.renameTo(file)) part.copyTo(file, overwrite = true)
                db.attachments().insert(
                    AttachmentEntity(
                        accountId = note.accountId,
                        noteId = noteId,
                        target = link,
                        file = name,
                        state = PictureState.DOWNLOADED,
                        mimeType = type,
                        size = file.length(),
                        created = clock.now(),
                    ),
                )
                PictureResult.Ready(file, type)
            } finally {
                part.delete()
            }
        }.also { downloads.remove("$noteId\n$link") }
    }

    private val downloadingAll = Mutex()

    /** Links [downloadAll] could not get (gone from the server, say): not asked for again until the app restarts or the note changes. */
    private val gaveUp = ConcurrentHashMap<String, String>()

    /**
     * "Download all pictures": copies every picture the account's notes show and the phone doesn't have yet. Keeps
     * to "Only on Wi-Fi", and stops when the connection goes or the phone's storage is nearly full; the next sync
     * carries on. Returns how many came. A call while another one runs does nothing.
     */
    suspend fun downloadAll(accountId: Long): Int {
        if (!downloadingAll.tryLock()) return 0
        var got = 0
        try {
            auto.whileAllowed { got = downloadMissing(accountId) { got = it } }
        } finally {
            downloadingAll.unlock()
        }
        return got
    }

    private suspend fun downloadMissing(accountId: Long, progress: (Int) -> Unit): Int = withContext(Dispatchers.IO) {
        var got = 0
        val here = db.attachments().all(accountId).flatMapTo(HashSet()) { listOfNotNull(it.target, it.serverTarget) }
        for (id in db.attachments().notesWithPictures(accountId)) {
            val note = db.notes().get(id) ?: continue
            for (link in PictureLinks.targets(StoredText.decode(note.content)).distinct()) {
                if (link in here || !PictureLinks.isServerFile(link)) continue
                val key = "$id\n$link"
                val version = note.etag.orEmpty()
                if (gaveUp[key] == version) continue
                if (files.dir.apply { mkdirs() }.usableSpace < KEEP_FREE) return@withContext got
                when (val r = get(id, link)) {
                    is PictureResult.Ready -> {
                        here += link
                        progress(++got)
                    }
                    is PictureResult.Missing -> when (r.reason) {
                        MissingReason.OFFLINE, MissingReason.WAITS_FOR_WIFI, MissingReason.NOT_SUPPORTED -> return@withContext got
                        MissingReason.NO_SERVER -> Unit // the note isn't on the server yet
                        MissingReason.NOT_ON_SERVER, MissingReason.NOT_A_FILE, MissingReason.FAILED -> gaveUp[key] = version
                    }
                }
            }
        }
        got
    }

    /** Waits until pictures may load by themselves (Wi-Fi is back, or "Only on Wi-Fi" was turned off). */
    suspend fun awaitNetwork() {
        auto.allowed.first { it }
    }

    /** The pictures of note [noteId] waiting to be sent: their link → their row id (for the upload labels). */
    fun waiting(noteId: Long): Flow<Map<String, Long>> =
        db.attachments().observePending(noteId).map { rows -> rows.associate { it.target to it.id } }

    /** The phone's copy of [link], if it has one. */
    private suspend fun known(accountId: Long, noteId: Long, link: String): PictureResult? {
        val row = db.attachments().find(accountId, noteId, link) ?: return null
        val file = files.file(row.file)
        return if (file.exists()) PictureResult.Ready(file, row.mimeType) else null
    }

    /** Copies [input] into [out]; false (and nothing kept) if it is bigger than [PictureSizes.MAX_BYTES]. */
    private fun copyLimited(input: InputStream, out: File): Boolean {
        var total = 0L
        out.outputStream().use { o ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > PictureSizes.MAX_BYTES) return false
                o.write(buf, 0, n)
            }
        }
        return true
    }

    /**
     * The picture made smaller and upright, written anew: PNG stays PNG (screenshots keep sharp text), a picture
     * with see-through parts becomes PNG, everything else JPEG. Null if the phone can't read it (then it is kept
     * as it is).
     */
    private fun makeSmaller(file: File, width: Int, height: Int, type: String?): Pair<File, String>? {
        val orientation = try {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = PictureSizes.sampleSize(width, height) }
        val decoded = try {
            BitmapFactory.decodeFile(file.path, opts)
        } catch (e: OutOfMemoryError) {
            null
        } ?: return null
        val (w, h) = PictureSizes.scaled(decoded.width, decoded.height)
        val m = Matrix()
        if (w != decoded.width || h != decoded.height) m.postScale(w.toFloat() / decoded.width, h.toFloat() / decoded.height)
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        val out = if (m.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
        val png = type == "image/png" || out.hasAlpha()
        val result = files.partFile()
        return try {
            result.outputStream().use { out.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (png) 100 else PictureSizes.JPEG_QUALITY, it) }
            result to (if (png) "image/png" else "image/jpeg")
        } catch (e: IOException) {
            result.delete()
            null
        } finally {
            if (out !== decoded) out.recycle()
            decoded.recycle()
        }
    }

    private companion object {
        /** [downloadAll] leaves at least this much of the phone's storage free. */
        const val KEEP_FREE = 500L * 1024 * 1024
    }
}
