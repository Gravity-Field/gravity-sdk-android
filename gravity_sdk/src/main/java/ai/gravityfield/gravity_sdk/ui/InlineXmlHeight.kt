package ai.gravityfield.gravity_sdk.ui

import android.util.TypedValue
import android.view.View

/** Keep the host's layout height separate from heights applied by SDK results. */
internal class InlineXmlHeight {
    private var hostHeight: Int? = null
    private var appliedHeight: Int? = null

    fun update(view: View, contentHeight: Double?) {
        view.post {
            val params = view.layoutParams ?: return@post
            if (hostHeight == null || params.height != appliedHeight) hostHeight = params.height
            val height = contentHeight?.let {
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, it.toFloat(), view.resources.displayMetrics).toInt()
            } ?: hostHeight ?: params.height
            appliedHeight = height
            view.layoutParams = params.apply { this.height = height }
        }
    }
}
