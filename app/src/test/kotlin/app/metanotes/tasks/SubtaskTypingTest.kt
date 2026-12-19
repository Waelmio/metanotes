package app.metanotes.tasks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtaskTypingTest {
    /** Subtasks by key, as the ops left them, and what was done in which order. */
    private class Fake(var slow: CompletableDeferred<Unit>? = null) : SubtaskTyping.Ops<Int> {
        val subtasks = linkedMapOf<Int, String>()
        val done = mutableListOf<String>()
        private var next = 1
        override fun key() = next++
        override suspend fun add(key: Int, title: String) {
            slow?.await()
            subtasks[key] = title
            done += "add $key $title"
        }
        override suspend fun rename(key: Int, title: String) {
            subtasks[key] = title
            done += "rename $key $title"
        }
        override suspend fun remove(key: Int) {
            subtasks.remove(key)
            done += "remove $key"
        }
    }

    private fun TestScope.typer(f: Fake) = SubtaskTyping(TestScope(UnconfinedTestDispatcher(testScheduler)), f)

    @Test fun theSubtaskIsThereAtTheFirstLetterAndFollowsTheLine() = runTest {
        val f = Fake()
        val t = typer(f)
        t.type("B")
        assertEquals(mapOf(1 to "B"), f.subtasks)
        assertEquals(1, t.key.value)
        t.type("Bu")
        t.type("Buy pads ")
        assertEquals(mapOf(1 to "Buy pads"), f.subtasks)
        assertEquals("Buy pads ", t.text.value)
    }

    @Test fun anEmptiedLineKeepsNothing() = runTest {
        val f = Fake()
        val t = typer(f)
        t.type("   ")
        assertEquals(emptyList<String>(), f.done)
        t.type("ab")
        t.type("a")
        t.type("")
        assertEquals(emptyMap<Int, String>(), f.subtasks)
        assertNull(t.key.value)
        // Typing again makes a new one.
        t.type("c")
        assertEquals(mapOf(2 to "c"), f.subtasks)
    }

    @Test fun nextLeavesTheSubtaskAndEmptiesTheLine() = runTest {
        val f = Fake()
        val t = typer(f)
        t.type("one")
        t.next()
        assertEquals("", t.text.value)
        assertNull(t.key.value)
        assertEquals(1, t.round.value)
        t.type("two")
        t.finish()
        assertEquals(mapOf(1 to "one", 2 to "two"), f.subtasks)
        assertEquals(1, t.round.value)
    }

    @Test fun changesWaitForTheSubtaskToBeMade() = runTest {
        val slow = CompletableDeferred<Unit>()
        val f = Fake(slow)
        val t = typer(f)
        t.type("a")
        t.type("ab")
        t.type("")
        assertEquals(emptyList<String>(), f.done)
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("add 1 a", "rename 1 ab", "remove 1"), f.done)
        assertEquals(emptyMap<Int, String>(), f.subtasks)
    }
}
