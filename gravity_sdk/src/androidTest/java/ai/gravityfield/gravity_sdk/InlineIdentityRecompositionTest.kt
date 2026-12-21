package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

internal object InlineIdentityFixture {
    val tick = mutableIntStateOf(0)
    var viewIds: List<Int>? = null
    fun page() = PageContext(ContextType.OTHER, listOf("same"), "/identity")
}

class InlineIdentityActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ids = InlineIdentityFixture.viewIds
        if (ids == null) setContent {
            val tick = InlineIdentityFixture.tick.intValue
            Column {
                if (tick >= 0) GravityInlineCompose(Modifier.height(120.dp), "context-slot", InlineIdentityFixture.page(), null)
            }
        } else setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            ids.forEach { viewId ->
                val view = LayoutInflater.from(context).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null) as GravityInlineView
                view.id = viewId
                view.init(InlineIdentityFixture.page())
                addView(view, LinearLayout.LayoutParams(-1, 300))
            }
        })
    }
}

class InlineIdentityRecompositionTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    private val events = CopyOnWriteArrayList<TrackingEvent>()

    @Test fun setUserReloadsVisibleContentOnceAndRecreationKeepsIt() = fixture { scenario, server ->
        rendered("Inline first")
        compose.waitUntil(5000) { impressions() == 1 }
        compose.runOnIdle {
            GravitySDK.instance.setUser("second", "session")
            InlineIdentityFixture.tick.intValue++
        }
        rendered("Inline second")
        compose.waitUntil(5000) { impressions() == 2 }
        compose.runOnIdle { InlineIdentityFixture.tick.intValue++ }
        compose.waitForIdle()
        Thread.sleep(700)
        compose.waitForIdle()
        assertEquals("An unrelated recomposition is not a new load", 2, chooses(server))
        assertEquals(2, impressions())
        scenario.recreate()
        rendered("Inline second")
        Thread.sleep(700)
        compose.waitForIdle()
        assertEquals(2, chooses(server))
        assertEquals(2, impressions())
        compose.onNodeWithText("Inline first").assertDoesNotExist()
    }

    @Test fun actualRecreationDoesNotRestoreAnotherUsersContent() = fixture { scenario, server ->
        rendered("Inline first")
        compose.waitUntil(5000) { impressions() == 1 }
        compose.runOnIdle { GravitySDK.instance.setUser("second", "session") }
        scenario.recreate()
        rendered("Inline second")
        compose.waitUntil(5000) { impressions() == 2 }
        assertEquals(2, chooses(server))
        compose.onNodeWithText("Inline first").assertDoesNotExist()
    }

    @Test fun sharedViewIdsDoNotRepeatMoreThanMain() = views(listOf(1001, 1001))
    @Test fun missingViewIdsDoNotRepeatMoreThanMain() = views(listOf(View.NO_ID, View.NO_ID))

    private fun views(ids: List<Int>) = fixture(ids) { scenario, server ->
        compose.waitUntil(5000) { impressions() == 2 }
        val before = chooses(server)
        scenario.recreate()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Inline first").fetchSemanticsNodes(atLeastOneRootRequired = false).size == 2 }
        Thread.sleep(700)
        compose.waitForIdle()
        assertEquals(before, chooses(server))
        assertTrue("Main reports both views again, for four impressions total", impressions() in 2..4)
        android.util.Log.i("InlineIdentity", "ids=$ids choose=${chooses(server)} impressions=${impressions()}")
    }

    private fun fixture(ids: List<Int>? = null, run: (ActivityScenario<InlineIdentityActivity>, RecordingServer) -> Unit) {
        InlineIdentityFixture.viewIds = ids
        InlineIdentityFixture.tick.intValue = 0
        val server = RecordingServer().also { it.start() }
        server.chooseResponder = { body ->
            val user = body.optJSONObject("user")?.optString("custom") ?: "anonymous"
            JSONArray("""[{"payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"same","contentType":"native","deliveryMethod":"inline","variables":{"frameUI":{"container":{"style":{"size":{"height":120}}}},"elements":[{"type":"text","text":"Inline $user"}]}}]}]}]""")
        }
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(instrumentation.targetContext, "identity-local", "identity-local", { events += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("first", "session")
        }
        val scenario = ActivityScenario.launch(InlineIdentityActivity::class.java)
        try { run(scenario, server) } finally {
            scenario.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            server.stop()
        }
    }
    private fun rendered(text: String) {
        compose.waitUntil(5000) { compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
    private fun impressions() = events.count { it is ContentImpressionEvent }
    private fun chooses(server: RecordingServer) = server.recorded.count { it.path.endsWith("/choose") }
}
