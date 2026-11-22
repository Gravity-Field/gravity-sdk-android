package ai.gravityfield.gravity_sdk.assistant.access

import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GuestSessionsTest {

    private val api = FakeShoppingApi()
    private val storage = MemorySessionStorage()
    private val guests = GuestSessions(api, storage)

    @Before fun setUp() {
        Logger.configure(LogLevel.NONE)
        Logger.errorReportingEnabled = false
    }

    @Test fun concurrentCallersShareOneRegistration() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        api.registrationGate = gate

        val callers = List(5) { async(Dispatchers.Default) { guests.token("section", "uid") } }
        delay(200)
        gate.complete(Unit)

        val tokens = callers.awaitAll()
        assertEquals(1, api.registrations.get())
        assertTrue(tokens.all { it == AssistantApiResult.Success("token-1") })
    }

    @Test fun callerThatReadEmptyStorageReusesRegistrationFinishedMeanwhile() = runBlocking {
        val stalledStorage = StalledReadStorage()
        val guests = GuestSessions(api, stalledStorage)

        val late = async(Dispatchers.Default) { guests.token("section", "uid") }
        assertTrue(stalledStorage.awaitFirstRead())

        assertEquals(AssistantApiResult.Success("token-1"), guests.token("section", "uid"))
        stalledStorage.release()

        assertEquals(AssistantApiResult.Success("token-1"), late.await())
        assertEquals(1, api.registrations.get())
    }

    @Test fun storedSessionIsReused() = runBlocking {
        guests.token("section", "uid")
        val second = guests.token("section", "uid")

        assertEquals(AssistantApiResult.Success("token-1"), second)
        assertEquals(1, api.registrations.get())
    }

    @Test fun sessionsAreSeparatedBySectionAndUid() = runBlocking {
        assertEquals(AssistantApiResult.Success("token-1"), guests.token("section", "uid-1"))
        assertEquals(AssistantApiResult.Success("token-2"), guests.token("section", "uid-2"))
        assertEquals(AssistantApiResult.Success("token-3"), guests.token("other", "uid-1"))
    }

    @Test fun lateRejectionOfOldTokenKeepsNewSession() = runBlocking {
        guests.token("section", "uid")
        guests.drop("section", "uid", rejectedToken = "token-1")
        assertEquals(AssistantApiResult.Success("token-2"), guests.token("section", "uid"))

        guests.drop("section", "uid", rejectedToken = "token-1")

        assertEquals(AssistantApiResult.Success("token-2"), guests.token("section", "uid"))
        assertEquals(2, api.registrations.get())
    }

    @Test fun failedRegistrationIsNotKept() = runBlocking {
        api.failRegistrations = 1

        assertTrue(guests.token("section", "uid") is AssistantApiResult.Failure)
        assertEquals(AssistantApiResult.Success("token-2"), guests.token("section", "uid"))
    }

    @Test fun registrationOutlivesCallerThatStoppedWaiting() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        api.registrationGate = gate

        assertNull(withTimeoutOrNull(100) { guests.token("section", "uid") })
        gate.complete(Unit)

        assertEquals(AssistantApiResult.Success("token-1"), guests.token("section", "uid"))
        assertEquals(1, api.registrations.get())
    }
}
