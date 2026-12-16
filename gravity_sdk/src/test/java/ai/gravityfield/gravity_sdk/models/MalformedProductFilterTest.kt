package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.LogLevel
import android.util.Log
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MalformedProductFilterTest {
    private val originalLevel = Logger.logLevel
    private val originalReporting = ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled
    private var failure: Exception = IllegalStateException("secret-filter-value")

    @Before fun setup() {
        ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "filter-key", "section", {},
            productFilter = { throw failure }, logLevel = LogLevel.DEBUG)
        ShadowLog.clear()
    }

    @After fun cleanup() {
        GravitySDK.instance.dispose()
        Logger.configure(originalLevel)
        ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled = originalReporting
        ShadowLog.clear()
    }

    private fun content(id: String) = mapOf<String, Any?>(
        "contentId" to id, "contentType" to "native", "deliveryMethod" to "modal",
    )

    private fun parseResponse(): ContentResponse {
        val filtered = content("filtered") + ("products" to mapOf(
            "strategyId" to "strategy", "fallback" to false,
            "slots" to listOf(mapOf("item" to emptyMap<String, Any?>(), "fallback" to false, "strId" to 1)),
        ))
        fun variation(contents: List<Map<String, Any?>>) = mapOf(
            "campaignId" to "campaign", "experienceId" to "e", "variationId" to "v", "decisionId" to "d",
            "contents" to contents,
        )
        return ContentResponse.fromJson(mapOf("data" to listOf(
            mapOf("payload" to listOf(variation(listOf(content("before"), filtered, content("after"))))),
            mapOf("payload" to listOf(variation(listOf(content("other"))))),
        )))
    }

    @Test fun throwingHostProductFilterDropsOnlyItsContent() {
        for (exception in listOf(IllegalStateException("secret-filter-value"),
            IllegalArgumentException("secret-filter-value"), Exception("secret-filter-value"))) {
            failure = exception
            val result = parseResponse()
            assertEquals(listOf("before", "after"), result.data[0].payload.single().contents.map { it.contentId })
            assertEquals("other", result.data[1].payload.single().contents.single().contentId)
            val logs = ShadowLog.getLogs()
            assertEquals(1, logs.size)
            assertEquals(Log.WARN, logs.single().type)
            assertEquals("[ContentResponse] Skipping malformed content", logs.single().msg)
            assertNull(logs.single().throwable)
            ShadowLog.clear()
        }
    }

    @Test fun hostProductFilterCancellationPropagatesWithoutWarnings() {
        val cancellation = CancellationException("cancel-filter")
        failure = cancellation
        try {
            parseResponse()
            fail("Cancellation must propagate through every parsing boundary")
        } catch (actual: CancellationException) {
            assertSame(cancellation, actual)
        }
        assertTrue(ShadowLog.getLogs().isEmpty())
    }
}
