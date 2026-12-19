package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import kotlinx.coroutines.*
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import androidx.compose.ui.platform.compositionContext
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [28])
class FormUnknownActionTest(private val delivery: String) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun windows() = listOf(arrayOf("modal"), arrayOf("bottom_sheet"), arrayOf("full_screen"))
    }
    @get:Rule val configuration = SdkConfigurationRule()
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var opening: ModalImpressionSession
    private lateinit var current: FormBinding
    private lateinit var campaign: Campaign
    private var closes = 0
    private var events = 0
    private val input = content("input", true)
    private val empty = content("empty", false)

    @Before fun start() {
        GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.initialize(context, "unknown-form-rule", "forms", {})
        campaign = Campaign(null, listOf(CampaignVariation("campaign", "experience", "variation", "decision", listOf(input, empty))))
        newShowing()
    }
    @After fun stop() { GravitySDK.instance.dispose() }

    @Test fun protectsInputFreeStepsBeforeBetweenAndAfterInputs() {
        for (step in listOf(empty, input, empty, input, empty)) {
            show(step)
            current.session.edit("answer", "draft")
            click()
            assertEquals(0, closes)
            assertFalse(current.session.finished)
            assertEquals("draft", current.session.state["answer"])
        }
    }

    @Test fun acceptedSubmitAllowsOneNormalCloseWithoutAnotherSubmit() {
        show(input)
        current.session.edit("answer", "draft")
        submit { show(empty) }
        assertEquals(1, events)
        repeat(3) { click() }
        assertEquals(1, closes)
        assertEquals(1, events)
        assertEquals("dismiss", current.session.finishReason)
        assertFalse(opening.isAbandoned)
    }

    @Test fun secondFormRearmsProtectionThroughFollowingEmptySteps() {
        show(input)
        current.session.edit("answer", "draft")
        submit { show(empty) }
        show(input)
        current.session.edit("answer", "second draft")
        click()
        show(empty)
        click()
        assertEquals(0, closes)
        assertEquals("second draft", current.session.state["answer"])
        submit { show(empty) }
        click()
        assertEquals(1, closes)
        assertEquals(2, events)
    }

    @Test fun invalidSubmitKeepsProtectionOnFollowingEmptyStep() {
        show(input)
        submit { fail("Invalid input must not advance") }
        show(empty)
        click()
        assertEquals(0, events)
        assertEquals(0, closes)
    }

    @Test fun failedStepKeepsEditableFormAndFollowingStepsProtected() {
        show(input)
        current.session.edit("answer", "draft")
        submit { /* Target could not be shown. */ }
        assertFalse(current.session.isSubmitting)
        current.session.edit("answer", "still editable")
        show(empty)
        click()
        assertEquals(1, events)
        assertEquals(0, closes)
        assertEquals("still editable", current.session.state["answer"])
    }

    @Test fun closeOnClickFalseKeepsSubmittedThankYouOpen() {
        show(input)
        current.session.edit("answer", "draft")
        submit { show(empty) }
        click(false)
        assertEquals(0, closes)
        assertFalse(current.session.finished)
    }

    @Test fun newShowingStartsProtectedAfterPreviousSubmittedShowing() {
        show(input)
        current.session.edit("answer", "draft")
        submit { show(empty) }
        click()
        assertEquals(1, closes)
        newShowing()
        show(empty)
        click()
        assertEquals(1, closes)
        assertTrue(current.session.state.isEmpty())
    }

    @Test fun transportFailureDoesNotPreventAcceptedThankYouClose() {
        show(input)
        current.session.edit("answer", "draft")
        submit(true) { show(empty) }
        click()
        assertEquals(1, events)
        assertEquals(1, closes)
    }

    @Test fun campaignsWithoutFormsStillClose() {
        GravitySDK.instance.onClickHandler(OnClickModel.fromJson(mapOf("action" to "future", "closeOnClick" to true)),
            empty, Campaign(null, emptyList()), context, { closes++ })
        assertEquals(1, closes)
    }

    @Test fun differentUserStartsWithFreshProtection() {
        show(input)
        current.session.edit("answer", "previous user")
        submit { show(empty) }
        val previous = current.session
        GravitySDK.instance.setUser("next-user", "next-session")
        newShowing()
        show(empty)
        click()
        assertNotSame(previous, current.session)
        assertTrue(current.session.state.isEmpty())
        assertEquals(0, closes)
    }

    @Test fun effectNoneProtectsCurrentFormAndAllowsLaterInputFreeClose() {
        show(input)
        current.session.edit("answer", "accepted")
        submit(effect = "none") { fail("Effect none must not navigate") }
        click()
        assertEquals(0, closes)
        show(empty)
        click()
        assertEquals(1, closes)
        assertEquals(1, events)
    }

    @Test fun changedAnswerAfterEffectNoneProtectsEveryStepUntilNextSubmit() {
        show(input)
        current.session.edit("answer", "accepted")
        submit(effect = "none") { fail("Effect none must not navigate") }
        current.session.edit("answer", "unsent")
        click()
        show(empty)
        click()
        assertEquals(0, closes)
        assertEquals("unsent", current.session.state["answer"])
        show(input)
        submit { show(empty) }
        click()
        assertEquals(1, closes)
        assertEquals(2, events)
    }

    @Test fun unchangedAnswerAfterEffectNoneStillAllowsLaterInputFreeClose() {
        show(input)
        current.session.edit("answer", "accepted")
        submit(effect = "none") { fail("Effect none must not navigate") }
        current.session.edit("answer", "accepted")
        show(empty)
        click()
        assertEquals(1, closes)
        assertEquals(1, events)
    }

    @Test fun submitThroughSnackbarKeepsLaterWindowProtected() = snackbarDetour(false)

    @Test fun effectNoneThenOpenStepThroughSnackbarKeepsLaterWindowProtected() = snackbarDetour(true)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun snackbarDetour(effectNone: Boolean) = runBlocking {
        val server = HeadlessRecordingServer { _, _ -> 200 to "{}" }
        val host = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
        server.start()
        try {
            GravitySDK.initialize(host.get(), "snackbar-form-${java.util.UUID.randomUUID()}", "forms", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.setUser("form-user", "form-session")
            val snackbar = CampaignContent.fromJson(mapOf("contentId" to "snackbar", "contentType" to "native",
                "deliveryMethod" to "snackbar", "templateSystemName" to "snackbar-1", "step" to 2,
                "variables" to mapOf("frameUI" to mapOf("container" to emptyMap<String, Any>()),
                    "elements" to listOf(mapOf("type" to "text", "text" to "Continue")))))
            val thanks = empty.copy(step = 3, variables = Variables.fromJson(mapOf("elements" to listOf(mapOf("type" to "text", "text" to "Thanks")))))
            campaign = Campaign(null, listOf(CampaignVariation("campaign", "experience", "variation", "decision", listOf(input, snackbar, thanks))))
            host.get().setContentView(android.widget.FrameLayout(host.get()))
            host.get().window.decorView.compositionContext = androidx.compose.runtime.Recomposer(Dispatchers.Main + SupervisorJob())
            GravitySDK::class.java.getDeclaredMethod("showBackendContent", android.app.Activity::class.java,
                CampaignContent::class.java, Campaign::class.java, Item::class.java, ModalImpressionSession::class.java)
                .apply { isAccessible = true }.invoke(sdk, host.get(), input, campaign, null, opening)
            current = activeBinding()
            current.session.edit("answer", "accepted")
            val effect = if (effectNone) mapOf("effect" to "none") else mapOf("effect" to "open_step", "step" to 2)
            val submit = OnClickModel.fromJson(mapOf("action" to "submit_form",
                "event" to mapOf("type" to "survey", "name" to "Survey"),
                "default" to mapOf("do" to listOf(effect))))
            sdk.onClickHandler(submit, input, campaign, host.get(), opening = opening)
            assertFalse("Submit must keep the session open", current.session.finished)
            if (effectNone) {
                sdk.onClickHandler(OnClickModel.fromJson(mapOf("action" to "open_step", "step" to 2)),
                    input, campaign, host.get(), { current.dismiss() }, opening)
                awaitSdkScope("ioScope")
            }
            assertTrue("The source must transfer to the snackbar", current.transferring)
            assertFalse("Snackbar transfer must keep the session open: ${current.session.finishReason}", current.session.finished)
            sdk.onClickHandler(OnClickModel.fromJson(mapOf("action" to "open_step", "step" to 3)),
                snackbar, campaign, host.get(), { sdk.dismissInApp("snackbar") }, opening)
            awaitSdkScope("ioScope")
            current = activeBinding()
            assertEquals("empty", current.content.contentId)
            assertFalse("The thank-you step must start open: ${current.session.finishReason}", current.session.finished)
            sdk.onClickHandler(OnClickModel.fromJson(mapOf("action" to "future", "closeOnClick" to true)),
                thanks, campaign, host.get(), { current.dismiss() }, opening)
            assertFalse("The snackbar detour must keep the thank-you window protected", current.session.finished)
            assertTrue(current.owns)
            awaitSdkScope("persistenceScope")
        } finally {
            GravitySDK.instance.dispose()
            host.pause().stop().destroy()
            server.stop()
        }
    }

    private suspend fun awaitSdkScope(name: String) {
        val scope = GravitySDK::class.java.getDeclaredField(name).apply { isAccessible = true }
            .get(if (name == "persistenceScope") null else GravitySDK.instance) as CoroutineScope
        withTimeout(10_000) {
            while (scope.coroutineContext[Job]!!.children.any { it.isActive }) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                delay(10)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun sdkSubmitShowsThankYouAndReportsOneCloseWithoutUnknownTracking() = runBlocking {
        val paths = java.util.concurrent.CopyOnWriteArrayList<String>()
        val server = HeadlessRecordingServer { path, _ -> paths += path; 200 to "{}" }
        val host = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
        Dispatchers.setMain(Dispatchers.Unconfined)
        server.start()
        val callbacks = mutableListOf<TrackingEvent>()
        try {
            GravitySDK.initialize(host.get(), "unknown-sdk-${java.util.UUID.randomUUID()}", "forms", { callbacks += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("form-user", "form-session")
            val thanks = empty.copy(step = 2, variables = Variables.fromJson(mapOf(
                "elements" to listOf(mapOf("type" to "text", "text" to "Thanks")), "onClose" to mapOf("action" to "close"))), events = listOf(
                Event(Action.CLOSE, listOf("${server.url}/close")),
                Event(Action.UNKNOWN, listOf("${server.url}/unknown"))))
            campaign = Campaign(null, listOf(CampaignVariation("campaign", "experience", "variation", "decision", listOf(input, thanks))))
            host.get().setContentView(android.widget.FrameLayout(host.get()))
            host.get().window.decorView.compositionContext = androidx.compose.runtime.Recomposer(Dispatchers.Main + SupervisorJob())
            GravitySDK::class.java.getDeclaredMethod("showBackendContent", android.app.Activity::class.java,
                CampaignContent::class.java, Campaign::class.java, Item::class.java, ModalImpressionSession::class.java)
                .apply { isAccessible = true }.invoke(GravitySDK.instance, host.get(), input, campaign, null, opening)
            current = activeBinding()
            current.session.edit("answer", "accepted")
            val submit = OnClickModel.fromJson(mapOf("action" to "submit_form",
                "event" to mapOf("type" to "survey", "name" to "Survey"),
                "default" to mapOf("do" to listOf(mapOf("effect" to "open_step", "step" to 2)))))
            GravitySDK.instance.onClickHandler(submit, input, campaign, host.get(), opening = opening)
            current = activeBinding()
            assertEquals("empty", current.content.contentId)
            val unknown = OnClickModel.fromJson(mapOf("action" to "future", "closeOnClick" to true))
            repeat(3) {
                GravitySDK.instance.onClickHandler(unknown, thanks, campaign, host.get(), { current.dismiss() }, opening)
            }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            withTimeout(10_000) {
                for ((owner, name) in listOf(null to "persistenceScope", GravitySDK.instance to "ioScope",
                    ai.gravityfield.gravity_sdk.utils.ContentEventService.instance to "scope")) {
                    val type = owner?.javaClass ?: GravitySDK::class.java
                    val scope = type.getDeclaredField(name).apply { isAccessible = true }.get(owner) as CoroutineScope
                    scope.coroutineContext[Job]!!.children.toList().joinAll()
                }
            }
            assertEquals(1, callbacks.count { it is ContentCloseEvent })
            assertEquals(1, paths.count { it == "/event" })
            assertEquals(1, paths.count { it == "/close" })
            assertFalse(paths.contains("/unknown"))
            assertFalse(opening.isAbandoned)
        } finally {
            GravitySDK.instance.dispose()
            Dispatchers.resetMain()
            host.pause().stop().destroy()
            server.stop()
        }
    }

    private fun activeBinding(): FormBinding {
        @Suppress("UNCHECKED_CAST")
        val bindings = GravitySDK::class.java.getDeclaredField("formBindings").apply { isAccessible = true }
            .get(GravitySDK.instance) as List<FormBinding>
        return bindings.last { it.opening === opening && it.owns }
    }

    private fun content(id: String, form: Boolean) = CampaignContent.fromJson(mapOf(
        "contentId" to id, "contentType" to "native", "deliveryMethod" to delivery,
        "variables" to mapOf("elements" to if (form) listOf(mapOf(
            "type" to "text-input", "attributeName" to "answer", "required" to true)) else emptyList<Any>())))

    private fun newShowing() { opening = ModalImpressionSession { true }; opening.contentFrame(true) }
    private fun show(content: CampaignContent) {
        current = GravitySDK::class.java.getDeclaredMethod("formBinding", CampaignContent::class.java,
            Campaign::class.java, ModalImpressionSession::class.java).apply { isAccessible = true }
            .invoke(GravitySDK.instance, content, campaign, opening) as FormBinding
    }
    private fun submit(transportFailure: Boolean = false, effect: String = "open_step", step: () -> Unit) = runBlocking {
        val action = FormSubmit.parse(mapOf("event" to mapOf("type" to "survey", "name" to "Survey"),
            "default" to mapOf("do" to listOf(if (effect == "none") mapOf("effect" to effect)
                else mapOf("effect" to effect, "step" to 2)))))
        current.session.submit(action, current.content.variables?.elements.orEmpty(), "campaign", "experience",
            {}, { events++; if (transportFailure) throw IllegalStateException("offline") },
            { fail("Submit must advance without closing") }, {}, { step() })
    }
    private fun click(closeOnClick: Boolean = true) {
        GravitySDK.instance.onClickHandler(OnClickModel.fromJson(mapOf("action" to "future", "closeOnClick" to closeOnClick)),
            current.content, campaign, context, {
                current.requestDismiss()
                if (current.reportClose()) closes++
                opening.explicitClose()
            }, opening)
    }
}
