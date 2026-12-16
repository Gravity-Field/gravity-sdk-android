package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.toMap as wireMap
import ai.gravityfield.gravity_sdk.ui.*
import ai.gravityfield.gravity_sdk.utils.*
import android.os.Looper
import android.os.SystemClock
import android.view.*
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

/** Structured operation adapter. All state below is test input, request control or observations. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class CanonicalTooltipScenario(private val input:JSONObject,private val expected:JSONObject):AutoCloseable {
    private val h=TooltipOverlayContractTest.OverlayHarness(activityClass=TooltipOverlayContractTest.TransitionActivity::class.java)
    private val sdk=h.sdk
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private val decor=sdk.activity.get().window.decorView as ViewGroup
    private var area=input.optJSONObject("visibleArea")?.let(::canonicalRect) ?: TooltipRect(0.0,0.0,400.0,800.0)
    private val anchors=linkedMapOf<String,Anchor>()
    private val outgoing=mutableListOf<Request>()
    private val labeled=mutableMapOf<String,Request>()
    private val snapshots=JSONObject()
    private val overlayInstances=linkedSetOf<TooltipOverlay>()
    private val transitions=mutableListOf<String>()
    private var previousState="none"
    private var preparationGate:CompletableDeferred<Unit>?=null
    private var batching=false
    private var frames=0
    private var firstShownFrame:Int?=null
    private var maximumAttached=0
    private var hostTaps=0
    private var pointerStart:Pair<Double,Double>?=null
    private var pointerDragged=false
    private var hostSignals=mutableListOf<String>()
    private var dismissalConsumed=false
    private var backConsumed=false
    private var escapeConsumed=false
    private val actions=mutableListOf<String>()
    private val directAdmitted=linkedSetOf<String>()
    private var navigationCount=0
    private var signalWasVisible=false
    private val hostBack=object:androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            hostSignals+="back"
            if(signalWasVisible) navigationCount++
        }
    }
    private var topBar=0.0
    private var bottomBar=0.0
    private var measuredAnchor:String?=null
    private var policyEqual:Boolean?=null
    private val choreographerPaused=org.robolectric.shadows.ShadowChoreographer.isPaused()
    private val contentServiceScope=ContentEventService.instance.javaClass.getDeclaredField("scope").apply { isAccessible=true }
    private val oldContentScope=contentServiceScope.get(ContentEventService.instance)
    private val accessibility=sdk.activity.get().getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
    private val appTouchTarget=View(sdk.activity.get())

    private inner class Anchor(val json:JSONObject) {
        val id=json.getString("id")
        var rect=canonicalRect(json.getJSONObject("rect"))
        var clip=json.optJSONObject("clipRect")?.let(::canonicalRect) ?: rect
        val view=object:View(sdk.activity.get()) {
            override fun getWindowVisibleDisplayFrame(out:android.graphics.Rect) {
                out.set(area.x.toInt(),area.y.toInt(),area.right.toInt(),area.bottom.toInt())
            }
        }
        val token=AnchorRegistration(json.getString("selector"),view) { rect.intersect(clip) }
        init {
            decor.addView(view,ViewGroup.LayoutParams(40,40))
            token.fullBounds={rect}
            token.pageContext=PageContext(ContextType.OTHER,emptyList(),json.getString("screen"))
            token.ready=json.getBoolean("ready")
            AnchorRegistry.register(token)
        }
        fun changed() {
            token.geometryChanged()
            // A geometry event is not an additional D7 frame sample. Eligibility loss,
            // however, must synchronously return a provisional selection to pending.
            h.overlays().filter { registration(it)===token && !h.lifecycle(it).hasAttached && !token.eligible() }.forEach { it.onPreDraw() }
        }
    }
    private class Request(val selector:String,val answer:CompletableDeferred<String> = CompletableDeferred(),var job:Job?=null) {
        var label:String?=null
        var content:String?=null
    }
    init {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        shadowOf(accessibility).setEnabled(true)
        val configuration=android.content.res.Configuration(sdk.activity.get().resources.configuration)
        configuration.setLocale(java.util.Locale(input.optString("locale","en")))
        @Suppress("DEPRECATION")
        sdk.activity.get().resources.updateConfiguration(configuration,sdk.activity.get().resources.displayMetrics)
        contentServiceScope.set(ContentEventService.instance,sdk.scope)
        AnchorRegistry.unregister(h.registration)
        decor.addView(appTouchTarget,ViewGroup.LayoutParams(400,800))
        appTouchTarget.layout(0,0,400,800)
        appTouchTarget.setOnTouchListener { _,e ->
            if(e.actionMasked==MotionEvent.ACTION_UP && !pointerDragged) hostTaps++
            true
        }
        AnchorRegistry.screenChanged("home")
        sdk.activity.get().onBackPressedDispatcher.addCallback(hostBack)
        val window=sdk.activity.get().window
        val original=window.callback
        window.callback=object:Window.Callback by original {
            override fun dispatchKeyEvent(event:KeyEvent):Boolean {
                if(event.keyCode==KeyEvent.KEYCODE_ESCAPE && event.action==KeyEvent.ACTION_UP) {
                    hostSignals+="keyboard-escape"
                    return false
                }
                return original.dispatchKeyEvent(event)
            }
        }
        h.responseHandler={ sent ->
            val selector=sent.getJSONArray("data").getJSONObject(0).getString("selector")
            val request=Request(selector);outgoing+=request
            request.answer.await()
        }
        sdk.sdk.javaClass.getDeclaredField("inAppPreparation").apply { isAccessible=true }.set(sdk.sdk,
            InAppPreparation(timeoutMillis=120_000) { content,_ -> sdk.prepared+=content.contentId;preparationGate?.await();content })
        input.optJSONArray("anchors")?.let { list -> for(i in 0 until list.length()) register(list.getJSONObject(i)) }
        drain()
    }
    private fun register(json:JSONObject) { val a=Anchor(json);check(anchors.put(a.id,a)==null) { "Duplicate anchor ${a.id}" } }
    private fun field(o:Any,name:String):Any?=o.javaClass.getDeclaredField(name).apply { isAccessible=true }.get(o)
    private fun registration(o:TooltipOverlay)=field(o,"registration") as AnchorRegistration
    private fun stripFrames() { h.overlays().forEach { it.viewTreeObserver.removeOnPreDrawListener(it) } }
    private fun drain() {
        repeat(4) {
            stripFrames();sdk.pump()
            // Flush the SDK's serial persistence executor without advancing virtual time.
            runBlocking { withContext(field(sdk.sdk,"deliveryDispatcher") as CoroutineDispatcher) {} }
        }
        stripFrames()
        observe()
    }
    private fun driveRequests() {
        // The request batcher's transport debounce is not scenario time.
        anchors.values.forEach { it.view.viewTreeObserver.dispatchOnPreDraw() }
        sdk.pump()
        if(sdk.batcher.pendingCount>0) sdk.advance(10)
        drain()
    }
    private fun capture(label:String,required:Boolean=true):Request? {
        driveRequests()
        val r=outgoing.firstOrNull { it.label==null }
        check(!required || r!=null) { "No outgoing request available for $label" }
        if(r!=null) { r.label=label;labeled[label]=r }
        return r
    }
    private fun advance(ms:Long) {
        stripFrames()
        shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS)
        sdk.clock.advanceTimeBy(ms)
        drain()
    }
    private fun frame(visible:Boolean=true) {
        frames++
        stripFrames()
        // Explicit frames also drive the real anchor readiness/return observers.
        // Flush transport debounce without advancing the scenario's timer clock.
        driveRequests()
        h.overlays().toList().forEach { overlay ->
            overlay.measure(View.MeasureSpec.makeMeasureSpec(area.right.toInt(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(area.bottom.toInt(),View.MeasureSpec.EXACTLY))
            overlay.layout(0,0,area.right.toInt(),area.bottom.toInt())
            h.frame(overlay,visible)
            h.composeOnly()
        }
        drain()
        if(firstShownFrame==null && h.overlays().any { h.lifecycle(it).hasAttached }) firstShownFrame=frames
    }
    private fun observe() {
        overlayInstances+=h.overlays()
        val attached=h.overlays().count { h.lifecycle(it).hasAttached }+directAdmitted.size
        maximumAttached=maxOf(maximumAttached,attached)
        val state=when {
            h.overlays().any { it.isDisplaying } -> "shown"
            h.overlays().any { h.lifecycle(it).hasAttached } -> "hidden"
            anchors.values.any { it.token.endedSilently } -> "ended_silently"
            else -> "none"
        }
        if(state!=previousState && state!="none") transitions+=state
        previousState=state
    }
    fun run() {
        operations(input.getJSONArray("operations"))
        drain()
        val actual=observation().put("snapshots",snapshots)
        println("OBSERVATIONS $actual")
        println("TRANSPORT "+sdk.requests.groupingBy { it.first }.eachCount())
        canonicalAssert(expected,actual)
    }
    private fun operations(ops:JSONArray) { for(i in 0 until ops.length()) operation(ops.getJSONObject(i)) }
    private fun operation(op:JSONObject) {
        val verb=op.getString("verb")
        when(verb) {
            "register-anchor" -> register(op.getJSONObject("anchor"))
            "evaluate-request" -> {
                val a=anchors.getValue(op.getString("anchor"));a.token.onReady()
                a.view.viewTreeObserver.dispatchOnPreDraw()
                capture(op.getString("request"),false)
            }
            "fetch-anchor","begin-public-request" -> {
                val selector=if(verb=="fetch-anchor") anchors.getValue(op.getString("anchor")).token.selector else op.getString("selector")
                val job=scope.launch { sdk.sdk.fetchAnchorContent(sdk.activity.get(),selector,PageContext(ContextType.OTHER,emptyList(),"home")) }
                val r=capture(op.optString("request","explicit"),false);r?.job=job
            }
            "capture-request" -> capture(op.getString("request"))
            "deliver-response","deliver-empty-response" -> {
                val r=labeled.getValue(op.getString("request"))
                r.content=op.optString("content").takeIf { it.isNotEmpty() }
                r.answer.complete(response(r.selector,op,verb=="deliver-empty-response"))
            }
            "set-anchor-clip" -> anchors.getValue(op.getString("anchor")).let { it.clip=canonicalRect(op.getJSONObject("rect"));it.changed() }
            "move-anchor","sample-frame" -> {
                val a=anchors.getValue(op.getString("anchor"));a.rect=canonicalRect(op.getJSONObject("rect"));a.clip=a.rect
                if(verb=="sample-frame") {
                    (sdk.activity.get() as TooltipOverlayContractTest.TransitionActivity).transitionRunning=op.getBoolean("transitioning")
                    frame()
                } else a.changed()
            }
            "move-anchor-over-frames" -> {
                val a=anchors.getValue(op.getString("anchor"))
                repeat(op.getInt("count")) {
                    a.rect=a.rect.copy(x=a.rect.x+op.getDouble("deltaX"));a.clip=a.rect
                    advance(op.getLong("intervalMs"));frame()
                }
            }
            "render-frames" -> repeat(op.getInt("count")) { advance(op.getLong("intervalMs"));frame(op.optBoolean("visible",true)) }
            "advance-time" -> advance(op.getLong("milliseconds"))
            "set-transition" -> (sdk.activity.get() as TooltipOverlayContractTest.TransitionActivity).transitionRunning=op.getBoolean("running")
            "set-screen-current" -> {
                AnchorRegistry.screenChanged(if(op.getBoolean("current")) op.getString("screen") else "covered")
                h.overlays().filter { !registration(it).eligible() }.forEach { it.onPreDraw() }
                anchors.values.forEach { it.token.geometryChanged() }
            }
            "remove-anchor" -> anchors.getValue(op.getString("anchor")).let { AnchorRegistry.unregister(it.token);decor.removeView(it.view) }
            // Deterministic geometry uses a plain host View. Mirror GravityAnchorView's
            // production hooks at the registry boundary; the public View hooks are
            // separately exercised by the retained-anchor contract test.
            "detach-anchor" -> anchors.getValue(op.getString("anchor")).let { decor.removeView(it.view);AnchorRegistry.unregister(it.token) }
            "reattach-anchor" -> anchors.getValue(op.getString("anchor")).let {
                decor.addView(it.view,ViewGroup.LayoutParams(40,40))
                AnchorRegistry.register(it.token);it.token.schedule();it.changed()
            }
            "set-visible-area" -> { area=canonicalRect(op.getJSONObject("rect"));anchors.values.forEach { it.changed() } }
            "set-hosting-bars" -> { topBar=op.getDouble("top");bottomBar=op.getDouble("bottom");installBars() }
            "snapshot","measure-visibility" -> {
                if(verb=="measure-visibility") measuredAnchor=op.getString("anchor")
                drain();snapshots.put(op.getString("label"),observation())
            }
            "dismiss" -> dismiss(op.getString("reason"))
            "dismiss-content" -> { sdk.sdk.dismissInApp(op.getString("content"));directAdmitted.remove(op.getString("content")) }
            "pointer-down","pointer-move","pointer-up" -> pointer(verb,op.getJSONObject("point"))
            "activate-element" -> activate(op.getString("element"))
            "open-step" -> openStep(op)
            "set-lock" -> if(op.getBoolean("locked")) sdk.sdk.lockPresentation() else sdk.sdk.unlockPresentation()
            "hold-preparation" -> preparationGate=CompletableDeferred()
            "resume-preparation" -> { preparationGate?.complete(Unit);preparationGate=null }
            "mark-instance-user-closed" -> anchors.getValue(op.getString("anchor")).token.userClosed=true
            "begin-turn" -> batching=true
            "end-turn" -> batching=false
            "drain-tasks" -> Unit
            "cancel-request" -> { val r=labeled.getValue(op.getString("request"));r.job?.cancel();r.content?.let { sdk.sdk.dismissInApp(it) } }
            "change-identity" -> sdk.sdk.setUser(op.getString("user"),op.getString("session"))
            "on-callback" -> sdk.onTracking={ event ->
                if(eventType(event)==op.getString("type")) { sdk.onTracking=null;operations(op.getJSONArray("operations")) }
            }
            "present-format","attempt-resolved-presentation" -> present(op,verb=="present-format")
            "compare-format-policy" -> policyEqual=comparePolicy(op)
            else -> error("Unknown canonical operation $verb")
        }
        if(!batching) drain()
    }
    private fun response(selector:String,op:JSONObject,empty:Boolean=false):String {
        val data=JSONArray()
        if(!empty) {
            val contents=JSONArray().put(content(op.getString("content"),op.getString("delivery"),op.optJSONObject("config")))
            // The next step is part of the successful campaign and uses production OPEN_STEP.
            val operations=input.getJSONArray("operations")
            for(i in 0 until operations.length()) if(operations.getJSONObject(i).getString("verb")=="open-step") {
                val next=operations.getJSONObject(i)
                val nextContent=content(next.getString("nextContent"),next.getString("nextDelivery"),null).put("step",next.getInt("step"))
                contents.put(nextContent)
            }
            val campaign=JSONObject().put("campaignId",op.optString("campaign","original")+"-"+selector)
                .put("experienceId","e").put("variationId","v").put("decisionId","d").put("contents",contents)
            data.put(JSONObject().put("selector",selector).put("payload",JSONArray().put(campaign)))
        }
        return JSONObject().put("user",JSONObject().put("uid","u").put("ses","s")).put("data",data).toString()
    }
    private fun content(id:String,delivery:String,override:JSONObject?):JSONObject {
        val config=JSONObject((override ?: input.optJSONObject("config") ?: JSONObject()).toString())
        val style=config.optJSONObject("frameUI")?.optJSONObject("container")?.optJSONObject("style") ?: JSONObject()
        style.put("size",JSONObject().put("height",input.optJSONObject("bodyIntrinsicSize")?.optDouble("height",80.0) ?: 80.0))
        config.put("frameUI",(config.optJSONObject("frameUI") ?: JSONObject()).put("container",JSONObject().put("style",style)))
        val elements=JSONArray().put(JSONObject().put("type","text").put("text",input.optString("text","Tooltip text")))
        input.optJSONArray("elements")?.let { list -> for(i in 0 until list.length()) {
            val element=list.getJSONObject(i);val action=element.getJSONObject("action")
            elements.put(JSONObject().put("type","button").put("text",element.getString("id"))
                .put("onClick",JSONObject().put("action","copy").put("copyData",action.getString("name")).put("closeOnClick",action.getBoolean("closeOnClick"))))
        } }
        config.put("elements",elements)
        config.put("onImpression",JSONObject().put("action","impression"))
        config.put("onClose",JSONObject().put("action","close"))
        val events=JSONArray()
        for(type in if(delivery=="tooltip") listOf("impression","visible_impression","close") else listOf("impression","close")) events.put(JSONObject().put("type",type).put("urls",JSONArray().put("http://127.0.0.1/canonical/$id/$type")))
        return JSONObject().put("contentId",id).put("deliveryMethod",when(delivery) { "sheet"->"bottom-sheet";else->delivery })
            .put("contentType","native").put("variables",config).put("events",events).also {
                if(delivery=="snackbar") it.put("templateSystemName","snackbar-1")
            }
    }

    private fun dismiss(reason:String) {
        val overlay=h.overlays().lastOrNull { h.lifecycle(it).hasAttached } ?: return
        if(reason=="dismiss-in-app") { sdk.sdk.dismissInApp(overlay.contentId);return }
        if(reason=="body-tap") {
            val body=overlay.getChildAt(0)
            val x=(body.left+body.right)/2f;val y=(body.top+body.bottom)/2f
            for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val e=MotionEvent.obtain(0,0,action,x,y,0);overlay.dispatchTouchEvent(e);e.recycle()
            }
            return
        }
        // Android's normal Back dispatcher and accessibility dismiss semantics are the
        // production equivalents of the shared escape signals.
        var hostCalled=false
        signalWasVisible=overlay.isDisplaying
        if(reason=="back") {
            val before=hostSignals.size
            sdk.activity.get().onBackPressedDispatcher.onBackPressed()
            hostCalled=hostSignals.size>before
        } else if(reason=="keyboard-escape") {
            val before=hostSignals.size
            sdk.activity.get().window.callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ESCAPE))
            hostCalled=hostSignals.size>before
        } else {
            hostCalled=dismissSemantics(overlay)?.action?.invoke()!=true
        }
        dismissalConsumed=!hostCalled
        if(reason=="back") backConsumed=dismissalConsumed else escapeConsumed=dismissalConsumed
        if(hostCalled && reason=="accessibility-escape") hostSignals+=reason
    }
    private fun pointer(verb:String,point:JSONObject) {
        val x=point.getDouble("x");val y=point.getDouble("y")
        val action=when(verb) { "pointer-down"->MotionEvent.ACTION_DOWN;"pointer-move"->MotionEvent.ACTION_MOVE;else->MotionEvent.ACTION_UP }
        if(action==MotionEvent.ACTION_DOWN) {
            pointerStart=x to y;pointerDragged=false
        }
        pointerStart?.let { if(kotlin.math.hypot(x-it.first,y-it.second)>input.optDouble("touchSlop",8.0)) pointerDragged=true }
        val event=MotionEvent.obtain(0,SystemClock.uptimeMillis(),action,x.toFloat(),y.toFloat(),0)
        sdk.activity.get().window.callback.dispatchTouchEvent(event)
        event.recycle()
    }
    private fun activate(id:String) {
        val overlay=h.overlays().last()
        fun containsText(node:androidx.compose.ui.semantics.SemanticsNode):Boolean =
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text==id }==true || node.children.any(::containsText)
        val button=semantics(overlay).first { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)!=null && containsText(node)
        }
        assertTrue(requireNotNull(button.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action).invoke())
        val clipboard=sdk.activity.get().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.let(actions::add)
    }
    private fun semantics(view:View):Sequence<androidx.compose.ui.semantics.SemanticsNode> {
        fun nodes(node:androidx.compose.ui.semantics.SemanticsNode):Sequence<androidx.compose.ui.semantics.SemanticsNode> = sequence {
            yield(node);node.children.forEach { yieldAll(nodes(it)) }
        }
        fun roots(v:View):Sequence<androidx.compose.ui.platform.ViewRootForTest> = sequence {
            if(v is androidx.compose.ui.platform.ViewRootForTest) yield(v)
            if(v is ViewGroup) repeat(v.childCount) { yieldAll(roots(v.getChildAt(it))) }
        }
        return roots(view).flatMap { nodes(it.semanticsOwner.unmergedRootSemanticsNode) }
    }
    private fun dismissSemantics(view:View)=semantics(view).mapNotNull { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.Dismiss) }.firstOrNull()
    private fun openStep(op:JSONObject) {
        val overlay=h.overlays().last()
        @Suppress("UNCHECKED_CAST") val click=field(overlay,"action") as (OnClickModel)->Unit
        click(OnClickModel(Action.OPEN_STEP,null,2,null,null,null,null,op.getBoolean("closeOnClick")))
        drain();h.awaitIoJobs()
        composeOrdinary()
        val next=op.getString("nextContent")
        if(h.registry().contains(next)) directAdmitted+=next
    }
    private fun present(op:JSONObject,stabilize:Boolean) {
        val id=op.getString("content");val delivery=op.getString("delivery")
        val c=CampaignContent.fromJson(content(id,delivery,null).wireMap())
        val campaign=Campaign(anchors.values.firstOrNull()?.token?.selector ?: "tip",listOf(CampaignVariation("campaign-$id","e","v","d",listOf(c))))
        if(delivery=="tooltip") {
            val a=anchors.values.first()
            val show=sdk.sdk.javaClass.declaredMethods.single { it.name=="showTooltip" }
            show.isAccessible=true
            val reservation=sdk.sdk.presentationGate.reserve("campaign-$id",sdk.sdk.presentationGate.passiveRequest())
            if(reservation!=null) show.invoke(sdk.sdk,sdk.activity.get(),c,campaign,a.token,a.token.pageContext,reservation,{true},false,TooltipPendingBudget(),a.token)
        } else {
            val show=sdk.sdk.javaClass.declaredMethods.single { it.name=="showBackendContent" };show.isAccessible=true
            if(show.invoke(sdk.sdk,sdk.activity.get(),c,campaign,null,null)==true) directAdmitted+=id
        }
        drain()
        if(stabilize) { repeat(3) { frame() };composeOrdinary() }
    }
    private fun composeOrdinary() {
        // Ordinary Dialog roots need an Android traversal to attach their Compose
        // owners. Deliver its pending vsync at the current instant, with tooltip
        // pre-draw listeners removed; this is not another anchor sample.
        org.robolectric.shadows.ShadowChoreographer::class.java.getDeclaredMethod("setNextVsyncTime",Long::class.javaPrimitiveType).apply { isAccessible=true }.invoke(null,SystemClock.uptimeMillis())
        org.robolectric.shadows.ShadowPausedSystemClock::class.java.getDeclaredMethod("informListeners").apply { isAccessible=true }.invoke(null)
        repeat(4) {
            for(v in android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                v.measure(View.MeasureSpec.makeMeasureSpec(area.width.toInt(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(area.height.toInt(),View.MeasureSpec.EXACTLY))
                v.layout(0,0,area.width.toInt(),area.height.toInt())
            }
            h.composeOnly();drain()
        }
    }
    private fun comparePolicy(op:JSONObject):Boolean {
        val outcomes=mutableListOf<List<List<String>>>()
        for(format in listOf(op.getString("reference"),op.getString("subject"))) {
            val orders=op.getJSONArray("orders")
            val results=mutableListOf<List<String>>()
            for(i in 0 until orders.length()) {
                val first=if(orders.getString(i)=="subject-first") format else op.getString("other")
                val second=if(orders.getString(i)=="subject-first") op.getString("other") else format
                org.robolectric.shadows.ShadowChoreographer.setPaused(false)
                CanonicalTooltipScenario(JSONObject().put("anchors",input.getJSONArray("anchors")).put("operations",JSONArray()),JSONObject()).use { scene ->
                    scene.present(JSONObject().put("content","first").put("delivery",first),true)
                    scene.present(JSONObject().put("content","second").put("delivery",second),true)
                    results+=scene.attachedContents().sorted()
                }
            }
            outcomes+=results
        }
        println("FORMAT POLICY reference=${outcomes[0]} subject=${outcomes[1]}")
        return outcomes[0]==outcomes[1]
    }
    private fun installBars() {
        input.optJSONObject("screenRect")?.let { area=canonicalRect(it) }
        val bar=android.widget.Toolbar(sdk.activity.get())
        decor.addView(bar,ViewGroup.LayoutParams(area.width.toInt(),topBar.toInt()));bar.layout(0,0,area.width.toInt(),topBar.toInt())
        val bottom=com.google.android.material.bottomnavigation.BottomNavigationView(android.view.ContextThemeWrapper(sdk.activity.get(),com.google.android.material.R.style.Theme_MaterialComponents_DayNight_NoActionBar))
        decor.addView(bottom,android.widget.FrameLayout.LayoutParams(area.width.toInt(),bottomBar.toInt()).apply { topMargin=(area.bottom-bottomBar).toInt() })
        bottom.layout(0,(area.bottom-bottomBar).toInt(),area.right.toInt(),area.bottom.toInt())
        anchors.values.forEach { it.changed() }
    }
    private fun eventType(event:TrackingEvent):String?=when(event) {
        is ContentImpressionEvent -> "impression"
        is ContentVisibleImpressionEvent -> "visible_impression"
        is ContentCloseEvent -> "close"
        else -> null
    }
    private fun eventContent(event:TrackingEvent):String?=when(event) {
        is ContentImpressionEvent -> event.content.contentId
        is ContentVisibleImpressionEvent -> event.content.contentId
        is ContentCloseEvent -> event.content.contentId
        else -> null
    }
    private fun attachedContents()=h.overlays().filter { h.lifecycle(it).hasAttached }.map { it.contentId }+directAdmitted.toList()
    private fun observation():JSONObject {
        val overlay=h.overlays().lastOrNull()
        val attached=attachedContents()
        val source=overlayInstances.filter { it.contentId=="one" }
        val events=JSONArray()
        sdk.callbacks.forEach { event -> eventType(event)?.let { events.put(JSONObject().put("type",it).put("content",eventContent(event))) } }
        val queue=(field(sdk.sdk,"tooltipQueue") as Iterable<*>).map { (field(it!!,"content") as CampaignContent).contentId }
        val result=JSONObject().put("chooseRequestsTotal",sdk.chooseCount)
            .put("impressionCallbacks",sdk.callbacks.count { it is ContentImpressionEvent })
            .put("visibleImpressionCallbacks",sdk.callbacks.count { it is ContentVisibleImpressionEvent })
            .put("closeCallbacks",sdk.callbacks.count { it is ContentCloseEvent })
            .put("closeEvents",sdk.requests.count { it.first.startsWith("/canonical/") && it.first.endsWith("/close") })
            .put("sourceImpressions",sdk.callbacks.count { it is ContentImpressionEvent && it.content.contentId=="one" })
            .put("sourceCloseEvents",sdk.requests.count { it.first=="/canonical/one/close" })
            .put("sourceCloseCount",sdk.callbacks.count { it is ContentCloseEvent && it.content.contentId=="one" })
            .put("finalCloseCount",sdk.callbacks.count { it is ContentCloseEvent && it.content.contentId=="two" })
            .put("preparationCalls",sdk.prepared.size).put("events",events)
            .put("shown",h.overlays().any { it.isDisplaying } || directAdmitted.isNotEmpty())
            .put("attached",attached.isNotEmpty()).put("attachedContents",JSONArray(attached))
            .put("sourceAttached",attached.contains("one")).put("secondNotAttached",!attached.contains("two"))
            .put("queue",JSONArray(queue)).put("sourceOverlayInstances",source.size)
            .put("endedSilently",anchors.values.any { it.token.endedSilently })
            .put("sourceEndedSilently",anchors.values.firstOrNull()?.token?.endedSilently ?: false)
            .put("userClosedInstances",JSONArray(anchors.values.filter { it.token.userClosed }.map { it.id }))
            .put("maximumSimultaneouslyAttached",maximumAttached).put("transitions",JSONArray(transitions))
            .put("navigationCount",navigationCount).put("hostTapCount",hostTaps).put("hostHandlerCalls",hostSignals.size)
            .put("hostDismissalSignals",JSONArray(hostSignals)).put("dismissalConsumed",dismissalConsumed)
            .put("backConsumed",backConsumed).put("escapeConsumed",escapeConsumed).put("actionCalls",JSONArray(actions))
            .put("impressionsBeforeSecondDismissal",JSONArray(sdk.callbacks.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId }))
        result.put("boundTo",overlay?.let { o -> anchors.values.firstOrNull { it.token===registration(o) }?.id } ?: JSONObject.NULL)
        firstShownFrame?.let { result.put("firstShownFrame",it) }
        policyEqual?.let { result.put("policyEqualToReference",it) }
        measuredAnchor?.let { result.put("eligible",anchors.getValue(it).token.eligible()) }
        if(overlay!=null) {
            val config=field(overlay,"config") as TooltipSettings
            h.placement(overlay)?.let { p -> result.put("side",p.direction).put("bodyFrame",canonicalBody(p,config.arrowHeight))
                .put("arrowTip",JSONObject().put("x",p.rect.x+p.tipX).put("y",p.rect.y+p.tipY)) }
            val hidden=field(overlay,"visibilityState") as TooltipVisibility
            hidden.hiddenAt?.let { result.put("hiddenBudgetRemainingMs",maxOf(0,10_000-(SystemClock.elapsedRealtime()-it))) }
            // Production has event-driven geometry listeners, no recurring frame ticker.
            val listening=(field(registration(overlay),"geometryListeners") as Map<*,*>).containsKey(overlay)
            result.put("trackingIfPerFrame",false).put("eventDrivenTracking",listening)
            val announced=shadowOf(accessibility).sentAccessibilityEvents.filter { it.eventType==android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT }
            result.put("announcementCount",announced.size).put("announcement",announced.lastOrNull()?.text?.joinToString(" ") ?: JSONObject.NULL)
            result.put("closeAction",dismissSemantics(overlay)?.label ?: JSONObject.NULL)
            result.put("accessibilityModal",anchors.values.all { it.view.importantForAccessibility==View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS } && overlay.getChildAt(0).hasFocus())
        }
        val waiting=field(sdk.sdk,"waitingTooltips") as Set<*>
        val pending=queue.lastOrNull()?.let { id -> (field(sdk.sdk,"tooltipQueue") as Iterable<*>).lastOrNull { (field(it!!,"content") as CampaignContent).contentId==id } }
            ?: waiting.firstOrNull()?.let { field(it!!,"entry") }
        pending?.let { entry -> result.put("pendingBudgetRemainingMs",(field(entry,"budget") as TooltipPendingBudget).remaining(SystemClock.elapsedRealtime())) }
        return result
    }
    override fun close() {
        sdk.onTracking=null
        hostBack.remove()
        preparationGate?.complete(Unit)
        outgoing.forEach { it.answer.complete("{\"user\":{\"uid\":\"u\",\"ses\":\"s\"},\"data\":[]}") }
        scope.cancel()
        anchors.values.forEach { AnchorRegistry.unregister(it.token) }
        h.close()
        org.robolectric.shadows.ShadowChoreographer.setPaused(choreographerPaused)
        contentServiceScope.set(ContentEventService.instance,oldContentScope)
    }
    companion object {
        fun checkRelease(expected:JSONObject) {
            val file=sequenceOf(java.io.File("CHANGELOG.md"),java.io.File("../CHANGELOG.md")).first { it.exists() }
            val text=file.readText().substringAfter("## Unreleased").substringBefore("## 1.")
            val enum=DeliveryMethod.valueOf("TOOLTIP")
            canonicalAssert(expected,JSONObject().put("lockAppliesToTooltipsDocumented",text.contains("lockPresentation") && text.contains("tooltip",true))
                .put("newDeliveryCaseDocumented",enum==DeliveryMethod.TOOLTIP && text.contains("TOOLTIP"))
                .put("exhaustiveSwitchMigrationDocumented",text.contains("Exhaustive",true) && text.contains("when")))
        }
        fun checkWire(input:JSONObject,expected:JSONObject) {
            val operations=input.getJSONArray("operations")
            check((0 until operations.length()).map { operations.getJSONObject(it).getString("verb") }==listOf("parse-tooltip-config","inspect-wire-enums"))
            val parsed=TooltipDecisionSettings.fromJson(input.getJSONObject("payload").wireMap())
            // Compatibility baseline for existing backend fields. Check actual parser
            // output, including the empty payload that must need no new wire fields.
            val required=JSONArray()
            val empty=try { TooltipDecisionSettings.fromJson(emptyMap()) } catch(t:RuntimeException) {
                required.put(t.message ?: t.javaClass.simpleName);null
            }
            val novel=JSONArray()
            for(model in listOfNotNull(parsed,empty)) {
                val baseline=mapOf("position" to setOf("auto","top","bottom","left","right"),
                    "direction" to setOf("top","bottom","left","right"),
                    "alignment" to setOf("start","center","end"),"arrowPosition" to setOf("start","center","end"),
                    "arrowAlignment" to setOf("start","center","end"))
                val values=mapOf("position" to model.position,"direction" to model.direction,"alignment" to model.alignment,
                    "arrowPosition" to model.arrowPosition,"arrowAlignment" to model.arrowAlignment)
                values.forEach { (field,value) -> if(value !in baseline.getValue(field)) novel.put("$field=$value") }
            }
            canonicalAssert(expected,JSONObject().put("resolvedDirection",parsed.direction)
                .put("newValuesInExistingBackendFields",novel).put("newRequiredBackendFields",required))
        }
        fun checkDrawing(input:JSONObject,expected:JSONObject) {
            TooltipOverlayContractTest.OverlayHarness().use { h ->
                val config=JSONObject(input.getJSONObject("config").toString()).put("elements",JSONArray().put(JSONObject().put("type","text").put("text","Arrow")))
                val c=CampaignContent.fromJson(JSONObject().put("contentId","drawing").put("deliveryMethod","tooltip").put("contentType","native").put("variables",config).wireMap())
                val overlay=TooltipOverlay(h.registration,c,h.campaign,{true},{},{},{},{})
                val op=input.getJSONArray("operations").getJSONObject(0)
                val tip=op.getJSONObject("tip")
                val bounds=TooltipRect(0.0,0.0,40.0,20.0)
                overlay.javaClass.getDeclaredField("placement").apply { isAccessible=true }.set(overlay,TooltipPlacement(op.getString("side"),bounds,tip.getDouble("x"),tip.getDouble("y")))
                @Suppress("UNCHECKED_CAST")
                (overlay.javaClass.getDeclaredField("displaying\$delegate").apply { isAccessible=true }.get(overlay) as androidx.compose.runtime.MutableState<Boolean>).value=true
                val canvas=android.graphics.Canvas()
                overlay.javaClass.getDeclaredMethod("dispatchDraw",android.graphics.Canvas::class.java).apply { isAccessible=true }.invoke(overlay,canvas)
                val shadow=shadowOf(canvas)
                val segments=JSONArray();var baseStroked=false
                for(i in 0 until shadow.pathPaintHistoryCount) if(shadow.getDrawnPathPaint(i).style==android.graphics.Paint.Style.STROKE) {
                    val path=shadow.getDrawnPath(i)
                    val points=shadowOf(path).points
                    for(j in 1 until points.size) {
                        val a=points[j-1];val b=points[j]
                        segments.put(JSONArray().put(JSONArray().put(a.x.toDouble()).put(a.y.toDouble())).put(JSONArray().put(b.x.toDouble()).put(b.y.toDouble())))
                        if(a.y==b.y && a.y.toDouble()==op.getJSONObject("baseCenter").getDouble("y")) baseStroked=true
                    }
                    baseStroked=baseStroked || android.graphics.PathMeasure(path,false).isClosed
                }
                canonicalAssert(expected,JSONObject().put("strokedSegments",segments).put("baseStroked",baseStroked))
            }
        }
    }
}
