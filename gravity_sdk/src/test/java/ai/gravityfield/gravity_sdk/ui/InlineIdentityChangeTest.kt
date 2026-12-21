package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.R
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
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
class InlineIdentityChangeTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()
    @Test fun composeReloadsAfterSetUser() = checkIdentity("compose", false)
    @Test fun composeReloadsAfterResetUser() = checkIdentity("compose", true)
    @Test fun xmlViewReloadsAfterSetUser() = checkIdentity("single", false)
    @Test fun xmlViewReloadsAfterResetUser() = checkIdentity("single", true)
    @Test fun xmlListReloadsAfterSetUser() = checkIdentity("list", false)
    @Test fun xmlListReloadsAfterResetUser() = checkIdentity("list", true)

    @Test fun composeKeepsContentForNewSessionOfSameUser() = checkIdentity("compose", false, sameUser = true)
    @Test fun xmlViewKeepsContentForNewSessionOfSameUser() = checkIdentity("single", false, sameUser = true)
    @Test fun xmlListKeepsContentForNewSessionOfSameUser() = checkIdentity("list", false, sameUser = true)

    private fun checkIdentity(kind: String, reset: Boolean, sameUser: Boolean = false) = runBlocking<Unit> {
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
            GravitySDK.instance.setUser("first", "session")
            val parent = FrameLayout(activity.get())
            activity.get().setContentView(parent)
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(if (list) R.attr.groupSelector else R.attr.selector, "slot").build()
            val page = PageContext(ContextType.OTHER, emptyList(), "inline-rules")
            val selection = androidx.compose.runtime.mutableStateOf<List<RtRule>?>(null)
            val view = if (kind == "compose") androidx.compose.ui.platform.ComposeView(activity.get()).apply {
                setParentCompositionContext(recomposer)
                setContent {
                    GravityInlineCompose(androidx.compose.ui.Modifier, "slot", page, null, rules = selection.value)
                }
            } else if (list) GravityInlineListView(activity.get(), attrs).apply {
                setParentCompositionContext(recomposer); init(page)
            } else GravityInlineView(activity.get(), attrs).apply {
                setParentCompositionContext(recomposer); init(page)
            }
            parent.addView(view, ViewGroup.LayoutParams(300, 120))
            activity.visible()
            // The list placement reports loaded content only (it has no impression tracking).
            fun impressions() = if (list) events.filterIsInstance<ContentLoadEvent>().map { it.content.contentId }
                else events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId }
            suspend fun awaitImpression(contentId: String) = withTimeout(10000) {
                while (contentId !in impressions()) pump()
                while (recomposer.hasPendingWork) pump()
            }
            awaitImpression("content-first")
            repeat(20) { pump(); delay(5) }
            if (sameUser) {
                GravitySDK.instance.setUser("first", "second-session")
                repeat(20) { pump(); delay(5) }
                GravitySDK.initialize(activity.get(), "inline-rules", "section", { events += it })
                repeat(20) { pump(); delay(5) }
                GravitySDK.instance.setUser("first", "third-session")
                repeat(20) { pump(); delay(5) }
                assertEquals("The same user keeps loaded content", 1, bodies.size)
                assertEquals(listOf("content-first"), impressions())
            }
            if (reset) GravitySDK.instance.resetUser() else GravitySDK.instance.setUser("second", "session")
            val expected = if (reset) "anonymous" else "second"
            awaitImpression("content-$expected")
            repeat(10) { pump() }
            assertEquals("Reload once for the new identity", 2, bodies.size)
            assertEquals(listOf("content-first", "content-$expected"), impressions())
        } finally {
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel(); scope.cancel(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reportingEnabled
        }
    }

}
