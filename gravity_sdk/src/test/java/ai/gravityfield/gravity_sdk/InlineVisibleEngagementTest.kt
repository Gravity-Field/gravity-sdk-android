package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
class InlineVisibleEngagementTest {
    @Test fun inlineUsesEngagementRetryAndEachNewLoadCanSendTheSameUrl() {
        ChooseSdkHarness().use { h ->
            val service = ContentEventService.instance
            val scopeField = service.javaClass.getDeclaredField("scope").apply { isAccessible = true }
            val oldScope = scopeField.get(service)
            val scope = CoroutineScope(SupervisorJob() + h.dispatcher)
            val repo = GravityRepository.instance
            val clientField = repo.javaClass.getDeclaredField("client").apply { isAccessible = true }
            val oldClient = clientField.get(repo)
            val hits = mutableListOf<String>()
            val client = HttpClient(MockEngine(MockEngineConfig().apply {
                dispatcher = UnconfinedTestDispatcher(h.clock)
                addHandler { request ->
                    hits += request.url.encodedPath
                    assertEquals("Bearer ${h.sdk.apiKey}", request.headers[HttpHeaders.Authorization])
                    respond("", if (hits.size == 1) HttpStatusCode.ServiceUnavailable else HttpStatusCode.NoContent)
                }
            }))
            scopeField.set(service, scope); clientField.set(repo, client)
            try {
                val content = CampaignContent.fromJson(mapOf(
                    "contentId" to "root", "contentType" to "native", "deliveryMethod" to "inline",
                    "variables" to mapOf("onVisibleImpression" to mapOf("action" to "visible_impression")),
                    "events" to listOf(mapOf("type" to "visible_impression", "urls" to listOf("http://127.0.0.1/visible"))),
                ))
                val campaign = Campaign("slot", listOf(CampaignVariation("c", "e", "v", "d", listOf(content))))
                service.sendInlineVisibleImpression(content, campaign)
                h.pump()
                assertEquals(listOf("/visible"), hits)
                assertEquals(1, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
                h.advance(1000)
                assertEquals(listOf("/visible", "/visible"), hits)
                assertEquals("A retry must not repeat the host callback", 1, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
                service.sendInlineVisibleImpression(content.copy(), campaign)
                h.pump()
                assertEquals("A new load must not use modal URL deduplication", listOf("/visible", "/visible", "/visible"), hits)
                assertEquals(2, h.callbacks.filterIsInstance<ContentVisibleImpressionEvent>().size)
            } finally {
                scope.cancel(); scopeField.set(service, oldScope); clientField.set(repo, oldClient); client.close()
            }
        }
    }
}
