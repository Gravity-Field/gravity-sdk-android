package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.network.ErrorReportLimiter
import ai.gravityfield.gravity_sdk.ui.AnchorRegistration
import ai.gravityfield.gravity_sdk.ui.AnchorRegistry
import ai.gravityfield.gravity_sdk.ui.GravityAnchorView
import ai.gravityfield.gravity_sdk.utils.TooltipRect
import ai.gravityfield.gravity_sdk.utils.VisibleImpressionStore
import ai.gravityfield.gravity_sdk.utils.Logger
import android.view.View
import android.view.ViewGroup
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.*
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import org.json.JSONObject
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
class AnchorFetchContractTest {
    @Test fun removedInFlightOwnerDoesNotMakeANewInstanceCandidateOnly() = runBlocking {
        ChooseSdkHarness().use { h ->
            val old=anchor(h)
            h.responseGate=CompletableDeferred()
            val first=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a",ChooseSdkHarness.PAGE) }
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { h.responseEntered.isCompleted }
            AnchorRegistry.unregister(old)
            val next=anchor(h);next.onReady();next.view!!.viewTreeObserver.dispatchOnPreDraw();h.pump()
            h.until { h.batcher.pendingCount==1 }
            h.responseGate!!.complete(Unit)
            h.until { first.isCompleted };h.pump();h.advance(10)
            try { h.until { first.isCompleted && !next.fetching() } } catch(failure:Throwable) {
                throw AssertionError("first=${first.isCompleted}, pending=${next.pending}, fetching=${next.fetching()}, candidate=${next.candidateOnly}, batch=${h.batcher.pendingCount}, choose=${h.chooseCount}, prepared=${h.prepared.size}",failure)
            }
            first.await()
            assertEquals(1,h.prepared.size)
            assertEquals("Main coalesces pending requests, not an older in-flight request",2,h.chooseCount)
        }
    }
    @Test fun candidateCreatedDuringExplicitRequestStaysCandidateAfterAnEmptyPresentation() = runBlocking {
        ChooseSdkHarness().use { h ->
            anchor(h)
            h.responseGate=CompletableDeferred()
            val first=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a",ChooseSdkHarness.PAGE) }
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { h.responseEntered.isCompleted }
            val candidate=anchor(h)
            h.responseGate!!.complete(Unit);h.until { first.isCompleted };first.await()
            candidate.onReady();candidate.view!!.viewTreeObserver.dispatchOnPreDraw();h.pump();h.advance(20)
            h.until { !candidate.fetching() }
            assertEquals(1,h.chooseCount)
        }
    }
    @Test fun newInstanceMayChooseAfterPreviousInstanceFinishedWithoutATooltip() = runBlocking {
        ChooseSdkHarness().use { h ->
            val first=anchor(h)
            first.onReady();first.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { h.prepared.size==1 && !first.fetching() }
            val next=anchor(h)
            next.onReady();next.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { h.prepared.size==2 }
            assertEquals(2,h.chooseCount)
        }
    }
    @Test fun inFlightAnchorResponseUnderLockWaitsWithoutPreparationUntilUnlock() = runBlocking {
        ChooseSdkHarness().use { h ->
            val registration=anchor(h)
            h.responseGate=CompletableDeferred()
            registration.onReady();registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { h.responseEntered.isCompleted }
            h.sdk.lockPresentation();h.responseGate!!.complete(Unit)
            h.until { !registration.pending }
            assertTrue(h.prepared.isEmpty())
            h.sdk.unlockPresentation();registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { h.prepared.size==1 }
            assertEquals(2,h.chooseCount)
        }
    }
    @Test fun lockBeforeFlushDefersOnlyAnchorAndKeepsIndependentHeadlessPeer() = runBlocking {
        ChooseSdkHarness().use { h ->
            val registration=anchor(h)
            registration.onReady();registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 }
            val peer=async(Dispatchers.Unconfined) { h.sdk.getContentBySelector("b",ChooseSdkHarness.PAGE) }
            h.pump();assertEquals(2,h.batcher.pendingCount)
            h.sdk.lockPresentation();h.advance(10);h.until { peer.isCompleted };peer.await()
            val sent=h.requests.single { it.first.endsWith("/choose") }.second.getJSONArray("data")
            assertEquals(1,sent.length());assertEquals("b",sent.getJSONObject(0).getString("selector"))
            assertTrue(h.prepared.isEmpty())
            h.sdk.unlockPresentation();registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { h.prepared.size==1 }
            assertEquals(2,h.chooseCount)
        }
    }
    @Test fun unlockWaitsUntilDeferredAnchorIsAtLeastHalfVisible() = runBlocking {
        ChooseSdkHarness().use { h ->
            val registration=anchor(h)
            registration.fullBounds={ TooltipRect(20.0,130.0,100.0,100.0) }
            h.sdk.lockPresentation()
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.pump();h.until { pending.isCompleted };pending.await()
            h.sdk.unlockPresentation()
            registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.pump();h.advance(20)
            assertEquals(0,h.chooseCount)
            registration.fullBounds={ TooltipRect(20.0,130.0,40.0,40.0) }
            registration.geometryChanged()
            registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.pump();h.advance(20)
            h.until { h.prepared.size==1 }
            assertEquals(1,h.chooseCount)
        }
    }
    @Test fun presentationLockDefersAnchorUntilUnlockWithoutAnotherReadyCallback() = runBlocking {
        ChooseSdkHarness().use { h ->
            val registration=anchor(h);h.sdk.lockPresentation()
            val request=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.pump();h.advance(10);h.until { request.isCompleted };request.await()
            assertTrue(h.prepared.isEmpty())
            assertTrue(h.callbacks.isEmpty())
            assertEquals(0,h.chooseCount)
            h.sdk.unlockPresentation()
            registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.pump();h.until { h.batcher.pendingCount==1 };h.advance(10)
            h.until { h.prepared.size==1 }
            h.sdk.unlockPresentation()
            registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.pump();h.advance(20)
            assertEquals(1,h.chooseCount)
        }
    }
    @Test fun anchorDeliveredModalFormKeepsTheRequestPageContext() = runBlocking {
        ChooseSdkHarness().use { h ->
            h.activity.get().setContentView(android.widget.FrameLayout(h.activity.get()))
            anchor(h)
            h.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible = true }
                .set(h.sdk, InAppPreparation { content, _ -> content })
            val response = JSONObject(ChooseSdkHarness.CONTENT)
            response.getJSONArray("data").getJSONObject(0).getJSONArray("payload").getJSONObject(0)
                .getJSONArray("contents").getJSONObject(0).getJSONObject("variables")
                .getJSONArray("elements").put(JSONObject("""{"type":"text-input","attributeName":"message","placeholder":"Message"}"""))
            val page = PageContext(ContextType.HOMEPAGE, listOf("anchor-page"), "homepage")
            withResponse(h, { response.toString() to HttpStatusCode.OK }) {
                val pending = async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(), "a", page) }
                h.until { h.batcher.pendingCount == 1 }; h.advance(10)
                h.until { pending.isCompleted }; pending.await()
                val bindings = h.sdk.javaClass.getDeclaredField("formBindings").apply { isAccessible = true }
                    .get(h.sdk) as List<*>
                val form = bindings.single() as ai.gravityfield.gravity_sdk.forms.FormBinding
                assertEquals(page, form.session.pageContext)
            }
        }
    }

    private fun fixture(file: String,id: String): JSONObject {
        val resource=javaClass.getResource(file) ?: error("Missing fixture $file")
        val vectors=JSONObject(resource.readText()).getJSONArray("vectors")
        return (0 until vectors.length()).map { vectors.getJSONObject(it) }.single { it.getString("id")==id }
    }
    private fun anchor(h: ChooseSdkHarness,selector: String="a"): AnchorRegistration {
        val view=View(h.activity.get())
        (h.activity.get().window.decorView as ViewGroup).addView(view,ViewGroup.LayoutParams(40,40))
        return AnchorRegistration(selector,view) { TooltipRect(20.0,130.0,40.0,40.0) }.also {
            it.pageContext=ChooseSdkHarness.PAGE
            AnchorRegistry.register(it)
        }
    }
    private suspend fun <T> withResponse(h: ChooseSdkHarness,body: (Int)->Pair<String,HttpStatusCode>,block: suspend ()->T): T {
        val repo=GravityRepository.instance
        val field=repo.javaClass.getDeclaredField("client").apply { isAccessible=true }
        val previous=field.get(repo)
        var calls=0
        val client=HttpClient(MockEngine(MockEngineConfig().apply {
            dispatcher=UnconfinedTestDispatcher(h.clock)
            addHandler { request ->
                h.requests += request.url.encodedPath to JSONObject((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
                val answer=if(request.url.encodedPath.endsWith("/choose")) body(calls++) else "{\"user\":{\"uid\":\"u\",\"ses\":\"s\"},\"campaigns\":[]}" to HttpStatusCode.OK
                if(request.url.encodedPath.endsWith("/choose")) {
                    h.responseEntered.complete(Unit)
                    h.responseGate?.await()
                }
                respond(answer.first,answer.second,headersOf(HttpHeaders.ContentType,"application/json"))
            }
        })) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults=true }) }
        }
        field.set(repo,client)
        try { return block() } finally { field.set(repo,previous); client.close() }
    }

    private suspend fun <T> withErrorReports(h: ChooseSdkHarness,reports: MutableList<JSONObject>,block: suspend ()->T): T {
        val repo=GravityRepository.instance
        val delegate=repo.javaClass.getDeclaredField("errorReportingClient\$delegate").apply { isAccessible=true }
        val previousClient=delegate.get(repo)
        val limiterField=repo.javaClass.getDeclaredField("errorReportLimiter").apply { isAccessible=true }
        val previousLimiter=limiterField.get(repo)
        val previousEnabled=GravitySDK.instance.errorReportingEnabled
        val client=HttpClient(MockEngine(MockEngineConfig().apply {
            dispatcher=UnconfinedTestDispatcher(h.clock)
            addHandler { request ->
                reports += JSONObject((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
                respond("{}",HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
            }
        })) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults=true }) }
        }
        delegate.set(repo,lazy { client })
        limiterField.set(repo,ErrorReportLimiter())
        GravitySDK.instance.errorReportingEnabled=true
        try { return block() } finally {
            awaitErrorReports()
            GravitySDK.instance.errorReportingEnabled=previousEnabled
            delegate.set(repo,previousClient)
            limiterField.set(repo,previousLimiter)
            client.close()
        }
    }

    private suspend fun awaitErrorReports() {
        val scope=Logger.javaClass.getDeclaredField("ioScope").apply { isAccessible=true }.get(Logger) as CoroutineScope
        scope.coroutineContext[Job]!!.children.toList().joinAll()
    }

    @Test fun choose047ResetDuringPendingAnchorBatchPostsOnlyFreshIdentity() = runBlocking {
        val vector=fixture("/feature-parity/choose.json","CHOOSE-047")
        val expected=vector.getJSONObject("expectedOutcome")
        ChooseSdkHarness().use { h ->
            val registration=anchor(h)
            val response=vector.getJSONObject("input").getJSONObject("newIdentityResponse").toString()
            withResponse(h,{ response to HttpStatusCode.OK }) {
                val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
                h.until { h.batcher.pendingCount==1 }
                h.advance(5)
                assertEquals(expected.getInt("posts_under_old_identity"),h.chooseCount)
                h.sdk.resetUser()
                h.until { h.batcher.pendingCount==1 || pending.isCompleted }
                assertFalse("C-005: reset must replace the invalidated old waiter",pending.isCompleted)
                h.advance(10)
                h.until { pending.isCompleted }
                pending.await()
                assertEquals(expected.getInt("posts_under_new_identity"),h.chooseCount)
                val wire=h.requests.single { it.first.endsWith("/choose") }.second
                assertTrue("Reset requests must not carry the old custom identity",wire.getJSONObject("user").isNull("custom"))
                assertTrue(registration.current())
                assertEquals("fresh",h.sdk.getUserId())
                assertTrue(h.prepared.isEmpty())
                assertTrue(h.callbacks.isEmpty())
                assertEquals(expected.getInt("error_reports"),h.requests.count { it.first.contains("error") })
            }
        }
    }

    @Test fun inFlightIdentityChangesCollapseToLatestUserAndDiscardOldLoad() = runBlocking {
        ChooseSdkHarness().use { h ->
            anchor(h)
            h.responseGate=CompletableDeferred()
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.until { h.batcher.pendingCount==1 }
            h.advance(10); h.until { h.responseEntered.isCompleted }
            h.sdk.setUser("intermediate","session-2")
            h.sdk.setUser("latest","session-3")
            assertTrue(h.callbacks.isEmpty())
            h.responseGate!!.complete(Unit)
            h.until { h.batcher.pendingCount==1 || pending.isCompleted }
            assertFalse(pending.isCompleted)
            h.advance(10); h.until { pending.isCompleted }
            pending.await()
            assertEquals(2,h.chooseCount)
            val user=h.requests.last { it.first.endsWith("/choose") }.second.getJSONObject("user")
            assertEquals("latest",user.getString("custom"))
            assertEquals("session-3",user.getString("ses"))
            assertEquals(listOf("review-content"),h.prepared.toList())
            assertEquals(0,h.callbacks.count { it is ContentLoadEvent })
            assertTrue(h.callbacks.none { it is ContentImpressionEvent || it is ContentCloseEvent })
        }
    }

    @Test fun staleHttpFailureAlsoFetchesLatestIdentityWithoutOldLoad() = runBlocking { staleFailureWithHeadlessPeer("a") }

    @Test fun staleMixedAnchorAndHeadlessFailureKeepsMainDiagnosticPolicy() = runBlocking { staleFailureWithHeadlessPeer("b") }

    private suspend fun staleFailureWithHeadlessPeer(peer: String) = coroutineScope {
        ChooseSdkHarness().use { h ->
            anchor(h)
            h.responseGate=CompletableDeferred()
            val reports=mutableListOf<JSONObject>()
            withErrorReports(h,reports) { withResponse(h,{ i -> if(i==0) "{\"user\":{\"uid\":\"old\"},\"data\":[]}" to HttpStatusCode.InternalServerError else ChooseSdkHarness.CONTENT to HttpStatusCode.OK }) {
                val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a",ChooseSdkHarness.PAGE) }
                h.until { h.batcher.pendingCount==1 }
                // Keep the shared old executor alive after its presentation waiter is invalidated.
                val independent=async(Dispatchers.Unconfined) { h.sdk.getContentBySelector(peer,ChooseSdkHarness.PAGE) }
                val oldItems=if(peer=="a") 1 else 2
                h.pump(); assertEquals(oldItems,h.batcher.pendingCount)
                h.advance(10); h.until { h.responseEntered.isCompleted }
                assertEquals("Peer must share the old HTTP envelope",oldItems,h.requests.single { it.first.endsWith("/choose") }.second.getJSONArray("data").length())
                h.sdk.setUser("latest","new-session")
                h.responseGate!!.complete(Unit)
                h.until { h.batcher.pendingCount==1 || pending.isCompleted }
                assertFalse(pending.isCompleted)
                h.advance(10); h.until { pending.isCompleted && independent.isCompleted }; pending.await()
                assertNull(independent.await())
                assertEquals(2,h.chooseCount)
                assertEquals("Fresh content must reach preparation; requests=${h.requests}",listOf("review-content"),h.prepared.toList())
                assertEquals(0,h.callbacks.count { it is ContentLoadEvent })
                h.pump()
                awaitErrorReports()
                assertEquals("Main retains HTTP server diagnostics even when presentation ownership is stale",1,reports.size)
                assertTrue(reports.single().getString("message").contains("HTTP 500"))
            } }
        }
    }

    @Test fun currentHttpFailureStillUsesConfiguredDiagnosticTransport() = runBlocking {
        ChooseSdkHarness().use { h ->
            anchor(h)
            val reports=mutableListOf<JSONObject>()
            withErrorReports(h,reports) { withResponse(h,{ "{}" to HttpStatusCode.InternalServerError }) {
                val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
                h.until { h.batcher.pendingCount==1 }; h.advance(10)
                h.until { pending.isCompleted }; pending.await()
                awaitErrorReports()
                assertEquals(1,reports.size)
                assertTrue(reports.single().getString("message").contains("HTTP 500"))
                assertTrue(h.callbacks.isEmpty()); assertTrue(h.prepared.isEmpty())
            } }
        }
    }

    @Test fun staleNullPreparationRetriesLatestIdentityButScreenLossSuppressesRetry() = runBlocking {
        for (screenLost in listOf(false,true)) ChooseSdkHarness().use { h ->
            anchor(h)
            val entered=CompletableDeferred<Unit>()
            val release=CompletableDeferred<Unit>()
            var preparations=0
            h.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(h.sdk,
                InAppPreparation { _, _ ->
                    preparations++
                    if(preparations==1) { entered.complete(Unit); release.await() }
                    null
                })
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.until { h.batcher.pendingCount==1 }; h.advance(10); h.until { entered.isCompleted }
            if(screenLost) h.sdk.presentationGate.beginRequest("different-screen",true)
            h.sdk.setUser("latest","new-session")
            release.complete(Unit)
            h.until { h.batcher.pendingCount==1 || pending.isCompleted }
            if(screenLost) {
                assertTrue("C-006: route loss wins over identity retry",pending.isCompleted)
                assertEquals(0,h.batcher.pendingCount)
            } else {
                assertFalse("C-005: stale null preparation must retry",pending.isCompleted)
                h.advance(10); h.until { pending.isCompleted }
            }
            pending.await()
            assertEquals(if(screenLost) 1 else 2,h.chooseCount)
            assertEquals(if(screenLost) 1 else 2,preparations)
            assertTrue(h.callbacks.none { it is ContentImpressionEvent || it is ContentCloseEvent })
        }
    }

    @Test fun firstAutomaticEventDoesNotInvalidatePendingPassiveAnchor() = runBlocking {
        ChooseSdkHarness().use { h ->
            anchor(h)
            withResponse(h,{ ChooseSdkHarness.CONTENT to HttpStatusCode.OK }) {
                val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
                h.until { h.batcher.pendingCount==1 }
                val eventPage=PageContext(ContextType.OTHER,emptyList(),"/first-event")
                h.sdk.triggerEvent(listOf(CustomEvent("anchor-test","Anchor test")),eventPage,h.activity.get())
                h.until { h.requests.any { it.first.endsWith("/event") } }
                assertFalse(pending.isCompleted)
                h.advance(10); h.until { pending.isCompleted }; pending.await()
                assertEquals(1,h.chooseCount)
                assertEquals(listOf("review-content"),h.prepared.toList())
                assertEquals(0,h.callbacks.count { it is ContentLoadEvent })
            }
        }
    }

    @Test fun life084FailedReadyFetchKeepsOnceFlagAcrossCallbacksAndLayout() = runBlocking {
        val expected=fixture("/tooltip/presentation-lifecycle.json","LIFE-084").getJSONObject("expectedOutcome")
        ChooseSdkHarness().use { h ->
            val registration=anchor(h)
            withResponse(h,{ "{}" to HttpStatusCode.InternalServerError }) {
                registration.onReady()
                registration.view!!.viewTreeObserver.dispatchOnPreDraw()
                h.until { h.batcher.pendingCount==1 }
                h.advance(10)
                h.until { !registration.pending && h.chooseCount==1 }
                registration.onReady()
                registration.onReady()
                registration.view!!.viewTreeObserver.dispatchOnPreDraw()
                h.pump(); h.advance(20)
                assertEquals(expected.getInt("chooseCalls"),h.chooseCount)
                assertEquals(expected.getBoolean("onceFlag"),registration.requested)
                assertTrue(h.callbacks.isEmpty()); assertTrue(h.prepared.isEmpty())
            }
        }
    }

    @Test fun unmountWithIdentityChangeDiscardsResultAndNeverRefetches() = runBlocking {
        ChooseSdkHarness().use { h ->
            val registration=anchor(h)
            h.responseGate=CompletableDeferred()
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.until { h.batcher.pendingCount==1 }; h.advance(10); h.until { h.responseEntered.isCompleted }
            AnchorRegistry.unregister(registration)
            h.sdk.setUser("latest","s")
            h.responseGate!!.complete(Unit)
            h.until { pending.isCompleted }; pending.await(); h.advance(20)
            assertEquals(1,h.chooseCount)
            assertEquals(0,h.batcher.pendingCount)
            assertTrue(h.callbacks.isEmpty()); assertTrue(h.prepared.isEmpty())
        }
    }

    @Test fun duplicateRegistrationKeepsFirstRequestOwnerAndOldDisposalKeepsSecond() = runBlocking {
        ChooseSdkHarness().use { h ->
            val old=anchor(h)
            h.responseGate=CompletableDeferred()
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.until { h.batcher.pendingCount==1 }; h.advance(10); h.until { h.responseEntered.isCompleted }
            val replacement=anchor(h)
            h.responseGate!!.complete(Unit)
            h.until { pending.isCompleted }; pending.await()
            AnchorRegistry.unregister(old)
            assertSame(replacement,AnchorRegistry.get("a"))
            assertTrue(h.callbacks.isEmpty()); assertEquals(listOf("review-content"),h.prepared.toList())
            assertEquals(1,h.chooseCount)
        }
    }

    @Test fun sdkReplacementKeepsMountedReadyAnchorAndFetchesOnceForNewInstance() = runBlocking {
        ChooseSdkHarness().use { h ->
            val registration=anchor(h)
            registration.onReady()
            registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 }; h.advance(10)
            h.until { !registration.pending && h.prepared.size==1 }
            GravitySDK.initialize(h.activity.get(),h.sdk.apiKey,h.sdk.section,{ h.callbacks += it },
                inAppPreparation=InAppPreparation { content, _ -> h.prepared += content.contentId; null })
            assertSame(registration,AnchorRegistry.get("a"))
            registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 }; h.advance(10)
            h.until { !registration.pending && h.prepared.size==2 }
            registration.onReady()
            registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.pump();h.advance(20)
            assertEquals("C-002/C-007: replacement gets one fresh fetch, repeated readiness stays deduped",2,h.chooseCount)
        }
    }

    @Test fun concurrentExplicitFetchesKeepTheirOwnPageContextsAndAwaitBothResults() = runBlocking {
        ChooseSdkHarness().use { h ->
            anchor(h)
            h.responseGate=CompletableDeferred()
            val one=PageContext(ContextType.PRODUCT,listOf("one"),"/one")
            val two=PageContext(ContextType.CATEGORY,listOf("two"),"/two")
            val first=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a",one) }
            h.until { h.batcher.pendingCount==1 }
            val second=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a",two) }
            h.pump()
            assertFalse("Public explicit fetch must not return just because its token has another pending fetch",second.isCompleted)
            assertEquals(2,h.batcher.pendingCount)
            h.advance(10);h.until { h.chooseCount==2 }
            assertFalse(first.isCompleted);assertFalse(second.isCompleted)
            h.responseGate!!.complete(Unit)
            h.until { first.isCompleted && second.isCompleted };first.await();second.await()
            val contexts=h.requests.filter { it.first.endsWith("/choose") }.map { it.second.getJSONObject("ctx") }
            assertEquals(setOf("/one","/two"),contexts.map { it.getString("location") }.toSet())
            assertEquals(setOf("one","two"),contexts.map { it.getJSONArray("data").getString(0) }.toSet())
        }
    }

    @Test fun explicitFetchBeforeReadinessDoesNotConsumeOnReadyOnceFlag() = runBlocking {
        ChooseSdkHarness().use { h ->
            val registration=anchor(h)
            val explicit=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a",ChooseSdkHarness.PAGE) }
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { explicit.isCompleted };explicit.await()
            assertFalse("An explicit public fetch does not own the widget ready-once state",registration.requested)
            assertFalse(registration.ready)
            registration.onReady()
            registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 };h.advance(10);h.until { h.prepared.size==2 && !registration.pending }
            registration.onReady()
            registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.pump();h.advance(20)
            assertEquals(2,h.chooseCount)
        }
    }

    @Test fun nativeReattachKeepsOnceForSameIdentityButFetchesOnceForChangedIdentity() = runBlocking {
        for(changed in listOf(false,true)) ChooseSdkHarness().use { h ->
            val decor=h.activity.get().window.decorView as ViewGroup
            val view=GravityAnchorView(h.activity.get()).apply { selector="a";init(ChooseSdkHarness.PAGE) }
            decor.addView(view,ViewGroup.LayoutParams(40,40))
            view.onReady();view.viewTreeObserver.dispatchOnPreDraw()
            h.until { h.batcher.pendingCount==1 };h.advance(10)
            val registration=requireNotNull(AnchorRegistry.get("a"))
            h.until { h.prepared.size==1 && !registration.pending };h.pump()
            decor.removeView(view)
            assertNull(AnchorRegistry.get("a"))
            if(changed) h.sdk.setUser("reattached-user","new-session")
            decor.addView(view,ViewGroup.LayoutParams(40,40))
            assertSame(registration,AnchorRegistry.get("a"))
            view.onReady();view.viewTreeObserver.dispatchOnPreDraw();h.pump()
            assertEquals("Reattached ready view schedules only the new identity",if(changed) 1 else 0,h.batcher.pendingCount)
            if(changed) {
                h.advance(10)
                h.until { h.prepared.size==2 && !registration.pending }
                assertEquals("reattached-user",h.requests.last { it.first.endsWith("/choose") }.second.getJSONObject("user").getString("custom"))
            }
            view.onReady();view.viewTreeObserver.dispatchOnPreDraw();h.pump();h.advance(20)
            assertEquals("C-002/C-003: once state is scoped to the surviving registration and identity",if(changed) 2 else 1,h.chooseCount)
        }
    }

    @Test fun explicitFetchPageContextOverridesRegisteredReadyContext() = runBlocking {
        ChooseSdkHarness().use { h ->
            anchor(h)
            val explicit=PageContext(ContextType.PRODUCT,listOf("sku-explicit"),"/explicit")
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a",explicit) }
            h.until { h.batcher.pendingCount==1 }; h.advance(10); h.until { pending.isCompleted }; pending.await()
            val context=h.requests.single { it.first.endsWith("/choose") }.second.getJSONObject("ctx")
            assertEquals("/explicit",context.getString("location"))
            assertEquals("PRODUCT",context.getString("type"))
            assertEquals(listOf("sku-explicit"),(0 until context.getJSONArray("data").length()).map { context.getJSONArray("data").getString(it) })
        }
    }

    @Test fun omittedExplicitPageContextUsesDefaultInsteadOfRegisteredReadyContext() = runBlocking {
        ChooseSdkHarness().use { h ->
            anchor(h)
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.until { h.batcher.pendingCount==1 }; h.advance(10); h.until { pending.isCompleted }; pending.await()
            val context=h.requests.single { it.first.endsWith("/choose") }.second.getJSONObject("ctx")
            assertEquals("",context.getString("location"))
            assertEquals("OTHER",context.getString("type"))
            assertEquals(0,context.getJSONArray("data").length())
        }
    }

    @Test fun selectorSkipsEmptyFirstVariation() = runBlocking {
        ChooseSdkHarness().use { h ->
            val response = JSONObject(ChooseSdkHarness.CONTENT)
            val campaign = response.getJSONArray("data").getJSONObject(0)
            val usable = campaign.getJSONArray("payload").getJSONObject(0)
            val empty = JSONObject(usable.toString()).put("campaignId", "empty").put("contents", org.json.JSONArray())
            campaign.put("payload", org.json.JSONArray().put(empty).put(usable))
            withResponse(h, { response.toString() to HttpStatusCode.OK }) {
                val pending = async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(), "a") }
                h.until { h.batcher.pendingCount == 1 }; h.advance(10); h.until { pending.isCompleted }; pending.await()
                assertEquals(listOf("review-content"), h.prepared.toList())
            }
        }
    }

    @Test fun unregisteredSelectorStillPreparesEligibleNonTooltipDelivery() = runBlocking {
        ChooseSdkHarness().use { h ->
            assertNull(AnchorRegistry.get("a"))
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.until { h.batcher.pendingCount==1 }; h.advance(10); h.until { pending.isCompleted }; pending.await()
            assertEquals(listOf("review-content"),h.prepared.toList())
            assertEquals(0,h.callbacks.count { it is ContentLoadEvent })
            assertTrue(h.callbacks.none { it is ContentImpressionEvent })
        }
    }

    @Test fun life057MissingAnchorDoesNotPrepareOrEmitLoadOrAppearance() = runBlocking {
        val expected=fixture("/tooltip/presentation-lifecycle.json","LIFE-057").getJSONObject("expectedOutcome")
        ChooseSdkHarness().use { h ->
            val response=JSONObject(ChooseSdkHarness.CONTENT)
            val contents=response.getJSONArray("data").getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents")
            contents.getJSONObject(0).put("contentId","root").put("deliveryMethod","tooltip")
            contents.put(JSONObject("""{"contentId":"step2","deliveryMethod":"modal","contentType":"native","step":2,"variables":{"elements":[{"type":"text","text":"Next"}]}}"""))
            withResponse(h,{ response.toString() to HttpStatusCode.OK }) {
                val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
                h.until { h.batcher.pendingCount==1 }; h.advance(10); h.until { pending.isCompleted }; pending.await(); h.pump()
                assertEquals((0 until expected.getJSONArray("loadedContentIds").length()).map { expected.getJSONArray("loadedContentIds").getString(it) },h.callbacks.filterIsInstance<ContentLoadEvent>().map { it.content.contentId })
                assertEquals(expected.getInt("preparationCalls"),h.prepared.size)
                assertEquals(expected.getInt("impressions"),h.callbacks.count { it is ContentImpressionEvent })
            }
        }
    }

    @Test fun reservationRejectionDoesNotLoadPrepareOrImpress() = runBlocking {
        val expected=fixture("/tooltip/presentation-lifecycle.json","LIFE-058").getJSONObject("expectedOutcome")
        ChooseSdkHarness().use { h ->
            anchor(h)
            (h.sdk.javaClass.getDeclaredMethod("getVisibleImpressionStore").apply { isAccessible=true }.invoke(h.sdk) as VisibleImpressionStore).load()
            assertNotNull(h.sdk.presentationGate.reserve("101",h.sdk.presentationGate.passiveRequest()))
            val pending=async(Dispatchers.Unconfined) { h.sdk.fetchAnchorContent(h.activity.get(),"a") }
            h.until { h.batcher.pendingCount==1 }; h.advance(10); h.until { pending.isCompleted }; pending.await(); h.pump()
            assertEquals(0,h.callbacks.count { it is ContentLoadEvent })
            assertEquals(expected.getInt("preparationCalls"),h.prepared.size)
            assertEquals(expected.getInt("impressions"),h.callbacks.count { it is ContentImpressionEvent })
        }
    }
}
