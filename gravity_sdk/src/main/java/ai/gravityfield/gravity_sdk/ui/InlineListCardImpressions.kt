package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions
import android.view.View
import android.view.Choreographer
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView

/** Flutter timing: first mounted frame; >=50% of the full card, without a dwell timer. */
@Composable
internal fun InlineListCardImpressions(
    load: InlineListImpressions,
    card: String,
    onImpression: () -> Unit,
    onVisible: () -> Unit,
    canNotify: () -> Boolean = { true },
    batchVisibility: Boolean = false,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val impression by rememberUpdatedState(onImpression)
    val visible by rememberUpdatedState(onVisible)
    val currentCanNotify by rememberUpdatedState(canNotify)
    DisposableEffect(view, load, card, batchVisibility) {
        var disposed = false
        var framed = false
        val visibilityToken = Any()
        fun probeVisibility() {
            if (disposed || !framed || !view.isAttachedToWindow || !currentCanNotify()) return
            val layout = coordinates[0]?.takeIf { it.isAttached } ?: return
            if (!view.isShown) return
            val clip = android.graphics.Rect()
            if (!view.getLocalVisibleRect(clip)) return
            val offset = IntArray(2)
            view.getLocationInWindow(offset)
            val viewport = Rect((clip.left + offset[0]).toFloat(), (clip.top + offset[1]).toFloat(),
                (clip.right + offset[0]).toFloat(), (clip.bottom + offset[1]).toFloat())
            // boundsInWindow includes clipping by Compose ancestors; size is the unclipped card.
            val intersection = layout.boundsInWindow().intersect(viewport)
            val area = layout.size.width.toDouble() * layout.size.height
            val fraction = if (area > 0) intersection.width.coerceAtLeast(0f) * intersection.height.coerceAtLeast(0f) / area else 0.0
            if (load.visible(card, fraction)) visible()
        }
        fun probe() {
            if (disposed || !framed || !view.isAttachedToWindow || !currentCanNotify()) return
            if (load.frame(card)) impression()
            if (batchVisibility) InlineVisibilityBatch.schedule(visibilityToken, ::probeVisibility)
            else probeVisibility()
        }
        val check = Runnable { probe() }
        val choreographer = Choreographer.getInstance()
        val firstFrame = Choreographer.FrameCallback {
            if (!disposed && view.isAttachedToWindow) { framed = true; view.post(check) }
        }
        var observer: ViewTreeObserver? = null
        var removeEligibility: (() -> Unit)? = null
        val draw = ViewTreeObserver.OnPreDrawListener { view.removeCallbacks(check); view.post(check); true }
        fun attach() {
            removeEligibility?.invoke()
            if (batchVisibility) removeEligibility = observeInlineEligibility(view) {
                // Eligibility notifications can precede the window state update.
                view.removeCallbacks(check)
                view.post(check)
            }
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(draw)
            observer = view.viewTreeObserver.also { it.addOnPreDrawListener(draw) }
            choreographer.postFrameCallback(firstFrame)
        }
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { attach() }
            override fun onViewDetachedFromWindow(v: View) {
                removeEligibility?.invoke()
                removeEligibility = null
                observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(draw)
                choreographer.removeFrameCallback(firstFrame)
                view.removeCallbacks(check)
                if (batchVisibility) InlineVisibilityBatch.forget(visibilityToken)
            }
        }
        view.addOnAttachStateChangeListener(attachment)
        if (view.isAttachedToWindow) attach()
        onDispose {
            disposed = true
            removeEligibility?.invoke()
            removeEligibility = null
            choreographer.removeFrameCallback(firstFrame)
            view.removeCallbacks(check)
            if (batchVisibility) InlineVisibilityBatch.forget(visibilityToken)
            view.removeOnAttachStateChangeListener(attachment)
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(draw)
        }
    }
    Box(Modifier.onGloballyPositioned { coordinates[0] = it }) { content() }
}
