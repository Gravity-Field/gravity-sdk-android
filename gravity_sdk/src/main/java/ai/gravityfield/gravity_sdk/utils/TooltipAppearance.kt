package ai.gravityfield.gravity_sdk.utils

/** Attachment owns impression; visible requires evidence of a rendered frame. */
internal class TooltipAppearance(
    private val session: ModalImpressionSession,
    private val onImpression: () -> Unit,
    private val visibilityPolicy: VisibilityPolicy = DEFAULT_VISIBILITY_POLICY,
) {
    enum class VisibilityPolicy { ATTACHED_FRAME }
    companion object {
        // Owner decision M7-1(a): use the same first-frame rule as other delivery formats.
        val DEFAULT_VISIBILITY_POLICY = VisibilityPolicy.ATTACHED_FRAME
    }
    private var attached = false
    fun attach(): Boolean {
        if (attached) return false
        attached = true
        onImpression()
        return true
    }
    fun sample(frameDrawn: Boolean) {
        if (!attached || !frameDrawn) return
        when (visibilityPolicy) {
            VisibilityPolicy.ATTACHED_FRAME -> session.contentFrame(true)
        }
    }
}
