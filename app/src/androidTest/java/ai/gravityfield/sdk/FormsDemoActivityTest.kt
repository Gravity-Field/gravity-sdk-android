package ai.gravityfield.sdk

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*

class FormsDemoActivityTest {
    @get:Rule val rule=createEmptyComposeRule()
    @Test fun composeExampleUsesTheLocalServerForBothSteps()=exercise(false)
    @Test fun viewExampleUsesTheLocalServerForBothSteps()=exercise(true)
    private fun exercise(view:Boolean) {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val intent=Intent(instrument.targetContext,FormsDemoActivity::class.java).putExtra("viewHost",view)
        ActivityScenario.launch<FormsDemoActivity>(intent).use { scenario ->
            if(view) scenario.onActivity {activity ->(activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0).performClick()}
            else rule.onNodeWithText("Show SDK form").performClick()
            rule.waitUntil(10_000) {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()}
            rule.onNodeWithContentDescription("Оценка 5 из 5").performClick()
            rule.onNodeWithContentDescription("Feedback").performClick().performTextInput("Local server example")
            rule.waitUntil(10_000) { android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                androidx.core.view.ViewCompat.getRootWindowInsets(it)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            } }
            rule.onNodeWithContentDescription("Feedback").assertTextContains("Local server example")
            rule.onNodeWithText("20/120").assertExists()
            rule.mainClock.advanceTimeByFrame()
            rule.waitForIdle()
            val screenshot=instrument.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/fp-android-forms-${if(view) "view" else "compose"}.png")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(screenshot).use {it.readBytes()}
            rule.onNodeWithText("Continue").performScrollTo().performClick()
            rule.waitUntil(10_000) {rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()}
            rule.onNodeWithContentDescription("Feedback").assertTextContains("Local server example")
            rule.onNodeWithText("Finish").performScrollTo().performClick()
            rule.waitUntil(10_000) {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired=false).isEmpty()}
        }
    }
}
