package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.Device
import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.outbox.DropReason
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.EventQueueStore
import ai.gravityfield.gravity_sdk.outbox.QueueReport
import ai.gravityfield.gravity_sdk.outbox.StorageOperation
import ai.gravityfield.gravity_sdk.outbox.QueuedEvent
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import android.util.Log
import io.ktor.client.HttpClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Rule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.CopyOnWriteArrayList

/** Exercises production-created HTTP clients and the production queue diagnostic adapter. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventQueueDiagnosticsTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private companion object {
        // A set wall clock; entries created now are not expired.
        const val TIME = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK + 1_000L
    }

    private var previousReporting = false
    private var previousLevel = LogLevel.NONE

    @Before fun setup() {
        previousReporting = GravitySDK.instance.errorReportingEnabled
        previousLevel = Logger.logLevel
        GravitySDK.instance.errorReportingEnabled = true
        Logger.configure(LogLevel.DEBUG)
        ShadowLog.clear()
    }

    @After fun cleanup() {
        GravitySDK.instance.errorReportingEnabled = previousReporting
        Logger.configure(previousLevel)
        ShadowLog.clear()
    }

    @Test fun queuedServerFailuresAreLoggedLocallyButNotReported() = runBlocking {
        val h = Harness()
        try {
            val queue = h.queue(Store(listOf(h.entry())))
            repeat(2) { queue.flush(); h.joinReports() }

            assertEquals(2, h.eventPaths.size)
            assertTrue(h.eventPaths.all { it == "/event" })
            assertEquals("A deferred server failure sends no report (row 3)", 0, h.reports.size)
            val debug = ShadowLog.getLogs().filter { it.type == Log.DEBUG }.joinToString("\n") { it.msg }
            assertTrue("Request debug log must retain its method and endpoint: $debug", debug.contains("POST") && debug.contains("/event"))
            assertTrue("Response debug log must retain HTTP status: $debug", debug.contains("503"))
            assertClean(logs())
        } finally { h.close() }
    }

    @Test fun summaryMessagesKeepCountsInExtra() = runBlocking {
        val h = Harness()
        try {
            h.report(QueueReport.Dropped(DropReason.EXPIRED, 3)); h.joinReports()
            val report = h.reports.single()
            assertEquals("[EventQueue] Event queue dropped entries: expired", report.getString("message"))
            assertEquals("warning", report.getString("level"))
            assertEquals("3", report.getJSONObject("extra").getString("count"))
            assertEquals("canonical-uid", report.getString("uid"))
            assertTrue("The local log keeps the count: ${queueLogs()}", queueLogs().single().contains("3"))
        } finally { h.close() }
    }

    @Test fun everyQueueReportHasItsMessageLevelAndExtra() = runBlocking {
        val h = Harness()
        try {
            val expected = listOf(
                Triple(QueueReport.Dropped(DropReason.OVERFLOW, 2), "[EventQueue] Event queue dropped entries: overflow", "warning") to mapOf("count" to "2"),
                Triple(QueueReport.Dropped(DropReason.RETRY_BUDGET, 4, errors = listOf("HTTP 503", "IllegalStateException")),
                    "[EventQueue] Event queue dropped entries: retry budget", "warning") to
                    mapOf("count" to "4", "error" to "HTTP 503", "errors" to "HTTP 503; IllegalStateException"),
                Triple(QueueReport.Dropped(DropReason.REJECTED, 1, 413), "[EventQueue] Event queue dropped entries: HTTP 413", "warning") to mapOf("count" to "1"),
                Triple(QueueReport.ServerIncident(503, null), "[EventQueue] Event delivery failed: HTTP 503", "warning") to emptyMap(),
                Triple(QueueReport.ServerIncident(429, 120_000L), "[EventQueue] Event delivery failed: HTTP 429 (Retry-After)", "warning") to mapOf("retryAfterMs" to "120000"),
                Triple(QueueReport.ConfigurationPause(401), "[EventQueue] Event delivery refused by configuration: HTTP 401", "error") to mapOf("context" to "queue paused"),
                Triple(QueueReport.ConfigurationRefused(307), "[EventQueue] Event delivery refused by configuration: HTTP 307", "error") to mapOf("context" to "sent without the queue"),
                Triple(QueueReport.RejectedOutsideQueue(400, "HTTP 400"), "[EventQueue] Event rejected: HTTP 400", "warning") to mapOf("error" to "HTTP 400"),
                Triple(QueueReport.LocalFailure("IllegalStateException"), "[EventQueue] Event send failed locally: IllegalStateException", "error") to emptyMap(),
                Triple(QueueReport.StorageFailure(StorageOperation.WRITE, "IOException"), "[EventQueue] Event queue storage unavailable: write IOException", "error") to emptyMap(),
                Triple(QueueReport.StorageFailure(StorageOperation.DELETE, "IOException"), "[EventQueue] Event queue storage unavailable: delete IOException", "warning") to emptyMap(),
                Triple(QueueReport.Unreadable(2, 1), "[EventQueue] Event queue entries unreadable", "error") to mapOf("lost" to "2", "futureVersion" to "1"),
                Triple(QueueReport.UnreadableResponse, "[EventQueue] Event response unreadable", "warning") to emptyMap(),
                Triple(QueueReport.BodyTooLarge, "[EventQueue] Event too large to persist", "warning") to emptyMap(),
                Triple(QueueReport.Tls, "[${ReportPolicy.TLS_PREFIX}] ${ReportPolicy.TLS_MESSAGE}", "warning") to emptyMap(),
            )
            for ((case, extra) in expected) {
                val before = h.reports.size
                h.report(case.first); h.joinReports()
                val report = h.reports.drop(before).single()
                assertEquals(case.third, case.second, report.getString("message"))
                assertEquals(case.second, case.third, report.getString("level"))
                val sent = report.optJSONObject("extra")?.let { json -> json.keys().asSequence().associateWith { json.getString(it) } }.orEmpty()
                assertEquals(case.second, extra, sent)
            }
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    @Test fun dropDescriptionsAreBoundedSanitizedAndAtMostFive() = runBlocking {
        val h = Harness()
        try {
            val long = "IllegalStateException https://user:URL-SECRET@host.test/path " + "x".repeat(5_000)
            val errors = listOf(long) + (1..9).map { "HTTP 50$it" }
            h.report(QueueReport.Dropped(DropReason.RETRY_BUDGET, 10, errors = errors)); h.joinReports()
            val extra = h.reports.single().getJSONObject("extra")
            assertTrue(extra.getString("error").length <= QueueReport.MAX_DESCRIPTION_LENGTH)
            assertEquals(5, extra.getString("errors").split("; ").size)
            assertTrue(extra.getString("errors").length <= 5 * (QueueReport.MAX_DESCRIPTION_LENGTH + 2))
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    @Test fun unqueuedRejectionDescriptionIsBoundedAndSanitized() = runBlocking {
        val h = Harness()
        try {
            h.report(QueueReport.RejectedOutsideQueue(400,
                "HTTP 400 https://user:URL-SECRET@host.test/path " + "x".repeat(2_000)))
            h.joinReports()
            val report = h.reports.single()
            assertEquals("[EventQueue] Event rejected: HTTP 400", report.getString("message"))
            val description = report.optJSONObject("extra")?.optString("error").orEmpty()
            assertTrue(description, description.startsWith("HTTP 400"))
            assertTrue("Rejection description is bounded to 200 characters", description.length <= 200)
            assertClean(report.toString() + logs())
        } finally { h.close() }
    }

    @Test fun realExpiryOverflowAndRetryBudgetDropsAreSummariesWithStableTypes() = runBlocking {
        val h = Harness()
        try {
            val entries = listOf(
                h.entry(createdAt = 86_398_500),
                h.entry(createdAt = 86_400_000),
                h.entry(createdAt = 86_400_100, attempts = 9, firstFailure = 0),
            )
            val queue = h.queue(Store(entries), OfflineQueueSettings(maxEntries = 1, maxAgeMillis = 1000), now = 86_400_500L)
            queue.flush()
            h.joinReports()
            assertEquals(0, queue.pendingCount())
            assertEquals(1, h.eventPaths.size)
            // Reports are sent in the background, so they may arrive in any order.
            assertEquals(setOf(
                "[EventQueue] Event queue dropped entries: expired",
                "[EventQueue] Event queue dropped entries: overflow",
                "[EventQueue] Event queue dropped entries: retry budget",
            ), h.reports.map { it.getString("message") }.toSet())
            assertEquals(3, h.reports.size)
            val retry = h.reports.single { it.getString("message").endsWith("retry budget") }.getJSONObject("extra")
            assertEquals("1", retry.getString("count"))
            assertEquals("HTTP 503", retry.getString("error"))
            assertTrue(h.reports.all { it.getString("uid") == "canonical-uid" })
            for (reason in DropReason.values()) {
                h.report(QueueReport.Dropped(reason, 9, if (reason == DropReason.REJECTED) 400 else null)); h.joinReports()
            }
            h.report(QueueReport.Dropped(DropReason.REJECTED, 2, 422)); h.joinReports()
            assertEquals("Counts do not create new types; HTTP 4xx is one type", 4, h.reports.size)
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    @Test fun rejectedDiagnosticTransportDoesNotRecursivelyReportItsOwnFailure() = runBlocking {
        val h = Harness(errorStatus = 500, eventStatus = 400)
        try {
            h.queue(Store(listOf(h.entry()))).flush()
            h.joinReports()
            assertEquals(1, h.eventPaths.size)
            assertEquals("Awaited diagnostic completion must not spawn a recursive report", 1, h.reports.size)
            assertTrue(logs(), logs().contains("sendErrorMessage failed"))
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    @Test fun queueDiagnosticsRespectReportingDisabledAndKeepLocalFailure() = runBlocking {
        val h = Harness(eventStatus = 400)
        try {
            GravitySDK.instance.errorReportingEnabled = false
            h.queue(Store(listOf(h.entry()))).flush()
            h.joinReports()
            assertEquals(1, h.eventPaths.size)
            assertEquals(0, h.reports.size)
            assertEquals(1, queueLogs().size)
        } finally { h.close() }
    }

    @Test fun queueReportsGoOutOncePerStatusClassPerLaunch() = runBlocking {
        val h = Harness()
        try {
            repeat(12) { index -> h.report(QueueReport.ServerIncident(500 + index, null)); h.joinReports() }
            h.report(QueueReport.Dropped(DropReason.REJECTED, 1, 400)); h.joinReports()
            h.report(QueueReport.Dropped(DropReason.REJECTED, 3, 404)); h.joinReports()
            assertEquals(listOf("HTTP 500", "HTTP 400"),
                h.reports.map { it.getString("message").substringAfterLast(": ") })
            assertEquals("Type suppression must not suppress local logs", 14, queueLogs().size)
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    @Test fun failedDiskWriteAndOnline503AreOneReportEach() = runBlocking {
        val h = Harness()
        try {
            val queue = h.queue(FailingStore(), now = TIME)
            repeat(2) { queue.submit(h.entry().body, TIME); h.joinReports() }
            assertEquals("Each event is sent online once", 2, h.eventPaths.size)
            assertEquals(0, queue.pendingCount())
            val messages = h.reports.map { it.getString("message") }
            assertEquals(messages.toString(), 1, messages.count { it == "[EventQueue] Event queue storage unavailable: write IOException" })
            assertEquals(messages.toString(), 1, messages.count { it == "[EventQueue] Event delivery failed: HTTP 503" })
            assertEquals(messages.toString(), 2, h.reports.size)
            assertEquals("error", h.reports.single { it.getString("message").contains("storage") }.getString("level"))
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    @Test fun writeFailingAgainAfterASuccessIsStillOneReport() = runBlocking {
        val h = Harness()
        try {
            val store = ai.gravityfield.gravity_sdk.outbox.MemoryEventQueueStore().apply { failNextWrites = 1 }
            val queue = h.queue(store, now = TIME)
            queue.submit(h.entry().body, TIME); h.joinReports() // fails, then the second write succeeds
            assertEquals(1, queue.pendingCount())
            store.failWrite = true
            queue.submit(h.entry().body, TIME); h.joinReports() // fails again
            val messages = h.reports.map { it.getString("message") }
            assertEquals(messages.toString(), 1, messages.count { it == "[EventQueue] Event queue storage unavailable: write IOException" })
            assertEquals(messages.toString(), 1, messages.count { it == "[EventQueue] Event delivery failed: HTTP 503" })
        } finally { h.close() }
    }

    @Test fun oversizedBodiesAndTheirOnline503AreOneReportEach() = runBlocking {
        val h = Harness()
        try {
            val store = Store(emptyList())
            val queue = h.queue(store, now = TIME)
            val body = """{"user":{"uid":"canonical-uid"},"data":[{"name":"fixture-event","p":"${"я".repeat(33_000)}"}]}"""
            repeat(2) { queue.submit(body, TIME); h.joinReports() }
            assertEquals(2, h.eventPaths.size)
            assertEquals(0, queue.pendingCount())
            val messages = h.reports.map { it.getString("message") }
            assertEquals(messages.toString(), 1, messages.count { it == "[EventQueue] Event too large to persist" })
            assertEquals(messages.toString(), 1, messages.count { it == "[EventQueue] Event delivery failed: HTTP 503" })
            assertEquals(messages.toString(), 2, h.reports.size)
            assertEquals("warning", h.reports.single { it.getString("message").contains("too large") }.getString("level"))
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    /** Local queue logs of any level: the counts stay here even when the report is deduplicated. */
    private fun queueLogs(): List<String> = ShadowLog.getLogs()
        .filter { (it.type == Log.ERROR || it.type == Log.WARN) && it.msg.contains("[EventQueue]") }.map { it.msg }

    private fun logs() = ShadowLog.getLogs().joinToString("\n") {
        it.msg + (it.throwable?.stackTraceToString() ?: "")
    }

    private fun assertClean(text: String) {
        for (secret in listOf("URL-SECRET", "AUTH-SECRET", "HTTP-BODY-SECRET")) {
            assertFalse("Diagnostic leaked $secret: $text", text.contains(secret))
        }
    }

    /** A disk that refuses every write. */
    private class FailingStore : EventQueueStore {
        override fun read() = emptyList<QueuedEvent>()
        override fun write(entries: List<QueuedEvent>) { throw java.io.IOException("No space left on device") }
    }

    private class Store(initial: List<QueuedEvent>) : EventQueueStore {
        private var entries = initial
        override fun read() = entries
        override fun write(entries: List<QueuedEvent>) { this.entries = entries }
    }

    private class Harness(errorStatus: Int = 200, eventStatus: Int = 503) {
        val reports = CopyOnWriteArrayList<JSONObject>()
        val eventPaths = CopyOnWriteArrayList<String>()
        private val jobs = CopyOnWriteArrayList<Job>()
        private val server = HeadlessRecordingServer { path, body ->
            when {
                path == "/error" -> {
                    reports += body
                    errorStatus to "{}"
                }
                path.startsWith("/event") -> {
                    eventPaths += path
                    eventStatus to """{"detail":"HTTP-BODY-SECRET"}"""
                }
                else -> 404 to "{}"
            }
        }.also { it.start() }
        private val sessions = SessionManager(object : UserIdStorage {
            override fun read() = "canonical-uid"
            override fun write(uid: String) = Unit
            override fun remove() = Unit
        })
        private val repo = GravityRepository(
            sessions = sessions,
            section = { "queue-diagnostics" },
            device = { Device("fixture-agent", "device-id", null, null) },
            // A secret-bearing proxyUrl: the queue reads it at send time and must never log it.
            endpoint = { server.url.replace("http://", "http://proxy-user:URL-SECRET@") },
            // A limit above the number of report types one test sends.
            errorReportLimiter = ErrorReportLimiter(limit = 100),
            errorEndpoint = { "${server.url}/error" },
        )
        // Queue reports go through Logger, like every other report.
        init { Logger.reportTarget = { repo } }

        fun entry(createdAt: Long = 1000, attempts: Int = 0, firstFailure: Long? = null) = QueuedEvent(
            body = """{"user":{"uid":"canonical-uid"},"data":[{"name":"fixture-event"}]}""",
            createdAtMillis = createdAt, attempts = attempts, firstServerFailureAtMillis = firstFailure,
        )

        fun queue(store: EventQueueStore, settings: OfflineQueueSettings = OfflineQueueSettings(), now: Long = 1000L) = EventOutbox(
            store, { settings }, { repo.sendQueuedEvent(it, "AUTH-SECRET") },
            now = { now }, onReport = { report(it) }, retryClock = { 0L }, jitter = { 0.5 },
        )

        fun report(report: QueueReport) { repo.reportEventQueue(report)?.let { jobs += it } }

        suspend fun joinReports() {
            // The queue callback has returned before this call; joining returned work is the
            // completion barrier. A missing production report Job fails count assertions directly.
            for (job in jobs.toList()) job.join()
        }

        fun close() {
            // These are real production-created clients; close only initialized instances.
            for (field in GravityRepository::class.java.declaredFields) {
                field.isAccessible = true
                val value = field.get(repo)
                if (value is HttpClient) value.close()
                if (value is Lazy<*> && value.isInitialized()) (value.value as? HttpClient)?.close()
            }
            server.stop()
            Logger.reportTarget = { GravityRepository.instance }
        }
    }
}
