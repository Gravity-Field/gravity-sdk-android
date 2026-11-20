package ai.gravityfield.gravity_sdk.outbox

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

/** Why the queue waits before its next deferred send. */
internal enum class PauseKind { NETWORK, SERVER, RETRY_AFTER, CONFIGURATION }

/**
 * The one pause of the `/event` queue, on the monotonic [clock], with its own ladder per kind.
 *
 * A delay is `round(step * (0.8 + 0.4 * random()))`, then the ladder's cap (the network ladder
 * has none). A new pause never cuts a longer running one short: the deadline that comes later
 * stays, with its kind. Two exceptions: a pause of the same kind that is running keeps its step
 * and its end, and a server answer always replaces a network pause (the network is evidently
 * back). A ladder moves one step each time its pause starts.
 *
 * [networkRecovered] may be called on any thread: it sets an atomic flag that the next read
 * applies. Everything else runs under the outbox's state lock.
 */
internal class EventQueuePause(
    private val clock: () -> Long,
    private val random: () -> Double,
) {
    companion object {
        val NETWORK_STEPS = longArrayOf(5_000, 15_000, 45_000, 120_000, 300_000, 900_000)
        val SERVER_STEPS = longArrayOf(5_000, 15_000, 45_000, 120_000, 300_000, 900_000, 1_800_000)
        const val SERVER_CAP = 1_800_000L

        /** What is left of a network pause after the clock moved back is capped by it. */
        private const val NETWORK_REMAINING_CAP = MAX_RETRY_AFTER_MILLIS
        private const val NETWORK_RECOVERED = 1
    }

    private val signals = AtomicInteger()
    private var current: PauseKind? = null
    private var deadline = 0L
    private var networkStep = 0
    private var serverStep = 0

    /** The running pause, or null once it has ended. */
    val kind: PauseKind? get() { settle(clock()); return current }

    /** How long the queue still waits; 0 when no pause is running. */
    fun remainingMillis(): Long {
        val now = clock()
        settle(now)
        return if (current == null) 0 else deadline - now
    }

    /** A network failure: the request did not reach the server. */
    fun network() {
        if (begin(PauseKind.NETWORK) { delay(NETWORK_STEPS, networkStep, null) }) networkStep = next(networkStep, NETWORK_STEPS)
    }

    /** A server failure (408, 429 or 5xx without `Retry-After`) or a local exception. */
    fun server() {
        if (begin(PauseKind.SERVER) { delay(SERVER_STEPS, serverStep, SERVER_CAP) }) serverStep = next(serverStep, SERVER_STEPS)
    }

    /** The network is back (any thread): ends a network pause and restarts its ladder, nothing else. */
    fun networkRecovered() = signal(NETWORK_RECOVERED)

    /**
     * The host flushes the queue: a network or server pause ends now, and both ladders keep
     * their step. Returns whether the queue may send.
     */
    fun liftForFlush(): Boolean {
        settle(clock())
        if (current == PauseKind.NETWORK || current == PauseKind.SERVER) current = null
        return true
    }

    /** The queue was cleared: the network pause, which is about this device, ends. A server pause stays. */
    fun liftClientPauses() {
        settle(clock())
        networkStep = 0
        if (current == PauseKind.NETWORK) current = null
    }

    /** A deferred send was delivered: the network and server ladders start over. */
    fun delivered() {
        networkStep = 0
        serverStep = 0
    }

    // getAndUpdate requires API 24; the same atomic merge on minSdk 21.
    private fun signal(bit: Int) {
        while (true) {
            val previous = signals.get()
            if (signals.compareAndSet(previous, previous or bit)) return
        }
    }

    /** Applies pending signals, ends a pause that is over, and caps what is left of one. */
    private fun settle(now: Long) {
        val pending = signals.getAndSet(0)
        if (pending and NETWORK_RECOVERED != 0) {
            networkStep = 0
            if (current == PauseKind.NETWORK) current = null
        }
        val kind = current ?: return
        val left = deadline - now
        if (left <= 0) { current = null; return }
        val cap = cap(kind)
        if (left > cap) deadline = now + cap
    }

    /**
     * Starts [kind] for [delay] unless a pause that wins is running; returns whether it started.
     * The delay is read after pending signals are applied: a recovery restarts its ladder first.
     */
    private inline fun begin(kind: PauseKind, delay: () -> Long): Boolean {
        // A recovery observed before this failure cannot end the failure's pause.
        val now = clock()
        settle(now)
        val running = current
        if (running == kind) return false
        val replaceable = running == null || (running == PauseKind.NETWORK && kind != PauseKind.NETWORK)
        val end = now + delay()
        if (!replaceable && deadline >= end) return false
        current = kind
        deadline = end
        return true
    }

    private fun delay(steps: LongArray, step: Int, cap: Long?): Long {
        val base = steps[step.coerceIn(0, steps.size - 1)]
        val delay = (base * (0.8 + 0.4 * random())).roundToLong()
        return if (cap != null) minOf(delay, cap) else delay
    }

    private fun next(step: Int, steps: LongArray) = (step + 1).coerceAtMost(steps.size - 1)

    private fun cap(kind: PauseKind): Long = when (kind) {
        PauseKind.SERVER -> SERVER_CAP
        PauseKind.NETWORK, PauseKind.RETRY_AFTER, PauseKind.CONFIGURATION -> NETWORK_REMAINING_CAP
    }
}
