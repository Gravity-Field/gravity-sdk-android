package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.TooltipSettings

/** One tooltip owns attachment, its elapsed-time deadline, input decisions and physical removal. */
internal class TooltipLifecycle(
    private val config: TooltipSettings,
    private val now: () -> Long,
    private val remove: () -> Unit,
    private val closed: (report: Boolean) -> Unit,
) {
    var hasAttached: Boolean = false
        private set
    var isClosed: Boolean = false
        private set
    var deadline: Long = 0
        private set
    private var remaining: Long? = null

    @Synchronized
    fun pause() {
        if(deadline>0 && !isClosed) { remaining=(deadline-now()).coerceAtLeast(0);deadline=0 }
    }

    @Synchronized
    fun resume() {
        remaining?.let { deadline=now()+it;remaining=null }
    }

    /** A deadline belongs to the first real attachment and never restarts on layout or resume. */
    @Synchronized
    fun attach(): Boolean {
        if (hasAttached || isClosed) return false
        hasAttached = true
        val seconds = config.autoDismissSeconds
        if (seconds.isFinite() && seconds > 0) {
            val duration = (seconds * 1000).coerceAtMost(Long.MAX_VALUE.toDouble())
                .toLong().coerceAtLeast(1)
            val start = now()
            deadline = if (start > Long.MAX_VALUE - duration) Long.MAX_VALUE else start + duration
        }
        return true
    }

    /** Mark ownership closed before external removal or tracking callbacks can reenter. */
    @Synchronized
    fun dismiss(silent: Boolean = false): Boolean {
        if (isClosed) return false
        isClosed = true
        val report = hasAttached && !silent
        try {
            remove()
        } finally {
            closed(report)
        }
        return true
    }

    /** Legacy shared-fixture input only; live overlays dismiss on completed taps via window routing. */
    @Synchronized
    fun pointerDown(inside: Boolean): Boolean {
        if (!hasAttached || isClosed) return false
        if (inside) return true
        if (config.dismissOnTapOutside) dismiss()
        return config.showBackdrop
    }

    /** Legacy shared-fixture input only; live BackHandler uses displayed visibility, without a backdrop requirement. */
    @Synchronized
    fun back(): Boolean {
        if (!hasAttached || isClosed || !config.showBackdrop) return false
        dismiss()
        return true
    }

    @Synchronized
    fun checkDeadline(): Boolean =
        if (hasAttached && !isClosed && deadline > 0 && now() >= deadline) dismiss() else false
}
