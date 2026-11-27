package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.CustomEvent
import ai.gravityfield.gravity_sdk.models.Device
import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.EventSubmission
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import ai.gravityfield.gravity_sdk.outbox.MemoryEventQueueStore
import ai.gravityfield.gravity_sdk.outbox.queued
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import java.io.File
import java.util.Date
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class QueuedEventTransportTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @get:Rule val temporary = TemporaryFolder()

    private val body = """{"user":{"uid":"old"},"data":[{"eventTime":"old","flag":false}]}"""
    private val sessions = SessionManager(object : UserIdStorage {
        override fun read() = "canonical-uid"
        override fun write(uid: String) = Unit
        override fun remove() = Unit
    })
    private val servers = mutableListOf<HeadlessRecordingServer>()
    private var previousReporting = false

    @Before fun setup() {
        previousReporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
    }

    @After fun cleanup() {
        GravitySDK.instance.errorReportingEnabled = previousReporting
        servers.forEach { it.stop() }
    }

    private fun server(respond: (String) -> Int) =
        HeadlessRecordingServer { path, _ -> respond(path) to """{"user":{"uid":"canonical-uid"},"campaigns":[]}""" }
            .also { it.start(); servers += it }

    @Test fun sendsExactPersistedPostWithCapturedAuthenticationToTheCurrentEndpoint() = runBlocking {
        val client = HttpClient(MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("http://local.test/proxy/event", request.url.toString())
            assertEquals("Bearer original-key", request.headers[HttpHeaders.Authorization])
            assertEquals(body, (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
            respond("", HttpStatusCode.NoContent)
        })
        try {
            val response = GravityRepository(suppliedClient = client, endpoint = { "http://local.test/proxy" })
                .sendQueuedEvent(queued(body, createdAt = 1), "original-key")
            assertEquals(204, response.status)
        } finally { client.close() }
    }

    @Test fun invalidEndpointIsRejectedWithoutARequest() = runBlocking {
        var requests = 0
        val client = HttpClient(MockEngine { requests++; respond("", HttpStatusCode.NoContent) })
        try {
            for (route in listOf("local.test", "ftp://local.test", "http://")) {
                val error = runCatching {
                    GravityRepository(suppliedClient = client, endpoint = { route }).sendQueuedEvent(queued(body), "key")
                }.exceptionOrNull()
                assertTrue("$route: $error", error is IllegalArgumentException || error is java.net.URISyntaxException)
                if (error is IllegalArgumentException) assertEquals("Invalid event endpoint", error.message)
            }
            assertEquals(0, requests)
        } finally { client.close() }
    }

    @Test fun queuedEventGoesToTheProxyUrlCurrentAtSendTime() = runBlocking {
        val first = server { 503 }
        val second = server { 200 }
        var route = first.url
        val repo = GravityRepository(sessions = sessions, endpoint = { route }, errorEndpoint = { "${second.url}/error" })
        val store = MemoryEventQueueStore()
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") }, now = { 1_000L })
        assertNull(queue.submit(body, 1_000L)) // 503 at the first route, stays queued
        assertEquals(1, queue.pendingCount())
        route = second.url
        queue.flush()
        assertEquals(listOf("/event"), first.paths)
        assertEquals(listOf("/event"), second.paths)
        assertEquals(body, first.bodies.single())
        assertEquals(body, second.bodies.single()) // byte-identical
        assertEquals(0, queue.pendingCount())
    }

    @Test fun storedEntriesWithOrWithoutLegacyUrlFieldDecode() {
        val file = temporary.newFile("q.json").apply {
            writeText("""[{"id":"a","body":"{}","url":"http://old/event","createdAtMillis":1},{"id":"b","body":"{}","createdAtMillis":2}]""")
        }
        assertEquals(listOf("a", "b"), FileEventQueueStore(file).read().map { it.id })
        assertEquals(listOf(1, 1), FileEventQueueStore(file).read().map { it.v })
        assertEquals(listOf<Long?>(null, null), FileEventQueueStore(file).read().map { it.firstServerFailureAtMillis })
    }

    @Test fun newEntriesAreWrittenWithoutUrlAndWithSchemaVersion() {
        val file = File(temporary.root, "written.json")
        FileEventQueueStore(file).write(listOf(queued("{}")))
        val stored = org.json.JSONArray(file.readText()).getJSONObject(0)
        assertFalse(stored.toString(), stored.has("url"))
        assertEquals(1, stored.getInt("v"))
    }

    @Test fun queuedBodyIsByteIdenticalToOnlineBody() = runBlocking {
        var status = 200
        val server = server { status }
        val repo = GravityRepository(
            sessions = sessions,
            section = { "section" },
            device = { Device("agent", "device", null, null) },
            endpoint = { server.url },
            errorEndpoint = { "${server.url}/error" },
        )
        val events = listOf(CustomEvent("purchase", "Purchase"))
        val page = PageContext(ContextType.OTHER, emptyList(), "checkout")

        assertNotNull(repo.event(events, Date(1_000), page, Options(), sessions.snapshot()))
        val online = JSONObject(server.bodies.single())

        val file = File(temporary.root, "queue.json")
        val queue = EventOutbox(FileEventQueueStore(file), { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") },
            now = { 1_000L }, jitter = { 0.5 })
        status = 503
        assertNull(repo.eventWithQueue(events, Date(1_000), page, Options(), sessions.snapshot(),
            EventSubmission(queue, queue.epoch, "section")))
        val stored = FileEventQueueStore(file).read().single().body
        status = 200
        queue.flush()

        assertEquals(listOf("/event", "/event", "/event"), server.paths)
        val resent = server.bodies.last()
        assertEquals(stored, resent)
        val keys = setOf("sec", "device", "data", "user", "ctx", "options")
        assertEquals(keys, online.keys().asSequence().toSet())
        assertEquals(keys, JSONObject(resent).keys().asSequence().toSet())
        for (key in keys - "user") assertEquals(key, online.get(key).toString(), JSONObject(resent).get(key).toString())
        assertEquals(0, queue.pendingCount())
    }
}
