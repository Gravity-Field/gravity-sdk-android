package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.ContentResponse
import org.junit.Assert.*
import org.junit.Test

class InlineRecreationCacheTest {
    private val page = PageContext(ContextType.OTHER, emptyList(), "/page")
    private fun selection(page: PageContext = this.page, rules: List<RtRule>? = null) = InlineRecreationSelection("slot", page, rules)
    @Test fun aRecreatedTokenKeepsItsResponseAndClaimedImpression() {
        val cache = InlineRecreationCache()
        val entry = cache.entry("token", selection(), 1)
        val response = ContentResponse(null, emptyList())
        entry.record(response, 1)
        assertTrue(entry.claimImpression())
        val restored = cache.entry("token", selection(), 1)
        assertSame(entry, restored)
        assertSame(entry.productAnalytics, restored.productAnalytics)
        assertSame(entry.listImpressions.productAnalytics("first"), restored.listImpressions.productAnalytics("first"))
        assertNotSame(entry.listImpressions.productAnalytics("first"), restored.listImpressions.productAnalytics("second"))
        assertSame(response, restored.snapshot()!!.response)
        assertFalse(restored.claimImpression())
    }
    @Test fun cachedSingleLoadSharesOrdinaryAndProductClaimsAcrossEntries() {
        val cache = InlineRecreationCache()
        val first = cache.entry("first", selection(), 1)
        val second = cache.entry("second", selection(), 1)
        val response = ContentResponse(null, emptyList())
        val load = ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions()
        first.record(response, 1, load)
        assertTrue(first.claimImpression())
        val seen = ProductImpressionIdentity.SlotId("seen")
        first.productAnalytics.gridProducts("root").add(seen)
        first.productAnalytics.rowProducts("root").add(seen)
        second.record(response, 1, load)
        assertFalse("A cached load already counted its ordinary impression", second.claimImpression())
        assertSame(first.productAnalytics, second.productAnalytics)
        assertFalse(second.productAnalytics.gridProducts("root").add(seen))
        assertFalse(second.productAnalytics.rowProducts("root").add(seen))
        val unseen = ProductImpressionIdentity.Index(1)
        assertTrue(second.productAnalytics.gridProducts("root").add(unseen))
        assertTrue(second.productAnalytics.rowProducts("root").add(unseen))
        second.record(response.copy(), 1, ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions())
        assertTrue(second.claimImpression())
        assertTrue(second.productAnalytics.gridProducts("root").add(seen))
        assertTrue(second.productAnalytics.rowProducts("root").add(seen))
    }
    @Test fun cachedSingleLoadWithUnsentOrdinaryImpressionCanStillClaimOnce() {
        val cache = InlineRecreationCache()
        val response = ContentResponse(null, emptyList())
        val load = ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions()
        val first = cache.entry("first", selection(), 1).also { it.record(response, 1, load) }
        val second = cache.entry("second", selection(), 1).also { it.record(response, 1, load) }
        assertTrue(second.claimImpression())
        assertFalse(first.claimImpression())
    }
    @Test fun failedLookupIsNotAnAcceptedEmptyResponse() {
        val entry = InlineRecreationCache().entry("token", selection(), 1)
        entry.record(null, 1)
        assertNull("A failed lookup must be retried on recreation", entry.snapshot())
        assertFalse(entry.claimImpression())
        val empty = ContentResponse(null, emptyList())
        entry.record(empty, 1)
        assertSame("A successful empty answer is retained", empty, entry.snapshot()!!.response)
    }
    @Test fun equalPlacementsHaveIndependentImpressions() {
        val cache = InlineRecreationCache()
        val a = cache.entry("first", selection(), 1)
        val b = cache.entry("second", selection(), 1)
        a.record(ContentResponse(null, emptyList()), 1); b.record(ContentResponse(null, emptyList()), 1)
        assertNotSame(a, b); assertTrue(a.claimImpression()); assertTrue(b.claimImpression())
    }
    @Test fun newAcceptedResponseResetsClaimButRetainingTheSameResponseDoesNot() {
        val entry = InlineRecreationCache().entry("token", selection(), 1)
        val first = ContentResponse(null, emptyList())
        entry.record(first, 1)
        assertTrue(entry.claimImpression())
        entry.record(first, 1)
        assertFalse(entry.claimImpression())
        entry.record(first.copy(), 1)
        assertTrue("A fresh accepted response is a new showing even when its values match", entry.claimImpression())
    }
    @Test fun anOldCompositionCannotClaimTheNewLoadsImpression() {
        val entry = InlineRecreationCache().entry("token", selection(), 1)
        val response = ContentResponse(null, emptyList())
        entry.record(response, 1)
        val previous = entry.impressionKey
        entry.record(response.copy(), 2)
        assertFalse(entry.claimImpression(previous))
        assertTrue(entry.claimImpression(entry.impressionKey))
        assertFalse(entry.claimImpression(entry.impressionKey))
    }
    @Test fun aChangedSelectionOrIdentityIsANewShowing() {
        val cache = InlineRecreationCache()
        val a = cache.entry("token", selection(), 1).also { it.record(ContentResponse(null, emptyList()), 1); it.claimImpression() }
        val pageChanged = cache.entry("token", selection(page.copy(location = "/other")), 1)
        assertNotSame(a, pageChanged); assertNull(pageChanged.snapshot())
        pageChanged.record(ContentResponse(null, emptyList()), 1)
        val identityChanged = cache.entry("token", selection(page.copy(location = "/other")), 2)
        assertNotSame(pageChanged, identityChanged); assertNull(identityChanged.snapshot())
    }
    @Test fun selectorRulesAndPlaceholderChangesDoNotReuseTheOldShowing() {
        val cache = InlineRecreationCache()
        val original = selection()
        for (changed in listOf(original.copy(selector = "other"), original.copy(rules = listOf(RtRule("filter", emptyList()))), original.copy(placeholderId = "other"))) {
            val old = cache.entry("token", original, 1).also { it.record(ContentResponse(null, emptyList()), 1); it.claimImpression() }
            val fresh = cache.entry("token", changed, 1)
            assertNotSame(old, fresh); assertNull(fresh.snapshot())
        }
    }
    @Test fun lateDisposalCannotRemoveTheNewSelection() {
        val cache = InlineRecreationCache()
        val old = cache.entry("token", selection(), 1)
        val current = cache.entry("token", selection(page.copy(location = "/new")), 1)
        cache.remove("token", old)
        assertSame(current, cache.entry("token", selection(page.copy(location = "/new")), 1))
        cache.remove("token", current)
        assertNotSame(current, cache.entry("token", selection(page.copy(location = "/new")), 1))
    }
    @Test fun visibleClaimSurvivesRecreationAndEquivalentAcceptedResponse() {
        val cache = InlineRecreationCache()
        val entry = cache.entry("token", selection(), 1)
        val response = ContentResponse(null, emptyList())
        entry.record(response, 1)
        val load = entry.singleVisibility
        assertTrue(load.frame("root"))
        assertFalse(load.visible("root", 0.49))
        entry.record(response, 1)
        val restored = cache.entry("token", selection(), 1)
        assertSame(load, restored.singleVisibility)
        assertTrue("An unseen retained showing still counts", restored.singleVisibility.visible("root", 0.5))
        assertFalse(load.visible("root", 1.0))
        entry.record(response, 1)
        assertFalse(entry.singleVisibility.visible("root", 1.0))
        entry.record(response.copy(), 1)
        assertNotSame(load, entry.singleVisibility)
        assertTrue(entry.singleVisibility.frame("root"))
        assertTrue(entry.singleVisibility.visible("root", 1.0))
    }
}
