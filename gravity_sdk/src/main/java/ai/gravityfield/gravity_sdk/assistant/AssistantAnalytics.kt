package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.models.CustomEvent
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import ai.gravityfield.gravity_sdk.network.EventDestination
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Chat lifecycle events, sent by the SDK only.
 * Their [eventName] values are part of the public analytics contract; events [withTimestamp]
 * carry the time they happened.
 */
internal enum class AssistantLifecycleEvent(val eventName: String, val withTimestamp: Boolean = false) {

    DialogOpen("chat_dialog_open", withTimestamp = true),

    /** A question is sent. Automatic retries belong to the same send; a manual retry is a new one. */
    MessageSent("assistant_message_sent"),

    /** A new answer is processed and added to the dialog, even if the chat is closed. */
    ResponseReceived("assistant_response_received"),

    /** One per products block of a new answer, including an empty block. */
    ProductSelectionReceived("assistant_product_selection_received"),

    /** Final failure of a send. Cancelled and superseded requests and an intermediate 401 do not count. */
    RequestFailed("assistant_request_failed"),

    /** Technical error of one of [AssistantErrorType]. */
    Error("chat_error", withTimestamp = true),

    /** The chat is removed from the screen; the dialog itself continues. */
    DialogClose("chat_dialog_close", withTimestamp = true),

    /** A rating of an answer is accepted. New chat, closing and identity changes do not end the dialog. */
    DialogEnd("chat_dialog_end", withTimestamp = true),

    NewChatClicked("assistant_new_chat_clicked"),

    /** The dialogs list is shown by the user, including the return to it from a dialog opened from it. */
    DialogsOpened("assistant_dialogs_opened"),

    DialogSelected("assistant_dialog_selected"),

    /** An accepted tap on an answer button. */
    FollowUrlButtonClicked("assistant_follow_url_button_clicked"),
    SupportChatButtonClicked("assistant_support_chat_button_clicked"),

    /** An accepted rating choice, sent with [DialogEnd]. */
    FeedbackSubmittedPositive("assistant_feedback_submitted_positive"),
    FeedbackSubmittedNegative("assistant_feedback_submitted_negative"),

    /** The rating is saved by the service. */
    FeedbackSaved("assistant_feedback_saved"),

    /** A suggestion is seen for the first time; one suggestionId links its view, click and send. */
    QuickQuestionViewed("assistant_quick_question_viewed"),
    QuickQuestionClicked("assistant_quick_question_clicked"),
    QuickReplyViewed("assistant_quick_reply_viewed"),
    QuickReplyClicked("assistant_quick_reply_clicked"),

    /** A part of an answer is seen in the open chat, once per thread and answer, including history. */
    ResponseViewed("assistant_response_viewed"),
}

/** Where the text of a sent question comes from. */
internal enum class AssistantMessageSource(val wireName: String) {
    FreeText("free_text"),
    QuickQuestion("quick_question"),
    QuickReply("quick_reply"),
}

/** Types of [AssistantLifecycleEvent.Error]. */
internal enum class AssistantErrorType(val wireName: String) {
    GuestSessionExpired("guest_session_expired"),
    History("history_error"),
    Dialogs("dialogs_error"),
    Feedback("feedback_error"),
}

/** Property names of assistant events. */
internal object AssistantEventProps {
    const val REQUEST_ID = "requestId"
    const val MESSAGE_ID = "messageId"
    const val MESSAGE_SOURCE = "messageSource"
    const val DURATION_MS = "durationMs"
    const val ERROR_CODE = "errorCode"
    const val HTTP_STATUS = "httpStatus"
    const val ERROR_TYPE = "error_type"
    const val ERROR_MESSAGE = "error_message"
    const val MESSAGE_COUNT = "message_count"
    const val PREVIOUS_THREAD_ID = "previousThreadId"
    const val URL = "url"
    const val REACTION = "reaction"
    const val SUGGESTION_ID = "suggestionId"
    const val SUGGESTION_TYPE = "suggestionType"
    const val SUGGESTION_TEXT = "suggestionText"
    const val POSITION = "position"
    const val SOURCE_MESSAGE_ID = "sourceMessageId"
}

/** Error code for analytics: the Shopping API code if known, otherwise the SDK one in snake case. */
internal val AssistantApiFailure.analyticsCode: String
    get() = serverCode ?: code.name.replace(Regex("(?<=[a-z])(?=[A-Z])"), "_").lowercase(Locale.ROOT)

/** Error description for analytics; never contains tokens or chat text. */
internal val AssistantApiFailure.analyticsMessage: String
    get() = listOfNotNull(code.name, status?.let { "HTTP $it" }, serverCode).joinToString(" ")

/**
 * Snapshot of the context an event is sent with: page, customer, assistant campaign and thread.
 * Captured when the event happens, so events of a previous dialog are never sent on behalf of a new account.
 */
internal data class AssistantEventScope(
    val destination: EventDestination,
    val options: Options,
    val pageContext: PageContext,
    val identity: SessionManager.Request,
    val campaignId: String?,
    val threadId: String?,
)

/**
 * Sends chat lifecycle events as custom events.
 * Failed sends are isolated from each other and from the dialog. Only identifiers are sent, never chat text.
 */
internal class AssistantAnalytics private constructor() {

    companion object {
        private const val TAG = "AssistantAnalytics"

        val instance = AssistantAnalytics()
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** Sends [event] with the thread and campaign of [eventScope] and [extra] properties; values are strings. */
    fun track(
        event: AssistantLifecycleEvent,
        eventScope: AssistantEventScope,
        extra: Map<String, String> = emptyMap(),
    ) {
        val raisedAt = Date()

        val props = buildMap<String, String> {
            eventScope.threadId?.let { put("threadId", it) }
            eventScope.campaignId?.let { put("campaignId", it) }
            putAll(extra)
            if (event.withTimestamp) put("timestamp", isoTimestamp(raisedAt))
        }

        scope.launch {
            // Campaigns in the response are intentionally ignored: chat analytics must not trigger campaign shows.
            val response = GravityRepository.instance.event(
                events = listOf(
                    CustomEvent(
                        type = event.eventName,
                        name = event.eventName,
                        customProps = props.takeIf { it.isNotEmpty() },
                    )
                ),
                raisedAt = raisedAt,
                pageContext = eventScope.pageContext,
                options = eventScope.options,
                identity = eventScope.identity,
                destination = eventScope.destination,
            )

            val outcome = if (response != null) "sent" else "failed"
            Logger.d(TAG, "${event.eventName} $props $outcome")
        }
    }

    /** ISO 8601 in UTC with milliseconds. */
    private fun isoTimestamp(date: Date): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(date)
}
