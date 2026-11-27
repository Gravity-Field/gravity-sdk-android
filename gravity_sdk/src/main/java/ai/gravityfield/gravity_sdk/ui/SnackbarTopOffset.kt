package ai.gravityfield.gravity_sdk.ui

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.Toolbar
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.platform.ComposeView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.bottomappbar.BottomAppBar

internal const val GRAVITY_OVERLAY_TAG = "ai.gravityfield.gravity_sdk.overlay"

/** Bottom of the first visible app bar, in window coordinates, before the 8 dp gap. */
internal fun snackbarTopOffsetPx(activity: Activity, decorView: ViewGroup, statusBarTopPx: Int): Int {
    val statusBarTop = statusBarTopPx.coerceAtLeast(0)
    val windowLocation = IntArray(2)
    decorView.getLocationInWindow(windowLocation)
    val windowHeight = decorView.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
    val windowMidpoint = windowLocation[1] + windowHeight / 2
    val actionBar = (activity as? AppCompatActivity)?.supportActionBar
    val showing = actionBar?.isShowing ?: activity.actionBar?.isShowing
    val nativeBarId = activity.resources.getIdentifier("action_bar", "id", "android")
    val bar = activity.findViewById<View>(androidx.appcompat.R.id.action_bar)
        ?: nativeBarId.takeIf { it != 0 }?.let { activity.findViewById<View>(it) }

    fun bottom(view: View): Int? {
        if (!view.isShown || view.height <= 0 || view is BottomAppBar) return null
        val location = IntArray(2)
        view.getLocationInWindow(location)
        if (location[1] >= windowMidpoint) return null
        return (location[1] + view.height).coerceAtLeast(statusBarTop)
    }

    if (showing == true && bar != null) bottom(bar)?.let { return it }
    val pending = ArrayDeque<View>()
    pending.add(decorView)
    while (pending.isNotEmpty()) {
        val view = pending.removeFirst()
        if (!view.isShown || (view === bar && showing == false)) continue
        if (view is ComposeView && view.tag == GRAVITY_OVERLAY_TAG) continue
        if (view is Toolbar || view is androidx.appcompat.widget.Toolbar || view is AppBarLayout) {
            bottom(view)?.let { return it }
        }
        if (view is ViewGroup) repeat(view.childCount) { pending.add(view.getChildAt(it)) }
    }
    return statusBarTop
}
