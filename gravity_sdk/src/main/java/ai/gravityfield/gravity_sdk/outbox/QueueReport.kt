package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.network.ErrorReportSanitizer

/** Why queue entries were dropped; [wire] is the text of the report message. */
internal enum class DropReason(val wire: String) {
    EXPIRED("expired"),
    OVERFLOW("overflow"),
    RETRY_BUDGET("retry budget"),
    REJECTED("HTTP"),
}

/** The queue storage step that failed. */
internal enum class StorageOperation { WRITE, DELETE }

/**
 * A diagnostic of the `/event` queue. The queue does not report each failed delivery: drops are
 * summarized once per pass ([Dropped]), and the error reporter limits each type per launch,
 * allowing undelivered reports to retry. Reports carry no event data, response bodies or
 * exception text: only statuses, counts and exception class names.
 */
internal sealed class QueueReport {
    /**
     * [count] entries dropped for [reason] in one pass. [status] is the HTTP status of a
     * [DropReason.REJECTED] drop. [errors] are the distinct failure descriptions behind the drop
     * (`HTTP 503`, an exception class name), at most [MAX_DESCRIPTIONS].
     */
    data class Dropped(
        val reason: DropReason,
        val count: Int,
        val status: Int? = null,
        val errors: List<String> = emptyList(),
    ) : QueueReport()

    /** The server could not serve an event; [retryAfterMillis] when it asked to wait. */
    data class ServerIncident(val status: Int?, val retryAfterMillis: Long?) : QueueReport()

    /** The server refused the SDK's configuration (401, 403, 404, 407, 3xx) and the queue paused. */
    data class ConfigurationPause(val status: Int) : QueueReport()

    /**
     * The server refused the SDK's configuration for an event sent without the queue (queue
     * disabled, entry not durable): nothing is paused. Shares the diagnostic type of
     * [ConfigurationPause] for the same HTTP class; queue state goes to the report's extra.
     */
    data class ConfigurationRefused(val status: Int) : QueueReport()

    /** A non-retryable 4xx rejected an event without a queue write; [error] contains no body. */
    data class RejectedOutsideQueue(val status: Int?, val error: String) : QueueReport()

    /** A send failed on the device; [type] is the exception class name. */
    data class LocalFailure(val type: String) : QueueReport()

    /** The queue file could not be written or cleaned up; [type] is the exception class name. */
    data class StorageFailure(val operation: StorageOperation, val type: String) : QueueReport()

    /** Stored entries could not be read: [lost] damaged, [futureVersion] of a newer schema. */
    data class Unreadable(val lost: Int, val futureVersion: Int) : QueueReport()

    /** A 2xx answer to an online or queued event could not be parsed. */
    object UnreadableResponse : QueueReport()

    /** An event body over the persistence limit went out without the queue. */
    object BodyTooLarge : QueueReport()

    /** A TLS failure: the same warning type as any other request's TLS failure. */
    object Tls : QueueReport()

    companion object {
        /** Distinct failure descriptions kept per drop summary. */
        const val MAX_DESCRIPTIONS = 5

        /** Longest failure description in a report. */
        const val MAX_DESCRIPTION_LENGTH = 200

        /** A sanitized description of at most [MAX_DESCRIPTION_LENGTH] characters. */
        fun boundedDescription(text: String): String =
            ErrorReportSanitizer.sanitizeText(text, MAX_DESCRIPTION_LENGTH)
    }
}

/**
 * The drops of one pass, grouped by reason and status in the order they first appeared.
 * Not thread-safe: the outbox touches it under its state lock.
 */
internal class DropSummary {
    private class Batch(var count: Int = 0, val errors: MutableList<String> = mutableListOf())
    private val batches = LinkedHashMap<Pair<DropReason, Int?>, Batch>()

    /** Records [count] entries dropped for [reason]; [error] describes the failure behind them. */
    fun add(reason: DropReason, count: Int = 1, status: Int? = null, error: String? = null) {
        if (count <= 0) return
        val batch = batches.getOrPut(reason to status) { Batch() }
        batch.count += count
        if (error != null && batch.errors.size < QueueReport.MAX_DESCRIPTIONS) {
            val description = QueueReport.boundedDescription(error)
            if (description !in batch.errors) batch.errors += description
        }
    }

    /** The summaries recorded so far, one per reason and status; empties the summary. */
    fun take(): List<QueueReport.Dropped> {
        val reports = batches.map { (key, batch) ->
            QueueReport.Dropped(key.first, batch.count, key.second, batch.errors.toList())
        }
        batches.clear()
        return reports
    }
}

/** The description of a delivery failure: the HTTP status or the exception class, never a body. */
internal fun failureDescription(response: EventDeliveryResponse?, error: Throwable?): String =
    error?.javaClass?.simpleName?.takeIf { it.isNotEmpty() } ?: error?.javaClass?.name
        ?: response?.let { "HTTP ${it.status}" } ?: "unknown"
