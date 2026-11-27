package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.outbox.*
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The session id is never written to disk. On a cold start the event body is built from the
 * stored uid; when a session of that same uid is already open in memory by then, the body that
 * reaches the queue must carry it, or a replay after a failed (or never made) online attempt
 * makes the server open a session of its own.
 */
class ColdStartEventSessionTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @get:Rule val temporary = TemporaryFolder()
    private var reporting = true

    @Before fun disableReports() { reporting = GravitySDK.instance.errorReportingEnabled; GravitySDK.instance.errorReportingEnabled = false }
    @After fun restoreReports() { GravitySDK.instance.errorReportingEnabled = reporting }

    private class Users(var uid: String?) : UserIdStorage {
        override fun read() = uid
        override fun write(uid: String) { this.uid = uid }
        override fun remove() { uid = null }
    }

    @Test fun coldStartQueuedBodyCarriesSessionOfTheSameStoredUid() = coldStart(restoreTo = null) { reserved, queued ->
        assertEquals(User(uid = "u1", ses = "s1"), reserved)
        assertEquals(User(uid = "u1", ses = "s1"), queued)
    }

    @Test fun coldStartDoesNotBorrowSessionOfAnotherUid() = coldStart(restoreTo = "u2") { reserved, queued ->
        assertEquals(User(uid = "u1"), reserved)
        assertEquals(User(uid = "u1"), queued)
    }

    /**
     * The event's identity snapshot is taken while the stored uid is still unread; the body is
     * built only after a /visit (for "u1", or for [restoreTo] after a restore) has opened a session.
     * /event fails with an IOException, so the entry stays queued.
     */
    private fun coldStart(restoreTo: String?, check: (reserved: User, queued: User) -> Unit) = runBlocking<Unit> {
        val writes = CopyOnWriteArrayList<String>()
        val paths = CopyOnWriteArrayList<String>()
        val disk = FileEventQueueStore(File(temporary.root, "queue.json"))
        val store = object : EventQueueStore {
            override fun read() = disk.read()
            override fun write(entries: List<QueuedEvent>) {
                disk.write(entries)
                entries.singleOrNull()?.let { writes += it.body }
            }
        }
        val client = HttpClient(MockEngine { request ->
            paths += request.url.encodedPath
            if (request.url.encodedPath == "/visit") {
                val sent = JSONObject((request.body as io.ktor.http.content.TextContent).text).getJSONObject("user")
                val uid = sent.optString("uid").ifEmpty { "u1" }
                val ses = if (uid == "u1") "s1" else "s2"
                respond("""{"user":{"uid":"$uid","ses":"$ses"},"campaigns":[]}""", HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"))
            } else throw IOException("offline")
        }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }
        val sessions = SessionManager(Users("u1"))
        val repo = GravityRepository(sessions, client, { "section" }, { Device("agent", "device", null, null) },
            { "http://local.test" }, errorEndpoint = { "http://local.test/error" })
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") }, now = { 1000L })
        val page = PageContext(ContextType.OTHER, emptyList(), "cold")
        try {
            // Raised on a cold start: the snapshot only reserves the read of the stored uid.
            val identity = sessions.snapshot()
            assertNotNull(identity.storedUid)
            restoreTo?.let { sessions.restoreUserId(it) }
            withTimeout(15_000) { repo.visit(page, Options(), sessions.snapshot()) }
            assertEquals(User(uid = restoreTo ?: "u1", ses = if (restoreTo == null) "s1" else "s2"), sessions.cachedUser())

            withTimeout(15_000) {
                repo.eventWithQueue(listOf(CustomEvent("cold", "Cold")), Date(1000), page, Options(), identity,
                    delivery = EventSubmission(queue, queue.epoch, "section"))
            }

            assertEquals(listOf("/visit", "/event"), paths.toList())
            // The first write is the reservation made before the online attempt; the last one is
            // what a later replay sends.
            val reserved = userOf(writes.first())
            val queued = userOf(disk.read().single().body)
            check(reserved, queued)
        } finally {
            client.close()
        }
    }

    private fun userOf(body: String): User = JSONObject(body).getJSONObject("user").let { user ->
        User(uid = user.optString("uid").takeUnless { user.isNull("uid") },
            ses = user.optString("ses").takeUnless { user.isNull("ses") })
    }
}
