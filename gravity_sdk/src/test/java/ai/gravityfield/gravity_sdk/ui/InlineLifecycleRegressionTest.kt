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
class InlineLifecycleRegressionTest {
    private val testId = java.util.UUID.randomUUID().toString()
    @get:Rule val sdkConfiguration = SdkConfigurationRule()
    @Test fun identityChangeBeforeNextFrameChoosesOnce() = checkIdentity("compose", "race")
    @Test fun composeRestoredOwnerReportsFirstFrameOnce() = checkIdentity("compose", "bridge")
    @Test fun xmlRestoredOwnerReportsFirstFrameOnce() = checkIdentity("single", "bridge")
    @Test fun composeDisposedPlacementFollowsTheNextUser() = checkIdentity("compose", "dispose")
    @Test fun xmlListDisposedPlacementFollowsTheNextUser() = checkIdentity("list", "dispose")

    private fun checkIdentity(kind: String, scenario: String) = runBlocking<Unit> {
        val list = kind == "list"
        val bodies = CopyOnWriteArrayList<JSONObject>()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val server = HeadlessRecordingServer { path, body ->
            if (path != "/choose") return@HeadlessRecordingServer 200 to "{}"
            bodies += body
            if (bodies.size == 1) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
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
            GravitySDK.initialize(activity.get(), testId, "section", { events += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("first", "session")
            val parent = FrameLayout(activity.get())
            activity.get().setContentView(parent)
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(if (list) R.attr.groupSelector else R.attr.selector, "slot").build()
            val page = PageContext(ContextType.OTHER, emptyList(), testId)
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
            withTimeout(7000) { while (entered.count != 0L) { pump(); delay(5) } }
            if (scenario == "race") {
                GravitySDK.instance.setUser("second", "session")
                release.countDown()
                // Drain the old result before the frame which replaces the placement.
                repeat(100) { shadowOf(Looper.getMainLooper()).idle(); delay(5) }
                repeat(70) { pump(); delay(5) }
                assertEquals(listOf("first", "second"), bodies.map { it.getJSONObject("user").optString("custom") })
                assertEquals(listOf("content-second"), events.filterIsInstance<ContentLoadEvent>().map { it.content.contentId })
                assertEquals(listOf("content-second"), impressions())
            } else if (scenario == "bridge") {
                release.countDown()
                repeat(90) { shadowOf(Looper.getMainLooper()).idle(); delay(5) }
                assertTrue("The content has not had its first frame", impressions().isEmpty())
                assertEquals(1, events.filterIsInstance<ContentLoadEvent>().size)
                GravitySDK.initialize(activity.get(), testId, "section", { events += it })
                GravitySDK.instance.setOptions(null, null, server.url)
                repeat(40) { pump(); delay(5) }
                GravitySDK.instance.setUser("first", "session")
                repeat(40) { pump(); delay(5) }
                assertEquals("Retain the loaded content", 1, bodies.size)
                assertEquals(listOf("content-first"), impressions())
                GravitySDK.instance.setUser("first", "session")
                repeat(20) { pump(); delay(5) }
                assertEquals("The same owner must not report twice", listOf("content-first"), impressions())
            } else {
                release.countDown()
                awaitImpression("content-first")
                repeat(40) { pump(); delay(5) }
                GravitySDK.instance.dispose()
                GravitySDK.instance.setUser("after-dispose", "session")
                repeat(70) { pump(); delay(5) }
                assertEquals("One reload for the next user", 2, bodies.size)
                assertEquals("after-dispose", bodies.last().getJSONObject("user").getString("custom"))
            }
        } finally {
            release.countDown()
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel(); scope.cancel(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reportingEnabled
        }
    }
}
