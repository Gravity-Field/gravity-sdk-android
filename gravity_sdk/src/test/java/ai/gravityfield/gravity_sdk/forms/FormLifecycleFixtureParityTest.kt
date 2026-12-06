package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.forms.*
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.toRawMap
import ai.gravityfield.gravity_sdk.utils.*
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
import org.robolectric.shadows.ShadowLog

internal fun formLifeVectors(name: String): List<JSONObject> = JSONObject(
    checkNotNull(FormLifecycleFixtureParityTest::class.java.getResource("/feature-parity/$name.json")).readText()
).getJSONArray("vectors").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
internal fun formLifeContent(json: JSONObject): CampaignContent = CampaignContent.fromJson(
    JSONObject("{\"contentType\":\"native\",\"deliveryMethod\":\"modal\"}").toRawMap() + json.toRawMap()
)

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class FormLifecycleFixtureParityTest(private val id: String, private val vector: JSONObject) {
    @get:org.junit.Rule val sdkConfiguration = ai.gravityfield.gravity_sdk.SdkConfigurationRule()
    companion object {
        private val covered = listOf(7, 8, 9, 10, 13, 14, 15, 52, 77, 110, 121)
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}") fun vectors() =
            formLifeVectors("presentation-lifecycle").filter { it.getString("id").substringAfter('-').toInt() in covered }.map { arrayOf(it.getString("id"), it) }
    }
    @Test fun productionLifecycleComponentHonorsVector() = runTest {
        val input = vector.getJSONObject("input"); val expected = vector.getJSONObject("expectedOutcome")
        val page = PageContext(ContextType.OTHER, emptyList(), "/fixture")
        if(id == "LIFE-077") {
            val session = FormSession(page)
            // Construct the two occurrences from their complete fixture constraints.
            val elements = input.getJSONArray("inputs").let { a -> (0 until a.length()).map { Element.fromJson(mapOf("type" to "text-input") + a.getJSONObject(it).raw()) } }
            val edit = input.getJSONArray("edits").getJSONObject(0)
            session.edit(edit.getString("attributeName"), edit.getString("value"))
            assertEquals(expected.getString("sharedValue"), session.state[edit.getString("attributeName")])
            elements.forEachIndexed { i, e -> assertEquals(expected.getJSONArray("validByOccurrence").getBoolean(i), e.formInput!!.valid(session.state[e.formInput!!.attributeName])) }
            assertEquals(expected.getBoolean("submitEnabled"), session.valid(elements)); return@runTest
        }
        if(id == "LIFE-052") {
            val session = FormSession(page); session.edit("answer", "original")
            val element = Element.fromJson(mapOf("type" to "text-input", "attributeName" to "answer"))
            val action = FormSubmit.parse(mapOf("event" to mapOf("type" to "survey", "name" to "Survey"), "default" to mapOf("do" to listOf(mapOf("effect" to "open_step", "step" to 2)))))
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var events = 0; var urls = 0
            suspend fun submit() = session.submit(action, listOf(element), null, null, { urls++ }, { events++ }, {}, {}, { entered.complete(Unit); release.await() })
            val work = launch { submit() }; entered.await()
            assertEquals(expected.getBoolean("isSubmittingDuringWait"), session.isSubmitting)
            session.edit("answer", "changed"); submit()
            assertEquals(expected.getInt("formEvents"), events); assertEquals(expected.getInt("submitUrls"), urls)
            assertEquals("original", session.state["answer"])
            release.complete(Unit); work.join(); assertEquals(expected.getBoolean("isSubmittingAfterOutcome"), session.isSubmitting); return@runTest
        }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val reporting = GravitySDK.instance.errorReportingEnabled; val level = Logger.logLevel
        GravitySDK.instance.errorReportingEnabled = false; Logger.configure(LogLevel.ERROR)
        val callbacks = mutableListOf<TrackingEvent>()
        val server = HeadlessRecordingServer { _, _ -> 200 to "{\"user\":{\"uid\":\"fixture\",\"ses\":\"s\"},\"campaigns\":[],\"data\":[]}" }; server.start()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val preparation = InAppPreparation(timeoutMillis = 10) { received, _ ->
            entered.complete(Unit)
            when(input.optString("stepOutcome")) {
                "prepare_null" -> null
                "prepare_error" -> error("fixture host failure")
                "prepare_timeout" -> { delay(100); received }
                else -> { release.await(); received }
            }
        }
        val throws = input.optBoolean("hostCallbackThrows")
        GravitySDK.initialize(host.get(), "lifecycle-$id", "fixtures", { event -> callbacks += event; if(throws) error("private callback data") }, inAppPreparation = preparation)
        Logger.configure(LogLevel.ERROR)
        val sdk = GravitySDK.instance; sdk.setOptions(null, null, server.url); sdk.setUser("original", "s")
        try {
            val store = (GravitySDK::class.java.getDeclaredField("visibleImpressionStore\$delegate").apply { isAccessible = true }.get(sdk) as Lazy<*>).value as VisibleImpressionStore
            withContext(Dispatchers.IO) { store.load() }
            val content = formLifeContent(JSONObject("{\"contentId\":\"source\",\"deliveryMethod\":\"modal\",\"variables\":{\"elements\":[{\"type\":\"text-input\",\"attributeName\":\"answer\"}]}}"))
            val source = if(input.has("hasFormElements") && !input.getBoolean("hasFormElements")) content.copy(variables = null) else content
            val target = source.copy(contentId = "target", step = 2, deliveryMethod = if(input.optString("stepOutcome") == "tooltip_target") DeliveryMethod.UNKNOWN else DeliveryMethod.MODAL)
            val targets = if(input.optString("stepOutcome") == "missing_target") listOf(content) else listOf(content, target)
            val campaign = Campaign(null, listOf(CampaignVariation("camp", "exp", "v", "d", targets)))
            if(throws) {
                ShadowLog.clear()
                val event: TrackingEvent = when(input.getString("action")) {
                    "follow_url" -> FollowUrlEvent("https://example.test", FollowUrlType.BROWSER, content, campaign)
                    "follow_deeplink" -> FollowDeeplinkEvent("app://next", content, campaign)
                    "copy" -> CopyEvent("value", content, campaign)
                    else -> RequestPushEvent(content, campaign)
                }
                sdk.callbackTrackingEvent(event); runCurrent()
                assertEquals(expected.getInt("actionCallbacks"), callbacks.size)
                val logs = ShadowLog.getLogsForTag("GravitySDK").filter { it.msg.contains("Host event callback failed") }
                assertEquals(expected.getInt("safeReports"), logs.size)
                assertTrue(logs.all { !it.msg.contains("private") && it.throwable == null }); return@runTest
            }
            if(id == "LIFE-093") {
                val before = (host.get().window.decorView as android.view.ViewGroup).childCount
                val noFormCampaign = campaign.copy(payload = campaign.payload.map { it.copy(contents = listOf(source, target)) })
                sdk.onClickHandler(OnClickModel.fromJson(mapOf("action" to "open_step", "step" to 2, "closeOnClick" to false)), source, noFormCampaign, host.get(), opening = ModalImpressionSession { true })
                entered.await(); sdk.setUser("new", "s"); release.complete(Unit)
                val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
                withContext(Dispatchers.IO) { scope.coroutineContext[Job]!!.children.toList().joinAll() }; runCurrent()
                assertEquals(before, (host.get().window.decorView as android.view.ViewGroup).childCount)
                assertTrue(callbacks.isEmpty()); return@runTest
            }
            val opening = ModalImpressionSession { true }
            val method = GravitySDK::class.java.getDeclaredMethod("formBinding", CampaignContent::class.java, Campaign::class.java, ModalImpressionSession::class.java).apply { isAccessible = true }
            val form = method.invoke(sdk, if(input.has("hasFormElements") && !input.getBoolean("hasFormElements")) content.copy(variables = null) else content, if(id == "LIFE-092") Campaign(null, emptyList()) else campaign, opening) as FormBinding?
            if(id == "LIFE-092") { assertNull(form); sdk.setUser("new", "s"); assertTrue(callbacks.isEmpty()); return@runTest }
            checkNotNull(form)
            var dismissals = 0
            fun dismiss() { dismissals++; form.requestDismiss(); form.removed = true }
            form.dismiss = ::dismiss
            if(id.substringAfter('-').toInt() in 1..6) {
                val oldRequest = sdk.presentationGate.beginRequest(page.location, false)
                assertNotNull(sdk.presentationGate.reserve("camp", oldRequest))
                if(input.getString("state") == "step_preparation_pending") {
                    sdk.onClickHandler(submitClick(2), content, campaign, host.get(), opening = opening)
                    runCurrent(); assertTrue(form.session.isSubmitting)
                }
                val before = form.session.state.toMap()
                val actions = input.getJSONArray("actions")
                when(actions.getString(0)) { "setUser" -> sdk.setUser("new", "s"); "resetUser" -> sdk.resetUser(); else -> sdk.restoreUserId("restored") }
                release.complete(Unit); runCurrent(); assertTrue(form.silent); assertTrue(form.session.finished)
                val submit = submitClick(2)
                sdk.onClickHandler(submit, content, campaign, host.get(), opening = opening); runCurrent()
                assertEquals(before, form.session.state); assertTrue(callbacks.isEmpty())
                val request = sdk.presentationGate.beginRequest(page.location, false)
                assertNotNull(sdk.presentationGate.reserve("camp", request)); return@runTest
            }
            if(id == "LIFE-007") {
                sdk.setUser("original", "s")
                sdk.onClickHandler(submitClick(null), content, campaign, host.get(), opening = opening); runCurrent()
                assertEquals("true", form.session.state["submitted"]); assertFalse(form.session.finished); return@runTest
            }
            if(input.optString("trigger") == "ordinary_open_step") {
                val click = OnClickModel.fromJson(mapOf("action" to "open_step", "step" to 2, "closeOnClick" to input.getBoolean("closeOnClick")))
                sdk.onClickHandler(click, content, campaign, host.get(), ::dismiss, opening)
                val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
                withContext(Dispatchers.IO) { scope.coroutineContext[Job]!!.children.toList().joinAll() }
                runCurrent()
                if(expected.has("sourceDismissals")) assertEquals(expected.getInt("sourceDismissals"), dismissals)
                if(expected.has("sourceRemoved")) assertEquals(expected.getBoolean("sourceRemoved"), form.removed)
                if(expected.has("sessionFinished")) assertEquals(expected.getBoolean("sessionFinished"), form.session.finished)
                assertTrue(callbacks.none { it is ContentImpressionEvent }); return@runTest
            }
            val outcome = input.optString("stepOutcome")
            val number = when(outcome) { "null_step" -> null; "missing_target" -> 99; else -> 2 }
            val click = if(outcome == "null_step") OnClickModel.fromJson(mapOf("action" to "submit_form", "event" to mapOf("type" to "survey", "name" to "Survey"), "default" to mapOf("do" to listOf(mapOf("effect" to "open_step", "step" to null))))) else submitClick(number)
            sdk.onClickHandler(click, content, campaign, host.get(), opening = opening)
            runCurrent()
            if(outcome == "prepare_timeout") { advanceTimeBy(10); runCurrent() }
            assertFalse(form.session.isSubmitting)
            assertTrue(callbacks.none { it is ContentImpressionEvent || it is ContentCloseEvent })
            if(expected.has("sourceVisible")) assertEquals(expected.getBoolean("sourceVisible"), !form.removed)
        } finally {
            release.complete(Unit)
            val deliveryScope = GravitySDK::class.java.getDeclaredField("persistenceScope").apply { isAccessible = true }.get(null) as CoroutineScope
            withContext(Dispatchers.IO) { withTimeout(10_000) { deliveryScope.coroutineContext[Job]!!.children.toList().joinAll() } }
            sdk.dispose(); GravitySDK.instance.dispose(); host.pause().stop().destroy(); server.stop()
            GravitySDK.instance.errorReportingEnabled = reporting; Logger.configure(level); Dispatchers.resetMain()
        }
    }
    private fun JSONObject.raw(): Map<String, Any?> = toRawMap()
    private fun submitClick(step: Int?): OnClickModel = OnClickModel.fromJson(mapOf("action" to "submit_form", "event" to mapOf("type" to "survey", "name" to "Survey"), "default" to mapOf("do" to listOf(if(step == null) mapOf("effect" to "none") else mapOf("effect" to "open_step", "step" to step)))))
}
