package ai.gravityfield.gravity_sdk.models.internal

import ai.gravityfield.gravity_sdk.models.PageContext
import java.util.concurrent.ConcurrentHashMap

internal class InlineViewCacheStore(private val owner: () -> Long = { 0L }) {

    private class Entry(val value: InlineViewCache, val owner: Long)
    private val cache = ConcurrentHashMap<InlineViewCacheKey, Entry>()

    fun clear() = cache.clear()

    fun get(selector: String, pageContext: PageContext): InlineViewCache? {
        return cache[key(selector, pageContext)]?.takeIf { it.owner == owner() }?.value
    }

    fun put(selector: String, pageContext: PageContext, value: InlineViewCache, version: Long = owner()) {
        cache[key(selector, pageContext)] = Entry(value, version)
    }

    fun remove(selector: String, pageContext: PageContext) {
        cache.remove(key(selector, pageContext))
    }

    fun updateScrollPosition(
        selector: String,
        pageContext: PageContext,
        scrollPosition: ScrollPosition,
    ) {
        // ConcurrentHashMap.computeIfPresent needs API 24; replace is available on every supported version.
        val key = key(selector, pageContext)
        while (true) {
            val current = cache[key] ?: return
            if (current.owner != owner()) return
            if (cache.replace(key, current, Entry(current.value.copy(scrollPosition = scrollPosition), current.owner))) return
        }
    }

    private fun key(selector: String, pageContext: PageContext): InlineViewCacheKey {
        return InlineViewCacheKey(selector, pageContext)
    }
}
