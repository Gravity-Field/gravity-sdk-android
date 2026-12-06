package ai.gravityfield.gravity_sdk.ui

import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.window.DialogWindowProvider

/** SDK windows resize independently of the host Activity's soft-input/decor policy. */
@Composable internal fun FormWindow(enabled: Boolean = true, content: @Composable () -> Unit) {
    val view = LocalView.current
    val density = LocalDensity.current
    var visibleHeight by remember(view, enabled) { mutableStateOf<Int?>(null) }
    DisposableEffect(view, enabled) {
        val frame = android.graphics.Rect()
        val origin = IntArray(2)
        val observer = view.viewTreeObserver
        val check = android.view.ViewTreeObserver.OnPreDrawListener {
            val insets = ViewCompat.getRootWindowInsets(view)
            view.getWindowVisibleDisplayFrame(frame)
            view.getLocationOnScreen(origin)
            visibleHeight = if (enabled && frame.height() > 0) FormWindowPolicy.visibleHeight(
                insets?.isVisible(WindowInsetsCompat.Type.ime()) == true,
                insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0,
                frame.bottom, origin[1],
            ) else null
            true
        }
        if (enabled) observer.addOnPreDrawListener(check)
        onDispose { if (enabled && observer.isAlive) observer.removeOnPreDrawListener(check) }
    }
    DisposableEffect(view,enabled) {
        val window = (view.parent as? DialogWindowProvider)?.window
        val restore = if(enabled) FormWindowPolicy.resize(window) else ({})
        onDispose {
            if(enabled) (view.context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(view.windowToken,0)
            restore()
        }
    }
    // Some fullscreen dialogs expose IME visibility but a zero height. Cap the viewport
    // using its real visible display frame; a cap is safe for nested FormWindow wrappers.
    Box(if(enabled) Modifier.heightIn(max = visibleHeight?.let { with(density) { it.toDp() } } ?: Dp.Infinity).imePadding() else Modifier) { content() }
}

internal object FormWindowPolicy {
    fun visibleHeight(imeVisible: Boolean, imeBottom: Int, visibleBottom: Int, viewTop: Int): Int? =
        if (imeVisible && imeBottom == 0) (visibleBottom - viewTop).coerceAtLeast(0) else null

    fun resize(window: android.view.Window?): () -> Unit {
        val previous=window?.attributes?.softInputMode
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        return { if(previous != null) window.setSoftInputMode(previous) }
    }
}
