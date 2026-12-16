package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.R
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.utils.TooltipRect
import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** Wrap host content without changing its actions or accessibility. Call [onReady] after loading it. */
class GravityAnchorView @JvmOverloads constructor(context: Context,attrs: AttributeSet?=null,defStyleAttr: Int=0): FrameLayout(context,attrs,defStyleAttr) {
    private var registration: AnchorRegistration?=null
    private var pageContext: PageContext?=null
    var selector: String=""
        set(value) {
            if(field==value) return
            registration?.let(AnchorRegistry::unregister)
            registration=null
            field=value
            if(isAttachedToWindow) mount()
        }
    init {
        context.obtainStyledAttributes(attrs,R.styleable.GravityAnchorView,defStyleAttr,0).also {
            selector=it.getString(R.styleable.GravityAnchorView_selector) ?: ""
            it.recycle()
        }
    }
    fun init(pageContext: PageContext?=null) { this.pageContext=pageContext; registration?.pageContext=pageContext }
    fun onReady() { registration?.onReady() }
    private fun mount() {
        val token=registration ?: AnchorRegistration(selector,this) { target ->
            val visible=android.graphics.Rect()
            val globalOrigin=android.graphics.Point()
            if (!target.getGlobalVisibleRect(visible,globalOrigin)) null else {
                val p=IntArray(2); target.getLocationInWindow(p)
                val d=target.resources.displayMetrics.density.toDouble()
                TooltipRect((visible.left+p[0]-globalOrigin.x)/d,(visible.top+p[1]-globalOrigin.y)/d,visible.width()/d,visible.height()/d)
            }
        }.also { token ->
            token.fullBounds = {
                val target = token.view
                target?.let {
                    val point = IntArray(2); it.getLocationInWindow(point)
                    val density = it.resources.displayMetrics.density.toDouble()
                    TooltipRect(point[0] / density, point[1] / density, it.width / density, it.height / density)
                }
            }
            registration=token
        }
        token.pageContext=pageContext
        AnchorRegistry.register(token)
        token.schedule()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); mount() }
    override fun onDetachedFromWindow() { registration?.let(AnchorRegistry::unregister); super.onDetachedFromWindow() }
}
