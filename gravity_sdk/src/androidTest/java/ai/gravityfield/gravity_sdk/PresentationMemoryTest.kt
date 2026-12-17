package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.Element
import ai.gravityfield.gravity_sdk.ui.InAppPresentationState
import ai.gravityfield.gravity_sdk.ui.LocalInAppPresentationState
import ai.gravityfield.gravity_sdk.ui.rememberPresentationSheetState
import ai.gravityfield.gravity_sdk.ui.gravity_elements.GravityWebview
import android.webkit.WebView
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class PresentationMemoryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val memory = InAppPresentationState()

    @After fun close() {
        rule.activityRule.scenario.close()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { memory.release() }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun remountedSheetStartsExpandedWithoutAnotherOpeningAnimation() {
        var generation by mutableIntStateOf(0)
        var latest: SheetState? = null
        rule.setContent {
            CompositionLocalProvider(LocalInAppPresentationState provides memory) {
                key(generation) {
                    val sheet = rememberPresentationSheetState()
                    SideEffect { latest = sheet }
                    ModalBottomSheet(onDismissRequest = {}, sheetState = sheet) { Text("Restored sheet", Modifier.height(200.dp)) }
                }
            }
        }
        rule.waitUntil(5000) { latest?.currentValue == SheetValue.Expanded }
        val first = latest
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { memory.capture(); generation++ }
        rule.mainClock.advanceTimeByFrame()
        rule.runOnIdle {
            assertNotSame(first, latest)
            assertEquals("Restored content must already be expanded before a show animation can run", SheetValue.Expanded, latest!!.currentValue)
        }
    }

    @Test fun repeatedElementOccurrencesKeepSeparateWebViews() {
        val element = Element.fromJson(mapOf("type" to "webview", "src" to "data:text/html,%3Ctitle%3ECard%3C/title%3ECard"))
        rule.setContent {
            CompositionLocalProvider(LocalInAppPresentationState provides memory) {
                Row(Modifier.size(320.dp, 200.dp)) {
                    for (index in 0..1) key(index) {
                        Box(Modifier.weight(1f).fillMaxHeight()) { GravityWebview(element) }
                    }
                }
            }
        }
        var views: List<WebView> = emptyList()
        rule.waitUntil(5000) {
            rule.runOnUiThread {
                views = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<WebView>().filter { it.isAttachedToWindow }.toList()
            }
            views.size == 2
        }
        assertNotSame(views[0], views[1])
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
