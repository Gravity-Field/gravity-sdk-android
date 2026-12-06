package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.ui.FormWindowPolicy
import org.junit.Assert.*
import org.junit.Test

class FormWindowVisibleFrameTest {
    @Test fun fullscreenDialogWithVisibleButZeroImeHeightUsesTheRealViewport() = assertEquals(1454,FormWindowPolicy.visibleHeight(true,0,1517,63))
    @Test fun normalImeInsetsKeepTheirExistingPaddingWithoutAnotherCap() = assertNull(FormWindowPolicy.visibleHeight(true,883,1517,63))
    @Test fun hiddenImeDoesNotConstrainTheShowing() = assertNull(FormWindowPolicy.visibleHeight(false,0,2337,63))
    @Test fun anOffsetModalUsesItsOwnScreenOrigin() = assertEquals(517,FormWindowPolicy.visibleHeight(true,0,1517,1000))
    @Test fun aCompletelyCoveredViewHasAnEmptyViewport() = assertEquals(0,FormWindowPolicy.visibleHeight(true,0,1517,1600))
    @Test fun negativeScreenOriginRetainsTheAvailablePart() = assertEquals(1597,FormWindowPolicy.visibleHeight(true,0,1517,-80))
}
