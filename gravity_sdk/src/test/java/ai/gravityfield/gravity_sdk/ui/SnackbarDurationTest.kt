package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.filteringProducts
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SnackbarDurationTest {
    private var reporting = false
    private var logLevel = LogLevel.NONE

    @Before fun setup() {
        reporting = SdkConfiguration.snapshot.errorReportingEnabled
        logLevel = Logger.logLevel
        SdkConfiguration.update { it.copy(errorReportingEnabled = false) }
        Logger.configure(LogLevel.ERROR)
        ShadowLog.clear()
    }

    @After fun cleanup() {
        SdkConfiguration.update { it.copy(errorReportingEnabled = reporting) }
        Logger.configure(logLevel)
    }

    private fun warnings() = ShadowLog.getLogs().filter { it.msg.contains("Invalid snackbar duration") }

    private fun content(params: Any?, deliveryMethod: String = "snackbar") = CampaignContent.fromJson(mapOf(
        "contentId" to "s", "contentType" to "native", "deliveryMethod" to deliveryMethod,
        "variables" to mapOf("frameUI" to mapOf("container" to emptyMap<String, Any?>(), "params" to params)),
    ))
    @Test fun numericDurationUsesSecondsWithoutOverflow() {
        for ((value, expected) in listOf(2 to 2000L, 1 to 1000L, 2.75 to 2000L, Long.MAX_VALUE to Long.MAX_VALUE, 1e100 to Long.MAX_VALUE, 1e300 to Long.MAX_VALUE)) {
            assertEquals("duration=$value", expected, content(mapOf("duration" to value)).snackbarDurationMillis())
        }
        assertTrue(warnings().isEmpty())
    }
    @Test fun absentAndNullDurationUseFourSeconds() {
        for(params in listOf(null, emptyMap<String,Any?>(), mapOf("duration" to null)))
            assertEquals(4000L, content(params).snackbarDurationMillis())
        assertEquals(4000L, CampaignContent.fromJson(mapOf("contentId" to "s", "contentType" to "native")).snackbarDurationMillis())
        assertTrue("Missing and null durations must not warn", warnings().isEmpty())
    }
    @Test fun nonPositiveTruncatedDurationFallsBackToFourSecondsAndWarns() {
        for (value in listOf(0, -1, -0.5, -1000, 0.5, 0.999)) {
            ShadowLog.clear()
            assertEquals(4000L, content(mapOf("duration" to value)).snackbarDurationMillis())
            assertEquals(1, warnings().size)
            assertTrue(warnings().single().msg.contains("Invalid snackbar duration (number) for content s; using 4 s"))
        }
    }
    @Test fun nonNumericDurationKeepsContentWithFourSecondsAndSafeWarning() {
        for ((value, type) in listOf(
            "2" to "string", "PRIVATE-DURATION" to "string", true to "boolean",
            mapOf("body" to "PRIVATE-BODY") to "object", emptyList<Int>() to "array",
            Double.NaN to "number", Double.POSITIVE_INFINITY to "number", Double.NEGATIVE_INFINITY to "number",
        )) {
            ShadowLog.clear()
            val parsed = content(mapOf("duration" to value))
            assertEquals("s", parsed.contentId)
            assertEquals(4000L, parsed.snackbarDurationMillis())
            assertEquals(1, warnings().size)
            assertTrue(warnings().single().msg.contains("Invalid snackbar duration ($type) for content s; using 4 s"))
            assertFalse(warnings().single().msg.contains("PRIVATE"))
        }
    }
    @Test fun nonObjectParamsKeepContentWithFourSecondsAndSafeWarning() {
        for ((params, type) in listOf(true to "boolean", "PRIVATE-PARAMS" to "string", emptyList<Int>() to "array", 2 to "number")) {
            ShadowLog.clear()
            assertEquals(4000L, content(params).snackbarDurationMillis())
            assertEquals(1, warnings().size)
            assertTrue(warnings().single().msg.contains("Invalid snackbar duration ($type) for content s; using 4 s"))
            assertFalse(warnings().single().msg.contains("PRIVATE"))
        }
    }
    @Test fun invalidDurationInModalDecodesWithoutSnackbarWarning() {
        val parsed = content(mapOf("duration" to "x"), deliveryMethod = "modal")
        assertEquals("s", parsed.contentId)
        assertEquals(ai.gravityfield.gravity_sdk.models.DeliveryMethod.MODAL, parsed.deliveryMethod)
        assertTrue("A modal does not consume snackbar duration", warnings().isEmpty())
    }
    @Test fun preparationVariablesCopyKeepsParsedDuration() = kotlinx.coroutines.runBlocking {
        val original = content(mapOf("duration" to 2.75))
        val prepared = ai.gravityfield.gravity_sdk.models.InAppPreparation { received, _ ->
            received.copy(variables = received.variables!!.copy(elements = emptyList()))
        }.prepare(original, ai.gravityfield.gravity_sdk.network.Campaign("slot", emptyList()))!!
        assertTrue(prepared.rawVariables.isEmpty())
        assertEquals(2000L, prepared.snackbarDurationMillis())
    }

    @Test fun rawMapMutationDoesNotRewriteParsedDuration() {
        val params = mutableMapOf<String, Any?>("duration" to 3)
        val parsed = content(params)
        params["duration"] = 99
        assertEquals(3000L, parsed.snackbarDurationMillis())
    }

    @Test fun filteringProductsKeepsDurationAfterVariablesCopy() {
        val original = content(mapOf("duration" to 6)).let {
            it.copy(variables = it.variables!!.copy(), products = ai.gravityfield.gravity_sdk.models.Products(
                "s", false, null, listOf(ai.gravityfield.gravity_sdk.models.Slot(emptyMap(), false, 0, "slot", null)), null, null,
            ))
        }
        val filtered = original.filteringProducts { true }!!
        assertSame(original.variables, filtered.variables)
        assertSame(original.variables!!.frameUI, filtered.variables!!.frameUI)
        assertEquals(6000L, filtered.snackbarDurationMillis())
    }

}
