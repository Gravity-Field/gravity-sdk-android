package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessManager
import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessOwner
import ai.gravityfield.gravity_sdk.assistant.access.FakeShoppingApi
import ai.gravityfield.gravity_sdk.assistant.access.FakeTokenProvider
import ai.gravityfield.gravity_sdk.assistant.access.GuestSessions
import ai.gravityfield.gravity_sdk.assistant.access.MemorySessionStorage
import ai.gravityfield.gravity_sdk.assistant.access.emptyResponse
import ai.gravityfield.gravity_sdk.assistant.access.httpFailure
import ai.gravityfield.gravity_sdk.models.assistant.AssistantAccess
import ai.gravityfield.gravity_sdk.models.assistant.AssistantErrorCode
import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.network.ShoppingGenerateRequest
import ai.gravityfield.gravity_sdk.network.ShoppingMessage
import ai.gravityfield.gravity_sdk.network.ShoppingRuntimeContext
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AssistantSenderTest {

    private val api = FakeShoppingApi()
    private val storage = MemorySessionStorage()
    private val access = AssistantAccessManager(GuestSessions(api, storage))
    private val sender = AssistantSender(api, access)

    private val request = ShoppingGenerateRequest(
        threadId = "thread-42",
        resourceId = "uid-123",
        messages = listOf(ShoppingMessage(role = "user", content = "Есть варианты подешевле?")),
        runtimeContext = ShoppingRuntimeContext(tenantId = "demo-section", uid = "uid-123"),
        trafficType = "test",
    )

    private val guest = AssistantAccessOwner("demo-section", "uid-123", AssistantAccess.Guest)

    private fun client(provider: FakeTokenProvider) =
        AssistantAccessOwner("demo-section", "uid-123", AssistantAccess.Client(provider))

    @Before fun setUp() {
        Logger.configure(LogLevel.NONE)
        Logger.errorReportingEnabled = false
    }

    @Test fun clientTokenIsRefreshedOnceAndTheSameBodyIsResent() = runBlocking {
        val provider = FakeTokenProvider("old", "new")
        api.generateAnswers += listOf(httpFailure(401), AssistantApiResult.Success(emptyResponse))

        val result = sender.send(client(provider), request)

        assertTrue(result is AssistantSendResult.Success)
        assertNull(result.replacedThreadId)
        assertEquals(listOf(false, true), provider.requests)
        assertEquals(listOf(request to "old", request to "new"), api.generateCalls)
    }

    @Test fun secondClientRejectionFails() = runBlocking {
        val provider = FakeTokenProvider("old", "new")
        api.generateAnswers += listOf(httpFailure(401), httpFailure(401))

        val result = sender.send(client(provider), request)

        assertEquals(AssistantErrorCode.Unauthorized, (result as AssistantSendResult.Failure).failure.code)
        assertEquals(2, api.generateCalls.size)
        assertEquals(listOf(false, true), provider.requests)
    }

    @Test fun emptyClientTokenFailsWithoutRequest() = runBlocking {
        val result = sender.send(client(FakeTokenProvider(" ")), request)

        assertEquals(AssistantErrorCode.Unauthorized, (result as AssistantSendResult.Failure).failure.code)
        assertTrue(api.generateCalls.isEmpty())
    }

    @Test fun forbiddenIsNotRetried() = runBlocking {
        val provider = FakeTokenProvider("token")
        api.generateAnswers += httpFailure(403)

        val result = sender.send(client(provider), request)

        assertEquals(403, (result as AssistantSendResult.Failure).failure.status)
        assertEquals(1, api.generateCalls.size)
        assertEquals(listOf(false), provider.requests)
    }

    @Test fun expiredGuestSessionIsReplacedAndQuestionResentInNewThread() = runBlocking {
        api.generateAnswers += listOf(httpFailure(401, "INVALID_GUEST_TOKEN"), AssistantApiResult.Success(emptyResponse))

        val result = sender.send(guest, request)

        assertTrue(result is AssistantSendResult.Success)
        val newThreadId = result.replacedThreadId!!
        assertNotEquals(request.threadId, newThreadId)
        assertEquals(
            listOf(request to "token-1", request.copy(threadId = newThreadId) to "token-2"),
            api.generateCalls,
        )
        assertEquals("token-2", storage.sessions.values.single().accessToken)
    }

    @Test fun guestSessionIsReplacedOnlyOnce() = runBlocking {
        api.generateAnswers += listOf(httpFailure(401), httpFailure(401))

        val result = sender.send(guest, request)

        assertTrue(result is AssistantSendResult.Failure)
        assertTrue(result.replacedThreadId != null)
        assertEquals(2, api.generateCalls.size)
        assertEquals(2, api.registrations.get())
    }

    @Test fun missingGuestTokenKeepsStoredSession() = runBlocking {
        api.generateAnswers += httpFailure(401, "GUEST_TOKEN_REQUIRED")

        val result = sender.send(guest, request)

        assertTrue(result is AssistantSendResult.Failure)
        assertNull(result.replacedThreadId)
        assertEquals(1, api.generateCalls.size)
        assertEquals("token-1", storage.sessions.values.single().accessToken)
    }
}
