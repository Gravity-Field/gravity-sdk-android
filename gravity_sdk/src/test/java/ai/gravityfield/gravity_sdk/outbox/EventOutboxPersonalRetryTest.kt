package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.outbox.EventOutboxConfigurationProbeTest.Fixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class EventOutboxPersonalRetryTest {
    @Test fun theEarliestPersonalTimerCanBelongToANewerEntry() = runBlocking {
        val f = Fixture("X", "A", "D", "B")
        f.answer = { if (it.body in listOf("X", "D")) status(500) else ok() }
        f.pass(); f.endPause(); f.pass(); f.endPause(); f.pass()
        f.tick = f.retryAt("X")!!
        f.pass() // X moves to 15 s; D still has 199 ms left on its first personal timer.
        val waits = Channel<Long?>(Channel.UNLIMITED)
        f.queue.idleWaitForTests = { waits.trySend(it) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            f.queue.start(scope)
            assertEquals(199L, waits.next())
        } finally { f.queue.stop(); scope.cancel() }
    }

    @Test fun personalRetryArmsATimerAndFiresInTheForeground() = runBlocking {
        val f = Fixture("X", "A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        val waits = Channel<Long?>(Channel.UNLIMITED)
        var expire = false
        f.queue.idleWaitForTests = {
            if (expire && it == 1L) f.tick++
            waits.trySend(it)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            f.queue.start(scope)
            assertEquals(5_000L, waits.next())
            f.queue.setForeground(false)
            assertNull(waits.next())
            f.tick = f.retryAt("X")!! - 1
            f.answer = { ok() }
            expire = true
            f.queue.setForeground(true)
            assertEquals(1L, waits.next())
            // The actual timer fires after 1 ms; the fake retry clock is now at the deadline.
            assertNull(waits.next())
            assertEquals(listOf("X", "A", "X", "X"), f.sent)
            assertTrue(f.store.entries.isEmpty())
            assertTrue(f.marks().isEmpty())
        } finally { f.queue.stop(); scope.cancel() }
    }

    @Test fun backgroundWakeRetriesOnlyOneDuePersonalEntry() = runBlocking {
        val f = Fixture("X", "A", "D", "B")
        f.answer = { if (it.body in listOf("X", "D")) status(500) else ok() }
        f.pass(); f.endPause(); f.pass(); f.endPause(); f.pass()
        assertEquals(listOf("X", "D"), f.store.entries.map { it.body })
        f.queue.setForeground(false)
        val waits = Channel<Long?>(Channel.UNLIMITED)
        f.queue.idleWaitForTests = { waits.trySend(it) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            f.queue.start(scope)
            assertNull(waits.next())
            val before = f.sent.size
            f.tick = maxOf(f.retryAt("X")!!, f.retryAt("D")!!)
            f.answer = { ok() }; f.queue.wake()
            assertNull(waits.next())
            assertEquals(listOf("X"), f.sent.drop(before))
            assertEquals(listOf("D"), f.store.entries.map { it.body })
            f.queue.wake()
            assertNull(waits.next())
            assertEquals(listOf("X", "D"), f.sent.drop(before))
            assertTrue(f.store.entries.isEmpty())
        } finally { f.queue.stop(); scope.cancel() }
    }

    @Test fun clearAndConfigurationChangeCancelThePersonalWait() = runBlocking {
        for (change in listOf("clear", "configuration")) {
            val f = Fixture("X", "A")
            f.answer = { if (it.body == "X") status(500) else ok() }
            f.pass(); f.endPause(); f.pass()
            val waits = Channel<Long?>(Channel.UNLIMITED)
            f.queue.idleWaitForTests = { waits.trySend(it) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                f.queue.start(scope)
                assertEquals(5_000L, waits.next())
                val before = f.sent.size
                if (change == "clear") {
                    f.queue.clear()
                    assertNull(waits.next())
                    assertEquals(before, f.sent.size)
                    assertTrue(f.marks().isEmpty())
                } else {
                    f.queue.onConfigurationChanged()
                    assertEquals(5_000L, waits.next())
                    assertEquals(before + 1, f.sent.size)
                    assertNull(f.retryAt("X"))
                    assertEquals(0, f.markField("X", "personalStep"))
                }
                assertNull(f.evidence())
            } finally { f.queue.stop(); scope.cancel() }
        }
    }

    @Test fun aQueuePauseSupersedesPersonalRetriesUntilItEnds() = runBlocking {
        val f = Fixture("X", "A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        for (body in listOf("Y", "Z")) {
            val reservation = f.queue.reserve(body, f.wall++, f.queue.epoch)!!
            f.queue.release(reservation)
        }
        f.answer = { status(503) }
        f.pass(); f.endPause(); f.pass()
        assertEquals(15_000L, f.queue.pauseRemainingMillis())
        val before = f.sent.size
        f.tick += 10_000L // X is due, but the overload pause has 5 s left.
        f.pass()
        assertEquals(before, f.sent.size)
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.endPause(); f.pass()
        assertEquals(listOf("Y", "Z", "X"), f.sent.drop(before))
        assertNull(f.queue.pauseKind())
        assertEquals(15_000L, f.retryAt("X")!! - f.tick)
        assertTrue(f.drops().isEmpty())
    }

    @Test fun aMarkedEntryDoesNotPreventTheNextUnmarkedFailureFromPausing() = runBlocking {
        val f = Fixture("X", "A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        f.tick = f.retryAt("X")!!
        f.answer = { status(500) }; f.pass()
        assertNull(f.queue.pauseKind())
        assertEquals(15_000L, f.retryAt("X")!! - f.tick)
        val reservation = f.queue.reserve("new", f.wall, f.queue.epoch)!!
        f.queue.release(reservation)
        f.pass()
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
        assertEquals(listOf(3, 1), f.store.entries.map { it.attempts })
        assertTrue(f.drops().isEmpty())
    }

    @Test fun personalBudgetDropUsesTheDeleteFailurePathWithoutResending() = runBlocking {
        val f = Fixture("X", "A")
        f.store.entries = f.store.entries.map {
            if (it.body == "X") it.copy(attempts = 7, firstServerFailureAtMillis = f.wall - 86_400_000L) else it
        }
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        assertEquals(9, f.store.entries.single().attempts)
        f.tick = f.retryAt("X")!!
        f.answer = { f.store.failWrite = true; status(500) }
        f.pass()
        assertEquals(listOf(QueueReport.Dropped(DropReason.RETRY_BUDGET, 1, errors = listOf("HTTP 500"))), f.drops())
        assertTrue(f.reports.any { it is QueueReport.StorageFailure && it.operation == StorageOperation.DELETE })
        assertTrue(f.marks().isEmpty())
        f.store.failWrite = false; f.tick += 60_000L; f.pass()
        assertEquals(listOf("X", "A", "X", "X"), f.sent)
        assertTrue(f.store.entries.isEmpty())
    }

    private suspend fun Channel<Long?>.next(): Long? = withTimeout(5_000L) { receive() }
}
