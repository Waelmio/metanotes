package app.metanotes.sync

import androidx.room.withTransaction
import app.metanotes.backend.BackendException
import app.metanotes.backend.ical.ICalText
import app.metanotes.backend.ical.TaskMerge
import app.metanotes.backend.tasks.CreateResult
import app.metanotes.backend.tasks.RemoteTask
import app.metanotes.backend.tasks.RemoteTaskList
import app.metanotes.backend.tasks.TaskDeleteResult
import app.metanotes.backend.tasks.TaskUpdateResult
import app.metanotes.backend.tasks.TasksBackend
import app.metanotes.data.Clock
import app.metanotes.data.TaskDeleteHolds
import app.metanotes.data.TaskMoves
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.data.db.TaskEntity
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskState
import app.metanotes.tasks.TaskFields
import app.metanotes.tasks.with
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Held while the sync reads and copies the server's lists, and while Manage lists changes a list on the server,
 * so neither sees half of the other (a list created a moment ago is never taken for one removed on the server).
 */
@Singleton
class TaskListLock @Inject constructor() {
    val mutex = Mutex()
}

/** Gives the task backend for an account: null for a local account, or when its password can't be read. */
fun interface TasksBackendProvider {
    suspend fun tasksFor(account: AccountEntity): TasksBackend?
}

/** What a task sync did, added to the notes' counts. */
data class TaskCounts(val changed: Int = 0, val notSent: Int = 0, val sendAgain: Boolean = false)

/** The task part of a sync; [None] where tasks don't sync (tests of notes alone). */
fun interface TasksSyncStep {
    suspend fun run(account: AccountEntity, issues: SyncIssues): TaskCounts

    companion object {
        val None = TasksSyncStep { _, _ -> TaskCounts() }
    }
}

/**
 * Keeps the phone's tasks and the server's task lists in step. Runs inside a notes sync, after the notes (same
 * lock, same "run once more" requests, same result), when tasks are on and the account has a server.
 *
 * One run:
 * 1. **Lists.** Calendars that take tasks become lists; changed names, colours and rights are copied. A list
 *    removed on the server goes, unless some of its tasks have changes not sent: those stay on this phone in a
 *    list "Kept from …" (choice 10).
 * 2. **Send deletions**, with `If-Match`: a task that changed on the server since comes back (choice 10).
 * 3. **Send changes**, with `If-Match` (new ones with `If-None-Match: *`). Refused because the server's copy
 *    changed (412): the server's version is fetched and merged field by field with the phone's ([TaskMerge]);
 *    fields only one side changed are taken from that side; a field both changed keeps the server's value and the
 *    task keeps the phone's whole version for "Use mine" (choice 9). Nothing is overwritten unseen.
 * 4. **Read changes** per list ("what changed since", or the full list when the server can't): new and changed
 *    tasks are fetched; tasks waiting to be sent are never overwritten here (step 3 merges them next round);
 *    tasks the server no longer has are removed, unless they hold changes (those are sent again as new).
 *
 * A failing task never stops the others; it is noted in `sync_issues` and tried again later. No connection, a
 * refused login, locked files and an untrusted certificate stop the run, as for notes.
 */
