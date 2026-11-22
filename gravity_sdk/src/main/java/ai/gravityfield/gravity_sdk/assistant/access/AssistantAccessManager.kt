package ai.gravityfield.gravity_sdk.assistant.access

import ai.gravityfield.gravity_sdk.models.assistant.AssistantAccess
import ai.gravityfield.gravity_sdk.models.assistant.AssistantErrorCode
import ai.gravityfield.gravity_sdk.models.assistant.AssistantTokenProvider
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.network.AssistantRepository
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** Section, uid and access mode that a Shopping API token belongs to. */
internal data class AssistantAccessOwner(
    val section: String,
    val uid: String,
    val access: AssistantAccess,
)

/** Result of a Shopping API call made with a token. */
internal sealed interface AuthorizedResult<out T> {

    data class Success<T>(val value: T) : AuthorizedResult<T>

    /** [guestSessionExpired] means the guest session was rejected and dropped; the next token belongs to a new one. */
    data class Failure(
        val failure: AssistantApiFailure,
        val guestSessionExpired: Boolean = false,
    ) : AuthorizedResult<Nothing>
}

/** Issues Shopping API tokens: guest sessions registered by the SDK or tokens from the app provider. */
internal class AssistantAccessManager(private val guests: GuestSessions) {

    companion object {
        private const val TAG = "AssistantAccess"
        private const val HTTP_UNAUTHORIZED = 401

        /** The request had no guest token; a configuration error that keeps the stored session. */
        private const val GUEST_TOKEN_REQUIRED = "GUEST_TOKEN_REQUIRED"

        val instance: AssistantAccessManager by lazy {
            AssistantAccessManager(GuestSessions(AssistantRepository.instance, AssistantSessionStore))
        }
    }

    suspend fun token(owner: AssistantAccessOwner): AssistantApiResult<String> {
        return when (val access = owner.access) {
            AssistantAccess.Guest -> guests.token(owner.section, owner.uid)
            is AssistantAccess.Client -> clientToken(access.provider, forceRefresh = false)
        }
    }

    /** Id of the current guest session; null for app tokens or when no session is stored. */
    suspend fun guestSessionId(owner: AssistantAccessOwner): String? {
        if (owner.access != AssistantAccess.Guest) return null
        return guests.sessionId(owner.section, owner.uid)
    }

    /**
     * Runs [call] with a token for [owner]. On 401 an app token is refreshed once and [call]
     * is repeated; a guest session is dropped and the caller decides how to continue.
     */
    suspend fun <T> execute(
        owner: AssistantAccessOwner,
        call: suspend (token: String) -> AssistantApiResult<T>,
    ): AuthorizedResult<T> {
        val token = when (val result = token(owner)) {
            is AssistantApiResult.Success -> result.value
            is AssistantApiResult.Failure -> return AuthorizedResult.Failure(result.failure)
        }

        val first = call(token)
        if (first !is AssistantApiResult.Failure || first.failure.status != HTTP_UNAUTHORIZED) {
            return first.toAuthorized()
        }

        return when (val access = owner.access) {
            is AssistantAccess.Client -> {
                Logger.i(TAG, "App token is rejected, requesting a new one")
                when (val refreshed = clientToken(access.provider, forceRefresh = true)) {
                    is AssistantApiResult.Success -> call(refreshed.value).toAuthorized()
                    is AssistantApiResult.Failure -> AuthorizedResult.Failure(refreshed.failure)
                }
            }

            AssistantAccess.Guest -> {
                if (first.failure.serverCode == GUEST_TOKEN_REQUIRED) {
                    Logger.e(TAG, "Shopping API reports a missing guest token")
                    AuthorizedResult.Failure(first.failure)
                } else {
                    Logger.i(TAG, "Guest session expired")
                    guests.drop(owner.section, owner.uid, token)
                    AuthorizedResult.Failure(first.failure, guestSessionExpired = true)
                }
            }
        }
    }

    private fun <T> AssistantApiResult<T>.toAuthorized(): AuthorizedResult<T> = when (this) {
        is AssistantApiResult.Success -> AuthorizedResult.Success(value)
        is AssistantApiResult.Failure -> AuthorizedResult.Failure(failure)
    }

    private suspend fun clientToken(
        provider: AssistantTokenProvider,
        forceRefresh: Boolean,
    ): AssistantApiResult<String> {
        val code = try {
            val token = provider.getAccessToken(forceRefresh)
            if (token.isNotBlank()) return AssistantApiResult.Success(token)
            Logger.i(TAG, "Token provider returned an empty token")
            AssistantErrorCode.Unauthorized
        } catch (e: CancellationException) {
            // Only the caller's own cancellation propagates; a provider's internal timeout is its failure.
            currentCoroutineContext().ensureActive()
            Logger.i(TAG, "Token provider timed out")
            AssistantErrorCode.Timeout
        } catch (e: IOException) {
            Logger.i(TAG, "Token provider failed: ${e.javaClass.simpleName}")
            AssistantErrorCode.Network
        } catch (e: Exception) {
            Logger.i(TAG, "Token provider denied access: ${e.javaClass.simpleName}")
            AssistantErrorCode.Unauthorized
        }
        return AssistantApiResult.Failure(AssistantApiFailure(code))
    }
}
