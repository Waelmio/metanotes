package app.metanotes.tasks

import app.metanotes.data.OverdueTasks
import app.metanotes.tasks.OverdueRules.Summary
import app.metanotes.tasks.OverdueRules.Swiped
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Settings → Overdue tasks: the choice from what was saved, and when the summary notification shows. */
class OverdueRulesTest {
    private val today = 20_000L

    @Test
    fun theOldSwitchDecidesUntilAChoiceIsMade() {
        // Never touched, or on: "Keep reminding". Turned off: "Remind once".
        assertEquals(OverdueTasks.KEEP_REMINDING, OverdueTasks.fromSaved(null, null))
        assertEquals(OverdueTasks.KEEP_REMINDING, OverdueTasks.fromSaved(null, true))
        assertEquals(OverdueTasks.REMIND_ONCE, OverdueTasks.fromSaved(null, false))
        // A choice made since wins, whatever the old switch said.
        assertEquals(OverdueTasks.SUMMARY, OverdueTasks.fromSaved("SUMMARY", false))
        assertEquals(OverdueTasks.KEEP_REMINDING, OverdueTasks.fromSaved("KEEP_REMINDING", false))
        assertEquals(OverdueTasks.REMIND_ONCE, OverdueTasks.fromSaved("REMIND_ONCE", true))
        // Something unknown (a later version's choice): as if nothing was chosen.
        assertEquals(OverdueTasks.KEEP_REMINDING, OverdueTasks.fromSaved("LOUDER", null))
    }

    @Test
    fun showsOnlyWithTheSummaryChosenAndSomethingDue() {
        assertEquals(Summary(true, null), OverdueRules.summary(OverdueTasks.SUMMARY, 5, today, null))
        assertEquals(Summary(false, null), OverdueRules.summary(OverdueTasks.SUMMARY, 0, today, null))
        assertEquals(Summary(false, null), OverdueRules.summary(OverdueTasks.KEEP_REMINDING, 5, today, null))
        assertEquals(Summary(false, null), OverdueRules.summary(OverdueTasks.REMIND_ONCE, 5, today, null))
    }

    @Test
    fun swipedAwayItComesBackWithMoreOrTheNextDay() {
        val swiped = Swiped(5, today)
        // The same number, or fewer (tasks ticked): stays away.
        assertEquals(Summary(false, swiped), OverdueRules.summary(OverdueTasks.SUMMARY, 5, today, swiped))
        assertEquals(Summary(false, Swiped(3, today)), OverdueRules.summary(OverdueTasks.SUMMARY, 3, today, swiped))
        // One more due: back, and the swipe is forgotten.
        assertEquals(Summary(true, null), OverdueRules.summary(OverdueTasks.SUMMARY, 6, today, swiped))
        // Down to 3, then one comes due: that one is new, so it shows, though fewer than when swiped.
        assertEquals(Summary(true, null), OverdueRules.summary(OverdueTasks.SUMMARY, 4, today, Swiped(3, today)))
        // The next day: back with the same number.
        assertEquals(Summary(true, null), OverdueRules.summary(OverdueTasks.SUMMARY, 5, today + 1, swiped))
        // Nothing due any more: the swipe is forgotten, so the next one due shows.
        assertEquals(Summary(false, null), OverdueRules.summary(OverdueTasks.SUMMARY, 0, today, swiped))
        // Another choice: forgotten too.
        assertEquals(Summary(false, null), OverdueRules.summary(OverdueTasks.KEEP_REMINDING, 5, today, swiped))
    }

    @Test
    fun aSwipeIsSavedAsText() {
        assertEquals(Swiped(5, today), Swiped.parse(Swiped(5, today).toString()))
        assertNull(Swiped.parse("5"))
        assertNull(Swiped.parse("five:20000"))
    }
}
