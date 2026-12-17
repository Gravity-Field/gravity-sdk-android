package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.internal.InlineViewCache
import ai.gravityfield.gravity_sdk.network.ContentResponse
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class InlineVisibilityCacheTest {
    @Test fun concurrentAcceptancesOfOneResponseShareVisibilityButNewLoadStartsFresh() {
        ChooseSdkHarness().use { h ->
            val response = ContentResponse(null, emptyList())
            val identity = h.sdk.inlineUserIdentitySnapshot()
            val accepted = CopyOnWriteArrayList<InlineViewCache>()
            val start = CountDownLatch(1)
            val callers = (1..12).map {
                thread {
                    start.await()
                    accepted += h.sdk.putInlineViewCache("slot", ChooseSdkHarness.PAGE, InlineViewCache(response), identity)
                }
            }
            start.countDown()
            callers.forEach { it.join() }
            assertEquals(12, accepted.size)
            val ledger = accepted.first().singleVisibility
            accepted.forEach { assertSame(ledger, it.singleVisibility) }
            assertSame(ledger, h.sdk.getInlineViewCache("slot", ChooseSdkHarness.PAGE)!!.singleVisibility)
            assertTrue(ledger.frame("root")); assertTrue(ledger.visible("root", 1.0))
            val fresh = h.sdk.putInlineViewCache("slot", ChooseSdkHarness.PAGE, InlineViewCache(response.copy()), identity)
            assertNotSame(ledger, fresh.singleVisibility)
            assertTrue(fresh.singleVisibility.frame("root")); assertTrue(fresh.singleVisibility.visible("root", 1.0))
        }
    }
}
