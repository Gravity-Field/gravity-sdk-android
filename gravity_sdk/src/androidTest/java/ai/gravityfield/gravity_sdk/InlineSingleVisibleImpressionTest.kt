package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import android.os.Bundle
import android.app.UiAutomation
import android.content.res.Configuration
import java.lang.ref.WeakReference
import android.view.LayoutInflater
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

internal object SingleVisibleFixture {
    @Volatile var activity: WeakReference<InlineSingleVisibleActivity>? = null
    var host = "compose"
    val ready = mutableStateOf(false)
    val offset = mutableIntStateOf(51)
    val tick = mutableIntStateOf(0)
    val page = mutableStateOf(PageContext(ContextType.OTHER, emptyList(), "/single"))
}

class InlineSingleVisibleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SingleVisibleFixture.activity = WeakReference(this)
        setContent {
            if (!SingleVisibleFixture.ready.value) return@setContent
            val page = SingleVisibleFixture.page.value
            val tick = SingleVisibleFixture.tick.intValue
            Box(Modifier.size(100.dp).clipToBounds()) {
                Box(Modifier.offset(y = SingleVisibleFixture.offset.intValue.dp).requiredSize(100.dp)) {
                    if (SingleVisibleFixture.host == "compose") {
                        GravityInlineCompose(Modifier.height(if (tick >= 0) 100.dp else 101.dp), "context-slot", page, null)
                    } else AndroidView(factory = { context ->
                        (LayoutInflater.from(context).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null) as GravityInlineView)
                            .apply { id = 4201; init(page) }
                    }, update = { it.init(page) })
                }
            }
        }
    }
}

@RunWith(Parameterized::class)
class InlineSingleVisibleImpressionTest(private val host: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun hosts() = listOf(arrayOf("compose"), arrayOf("view"))
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()

    @Test fun halfVisibleCountsOnceAcrossLifecycleAndNewLoadCountsAgain() = exercise("lifecycle")
    @Test fun unseenLoadStillCountsAfterRecreation() = exercise("unseen")
    @Test fun missingHookDoesNotCount() = exercise("no-hook")
    @Test fun missingMatchingEventDoesNotCount() = exercise("no-event")
    @Test fun unknownHookDoesNotCount() = exercise("unknown")
    @Test fun briefVisibilityBetweenFlutterSamplesDoesNotCount() = exercise("brief")
    @Test fun emptyUrlsStillProduceTheFlutterCallback() = exercise("empty-urls")

    private fun exercise(mode: String) {
        awaitInlinePortrait(compose)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val callback: (TrackingEvent) -> Unit = { events += it }
        val server = RecordingServer().also { it.start() }
        val data = JSONArray("""[{"payload":[{"campaignId":"single","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"same-content","contentType":"native","deliveryMethod":"inline","events":[{"type":"visible_impression","urls":["${server.url}/visible"]}],"variables":{"onVisibleImpression":{"action":"visible_impression"},"frameUI":{"container":{"style":{"size":{"width":100,"height":100}}}},"elements":[{"type":"text","text":"Single visible"}]}}]}]}]""")
        val content = data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
        when (mode) {
            "no-hook" -> content.getJSONObject("variables").remove("onVisibleImpression")
            "no-event" -> content.put("events", JSONArray())
            "unknown" -> content.getJSONObject("variables").getJSONObject("onVisibleImpression").put("action", "future_action")
            "empty-urls" -> content.getJSONArray("events").getJSONObject(0).put("urls", JSONArray())
        }
        server.chooseData = data
        instrumentation.runOnMainSync {
            SingleVisibleFixture.ready.value = false
            SingleVisibleFixture.host = host
            SingleVisibleFixture.offset.intValue = if (mode in listOf("unseen", "brief")) 200 else if (mode == "lifecycle") 51 else 0
            SingleVisibleFixture.tick.intValue = 0
            SingleVisibleFixture.page.value = PageContext(ContextType.OTHER, emptyList(), "/single")
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(instrumentation.targetContext, "local-visible", "local-visible", callback)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
        }
        val scenario = ActivityScenario.launch(InlineSingleVisibleActivity::class.java)
        compose.waitForIdle()
        instrumentation.uiAutomation.waitForIdle(500, 5000)
        instrumentation.runOnMainSync { SingleVisibleFixture.ready.value = true }
        compose.waitForIdle()
        fun rotate() {
            val old = SingleVisibleFixture.activity?.get()!!
            val landscape = old.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            assertTrue(instrumentation.uiAutomation.setRotation(if (landscape) UiAutomation.ROTATION_FREEZE_90 else UiAutomation.ROTATION_FREEZE_0))
            compose.waitUntil(10000) {
                val current = SingleVisibleFixture.activity?.get()
                current != null && current !== old && current.resources.configuration.orientation ==
                    if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            }
        }
        fun visible() = events.count { it is ContentVisibleImpressionEvent }
        fun wire() = server.recorded.count { it.path == "/visible" }
        fun settle() { compose.waitForIdle(); instrumentation.uiAutomation.waitForIdle(100, 2000); compose.waitForIdle() }
        fun assertUncountedForBatch() {
            settle()
            observeInlineBatch(compose) { assertEquals(0, visible()); assertEquals(0, wire()) }
        }
        try {
            compose.waitUntil(5000) { events.any { it is ContentImpressionEvent } }
            settle()
            if (mode in listOf("no-hook", "no-event", "unknown")) {
                assertUncountedForBatch()
                return
            }
            if (mode == "brief") {
                assertUncountedForBatch() // Finish observing the hidden sample before the pulse.
                instrumentation.runOnMainSync { SingleVisibleFixture.offset.intValue = 0 }
                compose.waitForIdle()
                Thread.sleep(100)
                instrumentation.runOnMainSync { SingleVisibleFixture.offset.intValue = 200 }
                assertUncountedForBatch()
            }
            if (mode == "unseen") {
                assertUncountedForBatch()
                rotate(); settle()
                scenario.recreate(); settle()
                assertUncountedForBatch()
            }
            if (mode == "lifecycle") assertUncountedForBatch()
            instrumentation.runOnMainSync { SingleVisibleFixture.offset.intValue = if (mode == "lifecycle") 50 else 0 }
            compose.waitUntil(3000) { visible() == 1 }
            if (mode == "empty-urls") {
                observeInlineBatch(compose) { assertEquals(1, visible()); assertEquals(0, wire()) }
                return
            }
            compose.waitUntil(3000) { wire() == 1 }
            instrumentation.runOnMainSync { SingleVisibleFixture.offset.intValue = 200 }; settle()
            instrumentation.runOnMainSync { SingleVisibleFixture.offset.intValue = 0; SingleVisibleFixture.tick.intValue++ }; settle()
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            rotate(); settle()
            scenario.recreate(); settle()
            scenario.onActivity { GravitySDK.initialize(it, "local-visible", "local-visible", callback) }
            settle()
            observeInlineBatch(compose) {
                assertEquals(1, visible()); assertEquals(1, wire())
                assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
            }
            instrumentation.runOnMainSync { SingleVisibleFixture.page.value = SingleVisibleFixture.page.value.copy(location = "/new") }
            compose.waitUntil(5000) { visible() == 2 && wire() == 2 }
            assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
            assertEquals(2, events.count { it is ContentImpressionEvent })
        } finally {
            scenario.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            server.stop()
            instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
