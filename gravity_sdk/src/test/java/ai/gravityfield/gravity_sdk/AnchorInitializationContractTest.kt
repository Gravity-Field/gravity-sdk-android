package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.ui.AnchorRegistration
import ai.gravityfield.gravity_sdk.ui.AnchorRegistry
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.TooltipRect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AnchorInitializationContractTest {
    @Test fun readyBeforeInitializationWaitsAndFetchesOnceAfterFirstSdkConfiguration() {
        preinitializedAnchor(unmount = false)
    }

    @Test fun unmountedPreinitializationReadyCallbackCannotFetchAfterInitialization() {
        preinitializedAnchor(unmount = true)
    }

    @Test fun disposingAnOldSdkCannotRemoveTheReplacementInstancesAnchor() {
        ChooseSdkHarness().use { h ->
            GravitySDK.initialize(h.activity.get(), "new-owner-key", "new-owner-section", {})
            val current = GravitySDK.instance
            val view = View(h.activity.get())
            (h.activity.get().window.decorView as ViewGroup).addView(view, ViewGroup.LayoutParams(40, 40))
            val token = AnchorRegistration("new-owner-anchor", view) { TooltipRect(0.0, 0.0, 40.0, 40.0) }
            try {
                AnchorRegistry.register(token)
                h.sdk.dispose()
                assertSame(token, AnchorRegistry.get(token.selector))
                assertTrue(token.current())
            } finally {
                AnchorRegistry.unregister(token)
                current.dispose()
                UserIdTestProcess.stop(current)
            }
        }
    }

    private fun preinitializedAnchor(unmount: Boolean) {
        val singleton=GravitySDK::class.java.getDeclaredField("_instance").apply { isAccessible=true }
        val previous=singleton.get(null) as? GravitySDK
        previous?.let { it.dispose(); UserIdTestProcess.stop(it) }
        singleton.set(null,null)
        val reporting=GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled=false
        AnchorRegistry.dispose()
        val activity=Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val view=View(activity.get())
        (activity.get().window.decorView as ViewGroup).addView(view,ViewGroup.LayoutParams(40,40))
        val registration=AnchorRegistration("a",view) { TooltipRect(20.0,30.0,40.0,40.0) }
        registration.pageContext=ChooseSdkHarness.PAGE
        try {
            AnchorRegistry.register(registration)
            registration.onReady()
            view.viewTreeObserver.dispatchOnPreDraw()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(GravitySDK.isInitialized)
            assertTrue(registration.requested)
            if(unmount) AnchorRegistry.unregister(registration)
            ChooseSdkHarness().use { h ->
                try {
                    if(unmount) assertNull(AnchorRegistry.get("a"))
                    else assertSame("First initialization must retain mounted host registration",registration,AnchorRegistry.get("a"))
                    view.viewTreeObserver.dispatchOnPreDraw()
                    h.pump()
                    if(unmount) {
                        h.advance(20)
                        assertEquals(0,h.chooseCount)
                        assertTrue(h.prepared.isEmpty())
                        assertTrue(h.callbacks.isEmpty())
                    } else {
                        h.until { h.batcher.pendingCount==1 }
                        h.advance(10)
                        h.until { !registration.pending && h.prepared.size==1 }
                        assertTrue("Completed ready fetch must keep the once flag",registration.requested)
                        registration.onReady()
                        view.viewTreeObserver.dispatchOnPreDraw()
                        h.pump(); h.advance(20)
                        assertEquals(1,h.chooseCount)
                        assertEquals(listOf("review-content"),h.prepared.toList())
                    }
                } finally { UserIdTestProcess.stop(h.sdk) }
            }
        } finally {
            AnchorRegistry.unregister(registration)
            activity.pause().stop().destroy()
            singleton.set(null,previous)
            GravitySDK.instance.errorReportingEnabled=reporting
        }
    }
}
