package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.*
import android.content.Context
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.activity.ComponentDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

/** Review probe: logs [choose, ordinary, visible, product] after each step; compares post-start increments with the approved base unless recording controls. */
class InlineXmlReviewActivity : FragmentActivity() {
    companion object { var build: (InlineXmlReviewActivity) -> View = { FrameLayout(it) }; var current: InlineXmlReviewActivity? = null }
    override fun onCreate(b: Bundle?) { super.onCreate(b); current = this; setContentView(build(this)) }
}
class InlineXmlReviewFragment : Fragment() {
    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View = FrameLayout(requireContext())
}

@RunWith(Parameterized::class)
class InlineXmlReviewRegressionTest(private val list: Boolean, private val rules: Boolean, private val mode: String) {
    companion object { @JvmStatic @Parameterized.Parameters(name = "list={0}_rules={1}_{2}") fun cases() =
        listOf(false, true).flatMap { l -> listOf(false, true).flatMap { r -> listOf("addedOneByOne", "rows", "rowsScroll", "uniqueCount", "uniqueOneByOne", "uniqueDetached", "uniqueLateSecondRecreate", "samePlaceReplaced", "stressBind", "attachCost", "sharedNeighbourGone", "idlessNeighbourGone").map { arrayOf(l, r, it) } } } }
    @get:Rule val configuration = SdkConfigurationRule()
    private val ins = InstrumentationRegistry.getInstrumentation()
    private fun page(i: Int) = PageContext(ContextType.OTHER, emptyList(), "/p$i")
    private fun set(v: View, p: Int) { val r = if (rules) listOf(RtRule("filter", emptyList(), id = 1)) else null
        when (v) { is GravityInlineView -> { v.setRules(r); v.init(page(p)) }; is GravityInlineListView -> { v.setRules(r); v.init(page(p)) } } }
    private fun inline(c: Context, p: Int = 0, viewId: Int = View.NO_ID): View = LayoutInflater.from(c).inflate(
        if (list) ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list else ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null).apply { id = viewId; set(this, p) }
    private fun lp(c: Context) = LinearLayout.LayoutParams((240 * c.resources.displayMetrics.density).toInt(), (100 * c.resources.displayMetrics.density).toInt())

