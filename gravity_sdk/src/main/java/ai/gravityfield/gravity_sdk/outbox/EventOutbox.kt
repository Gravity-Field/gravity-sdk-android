package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.utils.WallClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal data class ResolvedEvent(val entry: QueuedEvent, val allowsResponse: Boolean)
internal data class EventDeliveryResponse(val status: Int, val body: String, val retryAfter: List<String> = emptyList())
/**
 * Deferred delivery preserves stored bodies; same-owner anonymous replay may establish a session, never campaigns.
 *
 * Retry rule A ([classifyEventDelivery] decides the kind):
 * - a network failure pauses the queue ([EventQueuePause.network]) and is not counted;
 * - a server failure or a local exception counts an attempt of the entry and pauses the queue
 *   ([EventQueuePause.server]). The entry is dropped only once it has [MAX_SERVER_ATTEMPTS]
 *   attempts and its first one is [SERVER_BUDGET_MILLIS] old;
 * - 429 or 503 with `Retry-After` waits exactly that long ([EventQueuePause.retryAfter]) and
 *   counts nothing;
 * - a configuration failure (401, 403, 404, 407, 3xx) pauses the whole queue
 *   ([EventQueuePause.configuration]); nothing is counted or dropped, an online event included
 *   (decision 5);
 * - a refused event (other 4xx) is dropped alone, and the queue goes on.
 * Only a pause's own end, a host flush (not for `Retry-After`, decision 4) or, for a network
 * pause, a successful request or the return to the foreground let the queue send again; a new
 * key, section or route ([onConfigurationChanged]) also ends a configuration or network pause.
 * An online send is one attempt: a server failure is the entry's first attempt and its first
 * server failure time (decision 8), and the queue is not drained right after it. A body over
 * [MAX_PERSISTED_BODY_BYTES] is never written: one online attempt (row 12). An event whose write
 * failed gets one online attempt and, if the queue would retry that failure, one more write (row 20).
 *
 * [onReport] receives the queue's diagnostics ([QueueReport]); an exception it throws is ignored.
 * A failed delivery is not reported on its own: drops go out as one summary per reason and status
 * for each pass (and for each online send), and a network failure is never reported. An online
 * server failure, or any `Retry-After`, opens an incident with one [QueueReport.ServerIncident];
 * the incident ends with the next delivery from the queue. A configuration pause is reported
 * once per launch ([configurationReported] is the process's flag).
 *
 * Pace (row 19): the sends of one pass start at least [paceMillis] apart on [retryClock], so a
 * backlog goes out at most 5 per second; an online send is not paced. The wait is [sleep], not a
 * pause: [clear] and the move to the background end it early.
 *
 * Background (row 18, [setForeground]): the queue arms no timer and waits for wake-ups only; a
 * pass stops after the send under way, and a pass begun in the background (a flush, a wake-up)
 * makes one send. A pause keeps its end on [retryClock], which the SDK takes from
 * `SystemClock.elapsedRealtime()` (it runs in deep sleep too), so on the return the queue waits
 * for what is left of it.
 *
 * Processes (A6, decision В1): only the app's main process owns the queue ([EventQueueProcess]).
 * In another one ([ownsQueue] false) the queue acts as if disabled: every event gets one online
 * attempt, reported like one outside the queue, and [store] is never touched (no read, prune,
 * clamp, write or clear), since the files and their fixed `.tmp` name are the main process's.
 * [pendingCount] is 0, [flush] and [clear] do nothing, and [start] runs no loop.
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
    private val retryClock: () -> Long = { System.nanoTime() / 1_000_000 },
    jitter: () -> Double = { kotlin.random.Random.nextDouble() },
    private val configurationReported: AtomicBoolean = CONFIGURATION_REPORTED,
    private val paceMillis: Long = 200L,
    /** The pacing wait (row 19); tests make it elapse at once without touching pauses. */
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    /** False in a process other than the app's main one: no queue, no storage (decision В1). */
    private val ownsQueue: Boolean = true,
) {
    companion object {
        /** Attempts an entry must have had before the retry budget can drop it. */
        internal const val MAX_SERVER_ATTEMPTS = 10

        /** How old the entry's first server failure must be before the retry budget can drop it. */
        internal const val SERVER_BUDGET_MILLIS = 86_400_000L

        /**
         * 2026-01-01T00:00:00Z. A wall clock before it is taken as not set yet (a device that has
         * not synced its time): creation times are not clamped to it, so entries keep theirs. A
         * creation time before it is restamped with the first clock reading past it.
         */
        internal const val MIN_PLAUSIBLE_WALL_CLOCK = WallClock.MIN_PLAUSIBLE_WALL_CLOCK

        /** Longest event body, in UTF-8 bytes, the queue writes to disk (row 12). */
        internal const val MAX_PERSISTED_BODY_BYTES = 65_536

        /** Whether a configuration failure has been reported in this process (decision 2). */
        private val CONFIGURATION_REPORTED = AtomicBoolean()
        private val outboxes = mutableMapOf<String, EventOutbox>()
        @Synchronized fun open(key: String, create: () -> EventOutbox): EventOutbox = outboxes.getOrPut(key, create)

        /**
         * [clear]s every queue opened in this process, whatever its API key and section (row 13).
         * Files of namespaces not opened here are removed by [FileEventQueueStore.deleteOtherNamespaces].
         * Each queue is tried; the first failure is thrown once all have been tried.
         */
        suspend fun clearAll() {
            val open = synchronized(this) { outboxes.values.toList() }
            var failure: Exception? = null
            for (outbox in open) {
                try { outbox.clear() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { if (failure == null) failure = error }
            }
            failure?.let { throw it }
        }

        /** The file names the queues open in this process write ([EventQueueStore.files]); reads them on this thread. */
        fun openFiles(): Set<String> = synchronized(this) { outboxes.values.toList() }
            .filter { it.ownsQueue }.flatMapTo(mutableSetOf()) { it.store.files() }
    }

    private val pause = EventQueuePause(retryClock, jitter)
    // Kinds whose incident has been reported with no delivery after it; guarded by [state].
    private val reportedIncidents = mutableSetOf<PauseKind>()
    // Bumped by [onConfigurationChanged]: a configuration failure of a send begun before it is the
    // old setup's, so it sets no pause.
    private val configurationGeneration = AtomicLong()
    // The route ([routeChanged]) this queue last saw.
    private var route: String? = null
    private val state = Mutex()
    private val drain = Mutex()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    // Signalled when the app goes to the background: the idle loop drops its timer.
    private val backgrounded = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var foreground = true
    // The running pacing wait of a pass; [clear] and [setForeground] (false) complete it early.
    @Volatile private var paceWait: CompletableDeferred<Unit>? = null
    /** Tests: called with the idle loop's timeout each time it waits (null: wake-ups only). */
    @Volatile internal var idleWaitForTests: ((Long?) -> Unit)? = null
    private var entries = emptyList<QueuedEvent>()
    private var staged = emptyList<QueuedEvent>()
    private val fresh = mutableSetOf<String>()
    private var loaded = false
    private var dirty = false
    // What the unsaved state does to the disk: a removal only (DELETE) or anything else (WRITE).
    // Reported as the failed step; null once the state is saved.
    private var unsavedOperation: StorageOperation? = null
    // The storage failures (step and exception class) already reported since the last successful write.
    private val reportedStorageFailures = mutableSetOf<Pair<StorageOperation, Class<*>>>()
    @Volatile private var generation = 0L
    val epoch: Long get() = generation
    private var storageFailures = 0
    // On [retryClock]: a wall clock that jumps would hold or free the retry for the wrong time.
    private var storageRetryAt = 0L
    // Prune drops (expired, overflow) not reported yet; guarded by [state], sent by [reportDrops].
    // Send drops belong to the pass or online send that made them (a local DropSummary).
    private val pruneDrops = DropSummary()
    // A body over [MAX_PERSISTED_BODY_BYTES] has been reported (row 12: once per launch).
    private val tooLargeReported = AtomicBoolean()

    internal suspend fun pauseKind(): PauseKind? = state.withLock { pause.kind }
    internal suspend fun pauseRemainingMillis(): Long = state.withLock { pause.remainingMillis() }
    fun wake() { wakeups.trySend(Unit) }

    /** A Gravity API request succeeded: the network is back. A server pause stays (row 3). */
    fun onRequestSucceeded() { pause.networkRecovered(); wake() }

    /**
     * The app went to the background (false) or came back (true); only a change does something.
     * In the background no queue timer runs, and a pass stops after the send under way (row 18);
     * a running pause keeps its end. The return ends a network pause only (row 3) and wakes the
     * queue, which then waits for what is left of any other pause.
     */
    @Synchronized fun setForeground(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        if (foreground) {
            pause.networkRecovered()
            wake()
        } else {
            endPaceWait()
            backgrounded.trySend(Unit)
        }
    }

    internal val isForeground: Boolean get() = foreground

    /** Settings changed (enabled, limits): the queue looks again; only a network pause ends. */
    fun onSettingsChanged() { pause.networkRecovered(); wake() }

    /**
     * A new key, section or route (any thread): ends a configuration or network pause, keeps a
     * server or `Retry-After` one, and wakes the queue. A configuration failure of a send that
     * was on the wire before this call sets no pause.
     */
    fun onConfigurationChanged() {
        configurationGeneration.incrementAndGet()
        pause.configurationChanged()
        wake()
    }

    /** Records [route] as the one this queue sends to; returns whether it differs from the last one. */
    @Synchronized fun routeChanged(route: String?): Boolean {
        if (route == this.route) return false
        this.route = route
        return true
    }

    // The running queue loop: one per queue in the process, whichever SDK instance started it.
    private var loop: Job? = null

    /**
     * Starts the queue loop in [scope], or returns the one already running: a repeated initialize
     * with the same key and section keeps the loop and the send it has on the wire. None outside
     * the main process ([ownsQueue]).
     */
    @Synchronized fun start(scope: CoroutineScope): Job {
        if (!ownsQueue) return Job().apply { complete() }
        loop?.takeIf { it.isActive }?.let { return it }
        return run(scope).also { loop = it }
    }

    /** Stops the queue loop (another key or section took over, or the SDK was disposed). */
    @Synchronized fun stop() {
        loop?.cancel()
        loop = null
    }

    private fun run(scope: CoroutineScope): Job = scope.launch(dispatcher) {
        while (isActive) {
            flush(force = false)
            idle()
        }
    }

    private enum class Woken { WAKE, BACKGROUND, TIMER }

    /**
     * Waits until the queue should look again: a wake-up, or in the foreground the timer of what
     * holds it back. In the background no timer is armed (row 18); a timer that fires as the app
     * leaves, and the move itself, start no pass.
     */
    private suspend fun idle() {
        while (true) {
            val wait = if (!foreground) null else state.withLock {
                if (!queueEnabled()) null
                else if (storageFailures > 0 && storageRetryAt > retryClock()) storageRetryAt - retryClock()
                else if (!loaded || dirty || staged.isNotEmpty()) 1000L
                else if (entries.any { it.id !in fresh }) pause.remainingMillis().coerceAtLeast(1L)
                else null
            }
            idleWaitForTests?.invoke(wait)
            val woken = if (wait == null) wakeupOrBackground()
            else withTimeoutOrNull(wait) { wakeupOrBackground() } ?: Woken.TIMER
            when (woken) {
                Woken.WAKE -> return
                Woken.TIMER -> if (foreground) return
                Woken.BACKGROUND -> {}
            }
        }
    }

    private suspend fun wakeupOrBackground(): Woken = select {
        wakeups.onReceive { Woken.WAKE }
        backgrounded.onReceive { Woken.BACKGROUND }
    }

    /**
     * Holds a durable entry out of background delivery while the online caller awaits its session.
     * A body over [MAX_PERSISTED_BODY_BYTES] UTF-8 bytes is not written (one [QueueReport.BodyTooLarge]
     * per launch): it gets one online attempt and nothing more. A failed write also leaves the entry
     * off disk, for one online attempt and, if that fails, one more write ([sendReserved]).
     */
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
            if (generation != expectedEpoch || !queueEnabled()) return@withLock null
            if (!fitsOnDisk(entry.body)) {
                if (tooLargeReported.compareAndSet(false, true)) report(QueueReport.BodyTooLarge)
                return@withLock EventReservation(entry.id, generation, false, entry)
            }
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
            EventReservation(entry.id, generation, durable, entry.takeUnless { durable }, retryWrite = !durable)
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
            val entry = original.resolveUser(body, allowAnonymous = true)
            if (generation != reservation.epoch) return null
            if (reservation.retryWrite) return sendThenWrite(entry, reservation.epoch, sendDrops)
            val response = sendWithoutQueue(entry)
            return response.takeIf { generation == reservation.epoch }
        }
        val resolved = resolveBody(reservation.id, body, reservation.epoch, live = true) ?: return null
        return attempt(resolved.entry, reservation.epoch, sendDrops).body.takeIf { resolved.allowsResponse }
    }

    /**
     * Row 20: the write of [entry] failed, so it is sent once; a failure the queue would retry
     * (network, server, `Retry-After`, configuration, local) writes it once more. Once that write
     * succeeds, the failure counts as the online attempt of a queued entry (pause, attempt,
     * incident). Otherwise (refused, queue off, too large, second write failed) the failure is
     * reported as one outside the queue, so it is reported exactly once either way. After a clear
     * during the send only a TLS or local failure is reported.
     */
    private suspend fun sendThenWrite(entry: QueuedEvent, owner: Long, drops: DropSummary): String? {
        val configuration = configurationGeneration.get()
        var response: EventDeliveryResponse? = null
        var error: Exception? = null
        try {
            response = send(entry)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure }
        val failure = classifyEventDelivery(response, error, now())
            ?: return response?.body?.takeIf { generation == owner }
        val retried = failure.kind != EventFailureKind.REJECTED && state.withLock { writeAgain(entry, owner) }
        when {
            retried -> settle(entry, owner, configuration, response, error, drops, deferred = false)
            generation == owner -> reportUnqueued(response, error)
            // Cleared during the send: the answer is ignored, as in [settle]; only a TLS or local
            // failure, which is about the device, is still reported.
            failure.tls -> report(QueueReport.Tls)
            failure.kind == EventFailureKind.LOCAL -> report(QueueReport.LocalFailure(failureDescription(response, error)))
        }
        return null
    }

    /** Writes [entry] once more for [sendThenWrite]; true when it is durable in the queue now. */
    private fun writeAgain(entry: QueuedEvent, owner: Long): Boolean {
        if (generation != owner || !queueEnabled()) return false
        if (!fitsOnDisk(entry.body)) {
            // Binding the user made the body too large (row 12).
            if (tooLargeReported.compareAndSet(false, true)) report(QueueReport.BodyTooLarge)
            return false
        }
        staged = staged + entry
        if (persistSafely()) return entries.any { it.id == entry.id }
        entries = entries.filterNot { it.id == entry.id }
        staged = staged.filterNot { it.id == entry.id }
        return false
    }

    /** Whether events go through the queue: in the main process, while the settings enable it. */
    private fun queueEnabled(): Boolean = ownsQueue && settings().enabled

    private fun fitsOnDisk(body: String): Boolean =
        body.length <= MAX_PERSISTED_BODY_BYTES / 3 || body.toByteArray(Charsets.UTF_8).size <= MAX_PERSISTED_BODY_BYTES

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
            // Row 12: a body that binding made too large (online or on replay) is sent as bound,
            // while the disk keeps the original snapshot (which fitted when it was written).
            val oversized = updated != current && !fitsOnDisk(updated.body)
            val stored = if (oversized) current else updated
            if (stored != current) {
                entries = entries.map { if (it.id == stored.id) stored else it }
                markDirty(StorageOperation.WRITE)
            }
            if (!persistSafely()) {
                // Binding is not accepted in memory until its exact body is durable.
                entries = entries.map { if (it.id == id) current else it }
                markDirty(StorageOperation.WRITE)
                null
            } else entries.firstOrNull { it.id == id }?.let {
                ResolvedEvent(if (oversized) updated else it, live || known || (matches && !it.finalAnonymous))
            }
        }
    }

    suspend fun submit(
        body: String, raisedAtMillis: Long, expectedEpoch: Long = epoch, owner: EventOwner? = null,
    ): String? = withContext(dispatcher) {
        if (state.withLock { generation != expectedEpoch }) return@withContext null
        if (!queueEnabled()) {
            val entry = QueuedEvent(body = body, createdAtMillis = raisedAtMillis)
            val response = sendWithoutQueue(entry)
            return@withContext state.withLock { response.takeIf { generation == expectedEpoch } }
        }
        val reservation = reserve(body, raisedAtMillis, expectedEpoch, owner) ?: return@withContext null
        try {
            sendReserved(reservation, body)
        } finally { release(reservation) }
    }

    /**
     * force is a host's explicit flush: it ends a network, server or configuration pause (their
     * ladders keep their step), never the enabled setting. A `Retry-After` pause stays: nothing is
     * sent and the call returns. With the queue off nothing is sent and no pause ends.
     */
    suspend fun flush(force: Boolean = true) = withContext(dispatcher) {
        // Nothing is sent with the queue off, so no pause is lifted either.
        if (!queueEnabled()) return@withContext
        drain.withLock {
            if (!force || state.withLock { pause.liftForFlush() }) drainLocked(force)
        }
        Unit
    }

    /** Entries waiting; 0 without touching the store outside the main process ([ownsQueue]). */
    suspend fun pendingCount(): Int = withContext(dispatcher) {
        if (!ownsQueue) return@withContext 0
        try {
            state.withLock {
                persistSafely()
                (entries + staged).size
            }
        } finally { reportDrops() }
    }

    /**
     * Drops every entry of this queue, entries of a newer schema included (row 13). Invalidates
     * snapshots before the disk write, so a failure cannot restart an old send in-process; an
     * answer to a send already on the wire is ignored. Ends a network or configuration pause and
     * restarts their ladders; a server or `Retry-After` pause is the server's request, not data:
     * it stays with its end and step, and an event raised after the clear waits for it too.
     * Prune drops found before the clear are reported now, so no later summary seems to follow it.
     */
    suspend fun clear() = withContext(dispatcher) {
        // Outside the main process there is nothing of this process's to clear (decision В1).
        if (!ownsQueue) return@withContext
        try { clearLocked() } finally { reportDrops() }
    }

    private suspend fun clearLocked() {
        state.withLock {
            generation++
            endPaceWait()
            pause.liftClientPauses()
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
     * One send outside the queue (queue disabled, entry not durable, not the main process): no pause and no attempt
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
            // Nothing is paused without the queue: the report says the setup was refused.
            EventFailureKind.CONFIGURATION ->
                if (configurationReported.compareAndSet(false, true)) report(QueueReport.ConfigurationRefused(failure.status ?: 0))
            EventFailureKind.REJECTED -> report(QueueReport.Dropped(DropReason.REJECTED, 1, failure.status))
            EventFailureKind.LOCAL -> report(QueueReport.LocalFailure(failureDescription(response, error)))
        }
    }

    private data class AttemptResult(val body: String? = null, val stop: Boolean = false)

    /**
     * One pass. The prune's drops go out as soon as it is done (a paced pass over a long queue
     * takes minutes); the drops of its sends go out as one summary of this pass when it ends,
     * however it ends. Sends start [paceMillis] apart (row 19); in the background the pass stops
     * after its first send (row 18).
     */
    private suspend fun drainLocked(force: Boolean) {
        val passDrops = DropSummary()
        try {
            var pruned = false
            var sent = false
            // When the previous send of this pass began, on [retryClock].
            var lastSendAt: Long? = null
            while (queueEnabled()) {
                if (sent && !foreground) return
                val lease = state.withLock {
                    if (!force && storageFailures > 0 && storageRetryAt > retryClock()) return@withLock null
                    if (!persistSafely()) return@withLock null
                    if (pause.remainingMillis() > 0) return@withLock null
                    val head = entries.firstOrNull { it.id !in fresh }
                        ?: return@withLock null
                    head to generation
                }
                if (!pruned) { pruned = true; reportDrops() }
                if (lease == null) return
                val wait = paceDelay(lastSendAt)
                if (wait > 0) {
                    waitForPace(wait)
                    // Whatever changed during the wait (a pause, a clear, an entry the online
                    // path took) is looked at again from the top.
                    if (generation != lease.second || !foreground) return
                    // The interval is over, even by a clock that stood still or moved back.
                    lastSendAt = null
                    continue
                }
                sent = true
                lastSendAt = retryClock()
                if (attempt(lease.first, lease.second, passDrops, deferred = true).stop) return
            }
        } finally { reportDrops(passDrops) }
    }

    /** What is left of [paceMillis] since [lastSendAt]; a clock that moved back waits the interval, no longer. */
    private fun paceDelay(lastSendAt: Long?): Long {
        if (lastSendAt == null) return 0
        val elapsed = retryClock() - lastSendAt
        if (elapsed < 0) return paceMillis
        return (paceMillis - elapsed).coerceAtLeast(0)
    }

    /** [sleep]s for [millis], or less when [endPaceWait] comes first. */
    private suspend fun waitForPace(millis: Long) {
        val wait = CompletableDeferred<Unit>()
        paceWait = wait
        try {
            // A move to the background just before [paceWait] was set did not see this wait.
            if (!foreground) return
            coroutineScope {
                val sleeper = launch { sleep(millis); wait.complete(Unit) }
                wait.await()
                sleeper.cancel()
            }
        } finally { if (paceWait === wait) paceWait = null }
    }

    private fun endPaceWait() { paceWait?.complete(Unit) }

    /**
     * One send of [entry], deferred (from the queue) or online. Returns the 2xx body, and whether
     * the pass stops: it goes on after a delivery, a refused event and a drop by the retry budget.
     */
    private suspend fun attempt(entry: QueuedEvent, owner: Long, drops: DropSummary, deferred: Boolean = false): AttemptResult {
        if (state.withLock { generation != owner || entries.none { it.id == entry.id } }) return AttemptResult(stop = true)
        val configuration = configurationGeneration.get()
        var response: EventDeliveryResponse? = null
        var error: Exception? = null
        try {
            response = if (deferred) replay(entry) { proposed -> resolveBody(entry.id, proposed, owner)?.entry } else send(entry)
        } catch (cancelled: CancellationException) {
            // The answer is unknown: wait like for the network, count nothing.
            if (deferred) withContext(NonCancellable + dispatcher) { state.withLock { if (generation == owner) pause.network() } }
            throw cancelled
        } catch (failure: Exception) {
            error = failure
        }
        return settle(entry, owner, configuration, response, error, drops, deferred)
    }

    /**
     * Applies the outcome of one send of the queued [entry] ([response] or [error]; neither when
     * nothing went on the wire). [configuration] is [configurationGeneration] before the send.
     */
    private suspend fun settle(
        entry: QueuedEvent, owner: Long, configuration: Long, response: EventDeliveryResponse?, error: Exception?,
        drops: DropSummary, deferred: Boolean,
    ): AttemptResult {
        // Row 17: nothing went on the wire (the anonymous event's session could not be prepared).
        val notSent = response == null && error == null
        val failure = if (notSent) null else classifyEventDelivery(response, error, now())
        // Server failures are not reported one by one (row 3); a drop goes into the summary.
        if (failure?.tls == true) report(QueueReport.Tls)
        if (failure?.kind == EventFailureKind.LOCAL) report(QueueReport.LocalFailure(failureDescription(response, error)))
        var incident: QueueReport? = null
        val result = state.withLock {
            if (generation != owner || entries.none { it.id == entry.id }) return@withLock AttemptResult(stop = true)
            when {
                notSent || failure?.kind == EventFailureKind.NETWORK -> {
                    // Online callers share one pause: no replay storm, no step per caller.
                    if (deferred || pause.kind == null) pause.network()
                    AttemptResult(stop = true)
                }
                failure == null -> {
                    if (deferred) { pause.delivered(); reportedIncidents.clear() }
                    remove(entry.id)
                    AttemptResult(response?.body)
                }
                failure.kind == EventFailureKind.REJECTED -> {
                    drops.add(DropReason.REJECTED, status = failure.status)
                    remove(entry.id)
                    AttemptResult()
                }
                // The server said how long to wait: not an attempt of the entry.
                failure.kind == EventFailureKind.RETRY_AFTER -> {
                    val wait = failure.retryAfterMillis ?: MIN_RETRY_AFTER_MILLIS
                    pause.retryAfter(wait)
                    if (pause.kind == PauseKind.RETRY_AFTER && reportedIncidents.add(PauseKind.RETRY_AFTER)) {
                        incident = QueueReport.ServerIncident(failure.status, wait)
                    }
                    AttemptResult(stop = true)
                }
                // Not this entry's fault: every entry would get the same answer. Nothing is counted
                // or dropped, and an online event stays queued (decision 5).
                failure.kind == EventFailureKind.CONFIGURATION -> {
                    // The key or route changed while this was on the wire: the new setup is tried
                    // at once (the pass goes on; an online entry is released to the woken queue).
                    if (configurationGeneration.get() != configuration) return@withLock AttemptResult(stop = !deferred)
                    pause.configuration()
                    if (pause.kind == PauseKind.CONFIGURATION && configurationReported.compareAndSet(false, true)) {
                        incident = QueueReport.ConfigurationPause(failure.status ?: 0)
                    }
                    AttemptResult(stop = true)
                }
                // SERVER and LOCAL.
                else -> {
                    if (countFailure(entry.id, drops, failureDescription(response, error))) return@withLock AttemptResult()
                    // A running server pause keeps its step and end; a longer pause of another kind stays.
                    pause.server()
                    if (!deferred && failure.kind != EventFailureKind.LOCAL && pause.kind == PauseKind.SERVER &&
                        reportedIncidents.add(PauseKind.SERVER)) {
                        incident = QueueReport.ServerIncident(failure.status, null)
                    }
                    AttemptResult(stop = true)
                }
            }
        }
        incident?.let(::report)
        return result
    }

    private fun remove(id: String) {
        entries = entries.filterNot { it.id == id }
        // After a 2xx the server has the event: a failed removal may resend it (row 21).
        markDirty(StorageOperation.DELETE)
        persistSafely()
    }

    /**
     * Counts a server failure or local exception against the stored entry [id] (the stored
     * version: the send may have rewritten its body): one more attempt, and its first failure
     * time when it has none. Before the clock is set ([MIN_PLAUSIBLE_WALL_CLOCK]) no first failure
     * time is recorded, so no budget runs from a bogus time; the first count after it records one.
     * A first failure in the future is taken as now once the clock is set (the clock moved back),
     * so the budget never waits for a time that has not come. Returns true when that spends the
     * budget and the entry was dropped into [drops].
     */
    private fun countFailure(id: String, drops: DropSummary, description: String): Boolean {
        val current = entries.firstOrNull { it.id == id } ?: return false
        val currentTime = now()
        val clockSet = currentTime >= MIN_PLAUSIBLE_WALL_CLOCK
        val stored = current.firstServerFailureAtMillis
        val first = when {
            stored == null -> currentTime.takeIf { clockSet }
            stored > currentTime && clockSet -> currentTime
            else -> stored
        }
        val attempts = if (current.attempts < Int.MAX_VALUE) current.attempts + 1 else current.attempts
        if (attempts >= MAX_SERVER_ATTEMPTS && first != null && currentTime - first >= SERVER_BUDGET_MILLIS) {
            drops.add(DropReason.RETRY_BUDGET, error = description)
            remove(id)
            return true
        }
        entries = entries.map { if (it.id == id) current.copy(attempts = attempts, firstServerFailureAtMillis = first) else it }
        markDirty(StorageOperation.WRITE)
        persistSafely()
        return false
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
     * created in the future, or before [MIN_PLAUSIBLE_WALL_CLOCK] once the clock is past it, is treated as
     * created now, on disk too, so it expires [OfflineQueueSettings.maxAgeMillis] after it was first seen
     * with a set clock (row 23).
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
        // A clock not set yet is no time to stamp: entries keep theirs until it is synced. Then
        // a creation time from the future, or one taken before the clock was set (1970 plus
        // uptime), becomes now, so the sync neither holds an entry nor expires it at once.
        if (currentTime >= MIN_PLAUSIBLE_WALL_CLOCK && entries.any { it.needsRestamp(currentTime) }) {
            entries = entries.map { if (it.needsRestamp(currentTime)) it.copy(createdAtMillis = currentTime) else it }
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

    private fun QueuedEvent.needsRestamp(currentTime: Long): Boolean =
        createdAtMillis > currentTime || createdAtMillis in 0 until MIN_PLAUSIBLE_WALL_CLOCK

    /** Records an unsaved change; a WRITE is never lowered back to a DELETE before it is saved. */
    private fun markDirty(operation: StorageOperation) {
        dirty = true
        if (unsavedOperation != StorageOperation.WRITE) unsavedOperation = operation
    }

    private fun saved() {
        dirty = false
        unsavedOperation = null
        reportedStorageFailures.clear()
        storageFailures = 0
        storageRetryAt = 0
    }

    /**
     * Reports a storage failure once per failed step and exception class until a write succeeds:
     * an IOException, then a SecurityException of the same step reach [onReport] twice; so does a
     * write that fails, then succeeds, then fails again. The error reporter's type-per-launch
     * limit still sends one report per type to sdk-sentry (row 20).
     */
    private fun storageFailed(error: Exception) {
        storageFailures = (storageFailures + 1).coerceAtMost(30)
        storageRetryAt = retryClock() + backoff(storageFailures)
        // A read failure leaves nothing unsaved: reported as WRITE, the queue cannot be used.
        val operation = unsavedOperation ?: StorageOperation.WRITE
        if (!reportedStorageFailures.add(operation to error.javaClass)) return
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
