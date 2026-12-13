package app.metanotes.fakeserver

import java.security.MessageDigest

/** One note as the fake server keeps it (the fields of the Notes API's note object). */
data class FakeNote(
    val id: Long,
    val content: String,
    /** The title, which Nextcloud also uses as the file name (tidied, with a number added if it is taken). */
    val title: String,
    val category: String = "",
    val favorite: Boolean = false,
    /** Seconds since 1970. */
    val modified: Long,
    val readonly: Boolean = false,
    /** The server "can't read the file": the API then sends [errorMessage] as the content. */
    val error: Boolean = false,
    val errorMessage: String = "Could not read the note file (simulated).",
) {
    val etag: String get() = FakeNotesStore.md5("$id|$content|$title|$category|$favorite|$modified|$readonly|$error")
}

/** How a write ended, for the API to turn into a status code. */
sealed interface WriteOutcome {
    data class Done(val note: FakeNote?) : WriteOutcome
    /** 412: the note changed since the ETag the client sent. */
    data class Conflict(val current: FakeNote) : WriteOutcome
    data object NotFound : WriteOutcome
    data object ReadOnly : WriteOutcome
    data object Locked : WriteOutcome
}

/** How the fake server behaves; changed from its control page or by tests. */
enum class ApiLevel(val header: String?) {
    /** Notes 4.12+: everything this app needs. */
    CURRENT("0.2, 1.4"),

    /** Notes 4.1 to 4.12.2 (API 1.3): everything except pictures. */
    NO_PICTURES("0.2, 1.3"),

    /** An old Notes app (API 1.1): no settings, no chunks, no ETags. */
    OLD("0.2, 1.1"),

    /** No Notes app at all: the address answers 404 without the version header. */
    NONE(null),
}

/**
 * The fake server's state. All access is synchronized: the API and the control page run on different threads.
 * The clock can be replaced by tests.
 */
class FakeNotesStore(private val clock: () -> Long = { System.currentTimeMillis() / 1000 }) {
    private val notes = sortedMapOf<Long, FakeNote>()
    private var nextId = 1L

    /**
     * Files next to the notes (pictures), by their path inside the notes folder, for example
     * `Home/.attachments.2/IMG_1.jpg` or, uploaded by an old Notes app, `Home/d8ae….jpg`.
     */
    private val files = sortedMapOf<String, ByteArray>()

    /** Behave like Notes 6.0 and older: uploads go next to the note under a random name, and can't be deleted. */
    @Volatile var oldPictureNames = false

    /** Notes whose file is locked: writing them answers 423 (reading still works, like a file being edited elsewhere). */
    private val lockedIds = mutableSetOf<Long>()
    /** The last requests to the API, newest first, for the control page. */
    private val log = ArrayDeque<String>()

    @Volatile var revoked = false
    @Volatile var locked = false
    @Volatile var slowMillis = 0L
    @Volatile var apiLevel = ApiLevel.CURRENT
    var notesPath = "Notes"
    var fileSuffix = ".md"

    @Synchronized fun all(): List<FakeNote> = notes.values.toList()

    @Synchronized fun get(id: Long): FakeNote? = notes[id]

    @Synchronized fun add(content: String, category: String = "", favorite: Boolean = false, readonly: Boolean = false, error: Boolean = false, title: String? = null): FakeNote {
        val id = nextId++
        val cat = tidyCategory(category)
        val n = FakeNote(id, content, uniqueTitle(title ?: titleOf(content), cat, id), cat, favorite, clock(), readonly, error)
        notes[n.id] = n
        return n
    }

    /**
     * A change "on the server" (control page, tests): the note gets a new time and a new ETag. The title follows
     * the first line, like a note edited in Nextcloud's web app.
     */
    @Synchronized fun change(id: Long, f: (FakeNote) -> FakeNote): FakeNote? {
        val old = notes[id] ?: return null
        val changed = f(old)
        val cat = tidyCategory(changed.category)
        val title = if (changed.content != old.content || cat != old.category) uniqueTitle(titleOf(changed.content), cat, id) else changed.title
        val n = changed.copy(id = id, category = cat, title = title, modified = maxOf(clock(), old.modified))
        notes[id] = n
        moveAttachments(id, old.category, cat)
        return n
    }

    @Synchronized fun delete(id: Long): Boolean {
        lockedIds.remove(id)
        val old = notes.remove(id) ?: return false
        // Like Notes: the note's attachment folder goes with it.
        files.keys.removeAll { it.startsWith(folderOf(old.category) + attachmentFolder(id) + "/") }
        return true
    }

