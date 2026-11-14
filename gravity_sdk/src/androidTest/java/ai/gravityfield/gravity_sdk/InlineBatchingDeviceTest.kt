package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.view.LayoutInflater
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class InlineBatchingDeviceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var server: RecordingServer
    private lateinit var clock: ChooseDeviceClock
    private lateinit var scope: CoroutineScope
    private val scheduler = TestCoroutineScheduler()
    private val callbacks = CopyOnWriteArrayList<TrackingEvent>()
    private val page = PageContext(ContextType.OTHER, emptyList(), "/inline-batching")
    private val reporting = GravitySDK.instance.errorReportingEnabled

    @Before fun setup() {
        GravitySDK.instance.errorReportingEnabled = false
        server = RecordingServer().also { it.start() }
        GravitySDK.initialize(InstrumentationRegistry.getInstrumentation().targetContext, "inline-review", "inline-review", { callbacks += it })
        GravitySDK.instance.setOptions(null, null, server.url)
        GravitySDK.instance.setUser("inline-user", "session")
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        clock = ChooseDeviceClock(scope)
    }
    @After fun cleanup() {
        compose.runOnIdle { GravitySDK.instance.dispose() }
        clock.close(); scope.cancel(); scheduler.runCurrent(); server.stop()
        GravitySDK.instance.errorReportingEnabled = reporting
    }
    private fun content(label: String): JSONArray {
        fun campaign(selector: String) = """{"selector":"$selector","payload":[{"campaignId":"$selector","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"$selector-content","contentType":"native","deliveryMethod":"inline","variables":{"elements":[{"type":"text","text":"$label-$selector"}]}}]}]}"""
        return JSONArray("[${campaign("view-slot")},${campaign("compose-slot")}]")
    }
    private fun placements() {
        compose.setContent {
            Column {
                AndroidView(factory = { context ->
                    val testContext = InstrumentationRegistry.getInstrumentation().context
                    val id = testContext.resources.getIdentifier("choose_batching_inline", "layout", testContext.packageName)
                    LayoutInflater.from(context).cloneInContext(context).inflate(testContext.resources.getXml(id), null) as GravityInlineView
                }, update = { it.init(page) }, modifier = Modifier.height(120.dp))
                GravityInlineCompose(Modifier.height(120.dp), "compose-slot", page, loader = null)
            }
        }
    }
    @Test fun viewAndComposePlacementsCoalesceOnWireAndRenderBothCampaigns() {
        server.chooseData = content("current")
        placements()
        compose.waitUntil(10_000) { clock.batcher.pendingCount == 2 }
        assertTrue(server.recorded.isEmpty())
        scheduler.advanceTimeBy(10); scheduler.runCurrent()
        compose.waitUntil(10_000) { scheduler.runCurrent(); callbacks.count { it is ContentLoadEvent } >= 2 }
        compose.onNodeWithText("current-view-slot").assertExists()
        compose.onNodeWithText("current-compose-slot").assertExists()
        assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
        val items = server.recorded.single().body.getJSONArray("data")
        assertEquals(setOf("view-slot", "compose-slot"), (0 until items.length()).map { items.getJSONObject(it).getString("selector") }.toSet())
    }
    @Test fun identityReplacementDiscardsOldViewAndComposeRenderAndRefetchesTogether() {
        server.chooseData = content("obsolete")
        placements()
        compose.waitUntil(10_000) { clock.batcher.pendingCount == 2 }
        // These independent inline fetches keep their captured POST, while their UI wrappers discard it.
        compose.runOnIdle { GravitySDK.instance.setUser("replacement", "s") }
        scheduler.advanceTimeBy(10); scheduler.runCurrent()
        compose.waitUntil(10_000) { scheduler.runCurrent(); clock.batcher.pendingCount == 2 }
        compose.onNodeWithText("obsolete-view-slot").assertDoesNotExist()
        compose.onNodeWithText("obsolete-compose-slot").assertDoesNotExist()
        assertTrue(callbacks.none { it is ContentLoadEvent })
        server.chooseData = content("fresh")
        scheduler.advanceTimeBy(10); scheduler.runCurrent()
        compose.waitUntil(10_000) { scheduler.runCurrent(); callbacks.count { it is ContentLoadEvent } >= 2 }
        compose.onNodeWithText("fresh-view-slot").assertExists()
        compose.onNodeWithText("fresh-compose-slot").assertExists()
        assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
    }
}
