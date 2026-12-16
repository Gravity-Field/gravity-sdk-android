package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.UserIdTestProcess
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Real production transports and real clocks; every socket terminates on loopback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RequestDeadlineTest {
    private val reporting = GravitySDK.instance.errorReportingEnabled
    @Before fun setup() {
        GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "deadline-test-key", "deadline-test-section", {})
    }
    @After fun cleanup() {
        GravitySDK.instance.dispose(); UserIdTestProcess.stop(GravitySDK.instance)
        GravitySDK.instance.errorReportingEnabled = reporting
    }
    private fun client(auth: Boolean): HttpClient {
        val create = GravityRepository.Companion.javaClass.getDeclaredMethod("createHttpClient", Json::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        return create.invoke(GravityRepository.Companion, Json { encodeDefaults = true }, auth) as HttpClient
    }
    private fun assertDeadline(mode: SlowResponseServer.Mode, auth: Boolean = false) = runBlocking {
        SlowResponseServer(mode).use { server ->
            val http = client(auth)
            try {
                val start = System.nanoTime()
                val failure = runCatching { http.get(server.url).body<String>() }.exceptionOrNull()
                val elapsed = (System.nanoTime() - start) / 1_000_000
                println("deadline mode=$mode auth=$auth elapsedMs=$elapsed exception=${failure?.javaClass?.simpleName}")
                assertNotNull("$mode auth=$auth returned a delayed successful response after ${elapsed}ms", failure)
                val causes = generateSequence(failure) { it.cause }.toList()
                assertTrue("Expected timeout, got $causes", causes.any { it is InterruptedIOException || it.javaClass.simpleName.contains("Timeout") })
                assertTrue("Deadline fired too early: ${elapsed}ms", elapsed >= 4_500)
                assertTrue("Total deadline exceeded: ${elapsed}ms", elapsed < 6_000)
                assertEquals(1, server.requests.size)
            } finally { http.close() }
        }
    }
    @get:Rule val temporary = org.junit.rules.TemporaryFolder()

    @Test fun timedOutEventStaysPersistedAndReplaysUnchanged() = runBlocking {
        SlowResponseServer(SlowResponseServer.Mode.DELAY_HEADERS).use { slow ->
            SlowResponseServer(SlowResponseServer.Mode.FAST).use { fast ->
                val http = client(true)
                try {
                    var route = slow.url
                    val repo = GravityRepository(suppliedClient = http, endpoint = { route })
                    val store = ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore(temporary.newFile("deadline-queue.json"))
                    val queue = ai.gravityfield.gravity_sdk.outbox.EventOutbox(store,
                        { ai.gravityfield.gravity_sdk.models.OfflineQueueSettings() },
                        { repo.sendQueuedEvent(it, "deadline-test-key", wakesQueue = false) }, now = { 1000L })
                    val body = "{\"data\":[{\"eventType\":\"deadline\"}]}"
                    val started = System.nanoTime()
                    assertNull(queue.submit(body, 1000L))
                    val elapsed = (System.nanoTime() - started) / 1_000_000
                    assertEquals(1, queue.pendingCount())
                    val pending = store.read().single()
                    assertEquals(body, pending.body)
                    assertEquals(0, pending.attempts)
                    assertNull(pending.firstServerFailureAtMillis)
                    route = fast.url
                    queue.flush()
                    assertEquals(0, queue.pendingCount())
                    assertTrue(store.read().isEmpty())
                    assertEquals(listOf(body), slow.bodies.toList())
                    assertEquals(listOf(body), fast.bodies.toList())
                    assertEquals(1, slow.requests.size)
                    assertTrue("Event deadline exceeded: ${elapsed}ms", elapsed in 4500..5999)
                } finally { http.close() }
            }
        }
    }
    @Test fun delayedHeadersRespectFiveSecondsForAuthenticatedAndErrorClients() {
        for (auth in listOf(false, true)) assertDeadline(SlowResponseServer.Mode.DELAY_HEADERS, auth)
    }
    @Test fun progressInResponseHeadersCannotExtendTheOverallDeadline() = assertDeadline(SlowResponseServer.Mode.DRIP_HEADERS)
    @Test fun headerAndBodyTimeShareOneDeadline() = assertDeadline(SlowResponseServer.Mode.SPLIT_BODY)
    @Test fun stalledBodyRespectsTheSameDeadline() = assertDeadline(SlowResponseServer.Mode.DELAY_BODY)
    @Test fun successfulRequestsRetainBodyAndAuthorizationPolicy() = runBlocking {
        for (auth in listOf(false, true)) SlowResponseServer(SlowResponseServer.Mode.FAST).use { server ->
            val http = client(auth)
            try {
                assertEquals("{}", http.get(server.url).body<String>())
                val headers = server.requests.single()
                if (auth) assertEquals("Bearer deadline-test-key", headers["authorization"])
                else assertNull(headers["authorization"])
            } finally { http.close() }
        }
    }
}

internal class SlowResponseServer(private val mode: Mode) : Closeable {
    enum class Mode { FAST, DELAY_HEADERS, DRIP_HEADERS, SPLIT_BODY, DELAY_BODY }
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val sockets = CopyOnWriteArrayList<Socket>()
    val requests = CopyOnWriteArrayList<Map<String, String>>()
    val bodies = CopyOnWriteArrayList<String>()
    val url = "http://127.0.0.1:${server.localPort}/deadline"
    init {
        thread(isDaemon = true, name = "DeadlineLoopback") {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: Exception) { break }
                sockets += socket
                thread(isDaemon = true) {
                    try { socket.use { respond(it) } } catch (_: Exception) { /* Expected peer disconnect at deadline. */ }
                    finally { sockets -= socket }
                }
            }
        }
    }
    private fun respond(socket: Socket) {
        socket.soTimeout = 10_000
        val input = BufferedInputStream(socket.getInputStream())
        fun line(): String {
            val result = StringBuilder()
            while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) result.append(c.toChar()) }
            return result.toString()
        }
        line()
        val headers = linkedMapOf<String, String>()
        while (true) { val header = line(); if (header.isEmpty()) break; headers[header.substringBefore(':').lowercase()] = header.substringAfter(':').trim() }
        val body = ByteArray(headers["content-length"]?.toIntOrNull() ?: 0)
        for (index in body.indices) body[index] = input.read().toByte()
        bodies += body.decodeToString()
        requests += headers
        val out = socket.getOutputStream()
        fun send(text: String) { out.write(text.toByteArray()); out.flush() }
        if (mode == Mode.DELAY_HEADERS) Thread.sleep(7_000)
        send("HTTP/1.1 200 OK\r\n")
        if (mode == Mode.DRIP_HEADERS) repeat(3) { Thread.sleep(2_000); send("X-Progress-$it: yes\r\n") }
        if (mode == Mode.SPLIT_BODY) Thread.sleep(4_000)
        send("Content-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n")
        if (mode == Mode.DELAY_BODY) Thread.sleep(7_000)
        if (mode == Mode.SPLIT_BODY) Thread.sleep(3_000)
        send("{}")
    }
    override fun close() { server.close(); sockets.forEach { runCatching { it.close() } } }
}
