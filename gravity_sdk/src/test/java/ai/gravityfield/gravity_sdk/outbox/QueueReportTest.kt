package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sentry rules 4–5: no report per queued failure, drops summarized once per pass. */
class QueueReportTest {
    private val day = 86_400_000L
    private val week = 7 * day

    @Test fun repeatedServerFailuresProduceNoPerFailureReports() = runBlocking {
        val reports = mutableListOf<QueueReport>()
        var sends = 0
        val q = EventOutbox(MemoryEventQueueStore(listOf(queued("a"))), { OfflineQueueSettings() }, { sends++; status(503) },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        repeat(3) { q.flush() }
        assertEquals(3, sends)
        assertTrue(reports.none { it is QueueReport.Dropped })
        assertEquals(0, reports.count { it is QueueReport.ServerIncident }) // deferred failures are silent (row 3)
        assertEquals(emptyList<QueueReport>(), reports)
    }

    @Test fun expiredAndOverflowAreOneSummaryPerPass() = runBlocking {
        val now = week + 10_000L
        val old = (1..3).map { queued("old-$it", createdAt = it.toLong()) }
        val fresh = (1..502).map { queued("fresh-$it", createdAt = week + it) }
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(MemoryEventQueueStore(old + fresh), { OfflineQueueSettings() }, { throw IOException("offline") },
            now = { now }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        assertEquals(listOf(QueueReport.Dropped(DropReason.EXPIRED, 3), QueueReport.Dropped(DropReason.OVERFLOW, 2)), reports)
        assertEquals(500, q.pendingCount())
        q.flush()
        assertEquals("Dropped entries are not reported again", 2, reports.size)
    }

    @Test fun rejectedDropsAreOneSummaryPerStatusPerPass() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("a"), queued("b"), queued("c"), queued("d")))
        val reports = mutableListOf<QueueReport>()
        val answers = mapOf("a" to 400, "b" to 422, "c" to 400, "d" to 200)
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(answers.getValue(it.body)) },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        assertTrue(store.entries.isEmpty())
        assertEquals(listOf(
            QueueReport.Dropped(DropReason.REJECTED, 2, 400),
            QueueReport.Dropped(DropReason.REJECTED, 1, 422),
        ), reports)
    }

    @Test fun retryBudgetDropsAreOneSummaryWithAtMostFiveDistinctDescriptions() = runBlocking {
        // Spent on every plan stage: past the current attempt limit and past 10 attempts and 24 h.
        val store = MemoryEventQueueStore((0..7).map { queued("${500 + it}", attempts = 9, firstFailure = 0L) } +
            queued("500", attempts = 9, firstFailure = 0L))
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(it.body.toInt()) },
            now = { day + 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        assertTrue(store.entries.isEmpty())
        val drop = reports.single() as QueueReport.Dropped
        assertEquals(DropReason.RETRY_BUDGET, drop.reason)
        assertEquals(9, drop.count)
        assertEquals(listOf("HTTP 500", "HTTP 501", "HTTP 502", "HTTP 503", "HTTP 504"), drop.errors)
    }

    @Test fun dropSummaryIsSentWhenThePassIsCancelled() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("rejected"), queued("hangs")))
        val reports = mutableListOf<QueueReport>()
        val hanging = CompletableDeferred<Unit>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, {
            if (it.body == "rejected") status(400) else { hanging.complete(Unit); awaitCancellation() }
        }, now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        val pass = launch { q.flush() }
        hanging.await()
        pass.cancel()
        pass.join()
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 400)), reports)
    }

    @Test fun onlineSendDuringALongPassDoesNotTakeThePassDrops() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("rejected-1"), queued("rejected-2"), queued("slow")))
        val reports = java.util.concurrent.CopyOnWriteArrayList<QueueReport>()
        val slowStarted = CompletableDeferred<Unit>()
        val slowGate = CompletableDeferred<Unit>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, {
            when (it.body) {
                "slow" -> { slowStarted.complete(Unit); slowGate.await(); ok() }
                else -> status(400)
            }
        }, now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        val pass = launch { q.flush() }
        slowStarted.await()
        q.submit("online", 1_000L)
        assertEquals("The online send reports only its own drop",
            listOf<QueueReport>(QueueReport.Dropped(DropReason.REJECTED, 1, 400)), reports.toList())
        slowGate.complete(Unit)
        pass.join()
        assertEquals(listOf(
            QueueReport.Dropped(DropReason.REJECTED, 1, 400),
            QueueReport.Dropped(DropReason.REJECTED, 2, 400),
        ), reports.toList())
        assertTrue(store.entries.isEmpty())
    }

    @Test fun dropSummaryIsSentWhenThePassStopsOnAServerFailure() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("rejected"), queued("busy"), queued("later")))
        val reports = mutableListOf<QueueReport>()
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(if (it.body == "rejected") 400 else 503) },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        assertEquals(2, store.entries.size)
        assertEquals(listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 400)), reports)
    }

    @Test fun onlineRejectionIsADropSummaryAndOnlineServerFailureIsOneIncident() = runBlocking {
        val reports = mutableListOf<QueueReport>()
        var answer = 400
        val q = EventOutbox(MemoryEventQueueStore(), { OfflineQueueSettings() }, { status(answer) },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.submit("{}", 1_000L)
        assertEquals(listOf<QueueReport>(QueueReport.Dropped(DropReason.REJECTED, 1, 400)), reports)
        answer = 503
        q.submit("{}", 1_000L)
        q.submit("{}", 1_000L)
        assertEquals("One warning per incident, nothing for entering the queue",
            listOf(QueueReport.Dropped(DropReason.REJECTED, 1, 400), QueueReport.ServerIncident(503, null)), reports)
    }

    @Test fun networkIsSilentTlsIsOneKindAndLocalNamesItsType() = runBlocking {
        val reports = mutableListOf<QueueReport>()
        var failure: Exception = IOException("offline")
        val q = EventOutbox(MemoryEventQueueStore(listOf(queued("a"))), { OfflineQueueSettings() }, { throw failure },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        assertEquals(emptyList<QueueReport>(), reports)
        failure = IOException(SSLHandshakeException("bad certificate"))
        q.flush()
        assertEquals(listOf<QueueReport>(QueueReport.Tls), reports)
        failure = IllegalStateException("local SECRET")
        q.flush()
        assertEquals(listOf(QueueReport.Tls, QueueReport.LocalFailure("IllegalStateException")), reports)
    }

    @Test fun storageWriteFailureIsReportedButNetworkFailureIsNot() = runBlocking {
        val store = MemoryEventQueueStore().apply { failWrite = true }
        val reports = mutableListOf<QueueReport>()
        var sends = 0
        val q = EventOutbox(store, { OfflineQueueSettings() }, { sends++; throw IOException("offline") },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 })
        q.submit("{}", 1_000L)
        assertEquals(1, sends)
        assertTrue(reports.isNotEmpty())
        assertTrue(reports.toString(), reports.all { it == QueueReport.StorageFailure(StorageOperation.WRITE, "IOException") })
    }

    @Test fun sendWithoutQueueReportsByTheCommonRulesWithoutPause() = runBlocking {
        val reports = mutableListOf<QueueReport>()
        var sends = 0
        var answer: () -> EventDeliveryResponse = { status(503) }
        val store = MemoryEventQueueStore()
        val q = EventOutbox(store, { OfflineQueueSettings(enabled = false) }, { sends++; answer() },
            now = { 1_000L }, onReport = { reports += it }, retryClock = { 0L }, jitter = { 0.5 },
            configurationReported = java.util.concurrent.atomic.AtomicBoolean())
        val cases = listOf<Pair<() -> EventDeliveryResponse, QueueReport?>>(
            { status(503) } to QueueReport.ServerIncident(503, null),
            { status(503) } to QueueReport.ServerIncident(503, null),
            { status(429, listOf("120")) } to QueueReport.ServerIncident(429, 120_000L),
            // Nothing is paused without the queue; one configuration report per launch.
            { status(401) } to QueueReport.ConfigurationRefused(401),
            { status(403) } to null,
            { status(400) } to QueueReport.Dropped(DropReason.REJECTED, 1, 400),
            { throw IOException("offline") } to null,
            { throw IOException(SSLHandshakeException("x")) } to QueueReport.Tls,
            { throw IllegalStateException("SECRET") } to QueueReport.LocalFailure("IllegalStateException"),
            { status(499) } to null,
            { ok("done") } to null,
        )
        for ((index, case) in cases.withIndex()) {
            answer = case.first
            val before = reports.size
            q.submit("{}", 1_000L)
            assertEquals("No pause: every call is sent", index + 1, sends)
            assertEquals("case $index", listOfNotNull(case.second), reports.drop(before))
        }
        assertEquals(0, store.writes)
        assertEquals(0, q.pendingCount())
    }

    @Test fun reportCallbackFailuresAreSwallowed() = runBlocking {
        val store = MemoryEventQueueStore(listOf(queued("a")))
        val q = EventOutbox(store, { OfflineQueueSettings() }, { status(400) },
            now = { 1_000L }, onReport = { throw IllegalStateException("reporter down") }, retryClock = { 0L }, jitter = { 0.5 })
        q.flush()
        assertTrue(store.entries.isEmpty())
    }
}
