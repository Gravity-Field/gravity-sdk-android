package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.session.*
import ai.gravityfield.gravity_sdk.utils.*
import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ChooseFailureDiagnosticsTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val reporting = GravitySDK.instance.errorReportingEnabled
    private val logLevel = Logger.logLevel
    @Before fun setup() { GravitySDK.instance.errorReportingEnabled = false; Logger.configure(LogLevel.DEBUG); ShadowLog.clear() }
    @After fun cleanup() { GravitySDK.instance.errorReportingEnabled = reporting; Logger.configure(logLevel) }

    @Test fun missingCampaignIsLoggedAtInfoForEveryChooseSelection() = runBlocking {
        val http = HttpClient(MockEngine { respond("BODY-SECRET", HttpStatusCode.NotFound) }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }
        try {
            val sessions = SessionManager(object : UserIdStorage {
                override fun read() = "uid"
                override fun write(uid: String) = Unit
                override fun remove() = Unit
            })
            val repository = GravityRepository(sessions, http, { "section" },
                { Device("agent", "device", null, null) }, { "https://u:PROXYPASS@local.test/v2" })
            val page = PageContext(ContextType.OTHER, emptyList(), "test")

            assertNull(repository.chooseByCampaignIdWithDetails("101", Options(), ContentSettings(), pageContext = page))
            assertNull(repository.chooseBySelectorWithDetails("slot", Options(), ContentSettings(), pageContext = page))
            assertNull(repository.chooseByGroup("recommendations", Options(), ContentSettings(), pageContext = page))

            val logs = ShadowLog.getLogs()
            val misses = logs.filter { "HTTP 404" in it.msg }
            assertEquals(3, misses.size)
            assertTrue("A missing campaign is informational: $misses", misses.all { it.type == Log.INFO })
            assertFalse(logs.any { it.type == Log.ERROR })
            assertEquals(listOf(
                "[Repository] No campaign for campaignId 101 (HTTP 404)",
                "[Repository] No campaign for selector slot (HTTP 404)",
                "[Repository] No campaign for group recommendations (HTTP 404)",
            ), misses.map { it.msg })
            assertFalse(logs.toString().contains("BODY-SECRET"))
            assertFalse(logs.toString().contains("PROXYPASS"))
        } finally { http.close() }
    }

    @Test fun batchedMissingCampaignIsLoggedAtInfo() = runBlocking {
        val http = HttpClient(MockEngine { respond("BODY-SECRET", HttpStatusCode.NotFound) }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }
        try {
            val sessions = SessionManager(object : UserIdStorage {
                override fun read() = "uid"
                override fun write(uid: String) = Unit
                override fun remove() = Unit
            })
            val repository = GravityRepository(sessions, http, { "section" },
                { Device("agent", "device", null, null) }, { "https://local.test/v2" }, apiKey = { "key" })
            val page = PageContext(ContextType.OTHER, emptyList(), "test")

            assertNull(repository.chooseBySelector("slot", Options(), ContentSettings(), pageContext = page))

            val logs = ShadowLog.getLogs().filter { "[Repository]" in it.msg }
            assertFalse("No error-level log for a missing campaign: $logs", logs.any { it.type == Log.ERROR })
            assertEquals(listOf("[Repository] No campaign for selector slot (HTTP 404)"),
                logs.filter { "HTTP 404" in it.msg }.map { it.msg })
            assertTrue(logs.all { it.type == Log.INFO })
        } finally { http.close() }
    }

    @Test fun chooseHttpErrorsDoNotExposeBodyOrProxyCredentials() = runBlocking {
        for (status in listOf(HttpStatusCode.BadRequest, HttpStatusCode.InternalServerError)) {
            val http = HttpClient(MockEngine { respond("BODY-SECRET", status) }) {
                defaultRequest { contentType(ContentType.Application.Json) }
                install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
            }
            try {
                val sessions = SessionManager(object : UserIdStorage {
                    override fun read(): String? = "uid"
                    override fun write(uid: String) {}
                    override fun remove() {}
                })
                val repository = GravityRepository(sessions, http, { "section" },
                    { Device("agent", "device", null, null) }, { "https://u:PROXYPASS@local.test/v2" })
                val page = PageContext(ContextType.OTHER, emptyList(), "test")
                assertNull(repository.chooseByCampaignIdWithDetails("101", Options(), ContentSettings(), pageContext = page))
                assertNull(repository.chooseBySelectorWithDetails("\"slot\"", Options(), ContentSettings(), pageContext = page))
                assertNull(repository.chooseByGroup("\"group\"", Options(), ContentSettings(), pageContext = page))
                val logs = ShadowLog.getLogs()
                val diagnostics = logs.joinToString("\n") { it.msg + (it.throwable?.stackTraceToString() ?: "") }
                assertFalse(diagnostics, diagnostics.contains("BODY-SECRET"))
                assertFalse(diagnostics, diagnostics.contains("PROXYPASS"))
                assertTrue(logs.all { it.throwable == null })
                assertTrue(diagnostics.contains("HTTP ${status.value}"))
                val failures = logs.filter { "HTTP ${status.value}" in it.msg }
                assertEquals(3, failures.size)
                assertTrue("Non-404 choose failures stay at error level: $failures", failures.all { it.type == Log.ERROR })
                assertTrue(logs.none { "No campaign" in it.msg })
            } finally { http.close(); ShadowLog.clear() }
        }
    }
}
