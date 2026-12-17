package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.models.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** One displayed campaign. All state is confined to the UI thread. No input is persisted. */
internal class FormSession(val pageContext: PageContext) {
    var state: Map<String, Any?> by mutableStateOf(emptyMap())
        private set
    var isSubmitting by mutableStateOf(false)
        private set
    var finished by mutableStateOf(false)
        private set
    var finishReason: String? = null
        private set
    var owner: Any? = null
    private var acceptedSubmit = false
    private var currentStepHasForms = false
    private var stepGeneration = 0L
    val protectsUnknownAction: Boolean get() = !acceptedSubmit || currentStepHasForms || isSubmitting
    fun showStep(content: CampaignContent) {
        currentStepHasForms = containsForms(content)
        if (currentStepHasForms || content.deliveryMethod == DeliveryMethod.SNACK_BAR) acceptedSubmit = false
        stepGeneration++
    }
    fun edit(name: String, value: Any?) {
        if (isSubmitting || finished || name == "submitted") return
        if (state[name] != value) acceptedSubmit = false
        state = state + (name to value)
    }
    fun visible(element: Element) = element.visibleWhen?.matches(state) ?: true
    fun visibleInputs(elements: List<Element>) = elements.filter { visible(it) && it.formInput != null }
    fun valid(elements: List<Element>) = !isSubmitting && !finished && visibleInputs(elements).all { it.formInput!!.valid(state[it.formInput!!.attributeName]) }
    fun finish(reason: String): Boolean {
        if (finished) return false
        finished = true; finishReason = reason
        return true
    }
    suspend fun submit(
        action: FormSubmit, elements: List<Element>, campaignId: String?, experienceId: String?,
        track: () -> Unit, emit: (CustomEvent) -> Unit, close: suspend () -> Unit,
        navigate: (FormEffect) -> Unit, step: suspend (Int) -> Unit,
        report: () -> Unit = {},
    ) {
        if (!valid(elements)) return
        val snapshot = visibleInputs(elements).associate { it.formInput!!.attributeName to state[it.formInput!!.attributeName] }
        val event = event(action,snapshot,campaignId,experienceId)
        val effects = action.routes.firstOrNull { it.condition.matches(snapshot) }?.effects ?: action.defaultEffects
        isSubmitting = true
        state = state + ("submitted" to "true")
        try {
            try { track() } catch (_: Exception) { report() }
            try { emit(event) } catch (_: Exception) { report() }
            acceptedSubmit = true
            for (effect in effects) {
                if (finished) break
                when(effect.effect) {
                    "none" -> Unit
                    "open_step" -> {
                        val previousStep = stepGeneration
                        step(effect.step!!)
                        // A missing or rejected destination leaves the form editable.
                        if (previousStep == stepGeneration) acceptedSubmit = false
                    }
                    else -> {
                        if (finish("submitted")) {
                            close()
                            if(effect.effect != "close") navigate(effect)
                        }
                        break
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { acceptedSubmit = false; throw e }
        catch (_: Exception) { acceptedSubmit = false; report() }
        finally { isSubmitting = false }
    }
    companion object {
        fun event(action: FormSubmit, snapshot: Map<String, Any?>, campaignId: String?, experienceId: String?): CustomEvent = CustomEvent(
            action.type,action.name,
            snapshot.filterKeys { it != "submitted" }.mapValues { (_,v) -> when(v) {
                null -> ""
                is Number -> numberString(v)
                else -> v.toString()
            } } + listOfNotNull(campaignId?.let {"campaignId" to it},experienceId?.let {"experienceId" to it}).toMap()
        )
        private fun numberString(value: Number): String {
            if((value is Double || value is Float) && !value.toDouble().isFinite()) return value.toString()
            val decimal=BigDecimal(value.toString()).stripTrailingZeros()
            if(decimal.scale() <= 0) return decimal.toPlainString()
            if(value !is Double && value !is Float) return decimal.toString().replace("E","e")
            // Pick the closest shortest decimal that round-trips, including subnormal values.
            // This avoids Java's exponent thresholds and legacy Double.MIN_VALUE spelling.
            val exact=BigDecimal(value.toDouble())
            for(precision in 1..if(value is Float) 9 else 17) {
                val candidates=listOf(RoundingMode.FLOOR,RoundingMode.CEILING).map {
                    exact.round(MathContext(precision,it)).stripTrailingZeros()
                }.filter {
                    if(value is Float) it.toFloat().toRawBits() == value.toRawBits()
                    else it.toDouble().toRawBits() == value.toDouble().toRawBits()
                }
                val chosen=candidates.minWithOrNull(compareBy<BigDecimal> {it.subtract(exact).abs()}
                    .thenBy {it.unscaledValue().testBit(0)})
                if(chosen != null) return chosen.toString().replace("E","e")
            }
            return decimal.toString().replace("E","e")
        }
        fun containsForms(content: CampaignContent) = content.variables?.elements.orEmpty().any { it.formInput != null || it.type == ElementType.BUTTON && it.onClick?.action == Action.SUBMIT_FORM }
    }
}
