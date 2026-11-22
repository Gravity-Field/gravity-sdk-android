package ai.gravityfield.gravity_sdk.assistant.access

import ai.gravityfield.gravity_sdk.models.assistant.AssistantAccess
import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.network.AssistantReaction
import ai.gravityfield.gravity_sdk.network.ShoppingFeedbackRequest
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AssistantAccessManagerTest {

    private val api = FakeShoppingApi()
    private val storage = MemorySessionStorage()
    private val access = AssistantAccessManager(GuestSessions(api, storage))

    private val guest = AssistantAccessOwner("demo-section", "uid-123", AssistantAccess.Guest)

    private val request = ShoppingFeedbackRequest(
        tenantId = "demo-section",
        resourceId = "uid-123",
        threadId = "thread-42",
        messageId = "shopping:assistant:answer-1",
        reaction = "like",
    )

    @Before fun setUp() {
        Logger.configure(LogLevel.NONE)
        Logger.errorReportingEnabled = false
    }

    @Test fun savedReactionIsReturned() = runBlocking {
        api.feedbackAnswers += AssistantApiResult.Success(AssistantReaction.Like)

        val result = access.execute(guest) { api.feedback(request, it) }

        assertEquals(AuthorizedResult.Success(AssistantReaction.Like), result)
        assertEquals(listOf(request to "token-1"), api.feedbackCalls)
    }

    @Test fun ratingIsNotCarriedOverToNewGuestSession() = runBlocking {
        api.feedbackAnswers += httpFailure(401, "INVALID_GUEST_TOKEN")

        val result = access.execute(guest) { api.feedback(request, it) }

        assertTrue((result as AuthorizedResult.Failure).guestSessionExpired)
        assertEquals(1, api.feedbackCalls.size)
        assertTrue(storage.sessions.isEmpty())
        assertEquals(AssistantApiResult.Success("token-2"), access.token(guest))
    }

    @Test fun appTokenIsRefreshedOnceForAnyRequest() = runBlocking {
        val provider = FakeTokenProvider("old", "new")
        val client = AssistantAccessOwner("demo-section", "uid-123", AssistantAccess.Client(provider))
        api.feedbackAnswers += listOf(httpFailure(401), AssistantApiResult.Success(AssistantReaction.Like))

        val result = access.execute(client) { api.feedback(request, it) }

        assertEquals(AuthorizedResult.Success(AssistantReaction.Like), result)
        assertEquals(listOf(request to "old", request to "new"), api.feedbackCalls)
    }
}
