package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class InAppStateRotationActivity : ComponentActivity()

class InAppScrollRestorationTest {
    @get:Rule val rule = createAndroidComposeRule<InAppStateRotationActivity>()
    private val events = CopyOnWriteArrayList<TrackingEvent>()
    private val confirmed = AtomicInteger()
    @After fun cleanup() {
        rule.runOnUiThread { GravitySDK.instance.dispose() }
        GravitySDK.instance.errorReportingEnabled = true
    }

    @Test fun gridMissingIdsRetainClaimsAcrossPhysicalRotation() = exercise(DeliveryMethod.FULL_SCREEN, false, rotate = true, missingIds = true)
    @Test fun physicalRotationKeepsGridScrollAndAnalytics() = exercise(DeliveryMethod.FULL_SCREEN, false, rotate = true)
    @Test fun fullscreenGridKeepsScrollAndAnalyticsAcrossRecreation() = exercise(DeliveryMethod.FULL_SCREEN, false)
    @Test fun modalGridKeepsScrollAndAnalyticsAcrossRecreation() = exercise(DeliveryMethod.MODAL, false)
    @Test fun sheetGridKeepsScrollAndAnalyticsAcrossRecreation() = exercise(DeliveryMethod.BOTTOM_SHEET, false)
    @Test fun productRowKeepsScrollAcrossRecreation() = exercise(DeliveryMethod.FULL_SCREEN, true)

    private fun exercise(delivery: DeliveryMethod, row: Boolean, rotate: Boolean = false, missingIds: Boolean = false) {
        GravitySDK.instance.errorReportingEnabled = false
        rule.runOnUiThread {
            rule.activity.actionBar?.hide()
            GravitySDK.initialize(rule.activity, "scroll-restore-${java.util.UUID.randomUUID()}", "local", { events += it },
                productViewBuilder = object : ProductViewBuilder {
                    @Composable override fun Build(slot: Slot, content: CampaignContent, campaign: Campaign) {
                        Box(Modifier.fillMaxSize().size(180.dp, 140.dp).background(Color.LightGray)) { Text("Cell ${slot.strId}") }
                    }
                })
        }
        rule.setContent { }
        val content = CampaignContent("restore", null, delivery, "native", 1,
            Variables.fromJson(mapOf("elements" to listOf(mapOf("type" to "products-container", "style" to mapOf(
                "productContainerType" to if (row) "row" else "grid", "size" to mapOf("height" to 160),
                "gridSettings" to mapOf("columns" to 2)))))),
            Products("local", false, null, (1..24).map { Slot(emptyMap(), false, it, if (missingIds && it <= 2) null else "slot-$it", null) }, null, null),
            null, null, null)
        rule.runOnUiThread {
            val method = GravitySDK::class.java.getDeclaredMethod("showBackendContent", Activity::class.java,
                CampaignContent::class.java, Campaign::class.java, Item::class.java, ModalImpressionSession::class.java)
            method.isAccessible = true
            method.invoke(GravitySDK.instance, rule.activity, content, Campaign(null, emptyList()), null,
                ModalImpressionSession { confirmed.incrementAndGet(); true })
        }
        rule.waitUntil(5000) { confirmed.get() == 1 }
        rule.mainClock.advanceTimeBy(1000)
        if (missingIds) rule.waitUntil(5000) { events.count { it is ProductImpressionEvent && it.slot.slotId == null } == 2 }
        if (row) rule.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex)).performScrollToIndex(23)
        else rule.onNodeWithText("Cell 24").performScrollTo()
        rule.onNodeWithText("Cell 24").assertIsDisplayed()
        val property = if (row) SemanticsProperties.HorizontalScrollAxisRange else SemanticsProperties.VerticalScrollAxisRange
        val before = rule.onNode(SemanticsMatcher.keyIsDefined(property)).fetchSemanticsNode().config[property].value()
        assertTrue(before > 0)
        val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        val oldActivity = rule.activity
        val oldRotation = oldActivity.windowManager.defaultDisplay.rotation
        val automaticRotation = android.provider.Settings.System.getInt(oldActivity.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0)
        if (rotate) {
            val oldOrientation = oldActivity.resources.configuration.orientation
            automation.setRotation(if (oldOrientation == android.content.res.Configuration.ORIENTATION_PORTRAIT)
                android.app.UiAutomation.ROTATION_FREEZE_90 else android.app.UiAutomation.ROTATION_FREEZE_0)
            rule.waitUntil(10000) { rule.activity !== oldActivity && rule.activity.resources.configuration.orientation != oldOrientation }
        } else rule.activityRule.scenario.recreate()
        try {
        rule.waitUntil(5000) {
            try { if (rotate) rule.onAllNodes(SemanticsMatcher.keyIsDefined(property)).fetchSemanticsNodes().isNotEmpty()
                else rule.onAllNodesWithText("Cell 24").fetchSemanticsNodes().any { it.boundsInRoot.height > 0 } }
            catch (_: IllegalStateException) { false }
        }
        if (!rotate) rule.onNodeWithText("Cell 24").assertIsDisplayed()
        val after = rule.onNode(SemanticsMatcher.keyIsDefined(property)).fetchSemanticsNode().config[property].value()
        val maximum = rule.onNode(SemanticsMatcher.keyIsDefined(property)).fetchSemanticsNode().config[property].maxValue()
        assertEquals("Scroll offset is preserved for $delivery", before.coerceAtMost(maximum), after, 3f)
        assertEquals(1, events.count { it is ContentImpressionEvent })
        assertEquals(1, confirmed.get())
        if (missingIds) {
            rule.onNodeWithText("Cell 1").performScrollTo()
            rule.mainClock.advanceTimeBy(1500)
            Thread.sleep(1200)
            rule.waitForIdle()
            assertEquals(2, events.count { it is ProductImpressionEvent && it.slot.slotId == null })
        }
        assertEquals(0, events.count { it is ContentCloseEvent })
        rule.runOnUiThread { GravitySDK.instance.dismissInApp("restore") }
        rule.waitUntil(5000) { events.count { it is ContentCloseEvent } == 1 }
        } finally {
            if (rotate) automation.setRotation(if (automaticRotation != 0) android.app.UiAutomation.ROTATION_UNFREEZE else oldRotation)
        }
    }
}
