package ai.gravityfield.gravity_sdk.utils

import java.util.concurrent.atomic.AtomicBoolean

/** One opening, shared by its first-frame detector, explicit dismissal and all OPEN_STEPs. */
internal class ModalImpressionSession(private val enqueueImpression: () -> Boolean) {
    var registeredInAppHost = false
    // Transition ownership is accessed on Main, independently of first-frame synchronization.
    var transitionSequence = 0L
    var transitionJob: kotlinx.coroutines.Job? = null
    var formSession: ai.gravityfield.gravity_sdk.forms.FormSession? = null
    var formIdentity: ai.gravityfield.gravity_sdk.session.SessionManager.Request? = null
    var formOriginalContentId: String? = null
    var formPageContext = ai.gravityfield.gravity_sdk.models.PageContext(ai.gravityfield.gravity_sdk.models.ContextType.OTHER,emptyList(),"")
    private val fired = AtomicBoolean(false)
    private var appeared = false
    private var attachments = 0
    private var abandoned = false
    private var enqueueInFlight = false
    private var pendingAbandon: (() -> Unit)? = null

    /** Public owner invalidation cancels both queued frame detection and close fallback. */
    @Synchronized fun invalidate() { abandoned = true }

    @Synchronized fun attach() { attachments++; pendingAbandon = null }
    fun detach(abandon: () -> Unit) {
        val shouldAbandon = synchronized(this) {
            attachments--
            if (attachments == 0 && enqueueInFlight) pendingAbandon = abandon
            (attachments == 0 && !hasFired).also { if (it) abandoned = true }
        }
        if (shouldAbandon) abandon()
    }

    @Synchronized fun frameDrawn(active: Boolean) {
        if (active && !abandoned) appeared = true
    }
    val hasAppeared: Boolean get() = synchronized(this) { appeared }
    val hasFired: Boolean get() = fired.get()
    val isAbandoned: Boolean get() = synchronized(this) { abandoned }

    /** Keep appeared windows across backgrounding, even if WRIMP could not be queued. */
    fun background(closeUnconfirmed: () -> Unit) {
        val shouldClose = synchronized(this) {
            if (hasFired || appeared || abandoned) false
            else { abandoned = true; true }
        }
        if (shouldClose) closeUnconfirmed()
    }

    fun contentFrame(active: Boolean) {
        val shouldFire = synchronized(this) {
            if (!active || abandoned) false
            else { appeared = true; fired.compareAndSet(false, true).also { if (it) enqueueInFlight = true } }
        }
        if (shouldFire) fire()
    }

    fun explicitClose() {
        val shouldFire = synchronized(this) {
            (appeared && !abandoned && fired.compareAndSet(false, true)).also { if (it) enqueueInFlight = true }
        }
        if (shouldFire) fire()
    }

    // Never invoke SDK callbacks while holding this monitor: they may acquire the presentation gate.
    private fun fire() {
        // Acceptance stages memory protection; the SDK persists asynchronously before sending.
        val accepted = enqueueImpression()
        val abandon = synchronized(this) {
            enqueueInFlight = false
            if (!accepted) fired.set(false)
            val callback = pendingAbandon.takeIf { !accepted && attachments == 0 }
            if (callback != null) abandoned = true
            pendingAbandon = null
            callback
        }
        abandon?.invoke()
    }
}
