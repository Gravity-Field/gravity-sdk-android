package ai.gravityfield.gravity_sdk.models

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.network.Campaign

class DragHandleMetadataFilteringTest {
    @Test fun filteringKeepsHandleAndOriginalFrameObjects() {
        val variables = Variables.fromJson(mapOf("custom" to "retained", "frameUI" to mapOf(
            "container" to emptyMap<String, Any?>(), "dragHandle" to mapOf("style" to mapOf("visible" to true)),
        )))
        val frame = variables.frameUI!!
        val handle = frame.dragHandle!!
        val slot = Slot(emptyMap(), false, 0, "keep", null)
        val original = CampaignContent("c", null, DeliveryMethod.BOTTOM_SHEET, "native", null,
            variables, Products("s", false, null, listOf(slot, slot.copy(slotId = "drop")), null, null),
            null, null, null)
        val filtered = runBlocking {
            GravitySDK.resolvedContent(original.filteringProducts { it.slotId == "keep" }!!,
                Campaign("local", emptyList()), InAppPreparation { content, _ ->
                    content.copy()
                })!!
        }
        assertSame(variables, filtered.variables)
        assertSame(handle, variables.copy().frameUI!!.dragHandle)
        assertSame(frame, filtered.variables!!.frameUI)
        assertSame(handle, filtered.variables!!.frameUI!!.dragHandle)
        assertEquals("retained", filtered.rawVariables["custom"])
        assertSame(slot, filtered.products!!.slots!!.single())
    }
}
