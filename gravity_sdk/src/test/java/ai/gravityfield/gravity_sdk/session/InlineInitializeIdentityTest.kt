package ai.gravityfield.gravity_sdk.session

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class InlineInitializeIdentityTest {
    private fun sessions() = SessionManager(object : UserIdStorage {
        private var uid: String? = "stored"
        override fun read() = uid
        override fun write(value: String) { uid = value }
        override fun remove() { uid = null }
    })
    @Test fun sameAnonymousInitializationRetainsOnlyInlineOwnership() {
        val sessions = sessions()
        val old = sessions.snapshot()
        sessions.initialize()
        assertFalse("Request and in-app ownership must still be replaced", sessions.isCurrent(old))
        assertEquals(old.inlineIdentityVersion, sessions.snapshot().inlineIdentityVersion)
    }
    @Test fun reapplyingTheSameCustomUserRetainsOnlyInlineOwnership() {
        val sessions = sessions()
        sessions.setUser("first", "session")
        val old = sessions.snapshot()
        sessions.initialize()
        assertNull(sessions.customUser)
        assertNotEquals("Anonymous content must not reuse custom-user content", old.inlineIdentityVersion, sessions.snapshot().inlineIdentityVersion)
        sessions.setUser("first", "session")
        assertFalse(sessions.isCurrent(old))
        assertEquals(old.inlineIdentityVersion, sessions.snapshot().inlineIdentityVersion)
    }
    @Test fun onlyADifferentUserEndsInlineOwnership() {
        val sessions = sessions()
        sessions.setUser("first", "session")
        val first = sessions.snapshot().inlineIdentityVersion
        sessions.setUser("second", "session")
        sessions.setUser("first", "session")
        assertNotEquals(first, sessions.snapshot().inlineIdentityVersion)
        val restored = sessions.snapshot().inlineIdentityVersion
        sessions.setUser("first", "different-session")
        assertEquals(restored, sessions.snapshot().inlineIdentityVersion)
    }
    @Test fun aDifferentUserAfterInitializeDiscardsTheSameUserCandidate() {
        val sessions = sessions()
        sessions.setUser("first", "session")
        val first = sessions.snapshot().inlineIdentityVersion
        sessions.initialize()
        val anonymous = sessions.snapshot().inlineIdentityVersion
        sessions.setUser("second", "session")
        sessions.setUser("first", "session")
        assertNotEquals(first, sessions.snapshot().inlineIdentityVersion)
        assertNotEquals(anonymous, sessions.snapshot().inlineIdentityVersion)
    }
    @Test fun repeatedInitializationBeforeReapplyingTheUserKeepsItsCandidate() {
        val sessions = sessions()
        sessions.setUser("first", "session")
        val first = sessions.snapshot().inlineIdentityVersion
        sessions.initialize(); sessions.initialize()
        sessions.setUser("first", "session")
        assertEquals(first, sessions.snapshot().inlineIdentityVersion)
    }
    @Test fun configurationChangesNeverResurrectAnEarlierScope() {
        val sessions = sessions()
        val a = Any(); val b = Any()
        sessions.initialize(a); sessions.setUser("first", "session")
        val first = sessions.snapshot().inlineIdentityVersion
        sessions.initialize(b); sessions.setUser("first", "session")
        val second = sessions.snapshot().inlineIdentityVersion
        assertNotEquals(first, second)
        sessions.initialize(a); sessions.setUser("first", "session")
        assertNotEquals(first, sessions.snapshot().inlineIdentityVersion)
        assertNotEquals(second, sessions.snapshot().inlineIdentityVersion)
    }
    @Test fun anObservedAnonymousInlineOwnerEndsTheCustomUserBridge() {
        val sessions = sessions()
        sessions.setUser("first", "session")
        val first = sessions.snapshot().inlineIdentityVersion
        sessions.initialize()
        sessions.inlineSnapshot()
        sessions.setUser("first", "session")
        assertNotEquals(first, sessions.snapshot().inlineIdentityVersion)
    }
    /** Inline placements observe the anonymous owner while composing; a concurrent change must not fail that composition. */
    @Test fun aUserChangeDuringTheCompositionThatObservesTheAnonymousOwnerDoesNotConflict() {
        val changes = listOf<Pair<String, (SessionManager) -> Unit>>(
            "setUser" to { it.setUser("second", "session") },
            "resetUser" to { runBlocking { it.resetUser() } },
            "restoreUserId" to { runBlocking { it.restoreUserId("restored") } },
        )
        for ((name, change) in changes) {
            val sessions = sessions()
            sessions.setUser("first", "session")
            sessions.initialize()
            Snapshot.sendApplyNotifications()
            val composition = Snapshot.takeMutableSnapshot()
            try {
                composition.enter { sessions.inlinePlacementVersion(); sessions.inlineSnapshot() }
                Thread { change(sessions) }.apply { start(); join() }
                assertTrue(name, composition.apply().succeeded)
            } finally { composition.dispose() }
            assertEquals(name, sessions.inlineVersion(), sessions.inlinePlacementVersion())
        }
    }
    /** A host may initialize the SDK for the first time while its screen with inline placements is composing. */
    @Test fun aFirstInitializationInsideACompositionIsVisibleToIt() = whileComposing {
        val created = sessions().also { it.initialize(Any()) }
        assertEquals(created.inlineVersion(), created.inlinePlacementVersion())
    }
    @Test fun aFirstInitializationOnAnotherThreadIsReadableWhileComposing() = whileComposing {
        lateinit var created: SessionManager
        Thread { created = sessions().also { it.initialize(Any()) } }.apply { start(); join() }
        assertEquals(created.inlineVersion(), created.inlinePlacementVersion())
    }
    private fun whileComposing(host: () -> Unit) {
        val composition = Snapshot.takeMutableSnapshot()
        try { composition.enter(host) } finally { composition.dispose() }
    }
    @Test fun restoringTheCandidateNeverRecyclesAnAnonymousVersion() {
        val sessions = sessions()
        sessions.setUser("first", "session")
        sessions.initialize()
        val anonymous = sessions.snapshot().inlineIdentityVersion
        sessions.setUser("first", "session")
        sessions.setUser("second", "session")
        assertNotEquals(anonymous, sessions.snapshot().inlineIdentityVersion)
    }
    @Test fun resetAndRestoreInvalidateEvenAnEqualStoredUid() = runBlocking {
        val sessions = sessions()
        sessions.initialize()
        sessions.getUserId()
        val old = sessions.snapshot().inlineIdentityVersion
        sessions.restoreUserId("stored")
        val restored = sessions.snapshot().inlineIdentityVersion
        assertNotEquals(old, restored)
        sessions.resetUser()
        assertNotEquals(restored, sessions.snapshot().inlineIdentityVersion)
    }
}
