package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.assistant.text.AssistantTextBlock
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductBlock
import ai.gravityfield.gravity_sdk.network.AssistantReaction
import java.util.UUID

internal sealed interface AssistantChatItem {
    val id: String

    data class UserMessage(override val id: String, val text: String) : AssistantChatItem

    /** Assistant text; [copyText] is set on the last text block of an answer and covers the whole answer. */
    data class AssistantMessage(
        override val id: String,
        val blocks: List<AssistantTextBlock>,
        val copyText: String? = null,
    ) : AssistantChatItem

    data class ProductBlockItem(
        override val id: String,
        val block: AssistantProductBlock,
    ) : AssistantChatItem

    /** Answer button that passes its action to the app handler. */
    data class ButtonItem(override val id: String, val label: String) : AssistantChatItem

    /** Service message in the dialog, such as a replaced session. */
    data class Notice(override val id: String, val text: String) : AssistantChatItem

    /** Rating buttons of one answer; [reaction] is the one being sent or saved. */
    data class FeedbackItem(
        override val id: String,
        val messageId: String,
        val threadId: String,
        val reaction: AssistantReaction? = null,
        val status: FeedbackStatus = FeedbackStatus.Idle,
    ) : AssistantChatItem
}

/** Suggestion shown on the start screen or after an answer; [position] starts at 1. */
internal data class AssistantSuggestion(
    val text: String,
    val position: Int,
    val source: AssistantMessageSource,
)

internal enum class FeedbackStatus {
    Idle,
    Sending,
    Saved,

    /** The last attempt failed; the rating can be sent again. */
    Failed,
}

internal data class AssistantDialogState(
    val items: List<AssistantChatItem> = emptyList(),
    val suggests: List<String> = emptyList(),
    val isSending: Boolean = false,
    /** A resumed dialog is being loaded; input is blocked until it is shown. */
    val isLoadingHistory: Boolean = false,
    /** Error of the last request or history load. */
    val errorText: String? = null,
    /** Whether [errorText] is shown with a retry. */
    val isErrorRetryable: Boolean = true,
    /** Identity of the dialog; a cleared dialog gets a new one, so its screen state starts anew. */
    val key: String = UUID.randomUUID().toString(),
)
