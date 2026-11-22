package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessManager
import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessOwner
import ai.gravityfield.gravity_sdk.assistant.access.AuthorizedResult
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingGenerateResponse
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import ai.gravityfield.gravity_sdk.network.ShoppingApi
import ai.gravityfield.gravity_sdk.network.ShoppingGenerateRequest
import ai.gravityfield.gravity_sdk.utils.Logger
import java.util.UUID

/** Result of sending a question. [replacedThreadId] is set when an expired guest session was replaced. */
internal sealed interface AssistantSendResult {
    val replacedThreadId: String?

    data class Success(
        val response: ShoppingGenerateResponse,
        override val replacedThreadId: String? = null,
    ) : AssistantSendResult

    data class Failure(
        val failure: AssistantApiFailure,
        override val replacedThreadId: String? = null,
    ) : AssistantSendResult
}

/** Sends questions; after an expired guest session the question is resent once in a new thread. */
internal class AssistantSender(
    private val api: ShoppingApi,
    private val access: AssistantAccessManager,
) {

    companion object {
        private const val TAG = "AssistantSender"
    }

    suspend fun send(owner: AssistantAccessOwner, request: ShoppingGenerateRequest): AssistantSendResult {
        val first = access.execute(owner) { api.generate(request, it) }
        if (first !is AuthorizedResult.Failure || !first.guestSessionExpired) {
            return first.toSendResult()
        }

        Logger.i(TAG, "Resending the question in a new guest session")
        val threadId = UUID.randomUUID().toString()
        return access.execute(owner) { api.generate(request.copy(threadId = threadId), it) }
            .toSendResult(threadId)
    }

    private fun AuthorizedResult<ShoppingGenerateResponse>.toSendResult(
        replacedThreadId: String? = null,
    ): AssistantSendResult = when (this) {
        is AuthorizedResult.Success -> AssistantSendResult.Success(value, replacedThreadId)
        is AuthorizedResult.Failure -> AssistantSendResult.Failure(failure, replacedThreadId)
    }
}
