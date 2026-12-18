package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import androidx.compose.ui.test.*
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
class InlinePlaceholderRootDeviceTest(private val host: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun hosts() = listOf(arrayOf("compose"), arrayOf("view"), arrayOf("list"))
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()

    @Test fun placeholderOnlyIsHiddenInSingleAndShownInList() = exercise(false)
    @Test fun singleSelectsUnaddressedRootFromLaterPayload() = exercise(true)

    private fun exercise(includeRoot: Boolean) {
        awaitInlinePortrait(compose)
        val ins = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        val data = lifecycleResponse(server, "Addressed")
        val variation = data.getJSONObject(0).getJSONArray("payload").getJSONObject(0)
        val addressed = variation.getJSONArray("contents").getJSONObject(0)
        addressed.put("contentId", "addressed").put("placeholderId", "slot")
        addressed.remove("products")
        addressed.getJSONObject("variables").getJSONObject("frameUI").getJSONObject("container").getJSONObject("style").getJSONObject("size").put("width", 140).put("height", 100)
        if (includeRoot) {
            val next = JSONObject(variation.toString())
            val root = next.getJSONArray("contents").getJSONObject(0)
            root.put("contentId", "root").remove("placeholderId")
            root.getJSONObject("variables").getJSONArray("elements").getJSONObject(0).put("text", "Unaddressed")
            data.getJSONObject(0).getJSONArray("payload").put(next)
        }
        server.chooseData = data
        ins.runOnMainSync {
            InlineLifecycleFixture.reset(host)
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(ins.targetContext, "local-placeholder", "local-placeholder", { events += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
        }
        val scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
        try {
            startInlineLifecycle(compose)
            compose.waitUntil(5000) { events.count { it is ContentLoadEvent } == if (includeRoot) 2 else 1 }
            val expected = if (host == "list") (if (includeRoot) 2 else 1) else if (includeRoot) 1 else 0
            if (expected > 0) compose.waitUntil(5000) {
                events.count { it is ContentImpressionEvent } == expected && events.count { it is ContentVisibleImpressionEvent } == expected &&
                    server.recorded.count { it.path == "/impression" } == expected && server.recorded.count { it.path == "/visible" } == expected
            }
            observeInlineBatch(compose) {
                assertEquals(expected, events.count { it is ContentImpressionEvent })
                assertEquals(expected, events.count { it is ContentVisibleImpressionEvent })
                assertEquals(expected, server.recorded.count { it.path == "/impression" })
                assertEquals(expected, server.recorded.count { it.path == "/visible" })
            }
            if (host == "list") compose.onNodeWithText("Addressed").assertIsDisplayed()
            else compose.onNodeWithText("Addressed").assertDoesNotExist()
            if (includeRoot) compose.onNodeWithText("Unaddressed").assertIsDisplayed()
            assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
            assertEquals(0, events.count { it is ProductImpressionEvent })
            android.util.Log.i("InlinePlaceholder", "$host root=$includeRoot choose=1 loads=${events.count { it is ContentLoadEvent }} ordinary=$expected visible=$expected wireImpression=${server.recorded.count { it.path == "/impression" }} wireVisible=${server.recorded.count { it.path == "/visible" }}")
        } finally {
            scenario.close()
            ins.runOnMainSync { GravitySDK.instance.dispose() }
            server.stop()
            ins.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
