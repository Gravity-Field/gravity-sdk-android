package ai.gravityfield.sdk

import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class InlineAnchorReadinessTest {
    @get:Rule val rule=createEmptyComposeRule()

    @Test fun emptyOrFailedInlineStillReadiesTheAnchorOnce() {
        val calls=AtomicInteger()
        val loaded=androidx.compose.runtime.mutableStateOf(false)
        ActivityScenario.launch(TooltipAnchorsActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { InlineAnchorReadiness(loaded.value) { calls.incrementAndGet() } } }
            rule.waitUntil(5_000) { calls.get()==1 }
            scenario.onActivity { loaded.value=true }
            rule.waitForIdle()
            assertEquals(1,calls.get())
        }
    }
    @Test fun loadedInlineReadiesTheAnchorImmediately() {
        val calls=AtomicInteger()
        ActivityScenario.launch(TooltipAnchorsActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { InlineAnchorReadiness(true) { calls.incrementAndGet() } } }
            rule.waitUntil(1_000) { calls.get()==1 }
            assertEquals(1,calls.get())
        }
    }
}
