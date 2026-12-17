package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.OutgoingContent
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.ktor.http.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PendingVisitConfigurationTest {
    private class Store : UserIdStorage {
        override fun read(): String? = null
        override fun write(uid: String) = Unit
        override fun remove() = Unit
    }

    @Test fun waitingVisitKeepsItsOriginalRouteAndCredentials() = exercise(false)
    @Test fun waitingEventKeepsCredentialsButReadsTheCurrentRoute() = exercise(true)

    private fun exercise(event: Boolean) = runBlocking {
        val sessions = SessionManager(Store())
        var key = "key-a"
        var section = "section-a"
        var endpoint = "http://127.0.0.1/a"
        val sent = mutableListOf<Triple<String, String?, JSONObject>>()
        val client = HttpClient(MockEngine { request ->
            sent += Triple(request.url.toString(), request.headers["Authorization"],
                JSONObject((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()))
            respond("""{"campaigns":[]}""")
        }) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json() }
        }
        val repository = GravityRepository(sessions, client, section = { section }, apiKey = { key },
            endpoint = { endpoint }, device = { Device("test", null, null, null) }, contextAttributes = { emptyMap() })
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val initializer = async(start = CoroutineStart.UNDISPATCHED) {
            sessions.execute(sessions.snapshot(), { it }) { entered.complete(Unit); release.await(); User(uid = "u", ses = "s") }
        }
        entered.await()
        try {
            val request = async(start = CoroutineStart.UNDISPATCHED) {
                val page = PageContext(ContextType.OTHER, emptyList(), "/waiting")
                if (event) repository.event(emptyList(), java.util.Date(), page, Options(), sessions.snapshot())
                else repository.visit(page, Options(), sessions.snapshot())
            }
            assertTrue(sent.isEmpty())
            key = "key-b"; section = "section-b"; endpoint = "http://127.0.0.1/b"
            release.complete(Unit); initializer.await(); request.await()
            assertEquals(1, sent.size)
            assertEquals("http://127.0.0.1/${if (event) "b/event" else "a/visit"}", sent.single().first)
            assertEquals("Bearer key-a", sent.single().second)
            assertEquals("section-a", sent.single().third.getString("sec"))
        } finally { release.complete(Unit); client.close() }
    }
}
