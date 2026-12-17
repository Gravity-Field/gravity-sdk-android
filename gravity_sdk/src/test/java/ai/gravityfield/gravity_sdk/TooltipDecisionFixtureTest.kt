package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.network.toMap as wireMap
import ai.gravityfield.gravity_sdk.utils.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** The frozen cross-SDK file is input; no assertions may supply scenario setup. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk=[35], qualifiers="w400dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class TooltipDecisionFixtureTest(private val id:String,private val vectorJson:String) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name="{0}")
        fun vectors():List<Array<String>> {
            val fixture=JSONObject(TooltipDecisionFixtureTest::class.java.getResource("/tooltip/tooltip-decisions.json")!!.readText())
            check(fixture.getInt("schemaVersion")==2)
            val vectors=fixture.getJSONArray("vectors")
            val parameters=(0 until vectors.length()).map { i -> vectors.getJSONObject(i).let { arrayOf(it.getString("id"),it.toString()) } }
            check(parameters.size==119 && parameters.map { it[0] }.toSet().size==119) { "All 119 canonical IDs must remain unique" }
            // Release documentation is reviewed separately from executable SDK behaviour.
            return parameters.filter { JSONObject(it[1]).getString("kind") != "release-contract" }
        }
    }
    @Test fun everyCanonicalDecisionRuns() {
        val v=JSONObject(vectorJson)
        assertEquals(id,v.getString("id"))
                v.optJSONArray("requires")?.let { requirements ->
                    for(j in 0 until requirements.length()) check(requirements.getString(j)=="inAppPreparation") {
                        "Unknown required capability ${requirements.getString(j)}"
                    }
                }
                val input=v.getJSONObject("input");val expected=v.getJSONObject("expectedOutcome")
                when(v.getString("kind")) {
                    "geometry" -> geometry(input,expected)
                    "scenario" -> CanonicalTooltipScenario(input,expected).use { it.run() }
                    "drawing" -> CanonicalTooltipScenario.checkDrawing(input,expected)
                    "wire-contract" -> CanonicalTooltipScenario.checkWire(input,expected)
                    else -> error("Unknown canonical kind ${v.getString("kind")}")
                }
                println("CANONICAL PASS $id")
    }

    private fun geometry(input:JSONObject,expected:JSONObject) {
        val area=canonicalRect(input.getJSONObject("visibleArea"))
        val anchor=canonicalRect(input.getJSONObject("anchorRect"))
        val clip=input.optJSONObject("clipRect")?.let(::canonicalRect) ?: area
        val visible=anchor.intersect(clip)?.intersect(area)
        val eligible=visible!=null && visible.width*visible.height/(anchor.width*anchor.height)>=0.5
        val config=TooltipDecisionSettings.fromJson(input.getJSONObject("config").wireMap())
        val radius=input.getJSONObject("config").optJSONObject("frameUI")?.optJSONObject("container")?.optJSONObject("style")?.optDouble("cornerRadius",8.0) ?: 8.0
        var finalWidth=0.0
        fun height(width:Double):Double {
            val measurements=input.optJSONObject("bodyMeasurement")?.optJSONArray("heightByMaximumWidth")
            if(measurements!=null) {
                for(i in 0 until measurements.length()) {
                    val item=measurements.getJSONObject(i)
                    if(width<=item.getDouble("maximumWidth")) return item.getDouble("height")
                }
                error("No measurement for width $width")
            }
            return input.getJSONObject("bodyIntrinsicSize").getDouble("height")
        }
        val placement=if(eligible) TooltipDecisionGeometry.layout(visible!!,area,config,radius,input.optBoolean("rtl")) { w,h ->
            finalWidth=w;TooltipSize(w,minOf(h,height(w)))
        } else null
        val actual=JSONObject().put("shown",placement!=null)
        if(placement!=null) {
            actual.put("side",placement.direction).put("bodyFrame",canonicalBody(placement,config.arrowHeight))
                .put("arrowTip",JSONObject().put("x",placement.rect.x+placement.tipX).put("y",placement.rect.y+placement.tipY))
                .put("arrowWidth",config.arrowWidth).put("arrowHeight",config.arrowHeight)
                .put("measurementWidth",finalWidth).put("textWraps",height(finalWidth)>height(config.maxWidth))
            val body=actual.getJSONObject("bodyFrame")
            actual.put("contentScrollsVertically",height(finalWidth)>body.getDouble("height"))
        }
        canonicalAssert(expected,actual)
    }
}

internal fun canonicalRect(o:JSONObject)=TooltipRect(o.getDouble("x"),o.getDouble("y"),o.getDouble("width"),o.getDouble("height"))
internal fun TooltipRect.json()=JSONObject().put("x",x).put("y",y).put("width",width).put("height",height)
internal fun canonicalBody(p:TooltipPlacement,arrow:Double):JSONObject=p.rect.let { r -> when(p.direction) {
    "bottom" -> TooltipRect(r.x,r.y+arrow,r.width,r.height-arrow)
    "top" -> TooltipRect(r.x,r.y,r.width,r.height-arrow)
    "left" -> TooltipRect(r.x,r.y,r.width-arrow,r.height)
    else -> TooltipRect(r.x+arrow,r.y,r.width-arrow,r.height)
} }.json()

/** Recursive comparison rejects missing/unknown observations, uses tolerance only for geometry. */
internal fun canonicalAssert(expected:Any?,actual:Any?,path:String="outcome") {
    when(expected) {
        is JSONObject -> {
            check(actual is JSONObject) { "$path expected object, got $actual" }
            for(key in expected.keys()) {
                check(actual.has(key)) { "$path.$key has no production observation" }
                if(key=="trackingIfPerFrame" && actual.optBoolean("eventDrivenTracking")) {
                    assertFalse("Event-driven tracking has no recurring tick",actual.getBoolean(key))
                    continue
                }
                canonicalAssert(expected.get(key),actual.get(key),"$path.$key")
            }
        }
        is org.json.JSONArray -> {
            check(actual is org.json.JSONArray) { "$path expected array, got $actual" }
            assertEquals(path,expected.length(),actual.length())
            for(i in 0 until expected.length()) canonicalAssert(expected.get(i),actual.get(i),"$path[$i]")
        }
        is Number -> {
            check(actual is Number) { "$path expected number, got $actual" }
            val geometry=path.split('.').any { it in setOf("bodyFrame","arrowTip","arrowWidth","arrowHeight","measurementWidth","strokedSegments") }
            assertEquals(path,expected.toDouble(),actual.toDouble(),if(geometry) 0.5 else 0.0)
        }
        else -> assertEquals(path,expected,actual)
    }
}
