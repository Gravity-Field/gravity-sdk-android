package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class InlineContextReloadTest {
    @get:Rule val compose = createComposeRule()
    @Test fun legacyOverloadReloadsOnlyForDifferentContext() = reload(false)
    @Test fun rulesOverloadReloadsOnlyForDifferentContext() = reload(true)
    @Test fun legacyOverloadRejectsLateOldContext() = late(false)
    @Test fun rulesOverloadRejectsLateOldContext() = late(true)

    private val original = PageContext(ContextType.CATEGORY, listOf("old"), "/old")
    private val updated = original.copy(data = listOf("new"), location = "/new")
    private val events = CopyOnWriteArrayList<TrackingEvent>()
    private fun data(location: String) = JSONArray("""[{"selector":"context-slot","payload":[{"campaignId":"campaign","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"$location","contentType":"native","deliveryMethod":"inline","variables":{"elements":[{"type":"text","text":"Context $location"}]}}]}]}]""")
    private fun location(body: org.json.JSONObject) = body.getJSONObject("ctx").getString("location")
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
    private fun show(page: State<PageContext>, withRules: Boolean) {
        compose.setContent {
            if (withRules) GravityInlineCompose(Modifier.height(120.dp), "context-slot", page.value, null, emptyList())
            else GravityInlineCompose(Modifier.height(120.dp), "context-slot", page.value, null)
        }
    }
    private fun rendered(location: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Context $location").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        compose.onNodeWithText("Context $location").assertIsDisplayed()
    }
    private fun reload(withRules: Boolean) = fixture { server ->
        val page = mutableStateOf(original, neverEqualPolicy())
        show(page, withRules); rendered("/old")
        compose.runOnIdle { page.value = updated }
        rendered("/new")
        assertEquals(listOf("/old", "/new"), server.recorded.filter { it.path.endsWith("/choose") }.map { location(it.body) })
        compose.runOnIdle { page.value = updated.copy(data = updated.data.toList(), attributes = updated.attributes.toMap()) }
        // Let effects and the real dispatcher drain after the forced recomposition.
        compose.waitForIdle(); Thread.sleep(300); compose.waitForIdle()
        assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
        compose.waitUntil(5_000) { events.filterIsInstance<ContentImpressionEvent>().size == 2 }
        assertEquals(listOf("/old", "/new"), events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId })
    }
    private fun late(withRules: Boolean) = fixture { server ->
        val release = CountDownLatch(1)
        val oldEntered = CountDownLatch(1)
        val oldReturned = CountDownLatch(1)
        server.chooseResponder = {
            val location = location(it)
            if (location == "/old") {
                oldEntered.countDown()
                release.await(30, TimeUnit.SECONDS)
                oldReturned.countDown()
            }
            data(location)
        }
        try {
            val page = mutableStateOf(original)
            show(page, withRules)
            assertTrue(oldEntered.await(5, TimeUnit.SECONDS))
            compose.runOnIdle { page.value = updated }
            rendered("/new")
            release.countDown(); assertTrue(oldReturned.await(5, TimeUnit.SECONDS))
            compose.waitForIdle(); Thread.sleep(300); compose.waitForIdle()
            compose.onNodeWithText("Context /old").assertDoesNotExist()
            compose.onNodeWithText("Context /new").assertIsDisplayed()
            assertEquals(listOf("/new"), events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId })
            // The user-change retry must retain the latest context rather than the original callback's value.
            compose.runOnIdle { GravitySDK.instance.setUser("next-owner", "next-session"); page.value = original }
            rendered("/old")
            assertEquals(listOf("/old", "/new", "/old"), server.recorded.filter { it.path.endsWith("/choose") }.map { location(it.body) })
        } finally { release.countDown() }
    }
}
