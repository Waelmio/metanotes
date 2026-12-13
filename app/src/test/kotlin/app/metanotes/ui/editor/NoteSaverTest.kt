package app.metanotes.ui.editor

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NoteSaverTest {
    @Test
    fun savesOnceAfterTypingStops() = runTest {
        val saved = mutableListOf<String>()
        val s = NoteSaver(backgroundScope, 1000) { saved.add(it) }
        s.changed("a"); advanceTimeBy(500)
        s.changed("ab"); advanceTimeBy(500)
        s.changed("abc"); advanceTimeBy(999); runCurrent()
        assertEquals(emptyList<String>(), saved)
        assertEquals(SaveStatus.PENDING, s.status.value)
        advanceTimeBy(2); runCurrent()
        assertEquals(listOf("abc"), saved)
        assertEquals(SaveStatus.SAVED, s.status.value)
    }

    @Test
    fun saveNowWritesAtOnceAndOnlyOnce() = runTest {
        val saved = mutableListOf<String>()
        val s = NoteSaver(backgroundScope, 1000) { saved.add(it) }
        s.changed("x")
        s.saveNow(this).join()
        assertEquals(listOf("x"), saved)
        advanceTimeBy(5000); runCurrent()
        assertEquals(listOf("x"), saved)
    }

    @Test
    fun failedSaveIsRetriedWithTheNewestText() = runTest {
        val saved = mutableListOf<String>()
        var fail = true
        val s = NoteSaver(backgroundScope, 1000) { if (fail) error("disk full") else saved.add(it) }
        s.changed("one")
        s.flush()
        assertEquals(SaveStatus.FAILED, s.status.value)
        fail = false
        s.flush()
        assertEquals(listOf("one"), saved)
        assertEquals(SaveStatus.SAVED, s.status.value)
    }

    @Test
    fun nothingWaitingMeansNoSave() = runTest {
        var count = 0
        val s = NoteSaver(backgroundScope, 1000) { count++ }
        s.flush()
        assertEquals(0, count)
    }
}
