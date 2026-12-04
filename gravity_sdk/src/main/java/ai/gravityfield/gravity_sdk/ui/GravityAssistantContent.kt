package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.assistant.AssistantChatItem
import ai.gravityfield.gravity_sdk.assistant.AssistantDialogState
import ai.gravityfield.gravity_sdk.assistant.AssistantDialogsList
import ai.gravityfield.gravity_sdk.assistant.AssistantMessageSource
import ai.gravityfield.gravity_sdk.assistant.AssistantStartScreen
import ai.gravityfield.gravity_sdk.assistant.AssistantSuggestion
import ai.gravityfield.gravity_sdk.assistant.FeedbackStatus
import ai.gravityfield.gravity_sdk.models.assistant.AssistantImage
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductBlockBuilder
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductLayout
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingDialog
import ai.gravityfield.gravity_sdk.network.AssistantReaction
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

internal val TitleColor = Color(0xFF101828)
internal val SubtitleColor = Color(0xFF667085)
internal val SuggestBackground = Color(0xFFF2F4F7)
private val SuggestTextColor = Color(0xFF344054)
private val AvatarColor = Color(0xFFFF8A00)
internal val UserBubbleColor = Color(0xFF7F56D9)
private val AssistantBubbleColor = Color(0xFFF2F4F7)
internal val LoaderColor = Color(0xFFFE7316)
internal val ErrorColor = Color(0xFFB42318)
private val ErrorBubbleColor = Color(0xFFFEE4E2)
private val RetryIconColor = Color(0xFFF04438)
internal val DividerColor = Color(0xFFEAECF0)

internal val ContentPadding = 16.dp
private val ItemSpacing = 12.dp

/** Extra bottom scroll space so the last message does not stick to the system bar. */
private val BottomScrollExtra = 16.dp
private val WelcomeAvatarSize = 88.dp
private val MessageAvatarSize = 28.dp

/** Offset of assistant content from the chat edge: the avatar and the gap after it. */
private val MessageIndent = MessageAvatarSize + 8.dp

private const val CopiedLabelMillis = 2_000L

private val FeedbackButtonSize = 48.dp
private val FeedbackIconSize = 27.dp

/** Pulls the rating row closer to the answer than the regular item spacing. */
private val FeedbackRowLift = 11.dp

/** Fallback loader height used until the chat suggests have been measured. */
private val LoaderMinHeight = 40.dp

private const val InputMaxLines = 4

private const val INPUT_STATE_KEY = "input"

/** Image of the assistant set by the app; the built-in avatar if null. */
private val LocalAssistantImage = staticCompositionLocalOf<AssistantImage?> { null }

/**
 * Keyboard padding matching the window mode GravitySDK sets during the chat:
 * applied on API 30+, where the window is not resized; on older APIs the system
 * resizes the window itself.
 */
private fun Modifier.assistantImePadding(): Modifier =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) imePadding() else this

/**
 * Assistant screen: the start screen before the first message and the chat after it.
 * Product blocks are rendered by the app via [AssistantProductBlockBuilder].
 *
 * [startScreen] comes from the last successful preparation and is `null` until one succeeds;
 * while [isPreparing] it is replaced by a loader. An already started chat is shown regardless.
 */
