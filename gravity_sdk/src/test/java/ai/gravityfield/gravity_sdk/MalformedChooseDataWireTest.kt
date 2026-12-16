package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import android.os.Looper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MalformedChooseDataWireTest {
    private lateinit var server: HeadlessRecordingServer
    private lateinit var sdk: GravitySDK
    private val callbacks = CopyOnWriteArrayList<TrackingEvent>()
    private val page = PageContext(ContextType.OTHER, emptyList(), "/malformed-data")
    private val originalReporting = ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled
    private val user = "\"user\":{\"uid\":\"response-user\",\"ses\":\"response-session\"}"
    private var body = ""

    @Before fun initialize() = runBlocking {
        ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled = false
        server = HeadlessRecordingServer { _, _ -> 200 to body }.also { it.start() }
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "malformed-data-key", "section", { callbacks += it })
        sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url)
        sdk.restoreUserId("previous-user")
    }

    @After fun dispose() {
        sdk.dispose()
        server.stop()
        ai.gravityfield.gravity_sdk.GravitySDK.instance.errorReportingEnabled = originalReporting
    }

    private suspend fun allPublicChooseMethods(): List<Any?> = listOf(
        sdk.getContentBySelector("slot", page),
        sdk.getContentByGroupSelector("group", page),
        sdk.getContentByCampaignId("101", page),
        sdk.getContentBySelectorWithDetails("slot", page),
        sdk.getContentByCampaignIdWithDetails("101", page),
    )

    @Test fun nonListDataFailsWithoutPublishingIdentityOrLoadCallbacks() = runBlocking {
        val bodies = listOf("\"bad\"", "42", "true", "{}").map { "{$user,\"data\":$it}" }
        for (malformed in bodies) {
            body = malformed
            assertTrue("Malformed data must fail all public choose APIs", allPublicChooseMethods().all { it == null })
            assertEquals("previous-user", sdk.getUserId())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(callbacks.isEmpty())
        }
    }

    @Test fun emptyNullOrMissingDataRemainsASuccessfulResponse() = runBlocking {
        for (empty in listOf("{$user,\"data\":[]}", "{$user,\"data\":null}", "{$user}")) {
            sdk.restoreUserId("previous-user")
            body = empty
            assertTrue(allPublicChooseMethods().all { it != null })
            assertEquals("response-user", sdk.getUserId())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(callbacks.isEmpty())
        }
    }
}
