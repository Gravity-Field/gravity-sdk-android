package ai.gravityfield.gravity_sdk.network

import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportPolicyTest {
    @Test fun verdicts() {
        assertEquals(ReportVerdict.SKIP, ReportPolicy.verdictFor(java.net.UnknownHostException("h")))
        assertEquals(ReportVerdict.SKIP, ReportPolicy.verdictFor(java.net.SocketTimeoutException()))
        assertEquals(ReportVerdict.TLS_ONCE, ReportPolicy.verdictFor(javax.net.ssl.SSLHandshakeException("x")))
        assertEquals(ReportVerdict.TLS_ONCE, ReportPolicy.verdictFor(java.io.IOException(javax.net.ssl.SSLPeerUnverifiedException("x"))))
        assertEquals(ReportVerdict.SEND, ReportPolicy.verdictFor(IllegalStateException("x")))
    }

    @Test fun everyNetworkFailureIsSkipped() {
        val network = listOf(
            java.net.ConnectException("refused"),
            java.net.SocketException("reset"),
            java.io.EOFException(),
            java.io.IOException("unexpected end of stream"),
            HttpRequestTimeoutException("https://host/v2/visit", 5000),
            ConnectTimeoutException("Connect timeout has expired"),
            // A broken TLS connection is a network failure, not a TLS one.
            javax.net.ssl.SSLException("Read error: ssl=0x7b: I/O error during system call, Connection reset by peer"),
            javax.net.ssl.SSLHandshakeException("Handshake failed").apply { initCause(java.net.SocketException("reset")) },
            javax.net.ssl.SSLHandshakeException("Handshake failed").apply { initCause(java.io.EOFException()) },
        )
        for (error in network) {
            assertTrue(error.toString(), ReportPolicy.isNetwork(error))
            assertFalse(error.toString(), ReportPolicy.isTls(error))
            assertEquals(error.toString(), ReportVerdict.SKIP, ReportPolicy.verdictFor(error))
        }
    }

    @Test fun onlyTheTopLevelDecidesNetwork() {
        // The chain is not walked: a wrapper around a network failure is reported.
        assertEquals(ReportVerdict.SEND, ReportPolicy.verdictFor(IllegalStateException(java.net.ConnectException("refused"))))
    }

    @Test fun ioExceptionsThatAreNotNetworkAreReported() {
        val reported = listOf(
            java.net.MalformedURLException("no protocol"),
            java.net.UnknownServiceException("CLEARTEXT communication to host not permitted by network security policy"),
            java.net.ProtocolException("unexpected end"),
            java.nio.charset.CharacterCodingException(),
            java.io.FileNotFoundException("/data/queue.json"),
            java.nio.file.AccessDeniedException("/data/queue.json"),
        )
        for (error in reported) {
            assertFalse(error.toString(), ReportPolicy.isNetwork(error))
            assertEquals(error.toString(), ReportVerdict.SEND, ReportPolicy.verdictFor(error))
        }
    }

    @Test fun tlsFailuresAndTheirFirstTlsCause() {
        val unverified = javax.net.ssl.SSLPeerUnverifiedException("x")
        assertEquals(ReportVerdict.TLS_ONCE, ReportPolicy.verdictFor(unverified))
        val certificate = java.security.cert.CertificateException("expired")
        val handshake = javax.net.ssl.SSLHandshakeException("x").apply { initCause(certificate) }
        assertEquals(ReportVerdict.TLS_ONCE, ReportPolicy.verdictFor(certificate))
        assertSame(handshake, ReportPolicy.tlsCause(java.io.IOException(handshake)))
        assertEquals(null, ReportPolicy.tlsCause(java.net.ConnectException()))
    }

    @Test fun queueStatus499IsSkipped() {
        assertEquals(ReportVerdict.SKIP, ReportPolicy.verdictFor(ai.gravityfield.gravity_sdk.outbox.EventHttpFailure(499)))
        assertEquals(ReportVerdict.SEND, ReportPolicy.verdictFor(ai.gravityfield.gravity_sdk.outbox.EventHttpFailure(503)))
    }

    @Test fun tlsIsCheckedBeforeNetwork() {
        val tls = java.io.IOException(javax.net.ssl.SSLHandshakeException("x"))
        assertTrue(ReportPolicy.isTls(tls))
        assertFalse("TLS is an IOException, but not a network failure", ReportPolicy.isNetwork(tls))
    }

    @Test fun noCauseIsSent() {
        assertEquals(ReportVerdict.SEND, ReportPolicy.verdictFor(null))
    }

    @Test fun trackingUrlStatusFollowsTheHttpRules() {
        assertEquals(ReportVerdict.SKIP, ReportPolicy.verdictFor(EngagementHttpException(499)))
        assertEquals(ReportVerdict.SEND, ReportPolicy.verdictFor(EngagementHttpException(404)))
        assertEquals(ReportVerdict.SEND, ReportPolicy.verdictFor(EngagementHttpException(500)))
    }

    @Test fun causeChainCycleDoesNotLoop() {
        val first = Exception("a")
        val second = Exception("b", first)
        first.initCause(second)
        assertEquals(ReportVerdict.SEND, ReportPolicy.verdictFor(first))
    }

    /** "503, then a network failure" must still report the 503 (Flutter `_withRetry`). */
    @Test fun moreReportableKeepsTheFirstFailureWorthAReport() {
        val server = EngagementHttpException(503)
        val network = java.net.ConnectException("refused")
        val tls = javax.net.ssl.SSLHandshakeException("x")
        assertSame(server, ReportPolicy.moreReportable(ReportPolicy.moreReportable(null, server), network))
        assertSame(server, ReportPolicy.moreReportable(network, server))
        assertSame(tls, ReportPolicy.moreReportable(network, tls))
        assertSame(server, ReportPolicy.moreReportable(tls, server))
        val later = EngagementHttpException(500)
        assertSame("the first of equal rank wins", server, ReportPolicy.moreReportable(server, later))
        assertSame(network, ReportPolicy.moreReportable(null, network))
    }
}
