package app.metanotes.data

import app.metanotes.backend.BackendException
import app.metanotes.backend.tasks.TasksBackend
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.TaskListCount
import app.metanotes.data.db.TaskListEntity
import app.metanotes.sync.TaskListLock
import app.metanotes.sync.TasksBackendProvider
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** What a change to a list came to. */
sealed interface ListChange {
    data object Done : ListChange

    /** The server could not be reached: nothing changed (choice 2). */
    data object Offline : ListChange

    /** The server refused (a list shared by someone else, or no rights). */
    data object Refused : ListChange

    /** Something else went wrong; [message] says what. */
    data class Failed(val message: String) : ListChange
}

/**
 * Manage lists (Phase 4, mockup Lists). A list on the server is changed there first, with the server's answer,
 * and then here (choice 2); a list on this phone only is changed here. Server changes hold [TaskListLock], which
 * the sync's list step also holds, so a sync never sees half of a change.
 */
@Singleton
class TaskListsRepository @Inject constructor(
    private val db: NotesDatabase,
    private val backends: TasksBackendProvider,
    private val lock: TaskListLock,
    private val syncRequests: SyncRequests = SyncRequests { },
) {
    private val lists = db.taskLists()

    fun counts(accountId: Long): Flow<List<TaskListCount>> = db.tasks().observeListCounts(accountId)

    /** How many calendars on the server hold only events (not task lists); null without a server or connection. */
    suspend fun eventOnlyCalendars(): Int? {
        val account = db.accounts().current() ?: return null
        return try {
            withBackend(account) { b -> b.lists().count { !it.takesTasks } }
        } catch (_: BackendException) {
            null
        }
    }

    suspend fun create(accountId: Long, name: String, color: String?): ListChange {
        val clean = name.trim()
        if (clean.isEmpty()) return ListChange.Failed("No name")
        val account = db.accounts().get(accountId) ?: return ListChange.Failed("No account")
        val next = (lists.all(accountId).mapNotNull { it.serverOrder }.maxOrNull() ?: -1) + 1
        if (account.type != AccountType.NEXTCLOUD) {
            lists.insert(TaskListEntity(accountId = accountId, name = clean, color = color, serverOrder = next))
            return ListChange.Done
        }
        return server(account) { b ->
            val r = b.createList(clean, color, next)
            lists.insert(
                TaskListEntity(
                    accountId = accountId, href = r.href, name = r.name, color = r.color ?: color, serverOrder = r.order ?: next,
                    writable = r.writable, syncToken = null, sharedBy = r.sharedBy,
                ),
            )
            // Its sync token comes with the next sync.
            syncRequests.changed()
        }
    }

    suspend fun rename(list: TaskListEntity, name: String): ListChange {
        val clean = name.trim()
        if (clean.isEmpty() || clean == list.name) return ListChange.Done
        return change(list, { it.updateList(list.href!!, name = clean) }) { it.copy(name = clean) }
    }

    suspend fun recolor(list: TaskListEntity, color: String): ListChange =
        change(list, { it.updateList(list.href!!, color = color) }) { it.copy(color = color) }

    /**
     * Hides a list on this phone, or shows it again. Nothing is sent, and it still syncs. While hidden its
     * reminders don't ring; shown again, the ones missed ring (the reminder planner follows this change).
     */
    suspend fun setHidden(list: TaskListEntity, hidden: Boolean) = lists.setHidden(list.id, hidden)

    /**
     * New order, [ids] first to last. Each list whose place changed gets it; a place the server refuses (someone
     * else's shared list, on some servers) is kept on the phone until the next sync and reported.
     */
    suspend fun reorder(accountId: Long, ids: List<Long>): ListChange {
        val all = lists.all(accountId).associateBy { it.id }
        val wanted = ids.mapIndexedNotNull { i, id -> all[id]?.let { it to i } }.filter { (l, i) -> l.serverOrder != i }
        if (wanted.isEmpty()) return ListChange.Done
        val account = db.accounts().get(accountId) ?: return ListChange.Failed("No account")
        if (account.type != AccountType.NEXTCLOUD) {
            for ((l, i) in wanted) lists.update(l.copy(serverOrder = i))
            return ListChange.Done
        }
        var refused = false
        val result = server(account) { b ->
            for ((l, i) in wanted) {
                if (l.href != null) {
                    try {
                        b.updateList(l.href, order = i)
                    } catch (e: BackendException.NotWritable) {
                        refused = true
                    }
                }
                lists.update(l.copy(serverOrder = i))
            }
        }
        return if (result == ListChange.Done && refused) ListChange.Refused else result
    }

    /** Deletes a list and its tasks (on the server: the whole calendar; Nextcloud keeps it in its trash bin). */
    suspend fun delete(list: TaskListEntity): ListChange {
        if (list.href == null) {
            lists.delete(list.id)
            return ListChange.Done
        }
        if (list.sharedBy != null) return ListChange.Refused
        val account = db.accounts().get(list.accountId) ?: return ListChange.Failed("No account")
        return server(account) { b ->
            try {
                b.deleteList(list.href)
            } catch (_: BackendException.NotFound) {
                // Already gone on the server.
            }
            lists.delete(list.id)
        }
    }

    /** Unsent changes in a list, for the delete dialog. */
    suspend fun unsentIn(listId: Long): Int = db.tasks().unsentInList(listId)

    private suspend fun change(list: TaskListEntity, onServer: suspend (TasksBackend) -> Unit, here: (TaskListEntity) -> TaskListEntity): ListChange {
        if (list.sharedBy != null) return ListChange.Refused
        if (list.href == null) {
            lists.get(list.id)?.let { lists.update(here(it)) }
            return ListChange.Done
        }
        val account = db.accounts().get(list.accountId) ?: return ListChange.Failed("No account")
        return server(account) { b ->
            onServer(b)
            lists.get(list.id)?.let { lists.update(here(it)) }
        }
    }

    private suspend fun server(account: AccountEntity, block: suspend (TasksBackend) -> Unit): ListChange = try {
        lock.mutex.lock()
        try {
            withBackend(account) { block(it) }
            ListChange.Done
        } finally {
            lock.mutex.unlock()
        }
    } catch (_: BackendException.Unreachable) {
        ListChange.Offline
    } catch (_: BackendException.NotWritable) {
        ListChange.Refused
    } catch (e: BackendException) {
        ListChange.Failed(e.message ?: e.javaClass.simpleName)
    }

    private suspend fun <T> withBackend(account: AccountEntity, block: suspend (TasksBackend) -> T): T {
        val b = backends.tasksFor(account) ?: throw BackendException.Unsupported("No task lists for this account")
        try {
            return block(b)
        } finally {
            (b as? AutoCloseable)?.close()
        }
    }
}
