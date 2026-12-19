package app.metanotes.tasks

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The subtask being typed into a line that adds subtasks. It is made at the first letter, follows every change of
 * the line, and goes again when the line is emptied: an empty subtask is never kept. [K] tells [ops] which subtask
 * it is (a new task's UID, or a place among a draft's subtasks). What [ops] do runs on [scope], one at a time and in
 * the order typed, so it finishes even when the screen closes.
 */
class SubtaskTyping<K : Any>(private val scope: CoroutineScope, private val ops: Ops<K>) {
    interface Ops<K> {
        /** The key of the next subtask, at once. */
        fun key(): K

        /** Makes the subtask [key] called [title]. */
        suspend fun add(key: K, title: String)

        suspend fun rename(key: K, title: String)

        /** The line was emptied: the subtask goes as if it had never been made. */
        suspend fun remove(key: K)
    }

    private val _text = MutableStateFlow("")
    private val _key = MutableStateFlow<K?>(null)
    private val _round = MutableStateFlow(0)

    /** What the line says. */
    val text: StateFlow<String> = _text.asStateFlow()

    /** The subtask the line is writing, once it has a letter. The screens show it in the line, not in the list. */
    val key: StateFlow<K?> = _key.asStateFlow()

    /** Goes up each time the line is emptied for the next subtask ([next]), so it can take the keyboard again. */
    val round: StateFlow<Int> = _round.asStateFlow()

    // The lock lets them in in the order they asked; each asks at once, before the next change can.
    private val lock = Mutex()

    private fun later(job: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { lock.withLock { job() } }
    }

    /** The line changed to [new]. */
    fun type(new: String) {
        _text.value = new
        val key = _key.value
        val title = new.trim()
        when {
            title.isEmpty() && key != null -> {
                _key.value = null
                later { ops.remove(key) }
            }
            title.isEmpty() -> Unit
            key == null -> {
                val k = ops.key()
                _key.value = k
                later { ops.add(k, title) }
            }
            else -> later { ops.rename(key, title) }
        }
    }

    /** This subtask is written: it takes its place in the list, and the line is empty for the next one. */
    fun next() {
        finish()
        _round.value++
    }

    /** The line is left: what it wrote stays as it is. */
    fun finish() {
        _key.value = null
        _text.value = ""
    }
}
