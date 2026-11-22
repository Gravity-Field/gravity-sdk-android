package ai.gravityfield.gravity_sdk.assistant.paging

import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Outcome of loading one page. */
internal sealed interface PageResult<out T> {

    /** [nextCursor] is null on the last page. */
    data class Page<T>(val items: List<T>, val nextCursor: String?) : PageResult<T>

    data class Error(val failure: AssistantApiFailure) : PageResult<Nothing>

    /** The cursor or the data behind it is no longer valid; the list is reloaded from the first page. */
    data class Invalid(val failure: AssistantApiFailure) : PageResult<Nothing>
}

internal sealed interface LoadState {

    data object Idle : LoadState

    data object Loading : LoadState

    data class Failed(val failure: AssistantApiFailure) : LoadState
}

/** Loaded rows with separate load states of the first page ([refresh]) and the next one ([append]). */
internal data class PagedList<T>(
    val items: List<T> = emptyList(),
    val refresh: LoadState = LoadState.Idle,
    val append: LoadState = LoadState.Idle,
    /** Cursor of the next page; null before the first page and after the last one. */
    val nextCursor: String? = null,
    /** Whether the first page has been loaded at least once. */
    val isLoaded: Boolean = false,
) {
    val canLoadMore: Boolean
        get() = nextCursor != null && refresh != LoadState.Loading && append != LoadState.Loading
}

/**
 * Cursor pagination: [refresh] starts over from the first page, [loadMore] appends the
 * next one. Rows are merged by [key]; a row seen before keeps its position and takes the newer
 * data. Only the latest load is applied. An invalid result reloads the first page, once in a row.
 * Must be used on the main thread.
 */
internal class CursorPaginator<T>(
    private val scope: CoroutineScope,
    private val key: (T) -> Any,
    private val source: suspend (cursor: String?) -> PageResult<T>,
) {

    var state by mutableStateOf(PagedList<T>())
        private set

    private var job: Job? = null

    /** Load counter; results of superseded loads are dropped. */
    private var generation = 0L

    private var restartedAfterInvalid = false

    /** Drops the rows and loads the first page. */
    fun refresh() {
        restartedAfterInvalid = false
        reload()
    }

    fun loadMore() {
        val cursor = state.nextCursor ?: return
        if (!state.canLoadMore) return
        state = state.copy(append = LoadState.Loading)
        load(cursor)
    }

    /** Repeats the failed load of the first or the next page. */
    fun retry() {
        when {
            state.refresh is LoadState.Failed -> refresh()
            state.append is LoadState.Failed -> loadMore()
        }
    }

    /** Stops loading; the loaded rows are kept. */
    fun cancel() {
        job?.cancel()
        job = null
        generation++
        state = state.copy(
            refresh = state.refresh.takeUnless { it == LoadState.Loading } ?: LoadState.Idle,
            append = state.append.takeUnless { it == LoadState.Loading } ?: LoadState.Idle,
        )
    }

    /** Stops loading and drops the rows. */
    fun clear() {
        cancel()
        state = PagedList()
    }

    private fun reload() {
        state = PagedList(refresh = LoadState.Loading)
        load(cursor = null)
    }

    private fun load(cursor: String?) {
        job?.cancel()
        val loadGeneration = ++generation
        val launched = scope.launch {
            val result = source(cursor)
            if (loadGeneration == generation) {
                job = null
                applyResult(cursor, result)
            }
        }
        if (loadGeneration == generation && launched.isActive) job = launched
    }

    private fun applyResult(cursor: String?, result: PageResult<T>) {
        when (result) {
            is PageResult.Page -> {
                restartedAfterInvalid = false
                val rows = LinkedHashMap<Any, T>()
                if (cursor != null) state.items.forEach { rows[key(it)] = it }
                result.items.forEach { rows[key(it)] = it }
                state = PagedList(
                    items = rows.values.toList(),
                    nextCursor = result.nextCursor,
                    isLoaded = true,
                )
            }

            is PageResult.Error -> fail(cursor, result.failure)

            is PageResult.Invalid -> {
                if (restartedAfterInvalid) {
                    fail(cursor, result.failure)
                } else {
                    restartedAfterInvalid = true
                    reload()
                }
            }
        }
    }

    private fun fail(cursor: String?, failure: AssistantApiFailure) {
        state = if (cursor == null) {
            state.copy(refresh = LoadState.Failed(failure))
        } else {
            state.copy(append = LoadState.Failed(failure))
        }
    }
}