@Composable
internal fun GravityAssistantContent(
    startScreen: AssistantStartScreen?,
    isPreparing: Boolean,
    startScreenError: String?,
    image: AssistantImage?,
    state: AssistantDialogState,
    productBlockBuilder: AssistantProductBlockBuilder?,
    copyEnabled: Boolean,
    onSuggestClick: (AssistantSuggestion) -> Unit,
    onSuggestShown: (AssistantSuggestion) -> Unit,
    onAnswerItemShown: (String) -> Unit,
    onSendMessage: (String) -> Unit,
    onButtonClick: (String) -> Unit,
    onFeedback: (String, AssistantReaction) -> Unit,
    onRetry: () -> Unit,
    onRetryPrepare: () -> Unit,
    onNewChat: () -> Unit,
    showDialogsButton: Boolean,
    dialogsList: AssistantDialogsList,
    listDialog: ShoppingDialog?,
    onOpenDialogs: () -> Unit,
    onCloseDialogs: () -> Unit,
    onSelectDialog: (ShoppingDialog) -> Unit,
    onBackToDialogs: () -> Unit,
    onClose: () -> Unit,
) {
    // Keeps the chat scroll position and draft while the dialogs list is shown.
    val chatState = rememberSaveableStateHolder()

    CompositionLocalProvider(LocalAssistantImage provides image) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.White,
        ) { innerPadding ->
            if (dialogsList.isOpen) {
                AssistantDialogsScreen(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    dialogsList = dialogsList,
                    onSelect = onSelectDialog,
                    onBack = onCloseDialogs,
                    onClose = onClose,
                )
            } else {
                AssistantChat(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .assistantImePadding(),
                    chatState = chatState,
                    startScreen = startScreen,
                    isPreparing = isPreparing,
                    startScreenError = startScreenError,
                    state = state,
                    productBlockBuilder = productBlockBuilder,
                    copyEnabled = copyEnabled,
                    onSuggestClick = onSuggestClick,
                    onSuggestShown = onSuggestShown,
                    onAnswerItemShown = onAnswerItemShown,
                    onSendMessage = onSendMessage,
                    onButtonClick = onButtonClick,
                    onFeedback = onFeedback,
                    onRetry = onRetry,
                    onRetryPrepare = onRetryPrepare,
                    onNewChat = onNewChat,
                    showDialogsButton = showDialogsButton,
                    listDialog = listDialog,
                    onOpenDialogs = onOpenDialogs,
                    onBackToDialogs = onBackToDialogs,
                    onClose = onClose,
                )
            }
        }
    }
}

/**
 * Chat screen: header, start screen or dialog, and the input. A dialog opened from the
 * list ([listDialog]) shows its title with the way back instead of the chat actions.
 */
@Composable
private fun AssistantChat(
    modifier: Modifier,
    chatState: SaveableStateHolder,
    startScreen: AssistantStartScreen?,
    isPreparing: Boolean,
    startScreenError: String?,
    state: AssistantDialogState,
    productBlockBuilder: AssistantProductBlockBuilder?,
    copyEnabled: Boolean,
    onSuggestClick: (AssistantSuggestion) -> Unit,
    onSuggestShown: (AssistantSuggestion) -> Unit,
    onAnswerItemShown: (String) -> Unit,
    onSendMessage: (String) -> Unit,
    onButtonClick: (String) -> Unit,
    onFeedback: (String, AssistantReaction) -> Unit,
    onRetry: () -> Unit,
    onRetryPrepare: () -> Unit,
    onNewChat: () -> Unit,
    showDialogsButton: Boolean,
    listDialog: ShoppingDialog?,
    onOpenDialogs: () -> Unit,
    onBackToDialogs: () -> Unit,
    onClose: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val backToDialogs = {
        focusManager.clearFocus()
        onBackToDialogs()
    }
    BackHandler(enabled = listDialog != null, onBack = backToDialogs)

    Column(modifier = modifier) {
        if (listDialog != null) {
            BackHeader(
                title = listDialog.title ?: DIALOG_UNTITLED,
                onBack = backToDialogs,
                onClose = onClose,
            )
        } else {
            AssistantHeader(
                showNewChat = (state.items.isNotEmpty() || state.errorText != null) && startScreen != null,
                showDialogs = showDialogsButton,
                onNewChat = onNewChat,
                onOpenDialogs = {
                    focusManager.clearFocus()
                    onOpenDialogs()
                },
                onClose = onClose,
            )
        }

        AssistantDivider()

        val bodyModifier = Modifier.weight(1f)
        chatState.SaveableStateProvider(key = state.key) {
            if (state.items.isEmpty() && state.errorText == null) {
                AssistantWelcome(
                    modifier = bodyModifier,
                    startScreen = startScreen,
                    isPreparing = isPreparing || state.isLoadingHistory,
                    errorText = startScreenError,
                    onRetry = onRetryPrepare,
                    onSuggestClick = onSuggestClick,
                    onSuggestShown = onSuggestShown,
                )
            } else {
                AssistantDialog(
                    modifier = bodyModifier,
                    state = state,
                    productBlockBuilder = productBlockBuilder,
                    copyEnabled = copyEnabled,
                    onSuggestClick = onSuggestClick,
                    onSuggestShown = onSuggestShown,
                    onAnswerItemShown = onAnswerItemShown,
                    onButtonClick = onButtonClick,
                    onFeedback = onFeedback,
                    onRetry = onRetry,
                )
            }
        }

        AssistantDivider()

        chatState.SaveableStateProvider(key = INPUT_STATE_KEY) {
            AssistantInput(
                enabled = !state.isSending &&
                    !state.isLoadingHistory &&
                    state.errorText == null &&
                    (state.items.isNotEmpty() || (startScreen != null && !isPreparing)),
                onSend = onSendMessage,
            )
        }
    }
}

