package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class InlineFailedLoadRecoveryTest(private val host: String, private val failure: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}_{1}") fun cases() =
            listOf("compose", "view", "list").flatMap { h -> listOf("network", "http", "404").map { f -> arrayOf(h, f) } }
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    @Test fun recreationRetriesAnUnacceptedLoadAfterHostCacheReset() {
        awaitInlinePortrait(compose)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        server.chooseData = lifecycleResponse(server)
        server.disconnectChoose = failure == "network"
        server.chooseStatus = if (failure == "404") 404 else if (failure == "http") 503 else 200
        val gate = InlineLifecycleGate()
        Dispatchers.setMain(gate)
        var scenario: ActivityScenario<InlineLifecycleActivity>? = null
        try {
            instrumentation.runOnMainSync {
                InlineLifecycleFixture.reset(host)
                GravitySDK.instance.errorReportingEnabled = false
                GravitySDK.initialize(instrumentation.targetContext, "lifecycle-local", "lifecycle-local", { events += it }, productViewBuilder = lifecycleProductBuilder)
                GravitySDK.instance.setOptions(null, null, server.url)
                GravitySDK.instance.setUser("first", "session")
            }
            gate.arm()
            scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
            startInlineLifecycle(compose)
            gate.await(); gate.release(); gate.awaitApplied()
            compose.waitForIdle()
            assertEquals(0, events.count { it is ContentLoadEvent })
            assertEquals(0, events.count { it is ContentImpressionEvent })
            val attempts = server.recorded.count { it.path.endsWith("/choose") }
            server.disconnectChoose = false; server.chooseStatus = 200
            instrumentation.runOnMainSync {
                GravitySDK.instance.resetInlineViewCache("context-slot", InlineLifecycleFixture.page.value)
                GravitySDK.instance.resetInlineListViewCache("impressions", InlineLifecycleFixture.page.value)
            }
            scenario.recreate()
            compose.waitUntil(8000) { events.count { it is ContentLoadEvent } == 1 }
            val baseline = InstrumentationRegistry.getArguments().getString("inlineBaseline") == "true"
            val impression = if (baseline && host == "list") 0 else 1
            val visible = if (!baseline && host == "list") 1 else 0
            compose.waitUntil(8000) { events.count { it is ContentImpressionEvent } == impression && events.count { it is ContentVisibleImpressionEvent } == visible }
            compose.mainClock.advanceTimeBy(1500)
            compose.waitUntil(8000) { events.count { it is ProductImpressionEvent } == 2 }
            assertEquals(impression, events.count { it is ContentImpressionEvent })
            assertEquals(visible, events.count { it is ContentVisibleImpressionEvent })
            assertEquals(attempts + 1, server.recorded.count { it.path.endsWith("/choose") })
            android.util.Log.i("InlineRecovery", "$host $failure choose=${attempts + 1} loads=1 impressions=${events.count { it is ContentImpressionEvent }}")
        } finally {
            gate.release(); scenario?.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            Dispatchers.resetMain(); server.stop()
        }
    }
}
