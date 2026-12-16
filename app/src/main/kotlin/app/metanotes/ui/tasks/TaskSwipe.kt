package app.metanotes.ui.tasks

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a swipe on a task can do. [distance]: how far the finger must go, as a part of the row's width. */
enum class SwipeAction(val distance: Float) {
    /** Completes an open task, opens a completed one again. */
    TOGGLE_DONE(0.3f),

    /** Far on purpose, so it doesn't happen by accident. */
    DELETE(0.6f),
}

/** Which action each direction has. One place, so a setting can choose them later. */
data class TaskSwipes(val toRight: SwipeAction? = SwipeAction.TOGGLE_DONE, val toLeft: SwipeAction? = SwipeAction.DELETE) {
    /** The action of the side the row is moved to (by [offset] pixels, to the right when positive). */
    fun side(offset: Float): SwipeAction? = if (offset > 0) toRight else if (offset < 0) toLeft else null

    /**
     * What happens when the finger lets go at [offset] of a row [width] wide: null when it wasn't far enough. Only
     * the distance counts, never the speed: a quick flick must not delete.
     */
    fun at(offset: Float, width: Int): SwipeAction? = side(offset)?.takeIf { width > 0 && abs(offset) >= it.distance * width }

    /** How far the row may follow the finger: not at all towards a side without an action. */
    fun limit(offset: Float, width: Int): Float =
        offset.coerceIn(if (toLeft == null) 0f else -width.toFloat(), if (toRight == null) 0f else width.toFloat())
}

/**
 * Makes a task's row swipeable: behind it appears what letting go would do, and it takes its full colour (with a
 * short vibration) once the finger is far enough. Knows nothing of the row's look, so any row can go inside.
 */
@Composable
fun SwipeableTask(
    done: Boolean,
    enabled: Boolean,
    onAction: (SwipeAction) -> Unit,
    modifier: Modifier = Modifier,
    swipes: TaskSwipes = TaskSwipes(),
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val offset = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(0) }
    val armed by remember(swipes) { derivedStateOf { swipes.at(offset.value, width) } }
    val side by remember(swipes) { derivedStateOf { swipes.side(offset.value) } }
    val act by rememberUpdatedState(onAction)
    val drag = rememberDraggableState { delta ->
        val before = armed
        val to = swipes.limit(offset.value + delta, width)
        if (swipes.at(to, width) != before) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
        // At once, so several moves within one frame add up.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { offset.snapTo(to) }
    }
    Box(
        modifier
            .onSizeChanged { width = it.width }
            .draggable(
                drag,
                Orientation.Horizontal,
                enabled = enabled,
                onDragStopped = {
                    val action = swipes.at(offset.value, width)
                    if (action == SwipeAction.DELETE) {
                        offset.animateTo(if (offset.value < 0) -width.toFloat() else width.toFloat())
                        act(action)
                        // The row goes from the list now, which ends this. Still here (nothing was deleted): back.
                        delay(1_000)
                        offset.animateTo(0f)
                    } else {
                        if (action != null) act(action)
                        offset.animateTo(0f)
                    }
                },
            ),
    ) {
        side?.let { Behind(it, done, toRight = offset.value > 0, armed = armed != null, Modifier.matchParentSize()) }
        Box(Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }) { content() }
    }
}

/** The coloured band behind a swiped row: the action's icon and name at the side that opens. */
@Composable
private fun Behind(action: SwipeAction, done: Boolean, toRight: Boolean, armed: Boolean, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val delete = action == SwipeAction.DELETE
    val back = if (delete) { if (armed) c.error else c.errorContainer } else { if (armed) c.primary else c.primaryContainer }
    val front = if (delete) { if (armed) c.onError else c.onErrorContainer } else { if (armed) c.onPrimary else c.onPrimaryContainer }
    val label = stringResource(if (delete) R.string.delete else if (done) R.string.swipe_reopen else R.string.swipe_complete)
    Box(modifier.background(back).padding(horizontal = 20.dp), contentAlignment = if (toRight) Alignment.CenterStart else Alignment.CenterEnd) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(painterResource(if (delete) R.drawable.ic_delete else R.drawable.ic_check_circle), null, Modifier.size(22.dp), tint = front)
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = front, maxLines = 1)
        }
    }
}
