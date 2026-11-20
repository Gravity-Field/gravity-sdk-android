package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.network.GravityRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Retry-After and the configuration pause (rows 4 and 6, decisions 1, 2, 4 and 5). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventRetryAfterTest {
    private val clock = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK

    @Test fun retryAfterIsHonouredClampedAndNotCounted() = runBlocking {
        var tick = 0L; val store = MemoryEventQueueStore(listOf(queued("a", createdAt = clock)))
        var answer = status(429, listOf("120")); var sends = 0
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; answer }, now = { 0L }, retryClock = { tick }, jitter = { 0.5 })
        q.flush(force = false)
        assertEquals(0, store.entries.single().attempts)
        assertNull(store.entries.single().firstServerFailureAtMillis)
        assertEquals(PauseKind.RETRY_AFTER, q.pauseKind())
        q.flush(force = true); assertEquals(1, sends)            // flushQueue respects Retry-After (decision 4)
        tick = 119_999; q.flush(force = false); assertEquals(1, sends)
        answer = ok(); tick = 120_000; q.flush(force = false); assertTrue(store.entries.isEmpty())
    }

    @Test fun retryAfterAboveOneHourIsCapped() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = clock)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(503, listOf("7200")) }, now = { 0L },
            retryClock = { 0L }, jitter = { 0.5 })
        q.flush(force = false)
        assertEquals(3_600_000L, q.pauseRemainingMillis())
        val short = EventOutbox(MemoryEventQueueStore(listOf(queued("a", createdAt = clock))), { OfflineQueueSettings() },
            { status(429, listOf("0")) }, now = { 0L }, retryClock = { 0L }, jitter = { 0.5 })
        short.flush(force = false)
        assertEquals("Retry-After below a second waits a second", 1_000L, short.pauseRemainingMillis())
    }

    @Test fun retryAfterIsOneIncidentOnlineAndDeferred() = runBlocking {
        var tick = 0L
        var answer = status(503, listOf("30"))
        val reports = mutableListOf<QueueReport>()
        val store = MemoryEventQueueStore(listOf(queued("queued", createdAt = clock)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { answer }, now = { clock },
            onReport = { reports += it }, retryClock = { tick }, jitter = { 0.5 })
        q.flush(force = false)
        assertEquals(listOf<QueueReport>(QueueReport.ServerIncident(503, 30_000L)), reports)
        q.submit("online", clock)
        tick = 30_000; q.flush(force = false)
        assertEquals("One report per incident", 1, reports.size)
        assertTrue(store.entries.all { it.attempts == 0 })
        answer = ok(); tick = 60_000; q.flush(force = false)
        assertTrue(store.entries.isEmpty())
        answer = status(429, listOf("5"))
        q.submit("online2", clock)
        assertEquals("A delivery ends the incident; the online path opens the next one",
            listOf<QueueReport>(QueueReport.ServerIncident(503, 30_000L), QueueReport.ServerIncident(429, 5_000L)), reports)
        assertEquals(0, store.entries.single().attempts)
        assertEquals(PauseKind.RETRY_AFTER, q.pauseKind())
    }

    @Test fun configurationPausesWholeQueueWithoutDropping() = runBlocking {
        var tick = 0L; var sends = 0
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = clock), queued("b", createdAt = clock + 1)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; status(401) }, now = { clock },
            retryClock = { tick }, jitter = { 0.5 })
        val pauses = mutableListOf<Long>()
        repeat(7) {
            q.flush(force = false)
            assertEquals(PauseKind.CONFIGURATION, q.pauseKind())
            val left = q.pauseRemainingMillis()
            pauses += left
            tick += left
        }
        assertEquals(listOf(60_000L, 120_000, 300_000, 900_000, 1_800_000, 3_600_000, 3_600_000), pauses)
        assertEquals("Only the head is tried each time", 7, sends)
        assertEquals(listOf("a", "b"), store.entries.map { it.body })
        assertTrue(store.entries.all { it.attempts == 0 && it.firstServerFailureAtMillis == null })
    }

    @Test fun configurationReportIsOncePerLaunch() = runBlocking {
        var tick = 0L
        var answer = status(401)
        val reports = mutableListOf<QueueReport>()
        val launch = AtomicBoolean()
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = clock)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { answer }, now = { clock },
            onReport = { reports += it }, retryClock = { tick }, jitter = { 0.5 }, configurationReported = launch)
        q.flush(force = false)
        tick += q.pauseRemainingMillis()
        answer = status(403)
        q.flush(force = false)
        tick += q.pauseRemainingMillis()
        answer = ok(); q.flush(force = false)
        answer = status(404); q.submit("online", clock)
        // The flag is the process's: another namespace's queue does not report it again either.
        val other = EventOutbox(MemoryEventQueueStore(listOf(queued("x", createdAt = clock))), { OfflineQueueSettings() }, { status(407) },
            now = { clock }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 }, configurationReported = launch)
        other.flush(force = false)
        assertEquals(PauseKind.CONFIGURATION, other.pauseKind())
        assertEquals(listOf<QueueReport>(QueueReport.ConfigurationPause(401)), reports)
    }

    @Test fun flushLiftsServerAndConfigurationButKeepsStep() = runBlocking {
        var tick = 0L; var sends = 0
        var answer = status(503)
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = clock)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; answer }, now = { clock },
            retryClock = { tick }, jitter = { 0.5 })
        repeat(3) { q.flush(force = false); tick += q.pauseRemainingMillis() }
        q.flush(force = false)
        assertEquals(PauseKind.SERVER, q.pauseKind())
        assertEquals(4, sends)
        assertEquals(120_000L, q.pauseRemainingMillis())
        q.flush()
        assertEquals("flush() sends at once", 5, sends)
        assertEquals("The server ladder kept its step", 300_000L, q.pauseRemainingMillis())

        answer = status(401)
        q.flush()
        assertEquals(6, sends)
        assertEquals(PauseKind.CONFIGURATION, q.pauseKind())
        assertEquals(60_000L, q.pauseRemainingMillis())
        q.flush()
        assertEquals("flush() ends a configuration pause", 7, sends)
        assertEquals("The configuration ladder kept its step", 120_000L, q.pauseRemainingMillis())
    }

    @Test fun onlineConfigurationErrorStaysQueued() = runBlocking {
        val reports = mutableListOf<QueueReport>()
        val store = MemoryEventQueueStore()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(404) }, now = { clock },
            onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 }, configurationReported = AtomicBoolean())
        assertNull(q.submit("online", clock))
        assertEquals(1, q.pendingCount())
        assertEquals(0, store.entries.single().attempts)
        assertEquals(PauseKind.CONFIGURATION, q.pauseKind())
        assertEquals(60_000L, q.pauseRemainingMillis())
        assertEquals(listOf<QueueReport>(QueueReport.ConfigurationPause(404)), reports)
    }

    @Test fun onlineServerFailureDoesNotShortenRetryAfterOrConfigurationPause() = runBlocking {
        for (first in listOf(status(503, listOf("600")), status(401))) {
            val reports = mutableListOf<QueueReport>()
            var answer = first
            val store = MemoryEventQueueStore(listOf(queued("queued", createdAt = clock)))
            val q = EventOutbox(store, { OfflineQueueSettings() }, { answer }, now = { clock },
                onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 }, configurationReported = AtomicBoolean())
            q.flush(force = false)
            val kind = q.pauseKind()
            val left = q.pauseRemainingMillis()
            answer = status(503)
            q.submit("online", clock)
            assertEquals(kind, q.pauseKind())
            assertEquals("$first: an online 503 does not shorten the pause", left, q.pauseRemainingMillis())
            assertEquals("The online attempt is still counted", 1, store.entries.single { it.body == "online" }.attempts)
            assertTrue("No server incident while a longer pause runs: $reports", reports.none { it == QueueReport.ServerIncident(503, null) })
        }
    }

    @Test fun configurationFailureOfASendBeforeTheChangeSetsNoPause() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reports = mutableListOf<QueueReport>()
        var sends = 0
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = clock)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, {
            sends++
            if (sends == 1) { entered.complete(Unit); release.await(); status(401) } else ok()
        }, now = { clock }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 },
            configurationReported = AtomicBoolean())
        val pass = async(Dispatchers.IO) { q.flush(force = false) }
        withTimeout(10_000) { entered.await() }
        q.onConfigurationChanged()
        release.complete(Unit)
        withTimeout(10_000) { pass.await() }
        assertEquals("The old route's 401 is not this setup's: the pass tries again at once", 2, sends)
        assertTrue(store.entries.isEmpty())
        assertNull(q.pauseKind())
        assertTrue(reports.toString(), reports.none { it is QueueReport.ConfigurationPause })
    }

    @Test fun onlineConfigurationFailureOfASendBeforeTheChangeSetsNoPause() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reports = mutableListOf<QueueReport>()
        val store = MemoryEventQueueStore()
        val q = EventOutbox(store, { OfflineQueueSettings() }, {
            entered.complete(Unit); release.await(); status(401)
        }, now = { clock }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 },
            configurationReported = AtomicBoolean())
        val online = async(Dispatchers.IO) { q.submit("online", clock) }
        withTimeout(10_000) { entered.await() }
        q.onConfigurationChanged()
        release.complete(Unit)
        assertNull(withTimeout(10_000) { online.await() })
        assertEquals(1, store.entries.size)
        assertNull(q.pauseKind())
        assertTrue(reports.toString(), reports.none { it is QueueReport.ConfigurationPause })
    }

    @Test fun configurationChangeEndsNetworkAndConfigurationPausesButNotServerOrRetryAfter() = runBlocking {
        for ((answer, lifted) in listOf(status(401) to true, status(499) to true, status(503) to false, status(429, listOf("60")) to false)) {
            var sends = 0
            val q = EventOutbox(MemoryEventQueueStore(listOf(queued("a", createdAt = clock))), { OfflineQueueSettings() }, { sends++; answer },
                now = { clock }, retryClock = { 0L }, jitter = { 0.5 }, configurationReported = AtomicBoolean())
            q.flush(force = false)
            assertNotNull(q.pauseKind())
            q.onConfigurationChanged()
            q.flush(force = false)
            assertEquals("HTTP ${answer.status}", if (lifted) 2 else 1, sends)
        }
    }

    @Test fun settingsChangeEndsOnlyANetworkPause() = runBlocking {
        for ((answer, lifted) in listOf(status(499) to true, status(503) to false, status(401) to false)) {
            var sends = 0
            val q = EventOutbox(MemoryEventQueueStore(listOf(queued("a", createdAt = clock))), { OfflineQueueSettings() }, { sends++; answer },
                now = { clock }, retryClock = { 0L }, jitter = { 0.5 }, configurationReported = AtomicBoolean())
            q.flush(force = false)
            q.onSettingsChanged()
            q.flush(force = false)
            assertEquals("HTTP ${answer.status}", if (lifted) 2 else 1, sends)
        }
    }

    @Test fun redirectOnEventPausesQueueWithRealRedirectPlugin() = runBlocking {
        val requests = mutableListOf<String>()
        val client = HttpClient(MockEngine { request ->
            requests += request.url.toString()
            respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, "http://other/event"))
        })
        try {
            val repository = GravityRepository(suppliedClient = client, endpoint = { "http://local.test/v2" })
            val store = MemoryEventQueueStore(listOf(queued("""{"a":1}""", createdAt = clock)))
            val q = EventOutbox(store, { OfflineQueueSettings() }, { repository.sendQueuedEvent(it, "key") },
                now = { clock }, retryClock = { 0L }, jitter = { 0.5 }, configurationReported = AtomicBoolean())
            q.flush(force = false)
            assertEquals("The redirect is not followed", listOf("http://local.test/v2/event"), requests)
            assertEquals(PauseKind.CONFIGURATION, q.pauseKind())
            assertEquals(0, store.entries.single().attempts)
        } finally { client.close() }
    }
}
