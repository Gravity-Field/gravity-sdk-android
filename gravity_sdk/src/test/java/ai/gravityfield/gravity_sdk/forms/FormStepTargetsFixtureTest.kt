package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import androidx.activity.ComponentActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class FormStepTargetsFixtureTest(private val id: String, private val vector: JSONObject) {
    @get:org.junit.Rule val sdkConfiguration = ai.gravityfield.gravity_sdk.SdkConfigurationRule()
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}") fun vectors(): List<Array<Any>> {
            val fixture = JSONObject(checkNotNull(FormStepTargetsFixtureTest::class.java.getResource("/feature-parity/form_step_targets.json")).readText()).getJSONArray("vectors")
            return (0 until fixture.length()).map { arrayOf(fixture.getJSONObject(it).getString("id"), fixture.getJSONObject(it)) }
        }
    }
    @Test fun sdkSubmitHonorsEveryExpectedField() = runTest {
        val input = vector.getJSONObject("input")
        val expected = vector.getJSONObject("expectedOutcome")
        val events = AtomicInteger()
        val preparationCalls = AtomicInteger()
        val callbacks = mutableListOf<TrackingEvent>()
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val server = HeadlessRecordingServer { path, _ -> if (path == "/event") events.incrementAndGet(); 200 to "{}" }.also { it.start() }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        GravitySDK.initialize(host.get(), "form-step-$id", "form-step", { callbacks += it },
            inAppPreparation = InAppPreparation { content, _ -> preparationCalls.incrementAndGet(); content })
        val sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url)
        sdk.setUser("fixture-owner", "fixture-session")
        try {
            val source = CampaignContent.fromJson(mapOf("contentId" to "source", "contentType" to "native", "deliveryMethod" to "modal",
                "variables" to mapOf("elements" to listOf(mapOf("type" to "text-input", "attributeName" to "answer")))))
            // The missing-target vector requests step 99, while only step 2 exists.
            val target = source.copy(contentId = "target", step = 2, deliveryMethod = DeliveryMethod.fromString(input.getString("deliveryMethod")))
            val campaign = Campaign(null, listOf(CampaignVariation("campaign", "experience", "v", "d", listOf(source, target))))
            val bind = GravitySDK::class.java.getDeclaredMethod("formBinding", CampaignContent::class.java, Campaign::class.java, ModalImpressionSession::class.java).apply { isAccessible = true }
            val binding = bind.invoke(sdk, source, campaign, ModalImpressionSession { true }) as FormBinding
            var closes = 0
            binding.awaitDismiss = { closes++; binding.removed = true }
            binding.dismiss = { closes++; binding.removed = true }
            val click = OnClickModel.fromJson(mapOf("action" to "submit_form", "event" to mapOf("type" to "survey", "name" to "Survey"),
                "default" to mapOf("do" to listOf(mapOf("effect" to "open_step", "step" to input.getInt("step"))))))
            repeat(2) { attempt ->
                binding.session.edit("answer", "answer-$attempt")
                sdk.onClickHandler(click, source, campaign, host.get(), opening = binding.opening)
                runCurrent()
                withContext(Dispatchers.IO) { withTimeout(5_000) { while (events.get() < attempt + 1) delay(1) } }
                assertEquals(id, expected.getBoolean("sourceOpen"), !binding.removed && !binding.session.finished)
                binding.session.edit("answer", "edited-$attempt")
                assertEquals(id, expected.getBoolean("editable"), binding.session.state["answer"] == "edited-$attempt")
                assertEquals(id, (attempt + 1) * expected.getInt("formEventsPerSubmit"), events.get())
                assertEquals(id, expected.getInt("closeCallbacks"), closes)
                assertEquals(id, expected.getInt("preparationCalls"), preparationCalls.get())
                assertFalse(binding.session.isSubmitting)
                assertTrue(callbacks.none { it is ContentCloseEvent })
            }
        } finally {
            sdk.dispose(); host.pause().stop().destroy(); server.stop()
            Dispatchers.resetMain(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
