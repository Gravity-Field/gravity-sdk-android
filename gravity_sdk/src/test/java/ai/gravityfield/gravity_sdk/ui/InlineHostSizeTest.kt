package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.R
import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.models.*
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Density is 1 here, so dp and px are the same. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class InlineHostSizeTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun xmlPlacement() = check(compose = false)
    @Test fun composePlacement() = check(compose = true)

    @Test fun xmlAttributeSetsTheHeight() = runBlocking<Unit> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val view = GravityInlineView(activity.get(), Robolectric.buildAttributeSet()
            .addAttribute(R.attr.selector, "\"slot\"").addAttribute(R.attr.gravityContentHeight, "75dp").build())
        val field = GravityInlineView::class.java.declaredMethods.single { it.name == "getRequestedHeight" }.apply { isAccessible = true }
        assertEquals(75f, field.invoke(view))
        activity.pause().stop().destroy()
    }

    /** Neither new API is used here: a load must not recompose the placement into another request. */
    @Test fun detachedPlacementWithRulesKeepsItsLoad() = runBlocking<Unit> {
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val server = HeadlessRecordingServer { path, _ ->
            if (path == "/choose") { requests.incrementAndGet(); release.await(10, TimeUnit.SECONDS) }
            200 to response(40, false)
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
            val loads = AtomicInteger()
            GravitySDK.initialize(activity.get(), "inline-detach", "section", { if (it is ContentLoadEvent) loads.incrementAndGet() })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.restoreUserId("u")
            val parent = FrameLayout(activity.get())
            activity.get().setContentView(parent)
            val view = GravityInlineView(activity.get(), Robolectric.buildAttributeSet().addAttribute(R.attr.selector, "\"slot\"").build()).apply {
                setParentCompositionContext(recomposer)
                setRules(listOf(RtRule("recommend", emptyList(), id = 7)))
                init(PageContext(ContextType.OTHER, emptyList(), "first"))
            }
            suspend fun settle() = repeat(40) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                clock.sendFrame(System.nanoTime())
                shadowOf(Looper.getMainLooper()).idle()
                delay(5)
            }
            fun attach() = parent.addView(view, ViewGroup.LayoutParams(300, 120))
            attach()
            activity.visible()
            withTimeout(10_000) { while (requests.get() != 1) settle() }
            parent.removeView(view)
            release.countDown()
            settle()
            attach()
            settle()
            assertEquals("requests", 1, requests.get())
            assertEquals("loads", 1, loads.get())
            parent.removeView(view)
            view.init(PageContext(ContextType.OTHER, emptyList(), "second"))
            settle()
            attach()
            settle()
            assertEquals("requests after a new page", 2, requests.get())
            assertEquals("loads after a new page", 2, loads.get())
        } finally {
            release.countDown()
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel(); scope.cancel(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }

    private fun response(campaignHeight: Int?, empty: Boolean): String {
        val frame = campaignHeight?.let { """"frameUI":{"container":{"style":{"size":{"height":$it}}}},""" }.orEmpty()
        val data = if (empty) "" else """{"selector":"slot","payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"c","contentType":"native","deliveryMethod":"inline","variables":{$frame"elements":[]}}]}]}"""
        return """{"user":{"uid":"u","ses":"s"},"data":[$data]}"""
    }

    private fun check(compose: Boolean) = runBlocking<Unit> {
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        var campaignHeight: Int? = 40
        var empty = false
        val server = HeadlessRecordingServer { path, _ ->
            if (path == "/choose") { requests.incrementAndGet(); release.await(10, TimeUnit.SECONDS) }
            200 to response(campaignHeight, empty)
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
            GravitySDK.initialize(activity.get(), "inline-size", "section", {})
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.restoreUserId("u")
            var loads = 0
            val onLoaded = {
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                loads++
                error("a failing host callback must not break the placement")
            }
            var height by mutableStateOf<Int?>(130)
            var location by mutableStateOf("first")
            fun page() = PageContext(ContextType.OTHER, emptyList(), location)
            val view: AbstractComposeView = if (compose) ComposeView(activity.get()).apply {
                setParentCompositionContext(recomposer)
                setContent { GravityInlineCompose(Modifier, "slot", page(), null, onLoaded = onLoaded, contentHeight = height?.dp) }
            } else GravityInlineView(activity.get(), Robolectric.buildAttributeSet().addAttribute(R.attr.selector, "\"slot\"").build()).apply {
                setParentCompositionContext(recomposer)
                setOnLoadedListener { onLoaded() }
                setContentHeight(130f)
                init(page())
            }
            activity.get().setContentView(FrameLayout(activity.get()).apply {
                addView(view, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
            })
            activity.visible()
            fun update(newHeight: Int?, newLocation: String) {
                height = newHeight; location = newLocation
                (view as? GravityInlineView)?.run { setContentHeight(newHeight?.toFloat()); init(page()) }
            }
            fun size(): Int {
                if (!compose) return view.layoutParams.height
                view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                return view.measuredHeight
            }
            suspend fun await(message: String, condition: () -> Boolean) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (System.nanoTime() < deadline) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    view.forceLayout(); view.getChildAt(0)?.forceLayout()
                    view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    view.layout(0, 0, 300, view.measuredHeight)
                    clock.sendFrame(System.nanoTime())
                    shadowOf(Looper.getMainLooper()).idle()
                    if (condition()) return
                    delay(5)
                }
                fail("$message: height ${size()}, loads $loads, requests ${requests.get()}")
            }

            await("reserves the height while loading") { requests.get() == 1 && size() == 130 }
            assertEquals(0, loads)
            release.countDown()
            await("keeps the host height") { loads == 1 && size() == 130 }
            update(90, "first")
            await("follows a new height") { size() == 90 }
            update(null, "first")
            await("returns to the campaign height") { size() == 40 }
            assertEquals("a height change does not reload", 1, requests.get())
            assertEquals(1, loads)

            empty = true
            update(130, "empty")
            await("collapses without content") { requests.get() == 2 && size() == 0 }
            assertEquals("nothing to show", 1, loads)

            empty = false
            campaignHeight = null
            update(130, "no-height")
            await("sizes content without a campaign height") { loads == 2 && size() == 130 }

            campaignHeight = 0
            update(130, "zero-height")
            await("sizes content with a zero campaign height") { loads == 3 && size() == 130 }
        } finally {
            release.countDown()
            GravitySDK.instance.dispose()
            activity.pause().stop().destroy()
            recomposer.cancel(); scope.cancel(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
