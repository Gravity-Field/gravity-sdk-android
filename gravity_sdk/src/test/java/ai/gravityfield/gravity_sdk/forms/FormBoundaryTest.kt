package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.toRawMap
import androidx.compose.ui.platform.compositionContext
import android.os.Looper
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class FormBoundaryTest {
    @get:org.junit.Rule val sdkConfiguration = ai.gravityfield.gravity_sdk.SdkConfigurationRule()
    private val reporting=GravitySDK.instance.errorReportingEnabled
    @Before fun isolateDiagnostics() {GravitySDK.instance.errorReportingEnabled=false}
    @After fun restoreDiagnostics() {GravitySDK.instance.errorReportingEnabled=reporting}
    @Test fun unknownCloseOnClickKeepsAnActiveFormAndItsDraft() {
        val host=org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
        GravitySDK.initialize(host.get(),"unknown-form","forms",{})
        try {
            val content=CampaignContent.fromJson(mapOf("contentId" to "form","contentType" to "native","deliveryMethod" to "modal","variables" to mapOf("elements" to listOf(mapOf("type" to "text-input","attributeName" to "text")))))
            val opening=ai.gravityfield.gravity_sdk.utils.ModalImpressionSession {true}
            showWithOpening(host.get(),content,opening)
            @Suppress("UNCHECKED_CAST")
            val bindings=GravitySDK::class.java.getDeclaredField("formBindings").apply {isAccessible=true}.get(GravitySDK.instance) as List<FormBinding>
            val session=bindings.single().session
            session.edit("text","draft")
            var closes=0
            GravitySDK.instance.onClickHandler(OnClickModel.fromJson(mapOf("action" to "future","closeOnClick" to true)),content,Campaign(null,emptyList()),host.get(),{closes++},opening)
            assertEquals(0,closes)
            assertFalse(session.finished)
            assertEquals("draft",session.state["text"])
        } finally {GravitySDK.instance.dispose();host.pause().stop().destroy()}
    }

    @Test fun malformedFormElementPreservesItsValidSiblings() {
        val variables = Variables.fromJson(mapOf("elements" to listOf(
            mapOf("type" to "text", "text" to "before"),
            mapOf("type" to "text-input", "attributeName" to "submitted"),
            mapOf("type" to "text", "text" to "after"))))
        assertEquals(listOf(ElementType.TEXT, ElementType.UNKNOWN, ElementType.TEXT), variables.elements!!.map { it.type })
    }
    @Test fun effectRouteOrderAndIntegerTokensStayStrict() {
        for(number in listOf("2.0","2e0","true","null","\"2\"")) {
            val click=OnClickModel.fromJson(JSONObject("""{"action":"submit_form","event":{"type":"x","name":"X"},"default":{"do":[{"effect":"open_step","step":$number}]}}""").toRawMap())
            assertEquals(number,Action.UNKNOWN,click.action);assertFalse(click.closeOnClick)
        }
        val ordinary=OnClickModel.fromJson(mapOf("action" to "open_step","step" to 2.5))
        assertEquals(2,ordinary.step)
        assertEquals(Action.UNKNOWN,OnClickModel.fromJson(mapOf("action" to "submit_form","closeOnClick" to "true")).action)
    }
    @Test fun throwingHostCallbackIsConsumedAtTheSdkBoundary() {
        var callbacks=0
        val failures=mutableListOf<Throwable>()
        val thread=Thread.currentThread()
        val handler=thread.uncaughtExceptionHandler
        thread.uncaughtExceptionHandler=Thread.UncaughtExceptionHandler { _,error -> failures += error }
        GravitySDK.initialize(RuntimeEnvironment.getApplication(),"form-callback","form",{callbacks++;throw IllegalStateException("private user payload")})
        try {
            GravitySDK.instance.callbackTrackingEvent(ContentCloseEvent(CampaignContent("c",null,DeliveryMethod.MODAL,"native",null,null,null,null,null,null),Campaign(null,emptyList())))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1,callbacks)
            assertTrue("No callback failure may escape into the coroutine uncaught handler",failures.isEmpty())
        } finally {GravitySDK.instance.dispose();thread.uncaughtExceptionHandler=handler}
    }
    @Test @Config(sdk=[21]) fun legacyTrimAndCharacterLimitDoNotDependOnIcuAvailability() {
        assertEquals("x",FormText.trim("\u0085\ufeff\u00a0x\u3000"))
        assertEquals("é",FormText.limit("éx",1));assertEquals(1,FormText.count("é"))
    }
    @Test @Config(sdk=[21,28]) fun ownedWindowResizePolicyIsIndependentAndRestoresItsPriorFlags() {
        val controller=org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val window=controller.get().window
            val prior=android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            window.setSoftInputMode(prior)
            val restore=ai.gravityfield.gravity_sdk.ui.FormWindowPolicy.resize(window)
            assertEquals(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,window.attributes.softInputMode)
            restore();assertEquals(prior,window.attributes.softInputMode)
        } finally {controller.pause().stop().destroy()}
    }

    @Test fun preparedElementAndActionCopiesRetainAllFormMetadata() {
        val source=Element.fromJson(mapOf("type" to "text-input","attributeName" to "feedback","visibleWhen" to mapOf("attributeName" to "rating","operator" to "more","value" to 1)))
        val copied=source.copy(style=source.style.copy(cornerRadius=8.0))
        assertSame(source.formInput,copied.formInput);assertSame(source.visibleWhen,copied.visibleWhen)
        val action=OnClickModel.fromJson(JSONObject("""{"action":"submit_form","event":{"type":"survey","name":"Survey"},"default":{"do":[{"effect":"none"}]}}""").toRawMap())
        assertSame(action.submitForm,action.copy(itemId="selected").submitForm)
        assertSame(action.submitForm,action.copy().submitForm)
        assertSame(source.formInput,source.copy().formInput)
    }

    @Test fun legacyModelConstructorsAndCopyDescriptorsRemainAvailable() {
        val fields=arrayOf(ElementType::class.java,String::class.java,String::class.java,OnClickModel::class.java,ItemCard::class.java,Style::class.java)
        assertNotNull(Element::class.java.getConstructor(*fields))
        assertNotNull(Element::class.java.getMethod("copy",*fields))
        assertNotNull(Element::class.java.getDeclaredMethod("copy\$default",Element::class.java,*fields,Int::class.javaPrimitiveType,Any::class.java))
        val clickFields=arrayOf(Action::class.java,String::class.java,Int::class.javaObjectType,String::class.java,String::class.java,FollowUrlType::class.java,String::class.java,Boolean::class.javaPrimitiveType!!)
        assertNotNull(OnClickModel::class.java.getConstructor(*clickFields))
        assertNotNull(OnClickModel::class.java.getMethod("copy",*clickFields))
        assertNotNull(OnClickModel::class.java.getDeclaredMethod("copy\$default",OnClickModel::class.java,*clickFields,Int::class.javaPrimitiveType,Any::class.java))
        assertEquals(7,ElementType.UNKNOWN.ordinal);assertEquals(11,Action.UNKNOWN.ordinal)
    }

    @Test fun ratingOrderCountAndOptionalTextTypesAreStrict() {
        val rating=mapOf("type" to "option-select","attributeName" to "rating","displayFormat" to "rating")
        val malformed=listOf(
            rating+mapOf("options" to listOf(1,2,4,3,5).map {mapOf("value" to it)}),
            rating+mapOf("options" to listOf(1,2,3,4).map {mapOf("value" to it)}),
            rating+mapOf("options" to (1..5).map {mapOf("value" to it)},"selectMode" to null),
            mapOf("type" to "text-input","attributeName" to "text","showCounter" to null),
            mapOf("type" to "text-input","attributeName" to "text","required" to 1),
            mapOf("type" to "text-input","attributeName" to "text","placeholder" to 42))
        malformed.forEach {assertEquals(ElementType.UNKNOWN,Element.fromJson(it).type)}
    }

    @Test fun chooseWirePreservesExplicitFormNullsAndMalformedElementSlots() {
        val action="""{"action":"submit_form","event":{"type":"survey","name":"Survey"},"default":{"do":[{"effect":"close"}]},"routes":null}"""
        val body="""{"data":[{"payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"root","contentType":"native","deliveryMethod":"modal","variables":{"frameUI":{"container":{"style":{},"onClick":$action}},"elements":[{"type":"text","text":"before"},null,{"type":"text-input","attributeName":"feedback","required":null},{"type":"text-input","attributeName":"other","placeholder":null},{"type":"button","text":"Submit","onClick":$action},{"type":"text","text":"after"}]}}]}]}]}"""
        val content=ai.gravityfield.gravity_sdk.network.parseContentResponse(body).data.data.single().payload.single().contents.single()
        assertEquals(listOf(ElementType.TEXT,ElementType.UNKNOWN,ElementType.UNKNOWN,ElementType.BUTTON,ElementType.TEXT),content.variables!!.elements!!.map {it.type})
        assertEquals(Action.UNKNOWN,content.variables!!.elements!![3].onClick!!.action)
        assertFalse(content.variables!!.elements!![3].onClick!!.closeOnClick)
        assertEquals(Action.UNKNOWN,content.variables!!.frameUI!!.container.onClick!!.action)
    }

    @Test fun parserWarningsRespectTheConfiguredLogLevel() {
        val old=Logger.logLevel
        try {
            for(level in listOf(ai.gravityfield.gravity_sdk.utils.LogLevel.NONE,ai.gravityfield.gravity_sdk.utils.LogLevel.INFO)) {
                org.robolectric.shadows.ShadowLog.clear();Logger.configure(level)
                Element.fromJson(mapOf("type" to "text-input","attributeName" to "submitted"))
                val messages=org.robolectric.shadows.ShadowLog.getLogsForTag("GravitySDK").filter {it.msg.contains("Malformed")}
                assertEquals(if(level==ai.gravityfield.gravity_sdk.utils.LogLevel.NONE) 0 else 1,messages.size)
            }
        } finally {Logger.configure(old)}
    }

    @Test fun silentIdentityRemovalCannotFallbackToAVisibleImpression() {
        for((method,replaceSdk) in listOf("modal","bottom_sheet","full_screen").flatMap {method -> listOf(false,true).map {method to it}}) {
            val host=org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
            var impressions=0
            GravitySDK.initialize(host.get(),"silent-$method","forms",{})
            try {
                val content=CampaignContent.fromJson(mapOf("contentId" to "form","contentType" to "native","deliveryMethod" to method,"variables" to mapOf("elements" to listOf(mapOf("type" to "text-input","attributeName" to "text")))))
                val opening=ai.gravityfield.gravity_sdk.utils.ModalImpressionSession {impressions++;true}
                showWithOpening(host.get(),content,opening)
                opening.frameDrawn(true)
                assertTrue(opening.hasAppeared);assertFalse(opening.hasFired)
                if(replaceSdk) GravitySDK.initialize(host.get(),"replacement-$method","forms",{}) else GravitySDK.instance.setUser("replacement","s")
                shadowOf(Looper.getMainLooper()).idle()
                opening.contentFrame(true)
                assertEquals(method,0,impressions)
            } finally {GravitySDK.instance.dispose();host.pause().stop().destroy()}
        }
    }

    @Test fun removalBeforeAppearanceEmitsNoContentClose() {
        val host=org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
        val callbacks=mutableListOf<TrackingEvent>()
        GravitySDK.initialize(host.get(),"pre-appearance","forms",{callbacks+=it})
        try {
            val content=CampaignContent.fromJson(mapOf("contentId" to "form","contentType" to "native","deliveryMethod" to "modal","variables" to mapOf("elements" to listOf(mapOf("type" to "text-input","attributeName" to "text")))))
            val opening=ai.gravityfield.gravity_sdk.utils.ModalImpressionSession {fail("No impression before appearance");false}
            showWithOpening(host.get(),content,opening)
            assertFalse(opening.hasAppeared)
            @Suppress("UNCHECKED_CAST")
            val bindings=GravitySDK::class.java.getDeclaredField("formBindings").apply {isAccessible=true}.get(GravitySDK.instance) as List<FormBinding>
            assertFalse("An attached but unappeared form cannot report close",bindings.single().reportClose())
            GravitySDK.instance.dismissInApp("form")
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(callbacks.none {it is ContentCloseEvent})
        } finally {GravitySDK.instance.dispose();host.pause().stop().destroy()}
    }
    private fun showWithOpening(host:android.app.Activity,content:CampaignContent,opening:ai.gravityfield.gravity_sdk.utils.ModalImpressionSession) {
        host.setContentView(android.widget.FrameLayout(host))
        host.window.decorView.compositionContext=androidx.compose.runtime.Recomposer(kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.SupervisorJob())
        GravitySDK::class.java.getDeclaredMethod("showBackendContent",android.app.Activity::class.java,CampaignContent::class.java,Campaign::class.java,Item::class.java,ai.gravityfield.gravity_sdk.utils.ModalImpressionSession::class.java).apply {isAccessible=true}.invoke(GravitySDK.instance,host,content,Campaign(null,emptyList()),null,opening)
    }

    @Test fun parsedFormMetadataAddsNoPublicModelAccessors() {
        for((type,name) in listOf(Element::class.java to "getFormInput",Element::class.java to "getVisibleWhen",Element::class.java to "getFormStyle",OnClickModel::class.java to "getSubmitForm")) {
            assertFalse("$name is SDK-private metadata",type.methods.any {it.name==name})
        }
        assertEquals(listOf(6),Element::class.java.constructors.filterNot {it.isSynthetic}.map {it.parameterCount})
        assertEquals(listOf(8),OnClickModel::class.java.constructors.filterNot {it.isSynthetic}.map {it.parameterCount})
    }

}
