package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import android.os.Looper
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class ContentClickEngagementTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val reporting = GravitySDK.instance.errorReportingEnabled
    private val server = HeadlessRecordingServer { _, _ -> 204 to "" }
    private val callbacks = AtomicInteger()
    private val campaign = Campaign("slot", emptyList())

    @Before fun setUp() {
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "click-key", "click-section",
            { callbacks.incrementAndGet() })
    }

    @After fun tearDown() {
        GravitySDK.instance.dispose()
        server.stop()
        GravitySDK.instance.errorReportingEnabled = reporting
    }

    @Test fun explicitClickSendsOnlyTheFirstClickEventWithoutHostCallback() = runBlocking<Unit> {
        val content = content("foreign" to listOf("/foreign"), "click" to listOf("/click-1", "/click-2"),
            "click" to listOf("/duplicate"))

        GravitySDK.instance.sendContentEngagement(ContentClickEngagement(content, campaign))

        withTimeout(15_000) { while (server.paths.size < 2) delay(10) }
        delay(300)
        assertEquals(listOf("/click-1", "/click-2"), server.paths.sorted())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, callbacks.get())
    }

    @Test fun missingClickEventAndClickButtonSendNothing() = runBlocking<Unit> {
        GravitySDK.instance.sendContentEngagement(
            ContentClickEngagement(content("foreign" to listOf("/foreign")), campaign))
        GravitySDK.instance.onClickHandler(OnClickModel.fromJson(mapOf("action" to "click")),
            content("click" to listOf("/click")), campaign, RuntimeEnvironment.getApplication())

        delay(300)
        assertEquals(emptyList<String>(), server.paths)
    }

    private fun content(vararg events: Pair<String, List<String>>) = CampaignContent.fromJson(mapOf(
        "contentId" to "content", "contentType" to "native", "deliveryMethod" to "json",
        "events" to events.map { (type, paths) -> mapOf("type" to type, "urls" to paths.map { server.url + it }) },
    ))
}
