package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.outbox.EventOutboxConfigurationProbeTest.Fixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EventOutboxDeliveryEvidenceTest {
    @Test fun lateOnlineSuccessDoesNotLiftANewerPauseOrConvictItsHead() = runBlocking {
        for (mode in listOf("queued-online", "disabled", "oversized", "failed-write", "evicted")) {
            for (code in listOf(403, 500)) {
                val f = Fixture("A")
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val body = if (mode == "oversized") "N".repeat(65_537) else "N"
                f.answer = {
                    if (it.body == "A") status(code) else { entered.complete(Unit); release.await(); ok() }
                }
                if (mode == "disabled") f.settings = OfflineQueueSettings(enabled = false)
                if (mode == "failed-write") f.store.failNextWrites = 1
                f.tick = 100L
                val send = async(Dispatchers.Unconfined) {
                    f.queue.submit(body, if (mode == "evicted") f.wall - 200L else f.wall)
                }
                try {
                    entered.await()
                    f.settings = OfflineQueueSettings(maxEntries = if (mode == "evicted") 1 else 1_000)
                    f.tick = 2_000L // Includes the failed write's storage backoff.
                    f.pass()
                    assertEquals(mode, if (code == 403) PauseKind.CONFIGURATION else PauseKind.SERVER, f.queue.pauseKind())
                    assertEquals(2_001L, f.markField("A", "markedAt"))
                    f.tick = 3_000L
                    release.complete(Unit)
                    assertEquals(mode, if (mode == "evicted") null else "{}", send.await())
                    assertEquals(mode, 100L, f.evidence())
                    assertEquals(mode, if (code == 403) 59_001L else 4_001L, f.queue.pauseRemainingMillis())
                    f.endPause(); f.pass()
                    assertEquals(mode, if (code == 403) 120_000L else 15_000L, f.queue.pauseRemainingMillis())
                    assertEquals(listOf("A"), f.store.entries.map { it.body })
                    assertNull(f.retryAt("A"))
                    assertTrue(mode, f.drops().none { it.reason != DropReason.OVERFLOW })
                } finally { release.complete(Unit) }
            }
        }
    }

    @Test fun lateQueuedSuccessDoesNotLiftANewerPauseOrResetItsLadder() = runBlocking {
        for (code in listOf(403, 500)) {
            val f = Fixture("N")
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            f.answer = {
                if (it.body == "N") { entered.complete(Unit); release.await(); ok() } else status(code)
            }
            f.tick = 100L
            val pass = async(Dispatchers.Unconfined) { f.pass() }
            try {
                entered.await(); f.tick = 2_000L
                f.queue.submit("A", f.wall)
                f.tick = 3_000L; release.complete(Unit); pass.await()
                assertEquals(100L, f.evidence())
                assertEquals(if (code == 403) 59_001L else 4_001L, f.queue.pauseRemainingMillis())
                f.endPause(); f.pass()
                assertEquals(if (code == 403) 120_000L else 15_000L, f.queue.pauseRemainingMillis())
                assertEquals(listOf("A"), f.store.entries.map { it.body })
                assertNull(f.retryAt("A"))
                assertTrue(f.drops().isEmpty())
                assertEquals(listOf("N"), f.delivered)
            } finally { release.complete(Unit) }
        }
    }

    @Test fun aSuccessSentAtTheRefusalTimeIsNotEvidenceOfRecovery() = runBlocking {
        val f = Fixture("A")
        f.pass()
        val markedAt = f.tick
        f.answer = { if (it.body == "A") status(403) else ok() }
        f.queue.submit("N", f.wall) // Starts at the same fake millisecond as A's refusal.
        assertEquals(markedAt, f.evidence())
        assertEquals(PauseKind.CONFIGURATION, f.queue.pauseKind())
        f.endPause(); f.pass()
        assertEquals(120_000L, f.queue.pauseRemainingMillis())
        assertEquals(listOf("A"), f.store.entries.map { it.body })
        assertTrue(f.drops().isEmpty())
    }

    @Test fun outOfOrderSuccessesKeepTheLatestSendStart() = runBlocking {
        val f = Fixture()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.answer = {
            if (it.body == "slow") { entered.complete(Unit); release.await() }
            ok()
        }
        f.tick = 100L
        val slow = async(Dispatchers.Unconfined) { f.queue.submit("slow", f.wall) }
        try {
            entered.await(); f.tick = 200L
            f.queue.submit("newer", f.wall)
            assertEquals(200L, f.evidence())
            f.tick = 500L; release.complete(Unit); slow.await()
            assertEquals(200L, f.evidence())
            assertTrue(f.store.entries.isEmpty())
        } finally { release.complete(Unit) }
    }

    @Test fun theEvidenceWindowStartsWhenTheRequestWasSent() = runBlocking {
        val f = Fixture("A")
        f.pass()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.answer = {
            if (it.body == "A") status(403) else { entered.complete(Unit); release.await(); ok() }
        }
        f.tick = 100L
        val send = async(Dispatchers.Unconfined) { f.queue.submit("N", f.wall) }
        try {
            entered.await(); f.tick = 600_101L
            release.complete(Unit); send.await()
            assertEquals(100L, f.evidence())
            f.pass()
            assertEquals(120_000L, f.queue.pauseRemainingMillis())
            assertEquals(listOf("A"), f.store.entries.map { it.body })
            assertTrue(f.drops().isEmpty())
        } finally { release.complete(Unit) }
    }

    @Test fun staleQueuedSuccessPreservesLaddersAndReportedIncidents() = runBlocking {
        for (code in listOf(403, 500, 503)) {
            val f = Fixture("A")
            f.answer = { status(code) }; f.queue.submit("first", f.wall)
            f.endPause()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            f.answer = {
                if (it.body == "A") { entered.complete(Unit); release.await(); ok() } else status(code)
            }
            val pass = async(Dispatchers.Unconfined) { f.pass() }
            try {
                entered.await(); f.queue.onConfigurationChanged()
                f.queue.setForeground(false) // Finish after the stale delivery, without sending "first".
                release.complete(Unit); pass.await()
                assertNull(f.evidence())
                assertNull(f.queue.pauseKind())
                f.queue.submit("next", f.wall)
                assertEquals(if (code == 403) 120_000L else 15_000L, f.queue.pauseRemainingMillis())
                assertEquals(if (code == 403) 0 else 1, f.reports.count { it is QueueReport.ServerIncident })
                assertTrue(f.drops().isEmpty())
            } finally { release.complete(Unit) }
        }
    }

    @Test fun queuedSuccessPreservesAnOverloadProtectedConfigurationLadder() = runBlocking {
        val f = Fixture("A")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.answer = {
            if (it.body == "A") { entered.complete(Unit); release.await(); ok() }
            else if (it.body == "configuration") status(403) else status(503)
        }
        val pass = async(Dispatchers.Unconfined) { f.pass() }
        try {
            entered.await(); f.tick = 100L
            f.queue.submit("configuration", f.wall)
            f.queue.submit("overload", f.wall)
            release.complete(Unit); pass.await()
            assertEquals(PauseKind.CONFIGURATION, f.queue.pauseKind())
            assertEquals(59_999L, f.queue.pauseRemainingMillis())
            f.endPause(); f.answer = { status(403) }; f.queue.submit("next", f.wall)
            assertEquals(120_000L, f.queue.pauseRemainingMillis())
            assertTrue(f.drops().isEmpty())
        } finally { release.complete(Unit) }
    }
}
