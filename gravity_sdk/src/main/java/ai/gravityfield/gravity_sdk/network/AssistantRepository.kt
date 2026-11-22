package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.assistant.AssistantError
import ai.gravityfield.gravity_sdk.models.assistant.AssistantErrorCode
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingDialogsPage
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingGenerateResponse
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingHistory
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.ClassDiscriminatorMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException

private const val ASSISTANT_BASE_URL = "https://shopping-assistant-api.gravityfield.ai"
private const val GENERATE = "/shopping/generate"
private const val GUEST_SESSIONS = "/shopping/guest-sessions"
private const val FEEDBACK = "/shopping/feedback"
private const val HISTORY = "/shopping/history"
private const val DIALOGS = "/shopping/dialogs"

private val SERVER_CODE = Regex("[A-Za-z0-9_.-]{1,64}")

@Serializable
internal data class ShoppingMessage(
    val role: String,
    val content: String,
)

@Serializable
internal data class ShoppingRuntimeContext(
    @SerialName("tenant_id") val tenantId: String,
    /** Canonical Gravity uid; also used as the request resourceId. */
    val uid: String,
    val ctx: PageContext? = null,
)

@Serializable
internal data class ShoppingGenerateRequest(
    val threadId: String,
    val resourceId: String,
    val messages: List<ShoppingMessage>,
    val runtimeContext: ShoppingRuntimeContext,
    val trafficType: String? = null,
)

@Serializable
internal data class GuestSessionRequest(
    @SerialName("tenant_id") val tenantId: String,
    val resourceId: String,
)

/** Rating of an assistant answer. */
internal enum class AssistantReaction(val wireName: String) {
    Like("like"),
    Dislike("dislike");

    companion object {
        fun from(raw: Any?): AssistantReaction? = entries.firstOrNull { it.wireName == raw }
    }
}

@Serializable
internal data class ShoppingHistoryRequest(
    @SerialName("tenant_id") val tenantId: String,
    val resourceId: String,
    val threadId: String,
    /** `backward` returns the last [limit] messages. */
    val paginationMode: String,
    val limit: Int,
)

@Serializable
internal data class ShoppingFeedbackRequest(
    @SerialName("tenant_id") val tenantId: String,
    val resourceId: String,
    val threadId: String,
    val messageId: String,
    val reaction: String,
)

/** Guest session issued by the Shopping API for one section and uid. */
internal data class GuestSession(
    val sessionId: String,
    val accessToken: String,
    val resourceId: String,
)

/** Failed Shopping API call; [status] and [serverCode] are set when the service responded. */
internal data class AssistantApiFailure(
    val code: AssistantErrorCode,
    val status: Int? = null,
    val serverCode: String? = null,
) {
    fun toError(message: String? = null) = AssistantError(code, message, status, serverCode)
}

internal sealed interface AssistantApiResult<out T> {

    data class Success<T>(val value: T) : AssistantApiResult<T>

    data class Failure(val failure: AssistantApiFailure) : AssistantApiResult<Nothing>
}

/** Shopping API calls used by the assistant. */
internal interface ShoppingApi {

    suspend fun generate(
        request: ShoppingGenerateRequest,
        token: String,
    ): AssistantApiResult<ShoppingGenerateResponse>

    suspend fun registerGuest(tenantId: String, resourceId: String): AssistantApiResult<GuestSession>

    /** Saves a rating; returns the reaction stored by the service. */
    suspend fun feedback(
        request: ShoppingFeedbackRequest,
        token: String,
    ): AssistantApiResult<AssistantReaction>

    suspend fun history(
        request: ShoppingHistoryRequest,
        token: String,
    ): AssistantApiResult<ShoppingHistory>

    /** Dialogs of the guest session behind [token]; [cursor] selects the next page. */
    suspend fun dialogs(
        limit: Int,
        cursor: String?,
        token: String,
    ): AssistantApiResult<ShoppingDialogsPage>
}

/** HTTP client for the Shopping Assistant API. */
internal class AssistantRepository private constructor() : ShoppingApi {

    companion object {
        private var _instance = AssistantRepository()

        val instance: AssistantRepository
            get() = _instance

        private const val TAG = "AssistantRepository"
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        encodeDefaults = false
        explicitNulls = false
        classDiscriminatorMode = ClassDiscriminatorMode.NONE
    }

    private val client = HttpClient(Android) {
        defaultRequest {
            contentType(ContentType.Application.Json)
        }

        install(ContentNegotiation) {
            json(json = json)
        }

        install(HttpTimeout) {
            // The connect timeout must be set explicitly: otherwise the engine's
            // own 100 s limit cuts the call before the request timeout.
            connectTimeoutMillis = 120_000
            socketTimeoutMillis = 120_000
            requestTimeoutMillis = 120_000
        }

        install(SafeHttpLogging)
    }

    /** Requires a `response` object; an empty `contents` is a valid response. */
    override suspend fun generate(
        request: ShoppingGenerateRequest,
        token: String,
    ): AssistantApiResult<ShoppingGenerateResponse> {
        val body = json.encodeToJsonElement(request).toString()
        return send("generate", HttpMethod.Post, GENERATE, body, token) { response ->
            if (response["response"] !is Map<*, *>) null else ShoppingGenerateResponse.fromJson(response)
        }
    }

