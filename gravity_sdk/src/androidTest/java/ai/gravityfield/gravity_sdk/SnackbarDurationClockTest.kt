package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.ui.showGravitySnackbar
import ai.gravityfield.gravity_sdk.ui.GravitySnackbarOverlay
import ai.gravityfield.gravity_sdk.ui.GravitySnackbarOverlayState
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnackbarDurationClockTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val present = mutableStateOf(true)
    private var closed = 0

    private fun show(duration: Long) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                if (present.value) {
                    val host = remember { GravitySnackbarOverlayState() }
                    LaunchedEffect(Unit) { showGravitySnackbar(host, duration); closed++ }
                    GravitySnackbarOverlay(host, { 0 }, { host.dismiss() }) { Box(Modifier.height(30.dp)) }
                }
            }
        }
        rule.runOnIdle { if(duration > 0) assertEquals(0, closed) }
    }

    private fun advance(millis: Long) = rule.mainClock.advanceTimeBy(millis, ignoreFrameDuration = true)

    @Test fun twoSecondTimerThenExitClosesExactlyOnce() {
        show(2000L)
        advance(1999)
        rule.runOnIdle { assertEquals(0, closed) }
        advance(1)
        rule.runOnIdle { assertEquals(0, closed) }
        advance(400)
        rule.runOnIdle { assertEquals(1, closed) }
        advance(10_000)
        rule.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun zeroDurationClosesImmediately() {
        show(0L)
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        rule.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun explicitFourSecondTimerThenExitClosesOnce() {
        show(4000L)
        advance(3999)
        rule.runOnIdle { assertEquals(0, closed) }
        advance(1)
        rule.runOnIdle { assertEquals(0, closed) }
        advance(400)
        rule.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun removalCancelsTimerWithoutASecondClose() {
        show(2000L)
        rule.runOnIdle { present.value = false }
        rule.mainClock.advanceTimeByFrame()
        advance(10_000)
        rule.runOnIdle { assertEquals(0, closed) }
    }
}
