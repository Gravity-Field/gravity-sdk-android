package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.models.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
@OptIn(ExperimentalCoroutinesApi::class)
class FormSessionTest {
    private val page=PageContext(ContextType.OTHER,listOf("original"),"/original")
    private fun input(name:String="text", extra: Map<String,Any?> = emptyMap())=Element.fromJson(mapOf("type" to "text-input","attributeName" to name)+extra)
    private fun action(effects:List<Map<String,Any?>> = listOf(mapOf("effect" to "none")), routes:List<Map<String,Any?>> = emptyList())=FormSubmit.parse(mapOf("event" to mapOf("type" to "survey-v1","name" to "Survey"),"default" to mapOf("do" to effects),"routes" to routes))
    @Test fun hiddenValuesAndEarlierStepsNeverEnterSnapshotOrRoutes()=runTest {
        val session=FormSession(page); session.edit("rating",2);session.edit("old","old");session.edit("hidden","secret")
        val visible=input("rating")
        val hidden=input("hidden", mapOf("required" to true,"visibleWhen" to mapOf("attributeName" to "rating","operator" to "more","value" to 3)))
        var event:CustomEvent?=null;var close=0
        val routes=listOf(mapOf("when" to mapOf("attributeName" to "hidden","operator" to "is_not_empty"),"do" to listOf(mapOf("effect" to "close"))))
        session.submit(action(routes=routes),listOf(visible,hidden),"c","e",{}, {event=it},{close++},{},{})
        assertEquals(mapOf("rating" to "2","campaignId" to "c","experienceId" to "e"),event!!.customProps)
        assertEquals(0,close);assertEquals("secret",session.state["hidden"]);assertEquals("true",session.state["submitted"])
        assertFalse(session.finished)
    }
    @Test fun pendingStepBlocksEditsAndRepeatedSubmitUntilOutcome()=runTest {
        val session=FormSession(page);session.edit("text","original")
        val gate=CompletableDeferred<Unit>();val entered=CompletableDeferred<Unit>();var events=0
        val a=action(listOf(mapOf("effect" to "open_step","step" to 2)))
        val first=launch { session.submit(a,listOf(input()),"c","e",{}, {events++},{},{},{entered.complete(Unit);gate.await()}) }
        entered.await();assertTrue(session.isSubmitting);session.edit("text","bad")
        session.submit(a,listOf(input()),"c","e",{}, {events++},{},{},{fail("repeat must not transition")})
        assertEquals(1,events);assertEquals("original",session.state["text"])
        gate.complete(Unit);first.join();assertFalse(session.isSubmitting)
        session.submit(action(),listOf(input()),"c","e",{}, {events++},{},{},{})
        assertEquals(2,events)
    }
    @Test fun duplicatesValidateEveryVisibleOccurrenceAndTerminalEffectsStop()=runTest {
        val session=FormSession(page);session.edit("text","ab")
        val inputs=listOf(input(),input(extra=mapOf("minLength" to 3)))
        assertFalse(session.valid(inputs));session.edit("text","abc");assertTrue(session.valid(inputs))
        var effects=0
        session.submit(action(listOf(mapOf("effect" to "close"),mapOf("effect" to "open_url","url" to "https://example.test"))),inputs,"c","e",{}, {},{effects++},{effects++},{})
        assertEquals(1,effects);assertEquals("submitted",session.finishReason);assertFalse(session.finish("dismiss"))
        session.edit("text","bad");assertEquals("abc",session.state["text"])
    }
    @Test fun transportFailureNeverRollsBackOrPreventsClose()=runTest {
        val session=FormSession(page);var closes=0;var reports=0
        session.submit(action(listOf(mapOf("effect" to "close"))),emptyList(),"c","e",{}, {throw IllegalStateException()},{closes++},{},{},{reports++})
        assertEquals(1,closes);assertEquals(1,reports);assertEquals("true",session.state["submitted"]);assertFalse(session.isSubmitting)
    }
    @Test fun exactTrimAndGraphemeLimitKeepRawWhitespace() {
        assertEquals("👨‍👩‍👧‍👦",FormText.limit("👨‍👩‍👧‍👦x",1))
        assertEquals(1,FormText.count("é"));assertEquals("\u200b",FormText.trim("\ufeff\u0085\u200b\u00a0"))
        assertEquals("Минимум 21 символ",FormText.minimumHint(21));assertEquals("Минимум 12 символов",FormText.minimumHint(12))
        val session=FormSession(page);session.edit("text"," raw ");assertEquals(" raw ",session.state["text"])
    }
    @Test fun firstMatchingRouteUsesTheVisiblePreMarkSnapshotOnEveryAttempt()=runTest {
        val session=FormSession(page);session.edit("rating",4)
        val routes=listOf(
            mapOf("when" to mapOf("attributeName" to "submitted","operator" to "is_not_empty"),"do" to listOf(mapOf("effect" to "close"))),
            mapOf("when" to mapOf("attributeName" to "rating","operator" to "more_or_equal","value" to 4),"do" to listOf(mapOf("effect" to "none"))),
            mapOf("when" to mapOf("attributeName" to "rating","operator" to "equal","value" to 4),"do" to listOf(mapOf("effect" to "close"))))
        var events=0
        repeat(2) { session.submit(action(routes=routes),listOf(input("rating")),"c","e",{}, {events++;assertFalse(it.customProps!!.containsKey("submitted"))},{fail("later routes must not run")},{},{}) }
        assertEquals(2,events);assertFalse(session.finished)
    }

    @Test fun numericPropsMatchTheFrozenDartSerializerAtDecimalBoundaries() {
        val values=listOf(Double.MIN_VALUE to "5e-324",1e-7 to "1e-7",1e-6 to "0.000001",1.2e-7 to "1.2e-7",0.0001 to "0.0001",-0.0 to "0",4.0 to "4",2.5 to "2.5",0.10000000000000002 to "0.10000000000000002")
        values.forEach { (value,expected) -> assertEquals(expected,FormSession.event(action(),mapOf("number" to value),"c","e").customProps!!["number"]) }
    }

    @Test fun hiddenRequiredInputDoesNotBlockUntilItBecomesVisible() {
        val session=FormSession(page)
        val element=input(extra=mapOf("required" to true,"visibleWhen" to mapOf("attributeName" to "toggle","operator" to "equal","value" to 1)))
        assertTrue(session.valid(listOf(element)))
        session.edit("toggle",1);assertFalse(session.valid(listOf(element)))
        session.edit("text","retained");assertTrue(session.valid(listOf(element)))
        session.edit("toggle",0);assertTrue(session.valid(listOf(element)));assertEquals("retained",session.state["text"])
    }

    @Test fun absentVariationOmitsMetadataWhileKnownMetadataStillWins() {
        val props=FormSession.event(action(),mapOf("text" to "raw"),null,null).customProps!!
        assertEquals(mapOf("text" to "raw"),props)
        val known=FormSession.event(action(),mapOf("campaignId" to "input","experienceId" to "input"),"c","e").customProps!!
        assertEquals(mapOf("campaignId" to "c","experienceId" to "e"),known)
    }

}
