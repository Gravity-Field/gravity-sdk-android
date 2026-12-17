package ai.gravityfield.gravity_sdk.ui

import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class InlineVisibilityBatchTest {
    private val first = Any()
    private val second = Any()
    @After fun cleanup() { InlineVisibilityBatch.forget(first); InlineVisibilityBatch.forget(second) }
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    @Test fun placementsShareTheFirstScheduled500msBatchAndUseLatestGeometry() {
        val callbacks = mutableListOf<String>()
        InlineVisibilityBatch.schedule(first) { callbacks += "stale" }
        advance(250)
        InlineVisibilityBatch.schedule(first) { callbacks += "latest" }
        InlineVisibilityBatch.schedule(second) { callbacks += "second" }
        advance(249)
        assertTrue(callbacks.isEmpty())
        advance(1)
        assertEquals(listOf("latest", "second"), callbacks)
        advance(500)
        assertEquals(2, callbacks.size)
    }

    @Test fun samplingDoesNotRequireContinuousVisibilityFor500ms() {
        var fraction = 0.0
        var callbacks = 0
        InlineVisibilityBatch.schedule(first) { if (fraction >= 0.5) callbacks++ }
        advance(499)
        fraction = 0.5
        advance(1)
        assertEquals(1, callbacks)
    }

    @Test fun forgettingTheLastPlacementCancelsItsBatchAndStartsAFreshInterval() {
        var callbacks = 0
        InlineVisibilityBatch.schedule(first) { callbacks++ }
        advance(250)
        InlineVisibilityBatch.forget(first)
        advance(250)
        assertEquals(0, callbacks)
        InlineVisibilityBatch.schedule(second) { callbacks++ }
        advance(499)
        assertEquals(0, callbacks)
        advance(1)
        assertEquals(1, callbacks)
    }
}
