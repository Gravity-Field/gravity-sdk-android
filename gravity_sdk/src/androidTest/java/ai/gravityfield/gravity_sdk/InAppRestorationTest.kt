package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import android.app.Activity
import android.os.SystemClock
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@SdkSuppress(minSdkVersion = 29)
class InAppRestorationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instrumentation.uiAutomation

    @Test fun webViewKeepsDocumentHistoryAndScrollAcrossRecreation() {
        val events = java.util.concurrent.CopyOnWriteArrayList<TrackingEvent>()
        val confirmations = AtomicInteger()
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        var sdk: GravitySDK? = null
        try {
            val first = dataPage("First page")
            val second = dataPage("Second page")
            scenario.onActivity { activity ->
                activity.setContentView(FrameLayout(activity)); activity.actionBar?.hide()
                GravitySDK.instance.errorReportingEnabled = false
                GravitySDK.initialize(activity, "web-restore-${java.util.UUID.randomUUID()}", "local", { events += it })
                sdk = GravitySDK.instance
                val content = CampaignContent.fromJson(mapOf("contentId" to "web", "contentType" to "native", "deliveryMethod" to "full_screen",
                    "variables" to mapOf("elements" to listOf(mapOf("type" to "webview", "src" to first)))))
                show(activity, content, ModalImpressionSession { confirmations.incrementAndGet(); true })
            }
            await { onMain { webView()?.title == "First page" } }
            val old = onMain { requireNotNull(webView()) }
            val pageFinished = java.util.concurrent.CountDownLatch(1)
            val visuallyReady = java.util.concurrent.CountDownLatch(1)
            instrumentation.runOnMainSync {
                old.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        if (view.title == "Second page") pageFinished.countDown()
                    }
                }
                old.loadUrl(second)
            }
            assertTrue("Second-page navigation must finish before testing its scroll", pageFinished.await(10, java.util.concurrent.TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                old.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) { visuallyReady.countDown() }
                })
            }
            assertTrue("Second-page layout must be committed", visuallyReady.await(10, java.util.concurrent.TimeUnit.SECONDS))
            instrumentation.runOnMainSync { android.util.Log.i("RESTORE_WEB", "viewport=${old.width}x${old.height} content=${old.contentHeight} progress=${old.progress} scroll=${old.scrollY}") }
            await { onMain { old.title == "Second page" && old.contentHeight > 1000 } }
            instrumentation.runOnMainSync { old.scrollTo(0, 600) }
            await { onMain { old.scrollY == 600 } }
            val history = onMain { old.copyBackForwardList().size }
            assertTrue(history >= 2)
            await { confirmations.get() == 1 }
            scenario.recreate()
            dumpHost(scenario)
            await { onMain { webView() != null } }
            val restored = onMain { requireNotNull(webView()) }
            assertSame("Recreation must retain the live document rather than reload its source", old, restored)
            await { onMain { restored.title == "Second page" && restored.scrollY == 600 } }
            assertEquals(history, onMain { restored.copyBackForwardList().size })
            scenario.onActivity { activity ->
                val wrapper = restored.context as android.content.MutableContextWrapper
                assertSame(activity, wrapper.baseContext)
            }
            assertEquals(1, events.count { it is ContentImpressionEvent })
            assertEquals(0, events.count { it is ContentCloseEvent })
            instrumentation.runOnMainSync { sdk!!.dismissInApp("web") }
            await { events.count { it is ContentCloseEvent } == 1 }
            await { onMain { restored.parent == null && (restored.context as android.content.MutableContextWrapper).baseContext === instrumentation.targetContext.applicationContext } }
        } finally {
            instrumentation.runOnMainSync { sdk?.dispose() }
            scenario.close(); GravitySDK.instance.errorReportingEnabled = true
        }
    }

    private fun dumpHost(scenario: ActivityScenario<ComponentActivity>) {
        scenario.onActivity { a ->
            val decor = a.window.decorView as ViewGroup
            val owner = decor.findViewTreeLifecycleOwner()
            android.util.Log.i("RESTORE_HOST", "host=${System.identityHashCode(a)} state=${a.lifecycle.currentState} owner=${System.identityHashCode(owner)} ownerState=${owner?.lifecycle?.currentState}")
            for (i in 0 until decor.childCount) {
                val child = decor.getChildAt(i)
                android.util.Log.i("RESTORE_HOST", "child=${child.javaClass.simpleName} attached=${child.isAttachedToWindow} composition=${(child as? ComposeView)?.hasComposition} ownerState=${child.findViewTreeLifecycleOwner()?.lifecycle?.currentState}")
            }
        }
    }

    private fun dataPage(title: String): String = "data:text/html;base64," + Base64.encodeToString(
        "<html><head><title>$title</title></head><body style='height:5000px'><p>$title</p></body></html>".toByteArray(), Base64.NO_WRAP)

    private fun show(activity: Activity, content: CampaignContent, opening: ModalImpressionSession) {
        val method = GravitySDK::class.java.getDeclaredMethod("showBackendContent", Activity::class.java,
            CampaignContent::class.java, Campaign::class.java, Item::class.java, ModalImpressionSession::class.java)
        method.isAccessible = true
        method.invoke(GravitySDK.instance, activity, content, Campaign(null, emptyList()), null, opening)
    }

    private fun webView(): WebView? = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::views)
        .filterIsInstance<WebView>().firstOrNull { it.isAttachedToWindow }
    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }
    private fun await(condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < end) { if (condition()) return; Thread.sleep(30) }
        val root = ui.rootInActiveWindow
        val info = "Active accessibility root: ${root?.packageName}"
        android.util.Log.e("RESTORE_FAILURE", info ?: "No accessibility root")
        val bitmap = ui.takeScreenshot()
        if (bitmap != null) java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "restore-failure.png")
            .outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("Condition did not become true", condition())
    }
    private fun <T> onMain(read: () -> T): T {
        val value = java.util.concurrent.atomic.AtomicReference<T>()
        instrumentation.runOnMainSync { value.set(read()) }; return value.get()
    }
}
