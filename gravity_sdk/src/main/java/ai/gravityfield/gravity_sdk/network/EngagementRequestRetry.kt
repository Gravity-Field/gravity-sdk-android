package ai.gravityfield.gravity_sdk.network

import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** An engagement URL owns its retries; acknowledged URLs never rejoin another URL's retry. */
internal class EngagementRequestRetry(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun send(attempt: suspend () -> Unit) {
        val started = now()
        val delays = longArrayOf(1_000, 2_000, 4_000)
        var repeated = 0
        var failure: Throwable? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                attempt()
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = ReportPolicy.moreReportable(failure, error)
                val wait = delays.getOrNull(repeated)
                if (!retryable(error) || wait == null || now() - started + wait > 10_000) throw failure
                repeated++
                pause(wait)
            }
        }
    }

    private fun retryable(error: Throwable): Boolean {
        val status = when (error) {
            is EngagementHttpException -> error.status
            is ResponseException -> error.response.status.value
            else -> return ReportPolicy.isNetwork(error)
        }
        return status == 408 || status == 429 || status >= 500
    }
}
