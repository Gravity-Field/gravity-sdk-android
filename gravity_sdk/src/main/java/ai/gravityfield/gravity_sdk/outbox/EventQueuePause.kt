package ai.gravityfield.gravity_sdk.outbox

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

/** Why the queue waits before its next deferred send. */
internal enum class PauseKind { NETWORK, SERVER, RETRY_AFTER, CONFIGURATION }

/**
 * The one pause of the `/event` queue, on the monotonic [clock], with its own ladder per kind.
 *
 * A delay is `round(step * (0.8 + 0.4 * random()))`, then the ladder's cap (the network ladder
 * has none); a `Retry-After` pause waits exactly what the server asked for. A new pause never
 * cuts a longer running one short: the deadline that comes later stays, with its kind. Two
 * exceptions: a pause of the same kind that is running keeps its step and its end (a later
 * `Retry-After` extends one), and a server answer always replaces a network pause (the network
 * is evidently back). A ladder moves one step each time its pause starts; only a delivery
 * restarts the server and configuration ladders.
 *
 * [networkRecovered] and [configurationChanged] may be called on any thread: they set an atomic
 * flag that the next read applies. Everything else runs under the outbox's state lock.
 */
internal class EventQueuePause(
    private val clock: () -> Long,
    private val random: () -> Double,
) {
    companion object {
        val NETWORK_STEPS = longArrayOf(5_000, 15_000, 45_000, 120_000, 300_000, 900_000)
        val SERVER_STEPS = longArrayOf(5_000, 15_000, 45_000, 120_000, 300_000, 900_000, 1_800_000)
        const val SERVER_CAP = 1_800_000L
        val CONFIGURATION_STEPS = longArrayOf(60_000, 120_000, 300_000, 900_000, 1_800_000, 3_600_000)
        const val CONFIGURATION_CAP = 3_600_000L

        /** What is left of a network pause after the clock moved back is capped by it. */
        private const val NETWORK_REMAINING_CAP = MAX_RETRY_AFTER_MILLIS
        private const val NETWORK_RECOVERED = 1
        private const val CONFIGURATION_CHANGED = 2
    }

    private val signals = AtomicInteger()
    private var current: PauseKind? = null
    private var startedAtMillis = 0L
    private var deadline = 0L
    private var networkStep = 0
    private var serverStep = 0
    private var configurationStep = 0
    private var serverOverload = false

    /** The running pause, or null once it has ended. */
    val kind: PauseKind? get() { settle(clock()); return current }

    /** The current pause's start on [clock], or null once it has ended. */
    val startedAt: Long? get() { settle(clock()); return startedAtMillis.takeIf { current != null } }

    /** Whether an overload answer protects the running pause from an `/event` delivery. */
    val isServerOverload: Boolean get() { settle(clock()); return current != null && serverOverload }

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
    fun server(overload: Boolean = false) {
        if (begin(PauseKind.SERVER) { serverDelay(serverStep) }) {
            serverStep = next(serverStep, SERVER_STEPS)
        }
        if (overload && current != null) serverOverload = true
    }

    /** A jittered server delay for [step], shared by the queue and personal retries. */
    fun serverDelay(step: Int): Long = delay(SERVER_STEPS, step, SERVER_CAP)

    /**
     * The server asked to wait [millis] (429 or 503 with `Retry-After`, already clamped). Not a
     * ladder: the wait is exact, and a running `Retry-After` pause only ever gets longer.
     */
    fun retryAfter(millis: Long) {
        val now = clock()
        settle(now)
        if (current == PauseKind.RETRY_AFTER) {
            if (now + millis > deadline) deadline = now + millis
            return
        }
        begin(PauseKind.RETRY_AFTER) { millis }
    }

    /** The server refused this setup (401, 403, 404, 407, 3xx): the whole queue waits. */
    fun configuration() {
        if (begin(PauseKind.CONFIGURATION) { delay(CONFIGURATION_STEPS, configurationStep, CONFIGURATION_CAP) }) {
            configurationStep = next(configurationStep, CONFIGURATION_STEPS)
        }
    }

    /** The network is back (any thread): ends a network pause and restarts its ladder, nothing else. */
    fun networkRecovered() = signal(NETWORK_RECOVERED)

    /**
     * A new key, section or route (any thread): what the server refused may work now, and a
     * network failure on the old route says nothing about the new one. Ends a configuration or
     * network pause and restarts the network ladder; the configuration ladder keeps its step,
     * so a setup that is still wrong keeps backing off. Server and `Retry-After` pauses stay:
     * they are about the server, not this setup.
     */
    fun configurationChanged() = signal(CONFIGURATION_CHANGED)

    /**
     * The host flushes the queue: a network, server or configuration pause ends now, and every
     * ladder keeps its step. A `Retry-After` pause is the server's explicit request: it stays,
     * and this returns false (the queue may not send).
     */
    fun liftForFlush(): Boolean {
        settle(clock())
        if (current == PauseKind.RETRY_AFTER) return false
        endPause()
        return true
    }

    /**
     * The queue was cleared: a network or configuration pause, which is about this device and
     * its setup, ends and its ladder starts over. A server or `Retry-After` pause keeps its end
     * and step: it is the server's request (row 13).
     */
    fun liftClientPauses() {
        settle(clock())
        networkStep = 0
        configurationStep = 0
        if (current == PauseKind.NETWORK || current == PauseKind.CONFIGURATION) endPause()
    }

    /** A queued delivery or an online 2xx ending a server or configuration pause restarts the ladders. */
    fun delivered() {
        networkStep = 0
        serverStep = 0
        configurationStep = 0
    }

    private fun endPause() {
        current = null
        serverOverload = false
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
        if (pending and (NETWORK_RECOVERED or CONFIGURATION_CHANGED) != 0) {
            networkStep = 0
            if (current == PauseKind.NETWORK) endPause()
        }
        if (pending and CONFIGURATION_CHANGED != 0 && current == PauseKind.CONFIGURATION) endPause()
        val kind = current ?: return
        val left = deadline - now
        if (left <= 0) { endPause(); return }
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
        startedAtMillis = now
        deadline = end
        serverOverload = false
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
        PauseKind.CONFIGURATION -> CONFIGURATION_CAP
        PauseKind.NETWORK, PauseKind.RETRY_AFTER -> NETWORK_REMAINING_CAP
    }
}
