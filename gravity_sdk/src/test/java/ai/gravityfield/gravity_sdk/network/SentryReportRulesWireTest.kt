package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.UserIdTestProcess
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.session.*
import ai.gravityfield.gravity_sdk.utils.*
import android.os.Looper
import androidx.activity.ComponentActivity
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.net.ServerSocket
import java.util.Date

/**
 * Sentry rules 1–2 on the wire: network failures, HTTP 499 and a campaign miss (404 on `/choose`)
 * send nothing, TLS sends one warning per launch, and one failure gives one report across the
 * Ktor, repository and facade layers. Reports go to a loopback `/error` through [Logger.reportTarget].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class SentryReportRulesWireTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private class Storage(var value: String? = "uid") : UserIdStorage {
        override fun read() = value
        override fun write(uid: String) { value = uid }
        override fun remove() { value = null }
    }

    private val page = PageContext(ContextType.OTHER, emptyList(), "/rules")
    private val errors = HeadlessRecordingServer { path, _ -> if (path == "/error") 200 to "{}" else 404 to "{}" }
    private val reporting = GravitySDK.instance.errorReportingEnabled
    private val closeables = mutableListOf<HttpClient>()

    @Before fun setup() {
        errors.start()
        GravitySDK.instance.errorReportingEnabled = true
    }

    @After fun cleanup() {
        GravitySDK.instance.errorReportingEnabled = reporting
        Logger.reportTarget = { GravityRepository.instance }
        closeables.forEach { it.close() }
        errors.stop()
    }

    private fun reports(): List<JSONObject> =
        errors.paths.indices.filter { errors.paths[it] == "/error" }.map { JSONObject(errors.bodies[it]) }

    /** Points Logger at the loopback /error with a limiter of its own (fresh report types). */
    private fun reportToLoopback() {
        val target = GravityRepository(SessionManager(Storage()), section = { "section" },
            device = { Device("agent", "device-id", null, null) }, endpoint = { errors.url },
            errorReportLimiter = ErrorReportLimiter(), errorEndpoint = { "${errors.url}/error" })
        Logger.reportTarget = { target }
    }

    /**
     * Reports are sent in the background. A sentinel report sent after the action, and a short
     * settle afterwards, make "no report" observable; the sentinel is not counted.
     */
    private suspend fun settledReports(settle: Boolean = true): List<JSONObject> {
        fun sentinels() = reports().count { it.getString("message") == SENTINEL }
        val before = sentinels()
        Logger.e("Sentinel", "settled")
        withTimeout(10_000) {
            while (sentinels() == before) { shadowOf(Looper.getMainLooper()).idle(); delay(10) }
        }
        if (settle) delay(300)
        return reports().filterNot { it.getString("message") == SENTINEL }
    }

    private suspend fun awaitReport(message: String) = withTimeout(10_000) {
        while (reports().none { it.getString("message") == message }) { shadowOf(Looper.getMainLooper()).idle(); delay(10) }
    }

    private fun mockRepository(handler: MockRequestHandler): GravityRepository {
        val http = HttpClient(MockEngine(handler)) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }.also { closeables += it }
        return GravityRepository(SessionManager(Storage()), http, { "section" },
            { Device("agent", "device-id", null, null) }, { "https://local.test/v2" }, apiKey = { "key" })
    }

    @Test fun chooseNotFoundIsNotReported() = runBlocking {
        reportToLoopback()
        val repo = mockRepository { respond("BODY", HttpStatusCode.NotFound) }
        assertNull(repo.chooseByCampaignIdWithDetails("101", Options(), ContentSettings(), pageContext = page))
        assertNull(repo.chooseBySelectorWithDetails("slot", Options(), ContentSettings(), pageContext = page))
        assertNull(repo.chooseByGroup("group", Options(), ContentSettings(), pageContext = page))
        assertEquals(0, settledReports().size)
    }

    @Test fun batchedChooseNotFoundAndClientClosedAreNotReported() = runBlocking {
        reportToLoopback()
        for (status in listOf(HttpStatusCode.NotFound, HttpStatusCode(499, "Client Closed Request"))) {
            val repo = mockRepository { respond("BODY", status) }
            assertNull(repo.chooseBySelector("slot", Options(), ContentSettings(), pageContext = page))
            assertNull(repo.chooseByCampaignId("101", Options(), ContentSettings(), pageContext = page))
        }
        assertEquals(0, settledReports().size)
    }

    @Test fun batchedChooseConnectionRefusedIsNotReported() = runBlocking {
        reportToLoopback()
        val closedPort = ServerSocket(0).use { it.localPort }
        val http = HttpClient(Android) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }.also { closeables += it }
        val sessions = SessionManager(Storage())
        val repo = GravityRepository(sessions, http, { "section" },
            { Device("agent", "device-id", null, null) }, { "http://127.0.0.1:$closedPort" }, apiKey = { "key" })
        assertNull(repo.chooseBySelector("slot", Options(), ContentSettings(), sessions.snapshot(), page))
        assertEquals(0, settledReports().size)
    }

    @Test fun visit404IsReportedOnce() = runBlocking {
        reportToLoopback()
        val repo = mockRepository { respond("BODY", HttpStatusCode.NotFound) }
        assertNull(repo.visit(page, Options(), SessionManager(Storage()).snapshot()))
        val reports = settledReports()
        assertEquals(1, reports.size)
        assertEquals("[Repository] POST failed: HTTP 404 /visit", reports.single().getString("message"))
        assertEquals("error", reports.single().getString("level"))
    }

    @Test fun status499IsNotReported() = runBlocking {
        reportToLoopback()
        val repo = mockRepository { respond("BODY", HttpStatusCode(499, "Client Closed Request")) }
        assertNull(repo.visit(page, Options(), SessionManager(Storage()).snapshot()))
        assertNull(repo.chooseBySelectorWithDetails("slot", Options(), ContentSettings(), pageContext = page))
        assertEquals(0, settledReports().size)
    }

    @Test fun connectionRefusedIsNotReported() = runBlocking {
        reportToLoopback()
        val closedPort = ServerSocket(0).use { it.localPort }
        val http = HttpClient(Android) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }.also { closeables += it }
        val sessions = SessionManager(Storage())
        val repo = GravityRepository(sessions, http, { "section" },
            { Device("agent", "device-id", null, null) }, { "http://127.0.0.1:$closedPort" })
        assertNull(repo.visit(page, Options(), sessions.snapshot()))
        assertNull(repo.event(listOf(CustomEvent("t", "T")), Date(0), page, Options(), sessions.snapshot()))
        assertNull(repo.chooseBySelectorWithDetails("slot", Options(), ContentSettings(), sessions.snapshot(), page))
        assertEquals(0, settledReports().size)
    }

    @Test fun tlsIsOneWarningPerLaunch() = runBlocking {
        reportToLoopback()
        val repo = mockRepository { throw javax.net.ssl.SSLHandshakeException("certificate SECRET") }
        assertNull(repo.visit(page, Options(), SessionManager(Storage()).snapshot()))
        assertNull(repo.chooseBySelectorWithDetails("slot", Options(), ContentSettings(), pageContext = page))
        val reports = settledReports()
        assertEquals(1, reports.size)
        val report = reports.single()
        assertEquals("warning", report.getString("level"))
        assertEquals("[Network.tls] TLS handshake failed", report.getString("message"))
        assertEquals("SSLHandshakeException", report.getJSONObject("extra").getString("error"))
        assertFalse(report.toString().contains("SECRET"))
    }

    @Test fun ioFailuresThatAreNotNetworkAreReported() = runBlocking {
        reportToLoopback()
        for (error in listOf<Throwable>(
            java.net.UnknownServiceException("CLEARTEXT communication to local.test not permitted by network security policy"),
            java.net.MalformedURLException("no protocol"),
        )) {
            val repo = mockRepository { throw error }
            assertNull(repo.visit(page, Options(), SessionManager(Storage()).snapshot()))
        }
        assertEquals(listOf("[Repository] visit failed: UnknownServiceException", "[Repository] visit failed: MalformedURLException"),
            settledReports().map { it.getString("message") }.sorted().reversed())
    }

    @Test fun networkAndBrokenTlsConnectionsAreNotReported() = runBlocking {
        reportToLoopback()
        for (error in listOf<Throwable>(
            java.net.UnknownHostException("local.test"),
            javax.net.ssl.SSLException("Read error: ssl=0x7b: I/O error during system call, Connection reset by peer"),
            javax.net.ssl.SSLHandshakeException("Handshake failed").apply { initCause(java.net.SocketException("reset")) },
        )) {
            val repo = mockRepository { throw error }
            assertNull(repo.visit(page, Options(), SessionManager(Storage()).snapshot()))
        }
        assertEquals(0, settledReports().size)
    }

    @Test fun unverifiedPeerIsOneTlsWarningNamingTheTlsException() = runBlocking {
        reportToLoopback()
        val repo = mockRepository { throw java.io.IOException(javax.net.ssl.SSLPeerUnverifiedException("peer")) }
        assertNull(repo.visit(page, Options(), SessionManager(Storage()).snapshot()))
        assertNull(repo.visit(page, Options(), SessionManager(Storage()).snapshot()))
        val report = settledReports().single()
        assertEquals("warning", report.getString("level"))
        assertEquals("[Network.tls] TLS handshake failed", report.getString("message"))
        assertEquals("SSLPeerUnverifiedException", report.getJSONObject("extra").getString("error"))
    }

    /** The local storage sites pass no cause, so a disk IOException is still reported (Minor 3). */
    @Test fun diskIoFailuresAtStorageSitesAreReported() = runBlocking {
        reportToLoopback()
        GravityRepository.reportUidStorageFailure(java.io.IOException("No space left on device"))
        GravitySDK.reportVisibleImpressionStorageFailure("Cannot persist visible impression", java.io.IOException("No space left on device"))
        GravitySDK.reportVisibleImpressionStorageFailure("Visible impression queue", java.io.IOException("No space left on device"))
        assertEquals(setOf(
            "[Repository] Cannot persist server UID: IOException",
            "[SDK] Cannot persist visible impression: IOException",
            "[SDK] Visible impression queue: IOException",
        ), settledReports().map { it.getString("message") }.toSet())
    }

    /** Several tracking URLs: a server failure is not hidden behind a network failure of another URL. */
    @Test fun engagementKeepsTheServerFailureOverANetworkFailure() = runBlocking {
        val repo = mockRepository { request ->
            if (request.url.encodedPath.endsWith("/down")) throw java.net.ConnectException("refused")
            respond("{}", HttpStatusCode.ServiceUnavailable)
        }
        for (urls in listOf(listOf("https://local.test/down", "https://local.test/busy"),
            listOf("https://local.test/busy", "https://local.test/down"))) {
            val failure = runCatching { repo.trackEngagementEvent(urls) }.exceptionOrNull()
            assertEquals(urls.toString(), 503, (failure as EngagementHttpException).status)
        }
    }

    @Test fun oneFailureOneReportAcrossLayers() = runBlocking {
        GravitySDK.instance.errorReportingEnabled = false
        UserIdTestProcess.start()
        lateinit var api: HeadlessRecordingServer
        api = HeadlessRecordingServer { path, _ ->
            when (path) {
                "/visit" -> visitStatus to """{"user":{"uid":"u","ses":"s"},"campaigns":[]}"""
                "/event" -> eventStatus to """{"user":{"uid":"u","ses":"s"},"campaigns":[]}"""
                "/choose" -> chooseStatus to """{"user":{"uid":"u","ses":"s"},"data":[{"selector":"slot","payload":[{
                    "campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{
                    "contentId":"c","contentType":"native","deliveryMethod":"inline",
                    "variables":{"onImpression":{"action":"impression"}},
                    "events":[{"type":"impression","urls":["${api.url}/impression"]}]}]}]}]}"""
                "/impression" -> 500 to "{}"
                else -> 404 to "{}"
            }
        }.also { it.start() }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        GravitySDK.initialize(activity.get(), "rules-key", "rules-section", {})
        val sdk = GravitySDK.instance
        val fetchOnTrack = sdk.isFetchContentOnTrack
        try {
            sdk.setOptions(null, null, api.url)
            sdk.isFetchContentOnTrack = false
            val content = requireNotNull(sdk.getContentBySelector("slot", page))
            GravitySDK.instance.errorReportingEnabled = true

            /** Waits for the expected report, then lets any second one arrive before the sentinel. */
            suspend fun countFor(expected: String, action: suspend () -> Unit): List<JSONObject> {
                reportToLoopback()
                // The previous scenario has settled; its reports stay out of this count.
                val before = reports().count { it.getString("message") != SENTINEL }
                action()
                awaitReport(expected)
                return settledReports(settle = false).drop(before).also {
                    assertEquals(expected, it.first().getString("message"))
                }
            }

            visitStatus = 500
            val visit = countFor("[Repository] POST failed: HTTP 500 /visit") {
                sdk.trackView(page, activity.get())
                withTimeout(10_000) { while (api.paths.count { it == "/visit" } < 1) delay(10) }
            }
            assertEquals("trackView /visit 500: $visit", 1, visit.size)

            chooseStatus = 500
            val choose = countFor("[Repository] POST failed: HTTP 500 /choose") { assertNull(sdk.getContentBySelector("slot", page)) }
            assertEquals("getContentBySelector /choose 500: $choose", 1, choose.size)

            val engagement = countFor("[ContentEvent] Engagement delivery failed: HTTP 500") {
                sdk.sendContentEngagement(ContentImpressionEngagement(content.data.first().payload.first().contents.first(), content.data.first()))
                withTimeout(10_000) { while (api.paths.none { it == "/impression" }) delay(10) }
            }
            assertEquals("sendContentEngagement tracking URL 500: $engagement", 1, engagement.size)

            eventStatus = 500
            // The queue's server incident is the one report: neither the HTTP layer nor the
            // repository reports the same failure (preflight P4).
            val event = countFor("[EventQueue] Event delivery failed: HTTP 500") {
                assertNull(sdk.triggerEventNoShow(listOf(CustomEvent("t", "T")), page))
            }
            assertEquals("triggerEventNoShow /event 500: $event", 1, event.size)
            assertEquals("warning", event.single().getString("level"))
        } finally {
            GravitySDK.instance.errorReportingEnabled = false
            // Process-wide: other suites rely on the default.
            sdk.isFetchContentOnTrack = fetchOnTrack
            sdk.clearQueue()
            sdk.dispose(); UserIdTestProcess.stop(sdk)
            api.stop(); activity.pause().stop().destroy()
        }
    }

    // A fresh limiter per scenario, so each sentinel goes out; the fields are read by server threads.
    @Volatile private var visitStatus = 200
    @Volatile private var eventStatus = 200
    @Volatile private var chooseStatus = 200

    private companion object { const val SENTINEL = "[Sentinel] settled" }
}
