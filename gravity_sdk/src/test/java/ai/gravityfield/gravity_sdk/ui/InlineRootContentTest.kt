package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import org.junit.Rule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.R
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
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
class InlineRootContentTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()
    @Test fun viewRendersRootInsteadOfStep() = render("view")
    @Test fun composeRendersRootInsteadOfStep() = render("compose")

    private fun render(kind: String) = runBlocking<Unit> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val impressions = CopyOnWriteArrayList<String>()
        val contents = """[{"contentId":"step","contentType":"native","deliveryMethod":"inline","step":1,"variables":{"elements":[]}},{"contentId":"root","contentType":"native","deliveryMethod":"inline","variables":{"elements":[]}}]"""
        val server = HeadlessRecordingServer { _, _ -> 200 to """{"user":{"uid":"u","ses":"s"},"data":[{"selector":"slot","payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":$contents}]}]}""" }
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        try {
            GravitySDK.initialize(activity.get(), "inline-root-key", "inline-root-section", {
                if (it is ContentImpressionEvent) impressions += it.content.contentId
            })
            GravitySDK.instance.setOptions(null, null, server.url)
            val page = PageContext(ContextType.OTHER, emptyList(), "inline-root")
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(R.attr.selector, "\"slot\"")
                .build()
            val view = when (kind) {
                "view" -> GravityInlineView(activity.get(), attrs).apply { setParentCompositionContext(recomposer); init(page) }
                else -> ComposeView(activity.get()).apply {
                    setParentCompositionContext(recomposer)
                    setContent { GravityInlineCompose(Modifier, "slot", page, null) }
                }
            }
            activity.get().setContentView(FrameLayout(activity.get()).apply { addView(view, ViewGroup.LayoutParams(300, 120)) })
            activity.visible()
            withTimeout(15_000) {
                while (impressions.isEmpty()) {
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, 300, 120)
                    clock.sendFrame(System.nanoTime())
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(1)
                }
            }
            assertEquals(listOf("root"), impressions.toList())
        } finally {
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel()
            scope.cancel()
            server.stop()
            GravitySDK.instance.errorReportingEnabled = true
        }
    }
}
