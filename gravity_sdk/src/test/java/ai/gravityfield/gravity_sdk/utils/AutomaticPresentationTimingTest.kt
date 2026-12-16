package ai.gravityfield.gravity_sdk.utils

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutomaticPresentationTimingTest {
    @Test fun driftingSleepsWaitOnlyUntilTheAbsoluteMonotonicDeadline() = runBlocking {
        var clock = 0L
        val sleeps = mutableListOf<Long>()
        assertTrue(awaitAutomaticPresentationDelay(120, sleep = {
            sleeps += it
            clock += it + 5
        }, now = { clock }, isEligible = { true }))
        assertEquals(listOf(50L, 50L, 10L), sleeps)
        assertEquals(125L, clock)
    }

    @Test fun ageBoundaryIncludesOnlyNonnegativeDelayAndDoesNotOverflow() {
        assertTrue(isAutomaticContentFresh(1_000, 1_200, 100, 100))
        assertFalse(isAutomaticContentFresh(1_000, 1_201, 100, 100))
        assertFalse(isAutomaticContentFresh(1_000, 1_101, 100, -100))
        assertTrue(isAutomaticContentFresh(1_000, Long.MAX_VALUE, Long.MAX_VALUE, Int.MAX_VALUE.toLong()))
        assertFalse(isAutomaticContentFresh(1_000, 1_001, 0, 0))
    }
    @Test fun invalidationIsObservedAtTheNextSliceWithoutWaitingForTheRest() = runBlocking {
        val sleeps = mutableListOf<Long>()
        var valid = true
        assertFalse(awaitAutomaticPresentationDelay(Int.MAX_VALUE.toLong(), sleep = {
            sleeps += it; valid = false
        }, isEligible = { valid }))
        assertEquals(listOf(50L), sleeps)
    }
    @Test fun slicesPreserveTheFullDelayAndCheckEligibilityAfterTheLastSleep() = runBlocking {
        val sleeps = mutableListOf<Long>()
        var clock = 0L
        assertTrue(awaitAutomaticPresentationDelay(250, sleep = { sleeps += it; clock += it }, now = { clock }, isEligible = { true }))
        assertEquals(listOf(50L, 50L, 50L, 50L, 50L), sleeps)
        assertFalse(awaitAutomaticPresentationDelay(0, isEligible = { false }))
        assertTrue(awaitAutomaticPresentationDelay(-1, isEligible = { true }))
    }
}
