package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.internal.LogMessageLevel
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.network.ReportPolicy
import ai.gravityfield.gravity_sdk.network.ReportVerdict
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

    /** Logs a warning locally only; [warning] also reports it. */
    fun w(prefix: String, message: String) {
        if (LogLevel.INFO.priority >= logLevel.priority) {
            Log.w(TAG, "[$prefix] $message")
        }
    }

    /**
     * Logs an error and, with [sendToBack], reports it to sdk-sentry (one report per type per
     * launch). [cause] is the failure being reported: [ReportPolicy] drops the report for a network
     * failure, HTTP 499 or 404 on `/choose`, and turns a TLS failure into one warning per launch.
     * [cause] only decides whether and how to report, so the message must say what failed
     * without exception text. [extra] goes to the report's `extra`.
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
        send(fullMessage, throwable?.stackTraceToString() ?: "", LogMessageLevel.ERROR, extra, cause)
    }

    /** Logs a warning locally and reports it to sdk-sentry with level `warning`, under the same policy. */
    fun warning(
        prefix: String,
        message: String,
        cause: Throwable? = null,
        extra: Map<String, String> = emptyMap(),
    ) {
        w(prefix, message)
        send("[$prefix] $message", "", LogMessageLevel.WARNING, extra, cause)
    }

    /**
     * Reports an already logged failure to [reportTarget], applying [ReportPolicy] to [cause].
     * Returns the background send, or null when nothing is sent.
     */
    internal fun send(
        fullMessage: String,
        stacktrace: String,
        level: LogMessageLevel = LogMessageLevel.ERROR,
        extra: Map<String, String> = emptyMap(),
        cause: Throwable? = null,
    ): Job? {
        if (!SdkConfiguration.snapshot.errorReportingEnabled) return null
        // Resolve the target at the call, not when the background send starts.
        val target = reportTarget
        return when (ReportPolicy.verdictFor(cause)) {
            ReportVerdict.SKIP -> null
            // A constant message is one type, so the per-launch limit lets one warning through.
            ReportVerdict.TLS_ONCE -> report {
                target().sendErrorMessage(
                    message = "[${ReportPolicy.TLS_PREFIX}] ${ReportPolicy.TLS_MESSAGE}",
                    stacktrace = "",
                    level = LogMessageLevel.WARNING,
                    extra = mapOf("error" to (ReportPolicy.tlsCause(cause!!) ?: cause).javaClass.simpleName),
                )
            }
            ReportVerdict.SEND -> report {
                target().sendErrorMessage(message = fullMessage, stacktrace = stacktrace, level = level, extra = extra)
            }
        }
    }

    /** Uses the same asynchronous reporting boundary for an injected repository/transport. */
    internal fun report(send: suspend () -> Unit): Job? =
        if (SdkConfiguration.snapshot.errorReportingEnabled) ioScope.launch {
            if (SdkConfiguration.snapshot.errorReportingEnabled) send()
        } else null
}
