package app.metanotes.pictures

import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** The app's own folder for picture files (private to the app; removed with it). */
class PictureFiles(val dir: File) {
    fun file(name: String): File = File(dir, name)

    /** A new file name with the given ending; names are random, so two pictures never share a file. */
    fun newName(extension: String): String = UUID.randomUUID().toString() + "." + extension

    /** A file to write into first; moved to its name only once complete, so a half-written file is never shown. */
    fun partFile(): File {
        dir.mkdirs()
        return File(dir, UUID.randomUUID().toString() + PART)
    }

    /**
     * Deletes every file no picture row knows (pictures of deleted notes and accounts), and pieces of downloads
     * that were stopped more than a day ago. Returns how many files went.
     */
    fun sweep(known: Set<String>, now: Long = System.currentTimeMillis()): Int {
        var n = 0
        for (f in dir.listFiles().orEmpty()) {
            if (!f.isFile || f.name in known) continue
            if (f.name.endsWith(PART) && now - f.lastModified() < DAY) continue
            if (f.delete()) n++
        }
        return n
    }

    companion object {
        private const val PART = ".part"
        private const val DAY = 24 * 60 * 60 * 1000L
    }
}

/** How far each picture's upload is (picture row id → 0…1), for the "Uploading 60%" label. */
@Singleton
class UploadProgress @Inject constructor() {
    private val _now = MutableStateFlow<Map<Long, Float>>(emptyMap())
    val now: StateFlow<Map<Long, Float>> = _now

    fun set(id: Long, fraction: Float) = _now.update { it + (id to fraction.coerceIn(0f, 1f)) }

    fun done(id: Long) = _now.update { it - id }
}
