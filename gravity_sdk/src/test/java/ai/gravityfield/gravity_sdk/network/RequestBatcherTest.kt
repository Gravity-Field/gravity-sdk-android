package ai.gravityfield.gravity_sdk.network

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RequestBatcherTest {
    @Test fun inlineCompletionsCannotMutateInvalidationOrClearIteration() = runTest {
        for (keys in listOf(listOf("a", "b"), listOf("a", "a"))) {
            for (clear in listOf(false, true)) {
                val batcher = RequestBatcher<String, String>(backgroundScope, { it }, { "g" }) { it }
                val waiters = keys.map { key -> async(Dispatchers.Unconfined) { runCatching { batcher.schedule(key) } } }
                if (clear) batcher.clear() else batcher.invalidate { true }
                waiters.forEach { assertTrue(it.await().isFailure) }
                assertFalse(batcher.isActive)
            }
        }
    }

    @Test fun successfulInlineFanoutCompletesEverySibling() = runTest {
        val batcher = RequestBatcher<String, Any>(backgroundScope, { it }, { "g" }) { items -> items.map { Any() } }
        val waiters = listOf("a", "a", "b").map { key -> async(Dispatchers.Unconfined) { runCatching { batcher.schedule(key) } } }
        advanceTimeBy(10); runCurrent()
        val results = waiters.map { it.await().getOrThrow() }
        assertSame(results[0], results[1]); assertNotSame(results[0], results[2])
    }

    @Test fun obsoleteTimerCannotDrainReplacementTimerPendingWork() = runTest {
        val posts = mutableListOf<List<String>>()
        val batcher = RequestBatcher<String, String>(backgroundScope, { it }, { "g" }) { posts += it; it }
        val a = async { batcher.schedule("a") }
        runCurrent()
        val timer = batcher.javaClass.getDeclaredField("timer").apply { isAccessible = true }
        val obsolete = timer.get(batcher) as Job
        a.cancelAndJoin()
        val b = async { batcher.schedule("b") }
        runCurrent()
        val successor = timer.get(batcher)
        // Force the narrow race at the flush boundary, without relying on wall-clock scheduling.
        kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Unit> { continuation ->
            batcher.javaClass.getDeclaredMethod("flush", Job::class.java, kotlin.coroutines.Continuation::class.java)
                .apply { isAccessible = true }.invoke(batcher, obsolete, continuation)
        }
        assertSame(successor, timer.get(batcher)); assertTrue(posts.isEmpty()); assertFalse(b.isCompleted)
        advanceTimeBy(9); runCurrent(); assertTrue(posts.isEmpty())
        advanceTimeBy(1); runCurrent(); assertEquals("b", b.await())
        assertEquals(listOf(listOf("b")), posts); assertFalse(batcher.isActive)
    }

    @Test fun fixedWindowAndPendingOnlyDedup() = runTest {
        val posts = mutableListOf<List<String>>()
        val batcher = RequestBatcher<String, String>(backgroundScope, { it }, { "group" }) {
            posts += it; it
        }
        val a = async { batcher.schedule("a") }
        runCurrent(); advanceTimeBy(9)
        val b = async { batcher.schedule("b") }
        val duplicate = async { batcher.schedule("a") }
        runCurrent(); assertTrue(posts.isEmpty())
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(listOf("a", "b")), posts)
        assertEquals("a", a.await()); assertEquals("a", duplicate.await()); assertEquals("b", b.await())
        val later = async { batcher.schedule("a") }
        runCurrent(); advanceTimeBy(10); runCurrent(); later.await()
        assertEquals(2, posts.size)
        assertFalse(batcher.isActive)
    }

    @Test fun clearDuringFlushKeepsSnapshotAndReschedulesWithFreshWindow() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val posts = mutableListOf<List<String>>()
        val batcher = RequestBatcher<String, String>(backgroundScope, { it }, { "g" }) {
            posts += it
            if (it == listOf("a")) { entered.complete(Unit); release.await() }
            it
        }
        val a = async { batcher.schedule("a") }
        runCurrent(); advanceTimeBy(10); runCurrent(); entered.await()
        val b = async { runCatching { batcher.schedule("b") } }
        runCurrent(); batcher.clear(); runCurrent()
        assertTrue(b.await().isFailure); assertTrue(batcher.isActive)
        val c = async { batcher.schedule("c") }
        runCurrent(); release.complete(Unit); runCurrent(); a.await()
        advanceTimeBy(9); runCurrent(); assertEquals(1, posts.size)
        advanceTimeBy(1); runCurrent(); c.await()
        assertEquals(listOf(listOf("a"), listOf("c")), posts)
        assertFalse(batcher.isActive); assertEquals(0, batcher.pendingCount)
    }

    @Test fun cancellationRemovesOnlyItsWaiterAndAllCancelledSkipsPost() = runTest {
        val posts = mutableListOf<List<String>>()
        val batcher = RequestBatcher<String, String>(backgroundScope, { it }, { "g" }) { posts += it; it }
        val a = async { batcher.schedule("a") }
        val b = async { batcher.schedule("a") }
        val c = async { batcher.schedule("c") }
        runCurrent(); a.cancelAndJoin(); c.cancelAndJoin()
        advanceTimeBy(10); runCurrent()
        assertEquals("a", b.await()); assertEquals(listOf(listOf("a")), posts)
    }

    @Test fun invalidGroupAndExecutorMismatchFailOnlyTheirGroups() = runTest {
        val batcher = RequestBatcher<String, String>(backgroundScope, { it }, {
            if (it == "invalid") error("bad group")
            if (it == "good") "good" else "bad-count"
        }) { if (it == listOf("good")) it else emptyList() }
        val results = listOf("invalid", "a", "b", "good").map { key ->
            async { runCatching { batcher.schedule(key) } }
        }
        runCurrent(); advanceTimeBy(10); runCurrent()
        assertEquals("bad group", results[0].await().exceptionOrNull()?.message)
        for (i in 1..2) assertEquals("Batch result count mismatch: expected 2, received 0", results[i].await().exceptionOrNull()?.message)
        assertEquals("good", results[3].await().getOrThrow())
        assertFalse(batcher.isActive)
    }

    @Test fun clearBeforeTimerCancelsEverythingAndLeavesNoLiveTimer() = runTest {
        var posts = 0
        val batcher = RequestBatcher<String, String>(backgroundScope, { it }, { "g" }) { posts++; it }
        val a = async { runCatching { batcher.schedule("a") } }
        runCurrent(); advanceTimeBy(5); batcher.clear(); runCurrent()
        assertTrue(a.await().isFailure); assertEquals(0, batcher.pendingCount); assertFalse(batcher.isActive)
        advanceTimeBy(10); runCurrent(); assertEquals(0, posts)
    }

    @Test fun stalePresentationAtFlushDoesNotRemoveIndependentDedupedWaiter() = runTest {
        var current = true
        val posts = mutableListOf<List<Pair<String, Boolean>>>()
        val batcher = RequestBatcher<Pair<String, Boolean>, String>(backgroundScope, { it.first }, { "g" },
            isValid = { !it.second || current }) { requests -> posts += requests; requests.map { it.first } }
        val old = async { runCatching { batcher.schedule("a" to true) } }
        val independent = async { batcher.schedule("a" to false) }
        runCurrent(); current = false
        assertEquals("a", independent.await()); assertTrue(old.await().isFailure)
        assertEquals(listOf(listOf("a" to false)), posts)
    }

    @Test fun invalidationDropsOnlyMatchingWaitersOfSharedEntry() = runTest {
        val batcher = RequestBatcher<Pair<String, Boolean>, String>(backgroundScope, { it.first }, { "g" }) { items -> items.map { it.first } }
        val presentation = async { runCatching { batcher.schedule("a" to true) } }
        val independent = async { batcher.schedule("a" to false) }
        runCurrent(); batcher.invalidate { it.second }; runCurrent()
        assertTrue(presentation.await().isFailure)
        advanceTimeBy(10); runCurrent(); assertEquals("a", independent.await())
    }

    @Test fun cancellingLastInflightWaiterCancelsExecutorAndReleasesNextFlush() = runTest {
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val batcher = RequestBatcher<String, String>(backgroundScope, { it }, { "g" }) {
            if (it == listOf("a")) {
                entered.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
            it
        }
        val a = async { batcher.schedule("a") }
        runCurrent(); advanceTimeBy(10); runCurrent(); entered.await()
        a.cancelAndJoin(); runCurrent(); cancelled.await()
        val b = async { batcher.schedule("b") }
        runCurrent(); advanceTimeBy(10); runCurrent(); assertEquals("b", b.await())
    }
}
