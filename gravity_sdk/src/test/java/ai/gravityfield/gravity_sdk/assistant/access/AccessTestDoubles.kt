package ai.gravityfield.gravity_sdk.assistant.access

import ai.gravityfield.gravity_sdk.assistant.text.AssistantMessageFormat
import ai.gravityfield.gravity_sdk.models.assistant.AssistantErrorCode
import ai.gravityfield.gravity_sdk.models.assistant.AssistantTokenProvider
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingDialogsPage
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingGenerateResponse
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingHistory
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.network.AssistantReaction
import ai.gravityfield.gravity_sdk.network.GuestSession
import ai.gravityfield.gravity_sdk.network.ShoppingApi
import ai.gravityfield.gravity_sdk.network.ShoppingFeedbackRequest
import ai.gravityfield.gravity_sdk.network.ShoppingGenerateRequest
import ai.gravityfield.gravity_sdk.network.ShoppingHistoryRequest
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal val emptyResponse = ShoppingGenerateResponse(
    threadId = null,
    resourceId = null,
    assistantMessageId = null,
    messageFormat = AssistantMessageFormat.PlainText,
    contents = emptyList(),
    suggests = emptyList(),
    events = emptyList(),
)

internal fun httpFailure(status: Int, serverCode: String? = null) = AssistantApiResult.Failure(
    AssistantApiFailure(
        code = if (status == 401 || status == 403) AssistantErrorCode.Unauthorized else AssistantErrorCode.Server,
        status = status,
        serverCode = serverCode,
    )
)

/** Issues `token-N` for the N-th registration; generation answers are queued by the test. */
internal class FakeShoppingApi : ShoppingApi {

    val registrations = AtomicInteger()
    var registrationGate: CompletableDeferred<Unit>? = null
    var failRegistrations = 0

    val generateAnswers = ArrayDeque<AssistantApiResult<ShoppingGenerateResponse>>()
    val generateCalls = mutableListOf<Pair<ShoppingGenerateRequest, String>>()

    override suspend fun registerGuest(tenantId: String, resourceId: String): AssistantApiResult<GuestSession> {
        val number = registrations.incrementAndGet()
        registrationGate?.await()
        if (number <= failRegistrations) return httpFailure(503)
        return AssistantApiResult.Success(GuestSession("session-$number", "token-$number", resourceId))
    }

    override suspend fun generate(
        request: ShoppingGenerateRequest,
        token: String,
    ): AssistantApiResult<ShoppingGenerateResponse> = synchronized(this) {
        generateCalls += request to token
        generateAnswers.removeFirst()
    }

    val feedbackAnswers = ArrayDeque<AssistantApiResult<AssistantReaction>>()
    val feedbackCalls = mutableListOf<Pair<ShoppingFeedbackRequest, String>>()

    override suspend fun feedback(
        request: ShoppingFeedbackRequest,
        token: String,
    ): AssistantApiResult<AssistantReaction> = synchronized(this) {
        feedbackCalls += request to token
        feedbackAnswers.removeFirst()
    }

    val historyAnswers = ArrayDeque<AssistantApiResult<ShoppingHistory>>()
    val historyCalls = mutableListOf<Pair<ShoppingHistoryRequest, String>>()

    override suspend fun history(
        request: ShoppingHistoryRequest,
        token: String,
    ): AssistantApiResult<ShoppingHistory> = synchronized(this) {
        historyCalls += request to token
        historyAnswers.removeFirst()
    }

    val dialogsAnswers = ArrayDeque<AssistantApiResult<ShoppingDialogsPage>>()

    /** Cursor and token of each dialogs request. */
    val dialogsCalls = mutableListOf<Pair<String?, String>>()

    override suspend fun dialogs(
        limit: Int,
        cursor: String?,
        token: String,
    ): AssistantApiResult<ShoppingDialogsPage> = synchronized(this) {
        dialogsCalls += cursor to token
        dialogsAnswers.removeFirst()
    }
}

internal class MemoryResumeStorage : ResumeBindingStorage {

    val bindings = mutableMapOf<String, ResumeBinding>()

    @Synchronized
    override fun read(key: String): ResumeBinding? = bindings[key]

    @Synchronized
    override fun write(key: String, binding: ResumeBinding) {
        bindings[key] = binding
    }

    @Synchronized
    override fun remove(key: String) {
        bindings.remove(key)
    }
}

internal class MemorySessionStorage : GuestSessionStorage {

    val sessions = mutableMapOf<String, GuestSession>()

    @Synchronized
    override fun read(key: String): GuestSession? = sessions[key]

    @Synchronized
    override fun write(key: String, session: GuestSession) {
        sessions[key] = session
    }

    @Synchronized
    override fun remove(key: String, accessToken: String) {
        if (sessions[key]?.accessToken == accessToken) sessions.remove(key)
    }
}

/** Holds the first read with its result until [release]; later reads pass through. */
internal class StalledReadStorage(
    private val storage: GuestSessionStorage = MemorySessionStorage(),
) : GuestSessionStorage {

    private val firstRead = CountDownLatch(1)
    private val released = CountDownLatch(1)
    private val reads = AtomicInteger()

    /** Waits until the first read has taken its result. */
    fun awaitFirstRead(): Boolean = firstRead.await(5, TimeUnit.SECONDS)

    fun release() = released.countDown()

    override fun read(key: String): GuestSession? {
        val session = storage.read(key)
        if (reads.incrementAndGet() == 1) {
            firstRead.countDown()
            released.await(5, TimeUnit.SECONDS)
        }
        return session
    }

    override fun write(key: String, session: GuestSession) = storage.write(key, session)

    override fun remove(key: String, accessToken: String) = storage.remove(key, accessToken)
}

/** Returns queued tokens and records each forceRefresh flag. */
internal class FakeTokenProvider(vararg tokens: String) : AssistantTokenProvider {

    private val tokens = ArrayDeque(tokens.toList())
    val requests = mutableListOf<Boolean>()

    override suspend fun getAccessToken(forceRefresh: Boolean): String {
        requests += forceRefresh
        return tokens.removeFirst()
    }
}
