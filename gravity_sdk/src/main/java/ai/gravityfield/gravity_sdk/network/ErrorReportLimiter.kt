package ai.gravityfield.gravity_sdk.network

/** How an admitted report's delivery to sdk-sentry ended. */
internal enum class ReportOutcome {
    /** sdk-sentry answered 2xx. The type stays taken for the launch. */
    DELIVERED,

    /** Network failure, 3xx, 408, 429 or 5xx: the same report may be sent again. */
    RETRYABLE,

    /** Any other 4xx: sending it again would be refused again. */
    FINAL,
}

/**
 * Admits diagnostics before identity/payload work. A report type ([fingerprintFor] of the
 * sanitized message; the stack is not part of it) is admitted at most once per process,
 * unless its delivery ends [ReportOutcome.RETRYABLE]. At most [limit] attempts per minute
 * and [limit] deliveries in flight; failed attempts spend the budget too. At most
 * [maxLaunchTypes] types are held per launch; once full, new types are not admitted.
 */
internal class ErrorReportLimiter(
    limit: Int = 10,
    private val maxLaunchTypes: Int = 1000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sanitize: (String, Int) -> String = ErrorReportSanitizer::sanitizeText,
) {
    internal class Permit internal constructor(
        internal val fingerprint: String,
        val message: String,
        val stacktrace: String,
    )

    companion object {
        private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val objectHash = Regex("@[0-9a-f]+\\b")
        private val hexId = Regex("\\b(?=[0-9a-fA-F]*\\d)[0-9a-fA-F]{8,}\\b")
        // Preserve status classes in HTTP/arrow texts, including an already classified redirect.
        // Ktor's `invalid: 503 Service Unavailable` also loses the reason phrase.
        private val statusOrDigits = Regex("\\bHTTP ([1-5])(?:\\d\\d|xx)\\b|-> ([1-5])(?:\\d\\d|xx)\\b|: ([1-5])\\d\\d [A-Z][A-Za-z' -]*[A-Za-z]|\\d+")

        /**
         * The type of a report: [message] (already sanitized, with its `[section]` prefix) with
         * UUIDs and hex ids of eight or more characters that contain a digit replaced by `<id>`,
         * object hash codes (`Foo@d716361`) by `@<hash>`, `HTTP 503` by its class `HTTP 5xx`,
         * `-> 503` by `-> 5xx` (explicit classes such as `HTTP 3xx` stay unchanged),
         * Ktor's `: 503 Service Unavailable` by `: 5xx`, and every other run of digits by `#`.
         * All 5xx stay one type, while a lasting 4xx is not hidden behind an earlier 5xx.
         */
        fun fingerprintFor(message: String): String =
            message
                .replace(uuid, "<id>")
                .replace(objectHash, "@<hash>")
                .replace(hexId, "<id>")
                .replace(statusOrDigits) { m ->
                    m.groups[1]?.let { "HTTP ${it.value}xx" }
                        ?: m.groups[2]?.let { "-> ${it.value}xx" }
                        ?: m.groups[3]?.let { ": ${it.value}xx" }
                        ?: "#"
                }
    }

    private val limit = limit.coerceAtLeast(0)
    private val windowMillis = 60_000L
    private val attempts = mutableListOf<Long>()
    // Types admitted in this process; a type leaves only on a RETRYABLE outcome.
    private val launchTypes = mutableSetOf<String>()
    private val inFlight = mutableMapOf<String, Permit>()

    @Synchronized fun begin(message: String, stacktrace: String): Permit? {
        val time = now()
        attempts.removeAll { time - it >= windowMillis }
        // Bound hung requests as well, and reject spent budgets before sanitizing.
        if (attempts.size >= limit || inFlight.size >= limit) return null
        val cleanMessage = sanitize(message, 1000)
        val fingerprint = fingerprintFor(cleanMessage)
        if (fingerprint in launchTypes || launchTypes.size >= maxLaunchTypes) return null
        val permit = Permit(fingerprint, cleanMessage, sanitize(stacktrace, 5000))
        attempts += time
        launchTypes += fingerprint
        inFlight[fingerprint] = permit
        return permit
    }

    @Synchronized fun complete(permit: Permit, outcome: ReportOutcome) {
        // A stale/double completion must not release or settle a newer retry of the same type.
        if (inFlight[permit.fingerprint] !== permit) return
        inFlight.remove(permit.fingerprint)
        if (outcome == ReportOutcome.RETRYABLE) launchTypes.remove(permit.fingerprint)
    }
}
