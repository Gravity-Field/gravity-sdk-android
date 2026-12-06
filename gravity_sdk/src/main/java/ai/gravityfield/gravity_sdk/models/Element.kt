package ai.gravityfield.gravity_sdk.models

class Element private constructor(
    val type: ElementType,
    val text: String?,
    val src: String?,
    val onClick: OnClickModel?,
    val itemCard: ItemCard?,
    val style: Style,
    internal val formInput: FormInput?,
    internal val visibleWhen: FormCondition?,
    internal val formStyle: Map<String, Any?>,
) {
    // Keep the original constructor and copy descriptors for existing compiled clients.
    constructor(type: ElementType, text: String?, src: String?, onClick: OnClickModel?, itemCard: ItemCard?, style: Style) :
        this(type,text,src,onClick,itemCard,style,null,null,emptyMap())

    fun copy(type: ElementType = this.type, text: String? = this.text, src: String? = this.src,
        onClick: OnClickModel? = this.onClick, itemCard: ItemCard? = this.itemCard, style: Style = this.style): Element =
        Element(type,text,src,onClick,itemCard,style,formInput,visibleWhen,formStyle)
    // Preserve the original data-model ABI while keeping parsed form metadata private to the SDK.
    operator fun component1(): ElementType = type
    operator fun component2(): String? = text
    operator fun component3(): String? = src
    operator fun component4(): OnClickModel? = onClick
    operator fun component5(): ItemCard? = itemCard
    operator fun component6(): Style = style
    override fun equals(other: Any?): Boolean = this === other || other is Element && type == other.type && text == other.text && src == other.src && onClick == other.onClick && itemCard == other.itemCard && style == other.style && formInput == other.formInput && visibleWhen == other.visibleWhen && formStyle == other.formStyle
    override fun hashCode(): Int = listOf(type,text,src,onClick,itemCard,style).fold(0) { hash, value -> 31 * hash + (value?.hashCode() ?: 0) }
    override fun toString(): String = "Element(type=$type, text=$text, src=$src, onClick=$onClick, itemCard=$itemCard, style=$style)"

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): Element {
            if (!hasFormFields(json)) return parse(json)
            return try { parse(json) } catch (_: RuntimeException) {
                ai.gravityfield.gravity_sdk.utils.Logger.i("Forms", "Malformed element demoted")
                unknown()
            }
        }

        internal fun hasFormFields(json: Map<String, Any?>): Boolean =
            ElementType.fromString(json["type"] as? String ?: "") in listOf(ElementType.TEXT_INPUT, ElementType.OPTION_SELECT) ||
                json.containsKey("visibleWhen") || json.containsKey("attributeName") || json["action"] == "submit_form" ||
                (json["onClick"] as? Map<*, *>)?.get("action") == "submit_form"

        @Suppress("UNCHECKED_CAST")
        private fun parse(json: Map<String, Any?>): Element {
                val type=ElementType.fromString(json["type"] as String)
                return Element(
                type = type,
                text = json["text"] as? String,
                src = json["src"] as? String,
                onClick = if (json["onClick"] != null) OnClickModel.fromJson(json["onClick"] as Map<String, Any?>) else null,
                itemCard = if (json["itemCard"] != null) ItemCard.fromJson(json["itemCard"] as Map<String, Any?>) else null,
                style = if (json["style"] != null) Style.fromJson(json["style"] as Map<String, Any?>) else Style.empty,
                formInput = if(type == ElementType.TEXT_INPUT || type == ElementType.OPTION_SELECT) FormInput.parse(json) else null,
                visibleWhen = if(json.containsKey("visibleWhen")) FormCondition.parse(json["visibleWhen"].formMap()) ?: errorField() else null,
                formStyle = if(type == ElementType.OPTION_SELECT) (json["style"] as? Map<*, *>)?.formMap().orEmpty() else emptyMap(),
            )
        }
        internal fun unknown() = Element(ElementType.UNKNOWN,null,null,null,null,Style.empty)
    }
}

