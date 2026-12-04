package ai.gravityfield.sdk

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.sdk.AssistantEntrySession.entry
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val TAG = "GravitySDK"
private const val ASSISTANT_ENTRY_SELECTOR = "assistant_sdk_entry"

/** Whether the assistant entry is on, and the label of its button. */
data class AssistantEntry(
    val enabled: Boolean,
    val title: String,
)

/**
 * The assistant entry for this process. The home screen requests it once;
 * later screens only read [entry].
 */
object AssistantEntrySession {

    var entry by mutableStateOf<AssistantEntry?>(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false

    /** Starts the single entry request. Another call does nothing. */
    fun load() {
        if (started) return
        started = true
        scope.launch { entry = fetch() }
    }

    private suspend fun fetch(): AssistantEntry? {
        // The screen does not affect this response, so the context here is arbitrary.
        val response = GravitySDK.instance.getContentBySelector(
            selector = ASSISTANT_ENTRY_SELECTOR,
            pageContext = PageContext(
                type = ContextType.HOMEPAGE,
                data = emptyList(),
                location = "homepage",
            ),
        )
        val parsed = parse(response)
        if (parsed == null || !parsed.enabled) {
            Log.d(TAG, "Assistant entry is disabled")
        }
        return parsed
    }

    private fun parse(response: ContentResponse?): AssistantEntry? {
        val raw = response?.data
            ?.firstOrNull()
            ?.payload
            ?.firstOrNull()
            ?.contents
            ?.firstOrNull()
            ?.custom
            ?.json
            ?: return null

        return try {
            val json = JSONObject(raw)
            AssistantEntry(
                enabled = json.optBoolean("enabled", false),
                title = json.optString("title"),
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to parse assistant entry", e)
            null
        }
    }
}
