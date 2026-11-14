package ai.gravityfield.gravity_sdk.network

import kotlinx.coroutines.*

/** A non-durable, pending-only coalescer. Every caller owns its own completion/cancellation. */
internal class RequestBatcher<T, R>(
    private val scope: CoroutineScope,
    private val dedupKey: (T) -> Any,
    private val groupKey: (T) -> Any,
    private val isValid: (T) -> Boolean = { true },
    private val execute: suspend (List<T>) -> List<R>,
) {
    internal class Invalidated : RuntimeException("Choose request invalidated")
    private class Waiter<T, R>(val request: T, val result: CompletableDeferred<R> = CompletableDeferred())
    private class Entry<T, R>(val group: Any, val waiters: MutableList<Waiter<T, R>>)
    private class Flight<T, R>(val entries: List<Entry<T, R>>, var job: Job? = null)
    private val lock = Any()
    private val pending = linkedMapOf<Any, Entry<T, R>>()
    private val flights = mutableListOf<Flight<T, R>>()
    private var timer: Job? = null
    private var flushing = false

    val pendingCount: Int get() = synchronized(lock) { pending.size }
    val isActive: Boolean get() = synchronized(lock) { flushing || timer != null || pending.isNotEmpty() }

    suspend fun schedule(request: T): R {
        val group = groupKey(request)
        val key = group to dedupKey(request)
        val waiter = Waiter<T, R>(request)
        synchronized(lock) {
            if (!isValid(request)) throw Invalidated()
            pending.getOrPut(key) { Entry(group, mutableListOf()) }.waiters += waiter
            scheduleTimer()
        }
        try { return waiter.result.await() }
        finally {
            val cancel = synchronized(lock) {
                pending.values.forEach { it.waiters.remove(waiter) }
                pending.entries.removeAll { it.value.waiters.isEmpty() }
                flights.forEach { flight -> flight.entries.forEach { it.waiters.remove(waiter) } }
                val jobs = flights.filter { flight -> flight.entries.all { it.waiters.isEmpty() } }.mapNotNull { it.job }
                jobs + listOfNotNull(if (pending.isEmpty()) takeTimer() else null)
            }
            cancel.forEach { it.cancel() }
        }
    }

    /** Detach completions before resuming callers: Unconfined/Main.immediate may run their finally inline. */
    private fun detach(entries: Collection<Entry<T, R>>): List<Waiter<T, R>> =
        entries.flatMap { entry -> entry.waiters.toList().also { entry.waiters.clear() } }

    private fun takeTimer(): Job? = timer.also { timer = null }

    /** Clear affects only pending work, never the flush-owned snapshot. */
    fun clear() {
        val (waiters, cancelledTimer) = synchronized(lock) {
            val waiters = detach(pending.values)
            pending.clear()
            waiters to takeTimer()
        }
        cancelledTimer?.cancel()
        waiters.forEach { it.result.completeExceptionally(Invalidated()) }
    }

    fun invalidate(includeInFlight: Boolean = true, predicate: (T) -> Boolean) {
        val (waiters, cancel) = synchronized(lock) {
            val removed = mutableListOf<Waiter<T, R>>()
            (pending.values + if (includeInFlight) flights.flatMap { it.entries } else emptyList()).forEach { entry ->
                val selected = entry.waiters.filter { predicate(it.request) }
                entry.waiters.removeAll(selected.toSet())
                removed += selected
            }
            pending.entries.removeAll { it.value.waiters.isEmpty() }
            val jobs = flights.filter { flight -> flight.entries.all { it.waiters.isEmpty() } }.mapNotNull { it.job }
            removed to ((if (includeInFlight) jobs else emptyList()) + listOfNotNull(if (pending.isEmpty()) takeTimer() else null))
        }
        cancel.forEach { it.cancel() }
        waiters.forEach { it.result.completeExceptionally(Invalidated()) }
    }

    // All timer ownership changes occur under lock; cancellation/resumption occurs outside it.
    private fun scheduleTimer() {
        if (flushing || timer != null || pending.isEmpty()) return
        timer = scope.launch(start = CoroutineStart.LAZY) {
            val owner = currentCoroutineContext().job
            delay(10)
            flush(owner)
        }.also { it.start() }
    }

    private suspend fun flush(owner: Job) {
        var ownsFlush = false
        try {
            supervisorScope {
                val rejected = mutableListOf<Waiter<T, R>>()
                val jobs = synchronized(lock) {
                    // A cancelled timer that reached this monitor late must not drain its successor.
                    if (timer !== owner || !owner.isActive) return@supervisorScope
                    timer = null
                    flushing = true
                    ownsFlush = true
                    pending.values.forEach { entry ->
                        val invalid = entry.waiters.filter { !isValid(it.request) }
                        entry.waiters.removeAll(invalid.toSet())
                        rejected += invalid
                    }
                    val snapshot = pending.values.filter { it.waiters.isNotEmpty() }
                    pending.clear()
                    snapshot.groupBy { it.group }.values.map { entries ->
                        val flight = Flight(entries)
                        flights += flight
                        launch(start = CoroutineStart.LAZY) {
                            try {
                                val (active, requests) = synchronized(lock) {
                                    val active = entries.filter { it.waiters.isNotEmpty() }
                                    active to active.map { it.waiters.first().request }
                                }
                                if (active.isEmpty()) return@launch
                                val results = execute(requests)
                                check(results.size == active.size) {
                                    "Batch result count mismatch: expected ${active.size}, received ${results.size}"
                                }
                                val completions = synchronized(lock) {
                                    active.zip(results).flatMap { (entry, result) -> detach(listOf(entry)).map { it to result } }
                                }
                                completions.forEach { (waiter, result) -> waiter.result.complete(result) }
                            } catch (error: Exception) {
                                val failed = synchronized(lock) { detach(entries) }
                                failed.forEach { it.result.completeExceptionally(error) }
                            } finally { synchronized(lock) { flights.remove(flight) } }
                        }.also { flight.job = it }
                    }
                }
                rejected.forEach { it.result.completeExceptionally(Invalidated()) }
                jobs.forEach { it.start() }
                jobs.joinAll()
            }
        } finally {
            if (ownsFlush) synchronized(lock) {
                flights.removeAll { it.job?.isCompleted == true }
                flushing = false
                scheduleTimer()
            }
        }
    }
}
