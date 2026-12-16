package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.utils.TooltipRect
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalView
import java.lang.ref.WeakReference

/** Host-owned content receives the explicit readiness signal; mounting never fetches. */
@Composable
fun GravityAnchorCompose(modifier: Modifier=Modifier,selector: String,pageContext: PageContext?=null,content: @Composable (onReady: ()->Unit)->Unit) {
    val view=LocalView.current
    val density=view.resources.displayMetrics.density.toDouble()
    val coordinates=remember { arrayOfNulls<WeakReference<androidx.compose.ui.layout.LayoutCoordinates>>(1) }
    val registration=remember(view,selector) {
        AnchorRegistration(selector,view) {
            coordinates[0]?.get()?.takeIf { it.isAttached }?.boundsInWindow()?.let { b ->
                TooltipRect(b.left/density,b.top/density,b.width/density,b.height/density)
            }
        }
    }
    registration.fullBounds = {
        coordinates[0]?.get()?.takeIf { it.isAttached }?.let {
            val origin = it.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
            TooltipRect(origin.x/density, origin.y/density, it.size.width/density, it.size.height/density)
        }
    }
    registration.pageContext=pageContext
    DisposableEffect(registration) {
        AnchorRegistry.register(registration)
        onDispose { AnchorRegistry.unregister(registration) }
    }
    Box(modifier.onGloballyPositioned {
        coordinates[0]=WeakReference(it)
        registration.geometryChanged()
        registration.schedule()
    }) { content { registration.onReady() } }
}
