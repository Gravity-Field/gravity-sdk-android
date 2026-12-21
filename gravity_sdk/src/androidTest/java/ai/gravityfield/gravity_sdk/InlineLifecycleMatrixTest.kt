package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class InlineLifecycleMatrixTest(private val host: String, private val first: String, private val event: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}_{1}_{2}") fun cases() =
            listOf("compose", "view", "list").flatMap { h ->
                listOf("success", "failure", "in_flight", "empty").flatMap { f ->
                    listOf("recreation", "recreation_user", "user_recomposition", "page", "initialize_same", "initialize_key", "initialize_section", "initialize_user", "initialize_anonymous").map { e -> arrayOf(h, f, e) }
                }
            }.filter { InstrumentationRegistry.getArguments().getString("inlineInitializeOnly") != "true" || it[2].startsWith("initialize") }
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()
    private data class Counts(val choose: Int, val impression: Int, val visible: Int, val product: Int)

    /** Explicit contract for every cell; baseline differences are intentional earlier fixes. */
    private fun expected(main: Boolean): Counts {
        val initiallyShown = first == "success"
        val active = first == "in_flight"
        var choose = 1
        var showings = if (initiallyShown) 1 else 0
        if (event.startsWith("initialize")) {
            val retain = !main && event == "initialize_same" && first in listOf("success", "empty")
            if (!retain) { choose++; showings++ }
        }
        when (event) {
            "recreation" -> {
                val reload = active || (host == "compose" && (main || first == "failure"))
                if (reload) { choose++; showings++ }
            }
            "recreation_user" -> {
                choose += if (active || (host == "compose" && (main || first == "failure"))) 2 else 1
                showings++
            }
            // A new user reloads every placement; the older baseline reloaded only a request in flight.
            "user_recomposition" -> if (active || !main) { choose++; showings++ }
            "page" -> if (host != "compose" || !main) { choose++; showings++ }
                else if (active) showings++
        }
        // View remounts re-report cached content on main; list has no content hooks on main.
        val remountedSuccess = main && initiallyShown && event == "recreation" && host != "compose"
        val impression = if (main && host == "list") 0 else if (main && host == "view" && initiallyShown && event == "page") 1 else showings + if (remountedSuccess) 1 else 0
        val product = (showings + if (remountedSuccess) 1 else 0) * 2
        return Counts(choose, impression, if (!main) showings else 0, product)
    }

    @Test fun acceptedLoadsAndAllImpressionsFollowTheLifecycleTable() {
        awaitInlinePortrait(compose)
        val main = InstrumentationRegistry.getArguments().getString("inlineBaseline") == "true"
        val wanted = expected(main)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val server = RecordingServer().also { it.start() }
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        server.disconnectChoose = first == "failure"
        server.chooseResponder = { body ->
            if (first == "in_flight" && server.recorded.count { it.path.endsWith("/choose") } == 1) {
                firstEntered.countDown(); check(releaseFirst.await(15, TimeUnit.SECONDS))
            }
            val user = body.getJSONObject("user").optString("custom")
            val page = body.getJSONObject("ctx").optString("location")
            if (first == "empty" && server.recorded.count { it.path.endsWith("/choose") } == 1) JSONArray()
            else lifecycleResponse(server, "Lifecycle $user $page")
        }
        val gate = InlineLifecycleGate()
        Dispatchers.setMain(gate)
        var scenario: ActivityScenario<InlineLifecycleActivity>? = null
        fun counts() = Counts(server.recorded.count { it.path.endsWith("/choose") },
            events.count { it is ContentImpressionEvent }, events.count { it is ContentVisibleImpressionEvent }, events.count { it is ProductImpressionEvent })
        fun wireCounts() = listOf(
            server.recorded.count { it.path == "/impression" },
            server.recorded.count { it.path == "/visible" },
            server.recorded.count { it.path.startsWith("/product/") },
        )
        fun settle(expected: Counts) {
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(1500)
            val hooks = listOf(expected.impression, expected.visible, expected.product)
            compose.waitUntil(10000) {
                compose.mainClock.advanceTimeBy(100)
                counts() == expected && wireCounts() == hooks
            }
            // A retained or empty showing must not pass before a pending batch can fire.
            observeInlineBatch(compose) {
                assertEquals("$host/$first/$event callbacks", expected, counts())
                assertEquals("$host/$first/$event tracking requests", hooks, wireCounts())
            }
        }
        try {
            instrumentation.runOnMainSync {
                InlineLifecycleFixture.reset(host)
                GravitySDK.instance.errorReportingEnabled = false
                GravitySDK.initialize(instrumentation.targetContext, "lifecycle-local", "lifecycle-local", { events += it }, productViewBuilder = lifecycleProductBuilder)
                GravitySDK.instance.setOptions(null, null, server.url)
                GravitySDK.instance.setUser("first", "session")
            }
            if (first != "in_flight") gate.arm()
            scenario = ActivityScenario.launch(InlineLifecycleActivity::class.java)
            startInlineLifecycle(compose)
            if (first == "in_flight") assertTrue(firstEntered.await(8, TimeUnit.SECONDS))
            else {
                gate.await(); gate.release(); gate.awaitApplied()
                val initial = Counts(1, if (first == "success" && (!main || host != "list")) 1 else 0,
                    if (first == "success" && !main) 1 else 0, if (first == "success") 2 else 0)
                settle(initial)
                assertEquals(initial, counts())
            }
            server.disconnectChoose = false
            if (event.startsWith("initialize")) {
                InlineLifecycleFixture.initializeOnCreate = {
                    GravitySDK.initialize(instrumentation.targetContext,
                        if (event == "initialize_key") "lifecycle-next-key" else "lifecycle-local",
                        if (event == "initialize_section") "lifecycle-next-section" else "lifecycle-local",
                        { events += it }, productViewBuilder = lifecycleProductBuilder)
                    GravitySDK.instance.setOptions(null, null, server.url)
                    if (event != "initialize_anonymous") GravitySDK.instance.setUser(if (event == "initialize_user") "second" else "first", "session")
                }
                scenario.recreate()
                releaseFirst.countDown()
            }
            when (event) {
                "recreation" -> { scenario.recreate(); releaseFirst.countDown() }
                "recreation_user" -> {
                    gate.arm(); scenario.recreate(); releaseFirst.countDown(); gate.await()
                    instrumentation.runOnMainSync { GravitySDK.instance.setUser("second", "session") }
                    gate.release()
                }
                "user_recomposition" -> {
                    instrumentation.runOnMainSync {
                        GravitySDK.instance.setUser("second", "session")
                        InlineLifecycleFixture.tick.intValue++
                    }
                    releaseFirst.countDown()
                }
                "page" -> {
                    instrumentation.runOnMainSync { InlineLifecycleFixture.page.value = InlineLifecycleFixture.originalPage().copy(location = "/changed") }
                    releaseFirst.countDown()
                }
            }
            settle(wanted)
            android.util.Log.i("InlineMatrix", "$host|$first|$event main=$main expected=$wanted actual=${counts()}")
            assertEquals("$host/$first/$event", wanted, counts())
            if (event.startsWith("initialize") && (event != "initialize_same" || first !in listOf("success", "empty"))) {
                val last = server.recorded.last { it.path.endsWith("/choose") }
                assertEquals(if (event == "initialize_key") "Bearer lifecycle-next-key" else "Bearer lifecycle-local", last.headers["authorization"])
                assertEquals(if (event == "initialize_section") "lifecycle-next-section" else "lifecycle-local", last.body.getString("sec"))
                assertEquals(if (event == "initialize_anonymous") "" else if (event == "initialize_user") "second" else "first", last.body.getJSONObject("user").optString("custom"))
            }
            // Wire hooks agree with callbacks; product slots have distinct URLs and real IDs.
            compose.waitUntil(5000) {
                server.recorded.count { it.path == "/impression" } == wanted.impression &&
                    server.recorded.count { it.path.startsWith("/product/") } == wanted.product &&
                    server.recorded.count { it.path == "/visible" } == wanted.visible
            }
        } finally {
            InlineLifecycleFixture.initializeOnCreate = null
            gate.release(); releaseFirst.countDown(); scenario?.close()
            instrumentation.runOnMainSync { GravitySDK.instance.dispose() }
            Dispatchers.resetMain(); server.stop()
        }
    }
}
