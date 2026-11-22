package ai.gravityfield.gravity_sdk.assistant.paging

import ai.gravityfield.gravity_sdk.models.assistant.AssistantErrorCode
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorPaginatorTest {

    private data class Row(val id: String, val version: Int = 1)

    private val failure = AssistantApiFailure(AssistantErrorCode.Server, status = 503)

    private val results = ArrayDeque<PageResult<Row>>()
    private val cursors = mutableListOf<String?>()
    private var gate: CompletableDeferred<Unit>? = null

    private val paginator = CursorPaginator(
        scope = CoroutineScope(Dispatchers.Unconfined),
        key = { row: Row -> row.id },
    ) { cursor ->
        cursors += cursor
        val result = results.removeFirst()
        gate?.await()
        result
    }

    @Test fun nextPageIsMergedByKey() {
        results += PageResult.Page(listOf(Row("a"), Row("b")), nextCursor = "c1")
        results += PageResult.Page(listOf(Row("b", version = 2), Row("c")), nextCursor = null)

        paginator.refresh()
        assertTrue(paginator.state.canLoadMore)
        paginator.loadMore()

        assertEquals(listOf(Row("a"), Row("b", version = 2), Row("c")), paginator.state.items)
        assertEquals(listOf(null, "c1"), cursors)
        assertFalse(paginator.state.canLoadMore)
    }

    @Test fun refreshReplacesRows() {
        results += PageResult.Page(listOf(Row("a")), nextCursor = null)
        results += PageResult.Page(listOf(Row("b")), nextCursor = null)

        paginator.refresh()
        paginator.refresh()

        assertEquals(listOf(Row("b")), paginator.state.items)
    }

    @Test fun nextPageFailureKeepsRowsAndIsRetried() {
        results += PageResult.Page(listOf(Row("a")), nextCursor = "c1")
        results += PageResult.Error(failure)
        results += PageResult.Page(listOf(Row("b")), nextCursor = null)

        paginator.refresh()
        paginator.loadMore()

        assertEquals(listOf(Row("a")), paginator.state.items)
        assertEquals(LoadState.Failed(failure), paginator.state.append)

        paginator.retry()

        assertEquals(listOf(Row("a"), Row("b")), paginator.state.items)
        assertEquals(LoadState.Idle, paginator.state.append)
        assertEquals(listOf(null, "c1", "c1"), cursors)
    }

    @Test fun refreshStartsFromEmptyList() {
        results += PageResult.Page(listOf(Row("a")), nextCursor = "c1")
        results += PageResult.Error(failure)

        paginator.refresh()
        gate = CompletableDeferred()
        paginator.refresh()

        assertEquals(emptyList<Row>(), paginator.state.items)
        assertEquals(LoadState.Loading, paginator.state.refresh)
        assertFalse(paginator.state.isLoaded)
        assertFalse(paginator.state.canLoadMore)

        gate?.complete(Unit)

        assertEquals(emptyList<Row>(), paginator.state.items)
        assertEquals(LoadState.Failed(failure), paginator.state.refresh)
    }

    @Test fun invalidCursorReloadsFirstPage() {
        results += PageResult.Page(listOf(Row("a")), nextCursor = "c1")
        results += PageResult.Invalid(failure)
        results += PageResult.Page(listOf(Row("b")), nextCursor = null)

        paginator.refresh()
        paginator.loadMore()

        assertEquals(listOf(Row("b")), paginator.state.items)
        assertEquals(listOf(null, "c1", null), cursors)
    }

    @Test fun invalidResultRestartsOnlyOnceInARow() {
        results += PageResult.Invalid(failure)
        results += PageResult.Invalid(failure)

        paginator.refresh()

        assertEquals(LoadState.Failed(failure), paginator.state.refresh)
        assertEquals(listOf<String?>(null, null), cursors)
    }

    @Test fun supersededLoadIsDropped() {
        val first = CompletableDeferred<Unit>()
        gate = first
        results += PageResult.Page(listOf(Row("old")), nextCursor = null)
        paginator.refresh()

        gate = null
        results += PageResult.Page(listOf(Row("new")), nextCursor = null)
        paginator.refresh()
        first.complete(Unit)

        assertEquals(listOf(Row("new")), paginator.state.items)
    }

    @Test fun cancelledLoadDoesNotBlockNextOpening() {
        gate = CompletableDeferred()
        results += PageResult.Page(listOf(Row("a")), nextCursor = null)
        paginator.refresh()
        paginator.cancel()

        assertEquals(LoadState.Idle, paginator.state.refresh)

        gate = null
        results += PageResult.Page(listOf(Row("b")), nextCursor = null)
        paginator.refresh()

        assertEquals(listOf(Row("b")), paginator.state.items)
    }
}
