package ai.gravityfield.gravity_sdk.ui

import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner

/** Eligibility can return after the final frame, so resume/focus/window events must reprobe. */
internal fun observeInlineEligibility(view: View, onEligible: () -> Unit): () -> Unit {
    val owner = view.findViewTreeLifecycleOwner()
    val lifecycle = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) onEligible()
    }
    val observer = view.viewTreeObserver
    val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (focused) onEligible() }
    val removeVisibility = if (Build.VERSION.SDK_INT >= 34) observeWindowVisibility(observer, onEligible) else null
    observer.addOnWindowFocusChangeListener(focus)
    owner?.lifecycle?.addObserver(lifecycle)
    return {
        owner?.lifecycle?.removeObserver(lifecycle)
        if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focus)
        removeVisibility?.invoke()
    }
}

@RequiresApi(34)
private fun observeWindowVisibility(observer: ViewTreeObserver, onEligible: () -> Unit): () -> Unit {
    val listener = ViewTreeObserver.OnWindowVisibilityChangeListener { visibility ->
        if (visibility == View.VISIBLE) onEligible()
    }
    observer.addOnWindowVisibilityChangeListener(listener)
    return { if (observer.isAlive) observer.removeOnWindowVisibilityChangeListener(listener) }
}
