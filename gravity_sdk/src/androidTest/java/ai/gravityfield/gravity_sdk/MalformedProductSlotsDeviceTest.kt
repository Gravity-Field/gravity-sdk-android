package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.ui.gravity_elements.GravityElements
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import ai.gravityfield.gravity_sdk.utils.ProductEventService
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import java.util.concurrent.CopyOnWriteArrayList

class MalformedProductSlotsDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @Test fun rowKeepsTrackingAfterBadFirstSlot() = exercise("row", setOf(0))
    @Test fun rowKeepsTrackingAfterBadMiddleSlot() = exercise("row", setOf(1))
    @Test fun rowKeepsTrackingAfterBadLastSlot() = exercise("row", setOf(2))
    @Test fun gridKeepsTrackingAfterBadFirstSlot() = exercise("grid", setOf(0))
    @Test fun gridKeepsTrackingAfterBadMiddleSlot() = exercise("grid", setOf(1))
    @Test fun gridKeepsTrackingAfterBadLastSlot() = exercise("grid", setOf(2))
    @Test fun rowWithAllBadSlotsHasNoProductImpressions() = exercise("row", setOf(0, 1, 2))
    @Test fun gridWithAllBadSlotsHasNoProductImpressions() = exercise("grid", setOf(0, 1, 2))

    private fun exercise(container: String, bad: Set<Int>) {
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val server = RecordingServer().also { it.start() }
        val callbacks = CopyOnWriteArrayList<TrackingEvent>()
        rule.runOnUiThread {
            GravitySDK.initialize(rule.activity, "slots-key", "slots-section", { callbacks += it },
                productViewBuilder = object : ProductViewBuilder {
                    @Composable override fun Build(slot: Slot, content: CampaignContent, campaign: Campaign) {
                        Text(slot.item["label"] as String, Modifier.width(60.dp).height(60.dp)
                            .testTag("product-${slot.strId}").clickable {
                                ProductEventService.instance.sendProductClick(slot, content, campaign)
                            })
                    }
                })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("slots-owner", "session")
        }
        try {
            val slots = (0..2).map { index ->
                if (index !in bad) MalformedProductFixture.slot(index, server.url)
                else when (index) { 0 -> MalformedProductFixture.slot(index, server.url) - "strId"; 1 -> 42; else -> null }
            }
            val campaign = ContentResponse.fromJson(MalformedProductFixture.response(slots, container)).data.single()
            val content = campaign.payload.single().contents.single()
            val expected = (0..2).filter { it !in bad }
            assertEquals(expected, content.products!!.slots!!.map { it.strId })
            rule.setContent {
                Column(Modifier.width(240.dp)) { GravityElements(content, campaign, {}) }
            }
            rule.onNodeWithText("Before").assertIsDisplayed()
            rule.onNodeWithText("After").assertIsDisplayed()
            expected.forEach { rule.onNodeWithTag("product-$it").assertIsDisplayed() }
            bad.forEach { rule.onNodeWithTag("product-$it").assertDoesNotExist() }
            if (expected.size == 2) {
                val first = rule.onNodeWithTag("product-${expected.first()}").getUnclippedBoundsInRoot()
                val last = rule.onNodeWithTag("product-${expected.last()}").getUnclippedBoundsInRoot()
                assertTrue("Surviving products keep backend order", first.left < last.left)
            }
            rule.mainClock.advanceTimeBy(1_200)
            rule.waitForIdle()
            if (expected.isNotEmpty()) rule.waitUntil(5_000) {
                callbacks.filterIsInstance<ProductImpressionEvent>().map { it.slot.strId }.toSet() == expected.toSet() &&
                    expected.all { index -> server.recorded.any { it.path == "/product-visible-$index" } }
            }
            assertEquals(expected.toSet(), callbacks.filterIsInstance<ProductImpressionEvent>().map { it.slot.strId }.toSet())
            expected.forEach { rule.onNodeWithTag("product-$it").performClick() }
            if (expected.isNotEmpty()) rule.waitUntil(5_000) {
                callbacks.filterIsInstance<ProductClickEvent>().size == expected.size &&
                    expected.all { index -> server.recorded.any { it.path == "/product-click-$index" } }
            }
            assertEquals(expected, callbacks.filterIsInstance<ProductClickEvent>().map { it.slot.strId })
            for (event in callbacks.filterIsInstance<ProductClickEvent>()) assertEquals("s${event.slot.strId}", event.slot.slotId)
            val productPaths = server.recorded.map { it.path }.filter { it.startsWith("/product-") }
            assertEquals(expected.flatMap { listOf("/product-visible-$it", "/product-click-$it") }.sorted(), productPaths.sorted())
        } finally {
            rule.runOnUiThread { GravitySDK.instance.dispose() }
            server.stop(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
