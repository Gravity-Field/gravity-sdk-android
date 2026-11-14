package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList

class OmitNullUserFieldsTest {
    private class Store : UserIdStorage {
        override fun read(): String? = null
        override fun write(uid:String) = Unit
        override fun remove() = Unit
    }
    private val page=PageContext(ContextType.OTHER,emptyList(),"/wire")
    @Test fun visitEventAndAllChooseKindsMatchTheSharedUserObject() = runBlocking {
        val fixture=JSONObject(checkNotNull(javaClass.getResource("/feature-parity/choose.json")).readText())
        val expected=fixture.getJSONObject("defaults").getJSONObject("user")
        withRepository { repo,sessions,bodies ->
            sessions.execute(sessions.snapshot(),{it}){User(uid="u",ses="s")}
            repo.visit(page,Options(),sessions.snapshot())
            repo.event(emptyList(),Date(0),page,Options(),sessions.snapshot())
            repo.chooseByCampaignIdWithDetails("campaign",Options(),ContentSettings(),sessions.snapshot(),page)
            repo.chooseBySelectorWithDetails("selector",Options(),ContentSettings(),sessions.snapshot(),page)
            repo.chooseByGroup("group",Options(),ContentSettings(),sessions.snapshot(),page)
            assertEquals(5,bodies.size)
            bodies.forEach { body ->
                assertEquals(expected.toMap(),body.getJSONObject("user").toMap())
                assertTrue("Non-user nulls must remain unchanged",body.getJSONObject("device").has("tracking"))
                assertTrue(body.getJSONObject("device").isNull("tracking"))
            }
        }
    }
    @Test fun firstAnonymousRequestHasAnEmptyUserObject() = runBlocking {
        withRepository { repo,sessions,bodies ->
            repo.visit(page,Options(),sessions.snapshot())
            assertEquals(emptyMap<String,Any?>(),bodies.single().getJSONObject("user").toMap())
        }
    }
    @Test fun customIdentityOmitsAbsentUidAndAttributes() = runBlocking {
        withRepository { repo,sessions,bodies ->
            sessions.setUser("custom-owner","custom-session")
            repo.event(emptyList(),Date(0),page,Options(),sessions.snapshot())
            assertEquals(mapOf("custom" to "custom-owner","ses" to "custom-session"),bodies.single().getJSONObject("user").toMap())
        }
    }
    @Test fun nonNullUserFieldsArePreservedWithDefaultsAndExplicitNullsEnabled() {
        val json=Json{encodeDefaults=true;explicitNulls=true}
        val user=User(uid="u",custom="c",ses="s",attributes=mapOf("tier" to "gold"))
        val body=JSONObject(json.encodeToJsonElement(user).toString())
        assertEquals(setOf("uid","custom","ses","attributes"),body.keys().asSequence().toSet())
        assertEquals("c",body.getString("custom"));assertEquals("gold",body.getJSONObject("attributes").getString("tier"))
        assertEquals(0,JSONObject(json.encodeToJsonElement(User()).toString()).length())
    }
    private suspend fun withRepository(test:suspend (GravityRepository,SessionManager,CopyOnWriteArrayList<JSONObject>)->Unit) {
        val bodies=CopyOnWriteArrayList<JSONObject>();val sessions=SessionManager(Store())
        val client=HttpClient(MockEngine{request ->
            bodies+=JSONObject((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
            respond("""{"user":{"uid":"u","ses":"s"},"campaigns":[],"data":[]}""",HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
        }) { defaultRequest { contentType(ContentType.Application.Json) }; install(ContentNegotiation){json(Json{encodeDefaults=true;explicitNulls=true})} }
        try {test(GravityRepository(sessions,client,{"fixture-section"},{Device("fixture-ua","fixture-device",null,null)},{"https://test.local"}),sessions,bodies)} finally{client.close()}
    }
    private fun JSONObject.toMap():Map<String,Any?> = keys().asSequence().associateWith{get(it)}
}
