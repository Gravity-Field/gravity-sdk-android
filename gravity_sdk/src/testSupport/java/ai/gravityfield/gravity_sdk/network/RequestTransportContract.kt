package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import android.content.Context
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import java.io.BufferedInputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The same production-engine socket contract runs on the JVM and Android. */
abstract class RequestTransportContract {
    protected abstract fun context(): Context
    private var reporting = false
    @Before fun startSdk() {
        reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.initialize(context(), "transport-key", "transport-section", {})
    }
    @After fun stopSdk() {
        GravitySDK.instance.dispose()
        GravitySDK.instance.errorReportingEnabled = reporting
    }
    private fun client(): HttpClient {
        val factory = GravityRepository.Companion.javaClass.getDeclaredMethod("createHttpClient", Json::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        return factory.invoke(GravityRepository.Companion, Json, false) as HttpClient
    }
    @Test fun eightParallelPostsDoNotSpendTheirDeadlineWaitingForFiveHostSlots() = runBlocking {
        TransportSocketServer { _, _ -> TransportReply(delayMillis = 3_000) }.use { server ->
            val http = client()
            try {
                val started = System.nanoTime()
                val replies = (0 until 8).map { index -> async(Dispatchers.IO) {
                    runCatching { http.post(server.url + "/$index") { setBody(TextContent("$index", ContentType.Text.Plain)) }.body<String>() }
                } }.awaitAll()
                println("parallel POSTs elapsedMs=${(System.nanoTime() - started) / 1_000_000} successes=${replies.count { it.isSuccess }} hits=${server.hits.size}")
                assertEquals(8, replies.count { it.getOrNull() == "{}" })
                assertEquals((0 until 8).map { "$it" }.sorted(), server.hits.map { it.body }.sorted())
            } finally { http.close() }
        }
    }
    @Test fun sequentialRequestsReuseOneConnection() = runBlocking {
        TransportSocketServer { _, _ -> TransportReply() }.use { server ->
            val http = client()
            try {
                assertEquals("{}", http.get(server.url + "/warm").body<String>())
                assertEquals("{}", http.post(server.url + "/after") {
                    setBody(TextContent("reused", ContentType.Text.Plain))
                }.body<String>())
                assertEquals(listOf("/warm", "/after"), server.hits.map { it.path })
                assertEquals("Sequential GET/POST should share their healthy connection", 1, server.acceptedConnections.get())
                println("sequential reuse hits=${server.hits.size} connections=${server.acceptedConnections.get()}")
                // Inspect the real clients used by Ktor; this is not a TLS/ALPN exchange.
                val cache = http.engine.javaClass.getDeclaredField("clientCache").apply { isAccessible = true }
                    .get(http.engine) as Map<*, *>
                val transports = cache.values.filterIsInstance<okhttp3.OkHttpClient>()
                assertTrue(transports.isNotEmpty())
                assertTrue("Restrict the production clients to HTTP/1.1", transports.all {
                    it.protocols == listOf(okhttp3.Protocol.HTTP_1_1)
                })
                println("enabled protocols=${transports.first().protocols}")
            } finally { http.close() }
        }
    }
    @Test fun closedIdleGetsAndLongIdlePostRecoverWithoutDuplicateDelivery() = runBlocking {
        listOf(400L to "GET", 11_000L to "GET", 11_000L to "POST").map { (idle, method) -> async(Dispatchers.IO) {
            TransportSocketServer { _, hit -> TransportReply(closeAfterMillis = if (hit.path == "/warm") 100 else null) }.use { server ->
                val http = client()
                try {
                    assertEquals("{}", http.get(server.url + "/warm").body<String>())
                    delay(idle)
                    val reply = if (method == "GET") http.get(server.url + "/after")
                        else http.post(server.url + "/after") { setBody(TextContent("persisted", ContentType.Text.Plain)) }
                    assertEquals("{}", reply.body<String>())
                    assertEquals(listOf("/warm", "/after"), server.hits.map { it.path })
                    assertEquals(method, server.hits.last().method)
                    if (method == "POST") assertEquals("persisted", server.hits.last().body)
                    println("idle recovery method=$method idleMs=$idle hits=${server.hits.size}")
                } finally { http.close() }
            }
        } }.awaitAll()
        Unit
    }
    @Test fun shortIdleClosedPostRemainsQueuedAndIsDeliveredOnceOnReplay() = runBlocking {
        TransportSocketServer { _, hit -> TransportReply(closeAfterMillis = if (hit.path == "/warm") 100 else null) }.use { server ->
            val http = client()
            val file = java.io.File(context().cacheDir, "idle-event-${java.util.UUID.randomUUID()}.json")
            try {
                assertEquals("{}", http.get(server.url + "/warm").body<String>())
                delay(400)
                val repo = GravityRepository(suppliedClient = http, endpoint = { server.url })
                val store = FileEventQueueStore(file)
                val createdAt = System.currentTimeMillis()
                val queue = EventOutbox(store, { OfflineQueueSettings() },
                    { repo.sendQueuedEvent(it, "transport-key", wakesQueue = false) }, now = { createdAt })
                val body = """{"data":[{"name":"kept"}]}"""
                assertNull("A started one-shot POST must not retry the closed idle socket", queue.submit(body, createdAt))
                assertEquals(0, server.hits.count { it.path == "/event" })
                assertEquals(1, queue.pendingCount())
                val pending = store.read().single()
                assertEquals(body, pending.body)
                assertEquals(0, pending.attempts)
                assertNull(pending.firstServerFailureAtMillis)
                queue.flush()
                assertEquals(0, queue.pendingCount())
                assertTrue(store.read().isEmpty())
                assertEquals(listOf("/warm", "/event"), server.hits.map { it.path })
                assertEquals(body, server.hits.last().body)
                println("short-idle POST initially queued=1 attempts=0; replay deliveries=${server.hits.count { it.path == "/event" }}")
            } finally {
                http.close()
                file.delete()
                java.io.File(file.path + ".tmp").delete()
            }
        }
    }
    @Test fun aSilentConnectionTimesOutOnceThenLaterPostsUseANewConnection() = runBlocking {
        TransportSocketServer { _, hit -> TransportReply(silent = hit.path == "/silent") }.use { server ->
            val http = client()
            try {
                assertEquals("{}", http.get(server.url + "/warm").body<String>())
                val started = System.nanoTime()
                val failure = runCatching {
                    http.post(server.url + "/silent") { setBody(TextContent("silent", ContentType.Text.Plain)) }.body<String>()
                }.exceptionOrNull()
                val elapsed = (System.nanoTime() - started) / 1_000_000
                assertNotNull("The silent connection must hit its deadline", failure)
                assertTrue("Silent call should end at five seconds: $elapsed", elapsed in 4_500..5_999)
                assertEquals("The timed-out call reused the warm connection", 1, server.acceptedConnections.get())
                for (index in 1..2) assertEquals("{}", http.post(server.url + "/after-$index") {
                    setBody(TextContent("after-$index", ContentType.Text.Plain))
                }.body<String>())
                assertEquals(listOf("/warm", "/silent", "/after-1", "/after-2"), server.hits.map { it.path })
                assertEquals("Later calls must share a new healthy connection", 2, server.acceptedConnections.get())
                println("silent connection failures=1 elapsedMs=$elapsed subsequentSuccesses=2 connections=${server.acceptedConnections.get()}")
            } finally { http.close() }
        }
    }
    @Test fun retryAfterZeroAnd408DoNotResendAStartedPost() = runBlocking {
        for (status in listOf(503, 408)) TransportSocketServer { _, _ ->
            TransportReply(status = status, headers = if (status == 503) "Retry-After: 0\r\n" else "")
        }.use { server ->
            val http = client()
            try {
                val result = http.post(server.url + "/event") {
                    expectSuccess = false
                    setBody(TextContent("persisted", ContentType.Text.Plain))
                }
                assertEquals(status, result.status.value)
                result.body<String>()
                assertEquals("$status must be settled by the SDK, without a transport replay", 1, server.hits.size)
                assertEquals("persisted", server.hits.single().body)
            } finally { http.close() }
        }
    }
}

internal data class TransportHit(val method: String, val path: String, val body: String)
internal data class TransportReply(val status: Int = 200, val delayMillis: Long = 0, val closeAfterMillis: Long? = null, val headers: String = "", val silent: Boolean = false)
internal class TransportSocketServer(private val respond: (Int, TransportHit) -> TransportReply) : Closeable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val sockets = CopyOnWriteArrayList<Socket>()
    val hits = CopyOnWriteArrayList<TransportHit>()
    val acceptedConnections = AtomicInteger()
    val url = "http://127.0.0.1:${server.localPort}"
    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: Exception) { break }
                acceptedConnections.incrementAndGet()
                sockets += socket
                thread(isDaemon = true) {
                    try { socket.use { serve(it) } } catch (_: Exception) { /* Expected at timeout/idle close. */ }
                    finally { sockets -= socket }
                }
            }
        }
    }
    private fun serve(socket: Socket) {
        socket.soTimeout = 15_000
        val input = BufferedInputStream(socket.getInputStream())
        fun line(): String {
            val result = StringBuilder()
            while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) result.append(c.toChar()) }
            return result.toString()
        }
        while (!socket.isClosed) {
            val request = line().split(' ')
            if (request.size < 2) return
            val headers = mutableMapOf<String, String>()
            while (true) { val field = line(); if (field.isEmpty()) break; headers[field.substringBefore(':').lowercase()] = field.substringAfter(':').trim() }
            val body = ByteArray(headers["content-length"]?.toIntOrNull() ?: 0)
            for (index in body.indices) body[index] = input.read().toByte()
            val hit = TransportHit(request[0], request[1], body.decodeToString())
            hits += hit
            val reply = respond(hits.size, hit)
            if (reply.silent) {
                while (input.read() != -1) { /* Wait for the caller to retire this silent socket. */ }
                return
            }
            if (reply.delayMillis > 0) Thread.sleep(reply.delayMillis)
            socket.getOutputStream().apply {
                write(("HTTP/1.1 ${reply.status} Test\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: keep-alive\r\n${reply.headers}\r\n{}").toByteArray())
                flush()
            }
            if (reply.closeAfterMillis != null) {
                Thread.sleep(reply.closeAfterMillis)
                return
            }
        }
    }
    override fun close() { server.close(); sockets.forEach { runCatching { it.close() } } }
}
