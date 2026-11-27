package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.ui.snackbarDurationMillis
import ai.gravityfield.gravity_sdk.network.GravityRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SnackbarDurationWireTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun invalidDurationUsesExistingReporterWithoutContentBody() = runBlocking {
        val reporting = SdkConfiguration.snapshot.errorReportingEnabled
        SdkConfiguration.update { it.copy(errorReportingEnabled = false) }
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "snackbar-duration-report", "section", {})
        val report = CompletableDeferred<JSONObject>()
        val http = HttpClient(MockEngine { request ->
            assertEquals("https://sdk-sentry.gravityfield.ai/error", request.url.toString())
            report.complete(JSONObject((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()))
            respond("{}", HttpStatusCode.OK)
        }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json() }
        }
        // Replace only the external reporting transport; use the real logger and limiter.
        val repository = GravityRepository.instance
        val clientField = repository.javaClass.getDeclaredField("errorReportingClient\$delegate").apply { isAccessible = true }
        val previousClient = clientField.get(repository)
        clientField.set(repository, lazyOf(http))
        try {
            SdkConfiguration.update { it.copy(errorReportingEnabled = true) }
            val parsed = CampaignContent.fromJson(mapOf(
                "contentId" to "warning-content", "contentType" to "native", "deliveryMethod" to "snackbar",
                "variables" to mapOf("private-body" to "PRIVATE-CONTENT-BODY", "frameUI" to mapOf(
                    "container" to emptyMap<String, Any?>(), "params" to mapOf("duration" to "PRIVATE-DURATION"),
                )),
            ))
            assertEquals(4000L, parsed.snackbarDurationMillis())
            val body = withTimeout(5000) { report.await() }
            assertTrue(body.getString("message").contains("Invalid snackbar duration (string) for content warning-content; using 4 s"))
            assertFalse(body.toString().contains("PRIVATE"))
            assertEquals("", body.getString("stacktrace"))
        } finally {
            SdkConfiguration.update { it.copy(errorReportingEnabled = false) }
            val scope = Logger.javaClass.getDeclaredField("ioScope").apply { isAccessible = true }.get(Logger) as CoroutineScope
            scope.coroutineContext[Job]!!.children.toList().joinAll()
            clientField.set(repository, previousClient)
            http.close(); GravitySDK.instance.dispose()
            SdkConfiguration.update { it.copy(errorReportingEnabled = reporting) }
        }
    }

    @Test fun stringDurationKeepsContentAndWarnsThroughPublicChoose() = runBlocking {
        val reporting = SdkConfiguration.snapshot.errorReportingEnabled
        val logLevel = Logger.logLevel
        SdkConfiguration.update { it.copy(errorReportingEnabled = false) }
        Logger.configure(LogLevel.ERROR)
        ShadowLog.clear()
        val server = HeadlessRecordingServer { _, _ -> 200 to """{"data":[{"payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"bad","contentType":"native","deliveryMethod":"snackbar","variables":{"frameUI":{"container":{},"params":{"duration":"2"}}}}]}]}]}""" }.also { it.start() }
        try {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), "invalid-snackbar", "section", {})
            Logger.configure(LogLevel.ERROR)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.restoreUserId("user")
            val response = GravitySDK.instance.getContentBySelector("slot", PageContext(ContextType.OTHER, emptyList(), "duration"))
            assertNotNull(response)
            val content = response!!.data.single().payload.single().contents.single()
            assertEquals("bad", content.contentId)
            assertEquals(4000L, content.snackbarDurationMillis())
            assertTrue(ShadowLog.getLogs().any { it.msg.contains("Invalid snackbar duration (string) for content bad; using 4 s") })
        } finally {
            GravitySDK.instance.dispose(); server.stop()
            SdkConfiguration.update { it.copy(errorReportingEnabled = reporting) }
            Logger.configure(logLevel)
        }
    }
}
