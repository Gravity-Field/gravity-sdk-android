package ai.gravityfield.gravity_sdk.network

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ErrorReportLimiterTest {
    /** Distinct report types: digits would be folded into one type by [ErrorReportLimiter.fingerprintFor]. */
    private fun letters(n: Int) = "${'a' + n / 26}${'a' + n % 26}"
    private fun words(n: Int) = "${'a' + n / 676}${'a' + n / 26 % 26}${'a' + n % 26}"

    @Test fun authorizationValuesUseTheSameSanitizedSuccessfulFingerprint() {
        val limiter = ErrorReportLimiter(now = { 0L })
        val first = requireNotNull(limiter.begin("Authorization: Bearer ABC123", ""))
        assertEquals("Authorization: [redacted]", first.message)
        limiter.complete(first, ReportOutcome.DELIVERED)
        assertNull(limiter.begin("Authorization: Token XYZ789", ""))
        assertNull(limiter.begin("Authorization: [Bearer ZYX987]", ""))
    }

    private class Clock { var millis = 0L; fun limiter() = ErrorReportLimiter(now = { millis }) }

    @Test fun successfulDuplicateUsesSanitizedMessageAndStack() {
        val l = Clock().limiter()
        val p = requireNotNull(l.begin("GET https://u:FIRST@h/p?q=one", "https://h/s?q=one"))
        assertEquals("GET https://h/p", p.message)
        assertEquals("https://h/s", p.stacktrace)
        l.complete(p, ReportOutcome.DELIVERED)
        assertNull(l.begin("GET https://u:SECOND@h/p?q=two", "https://h/s?q=two"))
    }
    @Test fun differentStacksOfOneMessageAreOneType() {
        val l = Clock().limiter()
        assertNotNull(l.begin("[A] m", "s1"))
        assertNull(l.begin("[A] m", "s2"))
    }
    @Test fun stackIsNotPartOfTheTypeButMessageIs() {
        val l = Clock().limiter()
        l.complete(requireNotNull(l.begin("a\u0000b", "c")), ReportOutcome.DELIVERED)
        assertNull(l.begin("a\u0000b", "other stack"))
        assertNotNull(l.begin("a", "b\u0000c"))
    }
    @Test fun budgetCheckPrecedesSanitization() {
        var calls = 0
        val l = ErrorReportLimiter(now = { 0L }, sanitize = { text, _ -> calls++; text })
        repeat(10) { l.complete(requireNotNull(l.begin("message-${letters(it)}", "")), ReportOutcome.RETRYABLE) }
        assertEquals(20, calls)
        assertNull(l.begin("not formatted", "not formatted"))
        assertEquals(20, calls)
    }
    @Test fun zeroBudgetNeverSanitizes() {
        val l = ErrorReportLimiter(limit = 0, sanitize = { _, _ -> error("No formatting allowed") })
        assertNull(l.begin("ignored", "ignored"))
    }
    @Test fun duplicatesDoNotSpendOtherAdmissionSlots() {
        val l = Clock().limiter()
        l.complete(requireNotNull(l.begin("same", "")), ReportOutcome.DELIVERED)
        repeat(100) { assertNull(l.begin("same", "")) }
        repeat(9) { l.complete(requireNotNull(l.begin("distinct-${letters(it)}", "")), ReportOutcome.DELIVERED) }
        assertNull(l.begin("eleventh", ""))
    }
    @Test fun failedSendCanRetryWithinRemainingBudget() {
        val l = Clock().limiter()
        l.complete(requireNotNull(l.begin("same", "")), ReportOutcome.RETRYABLE)
        assertNotNull(l.begin("same", ""))
    }
    @Test fun failuresConsumeTenAttemptBudgetAndExpireAtExactlySixtySeconds() {
        val clock = Clock(); val l = clock.limiter()
        repeat(10) { l.complete(requireNotNull(l.begin("same", "")), ReportOutcome.RETRYABLE) }
        clock.millis = 59_999; assertNull(l.begin("same", ""))
        clock.millis = 60_000; assertNotNull(l.begin("same", ""))
    }
    @Test fun staggeredAdmissionsExpireIndividuallyRatherThanResettingWholeWindow() {
        val clock = Clock(); val l = clock.limiter()
        repeat(5) { l.complete(requireNotNull(l.begin("early-${letters(it)}", "")), ReportOutcome.RETRYABLE) }
        clock.millis = 30_000
        repeat(5) { l.complete(requireNotNull(l.begin("later-${letters(it)}", "")), ReportOutcome.RETRYABLE) }
        clock.millis = 59_999; assertNull(l.begin("blocked", ""))
        clock.millis = 60_000
        repeat(5) { l.complete(requireNotNull(l.begin("new-${letters(it)}", "")), ReportOutcome.RETRYABLE) }
        assertNull(l.begin("sixth", ""))
        clock.millis = 89_999; assertNull(l.begin("still blocked", ""))
        clock.millis = 90_000
        repeat(5) { l.complete(requireNotNull(l.begin("next-${letters(it)}", "")), ReportOutcome.RETRYABLE) }
        assertNull(l.begin("sixth again", ""))
    }
    @Test fun deliveredTypeIsNeverAdmittedAgainInThisLaunch() {
        val clock = Clock(); val l = clock.limiter()
        l.complete(requireNotNull(l.begin("same", "")), ReportOutcome.DELIVERED)
        clock.millis = 60_000; assertNull(l.begin("same", ""))
        clock.millis = 86_400_000; assertNull(l.begin("same", ""))
    }
    @Test fun inFlightTypeIsHeldUntilItsOutcome() {
        val clock = Clock(); val l = clock.limiter()
        val p = requireNotNull(l.begin("same", ""))
        clock.millis = 130_000; assertNull(l.begin("same", ""))
        l.complete(p, ReportOutcome.DELIVERED)
        assertNull(l.begin("same", ""))
    }
    @Test fun inflightCapSurvivesExpiryOfAttemptBudget() {
        val clock = Clock(); val l = clock.limiter()
        val held = List(10) { requireNotNull(l.begin("held-${letters(it)}", "")) }
        clock.millis = 60_000
        assertNull(l.begin("new", ""))
        l.complete(held.first(), ReportOutcome.RETRYABLE)
        assertNotNull(l.begin("new", ""))
    }
    @Test fun staleCompletionCannotReleaseOrMarkNewRetryDelivered() {
        val l = Clock().limiter()
        val old = requireNotNull(l.begin("same", "")); l.complete(old, ReportOutcome.RETRYABLE)
        val retry = requireNotNull(l.begin("same", "")); l.complete(old, ReportOutcome.DELIVERED)
        assertNull(l.begin("same", ""))
        l.complete(retry, ReportOutcome.RETRYABLE)
        assertNotNull(l.begin("same", ""))
    }
    @Test fun fingerprintUsesExactlyTheBoundedWireText() {
        val l = Clock().limiter()
        val first = requireNotNull(l.begin("m".repeat(2000) + "first", "s".repeat(6000) + "first"))
        assertEquals(1000, first.message.length); assertEquals(5000, first.stacktrace.length)
        l.complete(first, ReportOutcome.DELIVERED)
        assertNull(l.begin("m".repeat(2000) + "second", "s".repeat(6000) + "second"))
    }
    @Test fun deliveredTypesStayHeldWhileNewTypesUseTheFreedBudget() {
        val clock = Clock(); val l = clock.limiter()
        l.complete(requireNotNull(l.begin("early", "")), ReportOutcome.DELIVERED)
        clock.millis = 30_000; l.complete(requireNotNull(l.begin("late", "")), ReportOutcome.DELIVERED)
        clock.millis = 60_000
        assertNull(l.begin("early", "")); assertNull(l.begin("late", ""))
        assertNotNull(l.begin("fresh", ""))
    }
    @Test fun sameTypeIsAdmittedOncePerLaunchEvenAfterSixtySeconds() {
        var t = 0L
        val l = ErrorReportLimiter(now = { t })
        l.complete(l.begin("[Repository] POST failed: HTTP 503 /event", "")!!, ReportOutcome.DELIVERED)
        t = 3_600_000
        assertNull(l.begin("[Repository] POST failed: HTTP 502 /event", ""))   // 5xx is one type
        assertNotNull(l.begin("[Repository] POST failed: HTTP 400 /event", "")) // 4xx is another type
    }
    @Test fun explicitHttpClassesShareTheTypeOfTheirStatuses() {
        val limiter = Clock().limiter()
        limiter.complete(requireNotNull(limiter.begin("[X] HTTP 3xx", "")), ReportOutcome.DELIVERED)
        assertNull(limiter.begin("[X] HTTP 302", ""))
        limiter.complete(requireNotNull(limiter.begin("[X] HTTP 401", "")), ReportOutcome.DELIVERED)
        assertNull(limiter.begin("[X] HTTP 403", ""))
        assertNull(limiter.begin("[X] HTTP 4xx", ""))
        assertNotNull(limiter.begin("[X] HTTP 503", ""))
    }
    @Test fun arrowHttpStatusesKeepTheirClassInAnyMessage() {
        val limiter = Clock().limiter()
        limiter.complete(requireNotNull(limiter.begin("[X] request -> 401 failed", "")), ReportOutcome.DELIVERED)
        assertNull(limiter.begin("[X] request -> 403 failed", ""))
        val server = limiter.begin("[X] request -> 503 failed", "")
        assertNotNull("Arrow 5xx must not share the delivered 4xx type", server)
        limiter.complete(requireNotNull(server), ReportOutcome.DELIVERED)
        assertNull(limiter.begin("[X] request -> 502 failed", ""))
        assertNull(limiter.begin("[X] request -> 4xx failed", ""))
        assertNull(limiter.begin("[X] request -> 5xx failed", ""))
    }
    @Test fun fingerprintStripsIdsAndDigitsButKeepsStatusClass() {
        assertEquals("[Repository] campaign <id> failed after # ms: HTTP 5xx",
            ErrorReportLimiter.fingerprintFor("[Repository] campaign 3f2a9c1e7b8d failed after 5012 ms: HTTP 503"))
        assertEquals(ErrorReportLimiter.fingerprintFor("[X] id 123e4567-e89b-12d3-a456-426614174000"),
            ErrorReportLimiter.fingerprintFor("[X] id 00000000-0000-0000-0000-000000000001"))
    }
    @Test fun fingerprintKeepsWordsThatOnlyLookHex() {
        // No digit: an ordinary word such as "deadbeefcafe" or "facebook" is not an id.
        assertEquals("[X] facebook deadbeefcafe", ErrorReportLimiter.fingerprintFor("[X] facebook deadbeefcafe"))
        // Shorter than eight: digits fall back to '#', letters stay.
        assertEquals("[X] ab#c", ErrorReportLimiter.fingerprintFor("[X] ab12c"))
        assertEquals("[X] HTTP 4xx then HTTP #", ErrorReportLimiter.fingerprintFor("[X] HTTP 404 then HTTP 4040"))
    }
    @Test fun objectHashCodesAreOneType() {
        assertEquals(ErrorReportLimiter.fingerprintFor("[X] failed in Foo@d716361"),
            ErrorReportLimiter.fingerprintFor("[X] failed in Foo@1a2b3c"))
        assertEquals("[X] failed in Foo@<hash>", ErrorReportLimiter.fingerprintFor("[X] failed in Foo@1a2b3c"))
    }
    @Test fun ktorStatusIsReducedToItsClass() {
        fun ktor(status: String) = ErrorReportLimiter.fingerprintFor(
            "[Repository] Client request(POST https://h/visit) invalid: $status. Text: \"\"")
        assertNotEquals(ktor("404 Not Found"), ktor("500 Internal Server Error"))
        assertEquals(ktor("502 Bad Gateway"), ktor("503 Service Unavailable"))
        assertEquals("[Repository] Client request(POST https://h/visit) invalid: 5xx. Text: \"\"", ktor("503 Service Unavailable"))
    }
    @Test fun launchHoldsAtMostOneThousandTypes() {
        val l = ErrorReportLimiter(limit = Int.MAX_VALUE, now = { 0L })
        repeat(1000) { l.complete(requireNotNull(l.begin("type-${words(it)}", "")), ReportOutcome.DELIVERED) }
        assertNull(l.begin("type-${words(1000)}", ""))
        // A retryable outcome frees a slot again.
        val capped = ErrorReportLimiter(limit = Int.MAX_VALUE, now = { 0L })
        repeat(999) { capped.complete(requireNotNull(capped.begin("type-${words(it)}", "")), ReportOutcome.DELIVERED) }
        capped.complete(requireNotNull(capped.begin("last", "")), ReportOutcome.RETRYABLE)
        assertNotNull(capped.begin("type-${words(1000)}", ""))
    }
    @Test fun retryableDeliveryFailureReleasesTypeAndFinalKeepsIt() {
        val l = ErrorReportLimiter()
        l.complete(l.begin("[A] x", "")!!, ReportOutcome.RETRYABLE); assertNotNull(l.begin("[A] x", ""))
        val b = ErrorReportLimiter(); b.complete(b.begin("[B] y", "")!!, ReportOutcome.FINAL); assertNull(b.begin("[B] y", ""))
    }
    @Test fun tenPerMinuteBudgetStillApplies() {
        val clock = Clock(); val l = clock.limiter()
        repeat(10) { l.complete(requireNotNull(l.begin("type-${letters(it)}", "")), ReportOutcome.DELIVERED) }
        assertNull(l.begin("eleventh type", ""))
        clock.millis = 60_000
        assertNotNull(l.begin("eleventh type", ""))
    }
    @Test fun concurrentDistinctReportsAdmitOnlyTen() = runBlocking {
        val l = ErrorReportLimiter(now = { 0L }); val start = CompletableDeferred<Unit>()
        val jobs = List(100) { n -> async(Dispatchers.Default) { start.await(); l.begin("message-${letters(n)}", "") } }
        start.complete(Unit)
        assertEquals(10, jobs.awaitAll().count { it != null })
    }
    @Test fun concurrentDuplicatesAdmitOnlyOne() = runBlocking {
        val l = ErrorReportLimiter(now = { 0L }); val start = CompletableDeferred<Unit>()
        val jobs = List(100) { async(Dispatchers.Default) { start.await(); l.begin("same", "same") } }
        start.complete(Unit)
        assertEquals(1, jobs.awaitAll().count { it != null })
    }
}
