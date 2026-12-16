package ai.gravityfield.gravity_sdk.utils

import kotlinx.coroutines.delay

/** Saturating milliseconds avoid wrapping a large configured age limit into an expired budget. */
internal fun isAutomaticContentFresh(startedAt: Long, now: Long, timeout: Long, delayMillis: Long): Boolean {
    val ageLimit = timeout.coerceAtLeast(0)
    val extra = delayMillis.coerceAtLeast(0)
    val budget = if (ageLimit > Long.MAX_VALUE - extra) Long.MAX_VALUE else ageLimit + extra
    return now - startedAt <= budget
}

/** Keep a pending reservation responsive to locks, screen and identity changes. */
internal suspend fun awaitAutomaticPresentationDelay(
    delayMillis: Long,
    sleep: suspend (Long) -> Unit = { delay(it) },
    now: () -> Long = { System.nanoTime() / 1_000_000 },
    isEligible: () -> Boolean,
): Boolean {
    val duration = delayMillis.coerceAtLeast(0)
    val started = now()
    val deadline = if (started > Long.MAX_VALUE - duration) Long.MAX_VALUE else started + duration
    while (isEligible()) {
        val remaining = deadline - now()
        if (remaining <= 0L) return true
        sleep(minOf(remaining, 50L))
    }
    return false
}
