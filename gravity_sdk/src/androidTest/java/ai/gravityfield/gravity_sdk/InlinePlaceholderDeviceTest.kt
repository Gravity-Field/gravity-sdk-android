package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class InlinePlaceholderDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun placeholderAndRulesReloadTogetherWhileUnmatchedPlacementStaysEmpty() {
        val server = RecordingServer().also { it.start() }
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val shown = CopyOnWriteArrayList<String>()
        val loaded = java.util.concurrent.atomic.AtomicInteger()
        try {
            server.chooseData = JSONArray("""[{"selector":"slot","payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"first","placeholderId":"p1","contentType":"native","deliveryMethod":"inline","variables":{"elements":[]}},{"contentId":"second","placeholderId":"p2","contentType":"native","deliveryMethod":"inline","variables":{"elements":[]}},{"contentId":"default","contentType":"native","deliveryMethod":"inline","variables":{"elements":[]}}]}]}]""")
            GravitySDK.initialize(rule.activity, "placeholder-device", "section", {
                if (it is ContentImpressionEvent) shown += it.content.contentId
                if (it is ContentLoadEvent) loaded.incrementAndGet()
            })
            GravitySDK.instance.setOptions(null, null, server.url)
            runBlocking { GravitySDK.instance.restoreUserId("u") }
            var selection by mutableStateOf<Pair<Int, String?>>(7 to "p1")
            rule.setContent {
                GravityInlineCompose(Modifier, "slot", PageContext(ContextType.OTHER, emptyList(), "inline"), null,
                    rules = listOf(RtRule("recommend", emptyList(), id = selection.first)), placeholderId = selection.second)
            }
            rule.waitUntil(15_000) { shown.size >= 1 }
            rule.runOnIdle { selection = 9 to "p2" }
            rule.waitUntil(15_000) { shown.size >= 2 }
            val beforeMissing = loaded.get()
            rule.runOnIdle { selection = 11 to "missing" }
            rule.waitUntil(15_000) { server.recorded.any { it.path.endsWith("/choose") &&
                it.body.getJSONArray("data").getJSONObject(0).getJSONArray("rules").getJSONObject(0).getInt("id") == 11 } }
            rule.waitUntil(15_000) { loaded.get() > beforeMissing }
            rule.waitForIdle()
            assertEquals(listOf("first", "second"), shown.toList())
            rule.runOnIdle { selection = 13 to null }
            rule.waitUntil(15_000) { shown.size >= 3 }
            assertEquals(listOf("first", "second", "default"), shown.toList())
            assertEquals(listOf(7, 9, 11, 13), server.recorded.filter { it.path.endsWith("/choose") }
                .map { it.body.getJSONArray("data").getJSONObject(0).getJSONArray("rules").getJSONObject(0).getInt("id") })
        } finally {
            GravitySDK.instance.dispose()
            server.stop()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
