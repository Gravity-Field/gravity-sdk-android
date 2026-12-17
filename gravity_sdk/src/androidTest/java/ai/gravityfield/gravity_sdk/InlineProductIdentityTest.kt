package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class InlineProductIdentityTest(private val host: String, private val kind: String, private val equal: Boolean) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}_{1}_equal={2}") fun cases() =
            listOf("compose", "view", "list").flatMap { h -> listOf("row", "grid").flatMap { k -> listOf(false, true).map { e -> arrayOf(h, k, e) } } }
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    @Test fun eachUsersProductsHaveTheirOwnClaimsEvenWithMatchingIdsAndValues() {
        awaitInlinePortrait(compose)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        server.chooseResponder = { body ->
            val user = body.getJSONObject("user").optString("custom")
            lifecycleResponse(server, if (equal) "Equal response" else "Race $user", kind).also { response ->
                response.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
                    .getJSONObject("products").getJSONArray("slots").getJSONObject(1).remove("slotId")
            }
        }
        val gate = InlineLifecycleGate()
        Dispatchers.setMain(gate)
        var scenario: ActivityScenario<InlineLifecycleActivity>? = null
        try {
            instrumentation.runOnMainSync {
                InlineLifecycleFixture.reset(host)
                GravitySDK.instance.errorReportingEnabled = false
                GravitySDK.initialize(instrumentation.targetContext, "products-local", "products-local", { events += it }, productViewBuilder = lifecycleProductBuilder)
                GravitySDK.instance.setOptions(null, null, server.url)
                GravitySDK.instance.setUser("first", "session")
            }
            scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
            startInlineLifecycle(compose)
            compose.waitUntil(8000) { compose.mainClock.advanceTimeBy(100); events.count { it is ProductImpressionEvent } == 2 }
            gate.arm(); scenario.recreate(); gate.await()
            compose.waitForIdle()
            assertEquals(2, events.count { it is ProductImpressionEvent })
            instrumentation.runOnMainSync { GravitySDK.instance.setUser("second", "session") }
            gate.release()
            compose.waitUntil(8000) { compose.mainClock.advanceTimeBy(100); events.count { it is ContentImpressionEvent } == 2 }
            compose.waitUntil(8000) { compose.mainClock.advanceTimeBy(100); events.count { it is ProductImpressionEvent } == 4 }
            compose.waitUntil(5000) { server.recorded.count { it.path.startsWith("/product/") } == 4 }
            compose.onNodeWithText(if (equal) "Equal response" else "Race second").assertIsDisplayed()
            assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
            assertEquals(4, events.count { it is ProductImpressionEvent })
            android.util.Log.i("InlineProducts", "$host $kind equal=$equal choose=2 content=2 products=4")
        } finally {
            gate.release(); scenario?.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            Dispatchers.resetMain(); server.stop()
        }
    }
}
