package ai.gravityfield.gravity_sdk.ui.gravity_elements

import ai.gravityfield.gravity_sdk.extensions.conditional
import ai.gravityfield.gravity_sdk.models.Element
import ai.gravityfield.gravity_sdk.models.GravityLayoutWidth
import ai.gravityfield.gravity_sdk.models.Item
import ai.gravityfield.gravity_sdk.models.OnClickModel
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter

@Composable
internal fun GravityImage(
    element: Element,
    onClickCallback: (model: OnClickModel) -> Unit,
    item: Item? = null,
    inRow: Boolean = false,
) {
    val url = if (item != null) item.values[element.src] else element.src

    val style = element.style
    val cornerRadius = style.cornerRadius?.dp ?: 0.0.dp
    val margin = style.margin
    val width = style.size?.width
    val height = style.size?.height
    val layoutWidth = style.layoutWidth
    val hasDeterminedWidth = width != null || layoutWidth == GravityLayoutWidth.MATCH_PARENT
    val contentScale = if (height == null && hasDeterminedWidth) {
        ContentScale.FillWidth
    } else {
        style.fit ?: ContentScale.Crop
    }

    val painter = rememberAsyncImagePainter(model = url)
    val painterState by painter.state.collectAsState()
    val isImageReady = painterState is AsyncImagePainter.State.Success
    // Empty is also emitted on a memory-cache hit before the first draw.
    val isImageLoading = painterState is AsyncImagePainter.State.Loading

    val loadingInRow = inRow && isImageLoading && width == null

    val interactionSource = remember { MutableInteractionSource() }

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
            .conditional(width != null) {
                width(width!!.dp)
            }
            .conditional(height != null) {
                height(height!!.dp)
            }
            .conditional(height == null && !isImageReady) {
                height(if (isImageLoading) 36.dp else 0.dp)
            }
            // Flutter's non-flex snackbar image receives unbounded width and shrink-wraps.
            // Compose Row gives a bounded remainder, so preserve that Flutter footprint explicitly.
            .conditional(loadingInRow) { width(36.dp) }
            .conditional((layoutWidth == GravityLayoutWidth.MATCH_PARENT && !loadingInRow) || (isImageLoading && width == null && !inRow)) {
                fillMaxWidth()
            }
            .conditional(element.onClick != null) {
                clickable(
                    role=if(item != null) Role.Button else null,
                    interactionSource = interactionSource,
                    indication = null,
                ) { onClickCallback.invoke(element.onClick!!) }
            }
            .clip(RoundedCornerShape(cornerRadius)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            modifier = Modifier
                .conditional(width != null || layoutWidth == GravityLayoutWidth.MATCH_PARENT) { fillMaxWidth() }
                .conditional(height != null) { fillMaxHeight() },
            painter = painter,
            contentDescription = null,
            contentScale = contentScale,
        )
        if (isImageLoading) {
            val themeColor = MaterialTheme.colorScheme.primary
            BoxWithConstraints(Modifier.matchParentSize()) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center)
                        .size(minOf(36.dp, maxWidth, maxHeight))
                        .semantics { invisibleToUser() },
                    // SDK windows cannot see the app theme and would get the default Material purple.
                    color = if (themeColor == lightColorScheme().primary) Color(0xFF8A8A8E) else themeColor,
                    strokeWidth = 4.dp,
                )
            }
        }
    }
}
