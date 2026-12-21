package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.utils.VisibleImpressionDelivery
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpMethod
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EngagementTransportTest {
    @Test fun httpTransportRetries500And429AndAccepts204() = runBlocking {
        val count = AtomicInteger()
        val client = HttpClient(MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("Bearer test-key", request.headers["Authorization"])
            val status = listOf(500, 429, 204)[count.getAndIncrement()]
            respond("", HttpStatusCode.fromValue(status))
        }) { defaultRequest { header("Authorization", "Bearer test-key") } }
        try {
            val transport = EngagementTransport(client)
            val delivery = VisibleImpressionDelivery(send = { transport.send(it) }, retryable = EngagementTransport::isRetryable, pause = {})
            val url = "https://tracking.test/engagement?event=WRIMP"
            assertTrue(delivery.deliver(listOf(url)))
            assertTrue(delivery.deliver(listOf(url)))
            assertEquals(3, count.get())
        } finally { client.close() }
    }

    @Test fun http400CannotAcknowledgeOrRetry() = runBlocking {
        val count = AtomicInteger()
        val client = HttpClient(MockEngine {
            count.incrementAndGet()
            respond("", HttpStatusCode.BadRequest)
        })
        try {
            val transport = EngagementTransport(client)
            val delivery = VisibleImpressionDelivery(send = { transport.send(it) }, retryable = EngagementTransport::isRetryable, pause = { fail("400 must not retry") })
            assertFalse(delivery.deliver(listOf("https://tracking.test/engagement")))
            assertEquals(1, count.get())
        } finally { client.close() }
    }

    @Test fun malformedUrlCannotAcknowledge() = runBlocking {
        val client = HttpClient(MockEngine { fail("Invalid URL must not reach transport"); respond("") })
        try {
            val transport = EngagementTransport(client)
            val delivery = VisibleImpressionDelivery(send = { transport.send(it) }, retryable = EngagementTransport::isRetryable, pause = { fail("Invalid URL must not retry") })
            assertFalse(delivery.deliver(listOf("relative-path")))
        } finally { client.close() }
    }
    @Test fun requestTimeoutRetriesTheOriginalTrackingUrlAndCapturedApiKey() = runBlocking {
        var count = 0
        val client = HttpClient(MockEngine { request ->
            assertEquals("https://tracking.test/engagement?event=WRIMP&uid=original", request.url.toString())
            assertEquals("Bearer original-key", request.headers["Authorization"])
            respond("", if (++count == 1) HttpStatusCode.RequestTimeout else HttpStatusCode.NoContent)
        })
        try {
            val transport = EngagementTransport(client)
            val delivery = VisibleImpressionDelivery(send = { transport.send(it, "original-key") },
                retryable = EngagementTransport::isRetryable, pause = {})
            assertTrue(delivery.deliver(listOf("https://tracking.test/engagement?event=WRIMP&uid=original")))
            assertEquals(2, count)
        } finally { client.close() }
    }

    @Test fun validAddressesReachTheWireAsBefore() {
        for ((path, wire) in listOf(
            "/e?event=WRIMP&b=%2F%7C&empty=&plus=a+b" to "/e?event=WRIMP&b=%2F%7C&empty=&plus=a+b",
            "/e/%D0%B8;v=1?q=it's&flag" to "/e/%D0%B8;v=1?q=it%27s&flag",
            // Ktor groups repeated parameters.
            "/e?a=1&b=2&a=3" to "/e?a=1&a=3&b=2",
        )) assertEquals(path, "GET $wire HTTP/1.1", requestLine(path))
    }

    @Test fun unescapedCharactersAreEncodedInsteadOfLosingTheEvent() {
        for ((path, wire) in listOf(
            "/e/a|b?x={id}&y=a|b" to "/e/a%7Cb?x={id}&y=a|b",
            "/e/{id}?name=two words" to "/e/%7Bid%7D?name=two%20words",
            "/e?name=\u0438\u043c\u044f&q=%7Cok%20a+b" to "/e?name=%D0%B8%D0%BC%D1%8F&q=%7Cok%20a+b",
        )) assertEquals(path, "GET $wire HTTP/1.1", requestLine(path))
    }

    @Test fun invalidAddressesNeverReachTheTransport() = runBlocking {
        val client = HttpClient(MockEngine { fail("Invalid URL must not reach transport"); respond("") })
        try {
            for (url in listOf("", "relative|path", "//tracking.test/e", "ftp://tracking.test/e", "javascript:alert(1)",
                "https://", "https://bad host/e", "https://tracking.test/e?bad=%zz")) {
                val error = runCatching { EngagementTransport(client).send(url) }.exceptionOrNull()
                assertNotNull(url, error)
                assertFalse(url, EngagementTransport.isRetryable(error!!))
            }
        } finally { client.close() }
    }

    /** What the production engine puts on the wire, received by a loopback server. */
    private fun requestLine(path: String): String? = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
        var line: String? = null
        val worker = thread {
            runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    line = reader.readLine()
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
        HttpClient(OkHttp).use { client ->
            runBlocking { runCatching { EngagementTransport(client).send("http://127.0.0.1:${server.localPort}$path") } }
                .onFailure { line = it.toString() }
        }
        server.close()
        worker.join(5_000)
        line
    }
}
