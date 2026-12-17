package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.*
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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

class GridProductWithoutSlotIdTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val configuration = SdkConfigurationRule()

    @Test fun missingIdsHaveSeparateClaimsAcrossScrollRemountAndContentChanges() {
        val events = CopyOnWriteArrayList<ProductImpressionEvent>()
        rule.runOnUiThread {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(rule.activity, "grid-local", "grid-local", { if (it is ProductImpressionEvent) events += it },
                productViewBuilder = object : ProductViewBuilder {
                    @Composable override fun Build(slot: Slot, content: CampaignContent, campaign: Campaign) {
                        Box(Modifier.fillMaxSize().testTag("grid-product-${slot.strId}")) { Text("Grid product ${slot.strId}") }
                    }
                })
        }
        val element = Element.fromJson(mapOf("type" to "products-container", "style" to mapOf("productContainerType" to "grid")))
        val slots = (1..30).map { Slot(emptyMap(), false, it, if (it <= 2) null else if (it == 3) "0" else "slot-$it", null) }
        var content by mutableStateOf(CampaignContent("first", null, DeliveryMethod.INLINE, "native", null, null, null, null, null, null))
        var analytics by mutableStateOf(PresentationAnalytics())
        var mount by mutableIntStateOf(0)
        val campaign = Campaign(null, emptyList())
        fun count(contentId: String, product: Int) = events.count { it.content.contentId == contentId && it.slot.strId == product }
        fun dwell() { rule.mainClock.advanceTimeBy(1500); rule.waitForIdle() }
        try {
            rule.setContent {
                CompositionLocalProvider(LocalPresentationAnalytics provides analytics) {
                    key(mount) {
                        Column(Modifier.width(240.dp).height(180.dp).verticalScroll(rememberScrollState())) {
                            ProductsGrid(element, slots, content, campaign)
                        }
                    }
                }
            }
            rule.waitUntil(5000) { count("first", 1) == 1 && count("first", 2) == 1 }
            rule.onNodeWithTag("grid-product-30").performScrollTo()
            dwell()
            rule.onNodeWithTag("grid-product-1").performScrollTo()
            dwell()
            assertEquals(1, count("first", 1)); assertEquals(1, count("first", 2))
            rule.onNodeWithTag("grid-product-3").performScrollTo()
            rule.waitUntil(5000) { count("first", 3) == 1 }
            rule.runOnIdle { analytics.remounted(); mount++ }
            dwell()
            assertEquals(1, count("first", 1)); assertEquals(1, count("first", 2))
            rule.runOnIdle { content = content.copy(contentId = "second") }
            rule.waitUntil(5000) { count("second", 1) == 1 && count("second", 2) == 1 }
            rule.runOnIdle { analytics = PresentationAnalytics(); mount++ }
            rule.waitUntil(5000) { count("second", 1) == 2 && count("second", 2) == 2 }
        } finally { rule.runOnUiThread { GravitySDK.instance.dispose() } }
    }
}
