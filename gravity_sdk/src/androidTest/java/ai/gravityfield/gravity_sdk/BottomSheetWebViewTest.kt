package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.filters.SdkSuppress
import org.junit.*
import org.junit.Assert.*

@SdkSuppress(minSdkVersion = 29)
class BottomSheetWebViewTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val configuration = SdkConfigurationRule()
    private var originalOrientation = 0
    private var originalPolicy = 0
    @Before fun setup() {
        originalOrientation = rule.activity.resources.configuration.orientation
        originalPolicy = rule.activity.requestedOrientation
    }
    @After fun cleanup() {
        rule.runOnUiThread {
            GravitySDK.instance.dispose()
            rule.activity.requestedOrientation = if (originalOrientation == Configuration.ORIENTATION_LANDSCAPE)
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        rule.waitUntil(10000) { rule.activity.resources.configuration.orientation == originalOrientation }
        rule.runOnUiThread { rule.activity.requestedOrientation = originalPolicy }
    }

    @Test fun viewportHeightPageKeepsBoundedHeightInPortrait() = web(false, "100vh")
    @Test fun viewportHeightPageKeepsBoundedHeightInLandscape() = web(true, "100vh")
    @Test fun shortPageKeepsBoundedHeightInPortrait() = web(false, "auto")
    @Test fun shortPageKeepsBoundedHeightInLandscape() = web(true, "auto")
    @Test fun mixedLongPageKeepsItsOwnScrollingInPortrait() = web(false, "300vh", mixed = true)
    @Test fun mixedLongPageKeepsItsOwnScrollingInLandscape() = web(true, "300vh", mixed = true)
    @Test fun productGridStillScrollsInPortrait() = native(false, grid = true)
    @Test fun productGridStillScrollsInLandscape() = native(true, grid = true)
    @Test fun itemsRowStillScrollsInPortrait() = native(false, grid = false)
    @Test fun itemsRowStillScrollsInLandscape() = native(true, grid = false)

    private fun web(landscape: Boolean, height: String, mixed: Boolean = false) {
        initialize(landscape)
        val html = "<html><head><title>Sheet viewport</title><meta name='viewport' content='width=device-width'><style>html,body{height:100%;margin:0}div{height:$height}</style></head><body><div>Page body</div></body></html>"
        val src = "data:text/html;base64," + Base64.encodeToString(html.toByteArray(), Base64.NO_WRAP)
        val elements = (if (mixed) listOf(mapOf("type" to "text", "text" to "Native header")) else emptyList()) +
            mapOf("type" to "webview", "src" to src)
        show(content(elements))
        rule.waitUntil(10000) { onMain { webView()?.title == "Sheet viewport" } }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        val web = onMain { requireNotNull(webView()) }
        val viewport = rule.activity.resources.displayMetrics.heightPixels
        val actual = onMain { web.height }
        android.util.Log.i("SheetWebView", "landscape=$landscape page=$height mixed=$mixed height=$actual viewport=$viewport")
        assertTrue("WebView must keep a bounded sheet viewport: height=$actual viewport=$viewport", actual >= viewport * 0.55)
        val headerHeight = if (mixed) rule.onNodeWithText("Native header").fetchSemanticsNode().boundsInRoot.height else 0f
        val mainHeight = onMain { rule.activity.window.decorView.height - (rule.activity.window.decorView.rootWindowInsets?.systemWindowInsetBottom ?: 0) } - headerHeight
        assertEquals("Keep the main sheet viewport without a second top inset", mainHeight, actual.toFloat(), 3f)
        if (mixed) {
            rule.onNodeWithText("Native header").assertIsDisplayed()
            rule.runOnUiThread { web.scrollTo(0, 200) }
            rule.waitUntil(5000) { onMain { web.scrollY > 0 } }
            assertEquals(actual, onMain { web.height })
        }
    }

    private fun native(landscape: Boolean, grid: Boolean) {
        initialize(landscape)
        val element = if (grid) mapOf("type" to "products-container", "style" to mapOf("productContainerType" to "grid"))
        else mapOf("type" to "items-container", "style" to mapOf("size" to mapOf("height" to 100)),
            "itemCard" to mapOf("template" to mapOf("frameUI" to mapOf("container" to mapOf("style" to mapOf("size" to mapOf("width" to 160, "height" to 80)))),
                "elements" to listOf(mapOf("type" to "text", "text" to "label")))))
        val base = content(listOf(element))
        show(if (grid) base.copy(products = Products("local", false, null, (1..20).map { Slot(emptyMap(), false, it, "slot-$it", null) }, null, null))
            else base.copy(items = (1..20).map { Item("item-$it", mapOf("label" to "Item $it")) }))
        rule.waitUntil(5000) { rule.onAllNodesWithText(if (grid) "Product 1" else "Item 1").fetchSemanticsNodes().isNotEmpty() }
        if (grid) rule.onNodeWithText("Product 20").performScrollTo().assertIsDisplayed()
        else {
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(19)
            rule.onNodeWithText("Item 20").assertIsDisplayed()
        }
    }

    private fun initialize(landscape: Boolean) {
        rule.runOnUiThread {
            rule.activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        rule.waitUntil(10000) { rule.activity.resources.configuration.orientation == if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT }
        rule.runOnUiThread {
            rule.activity.actionBar?.hide()
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(rule.activity, "sheet-local", "sheet-local", {}, productViewBuilder = object : ProductViewBuilder {
                @Composable override fun Build(slot: Slot, content: CampaignContent, campaign: Campaign) {
                    Box(Modifier.fillMaxSize()) { Text("Product ${slot.strId}") }
                }
            })
        }
        rule.setContent { }
    }
    private fun content(elements: List<Map<String, Any>>) = CampaignContent.fromJson(mapOf("contentId" to "web-sheet",
        "contentType" to "native", "deliveryMethod" to "bottom_sheet", "variables" to mapOf("elements" to elements)))
    private fun show(content: CampaignContent) = rule.runOnUiThread {
        val method = GravitySDK::class.java.getDeclaredMethod("showBackendContent", Activity::class.java,
            CampaignContent::class.java, Campaign::class.java, Item::class.java, ModalImpressionSession::class.java)
        method.isAccessible = true
        assertTrue(method.invoke(GravitySDK.instance, rule.activity, content, Campaign(null, emptyList()), null, ModalImpressionSession { true }) as Boolean)
    }
    private fun webView(): WebView? = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::views)
        .filterIsInstance<WebView>().firstOrNull { it.isAttachedToWindow }
    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }
    private fun <T> onMain(read: () -> T): T {
        val result = java.util.concurrent.atomic.AtomicReference<T>()
        rule.runOnUiThread { result.set(read()) }
        return result.get()
    }
}
