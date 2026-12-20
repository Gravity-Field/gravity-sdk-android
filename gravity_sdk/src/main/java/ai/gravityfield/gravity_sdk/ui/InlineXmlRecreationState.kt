package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.GravitySDK
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import java.util.UUID

internal data class InlineXmlSelection(val list: Boolean, val selection: InlineRecreationSelection)
internal data class InlineXmlLoad(val token: String, val key: InlineXmlSelection, val entry: InlineRecreationEntry, val viewId: Int = View.NO_ID)
internal data class InlineXmlPlacement(val key: InlineXmlSelection?, val viewId: Int)

/** Backup data only; the original Compose token/cache remains the primary retention path. */
internal class InlineXmlRecreationModel : ViewModel() {
    val loads = mutableMapOf<String, InlineXmlLoad>()
    override fun onCleared() { loads.clear() }
}

internal class InlineXmlRecreationProvider(
    private val model: InlineXmlRecreationModel,
    restoredTokens: List<String>,
) : SavedStateRegistry.SavedStateProvider {
    private val pending = restoredTokens.mapNotNull(model.loads::get).toMutableList()
    private val restoredIds = pending.filter { it.viewId != View.NO_ID }.groupingBy { it.viewId }.eachCount().toMutableMap()
    private val restoredPlacements = pending.map { InlineXmlPlacement(it.key, it.viewId) }.toMutableList()
    private val active = mutableMapOf<String, InlineXmlLoad>()
    private var recreationRegistered = false

    init { model.loads.keys.retainAll(restoredTokens.toSet()) }

    private fun uniqueRestoredId(id: Int) = id != View.NO_ID && restoredIds[id] == 1

    fun canReserve(key: InlineXmlSelection, viewId: Int) = (viewId == View.NO_ID || (restoredIds[viewId] ?: 0) > 1) && pending.count { it.key == key } == 1 && restoredPlacements.count { it.key == key } == 1

    fun finishRestoration() {
        pending.forEach { if (model.loads[it.token] === it) model.loads.remove(it.token) }
        pending.clear()
        restoredPlacements.clear()
        restoredIds.clear()
    }

    fun discard(key: InlineXmlSelection) {
        pending.filter { it.key == key }.forEach {
            pending.remove(it)
            if (model.loads[it.token] === it) model.loads.remove(it.token)
        }
        restoredPlacements.removeAll { it.key == key }
        if (pending.isEmpty()) restoredIds.clear()
    }

    fun hasPending() = pending.isNotEmpty()

    fun recover(key: InlineXmlSelection, version: Long?, viewId: Int, inventory: () -> List<InlineXmlPlacement>): InlineRecreationEntry? {
        val candidates = pending.filter { it.key == key }
        if (candidates.isEmpty()) return null
        if (viewId != View.NO_ID && !restoredIds.containsKey(viewId)) return null
        val placements by lazy(inventory)
        val ids by lazy { placements.filter { it.viewId != View.NO_ID }.groupingBy { it.viewId }.eachCount() }
        val byId = if (uniqueRestoredId(viewId)) candidates.singleOrNull { it.viewId == viewId } else null
        if (uniqueRestoredId(viewId) && ids[viewId] == 1 && byId == null) return null
        val saved = if (byId != null && ids[viewId] == 1) byId else {
            fun anonymousId(id: Int) = !uniqueRestoredId(id) || (ids[id] ?: 0) > 1
            val anonymous = candidates.filter { anonymousId(it.viewId) }
            if (anonymous.isEmpty()) return null
            val count = placements.count { it.key == key && anonymousId(it.viewId) && (it.viewId == View.NO_ID || restoredIds.containsKey(it.viewId) || ids[it.viewId] != 1) }
            if (count != restoredPlacements.count { it.key == key && anonymousId(it.viewId) }) {
                anonymous.forEach { pending.remove(it); if (model.loads[it.token] === it) model.loads.remove(it.token) }
                return null
            }
            anonymous.first()
        }
        pending.remove(saved)
        if (pending.isEmpty()) { restoredPlacements.clear(); restoredIds.clear() }
        return saved.entry.takeIf { it.validFor(version) }
    }

    fun record(load: InlineXmlLoad) {
        // A primary token can restore one member before another member needs the backup pool.
        pending.removeAll { it.entry === load.entry }
        if (pending.isEmpty()) { restoredPlacements.clear(); restoredIds.clear() }
        active[load.token] = load
        model.loads[load.token] = load
    }

    fun detach(load: InlineXmlLoad, changingConfigurations: Boolean) {
        if (active[load.token] === load) active.remove(load.token)
        if (!changingConfigurations && model.loads[load.token] === load) model.loads.remove(load.token)
    }

    override fun saveState(): Bundle {
        // Only the backup expires here. Unconsumed original tokens keep baseline late-tab behavior.
        model.loads.keys.retainAll(active.keys)
        pending.clear()
        restoredPlacements.clear()
        restoredIds.clear()
        return Bundle().apply { putStringArrayList(TOKENS, ArrayList(active.keys)) }
    }

    private fun registerRecreation(registry: SavedStateRegistry) {
        if (recreationRegistered) return
        try {
            registry.runOnNextRecreation(InlineXmlRegistryRecreation::class.java)
            recreationRegistered = true
        } catch (_: IllegalStateException) {
            // State was already saved. The next install/ON_START retries this same provider.
        }
    }

    companion object {
        private const val KEY = "ai.gravityfield.inline.xml"
        private const val TOKENS = "loads"
        fun install(owner: SavedStateRegistryOwner): InlineXmlRecreationProvider? {
            val registry = owner.savedStateRegistry
            if (!registry.isRestored) return null
            val existing = registry.getSavedStateProvider(KEY) as? InlineXmlRecreationProvider
            if (existing != null) return existing.also { it.registerRecreation(registry) }
            val store = owner as? ViewModelStoreOwner ?: return null
            val model = ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[InlineXmlRecreationModel::class.java]
            val provider = InlineXmlRecreationProvider(model, registry.consumeRestoredStateForKey(KEY)?.getStringArrayList(TOKENS).orEmpty())
            registry.registerSavedStateProvider(KEY, provider)
            provider.registerRecreation(registry)
            return provider
        }
    }
}

