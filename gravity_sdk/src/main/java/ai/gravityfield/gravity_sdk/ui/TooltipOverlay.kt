package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.LocalAppFont
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.gravity_elements.GravityElements
import ai.gravityfield.gravity_sdk.utils.*
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import ai.gravityfield.gravity_sdk.R
import android.view.*
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.foundation.Image
import coil3.compose.rememberAsyncImagePainter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import kotlin.math.*

/** A child of the anchor's decor, including dialog decors; never creates another window. */
internal class TooltipOverlay(
    private val registration: AnchorRegistration,
    private val content: CampaignContent,
    private val campaign: Campaign,
    private val current: ()->Boolean,
    private val attached: ()->Unit,
    private val visible: (Double)->Unit,
    private val removed: (Boolean)->Unit,
    private val action: (OnClickModel)->Unit,
    private val fontResId: Int? = null,
    private val hostIsCovered: () -> Boolean = { false },
    private val beforeAttachmentLost: (() -> Boolean)? = null,
): FrameLayout(registration.view!!.context), ViewTreeObserver.OnPreDrawListener {
    val selector get()=registration.selector
    val contentId get()=content.contentId
    private val config=TooltipDecisionSettings.fromJson(content.variables?.raw.orEmpty())
    private val style=content.variables?.frameUI?.container?.style
    private val radius=style?.cornerRadius?.takeIf { it.isFinite() && it>=0 } ?: 8.0
    private val color=config.arrowColor ?: style?.backgroundColor ?: Color(0xff333333)
    private val body=ComposeView(context)
    private var placement: TooltipPlacement?=null
    private var chosenSystemArea: TooltipRect?=null
    private var chosenHeightLimit=0.0
    private var anchorVisibleFraction = 0.0
    private var shown by mutableStateOf(false)
    private var displaying by mutableStateOf(false)
    private val visibilityState=TooltipVisibility()
    private val startedAt=SystemClock.elapsedRealtime()
    private val stability=TooltipStability(startedAt)
    private val hiddenTimeout=Runnable { if(!closing) updateVisibility(false) }
    private val initialDeadline=Runnable { if(!closing) { onPreDraw();invalidate() } }
    private val savedAccessibility=mutableMapOf<View,Int>()
    private val interactive=content.variables?.elements.orEmpty().any { it.onClick != null }
    private val lifecycle=TooltipLifecycle(config,SystemClock::elapsedRealtime,::removePhysically,removed)
    private var updatingFromHost=false
    private var pendingDismiss: Boolean?=null
    private var pendingReplacement=false
    private val closing get()=lifecycle.isClosed || pendingDismiss != null
    private val closeAfterHostLayout=Runnable {
        val silent=pendingDismiss
        val replacement=pendingReplacement
        pendingDismiss=null
        pendingReplacement=false
        if(silent != null) dismiss(silent,replacement=replacement)
    }
    val isClosing get()=closing
    private val deadline get()=lifecycle.deadline
    private var gestureInside=false
    private var gestureConsumed=false
    private var downX=0f
    private var downY=0f
    private var dragged=false
    private var touchWindow:Window?=null
    private var outsideGesture=false
    private var outsideDragged=false
    private var outsideX=0f
    private var outsideY=0f
    private var lifecycleOwner: androidx.lifecycle.LifecycleOwner?=null
    private val hostStopped=Runnable { if(!closing) updateVisibility(false) }
    private val focusChanged=ViewTreeObserver.OnWindowFocusChangeListener { _ ->
        // Focus itself says nothing about screen visibility (shade, split screen).
        if(!closing) invalidate()
    }
    private val lifecycleObserver=LifecycleEventObserver { _,event ->
        if(event==Lifecycle.Event.ON_DESTROY) silentlyLoseAnchor()
        if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_STOP) post(hostStopped)
        if(event==Lifecycle.Event.ON_RESUME) { removeCallbacks(hostStopped);invalidate() }
    }
    private val density=resources.displayMetrics.density.toDouble()
    private val closeTimer=Runnable {
        if(!closing && deadline>0) {
            if(SystemClock.elapsedRealtime()>=deadline) dismiss()
            else postDelayed(closeTimerTask(),max(1,deadline-SystemClock.elapsedRealtime()))
        }
    }
    private fun closeTimerTask(): Runnable = closeTimer
    init {
        clipChildren=false
        setWillNotDraw(false)
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        body.alpha=0f
        body.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        body.setContent {
            BackHandler(enabled=displaying && !closing) { dismiss() }
            val font=remember(fontResId) { fontResId?.let { FontFamily(Font(it)) } ?: FontFamily.Default }
            CompositionLocalProvider(LocalAppFont provides font) {
                Surface(
                    modifier=Modifier
                        .then(style?.size?.width?.takeIf { it.isFinite() && it > 0 }?.let { Modifier.width(it.dp) } ?: Modifier)
                        .then(style?.size?.height?.takeIf { it.isFinite() && it > 0 }?.let { Modifier.height(it.dp) } ?: Modifier)
                        .semantics {
                        dismiss(context.getString(R.string.gravity_tooltip_close)) {
                            if(displaying && !closing) this@TooltipOverlay.dismiss() else false
                        }
                    },
                    shape=RoundedCornerShape(radius.dp),
                    color=style?.backgroundColor ?: Color(0xff333333),
                    border=style?.outlineColor?.let { BorderStroke(1.dp,it) },
                    shadowElevation=8.dp,
                ) {
                    Box {
                    style?.backgroundImage?.let { image ->
                        Image(rememberAsyncImagePainter(image),contentDescription=null,modifier=Modifier.matchParentSize(),contentScale=style.backgroundFit ?: androidx.compose.ui.layout.ContentScale.Crop)
                    }
                    val p=style?.padding
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(
                        start=(p?.left ?: 12.0).dp,top=(p?.top ?: 10.0).dp,end=(p?.right ?: 12.0).dp,bottom=(p?.bottom ?: 10.0).dp,
                    ),horizontalAlignment=style?.contentAlignment?.toHorizontalAlignment() ?: androidx.compose.ui.Alignment.Start) {
                        GravityElements(content,campaign,action)
                    }
                    }
                }
            }
        }
        addView(body,LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT))
    }
    fun mount(): Boolean {
        val host=registration.view ?: return false
        val decor=host.rootView as? ViewGroup ?: return false
        if(!host.isAttachedToWindow || !current()) return false
        if(host.findViewTreeLifecycleOwner()==null || host.findViewTreeSavedStateRegistryOwner()==null ||
            host.findViewTreeOnBackPressedDispatcherOwner()==null) {
            AnchorRegistry.ended(selector,silent=true,bound=registration)
            return false
        }
        z=(0 until decor.childCount).maxOfOrNull { decor.getChildAt(it).z }?.plus(1f) ?: 1f
        decor.addView(this,ViewGroup.LayoutParams(-1,-1))
        registration.addLossListener(this) { identity -> if(identity) dismiss(true) else silentlyLoseAnchor() }
        registration.addGeometryListener(this) {
            if(shown && !closing && !updatingFromHost) {
                updatingFromHost=true
                try { onPreDraw() } finally { updatingFromHost=false }
            }
        }
        postDelayed(initialDeadline,3_000)
        return true
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
        viewTreeObserver.addOnWindowFocusChangeListener(focusChanged)
        lifecycleOwner=registration.view?.findViewTreeLifecycleOwner()
        lifecycleOwner?.lifecycle?.addObserver(lifecycleObserver)
        val dialog=lifecycleOwner as? android.app.Dialog
        var hostContext:android.content.Context?=context
        var activity:android.app.Activity?=null
        while(hostContext is android.content.ContextWrapper) {
            if(hostContext is android.app.Activity) { activity=hostContext;break }
            hostContext=hostContext.baseContext
        }
        touchWindow=dialog?.window ?: activity?.window?.takeIf { it.decorView===registration.view?.rootView }
        touchWindow?.let { TooltipTouchRouting.register(it,this,::observeWindowTouch,::consumeEscape) }
    }
    private fun observeWindowTouch(event:MotionEvent):Boolean? {
        if(!displaying || closing) return null
        val p=placement ?: return null
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            val x=event.x/density;val y=event.y/density
            outsideGesture=x<p.rect.x || x>=p.rect.right || y<p.rect.y || y>=p.rect.bottom
            outsideDragged=false;outsideX=event.x;outsideY=event.y
        }
        if(event.actionMasked==MotionEvent.ACTION_MOVE &&
            kotlin.math.hypot(event.x-outsideX,event.y-outsideY)>ViewConfiguration.get(context).scaledTouchSlop) outsideDragged=true
        val consume=outsideGesture && config.showBackdrop
        if(event.actionMasked==MotionEvent.ACTION_UP) {
            if(outsideGesture && !outsideDragged && config.dismissOnTapOutside) dismiss()
            outsideGesture=false
        }
        if(event.actionMasked==MotionEvent.ACTION_CANCEL) outsideGesture=false
        return consume
    }
    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        viewTreeObserver.removeOnWindowFocusChangeListener(focusChanged)
        super.onDetachedFromWindow()
        if(!lifecycle.isClosed) {
            val silent=pendingDismiss ?: true
            if(silent) AnchorRegistry.ended(selector,silent=true,bound=registration)
            pendingDismiss=null
            lifecycle.dismiss(silent)
        }
    }
    fun dismiss(identityInvalidation: Boolean=false,replacement:Boolean=false): Boolean {
        if(closing) {
            if(identityInvalidation && pendingDismiss != null) pendingDismiss=true
            return false
        }
        // A replacement's registration already belongs to the successor tooltip.
        if(!identityInvalidation && !replacement) AnchorRegistry.ended(selector,silent=false,bound=registration)
        if(updatingFromHost) {
            pendingDismiss=identityInvalidation
            pendingReplacement=replacement
            alpha=0f
            post(closeAfterHostLayout)
            return true
        }
        return lifecycle.dismiss(identityInvalidation)
    }
    private fun silentlyLoseAnchor() {
        if(!shown && beforeAttachmentLost?.invoke()==true) return
        AnchorRegistry.ended(selector,silent=true,bound=registration)
        dismiss(true)
    }
    private fun unplaceable() {
        if(shown) updateVisibility(false)
        else if(SystemClock.elapsedRealtime()-startedAt>=3_000) {
            AnchorRegistry.ended(selector,silent=true,bound=registration)
            dismiss(true)
        } else postInvalidateOnAnimation()
    }
    val isDisplaying get()=displaying && !closing && parent!=null
    private fun updateVisibility(eligible:Boolean):Boolean {
        when(visibilityState.update(eligible,SystemClock.elapsedRealtime())) {
            TooltipVisibility.Change.HIDE -> {
                chosenSystemArea=null
                displaying=false;alpha=0f;lifecycle.pause();removeCallbacks(closeTimer)
                body.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                restoreAccessibility()
            }
            TooltipVisibility.Change.SHOW -> {
                removeCallbacks(hiddenTimeout)
                if(shown) { displaying=true;alpha=1f;lifecycle.resume();enableAccessibility();scheduleTimer() }
            }
            TooltipVisibility.Change.CLOSE_SILENTLY -> { silentlyLoseAnchor();return false }
            else -> Unit
        }
        if(!eligible) {
            alpha=0f
            removeCallbacks(hiddenTimeout)
            postDelayed(hiddenTimeout,(10_000-(SystemClock.elapsedRealtime()-(visibilityState.hiddenAt ?: SystemClock.elapsedRealtime()))).coerceAtLeast(1))
        }
        return eligible
    }
    private fun scheduleTimer() { if(deadline>0) postDelayed(closeTimer,max(1,deadline-SystemClock.elapsedRealtime())) }
    private fun enableAccessibility() {
        body.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if(config.showBackdrop) {
            val decor=parent as? ViewGroup ?: return
            for(i in 0 until decor.childCount) decor.getChildAt(i).takeUnless { it===this }?.let {
                if(!savedAccessibility.containsKey(it)) savedAccessibility[it]=it.importantForAccessibility
                it.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            body.isFocusableInTouchMode=true;body.requestFocus()
        }
    }
    private fun restoreAccessibility() { savedAccessibility.forEach { (v,mode)->v.importantForAccessibility=mode };savedAccessibility.clear() }
    private fun animating():Boolean {
        var hostContext:android.content.Context?=registration.view?.context
        while(hostContext is android.content.ContextWrapper) {
            if(hostContext is android.app.Activity) {
                if(android.os.Build.VERSION.SDK_INT>=26 && hostContext.isActivityTransitionRunning) return true
                break
            }
            hostContext=hostContext.baseContext
        }
        var node:View?=registration.view
        while(node!=null) {
            if(node.animation?.hasEnded()==false || node.hasTransientState() || (node as? ViewGroup)?.layoutTransition?.isRunning==true) return true
            node=node.parent as? View
        }
        return false
    }
    private fun removePhysically() {
        registration.removeLossListener(this)
        registration.removeGeometryListener(this)
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner=null
        restoreAccessibility()
        touchWindow?.let { TooltipTouchRouting.unregister(it,this) };touchWindow=null
        removeCallbacks(hiddenTimeout);removeCallbacks(initialDeadline)
        removeCallbacks(closeTimer); removeCallbacks(hostStopped); removeCallbacks(closeAfterHostLayout)
        pendingDismiss=null
        pendingReplacement=false
        viewTreeObserver.removeOnPreDrawListener(this)
        viewTreeObserver.removeOnWindowFocusChangeListener(focusChanged)
        (parent as? ViewGroup)?.removeView(this)
        body.disposeComposition()
    }
    override fun onPreDraw(): Boolean {
        if(closing) return true
        if(!current()) { dismiss(true); return true }
        if(!registration.current()) { silentlyLoseAnchor();return true }
        if(lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == false || hostIsCovered()) {
            if(!shown && beforeAttachmentLost?.invoke()==true) return true
            updateVisibility(false);return true
        }
        val host=registration.view ?: run { silentlyLoseAnchor(); return true }
        if(!host.isShown) {
            if(!shown && beforeAttachmentLost?.invoke()==true) return true
            updateVisibility(false); return true
        }
        if(width<=0 || height<=0) { unplaceable();return true }
        val window=Rect(); host.getWindowVisibleDisplayFrame(window)
        val rootScreen=IntArray(2); val rootWindow=IntArray(2)
        getLocationOnScreen(rootScreen); getLocationInWindow(rootWindow)
        val dx=rootScreen[0]-rootWindow[0]; val dy=rootScreen[1]-rootWindow[1]
        val systemArea=TooltipRect((window.left-dx)/density,(window.top-dy)/density,window.width()/density,window.height()/density)
            .intersect(TooltipRect(rootWindow[0]/density,rootWindow[1]/density,width/density,height/density))
        val safe=systemArea?.let(registration::hostingVisibleArea)
        if(safe==null) {
            // No visible window area means no eligible anchor, rather than a body that cannot fit.
            if(!shown && beforeAttachmentLost?.invoke()==true) return true
            updateVisibility(false);return true
        }
        val a=registration.bounds(safe)
        if(a==null || a.width<=0 || a.height<=0) {
            if(!shown && beforeAttachmentLost?.invoke()==true) return true
            updateVisibility(false);return true
        }
        val eligible=registration.visibleFraction(safe,a)>=0.5
        if(!shown && !eligible && beforeAttachmentLost?.invoke()==true) return true
        if(!eligible) { updateVisibility(false);return true }
        if(deadline>0 && SystemClock.elapsedRealtime()>=deadline) { dismiss(); return true }
        if(!shown && !stability.ready(a,animating(),SystemClock.elapsedRealtime())) { postInvalidateOnAnimation();return true }
        var measuredHeightLimit=0.0
        fun measure(w: Double,h: Double): TooltipSize {
            measuredHeightLimit=h
            body.measure(MeasureSpec.makeMeasureSpec(max(0,(w*density).toInt()),MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(max(0,(h*density).toInt()),MeasureSpec.AT_MOST))
            return TooltipSize(body.measuredWidth/density,body.measuredHeight/density)
        }
        // Only system geometry or a D5 re-show permits a new side choice.
        // Host bars can change while scrolling; content is measured every time.
        val chosenSide=placement?.direction.takeIf { chosenSystemArea==systemArea }
        val result=TooltipDecisionGeometry.layout(a,safe,config,radius,layoutDirection==View.LAYOUT_DIRECTION_RTL,chosenSide,chosenHeightLimit,::measure)
        if(result==null || body.measuredWidth==0 || body.measuredHeight==0) { unplaceable();return true }
        if(chosenSide==null) chosenHeightLimit=measuredHeightLimit
        chosenSystemArea=systemArea
        if(!updateVisibility(true)) return true
        if(placement != result) { placement=result; invalidate() }
        val extension=config.arrowHeight
        val left=result.rect.x-rootWindow[0]/density+if(result.direction=="right") extension else 0.0
        val top=result.rect.y-rootWindow[1]/density+if(result.direction=="bottom") extension else 0.0
        val bodyLeft=(left*density).roundToInt()
        val bodyTop=(top*density).roundToInt()
        body.layout(bodyLeft,bodyTop,bodyLeft+body.measuredWidth,bodyTop+body.measuredHeight)
        if(!shown) {
            lifecycle.attach()
            shown=true;displaying=true;alpha=1f; body.alpha=1f
            removeCallbacks(initialDeadline)
            enableAccessibility()
            if(config.showBackdrop) setBackgroundColor(config.backdropColor.toArgb())
            attached()
            if(closing) return true
            body.announceForAccessibility(content.variables?.elements.orEmpty().mapNotNull { it.text }.joinToString(" "))
            scheduleTimer()
        }
        anchorVisibleFraction = registration.visibleFraction(safe, a)
        return true
    }
    override fun onMeasure(widthMeasureSpec: Int,heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),MeasureSpec.getSize(heightMeasureSpec))
    }
    override fun onLayout(changed: Boolean,l: Int,t: Int,r: Int,b: Int) = Unit
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            if(!displaying || closing) return false
            val p=placement ?: return false
            val origin=IntArray(2); getLocationInWindow(origin)
            val x=(event.x+origin[0])/density; val y=(event.y+origin[1])/density
            gestureInside=x>=p.rect.x && x<p.rect.right && y>=p.rect.y && y<p.rect.bottom
            downX=event.x;downY=event.y;dragged=false
            gestureConsumed=if(gestureInside) true else {
                // A window callback sees the rest of a passed-through gesture. Without a
                // Window (a synthetic host), retain the direct input contract.
                if(touchWindow==null && config.dismissOnTapOutside) dismiss()
                config.showBackdrop
            }
        }
        if(event.actionMasked==MotionEvent.ACTION_MOVE &&
            kotlin.math.hypot(event.x-downX,event.y-downY)>ViewConfiguration.get(context).scaledTouchSlop) dragged=true
        if(gestureInside && !closing) super.dispatchTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_UP && gestureInside && !dragged && !interactive && !closing) dismiss()
        return gestureConsumed
    }
    override fun dispatchKeyEvent(event:android.view.KeyEvent):Boolean {
        if(consumeEscape(event)) return true
        return super.dispatchKeyEvent(event)
    }
    private fun consumeEscape(event:android.view.KeyEvent):Boolean {
        if(event.keyCode!=android.view.KeyEvent.KEYCODE_ESCAPE || !displaying || closing) return false
        if(event.action==android.view.KeyEvent.ACTION_UP) dismiss()
        return true
    }
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val p=placement ?: return
        if(!displaying || closing) return
        val origin=IntArray(2); getLocationInWindow(origin)
        val tx=((p.rect.x+p.tipX)*density-origin[0]).toFloat(); val ty=((p.rect.y+p.tipY)*density-origin[1]).toFloat()
        val half=(config.arrowWidth*density/2).toFloat(); val height=(config.arrowHeight*density).toFloat()
        val path=Path().apply {
            moveTo(tx,ty)
            when(p.direction) {
                "bottom"->{ lineTo(tx-half,ty+height); lineTo(tx+half,ty+height) }
                "top"->{ lineTo(tx-half,ty-height); lineTo(tx+half,ty-height) }
                "left"->{ lineTo(tx-height,ty-half); lineTo(tx-height,ty+half) }
                else->{ lineTo(tx+height,ty-half); lineTo(tx+height,ty+half) }
            }; close()
        }
        canvas.drawPath(path,Paint(Paint.ANTI_ALIAS_FLAG).apply { color=this@TooltipOverlay.color.toArgb() })
        style?.outlineColor?.let { outline ->
            val erase=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=this@TooltipOverlay.color.toArgb();strokeWidth=(2*density).toFloat() }
            if(p.direction=="top" || p.direction=="bottom") {
                val base=ty+if(p.direction=="top") -height else height
                canvas.drawLine(tx-half,base,tx+half,base,erase)
            } else {
                val base=tx+if(p.direction=="left") -height else height
                canvas.drawLine(base,ty-half,base,ty+half,erase)
            }
            val sides=Path().apply {
                when(p.direction) {
                    "bottom"->{ moveTo(tx-half,ty+height);lineTo(tx,ty);lineTo(tx+half,ty+height) }
                    "top"->{ moveTo(tx-half,ty-height);lineTo(tx,ty);lineTo(tx+half,ty-height) }
                    "left"->{ moveTo(tx-height,ty-half);lineTo(tx,ty);lineTo(tx-height,ty+half) }
                    else->{ moveTo(tx+height,ty-half);lineTo(tx,ty);lineTo(tx+height,ty+half) }
                }
            }
            canvas.drawPath(sides,Paint(Paint.ANTI_ALIAS_FLAG).apply { color=outline.toArgb(); this.style=Paint.Style.STROKE; strokeWidth=density.toFloat() })
        }
        if (current() && registration.current() &&
            lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false) {
            visible(anchorVisibleFraction)
        }
    }
}
