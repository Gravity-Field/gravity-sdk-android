package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Rows 12 and 20: a body over 64 KB never reaches the disk, and a failed write gets one more try. */
class EventOutboxLimitsTest {
    // A set wall clock: the first server failure time is recorded.
    private val t0 = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK + 3_600_000L

    private class Fixture(
        val store: MemoryEventQueueStore = MemoryEventQueueStore(),
        var answer: () -> EventDeliveryResponse = { status(503) },
        now: Long,
    ) {
        val reports = mutableListOf<QueueReport>()
        val sent = mutableListOf<String>()
        var tick = 0L
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { sent += it.body; answer() },
            now = { now }, onReport = { reports += it }, retryClock = { tick }, jitter = { 0.5 })

        fun storageFailures() = reports.filterIsInstance<QueueReport.StorageFailure>()
        fun incidents() = reports.filterIsInstance<QueueReport.ServerIncident>()
        fun tooLarge() = reports.count { it === QueueReport.BodyTooLarge }
        fun everWritten(body: String) = store.written.any { list -> list.any { it.body == body } }
    }

    private fun ascii(bytes: Int, fill: Char = 'x') = fill.toString().repeat(bytes)

    @Test fun theLimitIs64Kb() {
        assertEquals(65_536, EventOutbox.MAX_PERSISTED_BODY_BYTES)
    }

    @Test fun bodyOfExactly64KbIsPersisted() = runBlocking {
        val f = Fixture(now = t0)
        val body = ascii(65_536)
        f.queue.submit(body, t0)
        assertEquals(1, f.sent.size)
        assertEquals(1, f.queue.pendingCount())
        assertEquals(body, f.store.entries.single().body)
        assertEquals(1, f.store.entries.single().attempts)
        assertEquals(0, f.tooLarge())
    }

    @Test fun bodyOver64KbIsSentOnceAndNotStored() = runBlocking {
        val f = Fixture(now = t0)
        f.queue.submit(ascii(65_537), t0)
        assertEquals(1, f.sent.size)
        assertEquals(0, f.queue.pendingCount())
        assertEquals(0, f.store.writes)
        assertEquals(listOf<QueueReport>(QueueReport.BodyTooLarge), f.reports.filterNot { it is QueueReport.ServerIncident })
        assertEquals("The online 503 is its own report, once", 1, f.incidents().size)
        assertNull("No pause without the queue", f.queue.pauseKind())

        f.queue.submit(ascii(65_537, 'y'), t0)
        f.queue.flush()
        assertEquals("One online attempt each, no retry", 2, f.sent.size)
        assertEquals(0, f.queue.pendingCount())
        assertEquals(0, f.store.writes)
        assertEquals("Each oversized body reaches the reporter; delivery deduplication belongs to its limiter", 2, f.tooLarge())
    }

    @Test fun cyrillicBodyIsMeasuredInUtf8Bytes() = runBlocking {
        val f = Fixture(now = t0)
        // 32 769 two-byte characters: under 65 536 characters, 65 538 bytes.
        val over = "я".repeat(32_769)
        assertTrue(over.length < 65_536)
        f.queue.submit(over, t0)
        assertEquals(1, f.sent.size)
        assertEquals(0, f.queue.pendingCount())
        assertEquals(0, f.store.writes)
        assertEquals(1, f.tooLarge())

        // 32 768 two-byte characters: exactly 65 536 bytes, stored.
        val exact = "я".repeat(32_768)
        f.queue.submit(exact, t0)
        assertEquals(1, f.queue.pendingCount())
        assertEquals(exact, f.store.entries.single().body)
        assertEquals(1, f.tooLarge())
    }

    @Test fun bodyOver64KbDeliveredReturnsTheAnswer() = runBlocking {
        val f = Fixture(answer = { ok("""{"ok":1}""") }, now = t0)
        assertEquals("""{"ok":1}""", f.queue.submit(ascii(70_000), t0))
        assertEquals(0, f.store.writes)
        assertEquals(listOf<QueueReport>(QueueReport.BodyTooLarge), f.reports)
    }

    @Test fun failedWriteThenFailedSendRetriesWriteOnce() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, now = t0)
        f.queue.submit("a", t0)
        assertEquals(1, f.sent.size)
        assertEquals(1, f.queue.pendingCount())
        val entry = f.store.entries.single()
        assertEquals("a", entry.body)
        assertEquals("The online 503 is the entry's first attempt", 1, entry.attempts)
        assertEquals(t0, entry.firstServerFailureAtMillis)
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        assertEquals(listOf(QueueReport.StorageFailure(StorageOperation.WRITE, "IOException")), f.storageFailures())
        assertEquals("Exactly one report of the online 503", listOf(QueueReport.ServerIncident(503, null)), f.incidents())

        // The second write made it durable: the queue delivers it after the pause.
        f.answer = { ok() }
        f.queue.flush()
        assertEquals(2, f.sent.size)
        assertEquals(0, f.queue.pendingCount())
    }

    @Test fun failedWriteThenSuccessDoesNotWriteAgain() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, { ok() }, now = t0)
        f.queue.submit("a", t0)
        assertEquals(1, f.sent.size)
        assertEquals(0, f.queue.pendingCount())
        assertTrue("A delivered event is never written: ${f.store.written}", !f.everWritten("a"))
        assertTrue(f.store.entries.isEmpty())
    }

    @Test fun failedWriteThenRejectedIsNotWritten() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, { status(400) }, now = t0)
        f.queue.submit("a", t0)
        assertEquals(0, f.queue.pendingCount())
        assertTrue(!f.everWritten("a"))
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 400)),
            f.reports.filterIsInstance<QueueReport.Dropped>())
    }

    @Test fun failedWriteThenNetworkFailureIsWrittenWithoutAnAttempt() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, { throw IOException("offline") }, now = t0)
        f.queue.submit("a", t0)
        assertEquals(1, f.queue.pendingCount())
        assertEquals(0, f.store.entries.single().attempts)
        assertNull(f.store.entries.single().firstServerFailureAtMillis)
        assertEquals(PauseKind.NETWORK, f.queue.pauseKind())
        assertTrue(f.incidents().isEmpty())
    }

    @Test fun failedWriteThenRetryAfterIsWrittenWithoutAnAttempt() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, { status(429, listOf("60")) }, now = t0)
        f.queue.submit("a", t0)
        assertEquals(1, f.queue.pendingCount())
        assertEquals(0, f.store.entries.single().attempts)
        assertEquals(PauseKind.RETRY_AFTER, f.queue.pauseKind())
        assertEquals(listOf(QueueReport.ServerIncident(429, 60_000L)), f.incidents())
    }

    @Test fun failedWriteThenConfigurationFailureIsWrittenAndPauses() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, { status(401) }, now = t0)
        f.queue.submit("a", t0)
        assertEquals(1, f.queue.pendingCount())
        assertEquals(0, f.store.entries.single().attempts)
        assertEquals(PauseKind.CONFIGURATION, f.queue.pauseKind())
        assertTrue(f.reports.none { it is QueueReport.ConfigurationRefused })
    }

    @Test fun failedWriteThenLocalFailureIsWrittenAsAnAttempt() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, { throw IllegalStateException("local") }, now = t0)
        f.queue.submit("a", t0)
        assertEquals(1, f.queue.pendingCount())
        assertEquals(1, f.store.entries.single().attempts)
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        assertEquals(listOf(QueueReport.LocalFailure("IllegalStateException")),
            f.reports.filterIsInstance<QueueReport.LocalFailure>())
    }

    @Test fun failedWriteReportsOncePerLaunch() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failWrite = true }, now = t0)
        f.queue.submit("a", t0)
        f.queue.submit("b", t0)
        assertEquals("Each event is sent online once", listOf("a", "b"), f.sent)
        assertEquals(0, f.queue.pendingCount())
        assertEquals(listOf(QueueReport.StorageFailure(StorageOperation.WRITE, "IOException")), f.storageFailures())
        assertNull("Nothing was queued, so nothing is paused", f.queue.pauseKind())
    }

    @Test fun failedSecondWriteKeepsTheEventOutOfTheQueue() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 2 }, now = t0)
        f.queue.submit("a", t0)
        assertEquals(1, f.sent.size)
        assertEquals(0, f.queue.pendingCount())
        assertTrue(!f.everWritten("a"))
        assertEquals(listOf(QueueReport.StorageFailure(StorageOperation.WRITE, "IOException")), f.storageFailures())
        assertEquals("Exactly one report of the online 503", listOf(QueueReport.ServerIncident(503, null)), f.incidents())
        f.queue.flush()
        assertEquals("No replay of an event that never reached the disk", 1, f.sent.size)
    }

    @Test fun clearDuringTheOnlineSendSkipsTheSecondWrite() = runBlocking {
        val store = MemoryEventQueueStore().apply { failNextWrites = 1 }
        lateinit var queue: EventOutbox
        val sent = mutableListOf<String>()
        val reports = mutableListOf<QueueReport>()
        queue = EventOutbox(store, { OfflineQueueSettings() }, { sent += it.body; queue.clear(); status(503) },
            now = { t0 }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        assertNull(queue.submit("a", t0))
        assertEquals(1, sent.size)
        assertEquals(0, queue.pendingCount())
        assertNotNull(store.written.lastOrNull())
        assertTrue(store.written.none { list -> list.any { it.body == "a" } })
        assertTrue("The answer of a cleared send is ignored: $reports", reports.none { it is QueueReport.ServerIncident })
    }

    @Test fun clearDuringTheOnlineSendStillReportsALocalFailure() = runBlocking {
        val store = MemoryEventQueueStore().apply { failNextWrites = 1 }
        lateinit var queue: EventOutbox
        val reports = mutableListOf<QueueReport>()
        queue = EventOutbox(store, { OfflineQueueSettings() }, { queue.clear(); throw IllegalStateException("local") },
            now = { t0 }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        assertNull(queue.submit("a", t0))
        assertEquals(0, queue.pendingCount())
        assertEquals(listOf(QueueReport.LocalFailure("IllegalStateException")),
            reports.filterIsInstance<QueueReport.LocalFailure>())
    }

    @Test fun clearDuringTheOnlineSendStillReportsTls() = runBlocking {
        val store = MemoryEventQueueStore().apply { failNextWrites = 1 }
        lateinit var queue: EventOutbox
        val reports = mutableListOf<QueueReport>()
        queue = EventOutbox(store, { OfflineQueueSettings() },
            { queue.clear(); throw IOException(javax.net.ssl.SSLHandshakeException("bad certificate")) },
            now = { t0 }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        assertNull(queue.submit("a", t0))
        assertEquals(0, queue.pendingCount())
        assertEquals(1, reports.count { it === QueueReport.Tls })
    }

    @Test fun writeFailedThenSucceededThenFailedReachesOnReportTwice() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, now = t0)
        f.queue.submit("a", t0) // reserve write fails, the second write succeeds
        assertEquals(1, f.queue.pendingCount())
        f.store.failWrite = true
        f.queue.submit("b", t0)
        // The queue reports each failure after a successful write; the error reporter's
        // type-per-launch limit sends one (EventQueueDiagnosticsTest).
        assertEquals(List(2) { QueueReport.StorageFailure(StorageOperation.WRITE, "IOException") }, f.storageFailures())
    }

    // A body near the limit whose user is anonymous, and the same body bound to a long uid.
    private fun anonymous(total: Int): String {
        val frame = """{"user":{},"data":""}"""
        return """{"user":{},"data":"${ascii(total - frame.length)}"}"""
    }
    private fun bound(body: String) = body.replaceFirst("""{"user":{}""", """{"user":{"uid":"${ascii(64, 'u')}"}""")

    @Test fun bindingThatOutgrowsTheLimitIsSentButNotStored() = runBlocking {
        val f = Fixture(now = t0)
        val original = anonymous(65_536)
        val online = bound(original)
        val reservation = requireNotNull(f.queue.reserve(original, t0, f.queue.epoch))
        assertTrue(reservation.durable)
        try { f.queue.sendReserved(reservation, online) } finally { f.queue.release(reservation) }
        assertEquals("Sent as bound", listOf(online), f.sent)
        assertEquals("The disk keeps the original", original, f.store.entries.single().body)
        assertEquals(1, f.store.entries.single().attempts)
        assertTrue(!f.everWritten(online))
    }

    @Test fun replayBindingThatOutgrowsTheLimitIsSentButNotStored() = runBlocking {
        val original = anonymous(65_536)
        val online = bound(original)
        val store = MemoryEventQueueStore(listOf(queued(original, createdAt = t0)))
        val sent = mutableListOf<String>()
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { error("replay only") }, now = { t0 },
            replay = { entry, resolve ->
                val resolved = requireNotNull(resolve(bound(entry.body)))
                sent += resolved.body
                status(503)
            }, retryClock = { 0L }, jitter = { 0.5 })
        queue.flush()
        assertEquals("Sent as bound", listOf(online), sent)
        assertEquals("The disk keeps the original", original, store.entries.single().body)
        assertEquals(1, store.entries.single().attempts)
        assertTrue(store.written.none { list -> list.any { it.body == online } })
    }

    @Test fun secondWriteRefusesABindingThatOutgrowsTheLimit() = runBlocking {
        val f = Fixture(MemoryEventQueueStore().apply { failNextWrites = 1 }, now = t0)
        val original = anonymous(65_536)
        val online = bound(original)
        val reservation = requireNotNull(f.queue.reserve(original, t0, f.queue.epoch))
        assertTrue(reservation.retryWrite)
        try { f.queue.sendReserved(reservation, online) } finally { f.queue.release(reservation) }
        assertEquals(listOf(online), f.sent)
        assertEquals(0, f.queue.pendingCount())
        assertTrue(!f.everWritten(online) && !f.everWritten(original))
        assertEquals(1, f.tooLarge())
        assertEquals(listOf(QueueReport.ServerIncident(503, null)), f.incidents())
    }
}
