package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.CampaignIdsResponse
import ai.gravityfield.gravity_sdk.network.parseCampaignIdsResponse
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MalformedVisitCampaignsTest {
    @Test fun malformedCampaignFieldsAndNonObjectsNeverDropValidSiblings() {
        val valid = mapOf("campaignId" to "good", "trigger" to "screenview")
        for (bad in listOf(null, 42, true, "bad", emptyList<Any?>(),
            mapOf("campaignId" to 42), mapOf("campaignId" to true),
            mapOf("campaignId" to "bad", "trigger" to 42), mapOf("campaignId" to "bad", "trigger" to false))) {
            val response = CampaignIdsResponse.fromJson(mapOf("campaigns" to listOf(valid, bad, valid)))
            assertEquals(listOf("good", "good"), response.campaigns.map { it.campaignId })
        }
    }

    @Test fun absentAndNullTriggersStillUseMainEmptyStringDefault() {
        val response = parseCampaignIdsResponse("""{"campaigns":[{"campaignId":"a"},{"campaignId":"b","trigger":null}]}""")
        assertEquals(listOf("", ""), response.campaigns.map { it.trigger })
    }

    @Test fun visitAndEventStillFetchValidCampaignAfterMalformedSiblings() = runBlocking {
        val reporting = ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled
        ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled = false
        val server = HeadlessRecordingServer { path, _ ->
            200 to if (path == "/choose")
                """{"data":[{"payload":[{"campaignId":"good","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"kept","contentType":"native","deliveryMethod":"modal"}]}]}]}"""
            else """{"user":{"uid":"u","ses":"s"},"campaigns":[{"campaignId":42},{"campaignId":"bad","trigger":42},false,{"campaignId":"good","trigger":"screenview"}]}"""
        }.also { it.start() }
        try {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), "malformed-visit", "section", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.restoreUserId("u")
            val page = PageContext(ContextType.OTHER, emptyList(), "/malformed-visit")
            val responses = listOf(sdk.trackViewNoShow(page), sdk.triggerEventNoShow(listOf(CustomEvent("test", "Test")), page))
            for (response in responses) {
                assertNotNull(response)
                assertEquals("kept", response!!.data.data.single().payload.single().contents.single().contentId)
            }
        } finally {
            GravitySDK.instance.dispose()
            server.stop()
            ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
