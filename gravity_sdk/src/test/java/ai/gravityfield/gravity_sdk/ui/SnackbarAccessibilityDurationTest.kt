package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.CampaignContent
import android.os.Looper
import androidx.compose.ui.platform.AccessibilityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SnackbarAccessibilityDurationTest {
    private fun content(template: String = "snackbar-2", hasButton: Boolean = true, duration: Number = 2) =
        CampaignContent.fromJson(mapOf(
            "contentId" to "accessible", "contentType" to "native", "deliveryMethod" to "snackbar",
            "templateSystemName" to template,
            "variables" to mapOf(
                "frameUI" to mapOf("container" to emptyMap<String, Any?>(), "params" to mapOf("duration" to duration)),
                "elements" to if (hasButton) listOf(mapOf("type" to "button", "text" to "Action")) else emptyList(),
            ),
        ))

    private data class TimeoutRequest(val millis: Long, val icons: Boolean, val text: Boolean, val controls: Boolean)

    private class LongerTimeout : AccessibilityManager {
        val requests = mutableListOf<TimeoutRequest>()
        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean,
        ): Long {
            requests += TimeoutRequest(originalTimeoutMillis, containsIcons, containsText, containsControls)
            return 6000L
        }
    }

    @Test fun accessibilityRecommendationExtendsActualTimeout() = runBlocking {
        val manager = LongerTimeout()
        val host = GravitySnackbarOverlayState()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val showing = scope.async { showGravitySnackbar(host, content().snackbarDurationMillis(manager)) }
        val looper = shadowOf(Looper.getMainLooper())
        try {
            looper.idle()
            looper.idleFor(2500, TimeUnit.MILLISECONDS)
            assertFalse("Accessibility settings extend the configured two seconds", host.isDismissed)
            looper.idleFor(3499, TimeUnit.MILLISECONDS)
            assertFalse(host.isDismissed)
            looper.idleFor(1, TimeUnit.MILLISECONDS)
            assertTrue(host.isDismissed)
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            looper.idle()
            assertFalse("Wait for the overlay exit before returning", showing.isCompleted)
            host.removed()
            looper.idle()
            assertTrue("The exit completion must resume the timer coroutine", showing.isCompleted)
            assertEquals(Unit, showing.await())
            assertEquals(listOf(TimeoutRequest(2000L, true, true, true)), manager.requests)
        } finally { scope.cancel(); looper.idle() }
    }

    @Test fun onlyTheSecondTemplateWithAButtonReportsControls() {
        val manager = LongerTimeout()
        content(template = "snackbar-1").snackbarDurationMillis(manager)
        content(hasButton = false).snackbarDurationMillis(manager)
        content().snackbarDurationMillis(manager)
        assertEquals(listOf(
            TimeoutRequest(2000L, true, true, false),
            TimeoutRequest(2000L, true, true, false),
            TimeoutRequest(2000L, true, true, true),
        ), manager.requests)
    }

    @Test fun clampedDurationBypassesAccessibilityRecommendation() {
        val manager = LongerTimeout()
        assertEquals(Long.MAX_VALUE, content(duration = 1e300).snackbarDurationMillis(manager))
        assertTrue("The huge-value sentinel must remain indefinite", manager.requests.isEmpty())
    }
}