    @Synchronized fun isLocked(id: Long) = id in lockedIds

    @Synchronized fun setLocked(id: Long, locked: Boolean) {
        if (locked && id in notes) lockedIds += id else lockedIds -= id
    }

    // ---- writes through the API, with the Notes API's rules ----

    /** `POST /notes`. */
    @Synchronized fun create(content: String, title: String?, category: String, favorite: Boolean): FakeNote =
        add(content, category, favorite, title = title?.takeIf { it.isNotBlank() })

    /**
     * `PUT /notes/{id}`: refused with [WriteOutcome.Conflict] if [ifMatch] (the `If-Match` header, ETags in quotes,
     * comma-separated) doesn't name the current version. A read-only note may only change its favourite.
     */
    @Synchronized fun update(id: Long, ifMatch: String?, content: String?, title: String?, category: String?, favorite: Boolean?): WriteOutcome {
        val old = notes[id] ?: return WriteOutcome.NotFound
        if (ifMatch != null && ifMatch.split(',').map { it.trim() }.none { it == "\"${old.etag}\"" }) return WriteOutcome.Conflict(old)
        val cat = category?.let(::tidyCategory)
        val textChange = (content != null && content != old.content) || (title != null && title != old.title) || (cat != null && cat != old.category)
        if ((old.readonly || old.error) && textChange) return WriteOutcome.ReadOnly
        if (id in lockedIds) return WriteOutcome.Locked
        if (!textChange && (favorite == null || favorite == old.favorite)) return WriteOutcome.Done(old)
        val newCat = cat ?: old.category
        val newTitle = when {
            title != null && title != old.title -> uniqueTitle(title, newCat, id)
            newCat != old.category -> uniqueTitle(old.title, newCat, id)
            else -> old.title
        }
        val n = old.copy(
            content = content ?: old.content,
            title = newTitle,
            category = newCat,
            favorite = favorite ?: old.favorite,
            modified = maxOf(clock(), old.modified),
        )
        notes[id] = n
        moveAttachments(id, old.category, newCat)
        return WriteOutcome.Done(n)
    }

    /** `DELETE /notes/{id}` (no ETag check: the real Notes API has none for deleting). */
    @Synchronized fun deleteNote(id: Long): WriteOutcome {
        val old = notes[id] ?: return WriteOutcome.NotFound
        if (old.readonly) return WriteOutcome.ReadOnly
        if (id in lockedIds) return WriteOutcome.Locked
        delete(id)
        return WriteOutcome.Done(null)
    }

    // ---- pictures (Notes API 1.4 attachments) ----

    /** How an attachment call ended. */
    sealed interface FileOutcome {
        data class Stored(val path: String) : FileOutcome
        data class Found(val bytes: ByteArray, val name: String) : FileOutcome
        data object Deleted : FileOutcome
        data object NoteNotFound : FileOutcome
        data object FileNotFound : FileOutcome
        data object BadName : FileOutcome
        data object ReadOnly : FileOutcome
        data object NotSupported : FileOutcome
    }