internal class InlineXmlRegistryRecreation : SavedStateRegistry.AutoRecreated {
    override fun onRecreated(owner: SavedStateRegistryOwner) { InlineXmlRecreationProvider.install(owner) }
}

internal fun resolveInlineXmlEntry(cache: InlineRecreationCache, token: String, key: InlineXmlSelection, version: Long?, recover: () -> InlineRecreationEntry?): InlineRecreationEntry {
    cache.find(token, key.selection, version)?.let { return it }
    recover()?.let { return cache.adopt(token, it) }
    return cache.entry(token, key.selection, version)
}

@Composable
internal fun rememberInlineXmlRecreationState(view: View, binding: InlineXmlRecreationBinding, key: InlineXmlSelection): InlineRecreationEntry {
    val owner = LocalView.current.findViewTreeViewModelStoreOwner()
    val cache = remember(owner) {
        if (owner == null) InlineRecreationCache()
        else ViewModelProvider(owner, ViewModelProvider.NewInstanceFactory())[InlineRecreationModel::class.java].cache
    }
    val token = rememberSaveable { UUID.randomUUID().toString() }
    val entry = remember(cache, token, key) {
        val version = if (GravitySDK.isInitialized) GravitySDK.instance.inlineUserIdentitySnapshot().inlineIdentityVersion else null
        resolveInlineXmlEntry(cache, token, key, version) { binding.recover(view, key, version) }
    }
    SideEffect { binding.record(view, InlineXmlLoad(token, key, entry, view.id)) }
    val activity = inlineActivity(LocalContext.current)
    DisposableEffect(cache, token, entry, activity) {
        onDispose { if (activity?.isChangingConfigurations != true) cache.remove(token, entry) }
    }
    return entry
}

/** View-owned registration only. Neither the backup model nor primary cache retains this binding. */
internal class InlineXmlRecreationBinding {
    private var provider: InlineXmlRecreationProvider? = null
    private var registered: InlineXmlLoad? = null
    private var latest: InlineXmlLoad? = null
    private var reserved: InlineXmlLoad? = null
    private var firstDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var lifecycle: Lifecycle? = null
    private var observer: LifecycleEventObserver? = null

    private fun sdkCacheAvailable(key: InlineXmlSelection): Boolean {
        if (!GravitySDK.isInitialized || key.selection.rules != null || key.selection.placeholderId != null) return false
        val page = key.selection.page ?: return false
        val sdk = GravitySDK.instance
        return if (key.list) sdk.getInlineListViewCache(key.selection.selector, page) != null
            else sdk.getInlineViewCache(key.selection.selector, page) != null
    }

