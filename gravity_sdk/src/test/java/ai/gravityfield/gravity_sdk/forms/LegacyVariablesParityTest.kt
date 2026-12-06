package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.withoutNulls
import org.junit.Assert.*
import org.junit.Test

class LegacyVariablesParityTest {
    @Test fun ordinaryVariablesKeepTheExactCleanedMainShape() {
        val json = mapOf("frameUI" to mapOf("params" to mapOf("kept" to 4, "removed" to null), "container" to mapOf("style" to mapOf("padding" to mapOf("top" to 2, "left" to null)))),
            "elements" to listOf(null, mapOf("type" to "text", "text" to "Ordinary", "style" to null), mapOf("type" to "button", "onClick" to mapOf("action" to "follow_url", "url" to "https://example.test", "type" to null))),
            "onLoad" to null)
        val clean = json.withoutNulls()
        @Suppress("UNCHECKED_CAST") val expectedFrame = FrameUI.fromJson(clean["frameUI"] as Map<String,Any?>)
        @Suppress("UNCHECKED_CAST") val expectedElements = (clean["elements"] as List<Map<String,Any?>>).map(Element::fromJson)
        val actual = Variables.fromJson(json)
        assertEquals(expectedFrame, actual.frameUI)
        assertEquals(expectedElements, actual.elements)
        assertEquals(expectedElements.toString().toByteArray().toList(), actual.elements.toString().toByteArray().toList())
        assertSame(json, actual.raw)
    }
    @Test fun ordinaryMalformedFrameAndElementRemainRejectedLikeMain() {
        assertThrows(ClassCastException::class.java) { Variables.fromJson(mapOf("frameUI" to 42)) }
        assertThrows(ClassCastException::class.java) { Variables.fromJson(mapOf("elements" to listOf(42))) }
        assertThrows(ClassCastException::class.java) { Variables.fromJson(mapOf("elements" to listOf(mapOf("type" to "text", "style" to 42)))) }
    }
}
