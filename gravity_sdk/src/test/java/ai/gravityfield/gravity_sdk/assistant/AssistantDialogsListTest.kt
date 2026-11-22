package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessManager
import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessOwner
import ai.gravityfield.gravity_sdk.assistant.access.FakeShoppingApi
import ai.gravityfield.gravity_sdk.assistant.access.GuestSessions
import ai.gravityfield.gravity_sdk.assistant.access.MemorySessionStorage
import ai.gravityfield.gravity_sdk.assistant.access.httpFailure
import ai.gravityfield.gravity_sdk.assistant.paging.LoadState
import ai.gravityfield.gravity_sdk.models.assistant.AssistantAccess
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingDialog
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingDialogsPage
import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AssistantDialogsListTest {

    private val api = FakeShoppingApi()
    private val access = AssistantAccessManager(GuestSessions(api, MemorySessionStorage()))
    private val guest = AssistantAccessOwner("demo-section", "uid-123", AssistantAccess.Guest)
    private var expiredSessions = 0

    private val older = ShoppingDialog("thread-1", "Рюкзак", updatedAtMillis = 1_000L)
    private val newer = ShoppingDialog("thread-2", "Обувь", updatedAtMillis = 2_000L)

    /** List whose page loads run on the test thread; [settle] waits until all of them finish. */
    private class Harness(val list: AssistantDialogsList, private val loads: Job) {
        suspend fun settle() {
            while (true) {
                val active = loads.children.filter { it.isActive }.toList()
                if (active.isEmpty()) return
                active.joinAll()
            }
        }
    }

    private fun withList(block: suspend Harness.() -> Unit) = runBlocking {
        val loads = Job()
        val list = AssistantDialogsList(api, access, CoroutineScope(coroutineContext + loads)) {
            expiredSessions++
        }
        Harness(list, loads).block()
        loads.cancel()
    }

    @Before fun setUp() {
        Logger.configure(LogLevel.NONE)
        Logger.errorReportingEnabled = false
    }

    @Test fun firstPageIsLoadedWithGuestTokenInServerOrder() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(older, newer), nextCursor = null))

        list.open(guest, activeThreadId = "thread-1")
        settle()

        assertEquals(listOf(older, newer), list.dialogs)
        assertEquals("thread-1", list.activeThreadId)
        assertEquals(listOf<Pair<String?, String>>(null to "token-1"), api.dialogsCalls)
        assertFalse(list.state.canLoadMore)
    }

    @Test fun invalidCursorReloadsFirstPage() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer), nextCursor = "c1"))
        api.dialogsAnswers += httpFailure(400, "INVALID_CURSOR")
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer, older), nextCursor = null))

        list.open(guest, activeThreadId = null)
        settle()
        list.loadMore()
        settle()

        assertEquals(listOf(newer, older), list.dialogs)
        assertEquals(listOf(null, "c1", null), api.dialogsCalls.map { it.first })
    }

    @Test fun nextPageIsAppendedToTheEnd() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(older), nextCursor = "c1"))
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer), nextCursor = null))

        list.open(guest, activeThreadId = null)
        settle()
        list.loadMore()
        settle()

        assertEquals(listOf(older, newer), list.dialogs)
    }

    @Test fun nextPageFailureKeepsRows() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer), nextCursor = "c1"))
        api.dialogsAnswers += httpFailure(503)

        list.open(guest, activeThreadId = null)
        settle()
        list.loadMore()
        settle()

        assertEquals(listOf(newer), list.dialogs)
        assertEquals(503, (list.state.append as LoadState.Failed).failure.status)
    }

    @Test fun expiredGuestSessionReloadsFirstPageOfNewSessionOnce() = withList {
        api.dialogsAnswers += httpFailure(401, "INVALID_GUEST_TOKEN")
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(emptyList(), nextCursor = null))

        list.open(guest, activeThreadId = null)
        settle()

        assertEquals(1, expiredSessions)
        assertEquals(listOf<Pair<String?, String>>(null to "token-1", null to "token-2"), api.dialogsCalls)
        assertEquals(LoadState.Idle, list.state.refresh)
        assertTrue(list.state.isLoaded)
    }

    @Test fun reopeningStartsFromEmptyList() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer), nextCursor = null))
        list.open(guest, activeThreadId = null)
        settle()
        list.close()

        assertEquals(emptyList<ShoppingDialog>(), list.dialogs)

        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer, older), nextCursor = null))
        list.open(guest, activeThreadId = null)

        assertEquals(emptyList<ShoppingDialog>(), list.dialogs)
        assertEquals(LoadState.Loading, list.state.refresh)
        settle()
        assertEquals(listOf(newer, older), list.dialogs)
    }

    @Test fun reopeningHiddenListKeepsPagesAndScroll() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer), nextCursor = "c1"))
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(older), nextCursor = null))
        list.open(guest, activeThreadId = null)
        settle()
        list.loadMore()
        settle()
        list.saveScroll(index = 1, offset = 24)
        list.hide()

        list.reopen(guest, activeThreadId = "thread-1")
        settle()

        assertTrue(list.isOpen)
        assertEquals(listOf(newer, older), list.dialogs)
        assertEquals(2, api.dialogsCalls.size)
        assertEquals("thread-1", list.activeThreadId)
        assertEquals(1, list.scrollIndex)
        assertEquals(24, list.scrollOffset)
    }

    @Test fun openingAfterHideStartsAnew() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer), nextCursor = null))
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(older), nextCursor = null))
        list.open(guest, activeThreadId = null)
        settle()
        list.saveScroll(index = 3, offset = 10)
        list.hide()

        list.open(guest, activeThreadId = null)

        assertEquals(emptyList<ShoppingDialog>(), list.dialogs)
        assertEquals(0, list.scrollIndex)
        settle()
        assertEquals(listOf(older), list.dialogs)
    }

    @Test fun reopeningForAnotherUserLoadsAnew() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer), nextCursor = null))
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(older), nextCursor = null))
        list.open(guest, activeThreadId = null)
        settle()
        list.hide()

        list.reopen(guest.copy(uid = "uid-456"), activeThreadId = null)

        assertEquals(emptyList<ShoppingDialog>(), list.dialogs)
        settle()
        assertEquals(listOf(older), list.dialogs)
    }

    @Test fun anotherUserStartsFromEmptyList() = withList {
        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(newer), nextCursor = null))
        list.open(guest, activeThreadId = null)
        settle()
        list.close()

        api.dialogsAnswers += AssistantApiResult.Success(ShoppingDialogsPage(listOf(older), nextCursor = null))
        list.open(guest.copy(uid = "uid-456"), activeThreadId = null)

        assertEquals(emptyList<ShoppingDialog>(), list.dialogs)
        settle()
        assertEquals(listOf(older), list.dialogs)
    }
}
