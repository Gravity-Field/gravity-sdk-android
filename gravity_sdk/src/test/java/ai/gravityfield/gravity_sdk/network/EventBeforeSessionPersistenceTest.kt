package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.outbox.*
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import java.io.File
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EventBeforeSessionPersistenceTest {
    @get:Rule val temporary = TemporaryFolder()
    private class Users : UserIdStorage {
        var uid: String? = null
        override fun read() = uid
        override fun write(uid: String) { this.uid = uid }
        override fun remove() { uid = null }
    }
    @Test fun eventReachesDiskBeforeForeignSessionFinishesAndClearPreventsItsSend() = pendingSessionReservation(true)
    @Test fun cancelledCallerLeavesDurableEntryAvailableForBackgroundReplay() = pendingSessionReservation(false)

    private fun pendingSessionReservation(clear: Boolean) = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val written = CompletableDeferred<Unit>()
        val paths = CopyOnWriteArrayList<String>()
        val file = File(temporary.root, "queue.json")
        val disk = FileEventQueueStore(file)
        val store = object : EventQueueStore {
            override fun read() = disk.read()
            override fun write(entries: List<QueuedEvent>) {
                disk.write(entries)
                if (entries.isNotEmpty()) written.complete(Unit)
            }
        }
        val client = HttpClient(MockEngine { request ->
            paths += request.url.encodedPath
            if (request.url.encodedPath == "/visit") { entered.complete(Unit); release.await() }
            respond("""{"user":{"uid":"assigned","ses":"session"},"campaigns":[]}""", HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"))
        }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }
        val sessions = SessionManager(Users())
        val repo = GravityRepository(sessions, client, { "section" }, { Device("agent", "device", null, null) }, { "http://local.test" })
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") }, now = { 1000L })
        val page = PageContext(ContextType.OTHER, emptyList(), "pending")
        val owner = async { repo.visit(page, Options(), sessions.snapshot()) }
        var event: Deferred<*>? = null
        try {
            withTimeout(15_000) { entered.await() }
            event = async { repo.eventWithQueue(listOf(CustomEvent("pending", "Pending")), Date(1000), page, Options(), sessions.snapshot(),
                delivery = EventSubmission(queue, queue.epoch, "section", "http://local.test/event")) }
            withTimeout(15_000) { written.await() }
            assertEquals(1, disk.read().size)
            assertFalse(owner.isCompleted)
            if (clear) {
                queue.clear()
                release.complete(Unit)
                withTimeout(15_000) { owner.await(); event.await() }
                assertEquals(listOf("/visit"), paths.toList())
            } else {
                event.cancelAndJoin()
                assertEquals(1, queue.pendingCount())
                release.complete(Unit)
                owner.await()
                queue.flush()
                assertEquals(listOf("/visit", "/event"), paths.toList())
                assertEquals("assigned", sessions.cachedUser().uid)
                release.complete(Unit)
                withTimeout(15_000) { owner.await() }
            }
            assertTrue(disk.read().isEmpty())
        } finally {
            release.complete(Unit)
            owner.cancelAndJoin()
            event?.cancelAndJoin()
            client.close()
        }
    }
    @Test fun knownIdentityIsNotRewrittenByTheSessionOwnerResponse() = sessionOwnerBinding(true)
    @Test fun anonymousFirstCallBindsToSameLifetimeSessionDurablyBeforeSend() = sessionOwnerBinding(false)

    @Test fun coldKnownUidAdoptsTheSessionFromItsConcurrentVisit() = sessionOwnerBinding(true, sameUid = true)

    private fun sessionOwnerBinding(known: Boolean, sameUid: Boolean = false) = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val written = CompletableDeferred<Unit>()
        val bodies = CopyOnWriteArrayList<String>()
        val disk = FileEventQueueStore(File(temporary.root, "known.json"))
        val store = object : EventQueueStore {
            override fun read() = disk.read()
            override fun write(entries: List<QueuedEvent>) {
                disk.write(entries)
                if (entries.isNotEmpty()) written.complete(Unit)
            }
        }
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath == "/visit") {
                entered.complete(Unit)
                release.await()
                respond("""{"user":{"uid":"${if (sameUid) "original" else "replacement"}","ses":"new-session"},"campaigns":[]}""", HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                val sent = (request.body as io.ktor.http.content.TextContent).text
                assertEquals(sent, disk.read().single().body)
                bodies += sent
                respond("""{"campaigns":[]}""", HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }
        val users = Users().apply { uid = if (known) "original" else null }
        val sessions = SessionManager(users)
        assertEquals(if (known) "original" else null, sessions.getUserId())
        val repo = GravityRepository(sessions, client, { "section" }, { Device("agent", "device", null, null) }, { "http://local.test" })
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") }, now = { 1000L })
        val page = PageContext(ContextType.OTHER, emptyList(), "pending")
        val owner = async { repo.visit(page, Options(), sessions.snapshot()) }
        var event: Deferred<*>? = null
        try {
            withTimeout(15_000) { entered.await() }
            event = async { repo.eventWithQueue(listOf(CustomEvent("known", "Known")), Date(1000), page, Options(), sessions.snapshot(),
                delivery = EventSubmission(queue, queue.epoch, "section", "http://local.test/event")) }
            withTimeout(15_000) { written.await() }
            val reserved = disk.read().single().body
            release.complete(Unit)
            withTimeout(15_000) { owner.await(); event.await() }
            assertEquals(if (known) "original" else "replacement", org.json.JSONObject(bodies.single()).getJSONObject("user").getString("uid"))
            if (known && !sameUid) assertEquals(reserved, bodies.single())
            if (sameUid) {
                assertEquals("new-session", org.json.JSONObject(bodies.single()).getJSONObject("user").getString("ses"))
                assertFalse("The newly learned session must be saved before send", reserved == bodies.single())
            }
        } finally {
            release.complete(Unit)
            owner.cancelAndJoin()
            event?.cancelAndJoin()
            client.close()
        }
    }

    @Test fun restoreWhileAwaitingSessionUsesCurrentMainSession() = changedLifetime("restore")
    @Test fun customSwitchWhileAwaitingSessionUsesMainAnonymousSession() = changedLifetime("custom")
    @Test fun resetWhileAwaitingSessionUsesNewMainAnonymousSession() = changedLifetime("reset")

    private fun changedLifetime(boundary: String) = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val written = CompletableDeferred<Unit>()
        val bodies = CopyOnWriteArrayList<String>()
        val disk = FileEventQueueStore(File(temporary.root, "anonymous.json"))
        val store = object : EventQueueStore {
            override fun read() = disk.read()
            override fun write(entries: List<QueuedEvent>) {
                disk.write(entries)
                if (entries.isNotEmpty()) written.complete(Unit)
            }
        }
        val client = HttpClient(MockEngine { request ->
            val owner = request.url.encodedPath == "/visit"
            if (owner) { entered.complete(Unit); release.await() }
            else bodies += (request.body as io.ktor.http.content.TextContent).text
            val user = if (owner) """{"uid":"session-owner","ses":"owner-session"}""" else """{"uid":"poison","ses":"obsolete"}"""
            respond("""{"user":$user,"campaigns":[]}""", HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"))
        }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }
        val sessions = SessionManager(Users())
        val notifications = CopyOnWriteArrayList<String?>()
        sessions.setUserIdListener { notifications += it }
        val repo = GravityRepository(sessions, client, { "section" }, { Device("agent", "device", null, null) }, { "http://local.test" })
        val queue = EventOutbox(store, { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, "key") }, now = { 1000L })
        val page = PageContext(ContextType.OTHER, emptyList(), "pending")
        val owner = async { repo.visit(page, Options(), sessions.snapshot()) }
        var event: Deferred<*>? = null
        try {
            withTimeout(15_000) { entered.await() }
            event = async { repo.eventWithQueue(listOf(CustomEvent("anonymous", "Anonymous")), Date(1000), page, Options(), sessions.snapshot(),
                delivery = EventSubmission(queue, queue.epoch, "section", "http://local.test/event")) }
            withTimeout(15_000) { written.await() }
            val original = disk.read().single().body
            when (boundary) {
                "custom" -> sessions.setUser("later", "custom-session")
                "restore" -> sessions.restoreUserId("later")
                else -> sessions.resetUser()
            }
            notifications.clear()
            release.complete(Unit)
            withTimeout(15_000) { owner.await(); event.await() }
            val sent = org.json.JSONObject(bodies.single()).getJSONObject("user")
            when (boundary) {
                "custom" -> assertEquals("session-owner", sent.getString("uid"))
                "restore" -> assertEquals("later", sent.getString("uid"))
                else -> assertTrue(sent.isNull("uid"))
            }
            assertEquals("poison", sessions.getUserId())
            assertEquals("obsolete", sessions.cachedUser().ses)
            assertEquals("poison", notifications.last())
            if (boundary == "custom") assertEquals("later", sessions.customUser?.custom)
            assertTrue(disk.read().isEmpty())
        } finally {
            release.complete(Unit)
            owner.cancelAndJoin()
            event?.cancelAndJoin()
            client.close()
        }
    }

}
