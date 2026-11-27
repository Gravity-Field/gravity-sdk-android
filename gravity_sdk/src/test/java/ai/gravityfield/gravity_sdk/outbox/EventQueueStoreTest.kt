package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Rows 21–23: a damaged entry costs only itself, newer-schema entries wait on disk, time is clamped. */
class EventQueueStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    private val future = """{"id":"n","body":"{}","createdAtMillis":1,"v":2,"newField":true}"""
    private val readable = """{"id":"a","body":"{}","createdAtMillis":1}"""
    private val namespaceNow = 1_767_225_600_000L + 30L * 86_400_000L
    private val namespaceTtl = 7L * 86_400_000L

    @Test fun unsetClockLeavesEveryOtherNamespaceUntouched() {
        for (clock in listOf(10L * 86_400_000L, 1_767_225_600_000L - 1)) {
            val directory = temporary.newFolder()
            val modified = listOf(42_000L, namespaceNow - namespaceTtl, namespaceNow + 86_400_000L)
            val files = modified.mapIndexed { index, stamp ->
                File(directory, ('b' + index).toString().repeat(64) + ".json").apply {
                    writeText("[]"); assertTrue(setLastModified(stamp))
                }
            }

            FileEventQueueStore({ File(directory, "${"a".repeat(64)}.json") }, now = { clock }).read()

            files.zip(modified).forEach { (file, stamp) ->
                assertTrue(file.name, file.exists())
                assertEquals("No usable clock to restamp ${file.name}", stamp, file.lastModified())
            }
        }
    }

    @Test fun namespaceWrittenBeforeClockSyncGetsAFullTtlFromTheRestamp() {
        val current = namespaceFile('a', 42_000L)
        val other = namespaceFile('b', 42_000L)
        var clock = namespaceNow
        val store = FileEventQueueStore({ current }, now = { clock })

        store.read()

        assertTrue(other.exists())
        assertEquals(namespaceNow, other.lastModified())
        assertEquals("Reading never restamps the current namespace file", 42_000L, current.lastModified())
        clock = namespaceNow + namespaceTtl - 1
        store.read()
        assertTrue(other.exists())
        assertEquals("The TTL is not extended on every read", namespaceNow, other.lastModified())
        clock++
        store.read()
        assertFalse(other.exists())
    }

    @Test fun namespaceWithFutureModificationTimeIsRestamped() {
        val current = namespaceFile('a', namespaceNow)
        val other = namespaceFile('b', namespaceNow + 86_400_000L)

        FileEventQueueStore({ current }, now = { namespaceNow }).read()

        assertTrue(other.exists())
        assertEquals("A future stamp cannot keep a namespace forever", namespaceNow, other.lastModified())
    }

    @Test fun namespaceCleanupUsesConfiguredTtlAndKeepsRecentModificationTimes() {
        val ttl = 2L * 86_400_000L
        val current = namespaceFile('a', namespaceNow)
        val expired = namespaceFile('b', namespaceNow - ttl)
        val recent = namespaceFile('c', namespaceNow - ttl + 1)

        FileEventQueueStore({ current }, maxAgeMillis = { ttl }, now = { namespaceNow }).read()

        assertFalse(expired.exists())
        assertTrue(recent.exists())
        assertEquals(namespaceNow - ttl + 1, recent.lastModified())
    }

    @Test fun namespaceCleanupStartsAtTheFirstPlausibleClockReading() {
        val clock = 1_767_225_600_000L
        val current = namespaceFile('a', clock)
        val past = namespaceFile('b', clock - 1)
        val future = namespaceFile('c', clock + 1)

        FileEventQueueStore({ current }, now = { clock }).read()

        for (file in listOf(past, future)) {
            assertTrue(file.name, file.exists())
            assertEquals(file.name, clock, file.lastModified())
        }
    }

    @Test fun interruptedOtherNamespaceWritesFollowTheSameTtl() {
        val current = namespaceFile('a', namespaceNow)
        val expired = namespaceFile('b', namespaceNow - namespaceTtl, ".json.tmp")
        val unsynced = namespaceFile('c', 42_000L, ".json.tmp")
        val future = namespaceFile('d', namespaceNow + 86_400_000L, ".json.tmp")

        FileEventQueueStore({ current }, now = { namespaceNow }).read()

        assertFalse(expired.exists())
        for (file in listOf(unsynced, future)) {
            assertTrue(file.name, file.exists())
            assertEquals(file.name, namespaceNow, file.lastModified())
        }
    }

    @Test fun namespaceCleanupNeverTouchesTheCurrentNamespaceFile() {
        val current = namespaceFile('a', namespaceNow)
        for (modified in listOf(42_000L, namespaceNow - namespaceTtl, namespaceNow + 86_400_000L)) {
            assertTrue(current.setLastModified(modified))

            assertTrue(FileEventQueueStore({ current }, now = { namespaceNow }).read().isEmpty())

            assertTrue(current.exists())
            assertEquals(modified, current.lastModified())
        }
    }

    private fun namespaceFile(hash: Char, modified: Long, suffix: String = ".json"): File =
        temporary.newFile(hash.toString().repeat(64) + suffix).apply {
            writeText("[]")
            assertTrue(setLastModified(modified))
        }

    @Test fun badEntriesAreSkippedAndTheRestKept() {
        val f = temporary.newFile("q.json").apply {
            writeText("""[{"id":"a","body":"{}","createdAtMillis":1},{"id":7},"x",{"id":"b","body":"{}","createdAtMillis":2}]""")
        }
        val s = FileEventQueueStore(f)
        assertEquals(listOf("a", "b"), s.read().map { it.id })
        assertEquals(StoreReadIssues(lost = 2, futureVersion = 0), s.takeReadIssues())
        assertNull(s.takeReadIssues())
    }

    @Test fun futureSchemaEntriesStayOnDiskAndAreNotSent() {
        val f = temporary.newFile("q.json").apply { writeText("[$future,$readable]") }
        val s = FileEventQueueStore(f)
        assertEquals(listOf("a"), s.read().map { it.id })
        assertEquals(StoreReadIssues(lost = 0, futureVersion = 1), s.takeReadIssues())
        s.write(emptyList())
        assertTrue(f.readText(), f.readText().contains("\"id\":\"n\""))
        assertTrue("unknown fields of a newer schema survive", f.readText().contains("\"newField\":true"))
        val reread = FileEventQueueStore(f)
        assertTrue(reread.read().isEmpty())
        assertEquals(StoreReadIssues(lost = 0, futureVersion = 1), reread.takeReadIssues())
    }

    @Test fun notAnArrayCountsOneLostAndRecovers() {
        val f = temporary.newFile("q.json").apply { writeText("{oops") }
        val s = FileEventQueueStore(f)
        assertTrue(s.read().isEmpty())
        assertEquals(StoreReadIssues(1, 0), s.takeReadIssues())
        val e = QueuedEvent(id = "e", body = "{}", createdAtMillis = 5L)
        s.write(listOf(e))
        assertEquals(listOf(e), s.read())
        assertNull(s.takeReadIssues())
    }

    @Test fun clearRemovesFutureSchemaEntriesToo() = runBlocking {
        // Row 13: clearQueue removes everything, a newer SDK's entries included.
        val f = temporary.newFile("q.json").apply { writeText("[$future,$readable]") }
        val q = EventOutbox(FileEventQueueStore(f), { OfflineQueueSettings() }, { ok() }, now = { 1_000L })
        assertEquals(1, q.pendingCount())
        q.clear()
        assertFalse(f.readText(), f.readText().contains("\"id\":\"n\""))
        val reread = FileEventQueueStore(f)
        assertTrue(reread.read().isEmpty())
        assertNull(reread.takeReadIssues())
    }

    @Test fun futureCreatedAtIsClampedToNow() = runBlocking {
        val start = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK + 1_000L
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = start + 5_000_000L)))
        var now = start
        val q = EventOutbox(store, { OfflineQueueSettings() }, { throw IOException() }, now = { now })
        q.pendingCount()
        assertEquals(start, store.entries.single().createdAtMillis)
        now = start + 604_800_000L - 1
        assertEquals("not dropped before 7 days after the clamp", 1, q.pendingCount())
        now = start + 604_800_000L
        assertEquals(0, q.pendingCount()) // expires 7 days after the clamp
    }

    @Test fun unsyncedClockDoesNotRewriteCreationTimes() = runBlocking {
        // A device that has not synced its time yet: 1970 plus uptime.
        val created = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK + 30L * 86_400_000L
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = created)))
        val reports = mutableListOf<QueueReport>()
        var now = 42_000L
        val q = EventOutbox(store, { OfflineQueueSettings() }, { throw IOException() },
            now = { now }, onReport = { reports += it })
        assertEquals(1, q.pendingCount())
        assertEquals(created, store.entries.single().createdAtMillis)
        assertEquals("nothing rewritten on disk", 0, store.writes)
        now = created + 6L * 86_400_000L // the clock is synced, six days later
        assertEquals(1, q.pendingCount())
        assertEquals(created, store.entries.single().createdAtMillis)
        assertEquals(emptyList<QueueReport>(), reports)
    }

    @Test fun unreadableEntriesGiveOneErrorReportWithLostCount() = runBlocking {
        val f = temporary.newFile("q.json").apply { writeText("""[$readable,{"id":7},"x",$future]""") }
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(FileEventQueueStore(f), { OfflineQueueSettings() }, { ok() },
            now = { 1_000L }, onReport = { reports += it })
        assertEquals(1, q.pendingCount())
        assertEquals(listOf<QueueReport>(QueueReport.Unreadable(2, 1)), reports)
        assertEquals(1, q.pendingCount())
        assertEquals(1, reports.size)
        // The damaged entries are gone from disk, so the next launch does not report them again.
        val next = FileEventQueueStore(f)
        assertEquals(listOf("a"), next.read().map { it.id })
        assertEquals(StoreReadIssues(lost = 0, futureVersion = 1), next.takeReadIssues())
    }

    @Test fun futureSchemaEntriesAloneAreNotReported() = runBlocking {
        val f = temporary.newFile("q.json").apply { writeText("[$future]") }
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(FileEventQueueStore(f), { OfflineQueueSettings() }, { ok() },
            now = { 1_000L }, onReport = { reports += it })
        assertEquals(0, q.pendingCount())
        q.flush()
        assertEquals(emptyList<QueueReport>(), reports)
        assertTrue(f.readText().contains("\"id\":\"n\""))
    }

    @Test fun deleteFailureAfterSuccessIsReportedAndMayResend() = runBlocking {
        // Row 21: the server has the event, the disk still lists it; a restart may send it again.
        val store = MemoryEventQueueStore(listOf(queued("a"))).apply { failWrite = true }
        val reports = mutableListOf<QueueReport>()
        var sends = 0
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; ok() },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        q.flush()
        assertEquals(0, q.pendingCount())
        assertEquals(1, sends)
        assertEquals(setOf(QueueReport.StorageFailure(StorageOperation.DELETE, "IOException")),
            reports.filterIsInstance<QueueReport.StorageFailure>().toSet())
        assertEquals(1, store.entries.size)

        store.failWrite = false
        val restarted = EventOutbox(store, { OfflineQueueSettings() }, { sends++; ok() },
            now = { 1_000L }, retryClock = { 0L }, jitter = { 0.5 })
        restarted.flush()
        assertEquals(2, sends)
        assertEquals(0, restarted.pendingCount())
    }

    @Test fun stagedEventsMakeTheStorageFailureAWrite() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("a"))).apply { failWrite = true }
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { ok() },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush() // delivered, the removal is not saved: DELETE
        q.submit("{}", 1_000L) // a new event waits in memory too: now a WRITE
        q.flush()
        assertEquals(listOf(
            QueueReport.StorageFailure(StorageOperation.DELETE, "IOException"),
            QueueReport.StorageFailure(StorageOperation.WRITE, "IOException"),
        ), reports.filterIsInstance<QueueReport.StorageFailure>().distinct())
    }

    @Test fun creationTimeTakenBeforeTheClockWasSetIsRestampedOnceItIs() = runBlocking {
        // Raised on a device that had not synced its time: 1970 plus uptime.
        val store = MemoryEventQueueStore(listOf(queued("a", createdAt = 42_000L)))
        var now = 50_000L
        val q = EventOutbox(store, { OfflineQueueSettings() }, { throw IOException() }, now = { now })
        assertEquals(1, q.pendingCount())
        assertEquals("No time to stamp before the clock is set", 42_000L, store.entries.single().createdAtMillis)
        assertEquals(0, store.writes)
        val synced = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK + 300L * 86_400_000L
        now = synced
        assertEquals("Not expired by the jump of the clock", 1, q.pendingCount())
        assertEquals("Stamped with the first plausible time, on disk too", synced, store.entries.single().createdAtMillis)
        now = synced + 604_800_000L - 1
        assertEquals(1, q.pendingCount())
        now = synced + 604_800_000L
        assertEquals("Expires seven days after the restamp", 0, q.pendingCount())
    }

    @Test fun storageFailuresKeepReachingTheReporterWithTheirOperationAndClass() = runBlocking {
        val error = arrayOf<Exception?>(null)
        val store = object : EventQueueStore {
            var entries = listOf(queued("a"))
            override fun read(): List<QueuedEvent> = entries
            override fun write(entries: List<QueuedEvent>) { error[0]?.let { throw it }; this.entries = entries }
        }
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { ok() },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.pendingCount()
        error[0] = IOException("disk")
        q.flush() // delivered; the removal fails
        q.pendingCount()
        error[0] = SecurityException("denied")
        q.pendingCount()
        q.pendingCount()
        error[0] = IOException("disk")
        q.pendingCount()
        assertEquals(listOf(
            QueueReport.StorageFailure(StorageOperation.DELETE, "IOException"),
            QueueReport.StorageFailure(StorageOperation.DELETE, "IOException"),
            QueueReport.StorageFailure(StorageOperation.DELETE, "IOException"),
            QueueReport.StorageFailure(StorageOperation.DELETE, "SecurityException"),
            QueueReport.StorageFailure(StorageOperation.DELETE, "SecurityException"),
            QueueReport.StorageFailure(StorageOperation.DELETE, "IOException"),
        ), reports.filterIsInstance<QueueReport.StorageFailure>())
        error[0] = null
        q.pendingCount() // saved: a later failure is reported again
        q.submit("{}", 1_000L)
        error[0] = IOException("disk")
        q.submit("{}", 1_000L)
        assertEquals(QueueReport.StorageFailure(StorageOperation.WRITE, "IOException"),
            reports.filterIsInstance<QueueReport.StorageFailure>().last())
    }
}
