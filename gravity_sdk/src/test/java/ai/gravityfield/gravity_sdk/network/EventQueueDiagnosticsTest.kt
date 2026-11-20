package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.Device
import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.outbox.EventHttpFailure
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.EventQueueDrop
import ai.gravityfield.gravity_sdk.outbox.EventQueueStore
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
    private var previousReporting = false
    private var previousLevel = LogLevel.NONE

    @Before fun setup() {
        previousReporting = Logger.errorReportingEnabled
        previousLevel = Logger.logLevel
        Logger.errorReportingEnabled = true
        Logger.configure(LogLevel.DEBUG)
        ShadowLog.clear()
    }

    @After fun cleanup() {
        Logger.errorReportingEnabled = previousReporting
        Logger.configure(previousLevel)
        ShadowLog.clear()
    }

    @Test fun queuedHttpFailuresReportCanonicalUidAndLogSanitizedEndpointAndStatus() = runBlocking {
        val h = Harness()
        try {
            val queue = h.queue(Store(listOf(h.entry())))
            repeat(2) { queue.flush(); h.joinReports() }

            assertEquals(2, h.eventPaths.size)
            assertTrue(h.eventPaths.all { it == "/event" })
            assertEquals("Repeated identical failures share one backend report", 1, h.reports.size)
            val report = h.reports.single()
            assertEquals("canonical-uid", report.getString("uid"))
            assertTrue(report.toString(), report.getString("message").contains("HTTP 503"))
            val failures = queueLogs()
            assertEquals("Dedup must preserve both local failures", 2, failures.size)
            assertEquals(failures[0], failures[1])
            val debug = ShadowLog.getLogs().filter { it.type == Log.DEBUG }.joinToString("\n") { it.msg }
            assertTrue("Request debug log must retain its method and endpoint: $debug", debug.contains("POST") && debug.contains("/event"))
            assertTrue("Response debug log must retain HTTP status: $debug", debug.contains("503"))
            assertClean(logs() + report.toString())
        } finally { h.close() }
    }

    @Test fun realExpiryOverflowAndAttemptLimitDropsReportReasonsWithStableDedupText() = runBlocking {
        val h = Harness()
        try {
            val entries = listOf(
                h.entry(createdAt = 0),
                h.entry(createdAt = 999),
                h.entry(createdAt = 1000, attempts = 4),
            )
            val queue = h.queue(Store(entries), OfflineQueueSettings(maxEntries = 1, maxAgeMillis = 1000))
            queue.flush()
            h.joinReports()
            assertEquals(0, queue.pendingCount())
            assertEquals(1, h.eventPaths.size)
            assertEquals("Three drop reasons plus the HTTP failure must report", 4, h.reports.size)
            for (reason in listOf("expired", "overflow", "attempt-limit")) {
                assertEquals(reason, 1, h.reports.count { it.getString("message").contains(reason) })
            }
            assertTrue(h.reports.all { it.getString("uid") == "canonical-uid" })
            val before = queueLogs().size
            for (reason in listOf("expired", "overflow", "attempt-limit")) {
                h.report(EventQueueDrop(reason, 9))
                h.joinReports()
            }
            h.report(EventHttpFailure(503))
            h.joinReports()
            assertEquals("Drop counts must not create distinct backend fingerprints", 4, h.reports.size)
            assertEquals("Each deduplicated failure must remain visible locally", before + 4, queueLogs().size)
            for (reason in listOf("expired", "overflow", "attempt-limit")) {
                assertTrue("Local drop logs retain count for $reason: ${queueLogs()}",
                    queueLogs().any { it.contains(reason) && it.contains("9") })
            }
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    @Test fun rejectedDiagnosticTransportDoesNotRecursivelyReportItsOwnFailure() = runBlocking {
        val h = Harness(errorStatus = 500)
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
        val h = Harness()
        try {
            Logger.errorReportingEnabled = false
            h.queue(Store(listOf(h.entry()))).flush()
            h.joinReports()
            assertEquals(1, h.eventPaths.size)
            assertEquals(0, h.reports.size)
            assertEquals(1, queueLogs().size)
        } finally { h.close() }
    }

    @Test fun queueHttpFailuresReportOncePerStatusClassPerLaunch() = runBlocking {
        val h = Harness()
        try {
            repeat(12) { index ->
                h.report(EventHttpFailure(500 + index))
                h.joinReports()
            }
            h.report(EventHttpFailure(400)); h.joinReports()
            h.report(EventHttpFailure(404)); h.joinReports()
            assertEquals(listOf("HTTP 500", "HTTP 400"),
                h.reports.map { it.getString("message").substringAfterLast(": ") })
            assertEquals("Type suppression must not suppress local failures", 14, queueLogs().size)
            assertTrue(h.reports.all { it.getString("uid") == "canonical-uid" })
            assertClean(logs() + h.reports.toString())
        } finally { h.close() }
    }

    private fun queueLogs(): List<String> = ShadowLog.getLogs()
        .filter { it.type == Log.ERROR && it.msg.contains("Event queue") }.map { it.msg }

    private fun logs() = ShadowLog.getLogs().joinToString("\n") {
        it.msg + (it.throwable?.stackTraceToString() ?: "")
    }

    private fun assertClean(text: String) {
        for (secret in listOf("URL-SECRET", "AUTH-SECRET", "HTTP-BODY-SECRET")) {
            assertFalse("Diagnostic leaked $secret: $text", text.contains(secret))
        }
    }

    private class Store(initial: List<QueuedEvent>) : EventQueueStore {
        private var entries = initial
        override fun read() = entries
        override fun write(entries: List<QueuedEvent>) { this.entries = entries }
    }

    private class Harness(errorStatus: Int = 200) {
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
                    503 to """{"detail":"HTTP-BODY-SECRET"}"""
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
            errorEndpoint = { "${server.url}/error" },
        )
        // Queue reports go through Logger, like every other report.
        init { Logger.reportTarget = { repo } }

        fun entry(createdAt: Long = 1000, attempts: Int = 0) = QueuedEvent(
            body = """{"user":{"uid":"canonical-uid"},"data":[{"name":"fixture-event"}]}""",
            createdAtMillis = createdAt, attempts = attempts,
        )

        fun queue(store: EventQueueStore, settings: OfflineQueueSettings = OfflineQueueSettings()) = EventOutbox(
            store, { settings }, { repo.sendQueuedEvent(it, "AUTH-SECRET") },
            now = { 1000L }, onError = { report(it) }, jitter = { 0.5 },
        )

        fun report(error: Exception) { repo.reportEventQueueFailure(error)?.let { jobs += it } }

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
