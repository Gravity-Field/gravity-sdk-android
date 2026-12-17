package ai.gravityfield.gravity_sdk.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * UI-thread analytics memory of one SDK in-app presentation. It outlives the composition, so a
 * configuration recreation that remounts the same showing does not report it a second time.
 */
internal class PresentationAnalytics {
    private var impressionClaimed = false
    private val gridProducts = mutableMapOf<String, MutableSet<ProductImpressionIdentity>>()
    private val rowProducts = mutableMapOf<String, MutableSet<ProductImpressionIdentity>>()

    /** True only for the first content impression of this presentation. */
    fun claimImpression(): Boolean {
        if (impressionClaimed) return false
        impressionClaimed = true
        return true
    }

    /** Grid cells report once per presentation, across remounts. */
    fun gridProducts(contentId: String): MutableSet<ProductImpressionIdentity> = gridProducts.getOrPut(contentId) { mutableSetOf() }

    /** Row cells, like grid cells, report once per slot ID and content in this presentation. */
    fun rowProducts(contentId: String): MutableSet<ProductImpressionIdentity> = rowProducts.getOrPut(contentId) { mutableSetOf() }

    /** A host remount retains this showing's content and product claims. */
    fun remounted() = Unit
}

internal val LocalPresentationAnalytics = compositionLocalOf<PresentationAnalytics?> { null }

internal sealed interface ProductImpressionIdentity {
    data class SlotId(val value: String) : ProductImpressionIdentity
    data class Index(val value: Int) : ProductImpressionIdentity
}
