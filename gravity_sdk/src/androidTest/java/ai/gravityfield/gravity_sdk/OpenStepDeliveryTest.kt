package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.*
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OpenStepDeliveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val configuration = SdkConfigurationRule()
    private val local = RecordingServer().also { it.start() }
    @After fun cleanup() { rule.runOnUiThread { GravitySDK.instance.dispose() }; local.stop() }
    private val closes = AtomicInteger()
    private val impressions = AtomicInteger()

    @Test fun targetInADifferentLaterVariationIsDisplayed() {
        rule.setContent { }
        val source = content("source", "Source")
        val target = content("target", "Later variation target").copy(step = 2)
        val campaign = Campaign(null, listOf(
            CampaignVariation("source-campaign", "e", "v1", "d1", listOf(source)),
            CampaignVariation("another-campaign", "e", "v2", "d2", listOf(target)),
        ))
        rule.runOnUiThread {
            initialize()
            GravitySDK.instance.setOptions(null, null, local.url)
            GravitySDK.instance.onClickHandler(click(step = 2, close = false), source, campaign, rule.activity)
        }
        rule.waitUntil(3000) { rule.onAllNodesWithText("Later variation target").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Later variation target").assertIsDisplayed()
        assertEquals(0, local.recorded.count { it.path.endsWith("/choose") })
        rule.runOnUiThread { GravitySDK.instance.dismissInApp(target.contentId) }
        rule.waitUntil(3000) { closes.get() == 1 }
    }

    @Test fun missingTargetWithCloseOnClickClosesTheShownSourceOnce() = missingTarget("LIFE-123")
    @Test fun missingTargetWithoutCloseOnClickKeepsTheShownSource() = missingTarget("LIFE-124")

    private fun missingTarget(id: String) {
        val fixture = JSONObject(InstrumentationRegistry.getInstrumentation().context.assets.open("presentation-lifecycle.json").bufferedReader().use { it.readText() })
        val vectors = fixture.getJSONArray("vectors")
        val vector = (0 until vectors.length()).map { vectors.getJSONObject(it) }.single { it.getString("id") == id }
        val input = vector.getJSONObject("input")
        val expected = vector.getJSONObject("expectedOutcome")
        val server = RecordingServer().also { it.start() }
        rule.setContent { }
        val source = content("source", "Source remains until dismissal").copy(events = listOf(Event(Action.CLOSE, listOf("${server.url}/close"))))
        val campaign = Campaign(null, listOf(CampaignVariation("campaign", "e", "v", "d", listOf(source))))
        val opening = ModalImpressionSession { true }
        try {
            rule.runOnUiThread {
                initialize()
                val show = GravitySDK::class.java.getDeclaredMethod("showBackendContent", Activity::class.java,
                    CampaignContent::class.java, Campaign::class.java, Item::class.java, ModalImpressionSession::class.java)
                show.isAccessible = true
                assertTrue(show.invoke(GravitySDK.instance, rule.activity, source, campaign, null, opening) as Boolean)
            }
            rule.onNodeWithText("Source remains until dismissal").assertIsDisplayed()
            rule.waitUntil(3000) { impressions.get() == 1 }
            rule.runOnUiThread {
                GravitySDK.instance.onClickHandler(click(input.getInt("step"), input.getBoolean("closeOnClick")), source, campaign, rule.activity,
                    { GravitySDK.instance.dismissInApp(source.contentId) }, opening)
            }
            if (expected.getBoolean("sourceRemoved")) {
                rule.waitUntil(3000) { closes.get() == expected.getInt("closeCallbacks") && server.recorded.count { it.path == "/close" } == expected.getInt("closeUrlsAttempts") }
                rule.onNodeWithText("Source remains until dismissal").assertDoesNotExist()
            } else rule.onNodeWithText("Source remains until dismissal").assertIsDisplayed()
            assertEquals(id, expected.getInt("closeCallbacks"), closes.get())
            assertEquals(id, expected.getInt("closeUrlsAttempts"), server.recorded.count { it.path == "/close" })
            assertEquals(expected.getInt("formEvents"), server.recorded.count { it.path.endsWith("/event") })
            assertEquals("No destination impression for a missing step", if (expected.getBoolean("destinationShown")) 2 else 1, impressions.get())
            if (!expected.getBoolean("sourceRemoved")) {
                rule.runOnUiThread { GravitySDK.instance.dismissInApp(source.contentId) }
                rule.waitUntil(3000) { closes.get() == 1 && server.recorded.count { it.path == "/close" } == 1 }
            }
        } finally {
            rule.runOnUiThread { GravitySDK.instance.dispose() }
            server.stop()
        }
    }

    private fun initialize() {
        GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.initialize(rule.activity, "step-key", "step-section", {
        if (it is ContentCloseEvent) closes.incrementAndGet()
        if (it is ContentImpressionEvent) impressions.incrementAndGet()
    })
    }
    private fun click(step: Int, close: Boolean) = OnClickModel.fromJson(mapOf("action" to "open_step", "step" to step, "closeOnClick" to close))
    private fun content(id: String, label: String) = CampaignContent(id, null, DeliveryMethod.FULL_SCREEN, "native", null,
        Variables.fromJson(mapOf("frameUI" to mapOf("container" to emptyMap<String, Any>()),
            "elements" to listOf(mapOf("type" to "text", "text" to label)), "onClose" to mapOf("action" to "close"))),
        null, null, null, null)
}
