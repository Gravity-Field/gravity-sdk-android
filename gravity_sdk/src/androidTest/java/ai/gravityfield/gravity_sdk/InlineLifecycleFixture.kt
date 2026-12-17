package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.*
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.MainCoroutineDispatcher
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

internal object InlineLifecycleFixture {
    var host = "compose"
    var initializeOnCreate: (() -> Unit)? = null
    val ready = mutableStateOf(false)
    val tick = mutableIntStateOf(0)
    val page = mutableStateOf(originalPage())
    fun originalPage() = PageContext(ContextType.OTHER, emptyList(), "/lifecycle")
    fun reset(host: String) {
        this.host = host
        initializeOnCreate = null
        ready.value = false
        tick.intValue = 0
        page.value = originalPage()
    }
}

class InlineLifecycleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        InlineLifecycleFixture.initializeOnCreate?.invoke()
        setContent {
            val tick = InlineLifecycleFixture.tick.intValue
            val page = InlineLifecycleFixture.page.value.copy(data = InlineLifecycleFixture.page.value.data.toList())
            Box(Modifier.height(if (tick >= 0) 220.dp else 221.dp)) {
                if (InlineLifecycleFixture.ready.value) when (InlineLifecycleFixture.host) {
                    "compose" -> GravityInlineCompose(Modifier, "context-slot", page, null)
                    "view" -> {
                        val previous = remember { arrayOfNulls<PageContext>(1) }
                        AndroidView(factory = { context ->
                            (LayoutInflater.from(context).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null) as GravityInlineView).apply { id = 4101; init(page); previous[0] = page }
                        }, update = { view ->
                            if (previous[0] != page) { previous[0] = page; view.init(page) }
                        })
                    }
                    "list" -> {
                        val previous = remember { arrayOfNulls<PageContext>(1) }
                        AndroidView(factory = { context ->
                            (LayoutInflater.from(context).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list, null) as GravityInlineListView).apply { id = 4102; init(page); previous[0] = page }
                        }, update = { view ->
                            if (previous[0] != page) { previous[0] = page; view.init(page) }
                        })
                    }
                }
            }
        }
    }
}

/** Gate the acceptance check after the IO result has been read, including null failures. */
internal class InlineLifecycleGate : MainCoroutineDispatcher() {
    private val handler = Handler(Looper.getMainLooper())
    private val pending = mutableListOf<Runnable>()
    @Volatile private var armed = false
    private var entered = CountDownLatch(1)
    private var completed = CountDownLatch(1)
    override val immediate: MainCoroutineDispatcher get() = this
    override fun isDispatchNeeded(context: CoroutineContext) = Looper.myLooper() != Looper.getMainLooper()
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val acceptance = block.toString().contains("InlineContentLoaderKt\$loadInlineContent\$accepted\$1")
        synchronized(pending) {
            if (armed && acceptance) {
                pending += Runnable { try { block.run() } finally { completed.countDown() } }
                entered.countDown()
            } else handler.post(block)
        }
    }
    fun arm() = synchronized(pending) {
        check(pending.isEmpty())
        entered = CountDownLatch(1); completed = CountDownLatch(1); armed = true
    }
    fun await() = check(entered.await(8, TimeUnit.SECONDS)) { "Inline load did not reach acceptance" }
    fun release() = synchronized(pending) {
        armed = false
        pending.forEach { handler.post(it) }
        pending.clear()
    }
    fun awaitApplied() = check(completed.await(8, TimeUnit.SECONDS)) { "Inline result was not applied" }
}

internal fun lifecycleResponse(server: RecordingServer, label: String = "Lifecycle", kind: String = "grid"): JSONArray {
    val result = JSONArray("""[{"payload":[{"campaignId":"same-campaign","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"same-content","contentType":"native","deliveryMethod":"inline","events":[{"type":"impression","urls":["${server.url}/impression"]},{"type":"visible_impression","urls":["${server.url}/visible"]}],"variables":{"onImpression":{"action":"impression"},"onVisibleImpression":{"action":"visible_impression"},"frameUI":{"container":{"style":{"size":{"width":240,"height":180}}}},"elements":[{"type":"text","text":"$label"},{"type":"products-container","style":{"productContainerType":"$kind","size":{"height":90},"gridSettings":{"columns":2}}}]},"products":{"strategyId":"s","fallback":false,"slots":[{"strId":1,"slotId":"p1","fallback":false,"item":{}},{"strId":2,"slotId":"p2","fallback":false,"item":{}}]}}]}]}]""")
    val slots = result.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0).getJSONObject("products").getJSONArray("slots")
    repeat(slots.length()) { i -> slots.getJSONObject(i).put("events", JSONArray().put(JSONObject().put("type", "visible_impression").put("urls", JSONArray().put("${server.url}/product/${i + 1}")))) }
    return result
}

internal val lifecycleProductBuilder = object : ProductViewBuilder {
    @Composable override fun Build(slot: Slot, content: CampaignContent, campaign: Campaign) {
        Box(Modifier.width(64.dp).height(64.dp)) { Text("Product ${slot.strId}") }
    }
}

/** Finish orientation changes before initializing the SDK and counting its first request. */
internal fun awaitInlinePortrait(rule: androidx.compose.ui.test.junit4.ComposeTestRule) {
    val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
    check(instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0))
    rule.waitUntil(5000) {
        instrumentation.targetContext.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
    }
    instrumentation.waitForIdleSync()
}

internal fun startInlineLifecycle(rule: androidx.compose.ui.test.junit4.ComposeTestRule) {
    val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
    rule.waitForIdle()
    // ActivityScenario's temporary Activity may trigger an orientation transition during launch.
    // Mount the SDK only once the empty host has finished those window/configuration events.
    instrumentation.uiAutomation.waitForIdle(500, 5000)
    instrumentation.runOnMainSync { InlineLifecycleFixture.ready.value = true }
    rule.waitForIdle()
}

/** Observe stable counts for a full 500 ms visibility batch plus scheduling margin. */
internal fun observeInlineBatch(rule: androidx.compose.ui.test.junit4.ComposeTestRule, assertStable: () -> Unit) {
    rule.waitForIdle()
    val deadline = android.os.SystemClock.uptimeMillis() + 750
    rule.waitUntil(5000) {
        assertStable()
        android.os.SystemClock.uptimeMillis() >= deadline
    }
    rule.waitForIdle()
    assertStable()
}
