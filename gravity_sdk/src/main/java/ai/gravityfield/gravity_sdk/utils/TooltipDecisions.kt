package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.TooltipSettings
import kotlin.math.*

/** Only time without an eligible anchor consumes this response's pre-attachment budget. */
internal class TooltipPendingBudget {
    private var left=10_000L
    private var since:Long?=null
    fun remaining(now:Long)=(left-(since?.let { (now-it).coerceAtLeast(0) } ?: 0)).coerceAtLeast(0)
    fun resume(now:Long) { if(since==null) since=now }
    fun pause(now:Long) { left=remaining(now);since=null }
}

/** Resolve each live positioning field independently; the legacy parsing vectors remain unchanged. */
internal object TooltipDecisionSettings {
    fun fromJson(raw:Map<String,Any?>):TooltipSettings {
        val parsed=TooltipSettings.fromJson(raw)
        val positioning=raw["positioning"] as? Map<*,*>
        val sides=setOf("top","bottom","left","right")
        val direction=(positioning?.get("direction") as? String)?.takeIf { it in sides }
            ?: parsed.position.takeIf { it in sides } ?: "bottom"
        val alignment=(positioning?.get("alignment") as? String)?.takeIf { it in setOf("start","center","end") } ?: "center"
        val offset=positioning?.get("offset")?.let { (it as? Number)?.toDouble() ?: ParseUtils.parseDimension(it) }
            ?.takeIf { it.isFinite() && it>=0 } ?: parsed.distance
        return parsed.copy(direction=direction,alignment=alignment,offset=offset)
    }
}

/** D1–D3/D10: window coordinates, body margins exclude the arrow, offset ends at its tip. */
internal object TooltipDecisionGeometry {
    const val MARGIN = 16.0
    fun layout(anchor: TooltipRect, visibleArea: TooltipRect, config: TooltipSettings, radius: Double,
        rtl: Boolean, chosenSide: String? = null, heightLimitAtChoice: Double = 0.0, measure: (Double,Double)->TooltipSize): TooltipPlacement? {
        val a=anchor.intersect(visibleArea) ?: return null
        val safe=TooltipRect(visibleArea.x+MARGIN,visibleArea.y+MARGIN,
            max(0.0,visibleArea.width-2*MARGIN),max(0.0,visibleArea.height-2*MARGIN))
        if(safe.width<=0 || safe.height<=0) return null
        val baseWidth=min(config.maxWidth,safe.width)
        fun room(side:String)=max(0.0,TooltipGeometry.available(a,safe,side)-config.offset-config.arrowHeight)
        fun candidate(side:String): TooltipSize {
            val width=if(TooltipGeometry.vertical(side)) baseWidth else min(baseWidth,room(side))
            if(width<=0) return TooltipSize(0.0,0.0)
            return TooltipSize(width,measure(width,32_000.0).height)
        }
        fun fits(side:String,size:TooltipSize)=size.width>0 && size.height>0 &&
            (if(TooltipGeometry.vertical(side)) size.height<=room(side) else size.height<=safe.height)
        val side=chosenSide ?: run {
            val preferred=config.direction
            val opposite=TooltipGeometry.opposite(preferred)
            val first=candidate(preferred)
            val second=if(config.allowFlip) candidate(opposite) else first
            when {
                !config.allowFlip || fits(preferred,first)->preferred
                fits(opposite,second)->opposite
                room(opposite)>room(preferred)->opposite
                else->preferred
            }
        }
        val bodyWidth=if(TooltipGeometry.vertical(side)) baseWidth else min(baseWidth,room(side))
        // Keep the choice-time clamp when scrolling toward an edge, while allowing
        // actual content to grow into any extra room on the retained side.
        val currentHeightLimit=if(TooltipGeometry.vertical(side)) room(side) else safe.height
        val bodyHeightLimit=if(chosenSide==null) currentHeightLimit else max(currentHeightLimit,heightLimitAtChoice)
        if(bodyWidth<=0 || bodyHeightLimit<=0) return null
        val body=measure(bodyWidth,bodyHeightLimit)
        val height=min(bodyHeightLimit,body.height)
        if(height<=0) return null
        val alignment=if(rtl) when(config.alignment) { "start"->"end";"end"->"start";else->"center" } else config.alignment
        fun cross(low:Double,high:Double,size:Double,min:Double,max:Double):Double {
            val desired=when(alignment) { "start"->low;"end"->high-size;else->(low+high-size)/2 }
            return desired.coerceIn(min,kotlin.math.max(min,max-size))
        }
        val vertical=TooltipGeometry.vertical(side)
        val width=bodyWidth+if(vertical) 0.0 else config.arrowHeight
        val outerHeight=height+if(vertical) config.arrowHeight else 0.0
        val x=when(side) { "left"->a.x-config.offset-width;"right"->a.right+config.offset;else->cross(a.x,a.right,bodyWidth,safe.x,safe.right) }
        val y=when(side) { "top"->a.y-config.offset-outerHeight;"bottom"->a.bottom+config.offset;else->cross(a.y,a.bottom,height,safe.y,safe.bottom) }
        val extent=if(vertical) bodyWidth else height
        val low=max(0.0,radius)+config.arrowWidth/2
        val high=extent-low
        val centre=if(vertical) (a.x+a.right)/2-x else (a.y+a.bottom)/2-y
        val tip=if(low>high) extent/2 else centre.coerceIn(low,high)
        return TooltipPlacement(side,TooltipRect(x,y,width,outerHeight),
            if(vertical) tip else if(side=="left") width else 0.0,
            if(!vertical) tip else if(side=="top") outerHeight else 0.0)
    }
}

/** A hidden tooltip keeps its presentation owner, but never its visible-time timer. */
internal class TooltipVisibility {
    enum class Change { NONE, SHOW, HIDE, CLOSE_SILENTLY }
    var visible=false; private set
    var hiddenAt:Long?=null; private set
    fun update(eligible:Boolean,now:Long):Change {
        if(eligible) {
            hiddenAt=null
            if(!visible) { visible=true;return Change.SHOW }
        } else {
            if(hiddenAt==null) hiddenAt=now
            if(now-hiddenAt!!>=10_000) return Change.CLOSE_SILENTLY
            if(visible) { visible=false;return Change.HIDE }
        }
        return Change.NONE
    }
}

internal class TooltipStability(private val startedAt:Long) {
    private var last:TooltipRect?=null
    private var frames=0
    fun ready(anchor:TooltipRect,animating:Boolean,now:Long):Boolean {
        frames=if(last==anchor) frames+1 else 0
        last=anchor
        return now-startedAt>=3_000 || frames>=2 && !animating
    }
}
