package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.toRawMap
import kotlinx.coroutines.test.runCurrent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FormFixturesTest {
    private fun vectors(name: String): List<JSONObject> {
        val a = JSONArray(javaClass.getResource("/feature-parity/$name.json")!!.readText())
        return (0 until a.length()).map { a.getJSONObject(it) }
    }
    @Test fun conditions() {
        vectors("condition_vectors").forEach { v ->
            val c = FormCondition.parse(v.optJSONObject("condition")?.toRawMap())
            val e = v.getJSONObject("expectedOutcome")
            assertTrue(v.getString("id"),e.keys().asSequence().all {it in setOf("parsed","result")})
            assertEquals(v.getString("id"), e.getBoolean("parsed"), c != null)
            assertEquals(v.getString("id"),e.opt("result").takeUnless {it == JSONObject.NULL},c?.matches(v.getJSONObject("state").toRawMap()))
        }
    }
    @Test fun parsing() {
        vectors("form_parsing_vectors").forEach { v ->
            val source = v.getJSONObject("input")
            val rawInput = if(source.has("rawJson")) source.getString("rawJson") else source.toString()
            val input = JSONObject(rawInput).toRawMap()
            val e = v.getJSONObject("expectedOutcome")
            val supported=setOf("action","routes","closeOnClick","throws","type","required","renders","minLength","maxLength","optionsOnClick","accepted","demoted","style")
            assertTrue(v.getString("id"),e.keys().asSequence().all { it in supported })
            if (v.getString("kind") == "onClick") {
                val parsed=runCatching {OnClickModel.fromJson(input)}
                if(e.has("throws")) assertEquals(v.getString("id"),e.getBoolean("throws"),parsed.isFailure)
                val click=parsed.getOrThrow()
                if(e.has("demoted")) assertEquals(e.getBoolean("demoted"),click.action==Action.UNKNOWN)
                assertEquals(v.getString("id"),click,wireElement("""{"type":"button","onClick":$rawInput}""").onClick)
                assertEquals(v.getString("id"), e.getString("action"), if (click.action == Action.SUBMIT_FORM) "submit_form" else "unknown")
                if (e.has("closeOnClick")) assertEquals(e.getBoolean("closeOnClick"), click.closeOnClick)
                if (e.has("routes")) assertEquals(e.getJSONArray("routes").length(), click.submitForm!!.routes.size)
            } else {
                val parsed=runCatching {Element.fromJson(input)}
                if(e.has("throws")) assertEquals(v.getString("id"),e.getBoolean("throws"),parsed.isFailure)
                val element=parsed.getOrThrow()
                assertEquals(v.getString("id"),element,wireElement(rawInput))
                val actual = when(element.type) { ElementType.TEXT_INPUT -> "text-input"; ElementType.OPTION_SELECT -> "option-select"; else -> "unknown" }
                assertEquals(v.getString("id"), e.getString("type"), actual)
                if (e.has("required")) assertEquals(e.getBoolean("required"), element.formInput!!.required)
                if (e.has("minLength")) assertEquals(e.opt("minLength").takeUnless { it == JSONObject.NULL }, element.formInput!!.minLength)
                if (e.has("maxLength")) assertEquals(e.getInt("maxLength"), element.formInput!!.maxLength)
                if (e.has("optionsOnClick")) {
                    val expected=e.getJSONArray("optionsOnClick")
                    assertEquals((0 until expected.length()).map {expected.opt(it).takeUnless {it==JSONObject.NULL}},element.formInput!!.options.map {it.onClick})
                }
                if (e.has("accepted")) assertEquals(e.getBoolean("accepted"),element.formInput != null)
                if (e.has("demoted")) assertEquals(e.getBoolean("demoted"),element.type == ElementType.UNKNOWN)
                if (e.has("renders")) assertEquals(e.getBoolean("renders"),element.type != ElementType.UNKNOWN)
                // Android's existing non-null Style ABI uses the empty style sentinel on demotion.
                if (e.has("style")) { assertTrue(e.isNull("style"));assertEquals(Style.empty,element.style) }
            }
        }
    }
    private fun wireElement(element: String): Element {
        val wire="""{"data":[{"payload":[{"campaignId":"c","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"root","contentType":"native","deliveryMethod":"modal","variables":{"elements":[$element]}}]}]}]}"""
        return ai.gravityfield.gravity_sdk.network.parseContentResponse(wire).data.data.single().payload.single().contents.single().variables!!.elements!!.single()
    }
    @Test fun validity() {
        vectors("input_validity_vectors").forEach { v ->
            val input = FormInput.parse(v.getJSONObject("input").toRawMap() + ("attributeName" to "value"))
            val value = v.opt("value").takeUnless { it == JSONObject.NULL }
            val expected=v.getJSONObject("expectedOutcome")
            assertTrue(v.getString("id"),expected.keys().asSequence().all {it=="valid"})
            assertEquals(v.getString("id"), expected.getBoolean("valid"), input.valid(value))
        }
    }
    @Test fun eventVectors() = kotlinx.coroutines.test.runTest {
        vectors("form_event_vectors").forEach { v ->
            val expected = v.getJSONObject("expectedOutcome")
            val supported=setOf("event","eventCount","submittedState","submitTrackingCount","finished","effects","closeCount","navigationCallbackCount","isSubmitting","unhandledAsyncErrors")
            assertTrue(v.getString("id"),expected.keys().asSequence().all {it in supported})
            val state = v.optJSONObject("state")?.toRawMap().orEmpty()
            val session = FormSession(PageContext(ContextType.OTHER,emptyList(),""))
            state.forEach { (k,value) -> session.edit(k,value) }
            val inputs = if(v.has("visibleInputs")) (0 until v.getJSONArray("visibleInputs").length()).map {
                Element.fromJson(v.getJSONArray("visibleInputs").getJSONObject(it).toRawMap())
            } else (0 until v.getJSONArray("visibleInputAttributeNames").length()).map {
                Element.fromJson(mapOf("type" to "text-input", "attributeName" to v.getJSONArray("visibleInputAttributeNames").getString(it)))
            }
            val spec = v.optJSONObject("eventSpec") ?: JSONObject("{\"type\":\"survey-v1\",\"name\":\"Survey\"}")
            val effect = v.optJSONObject("effect") ?: JSONObject("{\"effect\":\"none\"}")
            val action = FormSubmit.parse(mapOf("event" to spec.toRawMap(),"default" to mapOf("do" to listOf(effect.toRawMap()))))
            var emitted: CustomEvent? = null; var eventCount=0; var tracking=0; var closed=0; var navigation=0; var errors=0
            val variation = v.optJSONObject("variation")
            val effects=mutableListOf<String>();val unhandled=mutableListOf<Throwable>()
            try { session.submit(action,inputs,variation?.getString("campaignId") ?: "campaign-1",variation?.getString("experienceId") ?: "experience-1",
                { tracking++ }, { emitted=it; eventCount++ }, { closed++;effects+="close" }, { navigation++;effects+=it.effect; if(v.optString("hostCallback") == "throws") throw IllegalStateException() }, {effects+="open_step"}, { errors++ })
            } catch(error:Throwable) {unhandled+=error}
            runCurrent()
            if(expected.has("unhandledAsyncErrors")) assertEquals(expected.getInt("unhandledAsyncErrors"),unhandled.size)
            else assertTrue(v.getString("id"),unhandled.isEmpty())
            if(expected.has("effects")) assertEquals((0 until expected.getJSONArray("effects").length()).map {expected.getJSONArray("effects").getString(it)},effects)
            assertEquals(v.getString("id"),expected.getInt("eventCount"),eventCount)
            if(expected.has("event")) {
                val event = expected.getJSONObject("event")
                assertEquals(event.getString("type"),emitted!!.type); assertEquals(event.getString("name"),emitted!!.name)
                assertEquals(event.getJSONObject("customProps").toRawMap(),emitted!!.customProps)
            }
            if(expected.has("submittedState")) assertEquals(expected.opt("submittedState").takeUnless { it == JSONObject.NULL },session.state["submitted"])
            if(expected.has("submitTrackingCount")) assertEquals(expected.getInt("submitTrackingCount"),tracking)
            if(expected.has("closeCount")) assertEquals(expected.getInt("closeCount"),closed)
            if(expected.has("navigationCallbackCount")) { assertEquals(expected.getInt("navigationCallbackCount"),navigation); assertEquals(1,errors) }
            if(expected.has("finished")) assertEquals(expected.getBoolean("finished"),session.finished)
            if(expected.has("isSubmitting")) assertEquals(expected.getBoolean("isSubmitting"),session.isSubmitting)
            else assertFalse(session.isSubmitting)
        }
    }

}
