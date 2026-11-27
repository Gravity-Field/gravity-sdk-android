package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.ErrorReportLimiter
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import ai.gravityfield.gravity_sdk.utils.Logger
import android.app.Application
import java.io.File
import java.io.IOException
import java.net.URISyntaxException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Retry rule A: network and server pauses, the 10 attempts / 24 h budget, local failures and the online path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventRetryRuleTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @get:Rule val temporary = TemporaryFolder()

    // A set wall clock: before it no first server failure time is recorded.
    private val set = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK

    private fun List<QueueReport>.drops() =
        filterIsInstance<QueueReport.Dropped>().map { Triple(it.reason, it.count, it.status) }

    @Test fun serverFailureIsDroppedOnlyAfterTenAttemptsAndTwentyFourHours() = runBlocking {
        var now = set; var tick = 0L
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = set)))
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(503) }, now = { now },
            onReport = { reports += it }, retryClock = { tick }, jitter = { 0.5 })
        repeat(10) { q.flush(); tick += 1_800_000 }
        assertEquals(10, store.entries.single().attempts)
        assertEquals(set, store.entries.single().firstServerFailureAtMillis)
        now = set + 86_399_999; q.flush(); assertEquals(1, store.entries.size)
        assertEquals(11, store.entries.single().attempts)
        now = set + 86_400_000; tick += 1_800_000; q.flush()
        assertTrue(store.entries.isEmpty())
        assertEquals(listOf(Triple(DropReason.RETRY_BUDGET, 1, null)), reports.drops())
        assertTrue("Deferred server failures are not reported one by one: $reports",
            reports.none { it is QueueReport.ServerIncident })
    }

    @Test fun tenAttemptsAloneDoNotDropAnEntry() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = 0L, attempts = 40, firstFailure = 0L)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(500) }, now = { 86_399_999L },
            retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        assertEquals(41, store.entries.single().attempts)
    }

    @Test fun firstServerFailureIsNotRecordedBeforeTheClockIsSet() = runBlocking {
        var now = 1_000L; var tick = 0L
        // Created at a time the device has not reached yet: kept, as the clock is not set.
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = set, attempts = 20)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(503) }, now = { now },
            retryClock = { tick }, jitter = { 0.5 })
        q.flush()
        assertEquals(21, store.entries.single().attempts)
        assertNull("A clock that is not set yet is no time to start the budget from", store.entries.single().firstServerFailureAtMillis)
        now = 86_400_000L * 3; tick += 1_800_000; q.flush()
        assertEquals("No budget runs without a first failure time", 1, store.entries.size)
        now = set + 5; tick += 1_800_000; q.flush()
        assertEquals(set + 5, store.entries.single().firstServerFailureAtMillis)
    }

    @Test fun wallClockMovedBackDoesNotShortenRetryBudget() = runBlocking {
        // The brief's values: the first failure is a day ahead of the clock.
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = 0L, attempts = 12, firstFailure = 86_400_000L)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(503) }, now = { 0L },
            retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        assertEquals(13, store.entries.single().attempts)

        // A synced clock moved back a day: the first failure is taken as now, so the budget
        // runs 24 h from now, not from a time that has not come yet.
        val base = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK + 10 * 86_400_000L
        var now = base
        var tick = 0L
        val moved = MemoryEventQueueStore(listOf(queued("b", createdAt = base, attempts = 12, firstFailure = base + 86_400_000L)))
        val r = EventOutbox(moved, { OfflineQueueSettings() }, { status(503) }, now = { now },
            retryClock = { tick }, jitter = { 0.5 })
        r.flush()
        assertEquals(base, moved.entries.single().firstServerFailureAtMillis)
        now = base + 86_399_999; tick += 1_800_000; r.flush()
        assertEquals(1, moved.entries.size)
        now = base + 86_400_000; tick += 1_800_000; r.flush()
        assertTrue(moved.entries.isEmpty())
    }

    @Test fun firstServerFailureSurvivesRewriteAndRestart() = runBlocking {
        val file = File(temporary.root, "queue.json")
        FileEventQueueStore(file).write(listOf(QueuedEvent(body = """{"user":{},"data":[]}""", createdAtMillis = set + 1_000L)))
        val first = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, { status(503) }, now = { set + 2_000L },
            retryClock = { 0L }, jitter = { 0.5 })
        first.flush()
        assertEquals(set + 2_000L, FileEventQueueStore(file).read().single().firstServerFailureAtMillis)

        val proposed = """{"user":{"uid":"bound"},"data":[]}"""
        var sent: QueuedEvent? = null
        val restarted = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, { sent = it; status(503) },
            now = { set + 3_000L }, retryClock = { 0L }, jitter = { 0.5 },
            replay = { _, resolve -> resolve(proposed)?.let { sent = it; status(503) } })
        restarted.flush()
        val stored = FileEventQueueStore(file).read().single()
        assertEquals("The send rewrote the stored body", proposed, sent?.body)
        assertEquals(proposed, stored.body)
        assertEquals(2, stored.attempts)
        assertEquals(set + 2_000L, stored.firstServerFailureAtMillis)
    }

    @Test fun networkFailuresAreNotCounted() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("a")))
        var sends = 0
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; throw IOException("offline") }, now = { 1_000L },
            retryClock = { 0L }, jitter = { 0.5 })
        repeat(20) { q.flush() }
        assertEquals(20, sends)
        assertEquals(0, store.entries.single().attempts)
        assertNull(store.entries.single().firstServerFailureAtMillis)
        assertEquals(PauseKind.NETWORK, q.pauseKind())
        // HTTP 499 is a network failure too.
        val gone = MemoryEventQueueStore(listOf(queued("b")))
        val r = EventOutbox(gone, { OfflineQueueSettings() }, { status(499) }, now = { 1_000L }, retryClock = { 0L }, jitter = { 0.5 })
        r.flush()
        assertEquals(0, gone.entries.single().attempts)
        assertEquals(PauseKind.NETWORK, r.pauseKind())
    }

    @Test fun localExceptionIsCountedAndBudgeted() = runBlocking {
        var now = set; var tick = 0L
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = set)))
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { throw IllegalStateException("boom") }, now = { now },
            onReport = { reports += it }, retryClock = { tick }, jitter = { 0.5 })
        q.flush(force = false)
        assertEquals(1, store.entries.single().attempts)
        assertEquals(set, store.entries.single().firstServerFailureAtMillis)
        assertEquals(PauseKind.SERVER, q.pauseKind())
        assertEquals(5_000L, q.pauseRemainingMillis())
        assertEquals(listOf<QueueReport>(QueueReport.LocalFailure("IllegalStateException")), reports)
        repeat(8) { q.flush(); tick += 1_800_000 }
        assertEquals(9, store.entries.single().attempts)
        now = set + 86_400_000; q.flush()
        assertTrue(store.entries.isEmpty())
        assertEquals(listOf(Triple(DropReason.RETRY_BUDGET, 1, null)), reports.drops())
    }

    @Test fun invalidProxyUrlKeepsTheQueue() = runBlocking {
        val sessions = SessionManager(object : UserIdStorage {
            override fun read() = "uid"
            override fun write(uid: String) = Unit
            override fun remove() = Unit
        })
        for (endpoint in listOf("not-a-url", "http://bad host/v2", "ftp://example.com")) {
            val repo = GravityRepository(sessions = sessions, section = { "section" },
                device = { Device("agent", "device", null, null) }, endpoint = { endpoint },
                errorEndpoint = { "http://127.0.0.1:9/error" })
            val reports = mutableListOf<QueueReport>()
            val store = MemoryEventQueueStore(listOf(queued("a"), queued("b")))
            val q = EventOutbox(store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") }, now = { 1_000L },
                onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
            q.flush(force = false)
            assertEquals(endpoint, listOf("a", "b"), store.entries.map { it.body })
            assertEquals(endpoint, listOf(1, 0), store.entries.map { it.attempts })
            assertTrue(endpoint, reports.drops().isEmpty())
            val local = reports.single() as QueueReport.LocalFailure
            assertTrue(endpoint, local.type == "IllegalArgumentException" || local.type == URISyntaxException::class.java.simpleName)
            assertEquals(PauseKind.SERVER, q.pauseKind())
        }
    }

    @Test fun rejectedDropsOnlyThatEntry() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = 1_000L), queued("b", createdAt = 1_001L)))
        val reports = mutableListOf<QueueReport>()
        val seen = mutableListOf<String>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, {
            seen += it.body; if (it.body == "a") status(400) else ok()
        }, now = { 2_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush(force = false)
        assertEquals(listOf("a", "b"), seen)
        assertTrue(store.entries.isEmpty())
        assertEquals(listOf(Triple(DropReason.REJECTED, 1, 400)), reports.drops())
    }

    @Test fun foregroundAndSuccessDoNotEndServerPause() = runBlocking {
        var tick = 0L; var sends = 0
        var answer = status(503)
        val store = MemoryEventQueueStore(listOf(queued("a")))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; answer }, now = { 1_000L },
            retryClock = { tick }, jitter = { 0.5 })
        q.flush(force = false)
        assertEquals(1, sends)
        q.setForeground(false); q.setForeground(true); q.onRequestSucceeded()
        tick = 4_999; q.flush(force = false)
        assertEquals("Neither signal ends a server pause (row 3)", 1, sends)
        answer = ok()
        tick = 5_000; q.flush(force = false)
        assertEquals(2, sends)
        assertTrue(store.entries.isEmpty())

        // Each of them does end a network pause.
        for (signal in listOf<(EventOutbox) -> Unit>({ it.setForeground(false); it.setForeground(true) }, { it.onRequestSucceeded() })) {
            var calls = 0
            val net = MemoryEventQueueStore(listOf(queued("n")))
            val r = EventOutbox(net, { OfflineQueueSettings() }, { calls++; if (calls == 1) throw IOException() else ok() },
                now = { 1_000L }, retryClock = { 0L }, jitter = { 0.5 })
            r.flush(force = false)
            r.flush(force = false)
            assertEquals(1, calls)
            signal(r)
            r.flush(force = false)
            assertEquals(2, calls)
            assertTrue(net.entries.isEmpty())
        }
    }

    @Test fun anonymousPreSendFailureIsNotCounted() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("a")))
        var sends = 0
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; ok() }, now = { 1_000L },
            retryClock = { 0L }, jitter = { 0.5 }, replay = { _, _ -> null })
        q.flush(force = false)
        assertEquals(0, sends)
        assertEquals(0, store.entries.single().attempts)
        assertNull(store.entries.single().firstServerFailureAtMillis)
        assertEquals(PauseKind.NETWORK, q.pauseKind())
    }

    @Test fun exhaustedEntryDoesNotPauseTheNextOne() = runBlocking {
        val store = MemoryEventQueueStore(listOf(
            queued("exhausted", createdAt = 86_400_000L, attempts = 9, firstFailure = 0L),
            queued("next", createdAt = 86_400_001L),
        ))
        val seen = mutableListOf<String>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, {
            seen += it.body; if (it.body == "exhausted") status(503) else ok()
        }, now = { 86_400_002L }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush(force = false)
        assertEquals(listOf("exhausted", "next"), seen)
        assertTrue(store.entries.isEmpty())
        assertNull(q.pauseKind())
    }

    @Test fun onlineServerFailureIsOneAttemptQueuedWithoutImmediateDrain() = runBlocking {
        var tick = 0L; var sends = 0
        val store = MemoryEventQueueStore()
        val reports = mutableListOf<QueueReport>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; status(503) }, now = { set + 7_000L },
            onReport = { synchronized(reports) { reports += it } }, retryClock = { tick }, jitter = { 0.5 })
        try {
            q.start(scope)
            assertNull(q.submit("online", set + 7_000L))
            delay(300)
            assertEquals("One online attempt and no drain right after it", 1, sends)
            val entry = store.entries.single()
            assertEquals(1, entry.attempts)
            assertEquals(set + 7_000L, entry.firstServerFailureAtMillis)
            assertEquals(PauseKind.SERVER, q.pauseKind())
            assertEquals(5_000L, q.pauseRemainingMillis())
            assertEquals(listOf<QueueReport>(QueueReport.ServerIncident(503, null)), synchronized(reports) { reports.toList() })
        } finally { scope.cancel() }
    }

    @Test fun onlineServerFailuresShareOneIncidentUntilADelivery() = runBlocking {
        var tick = 0L
        var answer = status(503)
        val reports = mutableListOf<QueueReport>()
        val store = MemoryEventQueueStore()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { answer }, now = { 1_000L },
            onReport = { reports += it }, retryClock = { tick }, jitter = { 0.5 })
        repeat(3) { q.submit("o$it", 1_000L) }
        assertEquals(listOf<QueueReport>(QueueReport.ServerIncident(503, null)), reports)
        assertEquals("The running pause keeps its step", 5_000L, q.pauseRemainingMillis())
        tick = 5_000
        q.flush(force = false)
        assertEquals("A queued failure adds no report", 1, reports.size)
        assertEquals(15_000L, q.pauseRemainingMillis())
        answer = ok()
        q.flush()
        assertTrue(store.entries.isEmpty())
        answer = status(500)
        q.submit("after", 1_000L)
        assertEquals(listOf<QueueReport>(QueueReport.ServerIncident(503, null), QueueReport.ServerIncident(500, null)), reports)
        assertEquals("A delivery restarted the server ladder", 5_000L, q.pauseRemainingMillis())
    }

    @Test fun onlineLocalFailureIsCountedWithoutIncident() = runBlocking {
        val store = MemoryEventQueueStore()
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { throw IllegalStateException("boom") }, now = { set + 1_000L },
            onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        assertNull(q.submit("online", set + 1_000L))
        assertEquals(1, store.entries.single().attempts)
        assertEquals(set + 1_000L, store.entries.single().firstServerFailureAtMillis)
        assertEquals(PauseKind.SERVER, q.pauseKind())
        assertEquals(listOf<QueueReport>(QueueReport.LocalFailure("IllegalStateException")), reports)
    }

    @Test fun onlineServerFailureReplacesANetworkPause() = runBlocking {
        var tick = 0L
        var fail: () -> EventDeliveryResponse = { throw IOException() }
        val store = MemoryEventQueueStore(listOf(queued("queued")))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { fail() }, now = { 1_000L },
            retryClock = { tick }, jitter = { 0.5 })
        repeat(5) { q.flush(force = false); tick += q.pauseRemainingMillis() }
        q.flush(force = false)
        assertEquals(PauseKind.NETWORK, q.pauseKind())
        assertEquals(900_000L, q.pauseRemainingMillis())
        fail = { status(503) }
        q.submit("online", 1_000L)
        assertEquals("A server answer replaces the network pause (P11)", PauseKind.SERVER, q.pauseKind())
        assertEquals(5_000L, q.pauseRemainingMillis())
        q.onRequestSucceeded()
        assertEquals(PauseKind.SERVER, q.pauseKind())
    }

    @Test fun aPassDoesNotCutShortALongerPauseSetOnline() = runBlocking {
        var tick = 0L
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val store = MemoryEventQueueStore(listOf(queued("queued", createdAt = 1_000L)))
        val q = EventOutbox(store, { OfflineQueueSettings() }, {
            if (it.body == "queued") { entered.complete(Unit); release.await(); throw IOException() }
            status(503)
        }, now = { 2_000L }, retryClock = { tick }, jitter = { 0.5 })
        q.submit("o1", 2_000L)                 // server pause 5 s
        tick = 5_000; q.submit("o2", 2_000L)   // 15 s, ends at 20 s
        tick = 20_000
        val pass = async(Dispatchers.IO) { q.flush(force = false) }
        withTimeout(10_000) { entered.await() }
        q.submit("o3", 2_000L)                 // 45 s, ends at 65 s
        tick = 21_000
        release.complete(Unit)
        pass.await()
        assertEquals("The queued network failure keeps the longer server pause", PauseKind.SERVER, q.pauseKind())
        assertEquals(44_000L, q.pauseRemainingMillis())
    }

    @Test fun sentrySuccessDoesNotWakeQueue() = runBlocking<Unit> {
        val previousReporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val application = RuntimeEnvironment.getApplication() as Application
        val key = "retry-rule-${UUID.randomUUID()}"
        val section = "retry-rule"
        val errorHits = AtomicInteger()
        val eventStatus = AtomicInteger(499)
        val server = HeadlessRecordingServer { path, _ ->
            when (path) {
                "/event" -> eventStatus.get() to "{}"
                "/error" -> { errorHits.incrementAndGet(); 200 to "{}" }
                else -> 404 to "{}"
            }
        }.also { it.start() }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest((key + "\u0000" + section).toByteArray()).joinToString("") { "%02x".format(it) }
        val repo = GravityRepository.instance
        // The SDK's own registry and transport; only monotonic time is fixed.
        val queue = EventOutbox.open(application.applicationInfo.dataDir + ":" + hash) {
            EventOutbox(
                FileEventQueueStore(File(application.noBackupFilesDir, "gravity-events/$hash.json")),
                { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, key) },
                retryClock = { 0L }, jitter = { 0.5 },
            )
        }
        GravitySDK.initialize(application, key, section, {})
        val sdk = GravitySDK.instance
        try {
            sdk.setOptions(null, null, server.url)
            val page = PageContext(ContextType.OTHER, emptyList(), "retry-rule")
            assertNull(sdk.triggerEventNoShow(listOf(CustomEvent("e", "E")), page))
            assertEquals(PauseKind.NETWORK, queue.pauseKind())

            // The production error client (no wake plugin) gets a 2xx from sdk-sentry.
            val reporter = GravityRepository(
                SessionManager(object : UserIdStorage {
                    override fun read() = "uid"
                    override fun write(uid: String) = Unit
                    override fun remove() = Unit
                }),
                section = { section }, device = { Device("agent", "device", null, null) }, endpoint = { server.url },
                errorReportLimiter = ErrorReportLimiter(), errorEndpoint = { "${server.url}/error" },
            )
            GravitySDK.instance.errorReportingEnabled = true
            try { reporter.sendErrorMessage("[Probe] sentry success", "") }
            finally { GravitySDK.instance.errorReportingEnabled = false }
            assertEquals(1, errorHits.get())
            assertEquals("A 2xx from sdk-sentry must not wake the queue", PauseKind.NETWORK, queue.pauseKind())

            // Control: a 2xx from the Gravity API does end the network pause.
            eventStatus.set(200)
            sdk.triggerEventNoShow(listOf(CustomEvent("e", "E")), page)
            assertNull(queue.pauseKind())
        } finally {
            sdk.clearQueue()
            sdk.dispose()
            server.stop()
            GravitySDK.instance.errorReportingEnabled = previousReporting
        }
    }
}
