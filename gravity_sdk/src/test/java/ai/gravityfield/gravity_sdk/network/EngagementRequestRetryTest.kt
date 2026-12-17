package ai.gravityfield.gravity_sdk.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EngagementRequestRetryTest {
    @Test fun transientNetworkAndRetryableStatusesUseOneTwoFourSecondPauses() = runTest {
        for (error in listOf(java.io.IOException(), java.net.SocketTimeoutException(),
            EngagementHttpException(408), EngagementHttpException(429), EngagementHttpException(503))) {
            var now = 0L
            var attempts = 0
            val pauses = mutableListOf<Long>()
            val retry = EngagementRequestRetry(now = { now }, pause = { pauses += it; now += it })
            try { retry.send { attempts++; throw error }; fail("Expected final failure") }
            catch (final: Exception) { assertSame(error, final) }
            assertEquals(4, attempts)
            assertEquals(listOf(1000L, 2000L, 4000L), pauses)
        }
    }

    @Test fun permanentFailuresAndCancellationAreNeverRetried() = runTest {
        for (error in listOf(EngagementHttpException(400), EngagementHttpException(401), EngagementHttpException(404),
            IllegalArgumentException(), java.net.URISyntaxException("bad", "bad"),
            kotlinx.serialization.SerializationException(), CancellationException())) {
            var attempts = 0
            try {
                EngagementRequestRetry(pause = { fail("Permanent failure must not pause") }).send { attempts++; throw error }
                fail("Expected failure")
            } catch (final: Exception) { assertSame(error, final) }
            assertEquals(1, attempts)
        }
    }

    @Test fun nextPauseMustFitInsideTheTenSecondBudget() = runTest {
        var now = 0L
        var attempts = 0
        val pauses = mutableListOf<Long>()
        try {
            EngagementRequestRetry(now = { now }, pause = { pauses += it; now += it }).send {
                attempts++; now += 4000; throw java.io.IOException()
            }
            fail("Expected failure")
        } catch (_: java.io.IOException) { }
        assertEquals(2, attempts)
        assertEquals(listOf(1000L), pauses)
    }

    @Test fun cancellationDuringPausePreventsTheNextAttempt() = runTest {
        var attempts = 0
        val job = launch {
            EngagementRequestRetry().send { attempts++; throw java.io.IOException() }
        }
        runCurrent()
        job.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(1, attempts)
    }

    @Test fun failedUrlDoesNotPreventLaterUrlsAndDurableCallsBypassRetry() = runTest {
        for (retry in listOf(true, false)) {
            val hits = mutableListOf<String>()
            val client = HttpClient(MockEngine(MockEngineConfig().apply {
                dispatcher = UnconfinedTestDispatcher(testScheduler)
                addHandler { request ->
                    hits += request.url.encodedPath
                    respond("", if (request.url.encodedPath == "/bad") HttpStatusCode.ServiceUnavailable else HttpStatusCode.NoContent)
                }
            }))
            try {
                try {
                    GravityRepository(suppliedClient = client).trackEngagementEvent(
                        listOf("http://127.0.0.1/good", "http://127.0.0.1/bad", "http://127.0.0.1/last"), "key", retry)
                    fail("Expected final failure")
                } catch (_: EngagementHttpException) { }
                assertEquals(1, hits.count { it == "/good" })
                assertEquals(1, hits.count { it == "/last" })
                assertEquals(if (retry) 4 else 1, hits.count { it == "/bad" })
            } finally { client.close() }
        }
    }

    @Test fun retriesEachFailedUrlWithoutRepeatingAcknowledgedUrlsOrSkippingLaterOnes() = runTest {
        val hits = mutableListOf<String>()
        var currentKey = "original"
        val client = HttpClient(MockEngine(MockEngineConfig().apply {
            dispatcher = UnconfinedTestDispatcher(testScheduler)
            addHandler { request ->
                val path = request.url.encodedPath
                hits += path
                assertEquals("Bearer original", request.headers["Authorization"])
                currentKey = "replacement"
                respond("", if (path == "/retry" && hits.count { it == path } < 4)
                    HttpStatusCode.ServiceUnavailable else HttpStatusCode.NoContent)
            }
        }))
        try {
            val repository = GravityRepository(suppliedClient = client, apiKey = { currentKey })
            repository.trackEngagementEvent(listOf("http://127.0.0.1/ok", "http://127.0.0.1/retry", "http://127.0.0.1/last"))
            assertEquals(listOf("/ok", "/retry", "/retry", "/retry", "/retry", "/last"), hits)
            assertEquals(7000, currentTime)
        } finally { client.close() }
    }
}
