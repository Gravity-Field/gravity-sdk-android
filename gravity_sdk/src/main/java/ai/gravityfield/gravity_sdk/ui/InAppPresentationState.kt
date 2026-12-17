package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.Element
import android.content.Context
import android.content.MutableContextWrapper
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity

/** Memory of one live showing, never serialized to disk or retained after its real close. */
internal class InAppPresentationState {
    private val saved = mutableMapOf<Any, Any>()
    private val readers = mutableMapOf<Any, () -> Any>()
    private val webViews = mutableMapOf<SlotKey, PresentationWebView>()
    private var released = false

    fun restore(key: Any): Any? = saved[key]
    fun register(key: Any, read: () -> Any): () -> Unit {
        readers[key] = read
        return {
            // An old composition must not overwrite a successor's reader on late disposal.
            if (!released && readers[key] === read) {
                saved[key] = read()
                readers.remove(key)
            }
        }
    }
    fun capture() { if (!released) readers.forEach { (key, read) -> saved[key] = read() } }
    fun webView(element: Element, callSite: Int, context: Context): PresentationWebView {
        check(!released)
        return webViews.getOrPut(SlotKey(element, callSite, "web")) { PresentationWebView(context) }
            .also { it.moveTo(context) }
    }
    fun release() {
        if (released) return
        released = true
        readers.clear(); saved.clear()
        webViews.values.forEach { it.dispose() }
        webViews.clear()
    }
}

internal val LocalInAppPresentationState = compositionLocalOf<InAppPresentationState?> { null }
private val verticalKey = Any()
private val sheetKey = Any()
private data class SlotKey(val element: Element, val callSite: Int, val kind: String)
private data class RowPosition(val index: Int, val offset: Int)

@Composable
internal fun rememberPresentationScrollState(): ScrollState {
    val memory = LocalInAppPresentationState.current ?: return rememberScrollState()
    val state = rememberScrollState(memory.restore(verticalKey) as? Int ?: 0)
    DisposableEffect(memory, state) {
        val unregister = memory.register(verticalKey) { state.value }
        onDispose(unregister)
    }
    return state
}

@Composable
internal fun rememberPresentationRowState(element: Element): LazyListState {
    val memory = LocalInAppPresentationState.current ?: return rememberLazyListState()
    val key = SlotKey(element, currentCompositeKeyHash, "row")
    val position = memory.restore(key) as? RowPosition
    val state = rememberLazyListState(position?.index ?: 0, position?.offset ?: 0)
    DisposableEffect(memory, state, key) {
        val unregister = memory.register(key) { RowPosition(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) }
        onDispose(unregister)
    }
    return state
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberPresentationSheetState(): SheetState {
    val memory = LocalInAppPresentationState.current ?: return rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val density = LocalDensity.current
    val state = remember(memory, density) {
        SheetState(skipPartiallyExpanded = true, density = density,
            initialValue = if (memory.restore(sheetKey) == true) SheetValue.Expanded else SheetValue.Hidden)
    }
    DisposableEffect(memory, state) {
        val unregister = memory.register(sheetKey) {
            state.currentValue != SheetValue.Hidden || state.targetValue != SheetValue.Hidden
        }
        onDispose(unregister)
    }
    return state
}

/** Keep the document, not an Activity context, while its presentation is reattached. */
internal class PresentationWebView(context: Context) : WebView(MutableContextWrapper(context.applicationContext)) {
    private var source: String? = null
    private var disposed = false
    fun moveTo(context: Context) {
        check(!disposed)
        (parent as? ViewGroup)?.removeView(this)
        (this.context as MutableContextWrapper).baseContext = context
    }
    fun loadSource(url: String) {
        if (source == url) return
        source = url
        loadUrl(url)
    }
    fun detachHost() {
        if (parent == null) (context as MutableContextWrapper).baseContext = context.applicationContext
    }
    fun dispose() {
        if (disposed) return
        disposed = true
        stopLoading()
        (parent as? ViewGroup)?.removeView(this)
        destroy()
        (context as MutableContextWrapper).baseContext = context.applicationContext
    }
}
