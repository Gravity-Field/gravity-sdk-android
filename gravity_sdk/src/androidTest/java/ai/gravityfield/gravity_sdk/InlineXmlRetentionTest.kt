package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineListView
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.compose.ui.platform.ComposeView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

internal object XmlRetentionFixture {
    var list = false
    var ready = false
    var mode = "idless"
    var revision = 0
    val composeRevision = mutableIntStateOf(0)
    var initialize: () -> Unit = {}
    var activity: WeakReference<InlineXmlRetentionActivity>? = null
    fun placement(context: android.content.Context, index: Int): View {
        val resource = if (mode == "selectors" && index == 1) { if (list) ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list_other else ai.gravityfield.gravity_sdk.test.R.layout.choose_batching_inline } else if (list) ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list else ai.gravityfield.gravity_sdk.test.R.layout.inline_context
        val page = PageContext(ContextType.OTHER, emptyList(), if (mode.startsWith("identical") || mode in listOf("selectors", "rules")) "/same" else "/slot-$index")
        val rules = listOf(RtRule("filter", emptyList(), id = if (mode in listOf("selectors", "contexts")) 0 else index))
        return LayoutInflater.from(context).inflate(resource, null).apply {
            id = when (mode) { "unique" -> 7100 + index; "duplicate", "replace", "androidViewReplace" -> 7100; else -> View.NO_ID }
            when (this) {
                is GravityInlineView -> { if (mode != "fragmentLateHidden") init(page); setRules(if (mode.startsWith("identicalCached")) null else if (mode.startsWith("identical")) listOf(RtRule("filter", emptyList())) else rules) }
                is GravityInlineListView -> { if (mode != "fragmentLateHidden") init(page); setRules(if (mode.startsWith("identicalCached")) null else if (mode.startsWith("identical")) listOf(RtRule("filter", emptyList())) else rules) }
            }
        }
    }
    fun layout(context: android.content.Context, revision: Int = this.revision): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val indices = when {
            mode == "emptyGeneration" && revision == 1 -> emptyList()
            mode == "beside" -> listOf(0)
            mode in listOf("replace", "androidViewReplace", "fragmentReplace", "backStack") -> listOf(revision)
            mode == "reorder" && revision > 0 -> listOf(1, 0)
            mode == "changed" && revision > 0 -> listOf(1, 2)
            mode in listOf("identicalChanged", "identicalCachedChanged") && revision > 0 -> listOf(0)
            else -> listOf(0, 1)
        }
        for (index in indices) addView(placement(context, index).apply { if (mode in listOf("hidden", "fragmentLateHidden") && revision > 0 && index == 1) visibility = View.GONE }, LinearLayout.LayoutParams((240 * resources.displayMetrics.density).toInt(), (140 * resources.displayMetrics.density).toInt()))
        if (mode == "beside") addView(ComposeView(context).apply { setContent { androidx.compose.material3.Text("Neighbour") } })
    }
}

class InlineXmlRetentionFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?) = XmlRetentionFixture.layout(requireContext(), if (XmlRetentionFixture.mode == "fragmentLateHidden") XmlRetentionFixture.revision else arguments?.getInt("revision") ?: XmlRetentionFixture.revision)
    override fun onViewCreated(view: View, state: Bundle?) {
        if (XmlRetentionFixture.mode == "fragmentLateHidden") (view as LinearLayout).let { root ->
            repeat(root.childCount) { index ->
                val page = PageContext(ContextType.OTHER, emptyList(), "/slot-$index")
                when (val placement = root.getChildAt(index)) {
                    is GravityInlineView -> placement.init(page)
                    is GravityInlineListView -> placement.init(page)
                }
            }
        }
    }
}

class InlineXmlRetentionDialog : DialogFragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?) = XmlRetentionFixture.layout(requireContext())
}

