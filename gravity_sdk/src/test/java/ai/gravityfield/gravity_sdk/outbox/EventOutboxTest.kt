package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EventOutboxTest {
    @get:Rule val temporary = TemporaryFolder()
    private val body = """{"user":{"uid":"original"},"data":[{"eventTime":"original-time","customProps":{"flag":false}}]}"""
    private val url = "http://127.0.0.1/event"
    private class Store : EventQueueStore {
        var entries = emptyList<QueuedEvent>()
        var failWrite = false
        var failRead = false
        override fun read(): List<QueuedEvent> { if (failRead) throw IOException(); return entries }
        override fun write(entries: List<QueuedEvent>) { if (failWrite) throw IOException(); this.entries = entries }
    }

    @Test fun exactBodyIsDurableBeforeSendAndSurvivesLostResponseAndRestart() = runBlocking {
        val file = File(temporary.root, "queue.json")
        val store = FileEventQueueStore(file)
        val seen = mutableListOf<String>()
        val first = EventOutbox(store, { OfflineQueueSettings() }, {
            assertEquals(body, FileEventQueueStore(file).read().single().body)
            seen += it.body
            throw IOException("response lost after server received request")
        }, now = { 1000L })
        assertNull(first.submit(body, url, 1000L))
        val restarted = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, {
            seen += it.body; EventDeliveryResponse(200, """{"user":{"uid":"obsolete"},"campaigns":[{}]}""")
        }, now = { 2000L })
        assertEquals(1, restarted.pendingCount())
        restarted.flush()
        assertEquals(listOf(body, body), seen)
        assertEquals(0, restarted.pendingCount())
        assertTrue(FileEventQueueStore(file).read().isEmpty())
    }

    @Test fun aFailedHeadPausesTheWholeFiftyEntryQueueWithoutOvertaking() = runBlocking {
        for (networkFailure in listOf(false, true)) {
            val store = Store().apply { entries = (0 until 50).map {
                QueuedEvent(body = "event-$it", url = url, createdAtMillis = 1000L)
            } }
            val seen = mutableListOf<String>()
            val queue = EventOutbox(store, { OfflineQueueSettings() }, {
                seen += it.body
                if (networkFailure) throw IOException("offline")
                EventDeliveryResponse(503, "")
            }, now = { 1000L })
            repeat(50) { queue.flush(force = false) }
            assertEquals("One failed head must pause every later entry", listOf("event-0"), seen)
        }
    }

    @Test fun restartedQueueIgnoresAnObsoletePersistedRetryDeadline() = runBlocking {
        val file = File(temporary.root, "old-clock.json")
        file.writeText("""[{"id":"legacy","body":"saved","url":"$url","createdAtMillis":1000,"nextAttemptAtMillis":9223372036854775807}]""")
        var sends = 0
        val queue = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, {
            sends++; EventDeliveryResponse(204, "")
        }, now = { 1000L })
        queue.flush(force = false)
        assertEquals(1, sends)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun expiredQueueFilesFromOldApiKeySectionsAreRemovedWithoutTouchingRecentWork() {
        val now = System.currentTimeMillis()
        val day = 24 * 60 * 60 * 1000L
        fun file(hash: Char, age: Long, suffix: String = ".json") =
            File(temporary.root, hash.toString().repeat(64) + suffix).apply {
                writeText("[]")
                assertTrue(setLastModified(now - age))
            }
        val current = file('a', 8 * day)
        val expired = file('b', 8 * day)
        val abandoned = file('c', 8 * day, ".json.tmp")
        val recent = file('d', 6 * day)
        val unrelated = File(temporary.root, "host-file").apply { writeText("keep"); setLastModified(now - 8 * day) }
        FileEventQueueStore(current).read()
        assertFalse(expired.exists())
        assertFalse(abandoned.exists())
        assertTrue(current.exists())
        assertTrue(recent.exists())
        assertTrue(unrelated.exists())
    }

    @Test fun sharedPauseUsesFlutterScheduleAndMonotonicTime() = runBlocking {
        var wall = 1000L
        var tick = 0L
        var sends = 0
        val store = Store().apply { entries = (0 until 50).map {
            QueuedEvent(body = "event-$it", url = url, createdAtMillis = 1000L)
        } }
        val queue = EventOutbox(store, { OfflineQueueSettings() }, {
            sends++; assertEquals("event-0", it.body); throw IOException()
        }, now = { wall }, retryClock = { tick }, jitter = { 0.5 })
        for ((index, delay) in listOf(5000L, 15000L, 45000L, 120000L, 300000L, 900000L, 900000L).withIndex()) {
            queue.flush(force = false)
            assertEquals(index + 1, sends)
            wall = -31_536_000_000L // A wall-clock correction cannot shorten or extend the pause.
            tick += delay - 1
            repeat(50) { queue.flush(force = false) }
            assertEquals(index + 1, sends)
            tick++
        }
        assertTrue("Network failures do not rewrite server attempt counters", store.entries.all { it.attempts == 0 })
    }

    @Test fun manyOnlineFailuresShareOneInitialPauseWithoutAdvancingTheDeferredSchedule() = runBlocking {
        var tick = 0L
        var sends = 0
        val queue = EventOutbox(Store(), { OfflineQueueSettings() }, {
            sends++; EventDeliveryResponse(503, "")
        }, now = { 1000L }, retryClock = { tick }, jitter = { 0.5 })
        repeat(50) { queue.submit(body, url, 1000L) }
        repeat(50) { queue.flush(force = false) }
        assertEquals(50, sends)
        tick = 5000
        queue.flush(force = false)
        assertEquals(51, sends)
        tick = 9999
        queue.flush(force = false)
        assertEquals(51, sends)
        tick = 10000
        queue.flush(force = false)
        assertEquals(52, sends)
    }

    @Test fun networkRecoveryPiercesOnlyNetworkPauseAndForegroundPiercesServerPause() = runBlocking {
        for (serverFailure in listOf(false, true)) {
            var healthy = false
            var sends = 0
            val store = Store().apply { entries = listOf(QueuedEvent(body = body, url = url, createdAtMillis = 1000L)) }
            val queue = EventOutbox(store, { OfflineQueueSettings() }, {
                sends++
                if (healthy) EventDeliveryResponse(204, "")
                else if (serverFailure) EventDeliveryResponse(503, "") else throw IOException()
            }, now = { 1000L }, retryClock = { 0L }, jitter = { 0.5 })
            queue.flush(force = false)
            healthy = true
            queue.onRequestSucceeded()
            queue.flush(force = false)
            assertEquals(if (serverFailure) 1 else 2, sends)
            if (serverFailure) {
                queue.onForeground()
                queue.flush(force = false)
            }
            assertEquals(2, sends)
            assertEquals(0, queue.pendingCount())
        }
    }

    @Test fun successAfterServerPauseExpiresResetsTheNextFailureToFiveSeconds() {
        var tick = 0L
        val pause = EventRetryPause({ tick }, { 0.5 })
        pause.failed(server = true)
        tick = 4999
        pause.networkRecovered()
        assertEquals(1L, pause.remainingMillis())
        tick = 5000
        pause.networkRecovered()
        assertEquals(0L, pause.remainingMillis())
        pause.failed(server = true)
        assertEquals(5000L, pause.remainingMillis())
    }

    @Test fun flutterBackoffJitterBoundsAndRecoveryResetAreDeterministic() {
        for ((random, expected) in listOf(0.0 to 4000L, 0.5 to 5000L, 0.999999 to 6000L)) {
            val pause = EventRetryPause({ 0L }, { random })
            pause.failed(server = false)
            assertEquals(expected, pause.remainingMillis())
            pause.networkRecovered()
            assertEquals(0, pause.remainingMillis())
            pause.failed(server = true)
            assertEquals(expected, pause.remainingMillis())
            pause.networkRecovered()
            assertEquals(expected, pause.remainingMillis())
            pause.foregroundOrSettingsChanged()
            assertEquals(0, pause.remainingMillis())
        }
    }

    @Test fun transientStatusesRespectBackoffAndPermanentErrorsDoNotLoop() = runBlocking {
        for (status in listOf(408, 429, 500, 503)) {
            var now = 1000L
            var sends = 0
            val stored = Store().apply { entries = listOf(QueuedEvent(body = body, url = url, createdAtMillis = now)) }
            val queue = EventOutbox(stored, { OfflineQueueSettings() }, {
                sends++; EventDeliveryResponse(if (sends == 1) status else 204, "")
            }, now = { now }, retryClock = { now }, jitter = { 0.5 })
            queue.flush(force = false)
            queue.flush(force = false)
            assertEquals(1, sends)
            now += 5000
            queue.flush(force = false)
            assertEquals(2, sends)
            assertEquals(0, queue.pendingCount())
        }
        for (status in listOf(400, 401, 403, 404, 410, 600)) {
            var sends = 0
            val failures = mutableListOf<Exception>()
            val queue = EventOutbox(Store(), { OfflineQueueSettings() }, { sends++; EventDeliveryResponse(status, "private error") },
                onError = { failures += it })
            assertNull(queue.submit(body, url, System.currentTimeMillis()))
            queue.flush()
            assertEquals(1, sends)
            assertEquals(0, queue.pendingCount())
            assertEquals(status, (failures.single() as EventHttpFailure).status)
            assertFalse(failures.single().toString().contains("private error"))
        }
    }

    @Test fun serverFailureBudgetCountsOnlyDeferredHttpFailuresAndSurvivesRestart() = runBlocking {
        for (status in listOf(408, 429, 500, 503, 599)) {
            val file = File(temporary.root, "budget-$status.json")
            var networkFailure = false
            var sends = 0
            fun queue() = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, {
                sends++
                if (networkFailure) throw IOException("offline")
                EventDeliveryResponse(status, "")
            }, now = { 1000L })
            queue().submit(body, url, 1000L)
            assertEquals("The online failure is outside the queue retry budget", 0,
                FileEventQueueStore(file).read().single().attempts)
            for (count in 1..4) {
                queue().flush()
                assertEquals(count, FileEventQueueStore(file).read().single().attempts)
                networkFailure = true
                repeat(6) { queue().flush() }
                assertEquals("Network failures neither increment nor reset server failures", count,
                    FileEventQueueStore(file).read().single().attempts)
                networkFailure = false
            }
            queue().flush()
            assertTrue("The fifth deferred server failure removes the entry", FileEventQueueStore(file).read().isEmpty())
            val before = sends
            queue().flush()
            assertEquals(before, sends)
        }
    }

    @Test fun exhaustedServerBudgetDoesNotBlockTheFollowingEvent() = runBlocking {
        val store = Store().apply { entries = listOf(
            QueuedEvent(body = "exhausted", url = url, createdAtMillis = 1000L, attempts = 4),
            QueuedEvent(body = "following", url = url, createdAtMillis = 1000L),
        ) }
        val seen = mutableListOf<String>()
        val queue = EventOutbox(store, { OfflineQueueSettings() }, {
            seen += it.body
            EventDeliveryResponse(if (it.body == "exhausted") 503 else 204, "")
        }, now = { 1000L })
        queue.flush()
        assertEquals(listOf("exhausted", "following"), seen)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun defaultQueueKeepsNewestFiveHundredAndExpiresAtSevenDays() = runBlocking {
        var now = 1000L
        val store = Store()
        var deliveries = 0
        val queue = EventOutbox(store, { OfflineQueueSettings() }, {
            deliveries++
            throw IOException("offline")
        }, now = { now })
        repeat(501) { index ->
            queue.submit("event-$index", url, now)
            now++
        }
        assertEquals(500, queue.pendingCount())
        assertEquals("event-1", store.entries.first().body)
        assertEquals("event-500", store.entries.last().body)
        now = 1500L + 7 * 24 * 60 * 60 * 1000L - 1
        assertEquals(1, queue.pendingCount())
        now++
        assertEquals(0, queue.pendingCount())
        val before = deliveries
        queue.flush()
        assertEquals(before, deliveries)
    }

    @Test fun ttlAndOverflowDropOldestWithoutRebuildingRetainedBodies() = runBlocking {
        var now = 1000L
        var online = false
        val seen = mutableListOf<String>()
        val store = Store()
        val queue = EventOutbox(store, { OfflineQueueSettings(maxEntries = 2, maxAgeMillis = 7000) }, {
            if (!online) throw IOException()
            seen += it.body; EventDeliveryResponse(204, "")
        }, now = { now })
        queue.submit("oldest", url, now)
        now++
        queue.submit("middle", url, now)
        now++
        queue.submit("newest", url, now)
        assertEquals(listOf("middle", "newest"), store.entries.map { it.body })
        online = true
        now += 7000
        queue.flush()
        assertTrue(seen.isEmpty())
        assertEquals(0, queue.pendingCount())
    }

    @Test fun expirationOverflowAndAttemptLimitDropsAreReportedWithoutEventData() = runBlocking {
        var now = 1000L
        val reports = mutableListOf<Exception>()
        val store = Store().apply { entries = listOf(
            QueuedEvent(body = "EXPIRED-SECRET", url = url, createdAtMillis = 0L),
            QueuedEvent(body = "OVERFLOW-SECRET", url = url, createdAtMillis = 999L),
            QueuedEvent(body = "REJECTED-SECRET", url = url, createdAtMillis = 1000L, attempts = 4),
        ) }
        val queue = EventOutbox(store, { OfflineQueueSettings(maxEntries = 1, maxAgeMillis = 1000L) }, {
            EventDeliveryResponse(503, "BODY-SECRET")
        }, now = { now }, onError = { reports += it })
        queue.flush()
        assertEquals(0, queue.pendingCount())
        val diagnostics = reports.joinToString("\n")
        for (reason in listOf("expired", "overflow", "attempt-limit"))
            assertTrue("Missing drop diagnostic: $reason", diagnostics.contains(reason))
        assertFalse(diagnostics.contains("SECRET"))
        val count = reports.size
        queue.pendingCount()
        queue.flush()
        assertEquals("Dropped entries are not reported again", count, reports.size)
    }

    @Test fun refusedReserveWriteSendsOnlineWithoutClaimingPendingDelivery() = runBlocking {
        val store = Store().apply { failWrite = true }
        var sends = 0
        val errors = mutableListOf<Exception>()
        val queue = EventOutbox(store, { OfflineQueueSettings() }, {
            assertEquals(body, it.body)
            sends++; EventDeliveryResponse(204, "accepted")
        }, now = { 1000L }, onError = { errors += it })
        assertEquals("accepted", queue.submit(body, url, 1000L))
        assertEquals(1, sends)
        assertEquals(0, queue.pendingCount())
        assertTrue(store.entries.isEmpty())
        assertTrue(errors.isNotEmpty())
        store.failWrite = false
        queue.flush()
        assertEquals(1, sends)
    }

    @Test fun corruptDiskQueueIsResetReportedOnceAndNewEventsStillDeliver() = runBlocking {
        val file = File(temporary.root, "corrupt.json").apply { writeText("{broken-secret") }
        val errors = mutableListOf<Exception>()
        var sends = 0
        val queue = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, {
            sends++; EventDeliveryResponse(204, "")
        }, now = { 1000L }, onError = { errors += it })
        queue.submit(body, url, 1000L)
        queue.flush()
        assertEquals(1, sends)
        assertEquals(0, queue.pendingCount())
        assertTrue(FileEventQueueStore(file).read().isEmpty())
        assertEquals(1, errors.size)
        assertFalse(errors.single().toString().contains("broken-secret"))
    }

    @Test fun unreadableStorageStillAllowsBestEffortOnlineDelivery() = runBlocking {
        val store = Store().apply { failRead = true }
        var sends = 0
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { sends++; EventDeliveryResponse(204, "") }, now = { 1000L })
        assertEquals("", queue.submit(body, url, 1000L))
        assertEquals(1, sends)
        assertEquals(0, queue.pendingCount())
        store.failRead = false
        queue.flush()
        assertEquals(1, sends)
    }

    @Test fun readIoFailurePreservesTheIntactBacklogUntilStorageRecovers() = runBlocking {
        val store = Store().apply {
            entries = listOf(QueuedEvent(body = "original-backlog", url = url, createdAtMillis = 1000L))
            failRead = true
        }
        val sent = mutableListOf<String>()
        val queue = EventOutbox(store, { OfflineQueueSettings() }, {
            sent += it.body; EventDeliveryResponse(204, "")
        }, now = { 1000L })
        queue.submit(body, url, 1000L)
        assertEquals(listOf(body), sent)
        assertEquals("Read refusal is not corrupt data", "original-backlog", store.entries.single().body)
        store.failRead = false
        queue.flush()
        assertEquals(listOf(body, "original-backlog"), sent)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun clearDuringSendDiscardsResponseAndNeverRequeuesOldBody() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var sends = 0
        val queue = EventOutbox(Store(), { OfflineQueueSettings() }, {
            sends++; entered.complete(Unit); release.await(); EventDeliveryResponse(503, "stale")
        }, now = { 1000L })
        val request = async { queue.submit(body, url, 1000L) }
        withTimeout(15_000) { entered.await() }
        queue.clear()
        release.complete(Unit)
        assertNull(request.await())
        queue.flush()
        assertEquals(1, sends)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun failedClearThrowsAndStillPreventsInProcessRetry() = runBlocking {
        val store = Store()
        var sends = 0
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { sends++; throw IOException() }, now = { 1000L })
        queue.submit(body, url, 1000L)
        store.failWrite = true
        try { queue.clear(); fail("clear must report refused storage") } catch (_: IOException) {}
        store.failWrite = false
        queue.flush()
        assertEquals(1, sends)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun disabledQueueRetainsOldWorkAndNewCallsSendWithoutStorage() = runBlocking {
        val store = Store()
        var configuration = OfflineQueueSettings()
        var sends = 0
        var online = false
        val queue = EventOutbox(store, { configuration }, { sends++; if (!online) throw IOException(); EventDeliveryResponse(204, "") }, now = { 1000L })
        queue.submit(body, url, 1000L)
        configuration = configuration.copy(enabled = false)
        queue.flush()
        assertEquals(1, sends)
        online = true
        assertEquals("", queue.submit("new", url, 1001L))
        assertEquals(1, queue.pendingCount())
        configuration = configuration.copy(enabled = true)
        queue.flush()
        assertEquals(3, sends)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun workerResumesPersistedWorkAndWakeRespectsBackoff() = runBlocking {
        var now = 1000L
        val store = Store().apply { entries = listOf(QueuedEvent(body = body, url = url, createdAtMillis = now)) }
        val delivered = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { delivered.complete(Unit); EventDeliveryResponse(204, "") }, now = { now })
        try {
            queue.start(scope)
            withTimeout(15_000) { delivered.await() }
            queue.flush()
            assertEquals(0, queue.pendingCount())
        } finally { scope.cancel() }
    }
    @Test fun concurrentFreshCallsKeepTheirOwnResponses() = runBlocking {
        val queue = EventOutbox(Store(), { OfflineQueueSettings() }, { EventDeliveryResponse(200, it.body) }, now = { 1000L })
        val results = (1..20).map { id -> async(Dispatchers.Default) { queue.submit("body-$id", url, 1000L) } }.awaitAll()
        assertEquals((1..20).map { "body-$it" }, results)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun clearDropsAnEventStillWaitingBehindAnotherSend() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val storage = Store().apply { entries = listOf(
            QueuedEvent(body = "first", url = url, createdAtMillis = 1000L),
            QueuedEvent(body = "second", url = url, createdAtMillis = 1000L),
        ) }
        val seen = mutableListOf<String>()
        val queue = EventOutbox(storage, { OfflineQueueSettings() }, {
            seen += it.body; entered.complete(Unit); release.await(); EventDeliveryResponse(503, "")
        }, now = { 1000L })
        val draining = async { queue.flush() }
        withTimeout(15_000) { entered.await() }
        queue.clear()
        release.complete(Unit)
        draining.await()
        assertEquals(listOf("first"), seen)
        assertEquals(0, queue.pendingCount())
    }

    @Test fun ackWriteFailureDoesNotResendInProcess() = runBlocking {
        var now = 1000L
        val store = Store()
        var sends = 0
        var online = false
        val queue = EventOutbox(store, { OfflineQueueSettings() }, {
            sends++
            if (!online) throw IOException()
            store.failWrite = true
            EventDeliveryResponse(200, "accepted")
        }, now = { now })
        queue.submit(body, url, now)
        online = true
        queue.flush()
        val acceptedSends = sends
        assertEquals(0, queue.pendingCount())
        store.failWrite = false
        queue.flush()
        assertEquals(acceptedSends, sends)
        assertTrue(store.entries.isEmpty())
    }

    @Test fun permanentHeadDoesNotBlockFollowingRequestsAndOverflowKeepsNewestBodies() = runBlocking {
        val store = Store().apply { entries = listOf(
            QueuedEvent(body = "permanent", url = url, createdAtMillis = 1000L),
            QueuedEvent(body = "retained", url = url, createdAtMillis = 1001L),
        ) }
        val seen = mutableListOf<String>()
        val queue = EventOutbox(store, { OfflineQueueSettings() }, {
            seen += it.body; EventDeliveryResponse(if (it.body == "permanent") 400 else 204, "")
        }, now = { 2000L })
        queue.flush()
        assertEquals(listOf("permanent", "retained"), seen)
        assertEquals(0, queue.pendingCount())

        store.entries = (1..3).map { QueuedEvent(body = "body-$it", url = url, createdAtMillis = 1000L + it) }
        seen.clear()
        val limited = EventOutbox(store, { OfflineQueueSettings(maxEntries = 2) }, {
            seen += it.body; EventDeliveryResponse(204, "")
        }, now = { 2000L })
        limited.flush()
        assertEquals(listOf("body-2", "body-3"), seen)
    }

    @Test fun abandonedUncommittedTemporaryBodyIsRemovedOnRestart() {
        val file = File(temporary.root, "queue.json")
        val abandoned = File(file.path + ".tmp").apply { writeText("private uncommitted body") }
        assertTrue(FileEventQueueStore(file).read().isEmpty())
        assertFalse(abandoned.exists())
    }

    @Test fun freshOnlineEventIsIndependentOfOlderBackoff() = runBlocking {
        val seen = mutableListOf<String>()
        val queue = EventOutbox(Store(), { OfflineQueueSettings() }, {
            seen += it.body
            if (it.body == "older") throw IOException()
            EventDeliveryResponse(200, "fresh response")
        }, now = { 1000L })
        assertNull(queue.submit("older", url, 1000L))
        assertEquals("fresh response", queue.submit("fresh", url, 1001L))
        assertEquals(listOf("older", "fresh"), seen)
        assertEquals(1, queue.pendingCount())
    }

}
