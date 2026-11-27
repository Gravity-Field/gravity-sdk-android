package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.outbox.EventOutboxConfigurationProbeTest.Fixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EventOutboxOverloadProbeTest {
    @Test fun onlineDeliveryEndsANewConfigurationPauseAfterAnOverloadPause() = runBlocking {
        val f = Fixture()
        f.answer = { status(503) }; f.queue.submit("overload", f.wall)
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
        f.answer = { status(403) }; f.queue.submit("configuration", f.wall)
        assertEquals(PauseKind.CONFIGURATION, f.queue.pauseKind())
        assertEquals(60_000L, f.queue.pauseRemainingMillis())
        f.tick++
        f.answer = { ok() }; f.queue.submit("delivered", f.wall)
        assertEquals(f.tick - 1L, f.evidence())
        assertNull(f.queue.pauseKind())
        f.pass()
        assertEquals(listOf("delivered", "overload", "configuration"), f.delivered)
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.drops().isEmpty())
    }

    @Test fun overloadProtectsALongerConfigurationPauseWithoutResettingEitherLadder() = runBlocking {
        for ((next, expected) in listOf(403 to 120_000L, 503 to 5_000L)) {
            val f = Fixture("A")
            f.answer = { status(403) }; f.pass()
            assertEquals(60_000L, f.queue.pauseRemainingMillis())
            f.answer = { status(503) }; f.queue.submit("N", f.wall)
            f.answer = { ok() }; f.queue.submit("M", f.wall)
            assertEquals(f.tick - 1L, f.evidence())
            assertEquals(PauseKind.CONFIGURATION, f.queue.pauseKind())
            assertEquals(59_998L, f.queue.pauseRemainingMillis())
            f.endPause()
            f.answer = { status(next) }; f.pass()
            assertEquals("The ignored overload and online 2xx reset neither ladder", expected, f.queue.pauseRemainingMillis())
            f.endPause(); f.answer = { ok() }; f.pass()
            assertEquals(if (next == 403) listOf("M", "A", "N") else listOf("M", "N", "A"), f.delivered)
            assertTrue(f.store.entries.isEmpty())
            assertTrue(f.drops().isEmpty())
        }
    }

    @Test fun partial503KeepsBackpressureAndDeliversInAgeOrder() = runBlocking {
        val f = Fixture("A", "B", "C", "D", "E", "F")
        f.answer = { if (f.sent.size % 2 == 1) status(503) else ok() }
        repeat(6) {
            f.pass()
            assertEquals(PauseKind.SERVER, f.queue.pauseKind())
            assertEquals(5_000L, f.queue.pauseRemainingMillis())
            assertTrue(f.marks().isEmpty())
            assertTrue(f.drops().isEmpty())
            f.endPause()
        }
        f.pass()
        assertEquals(listOf("A", "B", "C", "D", "E", "F"), f.delivered)
        assertEquals(listOf("A", "A", "B", "B", "C", "C", "D", "D", "E", "E", "F", "F"), f.sent)
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.drops().isEmpty())
        assertTrue(f.reports.none { it is QueueReport.ServerIncident })
    }

    @Test fun online200DuringPartial503DoesNotResetTheOverloadLadder() = runBlocking {
        val f = Fixture("A", "B")
        f.answer = { if (f.sent.size % 2 == 1) status(503) else ok() }
        f.pass()
        f.queue.submit("online", f.wall) // Request 2 is 200, but the overload pause stays.
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        assertEquals(4_999L, f.queue.pauseRemainingMillis())
        f.endPause(); f.pass() // Request 3 is 503 for A again.
        assertEquals(15_000L, f.queue.pauseRemainingMillis())
        assertEquals(listOf("A", "online", "A"), f.sent)
        assertTrue(f.marks().isEmpty())
        assertTrue(f.drops().isEmpty())
        f.answer = { ok() }; f.endPause(); f.pass()
        assertEquals(listOf("online", "A", "B"), f.delivered)
        assertTrue(f.store.entries.isEmpty())
    }

    @Test fun overloadFlipsAPerEventServerPauseWithoutChangingItsEndOrStep() = runBlocking {
        val f = Fixture("A")
        f.answer = { status(500) }; f.pass()
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
        f.answer = { status(503) }; f.queue.submit("overload", f.wall)
        assertEquals(4_999L, f.queue.pauseRemainingMillis())
        assertEquals(1, f.marks().size) // A's mark is retained; overload gets none.
        f.answer = { ok() }; f.queue.submit("online", f.wall)
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        assertEquals(4_998L, f.queue.pauseRemainingMillis())
        // A per-event failure cannot downgrade a running overload pause either.
        f.answer = { status(500) }; f.queue.submit("per-event", f.wall)
        f.answer = { ok() }; f.queue.submit("another-online", f.wall)
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        f.endPause(); f.pass()
        assertTrue(f.store.entries.isEmpty())
        f.answer = { status(503) }; f.queue.submit("new", f.wall)
        assertEquals("A queued delivery after the pause restarts its ladder", 5_000L, f.queue.pauseRemainingMillis())
    }

    @Test fun queuedSuccessDuringOverloadKeepsItsEndLadderAndReportedIncident() = runBlocking {
        val f = Fixture("A")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.answer = {
            if (it.body == "A") { entered.complete(Unit); release.await(); ok() }
            else status(503)
        }
        val pass = async(Dispatchers.Unconfined) { f.pass() }
        entered.await(); f.queue.submit("overload", f.wall)
        release.complete(Unit); pass.await()
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
        f.endPause(); f.pass()
        assertEquals("A queued 2xx during overload preserves the server ladder", 15_000L,
            f.queue.pauseRemainingMillis())
        f.queue.submit("next-overload", f.wall)
        assertEquals(1, f.reports.count { it is QueueReport.ServerIncident })
        assertTrue(f.marks().isEmpty())
        assertTrue(f.drops().isEmpty())
    }

    @Test fun overloadKeepsAnExistingPersonalMarkAndStepButClearsItsRetryTime() = runBlocking {
        val f = Fixture("A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        val reservation = f.queue.reserve("X", f.wall - 200L, f.queue.epoch)!!
        f.queue.sendReserved(reservation, "X")
        f.endPause(); f.pass()
        f.queue.sendReserved(reservation, "X")
        val originalMark = f.markField("X", "markedAt")
        val originalStep = f.markField("X", "personalStep")
        assertNotNull(f.retryAt("X"))
        f.answer = { status(503) }; f.queue.sendReserved(reservation, "X")
        f.queue.release(reservation)
        assertEquals(originalMark, f.markField("X", "markedAt"))
        assertEquals(originalStep, f.markField("X", "personalStep"))
        assertEquals(EventFailureKind.SERVER, f.markField("X", "kind"))
        assertNull(f.retryAt("X"))
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        f.endPause()
        f.answer = { status(500) }; f.pass()
        assertNull(f.queue.pauseKind())
        assertEquals(15_000L, f.retryAt("X")!! - f.tick)
        assertEquals(4, f.store.entries.single().attempts)
        assertTrue(f.drops().isEmpty())
    }

    @Test fun staleOverloadAnswerCannotClearANewConfigurationsPersonalTimer() = runBlocking {
        val f = Fixture("A")
        val reservation = f.queue.reserve("X", f.wall - 200L, f.queue.epoch)!!
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.queue.sendReserved(reservation, "X"); f.endPause(); f.pass()
        f.queue.sendReserved(reservation, "X")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.answer = { entered.complete(Unit); release.await(); status(503) }
        val stale = async(Dispatchers.Unconfined) { f.queue.sendReserved(reservation, "X") }
        try {
            entered.await(); f.queue.onConfigurationChanged()
            f.answer = { if (it.body == "X") status(500) else ok() }
            f.queue.sendReserved(reservation, "X")
            f.tick++
            f.queue.submit("new-proof", f.wall)
            f.queue.sendReserved(reservation, "X")
            val currentRetry = f.retryAt("X")
            assertNotNull(currentRetry)
            release.complete(Unit); stale.await()
            assertEquals(currentRetry, f.retryAt("X"))
        } finally { release.complete(Unit); f.queue.release(reservation) }
    }
}
