package ai.gravityfield.gravity_sdk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentationAnalyticsTest {
    @Test fun impressionIsClaimedOncePerPresentation() {
        val analytics = PresentationAnalytics()
        assertTrue(analytics.claimImpression())
        analytics.remounted()
        assertFalse(analytics.claimImpression())
    }

    @Test fun gridProductsSurviveRemount() {
        val analytics = PresentationAnalytics()
        val first = analytics.gridProducts("content").apply { add(ProductImpressionIdentity.SlotId("slot-1")) }
        analytics.remounted()
        assertSame(first, analytics.gridProducts("content"))
        assertEquals(setOf(ProductImpressionIdentity.SlotId("slot-1")), analytics.gridProducts("content"))
        assertTrue(analytics.gridProducts("other").isEmpty())
    }

    @Test fun rowProductsAreScopedToContentAndRetainedAcrossRemounts() {
        val analytics = PresentationAnalytics()
        val first = analytics.rowProducts("content")
        assertTrue(first.add(ProductImpressionIdentity.SlotId("slot-1")))
        assertFalse(first.add(ProductImpressionIdentity.SlotId("slot-1")))
        analytics.remounted()
        assertSame(first, analytics.rowProducts("content"))
        assertFalse(analytics.rowProducts("content").add(ProductImpressionIdentity.SlotId("slot-1")))
        assertTrue(analytics.rowProducts("other-content").add(ProductImpressionIdentity.SlotId("slot-1")))
        assertTrue(first.add(ProductImpressionIdentity.SlotId("unseen-slot")))
    }

    @Test fun gridMissingIdsCannotCollideWithRealIdsOrOtherContents() {
        val analytics = PresentationAnalytics()
        val claims = analytics.gridProducts("first")
        assertTrue(claims.add(ProductImpressionIdentity.Index(0)))
        assertTrue(claims.add(ProductImpressionIdentity.Index(1)))
        assertTrue(claims.add(ProductImpressionIdentity.SlotId("0")))
        analytics.remounted()
        assertFalse(analytics.gridProducts("first").add(ProductImpressionIdentity.Index(0)))
        assertTrue(analytics.gridProducts("second").add(ProductImpressionIdentity.Index(0)))
        assertTrue(PresentationAnalytics().gridProducts("first").add(ProductImpressionIdentity.Index(0)))
    }

    @Test fun missingSlotIdsUseDistinctIndicesAcrossRemounts() {
        val analytics = PresentationAnalytics()
        val products = analytics.rowProducts("content")
        assertTrue(products.add(ProductImpressionIdentity.Index(0)))
        assertTrue(products.add(ProductImpressionIdentity.Index(1)))
        assertTrue(products.add(ProductImpressionIdentity.SlotId("0")))
        analytics.remounted()
        assertFalse(analytics.rowProducts("content").add(ProductImpressionIdentity.Index(0)))
        assertFalse(analytics.rowProducts("content").add(ProductImpressionIdentity.Index(1)))
    }

    @Test fun newShowingAllowsTheSameRowProductAgain() {
        assertTrue(PresentationAnalytics().rowProducts("content").add(ProductImpressionIdentity.SlotId("slot-1")))
        assertTrue(PresentationAnalytics().rowProducts("content").add(ProductImpressionIdentity.SlotId("slot-1")))
    }
}
