package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.network.ErrorReportLimiter
import ai.gravityfield.gravity_sdk.network.ReportOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class EventOutboxConfigurationProbeTest {
    internal class Fixture(vararg bodies: String) {
        var wall = EventOutbox.MIN_PLAUSIBLE_WALL_CLOCK + 1_000L
        var tick = 0L
        var jitter = 0.5
        var settings = OfflineQueueSettings()
        val store = MemoryEventQueueStore(bodies.mapIndexed { i, body -> queued(body, wall - 100 + i) })
        val sent = mutableListOf<String>()
        val delivered = mutableListOf<String>()
        val reports = mutableListOf<QueueReport>()
        val configurationReports = mutableListOf<QueueReport.ConfigurationPause>()
        private val limiter = ErrorReportLimiter(now = { tick })
        var answer: suspend (QueuedEvent) -> EventDeliveryResponse = { status(403) }
        val queue = EventOutbox(store, { settings }, { entry ->
            sent += entry.body
            tick++ // A response is later than its send start; tests advance time between requests explicitly.
            answer(entry).also { if (it.status in 200..299) delivered += entry.body }
        }, now = { wall }, retryClock = { tick }, jitter = { jitter },
            dispatcher = Dispatchers.Unconfined, sleep = { tick += it }, onReport = { report ->
                reports += report
                // As in production, each pause reaches the reporter; its launch limiter owns deduplication.
                if (report is QueueReport.ConfigurationPause) {
                    limiter.begin("Event queue configuration refused: HTTP ${report.status}", "")?.let {
                        configurationReports += report
                        limiter.complete(it, ReportOutcome.DELIVERED)
                    }
                }
            })

        suspend fun pass() = queue.flush(force = false)
        suspend fun endPause() { tick += queue.pauseRemainingMillis() }
        fun drops() = reports.filterIsInstance<QueueReport.Dropped>()
        fun marks(): Map<*, *> = field("refusalMarks") as? Map<*, *> ?: emptyMap<String, Long>()
        fun evidence(): Long? = field("lastEventDeliveredAt") as? Long
        fun markField(body: String, name: String): Any? {
            val mark = marks()[store.entries.single { it.body == body }.id] ?: return null
            if (mark is Long) return if (name == "markedAt") mark else null
            return mark.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(mark)
        }
        fun retryAt(body: String) = markField(body, "retryAt") as? Long
        private fun field(name: String): Any? = EventOutbox::class.java.declaredFields
            .firstOrNull { it.name == name }?.apply { isAccessible = true }?.get(queue)
    }

    @Test fun badEventFirstIsSkippedThenDropped() = runBlocking {
        val f = Fixture("A", "B", "C")
        f.answer = { if (it.body == "A") status(403) else ok() }
        f.pass()
        assertEquals(listOf("A"), f.sent)
        assertEquals(60_000L, f.queue.pauseRemainingMillis())
        assertEquals(PauseKind.CONFIGURATION, f.queue.pauseKind())
        assertTrue(f.drops().isEmpty())
        f.endPause(); f.pass()
        assertEquals(listOf("A", "B", "C", "A"), f.sent)
        assertEquals(listOf("B", "C"), f.delivered)
        assertTrue(f.store.entries.isEmpty())
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 403)), f.drops())
        assertEquals(listOf(QueueReport.ConfigurationPause(403)), f.configurationReports)
        assertNull(f.queue.pauseKind())
        assertTrue(f.marks().isEmpty())
    }

    @Test fun generalRefusalDropsNothing() = runBlocking {
        val f = Fixture()
        f.answer = { ok() }
        f.queue.submit("before1", f.wall); f.queue.submit("before2", f.wall)
        for (body in listOf("A", "B", "C")) {
            val reservation = f.queue.reserve(body, f.wall++, f.queue.epoch)!!
            f.queue.release(reservation)
        }
        f.sent.clear(); f.delivered.clear()
        f.answer = { status(403) }
        for (pause in listOf(60_000L, 120_000L, 300_000L, 900_000L)) {
            f.pass()
            assertEquals(pause, f.queue.pauseRemainingMillis())
            assertEquals(3, f.store.entries.size)
            assertTrue(f.drops().isEmpty())
            assertTrue(f.store.entries.all { it.attempts == 0 && it.firstServerFailureAtMillis == null })
            f.endPause()
        }
        assertEquals(listOf("A", "B", "C", "A"), f.sent)
        assertEquals(1, f.configurationReports.size)
        f.answer = { ok() }; f.pass()
        assertEquals(listOf("A", "B", "C"), f.delivered)
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.drops().isEmpty())
    }

    @Test fun singleEntryWaitsUntilAnotherEventIsDelivered() = runBlocking {
        val f = Fixture("A")
        f.answer = { if (it.body == "A") status(404) else ok() }
        f.pass(); f.endPause(); f.pass()
        assertEquals(120_000L, f.queue.pauseRemainingMillis())
        assertTrue(f.drops().isEmpty())
        f.tick++
        assertEquals("{}", f.queue.submit("N", f.wall))
        assertNull(f.queue.pauseKind())
        f.pass()
        assertEquals(listOf("N"), f.delivered)
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 404)), f.drops())
        assertTrue(f.store.entries.isEmpty())
    }

    @Test fun onlyEventSuccessIsEvidence() = runBlocking {
        val f = Fixture("A")
        f.pass()
        // Successful /visit and /choose reach the outbox through this signal, never submit().
        f.queue.onRequestSucceeded(); f.queue.onRequestSucceeded()
        assertEquals(PauseKind.CONFIGURATION, f.queue.pauseKind())
        f.endPause(); f.pass()
        assertNull(f.evidence())
        assertTrue(f.drops().isEmpty())
        assertEquals(120_000L, f.queue.pauseRemainingMillis())
        assertEquals(listOf("A"), f.store.entries.map { it.body })
    }

    @Test fun onlineRefusalQueuesWithMark() = runBlocking {
        val f = Fixture("A")
        f.pass()
        val before = f.queue.pauseRemainingMillis()
        assertNull(f.queue.submit("N", f.wall))
        assertEquals(listOf("A", "N"), f.store.entries.map { it.body })
        assertEquals(f.store.entries.map { it.id }.toSet(), f.marks().keys)
        assertEquals(before - 1, f.queue.pauseRemainingMillis())
        assertTrue(f.drops().isEmpty())
    }

    @Test fun onlineDeliveryEndsConfigurationPause() = runBlocking {
        val f = Fixture("A")
        f.pass()
        val reservation = f.queue.reserve("N", f.wall, f.queue.epoch)!!
        try {
            assertNull(f.queue.sendReserved(reservation, "N"))
            f.answer = { if (it.body == "N") ok() else status(403) }
            assertEquals("{}", f.queue.sendReserved(reservation, "N"))
        } finally { f.queue.release(reservation) }
        assertNull(f.queue.pauseKind())
        assertEquals(f.tick - 1L, f.evidence())
        f.pass()
        assertTrue(f.store.entries.isEmpty())
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 403)), f.drops())
        f.queue.submit("next", f.wall)
        assertEquals("An online delivery resets the configuration ladder", 60_000L, f.queue.pauseRemainingMillis())
    }

    @Test fun onlineRetryCanBeConvicted() = runBlocking {
        val f = Fixture()
        val reservation = f.queue.reserve("A", f.wall, f.queue.epoch)!!
        try {
            assertNull(f.queue.sendReserved(reservation, "A"))
            f.answer = { if (it.body == "N") ok() else status(403) }
            f.tick++
            f.queue.submit("N", f.wall)
            assertNull(f.queue.sendReserved(reservation, "A"))
        } finally { f.queue.release(reservation) }
        assertTrue(f.store.entries.isEmpty())
        assertNull(f.queue.pauseKind())
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 403)), f.drops())
    }

    @Test fun onlineDeliveryWakesThePausedQueue() = runBlocking {
        val f = Fixture("A")
        f.pass()
        f.answer = { if (it.body == "N") ok() else status(403) }
        val drained = CompletableDeferred<Unit>()
        f.queue.idleWaitForTests = { if (it == null) drained.complete(Unit) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            f.queue.start(scope)
            // Do not release a reservation or flush: only the online 2xx wakes the paused loop.
            f.settings = OfflineQueueSettings(enabled = false)
            f.answer = {
                f.settings = OfflineQueueSettings()
                if (it.body == "N") ok() else status(403)
            }
            f.tick++
            f.queue.submit("N", f.wall)
            withTimeout(1_000L) { drained.await() }
            assertTrue(f.store.entries.isEmpty())
            assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 403)), f.drops())
        } finally { f.queue.stop(); scope.cancel() }
    }

    @Test fun flappingServer() = runBlocking {
        val f = Fixture("A", "B", "C", "D", "E")
        f.answer = { if (it.body in setOf("A", "D")) status(403) else ok() }
        val pauses = mutableListOf<Long>()
        f.pass(); pauses += f.queue.pauseRemainingMillis()
        f.endPause(); f.pass(); pauses += f.queue.pauseRemainingMillis()
        assertEquals(listOf("A", "B", "C", "D"), f.sent)
        assertTrue(f.drops().isEmpty())
        f.endPause(); f.pass()
        assertEquals(listOf("A", "B", "C", "D", "E", "A", "D"), f.sent)
        assertEquals(listOf("B", "C", "E"), f.delivered)
        assertEquals(listOf(60_000L, 60_000L), pauses)
        assertEquals(2, f.reports.count { it is QueueReport.ConfigurationPause })
        assertEquals(listOf(QueueReport.ConfigurationPause(403)), f.configurationReports)
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 2, 403)), f.drops())
        assertTrue(f.store.entries.isEmpty())
        assertNull(f.queue.pauseKind())
    }

    @Test fun staleEvidenceDoesNotConvict() = runBlocking {
        val f = Fixture("A", "B")
        f.answer = { if (it.body == "A") status(403) else ok() }
        f.pass(); f.endPause()
        f.queue.setForeground(false); f.pass() // B is the only send of this pass.
        assertEquals(listOf("B"), f.delivered)
        f.tick += 601_000L
        f.pass()
        assertTrue(f.drops().isEmpty())
        assertEquals(listOf("A"), f.store.entries.map { it.body })
        assertEquals(60_000L, f.queue.pauseRemainingMillis())
        assertEquals(f.tick, f.markField("A", "markedAt"))
    }

    @Test fun evidenceWindowIncludesTenMinutesExactly() = runBlocking {
        val f = Fixture("A")
        f.pass()
        f.answer = { if (it.body == "N") ok() else status(403) }
        f.tick++
        f.queue.submit("N", f.wall)
        f.tick = f.evidence()!! + 599_999L // The A response takes one more millisecond.
        f.pass()
        assertTrue(f.store.entries.isEmpty())
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 403)), f.drops())
    }

    @Test fun refusalOverwritesTheMarkAndAnOlderSuccessCannotConvict() = runBlocking {
        val f = Fixture("A")
        f.pass()
        f.answer = { if (it.body == "N") ok() else status(403) }
        f.tick++
        f.queue.submit("N", f.wall)
        f.tick += 601_000L; f.pass()
        val lastMark = f.tick
        assertEquals(lastMark, f.markField("A", "markedAt"))
        f.endPause(); f.pass()
        assertTrue(f.drops().isEmpty())
        assertEquals(120_000L, f.queue.pauseRemainingMillis())
        assertEquals(f.tick, f.markField("A", "markedAt"))
    }

    @Test fun markDiesWithItsEntry() = runBlocking {
        for (prune in listOf("expiry", "overflow")) {
            val f = Fixture("A")
            f.pass()
            assertEquals(1, f.marks().size)
            if (prune == "expiry") {
                f.wall += f.settings.maxAgeMillis
                assertEquals(0, f.queue.pendingCount())
                assertEquals(listOf(QueueReport.Dropped(DropReason.EXPIRED, 1)), f.drops())
            } else {
                f.settings = OfflineQueueSettings(maxEntries = 1)
                val reservation = f.queue.reserve("B", f.wall, f.queue.epoch)!!
                f.queue.release(reservation)
                assertEquals(listOf("B"), f.store.entries.map { it.body })
                assertEquals(listOf(QueueReport.Dropped(DropReason.OVERFLOW, 1)), f.drops())
            }
            assertTrue("A pruned mark must not leak: $prune", f.marks().isEmpty())
        }
    }

    @Test fun convictionDeleteFailureUsesRejectionPathWithoutResending() = runBlocking {
        val f = Fixture("A", "B")
        f.answer = { entry ->
            if (entry.body == "B") ok() else {
                if (f.sent.count { it == "A" } == 2) f.store.failWrite = true
                status(403)
            }
        }
        f.pass(); f.endPause(); f.pass()
        assertEquals(listOf("A", "B", "A"), f.sent)
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 403)), f.drops())
        assertTrue(f.reports.filterIsInstance<QueueReport.StorageFailure>().all { it.operation == StorageOperation.DELETE })
        assertTrue(f.reports.any { it is QueueReport.StorageFailure })
        assertTrue(f.marks().isEmpty())
        f.store.failWrite = false
        f.tick += 60_000L; f.pass()
        assertEquals("The in-memory deletion is persisted, never replayed", listOf("A", "B", "A"), f.sent)
        assertTrue(f.store.entries.isEmpty())
    }

    @Test fun onlineDeliveryKeepsOverloadAndRetryAfterPauses() = runBlocking {
        for (failure in listOf(status(408), status(429), status(502), status(503), status(504),
                status(520), status(521), status(522), status(523), status(524), status(525), status(526), status(527), status(530),
                status(503, listOf("60")), status(429, listOf("60")))) {
            val f = Fixture("A")
            f.answer = { if (it.body == "A") failure else ok() }
            f.pass()
            val kind = f.queue.pauseKind()
            val remaining = f.queue.pauseRemainingMillis()
            f.queue.submit("N", f.wall)
            assertEquals(f.tick - 1L, f.evidence())
            assertEquals(kind, f.queue.pauseKind())
            assertEquals(remaining - 1, f.queue.pauseRemainingMillis())
            f.pass()
            assertEquals(listOf("A", "N"), f.sent)
            assertTrue(f.marks().isEmpty())
        }
    }

    @Test fun unqueuedSendRecordsEvidence() = runBlocking {
        for (mode in listOf("disabled", "oversized", "failed-write")) {
            val f = Fixture("A")
            f.pass()
            f.answer = { if (it.body == "A") status(403) else ok() }
            val body = if (mode == "oversized") "N".repeat(65_537) else "N"
            if (mode == "disabled") f.settings = OfflineQueueSettings(enabled = false)
            if (mode == "failed-write") f.store.failNextWrites = 1
            f.tick++
            assertEquals("{}", f.queue.submit(body, f.wall))
            assertEquals(mode, f.tick - 1L, f.evidence())
            assertNull(mode, f.queue.pauseKind())
            assertEquals(listOf("A"), f.store.entries.map { it.body })
            f.settings = OfflineQueueSettings()
            if (mode == "failed-write") f.tick += 1_000L // Existing storage retry backoff.
            f.pass()
            assertTrue(mode, f.store.entries.isEmpty())
            assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 403)), f.drops())
        }
    }

    @Test fun unqueuedRefusalDoesNotSetMarkOrPause() = runBlocking {
        val f = Fixture()
        f.settings = OfflineQueueSettings(enabled = false)
        assertNull(f.queue.submit("N", f.wall))
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.marks().isEmpty())
        assertNull(f.evidence())
        assertNull(f.queue.pauseKind())
        assertEquals(listOf<QueueReport>(QueueReport.ConfigurationRefused(403)), f.reports)
    }

    @Test fun backgroundPassProbesOneUnmarkedEntry() = runBlocking {
        val f = Fixture("A", "B", "C")
        f.answer = { if (it.body == "A") status(403) else ok() }
        f.pass(); f.endPause()
        f.queue.setForeground(false); f.queue.wake(); f.pass()
        assertEquals(listOf("A", "B"), f.sent)
        assertEquals(listOf("B"), f.delivered)
        assertEquals(listOf("A", "C"), f.store.entries.map { it.body })
        assertTrue(f.drops().isEmpty())
        assertNull(f.queue.pauseKind())
    }

    @Test fun poisonServerEventRetriesPersonallyUntilItsBudgetIsSpent() = runBlocking {
        val f = Fixture("X", "A", "B", "C")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass()
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
        assertEquals(1, f.store.entries.first().attempts)
        val firstFailure = f.store.entries.first().firstServerFailureAtMillis!!
        f.endPause(); f.pass()
        assertEquals(listOf("X", "A", "B", "C", "X"), f.sent)
        assertEquals(listOf("A", "B", "C"), f.delivered)
        assertNull(f.queue.pauseKind())
        assertEquals(2, f.store.entries.single().attempts)
        assertEquals(5_000L, f.retryAt("X")!! - f.tick)
        for (delay in listOf(15_000L, 45_000L, 120_000L, 300_000L, 900_000L, 1_800_000L, 1_800_000L)) {
            f.tick = f.retryAt("X")!!
            // The first personal repeats use the same evidence; refresh only once it has expired.
            if (f.tick - f.evidence()!! > 600_000L) f.queue.submit("healthy", f.wall)
            f.pass()
            assertNull(f.queue.pauseKind())
            assertEquals(delay, f.retryAt("X")!! - f.tick)
        }
        assertEquals(9, f.store.entries.single().attempts)
        assertTrue(f.drops().isEmpty())
        f.wall = firstFailure + 86_400_000L
        f.tick = f.retryAt("X")!!
        f.queue.submit("healthy", f.wall)
        f.pass()
        assertEquals(listOf(QueueReport.Dropped(DropReason.RETRY_BUDGET, 1, errors = listOf("HTTP 500"))), f.drops())
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.marks().isEmpty())
        assertTrue(f.reports.none { it is QueueReport.ServerIncident })
    }

    @Test fun generalOverloadRetriesTheHeadWithoutMarksOrPersonalTimers() = runBlocking {
        val f = Fixture()
        f.answer = { ok() }
        f.queue.submit("before1", f.wall); f.queue.submit("before2", f.wall)
        for (body in listOf("A", "B", "C")) {
            val reservation = f.queue.reserve(body, f.wall++, f.queue.epoch)!!
            f.queue.release(reservation)
        }
        f.sent.clear(); f.delivered.clear()
        f.answer = { if (it.body == "online") ok() else status(503) }
        for (delay in listOf(5_000L, 15_000L, 45_000L)) {
            f.pass()
            assertEquals(delay, f.queue.pauseRemainingMillis())
            assertTrue(f.drops().isEmpty())
            assertTrue(f.marks().isEmpty())
            f.queue.submit("online", f.wall)
            assertEquals(PauseKind.SERVER, f.queue.pauseKind())
            assertEquals(delay - 1, f.queue.pauseRemainingMillis())
            f.endPause()
        }
        assertEquals(listOf("A", "online", "A", "online", "A", "online"), f.sent)
        assertEquals(listOf(3, 0, 0), f.store.entries.map { it.attempts })
        f.answer = { ok() }; f.pass()
        assertEquals(listOf("A", "B", "C"), f.delivered.filter { it != "online" })
        assertTrue(f.store.entries.isEmpty())
    }

    @Test fun flappingServerFailuresUsePersonalTimers() = runBlocking {
        val f = Fixture("A", "B", "C", "D", "E")
        f.answer = { if (it.body in setOf("A", "D")) status(500) else ok() }
        f.pass()
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
        f.endPause(); f.pass()
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
        f.endPause(); f.pass()
        assertEquals(listOf("A", "B", "C", "D", "E", "A", "D"), f.sent)
        assertEquals(listOf("B", "C", "E"), f.delivered)
        assertEquals(listOf("A", "D"), f.store.entries.map { it.body })
        assertEquals(listOf(2, 2), f.store.entries.map { it.attempts })
        for (body in listOf("A", "D")) {
            assertEquals(5_000L, f.retryAt(body)!! - (f.markField(body, "markedAt") as Long))
        }
        assertNull(f.queue.pauseKind())
        assertTrue(f.reports.isEmpty())
    }

    @Test fun onlineDeliveryEndsServerPause() = runBlocking {
        val f = Fixture("A")
        f.answer = { if (it.body == "A") status(500) else ok() }
        f.pass()
        f.tick++
        f.queue.submit("N", f.wall)
        assertNull(f.queue.pauseKind())
        assertEquals(f.tick - 1L, f.evidence())
        f.pass()
        assertNull(f.queue.pauseKind())
        assertEquals(5_000L, f.retryAt("A")!! - f.tick)
        assertEquals(2, f.store.entries.single().attempts)
        // The next unmarked failure starts at the first queue-wide step.
        f.answer = { status(500) }
        f.queue.submit("new", f.wall)
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
    }

    @Test fun serverAndLocalFailureClassesShareThePersonalRule() = runBlocking {
        for (code in listOf(500, 501, 505, 519, 528, 529, 531, 599, 600, -1)) {
            val f = Fixture("X", "A")
            f.answer = {
                if (it.body != "X") ok()
                else if (code == -1) throw IllegalStateException("local")
                else status(code)
            }
            f.pass(); f.endPause(); f.pass()
            assertNull("HTTP $code", f.queue.pauseKind())
            assertEquals(2, f.store.entries.single().attempts)
            assertEquals(5_000L, f.retryAt("X")!! - f.tick)
            assertEquals(if (code in listOf(-1, 600)) 1 else 0, f.reports.count { it is QueueReport.LocalFailure })
            assertTrue(f.drops().isEmpty())
        }
    }

    @Test fun sandwichEvidenceIsIndependentOfThePreviousFailureKind() = runBlocking {
        for ((first, second) in listOf(500 to 403, 403 to 500)) {
            val f = Fixture("X")
            f.answer = { status(first) }; f.pass()
            f.answer = { if (it.body == "N") ok() else status(second) }
            f.tick++
            f.queue.submit("N", f.wall); f.pass()
            assertNull(f.queue.pauseKind())
            if (second == 403) {
                assertTrue(f.store.entries.isEmpty())
                assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 403)), f.drops())
            } else {
                assertEquals(1, f.store.entries.single().attempts)
                assertEquals(5_000L, f.retryAt("X")!! - f.tick)
                assertEquals(EventFailureKind.SERVER, f.markField("X", "kind"))
            }
        }
    }

    @Test fun staleEvidenceReturnsAPersonalFailureToTheQueuePause() = runBlocking {
        val f = Fixture("X", "A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        assertNull(f.queue.pauseKind())
        f.tick += 601_000L; f.pass()
        assertEquals(PauseKind.SERVER, f.queue.pauseKind())
        assertEquals(5_000L, f.queue.pauseRemainingMillis())
        assertNull(f.retryAt("X"))
        assertEquals(3, f.store.entries.single().attempts)
        assertTrue(f.drops().isEmpty())
    }

    @Test fun expiryWhileCountingAFailureDoesNotLeaveAMark() = runBlocking {
        val f = Fixture("X")
        f.answer = { f.wall += f.settings.maxAgeMillis; status(500) }
        f.pass()
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.marks().isEmpty())
        assertEquals(listOf(QueueReport.Dropped(DropReason.EXPIRED, 1)), f.drops())
    }

    @Test fun configurationRefusalEndsStickyPersonalStateUntilANewerDelivery() = runBlocking {
        for (first in listOf(500, -1)) {
            val f = Fixture("A")
            val reservation = f.queue.reserve("X", f.wall - 200L, f.queue.epoch)!!
            f.answer = {
                if (it.body != "X") ok()
                else if (first == -1) throw IllegalStateException("local") else status(first)
            }
            try {
                f.queue.sendReserved(reservation, "X"); f.endPause(); f.pass()
                f.queue.sendReserved(reservation, "X")
                assertEquals(1, f.markField("X", "personalStep"))
                assertNotNull(f.retryAt("X"))
                // The last success preceded the personal failure, so it cannot convict X now.
                f.answer = { status(403) }; f.queue.sendReserved(reservation, "X")
                assertEquals(PauseKind.CONFIGURATION, f.queue.pauseKind())
                assertEquals(EventFailureKind.CONFIGURATION, f.markField("X", "kind"))
                assertEquals(1, f.markField("X", "personalStep"))
                assertNull(f.retryAt("X"))
                f.endPause()
                f.answer = { status(500) }; f.queue.sendReserved(reservation, "X")
                assertEquals(PauseKind.SERVER, f.queue.pauseKind())
                assertEquals(5_000L, f.queue.pauseRemainingMillis())
                assertNull(f.retryAt("X"))
                // A later delivery restores the strict sandwich; the personal step is kept.
                f.answer = { if (it.body == "X") status(500) else ok() }
                f.tick++
                f.queue.submit("new-proof", f.wall)
                f.queue.sendReserved(reservation, "X")
                assertNull(f.queue.pauseKind())
                assertEquals(15_000L, f.retryAt("X")!! - f.tick)
                assertTrue(f.drops().isEmpty())
            } finally { f.queue.release(reservation) }
        }
    }

    @Test fun configurationChangeResetsMarksAndEvidence() = runBlocking {
        for ((code, delay) in listOf(403 to 60_000L, 500 to 5_000L)) {
            val f = Fixture("X", "A")
            f.answer = { if (it.body == "X") status(code) else ok() }
            f.pass()
            if (code == 500) { f.endPause(); f.pass(); assertNotNull(f.retryAt("X")) }
            else { f.tick++; f.queue.submit("N", f.wall) }
            assertEquals(1, f.marks().size)
            assertNotNull(f.evidence())
            val before = f.store.entries.first().attempts
            f.queue.onConfigurationChanged()
            f.queue.pendingCount() // The next state lock applies a change signalled from any thread.
            assertTrue(f.marks().isEmpty())
            assertNull(f.evidence())
            assertEquals(before, f.store.entries.first().attempts)
            f.pass()
            assertEquals(delay, f.queue.pauseRemainingMillis())
            assertNull(f.retryAt("X"))
            assertTrue(f.drops().isEmpty())
        }
    }

    @Test fun clearQueueResetsMarksAndEvidence() = runBlocking {
        val f = Fixture("X", "A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        assertNotNull(f.retryAt("X")); assertNotNull(f.evidence())
        f.queue.clear()
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.marks().isEmpty())
        assertNull(f.evidence())
        f.answer = { status(403) }
        assertNull(f.queue.submit("new", f.wall))
        assertEquals(60_000L, f.queue.pauseRemainingMillis())
        assertEquals(f.store.entries.single().id, f.marks().keys.single())
        assertTrue(f.drops().isEmpty())
    }

    @Test fun staleGenerationAnswerSetsNoMark() = runBlocking {
        for (code in listOf(403, 200)) {
            val f = Fixture("A")
            f.pass()
            f.answer = { ok() }; f.queue.submit("evidence", f.wall)
            val entered = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val reservation = f.queue.reserve("probe", f.wall, f.queue.epoch)!!
            f.answer = { entered.complete(Unit); answer.await(); status(code) }
            val send = async(Dispatchers.Unconfined) { f.queue.sendReserved(reservation, "probe") }
            try {
                entered.await()
                f.queue.onConfigurationChanged()
                assertNull(f.queue.pauseKind())
                answer.complete(Unit)
                send.await()
                assertTrue(f.marks().isEmpty())
                assertNull("A stale 2xx is not this setup's evidence", f.evidence())
                assertNull(f.queue.pauseKind())
                assertTrue(f.drops().isEmpty())
            } finally { answer.complete(Unit); f.queue.release(reservation) }
        }
    }

    @Test fun clearDuringProbeFlightLeavesNoMark() = runBlocking {
        for (code in listOf(403, 200)) {
            val f = Fixture("A")
            f.pass()
            f.answer = { ok() }; f.queue.submit("evidence", f.wall)
            val entered = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            f.answer = { entered.complete(Unit); answer.await(); status(code) }
            val send = async(Dispatchers.Unconfined) { f.queue.submit("probe", f.wall) }
            entered.await(); f.queue.clear(); answer.complete(Unit)
            assertNull(send.await())
            assertTrue(f.store.entries.isEmpty())
            assertTrue(f.marks().isEmpty())
            assertNull(f.evidence())
            assertNull(f.queue.pauseKind())
            assertTrue(f.drops().isEmpty())
        }
    }

    @Test fun clearDuringUnqueuedDeliveryIgnoresItsEvidence() = runBlocking {
        val f = Fixture("A")
        f.pass()
        val entered = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        f.settings = OfflineQueueSettings(enabled = false)
        f.answer = { entered.complete(Unit); answer.await(); ok() }
        val send = async(Dispatchers.Unconfined) { f.queue.submit("N", f.wall) }
        entered.await(); f.queue.clear(); answer.complete(Unit)
        assertNull(send.await())
        assertTrue(f.marks().isEmpty())
        assertNull(f.evidence())
        assertNull(f.queue.pauseKind())
    }

    @Test fun clearBeforeUnqueuedSendKeepsTheCallersOriginalEpoch() = runBlocking {
        lateinit var queue: EventOutbox
        var clearBeforeSend = true
        queue = EventOutbox(MemoryEventQueueStore(), {
            // The initial epoch check has released state; emulate a clear on another thread
            // before the disabled-queue send starts.
            if (clearBeforeSend) { clearBeforeSend = false; runBlocking { queue.clear() } }
            OfflineQueueSettings(enabled = false)
        }, { ok() }, dispatcher = Dispatchers.Unconfined, retryClock = { 1L })
        assertNull(queue.submit("N", 1_000L))
        val evidence = EventOutbox::class.java.getDeclaredField("lastEventDeliveredAt")
            .apply { isAccessible = true }.get(queue)
        assertNull(evidence)
    }

    @Test fun flushIgnoresPersonalTimersAndKeepsProbeOrder() = runBlocking {
        val f = Fixture("X", "A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        for (delay in listOf(15_000L, 45_000L, 120_000L, 300_000L, 900_000L, 1_800_000L)) {
            f.tick = f.retryAt("X")!!
            if (f.tick - f.evidence()!! > 600_000L) f.queue.submit("healthy", f.wall)
            f.pass()
            assertEquals(delay, f.retryAt("X")!! - f.tick)
        }
        val before = f.sent.size
        f.pass(); assertEquals(before, f.sent.size)
        val reservation = f.queue.reserve("N", f.wall, f.queue.epoch)!!
        f.queue.release(reservation)
        f.answer = { ok() }
        f.queue.flush()
        assertEquals(listOf("N", "X"), f.sent.drop(before))
        assertTrue(f.store.entries.isEmpty())
        assertTrue(f.marks().isEmpty())
    }

    @Test fun flushPreservesPersonalStepAndRespectsRetryAfter() = runBlocking {
        val f = Fixture("X", "A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        f.queue.flush()
        assertEquals(3, f.store.entries.single().attempts)
        assertEquals(15_000L, f.retryAt("X")!! - f.tick)
        f.answer = { status(429, listOf("60")) }
        f.queue.submit("rate-limited", f.wall)
        val before = f.sent.size
        f.answer = { ok() }; f.queue.flush()
        assertEquals(before, f.sent.size)
        assertEquals(PauseKind.RETRY_AFTER, f.queue.pauseKind())
        assertEquals(60_000L, f.queue.pauseRemainingMillis())
    }

    @Test fun restartForgetsPersonalTimersButKeepsTheServerBudget() = runBlocking {
        val f = Fixture("X", "A")
        f.answer = { if (it.body == "X") status(500) else ok() }
        f.pass(); f.endPause(); f.pass()
        assertNotNull(f.retryAt("X"))
        val first = f.store.entries.single().firstServerFailureAtMillis
        val restarted = EventOutbox(f.store, { f.settings }, { status(500) }, now = { f.wall },
            retryClock = { f.tick }, jitter = { 0.5 }, dispatcher = Dispatchers.Unconfined)
        restarted.flush(force = false)
        assertEquals(PauseKind.SERVER, restarted.pauseKind())
        assertEquals(5_000L, restarted.pauseRemainingMillis())
        assertEquals(3, f.store.entries.single().attempts)
        assertEquals(first, f.store.entries.single().firstServerFailureAtMillis)
    }
}