class InlineXmlRetentionActivity : FragmentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        XmlRetentionFixture.activity = WeakReference(this)
        XmlRetentionFixture.initialize()
        if (XmlRetentionFixture.ready) mount(state) else setContentView(FrameLayout(this))
    }
    override fun onResume() { super.onResume(); XmlRetentionFixture.activity = WeakReference(this) }
    fun mount(state: Bundle? = null) {
        if (XmlRetentionFixture.mode in listOf("fragment", "fragmentReplace", "backStack", "fragmentLateHidden")) {
            setContentView(FrameLayout(this).apply { id = 7200 })
            if (state == null) supportFragmentManager.beginTransaction().replace(7200, InlineXmlRetentionFragment().apply { arguments = Bundle().apply { putInt("revision", XmlRetentionFixture.revision) } }).commitNow()
        } else if (XmlRetentionFixture.mode.startsWith("androidView")) setContent {
            val revision = XmlRetentionFixture.composeRevision.intValue
            Column {
                if (XmlRetentionFixture.mode == "androidViewReplace") key(revision) {
                    AndroidView(factory = { XmlRetentionFixture.layout(it) }, modifier = Modifier.height(220.dp))
                } else AndroidView(factory = { XmlRetentionFixture.layout(it) })
            }
        } else if (XmlRetentionFixture.mode == "dialog") {
            setContentView(FrameLayout(this))
            if (state == null) InlineXmlRetentionDialog().showNow(supportFragmentManager, "inline-dialog")
        } else if (XmlRetentionFixture.mode == "recycler") setContentView(RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 2
                override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply { layoutParams = RecyclerView.LayoutParams((240 * resources.displayMetrics.density).toInt(), (140 * resources.displayMetrics.density).toInt()) }) {}
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    (holder.itemView as FrameLayout).apply { removeAllViews(); addView(XmlRetentionFixture.placement(context, position)) }
                }
            }
        }) else setContentView(XmlRetentionFixture.layout(this))
    }
}

