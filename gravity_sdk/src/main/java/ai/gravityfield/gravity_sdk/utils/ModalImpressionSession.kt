package ai.gravityfield.gravity_sdk.utils

import java.util.concurrent.atomic.AtomicBoolean

/** One opening, shared by its first-frame detector, explicit dismissal and all OPEN_STEPs. */
internal class ModalImpressionSession(private val enqueueImpression: () -> Boolean) {
    var registeredInAppHost = false
    var formSession: ai.gravityfield.gravity_sdk.forms.FormSession? = null
    var formIdentity: ai.gravityfield.gravity_sdk.session.SessionManager.Request? = null
    var formOriginalContentId: String? = null
    var formPageContext = ai.gravityfield.gravity_sdk.models.PageContext(ai.gravityfield.gravity_sdk.models.ContextType.OTHER,emptyList(),"")
    private val fired = AtomicBoolean(false)
    private var appeared = false
    private var attachments = 0
    private var abandoned = false

    /** Public owner invalidation cancels both queued frame detection and close fallback. */
    @Synchronized fun invalidate() { abandoned = true }

    @Synchronized fun attach() { attachments++ }
    @Synchronized fun detach(abandon: () -> Unit) {
        attachments--
        if (attachments == 0 && !hasFired) {
            abandoned = true
            abandon()
        }
    }

    @Synchronized fun frameDrawn(active: Boolean) {
        if (active && !abandoned) appeared = true
    }
    val hasAppeared: Boolean get() = synchronized(this) { appeared }
    val hasFired: Boolean get() = fired.get()
    val isAbandoned: Boolean get() = synchronized(this) { abandoned }

    /** Keep appeared windows across backgrounding, even if WRIMP could not be queued. */
    @Synchronized fun background(closeUnconfirmed: () -> Unit) {
        if (hasFired || appeared || abandoned) return
        abandoned = true
        closeUnconfirmed()
    }

    @Synchronized fun contentFrame(active: Boolean) {
        if (!active || abandoned) return
        appeared = true
        fire()
    }

    @Synchronized fun explicitClose() {
        if (appeared && !abandoned) fire()
    }

    private fun fire() {
        if (!fired.compareAndSet(false, true)) return
        // Acceptance stages memory protection; the SDK persists asynchronously before sending.
        if (!enqueueImpression()) fired.set(false)
    }
}
