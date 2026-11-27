package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Date
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class OfflineEventQueueDeviceWireTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun unchangedAnonymousReplaySavesSessionForNextVisit() = runBlocking<Unit> {
        val server = RecordingServer().also { it.eventStatus = 503; it.start() }
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        try {
            GravitySDK.initialize(InstrumentationRegistry.getInstrumentation().targetContext, "same-device-${UUID.randomUUID()}", "queue", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.resetUser()
            val page = PageContext(ContextType.OTHER, emptyList(), "same-owner")
            sdk.triggerEventNoShow(listOf(CustomEvent("offline", "Offline")), page)
            assertEquals(1, sdk.getPendingDeliveries())
            server.responseUser = JSONObject("""{"uid":"assigned","ses":"shared-session"}""")
            server.eventStatus = 200
            sdk.flushQueue()
            assertEquals("assigned", sdk.getUserId())
            sdk.trackViewNoShow(page)
            val user = server.recorded.last { it.path.endsWith("/visit") }.body.getJSONObject("user")
            assertEquals("assigned", user.getString("uid"))
            assertEquals("shared-session", user.getString("ses"))
        } finally {
            GravitySDK.instance.clearQueue(); GravitySDK.instance.dispose()
            server.stop(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }

    @Test fun customOwnerSurvivesResetAndReinitialization() = exercise(true)
    @Test fun anonymousOwnerCannotAdoptRestoredUserOrReplayCampaigns() = exercise(false)

    private fun exercise(custom: Boolean) = runBlocking<Unit> {
        val server = RecordingServer().also { it.eventStatus = 503; it.start() }
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val callbacks = CopyOnWriteArrayList<TrackingEvent>()
        val key = "offline-device-${UUID.randomUUID()}"
        fun initialize() {
            GravitySDK.initialize(InstrumentationRegistry.getInstrumentation().targetContext, key, "offline", { callbacks += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings()
        }
        try {
            initialize()
            var sdk = GravitySDK.instance
            sdk.resetUser()
            if (custom) sdk.setUser("original-custom", "original-session")
            sdk.triggerEventNoShow(listOf(CustomEvent("offline", "Offline", eventTime = Date(1000))),
                PageContext(ContextType.OTHER, emptyList(), "offline"))
            assertEquals(1, sdk.getPendingDeliveries())
            val original = server.recorded.first { it.path.endsWith("/event") }.body
            sdk.resetUser()
            sdk.restoreUserId("current-user")
            sdk.dispose()
            initialize()
            sdk = GravitySDK.instance
            server.responseUser = JSONObject("""{"uid":"poison","ses":"obsolete"}""")
            server.campaigns = JSONArray("""[{"campaignId":"must-not-fetch"}]""")
            server.eventStatus = 200
            sdk.flushQueue()
            assertEquals(0, sdk.getPendingDeliveries())
            val replay = server.recorded.last { it.path.endsWith("/event") }.body
            assertEquals(original.getJSONObject("user").toString(), replay.getJSONObject("user").toString())
            assertEquals(original.getJSONArray("data").toString(), replay.getJSONArray("data").toString())
            assertEquals("1970-01-01T00:00:01.000Z", replay.getJSONArray("data").getJSONObject(0).getString("eventTime"))
            assertEquals("current-user", sdk.getUserId())
            assertTrue(server.recorded.none { it.path.endsWith("/choose") })
            assertTrue(callbacks.isEmpty())
        } finally {
            GravitySDK.instance.clearQueue()
            GravitySDK.instance.dispose()
            server.stop()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