    /**
     * `POST /attachment/{id}`. Notes 6.1: into `.attachments.<id>/` with the name kept, " (1)" added when taken.
     * With [oldPictureNames]: next to the note under a random name. Returns the path relative to the note's folder.
     */
    @Synchronized fun upload(id: Long, fileName: String, bytes: ByteArray): FileOutcome {
        val n = notes[id] ?: return FileOutcome.NoteNotFound
        val name = fileName.trim()
        if (name.isEmpty() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it < ' ' }) return FileOutcome.BadName
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
        val base = folderOf(n.category)
        val relative = if (oldPictureNames) {
            md5("$id|$name|${System.nanoTime()}") + ext
        } else {
            val stem = if (ext.isEmpty()) name else name.removeSuffix(ext)
            var candidate = name
            var i = 1
            while (files.containsKey(base + attachmentFolder(id) + "/" + candidate)) candidate = "$stem (${i++})$ext"
            attachmentFolder(id) + "/" + candidate
        }
        files[base + relative] = bytes
        return FileOutcome.Stored(relative)
    }

    /** `GET /attachment/{id}?path=…`: any file, relative to the note's folder (like the real one). */
    @Synchronized fun download(id: Long, path: String): FileOutcome {
        val n = notes[id] ?: return FileOutcome.NoteNotFound
        val full = resolve(folderOf(n.category), path) ?: return FileOutcome.FileNotFound
        val bytes = files[full] ?: return FileOutcome.FileNotFound
        return FileOutcome.Found(bytes, full.substringAfterLast('/'))
    }

    /** `DELETE /attachment/{id}?path=…`: only from the note's own attachment folder (the name is all that counts). */
    @Synchronized fun deleteFile(id: Long, path: String): FileOutcome {
        if (oldPictureNames) return FileOutcome.NotSupported
        val n = notes[id] ?: return FileOutcome.NoteNotFound
        if (n.readonly) return FileOutcome.ReadOnly
        val key = folderOf(n.category) + attachmentFolder(id) + "/" + path.substringAfterLast('/')
        return if (files.remove(key) != null) FileOutcome.Deleted else FileOutcome.FileNotFound
    }

    /** For the control page and tests: every file with its size. */
    @Synchronized fun allFiles(): Map<String, Int> = files.mapValues { it.value.size }

    @Synchronized fun fileBytes(fullPath: String): ByteArray? = files[fullPath]

    @Synchronized fun removeFile(fullPath: String) {
        files.remove(fullPath)
    }

    private fun moveAttachments(id: Long, from: String, to: String) {
        if (from == to) return
        val old = folderOf(from) + attachmentFolder(id) + "/"
        val new = folderOf(to) + attachmentFolder(id) + "/"
        for (k in files.keys.filter { it.startsWith(old) }) files[new + k.removePrefix(old)] = files.remove(k)!!
    }

    private fun folderOf(category: String) = if (category.isEmpty()) "" else "$category/"

    /** `base` + a relative path with `.` and `..` resolved; null if it leaves the notes folder. */
    private fun resolve(base: String, path: String): String? {
        val parts = ArrayList(base.split('/').filter { it.isNotEmpty() })
        for (p in path.split('/')) {
            when (p) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                else -> parts.add(p)
            }
        }
        return parts.joinToString("/")
    }

    @Synchronized fun logRequest(line: String) {
        log.addFirst(line)
        while (log.size > 40) log.removeLast()
    }

    @Synchronized fun recentRequests(): List<String> = log.toList()

    /** Like Nextcloud: characters a file name can't hold are removed, and a number is added if the title is taken. */
    private fun uniqueTitle(wanted: String, category: String, id: Long): String {
        val clean = wanted.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "").trim().trimStart('.').trim().take(100).ifEmpty { "New note" }
        var t = clean
        var i = 2
        while (notes.values.any { it.id != id && it.category == category && it.title == t }) t = "$clean (${i++})"
        return t
    }

    @Synchronized fun clear() {
        notes.clear()
        files.clear()
        lockedIds.clear()
    }

    /** Fills the server with [count] simple notes, for trying large lists. */
    @Synchronized fun addMany(count: Int) {
        val folders = listOf("", "Home", "Work", "Work/Clients", "Recipes", "Ideas")
        repeat(count) { i ->
            val k = nextId
            add("Test note $k\n\nLine one of note $k.\n- [ ] task $k\n- [x] done $k\n", folders[i % folders.size], favorite = i % 17 == 0)
        }
    }

    /** The notes a new fake server starts with: folders, a favourite, a checklist, a table, read-only and error notes. */
    fun seed() {
        add("# Welcome to the fake server\n\nThis note comes from the **fake Nextcloud** on your PC.\nChange it on the control page, then tap *Sync now* on the phone.\n")
        add("Shopping list\n\n- [ ] Bread\n- [x] Milk\n- [ ] Coffee beans\n- [ ] Apples\n", "Home", favorite = true)
        add("Client meeting\n\n## Decisions\n- Ship the beta on Friday\n- Next call in two weeks\n\nOpen question: *pricing*?\n", "Work/Clients")
        add("Team table\n\n| Name | Role | Room |\n|---|---|---|\n| Ana | Design | 2.14 |\n| Ben | Code | 2.15 |\n", "Work")
        add("Lemon cake (shared)\n\nShared with me, so I can only read it.\n\n1. 200 g flour\n2. 3 eggs\n3. 1 lemon\n", "Recipes", readonly = true)
        add("Broken file\n\nThis text is never sent: the server says it can't read the file.\n", "Ideas", error = true)
    }

    companion object {
        /** Like Nextcloud: the first line, without Markdown heading marks, at most 100 characters. */
        fun titleOf(content: String): String =
            content.lineSequence().map { it.trim().trimStart('#').trim() }.firstOrNull { it.isNotEmpty() }?.take(100) ?: "New note"

        fun attachmentFolder(id: Long) = ".attachments.$id"

        fun tidyCategory(c: String) = c.split('/').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/")

        fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
