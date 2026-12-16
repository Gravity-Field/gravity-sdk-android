package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.utils.TooltipRect
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AnchorVisibilityFractionTest {
    @Test fun clippedGeometryUsesTheUnclippedAnchorAreaWithoutMeasuringAgain() {
        var measurements = 0
        val anchor = AnchorRegistration("fraction", View(RuntimeEnvironment.getApplication())) {
            measurements++
            TooltipRect(0.0, 0.0, 49.0, 100.0)
        }
        anchor.fullBounds = { TooltipRect(0.0, 0.0, 100.0, 100.0) }
        val measured = anchor.bounds()
        assertEquals(0.49, anchor.visibleFraction(TooltipRect(0.0, 0.0, 200.0, 200.0), measured), 0.0)
        assertEquals(0.25, anchor.visibleFraction(TooltipRect(0.0, 0.0, 25.0, 200.0), measured), 0.0)
        assertEquals(0.0, anchor.visibleFraction(TooltipRect(200.0, 0.0, 100.0, 100.0), measured), 0.0)
        assertEquals(1, measurements)
    }
}
