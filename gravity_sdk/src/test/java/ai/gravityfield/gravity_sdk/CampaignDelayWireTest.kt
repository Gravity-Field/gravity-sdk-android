package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CampaignDelayWireTest {
    @Test fun cancellingPendingDelayReleasesReservationWithoutResettingGate() = runBlocking {
        exercise(3000000000L, cancelRequest = true)
    }
    @Test fun userChangeDuringPositiveDelayPreventsOldContentPresentation() = runBlocking {
        exercise(1500L, cancelRequest = false)
    }
    @Test fun lockingDuringDelayReleasesReservationAndAllowsANewRequest() = runBlocking {
        exercise(10_000L, cancelRequest = false, lock = true)
    }
    @Test fun expiredContentDoesNotReachPreparation() = freshness(101, 100, 0, false)
    @Test fun preparation014KeepsTheFreshnessCutoffBeforeTheHandler() {
        val vectors = org.json.JSONObject(javaClass.getResourceAsStream("/feature-parity/preparation.json")!!.bufferedReader().use { it.readText() }).getJSONArray("vectors")
        val vector = (0 until vectors.length()).map { vectors.getJSONObject(it) }.single { it.getString("id") == "PREPARATION-014" }
        assertFalse(vector.getJSONObject("expectedOutcome").getBoolean("freshnessCheckedAfterPreparation"))
        val input = vector.getJSONObject("input")
        freshness(input.getLong("fetchElapsedMillis"), input.getLong("staleContentTimeoutMillis"),
            input.getLong("delayTimeMillis"), true, true, input.getLong("handlerElapsedMillis"))
    }
    @Test fun delayExtendsTheFreshnessBudget() = freshness(150, 100, 100, true)
    @Test fun largeTimeoutAndDelayDoNotOverflow() = freshness(150, Long.MAX_VALUE, 100, true)
    @Test fun screenChangeDuringDelayPreventsOldContentPreparation() = runBlocking {
        exercise(1_500L, cancelRequest = false, screen = true)
    }
    @Test fun trackViewPreparationWaitFastNextFetchShows() = longRejectedPreparation(false, true, 100)
    @Test fun trackViewPreparationWaitSlowNextFetchRejects() = longRejectedPreparation(false, true, 11_000)
    @Test fun trackViewDelayWaitFastNextFetchShows() = longRejectedPreparation(false, false, 100)
    @Test fun trackViewDelayWaitSlowNextFetchRejects() = longRejectedPreparation(false, false, 11_000)
    @Test fun triggerEventPreparationWaitFastNextFetchShows() = longRejectedPreparation(true, true, 100)
    @Test fun triggerEventPreparationWaitSlowNextFetchRejects() = longRejectedPreparation(true, true, 11_000)
    @Test fun triggerEventDelayWaitFastNextFetchShows() = longRejectedPreparation(true, false, 100)
    @Test fun triggerEventDelayWaitSlowNextFetchRejects() = longRejectedPreparation(true, false, 11_000)
    private fun longRejectedPreparation(event: Boolean, preparationWait: Boolean, nextFetchMillis: Long) = runBlocking {
        val vectors = org.json.JSONObject(javaClass.getResourceAsStream("/feature-parity/preparation.json")!!.bufferedReader().use { it.readText() }).getJSONArray("vectors")
        val input = (0 until vectors.length()).map { vectors.getJSONObject(it) }.single { it.getString("id") == "PREPARATION-014" }.getJSONObject("input")
        val reporting = GravitySDK.instance.errorReportingEnabled; GravitySDK.instance.errorReportingEnabled = false
        UserIdTestProcess.start()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        host.get().setContentView(android.widget.FrameLayout(host.get()))
        val frames = BroadcastFrameClock()
        val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob() + frames)
        val recomposer = Recomposer(uiScope.coroutineContext)
        host.get().window.decorView.compositionContext = recomposer
        uiScope.launch { recomposer.runRecomposeAndApplyChanges() }
        val clock = AtomicLong(1_000)
        val clockOrigin = System.nanoTime()
        val candidateDelay = if (preparationWait) input.getLong("delayTimeMillis") else input.getLong("handlerElapsedMillis")
        val prepared = java.util.concurrent.CopyOnWriteArrayList<String>()
        val callbacks = java.util.concurrent.CopyOnWriteArrayList<TrackingEvent>()
        val server = HeadlessRecordingServer { path, body ->
            if (path == "/visit" || path == "/event") 200 to """{"campaigns":[{"campaignId":"A","priority":2,"delayTime":${candidateDelay}},{"campaignId":"B","priority":1}]}"""
            else {
                val id = body.getJSONArray("data").getJSONObject(0).getString("campaignId")
                clock.addAndGet(if (id == "A") input.getLong("fetchElapsedMillis") else nextFetchMillis)
                200 to """{"user":{"uid":"owner","ses":"session"},"data":[{"payload":[{"campaignId":"$id","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"$id","contentType":"native","deliveryMethod":"modal","variables":{"elements":[{"type":"text","text":"Ready $id"}]}}]}]}]}"""
            }
        }.also { it.start() }
        GravitySDK.initialize(host.get(), "fallback", "local", { callbacks += it },
            inAppPreparation = InAppPreparation(input.getLong("handlerTimeoutMillis")) { content, _ ->
                prepared += content.contentId
                if (content.contentId == "A") {
                    if (preparationWait) clock.addAndGet(input.getLong("handlerElapsedMillis"))
                    null
                } else content
            })
        val sdk = GravitySDK.instance; val previousTimeout = sdk.staleContentTimeoutMillis
        try {
            sdk.automaticPresentationClockMillis = { clock.get() + (System.nanoTime() - clockOrigin) / 1_000_000 }
            sdk.staleContentTimeoutMillis = input.getLong("staleContentTimeoutMillis")
            sdk.setOptions(null, null, server.url); sdk.restoreUserId("owner")
            val page = PageContext(ContextType.OTHER, emptyList(), "/fallback")
            if (event) sdk.triggerEvent(listOf(CustomEvent("custom", "fallback")), page, host.get())
            else sdk.trackView(page, host.get())
            val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
            val job = requireNotNull(scope.coroutineContext[Job]).children.single()
            withTimeout(candidateDelay + 10_000) {
                while (!job.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); delay(5) }
            }
            shadowOf(Looper.getMainLooper()).idle()
            val fresh = nextFetchMillis == 100L
            assertEquals("Candidate A's delay/preparation must not age B, but B fetching still must", if (fresh) listOf("A", "B") else listOf("A"), prepared.toList())
            if (fresh) assertNotNull("The next candidate must actually attach", sdk.presentationGate.campaignId("B"))
            else assertNull("B's slow fetch must prevent attachment", sdk.presentationGate.campaignId("B"))
            if (fresh) withTimeout(5_000) {
                while (callbacks.none { it is ContentImpressionEvent }) {
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    frames.sendFrame(System.nanoTime())
                    shadowOf(Looper.getMainLooper()).idle(); delay(5)
                }
            }
            assertEquals(if (fresh) listOf("B") else emptyList(), callbacks.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId })
        } finally {
            sdk.staleContentTimeoutMillis = previousTimeout; sdk.dispose(); UserIdTestProcess.stop(sdk); server.stop()
            host.pause().stop().destroy(); recomposer.cancel(); uiScope.cancel(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
    private fun freshness(elapsed: Long, timeout: Long, wait: Long, expected: Boolean, expireDuringPreparation: Boolean = false, handlerElapsed: Long = 100) = runBlocking {
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        UserIdTestProcess.start()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        activity.get().setContentView(android.widget.FrameLayout(activity.get()))
        val prepared = AtomicInteger()
        val clock = AtomicLong(1_000)
        val server = HeadlessRecordingServer { path, _ ->
            if (path == "/visit") 200 to """{"campaigns":[{"campaignId":"101","delayTime":$wait}]}"""
            else { clock.addAndGet(elapsed); 200 to """{"data":[{"payload":[{"campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"delayed","contentType":"native","deliveryMethod":"modal","variables":{"elements":[{"type":"text","text":"Hello"}]}}]}]}]}""" }
        }.also { it.start() }
        GravitySDK.initialize(activity.get(), "delay-key", "delay-section", {}, inAppPreparation = InAppPreparation { content, _ ->
            prepared.incrementAndGet()
            if (expireDuringPreparation) { clock.addAndGet(handlerElapsed); content } else null
        })
        val sdk = GravitySDK.instance
        val oldTimeout = sdk.staleContentTimeoutMillis
        try {
            sdk.automaticPresentationClockMillis = { clock.get() }
            sdk.staleContentTimeoutMillis = timeout
            sdk.setOptions(null, null, server.url); sdk.restoreUserId("owner")
            sdk.trackView(PageContext(ContextType.OTHER, emptyList(), "/freshness"), activity.get())
            val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
            val job = requireNotNull(scope.coroutineContext[Job]).children.single()
            withTimeout(10_000) { while (!job.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); delay(5) } }
            assertEquals("Preparation must obey the request age including its nonnegative campaign delay", if (expected) 1 else 0, prepared.get())
            if (expireDuringPreparation) assertNotNull("PREPARATION-014: age must not be checked again after a valid handler", sdk.presentationGate.campaignId("delayed"))
        } finally {
            sdk.staleContentTimeoutMillis = oldTimeout; sdk.dispose(); UserIdTestProcess.stop(sdk); server.stop()
            activity.pause().stop().destroy(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
    private suspend fun exercise(waitMillis: Long, cancelRequest: Boolean, lock: Boolean = false, screen: Boolean = false) {
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        UserIdTestProcess.start()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val loaded = CompletableDeferred<Unit>()
        val prepared = AtomicBoolean(false)
        val chooses = AtomicInteger()
        val server = HeadlessRecordingServer { path, _ ->
            if (path == "/choose") chooses.incrementAndGet()
            200 to if (path == "/visit") """{"campaigns":[{"campaignId":"101","delayTime":$waitMillis}]}"""
            else """{"data":[{"payload":[{"campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"delayed","contentType":"native","deliveryMethod":"modal","variables":{"elements":[{"type":"text","text":"Hello"}]}}]}]}]}"""
        }.also { it.start() }
        GravitySDK.initialize(activity.get(), "delay-key", "delay-section", {
            if (it is ContentLoadEvent) loaded.complete(Unit)
        }, inAppPreparation = InAppPreparation { _, _ -> prepared.set(true); null })
        val sdk = GravitySDK.instance
        val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
        suspend fun await(condition: () -> Boolean) = withTimeout(30000) {
            while (!condition()) { shadowOf(Looper.getMainLooper()).idle(); delay(5) }
        }
        try {
            sdk.setOptions(null, null, server.url)
            sdk.restoreUserId("before-delay")
            sdk.trackView(PageContext(ContextType.OTHER, emptyList(), "/delay"), activity.get())
            val requestJob = requireNotNull(scope.coroutineContext[Job]).children.single()
            await { loaded.isCompleted }
            if (cancelRequest) {
                val request = sdk.presentationGate.beginRequest("/delay", false)
                assertNull("Reservation must still be occupied before cancelling", sdk.presentationGate.reserve("101", request))
                requestJob.cancel() // No dispose, identity change or gate reset before the assertion below.
                await { requestJob.isCompleted }
                requestJob.join()
                assertFalse(prepared.get())
                assertNotNull("The coroutine finally must release its reservation", sdk.presentationGate.reserve("101", request))
            } else if (lock) {
                val started = System.nanoTime()
                sdk.lockPresentation()
                withTimeout(500) { await { requestJob.isCompleted } }
                val elapsed = (System.nanoTime() - started) / 1_000_000
                println("lock reservation release: ${elapsed}ms")
                assertFalse(prepared.get())
                val request = sdk.presentationGate.beginRequest("/delay", false)
                val reservation = sdk.presentationGate.reserve("101", request)
                assertNotNull("Lock must release the pending reservation before its delay finishes", reservation)
                sdk.presentationGate.cancel(reservation!!)
                sdk.unlockPresentation()
                sdk.trackView(PageContext(ContextType.OTHER, emptyList(), "/delay"), activity.get())
                await { chooses.get() == 2 }
                val nextRequest = sdk.presentationGate.beginRequest("/delay", false)
                assertNull("After unlock a new trackView must own a new reservation", sdk.presentationGate.reserve("101", nextRequest))
            } else if (screen) {
                sdk.presentationGate.beginRequest("/next", true)
                await { requestJob.isCompleted }
                assertFalse("Previous screen must not reach preparation", prepared.get())
            } else {
                sdk.restoreUserId("after-delay")
                await { requestJob.isCompleted }
                assertFalse("Old user's delayed content must not reach preparation", prepared.get())
            }
        } finally {
            sdk.dispose(); UserIdTestProcess.stop(sdk); server.stop()
            activity.pause().stop().destroy(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
