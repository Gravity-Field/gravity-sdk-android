package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import ai.gravityfield.gravity_sdk.ui.GravityInlineListView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

internal object InlineAcceptedLoadFixture { var mode = "compose" }

class InlineAcceptedLoadActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Box(Modifier.height(180.dp)) {
                val page = PageContext(ContextType.OTHER, emptyList(), "/accepted-load")
                when (InlineAcceptedLoadFixture.mode) {
                    "compose" -> GravityInlineCompose(Modifier, "context-slot", page, null)
                    "view" -> AndroidView(factory = { context ->
                        (LayoutInflater.from(context).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null) as GravityInlineView).apply {
                            id = 4001; init(page)
                        }
                    })
                    "list" -> AndroidView(factory = { context ->
                        (LayoutInflater.from(context).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list, null) as GravityInlineListView).apply {
                            id = 4002; init(page)
                        }
                    })
                }
            }
        }
    }
}

/** Pause only acceptance of an already-read inline result, without adding a production hook. */
private class InlineAcceptanceGate : MainCoroutineDispatcher() {
    private val handler = Handler(Looper.getMainLooper())
    private val pending = mutableListOf<Runnable>()
    @Volatile var armed = false
    val entered = CountDownLatch(1)
    override val immediate: MainCoroutineDispatcher get() = this
    override fun isDispatchNeeded(context: CoroutineContext) = Looper.myLooper() != Looper.getMainLooper()
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        // Attachment has its own Main hop; let it complete before stopping result acceptance.
        val caller = Thread.currentThread().stackTrace.firstOrNull {
            it.className == "ai.gravityfield.gravity_sdk.ui.InlineContentLoaderKt"
        }
        synchronized(pending) {
            if (armed && caller?.methodName == "loadInlineContent") {
                pending += block
                entered.countDown()
            } else handler.post(block)
        }
    }
    fun release() = synchronized(pending) {
        armed = false
        pending.forEach { handler.post(it) }
        pending.clear()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class InlineAcceptedLoadImpressionTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    @Test fun composeCountsTheNewUsersLoadAfterRestoredContentWasComposed() = exercise("compose", false)
    @Test fun viewCountsTheNewUsersLoadWithUnchangedIds() = exercise("view", false)
    @Test fun listCountsTheNewUsersLoadWithUnchangedIds() = exercise("list", false)
    @Test fun composeCountsAnEqualResponseForTheNewUser() = exercise("compose", true)
    @Test fun viewCountsAnEqualResponseForTheNewUser() = exercise("view", true)
    @Test fun listCountsAnEqualResponseForTheNewUser() = exercise("list", true)

    private fun exercise(mode: String, equalResponse: Boolean) {
        InlineAcceptedLoadFixture.mode = mode
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        val users = CopyOnWriteArrayList<String>()
        server.chooseResponder = { body ->
            val user = body.getJSONObject("user").getString("custom")
            users += user
            val label = if (equalResponse) "Equal response" else "Race $user"
            JSONArray("""[{"payload":[{"campaignId":"same-campaign","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"same-content","contentType":"native","deliveryMethod":"inline","events":[{"type":"impression","urls":["${server.url}/impression"]},{"type":"visible_impression","urls":["${server.url}/visible"]}],"variables":{"onImpression":{"action":"impression"},"onVisibleImpression":{"action":"visible_impression"},"frameUI":{"container":{"style":{"size":{"width":200,"height":120}}}},"elements":[{"type":"text","text":"$label"}]}}]}]}]""")
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val gate = InlineAcceptanceGate()
        Dispatchers.setMain(gate)
        var scenario: ActivityScenario<InlineAcceptedLoadActivity>? = null
        fun impressions() = events.count { it is ContentImpressionEvent }
        fun chooses() = server.recorded.count { it.path.endsWith("/choose") }
        try {
            instrumentation.runOnMainSync {
                GravitySDK.instance.errorReportingEnabled = false
                GravitySDK.initialize(instrumentation.targetContext, "accepted-local", "accepted-local", { events += it })
                GravitySDK.instance.setOptions(null, null, server.url)
                GravitySDK.instance.setUser("first", "session")
            }
            scenario = ActivityScenario.launch(InlineAcceptedLoadActivity::class.java)
            compose.waitUntil(5000) { impressions() == 1 && server.recorded.count { it.path == "/impression" } == 1 }
            if (mode == "list") compose.waitUntil(5000) { events.count { it is ContentVisibleImpressionEvent } == 1 }
            gate.armed = true
            scenario.recreate()
            assertTrue("The retained load must reach acceptance before changing user", gate.entered.await(5, TimeUnit.SECONDS))
            compose.waitForIdle()
            assertEquals(1, impressions())
            assertEquals(1, chooses())
            compose.onNodeWithText(if (equalResponse) "Equal response" else "Race first").assertExists()
            instrumentation.runOnMainSync { GravitySDK.instance.setUser("second", "session") }
            gate.release()
            compose.waitUntil(5000) { chooses() == 2 && events.count { it is ContentLoadEvent } == 2 }
            compose.waitUntil(5000) { impressions() == 2 && server.recorded.count { it.path == "/impression" } == 2 }
            if (mode == "list") {
                compose.waitUntil(5000) { events.count { it is ContentVisibleImpressionEvent } == 2 && server.recorded.count { it.path == "/visible" } == 2 }
            }
            compose.waitForIdle()
            compose.onNodeWithText(if (equalResponse) "Equal response" else "Race second").assertIsDisplayed()
            assertEquals(listOf("first", "second"), users.toList())
            assertEquals(2, impressions())
            assertEquals(2, chooses())
            android.util.Log.i("InlineAcceptedLoad", "$mode equal=$equalResponse choose=${chooses()} impressions=${impressions()}")
        } finally {
            gate.release()
            scenario?.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            Dispatchers.resetMain()
            server.stop()
        }
    }
}