@Composable
internal fun AssistantDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(DividerColor),
    )
}

@Composable
private fun AssistantHeader(
    showNewChat: Boolean,
    showDialogs: Boolean,
    onNewChat: () -> Unit,
    onOpenDialogs: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showNewChat) {
            IconButton(onClick = onNewChat) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = "New chat",
                    tint = TitleColor,
                )
            }
        }

        if (showDialogs) {
            IconButton(onClick = onOpenDialogs) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.List,
                    contentDescription = "Dialogs",
                    tint = TitleColor,
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        IconButton(onClick = onClose) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Close",
                tint = TitleColor,
            )
        }
    }
}

/** Header of a nested screen: back, the screen title and close. */
@Composable
internal fun BackHeader(title: String, onBack: () -> Unit, onClose: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = TitleColor,
            )
        }

        Text(
            modifier = Modifier.weight(1f),
            text = title,
            color = TitleColor,
            fontSize = 17.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        IconButton(onClick = onClose) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Close",
                tint = TitleColor,
            )
        }
    }
}

@Composable
private fun AssistantWelcome(
    modifier: Modifier,
    startScreen: AssistantStartScreen?,
    isPreparing: Boolean,
    errorText: String?,
    onRetry: () -> Unit,
    onSuggestClick: (AssistantSuggestion) -> Unit,
    onSuggestShown: (AssistantSuggestion) -> Unit,
) {
    if (isPreparing) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = LoaderColor)
        }
        return
    }

    if (startScreen == null) {
        if (errorText != null) {
            Box(
                modifier = modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                ErrorRow(
                    text = errorText,
                    onRetry = onRetry,
                    horizontalArrangement = Arrangement.Center,
                )
            }
            return
        }

        Spacer(modifier = modifier)
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        WelcomeImage()

        if (startScreen.title.isNotBlank()) {
            Text(
                modifier = Modifier.padding(top = 24.dp),
                text = startScreen.title,
                color = TitleColor,
                fontSize = 22.sp,
                textAlign = TextAlign.Center,
            )
        }

        if (startScreen.subtitle.isNotBlank()) {
            Text(
                modifier = Modifier.padding(top = 8.dp),
                text = startScreen.subtitle,
                color = SubtitleColor,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
            )
        }

        if (startScreen.suggests.isNotEmpty()) {
            AssistantSuggests(
                modifier = Modifier.padding(top = 24.dp),
                suggests = startScreen.suggests,
                source = AssistantMessageSource.QuickQuestion,
                origin = null,
                centered = true,
                onSuggestClick = onSuggestClick,
                onSuggestShown = onSuggestShown,
            )
        }
    }
}