    fun recover(view: View, key: InlineXmlSelection, version: Long?): InlineRecreationEntry? {
        val owner = view.findViewTreeSavedStateRegistryOwner() ?: return null
        val next = InlineXmlRecreationProvider.install(owner) ?: return null
        if (provider !== next) reserved = null
        if (sdkCacheAvailable(key)) { next.discard(key); return null }
        reserved?.takeIf { it.key == key && it.entry.validFor(version) }?.let { return it.entry }
        return next.recover(key, version, view.id) { xmlPlacements(view.rootView, owner) }
    }

    private fun reserve(view: View, key: InlineXmlSelection) {
        val owner = view.findViewTreeSavedStateRegistryOwner() ?: return
        val next = InlineXmlRecreationProvider.install(owner) ?: return
        if (provider !== next) reserved = null
        if (sdkCacheAvailable(key)) { next.discard(key); return }
        if (reserved?.key == key || !next.canReserve(key, view.id)) return
        val version = if (GravitySDK.isInitialized) GravitySDK.instance.inlineUserIdentitySnapshot().inlineIdentityVersion else null
        val entry = next.recover(key, version, view.id) { xmlPlacements(view.rootView, owner) } ?: return
        val recovery = InlineXmlLoad(UUID.randomUUID().toString(), key, entry, view.id)
        record(view, recovery)
        reserved = recovery
    }

    private fun finishAfterDraw(view: View) {
        val owner = view.findViewTreeSavedStateRegistryOwner() ?: return
        val next = InlineXmlRecreationProvider.install(owner) ?: return
        if (!next.hasPending() || firstDraw != null) return
        firstDraw = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (firstDraw === this) {
                    if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnPreDrawListener(this)
                    firstDraw = null
                    next.finishRestoration()
                }
                return true
            }
        }.also { view.viewTreeObserver.addOnPreDrawListener(it) }
    }

    fun record(view: View, load: InlineXmlLoad) {
        latest = load
        val owner = view.findViewTreeSavedStateRegistryOwner() ?: return
        val next = InlineXmlRecreationProvider.install(owner) ?: return
        if (provider !== next || reserved?.token != load.token) reserved = null
        registered?.let { provider?.detach(it, inlineActivity(view.context)?.isChangingConfigurations == true) }
        provider = next; registered = load
        next.record(load)
    }

    fun attach(view: View, key: InlineXmlSelection) {
        latest?.takeIf { it.key == key }?.let { record(view, it) }
        reserve(view, key)
        finishAfterDraw(view)
        val next = view.findViewTreeLifecycleOwner()?.lifecycle
        if (lifecycle === next) return
        observer?.let { lifecycle?.removeObserver(it) }
        lifecycle = next
        observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_CREATE || event == Lifecycle.Event.ON_START) {
                view.findViewTreeSavedStateRegistryOwner()?.let(InlineXmlRecreationProvider::install)
                val selection = when (view) {
                    is GravityInlineView -> view.xmlRecreationSelection()
                    is GravityInlineListView -> view.xmlRecreationSelection()
                    else -> key
                }
                reserve(view, selection)
                finishAfterDraw(view)
            }
            if (event == Lifecycle.Event.ON_DESTROY) detach(view)
        }.also { next?.addObserver(it) }
    }

    fun detach(view: View) {
        firstDraw?.let { if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnPreDrawListener(it) }
        firstDraw = null
        observer?.let { lifecycle?.removeObserver(it) }
        observer = null; lifecycle = null
        registered?.let { provider?.detach(it, inlineActivity(view.context)?.isChangingConfigurations == true) }
        registered = null
    }
}

private fun xmlPlacements(root: View, owner: SavedStateRegistryOwner): List<InlineXmlPlacement> {
    val result = mutableListOf<InlineXmlPlacement>()
    fun visit(view: View) {
        if (view.findViewTreeSavedStateRegistryOwner() !== owner) return
        when (view) {
            is GravityInlineView -> result += InlineXmlPlacement(view.xmlRecreationSelection(), view.id)
            is GravityInlineListView -> result += InlineXmlPlacement(view.xmlRecreationSelection(), view.id)
            else -> {
                if (view.id != View.NO_ID) result += InlineXmlPlacement(null, view.id)
                if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
            }
        }
    }
    fun find(view: View) {
        if (view.findViewTreeSavedStateRegistryOwner() === owner) visit(view)
        else if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index))
    }
    find(root)
    return result
}
