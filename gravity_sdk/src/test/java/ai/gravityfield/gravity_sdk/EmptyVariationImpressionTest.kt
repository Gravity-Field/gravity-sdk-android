package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GRAVITY_OVERLAY_TAG
import android.content.Context
import android.net.ConnectivityManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.compositionContext
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowViewRootImpl
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A variation left empty on purpose shows nothing, but its visible impression reaches the server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class EmptyVariationImpressionTest {
    @get:Rule val configuration = SdkConfigurationRule()

    private val hookOnly = """{"onVisibleImpression":{"action":"visible_impression"}}"""
    private val emptyFrame = """{"frameUI":{"container":{"style":{"backgroundColor":"#FFFFFF","cornerRadius":16,
        "padding":{"left":16,"right":16,"top":16,"bottom":16}}},"close":null},"elements":[],
        "onVisibleImpression":{"action":"visible_impression"}}"""
    private val text = """{"elements":[{"type":"text","text":"Ready"}]}"""

    // Contents as the real server sends them; [Scene.answered] adds the ID and the events.
    private val emptyText = """{"deliveryMethod":"bottom_sheet","contentType":"native","custom":{"json":"{}"}}"""
    private val withoutType = """{"deliveryMethod":"","contentType":"native"}"""
    private val hookWithText = """{"deliveryMethod":"bottom_sheet","contentType":"native",
        "variables":{"onVisibleImpression":{"action":"visible_impression"}},
        "custom":{"json":"{\n  \"onVisibleImpression\": {\n    \"action\": \"visible_impression\"\n  }\n}"}}"""
    private val drawnByTheHost = """{"deliveryMethod":"modal","contentType":"banner",
        "variables":{"custom":"json","color_name":"blue"},
        "custom":{"json":"{\r\n  \"custom\": \"json\",\r\n  \"color_name\": \"blue\"\r\n}"}}"""

    @Test fun emptyObjectIsCounted() = counted("{}")
    @Test fun hookWithoutElementsIsCounted() = counted(hookOnly)
    @Test fun frameWithoutElementsIsCounted() = counted(emptyFrame)
    @Test fun nullElementsAreCounted() = counted("""{"elements":null}""")
    @Test fun modalIsCounted() = counted("{}", method = "modal")
    @Test fun fullScreenIsCounted() = counted(emptyFrame, method = "full_screen")
    @Test fun snackbarIsCounted() = counted(hookOnly, method = "snackbar")
    @Test fun triggerEventIsCounted() = counted(hookOnly, event = true)
    @Test fun preparationIsNotCalled() = counted("{}", preparation = true)
    @Test fun emptyTextIsCounted() = counted { answered(emptyText) }
    @Test fun emptyTextIsCountedFromAnEvent() = counted(event = true) { answered(emptyText) }
    @Test fun missingTypeIsCounted() = counted { answered(withoutType) }
    @Test fun missingTypeIsCountedFromAnEvent() = counted(event = true) { answered(withoutType) }
    @Test fun hookWithItsTextIsCounted() = counted { answered(hookWithText) }
    @Test fun missingVariablesAreCounted() = counted { content("A", null) }
    @Test fun nullVariablesAreCounted() = counted { content("A", null).put("variables", JSONObject.NULL) }
    @Test fun nullCustomIsCounted() = counted { answered(emptyText).put("custom", JSONObject.NULL) }
    @Test fun customWithoutTextIsCounted() = counted { withText(null) }
    @Test fun nullTextIsCounted() = counted { withText(JSONObject.NULL) }
    @Test fun blankTextIsCounted() = counted { withText(" \n") }
    @Test fun emptyTextWithSpacesIsCounted() = counted { withText(" {\r\n\t} ") }
    @Test fun missingTypeWithEmptyTextIsCounted() = counted(preparation = true) { withText("{}", withoutType) }

    /** One request to the URL of the answer, no window, no other callback and no next campaign. */
    private fun counted(variables: String, method: String = "bottom_sheet", event: Boolean = false, preparation: Boolean = false) =
        counted(event, preparation) { content("A", variables, method) }

    private fun counted(event: Boolean = false, preparation: Boolean = false, answer: Scene.() -> JSONObject) =
        scene(preparation) {
            contents["A"] = { listOf(answer()) }
            campaigns = listOf("A", "B")
            if (event) trigger() else view()
            settle()
            awaitWrimp("A")
            pump(20)
            assertEquals(listOf(if (event) "/event" else "/visit", "/choose A", wrimpUrl("A", answer = 1)), requests.toList())
            assertEquals(listOf("ContentLoadEvent A"), callbacks.toList())
            assertEquals(0, windows())
            assertTrue(prepared.isEmpty())
        }

    @Test fun impressionWaitsForTheCampaignDelay() = scene {
        delayMillis = 400
        val chosenAt = AtomicLong()
        onChoose = { chosenAt.set(System.nanoTime()) }
        view(); settle(); awaitWrimp("A")
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - chosenAt.get()) >= 400)
    }

    @Test fun pendingImpressionBlocksTheCampaignUntilItIsDelivered() = scene {
        wrimpStatus = 503
        view(); settle(); awaitWrimp("A")

        campaigns = listOf("A", "B")
        requests.clear()
        view(); settle()
        assertEquals("Only the next campaign is asked for", listOf("/visit", "/choose B"), requests.filterNot { "engagement/A" in it }.take(2))
        assertFalse("/choose A" in requests)
        assertEquals(1, windows())

        wrimpStatus = 200
        // The attempts of the first pass may still be running; a network callback starts the next one.
        awaitUntil { networkAvailable(); delay(100); isFree("A") }
        assertEquals("Every attempt belongs to the first answer", setOf(wrimpUrl("A", answer = 1)), wrimps("A").toSet())
    }

    @Test fun rejectedImpressionFreesTheCampaign() = scene {
        wrimpStatus = 400
        view(); settle(); awaitWrimp("A")
        awaitUntil { isFree("A") }
        assertEquals(1, wrimps("A").size)
        view(); settle()
        awaitUntil { wrimps("A").size == 2 }
        assertEquals(wrimpUrl("A", answer = 2), wrimps("A").last())
    }

    @Test fun twoViewsAtOnceCountOnce() = scene {
        view(); view(); settle(); awaitWrimp("A"); pump(20)
        assertEquals(1, wrimps("A").size)
    }

    @Test fun viewAndEventAtOnceCountOnce() = scene {
        view(); trigger(); settle(); awaitWrimp("A"); pump(20)
        assertEquals(1, wrimps("A").size)
    }

    @Test fun lockedPresentationIsNotCounted() = scene {
        sdk.lockPresentation()
        view(); settle()
        assertNotCounted()
        sdk.unlockPresentation()
    }

    @Test fun lockDuringTheDelayIsNotCounted() = interruptedDelay { sdk.lockPresentation(); sdk.unlockPresentation() }
    @Test fun userChangeDuringTheDelayIsNotCounted() = interruptedDelay { sdk.setUser("other", "session") }
    @Test fun screenChangeDuringTheDelayIsNotCounted() = interruptedDelay { campaigns = emptyList(); view("/other") }

    private fun interruptedDelay(interrupt: suspend Scene.() -> Unit) = scene {
        delayMillis = 1_000
        view()
        awaitUntil { "ContentLoadEvent A" in callbacks }
        interrupt()
        settle()
        assertNotCounted()
    }

    @Test fun staleContentIsNotCounted() = scene {
        val clock = AtomicLong(1_000)
        sdk.automaticPresentationClockMillis = { clock.get() }
        sdk.staleContentTimeoutMillis = 100
        onChoose = { clock.addAndGet(101) }
        view(); settle()
        assertTrue("/choose A" in requests)
        assertNotCounted()
    }

    @Test fun openWindowPostponesTheImpression() = openWindow { content("A", "{}") }
    @Test fun openWindowPostponesTheImpressionWithoutType() = openWindow { answered(withoutType) }

    private fun openWindow(answer: Scene.() -> JSONObject) = scene {
        contents["A"] = { listOf(answer()) }
        campaigns = listOf("B")
        view(); settle()
        assertEquals(1, windows())
        campaigns = listOf("A")
        view(); settle()
        assertTrue("/choose A" in requests)
        assertNotCounted()

        sdk.dismissInApp("B")
        awaitUntil { windows() == 0 }
        view(); settle(); awaitWrimp("A")
        assertEquals(wrimpUrl("A", answer = 2), wrimps("A").single())
    }

    @Test fun openSnackbarBlocksOnlyAnEmptySnackbar() = openSnackbar { content("A", "{}", "modal") }
    @Test fun openSnackbarDoesNotBlockAMissingType() = openSnackbar { answered(withoutType) }

    private fun openSnackbar(answer: Scene.() -> JSONObject) = scene {
        contents["B"] = { listOf(content("B", """{"frameUI":{"container":{"style":{}},"params":{"duration":3600}},
            "elements":[{"type":"text","text":"Ready"}]}""", "snackbar").put("templateSystemName", "snackbar-1")) }
        campaigns = listOf("B")
        view(); settle()
        assertEquals(1, windows())
        campaigns = listOf("A")
        contents["A"] = { listOf(content("A", "{}", "snackbar")) }
        view(); settle()
        assertTrue("/choose A" in requests)
        assertNotCounted()

        contents["A"] = { listOf(answer()) }
        view(); settle(); awaitWrimp("A")
        assertEquals(1, windows())
    }

    @Test fun pausedScreenIsNotCounted() = inactiveScreen { host.pause() }
    @Test fun stoppedScreenIsNotCounted() = inactiveScreen { host.pause().stop() }

    private fun inactiveScreen(leave: Scene.() -> Unit) = scene {
        campaigns = listOf("A", "B")
        leave()
        view(); settle()
        assertEquals("The next entry tries A again", listOf("/visit", "/choose A"), requests.toList())
        assertEquals(0, windows())
        assertNotCounted()
        host.start().resume(); pump(20)
        assertNotCounted()
        view(); settle(); awaitWrimp("A")
        assertEquals(wrimpUrl("A", answer = 2), wrimps("A").single())
    }

    @Test fun unknownElementsAreSkipped() = skipped { listOf(content("A", """{"elements":[{"type":"future"}]}""")) }
    @Test fun damagedElementsAreSkipped() = skipped { listOf(content("A", """{"elements":"damaged"}""")) }
    @Test fun nullElementIsSkipped() = skipped { listOf(content("A", """{"elements":[null]}""")) }
    @Test fun unknownVariablesAreSkipped() = skipped { listOf(content("A", """{"elements":[],"host_color":"red"}""")) }
    @Test fun missingUrlIsSkipped() = skipped { listOf(content("A", "{}").put("events", JSONArray())) }
    @Test fun emptyUrlListIsSkipped() = skipped { listOf(content("A", "{}").put("events",
        JSONArray("""[{"type":"visible_impression","urls":[]}]"""))) }
    @Test fun backgroundImageIsSkipped() = skipped { listOf(content("A",
        """{"frameUI":{"container":{"style":{"backgroundImage":"$url/picture"}}},"elements":[]}""")) }
    @Test fun damagedBackgroundImageIsSkipped() = skipped { listOf(content("A",
        """{"frameUI":{"container":{"style":{"backgroundImage":{"url":"$url/picture"}}}},"elements":[]}""")) }
    @Test fun damagedFrameIsSkipped() = skipped { listOf(content("A", """{"frameUI":{},"tooltipConfig":{}}""")) }
    @Test fun unknownDeliveryMethodIsSkipped() = skipped { listOf(content("A", "{}", "json")) }
    @Test fun productsAreSkipped() = skipped { listOf(content("A", "{}").put("products", JSONObject(
        """{"strategyId":"s","fallback":false,"slots":[{"item":{},"fallback":false,"strId":1}]}"""))) }
    @Test fun productsWithoutSlotsAreSkipped() = skipped { listOf(content("A", "{}").put("products", JSONObject(
        """{"strategyId":"s","fallback":false,"slots":[]}"""))) }
    @Test fun itemsAreSkipped() = skipped { listOf(content("A", "{}").put("items", JSONArray("""[{"id":"item"}]"""))) }
    @Test fun laterStepIsSkipped() = skipped { listOf(content("A", "{}"), content("A2", text).put("step", 1)) }
    @Test fun damagedLaterStepIsSkipped() = skipped { listOf(content("A", "{}"), content("A2", text).put("step", 1).put("variables", "damaged")) }

    @Test fun contentDrawnByTheHostIsSkipped() = skipped("s") { listOf(answered(drawnByTheHost)) }
    @Test fun missingTypeWithSelectorIsSkipped() = skipped("s") { listOf(answered(withoutType)) }
    @Test fun missingTypeWithDamagedSelectorIsSkipped() = skipped(101) { listOf(answered(withoutType)) }
    @Test fun missingTypeWithPlaceholderIsSkipped() = skipped { listOf(answered(withoutType).put("placeholderId", "p")) }
    @Test fun missingTypeWithDamagedPlaceholderIsSkipped() = skipped { listOf(answered(withoutType).put("placeholderId", 101)) }
    @Test fun missingTypeWithVariablesIsSkipped() = skipped { listOf(answered(withoutType).put("variables", JSONObject())) }
    @Test fun missingTypeWithTextIsSkipped() = skipped { listOf(withText("""{"a":1}""", withoutType)) }
    @Test fun missingTypeWithoutUrlIsSkipped() = skipped { listOf(answered(withoutType).put("events", JSONArray())) }
    @Test fun futureTypeIsSkipped() = skipped { listOf(answered(withoutType).put("deliveryMethod", "future-method")) }
    @Test fun blankTypeIsSkipped() = skipped { listOf(answered(withoutType).put("deliveryMethod", " ")) }
    @Test fun nullTypeIsSkipped() = skipped { listOf(answered(withoutType).put("deliveryMethod", JSONObject.NULL)) }
    @Test fun absentTypeIsSkipped() = skipped { listOf(answered(withoutType).apply { remove("deliveryMethod") }) }
    @Test fun emptyInlineIsSkipped() = skipped { listOf(answered(emptyText).put("deliveryMethod", "inline")) }
    @Test fun textForTheHostIsSkipped() = skipped { listOf(withText("""{"a":1}""")) }
    @Test fun brokenTextIsSkipped() = skipped { listOf(withText("broken")) }
    @Test fun listTextIsSkipped() = skipped { listOf(withText("[]")) }
    @Test fun damagedTextIsSkipped() = skipped { listOf(withText(JSONObject())) }
    @Test fun damagedVariablesAreSkipped() = skipped { listOf(answered(emptyText).put("variables", "damaged")) }
    @Test fun emptyTextWithoutUrlIsSkipped() = skipped { listOf(answered(emptyText).put("events", JSONArray())) }
    @Test fun emptyTextWithProductsIsSkipped() = skipped { listOf(answered(emptyText).put("products", JSONObject(
        """{"strategyId":"s","fallback":false,"slots":[]}"""))) }

    /** Nothing says that the variation is empty on purpose: the next campaign is shown, as before. */
    private fun skipped(selector: Any? = null, answer: Scene.() -> List<JSONObject>) = scene {
        this.selector = selector
        contents["A"] = answer
        campaigns = listOf("A", "B")
        view(); settle()
        assertEquals(listOf("/visit", "/choose A", "/choose B"), requests.filterNot { "engagement/B" in it })
        assertEquals(1, windows())
        assertNotCounted()
    }

    @Test fun anotherCampaignInTheAnswerIsNotCounted() = scene {
        answeredCampaign = "other"
        view(); settle()
        assertTrue("/choose A" in requests)
        assertNotCounted()
    }

    @Test fun visibleContentIsCountedFromItsWindow() = scene {
        contents["A"] = { listOf(content("A", text)) }
        view(); settle(); awaitWrimp("A"); pump(20)
        assertEquals(1, windows())
        assertEquals(1, wrimps("A").size)
        assertEquals(listOf("ContentLoadEvent A", "ContentImpressionEvent A", "ContentVisibleImpressionEvent A"), callbacks.toList())
    }

    private fun scene(preparation: Boolean = false, body: suspend Scene.() -> Unit) = runBlocking {
        UserIdTestProcess.start()
        val staleTimeout = GravitySDK.instance.staleContentTimeoutMillis
        val scene = Scene(preparation)
        try {
            scene.sdk.setUser("owner", "session")
            scene.body()
        } finally {
            scene.sdk.staleContentTimeoutMillis = staleTimeout
            scene.close()
        }
    }

    /** A host screen and a server that lists [campaigns] by priority and, unlike the real one, never caps them. */
    private inner class Scene(preparation: Boolean) {
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        private val frames = BroadcastFrameClock()
        private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob() + frames)
        private val recomposer = Recomposer(uiScope.coroutineContext)
        val callbacks = CopyOnWriteArrayList<String>()
        val requests = CopyOnWriteArrayList<String>()
        val prepared = CopyOnWriteArrayList<String>()
        @Volatile var campaigns = listOf("A")
        @Volatile var delayMillis = 0
        @Volatile var wrimpStatus = 200
        @Volatile var answeredCampaign: String? = null
        @Volatile var selector: Any? = null
        @Volatile var onChoose: () -> Unit = {}
        val contents = mutableMapOf<String, Scene.() -> List<JSONObject>>(
            "A" to { listOf(content("A", "{}")) }, "B" to { listOf(content("B", text)) },
        )
        private val answers = AtomicInteger()
        private val server: HeadlessRecordingServer = HeadlessRecordingServer { path, body ->
            when {
                path == "/visit" || path == "/event" -> {
                    requests += path
                    200 to JSONObject().put("campaigns", JSONArray(campaigns.mapIndexed { index, id ->
                        JSONObject().put("campaignId", id).put("priority", 9 - index).put("delayTime", if (id == "A") delayMillis else 0)
                    })).toString()
                }
                path == "/choose" -> {
                    val id = body.getJSONArray("data").getJSONObject(0).getString("campaignId")
                    if (id == "A") answers.incrementAndGet()
                    requests += "/choose $id"
                    onChoose()
                    val payload = JSONObject().put("campaignId", answeredCampaign ?: id).put("experienceId", "e").put("variationId", "v")
                        .put("decisionId", "d").put("testId", "t").put("contents", JSONArray(contents.getValue(id)(this)))
                    val campaign = JSONObject().put("payload", JSONArray().put(payload))
                    if (id == "A") campaign.putOpt("selector", selector)
                    200 to JSONObject().put("data", JSONArray().put(campaign)).toString()
                }
                path.startsWith("/engagement/") -> { requests += path; (if ("/A/" in path) wrimpStatus else 200) to "" }
                else -> 200 to "{}"
            }
        }.also { it.start() }
        val url get() = server.url
        val sdk: GravitySDK

        init {
            host.get().setContentView(android.widget.FrameLayout(host.get()))
            host.get().window.decorView.compositionContext = recomposer
            uiScope.launch { recomposer.runRecomposeAndApplyChanges() }
            GravitySDK.initialize(host.get(), "empty-variation-${UUID.randomUUID()}", "local", { event ->
                val id = when (event) {
                    is ContentLoadEvent -> event.content.contentId
                    is ContentImpressionEvent -> event.content.contentId
                    is ContentVisibleImpressionEvent -> event.content.contentId
                    is ContentCloseEvent -> event.content.contentId
                    else -> "?"
                }
                callbacks += "${event.javaClass.simpleName} $id"
            }, inAppPreparation = if (preparation) InAppPreparation { content, _ -> prepared += content.contentId; content } else null)
            sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
        }

        /** Every /choose answer has its own impression URL, as on the real server. */
        fun content(id: String, variables: String?, method: String = "bottom_sheet") = JSONObject()
            .put("contentId", id).put("contentType", "native").put("deliveryMethod", method)
            .put("events", JSONArray(listOf("impression", "visible_impression", "close").map { type ->
                JSONObject().put("type", type).put("urls", JSONArray().put("$url/engagement/$id/$type?answer=${answers.get()}"))
            }))
            .apply { if (variables != null) put("variables", JSONObject(variables)) }

        /** Content of campaign A with the events of the real server. */
        fun answered(json: String) = JSONObject(json).put("contentId", "A").put("events",
            JSONArray(listOf("visible_impression", "click", "follow_url", "follow_deeplink", "request_push").map { type ->
                val path = if (type == "visible_impression") type else "click"
                JSONObject().put("type", type).put("urls", JSONArray().put("$url/engagement/A/$path?answer=${answers.get()}"))
            }))
        fun withText(text: Any?, json: String = emptyText) = answered(json).put("custom", JSONObject().putOpt("json", text))

        fun wrimpUrl(id: String, answer: Int) = "/engagement/$id/visible_impression?answer=$answer"
        fun wrimps(id: String) = requests.filter { it.startsWith("/engagement/$id/visible_impression") }
        fun windows() = (host.get().window.decorView as ViewGroup).let { decor ->
            (0 until decor.childCount).count { decor.getChildAt(it).tag == GRAVITY_OVERLAY_TAG }
        }

        fun view(location: String = "/page") = sdk.trackView(PageContext(ContextType.OTHER, emptyList(), location), host.get())
        fun trigger() = sdk.triggerEvent(listOf(CustomEvent("test", "Test")),
            PageContext(ContextType.OTHER, emptyList(), "/page"), host.get())

        /** No reservation, stored impression or later acknowledgement holds the campaign. */
        fun isFree(id: String): Boolean {
            val reservation = sdk.presentationGate.reserve(id, sdk.presentationGate.beginRequest("/page", false)) ?: return false
            sdk.presentationGate.cancel(reservation)
            return true
        }

        fun assertNotCounted() {
            assertTrue("The next entry must be able to try again", isFree("A"))
            assertTrue(wrimps("A").isEmpty())
        }

        fun networkAvailable() {
            val connectivity = host.get().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(connectivity).networkCallbacks.forEach { it.onAvailable(ShadowNetwork.newInstance(1)) }
        }

        suspend fun awaitWrimp(id: String) = awaitUntil { wrimps(id).isNotEmpty() }
        suspend fun awaitUntil(done: suspend () -> Boolean) {
            withTimeoutOrNull(10_000) { while (!done()) pump(1); true } ?: fail("Not reached; requests $requests, callbacks $callbacks")
        }

        /** Waits for the running trackView and triggerEvent calls, then lets the opened window draw. */
        suspend fun settle() {
            val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
            withTimeout(10_000) {
                while (scope.coroutineContext[Job]!!.children.any { !it.isCompleted }) { shadowOf(Looper.getMainLooper()).idle(); delay(5) }
            }
            pump(30)
        }

        suspend fun pump(steps: Int) = repeat(steps) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            frames.sendFrame(System.nanoTime())
            drawWindows()
            shadowOf(Looper.getMainLooper()).idle()
            delay(5)
        }

        /** Robolectric neither focuses a dialog nor draws a window by itself. */
        private fun drawWindows() {
            val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)!!
            @Suppress("UNCHECKED_CAST")
            val views = (global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<View>).toList()
            for (view in views) {
                val root = view.javaClass.getMethod("getViewRootImpl").invoke(view) ?: continue
                if (!view.hasWindowFocus()) Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
                if (view.width > 0 && view.height > 0) {
                    // A device traversal announces the draw first; the call is hidden.
                    android.view.ViewTreeObserver::class.java.getMethod("dispatchOnDraw").invoke(view.viewTreeObserver)
                    val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                    view.draw(android.graphics.Canvas(bitmap)); bitmap.recycle()
                }
            }
        }

        fun close() {
            sdk.dispose(); UserIdTestProcess.stop(sdk); server.stop()
            shadowOf(Looper.getMainLooper()).idle()
            host.pause().stop().destroy(); recomposer.cancel(); uiScope.cancel()
            ShadowDialog.reset()
        }
    }
}
