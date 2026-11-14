package ai.gravityfield.gravity_sdk.session

import ai.gravityfield.gravity_sdk.models.User
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class EventIdentityLifetimeTest {
    private class Store(var uid: String? = "device") : UserIdStorage {
        var token: String? = null
        var refused = false
        val operations = CopyOnWriteArrayList<String>()
        override fun read() = uid
        override fun write(uid: String) { operations += "uid"; this.uid = uid }
        override fun remove() { operations += "remove"; uid = null }
        override fun readEventLifetime() = token
        override fun writeEventLifetime(token: String) {
            if (refused) throw IOException("refused")
            operations += "token"
            this.token = token
        }
        override fun changeIdentity(uid: String?, token: String) {
            if (refused) throw IOException("refused")
            operations += "identity"
            this.uid = uid
            this.token = token
        }
    }
    private suspend fun SessionManager.capture() = snapshot().eventIdentity!!
    private suspend fun SessionManager.matches(owner: SessionManager.EventIdentity): Boolean =
        matchesEventIdentity(owner.token.await(), owner.process, owner.version)

    @Test fun tokenSurvivesSessionResponsesAndProcessRestartButNotResetOrRestore() = runBlocking<Unit> {
        val store = Store()
        val first = SessionManager(store)
        val owner = first.capture()
        val token = owner.token.await()
        assertNotNull(token)
        first.execute(first.snapshot(), { it }) { User(uid = "device", ses = "session") }
        assertEquals(token, store.token)
        val restarted = SessionManager(store)
        assertTrue(restarted.matches(owner))
        restarted.resetUser()
        assertFalse(restarted.matches(owner))
        val resetOwner = restarted.capture()
        val resetToken = resetOwner.token.await()
        assertNotEquals(token, resetToken)
        restarted.restoreUserId("later")
        assertFalse(SessionManager(store).matches(resetOwner))
        assertEquals("later", store.uid)
        assertNotEquals(resetToken, store.token)
    }

    @Test fun customUserOnlyInvalidatesInMemoryAndDoesNotRunCallerThreadStorage() = runBlocking<Unit> {
        val store = Store()
        val manager = SessionManager(store)
        val owner = manager.capture()
        owner.token.await()
        val before = store.operations.toList()
        manager.setUser("custom", "session")
        assertEquals(before, store.operations.toList())
        assertFalse(manager.matches(owner))
        assertTrue(SessionManager(store).matches(owner))
        val customOwner = manager.capture()
        manager.setUser("custom", "new-session")
        assertTrue(manager.matches(customOwner))
    }

    @Test fun refusedTokenCreationDisablesAnonymousBindingWithoutBreakingUidAccess() = runBlocking<Unit> {
        val store = Store().apply { refused = true }
        val failures = CopyOnWriteArrayList<Exception>()
        val manager = SessionManager(store).apply { onEventLifetimeFailure = { failures += it } }
        val owner = manager.capture()
        assertNull(owner.token.await())
        assertFalse(manager.matches(owner))
        assertEquals("device", manager.getUserId())
        assertEquals(1, failures.size)
    }

    @Test fun refusedIdentityCommitCannotPublishLaterUidWithOldToken() = runBlocking<Unit> {
        val store = Store()
        val manager = SessionManager(store)
        val owner = manager.capture()
        val token = owner.token.await()
        store.refused = true
        try { manager.restoreUserId("later"); fail("refused restore succeeded") } catch (_: IOException) { }
        assertFalse(manager.matches(owner))
        assertEquals("device", store.uid)
        assertEquals(token, store.token)
        store.refused = false
        manager.restoreUserId("later")
        assertFalse(SessionManager(store).matches(owner))
        assertEquals("later", store.uid)
    }

    @Test fun resetCommitWaitsForEarlierBindingWriteOnTheIdentityStorageQueue() = runBlocking<Unit> {
        val store = Store()
        val manager = SessionManager(store)
        val owner = manager.capture()
        val token = owner.token.await()
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val binding = async {
            manager.withEventIdentity(token, owner.process, owner.version) { matches, terminal ->
                assertTrue(matches)
                assertFalse(terminal)
                entered.complete(Unit)
                check(release.await(15, TimeUnit.SECONDS))
                store.operations += "binding"
            }
        }
        try {
            withTimeout(15_000) { entered.await() }
            val reset = manager.beginReset()
            assertEquals(token, store.token)
            release.countDown()
            withTimeout(15_000) { binding.await(); reset.await() }
            assertTrue(store.operations.indexOf("binding") < store.operations.indexOf("identity"))
            assertNotEquals(token, store.token)
        } finally { release.countDown(); binding.cancelAndJoin() }
    }
    @Test fun serverUidRecoveryAfterRefusedResetRepairsTheDurableLifetime() = recoveredUid(false)
    @Test fun serverUidRecoveryAfterRefusedRestoreRepairsTheDurableLifetime() = recoveredUid(true)

    private fun recoveredUid(restore: Boolean) = runBlocking<Unit> {
        val store = Store()
        val manager = SessionManager(store)
        val owner = manager.capture()
        val token = owner.token.await()
        store.refused = true
        try {
            if (restore) manager.restoreUserId("rejected") else manager.resetUser()
            fail("refused identity change succeeded")
        } catch (_: IOException) { }
        if (!restore) assertNull(manager.cachedUser().uid)
        store.refused = false
        manager.execute(manager.snapshot(), { it }) { User(uid = "later-server", ses = "new-session") }
        assertEquals("later-server", store.uid)
        assertNotEquals(token, store.token)
        assertFalse(SessionManager(store).matches(owner))
    }

    @Test fun refusedLifetimeMarkerDoesNotBlockOrdinaryServerUidPersistence() = runBlocking<Unit> {
        val store = Store()
        val remote = mutableListOf<Exception>()
        val local = mutableListOf<Exception>()
        val manager = SessionManager(store) { remote += it }.apply { onEventLifetimeFailure = { local += it } }
        val owner = manager.capture()
        val token = owner.token.await()
        store.refused = true
        try { manager.resetUser(); fail("refused reset succeeded") } catch (_: IOException) { }
        manager.execute(manager.snapshot(), { it }) { User(uid = "later-server", ses = "new-session") }
        assertEquals("later-server", store.uid)
        assertEquals(token, store.token)
        assertFalse(manager.matches(owner))
        assertTrue(remote.isEmpty())
        assertEquals(2, local.size)
    }

    @Test fun unchangedUidEchoRetriesUnavailableLifetimeRepair() = runBlocking<Unit> {
        val store = Store()
        val manager = SessionManager(store)
        val owner = manager.capture()
        val token = owner.token.await()
        store.refused = true
        try { manager.restoreUserId("rejected"); fail("restore succeeded") } catch (_: IOException) { }
        store.refused = false
        manager.execute(manager.snapshot(), { it }) { User(uid = "device", ses = "new-session") }
        assertEquals("device", store.uid)
        assertNotEquals(token, store.token)
        assertFalse(SessionManager(store).matches(owner))
    }

    @Test fun refusedTokenBootstrapDoesNotRefuseAnOtherwiseSuccessfulUidSave() = runBlocking<Unit> {
        val store = Store(uid = null).apply { refused = true }
        val manager = SessionManager(store)
        val request = manager.snapshot()
        assertNull(request.eventIdentity!!.token.await())
        manager.execute(request, { it }) { User(uid = "server", ses = "session") }
        assertEquals("server", store.uid)
        assertEquals("server", manager.getUserId())
        assertNull(store.token)
    }

}
