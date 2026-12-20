package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import kotlinx.coroutines.*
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
class InlineRulesPlaceholderTest {
    @get:org.junit.Rule val sdkConfiguration = ai.gravityfield.gravity_sdk.SdkConfigurationRule()
    @Test fun rulesAndPlaceholderApplyTogetherAndReloadOnChange() = runBlocking<Unit> {
        val sentRules = CopyOnWriteArrayList<Int?>()
        val shown = CopyOnWriteArrayList<String>()
        val server = HeadlessRecordingServer { _, body ->
            val data = body.getJSONArray("data").getJSONObject(0)
            sentRules += if (data.has("rules")) data.getJSONArray("rules").getJSONObject(0).getInt("id") else null
            200 to """{"user":{"uid":"u","ses":"s"},"data":[{"selector":"slot","payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"first","placeholderId":"p1","contentType":"native","deliveryMethod":"inline","variables":{"elements":[]}},{"contentId":"second","placeholderId":"p2","contentType":"native","deliveryMethod":"inline","variables":{"elements":[]}},{"contentId":"default","contentType":"native","deliveryMethod":"inline","variables":{"elements":[]}}]}]}]}"""
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        try {
            GravitySDK.initialize(activity.get(), "combined-inline", "section", {
                if (it is ContentImpressionEvent) shown += it.content.contentId
            })
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.restoreUserId("u")
            var selection by mutableStateOf<Pair<Int?, String?>>(7 to "p1")
            val page = PageContext(ContextType.OTHER, emptyList(), "combined-inline")
            val view = ComposeView(activity.get()).apply {
                setParentCompositionContext(recomposer)
                setContent {
                    val rules = selection.first?.let { listOf(RtRule("recommend", emptyList(), id = it)) }
                    GravityInlineCompose(Modifier, "slot", page, null, rules = rules, placeholderId = selection.second)
                }
            }
            activity.get().setContentView(FrameLayout(activity.get()).apply {
                addView(view, ViewGroup.LayoutParams(300, 120))
            })
            activity.visible()
            suspend fun awaitShown(id: String, count: Int = 1) = withTimeout(15000) {
                while (shown.count { it == id } < count) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    view.forceLayout()
                    view.getChildAt(0)?.forceLayout()
                    view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, 300, 120)
                    clock.sendFrame(System.nanoTime())
                    shadowOf(Looper.getMainLooper()).idle()
                    yield()
                }
            }
            awaitShown("first")
            assertEquals(listOf(7), sentRules.toList())
            selection = 9 to "p2"
            awaitShown("second")
            assertEquals(listOf(7, 9), sentRules.toList())
            selection = null to null
            awaitShown("default")
            assertEquals(listOf(7, 9, null), sentRules.toList())
            assertEquals(listOf("first", "second", "default"), shown.toList())
        } finally {
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel(); scope.cancel(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
