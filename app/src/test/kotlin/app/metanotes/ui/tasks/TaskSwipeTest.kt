package app.metanotes.ui.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskSwipeTest {
    private val swipes = TaskSwipes()
    private val width = 1000

    @Test
    fun toTheRightCompletesAfterAThird() {
        assertNull(swipes.at(0f, width))
        assertNull(swipes.at(299f, width))
        assertEquals(SwipeAction.TOGGLE_DONE, swipes.at(300f, width))
        assertEquals(SwipeAction.TOGGLE_DONE, swipes.at(1000f, width))
    }

    @Test
    fun toTheLeftDeletesOnlyWhenVeryFar() {
        assertNull(swipes.at(-300f, width))
        assertNull(swipes.at(-599f, width))
        assertEquals(SwipeAction.DELETE, swipes.at(-600f, width))
        assertEquals("what it would do is shown from the start", SwipeAction.DELETE, swipes.side(-1f))
    }

    @Test
    fun aSideWithoutAnActionDoesNotMove() {
        val s = TaskSwipes(toRight = null, toLeft = SwipeAction.TOGGLE_DONE)
        assertEquals(0f, s.limit(200f, width), 0f)
        assertEquals(-200f, s.limit(-200f, width), 0f)
        assertEquals(-1000f, s.limit(-5000f, width), 0f)
        assertNull(s.at(900f, width))
        assertEquals(SwipeAction.TOGGLE_DONE, s.at(-300f, width))
    }

    @Test
    fun beforeTheRowHasASizeNothingHappens() {
        assertNull(swipes.at(-50f, 0))
    }

    @Test fun theRowSlowsDownPast40PercentExceptTowardsDelete() {
        val s = TaskSwipes()
        assertEquals(300f, s.drawn(300f, 1000), 0.01f)
        assertEquals(400f + 0.35f * 200f, s.drawn(600f, 1000), 0.01f)
        assertEquals(-800f, s.drawn(-800f, 1000), 0.01f)
        assertEquals(0f, s.drawn(0f, 0), 0.01f)
    }
}
