package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.DEFAULT_SNACKBAR_DURATION_MS
import ai.gravityfield.gravity_sdk.models.ElementType
import ai.gravityfield.gravity_sdk.models.TemplateSystemName
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.AccessibilityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun CampaignContent.snackbarDurationMillis(accessibilityManager: AccessibilityManager? = null): Long {
    val durationMillis = variables?.frameUI?.snackbarDurationMillis ?: DEFAULT_SNACKBAR_DURATION_MS
    if (durationMillis == Long.MAX_VALUE) return Long.MAX_VALUE
    return accessibilityManager?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = durationMillis,
        containsIcons = true,
        containsText = true,
        containsControls = templateSystemName == TemplateSystemName.SNACKBAR_2 &&
            variables?.elements?.any { it.type == ElementType.BUTTON } == true,
    ) ?: durationMillis
}

/** The overlay owns exit animation; this timer waits for its physical dismissal. */
internal suspend fun showGravitySnackbar(state: GravitySnackbarOverlayState, durationMillis: Long) = coroutineScope {
    val timer = launch { delay(durationMillis); state.dismiss() }
    try {
        snapshotFlow { state.isDismissed }.first { it }
        timer.cancel()
        state.awaitDismissed()
    } catch (cancelled: CancellationException) {
        state.cancel()
        throw cancelled
    } finally {
        timer.cancel()
    }
}
