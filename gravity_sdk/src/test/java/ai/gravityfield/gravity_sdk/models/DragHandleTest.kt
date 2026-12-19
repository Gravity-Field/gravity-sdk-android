package ai.gravityfield.gravity_sdk.models

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class DragHandleTest {
    @Test fun hugeVerticalValuesAreCappedAt64() {
        val handle = frame(mapOf("style" to mapOf("visible" to true,
            "size" to mapOf("width" to 1000, "height" to 1000),
            "margin" to mapOf("left" to 100, "right" to 100, "top" to 100000, "bottom" to 100000)))).dragHandle!!
        assertEquals(64.0, handle.height, 0.0)
        assertEquals(GravityMargin(100.0, 100.0, 64.0, 64.0), handle.margin)
        assertEquals(1000.0, handle.width, 0.0)
    }
    @Test fun verticalValuesAt64AreKept() {
        val handle = frame(mapOf("style" to mapOf("visible" to true,
            "size" to mapOf("height" to 64), "margin" to mapOf("top" to 64, "bottom" to 64)))).dragHandle!!
        assertEquals(64.0, handle.height, 0.0)
        assertEquals(GravityMargin(0.0, 0.0, 64.0, 64.0), handle.margin)
    }

    @Test fun invalidWireSizesUseDefaultsAndNegativeMarginsBecomeZero() {
        for (value in listOf(-1, 0, "NaNpx", "1e999px", Double.MAX_VALUE)) {
            val handle = frame(mapOf("style" to mapOf("visible" to true,
                "size" to mapOf("width" to value, "height" to value),
                "margin" to mapOf("top" to -5, "bottom" to 4)))).dragHandle!!
            assertEquals(36.0, handle.width, 0.0)
            assertEquals(4.0, handle.height, 0.0)
            assertEquals(GravityMargin(0.0, 0.0, 0.0, 4.0), handle.margin)
        }
    }
    @Test fun snackbarDurationAndHandleCoexist() {
        val frame = FrameUI.fromJson(mapOf("container" to emptyMap<String, Any?>(),
            "params" to mapOf("duration" to 7), "dragHandle" to mapOf("style" to mapOf("visible" to true))))
        assertEquals(7000L, frame.snackbarDurationMillis)
        assertNotNull(frame.dragHandle)
    }

    private fun frame(handle: Any?) = FrameUI.fromJson(mapOf("container" to emptyMap<String, Any?>(), "dragHandle" to handle))
    @Test fun visibleHandleUsesDefaultDimensionsAndColor() {
        val handle = frame(mapOf("style" to mapOf("visible" to true))).dragHandle!!
        assertEquals(36.0, handle.width, 0.0)
        assertEquals(4.0, handle.height, 0.0)
        assertEquals(2.0, handle.cornerRadius, 0.0)
        assertEquals(Color(0xFFD9D9D9), handle.color)
        assertEquals(GravityMargin(0.0, 0.0, 18.0, 4.0), handle.margin)
    }
    @Test fun configuredStyleIsHonored() {
        val handle = frame(mapOf("style" to mapOf("visible" to true,
            "size" to mapOf("width" to 50, "height" to 6), "cornerRadius" to 3,
            "backgroundColor" to "#102030", "margin" to mapOf("left" to 1, "right" to 2, "top" to 3, "bottom" to 4)))).dragHandle!!
        assertEquals(50.0, handle.width, 0.0)
        assertEquals(6.0, handle.height, 0.0)
        assertEquals(Color(0xFF102030), handle.color)
        assertEquals(GravityMargin(1.0, 2.0, 3.0, 4.0), handle.margin)
    }
    @Test fun malformedOrHiddenHandlesDoNotFailResponseParsing() {
        for (value in listOf(null, true, "bad", emptyMap<String, Any?>(), mapOf("style" to false),
            mapOf("style" to mapOf("visible" to "true")), mapOf("style" to mapOf("visible" to false)))) {
            assertNull(frame(value).dragHandle)
        }
        val fallback = frame(mapOf("style" to mapOf("visible" to true, "size" to false))).dragHandle!!
        assertEquals(36.0, fallback.width, 0.0)
        val invalidDimensions = DragHandle(Style(size = GravitySize(Double.NaN, -1.0), cornerRadius = Double.POSITIVE_INFINITY,
            margin = GravityMargin(-1.0, Double.NaN, Double.NEGATIVE_INFINITY, 2.0)))
        assertEquals(36.0, invalidDimensions.width, 0.0)
        assertEquals(4.0, invalidDimensions.height, 0.0)
        assertEquals(2.0, invalidDimensions.cornerRadius, 0.0)
        assertEquals(GravityMargin(0.0, 0.0, 0.0, 2.0), invalidDimensions.margin)
    }
}
