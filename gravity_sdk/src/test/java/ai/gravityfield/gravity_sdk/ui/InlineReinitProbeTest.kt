package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.R
import ai.gravityfield.gravity_sdk.models.*
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Rule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class InlineReinitProbeTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()
    @Test fun composeCustomReinitThenSetUserLater() = probe("compose", custom = true, sameFrame = false)
    @Test fun composeCustomReinitSetUserSameFrame() = probe("compose", custom = true, sameFrame = true)
    @Test fun composeAnonymousReinit() = probe("compose", custom = false, sameFrame = true)
    @Test fun singleCustomReinitThenSetUserLater() = probe("single", custom = true, sameFrame = false)
    @Test fun listCustomReinitThenSetUserLater() = probe("list", custom = true, sameFrame = false)

    private fun probe(kind: String, custom: Boolean, sameFrame: Boolean) = runBlocking<Unit> {
        val list = kind == "list"
        val bodies = CopyOnWriteArrayList<JSONObject>()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = HeadlessRecordingServer { path, body ->
            if (path != "/choose") return@HeadlessRecordingServer 200 to "{}"
            bodies += body
            val tag = body.getJSONObject("user").optString("custom").ifEmpty { "anonymous" }
            val selector = if (list) "" else "\"selector\":\"slot\","
            200 to """{"user":{"uid":"u","ses":"s"},"data":[{$selector"payload":[{"campaignId":"c-$tag","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"content-$tag","contentType":"native","deliveryMethod":"inline","variables":{"elements":[]}}]}]}]}"""
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        suspend fun pump() {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            clock.sendFrame(System.nanoTime())
            shadowOf(Looper.getMainLooper()).idle()
            yield()
        }
        val reportingEnabled = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        try {
            GravitySDK.initialize(activity.get(), "inline-rules", "section", { events += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            if (custom) GravitySDK.instance.setUser("first", "session")
            val parent = FrameLayout(activity.get())
            activity.get().setContentView(parent)
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(if (list) R.attr.groupSelector else R.attr.selector, "slot").build()
            val page = PageContext(ContextType.OTHER, emptyList(), "inline-rules")
            val view = if (kind == "compose") androidx.compose.ui.platform.ComposeView(activity.get()).apply {
                setParentCompositionContext(recomposer)
                setContent { GravityInlineCompose(androidx.compose.ui.Modifier, "slot", page, null, rules = null) }
            } else if (list) GravityInlineListView(activity.get(), attrs).apply {
                setParentCompositionContext(recomposer); init(page)
            } else GravityInlineView(activity.get(), attrs).apply {
                setParentCompositionContext(recomposer); init(page)
            }
            parent.addView(view, ViewGroup.LayoutParams(300, 120))
            activity.visible()
            fun impressions() = if (list) events.filterIsInstance<ContentLoadEvent>().map { it.content.contentId }
                else events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId }
            val first = if (custom) "content-first" else "content-anonymous"
            withTimeout(10000) { while (first !in impressions()) pump() }
            repeat(20) { pump(); delay(5) }
            GravitySDK.initialize(activity.get(), "inline-rules", "section", { events += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            if (!sameFrame) repeat(20) { pump(); delay(5) }
            if (custom) GravitySDK.instance.setUser("first", "session")
            repeat(40) { pump(); delay(5) }
            assertEquals("No reload on repeated identical initialize", 1, bodies.size)
            assertEquals("No repeated impression for the same owner", listOf(first), impressions())
        } finally {
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel(); scope.cancel(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reportingEnabled
        }
    }
}
