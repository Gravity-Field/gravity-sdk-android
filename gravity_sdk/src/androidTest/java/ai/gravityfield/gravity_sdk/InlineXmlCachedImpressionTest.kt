package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

@org.junit.runner.RunWith(org.junit.runners.Parameterized::class)
class InlineXmlCachedImpressionTest(private val kind: String) {
    companion object { @JvmStatic @org.junit.runners.Parameterized.Parameters(name = "{0}") fun cases() = listOf(arrayOf("row"), arrayOf("grid")) }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    @Test fun cachedLoadCountsOrdinaryImpressionOnceAcrossNewViews() {
        awaitInlinePortrait(compose)
        val ins = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        server.chooseData = lifecycleResponse(server, kind = kind)
        lateinit var root: FrameLayout
        fun mount() {
            root.removeAllViews()
            root.addView((LayoutInflater.from(root.context).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null) as GravityInlineView).apply {
                init(PageContext(ContextType.OTHER, emptyList(), "/cached"))
            }, FrameLayout.LayoutParams(-1, 600))
        }
        ins.runOnMainSync {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(ins.targetContext, "cached-local", "cached-local", { events += it }, productViewBuilder = lifecycleProductBuilder)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
            InlineVisibilityRecoveryActivity.build = { a -> FrameLayout(a).also { root = it; mount() } }
        }
        try {
            ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use {
                compose.waitUntil(8000) { events.count { it is ProductImpressionEvent } == 2 }
                repeat(2) {
                    ins.runOnMainSync { mount() }
                    compose.waitUntil(8000) { compose.onAllNodesWithText("Lifecycle").fetchSemanticsNodes().size == 1 }
                    observeInlineBatch(compose) {}
                }
                observeInlineBatch(compose) {}
                val counts = "choose=${server.recorded.count { it.path.endsWith("/choose") }} ordinary=${events.count { it is ContentImpressionEvent }} ordinaryWire=${server.recorded.count { it.path == "/impression" }} products=${events.count { it is ProductImpressionEvent }} productWire=${server.recorded.count { it.path.startsWith("/product/") }}"
                android.util.Log.i("InlineXmlCached", counts)
                assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
                assertEquals(counts, 2, events.count { it is ProductImpressionEvent })
                assertEquals(2, server.recorded.count { it.path.startsWith("/product/") })
                assertEquals(counts, 1, events.count { it is ContentImpressionEvent })
                assertEquals(1, server.recorded.count { it.path == "/impression" })
                ins.runOnMainSync {
                    GravitySDK.instance.resetInlineViewCache("context-slot", PageContext(ContextType.OTHER, emptyList(), "/cached"))
                    mount()
                }
                compose.waitUntil(8000) { events.count { it is ProductImpressionEvent } == 4 && events.count { it is ContentImpressionEvent } == 2 }
                observeInlineBatch(compose) {
                    assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
                    assertEquals(2, events.count { it is ContentImpressionEvent })
                    assertEquals(4, events.count { it is ProductImpressionEvent })
                }
            }
        } finally {
            ins.runOnMainSync { GravitySDK.instance.dispose(); InlineVisibilityRecoveryActivity.build = { android.view.View(it) } }
            server.stop()
        }
    }
}
