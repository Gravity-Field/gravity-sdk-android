package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.test.platform.app.InstrumentationRegistry
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class RequestDeadlineDeviceTest {
    private fun record(mode: String, elapsed: Long) {
        val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "deadline-timings.json")
        val records = if (file.exists()) JSONArray(file.readText()) else JSONArray()
        records.put(JSONObject().put("mode", mode).put("elapsedMs", elapsed))
        file.writeText(records.toString(2))
        assertTrue("$mode fired too early: $elapsed", elapsed >= 4_500)
        assertTrue("$mode exceeded five-second deadline: $elapsed", elapsed < 6_000)
    }
    @Test fun publicChooseStopsAtTheDeadlineWithoutAcceptingTheLateResponse() = runBlocking {
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        NativeSlowResponseServer(NativeSlowResponseServer.Mode.DELAY_HEADERS).use { server ->
            GravitySDK.initialize(context, "deadline-device-key", "deadline-device-section", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url); sdk.setUser("deadline-device-user", "deadline-session")
            try {
                val start = System.nanoTime()
                val result = sdk.getContentBySelector("deadline-slot", PageContext(ContextType.OTHER, emptyList(), "/deadline"))
                record("authenticated SDK choose / late headers", (System.nanoTime() - start) / 1_000_000)
                assertNull(result)
                assertEquals(1, server.requests.size)
                assertEquals("Bearer deadline-device-key", server.requests.single()["authorization"])
            } finally { sdk.dispose(); GravitySDK.instance.errorReportingEnabled = reporting }
        }
    }
    @Test fun errorClientStopsLateHeadersProgressAndMixedHeaderBodyTime() = runBlocking {
        val create = GravityRepository.Companion.javaClass.getDeclaredMethod("createHttpClient", Json::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        for (mode in listOf(NativeSlowResponseServer.Mode.DELAY_HEADERS, NativeSlowResponseServer.Mode.DRIP_HEADERS, NativeSlowResponseServer.Mode.SPLIT_BODY)) {
            NativeSlowResponseServer(mode).use { server ->
                val http = create.invoke(GravityRepository.Companion, Json, false) as HttpClient
                try {
                    val start = System.nanoTime()
                    val failure = runCatching { http.get(server.url).body<String>() }.exceptionOrNull()
                    record("error client / $mode", (System.nanoTime() - start) / 1_000_000)
                    assertNotNull(failure)
                    assertTrue(generateSequence(failure) { it.cause }.any { it is InterruptedIOException || it.javaClass.simpleName.contains("Timeout") })
                    assertEquals(1, server.requests.size)
                    assertNull(server.requests.single()["authorization"])
                } finally { http.close() }
            }
        }
    }
}

internal class NativeSlowResponseServer(private val mode: Mode) : Closeable {
    enum class Mode { FAST, DELAY_HEADERS, DRIP_HEADERS, SPLIT_BODY, DELAY_BODY }
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val sockets = CopyOnWriteArrayList<Socket>()
    val requests = CopyOnWriteArrayList<Map<String, String>>()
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
        repeat(headers["content-length"]?.toIntOrNull() ?: 0) { input.read() }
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
