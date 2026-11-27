package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.network.ReportPolicy
import io.ktor.http.fromHttpToGmtDate

/** How the queue treats a failed delivery of a queued `/event`. */
internal enum class EventFailureKind {
    /**
     * The request did not reach the server, or the client gave up on it (HTTP 499). TLS failures
     * land here too, with [EventFailure.tls].
     */
    NETWORK,

    /** The server saw the request but could not serve it: 408, 5xx, or 429/503 without a usable `Retry-After`. */
    SERVER,

    /** 429 or 503 with a usable `Retry-After`; wait [EventFailure.retryAfterMillis]. */
    RETRY_AFTER,

    /** The SDK is misconfigured for this server: 401, 403, 404, 407 or a redirect (3xx). */
    CONFIGURATION,

    /** The server refused this request for good: any other 4xx. */
    REJECTED,

    /** Something failed on the device: a non-network exception (bad endpoint included) or an unexpected status. */
    LOCAL,
}

/**
 * A failed delivery, classified by [classifyEventDelivery]. [status] is set when the server
 * answered; [retryAfterMillis] only for [EventFailureKind.RETRY_AFTER], already clamped to
 * [[MIN_RETRY_AFTER_MILLIS], [MAX_RETRY_AFTER_MILLIS]]; [tls] only for a TLS
 * [EventFailureKind.NETWORK] failure, which the caller reports as a warning.
 */
internal data class EventFailure(
    val kind: EventFailureKind,
    val status: Int? = null,
    val retryAfterMillis: Long? = null,
    val tls: Boolean = false,
) {
    val overload: Boolean get() = kind == EventFailureKind.SERVER && when (status) {
        408, 429, 502, 503, 504, 520, 521, 522, 523, 524, 525, 526, 527, 530 -> true
        else -> false
    }
}

/** Shortest pause a `Retry-After` header can ask for. */
internal const val MIN_RETRY_AFTER_MILLIS = 1_000L

/** Longest pause a `Retry-After` header can ask for. */
internal const val MAX_RETRY_AFTER_MILLIS = 3_600_000L

/**
 * Classifies one delivery attempt: the [response] that arrived, or the [error] thrown instead.
 * Returns null for a 2xx response. [nowMillis] is the moment the response arrived, used to
 * resolve a `Retry-After` HTTP date.
 *
 * The exception branch reuses [ReportPolicy.isTls] and [ReportPolicy.isNetwork], so the queue and
 * the error reporter agree on what a network failure is. Any other exception is
 * [EventFailureKind.LOCAL], including an invalid endpoint (`URISyntaxException`,
 * `IllegalArgumentException("Invalid event endpoint")`, `MalformedURLException`).
 *
 * Callers handle queue control exceptions (for example a cancelled send) before classifying:
 * they are not delivery failures, and here they would count as [EventFailureKind.LOCAL].
 */
internal fun classifyEventDelivery(response: EventDeliveryResponse?, error: Throwable?, nowMillis: Long): EventFailure? {
    if (error != null) {
        if (ReportPolicy.isTls(error)) return EventFailure(EventFailureKind.NETWORK, tls = true)
        if (ReportPolicy.isNetwork(error)) return EventFailure(EventFailureKind.NETWORK)
        return EventFailure(EventFailureKind.LOCAL)
    }
    if (response == null) return EventFailure(EventFailureKind.LOCAL)
    val status = response.status
    if (status in 200..299) return null
    if (status == 499) return EventFailure(EventFailureKind.NETWORK, status = status)
    if (status == 429 || status == 503) {
        parseRetryAfter(response.retryAfter, nowMillis)?.let {
            return EventFailure(EventFailureKind.RETRY_AFTER, status = status, retryAfterMillis = it)
        }
    }
    val kind = when {
        status == 408 || status == 429 || status in 500..599 -> EventFailureKind.SERVER
        status == 401 || status == 403 || status == 404 || status == 407 || status in 300..399 ->
            EventFailureKind.CONFIGURATION
        status in 400..499 -> EventFailureKind.REJECTED
        else -> EventFailureKind.LOCAL
    }
    return EventFailure(kind, status = status)
}

private val DELAY_SECONDS = Regex("^[0-9]+$")

/**
 * Parses the `Retry-After` header [values] of one response (a response may repeat the header):
 * the first usable value wins. A value is delay-seconds or an HTTP date. The pause is clamped to
 * [[MIN_RETRY_AFTER_MILLIS], [MAX_RETRY_AFTER_MILLIS]]; a number too long for a [Long] is the
 * maximum. Returns null when no value is usable: empty, not a number or date, negative, or a date
 * that is not in the future (a stale date must not turn every response into a 1 s pause).
 */
internal fun parseRetryAfter(values: List<String>, nowMillis: Long): Long? {
    for (raw in values) {
        val value = raw.trim()
        if (value.isEmpty()) continue
        if (DELAY_SECONDS.matches(value)) {
            val seconds = value.toLongOrNull() ?: return MAX_RETRY_AFTER_MILLIS
            if (seconds >= MAX_RETRY_AFTER_MILLIS / 1_000) return MAX_RETRY_AFTER_MILLIS
            return clampRetryAfter(seconds * 1_000)
        }
        val date = try {
            value.fromHttpToGmtDate().timestamp
        } catch (_: Exception) {
            continue
        }
        val delay = date - nowMillis
        if (delay > 0) return clampRetryAfter(delay)
    }
    return null
}

private fun clampRetryAfter(millis: Long): Long = millis.coerceIn(MIN_RETRY_AFTER_MILLIS, MAX_RETRY_AFTER_MILLIS)
