package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.TooltipSettings
import kotlin.math.*

internal data class TooltipSize(val width: Double,val height: Double)
internal data class TooltipRect(val x: Double,val y: Double,val width: Double,val height: Double) {
    val right get()=x+width
    val bottom get()=y+height
    fun intersect(other: TooltipRect): TooltipRect? {
        val left=max(x,other.x); val top=max(y,other.y)
        val w=min(right,other.right)-left; val h=min(bottom,other.bottom)-top
        return if(width>0 && height>0 && w>0 && h>0) TooltipRect(left,top,w,h) else null
    }
}
internal data class TooltipPlacement(val direction: String,val rect: TooltipRect,val tipX: Double,val tipY: Double)
internal data class TooltipMeasurement(val direction: String,val outer: TooltipSize,val preferred: TooltipSize)

/** Legacy shared-fixture compatibility only for side/measure/place. Live layout uses TooltipDecisionGeometry.
 * The vertical/opposite/available arithmetic helpers are also shared with the live layout. */
internal object TooltipGeometry {
    fun vertical(side: String)=side=="top" || side=="bottom"
    fun opposite(side: String)=when(side) { "top"->"bottom"; "left"->"right"; "right"->"left"; else->"top" }
    fun available(a: TooltipRect,s: TooltipRect,side: String)=when(side) { "top"->a.y-s.y; "left"->a.x-s.x; "right"->s.right-a.right; else->s.bottom-a.bottom }
    fun side(a: TooltipRect,s: TooltipRect,preferred: TooltipSize,c: TooltipSettings): String {
        val side=c.direction; val opposite=opposite(side)
        val need=(if(vertical(side)) preferred.height else preferred.width)+c.offset
        val first=available(a,s,side); val second=available(a,s,opposite)
        return if(!c.allowFlip || first>=need) side else if(second>=need || second>first) opposite else side
    }
    fun measure(anchor: TooltipRect,safe: TooltipRect,c: TooltipSettings,body: (Double,Double)->TooltipSize): TooltipMeasurement {
        val extension=max(0.0,c.arrowHeight-1)
        val vertical=vertical(c.direction)
        val width=min(c.maxWidth,max(0.0,safe.width-if(vertical) 0.0 else extension))
        val height=max(0.0,safe.height-if(vertical) extension else 0.0)
        fun outer(size: TooltipSize,side: String)=TooltipSize(size.width+if(vertical(side)) 0.0 else extension,size.height+if(vertical(side)) extension else 0.0)
        val first=body(width,height)
        val preferred=outer(first,c.direction)
        val a=anchor.intersect(safe) ?: anchor
        val selected=side(a,safe,preferred,c)
        val main=max(0.0,available(a,safe,selected)-c.offset-extension)
        val w=if(vertical(selected)) width else min(width,main)
        val h=if(vertical(selected)) min(height,main) else height
        val measured=if(w!=width || h!=height) body(w,h) else first
        return TooltipMeasurement(selected,outer(TooltipSize(min(w,measured.width),min(h,measured.height)),selected),preferred)
    }
    fun place(anchor: TooltipRect,safe: TooltipRect,size: TooltipSize,preferred: TooltipSize,c: TooltipSettings,radius: Double=8.0): TooltipPlacement? {
        val a=anchor.intersect(safe) ?: return null
        val side=side(a,safe,preferred,c)
        val extension=max(0.0,c.arrowHeight-1)
        val space=available(a,safe,side)-c.offset
        if(space<=0 || space-extension<24) return null
        val vertical=vertical(side)
        val w=min(size.width,if(vertical) safe.width else space)
        val h=min(size.height,if(vertical) space else safe.height)
        fun cross(low: Double,high: Double,extent: Double,safeLow: Double,safeHigh: Double): Double {
            val raw=when(c.alignment) { "start"->low; "end"->high-extent; else->(low+high-extent)/2 }
            return raw.coerceIn(safeLow,max(safeLow,safeHigh-extent))
        }
        val x=when(side) { "left"->a.x-c.offset-w; "right"->a.right+c.offset; else->cross(a.x,a.right,w,safe.x,safe.right) }
        val y=when(side) { "top"->a.y-c.offset-h; "bottom"->a.bottom+c.offset; else->cross(a.y,a.bottom,h,safe.y,safe.bottom) }
        val extent=if(vertical) w else h
        val low=radius+c.arrowWidth; val high=extent-radius-c.arrowWidth
        val center=if(vertical) (a.x+a.right)/2-x else (a.y+a.bottom)/2-y
        val tip=if(low>high) extent/2 else when(c.arrowAlignment) { "start"->low; "end"->high; else->center.coerceIn(low,high) }
        return TooltipPlacement(side,TooltipRect(x,y,w,h),if(vertical) tip else if(side=="left") w else 0.0,if(!vertical) tip else if(side=="top") h else 0.0)
    }
}
