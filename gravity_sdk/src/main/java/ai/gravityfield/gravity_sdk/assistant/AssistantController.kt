package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessManager
import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessOwner
import ai.gravityfield.gravity_sdk.assistant.access.AssistantResumeStore
import ai.gravityfield.gravity_sdk.assistant.access.AuthorizedResult
import ai.gravityfield.gravity_sdk.assistant.access.ResumeBinding
import ai.gravityfield.gravity_sdk.assistant.text.AssistantMarkdown
import ai.gravityfield.gravity_sdk.assistant.text.AssistantMessageFormat
import ai.gravityfield.gravity_sdk.models.ContentSettings
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.assistant.AssistantAccess
import ai.gravityfield.gravity_sdk.models.assistant.AssistantAction
import ai.gravityfield.gravity_sdk.models.assistant.AssistantActionHandler
import ai.gravityfield.gravity_sdk.models.assistant.AssistantError
import ai.gravityfield.gravity_sdk.models.assistant.AssistantErrorCode
import ai.gravityfield.gravity_sdk.models.assistant.AssistantInteractionResult
import ai.gravityfield.gravity_sdk.models.assistant.AssistantPrepareResult
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProduct
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductAction
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductBlock
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductBlockBuilder
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductRef
import ai.gravityfield.gravity_sdk.models.assistant.AssistantResume
import ai.gravityfield.gravity_sdk.models.assistant.AssistantSettings
import ai.gravityfield.gravity_sdk.models.assistant.AssistantTrafficType
import ai.gravityfield.gravity_sdk.models.assistant.AssistantUnavailableReason
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingContent
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingDialog
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingEngagementEvent
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingGenerateResponse
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingHistory
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingHistoryItem
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingProduct
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.network.AssistantReaction
import ai.gravityfield.gravity_sdk.network.AssistantRepository
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.network.EventDestination
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.network.ShoppingApi
import ai.gravityfield.gravity_sdk.network.ShoppingFeedbackRequest
import ai.gravityfield.gravity_sdk.network.ShoppingGenerateRequest
import ai.gravityfield.gravity_sdk.network.ShoppingMessage
import ai.gravityfield.gravity_sdk.network.ShoppingRuntimeContext
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Assistant greeting taken from the campaign matched by assistantSelector. */
internal data class AssistantStartScreen(
    val title: String,
    val subtitle: String,
    val suggests: List<String>,
)

/**
 * User identity and page context sent with dialog questions.
 * Captured on the first question and kept until the dialog ends.
 */
internal data class AssistantDialogContext(
    /** Canonical Gravity uid, not the id passed to setUser. */
    val uid: String,
    val pageContext: PageContext,

    /** Campaign of the start screen, reported in dialog analytics. */
    val campaignId: String?,

    /** Identity that dialog events are attributed to, even after the user changes. */
    val identity: SessionManager.Request,

    /** Access mode the dialog questions are authorized with. */
    val access: AssistantAccess,

    /** SDK options at preparation, sent with dialog events. */
    val options: Options,

    /** SDK instance that prepared the dialog; its events are sent there even after reinitialization. */
    val destination: EventDestination,
)

/** Result of the last successful preparation: the start screen and the context for the next dialog. */
internal data class AssistantConfig(
    val startScreen: AssistantStartScreen,
    val context: AssistantDialogContext,
    /** Dialog to resume on the first opening, looked up locally during preparation. */
    val resumeBinding: ResumeBinding? = null,
)

/**
 * Outcome of validating a product or button action: the result for the app, the action
 * for the handler, and whether the chat must be closed first.
 */
internal class AssistantActionPlan(
    val result: AssistantInteractionResult,
    val action: AssistantAction? = null,
    val closeChat: Boolean = false,
)

/**
 * Holds assistant preparation and dialog state. Preparation only affects the
 * start screen; an ongoing dialog is independent of it.
 */
