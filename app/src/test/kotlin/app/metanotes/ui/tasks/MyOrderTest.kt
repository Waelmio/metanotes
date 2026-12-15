package app.metanotes.ui.tasks

import app.metanotes.data.db.TaskRow
import app.metanotes.data.db.TaskState
import java.time.Instant
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MyOrderTest {
    private var nextId = 1L

    private fun row(summary: String, order: Long? = null, created: String? = null, parent: String? = null, done: Boolean = false) = TaskRow(
        id = nextId++, listId = 1, uid = summary, summary = summary, done = done, completedAt = null, priority = 0, dueDay = null, dueMinute = null,
        dueAt = null, tags = "", parentUid = parent, sortOrder = order, hideSubtasks = false, repeats = false, hasAlarms = false,
        state = TaskState.SYNCED, inConflict = false, modified = 0, hasNotes = false, createdAt = created?.let { Instant.parse(it).toEpochMilli() },
    )

    private fun names(v: List<TaskItem>) = v.map { it.row.summary }

    /** The level after writing the positions, read again in My order. */
    private fun after(level: List<TaskRow>, moved: Long): Pair<List<String>, Int> {
        val p = MyOrder.positions(level, moved)
        return level.map { r -> p[r.id]?.let { r.copy(sortOrder = it) } ?: r }.shuffled(Random(1)).sortedWith(MyOrder.order).map { it.summary } to p.size
    }

    @Test fun tasksNeverMovedSitByCreationTime() {
        assertEquals(0, MyOrder.position(row("x", created = "2001-01-01T00:00:00Z")))
        assertEquals(86_400, MyOrder.position(row("x", created = "2001-01-02T00:00:00Z")))
        assertEquals(5, MyOrder.position(row("x", order = 5, created = "2026-12-03T09:00:00Z")))
        assertEquals(0, MyOrder.position(row("x")))
        val rows = listOf(row("new", created = "2026-12-05T09:00:00Z"), row("old", created = "2026-12-01T09:00:00Z"), row("moved first", order = 3))
        assertEquals(listOf("moved first", "old", "new"), names(TaskViews.listView(rows, 1, MyOrder.order).open))
    }

    @Test fun onlyTheMovedTaskChangesWhenThereIsRoom() {
        val a = row("a", 100); val b = row("b", 200); val c = row("c", 300)
        assertEquals(mapOf(c.id to 150L), MyOrder.positions(listOf(a, c, b), c.id))
        assertEquals(mapOf(c.id to 99L), MyOrder.positions(listOf(c, a, b), c.id))
        assertEquals(mapOf(a.id to 301L), MyOrder.positions(listOf(b, c, a), a.id))
        assertEquals(emptyMap<Long, Long>(), MyOrder.positions(listOf(a), a.id))
    }

    @Test fun withoutRoomTheNextOnesArePushedJustFarEnough() {
        // Made in the same second (imported, or made by a script): all have the same position.
        val same = List(5) { row("t$it", 7) }
        val wanted = listOf(same[0], same[4], same[1], same[2], same[3])
        assertEquals(listOf("t0", "t4", "t1", "t2", "t3") to 4, after(wanted, same[4].id))
        // The push stops at the first one with room.
        val d = listOf(row("a", 1), row("m", 50), row("b", 2), row("c", 3), row("far", 40), row("z", 41))
        assertEquals(mapOf(d[1].id to 2L, d[2].id to 3L, d[3].id to 4L), MyOrder.positions(d, d[1].id))
    }

    @Test fun anyMoveReadsBackAsDragged() {
        val rnd = Random(42)
        repeat(500) {
            val level = List(rnd.nextInt(2, 9)) { i -> row("t$i", if (rnd.nextInt(4) == 0) null else rnd.nextLong(-3, 6), created = "2001-01-01T00:00:0${rnd.nextInt(6)}Z") }
                .sortedWith(MyOrder.order).toMutableList()
            val m = level.removeAt(rnd.nextInt(level.size))
            level.add(rnd.nextInt(level.size + 1), m)
            assertEquals(level.map { it.summary }, after(level, m.id).first)
        }
    }

    @Test fun draggingKeepsToTheLevelAndTakesSubtasksAlong() {
        val rows = listOf(
            row("A", 1), row("A1", 1, parent = "A"), row("A2", 2, parent = "A"), row("A done", 0, parent = "A", done = true),
            row("B", 2), row("B1", 1, parent = "B"), row("C", 3),
        )
        val open = TaskViews.listView(rows, 1, MyOrder.order).open
        assertEquals(listOf("A", "A1", "A2", "A done", "B", "B1", "C"), names(open))
        fun id(s: String) = rows.first { it.summary == s }.id
        assertEquals(listOf("A", "B", "C"), names(MyOrder.level(open, id("B"))))
        assertEquals(listOf("A1", "A2"), names(MyOrder.level(open, id("A2"))))
        assertTrue(MyOrder.level(open, id("A done")).isEmpty())
        val ids = listOf(id("B"), id("A"), id("C"))
        assertEquals(listOf("B", "A", "C"), names(MyOrder.arranged(open, ids, collapsed = true)))
        assertEquals(listOf("B", "B1", "A", "A1", "A2", "A done", "C"), names(MyOrder.arranged(open, ids, collapsed = false)))
        assertEquals(listOf("A", "A2", "A1", "A done", "B", "B1", "C"), names(MyOrder.arranged(open, listOf(id("A2"), id("A1")), collapsed = true)))
        // One that arrived while dragging isn't lost from the screen.
        assertEquals(listOf("C", "A", "B"), names(MyOrder.arranged(open, listOf(id("C"), id("A")), collapsed = true)))
    }
}
