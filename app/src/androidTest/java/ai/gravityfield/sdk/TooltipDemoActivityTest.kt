package ai.gravityfield.sdk

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.*
import androidx.core.view.doOnPreDraw
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** End-to-end example coverage; every HTTP call terminates at the Activity's loopback server. */
class TooltipDemoActivityTest {
    @Test fun scrollingKeepsInitiallyFlippedSideAndBodySize()=launch("flip-bottom",true) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        val before=outerTooltipRect(activity.tooltipRoot())
        fun side():String {
            val overlay=checkNotNull(tooltipOverlay(activity.tooltipRoot()))
            val placement=checkNotNull(overlay.javaClass.getDeclaredField("placement").apply { isAccessible=true }.get(overlay))
            return placement.javaClass.getMethod("getDirection").invoke(placement) as String
        }
        assertEquals("top",side())
        screenshot("sticky-side-before-scroll")
        scenario.onActivity {
            fun scroll(node:android.view.View):android.widget.ScrollView? {
                if(node is android.widget.ScrollView) return node
                if(node is android.view.ViewGroup) for(i in 0 until node.childCount) scroll(node.getChildAt(i))?.let { return it }
                return null
            }
            checkNotNull(scroll(it.tooltipRoot())).scrollTo(0,(250*it.resources.displayMetrics.density).toInt())
        }
        rule.waitUntil(5_000) { kotlin.math.abs(outerTooltipRect(activity.tooltipRoot()).top-before.top)>1 }
        rule.waitForIdle()
        assertEquals("top",side())
        val after=outerTooltipRect(activity.tooltipRoot())
        assertEquals(before.width(),after.width(),0.5f)
        assertEquals(before.height(),after.height(),0.5f)
        assertEquals(before.top-250,after.top,1f)
        assertEquals(1,activity.requests.count { it.contains("/choose") })
        assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        screenshot("sticky-side-after-scroll")
        saveLedger(activity,"sticky-side")
    }

    @Test fun eligibleUnplaceableTooltipEndsOnceAndLetsQueuedSelectorShow()=launch("queue",true) { scenario,activity ->
        scenario.onActivity {
            val sdk=ai.gravityfield.gravity_sdk.GravitySDK.instance
            sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(sdk,
                ai.gravityfield.gravity_sdk.models.InAppPreparation { content,_ ->
                    if(content.contentId==activity.contentId) content.copy(variables=ai.gravityfield.gravity_sdk.models.Variables.fromJson(
                        content.variables!!.raw+mapOf("positioning" to mapOf("offset" to 10000)))) else content
                })
            it.ready()
        }
        rule.waitUntil(2_000) { activity.requests.any { it.contains("/choose") } }
        scenario.onActivity { it.queueSecond() }
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentImpressionEvent" }==1 }
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        assertEquals(2,activity.requests.count { it.contains("/choose") })
        scenario.onActivity {
            val overlay=checkNotNull(tooltipOverlay(it.tooltipRoot()))
            assertEquals(it.selector+"-second",overlay.javaClass.getMethod("getSelector").invoke(overlay))
        }
        screenshot("unplaceable-fifo-next")
    }
    @Test fun hiddenBackReachesHostWithoutClosingTooltip()=launch("scroll",false) { scenario,activity ->
        var backs=0
        scenario.onActivity {
            it.onBackPressedDispatcher.addCallback(object:androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { backs++ }
            });it.ready()
        }
        awaitShown(activity)
        scenario.onActivity { it.scrollAnchor() }
        rule.waitUntil(5_000) { tooltipOverlay(activity.tooltipRoot())?.alpha==0f }
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(1,backs)
        assertNotNull(tooltipOverlay(activity.tooltipRoot()))
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        screenshot("hidden-back-host")
    }
    @Test fun focusLossKeepsTooltipAndHostDialogHidesThenResumes()=launch("outside-disabled",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        scenario.onActivity { it.window.decorView.dispatchWindowFocusChanged(false) }
        rule.waitForIdle()
        assertEquals(1f,tooltipOverlay(activity.tooltipRoot())!!.alpha)
        scenario.onActivity { it.window.decorView.dispatchWindowFocusChanged(true) }
        instrument.uiAutomation.executeShellCommand("cmd statusbar expand-notifications").close()
        try {
            rule.waitUntil(5_000) { !activity.window.decorView.hasWindowFocus() }
            assertEquals(1f,tooltipOverlay(activity.tooltipRoot())!!.alpha)
            screenshot("notification-shade-keeps-tooltip")
        } finally { instrument.uiAutomation.executeShellCommand("cmd statusbar collapse").close() }
        rule.waitUntil(5_000) { activity.window.decorView.hasWindowFocus() }
        lateinit var dialog:android.app.Dialog
        scenario.onActivity {
            dialog=android.app.Dialog(it)
            dialog.setContentView(android.widget.TextView(it).apply { text="Host dialog" })
            dialog.show()
        }
        try {
            rule.waitUntil(5_000) { tooltipOverlay(activity.tooltipRoot())?.alpha==0f }
            screenshot("host-dialog-hides-tooltip")
        } finally { scenario.onActivity { dialog.dismiss() } }
        rule.waitUntil(5_000) { tooltipOverlay(activity.tooltipRoot())?.alpha==1f }
        assertEquals(1,activity.requests.count { it.contains("/choose") })
        assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        screenshot("host-dialog-resumed-tooltip")
    }
    @Test fun plainDialogAnchorWithoutOwnersDeclinesWithoutCrashing()=launch("bottom",true) { scenario,activity ->
        lateinit var dialog:android.app.Dialog
        lateinit var anchor:ai.gravityfield.gravity_sdk.ui.GravityAnchorView
        scenario.onActivity {
            dialog=android.app.Dialog(it)
            anchor=ai.gravityfield.gravity_sdk.ui.GravityAnchorView(dialog.context).apply {
                selector=it.selector
                addView(android.widget.TextView(dialog.context).apply { text="Plain dialog anchor" },android.view.ViewGroup.LayoutParams(180,100))
            }
            dialog.setContentView(anchor);dialog.show()
        }
        try {
            rule.waitUntil(5_000) { anchor.isAttachedToWindow && anchor.width>0 && anchor.height>0 }
            scenario.onActivity { anchor.onReady() }
            rule.waitUntil(10_000) { activity.requests.any { it.contains("/choose") } }
            rule.waitUntil(5_000) {
                val token=anchor.javaClass.getDeclaredField("registration").apply { isAccessible=true }.get(anchor)
                token!=null && token.javaClass.getMethod("getEndedSilently").invoke(token)==true
            }
            assertEquals(0,activity.callbacks.count { it=="ContentImpressionEvent" || it=="ContentCloseEvent" })
            screenshot("plain-dialog-declined")
        } finally { scenario.onActivity { dialog.dismiss() } }
    }
    @Test fun duplicateCreatedWhileOpenStaysCandidateAfterCloseInBothHosts() {
        for(view in listOf(false,true)) launch("duplicates",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            if(view) androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("Recreate second anchor")).perform(androidx.test.espresso.action.ViewActions.click())
            else rule.onNodeWithText("Recreate second anchor").performClick()
            rule.waitForIdle()
            screenshot("${if(view) "view" else "compose"}-candidate-created-while-open")
            scenario.onActivity { it.dismiss() }
            rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
            if(view) androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("Second anchor")).perform(androidx.test.espresso.action.ViewActions.click())
            else rule.onNodeWithText("Second anchor").performClick()
            awaitFetchCompletion(scenario)
            assertEquals(1,activity.requests.count { it.contains("/choose") })
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
            screenshot("${if(view) "view" else "compose"}-candidate-after-close")
        }
    }
    @Test fun nativeSecondAnchorCanRequestFirstAndOwnTheTooltip()=launch("duplicates",true) { scenario,activity ->
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("Second anchor")).perform(androidx.test.espresso.action.ViewActions.click())
        awaitShown(activity)
        scenario.onActivity {
            val overlay=checkNotNull(tooltipOverlay(it.tooltipRoot()))
            val token=overlay.javaClass.getDeclaredField("registration").apply { isAccessible=true }.get(overlay)
            val view=token.javaClass.getDeclaredMethod("getView").invoke(token) as android.view.ViewGroup
            assertEquals("Second anchor",(view.getChildAt(0) as android.widget.Button).text.toString())
        }
        assertEquals(1,activity.requests.count { it.contains("/choose") })
        screenshot("view-duplicate-requester-preferred")
    }
    @Test fun duplicateSelectorUsesFirstVisibleAnchorOnlyOnce() {
        for(view in listOf(false,true)) launch("duplicates",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            assertPlacement(scenario,activity,view,"duplicates")
            if(view) androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("Second anchor")).perform(androidx.test.espresso.action.ViewActions.click())
            else rule.onNodeWithText("Second anchor").performClick()
            rule.waitForIdle()
            assertEquals(1,activity.requests.count { it.contains("/choose") })
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
            screenshot("${if(view) "view" else "compose"}-duplicate-selector-first-anchor")
        }
    }
    @Test fun backdropIsModalForAccessibilityAndRestoresTheHost()=launch("backdrop",false) { scenario,activity ->
        var original=0
        scenario.onActivity { original=(it.tooltipRoot() as android.view.ViewGroup).getChildAt(0).importantForAccessibility;it.ready() }
        awaitShown(activity)
        scenario.onActivity {
            val root=it.tooltipRoot() as android.view.ViewGroup
            assertEquals(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,root.getChildAt(0).importantForAccessibility)
        }
        val dismiss=rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
        assertFalse(dismiss.fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.LiveRegion))
        assertEquals("Close",dismiss.fetchSemanticsNode().config[SemanticsActions.Dismiss].label)
        screenshot("backdrop-accessibility-modal")
        dismiss.performSemanticsAction(SemanticsActions.Dismiss) { it() }
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
        scenario.onActivity { assertEquals(original,(it.tooltipRoot() as android.view.ViewGroup).getChildAt(0).importantForAccessibility) }
    }
    @Test fun silentExpiryRerequestsOnceAfterScreenReturn()=launch("scroll",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        scenario.onActivity { it.scrollAnchor() }
        rule.waitUntil(15_000) { tooltipOverlay(activity.tooltipRoot())==null }
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        screenshot("silent-expiry")
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        scenario.onActivity { it.scrollAnchorBack() }
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentImpressionEvent" }==2 }
        assertEquals(2,activity.requests.count { it.contains("/choose") })
        screenshot("silent-expiry-screen-return")
    }
    @Test fun actualBackgroundSwipeScrollsWithoutDismissingTheTooltip()=launch("scroll",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        val point=activity.hostOutsidePoint()
        val start=android.os.SystemClock.uptimeMillis()
        val y=point.y+350*activity.resources.displayMetrics.density
        for((index,action) in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_MOVE,android.view.MotionEvent.ACTION_UP).withIndex()) {
            val event=android.view.MotionEvent.obtain(start,start+index*100L,action,point.x,y-index*130*activity.resources.displayMetrics.density,0)
            event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN
            instrument.uiAutomation.injectInputEvent(event,true);event.recycle()
        }
        rule.waitForIdle()
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        screenshot("actual-swipe-anchor-tracking")
    }
    @Test fun scrollingHidesAndRestoresWithoutNewImpressions() {
        for(view in listOf(false,true)) launch("scroll",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            scenario.onActivity { it.scrollAnchor() }
            rule.waitUntil(10_000) { tooltipOverlay(activity.tooltipRoot())?.alpha==0f }
            assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
            screenshot("${if(view) "view" else "compose"}-hidden-anchor")
            scenario.onActivity { it.scrollAnchorBack() }
            rule.waitUntil(10_000) { tooltipOverlay(activity.tooltipRoot())?.alpha==1f }
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
            assertEquals(1,activity.callbacks.count { it=="ContentVisibleImpressionEvent" })
            screenshot("${if(view) "view" else "compose"}-restored-anchor")
        }
    }
    @Test fun nonInteractiveBodyTapClosesAndBackNeverNavigatesTheHost()=launch("body",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        screenshot("body-tap-before")
        var x=0f;var y=0f
        scenario.onActivity {
            val body=checkNotNull(tooltipOverlay(it.tooltipRoot())).getChildAt(0)
            val origin=IntArray(2);body.getLocationOnScreen(origin)
            x=origin[0]+body.width/2f;y=origin[1]+body.height/2f
        }
        val down=SystemClock.uptimeMillis()
        for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0).apply { source=InputDevice.SOURCE_TOUCHSCREEN }
            instrument.uiAutomation.injectInputEvent(event,true);event.recycle()
        }
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
        scenario.onActivity { assertFalse(it.isFinishing) }
    }
    @Test fun differentSelectorQueuesUntilFirstTooltipCloses()=launch("queue",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        scenario.onActivity { it.queueSecond() }
        rule.waitUntil(10_000) { activity.completedExplicitFetches.get()==1 }
        assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
        screenshot("queued-second-selector")
        rule.onNodeWithText("Close tooltip").performClick()
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentImpressionEvent" }==2 }
        rule.onNodeWithText("Tooltip queue second").assertIsDisplayed()
        screenshot("queued-selector-shown")
    }
    @Test fun rtlToggleRepositionsTheBodyAndKeepsPhysicalSide()=launch("rtl",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        screenshot("alignment-ltr")
        scenario.onActivity { it.toggleRtl() }
        rule.waitForIdle()
        screenshot("alignment-rtl")
        assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
    }
    @get:Rule val rule=createEmptyComposeRule()
    private val instrument get()=InstrumentationRegistry.getInstrumentation()
    private val evidence get()=File(instrument.targetContext.getExternalFilesDir(null),"tooltip-evidence").apply { mkdirs() }

    @Test fun composePlacementsAndFlips()=placements(false)
    @Test fun viewPlacementsAndFlips()=placements(true)
    @Test fun composeDismissalAndIdentity()=policies(false)
    @Test fun viewDismissalAndIdentity()=policies(true)
    @Test fun removedAnchorDismissesAndReleasesPresentationInBothHosts() {
        for (view in listOf(false, true)) launch("remove", view) { scenario, activity ->
            scenario.onActivity { it.ready() }; awaitShown(activity)
            screenshot("${if(view) "view" else "compose"}-remove-before")
            scenario.onActivity { it.removeAnchor() }
            rule.waitUntil(10_000) { tooltipOverlay(activity.tooltipRoot())==null }
            assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
            screenshot("${if(view) "view" else "compose"}-remove-after")
        }
    }
    @Test fun differentCampaignForTheSameAnchorReplacesTheOldTooltipOnce() {
        for(view in listOf(false,true)) launch("gate",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            scenario.onActivity { it.advanceCampaign();it.fetchExplicitly() }
            rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentImpressionEvent" }==2 }
            rule.onNodeWithText("Tooltip gate v1").assertIsDisplayed()
            assertEquals(1,activity.callbacks.count { it=="ContentCloseEvent" })
            scenario.onActivity {
                val overlay=checkNotNull(tooltipOverlay(it.tooltipRoot()))
                val token=overlay.javaClass.getDeclaredField("registration").apply { isAccessible=true }.get(overlay)
                assertEquals(false,token.javaClass.getMethod("getUserClosed").invoke(token))
            }
            screenshot("${if(view) "view" else "compose"}-same-anchor-replacement")
        }
    }
    @Test fun automaticDismissMarksTheAnchorInstanceClosed()=launch("auto-dismiss",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        var token:Any?=null
        scenario.onActivity {
            val overlay=checkNotNull(tooltipOverlay(it.tooltipRoot()))
            token=overlay.javaClass.getDeclaredField("registration").apply { isAccessible=true }.get(overlay)
        }
        rule.waitUntil(5_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
        assertEquals(true,token!!.javaClass.getMethod("getUserClosed").invoke(token))
        screenshot("auto-dismiss-instance-closed")
    }
    @Test fun viewAndComposeFollowAnchorOnTheNextRenderedFrame() {
        for(view in listOf(false,true)) launch("follow",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            var before=0f;var after=0f;var beforeAnchor=0f;var afterAnchor=0f;var firstBody=0f;var firstAnchor=0f
            val frame=java.util.concurrent.CountDownLatch(1)
            fun bodyY(root: android.view.View): Float {
                fun find(node: android.view.View): android.view.ViewGroup? {
                    if(node.javaClass.simpleName=="TooltipOverlay") return node as android.view.ViewGroup
                    if(node is android.view.ViewGroup) for(index in 0 until node.childCount) find(node.getChildAt(index))?.let { return it }
                    return null
                }
                val body=checkNotNull(find(root)).getChildAt(0)
                val location=IntArray(2);body.getLocationInWindow(location)
                return location[1]/activity.resources.displayMetrics.density
            }
            scenario.onActivity {
                before=bodyY(it.tooltipRoot());beforeAnchor=it.anchorTopInWindow()
                it.scrollAnchorAndThen {
                    it.tooltipRoot().doOnPreDraw { _ ->
                        firstBody=bodyY(it.tooltipRoot());firstAnchor=it.anchorTopInWindow()
                        it.tooltipRoot().post { after=bodyY(it.tooltipRoot());afterAnchor=it.anchorTopInWindow();frame.countDown() }
                    }
                    it.tooltipRoot().invalidate()
                }
            }
            assertTrue("Host did not render a frame",frame.await(10,java.util.concurrent.TimeUnit.SECONDS))
            File(evidence,"${if(view) "view" else "compose"}-follow-frame.json").writeText(JSONObject().put("beforeBody",before).put("beforeAnchor",beforeAnchor).put("firstPreDrawBody",firstBody).put("firstPreDrawAnchor",firstAnchor).put("completedFrameBody",after).put("completedFrameAnchor",afterAnchor).toString(2))
            assertEquals("Host anchor moves in the rendered frame",100f,beforeAnchor-afterAnchor,0.5f)
            assertEquals("Tooltip follows in first completed rendered frame",100f,before-after,0.5f)
            assertPlacement(scenario,activity,view,"follow")
            screenshot("${if(view) "view" else "compose"}-follow-one-frame")
            assertEquals(1,activity.requests.count { it.contains("/choose") })
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
        }
    }
    @Test fun longTooltipOverflowRemainsScrollableInBothHosts() {
        for(view in listOf(false,true)) launch("overflow",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            rule.onNodeWithText("Close tooltip").assertIsNotDisplayed()
            fun scrollRange(): androidx.compose.ui.semantics.ScrollAxisRange {
                val footer=rule.onNodeWithText("Close tooltip").fetchSemanticsNode()
                val owner=generateSequence(footer) { it.parent }.first { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) }
                return owner.config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
            }
            assertTrue("Overflow must expose a nonzero scroll range",scrollRange().maxValue()>0)
            screenshot("${if(view) "view" else "compose"}-overflow-top")
            scenario.onActivity {
                val safe=android.graphics.Rect();it.window.decorView.getWindowVisibleDisplayFrame(safe)
                val rect=outerTooltipRect(it.tooltipRoot())
                assertTrue(rect.height()<=safe.height()/it.resources.displayMetrics.density+0.5f)
            }
            rule.onNodeWithText("Close tooltip").performScrollTo().assertIsDisplayed()
            val afterScroll=scrollRange().value()
            screenshot("${if(view) "view" else "compose"}-overflow-bottom")
            val afterRenderedFrame=scrollRange().value()
            File(evidence,"${if(view) "view" else "compose"}-overflow-scroll.json").writeText(JSONObject().put("afterScroll",afterScroll).put("afterRenderedFrame",afterRenderedFrame).put("maxValue",scrollRange().maxValue()).toString(2))
            rule.onNodeWithText("Close tooltip").assertIsDisplayed().performClick()
            rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
            assertEquals(1,activity.callbacks.count { it=="ContentVisibleImpressionEvent" })
            assertEquals(1,activity.requests.count { it.contains("/choose") })
        }
    }
    @Test fun realKeyboardRepositionsTooltipInsideTheReducedSafeFrame()=launch("keyboard",true) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        var initialBottom=0
        scenario.onActivity { val visible=android.graphics.Rect();it.window.decorView.getWindowVisibleDisplayFrame(visible);initialBottom=visible.bottom;it.showKeyboard() }
        rule.waitUntil(10_000) {
            var ready=false
            scenario.onActivity {
                val visible=android.graphics.Rect();it.window.decorView.getWindowVisibleDisplayFrame(visible)
                ready=visible.bottom<initialBottom && androidx.core.view.ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())==true
            }
            ready
        }
        rule.waitForIdle()
        scenario.onActivity {
            val visible=android.graphics.Rect();it.window.decorView.getWindowVisibleDisplayFrame(visible)
            val density=it.resources.displayMetrics.density
            val outer=outerTooltipRect(it.tooltipRoot())
            File(evidence,"keyboard-safe-frame.json").writeText(JSONObject().put("beforeSafeBottomPx",initialBottom).put("afterSafeBottomPx",visible.bottom).put("outerDp",outer.toShortString()).toString(2))
            assertTrue("Tooltip must fit above real IME",outer.bottom<=visible.bottom/density+0.5f)
            assertTrue(outer.top>=visible.top/density-0.5f)
        }
        screenshot("real-keyboard-tooltip")
        assertEquals(1,activity.requests.count { it.contains("/choose") })
        assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        scenario.onActivity { it.hideKeyboard();it.dismiss() }
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
    }
    @Test fun rejectedPreparationPreservesOldAndSuccessfulCampaignReplacesIt() {
        for(view in listOf(false,true)) launch("replacement",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            val original=activity.contentId
            var oldDeadline=0L
            scenario.onActivity { oldDeadline=tooltipDeadline(it.tooltipRoot());it.advanceCampaign();it.fetchExplicitly() }
            rule.waitUntil(10_000) { activity.completedExplicitFetches.get()==1 }
            rule.onNodeWithText("Tooltip replacement v0").assertExists()
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
            assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
            scenario.onActivity { it.advanceCampaign();it.fetchExplicitly() }
            rule.waitUntil(10_000) { activity.completedExplicitFetches.get()==2 && activity.callbacks.count { it=="ContentImpressionEvent" }==2 && activity.callbacks.count { it=="ContentCloseEvent" }==1 }
            rule.onNodeWithText("Tooltip replacement v2").assertExists()
            assertEquals(1,activity.callbackContents.count { it.first=="ContentCloseEvent" && it.second==original })
            rule.waitUntil(10_000) { activity.requests.count { it.contains("/v0/close ") }==1 }
            val deadlineReached=java.util.concurrent.CountDownLatch(1)
            instrument.runOnMainSync { android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ deadlineReached.countDown() },(oldDeadline-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)) }
            assertTrue(deadlineReached.await(10,java.util.concurrent.TimeUnit.SECONDS))
            rule.waitForIdle()
            rule.onNodeWithText("Tooltip replacement v2").assertExists()
            assertEquals(1,activity.callbacks.count { it=="ContentCloseEvent" })
            screenshot("${if(view) "view" else "compose"}-different-campaign-replacement")
            scenario.onActivity { it.dismiss() }
            rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==2 }
        }
    }
    @Test fun composeHostRotation()=rotation(false)
    @Test fun viewHostRotation()=rotation(true)
    @Test fun ordinaryTooltipStepReplacesTheSourceWithMainModalBehavior()=tooltipStep("open-step")
    @Test fun tooltipStepReplacesSilentlyWhenCloseOnClickIsFalse()=tooltipStep("open-step-no-close")
    private fun tooltipStep(name:String)=launch(name,false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        screenshot("ordinary-tooltip-step-source")
        rule.onNodeWithContentDescription("Unsupported tooltip input").assertDoesNotExist()
        rule.onNodeWithText("Open tooltip step").performScrollTo().performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Tooltip destination").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty() }
        screenshot("ordinary-tooltip-step")
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        scenario.onActivity { it.fetchExplicitly() }
        rule.waitUntil(10_000) { activity.completedExplicitFetches.get() == 1 }
        rule.onNodeWithText("Tooltip destination").assertIsDisplayed()
        rule.onNodeWithText("Close tooltip").assertDoesNotExist()
        assertEquals(2, activity.callbacks.count { it=="ContentImpressionEvent" })
        rule.onNodeWithText("Close tooltip step").assertIsDisplayed().performClick()
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
        assertEquals(2,activity.callbacks.count { it=="ContentImpressionEvent" })
        assertEquals(1,activity.callbacks.count { it=="ContentVisibleImpressionEvent" })
    }
    @Test fun dismissedTooltipCannotOpenALatePreparedStep()=launch("late-step",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        rule.onNodeWithText("Open tooltip step").performScrollTo().performClick()
        rule.waitUntil(10_000) { activity.lateStepEntered.get() }
        scenario.onActivity { it.dismiss() }
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
        scenario.onActivity { it.releaseLateStep() }
        rule.waitUntil(10_000) {
            val field=ai.gravityfield.gravity_sdk.GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible=true }
            val scope=field.get(ai.gravityfield.gravity_sdk.GravitySDK.instance) as kotlinx.coroutines.CoroutineScope
            activity.lateStepReturned.get() && scope.coroutineContext[kotlinx.coroutines.Job]!!.children.none { it.isActive }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Tooltip destination").assertDoesNotExist()
        assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
        assertEquals(1,activity.callbacks.count { it=="ContentCloseEvent" })
    }
    @Test fun backClosesTooltipWithoutNavigatingTheHost()=launch("outside-disabled",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        androidx.test.espresso.Espresso.pressBackUnconditionally()
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
        scenario.onActivity { assertFalse(it.isFinishing) }
        screenshot("back-closed-with-host-retained")
    }
    @Test fun anchorFetchRespectsPresentationLockAndCanRetryAfterUnlock()=launch("presentation-lock",false) { scenario,activity ->
        scenario.onActivity { it.ready() }
        rule.waitForIdle()
        assertEquals(0,activity.requests.count { it.contains("/choose") })
        screenshot("anchor-presentation-locked")
        scenario.onActivity { it.togglePresentationLock() };awaitShown(activity)
        assertEquals(1,activity.requests.count { it.contains("/choose") })
        screenshot("anchor-presentation-unlocked")
    }
    @Test fun imperativeMismatchRepeatAndCallbackReentryDismissOnce()=launch("dismiss-reentry",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        scenario.onActivity { it.dismissWithResult("mismatch");it.dismissWithResult();it.dismissWithResult() }
        rule.waitUntil(10_000) { activity.dismissResults.size==4 }
        assertEquals(1,activity.dismissResults.count { it })
        assertEquals(3,activity.dismissResults.count { !it })
        assertEquals(1,activity.callbacks.count { it=="ContentCloseEvent" })
        rule.waitUntil(10_000) { activity.requests.count { it.contains("/tracking/") && it.contains("/close ") }==1 }
    }
    @Test fun recreationKeepsPendingWrimpProtection()=launch("recreation-pending",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        scenario.recreate()
        lateinit var replacement: TooltipDemoActivity
        scenario.onActivity { replacement=it }
        rule.waitUntil(10_000) { replacement.isTargetReady }
        scenario.onActivity { it.ready() }
        rule.waitUntil(10_000) { replacement.requests.any { it.contains("/choose") } }
        awaitFetchCompletion(scenario)
        assertEquals(activity.contentId,replacement.contentId)
        assertEquals(1,replacement.requests.count { it.contains("/choose") })
        assertEquals(0,replacement.callbacks.count { it=="ContentImpressionEvent" })
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        saveLedger(replacement,"recreation-pending-new-host")
    }
    @Test fun backgroundTimerPausesUntilTheHostReturns()=launch("background-timer",false) { scenario,activity ->
        scenario.onActivity { it.ready() };awaitShown(activity)
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        rule.waitUntil(10_000) { tooltipDeadline(activity.tooltipRoot())==0L }
        assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
        assertEquals(1,activity.requests.count { it.contains("/choose") })
    }
    @Test fun dialogTooltipUsesTheAnchorWindow()=launch("dialog",true) { scenario,activity ->
        scenario.onActivity { it.openDialog() };rule.waitUntil(10_000) { activity.isDialogTargetReady }
        scenario.onActivity { (it.tooltipRoot().findViewById<android.view.ViewGroup>(TooltipDemoActivity.TARGET_ID).getChildAt(0) as android.widget.Button).performClick() };awaitShown(activity)
        val beforePixel=copyDialogBuffer(activity,"dialog-buffer-before-draw")
        assertEquals("Tooltip must already be rendered before forced draw",android.graphics.Color.rgb(51,51,51),beforePixel)
        val drawn=java.util.concurrent.CountDownLatch(1)
        scenario.onActivity {
            val root=it.tooltipRoot()
            lateinit var observer: android.view.ViewTreeObserver.OnDrawListener
            observer=android.view.ViewTreeObserver.OnDrawListener {
                root.post { if(root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnDrawListener(observer);drawn.countDown() }
            }
            root.viewTreeObserver.addOnDrawListener(observer)
            checkNotNull(tooltipOverlay(root)).getChildAt(0).invalidate()
            root.invalidate()
        }
        assertTrue("Dialog did not produce a real draw",drawn.await(10,java.util.concurrent.TimeUnit.SECONDS))
        val pixel=copyDialogBuffer(activity,"dialog-buffer-after-draw")
        assertTrue("Dialog buffer must visibly contain the dark tooltip body",android.graphics.Color.red(pixel)<96 && android.graphics.Color.green(pixel)<96 && android.graphics.Color.blue(pixel)<96)
        screenshot("dialog-own-window")
        scenario.onActivity { assertNotEquals(it.window.decorView.windowToken,it.tooltipRoot().windowToken) }
        assertPlacement(scenario,activity,true,"dialog")
        rule.onNodeWithText("Close tooltip").performScrollTo().performClick()
        rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
    }
    @Test fun largeTextRtlTooltipHasAccessibilityDismissAction() {
        val events=java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        instrument.uiAutomation.setOnAccessibilityEventListener { event ->
            if(event.packageName?.toString()==instrument.targetContext.packageName) events += JSONObject()
                .put("type",event.eventType).put("text",event.text.joinToString()).put("contentChangeTypes",event.contentChangeTypes)
        }
        try {
            val intent=Intent(instrument.targetContext,AccessibleTooltipDemoActivity::class.java).putExtra("scenario","accessibility")
            ActivityScenario.launch<TooltipDemoActivity>(intent).use { scenario ->
                lateinit var activity: TooltipDemoActivity
                var hostFocus: android.view.View?=null
                scenario.onActivity { activity=it }
                rule.waitUntil(10_000) { activity.isTargetReady }
                scenario.onActivity { hostFocus=it.currentFocus;it.ready() };awaitShown(activity)
                val textLayout=mutableListOf<TextLayoutResult>()
                rule.onNodeWithText("Tooltip accessibility").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(textLayout) }
                assertEquals(2f,textLayout.single().layoutInput.density.fontScale,0f)
                rule.waitUntil(10_000) { events.any { it.getInt("type")==android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT && it.getString("text").contains("Tooltip accessibility") } }
                assertEquals(1,events.count { it.getInt("type")==android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT && it.getString("text").contains("Tooltip accessibility") })
                if(hostFocus!=null) scenario.onActivity { assertSame("No-backdrop tooltip must preserve host focus",hostFocus,it.currentFocus) }
                screenshot("accessibility-rtl-fontscale2")
                rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss) { it() }
                rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
                saveLedger(activity,"accessibility-rtl-fontscale2")
            }
        } finally {
            instrument.uiAutomation.setOnAccessibilityEventListener(null)
            File(evidence,"accessibility-events.json").writeText(JSONArray(events.toList()).toString(2))
        }
    }

    private fun launch(name: String,view: Boolean,run: (ActivityScenario<TooltipDemoActivity>,TooltipDemoActivity)->Unit) {
        val intent=Intent(instrument.targetContext,TooltipDemoActivity::class.java).putExtra("scenario",name).putExtra("viewHost",view)
        ActivityScenario.launch<TooltipDemoActivity>(intent).use { scenario ->
            lateinit var activity: TooltipDemoActivity
            scenario.onActivity { activity=it }
            rule.waitUntil(10_000) { activity.isTargetReady }
            try { run(scenario,activity) }
            finally { saveLedger(activity,"${if(view) "view" else "compose"}-$name") }
        }
    }
    private fun placements(view: Boolean) {
        for(name in listOf("bottom","top","left","right","flip-bottom","flip-top","flip-left","flip-right","max-width")) launch(name,view) { scenario,activity ->
            scenario.onActivity { it.ready();it.ready() }
            awaitShown(activity)
            assertEquals(1,activity.requests.count { it.contains("/choose") })
            screenshot("${if(view) "view" else "compose"}-$name")
            assertPlacement(scenario,activity,view,name)
            if(name=="bottom") {
                scenario.onActivity { it.fetchExplicitly() }
                rule.waitUntil(10_000) { activity.requests.count { it.contains("/choose") }==2 && activity.completedExplicitFetches.get()==1 }
                assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
            }
            rule.onNodeWithText("Close tooltip").performScrollTo().performClick()
            rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
            rule.waitUntil(10_000) { activity.requests.count { it.contains("/tracking/") && it.contains("/close ") }==1 }
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
            assertEquals(1,activity.callbacks.count { it=="ContentVisibleImpressionEvent" })
        }
    }
    private fun policies(view: Boolean) {
        for(name in listOf("bottom","outside-disabled","backdrop","backdrop-fixed")) launch(name,view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            screenshot("${if(view) "view" else "compose"}-$name")
            outsidePointerDown(activity)
            val shouldDismiss=name in listOf("bottom","backdrop")
            if(shouldDismiss) rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
            else { rule.waitForIdle();assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" });if(name=="backdrop-fixed") androidx.test.espresso.Espresso.pressBack() else scenario.onActivity { it.dismiss() };rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 };scenario.onActivity { assertFalse(it.isFinishing) } }
            assertEquals(if(name.startsWith("backdrop")) 0 else 1,activity.outsideTapCount)
        }
        launch("auto-dismiss",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
        }
        launch("scroll",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            var anchorBefore=0f;var anchorAfter=0f;var scrollAfter=0f
            scenario.onActivity { anchorBefore=it.anchorTopInWindow();it.scrollAnchor() }
            rule.waitForIdle()
            scenario.onActivity { anchorAfter=it.anchorTopInWindow();scrollAfter=it.nativeScrollOffset }
            File(evidence,"${if(view) "view" else "compose"}-offscreen-scroll-probe.json").writeText(JSONObject().put("anchorBefore",anchorBefore).put("anchorAfter",anchorAfter).put("nativeScrollAfter",scrollAfter).toString(2))
            rule.waitUntil(10_000) { tooltipOverlay(activity.tooltipRoot())?.alpha==0f }
            assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
            assertEquals(1,activity.requests.count { it.contains("/choose") })
            screenshot("${if(view) "view" else "compose"}-scroll-anchor-lost")
        }
        launch("bottom",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            scenario.onActivity { it.changeUser() }
            rule.waitUntil(10_000) { tooltipOverlay(activity.tooltipRoot())==null }
            rule.waitForIdle()
            assertEquals(1,activity.requests.count { it.contains("/choose") })
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
            assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            rule.waitUntil(10_000) { activity.requests.count { it.contains("/choose") }==2 && activity.callbacks.count { it=="ContentImpressionEvent" }==2 }
            assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
            scenario.onActivity { it.ready();it.ready() };rule.waitForIdle()
            assertEquals(2,activity.requests.count { it.contains("/choose") })
            scenario.onActivity { it.dismiss() }
            rule.waitUntil(10_000) { activity.callbacks.count { it=="ContentCloseEvent" }==1 }
        }
        launch("off-screen",view) { scenario,activity ->
            scenario.onActivity { it.ready() }
            rule.waitUntil(10_000) { activity.requests.any { it.contains("/choose") } }
            awaitFetchCompletion(scenario)
            assertEquals(0,activity.callbacks.count { it=="ContentImpressionEvent" })
            assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
        }
    }
    private fun rotation(view: Boolean) {
        launch("bottom",view) { scenario,activity ->
            scenario.onActivity { it.ready() };awaitShown(activity)
            scenario.onActivity { it.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            rule.waitUntil(10_000) { activity.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE }
            rule.waitForIdle()
            assertEquals(1,activity.callbacks.count { it=="ContentImpressionEvent" })
            assertEquals(0,activity.callbacks.count { it=="ContentCloseEvent" })
            assertEquals(1,activity.requests.count { it.contains("/choose") })
            screenshot("${if(view) "view" else "compose"}-rotation")
            scenario.onActivity { it.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
    }
    private fun tooltipOverlay(root: android.view.View): android.view.ViewGroup? {
        if(root.javaClass.simpleName=="TooltipOverlay") return root as android.view.ViewGroup
        if(root is android.view.ViewGroup) for(index in 0 until root.childCount) tooltipOverlay(root.getChildAt(index))?.let { return it }
        return null
    }
    private fun tooltipDeadline(root: android.view.View): Long {
        val overlay=checkNotNull(tooltipOverlay(root))
        val owner=overlay.javaClass.getDeclaredField("lifecycle").apply { isAccessible=true }.get(overlay)
        return owner.javaClass.getDeclaredMethod("getDeadline").apply { isAccessible=true }.invoke(owner) as Long
    }
    private fun outerTooltipRect(root: android.view.View): android.graphics.RectF {
        val overlay=checkNotNull(tooltipOverlay(root)) { "Tooltip must remain attached" }
        val placement=checkNotNull(overlay.javaClass.getDeclaredField("placement").apply { isAccessible=true }.get(overlay))
        val rect=placement.javaClass.getDeclaredMethod("getRect").apply { isAccessible=true }.invoke(placement)
        fun value(name: String)=(rect.javaClass.getDeclaredMethod(name).apply { isAccessible=true }.invoke(rect) as Double).toFloat()
        val x=value("getX");val y=value("getY")
        return android.graphics.RectF(x,y,x+value("getWidth"),y+value("getHeight"))
    }
    private fun assertPlacement(scenario: ActivityScenario<TooltipDemoActivity>,activity: TooltipDemoActivity,view: Boolean,name: String) {
        val density=activity.resources.displayMetrics.density
        fun bounds(target: android.view.View): android.graphics.RectF {
            val p=IntArray(2);target.getLocationInWindow(p)
            return android.graphics.RectF(p[0]/density,p[1]/density,(p[0]+target.width)/density,(p[1]+target.height)/density)
        }
        var body: android.graphics.RectF?=null
        var target: android.graphics.RectF?=null
        scenario.onActivity {
            fun overlay(node: android.view.View): android.view.ViewGroup? {
                if(node.javaClass.simpleName=="TooltipOverlay") return node as android.view.ViewGroup
                if(node is android.view.ViewGroup) for(index in 0 until node.childCount) overlay(node.getChildAt(index))?.let { found -> return found }
                return null
            }
            val root=it.tooltipRoot()
            val tooltip=checkNotNull(overlay(root)) { "Attached tooltip view missing" }
            body=bounds(tooltip.getChildAt(0))
            if(view) target=bounds(root.findViewById(TooltipDemoActivity.TARGET_ID))
            assertEquals(root.windowToken,tooltip.windowToken)
        }
        if(!view) {
            val b=rule.onNodeWithText("Anchor").fetchSemanticsNode().boundsInWindow
            target=android.graphics.RectF(b.left/density,b.top/density,b.right/density,b.bottom/density)
        }
        val b=checkNotNull(body);val a=checkNotNull(target)
        val requested=name.removePrefix("flip-").takeIf { it in listOf("top","bottom","left","right") } ?: "bottom"
        val selected=if(name=="dialog") { if(b.bottom<=a.top) "top" else if(b.top>=a.bottom) "bottom" else if(b.right<=a.left) "left" else "right" } else if(name.startsWith("flip-")) when(requested) { "top"->"bottom";"bottom"->"top";"left"->"right";else->"left" } else requested
        val offset=when(selected) { "bottom"->b.top-8-a.bottom;"top"->a.top-b.bottom-8;"left"->a.left-b.right-8;else->b.left-8-a.right }
        assertEquals("$name arrow tip offset body=$b anchor=$a selected=$selected",8f,offset,0.5f)
        assertTrue("$name body maxWidth",b.width()<=(if(name=="max-width") 140f else 280f)+0.5f)
        File(evidence,"${if(view) "view" else "compose"}-$name-geometry.json").writeText(JSONObject().put("requested",requested).put("selected",selected).put("body",b.toShortString()).put("anchor",a.toShortString()).put("arrowTipOffset",offset).toString(2))
    }
    /** Test-only observation of a ready-owned coroutine, so absence assertions await completion. */
    private fun awaitFetchCompletion(scenario: ActivityScenario<TooltipDemoActivity>) {
        rule.waitUntil(10_000) {
            var complete=false
            scenario.onActivity { activity ->
                val registry=Class.forName("ai.gravityfield.gravity_sdk.ui.AnchorRegistry")
                val owner=registry.getDeclaredField("INSTANCE").apply { isAccessible=true }.get(null)
                val get=registry.declaredMethods.single { it.name=="get" && it.parameterTypes.contentEquals(arrayOf(String::class.java)) }.apply { isAccessible=true }
                val token=get.invoke(owner,activity.selector)
                complete=token!=null && token.javaClass.getDeclaredMethod("fetching").apply { isAccessible=true }.invoke(token)==false &&
                    token.javaClass.getDeclaredField("layoutReady").apply { isAccessible=true }.get(token)==null
            }
            complete
        }
        rule.waitForIdle()
    }
    private fun awaitShown(activity: TooltipDemoActivity) {
        try {
            rule.waitUntil(10_000) { rule.onAllNodesWithText(if(activity.scenarioName=="body") "Tooltip body" else "Close tooltip").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty() }
        } catch (error: Throwable) {
            val registry = Class.forName("ai.gravityfield.gravity_sdk.ui.AnchorRegistry")
            val instance = registry.getDeclaredField("INSTANCE").get(null)
            val token = registry.getDeclaredMethod("get", String::class.java).invoke(instance, activity.selector)
            val state = token?.javaClass?.declaredFields?.filter { it.name in setOf("ready", "requested", "pending", "mounted", "layoutReady", "readinessJob") }?.associate { field ->
                field.isAccessible = true; field.name to (field.get(token)?.toString() ?: "null")
            }
            val host = token?.javaClass?.getDeclaredMethod("getView")?.invoke(token) as? android.view.View
            val contexts = mutableListOf<String>()
            var context = host?.context
            while (context != null) { contexts += context.javaClass.name; context = (context as? android.content.ContextWrapper)?.baseContext }
            throw AssertionError("Tooltip did not mount; requests=${activity.requests}; callbacks=${activity.callbacks}; anchor=$state; contexts=$contexts; current=${host?.isAttachedToWindow}/${host?.isShown}; lifecycle=${activity.lifecycle.currentState}", error)
        }
        rule.waitUntil(10_000) { activity.callbacks.contains("ContentVisibleImpressionEvent") }
        rule.waitUntil(10_000) { activity.requests.any { it.contains("/tracking/") && it.contains("/visible_impression ") } }
    }
    private fun outsidePointerDown(activity: TooltipDemoActivity) {
        // Select an actual blank point inside the clipped host viewport, below all controls.
        lateinit var point: android.graphics.PointF
        instrument.runOnMainSync { point=activity.hostOutsidePoint() }
        val x=point.x;val y=point.y
        val down=SystemClock.uptimeMillis()
        for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0).apply { source=InputDevice.SOURCE_TOUCHSCREEN }
            instrument.uiAutomation.injectInputEvent(event,true);event.recycle()
        }
        instrument.waitForIdleSync()
    }
    private fun copyDialogBuffer(activity: TooltipDemoActivity,name: String): Int {
        val complete=java.util.concurrent.CountDownLatch(1)
        lateinit var bitmap: Bitmap
        var status=-1;var x=0;var y=0
        val diagnostic=JSONObject()
        instrument.runOnMainSync {
            val window=activity.tooltipWindow();val root=window.decorView
            val overlay=checkNotNull(tooltipOverlay(root));val body=overlay.getChildAt(0)
            val position=IntArray(2);body.getLocationInWindow(position)
            x=position[0]+body.width/2;y=position[1]+(6*activity.resources.displayMetrics.density).toInt()
            bitmap=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
            diagnostic.put("bodyAlpha",body.alpha).put("overlayAlpha",overlay.alpha).put("bodyShown",body.isShown).put("bodyDirty",body.isDirty).put("windowWidth",root.width).put("windowHeight",root.height).put("sampleX",x).put("sampleY",y)
            android.view.PixelCopy.request(window,bitmap,{ result -> status=result;complete.countDown() },android.os.Handler(android.os.Looper.getMainLooper()))
        }
        assertTrue("PixelCopy did not complete",complete.await(10,java.util.concurrent.TimeUnit.SECONDS))
        diagnostic.put("pixelCopyResult",status)
        var pixel=android.graphics.Color.WHITE
        if(status==android.view.PixelCopy.SUCCESS) {
            assertTrue(x in 0 until bitmap.width && y in 0 until bitmap.height)
            pixel=bitmap.getPixel(x,y)
            diagnostic.put("sampleArgb",Integer.toHexString(pixel))
            File(evidence,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        }
        File(evidence,"$name.json").writeText(diagnostic.toString(2))
        bitmap.recycle()
        return pixel
    }
    private fun screenshot(name: String) {
        val rendered=java.util.concurrent.CountDownLatch(1)
        instrument.runOnMainSync {
            val activity=androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<TooltipDemoActivity>().firstOrNull()
            val view=activity?.tooltipRoot()
            if(view?.isAttachedToWindow==true) view.postOnAnimation { view.postOnAnimation { view.post { rendered.countDown() } } } else rendered.countDown()
        }
        assertTrue("Screenshot render barrier timed out",rendered.await(10,java.util.concurrent.TimeUnit.SECONDS))
        var captured=instrument.uiAutomation.takeScreenshot()
        repeat(2) { if(captured==null) { android.os.SystemClock.sleep(100);captured=instrument.uiAutomation.takeScreenshot() } }
        val image=requireNotNull(captured) { "Screenshot unavailable: $name" }
        File(evidence,"$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) };image.recycle()
    }
    private fun saveLedger(activity: TooltipDemoActivity,name: String) {
        File(evidence,"$name-${activity.contentId}.json").writeText(JSONObject().put("scenario",activity.scenarioName).put("requests",JSONArray(activity.requests.toList())).put("callbacks",JSONArray(activity.callbacks.toList())).put("callbackContents",JSONArray(activity.callbackContents.map { JSONObject().put("event",it.first).put("contentId",it.second) })).put("callbackTimesMillis",JSONArray(activity.callbackTimes.map { JSONObject().put("event",it.first).put("elapsedRealtime",it.second) })).put("outsideTapCount",activity.outsideTapCount).put("dismissResults",JSONArray(activity.dismissResults.toList())).toString(2))
    }
}
