package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import ai.gravityfield.gravity_sdk.utils.Logger
import android.view.LayoutInflater
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class InlineViewReinitTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var view: GravityInlineView
    private val original = PageContext(ContextType.CATEGORY, listOf("old"), "/old")
    private val updated = original.copy(data = listOf("new"), location = "/new")
    private val events = CopyOnWriteArrayList<TrackingEvent>()
    private fun data(location: String) = JSONArray("""[{"selector":"context-slot","payload":[{"campaignId":"campaign","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"$location","contentType":"native","deliveryMethod":"inline","variables":{"elements":[{"type":"text","text":"Context $location"}]}}]}]}]""")
    private fun location(body: JSONObject) = body.getJSONObject("ctx").getString("location")
    private fun fixture(block: (RecordingServer) -> Unit) {
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val server = RecordingServer().also { it.start() }
        GravitySDK.initialize(InstrumentationRegistry.getInstrumentation().targetContext, "local", "local", { events.add(it) })
        val sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url); sdk.setUser("owner", "session")
        server.chooseResponder = { data(location(it)) }
        try { block(server) } finally {
            compose.runOnIdle { sdk.dispose() }
            server.stop(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
    private fun show() {
        compose.setContent {
            AndroidView(factory = { context ->
                val test = InstrumentationRegistry.getInstrumentation().context
                val id = test.resources.getIdentifier("inline_context", "layout", test.packageName)
                (LayoutInflater.from(context).inflate(test.resources.getXml(id), null) as GravityInlineView).also {
                    view = it; it.init(original)
                }
            }, modifier = Modifier.height(120.dp))
        }
    }
    private fun rendered(location: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Context $location").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        compose.onNodeWithText("Context $location").assertIsDisplayed()
    }
    private fun impressions() = events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId }
    private fun assertImpressions(vararg expected: String) {
        compose.waitUntil(5_000) { impressions().size >= expected.size }
        compose.waitForIdle()
        assertEquals(expected.toList(), impressions())
    }
    @Test fun changedPageContextStartsANewPlacementEvenForTheSameContent() = fixture { server ->
        show(); rendered("/old"); assertImpressions("/old")
        compose.runOnIdle { view.init(updated) }
        rendered("/new"); assertImpressions("/old", "/new")
        server.chooseResponder = { data("/new") }
        compose.runOnIdle { view.init(updated.copy(location = "/same-content")) }
        compose.waitUntil(5_000) { events.filterIsInstance<ContentLoadEvent>().size == 3 }
        compose.waitForIdle(); assertImpressions("/old", "/new", "/new")
        compose.runOnIdle { view.init(updated.copy(location = "/same-content")); view.setRules(null) }
        compose.waitForIdle(); Thread.sleep(300); compose.waitForIdle()
        assertEquals(3, server.recorded.count { it.path.endsWith("/choose") })
        assertImpressions("/old", "/new", "/new")
        server.chooseResponder = { data(location(it)) }
        // Returning to a previous page shows its cached load, which has already been counted.
        compose.runOnIdle { view.init(original) }
        rendered("/old"); Thread.sleep(700); assertImpressions("/old", "/new", "/new")
        assertEquals(3, server.recorded.count { it.path.endsWith("/choose") })
    }
    @Test fun returningToCachedPageNeitherLoadsNorCountsItAgain() = fixture { server ->
        show(); rendered("/old"); assertImpressions("/old")
        compose.runOnIdle { view.init(updated) }
        rendered("/new"); assertImpressions("/old", "/new")
        compose.runOnIdle { view.init(original) }
        rendered("/old"); Thread.sleep(700); assertImpressions("/old", "/new")
        assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
    }
    @Test fun reinitRejectsThePreviousContextReply() = fixture { server ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val returned = CountDownLatch(1)
        server.chooseResponder = {
            val location = location(it)
            if (location == "/old") { entered.countDown(); release.await(30, TimeUnit.SECONDS); returned.countDown() }
            data(location)
        }
        try {
            show(); assertTrue(entered.await(5, TimeUnit.SECONDS))
            compose.runOnIdle { view.init(updated) }
            rendered("/new"); assertImpressions("/new")
            release.countDown(); assertTrue(returned.await(5, TimeUnit.SECONDS))
            compose.waitForIdle(); Thread.sleep(300); compose.waitForIdle()
            compose.onNodeWithText("Context /old").assertDoesNotExist()
            assertImpressions("/new")
            assertEquals(listOf("/old", "/new"), server.recorded.filter { it.path.endsWith("/choose") }.map { location(it.body) })
        } finally { release.countDown() }
    }
    @Test fun userChangeRetryUsesTheLatestInitContext() = fixture { server ->
        show(); rendered("/old"); assertImpressions("/old")
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        server.chooseResponder = {
            if (location(it) == "/new") { entered.countDown(); release.await(30, TimeUnit.SECONDS) }
            data(location(it))
        }
        try {
            compose.runOnIdle { view.init(updated) }
            compose.waitForIdle()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            compose.onNodeWithText("Context /old").assertDoesNotExist()
            compose.runOnIdle { GravitySDK.instance.setUser("next-owner", "next-session") }
            release.countDown()
            rendered("/new"); assertImpressions("/old", "/new")
            assertEquals(listOf("/old", "/new", "/new"), server.recorded.filter { it.path.endsWith("/choose") }.map { location(it.body) })
        } finally { release.countDown() }
    }
}
