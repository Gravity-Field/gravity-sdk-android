package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class FormFlowDeviceTest {
    @get:org.junit.Rule val sdkConfiguration = ai.gravityfield.gravity_sdk.SdkConfigurationRule()
    @get:Rule val rule=createAndroidComposeRule<ComponentActivity>()
    private lateinit var server:RecordingServer
    private val callbacks=CopyOnWriteArrayList<TrackingEvent>()
    private var changePayload: (JSONArray) -> Unit = {}
    private val page=PageContext(ContextType.PRODUCT,listOf("sku"),"/original-form")
    @Before fun setup() {
        GravitySDK.instance.errorReportingEnabled=false
        server=RecordingServer().also {it.start()}
        rule.runOnUiThread {
            GravitySDK.initialize(rule.activity,"form-device-${java.util.UUID.randomUUID()}","form-device",{callbacks+=it})
            GravitySDK.instance.setOptions(null,null,server.url);GravitySDK.instance.setUser("form-owner","form-session")
        }
    }
    @After fun cleanup() {
        rule.runOnUiThread { GravitySDK.instance.dispose() }
        server.stop();GravitySDK.instance.errorReportingEnabled=true
    }
    private fun payload(method:String="modal", ordinary:Boolean=false): JSONArray {
        val text=InstrumentationRegistry.getInstrumentation().context.assets.open("form-demo.json").bufferedReader().use {it.readText()}
        val array=JSONArray(text)
        val contents=array.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents")
        contents.getJSONObject(0).put("deliveryMethod",method)
        contents.getJSONObject(0).put("events",JSONArray()
            .put(JSONObject().put("type","visible_impression").put("urls",JSONArray().put(server.url+"/wrimp")))
            .put(JSONObject().put("type","submit_form").put("urls",JSONArray().put(server.url+"/submit-first")))
            .put(JSONObject().put("type","submit_form").put("urls",JSONArray().put(server.url+"/submit-second"))))
        contents.getJSONObject(1).put("events",JSONArray().put(JSONObject().put("type","submit_form").put("urls",JSONArray().put(server.url+"/submit-next"))))
        if(ordinary) contents.getJSONObject(0).getJSONObject("variables").getJSONArray("elements").getJSONObject(3)
            .put("onClick",JSONObject("{\"action\":\"open_step\",\"step\":2,\"closeOnClick\":true}"))
        return array
    }
    private fun show(method:String="modal",viewHost:Boolean=false, ordinary:Boolean=false) {
        server.campaigns=JSONArray("[{\"campaignId\":\"survey-campaign\",\"priority\":1}]")
        server.chooseData=payload(method,ordinary).also(changePayload)
        if(viewHost) rule.runOnUiThread {rule.activity.setContentView(LinearLayout(rule.activity).apply {addView(TextView(context).apply {text="View host"})})}
        else rule.setContent {Text("Compose host")}
        rule.runOnUiThread { GravitySDK.instance.trackView(page,rule.activity) }
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        rule.mainClock.advanceTimeBy(1000)
    }
    private fun edit() {
        rule.onNodeWithContentDescription("Оценка 4 из 5").performClick()
        rule.onNodeWithContentDescription("Feedback").performClick().performTextInput(" raw\ntext ")
    }
    private fun eventCount()=server.recorded.count {it.path.endsWith("/event")}
    private fun waitFor(check:()->Boolean) {rule.waitUntil(10_000) {rule.mainClock.advanceTimeBy(100);check()}}

    @Test fun submitEffectTransfersStateAndContextWithoutSourceClose() = exerciseSubmitEffect("modal")
    @Test fun sheetSubmitEffectTransfersStateAndContextWithoutSourceClose() = exerciseSubmitEffect("bottom_sheet")
    @Test fun fullscreenSubmitEffectTransfersStateAndContextWithoutSourceClose() = exerciseSubmitEffect("full_screen")
    private fun exerciseSubmitEffect(method: String) {
        show(method=method);rule.onNodeWithText("Continue").assertIsNotEnabled();edit()
        rule.onNodeWithContentDescription("Оценка 4 из 5").assertIsSelected()
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        rule.onNodeWithText("Continue").assertIsEnabled().performScrollTo().performClick()
        try {
            waitFor {rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() && eventCount()==1}
        } catch (failure: Throwable) {
            throw AssertionError("Form step $method: requests=${server.recorded.map { it.path }}; " +
                "callbacks=${callbacks.map { it.javaClass.simpleName }}", failure)
        }
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
        rule.onNodeWithText("Finish").performScrollTo().performClick()
        waitFor {eventCount()==2 && callbacks.count {it is ContentCloseEvent}==1 && server.recorded.any {it.path=="/submit-next"}}
        assertEquals(1,server.recorded.count {it.path=="/submit-first"})
        assertEquals(0,server.recorded.count {it.path=="/submit-second"})
        assertEquals(1,server.recorded.count {it.path=="/submit-next"})
        rule.onNodeWithContentDescription("Feedback").assertDoesNotExist()
        val events=server.recorded.filter {it.path.endsWith("/event")}
        assertTrue(events.all {it.body.getJSONObject("ctx").getString("location")==page.location})
        val data=events[0].body.getJSONArray("data").getJSONObject(0)
        assertEquals("survey-v1",data.getString("type"));assertEquals("4",data.getJSONObject("customProps").getString("rating"))
        assertEquals("survey-campaign",data.getJSONObject("customProps").getString("campaignId"))
        assertEquals("survey-experience",data.getJSONObject("customProps").getString("experienceId"))
        assertFalse(data.getJSONObject("customProps").has("submitted"))
        assertFalse(events[1].body.getJSONArray("data").getJSONObject(0).getJSONObject("customProps").has("rating"))
        assertEquals(1,callbacks.count {it is ContentVisibleImpressionEvent})
    }
    @Test fun ratingOptionStoresItsValueBeforeTheSubmitValidityRecheck() {
        changePayload = { data ->
            val elements=data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0).getJSONObject("variables").getJSONArray("elements")
            for(index in listOf(3,4)) elements.getJSONObject(1).getJSONArray("options").getJSONObject(index).put("onClick",elements.getJSONObject(3).getJSONObject("onClick"))
        }
        show()
        rule.onNodeWithContentDescription("Оценка 4 из 5").performClick().assertIsSelected()
        assertEquals(0,eventCount());assertFalse(server.recorded.any {it.path=="/submit-first"})
        rule.onNodeWithContentDescription("Feedback").performTextInput("valid")
        rule.onNodeWithContentDescription("Оценка 5 из 5").performClick()
        waitFor {eventCount()==1 && rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()}
        val event=server.recorded.single {it.path.endsWith("/event")}.body.getJSONArray("data").getJSONObject(0)
        assertEquals("5",event.getJSONObject("customProps").getString("rating"))
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
    }
    @Test fun sharedMissingOrdinaryStepVectorsHonorCloseOnClick() {
        val fixture = JSONObject(InstrumentationRegistry.getInstrumentation().context.assets
            .open("presentation-lifecycle.json").bufferedReader().use { it.readText() }).getJSONArray("vectors")
        for (id in listOf("LIFE-123", "LIFE-124")) {
            val vector = (0 until fixture.length()).map { fixture.getJSONObject(it) }.single { it.getString("id") == id }
            val input = vector.getJSONObject("input")
            val expected = vector.getJSONObject("expectedOutcome")
            callbacks.clear(); server.reset()
            changePayload = { data ->
                val source = data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
                source.getJSONObject("variables").put("onClose", JSONObject("{\"action\":\"close\"}"))
                source.put("events", JSONArray().put(JSONObject().put("type", "close")
                    .put("urls", JSONArray().put(server.url + "/fixture-close"))))
                source.getJSONObject("variables").getJSONArray("elements").getJSONObject(3).put("onClick",
                    JSONObject().put("action", "open_step").put("step", input.getInt("step"))
                        .put("closeOnClick", input.getBoolean("closeOnClick")))
            }
            show(viewHost=true); edit()
            rule.onNodeWithText("Continue").performScrollTo().performClick()
            if (expected.getBoolean("sourceRemoved")) {
                waitFor { rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() &&
                    server.recorded.count { it.path == "/fixture-close" } == expected.getInt("closeUrlsAttempts") }
            } else rule.onNodeWithContentDescription("Feedback").assertExists()
            assertEquals(id, expected.getInt("closeCallbacks"), callbacks.count { it is ContentCloseEvent })
            assertEquals(id, expected.getInt("closeUrlsAttempts"), server.recorded.count { it.path == "/fixture-close" })
            assertEquals(id, expected.getInt("formEvents"), eventCount())
            rule.onNodeWithText("Review your feedback").assertDoesNotExist()
        }
    }

    @Test fun ordinaryViewHostStepPreservesStateAndItsExistingCloseCount() {
        show(viewHost=true,ordinary=true);edit();rule.onNodeWithText("Continue").performScrollTo().performClick()
        waitFor {rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()}
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        assertEquals(0,callbacks.count {it is ContentCloseEvent});assertEquals(0,eventCount())
        rule.onNodeWithText("Finish").performScrollTo().performClick()
        waitFor {eventCount()==1 && callbacks.count {it is ContentCloseEvent}==1}
    }
    @Test fun ordinaryStepReplacesSourceEvenWithCloseOnClickFalse() {
        changePayload = { data ->
            val elements=data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0).getJSONObject("variables").getJSONArray("elements")
            elements.getJSONObject(3).getJSONObject("onClick").put("closeOnClick",false)
            elements.put(JSONObject("{\"type\":\"button\",\"text\":\"Dismiss retained\",\"onClick\":{\"action\":\"close\",\"closeOnClick\":false}}"))
        }
        show(ordinary=true);edit();rule.onNodeWithText("Continue").performScrollTo().performClick()
        waitFor {rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()}
        rule.onNodeWithText("Finish").performScrollTo().performClick()
        waitFor {eventCount()==1 && rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
        rule.onNodeWithText("Continue").assertDoesNotExist()
        rule.onNodeWithText("Dismiss retained").assertDoesNotExist()
        assertEquals(1,eventCount());assertEquals(1,callbacks.count {it is ContentCloseEvent})
    }
    @Test fun identityReplacementSilentlyRemovesFormAndDoesNotSubmit() {
        show();edit();rule.runOnUiThread {GravitySDK.instance.setUser("replacement","s")}
        waitFor {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
        assertEquals(0,eventCount());assertEquals(0,callbacks.count {it is ContentCloseEvent})
    }
    @Test fun disposalFromWorkerSilentlyRemovesTheDisplayedForm() {
        show();edit()
        rule.runOnUiThread {
            val worker=Thread {GravitySDK.instance.dispose()}
            worker.start();worker.join(5000)
            assertFalse("Disposal must not wait for the UI thread",worker.isAlive)
        }
        waitFor {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
        assertEquals(0,eventCount());assertEquals(0,callbacks.count {it is ContentCloseEvent})
    }
    private fun awaitRecreatedForm() = waitFor {
        rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()
    }

    @Test fun activityRecreationKeepsMainPresentationAndFormState() {
        show();edit();rule.activityRule.scenario.recreate()
        awaitRecreatedForm()
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        assertEquals(0,callbacks.count {it is ContentCloseEvent});assertEquals(0,eventCount())
    }
    @Test fun backgroundKeepsTextAndSessionWithoutAnotherVisibleImpression() {
        show();edit()
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
        rule.onNodeWithText("Continue").performScrollTo().performClick()
        waitFor {rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()}
        assertEquals(1,callbacks.count {it is ContentVisibleImpressionEvent})
    }
    @Test fun noneAndMissingStepRetainKeyboardAndAllowAnotherAcceptedAttempt() {
        changePayload = { data ->
            val contents=data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents")
            val button=contents.getJSONObject(0).getJSONObject("variables").getJSONArray("elements").getJSONObject(3)
            button.getJSONObject("onClick").put("routes",JSONArray().put(JSONObject("{\"when\":{\"attributeName\":\"rating\",\"operator\":\"equal\",\"value\":4},\"do\":[{\"effect\":\"none\"}]}")))
            button.getJSONObject("onClick").put("default",JSONObject("{\"do\":[{\"effect\":\"open_step\",\"step\":999}]}"))
        }
        show();edit()
        waitFor { android.view.inspector.WindowInspector.getGlobalWindowViews().any {
            ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        } }
        rule.onNodeWithContentDescription("Feedback").assertIsFocused()
        rule.onNodeWithText("Continue").performScrollTo().performClick();waitFor {eventCount()==1}
        rule.onNodeWithContentDescription("Feedback").assertExists()
        assertTrue(android.view.inspector.WindowInspector.getGlobalWindowViews().any {ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime())==true})
        rule.onNodeWithContentDescription("Оценка 5 из 5").performScrollTo().performClick()
        rule.onNodeWithText("Continue").performScrollTo().performClick();waitFor {eventCount()==2}
        rule.onNodeWithContentDescription("Feedback").assertExists()
        assertTrue(android.view.inspector.WindowInspector.getGlobalWindowViews().any {ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime())==true})
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
    }
    private fun preparation(handler: InAppPreparationHandler) {
        rule.runOnUiThread {
            GravitySDK.initialize(rule.activity,"prepared-form-${java.util.UUID.randomUUID()}","form-device",{callbacks+=it},inAppPreparation=InAppPreparation(handler=handler))
            GravitySDK.instance.setOptions(null,null,server.url);GravitySDK.instance.setUser("form-owner","form-session")
        }
    }
    @Test fun pendingEffectIgnoresLockAndBlocksEditsUntilAtomicTransfer() {
        val gate=kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered=kotlinx.coroutines.CompletableDeferred<Unit>()
        preparation { content,_ -> if(content.step==2) {entered.complete(Unit);gate.await()};content.copy(contentId="prepared-"+content.contentId) }
        show();edit();rule.onNodeWithText("Continue").performScrollTo().performClick()
        waitFor {entered.isCompleted};rule.onNodeWithText("Continue").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Feedback").assertIsNotEnabled()
        rule.runOnUiThread {GravitySDK.instance.lockPresentation()};gate.complete(Unit)
        waitFor {rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()}
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
        rule.onNodeWithText("Finish").performScrollTo().performClick()
        waitFor {eventCount()==2 && callbacks.count {it is ContentCloseEvent}==1}
        assertTrue(server.recorded.filter {it.path.endsWith("/event")}.all {it.body.getJSONArray("data").getJSONObject(0).getJSONObject("customProps").getString("campaignId")=="survey-campaign"})
    }
    @Test fun dismissalDuringPreparationPreventsLateDestinationAndDuplicateClose() {
        val gate=kotlinx.coroutines.CompletableDeferred<Unit>();val entered=kotlinx.coroutines.CompletableDeferred<Unit>();val ended=kotlinx.coroutines.CompletableDeferred<Unit>()
        preparation { content,_ -> if(content.step==2) {entered.complete(Unit);gate.await();ended.complete(Unit)};content }
        show();edit();rule.onNodeWithText("Continue").performScrollTo().performClick();waitFor {entered.isCompleted}
        rule.runOnUiThread {GravitySDK.instance.dismissInApp("survey-root")}
        waitFor {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
        gate.complete(Unit);waitFor {ended.isCompleted};rule.waitForIdle()
        rule.onNodeWithText("Review your feedback").assertDoesNotExist()
        assertEquals(1,callbacks.count {it is ContentCloseEvent});waitFor {eventCount()==1}
    }
    @Test fun sameIdentityKeepsFormButResetDuringPreparationSilentlyInvalidatesIt() {
        val gate=kotlinx.coroutines.CompletableDeferred<Unit>();val entered=kotlinx.coroutines.CompletableDeferred<Unit>();val ended=kotlinx.coroutines.CompletableDeferred<Unit>()
        preparation { content,_ -> if(content.step==2) {entered.complete(Unit);gate.await();ended.complete(Unit)};content }
        show();edit();rule.runOnUiThread {GravitySDK.instance.setUser("form-owner","form-session")}
        rule.onNodeWithContentDescription("Feedback").assertExists()
        rule.onNodeWithText("Continue").performScrollTo().performClick();waitFor {entered.isCompleted}
        runBlocking {GravitySDK.instance.resetUser()}
        waitFor {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
        gate.complete(Unit);waitFor {ended.isCompleted};rule.waitForIdle()
        rule.onNodeWithText("Review your feedback").assertDoesNotExist();assertEquals(0,callbacks.count {it is ContentCloseEvent})
    }
    @Test fun rejectedPreparationKeepsSourceAndAllowsTheNextAttempt() {
        val attempts=java.util.concurrent.atomic.AtomicInteger()
        preparation { content,_ ->
            if(content.step != 2) content else when(attempts.incrementAndGet()) {
                1 -> null
                2 -> throw IllegalStateException("private preparation payload")
                else -> content.copy(deliveryMethod=DeliveryMethod.MODAL)
            }
        }
        show();edit()
        repeat(3) { index ->
            rule.onNodeWithText("Continue").performScrollTo().performClick()
            waitFor {attempts.get()==index+1 && eventCount()==index+1}
            rule.onNodeWithText("Continue").assertIsEnabled()
            rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
            rule.onNodeWithText("Review your feedback").assertDoesNotExist()
        }
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
    }
    @Test fun repeatedSheetCloseTracksAndFinishesOnlyOnce() {
        changePayload = { data ->
            val root=data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
            root.getJSONObject("variables").put("onClose",JSONObject("{\"action\":\"close\"}"))
            root.getJSONArray("events").put(JSONObject().put("type","close").put("urls",JSONArray().put(server.url+"/form-close")))
            root.getJSONObject("variables").getJSONArray("elements").put(JSONObject("{\"type\":\"button\",\"text\":\"Close form\",\"onClick\":{\"action\":\"close\",\"closeOnClick\":false}}"))
        }
        show(method="bottom_sheet");edit()
        val sessionsField=GravitySDK::class.java.getDeclaredField("formBindings").apply {isAccessible=true}
        val session=(sessionsField.get(GravitySDK.instance) as List<*>).filterIsInstance<ai.gravityfield.gravity_sdk.forms.FormBinding>().single().session
        // Keep rapid touch coordinates stable while the native IME finishes resizing the sheet.
        Espresso.closeSoftKeyboard()
        waitFor { android.view.inspector.WindowInspector.getGlobalWindowViews().none {
            ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime()) == true } }
        rule.onNodeWithText("Close form").performScrollTo().performTouchInput {click();click()}
        waitFor {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
        waitFor {callbacks.count {it is ContentCloseEvent}==1}
        waitFor {server.recorded.any {it.path=="/form-close"}}
        assertEquals(1,server.recorded.count {it.path=="/form-close"});assertEquals(0,eventCount())
        assertEquals("explicitClose",session.finishReason)
    }
    @Test fun pendingDestinationShowsAfterLaterOpeningIsSuppressed() {
        val gate=kotlinx.coroutines.CompletableDeferred<Unit>();val entered=kotlinx.coroutines.CompletableDeferred<Unit>();val ended=kotlinx.coroutines.CompletableDeferred<Unit>()
        preparation {content,_ -> if(content.step==2) {entered.complete(Unit);gate.await();ended.complete(Unit)};content}
        show();edit();rule.onNodeWithText("Continue").performScrollTo().performClick();waitFor {entered.isCompleted}
        val next=payload()
        val variation=next.getJSONObject(0).getJSONArray("payload").getJSONObject(0).put("campaignId","later-campaign")
        variation.getJSONArray("contents").getJSONObject(0).put("contentId","later-root").getJSONObject("variables")
            .put("elements",JSONArray().put(JSONObject("{\"type\":\"text\",\"text\":\"Later opening\"}")))
        server.chooseData=next;server.campaigns=JSONArray("[{\"campaignId\":\"later-campaign\",\"priority\":1}]")
        rule.runOnUiThread {GravitySDK.instance.trackView(page.copy(location="/later"),rule.activity)}
        val scope=GravitySDK::class.java.getDeclaredField("ioScope").apply {isAccessible=true}.get(GravitySDK.instance) as kotlinx.coroutines.CoroutineScope
        runBlocking { kotlinx.coroutines.withTimeout(10_000) { scope.coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() } } }
        assertTrue(server.recorded.any { it.path.endsWith("/visit") && it.body.getJSONObject("ctx").getString("location")=="/later" })
        rule.onNodeWithText("Later opening").assertDoesNotExist()
        rule.onNodeWithContentDescription("Feedback").assertExists().assertIsNotEnabled()
        gate.complete(Unit);waitFor {ended.isCompleted}
        waitFor {rule.onAllNodesWithText("Review your feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()}
        rule.onNodeWithText("Later opening").assertDoesNotExist()
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
    }
    @Test fun asynchronousRejectedStepKeepsTheFocusedImeAndOriginalText() {
        val gate=kotlinx.coroutines.CompletableDeferred<Unit>();val entered=kotlinx.coroutines.CompletableDeferred<Unit>()
        preparation {content,_ -> if(content.step==2) {entered.complete(Unit);gate.await();null} else content}
        show();edit()
        val ime=rule.activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        waitFor {ime.isAcceptingText && android.view.inspector.WindowInspector.getGlobalWindowViews().any {ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime())==true}}
        rule.onNodeWithText("Continue").performScrollTo().performClick();waitFor {entered.isCompleted}
        rule.onNodeWithContentDescription("Feedback").assertIsNotEnabled()
        assertTrue("Pending submission must keep its input connection",ime.isAcceptingText)
        rule.onNodeWithContentDescription("Feedback").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {it(androidx.compose.ui.text.AnnotatedString("blocked edit"))}
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        gate.complete(Unit)
        waitFor {rule.onAllNodes(hasText("Continue") and isEnabled()).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() && eventCount()==1}
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        assertTrue("Rejected preparation must retain the original focused IME",android.view.inspector.WindowInspector.getGlobalWindowViews().any {ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime())==true})
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
    }
    @Test fun sdkReplacementSilentlyInvalidatesAnOpenFormAndItsPendingStep() {
        val gate=kotlinx.coroutines.CompletableDeferred<Unit>();val entered=kotlinx.coroutines.CompletableDeferred<Unit>();val ended=kotlinx.coroutines.CompletableDeferred<Unit>()
        preparation {content,_ -> if(content.step==2) {entered.complete(Unit);gate.await();ended.complete(Unit)};content}
        show();edit();rule.onNodeWithText("Continue").performScrollTo().performClick();waitFor {entered.isCompleted && eventCount()==1}
        rule.runOnUiThread {
            GravitySDK.initialize(rule.activity,"replacement-sdk-${java.util.UUID.randomUUID()}","form-device",{callbacks+=it})
            GravitySDK.instance.setOptions(null,null,server.url)
        }
        waitFor {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
        gate.complete(Unit);waitFor {ended.isCompleted};rule.waitForIdle()
        rule.onNodeWithText("Review your feedback").assertDoesNotExist()
        assertEquals(0,callbacks.count {it is ContentCloseEvent});assertEquals(1,eventCount())
    }

    @Test fun submitUsesAnonymousUidAndSessionAtAcceptanceNotOpening() {
        runBlocking {GravitySDK.instance.resetUser()}
        runBlocking {GravitySDK.instance.restoreUserId("uid-a")}
        server.responseUser=JSONObject("{\"uid\":\"uid-a\",\"ses\":\"ses-a\"}")
        show();edit()
        server.responseUser=JSONObject("{\"uid\":\"uid-b\",\"ses\":\"ses-b\"}")
        runBlocking {GravitySDK.instance.getContentBySelectorWithDetails("refresh-owner",page)}
        assertEquals("uid-b",runBlocking {GravitySDK.instance.getUserId()})
        rule.onNodeWithText("Continue").performScrollTo().performClick()
        waitFor {eventCount()==1}
        val user=server.recorded.single {it.path.endsWith("/event")}.body.getJSONObject("user")
        assertEquals("uid-b",user.getString("uid"));assertEquals("ses-b",user.getString("ses"))
    }

    @Test fun acceptedSdkSubmitRetainsItsBodyAndKeyButUsesProcessProxyAcrossReplacement() {
        val originalKey=GravitySDK.instance.apiKey
        val replacement=RecordingServer().also {it.start()}
        val release=java.util.concurrent.CountDownLatch(1)
        val blocked=java.util.concurrent.CountDownLatch(1)
        try {
            show();edit()
            val accepted=Options(isReturnCounter=true,isReturnUserInfo=true)
            rule.runOnUiThread {GravitySDK.instance.setOptions(accepted,null,server.url)}
            val dispatcher=GravitySDK::class.java.getDeclaredField("deliveryDispatcher").apply {isAccessible=true}.get(null) as kotlinx.coroutines.CoroutineDispatcher
            dispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext,Runnable {blocked.countDown();check(release.await(20,java.util.concurrent.TimeUnit.SECONDS))})
            assertTrue(blocked.await(5,java.util.concurrent.TimeUnit.SECONDS))
            rule.onNodeWithText("Continue").performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals(0,eventCount())
            rule.runOnUiThread {
                GravitySDK.instance.setOptions(Options(),null,replacement.url)
                GravitySDK.initialize(rule.activity,"replacement-key","replacement-section",{})
                GravitySDK.instance.setOptions(Options(),null,replacement.url)
            }
            release.countDown()
            waitFor {eventCount()==1 || replacement.recorded.any {it.path.endsWith("/event")}}
            assertEquals("The release queue uses the current process proxy", 0, eventCount())
            val request=replacement.recorded.single {it.path.endsWith("/event")}
            assertEquals("form-device",request.body.getString("sec"))
            assertEquals("Bearer $originalKey",request.headers["authorization"])
            assertTrue(request.body.getJSONObject("options").getBoolean("isReturnCounter"))
            assertTrue(request.body.getJSONObject("options").getBoolean("isReturnUserInfo"))
            assertEquals(page.location,request.body.getJSONObject("ctx").getString("location"))
            assertEquals("form-owner",request.body.getJSONObject("user").getString("custom"))
        } finally {release.countDown();replacement.stop()}
    }

    @Test fun showableSnackbarReplacesTheFormAndUnshowableTargetsKeepItUsable() {
        changePayload={data ->
            val target=data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(1)
            target.put("deliveryMethod","snack_bar").put("templateSystemName","snackbar-1")
            target.getJSONObject("variables").put("frameUI",JSONObject("{\"container\":{\"style\":{}}}"))
            target.getJSONObject("variables").put("elements",JSONArray("[{\"type\":\"text\",\"text\":\"Thanks snackbar\"}]"))
        }
        show();edit();rule.onNodeWithText("Continue").performScrollTo().performClick()
        waitFor {rule.onAllNodesWithText("Thanks snackbar").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()}
        rule.onNodeWithContentDescription("Feedback").assertDoesNotExist()
        assertEquals(0,callbacks.count {it is ContentCloseEvent})
        rule.runOnUiThread {GravitySDK.instance.dismissInApp("survey-step")}
        waitFor {rule.onAllNodesWithText("Thanks snackbar").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
    }
    @Test fun missingSnackbarTemplateKeepsSourceAndAcceptsAnotherSubmit() = unshowableSnackbar(true)
    @Test fun missingSnackbarFrameKeepsSourceAndAcceptsAnotherSubmit() = unshowableSnackbar(false)
    @Test fun skippedSnackbarPreparationKeepsSourceAndAcceptsAnotherSubmit() = unshowableSnackbar(false,true)
    private fun unshowableSnackbar(missingTemplate:Boolean,skipPreparation:Boolean=false) {
        changePayload={data ->
            val target=data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(1)
            target.put("deliveryMethod","snack_bar")
            if(missingTemplate) target.remove("templateSystemName") else {
                target.put("templateSystemName","snackbar-1")
                if(skipPreparation) target.getJSONObject("variables").put("frameUI",JSONObject("{\"container\":{\"style\":{}}}")) else target.getJSONObject("variables").remove("frameUI")
            }
        }
        if(skipPreparation) preparation {content,_ -> if(content.step==2) null else content}
        show();edit()
        repeat(2) {n ->
            rule.onNodeWithText("Continue").performScrollTo().performClick();waitFor {eventCount()==n+1}
            rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
            assertEquals(0,callbacks.count {it is ContentCloseEvent})
        }
    }
    @Test fun modalSubmitToInlineKeepsSource() = unsupportedTarget("modal", "inline", false)
    @Test fun modalSubmitToInlineWithPreparationKeepsSource() = unsupportedTarget("modal", "inline", true)
    @Test fun modalSubmitToJsonKeepsSource() = unsupportedTarget("modal", "json", false)
    @Test fun modalSubmitToJsonWithPreparationKeepsSource() = unsupportedTarget("modal", "json", true)
    @Test fun modalSubmitToUnknownKeepsSource() = unsupportedTarget("modal", "future", false)
    @Test fun modalSubmitToUnknownWithPreparationKeepsSource() = unsupportedTarget("modal", "future", true)
    @Test fun sheetSubmitToInlineKeepsSource() = unsupportedTarget("bottom_sheet", "inline", false)
    @Test fun sheetSubmitToInlineWithPreparationKeepsSource() = unsupportedTarget("bottom_sheet", "inline", true)
    @Test fun sheetSubmitToJsonKeepsSource() = unsupportedTarget("bottom_sheet", "json", false)
    @Test fun sheetSubmitToJsonWithPreparationKeepsSource() = unsupportedTarget("bottom_sheet", "json", true)
    @Test fun sheetSubmitToUnknownKeepsSource() = unsupportedTarget("bottom_sheet", "future", false)
    @Test fun sheetSubmitToUnknownWithPreparationKeepsSource() = unsupportedTarget("bottom_sheet", "future", true)
    @Test fun fullscreenSubmitToInlineKeepsSource() = unsupportedTarget("full_screen", "inline", false)
    @Test fun fullscreenSubmitToInlineWithPreparationKeepsSource() = unsupportedTarget("full_screen", "inline", true)
    @Test fun fullscreenSubmitToJsonKeepsSource() = unsupportedTarget("full_screen", "json", false)
    @Test fun fullscreenSubmitToJsonWithPreparationKeepsSource() = unsupportedTarget("full_screen", "json", true)
    @Test fun fullscreenSubmitToUnknownKeepsSource() = unsupportedTarget("full_screen", "future", false)
    @Test fun fullscreenSubmitToUnknownWithPreparationKeepsSource() = unsupportedTarget("full_screen", "future", true)
    private fun unsupportedTarget(host: String, targetMethod: String, prepare: Boolean) {
        val preparedTargets = java.util.concurrent.atomic.AtomicInteger()
        changePayload = { data -> data.getJSONObject(0).getJSONArray("payload").getJSONObject(0)
            .getJSONArray("contents").getJSONObject(1).put("deliveryMethod", targetMethod) }
        if (prepare) preparation { content, _ -> if(content.step == 2) preparedTargets.incrementAndGet(); content }
        show(method = host); edit()
        repeat(2) { n ->
            rule.onNodeWithText("Continue").performScrollTo().performClick()
            waitFor { eventCount() == n + 1 }
            rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
            rule.onNodeWithText("Continue").assertIsEnabled()
            rule.onNodeWithText("Review your feedback").assertDoesNotExist()
            assertEquals(0, callbacks.count { it is ContentCloseEvent })
            assertEquals(0, preparedTargets.get())
        }
    }
    @Test fun sheetActivityRecreationKeepsMainPresentationAndFormState() {
        show(method="bottom_sheet");edit();rule.activityRule.scenario.recreate()
        awaitRecreatedForm()
        rule.onNodeWithContentDescription("Feedback").assertTextContains(" raw\ntext ")
        assertEquals(0,callbacks.count {it is ContentCloseEvent});assertEquals(0,eventCount())
    }
    @Test fun externalOverlayDetachClosesAnAppearedFormExactlyOnce() {
        show();edit()
        rule.runOnUiThread {
            val decor=rule.activity.window.decorView as android.view.ViewGroup
            val overlays=(0 until decor.childCount).map {decor.getChildAt(it)}.filterIsInstance<androidx.compose.ui.platform.ComposeView>()
            decor.removeView(overlays.last())
        }
        waitFor {callbacks.count {it is ContentCloseEvent}==1}
        rule.onNodeWithContentDescription("Feedback").assertDoesNotExist()
        rule.runOnUiThread {GravitySDK.instance.dismissInApp("survey-root")}
        rule.waitForIdle()
        assertEquals("An already detached presentation cannot report close again",1,callbacks.count {it is ContentCloseEvent})
        assertEquals(0,eventCount())
    }

    @Test fun keyboardMatrixForAllHostInputAndDecorModes() {
        var number=0
        for(mode in listOf(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN,WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)) {
            for(fits in listOf(true,false)) {
                rule.runOnUiThread {rule.activity.window.setSoftInputMode(mode);WindowCompat.setDecorFitsSystemWindows(rule.activity.window,fits)}
                if(number==0) show() else {
                    callbacks.clear()
                    server.chooseData=payload(when(mode) {WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN->"bottom_sheet";WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING->"full_screen";else->"modal"})
                    rule.runOnUiThread {GravitySDK.instance.trackView(page,rule.activity)}
                    waitFor {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()}
                }
                rule.onNodeWithContentDescription("Feedback").performClick().performTextInput("line1\nline2")
                waitFor { android.view.inspector.WindowInspector.getGlobalWindowViews().any {ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime())==true} }
                val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
                val service=automation.serviceInfo
                service.flags=service.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                automation.serviceInfo=service
                val keyboard=android.graphics.Rect()
                var stableSince=0L
                val screenHeight=rule.activity.resources.displayMetrics.heightPixels
                waitFor {
                    val candidate=android.graphics.Rect()
                    automation.windows.firstOrNull {it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD}?.getBoundsInScreen(candidate)
                    val now=android.os.SystemClock.uptimeMillis()
                    if(candidate != keyboard) {keyboard.set(candidate);stableSince=now}
                    candidate.height() >= screenHeight/5 && candidate.top < screenHeight*4/5 && now-stableSince>=250
                }
                rule.onNodeWithContentDescription("Feedback").assertIsFocused()
                // IME bounds can settle before bring-into-view finishes animating the field.
                waitFor {
                    val candidate=rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).singleOrNull()
                    if(candidate==null) false else {
                        var candidateBottom=Float.MAX_VALUE
                        rule.runOnUiThread {
                            val root=android.view.inspector.WindowInspector.getGlobalWindowViews().last {it.hasWindowFocus()}
                            val origin=IntArray(2);root.getLocationOnScreen(origin);candidateBottom=candidate.boundsInWindow.bottom+origin[1]
                        }
                        candidate.boundsInWindow.width>0 && candidate.boundsInWindow.height>0 && candidateBottom<=keyboard.top+1
                    }
                }
                val field=rule.onNodeWithContentDescription("Feedback").fetchSemanticsNode().boundsInWindow
                var focusedBottom=0f
                rule.runOnUiThread {
                    val root=android.view.inspector.WindowInspector.getGlobalWindowViews().last {it.hasWindowFocus()}
                    val origin=IntArray(2);root.getLocationOnScreen(origin);focusedBottom=field.bottom+origin[1]
                }
                assertTrue("mode=$mode decorFits=$fits focused input bottom=$focusedBottom must be above IME top=${keyboard.top}",field.width>0 && field.height>0 && focusedBottom<=keyboard.top+1)
                rule.onNodeWithText("Continue").performScrollTo().assertIsDisplayed()
                val submitSamples=org.json.JSONArray()
                val submitStarted=android.os.SystemClock.uptimeMillis()
                var previousSubmitBottom=Float.NaN
                var submitStableSince=submitStarted
                // performScrollTo may return while focus/IME bring-into-view is still animating.
                // Require the actual button to clear the IME; never hide the keyboard or scroll again.
                waitFor {
                    val candidate=rule.onAllNodesWithText("Continue").fetchSemanticsNodes(atLeastOneRootRequired=false).singleOrNull()
                    var observed=Float.MAX_VALUE
                    if(candidate!=null) rule.runOnUiThread {
                        val root=android.view.inspector.WindowInspector.getGlobalWindowViews().last {it.hasWindowFocus()}
                        val origin=IntArray(2);root.getLocationOnScreen(origin)
                        observed=candidate.boundsInWindow.bottom+origin[1]
                    }
                    submitSamples.put(org.json.JSONObject().put("ms",android.os.SystemClock.uptimeMillis()-submitStarted).put("bottom",observed).put("imeTop",keyboard.top))
                    val now=android.os.SystemClock.uptimeMillis()
                    if(previousSubmitBottom.isNaN() || kotlin.math.abs(previousSubmitBottom-observed)>1f) {
                        previousSubmitBottom=observed;submitStableSince=now
                    }
                    val ready=candidate!=null && candidate.boundsInWindow.width>0 && candidate.boundsInWindow.height>0 && observed<=keyboard.top+1 && now-submitStableSince>=250
                    android.util.Log.d("FormKeyboardMatrix","PROBE mode=$mode decorFits=$fits elapsed=${android.os.SystemClock.uptimeMillis()-submitStarted} bottom=$observed imeTop=${keyboard.top}")
                    if(ready) android.util.Log.i("FormKeyboardMatrix","SETTLED mode=$mode decorFits=$fits samples=$submitSamples")
                    ready
                }
                val button=rule.onNodeWithText("Continue").fetchSemanticsNode().boundsInWindow
                var bottom=0f
                rule.runOnUiThread {
                    val root=android.view.inspector.WindowInspector.getGlobalWindowViews().last {it.hasWindowFocus()}
                    val origin=IntArray(2);root.getLocationOnScreen(origin);bottom=button.bottom+origin[1]
                }
                assertTrue("mode=$mode decorFits=$fits submit bottom=$bottom must be above IME top=${keyboard.top}",bottom<=keyboard.top+1)
                val screenshot=automation.executeShellCommand("screencap -p /data/local/tmp/fp-forms-ime-${android.os.Build.VERSION.SDK_INT}-${mode}-${fits}.png")
                android.os.ParcelFileDescriptor.AutoCloseInputStream(screenshot).use {it.readBytes()}
                Espresso.pressBack()
                waitFor {!android.view.inspector.WindowInspector.getGlobalWindowViews().any {ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime())==true}}
                rule.onNodeWithContentDescription("Feedback").assertExists()
                rule.runOnUiThread {GravitySDK.instance.dismissInApp("survey-root")}
                waitFor {rule.onAllNodesWithContentDescription("Feedback").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()}
                assertEquals("mode=$mode decorFits=$fits",1,callbacks.count {it is ContentCloseEvent})
                assertEquals(0,eventCount())
                android.util.Log.i("FormKeyboardMatrix","PASS api=${android.os.Build.VERSION.SDK_INT} mode=$mode decorFits=$fits focusedBottom=$focusedBottom submitBottom=$bottom imeTop=${keyboard.top} imeHeight=${keyboard.height()} stableMs=${android.os.SystemClock.uptimeMillis()-stableSince}")
                number++
            }
        }
        assertEquals(6,number)
    }
}
