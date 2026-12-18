package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.*
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.*
import android.view.LayoutInflater
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import java.util.concurrent.CopyOnWriteArrayList

class InlineCoalescedPlacementsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var server: RecordingServer? = null
    @After fun cleanup() {
        server?.stop()
        rule.runOnUiThread { if (GravitySDK.isInitialized) GravitySDK.instance.dispose() }
        GravitySDK.instance.errorReportingEnabled = true
    }

    private fun card(url: String, id: String, products: String) = """{"payload":[{"campaignId":"c-$id","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"$id","contentType":"native","deliveryMethod":"inline","events":[{"type":"impression","urls":["$url/impression"]},{"type":"visible_impression","urls":["$url/visible"]}],"variables":{"onImpression":{"action":"impression"},"onVisibleImpression":{"action":"visible_impression"},"frameUI":{"container":{"style":{"size":{"width":200,"height":100}}}},"elements":[{"type":"text","text":"$id"}]}$products}]}]}"""

    /** C: two equal Compose placements mounted together; base counts each placement's impressions. */
    @Test fun twoEqualComposePlacements() {
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val fixture = RecordingServer().also { server = it; it.start() }
        fixture.chooseData = JSONArray("[" + card(fixture.url, "twin", "") + "]")
        GravitySDK.instance.errorReportingEnabled = false
        rule.runOnUiThread { GravitySDK.initialize(rule.activity, "local", "probe-${java.util.UUID.randomUUID()}", { events += it }); GravitySDK.instance.setOptions(null, null, fixture.url); GravitySDK.instance.setUser("owner", "ses") }
        val page = PageContext(ContextType.OTHER, emptyList(), "/twin")
        rule.setContent { Column { repeat(2) { GravityInlineCompose(Modifier.size(200.dp, 100.dp), "twin", page, null) } } }
        rule.waitUntil(8000) { events.count { it is ContentImpressionEvent } == 2 }
        Thread.sleep(3000); rule.waitForIdle()
        val chooses = fixture.recorded.count { it.path.endsWith("/choose") }
        val imp = fixture.recorded.count { it.path == "/impression" }; val vis = fixture.recorded.count { it.path == "/visible" }
        println("PROBE-C choose=$chooses load=${events.count { it is ContentLoadEvent }} impressionEv=${events.count { it is ContentImpressionEvent }} visibleEv=${events.count { it is ContentVisibleImpressionEvent }} /impression=$imp /visible=$vis")
        assertEquals("visible impressions must match ordinary ones", imp, vis)
    }
}
