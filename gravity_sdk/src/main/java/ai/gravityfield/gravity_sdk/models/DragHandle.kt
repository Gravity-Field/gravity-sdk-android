package ai.gravityfield.gravity_sdk.models

import androidx.compose.ui.graphics.Color
import ai.gravityfield.gravity_sdk.utils.ParseUtils

/** Optional bottom-sheet chrome, independent of the content container. */
data class DragHandle(val style: Style = Style()) {
    val width: Double get() = dimension(style.size?.width, 36.0)
    val height: Double get() = dimension(style.size?.height, 4.0).coerceAtMost(64.0)
    val cornerRadius: Double get() = dimension(style.cornerRadius, height / 2)
    val color: Color get() = style.backgroundColor ?: Color(0xFFD9D9D9)
    val margin: GravityMargin get() = style.margin?.let {
        GravityMargin(edge(it.left), edge(it.right), edge(it.top).coerceAtMost(64.0), edge(it.bottom).coerceAtMost(64.0))
    } ?: GravityMargin(0.0, 0.0, 18.0, 4.0)

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(value: Any?): DragHandle? {
            val style = (value as? Map<*, *>)?.get("style") as? Map<*, *> ?: return null
            if (style["visible"] != true) return null
            return try {
                DragHandle(Style.fromJson(style as Map<String, Any?>))
            } catch (_: Exception) {
                // Visibility is explicit; unusable styling falls back to the default handle.
                DragHandle()
            }
        }

        private fun dimension(value: Double?, fallback: Double): Double =
            ParseUtils.parseLayoutDimension(value)?.takeIf { it > 0 } ?: fallback
        private fun edge(value: Double): Double = ParseUtils.parseLayoutDimension(value) ?: 0.0
    }
}