@Composable
private fun AssistantDialog(
    modifier: Modifier,
    state: AssistantDialogState,
    productBlockBuilder: AssistantProductBlockBuilder?,
    copyEnabled: Boolean,
    onSuggestClick: (AssistantSuggestion) -> Unit,
    onSuggestShown: (AssistantSuggestion) -> Unit,
    onAnswerItemShown: (String) -> Unit,
    onButtonClick: (String) -> Unit,
    onFeedback: (String, AssistantReaction) -> Unit,
    onRetry: () -> Unit,
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = state.items.lastIndex.coerceAtLeast(0),
    )
    val density = LocalDensity.current
    var isRestored by remember { mutableStateOf(false) }
    // Kept outside LazyColumn: the heights must outlive the items they measure.
    var suggestsHeight by remember { mutableStateOf(0.dp) }
    var lastQuestionHeight by remember { mutableStateOf(0.dp) }
    val lastQuestionIndex = state.items.indexOfLast { it is AssistantChatItem.UserMessage }

    LaunchedEffect(lastQuestionIndex, state.isSending) {
        if (!isRestored) {
            isRestored = true
            return@LaunchedEffect
        }

        if (lastQuestionIndex >= 0) {
            val offset = with(density) { (ContentPadding - ItemSpacing).roundToPx() }
            listState.animateScrollToItem(lastQuestionIndex, offset)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(
            top = ContentPadding,
            bottom = ContentPadding + BottomScrollExtra,
        ),
        verticalArrangement = Arrangement.spacedBy(ItemSpacing),
    ) {
        itemsIndexed(items = state.items, key = { _, item -> item.id }) { index, item ->
            when (item) {
                is AssistantChatItem.UserMessage -> MessageBubble(
                    modifier = if (index == lastQuestionIndex) {
                        Modifier.onSizeChanged { size ->
                            lastQuestionHeight = with(density) { size.height.toDp() }
                        }
                    } else {
                        Modifier
                    },
                    text = item.text,
                    alignment = Alignment.CenterEnd,
                    backgroundColor = UserBubbleColor,
                    textColor = Color.White,
                )

                is AssistantChatItem.AssistantMessage -> AnswerPart(item.id, onAnswerItemShown) {
                    AssistantMessageRow(
                        item = item,
                        copyEnabled = copyEnabled,
                    )
                }

                is AssistantChatItem.ProductBlockItem -> AnswerPart(item.id, onAnswerItemShown) {
                    ProductBlock(
                        item = item,
                        productBlockBuilder = productBlockBuilder,
                    )
                }

                is AssistantChatItem.ButtonItem -> AnswerPart(item.id, onAnswerItemShown) {
                    AnswerButton(
                        label = item.label,
                        onClick = { onButtonClick(item.id) },
                    )
                }

                is AssistantChatItem.FeedbackItem -> FeedbackRow(
                    item = item,
                    onFeedback = { reaction -> onFeedback(item.id, reaction) },
                )

                is AssistantChatItem.Notice -> Text(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ContentPadding),
                    text = item.text,
                    color = SubtitleColor,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (state.isSending) {
            item(key = "sending") {
                val loaderHeight = (suggestsHeight - lastQuestionHeight - ItemSpacing)
                    .coerceAtLeast(LoaderMinHeight)

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(loaderHeight)
                        .padding(horizontal = ContentPadding),
                    contentAlignment = Alignment.TopStart,
                ) {
                    Row(
                        modifier = Modifier.height(LoaderMinHeight),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = LoaderColor,
                            strokeWidth = 2.dp,
                        )

                        Spacer(modifier = Modifier.width(ItemSpacing))

                        Text(
                            text = "Изучаю вопрос...",
                            color = SubtitleColor,
                            fontSize = 15.sp,
                        )
                    }
                }
            }
        }

        val error = state.errorText
        if (error != null && !state.isSending) {
            item(key = "error") {
                ErrorRow(text = error, onRetry = onRetry.takeIf { state.isErrorRetryable })
            }
        }

        if (state.suggests.isNotEmpty() && !state.isSending) {
            item(key = "suggests") {
                AssistantSuggests(
                    modifier = Modifier
                        .padding(horizontal = ContentPadding)
                        .onSizeChanged { size ->
                            suggestsHeight = with(density) { size.height.toDp() }
                        },
                    suggests = state.suggests,
                    source = AssistantMessageSource.QuickReply,
                    origin = state.items.lastOrNull()?.id,
                    centered = false,
                    onSuggestClick = onSuggestClick,
                    onSuggestShown = onSuggestShown,
                )
            }
        }
    }
}

/** Part of an answer; reports [itemId] once it is on screen. */
@Composable
private fun AnswerPart(
    itemId: String,
    onShown: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    Box(modifier = Modifier.onShown(itemId) { onShown(itemId) }) {
        content()
    }
}

