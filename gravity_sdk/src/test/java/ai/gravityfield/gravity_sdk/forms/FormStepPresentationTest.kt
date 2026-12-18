package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.*
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import androidx.activity.ComponentActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class FormStepPresentationTest {
    @get:org.junit.Rule val configuration = SdkConfigurationRule()
    @Test fun submitStepHonorsLockBeforePreparation() = exercise(before = true, unlock = false)
    @Test fun submitStepHonorsLockDuringPreparation() = exercise(before = false, unlock = false)
    @Test fun submitStepHonorsRevisionAcrossUnlock() = exercise(before = false, unlock = true)

    private fun exercise(before: Boolean, unlock: Boolean) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        GravitySDK.instance.errorReportingEnabled = false
        val server = HeadlessRecordingServer { _, _ -> 200 to "{}" }.also { it.start() }
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        host.get().setContentView(android.widget.FrameLayout(host.get()))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        GravitySDK.initialize(host.get(), "form-step-lock", "local", {}, inAppPreparation = InAppPreparation { content, _ ->
            entered.complete(Unit); release.await(); content
        })
        val sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url)
        sdk.setUser("owner", "session")
        val source = CampaignContent.fromJson(mapOf("contentId" to "source", "contentType" to "native", "deliveryMethod" to "modal",
            "variables" to mapOf("elements" to listOf(mapOf("type" to "text-input", "attributeName" to "answer")))))
        val target = source.copy(contentId = "target", step = 2)
        val campaign = Campaign(null, listOf(CampaignVariation("campaign", "e", "v", "d", listOf(source, target))))
        val bind = GravitySDK::class.java.getDeclaredMethod("formBinding", CampaignContent::class.java, Campaign::class.java, ModalImpressionSession::class.java).apply { isAccessible = true }
        val form = bind.invoke(sdk, source, campaign, ModalImpressionSession { true }) as FormBinding
        var replaced = false
        form.dismiss = { replaced = true }
        try {
            if (before) sdk.lockPresentation()
            val click = OnClickModel.fromJson(mapOf("action" to "submit_form", "event" to mapOf("type" to "survey", "name" to "Survey"),
                "default" to mapOf("do" to listOf(mapOf("effect" to "open_step", "step" to 2)))))
            sdk.onClickHandler(click, source, campaign, host.get(), opening = form.opening)
            runCurrent()
            if (before) {
                assertFalse("Locked presentation must not start step preparation", entered.isCompleted)
            } else {
                assertTrue(entered.isCompleted)
                sdk.lockPresentation()
                if (unlock) sdk.unlockPresentation()
            }
            release.complete(Unit); runCurrent()
            assertFalse("A stale or locked submission must keep the source step", replaced)
        } finally {
            release.complete(Unit); sdk.unlockPresentation(); sdk.dispose(); runCurrent()
            host.pause().stop().destroy(); server.stop(); Dispatchers.resetMain()
        }
    }
}
