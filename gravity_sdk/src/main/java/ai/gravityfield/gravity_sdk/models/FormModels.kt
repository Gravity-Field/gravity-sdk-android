package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.forms.FormText
import java.math.BigDecimal

/** Backend condition; malformed conditions are rejected rather than treated as always true. */
internal data class FormCondition private constructor(
    private val attribute: String?, private val operator: String?, private val value: Any?,
    private val all: List<FormCondition>?, private val any: List<FormCondition>?,
) {
    fun matches(state: Map<String, Any?>): Boolean {
        all?.let { return it.all { c -> c.matches(state) } }
        any?.let { return it.any { c -> c.matches(state) } }
        val actual = state[attribute]
        val equal = when {
            actual is Number && value is Number -> decimal(actual).compareTo(decimal(value)) == 0
            actual is String && value is String -> actual == value
            else -> false
        }
        return when(operator) {
            "equal" -> equal
            "not_equal" -> !equal
            "is_empty" -> actual == null || actual is String && FormText.trim(actual).isEmpty()
            "is_not_empty" -> actual != null && (actual !is String || FormText.trim(actual).isNotEmpty())
            else -> if (actual !is Number || value !is Number) false else {
                val n = decimal(actual).compareTo(decimal(value))
                when(operator) { "less" -> n < 0; "less_or_equal" -> n <= 0; "more" -> n > 0; "more_or_equal" -> n >= 0; else -> false }
            }
        }
    }
    companion object {
        private fun decimal(n: Number) = BigDecimal(n.toString())
        fun parse(json: Map<String, Any?>?): FormCondition? = try { requireNotNull(json); strict(json) } catch (_: IllegalArgumentException) { null }
        private fun strict(j: Map<String, Any?>): FormCondition {
            if (j.containsKey("all") || j.containsKey("any")) {
                require(!(j.containsKey("all") && j.containsKey("any")))
                require(!j.containsKey("attributeName") && !j.containsKey("operator"))
                val isAll = j.containsKey("all")
                val children = j[if(isAll) "all" else "any"] as? List<*> ?: errorField()
                require(children.isNotEmpty())
                val parsed = children.map { strict(it.formMap()) }
                return FormCondition(null,null,null, if(isAll) parsed else null, if(isAll) null else parsed)
            }
            val attribute = j.nonempty("attributeName")
            val op = j["operator"] as? String ?: errorField()
            require(op in setOf("equal","not_equal","less","less_or_equal","more","more_or_equal","is_empty","is_not_empty"))
            val v = j["value"]
            if (op != "is_empty" && op != "is_not_empty") require(v is String || v is Number && v.toDouble().isFinite())
            return FormCondition(attribute,op,v,null,null)
        }
    }
}

internal data class FormEffect(val effect: String, val url: String? = null, val urlType: FollowUrlType = FollowUrlType.BROWSER, val deeplink: String? = null, val step: Int? = null)
internal data class FormRoute(val condition: FormCondition, val effects: List<FormEffect>)
internal data class FormSubmit(val type: String, val name: String, val defaultEffects: List<FormEffect>, val routes: List<FormRoute>) {
    companion object {
        fun parse(j: Map<String, Any?>): FormSubmit {
            val event = j["event"].formMap()
            val defaults = effects(j["default"].formMap())
            val routes = if (!j.containsKey("routes")) emptyList() else (j["routes"] as? List<*> ?: errorField()).map {
                val route = it.formMap()
                FormRoute(FormCondition.parse(route["when"].formMap()) ?: errorField(), effects(route))
            }
            return FormSubmit(event.nonempty("type"),event.nonempty("name"),defaults,routes)
        }
        private fun effects(j: Map<String, Any?>): List<FormEffect> {
            val list = j["do"] as? List<*> ?: errorField()
            require(list.isNotEmpty())
            return list.mapIndexed { index, raw ->
                val e = raw.formMap()
                when(val kind = e["effect"]) {
                    "none", "close" -> FormEffect(kind as String)
                    "open_url", "follow_url" -> FormEffect("open_url",url=e.nonempty("url"),urlType=if(e["type"] == "webview") FollowUrlType.WEBVIEW else FollowUrlType.BROWSER)
                    "open_deeplink" -> FormEffect("open_deeplink",deeplink=e.nonempty("deeplink"))
                    "open_step" -> { require(index == list.lastIndex); FormEffect("open_step",step=e["step"].formInt()) }
                    else -> errorField()
                }
            }
        }
    }
}

internal data class FormOption(val value: Int, val onClick: OnClickModel?)
internal data class FormInput(
    val attributeName: String, val required: Boolean, val minLength: Int?, val maxLength: Int?,
    val placeholder: String?, val showCounter: Boolean, val options: List<FormOption>,
) {
    fun valid(value: Any?): Boolean {
        val empty = value == null || value is String && FormText.trim(value).isEmpty()
        if (empty) return !required && (minLength ?: 0) == 0
        return value !is String || FormText.count(FormText.trim(value)) >= (minLength ?: 0)
    }
    companion object {
        fun parse(j: Map<String, Any?>): FormInput {
            val name = j.nonempty("attributeName"); require(name != "submitted")
            fun bool(key: String, default: Boolean): Boolean = if(j.containsKey(key)) j[key] as? Boolean ?: errorField() else default
            val required = bool("required",false)
            val rating = j["type"] in listOf("option-select","optionSelect","option_select")
            if (rating) {
                require(j["displayFormat"] == "rating" && (!j.containsKey("selectMode") || j["selectMode"] == "single"))
                val options = j["options"] as? List<*> ?: errorField(); require(options.size == 5)
                val parsed = options.mapIndexed { i, raw ->
                    val o = raw.formMap(); val v = o["value"].formInt(); require(v == i+1)
                    val action = (o["onClick"] as? Map<*, *>)?.let { OnClickModel.fromJson(it.formMap()) }?.takeIf { it.action == Action.SUBMIT_FORM }
                    FormOption(v,action)
                }
                return FormInput(name,required,null,null,null,false,parsed)
            }
            val min = if(j.containsKey("minLength")) j["minLength"].formInt().also { require(it >= 0) }.takeIf { it > 0 } else null
            val max = if(j.containsKey("maxLength")) j["maxLength"].formInt().also { require(it > 0) } else null
            require(min == null || max == null || min <= max)
            val placeholder = if(j.containsKey("placeholder")) j["placeholder"] as? String ?: errorField() else null
            return FormInput(name,required,min,max,placeholder,bool("showCounter",true),emptyList())
        }
    }
}

internal fun errorField(): Nothing = throw IllegalArgumentException("Malformed form field")
@Suppress("UNCHECKED_CAST")
internal fun Any?.formMap(): Map<String, Any?> = (this as? Map<*, *>)?.takeIf { it.keys.all { k -> k is String } } as? Map<String, Any?> ?: errorField()
internal fun Map<String, Any?>.nonempty(key: String) = (this[key] as? String)?.takeIf { it.isNotEmpty() } ?: errorField()
internal fun Any?.formInt(): Int {
    require(this is Byte || this is Short || this is Int || this is Long)
    val n = (this as Number).toLong(); require(n in Int.MIN_VALUE..Int.MAX_VALUE)
    return n.toInt()
}
