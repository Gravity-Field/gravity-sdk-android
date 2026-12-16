package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.TooltipSettings
import ai.gravityfield.gravity_sdk.utils.*
import org.junit.Assert.*
import org.junit.Test

class TooltipDecisionsTest {
    @Test fun positioningFallsBackPerFieldWithoutUsingArrowAlignmentForTheBody() {
        val resolved=TooltipDecisionSettings.fromJson(mapOf("tooltipConfig" to mapOf("position" to "top","arrowPosition" to "end","distanceFromAnchor" to 20),
            "positioning" to mapOf("allowFlip" to false)))
        assertEquals("top",resolved.direction)
        assertEquals("center",resolved.alignment)
        assertEquals(20.0,resolved.offset,0.0)
        assertFalse(resolved.allowFlip)
    }
    private val screen = TooltipRect(0.0, 0.0, 400.0, 800.0)
    @Test fun bodyHasSixteenPointMarginsAndArrowTargetsVisibleCentre() {
        val result = requireNotNull(TooltipDecisionGeometry.layout(TooltipRect(0.0,100.0,40.0,40.0),screen,
            TooltipSettings(direction="bottom", alignment="start", arrowAlignment="end"),8.0,false) { w,h -> TooltipSize(w,minOf(h,60.0)) })
        assertEquals(16.0,result.rect.x,0.0)
        assertEquals(280.0,result.rect.width,0.0)
        assertEquals(16.0,result.tipX,0.0)
        assertEquals(148.0,result.rect.y,0.0)
    }
    @Test fun noFlipKeepsPreferredSideAndScrollsWithinItsSpace() {
        val result = requireNotNull(TooltipDecisionGeometry.layout(TooltipRect(180.0,40.0,40.0,40.0),screen,
            TooltipSettings(direction="top",allowFlip=false),8.0,false) { w,h -> TooltipSize(w,minOf(h,200.0)) })
        assertEquals("top",result.direction)
        assertEquals(16.0,result.rect.y,0.0)
        assertEquals(16.0,result.rect.height,0.0)
    }
    @Test fun rtlMirrorsBodyAlignmentButKeepsPhysicalSide() {
        fun place(rtl:Boolean)=requireNotNull(TooltipDecisionGeometry.layout(TooltipRect(150.0,200.0,100.0,40.0),screen,
            TooltipSettings(direction="bottom",alignment="start",maxWidth=120.0),8.0,rtl) { w,h -> TooltipSize(w,minOf(h,40.0)) })
        assertEquals(150.0,place(false).rect.x,0.0)
        assertEquals(130.0,place(true).rect.x,0.0)
        assertEquals("bottom",place(true).direction)
    }
    @Test fun hiddenAnchorResumesWithoutASecondAppearanceAndExpiresSilently() {
        val visibility=TooltipVisibility()
        assertEquals(TooltipVisibility.Change.SHOW,visibility.update(true,0))
        assertEquals(TooltipVisibility.Change.HIDE,visibility.update(false,100))
        assertEquals(TooltipVisibility.Change.SHOW,visibility.update(true,9_999))
        assertEquals(TooltipVisibility.Change.HIDE,visibility.update(false,10_000))
        assertEquals(TooltipVisibility.Change.NONE,visibility.update(false,19_999))
        assertEquals(TooltipVisibility.Change.CLOSE_SILENTLY,visibility.update(false,20_000))
    }
    @Test fun autoDismissTimerCountsOnlyShownTime() {
        var now=0L
        var closes=0
        val timer=TooltipLifecycle(TooltipSettings(autoDismissSeconds=2.0),{now},{},{if(it) closes++})
        timer.attach();now=500;timer.pause()
        now=9_000;assertFalse(timer.checkDeadline());timer.resume()
        now=10_499;assertFalse(timer.checkDeadline())
        now=10_500;assertTrue(timer.checkDeadline());assertEquals(1,closes)
    }
    @Test fun stabilityWaitsTwoFramesAndFallsBackAfterThreeSeconds() {
        val stable=TooltipStability(0)
        val anchor=TooltipRect(10.0,10.0,40.0,40.0)
        assertFalse(stable.ready(anchor,false,0))
        assertFalse(stable.ready(anchor,false,16))
        assertTrue(stable.ready(anchor,false,32))
        val animation=TooltipStability(0)
        assertFalse(animation.ready(anchor,true,0))
        assertFalse(animation.ready(anchor,true,2_999))
        assertTrue(animation.ready(anchor,true,3_000))
    }
}
