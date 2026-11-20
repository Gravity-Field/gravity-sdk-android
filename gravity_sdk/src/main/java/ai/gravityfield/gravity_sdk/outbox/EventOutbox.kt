package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class ResolvedEvent(val entry: QueuedEvent, val allowsResponse: Boolean)
internal data class EventDeliveryResponse(val status: Int, val body: String, val retryAfter: List<String> = emptyList())
/**
 * Deferred delivery preserves stored bodies; same-owner anonymous replay may establish a session, never campaigns.
 *
 * [onReport] receives the queue's diagnostics ([QueueReport]); an exception it throws is ignored.
 * A failed delivery is not reported on its own: drops go out as one summary per reason and status
 * for each pass (and for each online send), and a network failure is never reported.
 */
internal class EventOutbox(
    private val store: EventQueueStore,
    private val settings: () -> OfflineQueueSettings,
    private val send: suspend (QueuedEvent) -> EventDeliveryResponse,
    private val now: () -> Long = System::currentTimeMillis,
    private val onReport: (QueueReport) -> Unit = {},
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val withIdentity: suspend (QueuedEvent, (Boolean, Boolean) -> ResolvedEvent?) -> ResolvedEvent? = { _, action -> action(true, false) },
    private val replay: suspend (QueuedEvent, suspend (String) -> QueuedEvent?) -> EventDeliveryResponse? = { entry, _ -> send(entry) },
    retryClock: () -> Long = { System.nanoTime() / 1_000_000 },
    jitter: () -> Double = { kotlin.random.Random.nextDouble() },
) {
    companion object {
        private const val MAX_SERVER_ATTEMPTS = 5

        /**
         * 2026-01-01T00:00:00Z. A wall clock before it is taken as not set yet (a device that has
         * not synced its time): creation times are not clamped to it, so entries keep theirs.
         */
        internal const val MIN_PLAUSIBLE_WALL_CLOCK = 1_767_225_600_000L
        private val outboxes = mutableMapOf<String, EventOutbox>()
        @Synchronized fun open(key: String, create: () -> EventOutbox): EventOutbox = outboxes.getOrPut(key, create)
    }

    private val retryPause = EventRetryPause(retryClock, jitter)
    private val state = Mutex()
    private val drain = Mutex()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private var entries = emptyList<QueuedEvent>()
    private var staged = emptyList<QueuedEvent>()
    private val fresh = mutableSetOf<String>()
    private var loaded = false
    private var dirty = false
    // What the unsaved state does to the disk: a removal only (DELETE) or anything else (WRITE).
    // Reported as the failed step; null once the state is saved.
    private var unsavedOperation: StorageOperation? = null
    // The storage failure already reported since the last successful write.
    private var reportedStorageFailure: StorageOperation? = null
    @Volatile private var generation = 0L
    val epoch: Long get() = generation
    private var storageFailures = 0
    private var storageRetryAt = 0L
    // Prune drops (expired, overflow) not reported yet; guarded by [state], sent by [reportDrops].
    // Send drops belong to the pass or online send that made them (a local DropSummary).
    private val pruneDrops = DropSummary()

    fun wake() { wakeups.trySend(Unit) }
    fun onRequestSucceeded() { retryPause.networkRecovered(); wake() }
    fun onForeground() { retryPause.foregroundOrSettingsChanged(); wake() }
    fun onSettingsChanged() { retryPause.foregroundOrSettingsChanged(); wake() }

    fun start(scope: CoroutineScope): Job = scope.launch(dispatcher) {
        while (isActive) {
            flush(force = false)
            val wait = state.withLock {
                if (!settings().enabled) null
                else if (storageFailures > 0 && storageRetryAt > now()) storageRetryAt - now()
                else if (!loaded || dirty || staged.isNotEmpty()) 1000L
                else if (entries.any { it.id !in fresh }) retryPause.remainingMillis().coerceAtLeast(1L)
                else null
            }
            if (wait == null) wakeups.receive() else withTimeoutOrNull(wait) { wakeups.receive() }
        }
    }

    /** Holds a durable entry out of background delivery while the online caller awaits its session. */
    suspend fun reserve(
        body: String, raisedAtMillis: Long, expectedEpoch: Long, owner: EventOwner? = null,
    ): EventReservation? {
        val entry = QueuedEvent(body = body, createdAtMillis = raisedAtMillis,
            identityLifetime = owner?.token, identityProcess = owner?.process, identityVersion = owner?.version ?: 0)
        try {
            return withContext(dispatcher) {
                try { reserveLocked(entry, expectedEpoch) } finally { reportDrops() }
            }
        } catch (cancelled: CancellationException) {
            release(EventReservation(entry.id, expectedEpoch, false))
            throw cancelled
        }
    }

    private suspend fun reserveLocked(entry: QueuedEvent, expectedEpoch: Long): EventReservation? =
        state.withLock {
            if (generation != expectedEpoch || !settings().enabled) return@withLock null
            fresh.add(entry.id)
            staged = staged + entry
            val durable = persistSafely()
            if (durable && entries.none { it.id == entry.id }) {
                fresh.remove(entry.id)
                return@withLock null
            }
            if (!durable) {
                // This entry never reached disk. Do not claim it as pending or replay it
                // after the caller's best-effort online attempt.
                entries = entries.filterNot { it.id == entry.id }
                staged = staged.filterNot { it.id == entry.id }
            }
            EventReservation(entry.id, generation, durable, entry.takeUnless { durable })
        }

    suspend fun release(reservation: EventReservation) = withContext(NonCancellable + dispatcher) {
        state.withLock { fresh.remove(reservation.id) }
        wake()
    }

    suspend fun sendReserved(reservation: EventReservation, body: String): String? = withContext(dispatcher) {
        val sendDrops = DropSummary()
        try { sendReservedNow(reservation, body, sendDrops) } finally { reportDrops(sendDrops) }
    }

    private suspend fun sendReservedNow(reservation: EventReservation, body: String, sendDrops: DropSummary): String? {
        reservation.unpersisted?.let { original ->
            val resolved = ResolvedEvent(original.resolveUser(body, allowAnonymous = true), true)
            if (generation != reservation.epoch) return null
            val response = sendWithoutQueue(resolved.entry)
            return response.takeIf { resolved.allowsResponse && generation == reservation.epoch }
        }
        val resolved = resolveBody(reservation.id, body, reservation.epoch, live = true) ?: return null
        return attempt(resolved.entry, reservation.epoch, sendDrops).body.takeIf { resolved.allowsResponse }
    }

    private suspend fun resolveBody(id: String, proposed: String, owner: Long, live: Boolean = false): ResolvedEvent? = state.withLock {
        if (generation != owner) return@withLock null
        val current = entries.firstOrNull { it.id == id } ?: return@withLock null
        withIdentity(current) { matches, terminal ->
            val known = current.hasUserIdentity()
            val updated = when {
                live -> current.resolveUser(proposed, allowAnonymous = true)
                known -> current.resolveUser(proposed, allowAnonymous = false)
                current.finalAnonymous || terminal -> current.copy(finalAnonymous = true)
                !matches -> current // setUser invalidates only this process; restart may still bind.
                else -> current.copy(body = proposed)
            }
            if (updated != current) {
                entries = entries.map { if (it.id == updated.id) updated else it }
                markDirty(StorageOperation.WRITE)
            }
            if (!persistSafely()) {
                // Binding is not accepted in memory until its exact body is durable.
                entries = entries.map { if (it.id == id) current else it }
                markDirty(StorageOperation.WRITE)
                null
            } else entries.firstOrNull { it.id == id }?.let {
                ResolvedEvent(it, live || known || (matches && !it.finalAnonymous))
            }
        }
    }

    suspend fun submit(
        body: String, raisedAtMillis: Long, expectedEpoch: Long = epoch, owner: EventOwner? = null,
    ): String? = withContext(dispatcher) {
        if (state.withLock { generation != expectedEpoch }) return@withContext null
        if (!settings().enabled) {
            val entry = QueuedEvent(body = body, createdAtMillis = raisedAtMillis)
            val response = sendWithoutQueue(entry)
            return@withContext state.withLock { response.takeIf { generation == expectedEpoch } }
        }
        val reservation = reserve(body, raisedAtMillis, expectedEpoch, owner) ?: return@withContext null
        try {
            sendReserved(reservation, body)
        } finally { release(reservation) }
    }

    /** force bypasses backoff for a host's explicit flush, never the enabled setting. */
    suspend fun flush(force: Boolean = true) = withContext(dispatcher) {
        drain.withLock {
            if (force) state.withLock { retryPause.reset() }
            drainLocked(force)
        }
        Unit
    }

    suspend fun pendingCount(): Int = withContext(dispatcher) {
        try {
            state.withLock {
                persistSafely()
                (entries + staged).size
            }
        } finally { reportDrops() }
    }

    /** Invalidates snapshots before the disk write, so failure cannot restart an old send in-process. */
    suspend fun clear() = withContext(dispatcher) {
        state.withLock {
            generation++
            retryPause.reset()
            entries = emptyList()
            staged = emptyList()
            fresh.clear()
            loaded = true
            markDirty(StorageOperation.WRITE)
            try {
                store.clear() // Entries kept for a newer schema go too (row 13).
                saved()
            } catch (error: Exception) {
                storageFailed(error)
                throw error
            } finally { wake() }
        }
    }

    /**
     * One send outside the queue (queue disabled, entry not durable): no pause and no attempt
     * count, but the failure is reported by the same rules as a queued one (row 14).
     */
    private suspend fun sendWithoutQueue(entry: QueuedEvent): String? {
        val response = try {
            send(entry)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            reportUnqueued(null, error)
            return null
        }
        if (response.status in 200..299) return response.body
        reportUnqueued(response, null)
        return null
    }

    private fun reportUnqueued(response: EventDeliveryResponse?, error: Exception?) {
        val failure = classifyEventDelivery(response, error, now()) ?: return
        when (failure.kind) {
            EventFailureKind.NETWORK -> if (failure.tls) report(QueueReport.Tls)
            EventFailureKind.SERVER, EventFailureKind.RETRY_AFTER ->
                report(QueueReport.ServerIncident(failure.status, failure.retryAfterMillis))
            EventFailureKind.CONFIGURATION -> report(QueueReport.ConfigurationPause(failure.status ?: 0))
            EventFailureKind.REJECTED -> report(QueueReport.Dropped(DropReason.REJECTED, 1, failure.status))
            EventFailureKind.LOCAL -> report(QueueReport.LocalFailure(failureDescription(response, error)))
        }
    }

    private data class AttemptResult(val body: String? = null, val stop: Boolean = false)

    /**
     * One pass. The prune's drops go out as soon as it is done (a long pass may take a while);
     * the drops of its sends go out as one summary of this pass when it ends, however it ends.
     */
    private suspend fun drainLocked(force: Boolean) {
        val passDrops = DropSummary()
        try {
            var pruned = false
            while (settings().enabled) {
                val lease = state.withLock {
                    if (!force && storageFailures > 0 && storageRetryAt > now()) return@withLock null
                    if (!persistSafely()) return@withLock null
                    if (retryPause.remainingMillis() > 0) return@withLock null
                    val head = entries.firstOrNull { it.id !in fresh }
                        ?: return@withLock null
                    head to generation
                }
                if (!pruned) { pruned = true; reportDrops() }
                if (lease == null) return
                if (attempt(lease.first, lease.second, passDrops, deferred = true).stop) return
            }
        } finally { reportDrops(passDrops) }
    }

    private suspend fun attempt(entry: QueuedEvent, owner: Long, drops: DropSummary, deferred: Boolean = false): AttemptResult {
        if (state.withLock { generation != owner || entries.none { it.id == entry.id } }) return AttemptResult(stop = true)
        var response: EventDeliveryResponse? = null
        var failure: Exception? = null
        try {
            response = if (deferred) replay(entry) { proposed -> resolveBody(entry.id, proposed, owner)?.entry } else send(entry)
        } catch (error: CancellationException) {
            withContext(NonCancellable + dispatcher) { state.withLock { retry(entry, owner, drops, pause = deferred) } }
            throw error
        } catch (error: Exception) {
            failure = error
        }
        val retryable = response?.let { it.status == 408 || it.status == 429 || it.status in 500..599 }
            ?: (failure !is IllegalArgumentException && failure !is java.net.URISyntaxException)
        val succeeded = response != null && response.status in 200..299
        // Server failures are not reported one by one (row 3); a drop goes into the summary.
        if (failure != null) classifyEventDelivery(null, failure, now())?.let {
            if (it.tls) report(QueueReport.Tls)
            else if (it.kind == EventFailureKind.LOCAL) report(QueueReport.LocalFailure(failureDescription(null, failure)))
        }
        var exhausted = false
        val current = state.withLock {
            if (generation != owner || entries.none { it.id == entry.id }) return@withLock false
            if (!succeeded && retryable) {
                if (!deferred) retryPause.deferOnlineFailure(server = response != null)
                exhausted = retry(entry, owner, drops, countServerFailure = deferred && response != null, pause = deferred,
                    failure = failureDescription(response, failure))
            }
            else {
                if (response != null && !succeeded) drops.add(DropReason.REJECTED, status = response.status)
                if (succeeded && deferred) retryPause.reset()
                entries = entries.filterNot { it.id == entry.id }
                // After a 2xx the server has the event: a failed removal may resend it (row 21).
                markDirty(StorageOperation.DELETE)
                persistSafely()
            }
            true
        }
        return if (!current) AttemptResult(stop = true)
            else AttemptResult(response?.body?.takeIf { succeeded }, stop = !succeeded && retryable && !exhausted)
    }

    /** The budget covers deferred HTTP server failures, never online or network failures. */
    private fun retry(
        entry: QueuedEvent, owner: Long, drops: DropSummary, countServerFailure: Boolean = false, pause: Boolean = false, failure: String? = null,
    ): Boolean {
        if (generation != owner) return false
        val current = entries.firstOrNull { it.id == entry.id } ?: return false
        val attempts = if (countServerFailure && current.attempts < Int.MAX_VALUE) current.attempts + 1 else current.attempts
        val exhausted = countServerFailure && attempts >= MAX_SERVER_ATTEMPTS
        if (exhausted) drops.add(DropReason.RETRY_BUDGET, error = failure)
        if (exhausted || countServerFailure) {
            entries = if (exhausted) entries.filterNot { it.id == entry.id }
            else entries.map { if (it.id == entry.id) current.copy(attempts = attempts) else it }
            markDirty(if (exhausted) StorageOperation.DELETE else StorageOperation.WRITE)
            persistSafely()
        }
        if (pause && !exhausted) retryPause.failed(server = countServerFailure)
        return exhausted
    }

    /**
     * Leaves desired mutations in memory on write failure and never sends until they are durable.
     * A failure is reported as [unsavedOperation]: DELETE only when the unsaved state just removes
     * entries, WRITE as soon as it adds or changes one; the same step is reported once until a write
     * succeeds.
     *
     * The first call reads the store: damaged entries are reported once, as one [QueueReport.Unreadable]
     * with their count, and the rewrite drops them from disk, so the next launch does not report them
     * again. Entries of a newer schema alone are not a loss and are not reported (row 22). An entry
     * created in the future is treated as created now, on disk too, so it expires [OfflineQueueSettings.maxAgeMillis]
     * after it was first seen (row 23).
     */
    private fun persistSafely(): Boolean = try {
        if (!loaded) {
            entries = store.read()
            loaded = true
            store.takeReadIssues()?.takeIf { it.lost > 0 }?.let {
                report(QueueReport.Unreadable(it.lost, it.futureVersion))
                markDirty(StorageOperation.WRITE)
            }
        }
        if (staged.isNotEmpty()) {
            entries = entries + staged
            staged = emptyList()
            markDirty(StorageOperation.WRITE)
        }
        val configuration = settings()
        val currentTime = now()
        // A clock not set yet is no time to stamp: entries keep theirs until it is synced.
        if (currentTime >= MIN_PLAUSIBLE_WALL_CLOCK && entries.any { it.createdAtMillis > currentTime }) {
            entries = entries.map { if (it.createdAtMillis > currentTime) it.copy(createdAtMillis = currentTime) else it }
            markDirty(StorageOperation.WRITE)
        }
        val valid = entries.filter {
            it.createdAtMillis >= 0 && currentTime - it.createdAtMillis < configuration.maxAgeMillis
        }.sortedBy { it.createdAtMillis }
        pruneDrops.add(DropReason.EXPIRED, entries.size - valid.size)
        val next = valid.takeLast(configuration.maxEntries)
        pruneDrops.add(DropReason.OVERFLOW, valid.size - next.size)
        // Expiry and overflow only remove entries.
        if (next != entries) { entries = next; markDirty(StorageOperation.DELETE) }
        if (dirty) store.write(entries)
        saved()
        true
    } catch (error: Exception) {
        storageFailed(error)
        false
    }

    /** Records an unsaved change; a WRITE is never lowered back to a DELETE before it is saved. */
    private fun markDirty(operation: StorageOperation) {
        dirty = true
        if (unsavedOperation != StorageOperation.WRITE) unsavedOperation = operation
    }

    private fun saved() {
        dirty = false
        unsavedOperation = null
        reportedStorageFailure = null
        storageFailures = 0
        storageRetryAt = 0
    }

    private fun storageFailed(error: Exception) {
        storageFailures = (storageFailures + 1).coerceAtMost(30)
        storageRetryAt = now() + backoff(storageFailures)
        // A read failure leaves nothing unsaved: reported as WRITE, the queue cannot be used.
        val operation = unsavedOperation ?: StorageOperation.WRITE
        if (operation == reportedStorageFailure) return
        reportedStorageFailure = operation
        // A disk failure, even an IOException: reported, never taken for a network failure.
        report(QueueReport.StorageFailure(operation, failureDescription(null, error)))
    }

    /** Sends the shared prune summaries, then [own] (one pass's or one online send's); safe after cancellation. */
    private suspend fun reportDrops(own: DropSummary? = null) {
        val summaries = withContext(NonCancellable) { state.withLock { pruneDrops.take() } } + own?.take().orEmpty()
        summaries.forEach(::report)
    }

    private fun report(report: QueueReport) { try { onReport(report) } catch (_: Exception) { } }
    private fun backoff(attempts: Int): Long = minOf(60_000L, 1000L shl (attempts - 1).coerceIn(0, 6))
}
