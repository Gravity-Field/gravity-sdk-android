package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import ai.gravityfield.gravity_sdk.utils.TooltipAppearance
import org.junit.Assert.*
import org.junit.Test

class TooltipAppearanceTest {
    @Test fun selectedPolicySharesAttachmentAndFrameOwnership() {
        for (policy in TooltipAppearance.VisibilityPolicy.entries) {
            var impressions = 0; var visible = 0
            val appearance = TooltipAppearance(ModalImpressionSession { visible++; true }, { impressions++ }, policy)
            appearance.sample(true)
            assertEquals(0, visible)
            assertTrue(appearance.attach()); assertFalse(appearance.attach())
            appearance.sample(false)
            assertEquals(0, visible)
            appearance.sample(true)
            assertEquals(1, visible)
            appearance.sample(true); appearance.sample(true)
            assertEquals(1, visible); assertEquals(1, impressions)
        }
    }
    @Test fun defaultRetainsReleasedFormatContractWithoutAnAnchorVisibilityThreshold() {
        var visible = 0
        val appearance = TooltipAppearance(ModalImpressionSession { visible++; true }, {})
        appearance.attach(); appearance.sample(true)
        assertEquals(1, visible)
    }
}
