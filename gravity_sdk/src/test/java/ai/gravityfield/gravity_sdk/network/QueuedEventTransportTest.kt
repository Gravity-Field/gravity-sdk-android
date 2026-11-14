package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.outbox.QueuedEvent
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueuedEventTransportTest {
    @Test fun sendsExactPersistedPostWithCapturedAuthenticationAndDestination() = runBlocking {
        val body = """{"user":{"uid":"old"},"data":[{"eventTime":"old","flag":false}]}"""
        val client = HttpClient(MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("http://local.test/proxy/event?route=old", request.url.toString())
            assertEquals("Bearer original-key", request.headers[HttpHeaders.Authorization])
            assertEquals(body, (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
            respond("", HttpStatusCode.NoContent)
        })
        try {
            val response = GravityRepository(suppliedClient = client).sendQueuedEvent(
                QueuedEvent(body = body, url = "http://local.test/proxy/event?route=old", createdAtMillis = 1), "original-key")
            assertEquals(204, response.status)
        } finally { client.close() }
    }
}
