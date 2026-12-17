package ai.gravityfield.gravity_sdk.ui.gravity_elements

import ai.gravityfield.gravity_sdk.extensions.conditional
import ai.gravityfield.gravity_sdk.models.Element
import android.view.ViewGroup
import ai.gravityfield.gravity_sdk.ui.LocalInAppPresentationState
import ai.gravityfield.gravity_sdk.ui.PresentationWebView
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

@Composable
internal fun GravityWebview(
    element: Element,
) {
    val style = element.style
    val margin = style.margin
    val cornerRadius = style.cornerRadius?.dp ?: 0.0.dp
    val url = element.src ?: ""
    val memory = LocalInAppPresentationState.current
    val callSite = currentCompositeKeyHash

    Box(
        modifier = Modifier
            .conditional(margin != null) {
                padding(
                    start = margin!!.left.dp,
                    top = margin.top.dp,
                    end = margin.right.dp,
                    bottom = margin.bottom.dp
                )
            }
            .fillMaxSize()
            .clip(RoundedCornerShape(cornerRadius)),
    ) {
        AndroidView(
            factory = {
                (memory?.webView(element, callSite, it) ?: PresentationWebView(it).also { view -> view.moveTo(it) }).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
            },
            onRelease = { if (memory == null) it.dispose() else it.detachHost() },
            update = { it.loadSource(url) },
        )
    }
}
