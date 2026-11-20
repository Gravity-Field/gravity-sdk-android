package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** clearQueue drops data, not the server's request to wait (row 13, decision 9). */
class EventQueueClearTest {
    private val clock = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK

    private class Harness(first: EventDeliveryResponse, val store: MemoryEventQueueStore = MemoryEventQueueStore(listOf(queued("old", createdAt = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK)))) {
        var tick = 0L
        var answer: EventDeliveryResponse = first
        var error: Exception? = null
        val sent = mutableListOf<String>()
        val reports = mutableListOf<QueueReport>()
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { entry ->
            sent += entry.body
            error?.let { throw it }
            answer
        }, now = { EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK }, onReport = { reports += it },
            retryClock = { tick }, jitter = { 0.5 }, configurationReported = java.util.concurrent.atomic.AtomicBoolean())
    }

    @Test fun clearKeepsServerPause() = runBlocking {
        val h = Harness(status(503))
        h.queue.flush(force = false)
        assertEquals(PauseKind.SERVER, h.queue.pauseKind())
        h.tick = 1_000
        h.queue.clear()
        assertTrue(h.store.entries.isEmpty())
        assertEquals("The server pause keeps its end", PauseKind.SERVER, h.queue.pauseKind())
        assertEquals(4_000L, h.queue.pauseRemainingMillis())

        h.answer = status(503)
        assertNull(h.queue.submit("new", clock))
        assertEquals("An event raised after the clear makes its online attempt", listOf("old", "new"), h.sent)
        assertEquals(1, h.store.entries.size)
        h.answer = ok()
        h.queue.flush(force = false)
        h.tick = 4_999
        h.queue.flush(force = false)
        assertEquals("No deferred replay before the server pause ends", 2, h.sent.size)
        h.tick = 5_000
        h.queue.flush(force = false)
        assertEquals(listOf("old", "new", "new"), h.sent)
        assertTrue(h.store.entries.isEmpty())
    }

    @Test fun clearKeepsRetryAfterPause() = runBlocking {
        val h = Harness(status(429, listOf("60")))
        h.queue.flush(force = false)
        assertEquals(PauseKind.RETRY_AFTER, h.queue.pauseKind())
        h.queue.clear()
        assertEquals(PauseKind.RETRY_AFTER, h.queue.pauseKind())
        assertEquals(60_000L, h.queue.pauseRemainingMillis())
        h.tick = 59_999
        assertEquals(PauseKind.RETRY_AFTER, h.queue.pauseKind())
        h.tick = 60_000
        assertNull(h.queue.pauseKind())
    }

    @Test fun clearKeepsServerLadderStep() = runBlocking {
        val h = Harness(status(503))
        h.queue.flush(force = false)
        h.tick = 5_000
        h.queue.flush(force = false)
        assertEquals("Second step", 15_000L, h.queue.pauseRemainingMillis())
        h.queue.clear()
        h.tick = 20_000
        h.queue.submit("new", clock)
        assertEquals("The ladder goes on after the clear", 45_000L, h.queue.pauseRemainingMillis())
    }

    @Test fun clearLiftsNetworkPause() = runBlocking {
        val h = Harness(ok())
        h.error = IOException("offline")
        h.queue.flush(force = false)
        assertEquals(PauseKind.NETWORK, h.queue.pauseKind())
        h.queue.clear()
        assertEquals(0L, h.queue.pauseRemainingMillis())
        assertNull(h.queue.pauseKind())
        h.queue.submit("new", clock)
        assertEquals("The network ladder starts over", 5_000L, h.queue.pauseRemainingMillis())
    }

    @Test fun clearLiftsConfigurationPauseAndRestartsItsLadder() = runBlocking {
        val h = Harness(status(401))
        h.queue.flush(force = false)
        assertEquals(PauseKind.CONFIGURATION, h.queue.pauseKind())
        h.tick = 60_000
        h.queue.flush(force = false)
        assertEquals("Second configuration step", 120_000L, h.queue.pauseRemainingMillis())
        h.queue.clear()
        assertEquals(0L, h.queue.pauseRemainingMillis())
        assertNull(h.queue.pauseKind())
        assertNull(h.queue.submit("new", clock))
        assertEquals("The configuration ladder starts over", 60_000L, h.queue.pauseRemainingMillis())
        assertEquals("The configuration pause is still reported once per launch",
            1, h.reports.count { it is QueueReport.ConfigurationPause })
    }

    /**
     * A prune drop found mid-pass (here while a deferred send binds its body) is a drop that
     * happened before the clear: the clear sends it at once, as Flutter does with every prune,
     * so no later summary seems to come from after the clear. The clear itself adds no drop.
     */
    @Test fun clearSendsPruneDropsFoundBeforeIt() = runBlocking {
        var now = clock
        val reports = mutableListOf<QueueReport>()
        lateinit var queue: EventOutbox
        var atClear = emptyList<QueueReport>()
        queue = EventOutbox(MemoryEventQueueStore(listOf(queued("a", createdAt = clock))), { OfflineQueueSettings() },
            { ok() }, now = { now }, onReport = { reports += it },
            replay = { entry, resolve ->
                now = clock + OfflineQueueSettings().maxAgeMillis
                resolve(entry.body)
                queue.clear()
                atClear = reports.toList()
                ok()
            }, retryClock = { 0L }, jitter = { 0.5 })
        queue.flush(force = false)
        assertEquals(listOf<QueueReport>(QueueReport.Dropped(DropReason.EXPIRED, 1, null)), atClear)
        assertEquals("Reported once", atClear, reports)
        assertEquals(0, queue.pendingCount())
        assertEquals(atClear, reports)
    }

    @Test fun clearAllClearsEveryOpenQueue() = runBlocking {
        val a = MemoryEventQueueStore(listOf(queued("a", createdAt = clock)))
        val b = MemoryEventQueueStore(listOf(queued("b", createdAt = clock)))
        val key = "clear-all-${java.util.UUID.randomUUID()}"
        val qa = EventOutbox.open("$key:a") { EventOutbox(a, { OfflineQueueSettings() }, { ok() }, now = { clock }) }
        val qb = EventOutbox.open("$key:b") { EventOutbox(b, { OfflineQueueSettings() }, { ok() }, now = { clock }) }
        assertEquals(1, qa.pendingCount()); assertEquals(1, qb.pendingCount())
        EventOutbox.clearAll()
        assertEquals(0, qa.pendingCount()); assertEquals(0, qb.pendingCount())
        assertTrue(a.entries.isEmpty()); assertTrue(b.entries.isEmpty())
    }

    @Test fun deleteOtherNamespacesKeepsOwnFileAndForeignNames() {
        val dir = Files.createTempDirectory("gravity-events").toFile()
        try {
            val own = "a".repeat(64)
            val other = "b".repeat(64)
            val names = listOf("$own.json", "$own.json.tmp", "$other.json", "$other.json.tmp", "notes.json", "${other}x.json")
            names.forEach { File(dir, it).writeText("[]") }
            FileEventQueueStore(File(dir, "$own.json")).deleteOtherNamespaces()
            assertEquals(setOf("$own.json", "$own.json.tmp", "notes.json", "${other}x.json"), dir.list()!!.toSet())
            FileEventQueueStore(File(File(dir, "missing"), "$own.json")).deleteOtherNamespaces()

            val kept = "c".repeat(64)
            listOf("$other.json", "$kept.json", "$kept.json.tmp").forEach { File(dir, it).writeText("[]") }
            FileEventQueueStore(File(dir, "$own.json")).deleteOtherNamespaces(keep = setOf("$kept.json", "$kept.json.tmp"))
            assertEquals("Open queues' files stay", setOf("$own.json", "$own.json.tmp", "notes.json", "${other}x.json",
                "$kept.json", "$kept.json.tmp"), dir.list()!!.toSet())
        } finally { dir.deleteRecursively() }
    }

    @Test fun unlistableDirectoryIsAFailure() {
        val notADirectory = Files.createTempFile("gravity-events", "").toFile()
        try {
            // It exists, and listFiles() returns null for it.
            assertThrows(IOException::class.java) {
                FileEventQueueStore(File(notADirectory, "${"a".repeat(64)}.json")).deleteOtherNamespaces()
            }
        } finally { notADirectory.delete() }
    }

    @Test fun storeNamesItsFiles() {
        val own = "d".repeat(64)
        assertEquals(setOf("$own.json", "$own.json.tmp"), FileEventQueueStore(File("/x/$own.json")).files())
        assertEquals(emptySet<String>(), MemoryEventQueueStore().files())
    }
}
