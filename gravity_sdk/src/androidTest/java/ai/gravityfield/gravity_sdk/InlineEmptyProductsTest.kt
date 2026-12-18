package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import android.view.View
import android.view.ViewGroup
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import ai.gravityfield.gravity_sdk.ui.GravityInlineListView
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(Parameterized::class)
class InlineEmptyProductsTest(private val host: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun hosts() = listOf(arrayOf("compose"), arrayOf("view"), arrayOf("list"))
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()

    @Test fun nullSlotsCollapseWithoutImpressions() = exercise("null")
    @Test fun missingSlotsCollapseWithoutImpressions() = exercise("missing")
    @Test fun emptySlotsRejectMixedContentWithoutImpressions() = exercise("empty")
    @Test fun productFilterRemovingAllSlotsCollapses() = exercise("filtered")
    @Test fun nonemptyProductsStillRender() = exercise("populated")
    @Test fun contentWithoutProductsStillRenders() = exercise("absent")
    @Test fun nextPageRecoversAfterRejectedProducts() = recover(false)
    @Test fun nextPageRecoversAfterEmptyResponse() = recover(true)

    private fun recover(emptyResponse: Boolean) {
        awaitInlinePortrait(compose)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        val valid = lifecycleResponse(server, "Recovered page", "row")
        val content = valid.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
        content.getJSONObject("variables").getJSONObject("frameUI").getJSONObject("container").getJSONObject("style").getJSONObject("size").remove("height")
        val rejected = JSONArray(valid.toString())
        rejected.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0).getJSONObject("products").put("slots", JSONArray())
        server.chooseResponder = { body ->
            if (body.optJSONObject("ctx")?.optString("location") == "/lifecycle") {
                if (emptyResponse) JSONArray() else rejected
            } else valid
        }
        instrumentation.runOnMainSync {
            InlineLifecycleFixture.reset(host)
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(instrumentation.targetContext, "local-recovery", "local-recovery", { events += it }, lifecycleProductBuilder)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
        }
        val scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
        try {
            startInlineLifecycle(compose)
            compose.waitUntil(5000) { server.recorded.any { it.path.endsWith("/choose") } }
            observeInlineBatch(compose) { assertEquals(0, events.count { it is ContentImpressionEvent }) }
            compose.onNodeWithText("Recovered page").assertDoesNotExist()
            instrumentation.runOnMainSync { InlineLifecycleFixture.page.value = InlineLifecycleFixture.page.value.copy(location = "/recovered") }
            compose.waitUntil(5000) { events.any { it is ContentImpressionEvent } }
            compose.onNodeWithText("Recovered page").assertIsDisplayed()
            compose.waitUntil(5000) { events.any { it is ContentVisibleImpressionEvent } }
            assertEquals(1, events.count { it is ContentImpressionEvent })
            assertEquals(1, events.count { it is ContentVisibleImpressionEvent })
        } finally {
            scenario.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            server.stop()
            instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }

    private fun exercise(mode: String) {
        awaitInlinePortrait(compose)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        val data = lifecycleResponse(server, "Empty products check", "row")
        val content = data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
        content.getJSONObject("variables").put("onLoad", JSONObject().put("action", "load"))
        content.getJSONArray("events").put(JSONObject().put("type", "load").put("urls", JSONArray().put("${server.url}/load")))
        when (mode) {
            "null" -> content.getJSONObject("products").put("slots", JSONObject.NULL)
            "missing" -> content.getJSONObject("products").remove("slots")
            "empty" -> content.getJSONObject("products").put("slots", JSONArray())
            "absent" -> content.remove("products")
        }
        server.chooseData = data
        instrumentation.runOnMainSync {
            InlineLifecycleFixture.reset(host)
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(instrumentation.targetContext, "local-empty", "local-empty", { events += it },
                productViewBuilder = lifecycleProductBuilder,
                productFilter = if (mode == "filtered") ({ _: Slot -> false }) else null)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
        }
        val scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
        try {
            startInlineLifecycle(compose)
            compose.waitUntil(5000) { events.any { it is ContentLoadEvent } }
            val rejected = mode !in listOf("populated", "absent")
            if (rejected) {
                observeInlineBatch(compose) {
                    assertEquals(0, events.count { it is ContentImpressionEvent || it is ContentVisibleImpressionEvent || it is ProductImpressionEvent })
                    assertEquals(0, server.recorded.count { it.path == "/impression" || it.path == "/visible" || it.path.startsWith("/product/") })
                }
                compose.onNodeWithText("Empty products check").assertDoesNotExist()
                if (host != "compose") scenario.onActivity { activity ->
                    fun find(view: View): View? {
                        if (view is GravityInlineView || view is GravityInlineListView) return view
                        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
                        return null
                    }
                    assertEquals(0, find(activity.window.decorView)!!.height)
                }
            } else {
                compose.onNodeWithText("Empty products check").assertIsDisplayed()
                compose.waitUntil(5000) { events.any { it is ContentVisibleImpressionEvent } }
                assertEquals(1, events.count { it is ContentImpressionEvent })
            }
            assertEquals(1, events.count { it is ContentLoadEvent })
            compose.waitUntil(5000) { server.recorded.count { it.path == "/load" } == 1 }
            assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
        } finally {
            scenario.close()
            instrumentation.runOnMainSync {
                GravitySDK.instance.dispose()
            }
            server.stop()
            instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
