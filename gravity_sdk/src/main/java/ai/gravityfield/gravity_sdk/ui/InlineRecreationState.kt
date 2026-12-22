package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.RtRule
import ai.gravityfield.gravity_sdk.network.ContentResponse
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import java.util.UUID

/** Read by the parent of every placement: a confirmed user change replaces the placement with its request. */
@Composable
internal fun inlinePlacementVersion(): Long = GravitySDK.instance.inlinePlacementVersions.collectAsState().value

internal data class InlineRecreationSelection(val selector: String, val page: PageContext?, val rules: List<RtRule>?, val placeholderId: String? = null)
/** Content on screen stays usable between a repeated initialize and the following setUser. */
internal fun InlineRecreationEntry.isCurrentIdentity(): Boolean = validFor(GravitySDK.instance.inlinePlacementVersion)
internal class InlineRecreationEntry internal constructor(val selection: InlineRecreationSelection, version: Long?) {
    data class Snapshot(val response: ContentResponse?, val version: Long?)
    private var ownerVersion = version
    private var loaded = false
    private var response: ContentResponse? = null
    var impressionKey by mutableStateOf(Any())
        private set
    var productAnalytics by mutableStateOf(PresentationAnalytics())
        private set
    var singleVisibility by mutableStateOf(ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions())
        private set
    var listImpressions = ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions()
    @Synchronized fun validFor(version: Long?) = !loaded || ownerVersion == version
    @Synchronized fun snapshot(): Snapshot? = if (loaded) Snapshot(response, ownerVersion) else null
    @Synchronized fun record(response: ContentResponse?, version: Long?, visibility: ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions? = null, list: Boolean = false) {
        response?.registerInlineVisibleImpressions(list, placeholderId = selection.placeholderId)
        if (loaded && ownerVersion != version) {
            productAnalytics = PresentationAnalytics()
        }
        if (!loaded || ownerVersion != version || this.response !== response) {
            impressionKey = Any()
            singleVisibility = ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions()
        }
        if (visibility != null) {
            singleVisibility = visibility
            productAnalytics = visibility.productAnalytics("single")
        }
        this.response = response; ownerVersion = version; loaded = response != null
    }
    @Synchronized fun claimImpression(showing: Any = impressionKey): Boolean {
        if (showing !== impressionKey || !loaded) return false
        return singleVisibility.claimOrdinaryImpression()
    }
}

/** Per-host data only: never retains an Activity, View, callbacks or a presentation context. */
internal class InlineRecreationCache {
    private val entries = mutableMapOf<String, InlineRecreationEntry>()
    @Synchronized fun entry(token: String, selection: InlineRecreationSelection, version: Long?): InlineRecreationEntry {
        val old = entries[token]
        if (old != null && old.selection == selection && old.validFor(version)) return old
        return InlineRecreationEntry(selection, version).also { entries[token] = it }
    }
    @Synchronized fun find(token: String, selection: InlineRecreationSelection, version: Long?): InlineRecreationEntry? = entries[token]?.takeIf { it.selection == selection && it.validFor(version) }
    @Synchronized fun adopt(token: String, entry: InlineRecreationEntry): InlineRecreationEntry {
        entries.entries.removeAll { it.key != token && it.value === entry }
        entries[token] = entry
        return entry
    }
    @Synchronized fun remove(token: String, expected: InlineRecreationEntry) { if (entries[token] === expected) entries.remove(token) }
    @Synchronized fun clear() { entries.clear() }
}
internal class InlineRecreationModel : ViewModel() {
    val cache = InlineRecreationCache()
    override fun onCleared() { cache.clear() }
}

@Composable
internal fun rememberInlineRecreationState(selector: String, page: PageContext?, rules: List<RtRule>?, placeholderId: String? = null): InlineRecreationEntry {
    val owner = LocalView.current.findViewTreeViewModelStoreOwner()
    val cache = remember(owner) {
        if (owner == null) InlineRecreationCache()
        else ViewModelProvider(owner, ViewModelProvider.NewInstanceFactory())[InlineRecreationModel::class.java].cache
    }
    val token = rememberSaveable { UUID.randomUUID().toString() }
    val selection = InlineRecreationSelection(selector, page, rules?.toList(), placeholderId)
    val entry = remember(cache, token, selection) {
        val version = if (GravitySDK.isInitialized) GravitySDK.instance.inlineUserIdentitySnapshot().inlineIdentityVersion else null
        cache.entry(token, selection, version)
    }
    val activity = inlineActivity(LocalContext.current)
    DisposableEffect(cache, token, entry, activity) {
        onDispose { if (activity?.isChangingConfigurations != true) cache.remove(token, entry) }
    }
    return entry
}
internal fun inlineActivity(context: Context): Activity? {
    var current = context
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val base = current.baseContext
        if (base === current) return null
        current = base
    }
    return current as? Activity
}
