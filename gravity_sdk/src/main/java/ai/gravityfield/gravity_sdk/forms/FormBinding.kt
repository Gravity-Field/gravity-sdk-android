package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession

internal class FormBinding(
    val session: FormSession, val content: CampaignContent, val campaign: Campaign,
    val opening: ModalImpressionSession, val identity: SessionManager.Request,
    val variation: CampaignVariation?,
) {
    val token = Any()
    var silent = false
    var transferring = false
    var removed = false
    private var closeReported = false
    var dismiss: () -> Unit = {}
    var awaitDismiss: suspend () -> Unit = { dismiss() }
    val owns: Boolean get() = session.owner === token && !removed
    fun requestDismiss() {
        if(owns && !transferring && !silent) session.finish("dismiss")
    }
    fun reportClose(): Boolean {
        if(silent) return false
        if(session.owner === token && !transferring) session.finish("dismiss")
        if(closeReported || !opening.hasAppeared) return false
        closeReported = true
        return true
    }
}
