package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MalformedChooseWireTest {
    private lateinit var server: HeadlessRecordingServer
    private lateinit var sdk: GravitySDK
    private val wasReportingEnabled = ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled

    @Before fun initialize() = runBlocking {
        ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled = false
        server = HeadlessRecordingServer { _, _ -> 200 to
            """{"data":[{"payload":[{"campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"bad","contentType":"native","variables":false},{"contentId":"good","contentType":"native"}]}]},{"payload":[{"campaignId":"202","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"other","contentType":"native"}]}]}]}"""
        }.also { it.start() }
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "malformed-key", "section", {})
        sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url)
        sdk.restoreUserId("user")
    }

    @After fun dispose() {
        sdk.dispose()
        server.stop()
        ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled = wasReportingEnabled
    }

    @Test fun everyPublicChooseMethodKeepsValidContentsAndCampaigns() = runBlocking {
        val page = PageContext(ContextType.OTHER, emptyList(), "/malformed")
        val responses = listOf(
            sdk.getContentBySelector("slot", page),
            sdk.getContentByGroupSelector("group", page),
            sdk.getContentByCampaignId("101", page),
            sdk.getContentBySelectorWithDetails("slot", page)?.data,
            sdk.getContentByCampaignIdWithDetails("101", page)?.data,
        )
        responses.forEach { response ->
            assertNotNull(response)
            assertEquals(listOf("good", "other"), response!!.data.flatMap { it.payload }.flatMap { it.contents }.map { it.contentId })
        }
    }
}
