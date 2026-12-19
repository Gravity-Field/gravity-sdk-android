package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.DragHandle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun GravityDragHandle(handle: DragHandle?) {
    if (handle == null) return
    val margin = handle.margin
    val width = handle.width
    val height = handle.height
    Box(
        Modifier.fillMaxWidth().padding(
            start = margin.left.dp,
            end = margin.right.dp,
            top = margin.top.dp,
            bottom = margin.bottom.dp,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(width.dp, height.dp)
            .clip(RoundedCornerShape(handle.cornerRadius.coerceAtMost(minOf(width, height)).dp))
            .background(handle.color)
            .testTag("gravity-drag-handle"))
    }
}

/** Null suppresses Material's slot and its accessibility actions as well as the graphic. */
internal fun gravityDragHandleSlot(handle: DragHandle?): (@Composable () -> Unit)? {
    if (handle == null) return null
    return { GravityDragHandle(handle) }
}
