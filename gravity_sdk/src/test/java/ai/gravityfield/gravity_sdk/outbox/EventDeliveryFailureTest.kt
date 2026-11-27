package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.http.toHttpDate
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventDeliveryFailureTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private fun k(s: Int, ra: List<String> = emptyList()) =
        classifyEventDelivery(EventDeliveryResponse(s, "", ra), null, 0)?.kind

    @Test fun statusesMapToKinds() {
        for (s in listOf(200, 201, 204, 299)) assertNull("$s", k(s))
        assertEquals(EventFailureKind.SERVER, k(500))
        assertEquals(EventFailureKind.SERVER, k(502))
        assertEquals(EventFailureKind.SERVER, k(599))
        assertEquals(EventFailureKind.SERVER, k(408))
        assertEquals(EventFailureKind.SERVER, k(429))
        assertEquals(EventFailureKind.SERVER, k(503))
        assertEquals(EventFailureKind.RETRY_AFTER, k(503, listOf("7")))
        assertEquals(EventFailureKind.RETRY_AFTER, k(429, listOf("7")))
        for (s in listOf(300, 301, 302, 304, 307, 308, 401, 403, 404, 407)) {
            assertEquals("$s", EventFailureKind.CONFIGURATION, k(s))
        }
        for (s in listOf(400, 405, 409, 410, 413, 422, 451)) assertEquals("$s", EventFailureKind.REJECTED, k(s))
        assertEquals(EventFailureKind.NETWORK, k(499))
        for (s in listOf(0, 100, 199, 600, 999)) assertEquals("$s", EventFailureKind.LOCAL, k(s))
    }

    @Test fun failureCarriesStatusAndClampedRetryAfter() {
        assertEquals(EventFailure(EventFailureKind.RETRY_AFTER, status = 503, retryAfterMillis = 7_000L),
            classifyEventDelivery(status(503, listOf("7")), null, 0))
        assertEquals(EventFailure(EventFailureKind.SERVER, status = 500), classifyEventDelivery(status(500), null, 0))
        assertEquals(EventFailure(EventFailureKind.NETWORK, status = 499), classifyEventDelivery(status(499), null, 0))
        assertEquals(EventFailure(EventFailureKind.CONFIGURATION, status = 404), classifyEventDelivery(status(404), null, 0))
        assertEquals(EventFailure(EventFailureKind.REJECTED, status = 400), classifyEventDelivery(status(400), null, 0))
    }

    @Test fun retryAfterOnlyCountsFor429And503() {
        assertEquals(EventFailure(EventFailureKind.SERVER, status = 500), classifyEventDelivery(status(500, listOf("7")), null, 0))
        assertEquals(EventFailure(EventFailureKind.SERVER, status = 408), classifyEventDelivery(status(408, listOf("7")), null, 0))
        assertEquals(EventFailureKind.REJECTED, k(400, listOf("7")))
    }

    @Test fun unusableRetryAfterOn429Or503IsServer() {
        val now = 1_700_000_000_000L
        val past = GMTDate(now - 1_000).toHttpDate()
        for (values in listOf(listOf(""), listOf("abc"), listOf("-5"), listOf("abc", "", past), listOf(past))) {
            assertEquals("$values", EventFailure(EventFailureKind.SERVER, status = 503),
                classifyEventDelivery(status(503, values), null, now))
            assertEquals("$values", EventFailure(EventFailureKind.SERVER, status = 429),
                classifyEventDelivery(status(429, values), null, now))
        }
    }

    @Test fun exceptionsMapToKinds() {
        assertEquals(EventFailure(EventFailureKind.NETWORK), classifyEventDelivery(null, java.net.ConnectException(), 0))
        assertEquals(EventFailure(EventFailureKind.NETWORK), classifyEventDelivery(null, java.net.UnknownHostException("x"), 0))
        assertEquals(EventFailure(EventFailureKind.NETWORK), classifyEventDelivery(null, java.net.SocketTimeoutException(), 0))
        assertEquals(EventFailure(EventFailureKind.NETWORK), classifyEventDelivery(null, javax.net.ssl.SSLException("read"), 0))
        assertEquals(EventFailure(EventFailureKind.NETWORK, tls = true),
            classifyEventDelivery(null, javax.net.ssl.SSLHandshakeException("x"), 0))
        assertEquals(EventFailure(EventFailureKind.NETWORK, tls = true),
            classifyEventDelivery(null, javax.net.ssl.SSLPeerUnverifiedException("x"), 0))
        assertEquals(EventFailureKind.LOCAL, classifyEventDelivery(null, IllegalStateException(), 0)!!.kind)
        assertEquals(EventFailureKind.LOCAL, classifyEventDelivery(null, java.io.FileNotFoundException(), 0)!!.kind)
        assertEquals(EventFailureKind.LOCAL, classifyEventDelivery(null, java.net.MalformedURLException(), 0)!!.kind)
    }

    @Test fun invalidEndpointErrorsAreLocal() {
        assertEquals(EventFailure(EventFailureKind.LOCAL),
            classifyEventDelivery(null, IllegalArgumentException("Invalid event endpoint"), 0))
        assertEquals(EventFailure(EventFailureKind.LOCAL),
            classifyEventDelivery(null, java.net.URISyntaxException("http://bad host", "Illegal character"), 0))
    }

    @Test fun invalidEndpointFromTransportIsLocal() = runBlocking {
        for (route in listOf("local.test", "ftp://local.test", "http://", "http://bad host")) {
            val error = runCatching {
                GravityRepository(endpoint = { route }, errorEndpoint = { "http://127.0.0.1:1/error" })
                    .sendQueuedEvent(queued("{}"), "key")
            }.exceptionOrNull()
            assertTrue("$route: $error", error is IllegalArgumentException || error is java.net.URISyntaxException)
            assertEquals("$route", EventFailure(EventFailureKind.LOCAL), classifyEventDelivery(null, error, 0))
        }
    }

    @Test fun errorWinsOverResponse() {
        assertEquals(EventFailure(EventFailureKind.NETWORK),
            classifyEventDelivery(status(200), java.net.ConnectException(), 0))
        assertEquals(EventFailure(EventFailureKind.LOCAL), classifyEventDelivery(null, null, 0))
    }

    @Test fun retryAfterParsingAndClamp() {
        assertEquals(1_000L, parseRetryAfter(listOf("0"), 0))
        assertEquals(1_000L, parseRetryAfter(listOf("1"), 0))
        assertEquals(120_000L, parseRetryAfter(listOf("120"), 0))
        assertEquals(120_000L, parseRetryAfter(listOf(" 120 "), 0))
        assertEquals(3_600_000L, parseRetryAfter(listOf("3600"), 0))
        assertEquals(3_600_000L, parseRetryAfter(listOf("3601"), 0))
        assertEquals(3_600_000L, parseRetryAfter(listOf("9223372036854775"), 0))
        assertEquals(3_600_000L, parseRetryAfter(listOf("99999999999999999999"), 0))
        assertEquals(7_000L, parseRetryAfter(listOf("abc", "7"), 0))
        assertEquals(7_000L, parseRetryAfter(listOf("7", "120"), 0))
        assertNull(parseRetryAfter(listOf("-5"), 0))
        assertNull(parseRetryAfter(listOf("+5"), 0))
        assertNull(parseRetryAfter(listOf("1.5"), 0))
        assertNull(parseRetryAfter(listOf(""), 0))
        assertNull(parseRetryAfter(listOf("   "), 0))
        assertNull(parseRetryAfter(listOf("abc"), 0))
        assertNull(parseRetryAfter(listOf("٣"), 0))
        assertNull(parseRetryAfter(emptyList(), 0))
        val now = 1_700_000_000_000L
        assertEquals(30_000L, parseRetryAfter(listOf(GMTDate(now + 30_000).toHttpDate()), now))
        // HTTP dates have whole seconds: 300 ms ahead is clamped up to 1 s.
        assertEquals(1_000L, parseRetryAfter(listOf(GMTDate(now).toHttpDate()), now - 300))
        assertEquals(3_600_000L, parseRetryAfter(listOf(GMTDate(now + 86_400_000).toHttpDate()), now))
        assertNull(parseRetryAfter(listOf(GMTDate(now - 1_000).toHttpDate()), now))
        assertNull(parseRetryAfter(listOf(GMTDate(now).toHttpDate()), now))
        assertEquals(30_000L, parseRetryAfter(listOf(GMTDate(now - 1_000).toHttpDate(), GMTDate(now + 30_000).toHttpDate()), now))
    }

    @Test fun transportCarriesRetryAfterHeader() = runBlocking {
        val previous = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val server = HeadlessRecordingServer { _, _ -> 503 to "" }
        server.responseHeaders = listOf("Retry-After" to "9")
        server.start()
        try {
            val repo = GravityRepository(endpoint = { server.url }, errorEndpoint = { "${server.url}/error" })
            val response = repo.sendQueuedEvent(queued("{}"), "key")
            assertEquals(503, response.status)
            assertEquals(listOf("9"), response.retryAfter)
            assertEquals(EventFailure(EventFailureKind.RETRY_AFTER, status = 503, retryAfterMillis = 9_000L),
                classifyEventDelivery(response, null, 0))

            server.responseHeaders = listOf("Retry-After" to "abc", "Retry-After" to "4")
            val repeated = repo.sendQueuedEvent(queued("{}"), "key")
            // Both values arrive; the JVM HttpURLConnection behind Robolectric lists repeats in
            // reverse wire order, so only the set is checked. One usable value wins either way.
            assertEquals(listOf("4", "abc"), repeated.retryAfter.sorted())
            assertEquals(4_000L, classifyEventDelivery(repeated, null, 0)!!.retryAfterMillis)

            server.responseHeaders = emptyList()
            assertEquals(emptyList<String>(), repo.sendQueuedEvent(queued("{}"), "key").retryAfter)
            assertEquals(listOf("/event", "/event", "/event"), server.paths)
        } finally {
            server.stop()
            GravitySDK.instance.errorReportingEnabled = previous
        }
    }
}
