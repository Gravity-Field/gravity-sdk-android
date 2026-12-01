package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.assistant.AssistantDialogsList
import ai.gravityfield.gravity_sdk.assistant.paging.LoadState
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingDialog
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val TITLE = "Диалоги"
internal const val DIALOG_UNTITLED = "Без названия"
private const val EMPTY = "Здесь появятся ваши диалоги"
private const val LOAD_ERROR = "Не удалось загрузить историю диалогов, попробуйте ещё раз"
private const val LOAD_MORE = "Показать ещё"

/**
 * Dialogs list shown in place of the chat. Rows go from the newest to the oldest; the next
 * page is loaded on demand. Back returns to the chat.
 */
@Composable
internal fun AssistantDialogsScreen(
    modifier: Modifier,
    dialogsList: AssistantDialogsList,
    onSelect: (ShoppingDialog) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val state = dialogsList.state
    val dialogs = dialogsList.dialogs

    Column(modifier = modifier) {
        BackHeader(title = TITLE, onBack = onBack, onClose = onClose)
        AssistantDivider()

        val bodyModifier = Modifier
            .fillMaxWidth()
            .weight(1f)

        when {
            state.refresh is LoadState.Failed -> Box(
                modifier = bodyModifier.padding(top = ContentPadding),
            ) {
                ErrorRow(text = LOAD_ERROR, onRetry = dialogsList::retry)
            }

            state.refresh == LoadState.Loading || !state.isLoaded -> Box(
                modifier = bodyModifier,
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = LoaderColor)
            }

            dialogs.isEmpty() -> Box(
                modifier = bodyModifier.padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = EMPTY, color = SubtitleColor, fontSize = 15.sp, textAlign = TextAlign.Center)
            }

            else -> DialogsRows(
                modifier = bodyModifier,
                dialogsList = dialogsList,
                dialogs = dialogs,
                onSelect = onSelect,
            )
        }
    }
}

@Composable
private fun DialogsRows(
    modifier: Modifier,
    dialogsList: AssistantDialogsList,
    dialogs: List<ShoppingDialog>,
    onSelect: (ShoppingDialog) -> Unit,
) {
    val state = dialogsList.state
    val listState = rememberLazyListState(dialogsList.scrollIndex, dialogsList.scrollOffset)
    DisposableEffect(listState) {
        onDispose {
            dialogsList.saveScroll(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
    }

    LazyColumn(modifier = modifier, state = listState) {
        items(items = dialogs, key = { it.threadId }) { dialog ->
            DialogRow(
                dialog = dialog,
                isActive = dialog.threadId == dialogsList.activeThreadId,
                onClick = { onSelect(dialog) },
            )
        }

        item(key = "footer") {
            when {
                state.append == LoadState.Loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = LoaderColor,
                        strokeWidth = 2.dp,
                    )
                }

                state.append is LoadState.Failed -> Box(modifier = Modifier.padding(vertical = 12.dp)) {
                    ErrorRow(text = LOAD_ERROR, onRetry = dialogsList::retry)
                }

                state.canLoadMore -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    TextButton(onClick = dialogsList::loadMore) {
                        Text(text = LOAD_MORE, color = UserBubbleColor, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogRow(dialog: ShoppingDialog, isActive: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isActive) SuggestBackground else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = ContentPadding, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = dialog.title ?: DIALOG_UNTITLED,
            color = TitleColor,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        dialog.updatedAtMillis?.let { millis ->
            Text(
                text = dialogTime(millis),
                color = SubtitleColor,
                fontSize = 13.sp,
            )
        }
    }
}

/** Time for today's dialogs, the date for older ones. */
@Composable
private fun dialogTime(millis: Long): String {
    val flags = if (DateUtils.isToday(millis)) {
        DateUtils.FORMAT_SHOW_TIME
    } else {
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    }
    return DateUtils.formatDateTime(LocalContext.current, millis, flags)
}
