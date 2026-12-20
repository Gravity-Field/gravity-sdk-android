package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import java.util.concurrent.CopyOnWriteArrayList

class InlinePlaceholderScrollTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var server: RecordingServer? = null
    private val events = CopyOnWriteArrayList<TrackingEvent>()
    private fun settle(ms: Long) { val e = SystemClock.uptimeMillis() + ms; while (SystemClock.uptimeMillis() < e) { rule.waitForIdle(); SystemClock.sleep(30) }; rule.waitForIdle() }
    @After fun cleanup() {
        server?.stop()
        rule.runOnUiThread { if (GravitySDK.isInitialized) GravitySDK.instance.dispose() }
        GravitySDK.instance.errorReportingEnabled = true
    }
    private fun start(data: (RecordingServer) -> String): RecordingServer {
        val fixture = RecordingServer().also { server = it; it.start() }
        fixture.chooseData = JSONArray(data(fixture))
        GravitySDK.instance.errorReportingEnabled = false
        rule.runOnUiThread { rule.activity.actionBar?.hide(); GravitySDK.initialize(rule.activity, "local", "scroll-${java.util.UUID.randomUUID()}", { events += it }); GravitySDK.instance.setOptions(null, null, fixture.url); GravitySDK.instance.setUser("owner", "ses") }
        return fixture
    }
    private fun root(u: String, id: String, ph: String?, elements: String) = """{"contentId":"$id",${if (ph == null) "" else "\"placeholderId\":\"$ph\","}"contentType":"native","deliveryMethod":"inline","events":[{"type":"impression","urls":["$u/impression/$id"]},{"type":"visible_impression","urls":["$u/visible/$id"]}],"variables":{"onImpression":{"action":"impression"},"onVisibleImpression":{"action":"visible_impression"},"frameUI":{"container":{"style":{"size":{"width":300,"height":100}}}},"elements":$elements}}"""
    private fun campaign(vararg roots: String) = """[{"selector":"context-slot","payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[${roots.joinToString(",")}]}]}]"""
    private fun fixture(u: String): String {
        val row = """[{"type":"items-container","style":{"size":{"height":90}},"itemCard":{"template":{"frameUI":{"container":{"style":{"size":{"width":200,"height":80}}}},"elements":[{"type":"text","text":"","src":"t"}]}}}]"""
        return campaign(root(u, "def", null, row).withItems("def"), root(u, "A", "p1", row).withItems("A"))
    }
    private fun String.withItems(id: String) = dropLast(1) + ""","items":[${(0..9).joinToString(",") { """{"id":"$id$it","values":{"t":"$id-item$it","text":"$id-item$it"}}""" }}]}"""

    private fun xml(page: PageContext, id: String?): (android.content.Context) -> GravityInlineView = { c ->
        (android.view.LayoutInflater.from(c).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null) as GravityInlineView).apply { setPlaceholderId(id); init(page) }
    }

    @Test fun placeholderDoesNotReadOrOverwriteDefaultScroll() {
        start { fixture(it.url) }; val page = PageContext(ContextType.OTHER, emptyList(), "/scroll")
        var showA by mutableStateOf(false); var gen by mutableStateOf(0)
        rule.setContent { Column {
            key("d$gen") { AndroidView(xml(page, null), Modifier.size(320.dp, 100.dp)) }
            if (showA) key("a$gen") { AndroidView(xml(page, "p1"), Modifier.size(320.dp, 100.dp)) }
        } }
        rule.waitUntil(8000) { events.any { it is ContentImpressionEvent } }; rule.waitForIdle()
        rule.onAllNodes(hasScrollToIndexAction())[0].performTouchInput { swipeLeft(startX = right - 5, endX = left + 5, durationMillis = 600) }
        rule.waitForIdle(); settle(500)
        val saved = GravitySDK.instance.getInlineViewCache("context-slot", page)!!.scrollPosition!!
        assertTrue(saved.index > 0 || saved.offset > 0)
        val before = events.count { it is ContentImpressionEvent }
        rule.runOnUiThread { showA = true }
        rule.waitUntil(8000) { events.count { it is ContentImpressionEvent } > before }; rule.waitForIdle()
        fun offsets() = rule.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes(false).map { it.config[androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange].value() }
        val defaultOffset = offsets()[0]
        val placeholderInitialOffset = offsets()[1]
        rule.onAllNodes(hasScrollToIndexAction())[1].performScrollToIndex(0)
        settle(500)
        rule.onAllNodes(hasScrollToIndexAction())[1].performTouchInput { swipeLeft(startX = right - 5, endX = left + 5, durationMillis = 600) }
        settle(500)
        rule.onAllNodes(hasScrollToIndexAction())[1].performTouchInput { swipeRight(startX = left + 5, endX = right - 5, durationMillis = 600) }
        rule.waitForIdle(); settle(500)
        val afterPlaceholder = GravitySDK.instance.getInlineViewCache("context-slot", page)!!.scrollPosition!!
        rule.runOnUiThread { showA = false; gen++ }
        settle(1500)
        assertEquals("New placeholder starts at the beginning", 0f, placeholderInitialOffset, 1f)
        assertEquals("Placeholder must preserve the default index", saved.index, afterPlaceholder.index)
        assertEquals("Placeholder must preserve the default offset", saved.offset, afterPlaceholder.offset)
        assertEquals("Default placement restores its own position", defaultOffset, offsets().single(), 1f)
    }

}
