package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import ai.gravityfield.gravity_sdk.utils.ProductEventService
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
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TooltipTrackingContractTest {
    @Test fun acceptedContentActionAndProductTrackingKeepOriginalApiKeyAcrossSdkReplacementBeforeSend() {
        ChooseSdkHarness().use { h ->
            val service=ContentEventService.instance
            val scopeField=service.javaClass.getDeclaredField("scope").apply { isAccessible=true }
            val previousScope=scopeField.get(service)
            val productService=ProductEventService.instance
            val productScopeField=productService.javaClass.getDeclaredField("scope").apply { isAccessible=true }
            val previousProductScope=productScopeField.get(productService)
            val scope=CoroutineScope(SupervisorJob()+h.dispatcher)
            val repository=GravityRepository.instance
            val clientField=repository.javaClass.getDeclaredField("client").apply { isAccessible=true }
            val previousClient=clientField.get(repository)
            val received=CopyOnWriteArrayList<Pair<String,String?>>()
            val client=HttpClient(MockEngine(MockEngineConfig().apply {
                dispatcher=UnconfinedTestDispatcher(h.clock)
                addHandler { request ->
                    received += request.url.encodedPath to request.headers[HttpHeaders.Authorization]
                    respond("{}",HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                }
            }))
            scopeField.set(service,scope)
            productScopeField.set(productService,scope)
            clientField.set(repository,client)
            try {
                val content=CampaignContent("snapshot-root",null,DeliveryMethod.TOOLTIP,"native",null,
                    Variables(null,emptyList(),null,ContentActionModel(Action.IMPRESSION),null,ContentActionModel(Action.CLOSE)),
                    null,null,null,listOf(Event(Action.IMPRESSION,listOf("https://tracking.test/impression")),Event(Action.CLOSE,listOf("https://tracking.test/close")),Event(Action.COPY,listOf("https://tracking.test/action"))))
                val campaign=Campaign("a",listOf(CampaignVariation("101","e","v","d",listOf(content))))
                val acceptedKey=h.sdk.apiKey
                service.sendContentImpression(content,campaign)
                service.sendContentClosed(content,campaign)
                h.sdk.onClickHandler(OnClickModel(Action.COPY,"copied",null,null,null,null,null,false),content,campaign,h.activity.get())
                val slot=Slot(mapOf("sku" to "a"),false,1,"slot",listOf(
                    ProductEvent(ProductAction.CLICK,listOf("https://tracking.test/product-click")),
                    ProductEvent(ProductAction.VISIBLE_IMPRESSION,listOf("https://tracking.test/product-visible"))))
                productService.sendProductClick(slot,content,campaign)
                productService.sendProductVisibleImpression(slot,content,campaign)
                assertTrue("Tracking is held at its accepted coroutine boundary",received.isEmpty())
                GravitySDK.initialize(h.activity.get(),"replacement-key","replacement-section",{})
                h.until { received.size==5 }
                assertEquals(setOf("/impression","/close","/action","/product-click","/product-visible"),received.map { it.first }.toSet())
                assertTrue("C-026: accepted URLs require original explicit Authorization: $received",received.all { it.second=="Bearer $acceptedKey" })
            } finally {
                scope.cancel()
                scopeField.set(service,previousScope)
                productScopeField.set(productService,previousProductScope)
                clientField.set(repository,previousClient)
                client.close()
            }
        }
    }
}
