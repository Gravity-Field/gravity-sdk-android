package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.toMap as wireMap
import ai.gravityfield.gravity_sdk.ui.AnchorRegistration
import ai.gravityfield.gravity_sdk.ui.AnchorRegistry
import ai.gravityfield.gravity_sdk.ui.TooltipOverlay
import ai.gravityfield.gravity_sdk.utils.TooltipPlacement
import ai.gravityfield.gravity_sdk.utils.TooltipLifecycle
import ai.gravityfield.gravity_sdk.utils.TooltipRect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.compositionContext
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TooltipOverlayContractTest {
    @Test fun unknownCloseOnClickClosesTooltipOnceAndIgnoresLaterTaps() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            h.frame(overlay)
            @Suppress("UNCHECKED_CAST")
            val click=overlay.javaClass.getDeclaredField("action").apply {isAccessible=true}.get(overlay) as (OnClickModel)->Unit
            click(OnClickModel.fromJson(mapOf("action" to "future","closeOnClick" to false)))
            assertFalse(overlay.isClosing)
            click(OnClickModel.fromJson(mapOf("action" to "future","closeOnClick" to true)))
            assertTrue(overlay.isClosing)
            click(OnClickModel(Action.COPY,"late",null,null,null,null,null,false))
            h.composeOnly();h.awaitIoJobs();h.sdk.pump()
            assertEquals(1,h.sdk.callbacks.count {it is ContentCloseEvent})
            assertFalse(h.sdk.callbacks.any {it is CopyEvent})
        }
    }

    @Test fun staticAnchorTallContentKeepsChoiceTimeClamp()=assertStaticTallBody(true)
    @Test fun staticAnchorTallContentWithoutFlipKeepsChoiceTimeClamp()=assertStaticTallBody(false)
    private fun assertStaticTallBody(allowFlip:Boolean)=runBlocking {
        OverlayHarness(direction="top",allowFlip=allowFlip).use { h ->
            h.windowFrame=android.graphics.Rect(0,0,320,470)
            h.bounds=TooltipRect(80.0,250.0,40.0,40.0)
            assertEquals(allowFlip,ai.gravityfield.gravity_sdk.utils.TooltipDecisionSettings.fromJson(h.rootContent.variables!!.raw).allowFlip)
            h.load();val overlay=h.overlay()
            val body=overlay.getChildAt(0) as androidx.compose.ui.platform.ComposeView
            val scroll=androidx.compose.foundation.ScrollState(0)
            body.setContent {
                Box(Modifier.fillMaxWidth().verticalScroll(scroll).height(400.dp))
            }
            h.composeOnly()
            val placements=mutableListOf<TooltipPlacement>()
            repeat(6) {
                h.composeOnly();h.frame(overlay)
                h.placement(overlay)?.let { placements+=it }
            }
            assertTrue(placements.size>=3)
            val attached=placements.first()
            assertEquals("top",attached.direction)
            assertTrue(attached.rect.y>=16.0-0.5)
            placements.forEach { assertEquals("Static content and anchor must keep the attach frame",attached,it) }
            assertEquals(attached.rect.height-8,body.height.toDouble(),0.5)
            assertTrue("Tall content remains scrollable inside its bounded body",scroll.maxValue>0)
        }
    }
    @Test fun attachedBodyGrowthAndShrinkRemeasureWithoutChangingSideOrCoveringArrow() = runBlocking {
        OverlayHarness(direction="top").use { h ->
            h.windowFrame=android.graphics.Rect(0,0,320,470)
            h.bounds=TooltipRect(80.0,250.0,40.0,40.0)
            h.load();val overlay=h.overlay()
            val height=androidx.compose.runtime.mutableStateOf(40)
            val body=overlay.getChildAt(0) as androidx.compose.ui.platform.ComposeView
            body.setContent { Box(Modifier.fillMaxWidth().height(height.value.dp)) }
            repeat(3) { h.frame(overlay) }
            val before=requireNotNull(h.placement(overlay))
            assertEquals("top",before.direction)
            for(size in listOf(120,30)) {
                height.value=size
                repeat(3) { h.composeOnly();h.frame(overlay) }
                val after=requireNotNull(h.placement(overlay))
                assertEquals("top",after.direction)
                assertEquals(size.toDouble(),after.rect.height-8,0.5)
                assertEquals(size,body.height)
                assertEquals(242.0,after.rect.bottom,0.5)
                assertEquals(after.rect.y+size,body.bottom.toDouble(),0.5)
                assertEquals(after.rect.bottom,after.rect.y+after.tipY,0.5)
            }
        }
    }
    @Test fun collapsingAndExpandingHostingBarNeverRechooseSide() = runBlocking {
        for(initiallyVisible in listOf(true,false)) OverlayHarness(direction="top").use { h ->
            h.windowFrame=android.graphics.Rect(0,0,320,470)
            h.bounds=TooltipRect(80.0,200.0,40.0,40.0)
            val decor=h.registration.view!!.rootView as ViewGroup
            val bar=android.widget.Toolbar(h.sdk.activity.get())
            decor.addView(bar,ViewGroup.LayoutParams(320,170));bar.layout(0,0,320,170)
            bar.visibility=if(initiallyVisible) View.VISIBLE else View.GONE
            h.load();val overlay=h.overlay()
            (overlay.getChildAt(0) as androidx.compose.ui.platform.ComposeView).setContent {
                Box(Modifier.fillMaxWidth().height(40.dp))
            }
            repeat(3) { h.frame(overlay) }
            val expected=if(initiallyVisible) "bottom" else "top"
            assertEquals(expected,requireNotNull(h.placement(overlay)).direction)
            bar.visibility=if(initiallyVisible) View.GONE else View.VISIBLE
            bar.layout(0,0,320,170)
            h.geometryChanged();h.frame(overlay)
            assertTrue(overlay.isDisplaying)
            assertEquals(expected,requireNotNull(h.placement(overlay)).direction)
        }
    }
    class CountingToolbar(context:android.content.Context):android.widget.Toolbar(context) {
        var samples=0
        override fun getGlobalVisibleRect(rect:android.graphics.Rect,offset:android.graphics.Point?):Boolean {
            samples++
            return super.getGlobalVisibleRect(rect,offset)
        }
    }
    @Test fun hostBarsAreSampledOncePerOverlayPreDraw() = runBlocking {
        OverlayHarness().use { h ->
            val bar=CountingToolbar(h.sdk.activity.get())
            val decor=h.registration.view!!.rootView as ViewGroup
            decor.addView(bar,ViewGroup.LayoutParams(-1,30))
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            bar.samples=0
            overlay.onPreDraw()
            assertEquals(1,bar.samples)
        }
    }
    @Test fun plainDialogWithoutViewTreeOwnersDeclinesMountSilently() = runBlocking {
        OverlayHarness().use { h ->
            val dialog=android.app.Dialog(h.sdk.activity.get())
            val host=View(dialog.context);dialog.setContentView(host);dialog.show()
            h.sdk.pump()
            val token=AnchorRegistration("dialog",host) { TooltipRect(80.0,130.0,40.0,40.0) }
            AnchorRegistry.register(token)
            try {
                val overlay=TooltipOverlay(token,h.rootContent,h.campaign,{true},{},{},{},{})
                assertFalse(overlay.mount())
                assertTrue(token.endedSilently)
                assertFalse(token.userClosed)
            } finally { AnchorRegistry.unregister(token);dialog.dismiss() }
        }
    }
    class TransitionActivity:androidx.activity.ComponentActivity() {
        var transitionRunning=false
        override fun isActivityTransitionRunning()=transitionRunning
    }
    @Test fun activityWindowTransitionDelaysAttachmentEvenWithStableAnchorGeometry() = runBlocking {
        OverlayHarness(activityClass=TransitionActivity::class.java).use { h ->
            val activity=h.sdk.activity.get() as TransitionActivity
            activity.transitionRunning=true
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            assertTrue(h.sdk.callbacks.none { it is ContentImpressionEvent })
            activity.transitionRunning=false
            h.frame(overlay);h.frame(overlay)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
        }
    }
    @Test fun candidateCreatedWhileBusyNeverRequestsAfterCloseUntilIdentityChanges() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val first=h.overlay();h.frame(first);h.frame(first)
            val peer=AnchorRegistration("a",h.registration.view!!) { TooltipRect(80.0,200.0,40.0,40.0) }
            peer.pageContext=h.registration.pageContext
            AnchorRegistry.register(peer);peer.onReady()
            first.dismiss();h.sdk.pump()
            peer.onReady();peer.returnedToScreen=true;peer.geometryChanged()
            peer.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(20)
            assertEquals(1,h.sdk.chooseCount)
            assertSame(peer,AnchorRegistry.get("a"))
            AnchorRegistry.unregister(h.registration)
            h.sdk.sdk.setUser("replacement","session");h.sdk.pump()
            peer.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump()
            h.sdk.until { h.sdk.batcher.pendingCount==1 };h.sdk.advance(10);h.sdk.until { h.overlays().isNotEmpty() }
            assertEquals(2,h.sdk.chooseCount)
            AnchorRegistry.unregister(peer)
        }
    }
    @Test fun silentlyExpiredFallbackCanRequestOnItsOwnReturnWithoutAnotherReadySignal() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.registration.ready=true
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            var preparations=0
            h.sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(h.sdk.sdk,
                InAppPreparation { content,_ -> if(++preparations==1) { entered.complete(Unit);release.await() };content })
            h.load(requester=h.registration);h.sdk.until { entered.isCompleted }
            var peerBounds:TooltipRect?=TooltipRect(80.0,200.0,40.0,40.0)
            val peer=AnchorRegistration("a",h.registration.view!!) { peerBounds }
            peer.pageContext=h.registration.pageContext
            AnchorRegistry.register(peer)
            assertTrue(peer.candidateOnly)
            h.registration.fullBounds={TooltipRect(80.0,130.0,100.0,100.0)}
            release.complete(Unit);h.sdk.pump()
            val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            peerBounds=null;overlay.onPreDraw()
            shadowOf(Looper.getMainLooper()).idleFor(10_000,TimeUnit.MILLISECONDS);h.sdk.pump()
            peerBounds=TooltipRect(80.0,200.0,40.0,40.0)
            peer.returnedToScreen=true;peer.geometryChanged();peer.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump()
            h.sdk.until { h.sdk.batcher.pendingCount==1 };h.sdk.advance(10);h.sdk.until { h.overlays().isNotEmpty() }
            assertEquals(2,h.sdk.chooseCount)
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            AnchorRegistry.unregister(peer)
        }
    }
    @Test fun automaticCloseReleasesOwnershipAndExcludesTheClosedInstanceFromFallback() = runBlocking {
        OverlayHarness(autoDismissSeconds=0.1).use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.registration.ready=true
            h.load(requester=h.registration);val first=h.overlay();h.frame(first);h.frame(first)
            shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);h.sdk.pump()
            assertTrue(h.overlays().isEmpty())
            assertTrue(h.registration.userClosed)
            val next=AnchorRegistration("a",h.registration.view!!) { TooltipRect(80.0,200.0,40.0,40.0) }
            next.fullBounds={TooltipRect(80.0,200.0,100.0,40.0)}
            AnchorRegistry.register(next)
            assertTrue(AnchorRegistry.claimReady(next))
            assertNull(AnchorRegistry.bindingFor(next))
            AnchorRegistry.unregister(next)
            h.registration.returnedToScreen=true;h.geometryChanged()
            h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(20)
            assertEquals("Removing another instance cannot retry a retained completed anchor",1,h.sdk.chooseCount)
        }
    }
    @Test fun missingEligibilityDuringSuspendedPreparationExpiresAndReleasesTheSlot() = runBlocking {
        OverlayHarness().use { h ->
            h.sdk.pump()
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            h.sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(h.sdk.sdk,
                InAppPreparation(timeoutMillis=30_000) { content,_ -> entered.complete(Unit);release.await();content })
            h.load();h.sdk.until { entered.isCompleted }
            val preparing=h.sdk.sdk.javaClass.getDeclaredField("preparingTooltip").apply { isAccessible=true }
            assertNotNull(preparing.get(h.sdk.sdk))
            assertFalse("Preparation has no displayed UI and must not block a modal",h.registry().containsScreenCover())
            h.bounds=null;h.geometryChanged();h.sdk.pump()
            assertNotNull("The budget starts when eligibility is lost",preparing.get(h.sdk.sdk))
            shadowOf(Looper.getMainLooper()).idleFor(9_999,TimeUnit.MILLISECONDS);h.sdk.pump()
            assertNotNull("The pending budget has not expired yet",preparing.get(h.sdk.sdk))
            shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.MILLISECONDS);h.sdk.pump()
            assertNull(preparing.get(h.sdk.sdk))
            val registry=h.sdk.sdk.javaClass.getDeclaredField("inAppPresentations").apply { isAccessible=true }.get(h.sdk.sdk) as ai.gravityfield.gravity_sdk.utils.InAppPresentationRegistry
            assertFalse(registry.containsAny())
            assertNotNull(h.sdk.sdk.presentationGate.reserve("101",h.sdk.sdk.presentationGate.passiveRequest()))
            assertTrue(h.sdk.callbacks.isEmpty())
            assertTrue(h.overlays().isEmpty())
            release.complete(Unit);h.sdk.pump()
            assertTrue(h.overlays().isEmpty())
        }
    }
    @Test fun droppingOldQueuedResponseCannotReleaseNewIdentitysRequestClaim() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val first=h.overlay();h.frame(first);h.frame(first)
            val peer=AnchorRegistration("b",h.registration.view!!) { TooltipRect(80.0,200.0,40.0,40.0) }
            AnchorRegistry.register(peer);h.load("b");peer.ready=true
            h.sdk.sdk.setUser("replacement","session");h.sdk.pump()
            val candidate=AnchorRegistration("b",h.registration.view!!) { TooltipRect(80.0,300.0,40.0,40.0) }
            AnchorRegistry.register(candidate)
            assertFalse(AnchorRegistry.claimReady(candidate))
            AnchorRegistry.unregister(candidate);AnchorRegistry.unregister(peer)
        }
    }
    @Test fun lockDuringPreparationDefersOneNewChooseUntilUnlock() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.registration.ready=true
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            var calls=0
            h.sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(h.sdk.sdk,
                InAppPreparation { content,_ -> if(++calls==1) { entered.complete(Unit);release.await() };content })
            h.load(requester=h.registration);h.sdk.until { entered.isCompleted }
            h.sdk.sdk.lockPresentation();release.complete(Unit);h.sdk.pump()
            assertTrue(h.overlays().isEmpty())
            assertEquals(1,h.sdk.chooseCount)
            h.sdk.sdk.unlockPresentation();h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump()
            h.sdk.until { h.sdk.batcher.pendingCount==1 };h.sdk.advance(10);h.sdk.until { h.overlays().isNotEmpty() }
            assertEquals(2,h.sdk.chooseCount)
            assertEquals(2,calls)
        }
    }
    @Test fun identityChangeCancelsOldPreparationSoNewIdentityCanPresent() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.registration.ready=true
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            var calls=0
            h.sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(h.sdk.sdk,
                InAppPreparation { content,_ -> if(++calls==1) { entered.complete(Unit);release.await() };content })
            h.load(requester=h.registration);h.sdk.until { entered.isCompleted }
            h.sdk.sdk.setUser("replacement","session")
            h.sdk.pump()
            h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump()
            h.sdk.until { h.sdk.batcher.pendingCount==1 };h.sdk.advance(10)
            h.sdk.until { h.overlays().isNotEmpty() }
            assertFalse(release.isCompleted)
            val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            assertEquals(2,calls)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
        }
    }
    @Test fun losingSelectionDuringStabilityCanBindAnotherInstanceBeforeFirstAttachment() = runBlocking {
        for(loss in listOf("clipped","removed")) OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.registration.view!!.setHasTransientState(true)
            h.load();val original=h.overlay()
            assertTrue(h.sdk.callbacks.none { it is ContentImpressionEvent })
            val peer=AnchorRegistration("a",h.registration.view!!) { TooltipRect(80.0,200.0,40.0,40.0) }
            AnchorRegistry.register(peer)
            if(loss=="removed") AnchorRegistry.unregister(h.registration)
            else { h.bounds=null;original.onPreDraw() }
            h.registration.view!!.setHasTransientState(false);h.sdk.pump()
            assertNull(loss,original.parent)
            val replacement=h.overlay()
            assertSame(peer,replacement.javaClass.getDeclaredField("registration").apply { isAccessible=true }.get(replacement))
            h.frame(replacement);h.frame(replacement)
            assertEquals(1,h.sdk.prepared.size)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            AnchorRegistry.unregister(peer)
        }
    }
    @Test fun fifoPausesPendingBudgetAndResumesOnlyItsRemainingTimeAtItsTurn() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val first=h.overlay();h.frame(first);h.frame(first)
            var peerBounds:TooltipRect?=null
            val peer=AnchorRegistration("b",h.registration.view!!) { peerBounds }
            AnchorRegistry.register(peer)
            h.load("b")
            assertEquals(1,h.sdk.prepared.size)
            shadowOf(Looper.getMainLooper()).idleFor(5_000,TimeUnit.MILLISECONDS)
            peerBounds=TooltipRect(80.0,200.0,40.0,40.0);peer.geometryChanged();h.sdk.pump()
            assertEquals(1,h.sdk.prepared.size)
            peerBounds=null;peer.geometryChanged()
            shadowOf(Looper.getMainLooper()).idleFor(15_000,TimeUnit.MILLISECONDS);h.sdk.pump()
            first.dismiss();h.sdk.pump()
            assertTrue(h.overlays().isEmpty())
            shadowOf(Looper.getMainLooper()).idleFor(4_999,TimeUnit.MILLISECONDS);h.sdk.pump()
            assertNull(h.sdk.sdk.presentationGate.reserve("campaign-b",h.sdk.sdk.presentationGate.passiveRequest()))
            shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.MILLISECONDS);h.sdk.pump()
            assertNotNull(h.sdk.sdk.presentationGate.reserve("campaign-b",h.sdk.sdk.presentationGate.passiveRequest()))
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertEquals(1,h.sdk.callbacks.count { it is ContentCloseEvent })
            AnchorRegistry.unregister(peer)
        }
    }
    @Test fun noEligibleAnswerWaitsForTheFirstNewlyEligibleInstance() = runBlocking {
        OverlayHarness().use { h ->
            h.load()
            assertTrue(h.overlays().isEmpty())
            assertTrue(h.sdk.prepared.isEmpty())
            assertTrue(h.sdk.callbacks.isEmpty())
            val peer=AnchorRegistration("a",h.registration.view!!) { TooltipRect(80.0,200.0,40.0,40.0) }
            AnchorRegistry.register(peer)
            h.sdk.pump()
            val overlay=h.overlay()
            assertEquals(1,h.sdk.prepared.size)
            assertSame(peer,overlay.javaClass.getDeclaredField("registration").apply { isAccessible=true }.get(overlay))
            var visibleFrames=0
            overlay.javaClass.getDeclaredField("visible").apply { isAccessible=true }.set(overlay,{ _:Double -> visibleFrames++ })
            h.frame(overlay);h.frame(overlay)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertTrue(visibleFrames>0)
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            AnchorRegistry.unregister(peer)
        }
    }
    @Test fun noEligibleAnswerExpiresWithoutCallbacksAndAllowsD8Retry() = runBlocking {
        OverlayHarness().use { h ->
            h.registration.ready=true
            h.load(requester=h.registration)
            assertTrue(h.overlays().isEmpty())
            assertTrue(h.sdk.prepared.isEmpty())
            shadowOf(Looper.getMainLooper()).idleFor(10_000,TimeUnit.MILLISECONDS);h.sdk.pump()
            assertTrue(h.sdk.callbacks.isEmpty())
            assertTrue(h.sdk.prepared.isEmpty())
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.registration.returnedToScreen=true;h.geometryChanged()
            h.registration.view!!.viewTreeObserver.dispatchOnPreDraw()
            h.sdk.until { h.sdk.batcher.pendingCount==1 };h.sdk.advance(10);h.sdk.until { h.overlays().isNotEmpty() }
            val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            assertEquals(2,h.sdk.chooseCount)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun dismissingPendingAnswerPreventsLateAttachment() = runBlocking {
        OverlayHarness().use { h ->
            h.load()
            assertTrue(h.overlays().isEmpty())
            h.sdk.sdk.dismissInApp("root")
            h.sdk.pump()
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0);h.geometryChanged();h.sdk.pump()
            assertTrue(h.overlays().isEmpty())
            assertTrue(h.sdk.callbacks.isEmpty())
        }
    }
    @Test fun deliveryPrefersRequesterAndFallsBackOnlyToEligibleNonClosedInstances() = runBlocking {
        for(case in listOf("requester","fallback","skip-closed")) OverlayHarness().use { h ->
            h.sdk.pump()
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            val requester=AnchorRegistration("a",h.registration.view!!) { TooltipRect(200.0,200.0,40.0,40.0) }
            if(case!="requester") requester.fullBounds={TooltipRect(200.0,200.0,100.0,40.0)}
            AnchorRegistry.register(requester)
            val other=AnchorRegistration("a",h.registration.view!!) { TooltipRect(80.0,300.0,40.0,40.0) }
            AnchorRegistry.register(other)
            if(case=="skip-closed") h.registration.userClosed=true
            h.load(requester=requester)
            val overlay=h.overlay()
            val bound=overlay.javaClass.getDeclaredField("registration").apply { isAccessible=true }.get(overlay)
            val expected=when(case) { "requester"->requester;"fallback"->h.registration;else->other }
            assertTrue("$case: closed=${h.registration.userClosed}, requesterEligible=${requester.eligible()}, fallbackEligible=${other.eligible()}",expected===bound)
            h.frame(overlay);h.frame(overlay)
            if(case!="requester") {
                AnchorRegistry.unregister(requester)
                h.frame(overlay)
                assertNotNull(case,overlay.parent)
                assertEquals(case,1f,overlay.alpha)
            }
            AnchorRegistry.unregister(requester);AnchorRegistry.unregister(other)
        }
    }
    @Test fun initiallyClippedAnchorCanAppearWithinTheHiddenGracePeriod() = runBlocking {
        OverlayHarness().use { h ->
            h.registration.fullBounds={ TooltipRect(80.0,100.0,40.0,40.0) }
            h.load()
            repeat(6) {
                shadowOf(Looper.getMainLooper()).idleFor(50,TimeUnit.MILLISECONDS)
                h.geometryChanged()
            }
            h.sdk.pump()
            assertTrue(h.overlays().isEmpty())
            assertTrue(h.sdk.callbacks.none { it is ContentImpressionEvent })
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.geometryChanged();h.sdk.pump()
            val overlay=h.overlay()
            h.frame(overlay);h.frame(overlay)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
        }
    }
    @Test fun focusChangesNeitherHideNorRearmAnAnchor() = runBlocking {
        OverlayHarness().use { h ->
            h.sdk.activity.windowFocusChanged(true)
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            h.sdk.activity.windowFocusChanged(false);overlay.onPreDraw()
            assertEquals(1f,overlay.alpha)
            assertTrue(h.registration.eligible())
            h.registration.returnedToScreen=false
            h.sdk.activity.windowFocusChanged(true);h.frame(overlay)
            assertFalse(h.registration.returnedToScreen)
            assertEquals(1f,overlay.alpha)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
        }
    }
    @Test fun realHostDialogHidesAndDismissalResumesWithoutAnotherImpression() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            val dialog=android.app.Dialog(h.sdk.activity.get())
            dialog.setContentView(android.widget.TextView(dialog.context).apply { text="Host dialog" })
            try {
                dialog.show();h.sdk.pump();overlay.onPreDraw()
                assertEquals(0f,overlay.alpha)
                assertFalse(h.registration.eligible())
                dialog.dismiss();h.frame(overlay)
                assertEquals(1f,overlay.alpha)
                assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
                assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            } finally { dialog.dismiss() }
        }
    }
    @Test fun focusRegainAfterSilentExpiryDoesNotCountAsAScreenReturn() = runBlocking {
        OverlayHarness().use { h ->
            h.registration.ready=true
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load(requester=h.registration);val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            h.bounds=null;overlay.onPreDraw()
            shadowOf(Looper.getMainLooper()).idleFor(10_000,TimeUnit.MILLISECONDS);h.sdk.pump()
            assertTrue(h.registration.endedSilently)
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.sdk.activity.windowFocusChanged(false);h.sdk.activity.windowFocusChanged(true)
            h.geometryChanged();h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(20)
            assertEquals(1,h.sdk.chooseCount)
            assertTrue(h.overlays().isEmpty())
            assertFalse(h.registration.returnedToScreen)
        }
    }
    @Test fun hiddenTooltipLetsBackReachTheHostWithoutClosing() = runBlocking {
        OverlayHarness().use { h ->
            var hostBacks=0
            h.sdk.activity.get().onBackPressedDispatcher.addCallback(object:androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { hostBacks++ }
            })
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            h.bounds=null;overlay.onPreDraw();h.frame(overlay)
            h.sdk.activity.get().onBackPressedDispatcher.onBackPressed();h.sdk.pump()
            assertEquals(1,hostBacks)
            assertNotNull(overlay.parent)
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun clippedHiddenTooltipPassesOutsideTapToHostAndResumes() = runBlocking {
        hiddenOutsideTap(screenHidden=false)
    }
    @Test fun screenHiddenTooltipPassesOutsideTapToHostAndResumes() = runBlocking {
        hiddenOutsideTap(screenHidden=true)
    }
    private suspend fun hiddenOutsideTap(screenHidden:Boolean) {
        OverlayHarness().use { h ->
            val decor=h.sdk.activity.get().window.decorView as ViewGroup
            var hostTaps=0
            val target=View(h.sdk.activity.get()).apply {
                setOnTouchListener { _,event ->
                    if(event.actionMasked==android.view.MotionEvent.ACTION_UP) hostTaps++
                    true
                }
            }
            decor.addView(target,ViewGroup.LayoutParams(-1,-1))
            target.layout(0,0,decor.width,decor.height)
            val full=TooltipRect(80.0,130.0,40.0,40.0)
            h.bounds=full;h.registration.fullBounds={full}
            h.load();val overlay=h.overlay();repeat(3) { h.frame(overlay) }
            assertTrue(overlay.isDisplaying)
            if(screenHidden) AnchorRegistry.screenChanged("/covered")
            else h.bounds=full.copy(height=10.0)
            h.geometryChanged();h.frame(overlay)
            assertFalse(overlay.isDisplaying)
            for(action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                val event=android.view.MotionEvent.obtain(0,0,action,10f,10f,0)
                h.sdk.activity.get().window.callback.dispatchTouchEvent(event);event.recycle()
            }
            h.sdk.pump()
            assertEquals(1,hostTaps)
            assertNotNull(overlay.parent)
            assertFalse(overlay.isDisplaying)
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            assertFalse(h.registration.userClosed)
            if(screenHidden) AnchorRegistry.screenChanged(ChooseSdkHarness.PAGE.location) else h.bounds=full
            h.geometryChanged();h.frame(overlay)
            assertTrue(overlay.isDisplaying)
            assertEquals(1,h.sdk.chooseCount)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun escapeDownIsConsumedAndOnlyUpClosesTheTooltip() = runBlocking {
        OverlayHarness().use { h ->
            val window=h.sdk.activity.get().window
            val original=window.callback
            val hostKeys=mutableListOf<Int>()
            window.callback=object:android.view.Window.Callback by original {
                override fun dispatchKeyEvent(event:android.view.KeyEvent):Boolean {
                    hostKeys+=event.action;return true
                }
            }
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val overlay=h.overlay();repeat(3) { h.frame(overlay) };h.composeOnly()
            assertTrue(window.callback.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.KEYCODE_ESCAPE)))
            assertTrue(overlay.isDisplaying)
            assertTrue(hostKeys.isEmpty())
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            assertTrue(window.callback.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP,android.view.KeyEvent.KEYCODE_ESCAPE)))
            h.sdk.pump()
            assertNull(overlay.parent)
            assertTrue(hostKeys.isEmpty())
            assertEquals(1,h.sdk.callbacks.count { it is ContentCloseEvent })
            window.callback.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP,android.view.KeyEvent.KEYCODE_ESCAPE))
            assertEquals(listOf(android.view.KeyEvent.ACTION_UP),hostKeys)
            assertEquals(1,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun escapeUpAfterHidingPassesToHostWithoutClosing() = runBlocking {
        OverlayHarness().use { h ->
            val window=h.sdk.activity.get().window
            val original=window.callback
            val hostKeys=mutableListOf<Int>()
            window.callback=object:android.view.Window.Callback by original {
                override fun dispatchKeyEvent(event:android.view.KeyEvent):Boolean {
                    hostKeys+=event.action;return true
                }
            }
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val overlay=h.overlay();repeat(3) { h.frame(overlay) };h.composeOnly()
            assertTrue(window.callback.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.KEYCODE_ESCAPE)))
            assertTrue(hostKeys.isEmpty())
            h.bounds=null;h.geometryChanged();h.frame(overlay)
            assertFalse(overlay.isDisplaying)
            assertTrue(window.callback.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP,android.view.KeyEvent.KEYCODE_ESCAPE)))
            assertEquals(listOf(android.view.KeyEvent.ACTION_UP),hostKeys)
            assertNotNull(overlay.parent)
            assertFalse(h.registration.userClosed)
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun publicAnchorDetachAndReattachRetainsItsTokenAndRequestsAfterSilentClose() = runBlocking {
        OverlayHarness().use { h ->
            val decor=h.sdk.activity.get().window.decorView as ViewGroup
            val anchor=ai.gravityfield.gravity_sdk.ui.GravityAnchorView(h.sdk.activity.get()).apply {
                selector="retained";init(ChooseSdkHarness.PAGE)
            }
            val params=android.widget.FrameLayout.LayoutParams(40,40).apply { leftMargin=80;topMargin=130 }
            decor.addView(anchor,params)
            anchor.measure(View.MeasureSpec.makeMeasureSpec(40,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(40,View.MeasureSpec.EXACTLY))
            anchor.layout(80,130,120,170)
            val token=requireNotNull(AnchorRegistry.get("retained"))
            anchor.onReady();anchor.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump()
            h.sdk.until { h.sdk.batcher.pendingCount==1 };h.sdk.advance(10)
            h.sdk.until { h.overlays().isNotEmpty() }
            val first=h.overlay();repeat(3) { h.frame(first) }
            assertTrue(first.isDisplaying)
            decor.removeView(anchor);h.sdk.pump()
            assertFalse(AnchorRegistry.contains(token))
            assertFalse(token.mounted)
            assertTrue(token.endedSilently)
            assertNull(first.parent)
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            decor.addView(anchor,params)
            anchor.layout(80,130,120,170)
            assertSame(token,AnchorRegistry.get("retained"))
            assertTrue(token.mounted)
            anchor.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump()
            h.sdk.until { h.sdk.batcher.pendingCount==1 };h.sdk.advance(10)
            h.sdk.until { h.overlays().isNotEmpty() }
            val second=h.overlay();repeat(3) { h.frame(second) }
            assertTrue(second.isDisplaying)
            assertEquals(2,h.sdk.chooseCount)
            assertEquals(2,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            decor.removeView(anchor)
        }
    }
    @Test fun identityChangeOfPresentingAnchorRetriesOnlyAfterScreenReturn() = runBlocking {
        for(phase in listOf("attached","hidden","stabilizing")) OverlayHarness().use { h ->
            val full=TooltipRect(80.0,130.0,40.0,40.0)
            h.bounds=full;h.registration.ready=true
            if(phase=="stabilizing") h.registration.view!!.setHasTransientState(true)
            h.load(requester=h.registration);val first=h.overlay()
            repeat(3) { h.frame(first) }
            if(phase=="hidden") { h.bounds=null;h.geometryChanged();h.frame(first) }
            assertEquals(phase,phase!="stabilizing",h.lifecycle(first).hasAttached)
            h.sdk.sdk.setUser("replacement","session");h.sdk.pump()
            assertNull(phase,first.parent)
            assertTrue(phase,h.registration.endedSilently)
            assertFalse(phase,h.registration.userClosed)
            assertFalse(phase,h.registration.candidateOnly)
            assertEquals(phase,0,h.sdk.callbacks.count { it is ContentCloseEvent })
            h.bounds=full;h.registration.view!!.setHasTransientState(false)
            h.geometryChanged();h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(20)
            assertEquals("$phase must not retry on identity change or geometry alone",1,h.sdk.chooseCount)
            AnchorRegistry.screenChanged("/away");AnchorRegistry.screenChanged(ChooseSdkHarness.PAGE.location)
            h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump()
            h.sdk.until { h.sdk.batcher.pendingCount==1 };h.sdk.advance(10)
            h.sdk.until { h.overlays().isNotEmpty() }
            val second=h.overlay();repeat(3) { h.frame(second) }
            assertTrue(phase,second.isDisplaying)
            h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(20)
            assertEquals("$phase retries once on return",2,h.sdk.chooseCount)
            assertEquals(phase,0,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun identityChangeRearmsNonPresentingPeerWithoutBypassingPresentersReturn() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0);h.registration.ready=true
            h.load(requester=h.registration);val first=h.overlay();repeat(3) { h.frame(first) }
            val peer=AnchorRegistration("a",h.registration.view!!) { TooltipRect(80.0,200.0,40.0,40.0) }
            peer.pageContext=h.registration.pageContext
            AnchorRegistry.register(peer);peer.onReady()
            assertTrue(peer.candidateOnly)
            h.sdk.sdk.setUser("replacement","session");h.sdk.pump()
            peer.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(10)
            assertEquals("The peer was not presenting and must re-arm immediately",2,h.sdk.chooseCount)
            h.sdk.until { h.overlays().isNotEmpty() }
            val second=h.overlay();repeat(3) { h.frame(second) }
            assertSame(peer,second.javaClass.getDeclaredField("registration").apply { isAccessible=true }.get(second))
            assertTrue(h.registration.endedSilently)
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
            AnchorRegistry.unregister(peer);h.sdk.pump()
            h.geometryChanged();h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(20)
            assertEquals("The old presenter still needs its screen return",2,h.sdk.chooseCount)
        }
    }
    @Test fun replacementReportsCloseWithoutMarkingTheAnchorUserClosed() = runBlocking {
        for(deferred in listOf(false,true)) OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            val updating=overlay.javaClass.getDeclaredField("updatingFromHost").apply { isAccessible=true }
            updating.setBoolean(overlay,deferred)
            overlay.dismiss(replacement=true)
            updating.setBoolean(overlay,false)
            h.sdk.pump()
            assertFalse("Replacement must preserve the new owner's eligibility (deferred=$deferred)",h.registration.userClosed)
            assertEquals(1,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun successfulCampaignReplacementDoesNotTreatItsSourceAsScreenCoverage() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val source=h.overlay();h.frame(source);h.frame(source)
            h.campaignVersion=1;h.load()
            val replacement=h.overlays().single { it!==source }
            replacement.measure(View.MeasureSpec.makeMeasureSpec(source.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(source.height,View.MeasureSpec.EXACTLY))
            replacement.layout(0,0,source.width,source.height)
            h.frame(replacement);h.frame(replacement)
            assertNull(source.parent)
            assertNotNull(replacement.parent)
            assertEquals(2,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertEquals(1,h.sdk.callbacks.count { it is ContentCloseEvent })
            assertFalse(h.registration.userClosed)
        }
    }
    @Test fun replacementThenSilentExpiryAndScreenReturnRequestsExactlyOnce() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val source=h.overlay();h.frame(source);h.frame(source)
            h.campaignVersion=1;h.load()
            val replacement=h.overlays().single { it!==source }
            replacement.measure(View.MeasureSpec.makeMeasureSpec(source.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(source.height,View.MeasureSpec.EXACTLY))
            replacement.layout(0,0,source.width,source.height)
            h.frame(replacement);h.frame(replacement)
            assertEquals(2,h.sdk.chooseCount)
            h.bounds=null;replacement.onPreDraw()
            shadowOf(Looper.getMainLooper()).idleFor(10_000,TimeUnit.MILLISECONDS);h.sdk.pump()
            assertTrue(h.overlays().isEmpty())
            assertTrue(h.registration.endedSilently)
            AnchorRegistry.screenChanged("/away")
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            AnchorRegistry.screenChanged(ChooseSdkHarness.PAGE.location)
            h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(20)
            assertEquals("D8 must request once after the replacement silently expires",3,h.sdk.chooseCount)
            h.geometryChanged();h.registration.view!!.viewTreeObserver.dispatchOnPreDraw();h.sdk.pump();h.sdk.advance(20)
            assertEquals("Repeated readiness on the returned screen must not request again",3,h.sdk.chooseCount)
            assertFalse(h.registration.userClosed)
            assertEquals(1,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun eligibleUnplaceableAnchorEndsAtThreeSecondsAndUnblocksFifoAndModal() = runBlocking {
        OverlayHarness(offset=10000.0).use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.load();val failed=h.overlay();h.frame(failed);h.frame(failed)
            val peer=AnchorRegistration("b",h.registration.view!!) { TooltipRect(80.0,200.0,40.0,40.0) }
            AnchorRegistry.register(peer)
            try {
                h.load("b")
                repeat(29) {
                    shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS)
                    failed.onPreDraw();h.sdk.pump()
                    assertSame(failed,h.overlays().single())
                }
                shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);h.sdk.pump()
                assertNull(failed.parent)
                assertTrue(h.registration.endedSilently)
                assertFalse(h.registration.userClosed)
                assertEquals(2,h.sdk.chooseCount)
                assertEquals(0,h.sdk.callbacks.count { it.campaign.selector=="a" && (it is ContentImpressionEvent || it is ContentCloseEvent) })
                val next=h.overlay();assertEquals("b",next.selector)
                h.frame(next);h.frame(next)
                assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
                next.dismiss();h.sdk.pump()
                shadowOf(Looper.getMainLooper()).idleFor(30_000,TimeUnit.MILLISECONDS);h.sdk.pump()
                assertTrue(h.overlays().isEmpty())
                assertEquals(2,h.sdk.chooseCount)
                val registry=h.registry()
                assertFalse(registry.containsScreenCover())
                val modal=h.campaign.payload.first().contents.first { it.deliveryMethod==DeliveryMethod.MODAL }
                val show=h.sdk.sdk.javaClass.declaredMethods.single { it.name=="showBackendContent" }
                show.isAccessible=true
                assertEquals(true,show.invoke(h.sdk.sdk,h.sdk.activity.get(),modal,h.campaign,null,null))
                h.sdk.until { h.sdk.callbacks.filterIsInstance<ContentImpressionEvent>().any { it.content.contentId=="step2" } }
            } finally { AnchorRegistry.unregister(peer) }
        }
    }
    @Test fun losingAllVisibleWindowAreaDuringD7ReturnsToPendingInsteadOfEndingLayout() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0)
            h.registration.view!!.setHasTransientState(true)
            h.load();val original=h.overlay()
            h.windowFrame=android.graphics.Rect(0,0,0,0)
            original.onPreDraw()
            assertNull(original.parent)
            assertTrue(h.overlays().isEmpty())
            assertFalse(h.registration.endedSilently)
            h.windowFrame=null;h.registration.view!!.setHasTransientState(false)
            h.geometryChanged();h.sdk.pump()
            val replacement=h.overlay();h.frame(replacement);h.frame(replacement)
            assertEquals(1,h.sdk.chooseCount)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertEquals(0,h.sdk.callbacks.count { it is ContentCloseEvent })
        }
    }
    @Test fun onlyDisplayedTooltipsCoverTheScreen() = runBlocking {
        OverlayHarness().use { h ->
            h.load()
            assertFalse(h.registry().containsScreenCover())
            h.registration.view!!.setHasTransientState(true)
            h.bounds=TooltipRect(80.0,130.0,40.0,40.0);h.geometryChanged();h.sdk.pump()
            val overlay=h.overlay()
            assertFalse(h.registry().containsScreenCover())
            h.registration.view!!.setHasTransientState(false)
            h.frame(overlay);h.frame(overlay)
            assertTrue(h.registry().containsScreenCover())
            h.bounds=null;overlay.onPreDraw()
            assertFalse(h.registry().containsScreenCover())
        }
    }
    @Test fun changingScreenHidesThenReturningResumesTheSameOpening() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            h.sdk.sdk.trackView(ChooseSdkHarness.PAGE.copy(location="/away"),h.sdk.activity.get())
            h.sdk.pump();overlay.onPreDraw()
            assertNotNull(overlay.parent);assertEquals(0f,overlay.alpha)
            h.sdk.sdk.trackView(ChooseSdkHarness.PAGE,h.sdk.activity.get())
            h.sdk.pump();h.frame(overlay)
            assertNotNull(overlay.parent);assertEquals(1f,overlay.alpha)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertTrue(h.sdk.callbacks.none { it is ContentCloseEvent })
        }
    }
    @Test fun tenSecondsHiddenRemovesTooltipWithoutCloseCallback() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            h.bounds=null;overlay.onPreDraw()
            shadowOf(Looper.getMainLooper()).idleFor(10_000,TimeUnit.MILLISECONDS)
            h.sdk.pump()
            assertNull(overlay.parent)
            assertTrue(h.sdk.callbacks.none { it is ContentCloseEvent })
        }
    }
    @Test fun anotherSelectorWaitsUntilCurrentTooltipEnds() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load();val first=h.overlay();h.frame(first);h.frame(first)
            val peer=AnchorRegistration("b",h.registration.view!!) { h.bounds }
            AnchorRegistry.register(peer)
            try {
                h.load("b")
                assertEquals(1,h.overlays().size)
                assertEquals("a",h.overlays().single().selector)
                first.dismiss();h.sdk.pump()
                val second=h.overlay();h.frame(second);h.frame(second)
                assertEquals("b",second.selector)
            } finally { AnchorRegistry.unregister(peer) }
        }
    }
    @Test fun anchorBelowHalfVisibilityHidesThenResumesWithoutDuplicateEvents() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.registration.fullBounds={ TooltipRect(80.0,100.0,40.0,40.0) }
            h.load();val overlay=h.overlay();h.frame(overlay);h.frame(overlay)
            h.sdk.until { h.sdk.callbacks.count { it is ContentImpressionEvent }==1 }
            h.bounds=TooltipRect(80.0,100.0,40.0,19.0)
            overlay.onPreDraw();h.sdk.pump()
            assertEquals(0f,overlay.alpha)
            assertNotNull(overlay.parent)
            assertTrue(h.sdk.callbacks.none { it is ContentCloseEvent })
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.frame(overlay);h.frame(overlay)
            assertEquals(1f,overlay.alpha)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
        }
    }

    @Test fun tooltipStepToModalFormKeepsAnchorPageContext() = runBlocking {
        OverlayHarness(formStep = true).use { h ->
            h.bounds = TooltipRect(80.0, 100.0, 40.0, 40.0)
            h.load()
            val source = h.overlay()
            h.frame(source)
            @Suppress("UNCHECKED_CAST")
            val click = source.javaClass.getDeclaredField("action").apply { isAccessible = true }
                .get(source) as (OnClickModel) -> Unit
            click(OnClickModel(Action.OPEN_STEP, null, 2, null, null, null, null, false))
            h.awaitIoJobs()
            val bindings = h.sdk.sdk.javaClass.getDeclaredField("formBindings").apply { isAccessible = true }
                .get(h.sdk.sdk) as List<*>
            val form = bindings.single() as ai.gravityfield.gravity_sdk.forms.FormBinding
            assertEquals(ChooseSdkHarness.PAGE, form.session.pageContext)
        }
    }

    @Test fun tooltipCannotMountWhileAnotherInAppOwnsPresentation() = runBlocking {
        OverlayHarness().use { h ->
            val registry = h.sdk.sdk.javaClass.getDeclaredField("inAppPresentations").apply { isAccessible = true }
                .get(h.sdk.sdk) as ai.gravityfield.gravity_sdk.utils.InAppPresentationRegistry
            val existing = ai.gravityfield.gravity_sdk.utils.InAppPresentation({ it(true) }, {})
            registry.register(existing, "other-content", "other-campaign")
            h.bounds = TooltipRect(80.0, 100.0, 40.0, 40.0)
            h.load()
            assertTrue("M7-1: another in-app must prevent mounting a tooltip", h.overlays().isEmpty())
            assertTrue(h.sdk.callbacks.none { it is ContentImpressionEvent || it is ContentVisibleImpressionEvent })
            registry.remove(existing, "other-content")
        }
    }

    private fun fixture(id: String): JSONObject {
        val vectors=JSONObject(javaClass.getResource("/tooltip/presentation-lifecycle.json")!!.readText()).getJSONArray("vectors")
        return (0 until vectors.length()).map { vectors.getJSONObject(it) }.single { it.getString("id")==id }
    }

    @Test fun preDrawDoesNotQualifyVisibleUntilAFrameIsActuallyDrawn() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            var frames = 0
            overlay.javaClass.getDeclaredField("visible").apply { isAccessible = true }.set(overlay, { _: Double -> frames++ })
            h.frame(overlay, drawFrame = false)
            h.sdk.until { h.sdk.callbacks.filterIsInstance<ContentImpressionEvent>().size == 1 }
            h.sdk.pump()
            assertEquals(0, frames)
            h.frame(overlay)
            assertEquals(1, frames)
        }
    }

    @Test fun life059MissingGeometryUsesTheNewTenSecondPendingRuleWithoutAppearance() = runBlocking {
        val expected=fixture("LIFE-059").getJSONObject("expectedOutcome")
        OverlayHarness().use { h ->
            h.load()
            assertTrue(h.overlays().isEmpty())
            shadowOf(Looper.getMainLooper()).idleFor(9_999,TimeUnit.MILLISECONDS)
            assertNull(h.sdk.sdk.presentationGate.reserve("101",h.sdk.sdk.presentationGate.passiveRequest()))
            shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.MILLISECONDS)
            h.sdk.pump()
            assertEquals(0,h.sdk.prepared.size)
            assertEquals(expected.getInt("impressions"),h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertTrue(h.sdk.callbacks.none { it is ContentVisibleImpressionEvent || it is ContentCloseEvent })
            assertTrue(h.overlays().isEmpty())
            assertNotNull(h.sdk.sdk.presentationGate.reserve("101",h.sdk.sdk.presentationGate.passiveRequest()))
            h.assertLoaded(expected)
        }
    }

    @Test fun life060ActualMeasuredAttachmentSendsOneImpressionAfterPreparation() = runBlocking {
        val expected=fixture("LIFE-060").getJSONObject("expectedOutcome")
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            h.frame(overlay)
            assertTrue(h.initialMeasurements>=expected.getInt("measurementAttempts"))
            assertEquals(expected.getInt("preparationCalls"),h.sdk.prepared.size)
            h.sdk.until { h.sdk.callbacks.count { it is ContentImpressionEvent }==expected.getInt("impressions") }
            assertEquals(expected.getBoolean("tooltipAttached"),h.placement(overlay)!=null)
            assertNotNull(overlay.parent)
            h.assertLoaded(expected)
        }
    }

    @Test fun life074OnePreDrawFollowsAnchorWithoutChooseOrImpressionAndStopsAfterRemoval() = runBlocking {
        val expected=fixture("LIFE-074").getJSONObject("expectedOutcome")
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            h.frame(overlay)
            h.sdk.until { h.sdk.callbacks.any { it is ContentImpressionEvent } }
            val first=requireNotNull(h.placement(overlay))
            val before=h.measurements
            h.bounds=TooltipRect(80.0,120.0,40.0,40.0)
            overlay.onPreDraw()
            val second=requireNotNull(h.placement(overlay))
            assertEquals(20.0,second.rect.y-first.rect.y,0.5)
            assertEquals(expected.getInt("geometryUpdates"),h.measurements-before)
            assertEquals(expected.getInt("chooseCallsAfterAttach"),h.sdk.chooseCount-1)
            h.sdk.pump()
            assertEquals(expected.getInt("extraImpressions"),h.sdk.callbacks.count { it is ContentImpressionEvent }-1)
            assertTrue(overlay.dismiss())
            val removedMeasurements=h.measurements
            h.bounds=TooltipRect(80.0,140.0,40.0,40.0)
            overlay.onPreDraw()
            assertEquals(expected.getBoolean("trackingStopped"),h.measurements==removedMeasurements)
            assertNull(overlay.parent)
        }
    }

    @Test fun dismissedSourceRejectsLateOrdinaryStepPreparation() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val source=h.overlay()
            h.frame(source)
            val entered=CompletableDeferred<Unit>()
            val release=CompletableDeferred<Unit>()
            var sourceAlive=true
            h.sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(h.sdk.sdk,
                InAppPreparation { content, _ -> entered.complete(Unit);release.await();content })
            h.sdk.sdk.onClickHandler(OnClickModel(Action.OPEN_STEP,null,2,null,null,null,null,false),h.rootContent,h.campaign,
                h.sdk.activity.get(),sourceIsCurrent={ sourceAlive })
            h.sdk.until { entered.isCompleted }
            sourceAlive=false
            assertTrue(source.dismiss())
            h.sdk.pump()
            val childrenAfterSourceRemoval=h.childCount()
            val impressions=h.sdk.callbacks.count { it is ContentImpressionEvent }
            release.complete(Unit)
            h.awaitIoJobs()
            assertEquals("C-024: removed source cannot attach its late prepared destination",childrenAfterSourceRemoval,h.childCount())
            assertEquals(impressions,h.sdk.callbacks.count { it is ContentImpressionEvent })
        }
    }

    @Test fun tooltipStepPreparationCannotChangeTargetDeliveryMethod() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val source=h.overlay()
            h.frame(source)
            val children=h.childCount()
            h.sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(h.sdk.sdk,
                InAppPreparation { content, _ -> content.copy(deliveryMethod=DeliveryMethod.BOTTOM_SHEET) })
            h.sdk.sdk.onClickHandler(OnClickModel(Action.OPEN_STEP,null,2,null,null,null,null,false),h.rootContent,h.campaign,
                h.sdk.activity.get(),sourceIsCurrent={ true })
            h.awaitIoJobs()
            assertEquals("Tooltip ordinary step must skip a preparation renderer mismatch",children,h.childCount())
            assertNotNull(source.parent)
        }
    }

    @Test fun oldIdentityOverlayCleanupCannotDetachNewUsersSameContentReservation() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val old=h.overlay()
            h.frame(old)
            h.sdk.until { h.sdk.callbacks.any { it is ContentImpressionEvent } }
            withContext(Dispatchers.Default) {
                h.sdk.sdk.setUser("new-user","new-session")
                val gate=h.sdk.sdk.presentationGate
                val reservation=requireNotNull(gate.reserve("101",gate.passiveRequest()))
                assertTrue(gate.present(reservation,listOf("root")) { true })
                gate.attached("root")
            }
            h.sdk.pump()
            assertNull(old.parent)
            assertNull("C-020/C-026: old cleanup cannot release new user's same-content owner",h.sdk.sdk.presentationGate.reserve("101",h.sdk.sdk.presentationGate.passiveRequest()))
            assertTrue(h.sdk.callbacks.none { it is ContentCloseEvent })
        }
    }

    @Test fun backgroundDisposeRemovesOverlayOnMainWithoutCloseCallback() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            h.frame(overlay)
            h.sdk.until { h.sdk.callbacks.any { it is ContentImpressionEvent } }
            val detachThreads=mutableListOf<Boolean>()
            overlay.addOnAttachStateChangeListener(object: View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View)=Unit
                override fun onViewDetachedFromWindow(view: View) { detachThreads += Looper.myLooper()==Looper.getMainLooper() }
            })
            withContext(Dispatchers.Default) { h.sdk.sdk.dispose() }
            h.sdk.pump()
            assertEquals(listOf(true),detachThreads)
            assertNull(overlay.parent)
            assertTrue(h.sdk.callbacks.none { it is ContentCloseEvent })
        }
    }

    @Test fun pendingTooltipLosingItsReservationCannotAttachAfterMeasurementBecomesValid() = runBlocking {
        OverlayHarness().use { h ->
            h.load()
            assertTrue(h.overlays().isEmpty())
            h.sdk.sdk.presentationGate.reset()
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            shadowOf(Looper.getMainLooper()).idleFor(50,TimeUnit.MILLISECONDS)
            h.geometryChanged();h.sdk.pump()
            assertTrue("C-020: attachment must still own its captured reservation",h.overlays().isEmpty())
            assertTrue(h.sdk.callbacks.none { it is ContentImpressionEvent || it is ContentVisibleImpressionEvent || it is ContentCloseEvent })
        }
    }

    @Test fun appBackgroundHidesAndPausesVisibleTimerUntilResume() = runBlocking {
        OverlayHarness(autoDismissSeconds=2.0).use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            h.frame(overlay)
            h.sdk.until { h.sdk.callbacks.any { it is ContentImpressionEvent } }
            val deadline=h.lifecycle(overlay).deadline
            assertTrue(deadline>SystemClock.elapsedRealtime())
            h.sdk.activity.pause().stop()
            try {
                overlay.onPreDraw();h.sdk.pump()
                assertNotNull(overlay.parent)
                assertEquals(0L,h.lifecycle(overlay).deadline)
                assertEquals(0f,overlay.alpha)
                assertTrue(h.sdk.callbacks.none { it is ContentCloseEvent })
                shadowOf(Looper.getMainLooper()).idleFor(1_000,TimeUnit.MILLISECONDS)
                h.sdk.activity.start().resume().visible();h.frame(overlay)
                assertNotNull(overlay.parent)
                assertTrue(h.lifecycle(overlay).deadline>deadline)
                assertTrue(h.sdk.callbacks.none { it is ContentCloseEvent })
            } finally { h.sdk.activity.start().resume().visible() }
        }
    }

    @Test fun geometryNotificationFollowsLiveAnchorWithoutWaitingForRootPreDraw() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            h.frame(overlay)
            h.sdk.until { h.sdk.callbacks.any { it is ContentImpressionEvent } }
            assertTrue(h.observesGeometry(overlay))
            val first=requireNotNull(h.placement(overlay))
            val before=h.measurements
            h.bounds=TooltipRect(80.0,120.0,40.0,40.0)
            h.geometryChanged();h.sdk.pump()
            val second=requireNotNull(h.placement(overlay))
            assertEquals("C-015: live coordinates must move body before the next root pre-draw",20.0,second.rect.y-first.rect.y,0.5)
            assertEquals(1,h.measurements-before)
            assertEquals(1,h.sdk.chooseCount)
            assertEquals(1,h.sdk.callbacks.count { it is ContentImpressionEvent })
            assertTrue(overlay.dismiss())
            assertFalse(h.observesGeometry(overlay))
            val afterRemoval=h.measurements
            h.bounds=TooltipRect(80.0,140.0,40.0,40.0)
            h.geometryChanged();h.sdk.pump()
            assertEquals(afterRemoval,h.measurements)
        }
    }

    @Test fun offscreenGeometryNotificationHidesWithoutRemovingDuringTraversal() = runBlocking {
        OverlayHarness().use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            h.frame(overlay)
            h.sdk.until { h.sdk.callbacks.any { it is ContentImpressionEvent } }
            h.bounds=TooltipRect(80.0,10000.0,40.0,40.0)
            h.geometryChanged()
            assertNotNull("C-015: geometry callback must not remove a sibling during parent display-list traversal",overlay.parent)
            assertEquals(0f,overlay.alpha,0f)
            assertFalse(overlay.isClosing)
            h.sdk.pump()
            assertNotNull(overlay.parent)
            assertTrue(h.observesGeometry(overlay))
            assertTrue(h.sdk.callbacks.none { it is ContentCloseEvent })
        }
    }

    @Test @Config(qualifiers="mdpi")
    fun fractionalOffsetRoundsBodyOriginWithinHalfLogicalUnit() = runBlocking {
        OverlayHarness(offset=8.75).use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            val overlay=h.overlay()
            h.frame(overlay)
            assertNotNull(h.placement(overlay))
            val density=overlay.resources.displayMetrics.density.toDouble()
            assertEquals(1.0,density,0.0)
            val origin=IntArray(2);overlay.getLocationInWindow(origin)
            val actualBodyTop=(overlay.getChildAt(0).top+origin[1])/density
            // D2: offset ends at the arrow tip, followed by its full 8 logical units.
            assertEquals("D2: native pixel rounding must stay within half a logical unit",156.75,actualBodyTop,0.5)
        }
    }

    @Test fun preparationCanFillEmptyTooltipContainers() = runBlocking {
        for(type in listOf("productsContainer", "itemsContainer")) OverlayHarness(type).use { h ->
            h.bounds = TooltipRect(80.0,100.0,40.0,40.0)
            h.sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible = true }.set(h.sdk.sdk,
                InAppPreparation { content, _ ->
                    h.sdk.prepared += content.contentId
                    content.copy(variables = Variables.fromJson(content.rawVariables + ("elements" to listOf(mapOf("type" to "text", "text" to "Filled")))))
                })
            h.load()
            assertEquals("Known containers must reach the preparation handler", 1, h.sdk.prepared.size)
            assertFalse("The host-filled root must be shown", h.overlays().isEmpty())
        }
    }

    @Test fun rootsWithoutRenderableProductsOrItemsNeverMountTooltip() = runBlocking {
        for(type in listOf("productsContainer","itemsContainer")) OverlayHarness(type).use { h ->
            h.bounds=TooltipRect(80.0,100.0,40.0,40.0)
            h.load()
            assertTrue("C-027: $type without content cannot mount a padded empty tooltip",h.overlays().isEmpty())
            assertEquals(1,h.sdk.prepared.size)
            assertTrue(h.sdk.callbacks.none { it is ContentImpressionEvent || it is ContentCloseEvent })
            assertNotNull(h.sdk.sdk.presentationGate.reserve("101",h.sdk.sdk.presentationGate.passiveRequest()))
        }
    }

    internal class OverlayHarness(elementType: String="text",autoDismissSeconds: Double=0.0,offset: Double=8.0,formStep: Boolean=false,
        activityClass:Class<out androidx.activity.ComponentActivity> = androidx.activity.ComponentActivity::class.java,
        direction:String="bottom",allowFlip:Boolean=true): AutoCloseable {
        val sdk=ChooseSdkHarness(activityClass)
        private val clock=BroadcastFrameClock()
        private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main+clock)
        private val recomposer=Recomposer(scope.coroutineContext)
        private var nanos=0L
        private val decor=(sdk.activity.get().apply { setContentView(android.widget.FrameLayout(this)) }.window.decorView as ViewGroup)
        var windowFrame:android.graphics.Rect?=null
        private val host=object:View(sdk.activity.get()) {
            override fun getWindowVisibleDisplayFrame(outRect:android.graphics.Rect) {
                val frame=windowFrame
                if(frame==null) super.getWindowVisibleDisplayFrame(outRect) else outRect.set(frame)
            }
        }
        var bounds: TooltipRect?=null
        var measurements=0
        var initialMeasurements=0
        var campaignVersion=0
        var responseHandler: (suspend (JSONObject) -> String)? = null
        val registration=AnchorRegistration("a",host) {
            measurements++
            // Fixture attempts end at attachment; subsequent frame-driven tracking is separate.
            if(overlays().none { overlay -> (overlay.javaClass.getDeclaredField("lifecycle").apply { isAccessible=true }.get(overlay) as TooltipLifecycle).hasAttached }) initialMeasurements++
            bounds
        }
        private val repository=GravityRepository.instance
        private val field=repository.javaClass.getDeclaredField("client").apply { isAccessible=true }
        private val oldClient=field.get(repository)
        private val client: HttpClient
        val rootContent: CampaignContent
        val campaign: Campaign
        init {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            decor.compositionContext=recomposer
            decor.addView(host,ViewGroup.LayoutParams(40,40))
            registration.pageContext=ChooseSdkHarness.PAGE
            AnchorRegistry.register(registration)
            sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(sdk.sdk,
                InAppPreparation { content, _ -> sdk.prepared += content.contentId; content })
            val response=JSONObject(ChooseSdkHarness.CONTENT)
            val contents=response.getJSONArray("data").getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents")
            contents.getJSONObject(0).put("contentId","root").put("deliveryMethod","tooltip").put("variables",JSONObject("""{"tooltipConfig":{"position":"$direction","autoDismissSeconds":$autoDismissSeconds,"distanceFromAnchor":$offset},"frameUI":{"container":{"style":{"padding":{"left":8,"right":8,"top":8,"bottom":8}}}},"elements":[{"type":"$elementType","text":"Tooltip content","style":{"fontSize":16}}]}"""))
            if(!allowFlip) contents.getJSONObject(0).getJSONObject("variables")
                .put("positioning",JSONObject().put("allowFlip",false))
            contents.put(JSONObject("""{"contentId":"step2","deliveryMethod":"modal","contentType":"native","step":2,"variables":{"elements":[{"type":"text","text":"Next"}]}}"""))
            if (formStep) contents.getJSONObject(1).getJSONObject("variables").getJSONArray("elements")
                .put(JSONObject("""{"type":"text-input","attributeName":"message","placeholder":"Message"}"""))
            rootContent=CampaignContent.fromJson(contents.getJSONObject(0).wireMap())
            val target=CampaignContent.fromJson(contents.getJSONObject(1).wireMap())
            campaign=Campaign("a",listOf(CampaignVariation("101","e","v","d",listOf(rootContent,target))))
            client=HttpClient(MockEngine(MockEngineConfig().apply {
                dispatcher=UnconfinedTestDispatcher(sdk.clock)
                addHandler { request ->
                    val sent=(request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString()?.takeIf { it.startsWith("{") }?.let(::JSONObject) ?: JSONObject()
                    sdk.requests += request.url.encodedPath to sent
                    responseHandler?.takeIf { request.url.encodedPath.endsWith("/choose") }?.let { handler ->
                        return@addHandler respond(handler(sent),HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                    }
                    val answer=JSONObject(response.toString())
                    if(request.url.encodedPath.endsWith("/choose")) {
                        val selected=sent.getJSONArray("data").getJSONObject(0).optString("selector","a")
                        val campaign=answer.getJSONArray("data").getJSONObject(0).put("selector",selected)
                        if(selected=="a" && campaignVersion>0) campaign.getJSONArray("payload").getJSONObject(0).put("campaignId","101-v$campaignVersion")
                            .getJSONArray("contents").getJSONObject(0).put("contentId","root-v$campaignVersion")
                        if(selected!="a") campaign.getJSONArray("payload").getJSONObject(0).put("campaignId","campaign-$selected")
                            .getJSONArray("contents").getJSONObject(0).put("contentId","root-$selected")
                            .getJSONObject("variables").getJSONObject("tooltipConfig").put("distanceFromAnchor",8)
                    }
                    respond(answer.toString(),HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                }
            })) {
                defaultRequest { contentType(ContentType.Application.Json) }
                install(ContentNegotiation) { json(Json { encodeDefaults=true }) }
            }
            field.set(repository,client)
            // The harness starts loads itself: finish setUser's own anchor work before a test marks it ready.
            sdk.pump()
        }
        suspend fun load(selector:String="a",requester:AnchorRegistration?=null) {
            val pending=scope.async {
                if(requester==null) sdk.sdk.fetchAnchorContent(sdk.activity.get(),selector,ChooseSdkHarness.PAGE)
                else sdk.sdk.launchAnchor(requester)
            }
            sdk.until { sdk.batcher.pendingCount==1 }
            sdk.advance(10); sdk.until { pending.isCompleted }; pending.await()
            overlays().forEach { it.viewTreeObserver.removeOnPreDrawListener(it) }
        }
        fun geometryChanged()=registration.geometryChanged()
        fun registry()=sdk.sdk.javaClass.getDeclaredField("inAppPresentations").apply { isAccessible=true }.get(sdk.sdk) as ai.gravityfield.gravity_sdk.utils.InAppPresentationRegistry
        fun observesGeometry(overlay: TooltipOverlay)=(registration.javaClass.getDeclaredField("geometryListeners").apply { isAccessible=true }.get(registration) as Map<*,*>).containsKey(overlay)
        fun childCount()=decor.childCount
        fun awaitIoJobs() {
            val ioScope=sdk.sdk.javaClass.getDeclaredField("ioScope").apply { isAccessible=true }.get(sdk.sdk) as CoroutineScope
            sdk.until { ioScope.coroutineContext[Job]!!.children.all { it.isCompleted } }
            sdk.pump()
        }
        fun overlays()=(0 until decor.childCount).map(decor::getChildAt).filterIsInstance<TooltipOverlay>()
        fun overlay()=overlays().single().also {
            it.viewTreeObserver.removeOnPreDrawListener(it)
            val w=decor.width; val h=decor.height
            assertTrue(w>0 && h>0)
            it.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
            it.layout(0,0,w,h)
        }
        fun frame(overlay: TooltipOverlay, drawFrame: Boolean = true) {
            Snapshot.sendApplyNotifications();sdk.pump()
            nanos+=16_000_000
            clock.sendFrame(nanos);sdk.pump()
            overlay.onPreDraw();sdk.pump()
            if (drawFrame) {
                val image = android.graphics.Bitmap.createBitmap(overlay.width, overlay.height, android.graphics.Bitmap.Config.ARGB_8888)
                overlay.draw(android.graphics.Canvas(image)); image.recycle(); sdk.pump()
            }
        }
        fun composeOnly() {
            Snapshot.sendApplyNotifications();sdk.pump()
            nanos+=16_000_000
            clock.sendFrame(nanos);sdk.pump()
        }
        fun lifecycle(overlay: TooltipOverlay)=overlay.javaClass.getDeclaredField("lifecycle").apply { isAccessible=true }.get(overlay) as TooltipLifecycle
        fun placement(overlay: TooltipOverlay)=overlay.javaClass.getDeclaredField("placement").apply { isAccessible=true }.get(overlay) as? TooltipPlacement
        fun assertLoaded(expected: JSONObject) {
            sdk.pump()
            val ids=expected.getJSONArray("loadedContentIds")
            assertEquals((0 until ids.length()).map(ids::getString),sdk.callbacks.filterIsInstance<ContentLoadEvent>().map { it.content.contentId })
        }
        override fun close() {
            overlays().forEach { it.dismiss(true) }
            AnchorRegistry.unregister(registration)
            recomposer.cancel();scope.cancel()
            field.set(repository,oldClient);client.close()
            decor.compositionContext=null
            sdk.close()
        }
    }
}
