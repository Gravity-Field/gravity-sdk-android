package ai.gravityfield.gravity_sdk.session

import ai.gravityfield.gravity_sdk.models.User
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ChooseInstanceSessionTest {
    @Test(timeout = 15000) fun replacementWaitsForSentInitializerAndKeepsItsServerIdentity() = runBlocking {
        var uid: String? = null
        val sessions = SessionManager(object : UserIdStorage {
            override fun read() = uid
            override fun write(value: String) { uid = value }
            override fun remove() { uid = null }
        })
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val old = async { sessions.execute(sessions.snapshot(), { it }) {
            entered.complete(Unit); release.await(); User(uid = "original", ses = "original-session")
        } }
        entered.await()
        sessions.initialize()
        val replacement = async(start = CoroutineStart.UNDISPATCHED) {
            sessions.execute(sessions.snapshot(), { it }) { owner ->
                assertEquals(User(uid = "original", ses = "original-session"), owner)
                owner
            }
        }
        try {
            assertFalse("Reinitialize must retain the active session gate", replacement.isCompleted)
        } finally { release.complete(Unit) }
        assertNull("Old content ownership is still invalidated", old.await())
        assertNotNull(replacement.await())
        assertEquals("original", uid)
        assertEquals("original", sessions.getUserId())
        assertEquals("original-session", sessions.cachedUser().ses)
    }

    /** A deferred /event that got its 2xx is delivered even if its caller is cancelled right after. */
    @Test(timeout = 15000) fun deliverAlwaysReturnsTheAnswerWhenCancelledAfterSending() = runBlocking {
        val sessions = SessionManager(object : UserIdStorage {
            override fun read() = "uid"
            override fun write(value: String) = Unit
            override fun remove() = Unit
        })
        val result = CompletableDeferred<String?>()
        val job = launch {
            result.complete(sessions.execute(sessions.snapshot(), { null }, deliverAlways = true) {
                coroutineContext.job.cancel()
                "delivered"
            })
        }
        job.join()
        assertTrue("execute returned instead of throwing", result.isCompleted)
        assertEquals("delivered", result.await())
    }
}
