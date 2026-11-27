package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.outbox.EventOutboxConfigurationProbeTest.Fixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EventOutboxLegacySettlementTest {
    @Test fun staleServerAndLocalFailuresStillCountPauseAndReport() = runBlocking {
        for (code in listOf(500, -1)) {
            val f = Fixture()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            f.answer = {
                entered.complete(Unit); release.await()
                if (code == -1) throw IllegalStateException("local") else status(code)
            }
            val send = async(Dispatchers.Unconfined) { f.queue.submit("X", f.wall) }
            entered.await(); f.queue.onConfigurationChanged(); release.complete(Unit)
            assertNull(send.await())
            assertEquals(1, f.store.entries.single().attempts)
            assertEquals(f.wall, f.store.entries.single().firstServerFailureAtMillis)
            assertEquals(PauseKind.SERVER, f.queue.pauseKind())
            assertEquals(5_000L, f.queue.pauseRemainingMillis())
            assertTrue(f.marks().isEmpty())
            assertNull(f.evidence())
            assertEquals(if (code == -1) 1 else 0, f.reports.count { it is QueueReport.LocalFailure })
            assertEquals(if (code == 500) listOf(QueueReport.ServerIncident(500, null)) else emptyList<QueueReport.ServerIncident>(),
                f.reports.filterIsInstance<QueueReport.ServerIncident>())
        }
    }

    @Test fun localBudgetDropStillReportsWhilePersonalRetriesAreSilent() = runBlocking {
        val f = Fixture("X", "A")
        f.store.entries = f.store.entries.map {
            if (it.body == "X") it.copy(attempts = 7, firstServerFailureAtMillis = f.wall - 86_400_000L) else it
        }
        f.answer = { if (it.body == "X") throw IllegalStateException("local") else ok() }
        f.pass(); f.endPause(); f.pass()
        assertEquals(9, f.store.entries.single().attempts)
        assertEquals(1, f.reports.count { it is QueueReport.LocalFailure })
        f.tick = f.retryAt("X")!!; f.pass()
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.marks().isEmpty())
        assertEquals(2, f.reports.count { it is QueueReport.LocalFailure })
        assertEquals(listOf(QueueReport.Dropped(DropReason.RETRY_BUDGET, 1, errors = listOf("IllegalStateException"))), f.drops())
    }

    @Test fun anEvictedOnlineServerFailureStillPausesAndReports() = runBlocking {
        for (code in listOf(500, -1)) {
            val f = evictedOnlineReply(code)
            assertEquals(PauseKind.SERVER, f.queue.pauseKind())
            assertEquals(5_000L, f.queue.pauseRemainingMillis())
            assertEquals(listOf("kept"), f.store.entries.map { it.body })
            assertEquals(0, f.store.entries.single().attempts)
            assertTrue(f.marks().isEmpty())
            assertNull(f.evidence())
            assertEquals(if (code == -1) 1 else 0, f.reports.count { it is QueueReport.LocalFailure })
            assertEquals(if (code == 500) listOf(QueueReport.ServerIncident(500, null)) else emptyList<QueueReport.ServerIncident>(),
                f.reports.filterIsInstance<QueueReport.ServerIncident>())
        }
    }

    @Test fun anEvictedOnlineDeliveryStillRecordsEvidenceAndRespectsThePauseKind() = runBlocking {
        for (first in listOf(403, 500, 503)) {
            val f = evictedOnlineReply(200, first)
            assertEquals(f.tick - 1L, f.evidence())
            if (first == 503) {
                assertEquals(PauseKind.SERVER, f.queue.pauseKind())
                assertEquals(4_998L, f.queue.pauseRemainingMillis())
            } else assertNull(f.queue.pauseKind())
            assertEquals(listOf("kept"), f.store.entries.map { it.body })
            assertTrue(f.marks().isEmpty())
        }
    }

    @Test fun clearStillIgnoresAnInFlightOnlineServerAnswer() = runBlocking {
        for (code in listOf(500, 200)) {
            val f = Fixture()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            f.answer = { entered.complete(Unit); release.await(); status(code) }
            val send = async(Dispatchers.Unconfined) { f.queue.submit("X", f.wall) }
            entered.await(); f.queue.clear(); release.complete(Unit)
            assertNull(send.await())
            assertTrue(f.store.entries.isEmpty())
            assertTrue(f.marks().isEmpty())
            assertNull(f.evidence())
            assertNull(f.queue.pauseKind())
            assertTrue(f.reports.none { it is QueueReport.ServerIncident })
        }
    }

    private suspend fun evictedOnlineReply(code: Int, first: Int? = null): Fixture = coroutineScope {
        val f = if (first != null) Fixture("old") else Fixture()
        if (first != null) { f.answer = { status(first) }; f.pass() }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.answer = {
            entered.complete(Unit); release.await()
            if (code == -1) throw IllegalStateException("local")
            if (code == 200) ok() else status(code)
        }
        f.tick++
        val send = async(Dispatchers.Unconfined) { f.queue.submit("evicted", f.wall) }
        entered.await()
        f.settings = OfflineQueueSettings(maxEntries = 1)
        f.wall++
        val kept = f.queue.reserve("kept", f.wall, f.queue.epoch)!!
        f.queue.release(kept)
        assertEquals(listOf("kept"), f.store.entries.map { it.body })
        release.complete(Unit)
        assertNull(send.await()) // Keep the previous caller response semantics after eviction.
        f
    }
}
