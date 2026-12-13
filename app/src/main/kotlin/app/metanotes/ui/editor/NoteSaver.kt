package app.metanotes.ui.editor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SaveStatus { SAVED, PENDING, FAILED }

/**
 * Saves the text [delayMs] after typing stops, and at once on [saveNow] (leaving the note, app going to the
 * background). Saves never overlap and always run in the order the text was typed; the newest text wins.
 */
class NoteSaver(
    private val scope: CoroutineScope,
    private val delayMs: Long = 1000,
    private val save: suspend (String) -> Unit,
) {
    private val lock = Any()
    private val mutex = Mutex()
    private var pending: String? = null
    private var timer: Job? = null
    private val _status = MutableStateFlow(SaveStatus.SAVED)
    val status: StateFlow<SaveStatus> = _status

    fun changed(text: String) {
        synchronized(lock) { pending = text }
        _status.value = SaveStatus.PENDING
        timer?.cancel()
        timer = scope.launch {
            delay(delayMs)
            flush()
        }
    }

    /** Saves the newest text now, in [inScope] (one that outlives the screen when leaving). */
    fun saveNow(inScope: CoroutineScope): Job {
        timer?.cancel()
        return inScope.launch { flush() }
    }

    /** Saves whatever is waiting; returns when it is written. */
    suspend fun flush() = mutex.withLock {
        val text = synchronized(lock) { pending.also { pending = null } } ?: return@withLock
        try {
            save(text)
            if (synchronized(lock) { pending == null }) _status.value = SaveStatus.SAVED
        } catch (e: Exception) {
            // Not written (or not known to be): keep it for the next save unless newer text is waiting.
            synchronized(lock) { if (pending == null) pending = text }
            if (e is kotlinx.coroutines.CancellationException) throw e
            _status.value = SaveStatus.FAILED
        }
    }
}