@Singleton
class TasksSync @Inject constructor(
    private val db: NotesDatabase,
    private val backends: TasksBackendProvider,
    private val clock: Clock,
    private val holds: TaskDeleteHolds,
    private val zone: TimeZoneSource,
    private val listLock: TaskListLock = TaskListLock(),
) : TasksSyncStep {
    override suspend fun run(account: AccountEntity, issues: SyncIssues): TaskCounts {
        if (!account.tasksOn || account.type != AccountType.NEXTCLOUD) return TaskCounts()
        val backend = backends.tasksFor(account) ?: return TaskCounts()
        try {
            val run = Run(account.id, backend, issues)
            run.all()
            return TaskCounts(run.changed, run.notSent, run.sendAgain)
        } finally {
            (backend as? AutoCloseable)?.close()
        }
    }

    private inner class Run(private val accountId: Long, private val backend: TasksBackend, private val issues: SyncIssues) {
        private val lists = db.taskLists()
        private val tasks = db.tasks()
        var changed = 0
        var notSent = 0
        var sendAgain = false

        suspend fun all() {
            val read = listLock.mutex.withLock {
                val remote = try {
                    backend.lists()
                } catch (e: BackendException) {
                    if (stopsTheRun(e) || e is BackendException.Locked) throw e
                    issues.reportTask(accountId, null, SyncIssueKind.TASKS_UNAVAILABLE, "The server's task lists could not be read: ${e.message}")
                    return@withLock false
                }
                updateLists(remote)
                sendOrder()
                true
            }
            if (!read) return
            issues.tasksAvailable(accountId)
            sendDeletions()
            sendChanges()
            // Moved tasks are in their new list now: the copies in the old ones can go.
            if (waitingCopies.isNotEmpty()) sendDeletions(only = waitingCopies.toSet())
            for (list in lists.all(accountId)) {
                val href = list.href ?: continue
                try {
                    readChanges(list, href)
                } catch (e: BackendException) {
                    if (stopsTheRun(e)) throw e
                    // This list is tried again next time; the others go on.
                    issues.reportTask(accountId, null, SyncIssueKind.TASKS_UNAVAILABLE, "The list \"${list.name}\" could not be read: ${e.message}")
                }
            }
        }

        // ---- 1. lists ----

        private suspend fun updateLists(remote: List<RemoteTaskList>) {
            val wanted = remote.filter { it.takesTasks }
            val phone = lists.all(accountId)
            for (r in wanted) {
                val old = phone.firstOrNull { it.href == r.href }
                if (old == null) {
                    lists.insert(TaskListEntity(accountId = accountId, href = r.href, name = r.name, color = r.color, serverOrder = r.order, writable = r.writable, sharedBy = r.sharedBy))
                    changed++
                } else {
                    val fresh = old.copy(name = r.name, color = r.color, serverOrder = if (old.orderWaiting) old.serverOrder else r.order, writable = r.writable, sharedBy = r.sharedBy)
                    if (fresh != old) { lists.update(fresh); changed++ }
                }
            }
            for (l in phone) if (l.href != null && wanted.none { it.href == l.href }) listRemoved(l)
        }

        /**
         * The order of the lists chosen on this phone. A list the server doesn't let the user place (someone else's, on
         * some servers) keeps its place on this phone, and is tried again each time.
         */
        private suspend fun sendOrder() {
            for (l in lists.all(accountId)) {
                val href = l.href ?: continue
                val order = l.serverOrder ?: continue
                if (!l.orderWaiting) continue
                try {
                    backend.updateList(href, order = order)
                    lists.orderSent(l.id, order)
                } catch (e: BackendException) {
                    if (stopsTheRun(e)) throw e
                }
            }
        }

        private suspend fun listRemoved(l: TaskListEntity) {
            val kept = db.withTransaction {
                // Moved here but not sent yet: back to the list they came from, which still has them.
                for (t in tasks.inList(l.id)) if (t.state == TaskState.NEW) {
                    tasks.leftBehind(t.id).firstOrNull { lists.get(it.listId)?.href != null && it.listId != l.id }
                        ?.let { TaskMoves.goBack(tasks, t, it, zone.zone()) }
                }
                val inList = tasks.inList(l.id)
                val keep = inList.filter { it.state == TaskState.NEW || it.state == TaskState.DIRTY || it.conflictIcs != null }
                if (keep.isEmpty()) {
                    lists.delete(l.id)
                    return@withTransaction 0
                }
                for (t in inList - keep.toSet()) tasks.delete(t.id)
                lists.update(l.copy(href = null, syncToken = null, writable = true, keptFrom = l.name, name = "Kept from ${l.name}"))
                // Its tasks exist only here now: shown, also when the list was hidden.
                lists.setHidden(l.id, false)
                for (t in keep) {
                    val ics = t.conflictIcs ?: t.ics
                    val f = TaskFields.of(ics, zone.zone())
                    val n = t.copy(ics = ics, href = null, etag = null, baseIcs = null, conflictIcs = null, conflictFields = null, state = TaskState.SYNCED)
                    tasks.update(if (f != null) n.with(f) else n)
                }
                keep.size
            }
            changed++
            if (kept > 0) issues.reportTask(
                accountId, null, SyncIssueKind.LIST_REMOVED,
                "The list \"${l.name}\" was removed on the server: $kept tasks with changes not sent are kept on this phone",
            )
        }

        // ---- 2. deletions ----

        /** Copies left in old lists whose moved task isn't on the server yet. */
        private val waitingCopies = mutableSetOf<Long>()

        private suspend fun sendDeletions(only: Set<Long>? = null) {
            db.withTransaction { for (id in tasks.deletedUnsent(accountId)) if (!holds.isHeld(id)) tasks.delete(id) }
            for (id in tasks.toDelete(accountId)) {
                if (only != null && id !in only) continue
                if (holds.isHeld(id)) continue // "Task deleted · Undo" is still offered
                val row = tasks.get(id) ?: continue
                val href = row.href ?: continue
                if (row.movedToId != null && !copyIsSafe(row.movedToId)) { waitingCopies += id; continue }
                // A task still shown lives at this address (moved away and back): nothing to delete.
                if (tasks.liveAt(accountId, href) != null) { tasks.delete(id); continue }
                val result = try {
                    backend.delete(href, row.etag ?: versionToDelete(row, href))
                } catch (e: BackendException) {
                    if (stopsTheRun(e)) throw e
                    if (e is BackendException.NotWritable) {
                        bringBack(
                            row, SyncIssueKind.REFUSED,
                            if (row.movedToId != null) "Moved to another list, but this one is read-only on the server, so it is now in both"
                            else "Read-only on the server, so it can't be deleted",
                        )
                    } else failed(row, e)
                    continue
                }
                when (result) {
                    TaskDeleteResult.Deleted, TaskDeleteResult.Gone -> {
                        db.withTransaction {
                            tasks.delete(id)
                            // Moved back to this copy just while it was being deleted: made again there.
                            tasks.liveAt(accountId, href)?.let {
                                tasks.update(it.copy(href = null, etag = null, baseIcs = null, state = TaskState.NEW))
                                sendAgain = true
                            }
                        }
                        changed++
                    }
                    TaskDeleteResult.Changed -> bringBack(
                        row, SyncIssueKind.NOT_DELETED,
                        if (row.movedToId != null) "Changed on the server while it was moved to another list, so it is now in both"
                        else "Changed on the server after it was deleted here, so it was kept",
                    )
                }
            }
        }

        /** The server gave no version when it stored the task: today's one if the text is still ours, else one that can't match. */
        private suspend fun versionToDelete(row: TaskEntity, href: String): String {
            val there = lists.get(row.listId)?.href?.let { fetchOne(it, href) }
            return if (there?.etag != null && sameText(there.ics, row.baseIcs ?: row.ics)) there.etag!! else "\"changed-since\""
        }

        /** The moved task is on the server in its new list (or in a list on this phone, or deleted since): its old copy can go. */
        private suspend fun copyIsSafe(movedId: Long): Boolean {
            val m = tasks.get(movedId) ?: return true
            return m.href != null || lists.get(m.listId)?.href == null
        }

        /** A deletion the server refused: the task comes back with the server's version. */
        private suspend fun bringBack(row: TaskEntity, kind: SyncIssueKind, message: String) {
            val list = lists.get(row.listId)?.href ?: return
            val server = fetchOne(list, row.href!!)
            var back = false
            db.withTransaction {
                // Gone meanwhile here too (its list was deleted, or the task moved back to this copy).
                if (tasks.get(row.id)?.state != TaskState.DELETED) return@withTransaction
                if (server == null) {
                    tasks.delete(row.id)
                } else {
                    back = true
                    val f = TaskFields.of(server.ics, zone.zone())
                    val n = row.copy(movedToId = null, ics = server.ics, etag = server.etag, baseIcs = null, state = TaskState.SYNCED, modified = clock.now(), alarmsHandledUntil = clock.now())
                    tasks.update(if (f != null) n.with(f) else n)
                }
            }
            changed++
            if (back) issues.reportTask(accountId, row.id, kind, message)
        }

        // ---- 3. changes ----

        private suspend fun sendChanges() {
            for (id in tasks.toSend(accountId)) {
                var tries = 0
                while (tries++ < MAX_TRIES && sendOne(id)) Unit
            }
        }

        /** Sends one task; true if it should be sent again at once (merged, or recreated). */
        private suspend fun sendOne(id: Long): Boolean {
            val row = tasks.get(id) ?: return false
            if (row.state != TaskState.NEW && row.state != TaskState.DIRTY) return false
            val list = lists.get(row.listId) ?: return false
            val listHref = list.href ?: return false
            val text = ICalText.forSending(row.ics)
            return try {
                if (row.state == TaskState.NEW || row.href == null) create(row, listHref, text)
                else when (val r = backend.update(row.href, text, row.etag ?: "")) {
                    is TaskUpdateResult.Saved -> { stored(row, row.href, r.etag); false }
                    TaskUpdateResult.Conflict -> resolve(row, listHref)
                    TaskUpdateResult.Gone -> recreate(row)
                }
            } catch (e: BackendException) {
                if (stopsTheRun(e)) throw e
                if (e is BackendException.NotWritable) refused(row, listHref) else failed(row, e)
                false
            }
        }

        private suspend fun create(row: TaskEntity, listHref: String, text: String): Boolean {
            when (val r = backend.create(listHref, fileName(row.uid), text)) {
                is CreateResult.Created -> stored(row, r.href, r.etag)
                is CreateResult.Taken -> {
                    // Possibly this phone's own earlier request whose answer was lost: look before choosing another name.
                    val there = fetchOne(listHref, r.href)
                    val thereUid = there?.let { TaskFields.of(it.ics, zone.zone())?.uid }
                    if (there != null && thereUid == row.uid) {
                        val moved = tasks.leftBehind(row.id).firstOrNull()
                        adopt(row, there)
                        // A moved task found there already with another text: merged from the version it had before the
                        // move, so a change made there is not overwritten.
                        if (moved != null) {
                            val cur = tasks.get(row.id)
                            if (cur != null && cur.state == TaskState.DIRTY && cur.href == there.href) {
                                val from = cur.copy(baseIcs = moved.baseIcs ?: moved.ics)
                                tasks.update(from)
                                return resolve(from, listHref)
                            }
                        }
                        return true
                    }
                    when (val again = backend.create(listHref, UUID.randomUUID().toString() + ".ics", text)) {
                        is CreateResult.Created -> stored(row, again.href, again.etag)
                        is CreateResult.Taken -> {
                            issues.reportTask(accountId, row.id, SyncIssueKind.REFUSED, "The server already has a file of that name")
                            notSent++
                        }
                    }
                }
            }
            return false
        }

        /** The server has this task already (our own earlier create): link to it; the phone's changes are sent on top. */
        private suspend fun adopt(row: TaskEntity, server: RemoteTask) = db.withTransaction {
            val cur = tasks.get(row.id) ?: return@withTransaction
            if (cur.listId != row.listId) return@withTransaction // moved on meanwhile: the next reading shows this copy
            val same = sameText(server.ics, cur.ics)
            val state = when {
                cur.state == TaskState.DELETED -> TaskState.DELETED
                same -> TaskState.SYNCED
                else -> TaskState.DIRTY
            }
            tasks.update(cur.copy(href = server.href, etag = server.etag, baseIcs = if (state == TaskState.SYNCED) null else server.ics, state = state))
        }

        /** Sent: the task is in step, unless it changed here while being sent (then it waits for the next send). */
        private suspend fun stored(sent: TaskEntity, href: String, etag: String?) {
            db.withTransaction {
                val cur = tasks.get(sent.id) ?: return@withTransaction
                if (cur.listId != sent.listId) {
                    // Moved to another list while it was being sent: what was just written is the copy left behind.
                    val old = tasks.leftBehind(sent.id).firstOrNull { it.href == href }
                    if (old == null) tasks.insert(TaskMoves.leftBehind(sent.copy(href = href, etag = etag, baseIcs = null)))
                    else tasks.update(old.copy(etag = etag, baseIcs = if (sameText(old.ics, sent.ics)) null else sent.ics))
                    sendAgain = true
                    return@withTransaction
                }
                val n = when {
                    cur.state == TaskState.DELETED ->
                        cur.copy(href = href, etag = etag, baseIcs = if (cur.ics == sent.ics) null else sent.ics).also { sendAgain = true }
                    cur.editCounter != sent.editCounter -> cur.copy(href = href, etag = etag, baseIcs = sent.ics, state = TaskState.DIRTY).also { sendAgain = true }
                    else -> cur.copy(href = href, etag = etag, baseIcs = null, state = TaskState.SYNCED)
                }
                tasks.update(n)
            }
            issues.taskSent(sent.id)
            changed++
        }

        /** 412: both changed. Field by field: one side's changes are taken, a field both changed keeps both versions. */
        private suspend fun resolve(row: TaskEntity, listHref: String): Boolean {
            val server = fetchOne(listHref, row.href!!) ?: return recreate(row)
            val base = row.baseIcs ?: server.ics
            val m = TaskMerge.merge(base, row.ics, server.ics)
            var again = false
            db.withTransaction {
                val cur = tasks.get(row.id) ?: return@withTransaction
                if (cur.editCounter != row.editCounter) {
                    // Changed here meanwhile: the next try merges that too.
                    again = true
                    return@withTransaction
                }
                val f = TaskFields.of(m.text, zone.zone())
                val toSend = !m.sameAsServer
                var n = cur.copy(
                    ics = m.text,
                    etag = server.etag,
                    baseIcs = if (toSend) server.ics else null,
                    state = if (toSend) TaskState.DIRTY else TaskState.SYNCED,
                    modified = clock.now(),
                )
                if (m.conflicts.isNotEmpty()) n = n.copy(conflictIcs = row.ics, conflictFields = m.conflicts.joinToString(",") { it.name })
                tasks.update(if (f != null) n.with(f) else n)
                again = toSend
            }
            changed++
            if (m.conflicts.isNotEmpty()) issues.reportTask(accountId, row.id, SyncIssueKind.TWO_VERSIONS, "Changed on the server and on this phone: both versions kept")
            return again
        }

        /** 403 on a write: the list is read-only. The server's version stays, the phone's is kept with the task (choice 21). */
        private suspend fun refused(row: TaskEntity, listHref: String) {
            // A moved task the new list refuses stays in its old list, which still has it.
            if (row.state == TaskState.NEW) {
                val back = db.withTransaction {
                    val cur = tasks.get(row.id)?.takeIf { it.listId == row.listId && it.href == null } ?: return@withTransaction false
                    val old = tasks.leftBehind(row.id).firstOrNull { lists.get(it.listId)?.href != null } ?: return@withTransaction false
                    TaskMoves.goBack(tasks, cur, old, zone.zone())
                    true
                }
                if (back) {
                    sendAgain = true
                    changed++
                    issues.reportTask(accountId, row.id, SyncIssueKind.REFUSED, "The new list is read-only on the server, so the task stays in its old list")
                    return
                }
            }
            val server = row.href?.let { fetchOne(listHref, it) }
            val serverIcs = server?.ics ?: row.baseIcs
            if (row.state == TaskState.NEW || serverIcs == null) {
                issues.reportTask(accountId, row.id, SyncIssueKind.REFUSED, "The server refused the task (read-only list)")
                notSent++
                return
            }
            db.withTransaction {
                val cur = tasks.get(row.id) ?: return@withTransaction
                if (cur.listId != row.listId) return@withTransaction // moved meanwhile: its new list is asked next
                val f = TaskFields.of(serverIcs, zone.zone())
                val n = cur.copy(
                    ics = serverIcs,
                    etag = server?.etag ?: cur.etag,
                    baseIcs = null,
                    state = TaskState.SYNCED,
                    conflictIcs = cur.ics,
                    conflictFields = TaskMerge.differences(serverIcs, cur.ics).joinToString(",") { it.name },
                )
                tasks.update(if (f != null) n.with(f) else n)
            }
            changed++
            issues.reportTask(accountId, row.id, SyncIssueKind.REFUSED, "Read-only on the server: your version is kept with the task")
        }

        /** Gone from the server while changed here: sent again as a new task. */
        private suspend fun recreate(row: TaskEntity): Boolean {
            db.withTransaction {
                val cur = tasks.get(row.id) ?: return@withTransaction
                if (cur.state == TaskState.DELETED) goneThere(cur)
                else tasks.update(cur.copy(href = null, etag = null, baseIcs = null, state = TaskState.NEW))
            }
            issues.reportTask(accountId, row.id, SyncIssueKind.RECREATED, "Deleted on the server while changed here: sent again as a new task")
            return true
        }

        /** Deleted on both sides. While "Task deleted · Undo" shows here it is kept: an Undo sends it as a new task. */
        private suspend fun goneThere(t: TaskEntity) {
            if (holds.isHeld(t.id)) tasks.update(t.copy(href = null, etag = null, baseIcs = null)) else tasks.delete(t.id)
        }

        private suspend fun failed(row: TaskEntity, e: BackendException) {
            when (e) {
                is BackendException.Locked -> issues.reportTask(accountId, row.id, SyncIssueKind.FILE_LOCKED, "The task's file is locked on the server (423)")
                else -> issues.reportTask(accountId, row.id, SyncIssueKind.REFUSED, e.message ?: "Refused")
            }
            notSent++
        }

        // ---- 4. reading ----

        private suspend fun readChanges(list: TaskListEntity, listHref: String) {
            val ch = backend.changes(listHref, list.syncToken)
            val phone = tasks.refs(list.id).associateBy { it.href }
            val toFetch = ch.changed.filter { ref ->
                val p = phone[ref.href]
                p == null || (p.state == TaskState.SYNCED && (p.etag == null || p.etag != ref.etag))
            }.map { it.href }
            val removed = buildSet {
                addAll(ch.removed)
                if (ch.full) {
                    val listed = ch.changed.map { it.href }.toSet()
                    addAll(phone.keys.filter { it !in listed })
                }
            }
            if (toFetch.isNotEmpty()) for (r in backend.fetch(listHref, toFetch)) store(list, r)
            for (href in removed) removedOnServer(href)
            lists.get(list.id)?.let { if (it.syncToken != ch.syncToken) lists.update(it.copy(syncToken = ch.syncToken)) }
        }

        private suspend fun store(list: TaskListEntity, r: RemoteTask) {
            val z = zone.zone()
            val f = TaskFields.of(r.ics, z) ?: return // an event in a calendar that takes both: not a task
            val did = db.withTransaction {
                val now = clock.now()
                val row = tasks.byHref(accountId, r.href)
                if (row == null) {
                    // A new task here whose create answer was lost has the same UID: link it instead of doubling it.
                    val mine = tasks.byUid(list.id, f.uid)?.takeIf { it.href == null && it.state == TaskState.NEW }
                    if (mine != null) {
                        val same = sameText(mine.ics, r.ics)
                        tasks.update(mine.copy(href = r.href, etag = r.etag, baseIcs = if (same) null else r.ics, state = if (same) TaskState.SYNCED else TaskState.DIRTY))
                        return@withTransaction true
                    }
                    tasks.insert(
                        TaskEntity(accountId = accountId, listId = list.id, href = r.href, etag = r.etag, uid = f.uid, ics = r.ics, summary = "", modified = now, alarmsHandledUntil = now)
                            .with(f),
                    )
                    return@withTransaction true
                }
                // Waiting to be sent: never overwritten here (sending merges it).
                if (row.state != TaskState.SYNCED) return@withTransaction false
                if (sameText(row.ics, r.ics) && row.etag == r.etag) return@withTransaction false
                // In a hidden list nothing rang: what came due stays missed, and rings when the list is shown again.
                val handled = if (lists.get(row.listId)?.hidden == true) row.alarmsHandledUntil else now
                tasks.update(row.copy(ics = r.ics, etag = r.etag, modified = now, alarmsHandledUntil = handled).with(f))
                true
            }
            if (did) changed++
        }

        private suspend fun removedOnServer(href: String) {
            var recreated: Long? = null
            val did = db.withTransaction {
                val row = tasks.byHref(accountId, href) ?: return@withTransaction false
                when {
                    row.state == TaskState.DELETED -> goneThere(row)
                    row.state == TaskState.DIRTY || row.conflictIcs != null -> {
                        val ics = row.conflictIcs ?: row.ics
                        val f = TaskFields.of(ics, zone.zone())
                        val n = row.copy(ics = ics, href = null, etag = null, baseIcs = null, conflictIcs = null, conflictFields = null, state = TaskState.NEW)
                        tasks.update(if (f != null) n.with(f) else n)
                        recreated = row.id
                    }
                    else -> tasks.delete(row.id)
                }
                true
            }
            if (did) changed++
            recreated?.let {
                sendAgain = true
                issues.reportTask(accountId, it, SyncIssueKind.RECREATED, "Deleted on the server while changed here: sent again as a new task")
            }
        }

        private suspend fun fetchOne(listHref: String, href: String): RemoteTask? = try {
            backend.fetch(listHref, listOf(href)).firstOrNull()
        } catch (e: BackendException) {
            if (stopsTheRun(e)) throw e
            null
        }
    }

    /** Failures that stop the whole sync, as for notes. (423 on one task is that task's file; on the lists, all files.) */
    private fun stopsTheRun(e: BackendException) =
        e is BackendException.Unauthorized || e is BackendException.Untrusted || e is BackendException.Unreachable

    companion object {
        /** Equal apart from line ends (answers inside XML come with LF, choice 26). */
        fun sameText(a: String, b: String) = a == b || ICalText.forSending(a) == ICalText.forSending(b)

        /** Sends of one task in one round (412 → merged → sent again…), so a task that keeps changing can't loop. */
        const val MAX_TRIES = 3

        /** The file name for a new task: its UID when that is a safe name (as Nextcloud Tasks does), otherwise a new one. */
        fun fileName(uid: String): String =
            if (uid.length in 1..200 && uid.all { it.isLetterOrDigit() && it.code < 128 || it in "-_.@" }) "$uid.ics"
            else UUID.randomUUID().toString() + ".ics"
    }
}