internal class AssistantController(
    /** Gravity section, used as the Shopping API tenant. */
    private val section: String,
) {

    companion object {
        private const val TAG = "Assistant"
        private const val DEFAULT_TITLE = "Помощник"

        private const val EVENT_CLICK = "click"
        private const val EVENT_VISIBLE_IMPRESSION = "visible_impression"

        /** Event types for a shown response: the SDK name and its Shopping API name. */
        private val RESPONSE_SHOWN_EVENTS = arrayOf(EVENT_VISIBLE_IMPRESSION, "WRIMP")

        private const val REQUEST_ERROR = "Не удалось получить ответ, попробуйте ещё раз"
        private const val ACCESS_ERROR = "Нет доступа к ассистенту"
        private const val SESSION_EXPIRED = "Сессия истекла, начат новый диалог"
        private const val HISTORY_ERROR = "Не удалось загрузить диалог, попробуйте ещё раз"
        private const val PREPARE_ERROR = "Не удалось загрузить ассистента, попробуйте позже"
        private const val SUPPORT_BUTTON_LABEL = "Обратиться в поддержку"

        /** Analytics message of an expired guest session. */
        private const val GUEST_SESSION_EXPIRED = "Guest session expired"

        private const val ACTION_FOLLOW_URL = "follow_url"
        private const val ACTION_OPEN_SUPPORT_CHAT = "open_support_chat"

        /** Suggestion props repeated in the message it sends. */
        private val SENT_SUGGESTION_PROPS = setOf(
            AssistantEventProps.SUGGESTION_ID,
            AssistantEventProps.SUGGESTION_TYPE,
            AssistantEventProps.SOURCE_MESSAGE_ID,
        )
    }

    /** Product shown in the dialog together with its tracking events. */
    private class TrackedProduct(
        val product: AssistantProduct,
        val events: List<ShoppingEngagementEvent>,
    )

    /** Action of an answer button and the id of its answer, if known. */
    private class AnswerButton(val action: AssistantAction, val answerId: String?)

    /** Answer shown in the dialog; [key] identifies it within its thread, a local one if it has no id. */
    private class ShownAnswer(
        val threadId: String,
        val answerId: String?,
        val requestId: String?,
        val key: String,
    )

    private val repository = GravityRepository.instance
    private val api: ShoppingApi = AssistantRepository.instance
    private val accessManager = AssistantAccessManager.instance
    private val sender = AssistantSender(api, accessManager)
    private val resumer = AssistantResumer(api, accessManager, AssistantResumeStore)
    private val eventService = AssistantEventService.instance
    private val analytics = AssistantAnalytics.instance
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /** Earlier dialogs of the guest session, shown over the chat. */
    val dialogsList = AssistantDialogsList(
        api = api,
        access = accessManager,
        scope = scope,
        onLoadFailed = { trackError(AssistantErrorType.Dialogs, it.analyticsMessage) },
        onGuestSessionExpired = {
            trackError(AssistantErrorType.GuestSessionExpired, GUEST_SESSION_EXPIRED)
            leaveExpiredSession()
        },
    )

    /** Preparation counter; keeps an older preparation from overwriting a newer result. */
    private val generation = AtomicLong(0)

    /** Reset counter; a reset yields Cancelled, while a newer preparation yields Superseded. */
    private val resets = AtomicLong(0)

    /** Dialog epoch; incremented on a new chat or identity change to invalidate product refs. */
    private var epoch = 0L

    /** In-flight assistant request; cancelled when the dialog is cleared. */
    private var requestJob: Job? = null

    /** Dialog step number used to build unique message and block ids. */
    private var turn = 0L

    /** Chat session id; a new one is created whenever the dialog is cleared. */
    private var threadId = UUID.randomUUID().toString()

    /** Question to send with where its text came from and the props of its suggestion, if any. */
    private class Question(
        val text: String,
        val source: AssistantMessageSource,
        val suggestion: Map<String, String> = emptyMap(),
    )

    /** Last question asked; resent by [retry]. */
    private var lastQuestion: Question? = null

    /** Whether the dialog to resume was looked up; a reset clears it, a new chat sets it. */
    private var resumeChecked = false

    /** In-flight history load; cancelled when the dialog is cleared. */
    private var historyJob: Job? = null

    /** Reloads the history after a failed load; resent by [retry] instead of the last question. */
    private var historyRetry: (() -> Unit)? = null

    /** Thread of the chat left for a dialog from the list; leaving the list returns to it. */
    private var rootThreadId: String? = null

    /** Block ids already used in this dialog; shelf_id may repeat across steps. */
    private val usedBlockIds = mutableSetOf<String>()

    /** Shown products by itemId, used to resolve product refs. */
    private val trackedProducts = mutableMapOf<String, TrackedProduct>()

    /** Shown answer buttons by item id. */
    private val buttonActions = mutableMapOf<String, AnswerButton>()

    /** Impressions already sent while the chat is open, keyed by epoch and itemId. */
    private val reportedImpressions = mutableSetOf<String>()

    /** Answers of the shown dialog by item id. */
    private val itemAnswers = mutableMapOf<String, ShownAnswer>()

    /** Answer whose suggests are shown. */
    private var suggestsAnswer: ShownAnswer? = null

    /** Answers already reported as viewed, keyed by thread and answer; kept for the SDK instance. */
    private val viewedAnswers = mutableSetOf<String>()

    /** Suggestions already reported as viewed, by suggestionId; kept for the SDK instance. */
    private val viewedSuggestions = mutableSetOf<String>()

    /**
     * Item id of the product or button whose transition is in progress; until the chat is opened
     * again, taps on any item are ignored.
     */
    private var pendingTap: String? = null

    /** Whether the chat is on screen; display events are deferred until it is. */
    private var isPresented = false

    /** Sends deferred until the chat is shown. */
    private val pendingDisplay = mutableListOf<() -> Unit>()

    /** Current start screen; cleared as soon as a new preparation starts. */
    var config by mutableStateOf<AssistantConfig?>(null)
        private set

    var isPreparing by mutableStateOf(false)
        private set

    /** Error text shown in place of the greeting when preparation fails. */
    var startScreenError by mutableStateOf<String?>(null)
        private set

    /** Context of the current dialog; captured on the first question. */
    private var dialogContext: AssistantDialogContext? = null

    /** Context captured when the chat was opened; used for events before the first question. */
    private var openContext: AssistantDialogContext? = null

    var productBlockBuilder: AssistantProductBlockBuilder? = null
    var actionHandler: AssistantActionHandler? = null

    /** Required before preparation; without it [prepare] returns InvalidConfiguration. */
    var settings by mutableStateOf<AssistantSettings?>(null)

    val copyEnabled: Boolean
        get() = settings?.copyEnabled == true

    var dialogState by mutableStateOf(AssistantDialogState())
        private set

    /** Dialog opened from the dialogs list; its chat leads back to the list. Null for a chat started here. */
    var listDialog by mutableStateOf<ShoppingDialog?>(null)
        private set

    /** Fully resets the assistant on identity change or dispose. Must be called on the main thread. */
    fun reset() {
        resets.incrementAndGet()
        config = null
        isPreparing = false
        startScreenError = null
        clearDialog()
        dialogsList.clear()
        rootThreadId = null
        turn = 0
        resumeChecked = false
    }

    /** Called when the chat is shown. Product impressions are counted anew for each opening. */
    fun onAssistantOpened() {
        reportedImpressions.clear()
        pendingTap = null
        isPresented = true

        openContext = dialogContext ?: config?.context
        resumeIfNeeded()

        track(AssistantLifecycleEvent.DialogOpen)

        val pending = pendingDisplay.toList()
        pendingDisplay.clear()
        pending.forEach { it() }
    }

    /**
     * Called when the chat is hidden. The main chat is kept; the dialogs list and a dialog opened
     * from it are left, so the next opening shows the main chat.
     */
    fun onAssistantClosed() {
        isPresented = false
        track(AssistantLifecycleEvent.DialogClose)
        openContext = null
        closeDialogs()
    }

    /** Ends the current dialog and starts a new one on the start screen; the ended dialog is no longer resumed. */
    fun startNewChat() {
        val context = dialogContext ?: config?.context
        val previousThreadId = threadId
        clearDialog()
        rootThreadId = null
        resumeChecked = true
        track(
            AssistantLifecycleEvent.NewChatClicked,
            mapOf(AssistantEventProps.PREVIOUS_THREAD_ID to previousThreadId),
        )
        if (context != null) {
            val owner = ownerOf(context)
            scope.launch { resumer.clear(owner) }
        }
    }

    /** Clears the dialog; the new epoch invalidates issued product refs and pending responses. */
    private fun clearDialog() {
        requestJob?.cancel()
        requestJob = null
        historyJob?.cancel()
        historyJob = null
        historyRetry = null

        epoch++
        threadId = UUID.randomUUID().toString()
        lastQuestion = null
        dialogContext = null
        listDialog = null
        usedBlockIds.clear()
        trackedProducts.clear()
        buttonActions.clear()
        itemAnswers.clear()
        suggestsAnswer = null
        pendingDisplay.clear()
        dialogState = AssistantDialogState()
    }

    /** Analytics scope of [thread], falling back to the open context and then the prepared one. */
    private fun eventScope(thread: String): AssistantEventScope? {
        val context = dialogContext ?: openContext ?: config?.context ?: return null
        return AssistantEventScope(
            destination = context.destination,
            options = context.options,
            pageContext = context.pageContext,
            identity = context.identity,
            campaignId = context.campaignId,
            threadId = thread,
        )
    }

    private fun track(
        event: AssistantLifecycleEvent,
        extra: Map<String, String> = emptyMap(),
        thread: String = threadId,
    ) {
        val eventScope = eventScope(thread)
        if (eventScope == null) {
            Logger.i(TAG, "No dialog context for ${event.eventName}")
            return
        }
        analytics.track(event, eventScope, extra)
    }

    private fun trackError(
        type: AssistantErrorType,
        message: String,
        requestId: String? = null,
        thread: String = threadId,
    ) {
        val extra = buildMap<String, String> {
            put(AssistantEventProps.ERROR_TYPE, type.wireName)
            put(AssistantEventProps.ERROR_MESSAGE, message)
            requestId?.let { put(AssistantEventProps.REQUEST_ID, it) }
        }
        track(AssistantLifecycleEvent.Error, extra, thread)
    }

    /** Runs [send] now if the chat is shown, otherwise when it is next opened. */
    private fun onDisplay(send: () -> Unit) {
        if (isPresented) send() else pendingDisplay += send
    }

    /** Sends a question typed by the user. */
    fun sendMessage(text: String) {
        ask(Question(text.trim(), AssistantMessageSource.FreeText))
    }

    /** Sends a tapped suggestion as a question. */
    fun sendSuggestion(suggestion: AssistantSuggestion) {
        val props = suggestionProps(suggestion)
        val question = Question(
            text = suggestion.text.trim(),
            source = suggestion.source,
            suggestion = props.filterKeys { it in SENT_SUGGESTION_PROPS },
        )
        if (!canAsk(question)) return

        val clicked = when (suggestion.source) {
            AssistantMessageSource.QuickQuestion -> AssistantLifecycleEvent.QuickQuestionClicked
            else -> AssistantLifecycleEvent.QuickReplyClicked
        }
        track(clicked, props)
        ask(question)
    }

    /** Reports a suggestion seen for the first time. */
    fun onSuggestionShown(suggestion: AssistantSuggestion) {
        if (!isPresented) return
        val props = suggestionProps(suggestion)
        if (!viewedSuggestions.add(props.getValue(AssistantEventProps.SUGGESTION_ID))) return

        val viewed = when (suggestion.source) {
            AssistantMessageSource.QuickQuestion -> AssistantLifecycleEvent.QuickQuestionViewed
            else -> AssistantLifecycleEvent.QuickReplyViewed
        }
        track(viewed, props)
    }

    /**
     * Analytics props of [suggestion]. The id is derived from the thread, the answer that offered
     * the suggestion, its position and text, so the same suggestion keeps it across re-renders.
     */
    private fun suggestionProps(suggestion: AssistantSuggestion): Map<String, String> {
        val answer = suggestsAnswer.takeIf { suggestion.source == AssistantMessageSource.QuickReply }
        val seed = listOf(
            answer?.threadId ?: threadId,
            answer?.key ?: suggestion.source.wireName,
            suggestion.position,
            suggestion.text,
        ).joinToString("\u0000")

        return buildMap {
            put(AssistantEventProps.SUGGESTION_ID, UUID.nameUUIDFromBytes(seed.toByteArray()).toString())
            put(AssistantEventProps.SUGGESTION_TYPE, suggestion.source.wireName)
            put(AssistantEventProps.SUGGESTION_TEXT, suggestion.text)
            put(AssistantEventProps.POSITION, suggestion.position.toString())
            answer?.answerId?.let { put(AssistantEventProps.SOURCE_MESSAGE_ID, it) }
        }
    }

    private fun canAsk(question: Question): Boolean =
        question.text.isNotEmpty() && !dialogState.isSending

    private fun ask(question: Question) {
        if (!canAsk(question)) return

        lastQuestion = question
        dialogState = dialogState.copy(
            items = dialogState.items + AssistantChatItem.UserMessage(
                id = UUID.randomUUID().toString(),
                text = question.text,
            ),
            suggests = emptyList(),
            isSending = true,
            errorText = null,
        )
        send(question)
    }

    /**
     * Repeats the failed step: reloads the history if it failed, otherwise sends the last
     * question again without adding it to the dialog.
     */
    fun retry() {
        historyRetry?.let {
            historyRetry = null
            it()
            return
        }
        val question = lastQuestion ?: return
        if (dialogState.isSending) return

        dialogState = dialogState.copy(isSending = true, errorText = null)
        send(question)
    }

    /** Starts one send of [question] with its own requestId; automatic retries stay within it. */
    private fun send(question: Question) {
        val requestId = UUID.randomUUID().toString()
        val startedAt = System.nanoTime()
        if (request(question.text, requestId, startedAt)) {
            val extra = mapOf(
                AssistantEventProps.REQUEST_ID to requestId,
                AssistantEventProps.MESSAGE_SOURCE to question.source.wireName,
            )
            track(AssistantLifecycleEvent.MessageSent, extra + question.suggestion)
        }
    }

    /** Starts a request for [message]. Returns false if there is no prepared context. */
    private fun request(message: String, requestId: String, startedAt: Long): Boolean {
        val context = dialogContext ?: config?.context
        if (context == null) {
            Logger.i(TAG, "Message is sent without prepared context")
            failRequest(requestId, startedAt)
            return false
        }
        dialogContext = context

        val requestEpoch = epoch
        val requestTurn = ++turn
        val owner = ownerOf(context)
        val request = ShoppingGenerateRequest(
            threadId = threadId,
            resourceId = context.uid,
            messages = listOf(ShoppingMessage(role = "user", content = message)),
            runtimeContext = ShoppingRuntimeContext(
                tenantId = section,
                uid = context.uid,
                ctx = context.pageContext,
            ),
            trafficType = wireName(settings?.trafficType ?: AssistantTrafficType.Real),
        )

        requestJob = scope.launch {
            try {
                val result = sender.send(owner, request)

                if (requestEpoch != epoch) return@launch

                result.replacedThreadId?.let { newThreadId ->
                    trackError(AssistantErrorType.GuestSessionExpired, GUEST_SESSION_EXPIRED, requestId)
                    continueInNewThread(newThreadId)
                }

                val response = when (result) {
                    is AssistantSendResult.Success -> result.response
                    is AssistantSendResult.Failure -> {
                        failRequest(requestId, startedAt, result.failure)
                        return@launch
                    }
                }

                val items = response.contents.toChatItems(
                    refEpoch = requestEpoch,
                    turn = requestTurn,
                    format = response.messageFormat,
                    answerId = response.answerId,
                )
                if (items.isEmpty()) {
                    Logger.i(TAG, "Assistant response has nothing to render")
                    failRequest(requestId, startedAt, AssistantApiFailure(AssistantErrorCode.InvalidResponse))
                    return@launch
                }

                suggestsAnswer = registerAnswer(items, response.answerId, requestId, requestTurn)
                dialogState = dialogState.copy(
                    items = dialogState.items + withFeedback(items, response, requestTurn),
                    suggests = response.suggests,
                    isSending = false,
                )
                saveResumeBinding(owner)
                trackResponse(response, requestId, startedAt)

                val responseEvents = response.events
                onDisplay { eventService.track(responseEvents, *RESPONSE_SHOWN_EVENTS) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Response parsing calls app code; its exceptions must not crash the process.
                Logger.e(TAG, "Assistant request failed: ${e.message}", e)

                if (requestEpoch == epoch) failRequest(requestId, startedAt)
            }
        }

        return true
    }

    /** Tracks a new answer added to the dialog and each of its product blocks. */
    private fun trackResponse(response: ShoppingGenerateResponse, requestId: String, startedAt: Long) {
        val ids = buildMap<String, String> {
            put(AssistantEventProps.REQUEST_ID, requestId)
            response.answerId?.let { put(AssistantEventProps.MESSAGE_ID, it) }
        }
        track(AssistantLifecycleEvent.ResponseReceived, ids + durationProp(startedAt))
        response.contents
            .filterIsInstance<ShoppingContent.Products>()
            .forEach { _ -> track(AssistantLifecycleEvent.ProductSelectionReceived, ids) }
    }

    /** Links the items of an answer to it for [onAnswerItemShown]. */
    private fun registerAnswer(
        items: List<AssistantChatItem>,
        answerId: String?,
        requestId: String?,
        turn: Long,
    ): ShownAnswer {
        val answer = ShownAnswer(
            threadId = threadId,
            answerId = answerId,
            requestId = requestId,
            key = answerId ?: "local-$epoch-$turn",
        )
        items.forEach { itemAnswers[it.id] = answer }
        return answer
    }

    /** Reports the answer of a dialog item seen in the open chat, once per thread and answer. */
    fun onAnswerItemShown(itemId: String) {
        if (!isPresented) return
        val answer = itemAnswers[itemId] ?: return
        if (!viewedAnswers.add("${answer.threadId}\u0000${answer.key}")) return

        val extra = buildMap<String, String> {
            answer.answerId?.let { put(AssistantEventProps.MESSAGE_ID, it) }
            answer.requestId?.let { put(AssistantEventProps.REQUEST_ID, it) }
        }
        track(AssistantLifecycleEvent.ResponseViewed, extra, thread = answer.threadId)
    }

    /** Ends sending with an error. Must be called on every failure, otherwise input stays blocked. */
    private fun failRequest(requestId: String, startedAt: Long, failure: AssistantApiFailure? = null) {
        val unauthorized = failure?.code == AssistantErrorCode.Unauthorized
        dialogState = dialogState.copy(
            isSending = false,
            errorText = if (unauthorized) ACCESS_ERROR else REQUEST_ERROR,
            isErrorRetryable = !unauthorized,
        )

        val extra = buildMap<String, String> {
            put(AssistantEventProps.REQUEST_ID, requestId)
            putAll(durationProp(startedAt))
            failure?.let {
                put(AssistantEventProps.ERROR_CODE, it.analyticsCode)
                it.status?.let { status -> put(AssistantEventProps.HTTP_STATUS, status.toString()) }
            }
        }
        track(AssistantLifecycleEvent.RequestFailed, extra)
    }

    private fun durationProp(startedAt: Long): Map<String, String> {
        val millis = (System.nanoTime() - startedAt) / 1_000_000
        return mapOf(AssistantEventProps.DURATION_MS to millis.toString())
    }

    /**
     * Moves the dialog to a new thread after its guest session expired. Answers of the old
     * session can no longer be rated; the notice precedes the question being sent, if any.
     */
    private fun continueInNewThread(newThreadId: String) {
        threadId = newThreadId

        val items = dialogState.items
            .filterNot { it is AssistantChatItem.FeedbackItem && it.status != FeedbackStatus.Saved }
            .toMutableList()
        val notice = AssistantChatItem.Notice(id = "notice-$newThreadId", text = SESSION_EXPIRED)
        val questionIndex = if (dialogState.isSending) {
            items.indexOfLast { it is AssistantChatItem.UserMessage }
        } else {
            -1
        }
        if (questionIndex >= 0) items.add(questionIndex, notice) else items.add(notice)
        dialogState = dialogState.copy(items = items)
    }

    /**
     * Adds rating buttons after the last text or product block; answers without an id or with
     * a support button are not rated. A [savedReaction] makes the rating final.
     */
    private fun withFeedback(
        items: List<AssistantChatItem>,
        response: ShoppingGenerateResponse,
        turn: Long,
        savedReaction: AssistantReaction? = null,
    ): List<AssistantChatItem> {
        val messageId = response.assistantMessageId?.takeIf { it.isNotBlank() } ?: return items
        val hasSupportButton = response.contents.any {
            it is ShoppingContent.Button && it.action == ACTION_OPEN_SUPPORT_CHAT
        }
        if (hasSupportButton) return items

        val index = items.indexOfLast {
            it is AssistantChatItem.AssistantMessage || it is AssistantChatItem.ProductBlockItem
        }
        if (index < 0) return items

        val feedback = AssistantChatItem.FeedbackItem(
            id = "feedback-$turn",
            messageId = messageId,
            threadId = threadId,
            reaction = savedReaction,
            status = if (savedReaction != null) FeedbackStatus.Saved else FeedbackStatus.Idle,
        )
        return items.toMutableList().apply { add(index + 1, feedback) }
    }

    /** Sends a rating of an answer. Ignored while its rating is being sent or after it was saved. */
    fun rate(itemId: String, reaction: AssistantReaction) {
        val item = dialogState.items.firstOrNull { it.id == itemId } as? AssistantChatItem.FeedbackItem ?: return
        if (item.status == FeedbackStatus.Sending || item.status == FeedbackStatus.Saved) return
        val context = dialogContext ?: return

        val requestEpoch = epoch
        val owner = ownerOf(context)
        val request = ShoppingFeedbackRequest(
            tenantId = section,
            resourceId = context.uid,
            threadId = item.threadId,
            messageId = item.messageId,
            reaction = reaction.wireName,
        )
        updateFeedback(itemId) { it.copy(reaction = reaction, status = FeedbackStatus.Sending) }

        val answer = mapOf(AssistantEventProps.MESSAGE_ID to item.messageId)
        val submitted = when (reaction) {
            AssistantReaction.Like -> AssistantLifecycleEvent.FeedbackSubmittedPositive
            AssistantReaction.Dislike -> AssistantLifecycleEvent.FeedbackSubmittedNegative
        }
        track(submitted, answer, thread = item.threadId)
        track(
            AssistantLifecycleEvent.DialogEnd,
            mapOf(AssistantEventProps.MESSAGE_COUNT to userMessageCount().toString()),
            thread = item.threadId,
        )

        scope.launch {
            val result = accessManager.execute(owner) { api.feedback(request, it) }
            if (requestEpoch != epoch) return@launch

            when (result) {
                is AuthorizedResult.Success -> {
                    updateFeedback(itemId) { it.copy(reaction = result.value, status = FeedbackStatus.Saved) }
                    track(
                        AssistantLifecycleEvent.FeedbackSaved,
                        answer + (AssistantEventProps.REACTION to result.value.wireName),
                        thread = item.threadId,
                    )
                }

                is AuthorizedResult.Failure -> {
                    updateFeedback(itemId) { it.copy(reaction = null, status = FeedbackStatus.Failed) }
                    if (result.guestSessionExpired) {
                        trackError(AssistantErrorType.GuestSessionExpired, GUEST_SESSION_EXPIRED, thread = item.threadId)
                        leaveExpiredSession()
                    } else {
                        trackError(AssistantErrorType.Feedback, result.failure.analyticsMessage, thread = item.threadId)
                    }
                }
            }
        }
    }

    /**
     * Questions of the current thread, including loaded ones; at least one once it has answers.
     * Messages above a session notice belong to the replaced thread.
     */
    private fun userMessageCount(): Int {
        val items = dialogState.items.takeLastWhile { it !is AssistantChatItem.Notice }
        val count = items.count { it is AssistantChatItem.UserMessage }
        return if (items.isNotEmpty()) count.coerceAtLeast(1) else count
    }

    /**
     * Moves the dialog to a new thread after its guest session expired outside of a question.
     * A question being sent or a history being loaded handles the expiry itself.
     */
    private fun leaveExpiredSession() {
        if (dialogState.isSending || dialogState.isLoadingHistory) return
        rootThreadId = null
        val newThreadId = UUID.randomUUID().toString()
        if (dialogState.items.isEmpty()) threadId = newThreadId else continueInNewThread(newThreadId)
    }

    private fun updateFeedback(
        itemId: String,
        update: (AssistantChatItem.FeedbackItem) -> AssistantChatItem.FeedbackItem,
    ) {
        dialogState = dialogState.copy(
            items = dialogState.items.map {
                if (it is AssistantChatItem.FeedbackItem && it.id == itemId) update(it) else it
            },
        )
    }

    /**
     * Restores the dialog found during preparation on the first opening. The loading state is
     * set synchronously so that the start screen is not shown before the history.
     */
    private fun resumeIfNeeded() {
        if (resumeChecked) return
        val resume = settings?.resume?.takeIf { it.enabled } ?: return
        val prepared = config ?: return
        if (dialogState.items.isNotEmpty() || dialogState.isSending) return
        resumeChecked = true

        val binding = prepared.resumeBinding ?: return
        threadId = binding.threadId
        loadHistory(ownerOf(prepared.context), prepared.context, binding.threadId, resume.messageLimit)
    }

    /** Whether the dialogs list can be opened: it is enabled and the chat uses guest access. */
    val canOpenDialogs: Boolean
        get() = settings?.dialogsListEnabled == true &&
            (dialogContext ?: config?.context)?.access == AssistantAccess.Guest

    /** Whether the chat shows a dialog with [threadId]: its messages, their loading or its load error. */
    private val hasDialog: Boolean
        get() = dialogState.items.isNotEmpty() || dialogState.isLoadingHistory || historyRetry != null

    fun openDialogs() {
        if (!canOpenDialogs) return
        val context = dialogContext ?: config?.context ?: return
        dialogsList.open(ownerOf(context), activeThreadId = threadId.takeIf { hasDialog })
        track(AssistantLifecycleEvent.DialogsOpened)
    }

    /**
     * Closes the list. Leaving it under a dialog opened from it returns to the chat the list was
     * first opened from, or to a new chat if that one had no messages.
     */
    fun closeDialogs() {
        dialogsList.close()
        if (listDialog == null) return

        val root = rootThreadId
        rootThreadId = null
        if (root == threadId && hasDialog) {
            listDialog = null
            return
        }

        val context = config?.context ?: dialogContext
        clearDialog()
        resumeChecked = true
        if (root != null && context != null) showThread(context, root)
    }

    /** Returns from a dialog opened from the list to the list as it was left; the dialog stays current. */
    fun backToDialogs() {
        val context = dialogContext ?: config?.context
        if (context == null || !canOpenDialogs) {
            listDialog = null
            return
        }
        dialogsList.reopen(ownerOf(context), activeThreadId = threadId)
        track(AssistantLifecycleEvent.DialogsOpened)
    }

    /**
     * Shows the selected dialog as opened from the list; with quick selections the last one wins.
     * The shown dialog is kept as is, another one replaces it. The chat the list was first opened
     * from is remembered for [closeDialogs].
     */
    fun selectDialog(dialog: ShoppingDialog) {
        val context = config?.context ?: dialogContext ?: return
        track(AssistantLifecycleEvent.DialogSelected, thread = dialog.threadId)
        val root = if (listDialog == null) threadId.takeIf { hasDialog } else rootThreadId
        val isShown = dialog.threadId == threadId && hasDialog
        dialogsList.hide()
        if (!isShown) clearDialog()
        rootThreadId = root
        listDialog = dialog
        if (!isShown) showThread(context, dialog.threadId)
    }

    /** Shows [thread] in the cleared dialog; once loaded, it becomes the dialog to resume. */
    private fun showThread(context: AssistantDialogContext, thread: String) {
        resumeChecked = true
        threadId = thread
        val limit = (settings?.resume ?: AssistantResume()).messageLimit
        loadHistory(ownerOf(context), context, thread, limit, rememberThread = true)
    }

    /**
     * Loads [historyThreadId] into the empty dialog; a failure is shown with a retry.
     * With [rememberThread] an available thread becomes the dialog to resume.
     */
    private fun loadHistory(
        owner: AssistantAccessOwner,
        context: AssistantDialogContext,
        historyThreadId: String,
        limit: Int,
        rememberThread: Boolean = false,
    ) {
        dialogState = dialogState.copy(isLoadingHistory = true, errorText = null)
        historyJob = scope.launch {
            applyHistoryResult(owner, context, historyThreadId, limit, rememberThread)
        }
    }

    private suspend fun applyHistoryResult(
        owner: AssistantAccessOwner,
        context: AssistantDialogContext,
        historyThreadId: String,
        limit: Int,
        rememberThread: Boolean,
    ) {
        val loadEpoch = epoch
        val result = resumer.load(owner, historyThreadId, limit)
        if (loadEpoch != epoch) return

        when (result) {
            is HistoryLoadResult.Loaded -> {
                applyHistory(result.history, context)
                if (rememberThread) saveResumeBinding(owner)
            }
            HistoryLoadResult.Empty -> {
                dialogState = dialogState.copy(isLoadingHistory = false)
                if (rememberThread) saveResumeBinding(owner)
            }
            is HistoryLoadResult.NotFound -> {
                if (result.sessionExpired) {
                    trackError(AssistantErrorType.GuestSessionExpired, GUEST_SESSION_EXPIRED, thread = historyThreadId)
                }
                threadId = UUID.randomUUID().toString()
                listDialog = null
                rootThreadId = null
                dialogState = dialogState.copy(isLoadingHistory = false)
            }
            is HistoryLoadResult.Failed -> {
                trackError(AssistantErrorType.History, result.failure.analyticsMessage, thread = historyThreadId)
                historyRetry = { loadHistory(owner, context, historyThreadId, limit, rememberThread) }
                dialogState = dialogState.copy(
                    isLoadingHistory = false,
                    errorText = HISTORY_ERROR,
                    isErrorRetryable = true,
                )
            }
        }
    }

    /** Shows loaded messages as the current dialog with the suggests of the last answer. */
    private fun applyHistory(history: ShoppingHistory, context: AssistantDialogContext) {
        val items = mutableListOf<AssistantChatItem>()
        var suggests = emptyList<String>()
        var lastAnswer: ShownAnswer? = null

        history.items.forEachIndexed { index, item ->
            when (item) {
                is ShoppingHistoryItem.Question -> items += AssistantChatItem.UserMessage(
                    id = "history-$epoch-$index",
                    text = item.text,
                )

                is ShoppingHistoryItem.Answer -> {
                    val answerTurn = ++turn
                    val answerItems = item.response.contents.toChatItems(
                        refEpoch = epoch,
                        turn = answerTurn,
                        format = item.response.messageFormat,
                        answerId = item.response.answerId,
                    )
                    val reaction = AssistantReaction.from(item.reaction)
                    items += withFeedback(answerItems, item.response, answerTurn, reaction)
                    suggests = item.response.suggests
                    lastAnswer = registerAnswer(answerItems, item.response.answerId, null, answerTurn)
                }
            }
        }

        if (items.isEmpty()) {
            Logger.i(TAG, "History has nothing to render")
            dialogState = dialogState.copy(isLoadingHistory = false)
            return
        }

        dialogContext = context
        suggestsAnswer = lastAnswer
        dialogState = dialogState.copy(
            items = items,
            suggests = suggests,
            isLoadingHistory = false,
        )
    }

    /** Remembers the current thread as the dialog to resume, if resuming is enabled. */
    private fun saveResumeBinding(owner: AssistantAccessOwner) {
        if (settings?.resume?.enabled != true) return
        val boundThreadId = threadId
        scope.launch { resumer.save(owner, boundThreadId) }
    }

    private fun ownerOf(context: AssistantDialogContext) = AssistantAccessOwner(
        section = section,
        uid = context.uid,
        access = context.access,
    )

    private fun wireName(trafficType: AssistantTrafficType): String = when (trafficType) {
        AssistantTrafficType.Real -> "real"
        AssistantTrafficType.Test -> "test"
    }

    private fun List<ShoppingContent>.toChatItems(
        refEpoch: Long,
        turn: Long,
        format: AssistantMessageFormat,
        answerId: String?,
    ): List<AssistantChatItem> {
        val items = mapIndexedNotNull { index, content ->
            when (content) {
                is ShoppingContent.Message -> AssistantChatItem.AssistantMessage(
                    id = "message-$turn-$index",
                    blocks = AssistantMarkdown.parse(content.value, format),
                )

                is ShoppingContent.Products -> {
                    val blockId = content.shelfId
                        ?.takeIf { it.isNotBlank() && usedBlockIds.add(it) }
                        ?: "block-$turn-$index"

                    AssistantChatItem.ProductBlockItem(
                        id = blockId,
                        block = AssistantProductBlock(
                            blockId = blockId,
                            title = content.title,
                            products = content.products.toAssistantProducts(refEpoch, blockId),
                        ),
                    )
                }

                is ShoppingContent.Button -> toButtonItem(content, "button-$turn-$index", answerId)
            }
        }
        return withCopyText(items)
    }

    /** Puts the text of the whole answer on its last text block. */
    private fun withCopyText(items: List<AssistantChatItem>): List<AssistantChatItem> {
        val messages = items.filterIsInstance<AssistantChatItem.AssistantMessage>()
        val copyText = messages
            .map { AssistantMarkdown.plainText(it.blocks) }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        if (copyText.isEmpty()) return items

        val last = messages.last()
        return items.map { if (it === last) last.copy(copyText = copyText) else it }
    }

    /** Builds a button the app can handle; unknown actions, invalid URLs and unhandled buttons are skipped. */
    private fun toButtonItem(
        content: ShoppingContent.Button,
        id: String,
        answerId: String?,
    ): AssistantChatItem.ButtonItem? {
        val label = content.value?.takeIf { it.isNotBlank() }
        val resolved: Pair<AssistantAction, String>? = when (content.action) {
            ACTION_FOLLOW_URL -> {
                val url = content.url?.trim()?.takeIf { isAbsoluteHttpUrl(it) }
                if (url == null || label == null) null else AssistantAction.FollowUrl(url) to label
            }
            ACTION_OPEN_SUPPORT_CHAT ->
                AssistantAction.OpenSupportChat(content.payload) to (label ?: SUPPORT_BUTTON_LABEL)
            else -> null
        }
        if (resolved == null) {
            Logger.i(TAG, "Button ${content.action} is not supported")
            return null
        }
        val (action, buttonLabel) = resolved

        val handler = actionHandler
        if (handler == null || !canHandle(handler, action)) {
            Logger.i(TAG, "No handler for button ${content.action}")
            return null
        }

        buttonActions[id] = AnswerButton(action, answerId)
        return AssistantChatItem.ButtonItem(id = id, label = buttonLabel)
    }

    private fun List<ShoppingProduct>.toAssistantProducts(
        refEpoch: Long,
        blockId: String,
    ): List<AssistantProduct> {
        return mapIndexed { index, product ->
            val itemId = "$blockId:$index"
            val ref = AssistantProductRef(epoch = refEpoch, itemId = itemId)

            val assistantProduct = AssistantProduct(
                itemId = itemId,
                ref = ref,
                name = product.name,
                sku = product.sku,
                url = product.url,
                imageUrl = product.imageUrl,
                price = product.price,
                brand = product.brand,
                features = product.features,
                categoryId = product.categoryId,
                isStm = product.isStm,
            )

            assistantProduct.copy(canOpen = canOpen(assistantProduct)).also {
                trackedProducts[itemId] = TrackedProduct(it, product.events)
            }
        }
    }

    /**
     * Validates a product action and tracks it if accepted. The caller is
     * responsible for closing the chat and invoking the handler.
     */
    fun planProductAction(
        ref: AssistantProductRef,
        action: AssistantProductAction,
    ): AssistantActionPlan {
        if (ref.epoch != epoch) {
            Logger.i(TAG, "Product ref from epoch ${ref.epoch} is stale")
            return AssistantActionPlan(AssistantInteractionResult.StaleReference)
        }

        val tracked = trackedProducts[ref.itemId]
        if (tracked == null) {
            Logger.i(TAG, "Unknown product ref ${ref.itemId}")
            return AssistantActionPlan(AssistantInteractionResult.StaleReference)
        }

        if (action == AssistantProductAction.VisibleImpression) {
            if (!reportedImpressions.add("${ref.epoch}:${ref.itemId}")) {
                Logger.d(TAG, "Product ${ref.itemId} is already seen in this chat")
                return AssistantActionPlan(AssistantInteractionResult.Duplicate)
            }

            Logger.d(TAG, "Product ${ref.itemId} became visible")
            eventService.track(tracked.events, EVENT_VISIBLE_IMPRESSION)
            return AssistantActionPlan(AssistantInteractionResult.Accepted)
        }

        pendingTap?.let { pending ->
            Logger.d(TAG, "Transition to $pending is already started")
            return AssistantActionPlan(AssistantInteractionResult.Duplicate)
        }

        val assistantAction = AssistantAction.OpenProduct(tracked.product)

        val handler = actionHandler
        if (handler == null || !canHandle(handler, assistantAction)) {
            Logger.i(TAG, "No handler for $action on ${ref.itemId}")
            return AssistantActionPlan(AssistantInteractionResult.NotActionable)
        }

        Logger.d(TAG, "Product ${ref.itemId} is tapped")
        pendingTap = ref.itemId
        eventService.track(tracked.events, EVENT_CLICK)

        return AssistantActionPlan(
            result = AssistantInteractionResult.Accepted,
            action = assistantAction,
            closeChat = true,
        )
    }

    /**
     * Validates a tap on an answer button. An accepted tap closes the chat
     * before the handler is invoked; repeated taps are ignored.
     */
    fun planButtonAction(itemId: String): AssistantActionPlan {
        val button = buttonActions[itemId]
        if (button == null) {
            Logger.i(TAG, "Unknown button $itemId")
            return AssistantActionPlan(AssistantInteractionResult.StaleReference)
        }
        val action = button.action

        pendingTap?.let { pending ->
            Logger.d(TAG, "Transition to $pending is already started")
            return AssistantActionPlan(AssistantInteractionResult.Duplicate)
        }

        val handler = actionHandler
        if (handler == null || !canHandle(handler, action)) {
            Logger.i(TAG, "No handler for button $itemId")
            return AssistantActionPlan(AssistantInteractionResult.NotActionable)
        }

        pendingTap = itemId
        trackButtonClick(button)
        return AssistantActionPlan(
            result = AssistantInteractionResult.Accepted,
            action = action,
            closeChat = true,
        )
    }

    private fun trackButtonClick(button: AnswerButton) {
        val extra = buildMap<String, String> {
            button.answerId?.let { put(AssistantEventProps.MESSAGE_ID, it) }
            (button.action as? AssistantAction.FollowUrl)?.let { put(AssistantEventProps.URL, it.url) }
        }
        val event = when (button.action) {
            is AssistantAction.FollowUrl -> AssistantLifecycleEvent.FollowUrlButtonClicked
            is AssistantAction.OpenSupportChat -> AssistantLifecycleEvent.SupportChatButtonClicked
            else -> return
        }
        track(event, extra)
    }

    private fun canOpen(product: AssistantProduct): Boolean {
        val hasTarget = !product.sku.isNullOrBlank() || isHttpUrl(product.url)
        if (!hasTarget) return false

        val handler = actionHandler ?: return false
        return canHandle(handler, AssistantAction.OpenProduct(product))
    }

    /** Asks the app handler whether it supports [action]; handler exceptions are logged and treated as false. */
    private fun canHandle(handler: AssistantActionHandler, action: AssistantAction): Boolean {
        return try {
            handler.canHandle(action)
        } catch (e: Exception) {
            Logger.e(TAG, "Assistant action handler failed: ${e.message}", e)
            false
        }
    }

    private fun isHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return url.startsWith("http://") || url.startsWith("https://")
    }

    private fun isAbsoluteHttpUrl(url: String): Boolean {
        if (!isHttpUrl(url) || url.any { it.isWhitespace() }) return false
        val host = url.substringAfter("://").takeWhile { it !in "/?#" }
        return host.isNotEmpty() && host[0].isLetterOrDigit()
    }

    suspend fun prepare(
        assistantSelector: String,
        pageContext: PageContext,
        timeoutMillis: Long,
        options: Options,
        contentSettings: ContentSettings,
        identity: SessionManager.Request,
        destination: EventDestination,
    ): AssistantPrepareResult {
        val access = settings?.access
            ?: return invalidConfiguration("Assistant access mode is not set")
        if (assistantSelector.isBlank()) {
            return invalidConfiguration("assistantSelector is blank")
        }
        if (timeoutMillis <= 0) {
            return invalidConfiguration("timeoutMillis must be positive")
        }
        if (productBlockBuilder == null || actionHandler == null) {
            return invalidConfiguration("Product block builder or action handler is not registered")
        }

        val myGeneration = generation.incrementAndGet()
        val myResets = resets.get()
        val startedAt = System.nanoTime()
        config = null
        startScreenError = null
        isPreparing = true

        // Staleness check and result must run together on the main thread, where reset() also runs.
        suspend fun finish(result: () -> AssistantPrepareResult): AssistantPrepareResult =
            withContext(Dispatchers.Main) {
                outdated(myGeneration, myResets) ?: result().also {
                    reportPrepareFailure(it)
                }
            }

        try {
            val outcome = try {
                withTimeoutOrNull(timeoutMillis) {
                    ChooseOutcome(
                        repository.chooseBySelectorWithDetails(
                            selector = assistantSelector,
                            options = options,
                            contentSettings = contentSettings,
                            identity = identity,
                            pageContext = pageContext,
                        )?.data
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e(TAG, "prepareAssistant failed: ${e.javaClass.simpleName}")
                return finish {
                    AssistantPrepareResult.Failure(
                        AssistantError(AssistantErrorCode.Network, e.message)
                    )
                }
            }

            outdated(myGeneration, myResets)?.let { return it }

            if (outcome == null) {
                return finish { timedOut() }
            }

            val response = outcome.response
            if (response == null) {
                return finish {
                    AssistantPrepareResult.Failure(
                        AssistantError(
                            AssistantErrorCode.Network,
                            "No response for $assistantSelector"
                        )
                    )
                }
            }

            val variations = response.data.asSequence().flatMap { it.payload.asSequence() }

            val rawConfigs = variations
                .flatMap { it.contents.asSequence() }
                .mapNotNull { it.custom?.json }
                .toList()

            if (rawConfigs.isEmpty()) {
                return finish {
                    AssistantPrepareResult.Unavailable(
                        AssistantUnavailableReason.NoMatchingConfiguration
                    )
                }
            }

            if (rawConfigs.distinct().size > 1) {
                return finish {
                    invalidConfiguration("Several different configurations for $assistantSelector")
                }
            }

            val json = try {
                JSONObject(rawConfigs.first())
            } catch (e: Throwable) {
                return finish {
                    invalidConfiguration("Malformed assistant custom.json: ${e.message}")
                }
            }

            if (!json.has("enabled")) {
                return finish {
                    invalidConfiguration("Assistant configuration has no enabled flag")
                }
            }

            if (!json.optBoolean("enabled", false)) {
                return finish {
                    AssistantPrepareResult.Unavailable(AssistantUnavailableReason.Disabled)
                }
            }

            val uid = response.user?.uid?.takeIf { it.isNotBlank() }
                ?: repository.userForRequest(identity.customUser).uid?.takeIf { it.isNotBlank() }
            if (uid == null) {
                return finish {
                    AssistantPrepareResult.Failure(
                        AssistantError(
                            AssistantErrorCode.InvalidResponse,
                            "No user uid for $assistantSelector",
                        )
                    )
                }
            }

            val remainingMillis = timeoutMillis - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            val owner = AssistantAccessOwner(section = section, uid = uid, access = access)
            val token = if (remainingMillis > 0) {
                withTimeoutOrNull(remainingMillis) { accessManager.token(owner) }
            } else {
                null
            }

            outdated(myGeneration, myResets)?.let { return it }

            when (token) {
                null -> return finish { timedOut() }
                is AssistantApiResult.Failure -> return finish {
                    AssistantPrepareResult.Failure(token.failure.toError("No Shopping API token"))
                }
                is AssistantApiResult.Success -> Unit
            }

            val resumeBinding = settings?.resume
                ?.takeIf { it.enabled }
                ?.let { resumer.binding(owner, it.ttlMillis) }

            val suggests = json.optJSONArray("suggests")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optString(index).takeIf { it.isNotBlank() }
                }
            }.orEmpty()

            val campaignId = variations
                .firstOrNull { variation -> variation.contents.any { it.custom?.json != null } }
                ?.campaignId

            val prepared = AssistantConfig(
                startScreen = AssistantStartScreen(
                    title = json.optString("title").takeIf { it.isNotBlank() } ?: DEFAULT_TITLE,
                    subtitle = json.optString("subtitle"),
                    suggests = suggests,
                ),
                context = AssistantDialogContext(
                    uid = uid,
                    pageContext = pageContext,
                    campaignId = campaignId,
                    identity = identity,
                    access = access,
                    options = options,
                    destination = destination,
                ),
                resumeBinding = resumeBinding,
            )

            return finish {
                config = prepared
                isPreparing = false
                if (isPresented) resumeIfNeeded()
                AssistantPrepareResult.Ready
            }
        } finally {
            if (myGeneration == generation.get()) {
                isPreparing = false
            }
        }
    }

    /** Shows the preparation error on the start screen; the result is reported to the app, not to analytics. */
    private fun reportPrepareFailure(result: AssistantPrepareResult) {
        if (result is AssistantPrepareResult.Failure) startScreenError = PREPARE_ERROR
    }

    /** Returns Cancelled after a reset, Superseded after a newer preparation, or null if still current. */
    private fun outdated(myGeneration: Long, myResets: Long): AssistantPrepareResult? = when {
        resets.get() != myResets -> AssistantPrepareResult.Cancelled
        generation.get() != myGeneration -> AssistantPrepareResult.Superseded
        else -> null
    }

    private class ChooseOutcome(val response: ContentResponse?)

    private fun timedOut(): AssistantPrepareResult = AssistantPrepareResult.Failure(
        AssistantError(AssistantErrorCode.Timeout, "Preparation timed out")
    )

    private fun invalidConfiguration(message: String): AssistantPrepareResult {
        Logger.i(TAG, message)
        return AssistantPrepareResult.Failure(
            AssistantError(AssistantErrorCode.InvalidConfiguration, message)
        )
    }
}
