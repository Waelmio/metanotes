package app.metanotes.data

import androidx.room.withTransaction
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.Reminders
import app.metanotes.backend.ical.Repeats
import app.metanotes.backend.ical.TaskMerge
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.data.db.TaskEntity
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskRow
import app.metanotes.data.db.TaskSearchRow
import app.metanotes.data.db.TaskState
import app.metanotes.data.db.WaitingTask
import app.metanotes.tasks.SubtaskTyping
import app.metanotes.tasks.TaskFields
import app.metanotes.tasks.with
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Everything the screens do with tasks goes through here. Like notes: a change to a task in a server list marks
 * it to be sent and asks for a sync a few seconds later; tasks in lists on this phone only stay SYNCED.
 * Every change edits only its own lines of the task's text ([ICalEdit]); the rest stays as it was.
 */
@Singleton
class TasksRepository @Inject constructor(
    private val db: NotesDatabase,
    private val clock: Clock,
    private val syncRequests: SyncRequests = SyncRequests { },
    private val zone: TimeZoneSource = TimeZoneSource { ZoneId.systemDefault() },
    private val holds: TaskDeleteHolds = TaskDeleteHolds { false },
    private val defaultReminders: DefaultReminderSource = DefaultReminderSource { DefaultReminders() },
) {
    private val lists = db.taskLists()
    private val tasks = db.tasks()

    fun lists(accountId: Long): Flow<List<TaskListEntity>> = lists.observe(accountId)

    fun rows(accountId: Long): Flow<List<TaskRow>> = tasks.observeRows(accountId)

    /** Open tasks due [today] or earlier (the Tasks tab's badge). */
    fun dueCount(accountId: Long, today: LocalDate): Flow<Int> = tasks.observeDueCount(accountId, today.toEpochDay())

    fun observeTask(id: Long): Flow<TaskEntity?> = tasks.observe(id)

    suspend fun task(id: Long): TaskEntity? = tasks.get(id)

    suspend fun list(id: Long): TaskListEntity? = lists.get(id)

    fun waiting(accountId: Long): Flow<List<WaitingTask>> = tasks.observeWaiting(accountId)

    fun search(accountId: Long, query: String, limit: Int = 200): Flow<List<TaskSearchRow>> =
        if (query.isBlank()) flowOf(emptyList()) else tasks.search(accountId, query, limit)

    /**
     * Settings → Tasks → Turn on. With Nextcloud the next sync finds the lists; without a server an "Inbox" list
     * is made on this phone.
     */
    suspend fun turnOn(accountId: Long) {
        val server = db.withTransaction {
            val a = db.accounts().get(accountId) ?: return@withTransaction false
            db.accounts().update(a.copy(tasksOn = true))
            if (a.type == AccountType.LOCAL && lists.all(accountId).isEmpty()) lists.insert(TaskListEntity(accountId = accountId, name = "Inbox"))
            a.type == AccountType.NEXTCLOUD
        }
        if (server) syncRequests.changed()
    }

    /**
     * Settings → Tasks → Turn off. With a server the lists and tasks leave this phone (they stay on the server;
     * Settings warns first about changes not sent). Without a server they exist nowhere else, so they are only
     * hidden until tasks are turned on again.
     */
    suspend fun turnOff(accountId: Long) = db.withTransaction {
        val a = db.accounts().get(accountId) ?: return@withTransaction
        db.accounts().update(a.copy(tasksOn = false))
        if (a.type == AccountType.LOCAL) return@withTransaction
        lists.deleteAll(accountId)
        db.issues().deleteStale()
        db.issues().clearAccountWide(accountId, listOf(SyncIssueKind.LIST_REMOVED.name, SyncIssueKind.TASKS_UNAVAILABLE.name))
    }

    /** How many tasks have changes the server hasn't had (Settings warns before turning tasks off). */
    suspend fun unsentCount(accountId: Long): Int = tasks.unsentCount(accountId)

    /**
     * Adds a task to [listId] and returns its id; null if the list is read-only or gone. [due] in the form to
     * write (choice 15: new due times in UTC, all-day as a date). With a due date it gets the default reminders.
     */
    suspend fun add(
        listId: Long,
        title: String,
        due: TaskTime? = null,
        tags: List<String> = emptyList(),
        priority: Int = 0,
        parentUid: String? = null,
        repeat: Repeats.Rule? = null,
        /** Its UID, when the caller has to know it before the task is there; otherwise a new one. */
        uid: String? = null,
    ): Long? {
        val defaults = defaultReminders.now()
        val id = db.withTransaction { insideAdd(listId, title, due, tags, priority, parentUid, repeat, defaults, uid) }
        if (id != null) changed(listId)
        return id
    }

    /** Adds a new task written on its page: its whole text, and its subtasks by name. Returns its id. */
    suspend fun addDraft(listId: Long, ics: String, subtasks: List<String>): Long? {
        val defaults = defaultReminders.now()
        val id = db.withTransaction {
            val list = lists.get(listId)?.takeIf { it.writable } ?: return@withTransaction null
            val f = TaskFields.of(ics, zone.zone()) ?: return@withTransaction null
            val id = insert(list, ics, f, quiet = f.hasAlarms)
            for (s in subtasks) insideAdd(listId, s, null, emptyList(), 0, f.uid, null, defaults)
            id
        }
        if (id != null) changed(listId)
        return id
    }

    /** Adds the default reminders to a task's text, with the settings of this moment. */
    suspend fun reminderDefaults(): (String) -> String {
        val d = defaultReminders.now()
        return { withDefaults(it, d, clock.now()) }
    }

    private suspend fun insideAdd(
        listId: Long, title: String, due: TaskTime?, tags: List<String>, priority: Int, parentUid: String?, repeat: Repeats.Rule?, defaults: DefaultReminders,
        uid: String? = null,
    ): Long? {
        val list = lists.get(listId) ?: return null
        if (!list.writable) return null
        val now = clock.now()
        var ics = ICalEdit.newTask(title.trim(), Instant.ofEpochMilli(now), uid ?: UUID.randomUUID().toString())
        if (due != null) ics = ICalEdit.due(ics, due)
        if (repeat != null) ics = Repeats.set(ics, repeat, Instant.ofEpochMilli(now).atZone(zone.zone()).toLocalDate(), zone.zone())
        if (tags.isNotEmpty()) ics = ICalEdit.categories(ics, tags)
        if (priority > 0) ics = ICalEdit.priority(ics, priority)
        if (parentUid != null) ics = ICalEdit.parent(ics, parentUid)
        val own = ics
        ics = withDefaults(ics, defaults, now)
        val f = TaskFields.of(ics, zone.zone())!!
        return insert(list, ics, f, quiet = ics != own)
    }

    /** [quiet]: reminders for times already past (a repeating task's) are done with, they don't ring now. */
    private suspend fun insert(list: TaskListEntity, ics: String, f: TaskFields, quiet: Boolean): Long {
        val now = clock.now()
        val state = if (list.href == null) TaskState.SYNCED else TaskState.NEW
        return tasks.insert(TaskEntity(accountId = list.accountId, listId = list.id, uid = f.uid, ics = ics, state = state, summary = "", modified = now, alarmsHandledUntil = if (quiet) now else 0).with(f))
    }

    private fun withDefaults(ics: String, d: DefaultReminders, now: Long): String =
        Reminders.addDefaults(ics, d.presets, Instant.ofEpochMilli(now), zone.zone(), d.allDayTime)

    /**
     * [edit] for a change of the dates: a task that had no due date and gets its first one also gets the default
     * reminders, unless it has reminders already. Later changes of the date leave the reminders alone.
     */
    suspend fun editDates(id: Long, change: (String) -> String): Boolean {
        val defaults = defaultReminders.now()
        val z = zone.zone()
        fun undated(ics: String) = VTodo.parse(ics, z)?.let { it.due == null && it.alarms.isEmpty() } == true
        if (tasks.get(id)?.let { undated(it.ics) } == true) alarmsHandledNow(id)
        return edit(id) { old -> change(old).let { if (undated(old)) withDefaults(it, defaults, clock.now()) else it } }
    }

    /**
     * Changes a task's text with [change] (an [ICalEdit] function). False if nothing changed, or the task can't
     * be changed (gone, deleted, or in a read-only list).
     */
    suspend fun edit(id: Long, change: (String) -> String): Boolean {
        val listId = db.withTransaction { editInside(id, change) } ?: return false
        changed(listId)
        return true
    }

    /** "My order": writes these positions (by task id), all or none. */
    suspend fun setPositions(positions: Map<Long, Long>) {
        val listIds = db.withTransaction { positions.mapNotNull { (id, p) -> editInside(id) { ICalEdit.sortOrder(it, p) } } }
        listIds.firstOrNull()?.let { changed(it) }
    }

    /** [edit] inside a transaction already open; returns the task's list, or null when nothing changed. */
    private suspend fun editInside(id: Long, change: (String) -> String): Long? {
        val t = tasks.get(id) ?: return null
        if (t.state == TaskState.DELETED) return null
        val list = lists.get(t.listId) ?: return null
        if (!list.writable) return null
        val changedText = change(t.ics)
        if (changedText == t.ics) return null
        val now = clock.now()
        val text = ICalEdit.touch(changedText, Instant.ofEpochMilli(now))
        val f = TaskFields.of(text, zone.zone()) ?: return null
        val server = list.href != null
        val state = when {
            !server -> TaskState.SYNCED
            t.state == TaskState.SYNCED -> TaskState.DIRTY
            else -> t.state
        }
        val base = if (server && t.state == TaskState.SYNCED) t.ics else t.baseIcs
        tasks.update(t.copy(ics = text, baseIcs = base, state = state, modified = now, editCounter = t.editCounter + 1).with(f))
        return t.listId
    }

    /**
     * Ticks or unticks a task (choice 11 and 16). Ticking a repeating task with a simple rule moves it to its
     * next date instead and unticks its subtasks, for the next round; ticking any other task also ticks its open subtasks, unless [withSubtasks] is false (the app asks,
     * see [openSubtasksWhenTicked]); unticking a subtask unticks the tasks above it.
     * Returns what changed, for [undoTick]; null if nothing did.
     */
    suspend fun setDone(id: Long, done: Boolean, withSubtasks: Boolean = true): Tick? {
        val changes = mutableListOf<TickedTask>()
        var movedTo: LocalDate? = null
        suspend fun change(x: TaskEntity, edit: (String) -> String) {
            if (editInside(x.id, edit) != null) changes += TickedTask(x, tasks.get(x.id)!!.ics)
        }
        val listId = db.withTransaction {
            val t = tasks.get(id) ?: return@withTransaction null
            val now = Instant.ofEpochMilli(clock.now())
            if (done) {
                val v = VTodo.parse(t.ics, zone.zone()) ?: return@withTransaction null
                val next = movesTo(v)
                if (next != null) {
                    change(t) { ics ->
                        var s = ICalEdit.rrule(ics, next.rrule)
                        v.due?.let { s = ICalEdit.due(s, it.plusDays(next.days, zone.zone())) }
                        v.start?.let { s = ICalEdit.start(s, it.plusDays(next.days, zone.zone())) }
                        s
                    }
                    tasks.get(id)?.let {
                        // Its reminders up to now are dealt with, also the next date's when that is past too.
                        tasks.update(it.copy(snoozedUntil = null, remindingFor = null, alarmsHandledUntil = maxOf(it.alarmsHandledUntil, now.toEpochMilli())))
                    }
                    for (sub in allSubtasks(t)) if (sub.done) change(sub) { ICalEdit.done(it, false, now) }
                    movedTo = tasks.get(id)?.dueDay?.let(LocalDate::ofEpochDay)
                } else {
                    change(t) { ICalEdit.done(it, true, now) }
                    if (withSubtasks) for (sub in openSubtasks(t)) change(sub) { ICalEdit.done(it, true, now) }
                }
            } else {
                change(t) { ICalEdit.done(it, false, now) }
                var parent = t.parentUid?.let { tasks.byUid(t.listId, it) }
                val seen = mutableSetOf(t.id)
                while (parent != null && seen.add(parent.id)) {
                    if (parent.done && parent.state != TaskState.DELETED) change(parent) { ICalEdit.done(it, false, now) }
                    parent = parent.parentUid?.let { tasks.byUid(parent!!.listId, it) }
                }
            }
            t.listId
        } ?: return null
        changed(listId)
        return if (changes.isEmpty()) null else Tick(changes, movedTo)
    }

    /**
     * "Undo" after ticking. A sync may have sent the tick already, or brought in a change made elsewhere: only what
     * the tick changed (done, and for a repeating task its dates) goes back, on top of the task as it is now, and
     * that is sent as one more change. A task deleted meanwhile stays deleted.
     */
    suspend fun undoTick(tick: Tick) {
        val listId = db.withTransaction {
            tick.tasks.mapNotNull { (before, after) ->
                val now = tasks.get(before.id) ?: return@mapNotNull null
                val back = TaskMerge.merge(base = after, phone = before.ics, server = now.ics)
                // Done is what Undo is about, also when it was changed again elsewhere; a date set elsewhere stays.
                val text = if (TaskMerge.Field.DONE in back.conflicts) TaskMerge.take(back.text, before.ics, listOf(TaskMerge.Field.DONE)) else back.text
                val list = editInside(before.id) { text } ?: return@mapNotNull null
                tasks.setAlarmState(before.id, before.alarmsHandledUntil, before.snoozedUntil)
                tasks.setReminding(before.id, before.remindingFor)
                list
            }.firstOrNull()
        } ?: return
        changed(listId)
    }

    /** Where ticking moves a repeating task with a simple rule to, or null when ticking closes the task. */
    private fun movesTo(v: VTodo): Repeats.Next.Moved? {
        val rule = v.rrule ?: return null
        val date = v.due ?: v.start ?: return null
        return Repeats.next(rule, date.dayHere(zone.zone()), date.allDay, zone.zone()) as? Repeats.Next.Moved
    }

    /**
     * How many open subtasks (at any depth) ticking this task would leave or take along: the app asks when there
     * are any. 0 when it is already done, or only moves to its next date.
     */
    suspend fun openSubtasksWhenTicked(id: Long): Int {
        val t = tasks.get(id) ?: return 0
        if (t.done || t.state == TaskState.DELETED || lists.get(t.listId)?.writable != true) return 0
        val open = openSubtasks(t).size
        if (open == 0) return 0
        val v = VTodo.parse(t.ics, zone.zone()) ?: return 0
        return if (movesTo(v) != null) 0 else open
    }

    /** The task's subtasks, theirs, and so on (not deleted). */
    private suspend fun allSubtasks(t: TaskEntity): List<TaskEntity> {
        val out = mutableListOf<TaskEntity>()
        val seen = mutableSetOf(t.id)
        val queue = ArrayDeque(listOf(t))
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            for (s in tasks.subtasks(p.listId, p.uid)) if (seen.add(s.id)) { out += s; queue += s }
        }
        return out
    }

    private suspend fun openSubtasks(t: TaskEntity) = allSubtasks(t).filter { !it.done }

    /** How many subtasks (at any depth) a delete would take along ("Delete this task and its 3 subtasks?"). */
    suspend fun subtaskCount(id: Long): Int = tasks.get(id)?.let { allSubtasks(it).size } ?: 0

    /**
     * Deletes a task and its subtasks (choice 22): they are marked deleted, so "Undo" can bring them back; sync
     * leaves them alone while [TaskHolds] holds them, and [finishDelete] ends it. [hold] is told the ids before
     * they are marked. Returns the ids deleted.
     */
    suspend fun delete(id: Long, hold: (List<Long>) -> Unit = {}): List<Long> = db.withTransaction {
        val t = tasks.get(id) ?: return@withTransaction emptyList()
        val list = lists.get(t.listId) ?: return@withTransaction emptyList()
        if (!list.writable) return@withTransaction emptyList()
        if (t.state == TaskState.DELETED) return@withTransaction emptyList()
        val all = listOf(t) + allSubtasks(t)
        hold(all.map { it.id })
        val now = clock.now()
        for (x in all) tasks.update(x.copy(state = TaskState.DELETED, modified = now))
        all.map { it.id }
    }

    /**
     * A subtask typed into "Add a subtask" and emptied again: it goes as if it had never been written, without an
     * Undo. Not on the server yet: it is simply gone; already sent: the next sync deletes it there.
     */
    suspend fun dropTyped(id: Long) {
        val sent = db.withTransaction {
            val t = tasks.get(id) ?: return@withTransaction null
            if (lists.get(t.listId)?.writable != true) return@withTransaction null
            if (t.href == null) {
                tasks.delete(id)
                false
            } else {
                if (t.state != TaskState.DELETED) tasks.update(t.copy(state = TaskState.DELETED, modified = clock.now()))
                true
            }
        }
        if (sent == true) syncRequests.changed()
    }

    /**
     * The line that adds subtasks under the task [parentUid] of [listId] (see [SubtaskTyping]): each subtask is a
     * task here at its first letter, renamed as the line changes, and dropped again when the line is emptied.
     */
    fun typedSubtasks(scope: CoroutineScope, listId: Long, parentUid: String): SubtaskTyping<String> {
        val ids = HashMap<String, Long>()
        return SubtaskTyping(scope, object : SubtaskTyping.Ops<String> {
            override fun key() = UUID.randomUUID().toString()
            override suspend fun add(key: String, title: String) {
                add(listId, title, parentUid = parentUid, uid = key)?.let { ids[key] = it }
            }
            override suspend fun rename(key: String, title: String) {
                ids[key]?.let { id -> edit(id) { ICalEdit.summary(it, title) } }
            }
            override suspend fun remove(key: String) {
                ids.remove(key)?.let { dropTyped(it) }
            }
        })
    }

    /** What a move of this task takes along: its subtasks at any depth, not deleted. */
    suspend fun subtasksOf(id: Long): List<TaskEntity> = tasks.get(id)?.let { allSubtasks(it) }.orEmpty()

    /**
     * Moves a task with its subtasks to another list (see [TaskMoves]). Every field and the UIDs stay; a subtask
     * moved without its parent becomes a task of its own, since the link only works inside one list.
     */
    suspend fun move(id: Long, toListId: Long): MoveResult {
        var server = false
        val result = db.withTransaction {
            val t = tasks.get(id)?.takeIf { it.state != TaskState.DELETED } ?: return@withTransaction MoveResult.NotPossible
            val from = lists.get(t.listId) ?: return@withTransaction MoveResult.NotPossible
            val to = lists.get(toListId) ?: return@withTransaction MoveResult.NotPossible
            if (from.id == to.id || from.accountId != to.accountId || !from.writable || !to.writable) return@withTransaction MoveResult.NotPossible
            val all = listOf(t) + allSubtasks(t)
            if (all.any { it.conflictIcs != null }) return@withTransaction MoveResult.InConflict
            if (all.any { x -> tasks.byUid(to.id, x.uid)?.let { it.state != TaskState.DELETED || it.movedToId != x.id } == true }) {
                return@withTransaction MoveResult.AlreadyThere
            }
            val now = clock.now()
            server = from.href != null || to.href != null
            for (x in all) {
                // Moved back before the old copy was removed: it is simply that copy again.
                val old = tasks.leftBehind(x.id).firstOrNull { it.listId == to.id }
                var n = x.copy(
                    listId = to.id, href = null, etag = null, baseIcs = null, modified = now, editCounter = x.editCounter + 1,
                    state = if (to.href == null) TaskState.SYNCED else TaskState.NEW,
                )
                if (x.id == t.id && x.parentUid != null) {
                    val text = ICalEdit.touch(ICalEdit.parent(x.ics, null), Instant.ofEpochMilli(now))
                    TaskFields.of(text, zone.zone())?.let { n = n.copy(ics = text).with(it) }
                }
                if (x.href != null) tasks.insert(TaskMoves.leftBehind(x, n.editCounter))
                if (old != null) TaskMoves.goBack(tasks, n, old, zone.zone()) else tasks.update(n)
            }
            MoveResult.Moved(all.size)
        }
        if (result is MoveResult.Moved && server) syncRequests.changed()
        return result
    }

    /** "Undo": the tasks come back as they were (changed ones still to be sent). */
    suspend fun undoDelete(ids: List<Long>) {
        var sync = false
        db.withTransaction {
            for (id in ids) {
                val t = tasks.get(id) ?: continue
                if (t.state != TaskState.DELETED) continue
                val list = lists.get(t.listId) ?: continue
                val state = when {
                    list.href == null -> TaskState.SYNCED
                    t.href == null -> TaskState.NEW
                    t.baseIcs != null -> TaskState.DIRTY
                    else -> TaskState.SYNCED
                }
                tasks.update(t.copy(state = state))
                if (list.href != null) {
                    sync = true
                    // A list read meanwhile passed over this task: compare the whole list again, in case it changed there.
                    if (state == TaskState.SYNCED && list.syncToken != null) lists.update(list.copy(syncToken = null))
                }
            }
        }
        if (sync) syncRequests.changed()
    }

    /** At the app's start: deletions whose Undo bar went with the app, of tasks no server knows, are final. */
    suspend fun finishDeletes() = db.withTransaction {
        val a = db.accounts().current() ?: return@withTransaction
        for (id in tasks.deletedUnsent(a.id)) if (!holds.isHeld(id)) tasks.delete(id)
    }

    /** The Undo bar is gone: deletions on this phone only are final now; the others are sent by the next sync. */
    suspend fun finishDelete(ids: List<Long>) {
        var server = false
        db.withTransaction {
            for (id in ids) {
                val t = tasks.get(id) ?: continue
                if (t.state != TaskState.DELETED) continue
                if (t.href == null) tasks.delete(id) else server = true
            }
        }
        if (server) syncRequests.changed()
    }

    /** "Use mine" (choice 9): the phone's values for the fields both sides changed, on top of the server's version. */
    suspend fun useMine(id: Long) {
        val listId = db.withTransaction {
            val t = tasks.get(id) ?: return@withTransaction null
            val mine = t.conflictIcs ?: return@withTransaction null
            val fields = conflictFields(t)
            tasks.update(t.copy(conflictIcs = null, conflictFields = null))
            db.issues().clearForTask(id, CONFLICT_KINDS)
            editInside(id) { TaskMerge.take(it, mine, fields) }
            t.listId
        } ?: return
        changed(listId)
    }

    /** "Keep this": the server's values stay; the phone's version is let go. */
    suspend fun keepThis(id: Long) = db.withTransaction {
        val t = tasks.get(id) ?: return@withTransaction
        tasks.update(t.copy(conflictIcs = null, conflictFields = null))
        db.issues().clearForTask(id, CONFLICT_KINDS)
    }

    /**
     * A reminder is being added: the times already past are done with, so a reminder set for a moment gone by
     * does not ring at once. A snooze stays.
     */
    suspend fun alarmsHandledNow(id: Long) {
        val t = tasks.get(id) ?: return
        tasks.setAlarmState(id, maxOf(t.alarmsHandledUntil, clock.now()), t.snoozedUntil)
    }

    /** The fields of a task's conflict. */
    fun conflictFields(t: TaskEntity): List<TaskMerge.Field> =
        t.conflictFields.orEmpty().split(',').mapNotNull { n -> TaskMerge.Field.entries.firstOrNull { it.name == n } }

    /** The phone's time zone changed: due days are the phone's, so the copies are made again. */
    suspend fun zoneChanged() = db.withTransaction {
        val z = zone.zone()
        for (a in listOfNotNull(db.accounts().current())) for (t in tasks.all(a.id)) {
            val f = TaskFields.of(t.ics, z) ?: continue
            val n = t.with(f)
            if (n != t) tasks.update(n)
        }
    }

    private suspend fun changed(listId: Long) {
        if (lists.get(listId)?.href != null) syncRequests.changed()
    }

    private companion object {
        val CONFLICT_KINDS = listOf(SyncIssueKind.TWO_VERSIONS.name, SyncIssueKind.REFUSED.name)
    }
}

