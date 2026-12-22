package ai.gravityfield.gravity_sdk.session

import ai.gravityfield.gravity_sdk.models.User
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Called under SessionManager's lock; request/in-app ownership remains independent. */
internal class InlineIdentity {
    private var sequence = 0L
    var version = 0L
        private set
    // Rendering follows confirmed owners, while version also protects the temporary anonymous bridge.
    // A flow, not a Compose state: the owner may be created and changed inside a running composition
    // or on another thread during it, which a snapshot state answers with a crash or an old value.
    private val placement = MutableStateFlow(0L)
    val placementVersion: StateFlow<Long> get() = placement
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
    /** A new session of the same user keeps the loaded content. */
    fun setUser(previous: User?, user: User) {
        val owner = candidate ?: previous?.let { Candidate(it, version) }
        version = owner?.takeIf { it.user.custom == user.custom }?.version ?: ++sequence
        candidate = null
        placement.value = version
    }
    fun sealAnonymous() {
        candidate = null
        placement.value = version
    }
    fun invalidate() {
        candidate = null
        version = ++sequence
        placement.value = version
    }
}
