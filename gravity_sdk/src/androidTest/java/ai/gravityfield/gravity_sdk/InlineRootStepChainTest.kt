package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import ai.gravityfield.gravity_sdk.ui.GravityInlineListView
import android.view.LayoutInflater
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(Parameterized::class)
class InlineRootStepChainTest(private val host: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun hosts() = listOf(arrayOf("compose"), arrayOf("view"), arrayOf("list"))
    }
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val configuration = SdkConfigurationRule()

    @Test fun rootOpensFourReplacingWindowsAndRemainsAfterFinalClose() {
        val server = RecordingServer().also { it.start() }
        val events = CopyOnWriteArrayList<TrackingEvent>()
        fun content(step: Int?, delivery: String, label: String, next: Int?): JSONObject = JSONObject()
            .put("contentId", if (step == null) "root" else "step-$step")
            .put("contentType", "native").put("deliveryMethod", delivery)
            .apply { if (step != null) put("step", step).put("placeholderId", "window-slot") }
            .put("events", JSONArray().put(JSONObject().put("type", "impression").put("urls", JSONArray())))
            .put("variables", JSONObject().put("onImpression", JSONObject().put("action", "impression"))
                .put("frameUI", JSONObject(mapOf("container" to mapOf("style" to mapOf("size" to mapOf("width" to 240, "height" to 120))))))
                .put("elements", JSONArray().put(JSONObject().put("type", "button").put("text", label)
                    .put("onClick", JSONObject().put("action", if (next == null) "close" else "open_step")
                        .apply { if (next != null) put("step", next) }))))
        val contents = JSONArray()
            .put(content(null, "inline", "Open root", 1))
            .put(content(1, "bottom_sheet", "Step one", 2))
            .put(content(2, "modal", "Step two", 3))
            .put(content(3, "full_screen", "Step three", 4))
            .put(content(4, "bottom_sheet", "Finish step four", null))
        server.chooseData = JSONArray().put(JSONObject().put("payload", JSONArray().put(JSONObject()
            .put("campaignId", "chain").put("experienceId", "e").put("variationId", "v").put("decisionId", "d")
            .put("contents", contents))))
        rule.runOnUiThread {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(rule.activity, "local-root", "local-root", { events += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
        }
        val page = PageContext(ContextType.OTHER, emptyList(), "/root")
        try {
            rule.setContent {
                if (host == "compose") GravityInlineCompose(Modifier.width(240.dp).height(120.dp), "context-slot", page, null)
                else AndroidView(factory = { context ->
                    val layout = if (host == "list") ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list else ai.gravityfield.gravity_sdk.test.R.layout.inline_context
                    LayoutInflater.from(context).inflate(layout, null).apply {
                        when (this) {
                            is GravityInlineView -> init(page)
                            is GravityInlineListView -> init(page)
                        }
                    }
                }, modifier = Modifier.width(240.dp).height(120.dp))
            }
            fun await(label: String) {
                rule.waitUntil(5000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText(label).assertIsDisplayed()
            }
            await("Open root")
            val labels = listOf("Open root", "Step one", "Step two", "Step three", "Finish step four")
            labels.forEachIndexed { index, label ->
                rule.onNodeWithText(label).performClick()
                if (index < labels.lastIndex) {
                    await(labels[index + 1])
                    if (index > 0) rule.onNodeWithText(label).assertDoesNotExist()
                }
            }
            await("Open root")
            rule.onNodeWithText("Finish step four").assertDoesNotExist()
            rule.waitUntil(5000) { events.filterIsInstance<ContentImpressionEvent>().size == 5 }
            assertEquals(listOf("root", "step-1", "step-2", "step-3", "step-4"), events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId })
            assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
        } finally {
            rule.runOnUiThread { GravitySDK.instance.dispose() }
            server.stop()
        }
    }
}
