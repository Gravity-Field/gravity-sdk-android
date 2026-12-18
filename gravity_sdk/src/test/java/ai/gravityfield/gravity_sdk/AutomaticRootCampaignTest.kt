package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.compositionContext
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AutomaticRootCampaignTest {
    @Test fun trackViewSkipsMalformedRootAndKeepsTheNextCampaign() = exercise(false, true)
    @Test fun triggerEventSkipsMalformedRootAndKeepsTheNextCampaign() = exercise(true, true)
    @Test fun trackViewSkipsCampaignWithoutARoot() = exercise(false, false)
    @Test fun triggerEventSkipsCampaignWithoutARoot() = exercise(true, false)

    @Test fun automaticShowUsesRequestedVariationAfterEmptySibling() = exercise(false, false, siblingVariation = true)

    private fun exercise(event: Boolean, malformedRoot: Boolean, siblingVariation: Boolean = false) = runBlocking {
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        UserIdTestProcess.start()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        host.get().setContentView(android.widget.FrameLayout(host.get()))
        val frames = BroadcastFrameClock()
        val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob() + frames)
        val recomposer = Recomposer(uiScope.coroutineContext)
        host.get().window.decorView.compositionContext = recomposer
        uiScope.launch { recomposer.runRecomposeAndApplyChanges() }
        val callbacks = CopyOnWriteArrayList<TrackingEvent>()
        val chosen = CopyOnWriteArrayList<String>()
        val prepared = CopyOnWriteArrayList<String>()
        val renderable = "{\"elements\":[{\"type\":\"text\",\"text\":\"Ready\"}]}"
        fun content(id: String, vars: String?) = JSONObject().put("contentId", id)
            .put("contentType", "native").put("deliveryMethod", "modal")
            .apply { if (vars != null) put("variables", JSONObject(vars)) }
        lateinit var server: HeadlessRecordingServer
        server = HeadlessRecordingServer { path, body ->
            if (path == "/visit" || path == "/event") {
                200 to """{"campaigns":[{"campaignId":"B","priority":1},{"campaignId":"A","priority":9,"delayTime":0}]}"""
            } else if (path == "/choose") {
                val id = body.getJSONArray("data").getJSONObject(0).getString("campaignId")
                chosen += id
                val contents = JSONArray()
                if (id == "A") {
                    if (malformedRoot) contents.put(content("A-malformed", null).put("variables", false))
                    val later = content("A", renderable).put("step", 1)
                    later.getJSONObject("variables").put("onLoad", JSONObject().put("action", "load"))
                    later.put("events", JSONArray().put(JSONObject().put("type", "load")
                        .put("urls", JSONArray().put(server.url + "/rootless-load"))))
                    contents.put(later)
                } else contents.put(content("B", renderable).put("placeholderId", "automatic-slot"))
                val payload = JSONObject().put("campaignId", id).put("experienceId", "e")
                    .put("variationId", "v").put("decisionId", "d").put("contents", contents)
                200 to JSONObject().put("data", JSONArray().put(JSONObject().put("payload", JSONArray().apply {
                    if (siblingVariation && id == "B") put(JSONObject(payload.toString()).put("campaignId", "foreign").put("contents", JSONArray()))
                    put(payload)
                }))).toString()
            } else 200 to "{}"
        }.also { it.start() }
        val page = PageContext(ContextType.OTHER, emptyList(), "/root")
        GravitySDK.initialize(host.get(), "root-key", "local", { callback ->
            callbacks += callback
        }, inAppPreparation = InAppPreparation { content, _ -> prepared += content.contentId; content })
        val sdk = GravitySDK.instance
        try {
            sdk.setOptions(null, null, server.url)
            sdk.restoreUserId("owner")
            if (event) sdk.triggerEvent(listOf(CustomEvent("test", "Test")), page, host.get())
            else sdk.trackView(page, host.get())
            val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
            withTimeout(5_000) {
                while (scope.coroutineContext[Job]!!.children.any { !it.isCompleted }) {
                    shadowOf(Looper.getMainLooper()).idle(); delay(5)
                }
            }
            assertEquals("A without a selected root must fall through to B", listOf("A", "B"), chosen.toList())
            assertEquals(listOf("B"), prepared.toList())
            assertNotNull(sdk.presentationGate.campaignId("B"))
            withTimeout(5_000) {
                while (callbacks.none { it is ContentImpressionEvent }) {
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    frames.sendFrame(System.nanoTime())
                    shadowOf(Looper.getMainLooper()).idle(); delay(5)
                }
            }
            assertEquals(listOf("B"), callbacks.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId })
            assertEquals(listOf("B"), callbacks.filterIsInstance<ContentLoadEvent>().map { it.content.contentId })
            assertFalse(server.paths.contains("/rootless-load"))
            val freshRequest = sdk.presentationGate.beginRequest(page.location, false)
            val released = sdk.presentationGate.reserve("A", freshRequest)
            assertNotNull("A rootless campaign must release its reservation", released)
            sdk.presentationGate.cancel(released!!)
        } finally {
            sdk.dispose(); UserIdTestProcess.stop(sdk); server.stop()
            host.pause().stop().destroy(); recomposer.cancel(); uiScope.cancel()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
