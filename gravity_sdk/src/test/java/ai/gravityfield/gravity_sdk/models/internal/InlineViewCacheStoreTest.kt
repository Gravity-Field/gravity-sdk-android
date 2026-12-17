package ai.gravityfield.gravity_sdk.models.internal

import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.network.ContentResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class InlineViewCacheStoreTest {
    private val page = PageContext(ContextType.HOMEPAGE, emptyList(), "home")
    private val store = InlineViewCacheStore()

    @Test fun staleResponsesCannotBeReadByAnotherOwner() {
        var owner = 1L
        val scoped = InlineViewCacheStore { owner }
        val value = InlineViewCache()
        scoped.put("banner", page, value)
        owner = 2
        assertNull(scoped.get("banner", page))
        scoped.put("banner", page, value, version = 1)
        assertNull(scoped.get("banner", page))
        scoped.put("banner", page, value, version = 2)
        assertSame(value, scoped.get("banner", page))
    }
    @Test fun scrollingCannotChangeAnotherOwnersEntry() {
        var owner = 1L
        val scoped = InlineViewCacheStore { owner }
        scoped.put("banner", page, InlineViewCache(scrollPosition = ScrollPosition(1, 10)))
        owner = 2
        scoped.updateScrollPosition("banner", page, ScrollPosition(3, 40))
        owner = 1
        assertEquals(ScrollPosition(1, 10), scoped.get("banner", page)?.scrollPosition)
    }
    @Test
    fun `scroll update keeps the cached content`() {
        val content = ContentResponse(user = null, data = emptyList())
        store.put("banner", page, InlineViewCache(content, ScrollPosition(1, 10)))

        store.updateScrollPosition("banner", page, ScrollPosition(3, 40))

        assertSame(content, store.get("banner", page)?.content)
        assertEquals(ScrollPosition(3, 40), store.get("banner", page)?.scrollPosition)
    }

    @Test
    fun `scroll update does not create a missing entry`() {
        store.updateScrollPosition("banner", page, ScrollPosition(3, 40))

        assertNull(store.get("banner", page))
    }

    @Test
    fun `scroll updates racing with removal never restore the entry`() {
        repeat(200) {
            store.put("banner", page, InlineViewCache(scrollPosition = ScrollPosition()))
            val start = CountDownLatch(1)
            val updates = (1..4).map { index ->
                thread { start.await(); repeat(50) { store.updateScrollPosition("banner", page, ScrollPosition(index, it)) } }
            }
            val removal = thread { start.await(); store.remove("banner", page) }
            start.countDown()
            (updates + removal).forEach { it.join() }

            assertNull(store.get("banner", page))
        }
    }
}
