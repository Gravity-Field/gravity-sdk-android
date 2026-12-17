package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.Element
import ai.gravityfield.gravity_sdk.models.Item
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.toMap
import ai.gravityfield.gravity_sdk.ui.GravityBottomSheetContent
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Before
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BottomSheetViewportTest {
    private val closes = java.util.concurrent.atomic.AtomicInteger()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var originalOrientation = Configuration.ORIENTATION_PORTRAIT
    private var originalPolicy = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    @Before fun captureOrientation() {
        originalOrientation = rule.activity.resources.configuration.orientation
        originalPolicy = rule.activity.requestedOrientation
    }
    @After fun cleanup() {
        rule.runOnUiThread { GravitySDK.instance.dispose() }
        // ui-test-manifest's NOSENSOR policy otherwise preserves the last landscape frame
        // for subsequent ComponentActivity tests. Restore the frame before restoring its policy.
        rule.runOnUiThread { rule.activity.requestedOrientation = if (originalOrientation == Configuration.ORIENTATION_LANDSCAPE)
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        rule.waitUntil(10000) { rule.activity.resources.configuration.orientation == originalOrientation }
        rule.runOnUiThread { rule.activity.requestedOrientation = originalPolicy }
        GravitySDK.instance.errorReportingEnabled = true
    }

    @Test fun actualCampaignKeepsItsButtonInPortrait() = exerciseWindow(false)
    @Test fun actualCampaignKeepsItsButtonInLandscape() = exerciseWindow(true)
    @Test fun tallCampaignRemainsScrollableInsideTheLandscapeWindow() = exerciseWindow(true, tall = true)

    @Test fun weightedSpacerInOrdinarySheetKeepsItsNaturalHeight() {
        initialize()
        val (campaign, content) = fixture()
        val vars = content.variables!!
        val elements = vars.elements.orEmpty()
        val withSpacer = content.copy(variables = vars.copy(elements = elements.dropLast(1) +
            Element.fromJson(mapOf("type" to "spacer", "style" to mapOf("weight" to 1))) + elements.last()))
        val useSpacer = mutableStateOf(false)
        rule.setContent {
            Box(Modifier.width(320.dp).heightIn(max = 700.dp).testTag("natural-sheet")) {
                GravityBottomSheetContent(if (useSpacer.value) withSpacer else content, campaign, {}, null)
            }
        }
        val naturalHeight = rule.onNodeWithTag("natural-sheet").fetchSemanticsNode().boundsInRoot.height
        rule.runOnIdle { useSpacer.value = true }
        rule.waitForIdle()
        val withSpacerHeight = rule.onNodeWithTag("natural-sheet").fetchSemanticsNode().boundsInRoot.height
        assertEquals("An unbounded ordinary scroll column gives weighted spacer zero height", naturalHeight, withSpacerHeight, 1f)
        assertTrue(withSpacerHeight < 700 * rule.activity.resources.displayMetrics.density)
    }

    @Test fun constrainedViewportScrollsTheOriginalCampaignWithoutCompressingItsButton() {
        initialize()
        val (campaign, content) = fixture()
        rule.setContent {
            Box(Modifier.size(320.dp, 120.dp).testTag("viewport")) {
                GravityBottomSheetContent(content, campaign, {}, null)
            }
        }
        try {
            rule.onNodeWithText("Не сейчас").performScrollTo().assertIsDisplayed().assertHeightIsEqualTo(48.dp)
        } finally {
            val image = rule.onNodeWithTag("viewport").captureToImage().asAndroidBitmap()
            java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "sheet-constrained.png")
                .outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun exerciseWindow(landscape: Boolean, tall: Boolean = false) {
        rule.runOnUiThread {
            rule.activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        rule.waitUntil(10000) { rule.activity.resources.configuration.orientation ==
            if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT }
        initialize()
        rule.setContent { }
        val (campaign, original) = fixture()
        val content = if (!tall) original else original.copy(variables = original.variables!!.copy(
            elements = (1..30).map { Element.fromJson(mapOf("type" to "text", "text" to "Extra content $it")) } +
                original.variables.elements.orEmpty(),
        ))
        rule.runOnUiThread {
            val method = GravitySDK::class.java.getDeclaredMethod("showBackendContent", Activity::class.java,
                CampaignContent::class.java, Campaign::class.java, Item::class.java, ModalImpressionSession::class.java)
            method.isAccessible = true
            method.invoke(GravitySDK.instance, rule.activity, content, campaign, null, ModalImpressionSession { true })
        }
        rule.waitUntil(5000) { rule.onAllNodesWithText("Не сейчас").fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1000)
        try {
            if (tall) rule.onNodeWithText("Не сейчас").performScrollTo()
            rule.onNodeWithText("Не сейчас").assertIsDisplayed().assertHeightIsEqualTo(48.dp)
        } finally {
            val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            val name = if (tall) "landscape-tall" else if (landscape) "landscape" else "portrait"
            java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "sheet-$name.png")
                .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        rule.runOnUiThread { GravitySDK.instance.dismissInApp(content.contentId) }
        rule.waitUntil(5000) { closes.get() == 1 }
    }

    private fun initialize() {
        GravitySDK.instance.errorReportingEnabled = false
        rule.runOnUiThread {
            rule.activity.actionBar?.hide()
            GravitySDK.initialize(rule.activity, "sheet-fixture", "local", {
                if (it is ai.gravityfield.gravity_sdk.models.ContentCloseEvent) closes.incrementAndGet()
            })
        }
    }

    private fun fixture(): Pair<Campaign, CampaignContent> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val closeFile = java.io.File(context.filesDir, "sheet-close.png")
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { color = android.graphics.Color.BLACK; strokeWidth = 3f }
        Canvas(bitmap).apply { drawLine(7f, 7f, 25f, 25f, paint); drawLine(25f, 7f, 7f, 25f, paint) }
        closeFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val json = InstrumentationRegistry.getInstrumentation().context.assets.open("bottom-sheet-content.json")
            .bufferedReader().use { it.readText() }
        val campaign = ContentResponse.fromJson(JSONObject(json).toMap()).data.single()
        val original = campaign.payload.single().contents.single()
        val variables = original.variables!!
        val frame = variables.frameUI!!
        val content = original.copy(events = null,
            variables = variables.copy(frameUI = frame.copy(close = frame.close?.copy(image = Uri.fromFile(closeFile).toString()))))
        return campaign to content
    }
}
