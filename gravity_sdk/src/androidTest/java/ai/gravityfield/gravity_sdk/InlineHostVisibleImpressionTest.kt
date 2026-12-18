package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(Parameterized::class)
class InlineHostVisibleImpressionTest(private val host: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun hosts() = listOf(arrayOf("compose"), arrayOf("view"), arrayOf("list"))
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()

    @Test fun hostReportingFromLoadCountsOnceAcrossRecreationAndNewLoad() = exercise(true)
    @Test fun sdkThenHostCountsOnceAcrossRecreationAndNewLoad() = exercise(false)

    private fun exercise(hostFirst: Boolean) {
        awaitInlinePortrait(compose)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        server.chooseData = lifecycleResponse(server, "Host visible", "row")
        val callback: (TrackingEvent) -> Unit = { event ->
            events += event
            val content = when {
                hostFirst && event is ContentLoadEvent -> event.content
                !hostFirst && event is ContentVisibleImpressionEvent -> event.content
                else -> null
            }
            if (content != null) repeat(2) {
                GravitySDK.instance.sendContentEngagement(ContentVisibleImpressionEngagement(content, event.campaign))
            }
        }
        instrumentation.runOnMainSync {
            InlineLifecycleFixture.reset(host)
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(instrumentation.targetContext, "local-host-visible", "local-host-visible", callback,
                productViewBuilder = lifecycleProductBuilder)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
        }
        val scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
        fun wire() = server.recorded.count { it.path == "/visible" }
        fun visible() = events.count { it is ContentVisibleImpressionEvent }
        fun assertLoadCount(count: Int) {
            compose.waitUntil(5000) {
                wire() >= count && events.count { it is ContentImpressionEvent } == count && visible() == count
            }
            observeInlineBatch(compose) {
                assertEquals(count, wire())
                assertEquals(count, visible())
            }
        }
        try {
            startInlineLifecycle(compose)
            assertLoadCount(1)
            scenario.recreate()
            compose.waitForIdle()
            observeInlineBatch(compose) {
                assertEquals(1, wire())
                assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
            }
            instrumentation.runOnMainSync {
                InlineLifecycleFixture.page.value = InlineLifecycleFixture.page.value.copy(location = "/fresh-host-visible")
            }
            assertLoadCount(2)
            assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
        } finally {
            scenario.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            server.stop()
            instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
