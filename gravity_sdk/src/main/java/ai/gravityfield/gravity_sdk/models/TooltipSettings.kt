package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.utils.ParseUtils
import androidx.compose.ui.graphics.Color

/** Internal legacy decoding for the original shared fixtures. Live rendering resolves D-rules in TooltipDecisionSettings. */
internal data class TooltipSettings(
    val position: String = "auto",
    val arrowPosition: String = "center",
    val distance: Double = 8.0,
    val arrowSize: Double = 8.0,
    val dismissOnTapOutside: Boolean = true,
    val autoDismissSeconds: Double = 0.0,
    val showBackdrop: Boolean = false,
    val backdropColor: Color = Color(0x4d000000),
    val maxWidth: Double = 280.0,
    val direction: String = "bottom",
    val alignment: String = "center",
    val offset: Double = 8.0,
    val allowFlip: Boolean = true,
    val arrowWidth: Double = 16.0,
    val arrowHeight: Double = 8.0,
    val arrowAlignment: String = "center",
    val arrowColor: Color? = null,
) {
    companion object {
        fun fromJson(variables: Map<String, Any?>): TooltipSettings {
            val c=variables["tooltipConfig"] as? Map<*, *> ?: emptyMap<Any,Any>()
            val p=variables["positioning"] as? Map<*, *>
            val arrow=(variables["frameUI"] as? Map<*, *>)?.get("arrow") as? Map<*, *>
            fun enum(value: Any?, valid: List<String>, fallback: String)=(value as? String)?.takeIf { it in valid } ?: fallback
            fun dimension(value: Any?, fallback: Double, zero: Boolean=false): Double =
                ((value as? Number)?.toDouble() ?: ParseUtils.parseDimension(value))?.takeIf { it.isFinite() && (it>0 || zero && it==0.0) } ?: fallback
            val sides=listOf("top","bottom","left","right")
            val aligns=listOf("start","center","end")
            val position=enum(c["position"],sides+"auto","auto")
            val align=enum(c["arrowPosition"],aligns,"center")
            val distance=dimension(c["distanceFromAnchor"],8.0,true)
            val arrowSize=dimension(c["arrowSize"],8.0)
            return TooltipSettings(
                position,align,distance,arrowSize,c["dismissOnTapOutside"] as? Boolean ?: true,
                dimension(c["autoDismissSeconds"],0.0),c["showBackdrop"] as? Boolean ?: false,
                ParseUtils.parseColor(c["backdropColor"]) ?: Color(0x4d000000),dimension(c["maxWidth"],280.0),
                if(p != null) enum(p["direction"],sides,"bottom") else position.takeUnless { it=="auto" } ?: "bottom",
                if(p != null) enum(p["alignment"],aligns,"center") else align,
                if(p != null) dimension(p["offset"],8.0,true) else distance,
                p?.get("allowFlip") as? Boolean ?: true,
                dimension(arrow?.get("width"),arrowSize*2),dimension(arrow?.get("height"),arrowSize),
                if(arrow != null) enum(arrow["alignment"],aligns,"center") else align,
                ParseUtils.parseColor(arrow?.get("color")),
            )
        }
    }
}
