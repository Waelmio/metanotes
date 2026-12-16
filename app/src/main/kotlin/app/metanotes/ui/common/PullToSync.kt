package app.metanotes.ui.common

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.di.ApplicationScope
import app.metanotes.sync.SyncFailure
import app.metanotes.sync.SyncResult
import app.metanotes.sync.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class PullToSyncViewModel @Inject constructor(
    private val scheduler: SyncScheduler,
    @param:ApplicationScope private val scope: CoroutineScope,
) : ViewModel() {
    /** A pull is being answered (a sync that runs by itself turns no circle). */
    val refreshing = MutableStateFlow(false)

    /** Why the sync that was pulled for failed; cleared once shown. */
    val failed = MutableStateFlow<SyncFailure?>(null)

    fun pull() {
        if (!refreshing.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                val sync = async { scheduler.refresh() }
                delay(500) // also when there was nothing new: a circle that only flashes looks broken
                (sync.await() as? SyncResult.Failed)?.let { failed.value = it.reason }
            } finally {
                refreshing.value = false
            }
        }
    }
}

/**
 * Pulling down at the top of [content] syncs, with the standard circle. [enabled]: not for notes kept on this
 * phone only, there is nothing to fetch. The content must scroll; wrap what doesn't in [FillAndScroll].
 */
@Composable
fun PullToSync(enabled: Boolean, modifier: Modifier = Modifier, vm: PullToSyncViewModel = hiltViewModel(), content: @Composable () -> Unit) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val failed by vm.failed.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val text = failed?.let { stringResource(R.string.sync_failed, failureText(it)) }
    LaunchedEffect(failed) {
        if (text != null && vm.failed.compareAndSet(failed, null)) Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }
    PullToRefreshBox(refreshing, onRefresh = vm::pull, modifier) { content() }
}

/** Fills the place and can be pulled: for messages such as "No notes yet". */
@Composable
fun FillAndScroll(content: @Composable () -> Unit) {
    BoxWithConstraints {
        val height = maxHeight
        Box(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(height)) { content() }
        }
    }
}
