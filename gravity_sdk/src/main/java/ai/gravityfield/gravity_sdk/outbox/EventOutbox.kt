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
internal data class EventDeliveryResponse(val status: Int, val body: String)
internal class EventQueueDrop(val reason: String, val count: Int) : Exception("Event queue dropped $count ($reason)")
internal class EventHttpFailure(val status: Int) : Exception("HTTP $status")

/** Deferred delivery preserves stored bodies; same-owner anonymous replay may establish a session, never campaigns. */
internal class EventOutbox(
    private val store: EventQueueStore,
    private val settings: () -> OfflineQueueSettings,
    private val send: suspend (QueuedEvent) -> EventDeliveryResponse,
    private val now: () -> Long = System::currentTimeMillis,
    private val onError: (Exception) -> Unit = {},
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val withIdentity: suspend (QueuedEvent, (Boolean, Boolean) -> ResolvedEvent?) -> ResolvedEvent? = { _, action -> action(true, false) },
    private val replay: suspend (QueuedEvent, suspend (String) -> QueuedEvent?) -> EventDeliveryResponse? = { entry, _ -> send(entry) },
    retryClock: () -> Long = { System.nanoTime() / 1_000_000 },
    jitter: () -> Double = { kotlin.random.Random.nextDouble() },
) {
    companion object {
        private const val MAX_SERVER_ATTEMPTS = 5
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
    @Volatile private var generation = 0L
    val epoch: Long get() = generation
    private var storageFailures = 0
    private var storageRetryAt = 0L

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
        body: String, url: String, raisedAtMillis: Long, expectedEpoch: Long, owner: EventOwner? = null,
    ): EventReservation? {
        val entry = QueuedEvent(body = body, url = url, createdAtMillis = raisedAtMillis,
            identityLifetime = owner?.token, identityProcess = owner?.process, identityVersion = owner?.version ?: 0)
        try {
            return withContext(dispatcher) {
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
            }
        } catch (cancelled: CancellationException) {
            release(EventReservation(entry.id, expectedEpoch, false))
            throw cancelled
        }
    }

    suspend fun release(reservation: EventReservation) = withContext(NonCancellable + dispatcher) {
        state.withLock { fresh.remove(reservation.id) }
        wake()
    }

    suspend fun sendReserved(reservation: EventReservation, body: String): String? = withContext(dispatcher) {
        reservation.unpersisted?.let { original ->
            val resolved = ResolvedEvent(original.resolveUser(body, allowAnonymous = true), true)
            if (generation != reservation.epoch) return@withContext null
            val response = sendWithoutQueue(resolved.entry)
            return@withContext response.takeIf { resolved.allowsResponse && generation == reservation.epoch }
        }
        val resolved = resolveBody(reservation.id, body, reservation.epoch, live = true) ?: return@withContext null
        attempt(resolved.entry, reservation.epoch).body.takeIf { resolved.allowsResponse }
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
                dirty = true
            }
            if (!persistSafely()) {
                // Binding is not accepted in memory until its exact body is durable.
                entries = entries.map { if (it.id == id) current else it }
                dirty = true
                null
            } else entries.firstOrNull { it.id == id }?.let {
                ResolvedEvent(it, live || known || (matches && !it.finalAnonymous))
            }
        }
    }

    suspend fun submit(
        body: String, url: String, raisedAtMillis: Long, expectedEpoch: Long = epoch, owner: EventOwner? = null,
    ): String? = withContext(dispatcher) {
        if (state.withLock { generation != expectedEpoch }) return@withContext null
        if (!settings().enabled) {
            val entry = QueuedEvent(body = body, url = url, createdAtMillis = raisedAtMillis)
            val response = sendWithoutQueue(entry)
            return@withContext state.withLock { response.takeIf { generation == expectedEpoch } }
        }
        val reservation = reserve(body, url, raisedAtMillis, expectedEpoch, owner) ?: return@withContext null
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
        state.withLock {
            persistSafely()
            (entries + staged).size
        }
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
            dirty = true
            try {
                store.write(emptyList())
                dirty = false
                storageFailures = 0
                storageRetryAt = 0
            } catch (error: Exception) {
                storageFailed(error)
                throw error
            } finally { wake() }
        }
    }

    private suspend fun sendWithoutQueue(entry: QueuedEvent): String? = try {
        val response = send(entry)
        if (response.status in 200..299) response.body
        else { report(EventHttpFailure(response.status)); null }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) { report(error); null }

    private data class AttemptResult(val body: String? = null, val stop: Boolean = false)

    private suspend fun drainLocked(force: Boolean) {
        while (settings().enabled) {
            val lease = state.withLock {
                if (!force && storageFailures > 0 && storageRetryAt > now()) return@withLock null
                if (!persistSafely()) return@withLock null
                if (retryPause.remainingMillis() > 0) return@withLock null
                val head = entries.firstOrNull { it.id !in fresh }
                    ?: return@withLock null
                head to generation
            } ?: return
            if (attempt(lease.first, lease.second, deferred = true).stop) return
        }
    }

    private suspend fun attempt(entry: QueuedEvent, owner: Long, deferred: Boolean = false): AttemptResult {
        if (state.withLock { generation != owner || entries.none { it.id == entry.id } }) return AttemptResult(stop = true)
        var response: EventDeliveryResponse? = null
        var failure: Exception? = null
        try {
            response = if (deferred) replay(entry) { proposed -> resolveBody(entry.id, proposed, owner)?.entry } else send(entry)
        } catch (error: CancellationException) {
            withContext(NonCancellable + dispatcher) { state.withLock { retry(entry, owner, pause = deferred) } }
            throw error
        } catch (error: Exception) {
            failure = error
        }
        val retryable = response?.let { it.status == 408 || it.status == 429 || it.status in 500..599 }
            ?: (failure !is IllegalArgumentException && failure !is java.net.URISyntaxException)
        val succeeded = response != null && response.status in 200..299
        if (response != null && !succeeded) report(EventHttpFailure(response.status))
        else if (failure != null) report(failure)
        var exhausted = false
        val current = state.withLock {
            if (generation != owner || entries.none { it.id == entry.id }) return@withLock false
            if (!succeeded && retryable) {
                if (!deferred) retryPause.deferOnlineFailure(server = response != null)
                exhausted = retry(entry, owner, countServerFailure = deferred && response != null, pause = deferred)
            }
            else {
                if (succeeded && deferred) retryPause.reset()
                entries = entries.filterNot { it.id == entry.id }
                dirty = true
                persistSafely()
            }
            true
        }
        return if (!current) AttemptResult(stop = true)
            else AttemptResult(response?.body?.takeIf { succeeded }, stop = !succeeded && retryable && !exhausted)
    }

    /** The budget covers deferred HTTP server failures, never online or network failures. */
    private fun retry(entry: QueuedEvent, owner: Long, countServerFailure: Boolean = false, pause: Boolean = false): Boolean {
        if (generation != owner) return false
        val current = entries.firstOrNull { it.id == entry.id } ?: return false
        val attempts = if (countServerFailure && current.attempts < Int.MAX_VALUE) current.attempts + 1 else current.attempts
        val exhausted = countServerFailure && attempts >= MAX_SERVER_ATTEMPTS
        if (exhausted) report(EventQueueDrop("attempt-limit", 1))
        if (exhausted || countServerFailure) {
            entries = if (exhausted) entries.filterNot { it.id == entry.id }
            else entries.map { if (it.id == entry.id) current.copy(attempts = attempts) else it }
            dirty = true
            persistSafely()
        }
        if (pause && !exhausted) retryPause.failed(server = countServerFailure)
        return exhausted
    }

    /** Leaves desired mutations in memory on write failure and never sends until they are durable. */
    private fun persistSafely(): Boolean = try {
        if (!loaded) {
            entries = try { store.read() } catch (error: CorruptEventQueue) {
                // Decode corruption is terminal for these bytes; report once and start fresh.
                report(error)
                dirty = true
                emptyList()
            }
            loaded = true
        }
        if (staged.isNotEmpty()) {
            entries = entries + staged
            staged = emptyList()
            dirty = true
        }
        val configuration = settings()
        val currentTime = now()
        val valid = entries.filter {
            it.createdAtMillis >= 0 && (currentTime < it.createdAtMillis || currentTime - it.createdAtMillis < configuration.maxAgeMillis)
        }.sortedBy { it.createdAtMillis }
        if (valid.size < entries.size) report(EventQueueDrop("expired", entries.size - valid.size))
        val next = valid.takeLast(configuration.maxEntries)
        if (next.size < valid.size) report(EventQueueDrop("overflow", valid.size - next.size))
        if (next != entries) { entries = next; dirty = true }
        if (dirty) { store.write(entries); dirty = false }
        storageFailures = 0
        storageRetryAt = 0
        true
    } catch (error: Exception) {
        storageFailed(error)
        false
    }

    private fun storageFailed(error: Exception) {
        storageFailures = (storageFailures + 1).coerceAtMost(30)
        storageRetryAt = now() + backoff(storageFailures)
        report(error)
    }
    private fun report(error: Exception) { try { onError(error) } catch (_: Exception) { } }
    private fun backoff(attempts: Int): Long = minOf(60_000L, 1000L shl (attempts - 1).coerceIn(0, 6))
}
