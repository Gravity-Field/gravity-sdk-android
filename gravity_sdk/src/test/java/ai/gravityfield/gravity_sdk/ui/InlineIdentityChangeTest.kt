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
import java.util.concurrent.CountDownLatch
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

    private fun checkIdentity(kind: String, reset: Boolean, sameUser: Boolean = false) =
        checkPlacement(kind, prepare = { GravitySDK.instance.setUser("first", "session") }) {
            awaitImpression("content-first")
            repeat(20) { pump(); delay(5) }
            if (sameUser) {
                GravitySDK.instance.setUser("first", "second-session")
                repeat(20) { pump(); delay(5) }
                GravitySDK.initialize(activity, "inline-rules", "section", { record(it) })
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
        }

    @Test fun composeKeepsTheDeviceIdOfTheFirstRequestAfterSetUser() = checkFirstRequest("compose")
    @Test fun xmlViewKeepsTheDeviceIdOfTheFirstRequestAfterSetUser() = checkFirstRequest("single")
    @Test fun xmlListKeepsTheDeviceIdOfTheFirstRequestAfterSetUser() = checkFirstRequest("list")

    /** The first anonymous answer names the device; a sign-in replaces the placement before it arrives. */
    private fun checkFirstRequest(kind: String) {
        val signedIn = CountDownLatch(1)
        checkPlacement(kind, prepare = { GravitySDK.instance.resetUser() },
            hold = { if (!it.getJSONObject("user").has("custom")) signedIn.await(10, TimeUnit.SECONDS) }) {
            withTimeout(10000) { while (bodies.isEmpty()) pump() }
            assertFalse("The first request names no device", bodies.single().getJSONObject("user").has("uid"))
            GravitySDK.instance.setUser("second", "session")
            repeat(20) { pump(); delay(5) }
            signedIn.countDown()
            awaitImpression("content-second")
            assertEquals("u", withTimeout(10000) { GravitySDK.instance.getUserId() })
            assertEquals(2, bodies.size)
            assertEquals(listOf("content-second"), impressions())
        }
    }

    @Test fun composeRequestsOnlyForTheNewUserWhileAViewOpensTheSession() = checkWaitingRequest("compose")
    @Test fun xmlViewRequestsOnlyForTheNewUserWhileAViewOpensTheSession() = checkWaitingRequest("single")
    @Test fun xmlListRequestsOnlyForTheNewUserWhileAViewOpensTheSession() = checkWaitingRequest("list")

    /** The view names the device; the waiting request of the previous user is not sent and delays nobody. */
    private fun checkWaitingRequest(kind: String) {
        val viewed = CountDownLatch(1)
        val answered = CountDownLatch(1)
        checkPlacement(kind, prepare = {
            GravitySDK.instance.resetUser()
            CoroutineScope(Dispatchers.IO).launch { GravitySDK.instance.trackViewNoShow(PageContext(ContextType.OTHER, emptyList(), "view")) }
            assertTrue(viewed.await(10, TimeUnit.SECONDS))
        }, visit = { viewed.countDown(); answered.await(10, TimeUnit.SECONDS) }) {
            repeat(20) { pump(); delay(5) }
            assertEquals("The placement waits for the session", 0, bodies.size)
            GravitySDK.instance.setUser("second", "session")
            // The view is still unanswered: the new user does not wait for it.
            withTimeout(3000) { awaitImpression("content-second") }
            answered.countDown()
            assertEquals("u", withTimeout(10000) { GravitySDK.instance.getUserId() })
            repeat(20) { pump(); delay(5) }
            assertEquals(1, bodies.size)
            assertEquals(listOf("content-second"), impressions())
        }
    }

    @Test fun xmlViewKeepsItsLoaderWhenTheUserChangesDuringALoad() = checkLoader("single")
    @Test fun xmlListKeepsItsLoaderWhenTheUserChangesDuringALoad() = checkLoader("list")

    private fun checkLoader(kind: String) {
        val answered = CountDownLatch(1)
        checkPlacement(kind, prepare = { GravitySDK.instance.setUser("first", "session") },
            hold = { answered.await(10, TimeUnit.SECONDS) }) {
            fun loader() = activity.findViewById<android.view.View>(android.R.id.text1)
            withTimeout(10000) { while (loader() == null) pump() }
            GravitySDK.instance.setUser("second", "session")
            repeat(30) { pump(); assertNotNull("The loader left the screen in frame $it", loader()); delay(5) }
            answered.countDown()
            awaitImpression("content-second")
            withTimeout(10000) { while (loader() != null) pump() }
        }
    }

    private class Placement(val activity: ComponentActivity, val bodies: List<JSONObject>, private val events: MutableList<TrackingEvent>,
        val pump: suspend () -> Unit, val list: Boolean, val recomposer: Recomposer) {
        // The list placement reports loaded content only (it has no impression tracking).
        fun impressions() = if (list) events.filterIsInstance<ContentLoadEvent>().map { it.content.contentId }
            else events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId }
        fun record(event: TrackingEvent) { events += event }
        suspend fun awaitImpression(contentId: String) = withTimeout(10000) {
            while (contentId !in impressions()) pump()
            while (recomposer.hasPendingWork) pump()
        }
    }

    private fun checkPlacement(kind: String, prepare: suspend () -> Unit, hold: (JSONObject) -> Unit = {}, visit: () -> Unit = {},
                               check: suspend Placement.() -> Unit) = runBlocking<Unit> {
        val list = kind == "list"
        val bodies = CopyOnWriteArrayList<JSONObject>()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = HeadlessRecordingServer { path, body ->
            if (path == "/visit") { visit(); return@HeadlessRecordingServer 200 to """{"user":{"uid":"u","ses":"s"},"campaigns":[]}""" }
            if (path != "/choose") return@HeadlessRecordingServer 200 to "{}"
            bodies += body
            hold(body)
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
            prepare()
            val parent = FrameLayout(activity.get())
            activity.get().setContentView(parent)
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(if (list) R.attr.groupSelector else R.attr.selector, "slot")
                .addAttribute(R.attr.loaderLayout, "@android:layout/simple_list_item_1").build()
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
            Placement(activity.get(), bodies, events, ::pump, list, recomposer).check()
        } finally {
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel(); scope.cancel(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reportingEnabled
        }
    }

}
