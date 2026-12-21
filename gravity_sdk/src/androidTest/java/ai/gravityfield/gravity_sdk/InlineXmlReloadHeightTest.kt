package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityInlineView
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(Parameterized::class)
class InlineXmlReloadHeightTest(private val height: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun heights() = listOf(arrayOf("140dp"), arrayOf("wrap_content"))
    }
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val configuration = SdkConfigurationRule()

    @Test fun pageReloadKeepsContentHeightWhileLoading() = exercise(false, false)
    @Test fun rulesReloadKeepsContentHeightWhileLoading() = exercise(true, false)
    @Test fun latestHostHeightIsRestoredForContentWithoutHeight() = exercise(false, true)

    @Test fun requestedHeightIsKeptWhileLoadingAndEachLoadIsReported() = exercise(true, false, requested = 180)

    private fun exercise(rules: Boolean, overrideHeight: Boolean, requested: Int? = null) {
        awaitInlinePortrait(compose)
        val ins = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<TrackingEvent>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = RecordingServer().also { it.start() }
        server.chooseResponder = {
            val second = server.recorded.count { it.path.endsWith("/choose") } > 1
            if (second) { entered.countDown(); check(release.await(15, TimeUnit.SECONDS)) }
            lifecycleResponse(server, "Reload height", "row").also { data ->
                val size = data.getJSONObject(0).getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
                    .getJSONObject("variables").getJSONObject("frameUI").getJSONObject("container").getJSONObject("style").getJSONObject("size")
                if (second && overrideHeight) size.remove("height") else size.put("height", 300)
            }
        }
        lateinit var host: GravityInlineView
        var density = 1f
        var loads = 0
        val page = PageContext(ContextType.OTHER, emptyList(), "/height-a")
        ins.runOnMainSync {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(ins.targetContext, "local-height", "local-height", { events += it }, lifecycleProductBuilder)
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.setUser("owner", "session")
            InlineVisibilityRecoveryActivity.build = { activity ->
                density = activity.resources.displayMetrics.density
                FrameLayout(activity).apply {
                    host = LayoutInflater.from(activity).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_context, null) as GravityInlineView
                    requested?.let { host.setContentHeight(it.toFloat()) }
                    host.setOnLoadedListener { loads++ }
                    host.init(page)
                    addView(host, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        if (this@InlineXmlReloadHeightTest.height == "140dp") (140 * density).toInt() else ViewGroup.LayoutParams.WRAP_CONTENT))
                }
            }
        }
        try {
            ActivityScenario.launch(InlineVisibilityRecoveryActivity::class.java).use {
                compose.waitUntil(8000) { events.any { it is ContentVisibleImpressionEvent } && host.height == ((requested ?: 300) * density).toInt() }
                val expected = ((requested ?: if (overrideHeight) 220 else 300) * density).toInt()
                ins.runOnMainSync {
                    if (overrideHeight) host.layoutParams = host.layoutParams.apply { this.height = expected }
                }
                compose.waitUntil(5000) { host.height == expected }
                ins.runOnMainSync {
                    if (rules) host.setRules(listOf(RtRule(type = "filter", conditions = emptyList())))
                    else host.init(page.copy(location = "/height-b"))
                }
                compose.waitUntil(5000) { entered.count == 0L }
                val deadline = android.os.SystemClock.uptimeMillis() + 800
                compose.waitUntil(5000) {
                    var actual = 0
                    ins.runOnMainSync { actual = host.height }
                    assertEquals("Height changed during reload", expected, actual)
                    android.os.SystemClock.uptimeMillis() >= deadline
                }
                release.countDown()
                compose.waitUntil(8000) { events.count { it is ContentVisibleImpressionEvent } == 2 }
                assertEquals(expected, host.height)
                assertEquals(2, loads)
                assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
            }
        } finally {
            release.countDown()
            ins.runOnMainSync { GravitySDK.instance.dispose(); InlineVisibilityRecoveryActivity.build = { android.view.View(it) } }
            server.stop()
            ins.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
