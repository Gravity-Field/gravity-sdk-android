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
class InlineHostVisibleEngagementTest {
    @Test fun sdkThenHostCountsOnceForSingleAndList() = verify { h, hits ->
        for (list in listOf(false, true)) {
            val (content, campaign) = load()
            automatic(content, campaign, list)
            h.pump()
            host(h, content, campaign)
            h.until { hits.size >= if (list) 2 else 1 }
            h.advance(1000)
            assertEquals(if (list) 2 else 1, hits.size)
        }
        assertEquals(2, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
    }

    @Test fun hostThenSdkCountsOnceAndNewEqualLoadsCountAgain() = verify { h, hits ->
        for (list in listOf(false, true)) {
            val (content, campaign) = load()
            host(h, content, campaign)
            h.until { hits.size >= if (list) 2 else 1 }
            automatic(content, campaign, list)
            host(h, content, campaign)
            h.advance(1000)
            assertEquals(if (list) 2 else 1, hits.size)
        }
        assertEquals(2, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
    }

    @Test fun distinctContentSharingAUrlEachCounts() = verify { h, hits ->
        val first = load("first")
        val second = load("second")
        host(h, first.first, first.second)
        automatic(second.first, second.second, false)
        h.until { hits.size >= 2 }
        h.advance(1000)
        assertEquals(2, hits.size)
    }

    @Test fun unmanagedHostContentKeepsItsUrlDeduplication() = verify { h, hits ->
        val (content, campaign) = load(managed = false)
        host(h, content, campaign)
        h.until { hits.size == 1 }
        host(h, content, campaign)
        h.advance(1000)
        assertEquals(1, hits.size)
        assertEquals(0, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
    }

    @Test fun concurrentHostAndSdkReportsShareOneClaim() = verify { h, hits ->
        val (content, campaign) = load()
        val ready = java.util.concurrent.CountDownLatch(1)
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val host = workers.submit { ready.await(); host(h, content, campaign) }
            val sdk = workers.submit { ready.await(); repeat(10) { automatic(content, campaign, false) } }
            ready.countDown()
            host.get(5, java.util.concurrent.TimeUnit.SECONDS)
            sdk.get(5, java.util.concurrent.TimeUnit.SECONDS)
            h.until { hits.isNotEmpty() }
            h.advance(1000)
            assertEquals(1, hits.size)
            assertTrue(h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size <= 1)
        } finally { workers.shutdownNow() }
    }

    @Test fun hostReportBeforeAdoptionIsNotRepeatedByThePlacement() = verify { h, hits ->
        val (content, campaign) = load(managed = false)
        host(h, content, campaign)
        h.until { hits.size == 1 }
        adopt(campaign)
        automatic(content, campaign, false)
        h.advance(1000)
        assertEquals(1, hits.size)
        assertEquals(1, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
    }

    @Test fun coalescedCallersOwnIndependentInlineContent() {
        ChooseSdkHarness().use { h ->
            val first = h.scope.async { h.sdk.getInlineContentBySelector("a", ChooseSdkHarness.PAGE, null) }
            val second = h.scope.async { h.sdk.getInlineContentBySelector("a", ChooseSdkHarness.PAGE, null) }
            h.advance(10)
            h.until { first.isCompleted && second.isCompleted }
            val a = runBlocking { first.await()!! }
            val b = runBlocking { second.await()!! }
            assertEquals(1, h.chooseCount)
            assertNotSame(a.data.single().payload.single().contents.single(), b.data.single().payload.single().contents.single())
        }
    }

    @Test fun failedSdkDeliveryReleasesClaimForLaterHost() = verify(firstFailures = 4) { h, hits ->
        val (content, campaign) = load()
        automatic(content, campaign, false)
        h.pump(); h.advance(1000); h.advance(2000); h.advance(4000)
        assertEquals(4, hits.size)
        host(h, content, campaign)
        h.until { hits.size >= 5 }
        automatic(content, campaign, false)
        h.advance(1000)
        assertEquals(5, hits.size)
        assertEquals(1, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
    }

    @Test fun failedHostDeliveryReleasesClaimForLaterSdk() = verify(firstFailures = 4) { h, hits ->
        val (content, campaign) = load()
        host(h, content, campaign)
        h.pump(); h.advance(1000); h.advance(2000); h.advance(4000)
        assertEquals(4, hits.size)
        automatic(content, campaign, true)
        h.pump()
        host(h, content, campaign)
        h.advance(1000)
        assertEquals(5, hits.size)
        assertEquals(1, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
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
