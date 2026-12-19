package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.DragHandle
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.GravityBottomSheetContent
import androidx.compose.ui.test.*
import androidx.compose.foundation.layout.heightIn
import ai.gravityfield.gravity_sdk.ui.gravityDragHandleSlot
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(ExperimentalMaterial3Api::class)
class BottomSheetDragHandleTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun hugeHandleHeightKeepsContentVisible() = contentStaysVisible(mapOf("size" to mapOf("height" to 1000)))
    @Test fun hugeHandleTopMarginKeepsContentVisible() = contentStaysVisible(mapOf("margin" to mapOf("top" to 100000)))
    @Test fun hugeHandleBottomMarginKeepsContentVisible() = contentStaysVisible(mapOf("margin" to mapOf("bottom" to 100000)))
    @Test fun handleAt64KeepsContentVisible() = contentStaysVisible(mapOf("size" to mapOf("height" to 64),
        "margin" to mapOf("top" to 64, "bottom" to 64)))

    private fun contentStaysVisible(style: Map<String, Any>) {
        val content = CampaignContent.fromJson(mapOf("contentId" to "bounded-handle", "contentType" to "native",
            "deliveryMethod" to "bottomSheet", "variables" to mapOf(
                "frameUI" to mapOf("container" to emptyMap<String, Any?>(), "dragHandle" to mapOf("style" to (style + ("visible" to true)))),
                "elements" to listOf(mapOf("type" to "text", "text" to "Visible heading"),
                    mapOf("type" to "button", "text" to "Continue", "onClick" to mapOf("action" to "close"))))))
        rule.setContent {
            MaterialTheme {
                ModalBottomSheet(onDismissRequest = {}, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
                    dragHandle = gravityDragHandleSlot(content.variables!!.frameUI!!.dragHandle)) {
                    GravityBottomSheetContent(content, Campaign("local", emptyList()), {}, null)
                }
            }
        }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        rule.onNodeWithText("Visible heading").assertIsDisplayed()
        rule.onNodeWithText("Continue").assertIsDisplayed()
    }

    private fun show(handle: DragHandle?) {
        rule.setContent {
            MaterialTheme {
                ModalBottomSheet(onDismissRequest = {}, dragHandle = gravityDragHandleSlot(handle)) {
                    Box(Modifier.size(48.dp).testTag("sheet-ready"))
                }
            }
        }
        rule.waitUntil(10000) { rule.onAllNodesWithTag("sheet-ready").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        rule.waitForIdle()
    }

    @Test fun productFilterAndPreparationKeepTheWireHandle() = kotlinx.coroutines.runBlocking {
        GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.initialize(rule.activity, "local-fixture", "local", {}, productFilter = { it.slotId == "keep" })
        try {
            val content = CampaignContent.fromJson(mapOf("contentId" to "filtered", "contentType" to "native",
                "deliveryMethod" to "bottomSheet", "variables" to mapOf(
                    "frameUI" to mapOf("container" to emptyMap<String, Any?>(), "dragHandle" to mapOf("style" to mapOf("visible" to true)))),
                "products" to mapOf("strategyId" to "local", "fallback" to false, "slots" to listOf("keep", "drop").map {
                    mapOf("item" to emptyMap<String, Any?>(), "fallback" to false, "strId" to 1, "slotId" to it)
                })))
            assertEquals(listOf("keep"), content.products!!.slots!!.map { it.slotId })
            val handle = content.variables!!.frameUI!!.dragHandle!!
            val prepared = GravitySDK.resolvedContent(content, Campaign("local", emptyList()),
                ai.gravityfield.gravity_sdk.models.InAppPreparation { value, _ -> value.copy() })!!
            org.junit.Assert.assertSame(handle, prepared.variables!!.frameUI!!.dragHandle)
        } finally { GravitySDK.instance.dispose() }
    }

    @Test fun handleStaysFixedWhileProductionContentScrolls() {
        val content = CampaignContent.fromJson(mapOf("contentId" to "scroll", "contentType" to "native",
            "deliveryMethod" to "bottomSheet", "variables" to mapOf(
                "frameUI" to mapOf("container" to emptyMap<String, Any?>(), "dragHandle" to mapOf("style" to mapOf("visible" to true))),
                "elements" to (1..50).map { mapOf("type" to "text", "text" to "Row $it") })))
        rule.setContent {
            MaterialTheme {
                ModalBottomSheet(onDismissRequest = {}, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true), dragHandle = gravityDragHandleSlot(content.variables!!.frameUI!!.dragHandle)) {
                    Box(Modifier.heightIn(max = 250.dp)) { GravityBottomSheetContent(content, Campaign("local", emptyList()), {}, null) }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        val before = rule.onNodeWithTag("gravity-drag-handle", useUnmergedTree = true).getUnclippedBoundsInRoot()
        rule.onNodeWithText("Row 50").performScrollTo().assertIsDisplayed()
        val after = rule.onNodeWithTag("gravity-drag-handle", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(before, after)
    }

    @Test fun absentHandleDoesNotRender() {
        show(null)
        rule.onAllNodesWithTag("gravity-drag-handle", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun visibleSheetHasExactlyOneDefaultHandle() {
        show(DragHandle.fromJson(mapOf("style" to mapOf("visible" to true))))
        rule.onAllNodesWithTag("gravity-drag-handle", useUnmergedTree = true).assertCountEquals(1)
        val bounds = rule.onNodeWithTag("gravity-drag-handle", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(36f, (bounds.right - bounds.left).value, 0.5f)
        assertEquals(4f, (bounds.bottom - bounds.top).value, 0.5f)
    }

    @Test fun sheetHonorsConfiguredHandleDimensions() {
        show(DragHandle.fromJson(mapOf("style" to mapOf("visible" to true, "size" to mapOf("width" to 50, "height" to 6)))))
        rule.onAllNodesWithTag("gravity-drag-handle", useUnmergedTree = true).assertCountEquals(1)
        val bounds = rule.onNodeWithTag("gravity-drag-handle", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(50f, (bounds.right - bounds.left).value, 0.5f)
        assertEquals(6f, (bounds.bottom - bounds.top).value, 0.5f)
    }

    @Test fun hiddenHandleDoesNotRestoreMaterialDefaultHandle() {
        show(DragHandle.fromJson(mapOf("style" to mapOf("visible" to false))))
        rule.onAllNodesWithTag("gravity-drag-handle", useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss), useUnmergedTree = true).assertCountEquals(0)
    }
}
