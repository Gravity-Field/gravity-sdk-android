package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.CustomEvent
import ai.gravityfield.gravity_sdk.models.Device
import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.EventSubmission
import ai.gravityfield.gravity_sdk.outbox.MemoryEventQueueStore
import ai.gravityfield.gravity_sdk.outbox.QueuedEvent
import ai.gravityfield.gravity_sdk.outbox.QueueReport
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Rule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real queue/repository/limiter paths, with both HTTP endpoints served in memory. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventQueueReportRetryTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private companion object {
        const val TIME = 1_800_000_000_000L
        const val CONFIGURATION_REFUSAL = "[EventQueue] Event delivery refused by configuration: HTTP 401"
        const val TOO_LARGE = "[EventQueue] Event too large to persist"
        const val UNREADABLE = "[EventQueue] Event response unreadable"
    }

    private val fixtures = mutableListOf<Harness>()
    private val previousReporting = GravitySDK.instance.errorReportingEnabled
    private val previousTarget = Logger.reportTarget

    @Before fun setup() { GravitySDK.instance.errorReportingEnabled = true }

    @After fun cleanup() = runBlocking {
        settleReports()
        GravitySDK.instance.errorReportingEnabled = previousReporting
        Logger.reportTarget = previousTarget
        fixtures.forEach { it.close() }
    }

    @Test fun configurationPauseRetriesAfter503UntilDelivered() = runBlocking {
        val h = harness(retryFirst = true)
        val queue = h.queue(MemoryEventQueueStore(listOf(h.entry())))
        h.eventStatus = 401

        for (expected in listOf(1, 2, 2)) {
            queue.flush()
            settleReports()
            assertEquals(expected, h.count(CONFIGURATION_REFUSAL))
        }
        assertEquals(List(2) { CONFIGURATION_REFUSAL }, h.messages())
        assertEquals(1, queue.pendingCount())
    }

    @Test fun storageFailureReportsAgainAfterSentryFailure() = runBlocking {
        val h = harness(retryFirst = true)
        // Restamping a future entry requires a write; keep failing that same write on disk.
        val store = MemoryEventQueueStore(listOf(h.entry().copy(createdAtMillis = TIME + 1))).apply { failWrite = true }
        val queue = h.queue(store)
        val message = "[EventQueue] Event queue storage unavailable: write IOException"

        for ((index, expected) in listOf(1, 2, 2).withIndex()) {
            h.tick = index * 60_000L
            assertEquals(1, queue.pendingCount())
            settleReports()
            assertEquals("Failure ${index + 1}", expected, h.count(message))
        }
        assertEquals(List(2) { message }, h.messages())
        assertTrue(h.payloads().all { it.getString("level") == "error" })
        assertEquals(0, store.writes)
    }

    @Test fun queuedAndUnqueuedConfigurationRefusalsShareOneDeliveredType() = runBlocking {
        for (queuedFirst in listOf(true, false)) {
            val h = harness()
            val queued = h.queue(MemoryEventQueueStore(listOf(h.entry())))
            val unqueued = h.queue(settings = OfflineQueueSettings(enabled = false))
            h.eventStatus = 401
            if (queuedFirst) queued.flush() else unqueued.submit("{}", TIME)
            settleReports()
            h.eventStatus = 403
            if (queuedFirst) unqueued.submit("{}", TIME) else queued.flush()
            settleReports()

            assertEquals(listOf(CONFIGURATION_REFUSAL), h.messages())
            val report = h.payloads().single()
            assertEquals("error", report.getString("level"))
            assertEquals(if (queuedFirst) "queue paused" else "sent without the queue",
                report.getJSONObject("extra").getString("context"))
        }
    }

    @Test fun redirectsWithoutStatusShareTheRedirectClassAndKeep4xxSeparate() = runBlocking {
        val h = harness()
        for (report in listOf(QueueReport.ConfigurationPause(0), QueueReport.ConfigurationRefused(302),
            QueueReport.ConfigurationPause(307), QueueReport.ConfigurationRefused(401), QueueReport.ConfigurationPause(403))) {
            h.repo.reportEventQueue(report)?.join()
        }

        assertEquals(listOf("[EventQueue] Event delivery refused by configuration: HTTP 3xx", CONFIGURATION_REFUSAL), h.messages())
        assertTrue(h.payloads().all { it.getString("level") == "error" })
    }

    @Test fun successfulConfigurationPauseIsReportedOncePerLaunch() = runBlocking {
        val h = harness()
        val queue = h.queue(MemoryEventQueueStore(listOf(h.entry())))
        for (status in listOf(401, 401, 403)) {
            h.eventStatus = status
            queue.flush()
            settleReports()
        }
        assertEquals("Other 4xx statuses keep the delivered fingerprint", listOf(CONFIGURATION_REFUSAL), h.messages())
    }

    @Test fun configurationRefusalRetriesAfter503WithoutTheQueue() = runBlocking {
        val h = harness(retryFirst = true)
        val queue = h.queue(settings = OfflineQueueSettings(enabled = false))
        h.eventStatus = 401
        for (expected in listOf(1, 2, 2)) {
            queue.submit("{}", TIME)
            settleReports()
            assertEquals(expected, h.count(CONFIGURATION_REFUSAL))
        }
        assertEquals(List(2) { CONFIGURATION_REFUSAL }, h.messages())
        assertNull(queue.pauseKind())
    }

    @Test fun eventsSentWithoutTheQueueReportRejectionInsteadOfADrop() = runBlocking {
        for ((enabled, ownsQueue) in listOf(false to true, true to false)) {
            val h = harness()
            val queue = h.queue(settings = OfflineQueueSettings(enabled = enabled), ownsQueue = ownsQueue)
            h.eventBody = "HTTP-BODY-SECRET"
            for (status in listOf(400, 413, 422)) {
                h.eventStatus = status
                queue.submit("""{"payload":"EVENT-BODY-SECRET"}""", TIME)
                settleReports()
            }

            assertEquals(listOf("[EventQueue] Event rejected: HTTP 400"), h.messages())
            val report = h.payloads().single()
            assertEquals("warning", report.getString("level"))
            assertEquals("HTTP 400", report.optJSONObject("extra")?.optString("error"))
            assertFalse(report.optJSONObject("extra")?.has("count") == true)
            assertFalse(report.toString().contains("EVENT-BODY-SECRET"))
            assertFalse(report.toString().contains("HTTP-BODY-SECRET"))
            assertEquals(0, queue.pendingCount())
            assertNull(queue.pauseKind())
        }
    }

    @Test fun reservedAndWriteFailedOnlineRejectionsAreQueueDropSummaries() = runBlocking {
        for (writeFails in listOf(false, true)) {
            val h = harness()
            val store = MemoryEventQueueStore().apply { if (writeFails) failNextWrites = 1 }
            val queue = h.queue(store)
            h.eventStatus = 422

            queue.submit(h.entry().body, TIME)
            settleReports()

            val dropped = h.payloads().filter { it.getString("message").contains("Event queue dropped entries") }.single()
            assertEquals("[EventQueue] Event queue dropped entries: HTTP 422", dropped.getString("message"))
            assertEquals("warning", dropped.getString("level"))
            assertEquals("1", dropped.getJSONObject("extra").getString("count"))
            assertTrue(h.messages().none { "Event rejected" in it })
            assertEquals(0, queue.pendingCount())
        }
    }

    @Test fun oversizedBodyThatNeverReachesDiskReportsAnEventRejection() = runBlocking {
        val h = harness()
        val store = MemoryEventQueueStore()
        val queue = h.queue(store)
        h.eventStatus = 422

        queue.submit("x".repeat(65_537), TIME)
        settleReports()

        assertEquals(setOf(TOO_LARGE, "[EventQueue] Event rejected: HTTP 422"), h.messages().toSet())
        assertEquals(2, h.payloads().size)
        assertTrue(h.payloads().all { it.getString("level") == "warning" })
        assertEquals(0, store.writes)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun oversizedBodyRetriesAfter503UntilDelivered() = runBlocking {
        val h = harness(retryFirst = true)
        val queue = h.queue()
        for (expected in listOf(1, 2, 2)) {
            queue.submit("x".repeat(65_537), TIME)
            settleReports()
            assertEquals(expected, h.count(TOO_LARGE))
        }
        assertEquals(List(2) { TOO_LARGE }, h.messages())
        assertEquals(0, queue.pendingCount())
    }

    @Test fun oversizedBindingRetriesAfter503UntilDelivered() = runBlocking {
        val h = harness(retryFirst = true)
        val store = MemoryEventQueueStore()
        val queue = h.queue(store)
        h.eventStatus = 503
        val bound = """{"user":{"uid":"${"u".repeat(65_537)}"},"data":[]}"""
        for (expected in listOf(1, 2, 2)) {
            store.failNextWrites = 1
            val reservation = requireNotNull(queue.reserve("""{"user":{},"data":[]}""", TIME, queue.epoch))
            try { queue.sendReserved(reservation, bound) } finally { queue.release(reservation) }
            settleReports()
            assertEquals(expected, h.count(TOO_LARGE))
        }
        assertEquals(0, queue.pendingCount())
    }

    @Test fun unreadableOnlineAndDeferredResponsesShareRetryAndDeliveredType() = runBlocking {
        for (deferredFirst in listOf(false, true)) {
            val h = harness(retryFirst = true)
            for ((index, deferred) in listOf(deferredFirst, !deferredFirst, deferredFirst).withIndex()) {
                h.unreadableResponse(deferred)
                settleReports()
                assertEquals(if (index == 0) 1 else 2, h.count(UNREADABLE))
            }
            assertEquals(List(2) { UNREADABLE }, h.messages())
        }
    }

    @Test fun reportsRejectedByMinuteBudgetRetryAfterTheWindowExpires() = runBlocking {
        val h = harness()
        repeat(10) { h.repo.sendErrorMessage("[Fixture] budget-${'a' + it}", "") }
        assertEquals(10, h.messages().size)
        val configurationQueue = h.queue(MemoryEventQueueStore(listOf(h.entry())))
        val largeQueue = h.queue()
        suspend fun reportEachType() {
            h.eventStatus = 401
            configurationQueue.flush()
            h.eventStatus = 200
            largeQueue.submit("x".repeat(65_537), TIME)
            h.unreadableResponse(deferred = h.tick >= 60_000L)
            settleReports()
        }

        reportEachType()
        assertEquals("Rejected reports do not spend more attempts", 10, h.messages().size)
        h.tick = 59_999L
        reportEachType()
        assertEquals(10, h.messages().size)
        h.tick = 60_000L
        reportEachType()
        assertEquals(13, h.messages().size)
        assertEquals(setOf(CONFIGURATION_REFUSAL, TOO_LARGE, UNREADABLE), h.messages().drop(10).toSet())
        reportEachType()
        assertEquals("Successful retries stay deduplicated for the launch", 13, h.messages().size)
    }

    private fun harness(retryFirst: Boolean = false) = Harness(retryFirst).also { fixtures += it }

    /** Join real Logger sends, including hidden parser reports, before asserting absence or retry. */
    private suspend fun settleReports() {
        val field = Logger::class.java.getDeclaredField("ioScope").apply { isAccessible = true }
        val scope = field.get(Logger) as CoroutineScope
        withTimeout(10_000) { requireNotNull(scope.coroutineContext[Job]).children.toList().joinAll() }
    }

    private class Harness(retryFirst: Boolean) {
        var tick = 0L
        var eventStatus = 200
        var eventBody = ""
        private val reports = CopyOnWriteArrayList<JSONObject>()
        private val http = HttpClient(MockEngine { request ->
            if (request.url.encodedPath == "/error") {
                val payload = JSONObject((request.body as TextContent).text)
                reports += payload
                val status = if (retryFirst && count(payload.getString("message")) == 1) 503 else 200
                respond("{}", HttpStatusCode.fromValue(status))
            } else {
                check(request.url.encodedPath == "/event")
                respond(eventBody, HttpStatusCode.fromValue(eventStatus))
            }
        }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }
        private val sessions = SessionManager(object : UserIdStorage {
            override fun read() = "uid"
            override fun write(uid: String) = Unit
            override fun remove() = Unit
        })
        val repo = GravityRepository(sessions, http, { "section" }, { Device("agent", "device", null, null) },
            { "https://local.test" }, suppliedErrorClient = http,
            errorReportLimiter = ErrorReportLimiter(now = { tick }), errorEndpoint = { "https://local.test/error" })

        init { Logger.reportTarget = { repo } }

        fun entry() = QueuedEvent(body = """{"user":{"uid":"uid"},"data":[]}""", createdAtMillis = TIME)
        fun queue(store: MemoryEventQueueStore = MemoryEventQueueStore(), settings: OfflineQueueSettings = OfflineQueueSettings(),
            ownsQueue: Boolean = true) =
            EventOutbox(store, { settings }, { repo.sendQueuedEvent(it, "key") }, now = { TIME },
                onReport = { repo.reportEventQueue(it) }, replay = { entry, resolve -> repo.sendDeferredEvent(entry, "key", resolve) },
                retryClock = { tick }, jitter = { 0.5 }, ownsQueue = ownsQueue)

        suspend fun unreadableResponse(deferred: Boolean) {
            eventStatus = 200
            eventBody = if (deferred) "not JSON" else "<html>"
            if (deferred) {
                val queue = queue(MemoryEventQueueStore(listOf(entry())))
                queue.flush()
                assertEquals(0, queue.pendingCount())
            } else {
                val queue = queue()
                val page = PageContext(ContextType.OTHER, emptyList(), "retry")
                assertNull(repo.eventWithQueue(listOf(CustomEvent("fixture", "fixture")), Date(TIME), page,
                    Options(), sessions.snapshot(), EventSubmission(queue, queue.epoch, "section")))
                assertEquals(0, queue.pendingCount())
            }
        }

        fun messages(): List<String> = reports.map { it.getString("message") }
        fun payloads(): List<JSONObject> = reports.toList()
        fun count(message: String) = messages().count { it == message }
        fun close() { http.close() }
    }
}
