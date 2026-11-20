package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Rows 18 and 19: at most 5 deferred sends per second, and no queue timers in the background. */
class EventOutboxPaceTest {
    @Test fun deferredSendsArePacedAt200Ms() = runBlocking {
        val gaps = mutableListOf<Long>(); var tick = 0L
        val q = EventOutbox(MemoryEventQueueStore((0 until 5).map { queued("e$it") }), { OfflineQueueSettings() }, { ok() },
            now = { 0L }, retryClock = { tick }, sleep = { gaps += it; tick += it })
        q.flush()
        assertEquals(listOf(200L, 200L, 200L, 200L), gaps)
    }

    @Test fun timeSpentOnTheSendCountsTowardThePace() = runBlocking {
        val gaps = mutableListOf<Long>(); var tick = 0L
        // Each send takes 150 ms of the clock: 50 ms are left of the interval; a 300 ms send needs no wait.
        var cost = 150L
        val q = EventOutbox(MemoryEventQueueStore((0 until 3).map { queued("e$it") }), { OfflineQueueSettings() },
            { tick += cost; ok() }, now = { 0L }, retryClock = { tick }, sleep = { gaps += it; tick += it })
        q.flush()
        assertEquals(listOf(50L, 50L), gaps)
        gaps.clear(); cost = 300L
        val slow = EventOutbox(MemoryEventQueueStore((0 until 3).map { queued("s$it") }), { OfflineQueueSettings() },
            { tick += cost; ok() }, now = { 0L }, retryClock = { tick }, sleep = { gaps += it; tick += it })
        slow.flush()
        assertEquals(emptyList<Long>(), gaps)
    }

    @Test fun aClockThatMovedBackWaitsTheIntervalAndNoLonger() = runBlocking {
        val gaps = mutableListOf<Long>(); var tick = 10_000L
        val q = EventOutbox(MemoryEventQueueStore((0 until 2).map { queued("e$it") }), { OfflineQueueSettings() },
            { tick -= 5_000; ok() }, now = { 0L }, retryClock = { tick }, sleep = { gaps += it })
        q.flush()
        assertEquals(listOf(200L), gaps)
    }

    @Test fun onlineEventsAreNotPaced() = runBlocking {
        var slept = 0; var sends = 0
        val q = EventOutbox(MemoryEventQueueStore(), { OfflineQueueSettings() }, { sends++; ok() },
            now = { 1_000L }, retryClock = { 0L }, sleep = { slept++ })
        repeat(3) { q.submit("{\"n\":$it}", 1_000L) }
        assertEquals(3, sends)
        assertEquals(0, slept)
    }

