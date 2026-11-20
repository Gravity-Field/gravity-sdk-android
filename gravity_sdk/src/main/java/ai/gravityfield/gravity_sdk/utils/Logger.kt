package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.internal.LogMessageLevel
import ai.gravityfield.gravity_sdk.network.GravityRepository
import android.util.Log
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal object Logger {

    private const val TAG = "GravitySDK"

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Internal switch lets local transport tests disable remote diagnostics without reflection.
    @Volatile internal var errorReportingEnabled = true

    /**
     * Repository that sends [e] and [warning] reports. Tests point it at a repository with a
     * loopback `errorEndpoint` and a fresh limiter, so they neither reach sdk-sentry nor share
     * report types across the JVM, and restore the default afterwards.
     */
    @VisibleForTesting
    @Volatile internal var reportTarget: () -> GravityRepository = { GravityRepository.instance }

    var logLevel: LogLevel = LogLevel.NONE
        private set

    fun configure(logLevel: LogLevel) {
        this.logLevel = logLevel
    }

    fun d(prefix: String, message: String) {
        if (LogLevel.DEBUG.priority >= logLevel.priority) {
            Log.d(TAG, "[$prefix] $message")
        }
    }

    fun i(prefix: String, message: String) {
        if (LogLevel.INFO.priority >= logLevel.priority) {
            Log.i(TAG, "[$prefix] $message")
        }
    }

    /**
     * Logs an error and, with [sendToBack], reports it to sdk-sentry (one report per type per
     * launch). [cause] is the failure being reported; [extra] goes to the report's `extra`.
     */
    fun e(
        prefix: String,
        message: String,
        throwable: Throwable? = null,
        sendToBack: Boolean = true,
        cause: Throwable? = throwable,
        extra: Map<String, String> = emptyMap(),
    ) {
        val fullMessage = "[$prefix] $message"
        if (LogLevel.ERROR.priority >= logLevel.priority) {
            Log.e(TAG, fullMessage, throwable)
        }

        if (!sendToBack) return
        // Resolve the target at the call, not when the background send starts.
        val target = reportTarget
        report {
            target().sendErrorMessage(
                message = fullMessage,
                stacktrace = throwable?.stackTraceToString() ?: "",
                extra = extra,
            )
        }
    }

    /** Logs a warning locally and reports it to sdk-sentry with level `warning`. */
    fun warning(
        prefix: String,
        message: String,
        cause: Throwable? = null,
        extra: Map<String, String> = emptyMap(),
    ) {
        val fullMessage = "[$prefix] $message"
        if (LogLevel.INFO.priority >= logLevel.priority) {
            Log.w(TAG, fullMessage)
        }

        val target = reportTarget
        report {
            target().sendErrorMessage(
                message = fullMessage,
                stacktrace = "",
                level = LogMessageLevel.WARNING,
                extra = extra,
            )
        }
    }

    /** Uses the same asynchronous reporting boundary for an injected repository/transport. */
    internal fun report(send: suspend () -> Unit): Job? =
        if (errorReportingEnabled) ioScope.launch { send() } else null
}
