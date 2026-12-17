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
        val first = analytics.gridProducts("content").apply { add("slot-1") }
        analytics.remounted()
        assertSame(first, analytics.gridProducts("content"))
        assertEquals(setOf("slot-1"), analytics.gridProducts("content"))
        assertTrue(analytics.gridProducts("other").isEmpty())
    }

    @Test fun rowProductsAreScopedToContentAndRetainedAcrossRemounts() {
        val analytics = PresentationAnalytics()
        val first = analytics.rowProducts("content")
        assertTrue(first.add(RowProductIdentity.SlotId("slot-1")))
        assertFalse(first.add(RowProductIdentity.SlotId("slot-1")))
        analytics.remounted()
        assertSame(first, analytics.rowProducts("content"))
        assertFalse(analytics.rowProducts("content").add(RowProductIdentity.SlotId("slot-1")))
        assertTrue(analytics.rowProducts("other-content").add(RowProductIdentity.SlotId("slot-1")))
        assertTrue(first.add(RowProductIdentity.SlotId("unseen-slot")))
    }

    @Test fun missingSlotIdsUseDistinctIndicesAcrossRemounts() {
        val analytics = PresentationAnalytics()
        val products = analytics.rowProducts("content")
        assertTrue(products.add(RowProductIdentity.Index(0)))
        assertTrue(products.add(RowProductIdentity.Index(1)))
        assertTrue(products.add(RowProductIdentity.SlotId("0")))
        analytics.remounted()
        assertFalse(analytics.rowProducts("content").add(RowProductIdentity.Index(0)))
        assertFalse(analytics.rowProducts("content").add(RowProductIdentity.Index(1)))
    }

    @Test fun newShowingAllowsTheSameRowProductAgain() {
        assertTrue(PresentationAnalytics().rowProducts("content").add(RowProductIdentity.SlotId("slot-1")))
        assertTrue(PresentationAnalytics().rowProducts("content").add(RowProductIdentity.SlotId("slot-1")))
    }
}
