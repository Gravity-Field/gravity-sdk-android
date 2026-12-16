package ai.gravityfield.sdk

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.InAppPreparation
import ai.gravityfield.gravity_sdk.models.ContentLoadEvent
import ai.gravityfield.gravity_sdk.models.ContentImpressionEvent
import ai.gravityfield.gravity_sdk.models.ContentVisibleImpressionEvent
import ai.gravityfield.gravity_sdk.models.ContentCloseEvent
import kotlinx.coroutines.CompletableDeferred
import ai.gravityfield.gravity_sdk.ui.GravityAnchorCompose
import ai.gravityfield.gravity_sdk.ui.GravityAnchorView
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button as ViewButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Local-only tooltip playground. Both hosts fetch and render through the public SDK APIs. */
open class TooltipDemoActivity : ComponentActivity() {
    companion object {
        val SCENARIOS=listOf("bottom","top","left","right","flip-bottom","flip-top","flip-left","flip-right","backdrop","outside-disabled","backdrop-fixed","auto-dismiss","max-width","scroll","off-screen","background-timer","dialog","accessibility","locked","dismiss-reentry","recreation-pending","open-step","late-step","follow","overflow","keyboard","replacement","gate","remove","body","duplicates","queue","rtl","presentation-lock","open-step-no-close")
        const val TARGET_ID=0x475201
        const val READY_ID=0x475202
        const val SCROLL_ID=0x475203
        const val USER_ID=0x475204
        const val EXPLICIT_ID=0x475205
        const val DISMISS_ID=0x475206
    }
    val requests=CopyOnWriteArrayList<String>()
    val callbacks=CopyOnWriteArrayList<String>()
    val callbackTimes=CopyOnWriteArrayList<Pair<String,Long>>()
    val callbackContents=CopyOnWriteArrayList<Pair<String,String>>()
    private var targetPresent by mutableStateOf(true)
    private var duplicateVersion by mutableStateOf(0)
    private var recreateDuplicateAction:(()->Unit)?=null
    private var nativeStatus:TextView?=null
    fun recreateDuplicate() { duplicateVersion++;recreateDuplicateAction?.invoke() }
    fun removeAnchor() {
        targetPresent = false
        tooltipRoot().findViewById<android.view.View>(TARGET_ID)?.let { (it.parent as? ViewGroup)?.removeView(it) }
    }
    private val campaignVersion=java.util.concurrent.atomic.AtomicInteger(0)
    fun advanceCampaign() { campaignVersion.incrementAndGet() }
    val dismissResults=CopyOnWriteArrayList<Boolean>()
    val completedExplicitFetches=java.util.concurrent.atomic.AtomicInteger(0)
    val lateStepEntered=java.util.concurrent.atomic.AtomicBoolean(false)
    val lateStepReturned=java.util.concurrent.atomic.AtomicBoolean(false)
    private val lateStepRelease=CompletableDeferred<Unit>()
    fun releaseLateStep() { lateStepRelease.complete(Unit) }
    private val sockets=CopyOnWriteArrayList<Socket>()
    private lateinit var server: ServerSocket
    private lateinit var runId: String
    var outsideTapCount=0
        private set
    private var dialog: androidx.activity.ComponentDialog?=null
    private var keyboardField: android.widget.EditText?=null
    fun showKeyboard() { keyboardField?.let { it.requestFocus();(getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(it,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) } }
    fun hideKeyboard() { keyboardField?.let { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(it.windowToken,0);it.clearFocus() } }
    private var rtl by mutableStateOf(false)
    private var demoLocked by mutableStateOf(false)
    fun toggleRtl() {
        rtl=!rtl
        window.decorView.layoutDirection=if(rtl) android.view.View.LAYOUT_DIRECTION_RTL else android.view.View.LAYOUT_DIRECTION_LTR
    }
    fun togglePresentationLock() {
        demoLocked=!demoLocked
        if(demoLocked) GravitySDK.instance.lockPresentation() else GravitySDK.instance.unlockPresentation()
    }
    fun queueSecond() { lifecycleScope.launch {
        try { GravitySDK.instance.fetchAnchorContent(this@TooltipDemoActivity,selector+"-second",page) }
        finally { completedExplicitFetches.incrementAndGet() }
    } }
    private var scrollBackAction: (() -> Unit)?=null
    fun scrollAnchorBack() { scrollBackAction?.invoke() }
    private var userVersion=0
    private var displayedContentId: String? = null
    val scenarioName get()=intent.getStringExtra("scenario")?.takeIf { it in SCENARIOS } ?: "bottom"
    val selector get()="tooltip-$scenarioName"
    private fun versionedContentId(version: Int)="tooltip-$scenarioName-$runId"+if(scenarioName in listOf("replacement","gate")) "-v$version" else ""
    val contentId get()=versionedContentId(campaignVersion.get())
    private val page get()=PageContext(ContextType.OTHER,emptyList(),"/tooltip-demo")
    private var readyAction: (() -> Unit)?=null
    private var scrollAction: ((() -> Unit) -> Unit)?=null
    private var ledger by mutableStateOf("Ready to load")
    private var composeTargetCoordinates: LayoutCoordinates?=null
    private var composeViewportCoordinates: LayoutCoordinates?=null
    private var nativeViewport: ScrollView?=null
    fun hostOutsidePoint(): android.graphics.PointF {
        val density=resources.displayMetrics.density
        val rect=android.graphics.Rect()
        nativeViewport?.let { it.getGlobalVisibleRect(rect);return android.graphics.PointF(rect.left+20*density,rect.top+20*density) }
        val viewport=checkNotNull(composeViewportCoordinates).boundsInWindow()
        val screen=IntArray(2);val window=IntArray(2)
        this.window.decorView.getLocationOnScreen(screen);this.window.decorView.getLocationInWindow(window)
        return android.graphics.PointF(viewport.left+screen[0]-window[0]+20*density,viewport.top+screen[1]-window[1]+20*density)
    }
    val nativeScrollOffset get()=(nativeViewport?.scrollY ?: 0)/resources.displayMetrics.density
    fun anchorTopInWindow(): Float {
        val density=resources.displayMetrics.density
        composeTargetCoordinates?.takeIf { it.isAttached }?.let { return it.boundsInWindow().top/density }
        val target=tooltipRoot().findViewById<android.view.View>(TARGET_ID) ?: return Float.NaN
        val point=IntArray(2);target.getLocationInWindow(point);return point[1]/density
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if(scenarioName=="flip-top") actionBar?.hide()
        runId=savedInstanceState?.getString("tooltipRunId") ?: UUID.randomUUID().toString()
        userVersion=savedInstanceState?.getInt("tooltipUserVersion") ?: 0
        server=ServerSocket(0,50,InetAddress.getByName("127.0.0.1"))
        thread(isDaemon=true,name="LocalTooltipDemo") {
            while(!server.isClosed) {
                val socket=try { server.accept() } catch (_:Exception) { break }
                sockets += socket
                thread(isDaemon=true,name="LocalTooltipRequest") { socket.use { handle(it) }; sockets -= socket }
            }
        }
        val preparation=if(scenarioName in listOf("late-step","replacement")) InAppPreparation { content,_ ->
            if(content.step==2) {
                lateStepEntered.set(true)
                lateStepRelease.await()
                lateStepReturned.set(true)
            }
            if(scenarioName=="replacement" && content.contentId.endsWith("-v1")) null else content
        } else null
        GravitySDK.initialize(this,"local-tooltips","local-tooltips-$runId",{ event ->
            val name=event.javaClass.simpleName
            if(event is ContentImpressionEvent) displayedContentId=event.content.contentId
            if(event is ContentCloseEvent && displayedContentId==event.content.contentId) displayedContentId=null
            callbackTimes += name to android.os.SystemClock.elapsedRealtime()
            val identifier=when(event) { is ContentLoadEvent->event.content.contentId;is ContentImpressionEvent->event.content.contentId;is ContentVisibleImpressionEvent->event.content.contentId;is ContentCloseEvent->event.content.contentId;else->"" }
            callbackContents += name to identifier
            callbacks += name
            if(name=="ContentCloseEvent" && scenarioName=="dismiss-reentry") GravitySDK.instance.dismissInApp(contentId) { dismissResults += it }
            Log.i("TooltipDemo","callback $name")
            runOnUiThread {
                ledger="Choose ${requests.count { it.contains("/choose") }} · shown ${callbacks.count { it=="ContentImpressionEvent" }} · visible ${callbacks.count { it=="ContentVisibleImpressionEvent" }} · closed ${callbacks.count { it=="ContentCloseEvent" }}"
                nativeStatus?.text=ledger
            }
        },logLevel=ai.gravityfield.gravity_sdk.utils.LogLevel.DEBUG,inAppPreparation=preparation)
        GravitySDK.instance.setOptions(null,null,"http://127.0.0.1:${server.localPort}")
        GravitySDK.instance.setUser("local-tooltip-user-$userVersion","local-session")
        if(scenarioName in listOf("locked","presentation-lock")) togglePresentationLock()
        if(intent.getBooleanExtra("viewHost",false)) viewHost() else composeHost()
    }

    val isTargetReady get()=readyAction != null
    val isDialogTargetReady get()=dialog?.window?.decorView?.findViewById<android.view.View>(TARGET_ID)?.isAttachedToWindow==true
    fun ready() { readyAction?.invoke() }
    fun scrollAnchor() { scrollAction?.invoke {} }
    fun scrollAnchorAndThen(afterMove: () -> Unit) { scrollAction?.invoke(afterMove) }
    fun changeUser() {
        userVersion++
        GravitySDK.instance.setUser("local-tooltip-user-$userVersion","local-session")
    }
    fun fetchExplicitly() { lifecycleScope.launch { try { GravitySDK.instance.fetchAnchorContent(this@TooltipDemoActivity,selector,page) } finally { completedExplicitFetches.incrementAndGet() } } }
    fun dismiss() { GravitySDK.instance.dismissInApp(displayedContentId ?: contentId) }
    fun dismissWithResult(identifier: String=contentId) { GravitySDK.instance.dismissInApp(identifier) { dismissResults += it } }
    fun openDialog() {
        val popup=androidx.activity.ComponentDialog(this)
        val scene=FrameLayout(this)
        val density=resources.displayMetrics.density
        val target=GravityAnchorView(this).apply {
            id=TARGET_ID;selector=this@TooltipDemoActivity.selector;init(page)
            addView(ViewButton(context).apply { text="Dialog" },FrameLayout.LayoutParams(-1,-1))
        }
        scene.addView(target,FrameLayout.LayoutParams((targetWidth*density).roundToInt(),(targetHeight*density).roundToInt(),Gravity.CENTER))
        (target.getChildAt(0) as ViewButton).setOnClickListener { target.onReady() }
        popup.setContentView(scene)
        popup.show()
        popup.window?.setLayout((320*density).roundToInt(),(400*density).roundToInt())
        dialog=popup
        readyAction={
            target.onReady()
            if(scenarioName=="duplicates") (0 until scene.childCount).map(scene::getChildAt).filterIsInstance<GravityAnchorView>().filter { it!==target }.forEach { it.onReady() }
        }
    }

    fun tooltipWindow(): android.view.Window = dialog?.window ?: window
    fun tooltipRoot(): android.view.View = tooltipWindow().decorView
    private fun rotate() { requestedOrientation=if(resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    private fun nextScenario() {
        val next=SCENARIOS[(SCENARIOS.indexOf(scenarioName)+1)%SCENARIOS.size]
        startActivity(android.content.Intent(this,if(next=="accessibility") AccessibleTooltipDemoActivity::class.java else TooltipDemoActivity::class.java).putExtra("scenario",next).putExtra("viewHost",intent.getBooleanExtra("viewHost",false) || next=="keyboard"))
        finish()
    }
    private val targetWidth get()=96f*resources.configuration.fontScale.coerceAtLeast(1f)
    private val targetHeight get()=48f*resources.configuration.fontScale.coerceAtLeast(1f)
    private fun targetX(width: Float): Float = when(scenarioName) {
        "flip-left"->8f
        "flip-right"->width-targetWidth-8f
        else->(width-targetWidth)/2
    }
    private fun targetY(height: Float): Float = when(scenarioName) {
        "flip-top"->8f
        "flip-bottom"->height-targetHeight-16f
        "off-screen"->height+80f
        "keyboard"->140f
        else->(height-targetHeight)/2
    }

    private fun viewHost() {
        val density=resources.displayMetrics.density
        fun px(dp: Float)=(dp*density).roundToInt()
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        root.addView(TextView(this).apply { text="Tooltip: $scenarioName · View host" })
        fun row(vararg controls: Triple<String,Int,()->Unit>) {
            root.addView(LinearLayout(this).apply {
                controls.forEach { (label,identifier,action) -> addView(ViewButton(context).apply { id=identifier;text=label;setOnClickListener { action() } },LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f)) }
            })
        }
        row(Triple("Load",READY_ID,::ready),Triple("Explicit fetch",EXPLICIT_ID,::fetchExplicitly),Triple("Dismiss",DISMISS_ID,::dismiss))
        if(scenarioName=="remove") row(Triple("Remove anchor",0,::removeAnchor))
        if(scenarioName=="duplicates") row(Triple("Recreate second anchor",0,::recreateDuplicate))
        if(scenarioName=="gate") row(Triple("Replace campaign",0,{ advanceCampaign();fetchExplicitly() }))
        if(scenarioName=="queue") row(Triple("Queue second selector",0,::queueSecond))
        if(scenarioName=="rtl") row(Triple("Toggle RTL",0,::toggleRtl))
        if(scenarioName in listOf("locked","presentation-lock")) row(Triple("Toggle lock",0,::togglePresentationLock))
        if(scenarioName in listOf("scroll","follow")) row(Triple("Scroll back",0,::scrollAnchorBack))
        row(Triple("Scroll",SCROLL_ID,::scrollAnchor),Triple("Change user",USER_ID,::changeUser),Triple("Rotate",0,::rotate),Triple(if(scenarioName=="dialog") "Dialog" else "Next",0,if(scenarioName=="dialog") ::openDialog else ::nextScenario))
        val status=TextView(this).apply { text="Local mock server; tap Load after host content is ready." }.also { nativeStatus=it }
        root.addView(status)
        if(scenarioName=="keyboard") {
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            root.isFocusableInTouchMode=true
            root.addView(android.widget.EditText(this).apply { hint="Host keyboard input";setSingleLine(true);keyboardField=this })
            root.addView(ViewButton(this).apply { text="Show keyboard";setOnClickListener { showKeyboard() } })
            root.requestFocus()
        }
        val scroller=ScrollView(this).also { nativeViewport=it }
        val scene=FrameLayout(this).apply { minimumHeight=px(1400f);setOnClickListener { outsideTapCount++ } }
        if(scenarioName in listOf("scroll","follow")) scene.addView(LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            repeat(28) { index -> addView(TextView(context).apply { text="List row ${index+1}";setPadding(px(8f),px(14f),0,px(14f)) }) }
            importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        },FrameLayout.LayoutParams(-1,-1))
        scroller.addView(scene,FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,px(1400f)))
        if(scenarioName=="flip-top") root.addView(scroller,0,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f))
        else root.addView(scroller,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f))
        val target=GravityAnchorView(this).apply {
            id=TARGET_ID;selector=this@TooltipDemoActivity.selector;init(page)
            addView(ViewButton(context).apply { text="Anchor";setOnClickListener { ledger="Host click received";status.text=ledger } },FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT))
        }
        scene.addView(target,FrameLayout.LayoutParams(px(targetWidth),px(targetHeight),Gravity.TOP or Gravity.LEFT))
        if(scenarioName in listOf("duplicates","queue")) {
            fun newPeer()=GravityAnchorView(this).apply {
                selector=if(scenarioName=="queue") this@TooltipDemoActivity.selector+"-second" else this@TooltipDemoActivity.selector
                init(page)
                addView(ViewButton(context).apply { text="Second anchor" },FrameLayout.LayoutParams(-1,-1))
                (getChildAt(0) as ViewButton).setOnClickListener { onReady() }
            }
            var peer=newPeer()
            fun addPeer() { scene.addView(peer,FrameLayout.LayoutParams(px(150f),px(48f)).apply { leftMargin=px(20f);topMargin=px(90f) }) }
            addPeer()
            recreateDuplicateAction={ scene.removeView(peer);peer=newPeer();addPeer() }
        }
        readyAction={
            target.onReady()
            if(scenarioName=="duplicates") (0 until scene.childCount).map(scene::getChildAt).filterIsInstance<GravityAnchorView>().filter { it!==target }.forEach { it.onReady() }
        }
        scrollBackAction={ scroller.scrollTo(0,0) }
        scrollAction={ done -> scroller.scrollTo(0,px(if(scenarioName=="follow") 100f else 450f));done() }
        var previousWidth=0;var previousHeight=0
        scroller.viewTreeObserver.addOnGlobalLayoutListener(object: android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if(scroller.width<=0 || scroller.height<=0) return
                if(previousWidth==scroller.width && previousHeight==scroller.height) return
                previousWidth=scroller.width;previousHeight=scroller.height
                target.layoutParams=(target.layoutParams as FrameLayout.LayoutParams).apply { leftMargin=px(targetX(scroller.width/density));topMargin=px(targetY(scroller.height/density)) }
            }
        })
        setContentView(root)
    }

    private fun composeHost()=setContent {
        MaterialTheme {
            val scroll=rememberScrollState()
            val scope=rememberCoroutineScope()
            val largeText=resources.configuration.fontScale>1.5f
            scrollBackAction={ scope.launch { scroll.scrollTo(0) } }
            scrollAction={ done -> scope.launch { scroll.scrollTo(((if(scenarioName=="follow") 100 else 450)*resources.displayMetrics.density).roundToInt());done() } }
            val scene: @Composable (Modifier) -> Unit = { viewportModifier ->
                BoxWithConstraints(viewportModifier.onGloballyPositioned { composeViewportCoordinates=it }) {
                    val sceneHeight=maxHeight
                    val x=targetX(maxWidth.value).dp
                    val y=targetY(maxHeight.value).dp
                    Box(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        Box(Modifier.fillMaxWidth().height(sceneHeight*2).clickable { outsideTapCount++ }) {
                            if(scenarioName in listOf("scroll","follow")) Column {
                                repeat(28) { index -> Text("List row ${index+1}", Modifier.padding(14.dp)) }
                            }
                            if(targetPresent) GravityAnchorCompose(Modifier.offset(x=x,y=y).size(targetWidth.dp,targetHeight.dp),selector,page) { onReady ->
                                SideEffect { readyAction=onReady }
                                Button(onClick={ ledger="Host click received" },modifier=Modifier.fillMaxSize().onGloballyPositioned { composeTargetCoordinates=it }) { Text("Anchor") }
                            }
                            if(scenarioName in listOf("duplicates","queue")) key(duplicateVersion) { GravityAnchorCompose(
                                Modifier.offset(x=20.dp,y=90.dp).size(150.dp,48.dp),
                                if(scenarioName=="queue") selector+"-second" else selector,page
                            ) { onReady ->
                                Button(onClick=onReady,modifier=Modifier.fillMaxSize()) { Text("Second anchor") }
                            } }
                        }
                    }
                }
            }
            Column(Modifier.fillMaxSize().padding(8.dp)) {
                if(scenarioName=="flip-top") scene(Modifier.fillMaxWidth().weight(1f))
                Text("Tooltip: $scenarioName · Compose host")
                Row(if(largeText) Modifier.horizontalScroll(rememberScrollState()) else Modifier) {
                    Button(onClick=::ready,modifier=Modifier.testTag("ready")) { Text("Load") }
                    TextButton(onClick=::fetchExplicitly) { Text("Explicit fetch") }
                    TextButton(onClick=::dismiss) { Text("Dismiss") }
                }
                Row(if(largeText) Modifier.horizontalScroll(rememberScrollState()) else Modifier) {
                    TextButton(onClick=::scrollAnchor) { Text("Scroll") }
                    TextButton(onClick=::changeUser) { Text("Change user") }
                    TextButton(onClick=::rotate) { Text("Rotate") }
                    TextButton(onClick=if(scenarioName=="dialog") ::openDialog else ::nextScenario) { Text(if(scenarioName=="dialog") "Dialog" else "Next") }
                }
                if(scenarioName=="remove") TextButton(onClick=::removeAnchor) { Text("Remove anchor") }
                if(scenarioName=="duplicates") TextButton(onClick=::recreateDuplicate) { Text("Recreate second anchor") }
                if(scenarioName=="gate") TextButton(onClick={ advanceCampaign();fetchExplicitly() }) { Text("Replace campaign") }
                if(scenarioName=="queue") TextButton(onClick=::queueSecond) { Text("Queue second selector") }
                if(scenarioName=="rtl") TextButton(onClick=::toggleRtl) { Text(if(rtl) "RTL → LTR" else "LTR → RTL") }
                if(scenarioName in listOf("locked","presentation-lock")) TextButton(onClick=::togglePresentationLock) { Text(if(demoLocked) "Unlock — load automatically" else "Lock presentation") }
                if(scenarioName in listOf("scroll","follow")) TextButton(onClick=::scrollAnchorBack) { Text("Scroll back") }
                Text(ledger,maxLines=2)
                if(scenarioName!="flip-top") scene(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout=5000
            val input=BufferedInputStream(socket.getInputStream())
            fun line(): String { val text=StringBuilder();while(true) { val c=input.read();if(c<0 || c==10) break;if(c!=13) text.append(c.toChar()) };return text.toString() }
            val first=line();var size=0
            while(true) { val header=line();if(header.isEmpty()) break;if(header.startsWith("Content-Length:",true)) size=header.substringAfter(':').trim().toInt() }
            require(size in 0..1_048_576)
            val body=ByteArray(size);var read=0
            while(read<size) { val count=input.read(body,read,size-read);if(count<0) break;read+=count }
            requests += first+" "+body.toString(Charsets.UTF_8)
            Log.i("TooltipDemo", "request ${first.substringBefore("HTTP/").trim()}")
            val response=if(first.contains("/choose")) chooseResponse(body.toString(Charsets.UTF_8)) else "{\"campaigns\":[]}"
            val status=if(scenarioName=="recreation-pending" && first.contains("/visible_impression")) "503 Service Unavailable" else "200 OK"
            val bytes=response.toByteArray()
            socket.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray()+bytes)
        } catch(error: Exception) { if(!server.isClosed) Log.e("TooltipDemo","Local request failed",error) }
    }

    private fun chooseResponse(body: String): String {
        val data=JSONObject(body).optJSONArray("data") ?: JSONArray()
        val version=campaignVersion.get()
        val rootId=versionedContentId(version)
        val response=JSONArray()
        for(index in 0 until data.length()) {
            val requested=data.getJSONObject(index).optString("selector",selector)
            val selectorSuffix=if(requested==selector) "" else "-second"
            val direction=scenarioName.removePrefix("flip-").takeIf { it in listOf("top","bottom","left","right") } ?: "bottom"
            val variables=assets.open("tooltip-demo.json").bufferedReader().use { JSONObject(it.readText()) }
            val config=variables.getJSONObject("tooltipConfig")
                .put("position",direction).put("showBackdrop",scenarioName in listOf("backdrop","backdrop-fixed"))
                .put("dismissOnTapOutside",scenarioName !in listOf("outside-disabled","backdrop-fixed","accessibility","keyboard","gate","remove","queue","duplicates","rtl","presentation-lock"))
                .put("autoDismissSeconds",if(scenarioName=="auto-dismiss") 0.75 else if(scenarioName=="background-timer" || scenarioName=="replacement" && version==0) 2 else 0)
                .put("maxWidth",if(scenarioName=="max-width") 140 else 280)
            val trackingBase="http://127.0.0.1:${server.localPort}/tracking/$runId"+if(scenarioName in listOf("replacement","gate")) "/v$version" else ""
            val elements=variables.getJSONArray("elements")
            elements.getJSONObject(0).put("text","Tooltip $scenarioName"+(if(selectorSuffix.isNotEmpty()) " second" else "")+if(scenarioName in listOf("replacement","gate")) " v$version" else "")
            val paragraph=elements.getJSONObject(1)
            paragraph.put("text",paragraph.getString("text").repeat(when(scenarioName) { "flip-top"->6;"overflow"->40;"keyboard"->2;else->1 }))
            if(scenarioName=="body") elements.remove(2)
            if(scenarioName=="rtl") variables.put("positioning",JSONObject().put("direction","bottom").put("alignment","start").put("offset",8))
            val events=JSONArray()
            for((hook,event) in listOf("onLoad" to "load","onImpression" to "impression","onVisibleImpression" to "visible_impression","onClose" to "close")) {
                variables.put(hook,JSONObject().put("action",event))
                events.put(JSONObject().put("type",event).put("urls",JSONArray().put("$trackingBase/$event")))
            }
            if(scenarioName in listOf("open-step","late-step","open-step-no-close")) {
                variables.getJSONArray("elements")
                    .put(JSONObject().put("type","text-input").put("attributeName","ignored").put("placeholder","Unsupported tooltip input"))
                    .put(JSONObject().put("type","button").put("text","Open tooltip step").put("onClick",JSONObject().put("action","open_step").put("step",2).put("closeOnClick",scenarioName!="open-step-no-close")))
            }
            val content=JSONObject().put("contentId",rootId+selectorSuffix).put("contentType","native").put("deliveryMethod","tooltip").put("variables",variables).put("events",events)
            val contents=JSONArray().put(content)
            if(scenarioName in listOf("open-step","late-step","open-step-no-close")) {
                val destinationVariables=JSONObject().put("frameUI",variables.getJSONObject("frameUI"))
                    .put("elements",JSONArray()
                        .put(JSONObject().put("type","text").put("text","Tooltip destination").put("style",JSONObject().put("textColor","#ffffff")))
                        .put(JSONObject().put("type","button").put("text","Close tooltip step").put("onClick",JSONObject().put("action","close"))))
                contents.put(JSONObject().put("contentId","$contentId-step").put("contentType","native").put("deliveryMethod","modal").put("step",2).put("variables",destinationVariables).put("events",events))
            }
            val payload=JSONObject().put("campaignId","tooltip-$runId$selectorSuffix"+if(scenarioName in listOf("replacement","gate")) "-v$version" else "").put("experienceId","tooltip-example").put("variationId","tooltip-example").put("decisionId","tooltip-example").put("contents",contents)
            response.put(JSONObject().put("selector",requested).put("payload",JSONArray().put(payload)))
        }
        return JSONObject().put("data",response).toString()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("tooltipRunId",runId)
        outState.putInt("tooltipUserVersion",userVersion)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        lateStepRelease.complete(Unit)
        if(demoLocked) GravitySDK.instance.unlockPresentation()
        keyboardField=null
        composeTargetCoordinates=null;composeViewportCoordinates=null;nativeViewport=null
        dialog?.dismiss();dialog=null
        readyAction=null;scrollAction=null;scrollBackAction=null
        server.close();sockets.forEach { runCatching { it.close() } }
        super.onDestroy()
    }
}
