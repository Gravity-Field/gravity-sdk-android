package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.models.assistant.AssistantErrorCode
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingGenerateResponse
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantAnalyticsTest {

    @Test fun errorCodePrefersServerCode() {
        val failure = AssistantApiFailure(AssistantErrorCode.RateLimited, status = 429, serverCode = "TOO_MANY_REQUESTS")

        assertEquals("TOO_MANY_REQUESTS", failure.analyticsCode)
        assertEquals("RateLimited HTTP 429 TOO_MANY_REQUESTS", failure.analyticsMessage)
    }

    @Test fun errorCodeFallsBackToSnakeCaseSdkCode() {
        assertEquals("rate_limited", AssistantApiFailure(AssistantErrorCode.RateLimited).analyticsCode)
        assertEquals("invalid_configuration", AssistantApiFailure(AssistantErrorCode.InvalidConfiguration).analyticsCode)
        assertEquals("server", AssistantApiFailure(AssistantErrorCode.Server, status = 503).analyticsCode)
    }

    @Test fun answerIdFallsBackToServerMessageId() {
        assertEquals("answer-1", response(assistantMessageId = "answer-1", messageId = "message-1").answerId)
        assertEquals("message-1", response(assistantMessageId = " ", messageId = "message-1").answerId)
        assertNull(response(assistantMessageId = null, messageId = null).answerId)
    }

    private fun response(assistantMessageId: String?, messageId: String?) = ShoppingGenerateResponse.fromJson(
        mapOf("assistantMessageId" to assistantMessageId, "messageId" to messageId),
    )
}
