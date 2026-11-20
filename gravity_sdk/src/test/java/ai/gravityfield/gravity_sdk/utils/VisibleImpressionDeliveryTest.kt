package ai.gravityfield.gravity_sdk.utils

import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class VisibleImpressionDeliveryTest {
    @Test fun concurrentCallbacksShareDeliveryAndSuccessIsNotResent() = runBlocking {
        val count = AtomicInteger()
        val delivery = VisibleImpressionDelivery(send = { count.incrementAndGet(); delay(10) })
        val results = List(30) { async(Dispatchers.Default) { delivery.deliver(listOf("event", "event")) } }.awaitAll()
        assertTrue(results.all { it })
        assertTrue(delivery.deliver(listOf("event")))
        assertEquals(1, count.get())
    }

    @Test fun transientErrorsRetryThreeTimesBeforeSuccess() = runBlocking {
        var count = 0
        val pauses = mutableListOf<Long>()
        val delivery = VisibleImpressionDelivery(send = { if (++count < 3) throw java.io.IOException() }, pause = { pauses += it })
        assertTrue(delivery.deliver(listOf("event")))
        assertEquals(3, count)
        assertEquals(listOf(250L, 1000L), pauses)
    }

    @Test fun partialFailureDoesNotResendSuccessfulUrlsOrCacheFailure() = runBlocking {
        val counts = ConcurrentHashMap<String, AtomicInteger>()
        val delivery = VisibleImpressionDelivery(send = { url ->
            val count = counts.computeIfAbsent(url) { AtomicInteger() }.incrementAndGet()
            if (url == "bad" && count <= 3) throw java.io.IOException()
        }, pause = {})
        assertFalse(delivery.deliver(listOf("good", "bad")))
        assertTrue(delivery.deliver(listOf("good", "bad")))
        assertEquals(1, counts["good"]!!.get())
        assertEquals(4, counts["bad"]!!.get())
    }

    /** "503, then a network failure" keeps the 503 as the failure to report (Flutter `_withRetry`). */
    @Test fun failureNamesTheFirstServerErrorOverLaterNetworkErrors() = runBlocking {
        var count = 0
        val delivery = VisibleImpressionDelivery(send = {
            if (++count == 1) throw ai.gravityfield.gravity_sdk.network.EngagementHttpException(503)
            throw java.net.ConnectException("refused")
        }, retryable = ai.gravityfield.gravity_sdk.network.EngagementTransport::isRetryable, pause = {})
        var failure: Throwable? = null
        assertFalse(delivery.deliver(listOf("event")) { failure = it })
        assertEquals(3, count)
        assertEquals(503, (failure as ai.gravityfield.gravity_sdk.network.EngagementHttpException).status)
    }

    @Test fun onlyNetworkFailuresNameTheLastOne() = runBlocking {
        val delivery = VisibleImpressionDelivery(send = { throw java.net.ConnectException("refused") }, pause = {})
        var failure: Throwable? = null
        assertFalse(delivery.deliver(listOf("event")) { failure = it })
        assertTrue(failure is java.net.ConnectException)
        var waiterFailure: Throwable? = null
        assertTrue(VisibleImpressionDelivery(send = {}).deliver(listOf("event")) { waiterFailure = it })
        assertNull("success reports no failure", waiterFailure)
    }

    @Test fun permanentErrorAndEmptyUrlsCannotAcknowledge() = runBlocking {
        var count = 0
        val delivery = VisibleImpressionDelivery(send = { count++; throw IllegalArgumentException() }, retryable = { false }, pause = { fail("No retry expected") })
        assertFalse(delivery.deliver(listOf("bad")))
        assertFalse(delivery.deliver(emptyList()))
        assertEquals(1, count)
    }

    @Test fun ownerCancellationReleasesWaitersAndAllowsLaterDelivery() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var count = 0
        val delivery = VisibleImpressionDelivery(send = {
            count++
            if (count == 1) { started.complete(Unit); awaitCancellation() }
        })
        val owner = launch { delivery.deliver(listOf("event")) }
        started.await()
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { delivery.deliver(listOf("event")) }
        owner.cancelAndJoin()
        assertFalse(withTimeout(1000) { waiter.await() })
        assertTrue(delivery.deliver(listOf("event")))
        assertEquals(2, count)
    }
}
