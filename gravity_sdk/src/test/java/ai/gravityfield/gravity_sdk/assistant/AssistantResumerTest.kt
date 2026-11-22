package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessManager
import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessOwner
import ai.gravityfield.gravity_sdk.assistant.access.FakeShoppingApi
import ai.gravityfield.gravity_sdk.assistant.access.FakeTokenProvider
import ai.gravityfield.gravity_sdk.assistant.access.GuestSessions
import ai.gravityfield.gravity_sdk.assistant.access.MemoryResumeStorage
import ai.gravityfield.gravity_sdk.assistant.access.MemorySessionStorage
import ai.gravityfield.gravity_sdk.assistant.access.ResumeBinding
import ai.gravityfield.gravity_sdk.assistant.access.StalledReadStorage
import ai.gravityfield.gravity_sdk.assistant.access.httpFailure
import ai.gravityfield.gravity_sdk.models.assistant.AssistantAccess
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingHistory
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingHistoryItem
import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.network.ShoppingHistoryRequest
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AssistantResumerTest {

    private val api = FakeShoppingApi()
    private val sessions = MemorySessionStorage()
    private val access = AssistantAccessManager(GuestSessions(api, sessions))
    private val bindings = MemoryResumeStorage()
    private var now = 1_000L
    private val resumer = AssistantResumer(api, access, bindings) { now }

    private val guest = AssistantAccessOwner("demo-section", "uid-123", AssistantAccess.Guest)
    private val client = AssistantAccessOwner(
        "demo-section",
        "uid-123",
        AssistantAccess.Client(FakeTokenProvider("app-token")),
    )

    private val ttl = 24 * 60 * 60 * 1000L

    @Before fun setUp() {
        Logger.configure(LogLevel.NONE)
        Logger.errorReportingEnabled = false
    }

    @Test fun guestBindingKeepsThreadAndSession() = runBlocking {
        access.token(guest)
        resumer.save(guest, "thread-42")
        now += ttl

        assertEquals(ResumeBinding("thread-42", 1_000L, "session-1"), resumer.binding(guest, ttl))
    }

    @Test fun expiredBindingIsRemoved() = runBlocking {
        access.token(guest)
        resumer.save(guest, "thread-42")
        now += ttl + 1

        assertNull(resumer.binding(guest, ttl))
        assertTrue(bindings.bindings.isEmpty())
    }

    @Test fun bindingOfAnotherGuestSessionIsRemoved() = runBlocking {
        access.token(guest)
        resumer.save(guest, "thread-42")
        sessions.sessions.clear()
        access.token(guest)

        assertNull(resumer.binding(guest, ttl))
        assertTrue(bindings.bindings.isEmpty())
    }

    @Test fun accessModesHaveSeparateBindings() = runBlocking {
        resumer.save(client, "thread-client")

        assertNull(resumer.binding(guest, ttl))
        assertEquals(ResumeBinding("thread-client", 1_000L, null), resumer.binding(client, ttl))
    }

    @Test fun clearAfterSlowSaveIsNotUndone() = runBlocking {
        val stalledSessions = StalledReadStorage()
        val slowResumer = AssistantResumer(
            api,
            AssistantAccessManager(GuestSessions(api, stalledSessions)),
            bindings,
        ) { now }

        val save = launch(Dispatchers.Default) { slowResumer.save(guest, "thread-42") }
        assertTrue(stalledSessions.awaitFirstRead())
        val clear = launch(start = CoroutineStart.UNDISPATCHED) { slowResumer.clear(guest) }
        withTimeoutOrNull(200) { clear.join() }
        stalledSessions.release()

        save.join()
        clear.join()
        assertTrue(bindings.bindings.isEmpty())
    }

    @Test fun lastMessagesAreRequested() = runBlocking {
        val history = ShoppingHistory(listOf(ShoppingHistoryItem.Question("q-1", "Нужен рюкзак")))
        api.historyAnswers += AssistantApiResult.Success(history)

        val result = resumer.load(guest, "thread-42", 30)

        assertEquals(HistoryLoadResult.Loaded(history), result)
        assertEquals(
            listOf(ShoppingHistoryRequest("demo-section", "uid-123", "thread-42", "backward", 30) to "token-1"),
            api.historyCalls,
        )
    }

    @Test fun emptyHistoryKeepsBinding() = runBlocking {
        resumer.save(guest, "thread-42")
        api.historyAnswers += AssistantApiResult.Success(ShoppingHistory(emptyList()))

        assertEquals(HistoryLoadResult.Empty, resumer.load(guest, "thread-42", 50))
        assertEquals(1, bindings.bindings.size)
    }

    @Test fun missingThreadRemovesBinding() = runBlocking {
        resumer.save(guest, "thread-42")
        api.historyAnswers += httpFailure(404, "THREAD_NOT_FOUND")

        assertEquals(HistoryLoadResult.NotFound(sessionExpired = false), resumer.load(guest, "thread-42", 50))
        assertTrue(bindings.bindings.isEmpty())
    }

    @Test fun expiredGuestSessionRemovesBindingWithoutRetry() = runBlocking {
        access.token(guest)
        resumer.save(guest, "thread-42")
        api.historyAnswers += httpFailure(401, "INVALID_GUEST_TOKEN")

        assertEquals(HistoryLoadResult.NotFound(sessionExpired = true), resumer.load(guest, "thread-42", 50))
        assertEquals(1, api.historyCalls.size)
        assertTrue(bindings.bindings.isEmpty())
        assertTrue(sessions.sessions.isEmpty())
    }

    @Test fun temporaryFailureKeepsBinding() = runBlocking {
        resumer.save(guest, "thread-42")
        api.historyAnswers += httpFailure(503)

        val result = resumer.load(guest, "thread-42", 50)

        assertEquals(503, (result as HistoryLoadResult.Failed).failure.status)
        assertEquals(1, bindings.bindings.size)
    }
}
