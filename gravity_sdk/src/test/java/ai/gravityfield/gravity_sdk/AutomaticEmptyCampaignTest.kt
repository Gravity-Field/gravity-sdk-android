package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.hasInAppElementsBeforePreparation
import ai.gravityfield.gravity_sdk.utils.hasRenderableInAppElements
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.compositionContext
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AutomaticEmptyCampaignTest {
    @Test fun trackViewSkipsHandleOnlySheet() = exercise(false,
        """{"frameUI":{"container":{},"dragHandle":{"style":{"visible":true}}},"elements":[]}""", method = "bottomSheet")
    @Test fun triggerEventSkipsHandleOnlySheet() = exercise(true,
        """{"frameUI":{"container":{},"dragHandle":{"style":{"visible":true}}},"elements":[]}""", method = "bottomSheet")

    @Test fun modalEmptyPictureWithoutPadding() {
        for (event in listOf(false, true)) exercise(event, "{\"elements\":[]}", method = "modal",
            picture = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=",
            prepareConfigured = false, verticalPadding = false, expectedShow = false)
    }
    @Test fun modalEmptyPictureWithPadding() {
        for (event in listOf(false, true)) exercise(event, "{\"elements\":[]}", method = "modal",
            picture = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=",
            prepareConfigured = false, verticalPadding = true, expectedShow = true)
    }
    @Test fun sheetEmptyPictureWithoutPadding() {
        for (event in listOf(false, true)) exercise(event, "{\"elements\":[]}", method = "bottomSheet",
            picture = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=",
            prepareConfigured = false, verticalPadding = false, expectedShow = false)
    }
    @Test fun sheetEmptyPictureWithPadding() {
        for (event in listOf(false, true)) exercise(event, "{\"elements\":[]}", method = "bottomSheet",
            picture = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=",
            prepareConfigured = false, verticalPadding = true, expectedShow = true)
    }
    @Test fun fullscreenEmptyPictureWithoutPadding() {
        for (event in listOf(false, true)) exercise(event, "{\"elements\":[]}", method = "full_screen",
            picture = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=",
            prepareConfigured = false, verticalPadding = false, expectedShow = true)
    }
    @Test fun fullscreenEmptyPictureWithPadding() {
        for (event in listOf(false, true)) exercise(event, "{\"elements\":[]}", method = "full_screen",
            picture = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=",
            prepareConfigured = false, verticalPadding = true, expectedShow = true)
    }

    @Test fun trackViewSkipsMissingVariables() = exercise(false, null)
    @Test fun triggerEventSkipsMissingVariables() = exercise(true, null)
    @Test fun trackViewSkipsMissingElements() = exercise(false, "{}")
    @Test fun triggerEventSkipsMissingElements() = exercise(true, "{}")
    @Test fun trackViewSkipsEmptyElements() = exercise(false, "{\"elements\":[]}")
    @Test fun triggerEventSkipsEmptyElements() = exercise(true, "{\"elements\":[]}")
    @Test fun trackViewSkipsEmptyRootEvenWithRenderableLaterStep() = exercise(false, "{\"elements\":[]}", extraStep = true)
    @Test fun triggerEventSkipsEmptyRootEvenWithRenderableLaterStep() = exercise(true, "{\"elements\":[]}", extraStep = true)
    @Test fun trackViewStopsAfterUserChange() = exercise(false, null, invalidation = "user")
    @Test fun triggerEventStopsAfterUserChange() = exercise(true, null, invalidation = "user")
    @Test fun trackViewStopsAfterScreenChange() = exercise(false, null, invalidation = "screen")
    @Test fun triggerEventStopsAfterScreenChange() = exercise(true, null, invalidation = "screen")
    @Test fun trackViewStopsAfterLock() = exercise(false, null, invalidation = "lock")
    @Test fun triggerEventStopsAfterLock() = exercise(true, null, invalidation = "lock")
    @Test fun trackViewContinuesAfterSameScreenEvent() = exercise(false, null, invalidation = "newer")
    @Test fun triggerEventContinuesAfterSameScreenEvent() = exercise(true, null, invalidation = "newer")
    @Test fun trackViewStopsAfterCancellation() = exercise(false, null, invalidation = "cancel")
    @Test fun triggerEventStopsAfterCancellation() = exercise(true, null, invalidation = "cancel")

    @Test fun trackViewSkipsUnknownOnlyRoot() = exercise(false, "{\"elements\":[{\"type\":\"future\"}]}")
    @Test fun triggerEventSkipsMalformedFormRoot() = exercise(true, "{\"elements\":[{\"type\":\"text_input\"}]}")
    @Test fun preparationCannotTurnRootIntoUnknownOnlyWindow() = exercise(false,
        "{\"elements\":[{\"type\":\"text\",\"text\":\"Ready\"}]}", unknownAfterPreparation = true)
    @Test fun automaticSkipsAbsentProducts() = products("absent")
    @Test fun automaticSkipsAbsentProductSlots() = products("no-slots")
    @Test fun automaticSkipsEmptyProductSlots() = products("empty")
    @Test fun automaticSkipsFilteredProducts() = products("filter")
    @Test fun automaticSkipsProductsRemovedByPreparation() = products("preparation")

    @Test fun productContainersCanBeFilledAndDoNotHideOtherKnownElements() {
        val content = CampaignContent.fromJson(mapOf("contentId" to "products", "contentType" to "native", "deliveryMethod" to "modal",
            "variables" to mapOf("elements" to listOf(mapOf("type" to "future"), mapOf("type" to "productsContainer")))))
        assertFalse(content.hasRenderableInAppElements())
        assertFalse(content.hasInAppElementsBeforePreparation(false))
        assertTrue("Preparation can still fill products", content.hasInAppElementsBeforePreparation(true))
        val filled = content.copy(products = Products("s", false, null,
            listOf(Slot(emptyMap(), false, 1, null, null)), null, null))
        assertTrue(filled.hasRenderableInAppElements())
        assertTrue(content.copy(variables = Variables.fromJson(mapOf("elements" to listOf(
            mapOf("type" to "productsContainer"), mapOf("type" to "text", "text" to "Ready"))))).hasRenderableInAppElements())
    }

    @Test fun modalBackgroundPreservesCampaign() = backgrounds("modal")
    @Test fun sheetBackgroundPreservesCampaign() = backgrounds("bottomSheet")
    @Test fun fullscreenBackgroundPreservesCampaign() = backgrounds("full_screen")
    @Test fun preparationFillsUnknownRoot() = exercise(false, "{\"elements\":[{\"type\":\"future\"}]}", fillRoot = true)
    private fun backgrounds(method: String) {
        for (mode in listOf("unknown", "no-slots", "filter")) for (picture in listOf("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=", null, "   ")) {
            exercise(false, if (mode == "unknown") "{\"elements\":[{\"type\":\"future\"}]}" else "{\"elements\":[{\"type\":\"productsContainer\"}]}",
                productsMode = mode.takeUnless { it == "unknown" }, method = method, picture = picture, prepareConfigured = false)
        }
    }

    private fun products(mode: String) = exercise(false,
        "{\"elements\":[{\"type\":\"productsContainer\"}]}", productsMode = mode)

    private fun exercise(event: Boolean, variables: String?, extraStep: Boolean = false, invalidation: String? = null, unknownAfterPreparation: Boolean = false, productsMode: String? = null, method: String = "modal", picture: String? = null, fillRoot: Boolean = false, prepareConfigured: Boolean = true, verticalPadding: Boolean = false, expectedShow: Boolean? = null) = runBlocking {
        val showA = expectedShow ?: (!picture.isNullOrBlank() || fillRoot)
        val unknownInput = variables?.contains("future") == true || variables?.contains("text_input") == true
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        UserIdTestProcess.start()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        host.get().setContentView(android.widget.FrameLayout(host.get()))
        val frames = BroadcastFrameClock()
        val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob() + frames)
        val recomposer = Recomposer(uiScope.coroutineContext)
        host.get().window.decorView.compositionContext = recomposer
        uiScope.launch { recomposer.runRecomposeAndApplyChanges() }
        val callbacks = CopyOnWriteArrayList<TrackingEvent>()
        val chosen = CopyOnWriteArrayList<String>()
        val prepared = CopyOnWriteArrayList<String>()
        val releaseResponse = java.util.concurrent.CountDownLatch(1)
        val renderable = "{\"elements\":[{\"type\":\"text\",\"text\":\"Ready\"}]}"
        fun content(id: String, vars: String?) = JSONObject().put("contentId", id)
            .put("contentType", "native").put("deliveryMethod", if (id == "A") method else "modal")
            .apply { if (vars != null) put("variables", JSONObject(vars).apply { if (id == "A" && picture != null) put("frameUI", JSONObject().put("container", JSONObject().put("style", JSONObject().put("backgroundImage", picture).apply { if (verticalPadding) put("padding", JSONObject().put("top", 8).put("bottom", 4)) }))) }) }
            .apply {
                if (id == "A" && productsMode != null && productsMode != "absent") {
                    val products = JSONObject().put("strategyId", "s").put("fallback", false)
                    if (productsMode != "no-slots") products.put("slots", if (productsMode == "empty") JSONArray() else
                        JSONArray().put(JSONObject().put("item", JSONObject()).put("fallback", false).put("strId", 1)))
                    put("products", products)
                }
            }
        val server = HeadlessRecordingServer { path, body ->
            if (path == "/visit" || path == "/event") {
                // A later request used for invalidation has no candidates of its own.
                if (body.toString().contains("newer")) 200 to "{\"campaigns\":[]}"
                else 200 to """{"campaigns":[{"campaignId":"B","priority":1},{"campaignId":"A","priority":9,"delayTime":${if (unknownAfterPreparation || productsMode != null || unknownInput || showA) 0 else Int.MAX_VALUE}}]}"""
            } else if (path == "/choose") {
                val id = body.getJSONArray("data").getJSONObject(0).getString("campaignId")
                chosen += id
                if (id == "A" && invalidation != null) check(releaseResponse.await(5, TimeUnit.SECONDS))
                val contents = JSONArray().put(content(id, if (id == "A") variables else renderable))
                if (id == "A" && extraStep) contents.put(content("A-later", renderable).put("step", 1))
                val payload = JSONObject().put("campaignId", id).put("experienceId", "e")
                    .put("variationId", "v").put("decisionId", "d").put("contents", contents)
                200 to JSONObject().put("data", JSONArray().put(JSONObject().put("payload", JSONArray().put(payload)))).toString()
            } else 200 to "{}"
        }.also { it.start() }
        val page = PageContext(ContextType.OTHER, emptyList(), "/empty")
        GravitySDK.initialize(host.get(), "empty-key", "local", { callback ->
            callbacks += callback
        }, productFilter = if (productsMode == "filter") { _ -> false } else null,
            inAppPreparation = if (!prepareConfigured) null else InAppPreparation { content, _ -> prepared += content.contentId
            if (content.contentId != "A") content
            else if (fillRoot) content.copy(variables = Variables.fromJson(mapOf("elements" to listOf(mapOf("type" to "text", "text" to "Filled")))))
            else if (productsMode == "preparation") content.copy(products = content.products?.copy(slots = emptyList()))
            else if (unknownAfterPreparation) content.copy(variables = Variables.fromJson(mapOf("elements" to listOf(mapOf("type" to "future"))))) else content })
        val sdk = GravitySDK.instance
        try {
            sdk.setOptions(null, null, server.url)
            sdk.restoreUserId("owner")
            if (event) sdk.triggerEvent(listOf(CustomEvent("test", "Test")), page, host.get())
            else sdk.trackView(page, host.get())
            val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
            if (invalidation != null) {
                withTimeout(5_000) {
                    while (chosen.isEmpty()) { shadowOf(Looper.getMainLooper()).idle(); delay(5) }
                }
                when (invalidation) {
                    "user" -> sdk.setUser("replacement", "session")
                    "screen" -> sdk.presentationGate.beginRequest("/other", true)
                    "lock" -> sdk.lockPresentation()
                    "newer" -> sdk.triggerEvent(listOf(CustomEvent("newer", "newer")), page, host.get())
                    "cancel" -> scope.coroutineContext[Job]!!.children.forEach { it.cancel() }
                }
                releaseResponse.countDown()
            }
            withTimeout(5_000) {
                while (scope.coroutineContext[Job]!!.children.any { !it.isCompleted }) {
                    shadowOf(Looper.getMainLooper()).idle(); delay(5)
                }
            }
            if (invalidation == null || invalidation == "newer") {
                assertEquals("Empty A must fall through immediately to lower-priority B", if (showA) listOf("A") else listOf("A", "B"), chosen.toList())
                assertEquals(if (!prepareConfigured) emptyList<String>() else if (showA) listOf("A") else if (unknownAfterPreparation || productsMode != null || unknownInput) listOf("A", "B") else listOf("B"), prepared.toList())
                assertNotNull(sdk.presentationGate.campaignId(if (showA) "A" else "B"))
                withTimeout(5_000) {
                    while (callbacks.none { it is ContentImpressionEvent }) {
                        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                        frames.sendFrame(System.nanoTime())
                        shadowOf(Looper.getMainLooper()).idle(); delay(5)
                    }
                }
                assertEquals(listOf(if (showA) "A" else "B"), callbacks.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId })
            } else {
                assertEquals(listOf("A"), chosen.toList())
                assertTrue(prepared.isEmpty())
                assertTrue(callbacks.filterIsInstance<ContentImpressionEvent>().isEmpty())
            }
            if (!showA) {
            val freshRequest = sdk.presentationGate.beginRequest(page.location, false)
            val released = sdk.presentationGate.reserve("A", freshRequest)
            assertNotNull("An empty candidate must release its reservation", released)
            sdk.presentationGate.cancel(released!!)
            }
        } finally {
            releaseResponse.countDown()
            sdk.dispose(); UserIdTestProcess.stop(sdk); server.stop()
            host.pause().stop().destroy(); recomposer.cancel(); uiScope.cancel()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