    @Test fun probe() {
        check(ins.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0))
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        server.chooseResponder = { body -> JSONArray().apply { repeat(body.getJSONArray("data").length()) { i ->
            val req = body.getJSONArray("data").getJSONObject(i); val item = lifecycleResponse(server, if (mode.endsWith("NeighbourGone")) "Selection " + body.getJSONObject("ctx").getString("location") else "Lifecycle").getJSONObject(0)
            if (req.has("selector")) item.put("selector", req.getString("selector"))
            item.getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0).getJSONObject("variables").getJSONObject("frameUI").getJSONObject("container").getJSONObject("style").getJSONObject("size").put("height", 100)
            put(item) } } }
        ins.runOnMainSync {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(ins.targetContext, "rx", "rx", { events += it }, productViewBuilder = lifecycleProductBuilder)
            GravitySDK.instance.setOptions(null, null, server.url); GravitySDK.instance.setUser("owner", "session")
        }
        fun items() = server.recorded.filter { it.path.endsWith("/choose") }.sumOf { it.body.getJSONArray("data").length() }
        fun counts() = listOf(items(), events.count { it is ContentImpressionEvent }, events.count { it is ContentVisibleImpressionEvent }, events.count { it is ProductImpressionEvent })
        val trail = mutableListOf<String>()
        val violations = mutableListOf<String>()
        fun snap(label: String) { var last = counts(); var since = System.currentTimeMillis(); val end = since + 8000
            while (System.currentTimeMillis() < end) { Thread.sleep(50); val n = counts(); if (n != last) { last = n; since = System.currentTimeMillis() } else if (System.currentTimeMillis() - since > 1300) break }
            trail += "$label=$last"
            if (InstrumentationRegistry.getArguments().getString("reviewRecordOnly") != "true" && mode != "attachCost") {
                if (mode == "rowsScroll" || mode.endsWith("NeighbourGone")) {
                    val loads = if (mode == "rowsScroll") { 4 * (if (rules) maxOf(1, trail.size - 1) else minOf(2, maxOf(1, trail.size - 1))) } else 2
                    val expected = listOf(loads, loads, loads, loads * 2)
                    if (last != expected) violations += "$list/$rules/$mode $label expected=$expected actual=$last"
                    return
                }
                val baseline = org.json.JSONObject(ins.context.assets.open("inline-xml-review-limits.json").bufferedReader().use { it.readText() }).getJSONArray("$list/$rules/$mode")
                val step = trail.size - 1
                val first = baseline.getJSONArray(0)
                val expected = baseline.getJSONArray(step)
                val initial = trail.first().substringAfter("=").let { org.json.JSONArray(it) }
                repeat(4) { counter ->
                    if (last[counter] - initial.getInt(counter) > expected.getInt(counter) - first.getInt(counter)) violations += "$list/$rules/$mode $label counter=$counter base=$expected actual=$last"
                }
            }
        }
        lateinit var root: LinearLayout
        var initial: (LinearLayout) -> Unit = {}
        InlineXmlReviewActivity.build = { a -> LinearLayout(a).apply { orientation = 1; root = this; initial(this) } }
        fun add(p: Int = 0, id: Int = View.NO_ID): View { lateinit var v: View; ins.runOnMainSync { v = inline(root.context, p, id); root.addView(v, lp(root.context)) }; return v }
        try { ActivityScenario.launch(InlineXmlReviewActivity::class.java).use { s ->
            ins.uiAutomation.waitForIdle(500, 5000)
            when (mode) {
                "single" -> { add(); snap("start"); initial = { it.addView(inline(it.context), lp(it.context)) }; repeat(2) { s.recreate(); snap("recreate") } }
                // one identical placement retained, then further identical ones appear later in the same Activity
                "addedOneByOne" -> { add(); snap("start"); initial = { it.addView(inline(it.context), lp(it.context)) }; s.recreate(); snap("recreate"); repeat(3) { add(); snap("add") } }
                // replaced by a new instance (pager/tab/rebind) after two equal ones were retained
                "samePlaceReplaced" -> { add(); add(); snap("start"); initial = { r -> repeat(2) { r.addView(inline(r.context), lp(r.context)) } }; s.recreate(); snap("recreate")
                    repeat(3) { ins.runOnMainSync { root.removeAllViews() }; add(); snap("reopen") } }
                "rows", "rowsScroll" -> {
                    lateinit var rv: RecyclerView
                    initial = { r -> rv = RecyclerView(r.context).apply { layoutManager = LinearLayoutManager(context).apply { if (mode == "rowsScroll") isItemPrefetchEnabled = false }
                        if (mode == "rowsScroll") { setItemViewCacheSize(0); itemAnimator = null }
                        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                        override fun getItemCount() = if (mode == "rows") 4 else 30
                        override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(FrameLayout(p.context).apply { layoutParams = RecyclerView.LayoutParams(lp(p.context)) }) {}
                        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) { (h.itemView as FrameLayout).apply { removeAllViews()
                            // Distinct row contexts make each load one choose item regardless of batching.
                            if (mode == "rowsScroll") addView(inline(context, i), FrameLayout.LayoutParams(-1, -1))
                            else addView(inline(context)) } } } }
                        // Four whole rows: no fifth placement can cross the visibility threshold at the edge.
                        r.addView(rv, LinearLayout.LayoutParams(-1, if (mode == "rowsScroll") lp(r.context).height * 4 else -1)) }
                    ins.runOnMainSync { initial(root) }; snap("start"); s.recreate(); snap("recreate")
                    if (mode == "rowsScroll") repeat(3) { n -> ins.runOnMainSync { (rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(if (n % 2 == 0) 26 else 0, 0) }; snap("scroll") } else { s.recreate(); snap("recreate") } }
                "sharedNeighbourGone", "idlessNeighbourGone" -> {
                    val viewId = if (mode == "sharedNeighbourGone") 8001 else View.NO_ID
                    fun mount(r: LinearLayout, indices: List<Int>) { indices.forEach { index ->
                        r.addView(inline(r.context, index, viewId).apply { tag = index }, lp(r.context))
                    } }
                    fun texts(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
                        node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { it.text } + node.children.flatMap(::texts)
                    fun shown(v: View): List<String> =
                        (if (v is androidx.compose.ui.node.RootForTest) texts(v.semanticsOwner.unmergedRootSemanticsNode) else emptyList()) +
                            (if (v is ViewGroup) (0 until v.childCount).flatMap { shown(v.getChildAt(it)) } else emptyList())
                    fun content() = ins.runOnMainSync { repeat(root.childCount) { index ->
                        val placement = root.getChildAt(index)
                        assertEquals(listOf("Selection /p${placement.tag}"), shown(placement).filter { it.startsWith("Selection ") })
                    } }
                    ins.runOnMainSync { mount(root, listOf(0, 1)) }; snap("start"); content()
                    var revision = 0
                    initial = { r -> revision++; mount(r, if (revision % 2 == 1) listOf(1) else listOf(0, 1)) }
                    repeat(6) { s.recreate(); snap("recreate"); content() }
                }
                // unique ids; one equal placement in portrait, two in landscape
                "uniqueCount" -> { add(id = 8001); snap("start"); repeat(4) { n -> initial = { r -> repeat(if (n % 2 == 0) 2 else 1) { i -> r.addView(inline(r.context, 0, 8001 + i), lp(r.context)) } }; s.recreate(); snap(if (n % 2 == 0) "two" else "one") } }
                // unique ids; two equal placements, attached in separate frames after recreation
                "uniqueOneByOne" -> { add(id = 8001); add(id = 8002); snap("start"); s.recreate(); add(id = 8001); snap("first"); add(id = 8002); snap("second") }
                // unique ids, different contexts; the second tab is detached but alive during recreation
                "uniqueDetached" -> { add(1, 8001); val b = add(2, 8002); snap("start"); ins.runOnMainSync { root.removeView(b) }; s.recreate(); add(1, 8001); snap("recreate"); add(2, 8002); snap("tabShown") }
                // placement is attached only after host data arrives; a second recreation happens before that
                "uniqueLateSecondRecreate" -> { add(1, 8001); snap("start"); s.recreate(); s.recreate(); add(1, 8001); snap("attached") }
                // a live View is moved from the Activity into a Fragment's view and back
                "moveOwner" -> { val v = add(1, 8001); snap("start"); s.onActivity { a -> val box = FrameLayout(a).apply { id = 8100 }; root.addView(box, LinearLayout.LayoutParams(-1, 600)); a.supportFragmentManager.beginTransaction().replace(8100, InlineXmlReviewFragment()).commitNow() }
                    ins.waitForIdleSync(); ins.runOnMainSync { root.removeView(v); (InlineXmlReviewActivity.current!!.supportFragmentManager.findFragmentById(8100)!!.view as FrameLayout).addView(v, FrameLayout.LayoutParams(lp(root.context))) }; snap("intoFragment")
                    ins.runOnMainSync { (v.parent as ViewGroup).removeView(v); root.addView(v, lp(root.context)) }; snap("back") }
                // recycled View rebound to another context while detached (RecyclerView prefetch), attached a few frames later
                "bindDetached" -> { val v = add(1); snap("start"); repeat(3) { n -> ins.runOnMainSync { root.removeView(v); set(v, 10 + n) }; Thread.sleep(200); ins.runOnMainSync { root.addView(v, lp(root.context)) }; snap("rebind") } }
                "stoppedThenRecreated" -> { add(1, 8001); snap("start"); s.moveToState(Lifecycle.State.CREATED); s.moveToState(Lifecycle.State.RESUMED); snap("resumed"); initial = { it.addView(inline(it.context, 1, 8001), lp(it.context)) }; s.recreate(); snap("recreate") }
                "addedWhileStopped" -> { s.moveToState(Lifecycle.State.CREATED); add(1, 8001); s.moveToState(Lifecycle.State.RESUMED); snap("start"); initial = { it.addView(inline(it.context, 1, 8001), lp(it.context)) }; s.recreate(); snap("recreate"); initial = {}; s.recreate(); s.recreate(); initial = { it.addView(inline(it.context, 1, 8001), lp(it.context)) }; s.recreate(); snap("afterEmpty") }
                "dialog" -> { lateinit var d: ComponentDialog; fun show() = ins.runOnMainSync { d = ComponentDialog(InlineXmlReviewActivity.current!!); d.setContentView(inline(d.context, 1, 8001), ViewGroup.LayoutParams(lp(root.context))); d.show() }
                    show(); snap("start"); ins.runOnMainSync { d.dismiss() }; s.recreate(); show(); snap("recreate"); ins.runOnMainSync { d.dismiss() } }
                "earlyRecreate" -> { initial = { it.addView(inline(it.context, 1, 8001), lp(it.context)) }; s.recreate(); s.recreate(); snap("start") }
                // 30 rebinds while detached, attached after 20..210 ms; one request per rebind is expected
                "stressBind" -> { val v = add(1); snap("start"); repeat(30) { n -> ins.runOnMainSync { root.removeView(v); set(v, 100 + n) }; Thread.sleep(20L + (n % 20) * 10); ins.runOnMainSync { root.addView(v, lp(root.context)) }; Thread.sleep(800) }; snap("after30") }
                // synchronous cost of attaching one new placement to a window with about 1500 views
                "attachCost" -> { ins.runOnMainSync { repeat(50) { var box: ViewGroup = FrameLayout(root.context).also { b -> root.addView(b, LinearLayout.LayoutParams(-1, 1)) }; repeat(8) { box = FrameLayout(root.context).also { n -> box.addView(n) } }; repeat(20) { box.addView(View(root.context)) } } }
                    ins.waitForIdleSync(); val times = mutableListOf<Long>(); repeat(30) { n -> ins.runOnMainSync { val v = inline(root.context, n); val t = System.nanoTime(); root.addView(v, 0, lp(root.context)); times += (System.nanoTime() - t) / 1000 }; ins.waitForIdleSync(); ins.runOnMainSync { root.removeViewAt(0) } }
                    times.sort(); trail += "attachMicros median=${times[15]} p90=${times[27]}" }
                "differentPages" -> { add(1, 8001); add(2, 8002); snap("start"); s.recreate(); add(1, 8001); snap("first"); add(2, 8002); snap("second") }
            }
            assertTrue(violations.joinToString("\n"), violations.isEmpty())
        } } catch (e: Throwable) { trail += "THREW $e"; throw e } finally {
            android.util.Log.i("ReviewXml", "list=$list rules=$rules $mode $trail")
            ins.runOnMainSync { GravitySDK.instance.dispose(); InlineXmlReviewActivity.build = { FrameLayout(it) }; InlineXmlReviewActivity.current = null }
            server.stop(); ins.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
