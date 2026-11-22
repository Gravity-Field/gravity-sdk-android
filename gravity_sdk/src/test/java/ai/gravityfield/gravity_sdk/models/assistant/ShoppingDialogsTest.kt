package ai.gravityfield.gravity_sdk.models.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShoppingDialogsTest {

    @Test fun pageKeepsCursorOnlyWhileMoreIsAvailable() {
        val page = ShoppingDialogsPage.fromJson(
            mapOf(
                "items" to listOf(
                    mapOf(
                        "threadId" to "thread-42",
                        "title" to "Подберите рюкзак",
                        "createdAt" to "2026-11-13T10:00:00Z",
                        "lastMessageAt" to "2026-11-13T10:01:00Z",
                    ),
                ),
                "pagination" to mapOf("hasMore" to true, "nextCursor" to "opaque-cursor"),
            )
        )!!

        assertEquals(
            listOf(ShoppingDialog("thread-42", "Подберите рюкзак", 1_794_564_060_000L)),
            page.items,
        )
        assertEquals("opaque-cursor", page.nextCursor)

        val last = ShoppingDialogsPage.fromJson(
            mapOf("items" to emptyList<Any>(), "pagination" to mapOf("hasMore" to false, "nextCursor" to "stale"))
        )!!
        assertNull(last.nextCursor)
    }

    @Test fun rowsWithoutThreadAreSkippedAndBlankTitleIsDropped() {
        val page = ShoppingDialogsPage.fromJson(
            mapOf(
                "items" to listOf(
                    mapOf("title" to "No thread"),
                    mapOf("threadId" to " ", "title" to "Blank thread"),
                    mapOf("threadId" to "thread-1", "title" to " ", "createdAt" to "2026-11-13T10:00:00Z"),
                ),
            )
        )!!

        assertEquals(listOf(ShoppingDialog("thread-1", null, 1_794_564_000_000L)), page.items)
        assertNull(page.nextCursor)
    }

    @Test fun missingItemsBreakTheContract() {
        assertNull(ShoppingDialogsPage.fromJson(mapOf("pagination" to mapOf("hasMore" to false))))
    }

    @Test fun isoDateTimesAreParsed() {
        assertEquals(1_794_564_060_000L, parseIsoMillis("2026-11-13T10:01:00Z"))
        assertEquals(1_794_564_060_123L, parseIsoMillis("2026-11-13T10:01:00.123456Z"))
        assertEquals(1_794_564_060_000L, parseIsoMillis("2026-11-13T15:01:00+05:00"))
        assertEquals(1_794_564_060_500L, parseIsoMillis("2026-11-13T10:01:00.5+0000"))
        assertNull(parseIsoMillis("2026-11-13"))
        assertNull(parseIsoMillis("2026-13-45T10:01:00Z"))
        assertNull(parseIsoMillis(null))
    }
}
