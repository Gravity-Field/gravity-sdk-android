package ai.gravityfield.gravity_sdk.models.assistant

import androidx.annotation.DrawableRes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Assistant configuration. [selector] and [access] are required; everything else is off by default. */
data class AssistantSettings(
    /** Selector of the assistant campaign; the SDK prepares the assistant with it on every tracked view. */
    val selector: String,
    val access: AssistantAccess,
    val resume: AssistantResume = AssistantResume(),
    /** Shows the list of earlier dialogs in the chat header; available only with guest access. */
    val dialogsListEnabled: Boolean = false,
    /** Shows the copy action on answers with text. */
    val copyEnabled: Boolean = false,
    val trafficType: AssistantTrafficType = AssistantTrafficType.Real,
    /** Image of the assistant; the built-in avatar if null. */
    val image: AssistantImage? = null,
)

/**
 * Image of the assistant, a vector or bitmap drawable. On the start screen it fills [width] × [height],
 * keeping its proportions and cropping what does not fit; next to answers it is cropped to a circle.
 */
data class AssistantImage(
    @DrawableRes val resId: Int,
    val width: Dp = 88.dp,
    val height: Dp = 88.dp,
)

/**
 * Restores the last dialog on the first opening after a restart. The dialog is kept for
 * [ttlMillis] after its last answer; [messageLimit] last messages are loaded, from 1 to 100.
 * Below API 23 dialogs are kept only while the process lives.
 */
data class AssistantResume(
    val enabled: Boolean = false,
    val ttlMillis: Long = 24 * 60 * 60 * 1000L,
    val messageLimit: Int = 50,
) {
    init {
        require(ttlMillis > 0) { "ttlMillis must be positive" }
        require(messageLimit in 1..100) { "messageLimit must be in 1..100" }
    }
}

/** How the SDK authorizes Shopping API requests. */
sealed interface AssistantAccess {

    /** Guest session registered by the SDK for the current section and user. */
    data object Guest : AssistantAccess

    /** Token issued by the app. Two values are equal when they share the same [provider] instance. */
    class Client(val provider: AssistantTokenProvider) : AssistantAccess {
        override fun equals(other: Any?): Boolean = other is Client && other.provider === provider
        override fun hashCode(): Int = System.identityHashCode(provider)
    }
}

interface AssistantTokenProvider {
    /**
     * Returns a non-empty access token without the `Bearer` prefix. [forceRefresh] is true
     * after the Shopping API rejected the previous token. Throw [java.io.IOException] for
     * transport failures; any other exception is treated as denied access.
     */
    suspend fun getAccessToken(forceRefresh: Boolean): String
}

enum class AssistantTrafficType {
    Real,

    /** Requests from test integrations, excluded from production statistics. */
    Test,
}
