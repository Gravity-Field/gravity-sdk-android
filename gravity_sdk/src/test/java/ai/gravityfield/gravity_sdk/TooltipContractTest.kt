package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.*
import androidx.compose.ui.graphics.toArgb
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TooltipContractTest {
    private fun vectors(name: String) = JSONObject(javaClass.getResource("/tooltip/$name.json")!!.readText()).getJSONArray("vectors")
    @Test fun tooltipToleranceDoesNotRelaxOrdinaryFrameDecoding() {
        for (frame in listOf("broken", mapOf("container" to "broken"), emptyMap<String,Any?>())) {
            try { Variables.fromJson(mapOf("frameUI" to frame)); fail("Ordinary malformed frame must still reject") }
            catch (_: ClassCastException) { }
            catch (_: NullPointerException) { }
        }
    }

    @Test fun sharedGeometryVectors() {
        val vs = vectors("tooltip-geometry")
        for (i in 0 until vs.length()) {
            val v=vs.getJSONObject(i); val input=v.getJSONObject("input"); val expected=v.getJSONObject("expectedOutcome")
            val config=TooltipSettings.fromJson(input.toMap())
            fun rect(o: JSONObject)=TooltipRect(o.getDouble("x"),o.getDouble("y"),o.getDouble("width"),o.getDouble("height"))
            fun size(o: JSONObject)=TooltipSize(o.getDouble("width"),o.getDouble("height"))
            val screen=input.getJSONObject("screen"); val safe=input.getJSONObject("safeArea")
            val safeRect=TooltipRect(safe.getDouble("left"),safe.getDouble("top"),screen.getDouble("width")-safe.getDouble("left")-safe.getDouble("right"),screen.getDouble("height")-safe.getDouble("top")-safe.getDouble("bottom"))
            val arrow=input.getJSONObject("arrow")
            val result=TooltipGeometry.place(rect(input.getJSONObject("anchorRect")),safeRect,size(input.getJSONObject("tooltipSize")),size(input.getJSONObject("preferredMeasuredSize")),config.copy(arrowWidth=arrow.getDouble("width"),arrowHeight=arrow.getDouble("height"),arrowAlignment=arrow.getString("alignment")),arrow.getDouble("cornerRadius"))
            assertEquals(v.getString("id"),expected.getBoolean("shown"),result != null)
            if(result != null) {
                assertEquals(v.getString("id"), expected.getString("direction"),result.direction)
                val r=rect(expected.getJSONObject("rect"))
                assertEquals(r.x,result.rect.x,0.001); assertEquals(r.y,result.rect.y,0.001)
                assertEquals(r.width,result.rect.width,0.001); assertEquals(r.height,result.rect.height,0.001)
                val tip=expected.getJSONObject("arrow").getJSONObject("tipInTooltip")
                assertEquals(tip.getDouble("x"),result.tipX,0.001); assertEquals(tip.getDouble("y"),result.tipY,0.001)
            }
        }
    }
    @Test fun sharedParsingVectors() {
        val vs=vectors("tooltip-parsing")
        for(i in 0 until vs.length()) {
            val v=vs.getJSONObject(i); val input=v.getJSONObject("input").toMap(); val variables=Variables.fromJson(input); val c=variables.tooltipSettings
            assertEquals(input,variables.raw)
            assertEquals(DeliveryMethod.TOOLTIP,DeliveryMethod.fromString("tooltip"))
            val e=v.getJSONObject("expectedOutcome").getJSONObject("effective")
            assertEquals(v.getString("id"),e.getString("position"),c.position)
            assertEquals(e.getString("arrowPosition"),c.arrowPosition)
            assertEquals(e.getDouble("distanceFromAnchor"),c.distance,0.0); assertEquals(e.getDouble("arrowSize"),c.arrowSize,0.0)
            assertEquals(e.getBoolean("dismissOnTapOutside"),c.dismissOnTapOutside); assertEquals(e.getBoolean("showBackdrop"),c.showBackdrop)
            val backdropArgb=c.backdropColor.toArgb()
            assertEquals(e.getString("backdropColor"),"#%08x".format((backdropArgb shl 8) or (backdropArgb ushr 24)))
            assertEquals(e.getDouble("autoDismissSeconds"),c.autoDismissSeconds,0.0); assertEquals(e.getDouble("maxWidth"),c.maxWidth,0.0)
            assertEquals(e.getString("effectivePosition"),c.direction); assertEquals(e.getString("effectiveAlignment"),c.alignment)
            assertEquals(e.getDouble("effectiveOffset"),c.offset,0.0); assertEquals(e.getBoolean("allowFlip"),c.allowFlip)
            val a=e.getJSONObject("arrow"); assertEquals(a.getDouble("width"),c.arrowWidth,0.0); assertEquals(a.getDouble("height"),c.arrowHeight,0.0); assertEquals(a.getString("alignment"),c.arrowAlignment)
            if(a.isNull("color")) assertNull(c.arrowColor) else assertEquals(ParseUtils.parseColor(a.get("color")),c.arrowColor)
        }
    }
    @Test fun renderabilityRejectsEmptyContainersAndKeepsUsableItemsPlaceholders() {
        fun element(type: ElementType,card: ItemCard?=null,style: Style=Style.empty)=Element(type,"Content",null,null,card,style)
        fun content(element: Element,products: Products?=null,items: List<Item>?=null)=CampaignContent("root",null,DeliveryMethod.TOOLTIP,"native",null,
            Variables(null,listOf(element),null,null,null,null),products,items,null,null)
        val products=element(ElementType.PRODUCTS_CONTAINER)
        assertFalse(content(products).hasRenderableTooltipElements())
        assertFalse(content(products,Products("strategy",false,"title",emptyList(),1,1)).hasRenderableTooltipElements())
        assertTrue(content(products,Products("strategy",false,"title",listOf(Slot(mapOf("sku" to "a"),false,1,"slot",null)),1,1)).hasRenderableTooltipElements())
        val items=listOf(Item("item",emptyMap()))
        assertFalse(content(element(ElementType.ITEMS_CONTAINER),items=items).hasRenderableTooltipElements())
        val card=ItemCard(Template(null,listOf(element(ElementType.TEXT))))
        assertFalse(content(element(ElementType.ITEMS_CONTAINER,card)).hasRenderableTooltipElements())
        assertFalse(content(element(ElementType.ITEMS_CONTAINER,card),items=emptyList()).hasRenderableTooltipElements())
        assertTrue(content(element(ElementType.ITEMS_CONTAINER,card),items=items).hasRenderableTooltipElements())
        assertTrue(content(element(ElementType.ITEMS_CONTAINER,card,Style(size=GravitySize(null,40.0))),items=emptyList()).hasRenderableTooltipElements())
        for(type in listOf(ElementType.SPACER,ElementType.UNKNOWN,ElementType.TEXT_INPUT,ElementType.OPTION_SELECT)) {
            assertFalse(content(element(type)).hasRenderableTooltipElements())
        }
    }

    @Test fun twoPassMeasurementFixtures() {
        val vs=vectors("tooltip-measurement")
        for(i in 0 until vs.length()) {
            val v=vs.getJSONObject(i); val input=v.getJSONObject("input"); val expected=v.getJSONObject("expectedOutcome")
            val limits=mutableListOf<Double>(); var call=0
            val responses=input.optJSONArray("measureResponses")
            val result=TooltipGeometry.measure(
                if(responses != null) TooltipRect(180.0,300.0,40.0,40.0) else TooltipRect(0.0,0.0,0.0,0.0),
                TooltipRect(0.0,0.0,if(responses != null) 400.0 else input.getDouble("safeWidth"),if(responses != null) 800.0 else input.getDouble("safeHeight")),
                TooltipSettings(direction=input.getString("direction")),
            ) { width,height ->
                limits += width
                val r=responses?.getJSONObject(call++) ?: input.getJSONObject("measuredBody")
                TooltipSize(r.optDouble("bodyWidth",r.optDouble("width")), minOf(height,r.optDouble("bodyHeight",r.optDouble("height"))))
            }
            if(responses != null) {
                assertEquals(listOf(280.0,165.0),limits); assertEquals(expected.getString("selectedSide"),result.direction)
                assertEquals(172.0,result.outer.width,0.0); assertEquals(140.0,result.outer.height,0.0)
            } else { assertEquals(280.0,limits.first(),0.0); assertEquals(300.0,result.outer.height,0.0) }
        }
    }
}
