package app.metanotes.tasks

import app.metanotes.data.OverdueTasks

/**
 * Settings → Overdue tasks → Summary notification: whether the quiet "5 tasks due today or overdue" notification
 * shows (PC-tested; [OverdueSummary] posts it). It counts what the Tasks tab's badge counts.
 *
 * Swiped away, it stays away that day while the number doesn't go up: ticking tasks doesn't bring it back, a task
 * that becomes due does, and so does the next day.
 */
object OverdueRules {
    /** Swiped away while it said [count], on [day] (days since 1970, the phone's calendar). */
    data class Swiped(val count: Int, val day: Long) {
        override fun toString() = "$count:$day"

        companion object {
            fun parse(s: String): Swiped? {
                val (c, d) = s.split(':').takeIf { it.size == 2 } ?: return null
                return Swiped(c.toIntOrNull() ?: return null, d.toLongOrNull() ?: return null)
            }
        }
    }

    /** [show]: the notification shows; [swiped]: what to remember of a swipe from now on. */
    data class Summary(val show: Boolean, val swiped: Swiped?)

    fun summary(choice: OverdueTasks, count: Int, today: Long, swiped: Swiped?): Summary = when {
        choice != OverdueTasks.SUMMARY || count <= 0 -> Summary(false, null)
        swiped == null || swiped.day != today || count > swiped.count -> Summary(true, null)
        // Fewer since the swipe: one more coming due later counts as new.
        else -> Summary(false, Swiped(minOf(count, swiped.count), today))
    }
}
