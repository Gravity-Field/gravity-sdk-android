package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.*
import ai.gravityfield.gravity_sdk.ui.InlineRecreationEntry
import ai.gravityfield.gravity_sdk.ui.InlineRecreationSelection
import ai.gravityfield.gravity_sdk.utils.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VisibleImpressionUrlsWireTest {
    @get:Rule val configuration = SdkConfigurationRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test fun hostRetryDoesNotRepeatDeliveredUrlForSingleInline() = partialRetry(false)
    @Test fun hostRetryDoesNotRepeatDeliveredUrlForInlineList() = partialRetry(true)

    private fun partialRetry(list: Boolean) = runBlocking {
        GravitySDK.instance.errorReportingEnabled = false
        val available = AtomicBoolean(false)
        val server = HeadlessRecordingServer { path, _ ->
            (if (path == "/pending" && !available.get()) 503 else 200) to "{}"
        }.also { it.start() }
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "partial-urls-$list", "local", {})
        val sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url)
        sdk.setUser("owner", "session")
        val content = CampaignContent.fromJson(mapOf("contentId" to "inline", "contentType" to "native", "deliveryMethod" to "inline",
            "variables" to mapOf("elements" to listOf(mapOf("type" to "text", "text" to "Ready")), "onVisibleImpression" to mapOf("action" to "visible_impression"))))
            .copy(events = listOf(Event(Action.VISIBLE_IMPRESSION, listOf(server.url + "/delivered", server.url + "/pending"))))
        val campaign = Campaign("slot", listOf(CampaignVariation("campaign", "e", "v", "d", listOf(content))))
        InlineRecreationEntry(InlineRecreationSelection("slot", null, null), sdk.inlineUserIdentitySnapshot().inlineIdentityVersion)
            .record(ContentResponse(null, listOf(campaign)), sdk.inlineUserIdentitySnapshot().inlineIdentityVersion, list = list)
        val service = ContentEventService.instance
        suspend fun awaitDelivery() {
            val scope = service.javaClass.getDeclaredField("scope").apply { isAccessible = true }.get(service) as CoroutineScope
            withTimeout(15_000) { scope.coroutineContext[Job]!!.children.toList().joinAll() }
        }
        try {
            if (list) service.sendInlineListVisibleImpression(content, campaign) else service.sendInlineVisibleImpression(content, campaign)
            awaitDelivery()
            assertEquals(1, server.paths.count { it == "/delivered" })
            assertEquals(4, server.paths.count { it == "/pending" })
            available.set(true)
            service.sendContentVisibleImpression(content, campaign)
            awaitDelivery()
            assertEquals("Successful URL belongs to this load and must never be resent", 1, server.paths.count { it == "/delivered" })
            assertEquals(5, server.paths.count { it == "/pending" })
        } finally { sdk.dispose(); server.stop() }
    }

    @Test fun permanentFirstUrlDoesNotDropOtherDurableUrls() = runBlocking {
        GravitySDK.instance.errorReportingEnabled = false
        val available = AtomicBoolean(false)
        val server = HeadlessRecordingServer { path, _ ->
            (if (path == "/permanent") 400 else if (!available.get()) 503 else 200) to "{}"
        }.also { it.start() }
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "durable-urls", "local", {})
        val sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url)
        val file = File(temporary.root, "queue")
        val store = VisibleImpressionStore(file)
        val event = QueuedVisibleImpression(campaignId = "c", contentId = "content", identity = "owner",
            urls = listOf(server.url + "/permanent", server.url + "/pending"))
        fun delivery(queue: VisibleImpressionStore) = VisibleImpressionDelivery(
            send = { GravityRepository.instance.trackEngagementEvent(listOf(it), "local", retry = false) },
            retryable = { (it as? EngagementHttpException)?.status != 400 }, pause = {}, store = queue,
            complete = { _, _ -> fail("A permanent failure cannot acknowledge the entire event") })
        try {
            val first = delivery(store)
            first.enqueue(event); first.resume()
            assertEquals("The second URL must be attempted after a permanent failure", 3, server.paths.count { it == "/pending" })
            assertEquals(1, server.paths.count { it == "/permanent" })
            available.set(true)
            val restored = VisibleImpressionStore(file)
            delivery(restored).resume()
            assertEquals(4, server.paths.count { it == "/pending" })
            assertEquals("A permanent URL must not be retried after restart", 1, server.paths.count { it == "/permanent" })
            assertTrue(restored.all().isEmpty())
        } finally { sdk.dispose(); server.stop() }
    }
}
