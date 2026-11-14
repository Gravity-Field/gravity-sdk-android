package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class ChooseBatchingSdkReviewTest {
    @Test fun reinitializeDuringColdStartKeepsServerUid() = runBlocking {
        ChooseSdkHarness().use { h ->
            h.sdk.resetUser()
            h.responseGate = CompletableDeferred()
            val old = async(Dispatchers.Unconfined) { h.sdk.getContentBySelector("a", ChooseSdkHarness.PAGE) }
            h.advance(10); h.until { h.responseEntered.isCompleted }
            assertTrue(h.requests.single { it.first.endsWith("/choose") }.second.getJSONObject("user").isNull("uid"))
            val replacementEvents = mutableListOf<TrackingEvent>()
            GravitySDK.initialize(h.activity.get(), "replacement-key", "replacement-section", { replacementEvents += it })
            val current = GravitySDK.instance
            val fresh = async(Dispatchers.Unconfined) { current.getContentBySelector("a", ChooseSdkHarness.PAGE) }
            h.advance(10)
            assertEquals("No second anonymous initializer", 1, h.chooseCount)
            assertFalse(fresh.isCompleted)
            h.responseGate!!.complete(Unit)
            h.until { old.isCompleted }
            h.advance(10); h.until { fresh.isCompleted }
            assertNull(old.await())
            assertNotNull(fresh.await())
            assertEquals("u", current.getUserId())
            val sent = h.requests.filter { it.first.endsWith("/choose") }
            assertEquals(2, sent.size)
            assertEquals("u", sent[1].second.getJSONObject("user").getString("uid"))
            assertEquals("s", sent[1].second.getJSONObject("user").getString("ses"))
            h.until { replacementEvents.any { it is ContentLoadEvent } }
            assertTrue(h.callbacks.isEmpty())
            assertEquals(1, replacementEvents.filterIsInstance<ContentLoadEvent>().size)
        }
    }

    @Test fun lifecycleInvalidationIsSafeForInlineMainWaiters() = runBlocking {
        for (keys in listOf(listOf("a", "b"), listOf("a", "a"))) for (initialize in listOf(false, true)) {
            ChooseSdkHarness().use { h ->
                val results = mutableListOf<Any?>()
                val callers = keys.map { key -> launch(Dispatchers.Main.immediate) { results += h.sdk.getContentBySelector(key, ChooseSdkHarness.PAGE) } }
                h.pump(); assertEquals(keys.distinct().size, h.batcher.pendingCount)
                if (initialize) GravitySDK.initialize(h.activity.get(), "replacement", "replacement", {}) else h.sdk.dispose()
                h.pump()
                assertEquals(0, h.batcher.pendingCount)
                callers.joinAll()
                assertEquals(keys.size, results.size); assertTrue(results.all { it == null })
                assertEquals(0, h.batcher.pendingCount); assertEquals(0, h.chooseCount)
                h.advance(10); assertEquals(0, h.chooseCount)
            }
        }
    }

    @Test fun reentrantOldInstanceFetchDuringInitializeCannotPost() = runBlocking {
        ChooseSdkHarness().use { h ->
            val results = mutableListOf<Any?>()
            val caller = launch(Dispatchers.Main.immediate) {
                results += h.sdk.getContentBySelector("a", ChooseSdkHarness.PAGE)
                results += h.sdk.getContentBySelector("b", ChooseSdkHarness.PAGE)
            }
            h.pump(); assertEquals(1, h.batcher.pendingCount)
            GravitySDK.initialize(h.activity.get(), "new-key", "new-section", {})
            h.pump()
            assertEquals("A resumed old-instance caller must not enqueue another fetch", 0, h.batcher.pendingCount)
            caller.join()
            h.advance(10)
            assertEquals(0, h.chooseCount); assertEquals(listOf(null, null), results)
            assertTrue(h.callbacks.isEmpty())
        }
    }

    @Test fun rawMainCallerParkedOnSessionCannotSendDuringInitialize() = runBlocking {
        ChooseSdkHarness().use { h ->
            h.sdk.resetUser()
            h.visitGate = CompletableDeferred()
            val repository = ai.gravityfield.gravity_sdk.network.GravityRepository.instance
            val owner = async(Dispatchers.Unconfined) { repository.visit(ChooseSdkHarness.PAGE, Options(), ai.gravityfield.gravity_sdk.network.GravityRepository.sessionManager.snapshot()) }
            h.until { h.visitEntered.isCompleted }
            val raw = launch(Dispatchers.Main.immediate) { assertNull(h.sdk.getContentBySelectorWithDetails("raw", ChooseSdkHarness.PAGE)) }
            h.pump()
            try {
                GravitySDK.initialize(h.activity.get(), "new-key", "new-section", {})
                h.pump()
                assertEquals("Session invalidation must not release an obsolete raw send inside initialize", 0, h.chooseCount)
            } finally {
                h.visitGate!!.complete(Unit)
                h.until { owner.isCompleted && raw.isCompleted }
                owner.await(); raw.join()
            }
            val fresh = async(Dispatchers.Unconfined) { GravitySDK.instance.getContentBySelector("fresh", ChooseSdkHarness.PAGE) }
            h.advance(10); h.until { fresh.isCompleted }
            assertNotNull("The replacement SDK must admit fresh requests", fresh.await())
            assertEquals(1, h.chooseCount)
        }
    }

    @Test fun setUserInvalidatesAutomaticVisitAndEventWaitersBeforeWindow() = runBlocking {
        for (event in listOf(false, true)) ChooseSdkHarness().use { h ->
            if (event) h.sdk.triggerEvent(listOf(CustomEvent("review", "Review")), ChooseSdkHarness.PAGE, h.activity.get())
            else h.sdk.trackView(ChooseSdkHarness.PAGE, h.activity.get())
            h.until { h.batcher.pendingCount == 1 }
            h.sdk.setUser("replacement", "session")
            h.pump()
            assertEquals("SDK must remove its automatic pending waiter immediately", 0, h.batcher.pendingCount)
            h.advance(10)
            assertEquals(0, h.chooseCount); assertTrue(h.callbacks.isEmpty()); assertTrue(h.prepared.isEmpty())
        }
    }

    @Test fun resetRemovesAutomaticWaiterButKeepsIndependentCapturedRequest() = runBlocking {
        ChooseSdkHarness().use { h ->
            h.sdk.trackView(ChooseSdkHarness.PAGE, h.activity.get())
            h.until { h.batcher.pendingCount == 1 }
            val independent = async(Dispatchers.Unconfined) { h.sdk.getContentByCampaignId("101", ChooseSdkHarness.PAGE) }
            assertEquals(1, h.batcher.pendingCount)
            h.sdk.resetUser(); h.pump()
            assertEquals(1, h.batcher.pendingCount)
            h.advance(10); h.until { independent.isCompleted }
            assertNull(independent.await()); assertEquals(1, h.chooseCount)
            assertTrue(h.callbacks.isEmpty()); assertTrue(h.prepared.isEmpty())
        }
    }

    @Test fun stalePublicSelectorAndCampaignWrappersSuppressLoadCallbacks() = runBlocking {
        for (campaign in listOf(false, true)) ChooseSdkHarness().use { h ->
            h.responseGate = CompletableDeferred()
            val pending = async(Dispatchers.Unconfined) {
                if (campaign) h.sdk.getContentByCampaignId("101", ChooseSdkHarness.PAGE)
                else h.sdk.getContentBySelector("a", ChooseSdkHarness.PAGE)
            }
            h.advance(10); h.until { h.responseEntered.isCompleted }
            h.sdk.setUser("replacement", "s")
            h.responseGate!!.complete(Unit); h.until { pending.isCompleted }
            assertNull(pending.await()); assertTrue(h.callbacks.isEmpty()); assertTrue(h.prepared.isEmpty())
            assertEquals(1, h.chooseCount)
        }
    }

    @Test fun noShowAndAutomaticChooseRemainIndependent() = runBlocking {
        ChooseSdkHarness().use { h ->
            h.sdk.trackView(ChooseSdkHarness.PAGE, h.activity.get())
            h.until { h.batcher.pendingCount == 1 }
            val noShow = async(Dispatchers.Unconfined) { h.sdk.trackViewNoShow(ChooseSdkHarness.PAGE) }
            h.until { noShow.isCompleted }
            assertNotNull(noShow.await()); assertEquals(1, h.chooseCount)
            h.sdk.setUser("replacement", "s"); h.advance(10)
            assertEquals(1, h.chooseCount)
            assertTrue(h.prepared.isEmpty()); assertTrue(h.callbacks.none { it is ContentImpressionEvent })
        }
    }
}
