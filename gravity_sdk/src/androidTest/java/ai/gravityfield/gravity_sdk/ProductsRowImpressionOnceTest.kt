package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.LocalPresentationAnalytics
import ai.gravityfield.gravity_sdk.ui.PresentationAnalytics
import ai.gravityfield.gravity_sdk.ui.ProductsRow
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProductsRowImpressionOnceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @Test fun inlineRowReportsEachProductOnceUntilTheNextShowing() = exercise(false)
    @Test fun inAppRowRetainsClaimsThroughRemountAndResetsForANewShowing() = exercise(true)

    /** A negative duplicate assertion observes more than VisibilityDetector's 1000ms dwell. */
    private fun observeDwell() {
        rule.mainClock.advanceTimeBy(1_200)
        rule.waitForIdle()
        val elapsed = CountDownLatch(1)
        rule.runOnUiThread { rule.activity.window.decorView.postDelayed({ elapsed.countDown() }, 1_200) }
        assertTrue(elapsed.await(4, TimeUnit.SECONDS))
        rule.waitForIdle()
    }
    private fun exercise(inApp: Boolean) {
        val events = CopyOnWriteArrayList<ProductImpressionEvent>()
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        rule.runOnUiThread {
            rule.activity.actionBar?.hide()
            GravitySDK.initialize(rule.activity, "row-once-local", "row-once-local", { if (it is ProductImpressionEvent) events += it }, productViewBuilder = object : ProductViewBuilder {
                @Composable override fun Build(slot: Slot, content: CampaignContent, campaign: Campaign) {
                    Box(Modifier.width(140.dp).height(72.dp).testTag("card-${slot.strId}")) { Text("Product ${slot.strId}") }
                }
            })
        }
        val element = Element.fromJson(mapOf("type" to "products-container", "style" to mapOf("productContainerType" to "row", "size" to mapOf("height" to 90))))
        var slots by mutableStateOf((1..40).map { Slot(mapOf("title" to "Product $it"), false, it, if (it >= 39) null else "s$it", null) })
        var content by mutableStateOf(CampaignContent("row-first", null, if (inApp) DeliveryMethod.MODAL else DeliveryMethod.INLINE, "native", null, null, null, null, null, null))
        var analytics by mutableStateOf(if (inApp) PresentationAnalytics() else null)
        var mount by mutableStateOf(0)
        val campaign = Campaign(null, emptyList())
        fun count(contentId: String, slotId: String) = events.count { it.content.contentId == contentId && it.slot.slotId == slotId }
        try {
            rule.setContent {
                CompositionLocalProvider(LocalPresentationAnalytics provides analytics) {
                    key(mount) { Box(Modifier.padding(top = 80.dp, start = 24.dp).width(180.dp)) { ProductsRow(element, slots, content, campaign) } }
                }
            }
            rule.waitUntil(8_000) { count("row-first", "s1") == 1 }
            for (index in listOf(12, 24, 36)) {
                rule.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
                rule.waitUntil(8_000) { count("row-first", "s${index + 1}") == 1 }
                rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                rule.onNodeWithTag("card-1").assertIsDisplayed()
                observeDwell()
                assertEquals("Returning to an already seen product is not a new showing", 1, count("row-first", "s1"))
            }
            if (inApp) {
                rule.runOnIdle { analytics!!.remounted(); mount++ }
                rule.onNodeWithTag("card-1").assertIsDisplayed(); observeDwell()
                assertEquals("Remount retains the same presentation", 1, count("row-first", "s1"))
            }
            rule.runOnIdle { if (inApp) analytics = PresentationAnalytics(); mount++ }
            rule.waitUntil(8_000) { count("row-first", "s1") == 2 }
            rule.runOnIdle { content = content.copy(contentId = "row-second") }
            rule.waitUntil(8_000) { count("row-second", "s1") == 1 }
            rule.runOnIdle { slots = slots.map { it.copy(item = it.item + ("revision" to 2)) } }
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
            rule.waitUntil(8_000) { count("row-second", "s13") == 1 }
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
            observeDwell()
            assertEquals("Stable slot IDs survive replacement Slot objects", 1, count("row-second", "s1"))
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(38)
            rule.onNodeWithTag("card-39").assertIsDisplayed(); observeDwell()
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(39)
            rule.onNodeWithTag("card-40").assertIsDisplayed(); observeDwell()
            assertEquals(2, events.count { it.content.contentId == "row-second" && it.slot.slotId == null })
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(39)
            observeDwell()
            assertEquals(2, events.count { it.content.contentId == "row-second" && it.slot.slotId == null })
            if (inApp) {
                rule.runOnIdle { analytics!!.remounted(); mount++ }
                rule.onNode(hasScrollToIndexAction()).performScrollToIndex(39)
                observeDwell()
                assertEquals(2, events.count { it.content.contentId == "row-second" && it.slot.slotId == null })
            }
            val audit = org.json.JSONArray(events.map { org.json.JSONObject().put("contentId", it.content.contentId).put("slotId", it.slot.slotId) })
            java.io.File(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
                "row-once-${if (inApp) "in-app" else "inline"}.json").writeText(audit.toString(2))
        } finally {
            rule.runOnIdle { GravitySDK.instance.dispose() }
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
