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
        return n
    }

    @Synchronized fun delete(id: Long): Boolean {
        lockedIds.remove(id)
        return notes.remove(id) != null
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

        fun tidyCategory(c: String) = c.split('/').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/")

        fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
