package app.metanotes.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith

/**
 * How screens come and go: the new screen slides in over the old one, and Back slides it out again. Both screens
 * stay solid (the library's own change is a slow cross-fade, where the texts of two screens show through each
 * other). The back gesture moves the same slide with the finger.
 */
internal object ScreenMotion {
    private const val MILLIS = 300

    /** The screen underneath moves this part of the way, so the two look like a stack. */
    private const val UNDER = 4

    private fun <T> spec(easing: Easing = FastOutSlowInEasing) = tween<T>(MILLIS, easing = easing)

    /** Starts at full speed, as the tap should be answered at once. */
    fun forward(scope: AnimatedContentTransitionScope<*>): ContentTransform = with(scope) {
        slideIntoContainer(SlideDirection.Start, spec(LinearOutSlowInEasing)) togetherWith
            slideOutOfContainer(SlideDirection.Start, spec(LinearOutSlowInEasing)) { it / UNDER }
    }

    fun back(scope: AnimatedContentTransitionScope<*>): ContentTransform = with(scope) {
        slideIntoContainer(SlideDirection.End, spec()) { it / UNDER } togetherWith slideOutOfContainer(SlideDirection.End, spec())
    }
}
