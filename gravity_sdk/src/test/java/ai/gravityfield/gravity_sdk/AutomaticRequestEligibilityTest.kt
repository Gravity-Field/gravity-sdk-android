package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.compositionContext
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AutomaticRequestEligibilityTest {
    @Test fun zeroDelayVisitSurvivesAnEmptySameScreenEvent() = sameScreenEvent(0, "empty")
    @Test fun delayedVisitSurvivesAnEmptySameScreenEvent() = sameScreenEvent(300, "empty")
    @Test fun zeroDelayVisitSurvivesAFailedSameScreenEvent() = sameScreenEvent(0, "failed")
    @Test fun delayedVisitSurvivesAFailedSameScreenEvent() = sameScreenEvent(300, "failed")
    @Test fun zeroDelayVisitSurvivesOtherSameScreenCampaigns() = sameScreenEvent(0, "other")
    @Test fun delayedVisitSurvivesOtherSameScreenCampaigns() = sameScreenEvent(300, "other")
    @Test fun staleVisitStopsBeforeChoose() = staleResponse(false)
    @Test fun staleEventStopsBeforeChoose() = staleResponse(true)

    private fun response(id: String) = """{"data":[{"payload":[{"campaignId":"$id","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"$id","contentType":"native","deliveryMethod":"modal","variables":{"elements":[{"type":"text","text":"Ready"}]}}]}]}]}"""
    private fun scope(sdk: GravitySDK) = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
    private suspend fun pumpUntil(condition: () -> Boolean) = withTimeout(10_000) {
        while (!condition()) { shadowOf(Looper.getMainLooper()).idle(); delay(5) }
    }
    private fun sameScreenEvent(wait: Int, outcome: String) = runBlocking {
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
        val requestedA = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val callbacks = CopyOnWriteArrayList<TrackingEvent>()
        val prepared = CopyOnWriteArrayList<String>()
        val server = HeadlessRecordingServer { path, body -> when (path) {
            "/visit" -> 200 to """{"campaigns":[{"campaignId":"A","delayTime":$wait}]}"""
            "/event" -> when (outcome) {
                "failed" -> 503 to "{}"
                "other" -> 200 to """{"campaigns":[{"campaignId":"B"}]}"""
                else -> 200 to "{\"campaigns\":[]}"
            }
            "/choose" -> {
                val id = body.getJSONArray("data").getJSONObject(0).getString("campaignId")
                if (id == "A") { requestedA.countDown(); check(releaseA.await(10, TimeUnit.SECONDS)) }
                200 to response(id)
            }
            else -> 200 to "{}"
        } }.also { it.start() }
        GravitySDK.initialize(host.get(), "same-screen-$wait-$outcome", "local", { callbacks += it },
            inAppPreparation = InAppPreparation { content, _ ->
                prepared += content.contentId
                content.takeIf { it.contentId == "A" }
            })
        val sdk = GravitySDK.instance
        try {
            sdk.setOptions(null, null, server.url); sdk.setUser("owner", "session")
            val page = PageContext(ContextType.OTHER, emptyList(), "/same")
            sdk.trackView(page, host.get())
            val visitJob = scope(sdk).coroutineContext[Job]!!.children.single()
            pumpUntil { requestedA.count == 0L }
            sdk.triggerEvent(listOf(CustomEvent("same", "Same")), page, host.get())
            pumpUntil { server.paths.contains("/event") }
            releaseA.countDown()
            pumpUntil { scope(sdk).coroutineContext[Job]!!.children.none { !it.isCompleted } }
            assertTrue(visitJob.isCompleted)
            assertTrue("A same-screen event must not invalidate the screen campaign", prepared.contains("A"))
            assertNotNull(sdk.presentationGate.campaignId("A"))
            withTimeout(5_000) {
                while (callbacks.none { it is ContentImpressionEvent }) {
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    frames.sendFrame(System.nanoTime())
                    shadowOf(Looper.getMainLooper()).idle(); delay(5)
                }
            }
            assertEquals(listOf("A"), callbacks.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId })
        } finally {
            releaseA.countDown(); sdk.dispose(); UserIdTestProcess.stop(sdk); server.stop()
            host.pause().stop().destroy(); recomposer.cancel(); uiScope.cancel()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
    private fun staleResponse(event: Boolean) = runBlocking {
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        UserIdTestProcess.start()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val clock = AtomicLong(1_000)
        val server = HeadlessRecordingServer { path, _ ->
            if (path == "/visit" || path == "/event") {
                clock.addAndGet(101)
                200 to """{"campaigns":[{"campaignId":"A"}]}"""
            } else 200 to response("A")
        }.also { it.start() }
        GravitySDK.initialize(host.get(), "stale-$event", "local", {}, inAppPreparation = InAppPreparation { _, _ -> null })
        val sdk = GravitySDK.instance
        val timeout = sdk.staleContentTimeoutMillis
        try {
            sdk.automaticPresentationClockMillis = { clock.get() }
            sdk.staleContentTimeoutMillis = 100
            sdk.setOptions(null, null, server.url); sdk.restoreUserId("owner")
            val page = PageContext(ContextType.OTHER, emptyList(), "/stale")
            if (event) sdk.triggerEvent(listOf(CustomEvent("stale", "Stale")), page, host.get()) else sdk.trackView(page, host.get())
            pumpUntil { scope(sdk).coroutineContext[Job]!!.children.none { !it.isCompleted } }
            assertEquals("A stale visit/event must not fetch content", 0, server.paths.count { it == "/choose" })
        } finally {
            sdk.staleContentTimeoutMillis = timeout; sdk.dispose(); UserIdTestProcess.stop(sdk); server.stop()
            host.pause().stop().destroy(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
