package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.ProductFilter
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

    @Test fun composeLoadSurvivesReinit() = probe("compose", custom = true, sameFrame = true, whileLoading = true)
    @Test fun singleLoadSurvivesReinit() = probe("single", custom = true, sameFrame = true, whileLoading = true)
    @Test fun listLoadSurvivesReinit() = probe("list", custom = true, sameFrame = true, whileLoading = true)
    @Test fun anonymousLoadSurvivesReinit() = probe("compose", custom = false, sameFrame = true, whileLoading = true)
    @Test fun composeLoaderEndsWhenDisposedDuringLoad() = probe("compose", custom = true, sameFrame = true, whileLoading = true, dispose = "during")
    @Test fun composeLoadSurvivesDisposeAndReinit() = probe("compose", custom = true, sameFrame = true, whileLoading = true, dispose = "reinit")
    @Test fun composeLoadsWhenMountedAfterDispose() = probe("compose", custom = true, sameFrame = true, whileLoading = true, dispose = "before")
    @Test fun singleLoadsWhenMountedAfterDispose() = probe("single", custom = true, sameFrame = true, whileLoading = true, dispose = "before")
    @Test fun listLoadsWhenMountedAfterDispose() = probe("list", custom = true, sameFrame = true, whileLoading = true, dispose = "before")
    @Test fun composeLoadsForAUserSetAfterDispose() = probe("compose", custom = true, sameFrame = true, whileLoading = true, dispose = "user")
    @Test fun singleLoadsForAUserSetAfterDispose() = probe("single", custom = true, sameFrame = true, whileLoading = true, dispose = "user")
    @Test fun initializeOnEveryLoadDoesNotRepeatForever() = probe("compose", custom = true, sameFrame = true, whileLoading = true, dispose = "loop")
    @Test fun aNewFilterLambdaKeepsContent() = probe("compose", custom = true, sameFrame = false, filter = true)

    @Test fun contentOnScreenStaysUsableUntilAnotherUserIsSet() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        fun initialize() = GravitySDK.initialize(activity, "inline-usable", "section", { })
        try {
            initialize()
            GravitySDK.instance.setUser("first", "session")
            val version = GravitySDK.instance.inlineIdentityVersion
            val entry = InlineRecreationEntry(InlineRecreationSelection("slot", null, null), version)
            entry.record(ai.gravityfield.gravity_sdk.network.ContentResponse(null, emptyList()), version)
            initialize()
            assertTrue("Clicks work before setUser is repeated", entry.isCurrentIdentity())
            GravitySDK.instance.setUser("first", "next-session")
            assertTrue(entry.isCurrentIdentity())
            initialize()
            GravitySDK.instance.setUser("second", "session")
            assertFalse("Another user never owns it", entry.isCurrentIdentity())
        } finally { GravitySDK.instance.dispose() }
    }

    private fun probe(kind: String, custom: Boolean, sameFrame: Boolean, whileLoading: Boolean = false, filter: Boolean = false, dispose: String? = null) = runBlocking<Unit> {
        fun newFilter(): ProductFilter? = if (filter) Any().let { marker -> { slot: Slot -> marker !== slot } } else null
        val list = kind == "list"
        val loaded = java.util.concurrent.atomic.AtomicInteger()
        val loading = java.util.concurrent.atomic.AtomicBoolean()
        val loader: @androidx.compose.runtime.Composable () -> Unit = {
            androidx.compose.runtime.DisposableEffect(Unit) { loading.set(true); onDispose { loading.set(false) } }
        }
        val bodies = CopyOnWriteArrayList<JSONObject>()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = HeadlessRecordingServer { path, body ->
            if (path != "/choose") return@HeadlessRecordingServer 200 to "{}"
            bodies += body
            if (whileLoading && bodies.size == 1) Thread.sleep(500)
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
            fun onEvent(event: TrackingEvent) {
                events += event
                if (dispose != "loop" || event !is ContentLoadEvent) return
                GravitySDK.initialize(activity.get(), "inline-rules", "section", { onEvent(it) })
                GravitySDK.instance.setOptions(null, null, server.url)
                GravitySDK.instance.setUser("first", "session")
            }
            GravitySDK.initialize(activity.get(), "inline-rules", "section", { onEvent(it) }, productFilter = newFilter())
            GravitySDK.instance.setOptions(null, null, server.url)
            if (custom) GravitySDK.instance.setUser("first", "session")
            if (dispose == "before" || dispose == "user") GravitySDK.instance.dispose()
            if (dispose == "user") GravitySDK.instance.setUser("next", "session")
            val parent = FrameLayout(activity.get())
            activity.get().setContentView(parent)
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(if (list) R.attr.groupSelector else R.attr.selector, "slot").build()
            val page = PageContext(ContextType.OTHER, emptyList(), "inline-rules")
            val view = if (kind == "compose") androidx.compose.ui.platform.ComposeView(activity.get()).apply {
                setParentCompositionContext(recomposer)
                setContent { GravityInlineCompose(androidx.compose.ui.Modifier, "slot", page, loader, rules = null, onLoaded = { loaded.incrementAndGet() }) }
            } else if (list) GravityInlineListView(activity.get(), attrs).apply {
                setParentCompositionContext(recomposer); init(page)
            } else GravityInlineView(activity.get(), attrs).apply {
                setOnLoadedListener { loaded.incrementAndGet() }
                setParentCompositionContext(recomposer); init(page)
            }
            parent.addView(view, ViewGroup.LayoutParams(300, 120))
            activity.visible()
            fun impressions() = if (list) events.filterIsInstance<ContentLoadEvent>().map { it.content.contentId }
                else events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId }
            val first = if (custom) "content-first" else "content-anonymous"
            withTimeout(10000) { while (if (whileLoading) bodies.isEmpty() else first !in impressions()) pump() }
            if (!whileLoading) repeat(20) { pump(); delay(5) }
            if (dispose == "during") assertTrue(loading.get())
            if (dispose == "during" || dispose == "reinit") GravitySDK.instance.dispose()
            if (dispose == "loop") {
                withTimeout(10000) { while (loading.get()) pump() }
                repeat(40) { pump(); delay(5) }
                assertEquals("The first load and two repeats", 3, bodies.size)
                return@runBlocking
            }
            if (dispose == "before" || dispose == "during" || dispose == "user") {
                // A dispose during the load may cancel the request, but never leaves the loader on screen.
                withTimeout(10000) {
                    while (if (dispose == "during") loading.get() else if (list) bodies.isEmpty() else loaded.get() == 0) pump()
                }
                assertEquals(1, bodies.size)
                return@runBlocking
            }
            GravitySDK.initialize(activity.get(), "inline-rules", "section", { events += it }, productFilter = newFilter())
            GravitySDK.instance.setOptions(null, null, server.url)
            if (!sameFrame) repeat(20) { pump(); delay(5) }
            if (custom) GravitySDK.instance.setUser("first", "session")
            if (whileLoading) withTimeout(10000) { while (first !in impressions()) pump() }
            repeat(40) { pump(); delay(5) }
            if (!whileLoading) assertEquals("No reload on repeated identical initialize", 1, bodies.size)
            assertEquals("No repeated impression for the same owner", listOf(first), impressions())
        } finally {
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel(); scope.cancel(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reportingEnabled
        }
    }
}
