package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.RtRule
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Compile coverage for both feature inputs and every existing call shape. */
@Composable
internal fun inlineCombinedApiCompileFixture(page: PageContext, rules: List<RtRule>?, placeholderId: String?) {
    GravityInlineCompose(Modifier, "slot", page, null)
    GravityInlineCompose(Modifier, "slot", page, null, rules = rules)
    GravityInlineCompose(Modifier, "slot", page, null, placeholderId = placeholderId)
    GravityInlineCompose(Modifier, "slot", page, null, rules)
    GravityInlineCompose(Modifier, "slot", page, null, null)
    GravityInlineCompose(Modifier, "slot", page, null, rules = rules, placeholderId = placeholderId)
    GravityInlineCompose(Modifier, "slot", page, null, rules = null, placeholderId = null)
}
