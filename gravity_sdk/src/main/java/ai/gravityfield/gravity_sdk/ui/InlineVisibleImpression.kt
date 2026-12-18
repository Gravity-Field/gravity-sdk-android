package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner

/** Single inline uses Flutter's >=50% visibility and shared 500 ms sampling, without dwell. */
@Composable
internal fun InlineVisibleImpression(
    recreation: InlineRecreationEntry,
    content: CampaignContent,
    campaign: Campaign,
    children: @Composable () -> Unit,
) {
    val load = recreation.singleVisibility
    val view = LocalView.current
    InlineListCardImpressions(
        load = load,
        card = "root",
        // Ordinary impressions retain their existing timing and independent claim.
        onImpression = {},
        onVisible = { ContentEventService.instance.sendInlineVisibleImpression(content, campaign) },
        canNotify = {
            recreation.isCurrentIdentity() && recreation.singleVisibility === load && view.windowVisibility == View.VISIBLE &&
                view.findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false
        },
        batchVisibility = true,
        content = children,
    )
}