enum class ElementType {
    IMAGE,
    TEXT,
    WEBVIEW,
    BUTTON,
    SPACER,
    PRODUCTS_CONTAINER,
    ITEMS_CONTAINER,
    UNKNOWN,
    TEXT_INPUT,
    OPTION_SELECT;

    companion object {
        fun fromString(type: String): ElementType {
            return when (type) {
                "text-input", "textInput", "text_input" -> TEXT_INPUT
                "option-select", "optionSelect", "option_select" -> OPTION_SELECT
                "image" -> IMAGE
                "text" -> TEXT
                "button" -> BUTTON
                "webview" -> WEBVIEW
                "spacer" -> SPACER
                "productsContainer", "products-container", "products_container" -> PRODUCTS_CONTAINER
                "itemsContainer", "items-container", "items_container" -> ITEMS_CONTAINER
                else -> UNKNOWN
            }
        }
    }
}

class OnClickModel private constructor(
    val action: Action,
    val copyData: String?,
    val step: Int?,
    val itemId: String?,
    val url: String?,
    val type: FollowUrlType?,
    val deeplink: String?,
    val closeOnClick: Boolean,
    internal val submitForm: FormSubmit?,
) {
    constructor(action: Action, copyData: String?, step: Int?, itemId: String?, url: String?, type: FollowUrlType?, deeplink: String?, closeOnClick: Boolean) :
        this(action,copyData,step,itemId,url,type,deeplink,closeOnClick,null)

    fun copy(action: Action = this.action, copyData: String? = this.copyData, step: Int? = this.step,
        itemId: String? = this.itemId, url: String? = this.url, type: FollowUrlType? = this.type,
        deeplink: String? = this.deeplink, closeOnClick: Boolean = this.closeOnClick): OnClickModel =
        OnClickModel(action,copyData,step,itemId,url,type,deeplink,closeOnClick,submitForm)
    // Preserve the original data-model ABI while keeping parsed form metadata private to the SDK.
    operator fun component1(): Action = action
    operator fun component2(): String? = copyData
    operator fun component3(): Int? = step
    operator fun component4(): String? = itemId
    operator fun component5(): String? = url
    operator fun component6(): FollowUrlType? = type
    operator fun component7(): String? = deeplink
    operator fun component8(): Boolean = closeOnClick
    override fun equals(other: Any?): Boolean = this === other || other is OnClickModel && action == other.action && copyData == other.copyData && step == other.step && itemId == other.itemId && url == other.url && type == other.type && deeplink == other.deeplink && closeOnClick == other.closeOnClick && submitForm == other.submitForm
    override fun hashCode(): Int = listOf(action,copyData,step,itemId,url,type,deeplink,closeOnClick).fold(0) { hash, value -> 31 * hash + (value?.hashCode() ?: 0) }
    override fun toString(): String = "OnClickModel(action=$action, copyData=$copyData, step=$step, itemId=$itemId, url=$url, type=$type, deeplink=$deeplink, closeOnClick=$closeOnClick)"

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): OnClickModel {
            val isSubmit = json["action"] == "submit_form"
            return try {
                val submit=if(isSubmit) {
                    if(json.containsKey("closeOnClick")) require(json["closeOnClick"] is Boolean)
                    FormSubmit.parse(json)
                } else null
                OnClickModel(
                action = Action.fromString(json["action"] as? String ?: ""),
                copyData = json["copyData"] as? String,
                step = (json["step"] as? Number)?.toInt(),
                itemId = json["itemId"] as? String,
                url = json["url"] as? String,
                type = FollowUrlType.fromString(json["type"] as? String),
                deeplink = json["deeplink"] as? String,
                closeOnClick = json["closeOnClick"] as? Boolean ?: true,
                submitForm = submit,
            ) } catch (_: IllegalArgumentException) {
                OnClickModel(Action.UNKNOWN,null,null,null,null,null,null,false)
            }
        }
    }
}

enum class FollowUrlType {
    BROWSER,
    WEBVIEW;

    companion object {
        fun fromString(value: String?): FollowUrlType? {
            return when (value) {
                "browser" -> BROWSER
                "webview" -> WEBVIEW
                else -> BROWSER
            }
        }
    }
}
