package ai.gravityfield.gravity_sdk.outbox

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

/** Mutable timing state is IO-mutex confined; caller-thread recovery signals never wait on it. */
internal class EventRetryPause(
    private val clock: () -> Long,
    private val random: () -> Double,
) {
    private val signals = AtomicInteger()
    private var deadline: Long? = null
    private var level = 0
    private var serverFailure = false

    fun networkRecovered() = signal(1)
    fun foregroundOrSettingsChanged() = signal(2)
    // getAndUpdate requires API24; preserve the same atomic merge on minSdk21.
    private fun signal(bit: Int) {
        while (true) {
            val previous = signals.get()
            if (signals.compareAndSet(previous, previous or bit)) return
        }
    }
    fun reset() { deadline = null; level = 0; serverFailure = false }

    fun remainingMillis(): Long {
        val recovery = signals.getAndSet(0)
        if (recovery and 2 != 0 || recovery and 1 != 0 &&
            (!serverFailure || deadline?.let { it <= clock() } != false)) reset()
        return deadline?.let { (it - clock()).coerceAtLeast(0) } ?: 0
    }

    fun deferOnlineFailure(server: Boolean) {
        // Multiple online callers must neither trigger an immediate replay storm
        // nor repeatedly advance/prolong the shared deferred retry schedule.
        if (remainingMillis() == 0L) schedule(server, 0)
    }

    fun failed(server: Boolean) {
        // A recovery observed before this failure cannot clear the new failure's pause.
        remainingMillis()
        schedule(server, level)
        level = (level + 1).coerceAtMost(5)
    }

    private fun schedule(server: Boolean, attemptLevel: Int) {
        val base = longArrayOf(5_000, 15_000, 45_000, 120_000, 300_000, 900_000)[attemptLevel.coerceAtMost(5)]
        val delay = (base * (0.8 + 0.4 * random())).roundToLong()
        deadline = clock() + delay
        serverFailure = server
    }
}
