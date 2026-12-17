package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import ai.gravityfield.gravity_sdk.ui.GravityInlineListView
import android.app.UiAutomation
import android.content.res.Configuration
import java.lang.ref.WeakReference
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

internal object InlineRecreationFixture {
    @Volatile var activity: WeakReference<InlineRecreationActivity>? = null
    var viewMode = false
    var listMode = false
    var copies = 1
    val page = mutableStateOf(PageContext(ContextType.OTHER, emptyList(), "/old"))
    val viewId = View.generateViewId()
}

class InlineRecreationActivity : ComponentActivity() {
    lateinit var inlineView: GravityInlineView
    lateinit var inlineList: GravityInlineListView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        InlineRecreationFixture.activity = WeakReference(this)
        if (InlineRecreationFixture.listMode) {
            inlineList = (LayoutInflater.from(this).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list, null) as GravityInlineListView).apply {
                id = InlineRecreationFixture.viewId
                init(InlineRecreationFixture.page.value)
                setRules(listOf(RtRule("filter", emptyList())))
            }
            setContentView(inlineList)
        } else if (InlineRecreationFixture.viewMode) {
            val test = InstrumentationRegistry.getInstrumentation().context
            val xml = test.resources.getIdentifier("inline_context", "layout", test.packageName)
            inlineView = (LayoutInflater.from(this).inflate(test.resources.getXml(xml), null) as GravityInlineView).apply {
                id = InlineRecreationFixture.viewId
                init(InlineRecreationFixture.page.value)
            }
            setContentView(inlineView)
        } else setContent {
            Column {
                repeat(InlineRecreationFixture.copies) {
                    GravityInlineCompose(Modifier.height(120.dp), "context-slot", InlineRecreationFixture.page.value, null)
                }
            }
        }
    }
}

class InlineRecreationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val events = CopyOnWriteArrayList<TrackingEvent>()

    @Test fun composeRecreationKeepsContentRequestAndImpression() = exercise(false)
    @Test fun viewRecreationKeepsContentRequestAndImpression() = exercise(true)
    @Test fun identicalComposePlacementsKeepSeparateImpressions() = exercise(false, copies = 2)
    @Test fun aFinishedActivityStartsANewShowing() = exercise(false, finishInstead = true)
    @Test fun composeGridKeepsMissingSlotClaimsAcrossRecreation() = exercise(false, grid = true)
    @Test fun viewGridKeepsMissingSlotClaimsAcrossRecreation() = exercise(true, grid = true)
    @Test fun listGridKeepsMissingSlotClaimsAcrossRecreation() = exercise(false, list = true, grid = true)
    @Test fun listRecreationRetainsRuleLoadAndBothImpressions() = exercise(false, list = true)
    @Test fun physicalListRotationRetainsRuleLoadAndBothImpressions() = exercise(false, list = true, rotateDisplay = true)
    @Test fun physicalComposeRotationKeepsOneShowing() = exercise(false, rotateDisplay = true)
    @Test fun physicalViewRotationKeepsOneShowing() = exercise(true, rotateDisplay = true)

    private fun exercise(view: Boolean, copies: Int = 1, finishInstead: Boolean = false, rotateDisplay: Boolean = false, list: Boolean = false, grid: Boolean = false) {
        InlineRecreationFixture.viewMode = view
        InlineRecreationFixture.listMode = list
        InlineRecreationFixture.copies = copies
        InlineRecreationFixture.page.value = PageContext(ContextType.OTHER, emptyList(), "/old")
        val server = RecordingServer().also { it.start() }
        server.chooseResponder = { body ->
            val page = body.getJSONObject("ctx").getString("location")
            JSONArray("""[{"payload":[{"campaignId":"retained","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"same-content","contentType":"native","deliveryMethod":"inline","events":[{"type":"impression","urls":["${server.url}/impression"]},{"type":"visible_impression","urls":["${server.url}/visible"]}],"variables":{"onImpression":{"action":"impression"},"onVisibleImpression":{"action":"visible_impression"},"frameUI":{"container":{"style":{"size":{"width":200,"height":120}}}},"elements":[{"type":"text","text":"Retained $page"}]}}]}]}]""").also { data ->
                if (grid) {
                    val content = data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
                    val variables = content.getJSONObject("variables")
                    variables.getJSONObject("frameUI").getJSONObject("container").getJSONObject("style").getJSONObject("size").put("height", 300)
                    variables.getJSONArray("elements").put(org.json.JSONObject().put("type", "products-container")
                        .put("style", org.json.JSONObject().put("productContainerType", "grid")))
                    content.put("products", org.json.JSONObject().put("strategyId", "local").put("fallback", false)
                        .put("slots", JSONArray().also { slots -> repeat(2) { index ->
                            slots.put(org.json.JSONObject().put("strId", index + 1).put("fallback", false).put("item", org.json.JSONObject()))
                        } }))
                }
            }
        }
        GravitySDK.initialize(InstrumentationRegistry.getInstrumentation().targetContext, "local-key", "local-section", { events += it },
            productViewBuilder = if (grid) object : ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder {
                @androidx.compose.runtime.Composable override fun Build(slot: Slot, content: CampaignContent, campaign: ai.gravityfield.gravity_sdk.network.Campaign) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) { androidx.compose.material3.Text("Retained product ${slot.strId}") }
                }
            } else null)
        val sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url); sdk.setUser("owner", "session")
        var originalRotation = 0
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val originalAutomaticRotation = android.provider.Settings.System.getInt(InstrumentationRegistry.getInstrumentation().targetContext.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0)
        var scenario = ActivityScenario.launch(InlineRecreationActivity::class.java)
        try {
            rendered("/old", copies)
            compose.waitUntil(5000) { impressions() == copies }
            if (list) compose.waitUntil(5000) {
                events.count { it is ContentVisibleImpressionEvent } == 1 &&
                    server.recorded.count { it.path == "/impression" } == 1 &&
                    server.recorded.count { it.path == "/visible" } == 1
            }
            if (grid) compose.waitUntil(5000) { events.count { it is ProductImpressionEvent } == 2 }
            val requests = server.recorded.count { it.path.endsWith("/choose") }
            if (finishInstead) {
                scenario.close()
                scenario = ActivityScenario.launch(InlineRecreationActivity::class.java)
                rendered("/old", copies)
                compose.waitUntil(5000) { impressions() == copies * 2 }
                assertEquals(requests + copies, server.recorded.count { it.path.endsWith("/choose") })
                return
            }
            if (rotateDisplay) {
                val old = InlineRecreationFixture.activity?.get()
                scenario.onActivity { originalRotation = it.windowManager.defaultDisplay.rotation }
                val targetOrientation = if (old?.resources?.configuration?.orientation == Configuration.ORIENTATION_LANDSCAPE)
                    Configuration.ORIENTATION_PORTRAIT else Configuration.ORIENTATION_LANDSCAPE
                val rotation = if (targetOrientation == Configuration.ORIENTATION_LANDSCAPE) UiAutomation.ROTATION_FREEZE_90 else UiAutomation.ROTATION_FREEZE_0
                assertTrue(automation.setRotation(rotation))
                compose.waitUntil(10000) {
                    val activity = InlineRecreationFixture.activity?.get()
                    activity != null && activity !== old && activity.resources.configuration.orientation == targetOrientation
                }
            } else scenario.recreate()
            rendered("/old", copies)
            compose.waitForIdle()
            assertEquals("A recreated showing must not request again", requests, server.recorded.count { it.path.endsWith("/choose") })
            assertEquals("A recreated showing must not count again", copies, impressions())
            if (grid) {
                compose.mainClock.advanceTimeBy(1500)
                Thread.sleep(1200)
                compose.waitForIdle()
                assertEquals(2, events.count { it is ProductImpressionEvent })
                return
            }
            if (list) {
                assertEquals(1, events.count { it is ContentVisibleImpressionEvent })
                assertEquals(1, server.recorded.count { it.path == "/impression" })
                assertEquals(1, server.recorded.count { it.path == "/visible" })
            }
            if (!view) return
            // A changed page is a new placement even if the backend reuses contentId.
            scenario.onActivity {
                InlineRecreationFixture.page.value = InlineRecreationFixture.page.value.copy(location = "/new")
                if (view) it.inlineView.init(InlineRecreationFixture.page.value)
            }
            rendered("/new", copies)
            compose.waitUntil(5000) { impressions() == copies * 2 }
            val newPageRequests = server.recorded.count { it.path.endsWith("/choose") && it.body.optJSONObject("ctx")?.optString("location") == "/new" }
            assertTrue("One request per new placement, with identical placements allowed to batch", newPageRequests in 1..copies)
        } finally {
            scenario.close()
            if (rotateDisplay) automation.setRotation(if (originalAutomaticRotation != 0) UiAutomation.ROTATION_UNFREEZE else originalRotation)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { sdk.dispose() }
            server.stop()
        }
    }
    private fun impressions() = events.filterIsInstance<ContentImpressionEvent>().size
    private fun rendered(page: String, count: Int) {
        compose.waitUntil(10000) { compose.onAllNodesWithText("Retained $page").fetchSemanticsNodes(atLeastOneRootRequired = false).size == count }
        compose.onAllNodesWithText("Retained $page")[0].assertIsDisplayed()
    }
}
