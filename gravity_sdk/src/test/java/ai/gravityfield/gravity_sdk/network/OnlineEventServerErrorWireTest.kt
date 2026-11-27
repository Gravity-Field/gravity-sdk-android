package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.EventSubmission
import ai.gravityfield.gravity_sdk.outbox.MemoryEventQueueStore
import ai.gravityfield.gravity_sdk.outbox.PauseKind
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.HttpClient
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Rule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Row 2 on the wire: an online `/event` 5xx is one attempt, queued as the entry's first attempt
 * with a server pause, and one warning per incident. Reports go to a loopback `/error` through
 * [Logger.reportTarget].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OnlineEventServerErrorWireTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val raisedAt = 1_800_000_000_000L
    private val page = PageContext(ContextType.OTHER, emptyList(), "online")
    @Volatile private var eventStatus = 503
    @Volatile private var visitStatus = 200
    private val reports = CopyOnWriteArrayList<JSONObject>()
    private val server = HeadlessRecordingServer { path, body ->
        when (path) {
            "/error" -> { reports += body; 200 to "{}" }
            "/event" -> eventStatus to """{"user":{"uid":"uid","ses":"s"},"campaigns":[]}"""
            "/visit" -> visitStatus to """{"user":{"uid":"uid","ses":"s"},"campaigns":[]}"""
            else -> 404 to "{}"
        }
    }
    private val sessions = SessionManager(object : UserIdStorage {
        override fun read() = "uid"
        override fun write(uid: String) = Unit
        override fun remove() = Unit
    })
    private val repos = mutableListOf<GravityRepository>()
    private var previousReporting = false
    private var tick = 0L

    @Before fun setup() {
        previousReporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = true
        server.start()
    }

    @After fun cleanup() {
        GravitySDK.instance.errorReportingEnabled = previousReporting
        Logger.reportTarget = { GravityRepository.instance }
        for (repo in repos) for (field in GravityRepository::class.java.declaredFields) {
            field.isAccessible = true
            val value = field.get(repo)
            if (value is HttpClient) value.close()
            if (value is Lazy<*> && value.isInitialized()) (value.value as? HttpClient)?.close()
        }
        server.stop()
    }

    /** A repository on the loopback server with a limiter of its own: a fresh launch for report types. */
    private fun repository() = GravityRepository(
        sessions = sessions, section = { "section" }, device = { Device("agent", "device", null, null) },
        endpoint = { server.url }, errorReportLimiter = ErrorReportLimiter(), errorEndpoint = { "${server.url}/error" },
    ).also { repos += it }

    private fun newLaunchForReports(): GravityRepository = repository().also { target -> Logger.reportTarget = { target } }

    private fun queue(repo: GravityRepository, store: MemoryEventQueueStore) = EventOutbox(
        store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") },
        now = { raisedAt }, onReport = { repo.reportEventQueue(it) }, retryClock = { tick }, jitter = { 0.5 },
    )

    private suspend fun event(repo: GravityRepository, queue: EventOutbox, name: String) =
        repo.eventWithQueue(listOf(CustomEvent(name, name)), Date(raisedAt), page, Options(), sessions.snapshot(),
            EventSubmission(queue, queue.epoch, "section"))

    private fun hits(path: String) = server.paths.count { it == path }

    /** Reports go out in the background: wait for [count], then give a second one time to arrive. */
    private suspend fun awaitReports(count: Int): List<JSONObject> {
        withTimeout(10_000) { while (reports.size < count) delay(10) }
        delay(300)
        return reports.toList()
    }

    @Test fun online503IsSentOnceQueuedAndCountedAsFirstAttempt() = runBlocking {
        val repo = newLaunchForReports()
        val store = MemoryEventQueueStore()
        val queue = queue(repo, store)
        assertNull(event(repo, queue, "o"))
        assertEquals(1, hits("/event"))
        assertEquals(1, queue.pendingCount())
        val entry = store.entries.single()
        assertEquals(1, entry.attempts)
        assertEquals(raisedAt, entry.firstServerFailureAtMillis)
        assertEquals(PauseKind.SERVER, queue.pauseKind())
        tick = 4_999
        queue.flush(force = false)
        assertEquals("No retry before the server pause ends", 1, hits("/event"))
        tick = 5_000
        queue.flush(force = false)
        assertEquals(2, hits("/event"))
        assertEquals(2, store.entries.single().attempts)
    }

    @Test fun online503GivesOneWarningPerIncident() = runBlocking {
        val store = MemoryEventQueueStore()
        var queue: EventOutbox? = null
        for (name in listOf("o1", "o2", "o3")) {
            // Without the per-launch type rule only the incident keeps it to one.
            val repo = newLaunchForReports()
            val q = queue ?: queue(repo, store).also { queue = it }
            assertNull(event(repo, q, name))
        }
        assertEquals(3, hits("/event"))
        assertEquals(3, queue!!.pendingCount())
        val sent = awaitReports(1)
        assertEquals(sent.toString(), 1, sent.size)
        assertEquals("warning", sent.single().getString("level"))
        assertEquals("[EventQueue] Event delivery failed: HTTP 503", sent.single().getString("message"))

        // A queued retry that fails again adds no report.
        newLaunchForReports()
        tick = 5_000
        queue!!.flush(force = false)
        assertEquals(4, hits("/event"))
        assertEquals(1, awaitReports(1).size)
    }

    @Test fun onlineFailureDuringQueuedVisitStillReportsVisit() = runBlocking {
        val repo = newLaunchForReports()
        val queue = queue(repo, MemoryEventQueueStore())
        assertNull(event(repo, queue, "o"))
        visitStatus = 500
        assertNull(repo.visit(page, Options(), sessions.snapshot()))
        val sent = awaitReports(2)
        assertEquals(sent.toString(), 2, sent.size)
        assertEquals(setOf("[EventQueue] Event delivery failed: HTTP 503", "[Repository] POST failed: HTTP 500 /visit"),
            sent.map { it.getString("message") }.toSet())
    }
}
