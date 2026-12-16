package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.EventSubmission
import ai.gravityfield.gravity_sdk.outbox.MemoryEventQueueStore
import ai.gravityfield.gravity_sdk.outbox.QueuedEvent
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
 * Row 8 (N5): any 2xx to `/event` is a delivery, whatever its body and Content-Type. A body that
 * cannot be read gives one warning per launch and nothing else: no error report, no resend, no
 * identity from it, and the session it was setting up is released. An empty body is no warning.
 * Reports go to a loopback `/error` through [Logger.reportTarget].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventResponseTolerantTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val raisedAt = 1_800_000_000_000L
    private val page = PageContext(ContextType.OTHER, emptyList(), "tolerant")
    @Volatile private var eventStatus = 200
    @Volatile private var eventAnswer = "<html>"
    private val reports = CopyOnWriteArrayList<JSONObject>()
    private val server = HeadlessRecordingServer { path, body ->
        when (path) {
            "/error" -> { reports += body; 200 to "{}" }
            "/event" -> eventStatus to eventAnswer
            "/visit" -> 200 to """{"user":{"uid":"visit-uid","ses":"visit-ses"},"campaigns":[]}"""
            else -> 404 to "{}"
        }
    }
    private class Users(var uid: String? = null) : UserIdStorage {
        private var token: String? = null
        override fun read() = uid
        override fun write(uid: String) { this.uid = uid }
        override fun remove() { uid = null }
        override fun readEventLifetime() = token
        override fun writeEventLifetime(token: String) { this.token = token }
    }
    private val repos = mutableListOf<GravityRepository>()
    private var previousReporting = false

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

    private fun repository(sessions: SessionManager) = GravityRepository(
        sessions = sessions, section = { "section" }, device = { Device("agent", "device", null, null) },
        endpoint = { server.url }, errorReportLimiter = ErrorReportLimiter(), errorEndpoint = { "${server.url}/error" },
    ).also { repos += it }

    /** A fresh error-report limiter, representing a new launch for diagnostic delivery. */
    private fun newLaunchForReports(sessions: SessionManager) {
        val target = repository(sessions)
        Logger.reportTarget = { target }
    }

    private fun queue(repo: GravityRepository, sessions: SessionManager, store: MemoryEventQueueStore) = EventOutbox(
        store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") },
        now = { raisedAt }, onReport = { repo.reportEventQueue(it) },
        withIdentity = { entry, action ->
            sessions.withEventIdentity(entry.identityLifetime, entry.identityProcess, entry.identityVersion, action)
        },
        replay = { entry, resolve -> repo.sendDeferredEvent(entry, "key", resolve) },
        retryClock = { 0L }, jitter = { 0.5 },
    )

    private suspend fun event(repo: GravityRepository, sessions: SessionManager, queue: EventOutbox, name: String) =
        repo.eventWithQueue(listOf(CustomEvent(name, name)), Date(raisedAt), page, Options(), sessions.snapshot(),
            EventSubmission(queue, queue.epoch, "section"))

    /** An anonymous entry owned by this process's event identity, as an earlier launch left it. */
    private suspend fun anonymousEntry(sessions: SessionManager): QueuedEvent {
        val owner = sessions.snapshot().eventIdentity!!
        return QueuedEvent(body = """{"sec":"section","user":{},"data":[{"name":"q"}]}""", createdAtMillis = raisedAt,
            identityLifetime = owner.token.await(), identityProcess = owner.process, identityVersion = owner.version)
    }

    private fun hits(path: String) = server.paths.count { it == path }

    /** Reports go out in the background: wait for [count], then give another one time to arrive. */
    private suspend fun awaitReports(count: Int): List<JSONObject> {
        withTimeout(10_000) { while (reports.size < count) delay(10) }
        delay(300)
        return reports.toList()
    }

    private fun assertUnreadableWarning(sent: List<JSONObject>) {
        assertEquals(sent.toString(), 1, sent.size)
        val report = sent.single()
        assertEquals("warning", report.getString("level"))
        assertEquals("[EventQueue] Event response unreadable", report.getString("message"))
    }

    @Test fun online2xxWithGarbageBodyIsDeliveredWithOneWarning() = runBlocking {
        val sessions = SessionManager(Users("uid"))
        newLaunchForReports(sessions)
        val repo = repository(sessions)
        val queue = queue(repo, sessions, MemoryEventQueueStore())
        assertNull(event(repo, sessions, queue, "o"))
        assertEquals(1, hits("/event"))
        assertEquals(0, queue.pendingCount())
        queue.flush()
        assertEquals("A delivered event is not sent again", 1, hits("/event"))
        val sent = awaitReports(1)
        assertUnreadableWarning(sent)
        assertFalse("The response body stays out of the report", sent.single().toString().contains("html"))
    }

    @Test fun deferred2xxWithGarbageBodyIsDelivered() = runBlocking {
        val sessions = SessionManager(Users())
        newLaunchForReports(sessions)
        val repo = repository(sessions)
        val store = MemoryEventQueueStore(listOf(anonymousEntry(sessions)))
        val queue = queue(repo, sessions, store)
        eventAnswer = "[]"
        queue.flush()
        assertEquals(1, hits("/event"))
        assertEquals(0, queue.pendingCount())
        queue.flush()
        assertEquals("A delivered event is not sent again", 1, hits("/event"))
        assertUnreadableWarning(awaitReports(1))
    }

    @Test fun deferredAnonymousUnreadableAnswerAppliesNoIdentityAndReleasesTheSession() = runBlocking {
        val sessions = SessionManager(Users())
        newLaunchForReports(sessions)
        val repo = repository(sessions)
        val queue = queue(repo, sessions, MemoryEventQueueStore(listOf(anonymousEntry(sessions))))
        // A wrong user-envelope shape is unreadable; this is not an isolated bad campaign.
        eventAnswer = """{"user":[{"uid":"leaked-uid","ses":"leaked-ses"}],"campaigns":[]}"""
        queue.flush()
        assertEquals(0, queue.pendingCount())
        assertNull(sessions.getUserId())
        val visit = withTimeout(5_000) { repo.visit(page, Options(), sessions.snapshot()) }
        assertEquals("The session set-up is not left waiting", "visit-uid", visit?.user?.uid)
        val sent = awaitReports(1)
        assertUnreadableWarning(sent)
        assertFalse("No uid from the body in the report", sent.single().toString().contains("leaked"))
    }

    @Test fun onlineAnonymousUnreadableAnswerAppliesNoIdentityAndReleasesTheSession() = runBlocking {
        val sessions = SessionManager(Users())
        newLaunchForReports(sessions)
        val repo = repository(sessions)
        val queue = queue(repo, sessions, MemoryEventQueueStore())
        eventAnswer = """{"user":[{"uid":"leaked-uid","ses":"leaked-ses"}],"campaigns":[]}"""
        assertNull(event(repo, sessions, queue, "o"))
        assertEquals(0, queue.pendingCount())
        assertNull(sessions.getUserId())
        val visit = withTimeout(5_000) { repo.visit(page, Options(), sessions.snapshot()) }
        assertEquals("visit-uid", visit?.user?.uid)
        val sent = awaitReports(1)
        assertUnreadableWarning(sent)
        assertFalse(sent.single().toString().contains("leaked"))
    }

    @Test fun onlineMalformedCampaignEntriesKeepValidIdentityAndCampaigns() = runBlocking {
        val sessions = SessionManager(Users())
        newLaunchForReports(sessions)
        val repo = repository(sessions)
        val queue = queue(repo, sessions, MemoryEventQueueStore())
        eventAnswer = """{"user":{"uid":"kept-uid","ses":"kept-ses"},"campaigns":[1,{"campaignId":"kept"}]}"""
        val answer = event(repo, sessions, queue, "o")
        assertEquals(listOf("kept"), answer?.campaigns?.map { it.campaignId })
        assertEquals("kept-uid", sessions.getUserId())
        assertEquals(0, queue.pendingCount())
        queue.flush()
        assertEquals(1, hits("/event"))
        assertEquals(emptyList<JSONObject>(), awaitReports(0))
    }

    @Test fun deferredMalformedCampaignEntriesKeepValidIdentityWithoutResending() = runBlocking {
        val sessions = SessionManager(Users())
        newLaunchForReports(sessions)
        val repo = repository(sessions)
        val queue = queue(repo, sessions, MemoryEventQueueStore(listOf(anonymousEntry(sessions))))
        eventAnswer = """{"user":{"uid":"kept-uid","ses":"kept-ses"},"campaigns":[1,{"campaignId":"kept"}]}"""
        queue.flush()
        assertEquals("kept-uid", sessions.getUserId())
        assertEquals(0, queue.pendingCount())
        queue.flush()
        assertEquals(1, hits("/event"))
        assertEquals(emptyList<JSONObject>(), awaitReports(0))
        assertNotNull(withTimeout(5_000) { repo.visit(page, Options(), sessions.snapshot()) })
    }

    @Test fun twoXxWithoutJsonContentTypeIsParsed() = runBlocking {
        val sessions = SessionManager(Users("uid"))
        newLaunchForReports(sessions)
        val repo = repository(sessions)
        val queue = queue(repo, sessions, MemoryEventQueueStore())
        server.contentType = "text/plain"
        eventAnswer = """{"user":{"uid":"u"},"campaigns":[{"campaignId":"c1","trigger":"t"}]}"""
        val answer = event(repo, sessions, queue, "o")
        assertEquals("u", answer?.user?.uid)
        assertEquals(listOf("c1"), answer?.campaigns?.map { it.campaignId })
        assertEquals(0, queue.pendingCount())
        assertEquals(emptyList<JSONObject>(), awaitReports(0))
    }

    @Test fun empty2xxIsDeliveredWithoutWarning() = runBlocking {
        val sessions = SessionManager(Users("uid"))
        newLaunchForReports(sessions)
        val repo = repository(sessions)
        val store = MemoryEventQueueStore(listOf(QueuedEvent(body = """{"user":{"uid":"uid"}}""", createdAtMillis = raisedAt)))
        val queue = queue(repo, sessions, store)
        eventStatus = 204
        eventAnswer = ""
        queue.flush()
        assertNull(event(repo, sessions, queue, "o"))
        eventStatus = 200
        assertNull(event(repo, sessions, queue, "o2"))
        assertEquals(3, hits("/event"))
        assertEquals(0, queue.pendingCount())
        assertEquals(emptyList<JSONObject>(), awaitReports(0))
    }

    @Test fun unreadableWarningIsOncePerLaunch() = runBlocking {
        val sessions = SessionManager(Users("uid"))
        val repo = repository(sessions)
        val store = MemoryEventQueueStore(listOf(QueuedEvent(body = """{"user":{"uid":"uid"}}""", createdAtMillis = raisedAt)))
        val queue = queue(repo, sessions, store)
        // One limiter deduplicates the delivered type across online and deferred answers.
        newLaunchForReports(sessions)
        assertNull(event(repo, sessions, queue, "o1"))
        awaitReports(1)
        eventAnswer = "[]"
        assertNull(event(repo, sessions, queue, "o2"))
        eventAnswer = "not json"
        queue.flush()
        assertEquals(3, hits("/event"))
        assertEquals(0, queue.pendingCount())
        assertUnreadableWarning(awaitReports(1))
    }
}
