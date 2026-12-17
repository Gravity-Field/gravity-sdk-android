package ai.gravityfield.gravity_sdk.session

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
    @Test fun differentUsersAndSessionsDoNotResurrectEarlierOwnership() {
        val sessions = sessions()
        sessions.setUser("first", "session")
        val first = sessions.snapshot().inlineIdentityVersion
        sessions.setUser("second", "session")
        sessions.setUser("first", "session")
        assertNotEquals(first, sessions.snapshot().inlineIdentityVersion)
        val restored = sessions.snapshot().inlineIdentityVersion
        sessions.setUser("first", "different-session")
        assertNotEquals(restored, sessions.snapshot().inlineIdentityVersion)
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
