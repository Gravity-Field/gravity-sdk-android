package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.*
import android.content.Intent
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

class InlineVisibilityRecoveryActivity : ComponentActivity() {
    companion object { var build: (InlineVisibilityRecoveryActivity) -> View = { View(it) } }
    override fun onCreate(b: Bundle?) { super.onCreate(b); setContentView(build(this)) }
}
class InlineVisibilityCoverActivity : ComponentActivity() {
    companion object { @Volatile var current: InlineVisibilityCoverActivity? = null }
    override fun onCreate(b: Bundle?) { super.onCreate(b); current = this; setContentView(View(this)) }
}

@RunWith(Parameterized::class)
class InlineVisibilityRecoveryTest(private val host: String) {
    companion object { @JvmStatic @Parameterized.Parameters(name = "{0}") fun hosts() = listOf(arrayOf("compose"), arrayOf("view")) }
    @get:Rule val configuration = SdkConfigurationRule()
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val events = CopyOnWriteArrayList<TrackingEvent>()
    private val server = RecordingServer().also { it.start() }
    private val page = PageContext(ContextType.OTHER, emptyList(), "/probe")
    private var gate: java.util.concurrent.CountDownLatch? = null
    private fun visible() = events.count { it is ContentVisibleImpressionEvent }
    private fun impressions() = events.count { it is ContentImpressionEvent }
    private fun wire() = server.recorded.count { it.path == "/visible" }
    private fun chooses() = server.recorded.count { it.path.endsWith("/choose") }
    private fun main(f: () -> Unit) = ins.runOnMainSync(f)
    private fun until(ms: Long = 6000, f: () -> Boolean): Boolean { val e = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < e) { if (f()) return true; Thread.sleep(20) }; return f() }
    private fun log(s: String) = android.util.Log.i("InlineVisibilityRecovery", "$host $s visible=${visible()} impressions=${impressions()} wire=${wire()} choose=${chooses()}")

    @Before fun setup() {
        val data = JSONArray("""[{"payload":[{"campaignId":"s","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"c","contentType":"native","deliveryMethod":"inline","events":[{"type":"visible_impression","urls":["${server.url}/visible"]}],"variables":{"onVisibleImpression":{"action":"visible_impression"},"frameUI":{"container":{"style":{"size":{"width":100,"height":100}}}},"elements":[{"type":"text","text":"Probe"}]}}]}]}]""")
        server.chooseData = data
        server.chooseResponder = { gate?.await(); data }
        main {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(ins.targetContext, "local-probe", "local-probe", { events += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
        }
    }
    @After fun down() { gate?.countDown(); main { GravitySDK.instance.dispose(); InlineVisibilityRecoveryActivity.build = { View(it) }; InlineVisibilityCoverActivity.current = null }; server.stop() }

    private fun inline(a: android.content.Context): View =
        if (host == "compose") ComposeView(a).apply { setContent { GravityInlineCompose(Modifier.fillMaxWidth().height(100.dp), "context-slot", page, null) } }
        else (LayoutInflater.from(a).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null) as GravityInlineView).apply { init(page) }
    private fun lp(h: Int = 300) = LinearLayout.LayoutParams(-1, h)

    private fun cover(s: ActivityScenario<InlineVisibilityRecoveryActivity>) {
        InlineVisibilityCoverActivity.current = null
        s.onActivity { it.startActivity(Intent(it, InlineVisibilityCoverActivity::class.java)) }
        assertTrue(until { InlineVisibilityCoverActivity.current?.lifecycle?.currentState == Lifecycle.State.RESUMED }); Thread.sleep(700)
    }
    private fun uncover() { main { InlineVisibilityCoverActivity.current!!.finish(); InlineVisibilityCoverActivity.current!!.overridePendingTransition(0, 0) } }

    /** Content arrives under a translucent activity (a runtime permission dialog). */
    @Test fun loadWhilePaused() {
        gate = java.util.concurrent.CountDownLatch(1)
        InlineVisibilityRecoveryActivity.build = { a -> FrameLayout(a).apply { addView(inline(a), FrameLayout.LayoutParams(-1, 300)) } }
        ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use { s ->
            assertTrue(until { chooses() == 1 }); cover(s)
            gate!!.countDown(); assertTrue(until { events.any { it is ContentLoadEvent } }); Thread.sleep(1500)
            log("loadWhilePaused covered"); uncover(); Thread.sleep(4000); log("loadWhilePaused after")
            assertEquals(1, visible()); assertEquals(1, wire())
        }
    }
    /** Visible, but another activity comes before the 500 ms batch. */
    @Test fun pausedBeforeBatch() {
        InlineVisibilityRecoveryActivity.build = { a -> FrameLayout(a).apply { addView(inline(a), FrameLayout.LayoutParams(-1, 300)) } }
        ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use { s ->
            assertTrue(until { events.any { it is ContentLoadEvent } })
            cover(s); Thread.sleep(800); log("pausedBeforeBatch covered"); uncover(); Thread.sleep(4000); log("pausedBeforeBatch after")
            assertEquals(1, visible()); assertEquals(1, wire())
        }
    }
    /** ViewPager2: an offscreen page is STARTED; the settled one becomes RESUMED after the last scroll frame. */
    @Test fun pagerLifecycle() {
        lateinit var owner: LifecycleOwner; lateinit var reg: LifecycleRegistry; lateinit var root: FrameLayout
        InlineVisibilityRecoveryActivity.build = { a ->
            owner = object : LifecycleOwner { override val lifecycle get() = reg }
            reg = LifecycleRegistry(owner).apply { currentState = Lifecycle.State.STARTED }
            root = FrameLayout(a)
            root.addView(FrameLayout(a).apply { setViewTreeLifecycleOwner(owner); addView(inline(a), FrameLayout.LayoutParams(-1, 300)); translationX = 5000f })
            root
        }
        ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use {
            assertTrue(until { events.any { it is ContentLoadEvent } }); Thread.sleep(1500); log("pager offscreen")
            main { root.getChildAt(0).translationX = 0f }; Thread.sleep(300)
            main { reg.currentState = Lifecycle.State.RESUMED }; Thread.sleep(4000); log("pager settled")
            assertEquals(1, visible()); assertEquals(1, wire())
        }
    }
    /** Hidden tab then shown, below the fold then scrolled in. */
    @Test fun hiddenTabAndFold() {
        lateinit var tab: View; lateinit var scroll: ScrollView
        InlineVisibilityRecoveryActivity.build = { a -> scroll = ScrollView(a).apply { addView(LinearLayout(a).apply { orientation = 1
            addView(View(a), lp(6000)); tab = FrameLayout(a).apply { visibility = View.GONE; addView(inline(a), FrameLayout.LayoutParams(-1, 300)) }; addView(tab, lp()); addView(View(a), lp(6000)) }) }; scroll }
        ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use {
            main { tab.visibility = View.VISIBLE }
            assertTrue(until { events.any { it is ContentLoadEvent } }); Thread.sleep(1500); log("fold"); assertEquals(0, visible())
            main { tab.visibility = View.GONE; scroll.scrollTo(0, 5700) }; Thread.sleep(1200); assertEquals(0, visible())
            main { tab.visibility = View.VISIBLE }; Thread.sleep(1500); log("shown"); assertEquals(1, visible())
            repeat(3) { main { scroll.scrollTo(0, 0) }; Thread.sleep(700); main { scroll.scrollTo(0, 5700) }; Thread.sleep(700) }
            assertEquals(1, visible()); assertEquals(1, wire()); assertEquals(1, wire())
        }
    }
    /** Two live placements of the same selector and context. */
    @Test fun twoPlacements() {
        InlineVisibilityRecoveryActivity.build = { a -> LinearLayout(a).apply { orientation = 1; addView(inline(a), lp()); addView(inline(a), lp()) } }
        ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use { assertTrue(until { impressions() >= if (host == "view") 1 else 2 }); Thread.sleep(2000); log("two"); assertEquals(if (host == "view") 1 else 2, visible()); if (host == "view") { assertEquals(1, chooses()); assertEquals(1, wire()); assertEquals(1, impressions()) } }
    }
    /** RecyclerView/pager/back stack: a new placement instance restores the SDK cache, with no new load. */
    @Test fun newInstanceSameSelector() {
        lateinit var root: FrameLayout
        InlineVisibilityRecoveryActivity.build = { a -> FrameLayout(a).also { root = it; it.addView(inline(a), FrameLayout.LayoutParams(-1, 300)) } }
        ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use {
            assertTrue(until { visible() == 1 }); log("instance1")
            repeat(2) { main { root.removeAllViews() }; Thread.sleep(400); main { root.addView(inline(root.context), FrameLayout.LayoutParams(-1, 300)) }; Thread.sleep(2000); log("instance again") }
            assertEquals("one visible impression per content load", chooses(), visible())
            if (host == "view") { assertEquals(1, chooses()); assertEquals(1, wire()); assertEquals(1, impressions()) }
        }
    }
    /** Detach and reattach before and after counting; callbacks stop on an idle screen. */
    @Test fun detachAndIdle() {
        lateinit var root: FrameLayout; lateinit var v: View
        InlineVisibilityRecoveryActivity.build = { a -> FrameLayout(a).also { root = it; v = inline(a); it.addView(v, FrameLayout.LayoutParams(-1, 300)) } }
        ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use {
            assertTrue(until { events.any { it is ContentLoadEvent } })
            main { root.removeView(v) }; Thread.sleep(1200); log("detached"); val before = visible()
            main { root.addView(v) }; Thread.sleep(2500); log("reattached $before"); assertEquals(1, visible())
            val f = Class.forName("ai.gravityfield.gravity_sdk.ui.InlineVisibilityBatch").getDeclaredField("pending").apply { isAccessible = true }
            Thread.sleep(1000)
            var frames = 0; val l = ViewTreeObserver.OnPreDrawListener { frames++; true }
            main { root.viewTreeObserver.addOnPreDrawListener(l) }; Thread.sleep(2000)
            main { root.viewTreeObserver.removeOnPreDrawListener(l) }
            assertEquals(0, (f.get(null) as Map<*, *>).size); assertEquals(0, frames)
        }
    }
}