/** Product block spanning the full chat width; horizontal padding is up to the app's builder. */
@Composable
private fun ProductBlock(
    item: AssistantChatItem.ProductBlockItem,
    productBlockBuilder: AssistantProductBlockBuilder?,
) {
    if (productBlockBuilder == null) {
        Text(
            modifier = Modifier.padding(horizontal = ContentPadding),
            text = "Не удалось показать подборку товаров",
            color = ErrorColor,
            fontSize = 14.sp,
        )
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        productBlockBuilder.Build(
            block = item.block,
            layout = AssistantProductLayout(availableWidth = maxWidth),
        )
    }
}

@Composable
private fun AssistantMessageRow(
    item: AssistantChatItem.AssistantMessage,
    copyEnabled: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ContentPadding),
        verticalAlignment = Alignment.Top,
    ) {
        AssistantAvatar(size = MessageAvatarSize)

        Spacer(modifier = Modifier.width(MessageIndent - MessageAvatarSize))

        Column {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = AssistantBubbleColor,
            ) {
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    AssistantRichText(
                        blocks = item.blocks,
                        style = TextStyle(color = TitleColor, fontSize = 15.sp),
                    )
                }
            }

            val copyText = item.copyText
            if (copyEnabled && copyText != null) {
                CopyAction(text = copyText)
            }
        }
    }
}

/** Copies the answer text; the label confirms the copy for a moment. */
@Composable
private fun CopyAction(text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(CopiedLabelMillis)
            copied = false
        }
    }

    Surface(
        modifier = Modifier.padding(top = 4.dp),
        shape = RoundedCornerShape(8.dp),
        color = Color.Transparent,
        onClick = {
            clipboard.setText(AnnotatedString(text))
            copied = true
        },
    ) {
        Text(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            text = if (copied) "Скопировано" else "Копировать",
            color = SubtitleColor,
            fontSize = 13.sp,
        )
    }
}

/** Like and dislike of an answer; both are locked while sending and after saving. */
@Composable
private fun FeedbackRow(
    item: AssistantChatItem.FeedbackItem,
    onFeedback: (AssistantReaction) -> Unit,
) {
    val enabled = item.status == FeedbackStatus.Idle || item.status == FeedbackStatus.Failed

    Row(
        modifier = Modifier
            .liftBy(FeedbackRowLift)
            .fillMaxWidth()
            .padding(start = ContentPadding + MessageIndent, end = ContentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FeedbackButton(
            selected = item.reaction == AssistantReaction.Like,
            enabled = enabled,
            contentDescription = "Нравится",
            onClick = { onFeedback(AssistantReaction.Like) },
        )

        FeedbackButton(
            modifier = Modifier.rotate(180f),
            selected = item.reaction == AssistantReaction.Dislike,
            enabled = enabled,
            contentDescription = "Не нравится",
            onClick = { onFeedback(AssistantReaction.Dislike) },
        )

        if (item.status == FeedbackStatus.Failed) {
            Text(
                modifier = Modifier.padding(start = 8.dp),
                text = "Не удалось отправить оценку",
                color = ErrorColor,
                fontSize = 13.sp,
            )
        }
    }
}

/** Shifts the content up and shortens its slot by [lift], so the items below move up too. */
private fun Modifier.liftBy(lift: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val shift = lift.roundToPx().coerceAtMost(placeable.height)
    layout(placeable.width, placeable.height - shift) {
        placeable.place(0, -shift)
    }
}

@Composable
private fun FeedbackButton(
    selected: Boolean,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.size(FeedbackButtonSize),
        shape = CircleShape,
        color = Color.Transparent,
        enabled = enabled,
        onClick = onClick,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                modifier = Modifier.size(FeedbackIconSize),
                imageVector = Icons.Filled.ThumbUp,
                contentDescription = contentDescription,
                tint = if (selected) UserBubbleColor else SubtitleColor,
            )
        }
    }
}

/** Answer button aligned with the assistant messages. */
@Composable
private fun AnswerButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = ContentPadding + MessageIndent, end = ContentPadding),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color.White,
            border = BorderStroke(1.dp, UserBubbleColor),
            onClick = onClick,
        ) {
            Text(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                text = label,
                color = UserBubbleColor,
                fontSize = 15.sp,
            )
        }
    }
}

