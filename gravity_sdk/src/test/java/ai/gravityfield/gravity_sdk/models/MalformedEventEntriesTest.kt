package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.network.parseContentResponse
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MalformedEventEntriesTest {
    @get:Rule val configuration = SdkConfigurationRule()
    private val valid = mapOf("type" to "impression", "urls" to listOf("http://127.0.0.1/good"))
    private val badEntries = listOf(null, "response-secret", 3, emptyMap<String, Any>(),
        mapOf("type" to 7, "urls" to emptyList<String>()),
        mapOf("type" to "impression", "urls" to "response-secret"),
        mapOf("type" to "impression", "urls" to listOf("response-secret", 7)))

    @Test fun malformedContentEventsLeaveContentOtherEventsAndNeighboursIntact() {
        for (bad in badEntries) {
            val content = JSONObject(mapOf("contentId" to "first", "contentType" to "native",
                "deliveryMethod" to "inline", "events" to listOf(valid, bad, valid)))
            val neighbour = JSONObject(mapOf("contentId" to "neighbour", "contentType" to "native", "deliveryMethod" to "inline"))
            val response = JSONObject().put("data", JSONArray().put(JSONObject().put("payload", JSONArray().put(
                JSONObject().put("campaignId", "c").put("experienceId", "e").put("variationId", "v").put("decisionId", "d")
                    .put("contents", JSONArray().put(content).put(neighbour))))))
            val contents = parseContentResponse(response.toString()).data.data.single().payload.single().contents
            assertEquals(listOf("first", "neighbour"), contents.map { it.contentId })
            assertEquals(2, contents.first().events!!.size)
            assertEquals(listOf("http://127.0.0.1/good"), contents.first().events!!.last().urls)
        }
    }

    @Test fun malformedProductEventsDoNotRemoveTheProductOrItsOtherEvents() {
        for (bad in badEntries) {
            val slot = Slot.fromJson(mapOf("strId" to 1, "slotId" to "slot", "item" to emptyMap<String, Any>(),
                "fallback" to false, "events" to listOf(valid + ("type" to "click"), bad, valid + ("type" to "visible_impression"))))
            assertEquals(listOf(ProductAction.CLICK, ProductAction.VISIBLE_IMPRESSION), slot.events!!.map { it.type })
        }
    }

    @Test fun unknownTypesKeepTheirExistingUnknownActionBehaviour() {
        val event = Event.fromJson(valid + ("type" to "future-action"))
        val product = ProductEvent.fromJson(valid + ("type" to "future-action"))
        assertEquals(Action.UNKNOWN, event.type)
        assertEquals(ProductAction.UNKNOWN, product.type)
        assertEquals(valid["urls"], event.urls)
    }

    @Test fun malformedEntriesWarnLocallyWithoutResponseValues() {
        val oldLevel = Logger.logLevel
        val oldTarget = Logger.reportTarget
        Logger.configure(LogLevel.DEBUG)
        Logger.reportTarget = { error("Malformed entries must not report remotely") }
        ShadowLog.clear()
        try {
            val slot = Slot.fromJson(mapOf("strId" to 1, "item" to emptyMap<String, Any>(), "fallback" to false,
                "events" to listOf("response-secret")))
            assertTrue(slot.events!!.isEmpty())
            val warnings = ShadowLog.getLogsForTag("GravitySDK").filter { it.type == android.util.Log.WARN }
            assertEquals(1, warnings.size)
            assertFalse(warnings.single().msg.contains("response-secret"))
            assertNull(warnings.single().throwable)
        } finally { Logger.configure(oldLevel); Logger.reportTarget = oldTarget }
    }
}
