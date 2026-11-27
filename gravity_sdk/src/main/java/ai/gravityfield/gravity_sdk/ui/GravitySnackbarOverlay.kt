package ai.gravityfield.gravity_sdk.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal class GravitySnackbarOverlayState {
    var isDismissed by mutableStateOf(false)
        private set
    internal var isCancelled by mutableStateOf(false)
        private set
    private val removed = CompletableDeferred<Unit>()

    fun dismiss() { isDismissed = true }
    internal fun removed() { removed.complete(Unit) }
    internal fun cancel() { isCancelled = true; dismiss(); removed() }
    internal suspend fun awaitRemoval() { removed.await() }
}

/** Completes after exit; cancellation removes the content without waiting for an animation. */
internal suspend fun GravitySnackbarOverlayState.awaitDismissed() {
    try {
        awaitRemoval()
    } catch (cancelled: CancellationException) {
        cancel()
        throw cancelled
    }
}

// Flutter Curves.easeOut, and its time-reversed curve when dismissing.
private val enterEasing = CubicBezierEasing(0f, 0f, 0.58f, 1f)
private val exitEasing = CubicBezierEasing(0.42f, 0f, 1f, 1f)

@Composable
internal fun GravitySnackbarOverlay(
    state: GravitySnackbarOverlayState,
    topOffsetPx: () -> Int,
    onSwipeDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (state.isCancelled) return
    val transition = remember(state) { MutableTransitionState(false) }
    transition.targetState = !state.isDismissed
    val swipeDismiss by rememberUpdatedState(onSwipeDismiss)
    DisposableEffect(state) { onDispose { state.removed() } }
    LaunchedEffect(state, transition) {
        snapshotFlow { state.isDismissed && transition.isIdle && !transition.currentState }
            .first { it }
        state.removed()
    }

    // Only the content has pointer input: the rest of the decor overlay remains touch-through.
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visibleState = transition,
            modifier = Modifier.align(Alignment.TopCenter)
                .offset { IntOffset(0, topOffsetPx().coerceAtLeast(0)) }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp, vertical = 0.dp).padding(top = 8.dp)
                .fillMaxWidth(),
            enter = slideInVertically(tween(300, easing = enterEasing)) { -it } +
                fadeIn(tween(300, easing = LinearEasing)),
            exit = slideOutVertically(tween(300, easing = exitEasing)) { -it } +
                fadeOut(tween(300, easing = LinearEasing)),
        ) {
            Box(Modifier.fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .pointerInput(state) {
                    val velocity = VelocityTracker()
                    detectVerticalDragGestures(
                        onDragStart = { velocity.resetTracking() },
                        onDragCancel = { velocity.resetTracking() },
                        onDragEnd = {
                            if (!state.isDismissed && velocity.calculateVelocity().y < -100.dp.toPx()) swipeDismiss()
                        },
                        onVerticalDrag = { change, _ ->
                            velocity.addPosition(change.previousUptimeMillis, change.previousPosition)
                            velocity.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                        },
                    )
                },
            ) { content() }
        }
    }
}
