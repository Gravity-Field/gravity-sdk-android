package ai.gravityfield.gravity_sdk.session

import ai.gravityfield.gravity_sdk.models.User

/** Called under SessionManager's lock; request/in-app ownership remains independent. */
internal class InlineIdentity {
    private var sequence = 0L
    var version = 0L
        private set
    private data class Candidate(val user: User, val version: Long)
    private var candidate: Candidate? = null
    private var configuration: Any? = null

    fun initialize(previous: User?, configuration: Any?) {
        if (this.configuration !== configuration) {
            this.configuration = configuration
            invalidate()
        }
        if (candidate == null && previous != null) {
            candidate = Candidate(previous, version)
            version = ++sequence // The temporary anonymous owner cannot use custom-user content.
        }
    }
    fun setUser(user: User) {
        version = candidate?.takeIf { it.user == user }?.version ?: ++sequence
        candidate = null
    }
    fun sealAnonymous() { candidate = null }
    fun invalidate() {
        candidate = null
        version = ++sequence
    }
}
