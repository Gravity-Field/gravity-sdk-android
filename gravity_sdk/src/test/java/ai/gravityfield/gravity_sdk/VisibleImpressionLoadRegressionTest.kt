package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.ui.InlineRecreationEntry
import ai.gravityfield.gravity_sdk.ui.InlineRecreationSelection
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VisibleImpressionLoadRegressionTest {

 @org.junit.Rule @JvmField val configuration = SdkConfigurationRule()

 @Test fun simultaneousUnmanagedFailures()=verify(firstFailures=50) { h,hits ->
   val (content,campaign) = load(managed=false)
   host(h,content,campaign)
   h.pump()
   repeat(8){ h.advance(1000) }
   assertEquals("Two concurrent reports must share one retry budget",3,hits.size)
 }

 @Test fun twoLoadsBeforeDispatch()=verify { h,hits ->
   val (content,campaign) = load()
   automatic(content,campaign,true)
   content.inlineVisibleImpression.register(reset=true)
   automatic(content,campaign,true)
   h.pump()
   h.advance(4000)
   assertEquals("Two list exposures both notified the host",2,h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
   assertEquals("New list load needs its own receipt",2,hits.size)
 }
 @Test fun unmanagedReportAfterDeduplicationWindowSendsAgain() = verify { h, hits ->
   val (content, campaign) = load(managed = false)
   h.sdk.sendContentEngagement(ContentVisibleImpressionEngagement(content, campaign))
   h.pump()
   assertEquals(1, hits.size)
   val delivery = h.sdk.visibleImpressionDelivery
   val field = delivery.javaClass.getDeclaredField("delivered").apply { isAccessible = true }
   @Suppress("UNCHECKED_CAST")
   val receipts = field.get(delivery) as MutableMap<String, Long>
   receipts.keys.toList().forEach { receipts[it] = System.nanoTime() / 1_000_000 - 900_001 }
   h.sdk.sendContentEngagement(ContentVisibleImpressionEngagement(content, campaign))
   h.pump()
   assertEquals("A new headless impression after fifteen minutes must be sent", 2, hits.size)
 }

    private fun load(id: String = "root", managed: Boolean = true): Pair<CampaignContent, Campaign> {
        val content = CampaignContent.fromJson(mapOf(
            "contentId" to id, "contentType" to "native", "deliveryMethod" to "inline",
            "variables" to mapOf("onVisibleImpression" to mapOf("action" to "visible_impression")),
            "events" to listOf(mapOf("type" to "visible_impression", "urls" to listOf("http://127.0.0.1/visible"))),
        ))
        val campaign = Campaign("slot", listOf(CampaignVariation("c", "e", "v", "d", listOf(content))))
        if (managed) adopt(campaign)
        return content to campaign
    }

    private fun adopt(campaign: Campaign) {
        InlineRecreationEntry(InlineRecreationSelection("slot", ChooseSdkHarness.PAGE, null), 1)
            .record(ContentResponse(null, listOf(campaign)), 1)
    }

    private fun host(h: ChooseSdkHarness, content: CampaignContent, campaign: Campaign) {
        repeat(2) { h.sdk.sendContentEngagement(ContentVisibleImpressionEngagement(content, campaign)) }
    }

    private fun automatic(content: CampaignContent, campaign: Campaign, list: Boolean) {
        if (list) ContentEventService.instance.sendInlineListVisibleImpression(content, campaign)
        else ContentEventService.instance.sendInlineVisibleImpression(content, campaign)
    }

    private fun verify(firstFailures: Int = 0, test: (ChooseSdkHarness, MutableList<String>) -> Unit) {
        ChooseSdkHarness().use { h ->
            val service = ContentEventService.instance
            val scopeField = service.javaClass.getDeclaredField("scope").apply { isAccessible = true }
            val oldScope = scopeField.get(service)
            val scope = CoroutineScope(SupervisorJob() + h.dispatcher)
            val repo = GravityRepository.instance
            val clientField = repo.javaClass.getDeclaredField("client").apply { isAccessible = true }
            val oldClient = clientField.get(repo)
            val hits = java.util.concurrent.CopyOnWriteArrayList<String>()
            val client = HttpClient(MockEngine(MockEngineConfig().apply {
                dispatcher = UnconfinedTestDispatcher(h.clock)
                addHandler { request ->
                    hits += request.url.encodedPath
                    respond("", if (hits.size <= firstFailures) HttpStatusCode.ServiceUnavailable else HttpStatusCode.NoContent)
                }
            }))
            scopeField.set(service, scope)
            clientField.set(repo, client)
            try { test(h, hits) }
            finally {
                scope.cancel(); scopeField.set(service, oldScope); clientField.set(repo, oldClient); client.close()
            }
        }
    }
}