    override suspend fun registerGuest(
        tenantId: String,
        resourceId: String,
    ): AssistantApiResult<GuestSession> {
        val body = json.encodeToJsonElement(GuestSessionRequest(tenantId, resourceId)).toString()
        return send("guest session", HttpMethod.Post, GUEST_SESSIONS, body, token = null) {
            parseGuestSession(it, resourceId)
        }
    }

    /** A reaction missing from the response means the requested one was stored. */
    override suspend fun feedback(
        request: ShoppingFeedbackRequest,
        token: String,
    ): AssistantApiResult<AssistantReaction> {
        val body = json.encodeToJsonElement(request).toString()
        return send("feedback", HttpMethod.Put, FEEDBACK, body, token) { response ->
            AssistantReaction.from(response["reaction"]) ?: AssistantReaction.from(request.reaction)
        }
    }

    override suspend fun history(
        request: ShoppingHistoryRequest,
        token: String,
    ): AssistantApiResult<ShoppingHistory> {
        val body = json.encodeToJsonElement(request).toString()
        return send("history", HttpMethod.Post, HISTORY, body, token) { ShoppingHistory.fromJson(it) }
    }

    override suspend fun dialogs(
        limit: Int,
        cursor: String?,
        token: String,
    ): AssistantApiResult<ShoppingDialogsPage> {
        val query = buildMap {
            put("limit", limit.toString())
            if (cursor != null) put("cursor", cursor)
        }
        return send("dialogs", HttpMethod.Get, DIALOGS, body = null, token, query) {
            ShoppingDialogsPage.fromJson(it)
        }
    }

    /**
     * Sends a request and parses a 2xx body; [parse] returns null for a body that breaks the contract.
     * [query] values are URL-encoded.
     */
    private suspend fun <T> send(
        name: String,
        method: HttpMethod,
        path: String,
        body: String?,
        token: String?,
        query: Map<String, String> = emptyMap(),
        parse: (Map<String, Any?>) -> T?,
    ): AssistantApiResult<T> {
        return try {
            val response = client.request("$ASSISTANT_BASE_URL$path") {
                this.method = method
                query.forEach { (key, value) -> url.parameters.append(key, value) }
                if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
                if (body != null) setBody(body)
            }

            val status = response.status.value
            val text = response.bodyAsText()
            if (status !in 200..299) {
                return failure(name, AssistantApiFailure(statusCode(status), status, parseServerCode(text)))
            }

            val value = parse(JSONObject(text).toMap())
                ?: return failure(name, AssistantApiFailure(AssistantErrorCode.InvalidResponse, status))
            AssistantApiResult.Success(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpRequestTimeoutException) {
            failure(name, AssistantApiFailure(AssistantErrorCode.Timeout), e.javaClass.simpleName)
        } catch (e: ConnectTimeoutException) {
            failure(name, AssistantApiFailure(AssistantErrorCode.Timeout), e.javaClass.simpleName)
        } catch (e: SocketTimeoutException) {
            failure(name, AssistantApiFailure(AssistantErrorCode.Timeout), e.javaClass.simpleName)
        } catch (e: IOException) {
            failure(name, AssistantApiFailure(AssistantErrorCode.Network), e.javaClass.simpleName)
        } catch (e: Exception) {
            failure(name, AssistantApiFailure(AssistantErrorCode.InvalidResponse), e.javaClass.simpleName)
        }
    }

    private fun statusCode(status: Int): AssistantErrorCode = when {
        status == 401 || status == 403 -> AssistantErrorCode.Unauthorized
        status == 429 -> AssistantErrorCode.RateLimited
        status >= 500 -> AssistantErrorCode.Server
        else -> AssistantErrorCode.InvalidResponse
    }

    private fun failure(
        name: String,
        failure: AssistantApiFailure,
        reason: String? = null,
    ): AssistantApiResult.Failure {
        val details = listOfNotNull(
            failure.status?.let { "status $it" },
            failure.serverCode,
            reason,
        ).joinToString(", ")
        Logger.e(TAG, "$name failed with ${failure.code}: $details")
        return AssistantApiResult.Failure(failure)
    }
}

/** Checks the registration response: session id, non-empty Bearer token and the requested resourceId. */
internal fun parseGuestSession(body: Map<String, Any?>, resourceId: String): GuestSession? {
    val sessionId = (body["sessionId"] as? String)?.takeIf { it.isNotBlank() } ?: return null
    val accessToken = (body["accessToken"] as? String)?.takeIf { it.isNotBlank() } ?: return null
    if (!(body["tokenType"] as? String).equals("Bearer", ignoreCase = true)) return null
    if (body["resourceId"] != resourceId) return null
    return GuestSession(sessionId = sessionId, accessToken = accessToken, resourceId = resourceId)
}

/** Error code from an error body: `code`, `error.code` or a string `error`. */
internal fun parseServerCode(body: String): String? {
    val json = try {
        JSONObject(body)
    } catch (e: Exception) {
        return null
    }
    val code = json.opt("code") as? String
        ?: json.optJSONObject("error")?.opt("code") as? String
        ?: json.opt("error") as? String
    return code?.takeIf { SERVER_CODE.matches(it) }
}
