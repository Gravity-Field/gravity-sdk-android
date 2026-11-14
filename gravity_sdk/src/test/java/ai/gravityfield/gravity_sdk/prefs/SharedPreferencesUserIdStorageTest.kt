package ai.gravityfield.gravity_sdk.prefs

import ai.gravityfield.gravity_sdk.models.User
import ai.gravityfield.gravity_sdk.session.SessionManager
import android.content.SharedPreferences
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SharedPreferencesUserIdStorageTest {
    /** Models Android commitToMemory(): a failed commit still applies the value in this process. */
    private class Preferences(var uid: Any? = "stored", var accepted: Boolean = true) {
        var readFailure: RuntimeException? = null
        var lifetime: Any? = null
        val commits = mutableListOf<Pair<Any?, Any?>>()
        val delegate: SharedPreferences
        init {
            var pending: Any? = uid
            var pendingLifetime: Any? = lifetime
            lateinit var editor: SharedPreferences.Editor
            editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, method, args ->
                when (method.name) {
                    "putString" -> {
                        when (args!![0]) {
                            "gravity_user_id" -> pending = args[1] as String?
                            "gravity_event_identity_lifetime" -> pendingLifetime = args[1] as String?
                            else -> throw AssertionError(args[0])
                        }
                        editor
                    }
                    "remove" -> {
                        when (args!![0]) {
                            "gravity_user_id" -> pending = null
                            "gravity_event_identity_lifetime" -> pendingLifetime = null
                            else -> throw AssertionError(args[0])
                        }
                        editor
                    }
                    "commit" -> { uid = pending; lifetime = pendingLifetime; commits += uid to lifetime; accepted }
                    "apply" -> { uid = pending; lifetime = pendingLifetime; null }
                    else -> throw AssertionError(method.name)
                }
            } as SharedPreferences.Editor
            delegate = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
                when (method.name) {
                    "edit" -> { pending = uid; pendingLifetime = lifetime; editor }
                    "getString" -> {
                        readFailure?.let { throw it }
                        when (args!![0]) {
                            "gravity_user_id" -> uid
                            "gravity_event_identity_lifetime" -> lifetime
                            else -> throw AssertionError(args[0])
                        }
                    }
                    else -> throw AssertionError(method.name)
                }
            } as SharedPreferences
        }
    }

    @Test fun refusedSaveThrowsAndRollsBackAppliedMemory() {
        val preferences = Preferences(accepted = false)
        val storage = SharedPreferencesUserIdStorage(preferences.delegate)
        try { storage.write("rejected"); fail("refused write succeeded") } catch (_: IOException) { }
        assertEquals("stored", storage.read())
    }
    @Test fun refusedRemovalThrowsAndRollsBackAppliedMemory() {
        val preferences = Preferences(accepted = false)
        val storage = SharedPreferencesUserIdStorage(preferences.delegate)
        try { storage.remove(); fail("refused removal succeeded") } catch (_: IOException) { }
        assertEquals("stored", storage.read())
    }
    @Test fun readsCompatibleKeyAndAcceptsConfirmedWrites() {
        val storage = SharedPreferencesUserIdStorage(Preferences().delegate)
        assertEquals("stored", storage.read())
        storage.write("uid")
        assertEquals("uid", storage.read())
        storage.remove()
        assertNull(storage.read())
    }
    @Test fun refusedSaveOfNonStringUidRollsBackToAbsence() {
        val preferences = Preferences(uid = 42, accepted = false)
        val storage = SharedPreferencesUserIdStorage(preferences.delegate)
        try { storage.write("rejected"); fail("refused write succeeded") } catch (_: IOException) { }
        assertNull(preferences.uid)
        assertNull(storage.read())
    }
    @Test fun refusedRemovalOfNonStringUidRollsBackToAbsence() {
        val preferences = Preferences(uid = 42, accepted = false)
        val storage = SharedPreferencesUserIdStorage(preferences.delegate)
        try { storage.remove(); fail("refused removal succeeded") } catch (_: IOException) { }
        assertNull(preferences.uid)
        assertNull(storage.read())
    }
    @Test fun genuineReadFailureIsNotTreatedAsAnAbsentUid() {
        val expected = SecurityException("storage access denied")
        val preferences = Preferences().apply { readFailure = expected }
        val storage = SharedPreferencesUserIdStorage(preferences.delegate)
        try { storage.read(); fail("read failure was hidden") } catch (error: SecurityException) {
            assertSame(expected, error)
        }
    }
    @Test fun failedRestoreNeverSendsRejectedAppliedUid() = runBlocking<Unit> {
        val preferences = Preferences(accepted = false)
        val storage = SharedPreferencesUserIdStorage(preferences.delegate)
        val manager = SessionManager(storage)
        try { manager.restoreUserId("rejected"); fail("restore succeeded") } catch (_: IOException) { }
        assertEquals("stored", manager.getUserId())
        manager.execute(manager.snapshot(), { it }) { outgoing ->
            assertEquals(User(uid = "stored"), outgoing)
            null
        }
    }
    @Test fun identityAndLifetimeChangeInOneCommitAndOrdinaryUidSavePreservesLifetime() {
        val preferences = Preferences().apply { lifetime = "old" }
        val storage = SharedPreferencesUserIdStorage(preferences.delegate)
        storage.changeIdentity("restored", "next")
        assertEquals(listOf("restored" to "next"), preferences.commits)
        storage.write("server")
        assertEquals("next", SharedPreferencesUserIdStorage(preferences.delegate).readEventLifetime())
        storage.changeIdentity(null, "reset")
        assertNull(storage.read())
        assertEquals("reset", storage.readEventLifetime())
    }

    @Test fun refusedAtomicIdentityChangeRollsBackBothAppliedValues() {
        val preferences = Preferences(accepted = false).apply { lifetime = "old" }
        val storage = SharedPreferencesUserIdStorage(preferences.delegate)
        try { storage.changeIdentity("later", "next"); fail("refused commit succeeded") } catch (_: IOException) { }
        assertEquals(listOf("later" to "next"), preferences.commits)
        val reopened = SharedPreferencesUserIdStorage(preferences.delegate)
        assertEquals("stored", reopened.read())
        assertEquals("old", reopened.readEventLifetime())
    }

    @Test fun atomicIdentityRefusalsExposeTheSameFailureAsExistingUidOperations() {
        for (restored in listOf<String?>(null, "later")) {
            fun refusal(atomic: Boolean): Exception {
                val preferences = Preferences(accepted = false).apply { lifetime = "old" }
                val storage = SharedPreferencesUserIdStorage(preferences.delegate)
                try {
                    if (atomic) storage.changeIdentity(restored, "next")
                    else if (restored == null) storage.remove() else storage.write(restored)
                    fail("refused operation unexpectedly succeeded")
                } catch (error: IOException) {
                    assertEquals("stored", storage.read())
                    assertEquals("old", storage.readEventLifetime())
                    return error
                }
                throw AssertionError("unreachable")
            }
            val existing = refusal(false)
            val withQueue = refusal(true)
            assertEquals(existing.javaClass, withQueue.javaClass)
            assertEquals(existing.message, withQueue.message)
        }
    }

}