/** Settings → Default reminders, and the time of day for dates without a time. */
data class DefaultReminders(val presets: Set<Reminders.Preset> = emptySet(), val allDayTime: LocalTime = LocalTime.of(9, 0))

fun interface DefaultReminderSource {
    suspend fun now(): DefaultReminders
}

/** A task as it was [before] a tick, and its text right [after] it. */
data class TickedTask(val before: TaskEntity, val after: String)

/** What one tick changed: the task first, then its subtasks. [movedTo]: the next date, for a repeating task that moved on. */
data class Tick(val tasks: List<TickedTask>, val movedTo: LocalDate? = null)

/** The phone's time zone, replaceable in tests. */
fun interface TimeZoneSource {
    fun zone(): ZoneId
}

/**
 * The tasks of an account become tasks on this phone only (logging out, keeping the notes): every list loses its
 * server link and every task keeps the phone's version (for a conflict, the phone's whole version). Deleted ones
 * go. Called inside the caller's transaction.
 */
internal suspend fun keepTasksOnPhone(db: NotesDatabase, accountId: Long, zone: ZoneId = ZoneId.systemDefault()) {
    val lists = db.taskLists()
    val tasks = db.tasks()
    for (l in lists.all(accountId)) if (l.href != null) lists.update(l.copy(href = null, syncToken = null, writable = true))
    for (t in tasks.all(accountId)) {
        if (t.state == TaskState.DELETED) { tasks.delete(t.id); continue }
        val ics = t.conflictIcs ?: t.ics
        val f = TaskFields.of(ics, zone)
        val n = t.copy(ics = ics, href = null, etag = null, baseIcs = null, conflictIcs = null, conflictFields = null, state = TaskState.SYNCED)
        tasks.update(if (f != null) n.with(f) else n)
    }
}
