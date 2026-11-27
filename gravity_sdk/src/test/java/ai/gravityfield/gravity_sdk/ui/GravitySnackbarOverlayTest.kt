package ai.gravityfield.gravity_sdk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext

@RunWith(RobolectricTestRunner::class)
// Cover an older supported Android version and keep Compose's test-rule dispatcher separate
// from the SDK-35 event harness's manually driven BroadcastFrameClock.
@Config(sdk = [23])
class GravitySnackbarOverlayTest {
    @get:Rule val compose = createComposeRule()
    private val state = GravitySnackbarOverlayState()
    private var swipes = 0
    private var completed = false
    private var showingJob: Job? = null
    private var composeView: android.view.View? = null

    private fun show(timeoutMillis: Long? = null, density: Density = compose.density) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides density) {
                composeView = LocalView.current
                LaunchedEffect(state) { state.awaitDismissed(); completed = true }
                if (timeoutMillis != null) LaunchedEffect(state) {
                    showingJob = currentCoroutineContext()[Job]
                    showGravitySnackbar(state, timeoutMillis)
                }
                Box(Modifier.fillMaxSize().testTag("root")) {
                    GravitySnackbarOverlay(state, { 100 }, { swipes++; state.dismiss() }) {
                        Box(Modifier.fillMaxWidth().height(120.dp).background(Color.White).testTag("snackbar"))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun appearsUnderTopOffsetWithMargins() {
        show()
        val root = compose.onNodeWithTag("root").fetchSemanticsNode().boundsInRoot
        val child = compose.onNodeWithTag("snackbar").fetchSemanticsNode().boundsInRoot
        val density = compose.density.density
        assertEquals(100f + 8f * density, child.top, 0.5f)
        assertEquals(16f * density, child.left, 0.5f)
        assertEquals(root.right - 16f * density, child.right, 0.5f)
    }

    @Test fun horizontalSafeInsetsKeepCardInsideUsableArea() {
        show()
        compose.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(requireNotNull(composeView),
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(100, 0, 60, 80))
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 50, 0, 0))
                    .build())
        }
        compose.waitForIdle()
        val root = compose.onNodeWithTag("root").fetchSemanticsNode().boundsInRoot
        val card = compose.onNodeWithTag("snackbar").fetchSemanticsNode().boundsInRoot
        val density = compose.density.density
        assertEquals(100f + 16f * density, card.left, 0.5f)
        assertEquals(root.right - 60f - 16f * density, card.right, 0.5f)
        assertEquals(100f + 8f * density, card.top, 0.5f)
    }

    @Test fun sdkTaggedComposeViewIsExcludedFromAppBarSearch() {
        var compositionView: android.view.View? = null
        compose.setContent {
            compositionView = androidx.compose.ui.platform.LocalView.current
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { android.widget.Toolbar(it) },
                modifier = Modifier.fillMaxWidth().height(150.dp),
            )
        }
        compose.runOnIdle {
            val view = requireNotNull(compositionView)
            val activity = generateSequence(view.context) { (it as? android.content.ContextWrapper)?.baseContext }
                .filterIsInstance<android.app.Activity>().first()
            activity.actionBar?.hide()
            val decor = activity.window.decorView as android.view.ViewGroup
            assertTrue("The untagged host really contains a detectable toolbar",
                snackbarTopOffsetPx(activity, decor, 72) > 72)
            (view.parent as androidx.compose.ui.platform.ComposeView).tag = GRAVITY_OVERLAY_TAG
            assertEquals(72, snackbarTopOffsetPx(activity, decor, 72))
        }
    }

    @Test fun dismissRunsExitAnimationThenCompletes() {
        show()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            state.dismiss()
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        // Apply the target change, then establish the animation's first frame.
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(299, ignoreFrameDuration = true)
        compose.runOnIdle { assertFalse(completed) }
        compose.mainClock.advanceTimeBy(1, ignoreFrameDuration = true)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertTrue(completed) }
        compose.onNodeWithTag("snackbar").assertDoesNotExist()
    }

    @Test fun fastSwipeUpDismisses() {
        show(density = Density(3f))
        compose.onNodeWithTag("snackbar").performTouchInput {
            // 1200 dp/s at density 3.
            swipeWithVelocity(Offset(centerX, bottom - 1), Offset(centerX, 1f), 3600f)
        }
        compose.runOnUiThread { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        compose.runOnIdle { assertEquals(1, swipes) }
    }

    @Test fun swipeBelowLogicalVelocityThresholdDoesNotDismissAtHigherDensity() {
        show(density = Density(3f))
        compose.onNodeWithTag("snackbar").performTouchInput {
            down(Offset(centerX, bottom - 1))
            moveTo(Offset(centerX, centerY), delayMillis = 300)
            // 200 px/s at density 3 is below 100 dp/s, despite exceeding 100 px/s.
            repeat(10) { moveBy(Offset(0f, -6f), delayMillis = 30) }
            up()
        }
        compose.runOnIdle { assertEquals(0, swipes); assertFalse(state.isDismissed) }
    }

    @Test fun slowSwipeUpDoesNotDismiss() {
        show()
        compose.onNodeWithTag("snackbar").performTouchInput {
            down(Offset(centerX, bottom - 1))
            moveTo(Offset(centerX, centerY), delayMillis = 1000)
            repeat(8) { moveBy(Offset(0f, -1f), delayMillis = 50) }
            up()
        }
        compose.runOnIdle { assertEquals(0, swipes); assertFalse(state.isDismissed) }
    }

    @Test fun swipeDownDoesNotDismiss() {
        show()
        compose.onNodeWithTag("snackbar").performTouchInput {
            swipeWithVelocity(Offset(centerX, 1f), Offset(centerX, bottom - 1), 1200f)
        }
        compose.runOnIdle { assertEquals(0, swipes); assertFalse(state.isDismissed) }
    }

    @Test fun exposesPoliteLiveRegion() {
        show()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertExists()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.PaneTitle))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
    }

    @Test fun timeoutKeepsContentUntilDeadlineThenAwaitsExit() {
        compose.mainClock.autoAdvance = false
        show(timeoutMillis = 1000)
        compose.mainClock.advanceTimeBy(900)
        compose.runOnIdle { assertFalse(state.isDismissed); assertFalse(completed) }
        compose.mainClock.advanceTimeBy(120)
        compose.runOnIdle { assertTrue(state.isDismissed); assertFalse(completed) }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle { assertTrue(completed) }
    }

    @Test fun cancellingShowingRemovesContentWithoutWaitingForExit() {
        compose.mainClock.autoAdvance = false
        show(timeoutMillis = 10_000)
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("snackbar").assertExists()
        compose.runOnUiThread {
            requireNotNull(showingJob).cancel()
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("snackbar").assertDoesNotExist()
        compose.runOnIdle { assertTrue(completed) }
    }
}
