package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.utils.TooltipRect
import android.view.View
import androidx.core.view.doOnPreDraw
import androidx.core.view.OneShotPreDrawListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.*
import java.lang.ref.WeakReference

/** Tokens, rather than selectors alone, own every asynchronous anchor operation. */
internal class AnchorRegistration(val selector: String, view: View, val measure: (View) -> TooltipRect?) {
    private val target=WeakReference(view)
    val view get()=target.get()
    var returnedToScreen=false
    private var owner:androidx.lifecycle.LifecycleOwner?=null
    private val watch=android.view.ViewTreeObserver.OnPreDrawListener { AnchorRegistry.refresh(selector);true }
    private var watching=false
    private val focusWatch=android.view.ViewTreeObserver.OnWindowFocusChangeListener { _ ->
        // A host dialog may have appeared or disappeared; focus is not a D8 return.
        AnchorRegistry.refresh(selector)
    }
    private val observer=LifecycleEventObserver { _,event ->
        if(event==Lifecycle.Event.ON_RESUME) { returnedToScreen=true;AnchorRegistry.refresh(selector) }
    }
    fun observeHost() {
        if(!watching) {
            view?.viewTreeObserver?.addOnPreDrawListener(watch)
            view?.viewTreeObserver?.addOnWindowFocusChangeListener(focusWatch)
            watching=true
        }
        val next=view?.findViewTreeLifecycleOwner()
        if(owner!==next) { owner?.lifecycle?.removeObserver(observer);owner=next;next?.lifecycle?.addObserver(observer) }
    }
    fun stopObserving() {
        view?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(watch);watching=false
        view?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusWatch)
        owner?.lifecycle?.removeObserver(observer);owner=null
    }
    fun eligible():Boolean {
        val host=view ?: return false
        if(!mounted || !host.isAttachedToWindow || !host.isShown || hostDialogCoversAnchor() || !AnchorRegistry.isScreenCurrent(this) || owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)==false) return false
        val rect=android.graphics.Rect();host.getWindowVisibleDisplayFrame(rect)
        val screen=IntArray(2);val window=IntArray(2)
        host.rootView.getLocationOnScreen(screen);host.rootView.getLocationInWindow(window)
        val d=host.resources.displayMetrics.density.toDouble()
        val safe=TooltipRect((rect.left-screen[0]+window[0])/d,(rect.top-screen[1]+window[1])/d,rect.width()/d,rect.height()/d)
        return visibleFraction(safe)>=0.5
    }
    fun bounds(visibleArea:TooltipRect?=null): TooltipRect? = view?.let(measure)?.let { rect -> (visibleArea ?: hostingVisibleArea(rect))?.intersect(rect) }
    /** Only application dialog windows cover the host; system focus changes do not. */
    fun hostDialogCoversAnchor():Boolean {
        val host=view ?: return false
        val roots=if(android.os.Build.VERSION.SDK_INT>=29) android.view.inspector.WindowInspector.getGlobalWindowViews()
        else try {
            val type=Class.forName("android.view.WindowManagerGlobal")
            val manager=type.getDeclaredMethod("getInstance").invoke(null)
            @Suppress("UNCHECKED_CAST")
            (type.getDeclaredField("mViews").apply { isAccessible=true }.get(manager) as List<View>).toList()
        } catch(_:ReflectiveOperationException) { emptyList() }
        fun activity(context:android.content.Context):android.app.Activity? {
            var current=context
            while(current is android.content.ContextWrapper) {
                if(current is android.app.Activity) return current
                current=current.baseContext
            }
            return null
        }
        val hostActivity=activity(host.context)
        val hostToken=(host.rootView.layoutParams as? android.view.WindowManager.LayoutParams)?.token
        val hostIndex=roots.indexOf(host.rootView)
        return roots.withIndex().any { (index,root) ->
            val params=root.layoutParams as? android.view.WindowManager.LayoutParams
            index>hostIndex && root!==host.rootView && root.isShown && root.isAttachedToWindow &&
                (hostActivity!=null && activity(root.context)===hostActivity || hostToken!=null && params?.token==hostToken ||
                    root.applicationWindowToken==host.applicationWindowToken) &&
                (params?.type==android.view.WindowManager.LayoutParams.TYPE_APPLICATION ||
                    params?.type==android.view.WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG)
        }
    }
    companion object {
        private val barKinds=java.util.concurrent.ConcurrentHashMap<Class<*>,Int>()
        private fun barKind(type:Class<*>):Int=barKinds.getOrPut(type) {
            var current:Class<*>?=type
            var kind=0
            while(current!=null && kind==0) {
                kind=when(current.name) {
                    "android.widget.Toolbar","androidx.appcompat.widget.Toolbar","com.android.internal.widget.ActionBarContainer","androidx.appcompat.widget.ActionBarContainer" -> 1
                    "com.google.android.material.navigation.NavigationBarView" -> 2
                    else -> 0
                }
                current=current.superclass
            }
            kind
        }
    }
    fun hostingVisibleArea(area:TooltipRect):TooltipRect? {
        val host=view ?: return null
        var result:TooltipRect?=area
        val density=host.resources.displayMetrics.density.toDouble()
        fun contains(parent:View,child:View):Boolean {
            var current:View?=child
            while(current!=null) { if(current===parent) return true;current=current.parent as? View }
            return false
        }
        fun visit(node:View) {
            val kind=barKind(node.javaClass)
            val top=kind==1
            val bottom=kind==2
            if((top || bottom) && node.isShown && !contains(node,host) && !contains(host,node)) {
                val bounds=android.graphics.Rect()
                if(node.getGlobalVisibleRect(bounds)) {
                    val screen=IntArray(2);val window=IntArray(2)
                    node.rootView.getLocationOnScreen(screen);node.rootView.getLocationInWindow(window)
                    val b=TooltipRect((bounds.left-screen[0]+window[0])/density,(bounds.top-screen[1]+window[1])/density,bounds.width()/density,bounds.height()/density)
                    result=result?.let { r ->
                        if(b.x<r.x+r.width && b.x+b.width>r.x && b.y<r.y+r.height && b.y+b.height>r.y) {
                            if(top) r.intersect(TooltipRect(r.x,b.y+b.height,r.width,kotlin.math.max(0.0,r.y+r.height-b.y-b.height)))
                            else r.intersect(TooltipRect(r.x,r.y,r.width,kotlin.math.max(0.0,b.y-r.y)))
                        } else r
                    }
                }
            }
            if(node is android.view.ViewGroup) for(i in 0 until node.childCount) visit(node.getChildAt(i))
        }
        visit(host.rootView)
        return result
    }
    var fullBounds: (() -> TooltipRect?)? = null
    fun visibleFraction(safe: TooltipRect, measured: TooltipRect? = bounds()): Double {
        val full = fullBounds?.invoke() ?: measured ?: return 0.0
        val visible = measured?.intersect(safe) ?: return 0.0
        val area = full.width * full.height
        return if (area > 0 && area.isFinite()) (visible.width * visible.height / area).coerceIn(0.0, 1.0) else 0.0
    }
    var pageContext: PageContext?=null
    var ready=false
    var requested=false
    var userClosed=false
    var endedSilently=false
    var candidateOnly=false
    var awaitingIdentityReturn=false
    var everRegistered=false
    var pending=false
    var skippedByLock=false
    var deferredExplicit=false
    var deferredPageContext:PageContext?=null
    var requestedIdentity: ai.gravityfield.gravity_sdk.session.SessionManager.Request?=null
    var requestedSdk: WeakReference<GravitySDK>?=null
    fun validateReadyOwner() {
        val sdk=if (GravitySDK.isInitialized) GravitySDK.instance else return
        if(requestedSdk != null && requestedSdk?.get() !== sdk) requested=false
        requestedIdentity?.let { sdk.withCurrentUser(it,stale={ requested=false },update={}) }
    }
    var version=0L
        private set
    private var layoutReady: OneShotPreDrawListener?=null
    private var readinessJob: Job?=null
    fun fetching()=pending || readinessJob?.isActive==true
    fun cancelReadiness(cancelFetch: Boolean=true) {
        if(layoutReady != null || readinessJob?.isActive == true) requested=false
        layoutReady?.removeListener()
        layoutReady=null
        if(cancelFetch || !pending) { readinessJob?.cancel(); readinessJob=null }
    }
    var mounted=true
    var onLost: ((Boolean)->Unit)?=null
    private val lossListeners=mutableMapOf<Any,(Boolean)->Unit>()
    private val geometryListeners=mutableMapOf<Any,()->Unit>()
    fun addGeometryListener(owner: Any, listener: ()->Unit) { geometryListeners[owner]=listener }
    fun removeGeometryListener(owner: Any) { geometryListeners.remove(owner) }
    fun geometryChanged() { if(current()) { geometryListeners.values.toList().forEach { it() };AnchorRegistry.refresh(selector) } }
    fun addLossListener(owner: Any,listener: (Boolean)->Unit) { lossListeners[owner]=listener }
    fun removeLossListener(owner: Any) { lossListeners.remove(owner) }
    fun lose(identity: Boolean) { lossListeners.values.toList().forEach { it(identity) }; onLost?.invoke(identity) }
    fun current()=mounted && AnchorRegistry.contains(this) && view?.isAttachedToWindow==true
    fun onReady() {
        if(!current()) return
        if(skippedByLock) { ready=true;AnchorRegistry.refresh(selector);return }
        ready=true
        schedule()
    }
    fun schedule() {
        val host=view ?: return
        if(!ready || requested || pending || layoutReady != null || readinessJob?.isActive == true || !current()) return
        if(!AnchorRegistry.claimReady(this)) return
        requested=true
        layoutReady=host.doOnPreDraw {
            layoutReady=null
            if(current()) {
                val job=CoroutineScope(Dispatchers.Main).launch {
                    val sdk=GravitySDK.awaitInitializedInstance()
                    if(current()) sdk.launchAnchor(this@AnchorRegistration)
                }
                readinessJob=job
                job.invokeOnCompletion {
                    if(readinessJob === job) readinessJob=null
                    if(skippedByLock) view?.post { AnchorRegistry.refresh(selector) }
                }
            }
        }
        host.invalidate()
    }
    fun identityChanged(instanceChanged: Boolean=false) {
        val wasPresenting=!instanceChanged && lossListeners.keys.any { it is TooltipOverlay }
        userClosed=false
        endedSilently=false
        candidateOnly=false
        awaitingIdentityReturn=false
        skippedByLock=false;deferredExplicit=false;deferredPageContext=null
        if(instanceChanged) {
            version++
            cancelReadiness()
        }
        lose(true)
        requested=false
        if(wasPresenting) {
            // The old presentation is removed silently; readiness alone must not
            // issue a new-identity request until a real D8 screen return.
            returnedToScreen=false
            endedSilently=true
            awaitingIdentityReturn=true
            return
        }
        if(!pending) schedule()
    }
}
internal object AnchorRegistry {
    private val entries=mutableMapOf<String,MutableList<WeakReference<AnchorRegistration>>>()
    private val requested=mutableMapOf<String,WeakReference<AnchorRegistration>>()
    private val ended=mutableMapOf<String,Boolean>()
    private val inFlight=mutableMapOf<Any,WeakReference<AnchorRegistration>>()
    @Synchronized fun beginRequest(id:Any,token:AnchorRegistration?) { if(token!=null) inFlight[id]=WeakReference(token) }
    @Synchronized fun endRequest(id:Any) { inFlight.remove(id) }
    private val deliveryWaiters=mutableMapOf<Any,Pair<String,()->Unit>>()
    @Synchronized fun watchDelivery(owner:Any,selector:String,changed:()->Unit) { deliveryWaiters[owner]=selector to changed }
    @Synchronized fun stopWatchingDelivery(owner:Any) { deliveryWaiters.remove(owner) }
    private var screenLocation:String?=null
    @Synchronized fun isScreenCurrent(token:AnchorRegistration)=screenLocation==null || token.pageContext?.location?.let { it==screenLocation }!=false
    fun screenChanged(location:String) = onMain {
        val returning=synchronized(this) {
            val tokens=entries.values.flatten().mapNotNull { it.get() }
            val was=tokens.associateWith { isScreenCurrent(it) }
            screenLocation=location
            tokens.filter { was[it]==false && isScreenCurrent(it) }.onEach { it.returnedToScreen=true }
        }
        returning.forEach { refresh(it.selector) }
        synchronized(this) { entries.values.flatten().mapNotNull { it.get()?.view } }.forEach { it.invalidate() }
    }
    @Synchronized
    fun get(selector: String):AnchorRegistration? {
        val tokens=entries[selector].orEmpty().mapNotNull { it.get() }.filter { it.mounted && !it.userClosed && it.view?.isAttachedToWindow==true }
        return tokens.firstOrNull { it.eligible() } ?: tokens.firstOrNull()
    }
    @Synchronized fun contains(token:AnchorRegistration)=entries[token.selector].orEmpty().any { it.get()===token }
    @Synchronized fun bindingFor(requester:AnchorRegistration):AnchorRegistration? =
        requester.takeIf { !it.userClosed && it.eligible() }
            ?: get(requester.selector)?.takeIf { it.eligible() }
    @Synchronized fun bound(token:AnchorRegistration) {
        requested[token.selector]=WeakReference(token)
        ended.remove(token.selector)
        token.requested=true
        token.ready=true
        token.endedSilently=false
    }
    @Synchronized fun requestFinished(token:AnchorRegistration,ownsTooltip:Boolean) {
        if(!ownsTooltip && requested[token.selector]?.get()===token && !ended.containsKey(token.selector)) requested.remove(token.selector)
    }
    @Synchronized fun claimReady(token:AnchorRegistration):Boolean {
        if(token.skippedByLock || token.userClosed || token.candidateOnly) return false
        if(token.awaitingIdentityReturn && (!token.returnedToScreen || !token.eligible())) return false
        if(ended[token.selector]==false && requested[token.selector]?.get()!==token) {
            requested.remove(token.selector);ended.remove(token.selector)
        }
        if(!contains(token) || requested.containsKey(token.selector) || ended[token.selector]==false) return false
        if(ended[token.selector]==true && (!token.returnedToScreen || !token.eligible())) return false
        requested[token.selector]=WeakReference(token)
        token.awaitingIdentityReturn=false
        ended.remove(token.selector);token.returnedToScreen=false;token.endedSilently=false
        return true
    }
    @Synchronized fun ended(selector:String,silent:Boolean,bound:AnchorRegistration?=null) {
        (bound ?: requested[selector]?.get() ?: get(selector))?.let {
            it.endedSilently=silent
            if(!silent) it.userClosed=true
        }
        ended[selector]=silent
        if(silent) entries[selector].orEmpty().mapNotNull { it.get() }.forEach { it.returnedToScreen=false }
    }
    @Synchronized fun refresh(selector:String) {
        deliveryWaiters.values.filter { it.first==selector }.map { it.second }.forEach { it() }
        val waiting=entries[selector].orEmpty().mapNotNull { it.get() }.firstOrNull { it.skippedByLock }
        if(waiting!=null) {
            if(!GravitySDK.isInitialized || GravitySDK.instance.presentationLocked) return
            val selected=waiting.takeIf { !it.candidateOnly && it.eligible() }
                ?: entries[selector].orEmpty().mapNotNull { it.get() }.firstOrNull { !it.candidateOnly && it.eligible() }
            if(selected?.eligible()!=true || selected.fetching()) return
            val explicit=waiting.deferredExplicit
            val page=waiting.deferredPageContext
            entries[selector].orEmpty().mapNotNull { it.get() }.forEach {
                it.skippedByLock=false;it.deferredExplicit=false;it.deferredPageContext=null
            }
            selected.ready=true;selected.requested=false
            selected.endedSilently=false
            selected.deferredExplicit=explicit;selected.deferredPageContext=page
            requested.remove(selector);ended.remove(selector)
        }
        val returning=entries[selector].orEmpty().mapNotNull { it.get() }.firstOrNull {
            (it.endedSilently || ended[selector]==true) && it.returnedToScreen && it.eligible()
        }
        if(returning!=null && (!requested.containsKey(selector) || ended.containsKey(selector))) {
            requested.remove(selector);ended.remove(selector)
            returning.requested=false;returning.endedSilently=false;returning.candidateOnly=false
            returning.schedule()
            return
        }
        if(ended.containsKey(selector)) return
        if(ended[selector]!=true && (requested.containsKey(selector) || entries[selector].orEmpty().none { it.get()?.let { token->token.ready && !token.requested }==true })) return
        val selected=entries[selector].orEmpty().mapNotNull { it.get() }
            .firstOrNull { it.ready && !it.requested && !it.userClosed && !it.candidateOnly && it.current() &&
                (!it.awaitingIdentityReturn || it.returnedToScreen && it.eligible()) } ?: return
        selected.schedule()
    }
    fun presentationUnlocked()=onMain {
        synchronized(this) { entries.keys.toList() }.forEach(::refresh)
    }
    @Synchronized
    fun register(token: AnchorRegistration) {
        token.validateReadyOwner()
        if(!token.everRegistered) {
            token.everRegistered=true
            val owner=requested[token.selector]?.get()
            token.candidateOnly=(owner!=null && owner!==token && owner.current() && !ended.containsKey(token.selector)) ||
                inFlight.values.any { it.get()?.let { active -> active!==token && active.current() && active.selector==token.selector }==true }
        }
        token.mounted=true
        val list=entries.getOrPut(token.selector) { mutableListOf() }
        list.removeAll { it.get()==null }
        if(list.none { it.get()===token }) { list+=WeakReference(token);token.returnedToScreen=true }
        token.observeHost()
        refresh(token.selector)
    }
    @Synchronized
    fun unregister(token: AnchorRegistration) {
        token.cancelReadiness(cancelFetch=false)
        token.mounted=false
        token.lose(false)
        if(requested[token.selector]?.get()===token && ended[token.selector]!=false) {
            ended[token.selector]=true;token.endedSilently=true;token.returnedToScreen=false
        }
        token.stopObserving()
        entries[token.selector]?.removeAll { it.get()==null || it.get()===token }
        if(entries[token.selector].isNullOrEmpty()) entries.remove(token.selector)
        if(requested[token.selector]?.get()===token) {
            requested.remove(token.selector)
            if(ended[token.selector]==false) ended.remove(token.selector)
        }
        refresh(token.selector)
    }
    fun identityChanged() = invalidate(instanceChanged=false)
    fun instanceChanged() = invalidate(instanceChanged=true)
    private fun invalidate(instanceChanged: Boolean) {
        val tokens=synchronized(this) { requested.clear();ended.clear();inFlight.clear();screenLocation=null;entries.values.flatten().mapNotNull { it.get() } }
        onMain {
            synchronized(this) { deliveryWaiters.values.map { it.second } }.forEach { it() }
            tokens.forEach { it.identityChanged(instanceChanged) }
        }
    }
    fun dispose() {
        val tokens=synchronized(this) { entries.values.flatten().mapNotNull { it.get() }.also { entries.clear();requested.clear();ended.clear();inFlight.clear();screenLocation=null } }
        onMain {
            synchronized(this) { deliveryWaiters.values.map { it.second } }.forEach { it() }
            tokens.forEach { it.cancelReadiness(); it.stopObserving();it.lose(true) }
        }
    }
    private fun onMain(action: ()->Unit) {
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()) action()
        else android.os.Handler(android.os.Looper.getMainLooper()).post(action)
    }
}
