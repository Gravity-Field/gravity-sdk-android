package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.json.JSONArray
import org.json.JSONObject
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(Parameterized::class)
class InlineHostVisibleImpressionTest(private val host: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun hosts() = listOf(arrayOf("compose"), arrayOf("view"), arrayOf("list"))
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()

    @Test fun hostReportingFromLoadCountsOnceAcrossRecreationAndNewLoad() = exercise(true)
    @Test fun sdkThenHostCountsOnceAcrossRecreationAndNewLoad() = exercise(false)

    private fun exercise(hostFirst: Boolean) {
        awaitInlinePortrait(compose)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        server.chooseData = lifecycleResponse(server, "Host visible", "row")
        val cards = if (host == "list") 3 else 1
        if (host == "list") {
            fun card(id: String, index: Int): JSONObject {
                val c = lifecycleResponse(server, id, "row").getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
                c.put("contentId", id)
                c.getJSONObject("variables").put("index", index).getJSONObject("frameUI").getJSONObject("container").getJSONObject("style").getJSONObject("size").put("width", 110)
                c.getJSONObject("products").getJSONArray("slots").remove(1)
                c.getJSONObject("variables").getJSONArray("elements").put(JSONObject().put("type", "button").put("text", "Click $id").put("onClick", JSONObject().put("action", "copy").put("copyData", id)))
                return c
            }
            fun variation(id: String, vararg contents: JSONObject) = JSONObject().put("campaignId", id).put("experienceId", "e").put("variationId", "v").put("decisionId", "d").put("contents", JSONArray(contents.toList()))
            server.chooseData = JSONArray().put(JSONObject().put("payload", JSONArray()
                .put(variation("campaign-one", card("C", 2))).put(variation("campaign-one", card("B", 0)))))
                .put(JSONObject().put("payload", JSONArray().put(variation("campaign-two", card("A", -1)))))
        }
        val callback: (TrackingEvent) -> Unit = { event ->
            events += event
            val content = when {
                hostFirst && event is ContentLoadEvent -> event.content
                !hostFirst && event is ContentVisibleImpressionEvent -> event.content
                else -> null
            }
            if (content != null) repeat(2) {
                GravitySDK.instance.sendContentEngagement(ContentVisibleImpressionEngagement(content, event.campaign))
            }
        }
        instrumentation.runOnMainSync {
            InlineLifecycleFixture.reset(host)
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(instrumentation.targetContext, "local-host-visible", "local-host-visible", callback,
                productViewBuilder = lifecycleProductBuilder)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
        }
        val scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
        fun wire() = server.recorded.count { it.path == "/visible" }
        fun visible() = events.count { it is ContentVisibleImpressionEvent }
        fun assertLoadCount(count: Int) {
            compose.waitUntil(5000) {
                wire() >= count * cards && events.count { it is ContentImpressionEvent } == count * cards && visible() == count * cards
            }
            observeInlineBatch(compose) {
                assertEquals(count * cards, wire())
                assertEquals(count * cards, visible())
            }
        }
        try {
            startInlineLifecycle(compose)
            assertLoadCount(1)
            if (host == "list") {
                val positions = listOf("A", "B", "C").map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.left }
                assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
                listOf("A", "B", "C").forEach { compose.onNodeWithText("Click $it").performClick() }
                compose.waitUntil(5000) { events.count { it is CopyEvent } == cards }
                assertEquals(listOf("A", "B", "C"), events.filterIsInstance<CopyEvent>().map { it.content.contentId })
                events.filterIsInstance<CopyEvent>().forEach { event ->
                    assertTrue(event.campaign.payload.any { variation -> variation.contents.any { it === event.content } })
                }
                compose.waitUntil(5000) { events.count { it is ProductImpressionEvent } == cards }
            }
            scenario.recreate()
            compose.waitForIdle()
            observeInlineBatch(compose) {
                assertEquals(cards, wire())
                assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
            }
            instrumentation.runOnMainSync {
                InlineLifecycleFixture.page.value = InlineLifecycleFixture.page.value.copy(location = "/fresh-host-visible")
            }
            assertLoadCount(2)
            if (host == "list") {
                compose.waitUntil(5000) { events.count { it is ProductImpressionEvent } == 2 * cards }
                assertEquals(mapOf("A" to 2, "B" to 2, "C" to 2), events.filterIsInstance<ContentImpressionEvent>().groupingBy { it.content.contentId }.eachCount())
            }
            assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
        } finally {
            scenario.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            server.stop()
            instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
