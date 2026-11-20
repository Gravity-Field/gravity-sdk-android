package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.outbox.EventHttpFailure
import io.ktor.client.plugins.ResponseException
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.MalformedURLException
import java.net.ProtocolException
import java.net.SocketException
import java.net.UnknownServiceException
import java.nio.charset.CharacterCodingException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** What [ai.gravityfield.gravity_sdk.utils.Logger] does with a report caused by a given error. */
internal enum class ReportVerdict {
    /** Report as the caller described it. */
    SEND,

    /** Do not report: a network failure, HTTP 499 or a campaign miss (404 on `/choose`). */
    SKIP,

    /** Report one constant TLS warning instead; the per-launch type limit lets one through. */
    TLS_ONCE,
}

/**
 * Sentry rules 1–2: network failures (no network, timeout, dropped connection, DNS, refused or
 * reset) and HTTP 499 are not SDK errors, a TLS failure is one warning per launch, and 404 on
 * `/choose` is a campaign miss. Everything else is reported.
 */
internal object ReportPolicy {
    const val TLS_PREFIX = "Network.tls"
    const val TLS_MESSAGE = "TLS handshake failed"

    /**
     * A failed handshake or a rejected certificate in the cause chain, unless the connection
     * itself broke (a [SocketException] or [EOFException] in the chain): that is a network failure.
     */
    fun isTls(error: Throwable): Boolean = tlsCause(error) != null

    /** The first TLS exception in the chain of a TLS failure ([isTls]), else null. */
    fun tlsCause(error: Throwable): Throwable? {
        val chain = causes(error).toList()
        if (chain.any { it is SocketException || it is EOFException }) return null
        return chain.firstOrNull {
            it is SSLHandshakeException || it is SSLPeerUnverifiedException || it is CertificateException
        }
    }

    /**
     * A top-level [IOException] that is not TLS: Ktor timeouts, refused or reset connections, DNS,
     * a connection dropped mid-answer, other [javax.net.ssl.SSLException]s (read error, reset).
     * The cause chain is not walked. A bad URL, cleartext refused by the platform, a protocol or
     * charset error and file-system errors are I/O exceptions that are reported.
     */
    fun isNetwork(error: Throwable): Boolean =
        error is IOException && !isTls(error) && !isReportedIo(error)

    private fun isReportedIo(error: IOException): Boolean =
        error is MalformedURLException || error is UnknownServiceException || error is ProtocolException ||
            error is CharacterCodingException || error is FileNotFoundException ||
            // java.nio.file needs API 26; minSdk is 21, so match by name.
            generateSequence<Class<*>>(error.javaClass) { it.superclass }
                .any { it.name == "java.nio.file.FileSystemException" }

    fun verdictFor(error: Throwable?): ReportVerdict {
        if (error == null) return ReportVerdict.SEND
        // First: a TLS failure is an IOException too.
        if (isTls(error)) return ReportVerdict.TLS_ONCE
        if (isNetwork(error)) return ReportVerdict.SKIP
        val status = when (error) {
            is ResponseException -> error.response.status.value
            is EngagementHttpException -> error.status
            is EventHttpFailure -> error.status
            else -> return ReportVerdict.SEND
        }
        if (status == 499) return ReportVerdict.SKIP
        if (status == 404 && error is ResponseException &&
            error.response.call.request.url.encodedPath.endsWith(CHOOSE)) return ReportVerdict.SKIP
        return ReportVerdict.SEND
    }

    /**
     * Of the failures of one call (retries, several URLs), the one to report: the first failure
     * with the strongest verdict ([ReportVerdict.SEND] over TLS over a skipped one). So a 503
     * followed by network failures still reports the 503.
     */
    fun moreReportable(kept: Throwable?, next: Throwable): Throwable =
        if (kept == null || rank(next) > rank(kept)) next else kept

    private fun rank(error: Throwable): Int = when (verdictFor(error)) {
        ReportVerdict.SEND -> 2
        ReportVerdict.TLS_ONCE -> 1
        ReportVerdict.SKIP -> 0
    }

    private fun causes(error: Throwable): Sequence<Throwable> = sequence {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        while (current != null && seen.add(current)) {
            yield(current)
            current = current.cause
        }
    }
}
