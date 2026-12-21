package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.ui.GravityInlineListView
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import ai.gravityfield.gravity_sdk.test.R as TestR

/** wide_test.ttf draws every capital letter three times wider than its size. */
@RunWith(Parameterized::class)
class InlineFontTest(private val host: String) {
    companion object { @JvmStatic @Parameterized.Parameters(name = "{0}") fun hosts() = listOf("compose", "view", "list").map { arrayOf(it) } }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    private val page = PageContext(ContextType.OTHER, emptyList(), "/font")

    @Test fun configuredFontIsUsed() = widths(UISettings(TestR.font.wide_test)).forEach { assertEquals(6f, it, 0.1f) }
    @Test fun systemFontStaysWithoutSettings() = widths(null).forEach { assertTrue("$it", it < 2.5f) }

    private fun inline(a: Activity): View = when (host) {
        "compose" -> ComposeView(a).apply { setContent { GravityInlineCompose(Modifier.height(120.dp), "context-slot", page, null) } }
        "view" -> (LayoutInflater.from(a).inflate(TestR.layout.inline_context, null) as GravityInlineView).apply { init(page) }
        else -> (LayoutInflater.from(a).inflate(TestR.layout.inline_impression_list, null) as GravityInlineListView).apply { init(page) }
    }

    /** Widths of the two-letter text and button label, in font sizes. */
    private fun widths(settings: UISettings?): List<Float> {
        val ins = InstrumentationRegistry.getInstrumentation()
        val server = RecordingServer().also { it.start() }
        server.chooseData = JSONArray("""[{"selector":"${if (host == "list") "impressions" else "context-slot"}","payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"c","contentType":"native","deliveryMethod":"inline","variables":{"frameUI":{"container":{"style":{"size":{"width":240,"height":120}}}},"elements":[{"type":"text","text":"AB","style":{"fontSize":12}},{"type":"button","text":"CD","style":{"textStyle":{"fontSize":12}},"onClick":{"action":"close"}}]}}]}]}]""")
        ins.runOnMainSync {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(ins.targetContext, "font-local", "font-local", {}, uiSettings = settings)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
            InlineVisibilityRecoveryActivity.build = { a -> FrameLayout(a).apply { addView(inline(a), FrameLayout.LayoutParams(-1, (180 * a.resources.displayMetrics.density).toInt())) } }
        }
        try {
            return ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use {
                compose.waitUntil(8000) { compose.onAllNodesWithText("AB", useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
                listOf("AB", "CD").map { text ->
                    val results = mutableListOf<TextLayoutResult>()
                    compose.onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                    val result = results.single()
                    val size = with(result.layoutInput.density) { result.layoutInput.style.fontSize.toPx() }
                    (result.getLineRight(0) - result.getLineLeft(0)) / size
                }
            }
        } finally {
            ins.runOnMainSync { GravitySDK.instance.dispose(); InlineVisibilityRecoveryActivity.build = { View(it) } }
            server.stop()
        }
    }
}
