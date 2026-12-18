package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.gravity_elements.GravityElements
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class StyleBoundsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun spacerWithoutStyleKeepsDefaultWeight() {
        val content = CampaignContent.fromJson(mapOf("contentId" to "legacy", "contentType" to "native",
            "deliveryMethod" to "modal", "variables" to mapOf("elements" to listOf(
                mapOf("type" to "text", "text" to "Top"), mapOf("type" to "spacer"),
                mapOf("type" to "text", "text" to "Bottom")))))
        compose.setContent { Column(Modifier.height(100.dp)) { GravityElements(content, Campaign("slot", emptyList()), {}) } }
        val bottom = compose.onNodeWithText("Bottom").fetchSemanticsNode().boundsInRoot
        assertTrue("Legacy spacers must retain their default weight", bottom.top > 50 * compose.density.density)
    }

    @Test fun invalidSpacerWeightsRenderWithoutCrash() {
        val elements = listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY).map {
            mapOf("type" to "spacer", "style" to mapOf("weight" to it))
        }
        render(elements)
    }

    @Test fun negativePaddingAndMarginsRenderWithoutCrash() {
        render(listOf(mapOf("type" to "text", "text" to "Safe", "style" to mapOf(
            "padding" to mapOf("left" to -10, "right" to -10, "top" to -10, "bottom" to -10),
            "margin" to mapOf("left" to -10, "right" to -10, "top" to -10, "bottom" to -10),
            "size" to mapOf("width" to -10, "height" to -10), "cornerRadius" to -10))))
    }

    @Test fun invalidDimensionsAreSanitizedBeforeFloatConversion() {
        val style = Style.fromJson(mapOf("cornerRadius" to -1, "size" to mapOf("width" to -1, "height" to Double.MAX_VALUE)))
        assertEquals(0.0, style.cornerRadius!!, 0.0)
        assertEquals(0.0, style.size!!.width!!, 0.0)
        assertNull(style.size!!.height)
    }

    @Test fun hugeFiniteSizeRendersWithoutCrash() = renderStyle(mapOf(
        "size" to mapOf("width" to 1000000, "height" to 1000000)))

    @Test fun hugeStringSizeRendersWithoutCrash() = renderStyle(mapOf(
        "size" to mapOf("width" to "1000000px", "height" to "1000000")))

    @Test fun hugeFinitePaddingRendersWithoutCrash() = renderStyle(mapOf(
        "padding" to mapOf("left" to 1500000000, "right" to 1500000000)))

    @Test fun hugeStringPaddingRendersWithoutCrash() = renderStyle(mapOf(
        "padding" to mapOf("left" to "1500000000px", "right" to "1500000000")))

    private fun renderStyle(style: Map<String, Any>) {
        val content = CampaignContent.fromJson(mapOf("contentId" to "bounded", "contentType" to "native",
            "deliveryMethod" to "modal", "variables" to mapOf("elements" to listOf(
                mapOf("type" to "text", "text" to "Safe", "style" to style)))))
        compose.setContent { Column(Modifier.height(100.dp)) { GravityElements(content, Campaign("slot", emptyList()), {}) } }
        compose.waitForIdle()
    }

    private fun render(elements: List<Map<String, Any>>) {
        val content = CampaignContent.fromJson(mapOf("contentId" to "safe", "contentType" to "native",
            "deliveryMethod" to "modal", "variables" to mapOf("elements" to elements)))
        compose.setContent { Column { GravityElements(content, Campaign("slot", emptyList()), {}) } }
        compose.waitForIdle()
    }
}
