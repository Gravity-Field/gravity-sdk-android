package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCache
import ai.gravityfield.gravity_sdk.network.ContentResponse
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InlineXmlRecreationProviderTest {
    private fun key(index: Int = 0, list: Boolean = false) = InlineXmlSelection(list,
        InlineRecreationSelection("slot", PageContext(ContextType.OTHER, emptyList(), "/$index"), listOf(RtRule("filter", emptyList(), id = index))))
    private fun load(token: String, key: InlineXmlSelection = key(), id: Int = View.NO_ID) = InlineXmlLoad(token, key,
        InlineRecreationEntry(key.selection, 1).also { it.record(ContentResponse(null, emptyList()), 1); it.claimImpression() }, id)
    private fun restore(model: InlineXmlRecreationModel, old: InlineXmlRecreationProvider) =
        InlineXmlRecreationProvider(model, old.saveState().getStringArrayList("loads").orEmpty())
    private fun inventory(key: InlineXmlSelection = key(), count: Int = 1) = List(count) { InlineXmlPlacement(key, View.NO_ID) }
    private fun recover(provider: InlineXmlRecreationProvider, key: InlineXmlSelection = key(), count: Int = 1) =
        provider.recover(key, 1, View.NO_ID) { inventory(key, count) }

    @Test fun differentSelectionsSurviveReorderingRemovalAndAddition() {
        val model = InlineXmlRecreationModel()
        val first = InlineXmlRecreationProvider(model, emptyList())
        val a = load("a", key(0)); val b = load("b", key(1))
        first.record(a); first.record(b)
        val second = restore(model, first)
        val restoredB = recover(second, key(1))!!
        assertSame(b.entry, restoredB); assertFalse(restoredB.claimImpression())
        second.record(b.copy(token = "new-b"))
        assertNull(second.recover(key(2), 1, View.NO_ID) { error("No restored selection needs a walk") })
        second.saveState()
        assertEquals(setOf("new-b"), model.loads.keys)
    }

    @Test fun identicalCohortUsesEveryRetainedLoadExactlyOnce() {
        val model = InlineXmlRecreationModel()
        val first = InlineXmlRecreationProvider(model, emptyList())
        val a = load("a"); val b = load("b")
        first.record(a); first.record(b)
        val second = restore(model, first)
        val entries = listOf(recover(second, count = 2)!!, recover(second, count = 2)!!)
        assertEquals(setOf(a.entry, b.entry), entries.toSet())
        entries.forEach { assertFalse(it.claimImpression()) }
        assertNull(second.recover(key(), 1, View.NO_ID) { error("An exhausted pool cannot affect navigation") })
    }

    @Test fun anonymousLoadSurvivesAnEqualNeighbourWithANeverSavedUniqueId() {
        for (list in listOf(false, true)) {
            val model = InlineXmlRecreationModel()
            val selection = key(list = list)
            val retained = load("anonymous", selection)
            val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(retained) }
            val second = restore(model, first)
            assertNull(second.recover(selection, 1, 8001) { error("A never-saved ID cannot take the retained load") })
            assertSame(retained.entry, second.recover(selection, 1, View.NO_ID) {
                listOf(InlineXmlPlacement(selection, View.NO_ID), InlineXmlPlacement(selection, 8001))
            })
            assertFalse(retained.entry.claimImpression())
        }
    }

    @Test fun changedOrIncompletelyMountedCohortDropsBackupAndKeepsSdkCacheClaims() {
        for (count in listOf(0, 1, 3)) {
            val model = InlineXmlRecreationModel()
            val first = InlineXmlRecreationProvider(model, emptyList())
            first.record(load("a")); first.record(load("b"))
            val second = restore(model, first)
            assertNull(recover(second, count = count))
            assertTrue(model.loads.isEmpty())
            val entry = resolveInlineXmlEntry(InlineRecreationCache(), "new", key(), 1) {
                second.recover(key(), 1, View.NO_ID) { error("Dropped cohorts must not be matched again") }
            }
            val cached = InlineViewCache(ContentResponse(null, emptyList()))
            assertTrue(cached.singleVisibility.claimOrdinaryImpression())
            entry.record(cached.content, 1, cached.singleVisibility)
            assertFalse("A normal SDK cache hit retains its existing claims", entry.claimImpression())
            assertSame(cached.singleVisibility.productAnalytics("single"), entry.productAnalytics)
        }
    }

    @Test fun initialFrameExpiresUnusedBackupBeforeOrdinaryNavigation() {
        val model = InlineXmlRecreationModel()
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(load("old")) }
        val second = restore(model, first)
        second.finishRestoration()
        assertTrue(model.loads.isEmpty())
        repeat(3) { assertNull(second.recover(key(), 1, View.NO_ID) { error("No late matching") }) }
    }

    @Test fun primaryTokenAvoidsInventoryEvenWhenEqualNeighboursChange() {
        val model = InlineXmlRecreationModel()
        val first = InlineXmlRecreationProvider(model, emptyList())
        val a = load("a", id = 8001); val b = load("b", id = 8002)
        first.record(a); first.record(b)
        val second = restore(model, first)
        val cache = InlineRecreationCache().also { it.adopt(a.token, a.entry) }
        val entry = resolveInlineXmlEntry(cache, "a", key(), 1) { error("A primary token needs no backup lookup or window inventory") }
        assertSame(a.entry, entry)
    }

    @Test fun uniqueIdRecoveryPrecedesCohortSizeAndDuplicateIdsAreNotIdentity() {
        val model = InlineXmlRecreationModel()
        val first = InlineXmlRecreationProvider(model, emptyList())
        val a = load("a", id = 8001); val b = load("b", id = 8002)
        first.record(a); first.record(b)
        val second = restore(model, first)
        assertSame(a.entry, second.recover(key(), 1, 8001) { listOf(InlineXmlPlacement(key(), 8001)) })
        val duplicateModel = InlineXmlRecreationModel()
        val duplicateFirst = InlineXmlRecreationProvider(duplicateModel, emptyList())
        duplicateFirst.record(a); duplicateFirst.record(b.copy(viewId = 8001))
        val duplicate = restore(duplicateModel, duplicateFirst)
        assertNull(duplicate.recover(key(), 1, 8001) { listOf(InlineXmlPlacement(key(), 8001)) })
    }

    @Test fun formerlySharedIdWithDifferentMissingNeighbourUsesAnonymousSelection() {
        for (list in listOf(false, true)) {
            val model = InlineXmlRecreationModel()
            val first = InlineXmlRecreationProvider(model, emptyList())
            val a = load("a", key(0, list), 8001); val b = load("b", key(1, list), 8001)
            first.record(a); first.record(b)
            val second = restore(model, first)
            assertSame(b.entry, second.recover(b.key, 1, 8001) { listOf(InlineXmlPlacement(b.key, 8001)) })
            assertFalse(b.entry.claimImpression())
        }
    }

    @Test fun idSharedWithAnotherViewIsMatchedOnlyBySelection() {
        val model = InlineXmlRecreationModel()
        val a = load("a", id = 8001)
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(a) }
        val second = restore(model, first)
        assertSame(a.entry, second.recover(key(), 1, 8001) {
            listOf(InlineXmlPlacement(key(), 8001), InlineXmlPlacement(null, 8001))
        })
    }

    @Test fun aValidPrimaryTokenAlwaysKeepsTheApprovedBasePath() {
        val model = InlineXmlRecreationModel()
        val outgoing = load("old", id = 8001); val current = load("current", id = 8001)
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(current) }
        val second = restore(model, first)
        val cache = InlineRecreationCache().also { it.adopt("old", outgoing.entry) }
        val restored = resolveInlineXmlEntry(cache, "old", key(), 1) { error("An existing token is primary") }
        assertSame(outgoing.entry, restored)
        assertFalse(restored.claimImpression())
    }

    @Test fun tokenReusedByAnotherSelectionDoesNotDiscardItsNeighboursBackup() {
        val model = InlineXmlRecreationModel()
        val a = load("a", key(0)); val b = load("b", key(1))
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(a); it.record(b) }
        val second = restore(model, first)
        assertSame(b.entry, recover(second, key(1)))
        second.record(b.copy(token = "a"))
        assertSame(a.entry, recover(second, key(0)))
    }

    @Test fun discardingOldBackupCannotRemoveAReusedTokensCurrentLoad() {
        val model = InlineXmlRecreationModel()
        val a = load("a", key(0)); val b = load("b", key(1))
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(a); it.record(b) }
        val second = restore(model, first)
        assertSame(b.entry, recover(second, key(1)))
        val current = b.copy(token = "a")
        second.record(current)
        assertNull(recover(second, key(0), 0))
        assertSame(current, model.loads["a"])
    }

    @Test fun detachedLoadsKeepPrimaryTokensThroughTwoRecreationsAndReuseTheirClaims() {
        val cache = InlineRecreationCache()
        val model = InlineXmlRecreationModel()
        val a = load("a", id = 8001)
        cache.adopt(a.token, a.entry)
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(a) }
        first.detach(a, false)
        val empty = restore(model, first)
        val third = restore(model, empty)
        assertTrue(model.loads.isEmpty())
        val restored = resolveInlineXmlEntry(cache, "a", key(), 1) { error("An unconsumed primary token is enough") }
        assertSame(a.entry, restored)
        assertFalse(restored.claimImpression())
        third.record(a)
        assertEquals(listOf("a"), third.saveState().getStringArrayList("loads"))
    }

    @Test fun emptyGenerationExpiresBackupAndProcessDeathLoadsNormally() {
        val model = InlineXmlRecreationModel()
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(load("a")) }
        val empty = restore(model, first)
        val third = restore(model, empty)
        assertTrue(model.loads.isEmpty()); assertNull(recover(third))
        val dead = InlineXmlRecreationProvider(InlineXmlRecreationModel(), listOf("a"))
        assertNull(recover(dead))
    }

    @Test fun selectionKindAndIdentityCannotExchangeBackupLoads() {
        for (changed in listOf(key(1), key(list = true), key().copy(selection = key().selection.copy(selector = "other")),
            key().copy(selection = key().selection.copy(rules = null)))) {
            val model = InlineXmlRecreationModel()
            val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(load("a")) }
            assertNull(restore(model, first).recover(changed, 1, View.NO_ID) { error("No matching selection") })
        }
        val model = InlineXmlRecreationModel()
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(load("a")) }
        assertNull(restore(model, first).recover(key(), 2, View.NO_ID) { inventory() })
    }

    @Test fun newUniqueNeighbourNeedsNoWindowInventory() {
        val model = InlineXmlRecreationModel()
        val first = InlineXmlRecreationProvider(model, emptyList()).also { it.record(load("a", id = 8001)) }
        val second = restore(model, first)
        assertNull(second.recover(key(), 1, 8002) { error("This id has no saved load") })
    }

    @Test fun adoptionMovesTheLostTokenInsteadOfKeepingAliases() {
        val cache = InlineRecreationCache()
        val entry = load("old").entry
        cache.adopt("old", entry)
        repeat(4) { cache.adopt("new", entry) }
        assertNull(cache.find("old", key().selection, 1))
        assertSame(entry, cache.find("new", key().selection, 1))
        assertFalse(entry.claimImpression())
    }

    @Test fun lateDetachCannotRemoveTheNewRebind() {
        val model = InlineXmlRecreationModel()
        val provider = InlineXmlRecreationProvider(model, emptyList())
        val old = load("token"); val current = load("token", key(1))
        provider.record(old); provider.record(current); provider.detach(old, false)
        assertSame(current, model.loads["token"])
        assertEquals(listOf("token"), provider.saveState().getStringArrayList("loads"))
    }
}
