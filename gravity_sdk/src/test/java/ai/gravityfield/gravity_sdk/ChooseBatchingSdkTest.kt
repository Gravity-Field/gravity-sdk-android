package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ChooseBatchingSdkTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun retainedInstanceCannotDispatchUsingReplacementCredentials() = runBlocking {
        SdkConfiguration.update { it.copy(errorReportingEnabled = false) }
        val bodies = CopyOnWriteArrayList<org.json.JSONObject>()
        val server = HeadlessRecordingServer { _, body -> bodies += body; 200 to """{"data":[]}""" }
        server.start()
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "old-key", "old-section", {})
        val old = GravitySDK.instance
        old.setOptions(null, null, server.url)
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "new-key", "new-section", {})
        GravitySDK.instance.setOptions(null, null, server.url)
        try {
            val page = PageContext(ContextType.OTHER, emptyList(), "replacement")
            assertNull(old.getContentBySelector("a", page))
            assertNull(old.getContentByCampaignId("b", page))
            assertNull(old.getContentBySelectorWithDetails("raw", page))
            assertNull(old.getContentByGroupSelector("g", page))
            assertTrue(bodies.isEmpty())
        } finally {
            GravitySDK.instance.dispose(); server.stop()
        }
    }

    @Test fun ordinarySelectorAndCampaignShareOnePost() = runBlocking {
        ChooseSdkHarness().use { h ->
            val selector = async(Dispatchers.Unconfined) { h.sdk.getContentBySelector("a", ChooseSdkHarness.PAGE) }
            val campaign = async(Dispatchers.Unconfined) { h.sdk.getContentByCampaignId("101", ChooseSdkHarness.PAGE) }
            assertEquals(2, h.batcher.pendingCount)
            h.advance(9); assertEquals(0, h.chooseCount)
            h.advance(1); h.until { selector.isCompleted && campaign.isCompleted }
            assertNotNull(selector.await()); assertNotNull(campaign.await())
            assertEquals("A-008: non-details share a single POST", 1, h.chooseCount)
            assertEquals(2, h.requests.single().second.getJSONArray("data").length())
        }
    }
}
