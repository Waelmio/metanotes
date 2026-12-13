package app.metanotes.sync

import app.metanotes.backend.NoteChanges
import app.metanotes.editor.core.NoteTitle

/** The parts of a note that sync compares and sends. */
data class NoteVersion(val content: String, val folder: String, val favourite: Boolean)

/**
 * The note as the server had it at the last sync. A part is null when it isn't known (a note changed before the
 * base was kept for it): it then counts as changed on both sides, which is the safe answer.
 */
data class BaseVersion(val content: String?, val folder: String?, val favourite: Boolean?)

/**
 * "Who changed what" decisions, as plain functions so they can be tested with tables of cases on the PC.
 * The core rule: never lose text, never overwrite silently. When both sides changed the text, both versions
 * are kept: the note takes the server's, and the phone's becomes a conflict copy.
 */
object ConflictRules {
    /**
     * What to send for a note changed on the phone: only the parts that differ from the base. The title (which
     * Nextcloud uses as the file name) is sent only when the first line changed, so an edit further down doesn't
     * rename the file. A read-only note may only change its favourite.
     */
    fun changesToSend(phone: NoteVersion, base: BaseVersion, readOnly: Boolean): NoteChanges {
        val favourite = phone.favourite.takeIf { it != base.favourite }
        if (readOnly) return NoteChanges(favourite = favourite)
        val contentChanged = phone.content != base.content
        val title = NoteTitle.of(phone.content)
        val titleChanged = contentChanged && title.isNotEmpty() && (base.content == null || title != NoteTitle.of(base.content))
        return NoteChanges(
            content = phone.content.takeIf { contentChanged },
            title = title.takeIf { titleChanged },
            folder = phone.folder.takeIf { it != base.folder },
            favourite = favourite,
        )
    }

    /** What to send for a note the server doesn't have yet. */
    fun forCreate(phone: NoteVersion): NoteChanges = NoteChanges(
        content = phone.content,
        title = NoteTitle.of(phone.content).ifEmpty { null },
        folder = phone.folder,
        favourite = phone.favourite.takeIf { it },
    )

    /**
     * The result of comparing phone, server and base after the server refused a change (412).
     * [result] is what the note becomes; if it differs from the server's version, it is sent again with the
     * server's ETag. [keepPhoneCopy] is true when the phone's text must be kept as a separate conflict copy.
     */
    data class Merge(val result: NoteVersion, val keepPhoneCopy: Boolean)

    /**
     * Each part on its own (the Notes API's advice): a part changed on one side only takes that side's value.
     * - Text changed on both sides (and different): the server's text, and the phone's kept as a copy.
     * - Folder or favourite changed on both sides: the server's (the note follows the server; a copy, if any,
     *   keeps the phone's folder).
     * - [serverReadOnly]: the server won't take text or folder changes, so phone text that differs from the
     *   server's is kept as a copy too.
     */
    fun merge(base: BaseVersion, phone: NoteVersion, server: NoteVersion, serverReadOnly: Boolean): Merge {
        var copy = false
        val content = when {
            phone.content == server.content -> server.content
            phone.content == base.content -> server.content
            server.content == base.content && !serverReadOnly -> phone.content
            else -> {
                copy = true
                server.content
            }
        }
        val folder = when {
            serverReadOnly -> server.folder
            phone.folder == base.folder -> server.folder
            server.folder == base.folder -> phone.folder
            else -> server.folder
        }
        val favourite = when {
            phone.favourite == base.favourite -> server.favourite
            server.favourite == base.favourite -> phone.favourite
            else -> server.favourite
        }
        return Merge(NoteVersion(content, folder, favourite), copy)
    }
}