    @Test fun clearDuringThePacingWaitEndsItAndSendsNothingMore() = runBlocking {
        val sleeping = CompletableDeferred<Unit>()
        var sends = 0
        val store = MemoryEventQueueStore((0 until 3).map { queued("e$it") })
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; ok() }, now = { 1_000L }, retryClock = { 0L },
            sleep = { sleeping.complete(Unit); CompletableDeferred<Unit>().await() })
        val flush = async(Dispatchers.Default) { q.flush() }
        withTimeout(5_000) { sleeping.await() }
        q.clear()
        withTimeout(5_000) { flush.await() }
        assertEquals(1, sends)
        assertEquals(0, q.pendingCount())
    }

    @Test fun backgroundDuringThePacingWaitEndsThePass() = runBlocking {
        val sleeping = CompletableDeferred<Unit>()
        var sends = 0
        val store = MemoryEventQueueStore((0 until 3).map { queued("e$it") })
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; ok() }, now = { 1_000L }, retryClock = { 0L },
            sleep = { sleeping.complete(Unit); CompletableDeferred<Unit>().await() })
        val flush = async(Dispatchers.Default) { q.flush() }
        withTimeout(5_000) { sleeping.await() }
        q.setForeground(false)
        withTimeout(5_000) { flush.await() }
        assertEquals(1, sends)
        assertEquals(2, q.pendingCount())
    }

    @Test fun thePacingWaitIsNotAPause() = runBlocking {
        var kindDuringWait: PauseKind? = PauseKind.SERVER
        lateinit var q: EventOutbox
        q = EventOutbox(MemoryEventQueueStore((0 until 2).map { queued("e$it") }), { OfflineQueueSettings() }, { ok() },
            now = { 1_000L }, retryClock = { 0L }, sleep = { kindDuringWait = q.pauseKind() })
        q.flush()
        assertNull(kindDuringWait)
        assertEquals(0, q.pendingCount())
    }

    @Test fun pruneSummaryGoesOutBeforeThePacedPass() = runBlocking {
        val reports = mutableListOf<QueueReport>()
        var reportsAtFirstWait: List<QueueReport>? = null
        val day = 86_400_000L
        val store = MemoryEventQueueStore(listOf(queued("old", createdAt = 0L)) +
            (0 until 3).map { queued("e$it", createdAt = 8 * day) })
        val q = EventOutbox(store, { OfflineQueueSettings() }, { ok() }, now = { 8 * day + 1 },
            onReport = { reports += it }, retryClock = { 0L },
            sleep = { if (reportsAtFirstWait == null) reportsAtFirstWait = reports.toList() })
        q.flush()
        assertEquals(listOf(DropReason.EXPIRED), reportsAtFirstWait.orEmpty().filterIsInstance<QueueReport.Dropped>().map { it.reason })
    }

    @Test fun backgroundStopsTimersAndKeepsPauseEnd() = runBlocking {
        var tick = 0L; var sends = 0
        var answer = status(503)
        val waits = LinkedBlockingQueue<Any>()
        val store = MemoryEventQueueStore(listOf(queued("a"), queued("b")))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; answer }, now = { 1_000L },
            retryClock = { tick }, jitter = { 0.5 }, sleep = {})
        q.idleWaitForTests = { waits.put(it ?: NO_TIMER) }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            q.start(scope)
            assertEquals("The 503 arms a 5 s timer", 5_000L, waits.next())
            assertEquals(1, sends)
            q.setForeground(false)
            assertEquals("In the background the loop waits for wake-ups only", NO_TIMER, waits.next())
            tick = 3_000
            q.setForeground(true)
            assertEquals("The pause goes on where it was", 2_000L, waits.next())
            assertEquals(1, sends)
            tick = 5_000; answer = ok()
            q.wake()
            assertEquals(NO_TIMER, waits.next())
            assertEquals(3, sends)
            assertTrue(store.entries.isEmpty())
        } finally { scope.cancel() }
    }

    @Test fun backgroundDuringFlushStopsAfterCurrentEntry() = runBlocking {
        var sends = 0
        lateinit var q: EventOutbox
        val store = MemoryEventQueueStore((0 until 500).map { queued("e$it") })
        q = EventOutbox(store, { OfflineQueueSettings() }, {
            sends++
            if (sends == 3) q.setForeground(false)
            ok()
        }, now = { 1_000L }, retryClock = { 0L }, sleep = {})
        q.flush()
        assertEquals(3, sends)
        assertEquals(497, q.pendingCount())
        q.setForeground(true)
        q.flush(force = false)
        assertEquals(500, sends)
        assertEquals(0, q.pendingCount())
    }

    @Test fun backgroundFlushSendsOneEntry() = runBlocking {
        var sends = 0
        val q = EventOutbox(MemoryEventQueueStore((0 until 3).map { queued("e$it") }), { OfflineQueueSettings() },
            { sends++; ok() }, now = { 1_000L }, retryClock = { 0L }, sleep = {})
        q.setForeground(false)
        q.flush()
        assertEquals(1, sends)
        q.wake(); q.flush(force = false)
        assertEquals("A pass begun in the background makes one send", 2, sends)
        assertEquals(1, q.pendingCount())
    }

    @Test fun foregroundReturnEndsOnlyANetworkPause() = runBlocking {
        var calls = 0
        val store = MemoryEventQueueStore(listOf(queued("n")))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { calls++; if (calls == 1) throw java.io.IOException() else ok() },
            now = { 1_000L }, retryClock = { 0L }, jitter = { 0.5 }, sleep = {})
        q.flush(force = false)
        q.setForeground(true)
        q.flush(force = false)
        assertEquals("Already in the foreground: no transition, the pause stays", 1, calls)
        q.setForeground(false); q.setForeground(true)
        q.flush(force = false)
        assertEquals(2, calls)
        assertTrue(store.entries.isEmpty())
    }

    private fun LinkedBlockingQueue<Any>.next(): Any =
        poll(5, TimeUnit.SECONDS) ?: throw AssertionError("The queue loop did not go idle")

    private companion object { val NO_TIMER = Any() }
}
