package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.*
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UnknownActionJvmWireTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val wasReportingEnabled = GravitySDK.instance.errorReportingEnabled
    @Before fun disableRemoteReports() { GravitySDK.instance.errorReportingEnabled = false }
    @After fun restoreReports() { GravitySDK.instance.errorReportingEnabled = wasReportingEnabled }

    @Test fun unknownWithoutCloseAndMalformedSubmitKeepEveryWindowOpen() {
        val context = RuntimeEnvironment.getApplication()
        GravitySDK.initialize(context,"no-close-key","no-close-section",{})
        try {
            for (delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.FULL_SCREEN, DeliveryMethod.SNACK_BAR, DeliveryMethod.TOOLTIP)) {
                val content = CampaignContent("no-close",null,delivery,"native",1,null,null,null,null,emptyList())
                var closes = 0
                val unknown = OnClickModel.fromJson(mapOf("action" to "future", "closeOnClick" to false))
                val malformed = OnClickModel.fromJson(mapOf("action" to "submit_form", "closeOnClick" to true))
                assertEquals(Action.UNKNOWN, malformed.action)
                assertFalse(malformed.closeOnClick)
                for (click in listOf(unknown, malformed)) {
                    GravitySDK.instance.onClickHandler(click,content,Campaign(null,emptyList()),context,{closes++})
                }
                assertEquals(delivery.toString(),0,closes)
            }
        } finally {GravitySDK.instance.dispose()}
    }

    @Test fun unknownContentActionsNeverSendAnotherUnknownEventsUrl() {
        val server = LocalTrackingServer().also { it.start() }
        try {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(),
                "content-action-key", "content-action-section", {})
            val variables = Variables.fromJson(listOf("onLoad", "onImpression", "onVisibleImpression", "onClose")
                .associateWith { mapOf("action" to "future-action") })
            val unknown = CampaignContent("content-action", null, DeliveryMethod.INLINE, "test", 1,
                variables, null, null, null, listOf(
                    Event(Action.fromString("click"), listOf("${server.url}/track/click")),
                    Event(Action.CLOSE, listOf("${server.url}/track/close"))))
            val campaign = Campaign(null, emptyList())
            val service = ContentEventService.instance
            service.sendContentLoaded(unknown, campaign, false)
            service.sendContentImpression(unknown, campaign, false)
            service.sendContentVisibleImpression(unknown, campaign, false)
            service.sendContentClosed(unknown, campaign, false)
            // A known content action proves that this transport path remains operational.
            val known = unknown.copy(variables = Variables.fromJson(mapOf("onClose" to mapOf("action" to "close"))))
            service.sendContentClosed(known, campaign, false)
            awaitTrackingJobs()
            assertEquals(listOf("/track/close"), server.paths.toList())
        } finally { GravitySDK.instance.dispose(); server.stop() }
    }

    @Test fun unknownButtonNeverSendsAnotherUnknownEventsUrl() {
        val server = LocalTrackingServer().also { it.start() }
        try {
            val context = RuntimeEnvironment.getApplication()
            GravitySDK.initialize(context, "action-key", "action-section", {})
            val content = CampaignContent("action", null, DeliveryMethod.INLINE, "test", 1,
                null, null, null, null, listOf(
                    Event(Action.fromString("click"), listOf("${server.url}/track/click")),
                    Event(Action.COPY, listOf("${server.url}/track/copy"))))
            val campaign = Campaign(null, emptyList())
            GravitySDK.instance.onClickHandler(OnClickModel.fromJson(mapOf(
                "action" to "future-action", "closeOnClick" to false)), content, campaign, context)
            // A known action proves that the real asynchronous transport is working.
            GravitySDK.instance.onClickHandler(OnClickModel.fromJson(mapOf(
                "action" to "copy", "closeOnClick" to false)), content, campaign, context)
            awaitTrackingJobs()
            assertEquals(listOf("/track/copy"), server.paths.toList())
        } finally { GravitySDK.instance.dispose(); server.stop() }
    }
    private fun awaitTrackingJobs() = runBlocking {
        withTimeout(30_000) {
            for ((owner, name) in listOf(ContentEventService.instance to "scope", GravitySDK.instance to "ioScope")) {
                val scope = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as CoroutineScope
                scope.coroutineContext[Job]!!.children.toList().joinAll()
            }
        }
    }
    private class LocalTrackingServer {
        val paths = CopyOnWriteArrayList<String>()
        private val server = HeadlessRecordingServer { path, _ ->
            paths += path
            200 to "{}"
        }
        val url get() = server.url
        fun start() = server.start()
        fun stop() = server.stop()

    }

}
