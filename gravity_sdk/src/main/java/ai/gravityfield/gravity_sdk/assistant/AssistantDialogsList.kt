package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessManager
import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessOwner
import ai.gravityfield.gravity_sdk.assistant.access.AuthorizedResult
import ai.gravityfield.gravity_sdk.assistant.paging.CursorPaginator
import ai.gravityfield.gravity_sdk.assistant.paging.PageResult
import ai.gravityfield.gravity_sdk.assistant.paging.PagedList
import ai.gravityfield.gravity_sdk.models.assistant.AssistantErrorCode
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingDialog
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import ai.gravityfield.gravity_sdk.network.ShoppingApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope

/**
 * Dialogs of the guest session, shown over the chat. Each opening loads the list from the
 * first page; returning from a dialog selected in it shows the list as it was left.
 * Must be used on the main thread.
 */
internal class AssistantDialogsList(
    private val api: ShoppingApi,
    private val access: AssistantAccessManager,
    scope: CoroutineScope,
    /** Called when a page fails to load for a reason other than an expired session or cursor. */
    private val onLoadFailed: (AssistantApiFailure) -> Unit = {},
    /** Called when the guest session behind the list has expired. */
    private val onGuestSessionExpired: () -> Unit,
) {

    companion object {
        private const val PAGE_SIZE = 20
        private const val INVALID_CURSOR = "INVALID_CURSOR"
    }

    private var owner: AssistantAccessOwner? = null

    var isOpen by mutableStateOf(false)
        private set

    /** Thread of the dialog shown in the chat when the list was opened. */
    var activeThreadId by mutableStateOf<String?>(null)
        private set

    private val paginator = CursorPaginator(
        scope = scope,
        key = { dialog: ShoppingDialog -> dialog.threadId },
        source = ::loadPage,
    )

    val state: PagedList<ShoppingDialog>
        get() = paginator.state

    /** Loaded dialogs in the server order, from the newest to the oldest. */
    val dialogs: List<ShoppingDialog>
        get() = paginator.state.items

    /** First visible row and its offset, kept while the list is hidden. */
    var scrollIndex = 0
        private set
    var scrollOffset = 0
        private set

    /** Opens the list anew from the first page. */
    fun open(owner: AssistantAccessOwner, activeThreadId: String?) {
        this.owner = owner
        this.activeThreadId = activeThreadId
        scrollIndex = 0
        scrollOffset = 0
        isOpen = true
        paginator.refresh()
    }

    /** Shows the hidden list as it was left; without loaded rows of [owner] opens it anew. */
    fun reopen(owner: AssistantAccessOwner, activeThreadId: String?) {
        if (owner != this.owner || !state.isLoaded) {
            open(owner, activeThreadId)
            return
        }
        this.activeThreadId = activeThreadId
        isOpen = true
    }

    /** Hides the list keeping its rows and scroll position for [reopen]; loading is stopped. */
    fun hide() {
        isOpen = false
        paginator.cancel()
    }

    /** Closes the list and forgets its rows. */
    fun close() {
        isOpen = false
        paginator.clear()
    }

    fun saveScroll(index: Int, offset: Int) {
        scrollIndex = index
        scrollOffset = offset
    }

    fun loadMore() = paginator.loadMore()

    fun retry() = paginator.retry()

    /** Closes the list and forgets its rows, e.g. after the user has changed. */
    fun clear() {
        isOpen = false
        owner = null
        activeThreadId = null
        scrollIndex = 0
        scrollOffset = 0
        paginator.clear()
    }

    private suspend fun loadPage(cursor: String?): PageResult<ShoppingDialog> {
        val pageOwner = owner
            ?: return PageResult.Error(AssistantApiFailure(AssistantErrorCode.InvalidConfiguration))

        return when (val result = access.execute(pageOwner) { api.dialogs(PAGE_SIZE, cursor, it) }) {
            is AuthorizedResult.Success -> PageResult.Page(result.value.items, result.value.nextCursor)

            is AuthorizedResult.Failure -> when {
                result.guestSessionExpired -> {
                    if (pageOwner == owner) onGuestSessionExpired()
                    PageResult.Invalid(result.failure)
                }

                cursor != null && result.failure.serverCode == INVALID_CURSOR -> PageResult.Invalid(result.failure)

                else -> {
                    if (pageOwner == owner) onLoadFailed(result.failure)
                    PageResult.Error(result.failure)
                }
            }
        }
    }
}
