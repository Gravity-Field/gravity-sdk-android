package ai.gravityfield.gravity_sdk.models.internal

/** Flags belong to one loaded list, not to disposable/lazily rebuilt cards. */
internal class InlineListImpressions {
    private var ordinaryImpression = false
    @Synchronized fun claimOrdinaryImpression(): Boolean {
        if (ordinaryImpression) return false
        ordinaryImpression = true
        return true
    }
    private val impressions = mutableSetOf<String>()
    private val visible = mutableSetOf<String>()
    private val products = mutableMapOf<String, ai.gravityfield.gravity_sdk.ui.PresentationAnalytics>()
    @Synchronized fun productAnalytics(card: String) = products.getOrPut(card) { ai.gravityfield.gravity_sdk.ui.PresentationAnalytics() }
    @Synchronized fun frame(card: String): Boolean = impressions.add(card)
    @Synchronized fun visible(card: String, fraction: Double): Boolean =
        card in impressions && fraction.isFinite() && fraction >= 0.5 && visible.add(card)
}
