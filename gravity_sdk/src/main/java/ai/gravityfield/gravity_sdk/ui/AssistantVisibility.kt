package ai.gravityfield.gravity_sdk.ui

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * Calls [onShown] once per [key] when any part of the element is on screen: not clipped away by
 * its parents, in a shown window of a resumed host.
 */
internal fun Modifier.onShown(key: Any, onShown: () -> Unit): Modifier = composed {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentOnShown by rememberUpdatedState(onShown)
    val reported = remember(key) { BooleanArray(1) }
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }

    fun check() {
        if (reported[0]) return
        val layout = coordinates[0]?.takeIf { it.isAttached } ?: return
        if (!view.isShown || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val bounds = layout.boundsInWindow()
        if (bounds.width <= 0f || bounds.height <= 0f) return
        reported[0] = true
        currentOnShown()
    }

    DisposableEffect(lifecycle, key) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) check()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    onGloballyPositioned {
        coordinates[0] = it
        check()
    }
}