/** Request error bubble with a retry button in place of the avatar; without [onRetry] the slot stays empty. */
@Composable
internal fun ErrorRow(
    text: String,
    onRetry: (() -> Unit)?,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(horizontal = ContentPadding),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = Alignment.Top,
    ) {
        if (onRetry != null) {
            // Not an IconButton: its enforced minimum size breaks the alignment with the bubble.
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(1f),
                shape = CircleShape,
                color = Color.Transparent,
                onClick = onRetry,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        modifier = Modifier.fillMaxSize(0.6f),
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Retry",
                        tint = RetryIconColor,
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))
        } else {
            Spacer(modifier = Modifier.width(MessageIndent))
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = ErrorBubbleColor,
        ) {
            Text(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                text = text,
                color = ErrorColor,
                fontSize = 15.sp,
            )
        }
    }
}

@Composable
private fun AssistantInput(
    enabled: Boolean,
    onSend: (String) -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val canSend = enabled && draft.isNotBlank()

    val send = {
        if (canSend) {
            onSend(draft)
            draft = ""
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = ContentPadding, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Surface(
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(24.dp),
            color = SuggestBackground,
        ) {
            BasicTextField(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                value = draft,
                onValueChange = { draft = it },
                enabled = enabled,
                textStyle = TextStyle(color = TitleColor, fontSize = 15.sp),
                cursorBrush = SolidColor(UserBubbleColor),
                maxLines = InputMaxLines,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (draft.isEmpty()) {
                            Text(
                                text = "Спросите ассистента",
                                color = SubtitleColor,
                                fontSize = 15.sp,
                            )
                        }
                        innerTextField()
                    }
                },
            )
        }

        IconButton(
            onClick = send,
            enabled = canSend,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = "Send",
                tint = if (canSend) UserBubbleColor else SubtitleColor,
            )
        }
    }
}

/** The app image in its own size, or the built-in avatar. */
@Composable
private fun WelcomeImage() {
    val image = LocalAssistantImage.current
    if (image == null) {
        AssistantAvatar(size = WelcomeAvatarSize)
        return
    }

    Image(
        modifier = Modifier.size(width = image.width, height = image.height),
        painter = painterResource(image.resId),
        contentDescription = null,
        contentScale = ContentScale.Crop,
    )
}

/** The app image cropped to a circle, or the built-in avatar. */
@Composable
private fun AssistantAvatar(size: Dp) {
    val image = LocalAssistantImage.current
    if (image != null) {
        Image(
            modifier = Modifier
                .size(size)
                .clip(CircleShape),
            painter = painterResource(image.resId),
            contentDescription = null,
            contentScale = ContentScale.Crop,
        )
        return
    }

    Surface(
        modifier = Modifier.size(size),
        shape = CircleShape,
        color = AvatarColor,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                modifier = Modifier.size(size * 0.6f),
                imageVector = Icons.Filled.Face,
                contentDescription = null,
                tint = Color.White,
            )
        }
    }
}

@Composable
private fun MessageBubble(
    text: String,
    alignment: Alignment,
    backgroundColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ContentPadding),
        contentAlignment = alignment,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = backgroundColor,
        ) {
            Text(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                text = text,
                color = textColor,
                fontSize = 15.sp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantSuggests(
    modifier: Modifier,
    suggests: List<String>,
    source: AssistantMessageSource,
    /** What offered the suggests; suggests of a new origin are reported as shown again. */
    origin: Any?,
    centered: Boolean,
    onSuggestClick: (AssistantSuggestion) -> Unit,
    onSuggestShown: (AssistantSuggestion) -> Unit,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(
            8.dp,
            if (centered) Alignment.CenterHorizontally else Alignment.Start,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        suggests.forEachIndexed { index, suggest ->
            val suggestion = AssistantSuggestion(text = suggest, position = index + 1, source = source)
            Surface(
                modifier = Modifier.onShown(origin to suggestion) { onSuggestShown(suggestion) },
                shape = CircleShape,
                color = SuggestBackground,
                onClick = { onSuggestClick(suggestion) },
            ) {
                Text(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    text = suggest,
                    color = SuggestTextColor,
                    fontSize = 14.sp,
                )
            }
        }
    }
}
