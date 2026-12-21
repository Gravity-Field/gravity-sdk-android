package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import ai.gravityfield.gravity_sdk.utils.ProductEventService
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(Parameterized::class)
class InlineInitializeArgumentsTest(private val host: String, private val change: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}_{1}") fun cases() =
            listOf("compose", "view", "list").flatMap { h ->
                listOf("builder", "filter", "set_user", "reset", "restore", "anonymous").map { c -> arrayOf(h, c) }
            }
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    private fun builder(label: String) = object : ProductViewBuilder {
        @Composable override fun Build(slot: Slot, content: CampaignContent, campaign: Campaign) {
            Box(Modifier.width(64.dp).height(64.dp).clickable {
                ProductEventService.instance.sendProductClick(slot, content, campaign)
            }) { Text("$label ${slot.strId}") }
        }
    }
    @Test fun replacementArgumentsAndExplicitIdentityCommandsKeepTheirMeaning() {
        awaitInlinePortrait(compose)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val before = CopyOnWriteArrayList<TrackingEvent>()
        val after = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        val next = RecordingServer().also { it.start() }
        for (endpoint in listOf(server, next)) endpoint.chooseResponder = { body ->
            lifecycleResponse(endpoint, "User ${body.getJSONObject("user").optString("custom", "anonymous")}", if (change == "builder") "row" else "grid")
        }
        val oldBuilder = builder("Old")
        val newBuilder = builder("New")
        val initialFilter: ProductFilter? = if (change == "filter") ({ it.strId == 1 }) else null
        val updatedFilter: ProductFilter? = if (change == "filter") ({ true }) else null
        var scenario: ActivityScenario<InlineLifecycleActivity>? = null
        fun events() = before.toList() + after.toList()
        fun count(type: Class<*>) = events().count { type.isInstance(it) }
        fun waitFor(type: Class<*>, wanted: Int) = compose.waitUntil(8000) {
            compose.mainClock.advanceTimeBy(100)
            count(type) == wanted
        }
        try {
            instrumentation.runOnMainSync {
                InlineLifecycleFixture.reset(host)
                GravitySDK.instance.errorReportingEnabled = false
                GravitySDK.initialize(instrumentation.targetContext, "arguments-local", "arguments-local", { before += it }, oldBuilder, initialFilter)
                GravitySDK.instance.setOptions(null, null, server.url)
                if (change != "anonymous") GravitySDK.instance.setUser("first", "session")
            }
            scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
            startInlineLifecycle(compose)
            val initialProducts = if (change == "filter") 1 else 2
            waitFor(ContentImpressionEvent::class.java, 1)
            waitFor(ProductImpressionEvent::class.java, initialProducts)
            waitFor(ContentVisibleImpressionEvent::class.java, 1)
            compose.waitUntil(5000) { server.recorded.count { it.path.startsWith("/product/") } == initialProducts }
            when (change) {
                "set_user" -> instrumentation.runOnMainSync { GravitySDK.instance.setUser("second", "session") }
                "reset" -> runBlocking { GravitySDK.instance.resetUser() }
                "restore" -> runBlocking { GravitySDK.instance.restoreUserId("restored-local") }
                else -> InlineLifecycleFixture.initializeOnCreate = {
                    GravitySDK.initialize(instrumentation.targetContext, "arguments-local", "arguments-local", { after += it }, newBuilder, updatedFilter)
                    GravitySDK.instance.setOptions(Options(isReturnCounter = true), null, next.url)
                    if (change != "anonymous") GravitySDK.instance.setUser("first", "session")
                }
            }
            scenario.recreate()
            val retained = change in listOf("builder", "filter", "anonymous")
            val impressions = if (retained) 1 else 2
            val products = if (retained) initialProducts else initialProducts + 2
            if (retained) {
                compose.onNodeWithText("New 1").assertIsDisplayed()
                compose.mainClock.advanceTimeBy(1500); Thread.sleep(300); compose.waitForIdle()
            } else waitFor(ContentImpressionEvent::class.java, impressions)
            waitFor(ProductImpressionEvent::class.java, products)
            waitFor(ContentVisibleImpressionEvent::class.java, impressions)
            observeInlineBatch(compose) {
                assertEquals(impressions, count(ContentImpressionEvent::class.java))
                assertEquals(impressions, count(ContentVisibleImpressionEvent::class.java))
                assertEquals(if (retained) 1 else 2, (server.recorded + next.recorded).count { it.path.endsWith("/choose") })
            }
            if (change in listOf("builder", "filter", "anonymous")) {
                compose.onNodeWithText("New 1").performClick()
                compose.waitUntil(5000) { after.count { it is ProductClickEvent } == 1 }
                assertEquals(0, before.count { it is ProductClickEvent })
                // A new page proves the replacement route/options and callback are live.
                compose.runOnIdle { InlineLifecycleFixture.page.value = InlineLifecycleFixture.originalPage().copy(location = "/arguments-next") }
                compose.waitUntil(8000) { next.recorded.any { it.path.endsWith("/choose") && it.body.getJSONObject("ctx").optString("location") == "/arguments-next" } }
                val request = next.recorded.last { it.path.endsWith("/choose") }
                assertTrue(request.body.getJSONObject("options").getBoolean("isReturnCounter"))
                assertEquals("Bearer arguments-local", request.headers["authorization"])
            } else {
                compose.onNodeWithText(if (change == "set_user") "User second" else "User anonymous").assertIsDisplayed()
                compose.onNodeWithText("User first").assertDoesNotExist()
            }
            android.util.Log.i("InlineInitializeArguments", "$host $change retained=$retained impressions=$impressions products=$products")
        } finally {
            InlineLifecycleFixture.initializeOnCreate = null
            scenario?.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            server.stop(); next.stop()
        }
    }
}
