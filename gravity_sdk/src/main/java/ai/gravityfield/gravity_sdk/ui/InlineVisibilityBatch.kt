package ai.gravityfield.gravity_sdk.ui

import android.os.Handler
import android.os.Looper

/** Flutter visibility_detector defaults: sample latest geometry in shared 500 ms batches. */
internal object InlineVisibilityBatch {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val pending = linkedMapOf<Any, () -> Unit>()
    private val flush = Runnable {
        val callbacks = pending.values.toList()
        pending.clear()
        callbacks.forEach { it() }
    }

    fun schedule(token: Any, probe: () -> Unit) {
        val start = pending.isEmpty()
        pending[token] = probe
        if (start) handler.postDelayed(flush, 500)
    }

    fun forget(token: Any) {
        pending.remove(token)
        if (pending.isEmpty()) handler.removeCallbacks(flush)
    }
}
