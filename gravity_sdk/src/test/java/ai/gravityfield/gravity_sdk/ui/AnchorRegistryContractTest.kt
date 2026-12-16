package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.utils.TooltipRect
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AnchorRegistryContractTest {
    @Test fun silentlyEndedSelectorGetsOneNewRequestAfterScreenReturn() {
        val anchor=token("return")
        AnchorRegistry.register(anchor)
        assertTrue(AnchorRegistry.claimReady(anchor))
        AnchorRegistry.ended("return",silent=true)
        assertFalse(AnchorRegistry.claimReady(anchor))
        anchor.returnedToScreen=true
        AnchorRegistry.refresh("return")
        assertTrue(AnchorRegistry.claimReady(anchor))
        assertFalse(AnchorRegistry.claimReady(anchor))
    }
    @Test fun userClosedInstanceDoesNotBlockANewRegistration() {
        val first=token("closed")
        AnchorRegistry.register(first)
        assertTrue(AnchorRegistry.claimReady(first))
        AnchorRegistry.ended("closed",silent=false)
        AnchorRegistry.unregister(first)
        val returned=token("closed")
        AnchorRegistry.register(returned)
        assertTrue(AnchorRegistry.claimReady(returned))
    }
    @Test fun silentlyRemovedInstanceMayRequestWhenRegisteredAgain() {
        val anchor=token("silent-removal")
        AnchorRegistry.register(anchor)
        assertTrue(AnchorRegistry.claimReady(anchor))
        AnchorRegistry.ended("silent-removal",silent=true)
        anchor.requested=true
        AnchorRegistry.unregister(anchor)
        AnchorRegistry.register(anchor)
        assertFalse(anchor.requested)
        assertTrue(AnchorRegistry.claimReady(anchor))
        assertFalse(AnchorRegistry.claimReady(anchor))
    }
    @Test fun firstHalfVisibleAnchorWinsInRegistrationOrder() {
        val first=token("duplicate")
        val second=token("duplicate")
        AnchorRegistry.register(first);AnchorRegistry.register(second)
        assertSame(first,AnchorRegistry.get("duplicate"))
        first.fullBounds={ TooltipRect(20.0,30.0,100.0,100.0) }
        assertSame(second,AnchorRegistry.get("duplicate"))
        AnchorRegistry.unregister(first)
        assertSame(second,AnchorRegistry.get("duplicate"))
    }
    @Test fun userCloseSuppressesOnlyItsOwnInstanceWhileNewInstanceMayRequest() {
        val first=token("closed-live")
        AnchorRegistry.register(first)
        assertTrue(AnchorRegistry.claimReady(first))
        AnchorRegistry.ended("closed-live",silent=false)
        assertFalse(AnchorRegistry.claimReady(first))
        val next=token("closed-live")
        AnchorRegistry.register(next)
        assertTrue(AnchorRegistry.claimReady(next))
        assertFalse(AnchorRegistry.claimReady(next))
    }
    @Test fun siblingToolbarOcclusionClipsTheAnchorBeforeSelection() {
        val anchor=token("bar")
        val bar=android.widget.Toolbar(activity.get())
        root.addView(bar,FrameLayout.LayoutParams(400,50))
        root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY))
        root.layout(0,0,400,800)
        val d=activity.get().resources.displayMetrics.density.toDouble()
        val p=IntArray(2);bar.getLocationInWindow(p)
        val raw=TooltipRect(20.0,p[1]/d,40.0,80.0/d)
        val measured=AnchorRegistration("bar",requireNotNull(anchor.view)) { raw }
        measured.fullBounds={raw}
        assertEquals(30.0/d,measured.bounds()!!.height,0.01)
        assertEquals(30.0/80,measured.visibleFraction(TooltipRect(0.0,0.0,400.0,1000.0)),0.01)
    }
    private lateinit var activity: ActivityController<ComponentActivity>
    private lateinit var root: FrameLayout
    private fun token(selector: String): AnchorRegistration {
        val view = View(activity.get())
        root.addView(view, FrameLayout.LayoutParams(40, 40))
        return AnchorRegistration(selector, view) { TooltipRect(20.0, 30.0, 40.0, 40.0) }
    }
    @Before fun setUp() {
        AnchorRegistry.dispose()
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().windowFocusChanged(true)
        root = FrameLayout(activity.get())
        activity.get().setContentView(root)
    }
    @After fun tearDown() {
        AnchorRegistry.dispose()
        activity.pause().stop().destroy()
    }

    @Test fun duplicateSelectorDisposalKeepsTheOtherRegisteredHost() {
        val a=token("s");val b=token("s")
        var lostA=0
        a.onLost={ lostA++ }
        AnchorRegistry.register(a);AnchorRegistry.register(b)
        assertEquals(0,lostA)
        assertSame(a,AnchorRegistry.get("s"))
        assertTrue(a.current());assertTrue(b.current())
        AnchorRegistry.unregister(a)
        assertEquals(1,lostA)
        assertSame(b,AnchorRegistry.get("s"))
        AnchorRegistry.unregister(b)
        assertNull(AnchorRegistry.get("s"))
        assertFalse(a.current())
    }

    @Test fun selectorsAreCaseSensitiveAndEmptySelectorIsAnExactString() {
        val lower=token("anchor"); val upper=token("Anchor"); val empty=token("")
        listOf(lower,upper,empty).forEach(AnchorRegistry::register)
        assertSame(lower,AnchorRegistry.get("anchor"))
        assertSame(upper,AnchorRegistry.get("Anchor"))
        assertSame(empty,AnchorRegistry.get(""))
        AnchorRegistry.unregister(lower)
        assertSame(upper,AnchorRegistry.get("Anchor"))
    }

    @Test fun mountingDoesNotMarkReadyOrScheduleFetch() {
        val registration=token("s")
        AnchorRegistry.register(registration)
        assertFalse(registration.ready)
        assertFalse(registration.requested)
        registration.schedule()
        assertFalse(registration.requested)
    }

    @Test fun onReadySchedulesOnlyOnceAndDoesNotRunAfterUnmount() {
        val registration=token("s")
        AnchorRegistry.register(registration)
        registration.onReady()
        assertTrue(registration.ready)
        assertTrue(registration.requested)
        registration.onReady()
        registration.schedule()
        assertTrue(registration.requested)
        AnchorRegistry.unregister(registration)
        val unmounted=token("unmounted")
        AnchorRegistry.register(unmounted)
        AnchorRegistry.unregister(unmounted)
        unmounted.onReady()
        assertFalse(unmounted.ready)
        assertFalse(unmounted.requested)
    }

    @Test fun survivingRegistrationRetainsOnceFlagOnNativeDetachAndReattach() {
        val registration=token("s")
        AnchorRegistry.register(registration)
        // A completed fetch owns the once flag; a pre-layout request is still cancellable.
        registration.ready=true
        registration.requested=true
        val view=requireNotNull(registration.view)
        root.removeView(view)
        AnchorRegistry.unregister(registration)
        root.addView(view)
        AnchorRegistry.register(registration)
        assertTrue(registration.current())
        assertTrue(registration.ready)
        assertTrue(registration.requested)
    }

    @Test fun pendingIdentityInvalidationSilentlyLosesOldOverlayAndDefersReadyRetry() {
        val registration=token("s")
        AnchorRegistry.register(registration)
        registration.ready=true
        registration.requested=true
        registration.pending=true
        val silent=mutableListOf<Boolean>()
        registration.onLost={ silent+=it }
        AnchorRegistry.identityChanged()
        AnchorRegistry.identityChanged()
        assertEquals(listOf(true,true),silent)
        assertFalse(registration.requested)
        assertTrue(registration.pending)
        assertTrue(registration.ready)
    }

    @Test fun publicViewWrapsHostContentAndSelectorChangeCreatesNewOnceFlag() {
        val anchor=GravityAnchorView(activity.get()).apply { selector="first" }
        val child=android.widget.Button(activity.get()).apply { text="Host button" }
        var clicked=0
        child.setOnClickListener { clicked++ }
        anchor.addView(child,FrameLayout.LayoutParams(120,48))
        val firstContext=PageContext(ContextType.OTHER,emptyList(),"/first")
        anchor.init(firstContext)
        root.addView(anchor,FrameLayout.LayoutParams(120,48))
        val first=requireNotNull(AnchorRegistry.get("first"))
        assertSame(firstContext,first.pageContext)
        assertFalse(first.requested)
        assertTrue(child.performClick())
        assertEquals(1,clicked)
        assertSame(child,anchor.getChildAt(0))
        anchor.onReady()
        assertTrue(first.requested)
        anchor.selector="second"
        assertNull(AnchorRegistry.get("first"))
        val second=requireNotNull(AnchorRegistry.get("second"))
        assertNotSame(first,second)
        assertFalse(second.requested)
        assertFalse(second.ready)
        val latest=PageContext(ContextType.OTHER,listOf("p"),"/latest")
        anchor.init(latest)
        assertSame(latest,second.pageContext)
        assertFalse(second.requested)
        root.removeView(anchor)
        assertNull(AnchorRegistry.get("second"))
        assertEquals(120,anchor.layoutParams.width)
        assertEquals(48,anchor.layoutParams.height)
    }

    @Test fun latestPageContextIsStoredWithoutImplicitRefetch() {
        val registration=token("s")
        AnchorRegistry.register(registration)
        registration.ready=true
        registration.requested=true
        val latest=PageContext(ContextType.OTHER,emptyList(),"/latest")
        registration.pageContext=latest
        assertSame(latest,registration.pageContext)
        assertTrue(registration.requested)
    }
}
