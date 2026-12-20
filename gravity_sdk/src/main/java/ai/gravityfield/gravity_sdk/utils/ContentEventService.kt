package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.internal.InlineVisibleImpressionClaim
import ai.gravityfield.gravity_sdk.models.Action
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.ContentActionModel
import ai.gravityfield.gravity_sdk.models.ContentCloseEvent
import ai.gravityfield.gravity_sdk.models.ContentImpressionEvent
import ai.gravityfield.gravity_sdk.models.ContentLoadEvent
import ai.gravityfield.gravity_sdk.models.ContentVisibleImpressionEvent
import ai.gravityfield.gravity_sdk.models.User
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.EngagementHttpException
import ai.gravityfield.gravity_sdk.network.GravityRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal class ContentEventService private constructor() {

    companion object {
        private var _instance = ContentEventService()

        val instance: ContentEventService
            get() = _instance
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())


    fun sendContentLoaded(
        content: CampaignContent,
        campaign: Campaign,
        callbackTrackingEvent: Boolean = true,
        delayTime: Int = 0,
    ) {
        val sdk = GravitySDK.instance
        if (callbackTrackingEvent) {
            sdk.callbackTrackingEvent(ContentLoadEvent(content, campaign, delayTime))
        }
        val onLoad = content.variables?.onLoad ?: return
        trackEngagement(onLoad, content, sdk.apiKey)
    }

    /** List-load dedup is separate from modal URL-wide delivery dedup. */
    fun sendInlineListVisibleImpression(
        content: CampaignContent,
        campaign: Campaign,
        callbackTrackingEvent: Boolean = true,
    ) {
        val claim = content.inlineVisibleImpression
        val sdk = GravitySDK.instance
        if (callbackTrackingEvent && claim.claimSdkCallback()) {
            sdk.callbackTrackingEvent(ContentVisibleImpressionEvent(content, campaign))
        }
        val onImpression = content.variables?.onVisibleImpression ?: return
        val accepted = claim.claimSdk() ?: return
        trackEngagement(onImpression, content, sdk.apiKey, accepted.delivery) { claim.release(accepted.ticket) }
    }

    /** Inline callbacks require an explicit known hook and a matching event, as on Flutter. */
    fun sendInlineVisibleImpression(content: CampaignContent, campaign: Campaign) {
        val hook = content.variables?.onVisibleImpression ?: return
        if (hook.action == Action.UNKNOWN || content.events?.any { it.type == hook.action } != true) return
        val claim = content.inlineVisibleImpression
        val sdk = GravitySDK.instance
        claim.claimSdk()?.let { accepted ->
            trackEngagement(hook, content, sdk.apiKey, accepted.delivery) { claim.release(accepted.ticket) }
        }
        if (!claim.claimSdkCallback()) return
        val callback = when (hook.action) {
            Action.LOAD -> ContentLoadEvent(content, campaign)
            Action.IMPRESSION -> ContentImpressionEvent(content, campaign)
            Action.VISIBLE_IMPRESSION -> ContentVisibleImpressionEvent(content, campaign)
            Action.CLOSE -> ContentCloseEvent(content, campaign)
            else -> null
        }
        callback?.let { sdk.callbackTrackingEvent(it) }
    }

    fun sendContentImpression(
        content: CampaignContent,
        campaign: Campaign,
        callbackTrackingEvent: Boolean = true,
    ) {
        val sdk = GravitySDK.instance
        if (callbackTrackingEvent) {
            sdk.callbackTrackingEvent(ContentImpressionEvent(content, campaign))
        }
        val onImpression = content.variables?.onImpression ?: return
        trackEngagement(onImpression, content, sdk.apiKey)
    }

    /** Modal openings call this once after a content frame, before any close destroys the UI. */
    fun sendModalVisibleImpression(
        sdk: GravitySDK,
        content: CampaignContent,
        campaign: Campaign,
        originalUser: User,
        campaignId: String,
    ): Boolean {
        return sdk.enqueueModalVisibleImpression(content, originalUser, campaignId) {
            sdk.callbackTrackingEvent(ContentVisibleImpressionEvent(content, campaign))
        }
    }

    fun sendContentVisibleImpression(
        content: CampaignContent,
        campaign: Campaign,
        callbackTrackingEvent: Boolean = true,
    ) {
        val sdk = GravitySDK.instance
        if (callbackTrackingEvent) sdk.callbackTrackingEvent(ContentVisibleImpressionEvent(content, campaign))
        val owner = content.inlineVisibleImpression
        val claim = owner.claimHost()
        if (claim.report == ai.gravityfield.gravity_sdk.models.internal.InlineVisibleImpressionClaim.HostReport.DUPLICATE) return
        sdk.presentationGate.visible(content.contentId)
        val action = content.variables?.onVisibleImpression?.action ?: Action.VISIBLE_IMPRESSION
        if (action == Action.UNKNOWN) return
        val event = content.events?.find { it.type == action }
        if (event == null || event.urls.isEmpty()) {
            Logger.e("ContentEvent", "Visible impression has no tracking URL")
            return
        }
        if (claim.report == ai.gravityfield.gravity_sdk.models.internal.InlineVisibleImpressionClaim.HostReport.FIRST) {
            trackEngagement(ContentActionModel(action), content, sdk.apiKey, claim.delivery) { owner.release(claim.ticket) }
            return
        }
        scope.launch {
            var failure: Throwable? = null
            val delivered = try {
                sdk.visibleImpressionDelivery.deliver(event.urls) { failure = it }
            } catch (cancelled: CancellationException) {
                owner.release(claim.ticket)
                throw cancelled
            }
            if (delivered) {
                if (action != Action.VISIBLE_IMPRESSION) return@launch
                sdk.presentationGate.acknowledged(content.contentId)
            } else {
                owner.release(claim.ticket)
                Logger.e("ContentEvent", "Visible impression delivery failed after retries: ${describe(failure)}",
                    cause = failure)
            }
        }
    }

    fun sendContentClosed(
        content: CampaignContent,
        campaign: Campaign,
        callbackTrackingEvent: Boolean = true,
    ) {
        val sdk = GravitySDK.instance
        sdk.presentationGate.closed(content.contentId)
        if (callbackTrackingEvent) {
            sdk.callbackTrackingEvent(ContentCloseEvent(content, campaign))
        }
        val onClose = content.variables?.onClose ?: return
        trackEngagement(onClose, content, sdk.apiKey)
    }

    /** Content clicks have no [Action]: as an action, `click` would also enable buttons that use it. */
    fun sendContentClick(content: CampaignContent) {
        val event = content.events?.find { it.rawType == "click" } ?: return
        val apiKey = GravitySDK.instance.apiKey
        scope.launch {
            try {
                GravityRepository.instance.trackEngagementEvent(event.urls, apiKey)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.e("ContentEvent", "Engagement delivery failed: ${describe(error)}", cause = error)
            }
        }
    }

    /** Status or exception type only: exception text can carry URLs and response details. */
    private fun describe(error: Throwable?): String = when (error) {
        null -> "unknown"
        is EngagementHttpException -> "HTTP ${error.status}"
        else -> error.javaClass.simpleName
    }

    private fun trackEngagement(
        contentAction: ContentActionModel,
        content: CampaignContent,
        apiKey: String,
        delivery: InlineVisibleImpressionClaim.UrlDelivery? = null,
        failed: () -> Unit = {},
    ) {
        if (contentAction.action == Action.UNKNOWN) return
        content.events?.find { it.type == contentAction.action }?.let { event ->
            scope.launch {
                try {
                    if (delivery == null) GravityRepository.instance.trackEngagementEvent(event.urls, apiKey)
                    else delivery.deliverUrls(event.urls) { url ->
                        GravityRepository.instance.trackEngagementEvent(listOf(url), apiKey)
                    }
                } catch (error: CancellationException) {
                    failed()
                    throw error
                } catch (error: Exception) {
                    failed()
                    Logger.e("ContentEvent", "Engagement delivery failed: ${describe(error)}", cause = error)
                }
            }
        }
    }
}