@RunWith(Parameterized::class)
class InlineXmlRetentionTest(private val list: Boolean, private val mode: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "list={0}_{1}") fun cases() = listOf(false, true).flatMap { list ->
            listOf("idless", "duplicate", "beside", "unique", "reorder", "changed", "identical", "identicalChanged", "fragment", "replace", "androidView", "androidViewReplace", "fragmentReplace", "backStack", "dialog", "recycler", "emptyGeneration", "selectors", "contexts", "rules", "hidden", "activities", "identicalCached", "identicalCachedChanged", "fragmentLateHidden", "lostModel").map { arrayOf(list, it) }
        }
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    private fun rotate() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val old = XmlRetentionFixture.activity!!.get()!!
        assertTrue(ins.uiAutomation.setRotation(if (old.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) android.app.UiAutomation.ROTATION_FREEZE_90 else android.app.UiAutomation.ROTATION_FREEZE_0))
        compose.waitUntil(10000) { XmlRetentionFixture.activity!!.get()?.let { it !== old } == true }
    }
    @Test fun rotationsRetainEachSelectionWithoutSavedStateKeyCollisions() {
        awaitInlinePortrait(compose)
        val ins = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        server.chooseResponder = { body ->
            JSONArray().apply { repeat(body.getJSONArray("data").length()) { index ->
                val requested = body.getJSONArray("data").getJSONObject(index)
                val suffix = when (mode) { "selectors" -> " ${requested.getString(if (list) "group" else "selector")}"; "rules" -> " rule-${requested.getJSONArray("rules").getJSONObject(0).getInt("id")}"; else -> "" }
                val item = lifecycleResponse(server, "Selection ${body.getJSONObject("ctx").optString("location")}$suffix").getJSONObject(0)
                if (requested.has("selector")) item.put("selector", requested.getString("selector"))
                item.getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
                    .getJSONObject("variables").getJSONObject("frameUI").getJSONObject("container").getJSONObject("style").getJSONObject("size").put("height", 140)
                put(item)
            } }
        }
        var configured = false
        XmlRetentionFixture.ready = false; XmlRetentionFixture.list = list; XmlRetentionFixture.mode = mode; XmlRetentionFixture.revision = 0; XmlRetentionFixture.composeRevision.intValue = 0
        XmlRetentionFixture.initialize = {
            if (mode != "identicalCachedChanged" || !configured) {
                GravitySDK.instance.errorReportingEnabled = false
                GravitySDK.initialize(ins.targetContext, "xml-retention", "xml-retention", { events += it }, productViewBuilder = lifecycleProductBuilder)
                GravitySDK.instance.setOptions(null, null, server.url)
                GravitySDK.instance.setUser("owner", "session")
                configured = true
            }
        }
        fun impressions() = events.count { it is ContentImpressionEvent }
        fun counts() = listOf(server.recorded.count { it.path.endsWith("/choose") }, impressions(), events.count { it is ContentVisibleImpressionEvent }, events.count { it is ProductImpressionEvent }, server.recorded.count { it.path == "/impression" }, server.recorded.count { it.path == "/visible" }, server.recorded.count { it.path.startsWith("/product/") })
        try {
            ActivityScenario.launch(InlineXmlRetentionActivity::class.java).use { scenario ->
                ins.uiAutomation.waitForIdle(500, 5000)
                scenario.onActivity { XmlRetentionFixture.ready = true; it.mount() }
                var originalActivity: WeakReference<InlineXmlRetentionActivity>? = null
                var originalView: WeakReference<View>? = null
                if (mode == "idless") scenario.onActivity { activity ->
                    fun find(view: View): View? {
                        if (view is GravityInlineView || view is GravityInlineListView) return view
                        if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
                        return null
                    }
                    originalActivity = WeakReference(activity)
                    originalView = WeakReference(find(activity.window.decorView)!!)
                }
                val copies = if (mode in listOf("beside", "replace", "androidViewReplace", "fragmentReplace", "backStack")) 1 else 2
                try {
                    compose.waitUntil(10000) {
                        if (mode.startsWith("identicalCached")) impressions() >= 1 && events.count { it is ContentVisibleImpressionEvent } >= 1 && events.count { it is ProductImpressionEvent } >= 2
                        else impressions() == copies && events.count { it is ContentVisibleImpressionEvent } == copies && events.count { it is ProductImpressionEvent } == copies * 2
                    }
                } catch (error: Throwable) { throw AssertionError("initial $list/$mode actual=${counts()}", error) }
                observeInlineBatch(compose) {}
                if (mode in listOf("replace", "androidViewReplace", "fragmentReplace", "backStack")) {
                    XmlRetentionFixture.revision = 1
                    scenario.onActivity {
                        when (mode) {
                            "androidViewReplace" -> XmlRetentionFixture.composeRevision.intValue = 1
                            "fragmentReplace", "backStack" -> {
                                val transaction = it.supportFragmentManager.beginTransaction().replace(7200, InlineXmlRetentionFragment().apply { arguments = Bundle().apply { putInt("revision", 1) } })
                                if (mode == "backStack") { transaction.addToBackStack("previous").commit(); it.supportFragmentManager.executePendingTransactions() }
                                else transaction.commitNow()
                            }
                            else -> it.setContentView(XmlRetentionFixture.layout(it))
                        }
                    }
                    compose.waitUntil(10000) { impressions() == 2 && events.count { it is ProductImpressionEvent } == 4 }
                    observeInlineBatch(compose) {}
                }
                val before = counts()
                XmlRetentionFixture.revision = 1
                var wanted = before
                repeat(4) { turn ->
                    if (turn == 0 && mode == "lostModel") {
                        // Process death / Don't keep activities restores tokens without retained data.
                        scenario.onActivity { it.viewModelStore.clear() }
                        wanted = before.mapIndexed { index, count -> count + if (index in listOf(3, 6)) 4 else 2 }
                    }
                    if (turn == 1 && mode == "emptyGeneration") {
                        wanted = before.mapIndexed { index, count -> count + if (index in listOf(3, 6)) 2 else 1 }
                    }
                    if (turn == 0 && mode == "changed") {
                        // A genuinely new selection loads; changed equal cohorts use the base cache path.
                        val extra = 1
                        wanted = before.mapIndexed { index, count -> count + if (index in listOf(3, 6)) extra * 2 else extra }
                    }
                    rotate()
                    try { compose.waitUntil(10000) { counts() == wanted } } catch (error: Throwable) { throw AssertionError("$list/$mode turn=$turn expected=$wanted actual=${counts()}", error) }
                    observeInlineBatch(compose) { assertEquals("$list/$mode rotation $turn", wanted, counts()) }
                    if (mode !in listOf("selectors", "rules", "emptyGeneration") && !mode.startsWith("identical")) {
                        val indices = when (mode) { "hidden", "fragmentLateHidden" -> listOf(0); "beside" -> listOf(0); "replace", "androidViewReplace", "fragmentReplace", "backStack" -> listOf(1); "changed" -> listOf(1, 2); else -> listOf(0, 1) }
                        indices.forEach { compose.onAllNodesWithText("Selection /slot-$it").assertCountEquals(1) }
                    }
                    if (mode == "selectors") {
                        (if (list) listOf("impressions", "other-impressions") else listOf("context-slot", "view-slot")).forEach {
                            compose.onAllNodesWithText("Selection /same $it").assertCountEquals(1)
                        }
                    }
                    if (mode == "rules") repeat(2) { compose.onAllNodesWithText("Selection /same rule-$it").assertCountEquals(1) }
                    if (mode == "emptyGeneration") XmlRetentionFixture.revision = 2
                }
                if (mode in listOf("hidden", "fragmentLateHidden")) {
                    scenario.onActivity { activity ->
                        fun show(view: View) { view.visibility = View.VISIBLE; if (view is ViewGroup) for (index in 0 until view.childCount) show(view.getChildAt(index)) }
                        show(activity.window.decorView)
                    }
                    observeInlineBatch(compose) { assertEquals(wanted, counts()) }
                }
                if (mode == "activities") {
                    val first = XmlRetentionFixture.activity!!.get()!!
                    scenario.onActivity { it.startActivity(android.content.Intent(it, InlineXmlRetentionActivity::class.java)) }
                    compose.waitUntil(10000) { XmlRetentionFixture.activity!!.get() !== first && impressions() == wanted[1] + 2 && events.count { it is ProductImpressionEvent } == wanted[3] + 4 }
                    ins.runOnMainSync { XmlRetentionFixture.activity!!.get()!!.finish() }
                    compose.waitUntil(10000) { XmlRetentionFixture.activity!!.get() === first }
                    wanted = wanted.mapIndexed { index, count -> count + if (index in listOf(3, 6)) 4 else 2 }
                    observeInlineBatch(compose) { assertEquals(wanted, counts()) }
                }
                if (mode == "backStack") {
                    scenario.onActivity { assertTrue(it.supportFragmentManager.popBackStackImmediate()) }
                    wanted = wanted.mapIndexed { index, count -> count + if (index in listOf(3, 6)) 2 else 1 }
                    compose.waitUntil(10000) { counts() == wanted }
                    compose.onAllNodesWithText("Selection /slot-0").assertCountEquals(1)
                    scenario.recreate()
                    observeInlineBatch(compose) { assertEquals(wanted, counts()) }
                }
                if (mode == "idless") {
                    compose.waitUntil(10000) {
                        // Android 14's System.gc alone can defer collection; drain ContextImpl finalizers.
                        Runtime.getRuntime().gc()
                        System.runFinalization()
                        Runtime.getRuntime().gc()
                        originalActivity!!.get() == null && originalView!!.get() == null
                    }
                }
                android.util.Log.i("InlineXmlRetention", "$list/$mode before=$before after=${counts()}")
            }
        } finally {
            ins.runOnMainSync { GravitySDK.instance.dispose(); XmlRetentionFixture.initialize = {}; XmlRetentionFixture.activity = null }
            server.stop()
            ins.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
