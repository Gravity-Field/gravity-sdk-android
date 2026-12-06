package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.forms.*
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.gravity_elements.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.Color
import ai.gravityfield.gravity_sdk.ui.ItemsRow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormUiDeviceTest {
    @get:Rule val rule=createComposeRule()
    @Test fun scaleTwoRtlAndConditionalInputsKeepStateAndAccessibleValues() {
        val session=FormSession(PageContext(ContextType.OTHER,emptyList(),""));val owner=Any();session.owner=owner
        val explanation="A long explanation that must remain scrollable at doubled text scale. ".repeat(40)
        val elements=listOf(
            Element.fromJson(mapOf("type" to "optionSelect","attributeName" to "rating","displayFormat" to "rating","options" to (1..5).map {mapOf("value" to it)})),
            Element.fromJson(mapOf("type" to "button","text" to "Conditional button","visibleWhen" to mapOf("attributeName" to "rating","operator" to "more_or_equal","value" to 3),"onClick" to mapOf("action" to "copy","copyData" to "value"))),
            Element.fromJson(mapOf("type" to "textInput","attributeName" to "text","placeholder" to "Long feedback","minLength" to 2,"maxLength" to 4,"style" to mapOf("backgroundColor" to "#0000ff"),"visibleWhen" to mapOf("attributeName" to "rating","operator" to "more_or_equal","value" to 3))),
            Element.fromJson(mapOf("type" to "text","text" to explanation)),
            Element.fromJson(mapOf("type" to "button","text" to "Submit","onClick" to mapOf("action" to "submit_form","event" to mapOf("type" to "survey","name" to "Survey"),"default" to mapOf("do" to listOf(mapOf("effect" to "none"))))))
        )
        val content=CampaignContent("ui",null,DeliveryMethod.MODAL,"native",null,Variables(null,elements,null,null,null,null),null,null,null,null)
        rule.setContent {
            CompositionLocalProvider(LocalFormSession provides session,LocalFormOwner provides owner,LocalDensity provides Density(LocalDensity.current.density,2f),LocalLayoutDirection provides LayoutDirection.Rtl) {
                // Keep this isolated renderer below the test Activity's native action bar.
                Box(Modifier.fillMaxSize().padding(top=120.dp)) {
                    MaterialTheme {Column(Modifier.width(280.dp).height(250.dp).background(Color.White).verticalScroll(rememberScrollState())) {GravityElements(content,Campaign(null,emptyList()),{})}}
                }
            }
        }
        rule.onNodeWithContentDescription("Long feedback").assertDoesNotExist()
        rule.onNodeWithContentDescription("Оценка 3 из 5").performClick().performClick().assertIsSelected()
        rule.onNodeWithContentDescription("Long feedback").performScrollTo().performTextInput("é👨‍👩‍👧‍👦xyZ")
        assertEquals("é👨‍👩‍👧‍👦xy",session.state["text"])
        rule.onNodeWithText("4/4").assertIsDisplayed();rule.onNodeWithText("Минимум 2 символа").assertExists()
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        rule.waitUntil(5000) { android.view.inspector.WindowInspector.getGlobalWindowViews().none { androidx.core.view.ViewCompat.getRootWindowInsets(it)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())==true } }
        rule.waitForIdle()
        val original=rule.onNodeWithContentDescription("Long feedback").captureToImage().toPixelMap()
        assertEquals(Color.Blue,original[original.width/2,2])
        rule.mainClock.autoAdvance=false
        rule.onNodeWithContentDescription("Оценка 1 из 5").performScrollTo().performClick()
        rule.mainClock.advanceTimeByFrame()
        val fullTop=rule.onNodeWithText(explanation).getUnclippedBoundsInRoot().top
        rule.mainClock.advanceTimeBy(64)
        val fading=rule.onNodeWithContentDescription("Long feedback").captureToImage().toPixelMap()
        assertTrue("Input must fade, not disappear or stay opaque",fading[fading.width/2,2].red in 0.02f..0.98f)
        assertTrue("Exit must collapse the occupied slot progressively",rule.onNodeWithText(explanation).getUnclippedBoundsInRoot().top < fullTop)
        rule.mainClock.advanceTimeBy(160)
        rule.onNodeWithText("Conditional button").assertDoesNotExist()
        rule.onNodeWithContentDescription("Long feedback").assertExists()
        rule.mainClock.advanceTimeBy(64)
        rule.onNodeWithContentDescription("Long feedback").assertDoesNotExist()
        rule.mainClock.autoAdvance=true
        assertEquals("é👨‍👩‍👧‍👦xy",session.state["text"])
        rule.onNodeWithContentDescription("Оценка 5 из 5").performClick()
        rule.mainClock.advanceTimeBy(300);rule.onNodeWithContentDescription("Long feedback").assertTextContains("é👨‍👩‍👧‍👦xy")
        rule.onNodeWithText("Submit").performScrollTo().assertIsDisplayed()
        rule.runOnIdle {session.finish("dismiss")};rule.onNodeWithText("Submit").assertIsNotEnabled()
    }

    @Test fun unsupportedHostsIgnoreConditionsButNonFormModalsUseEmptyState() {
        val condition=mapOf("attributeName" to "submitted","operator" to "is_not_empty")
        rule.setContent {
            Column {
                for(method in listOf(DeliveryMethod.INLINE,DeliveryMethod.SNACK_BAR,DeliveryMethod.MODAL)) {
                    val element=Element.fromJson(mapOf("type" to "text","text" to method.name,"visibleWhen" to condition))
                    GravityElements(CampaignContent(method.name,null,method,"native",null,Variables(null,listOf(element),null,null,null,null),null,null,null,null),Campaign(null,emptyList()),{})
                }
            }
        }
        rule.onNodeWithText("INLINE").assertExists();rule.onNodeWithText("SNACK_BAR").assertExists();rule.onNodeWithText("MODAL").assertDoesNotExist()
    }
    @Test fun emptyDarkInputUsesItsConfiguredTextColorForTheCursor() {
        val session=FormSession(PageContext(ContextType.OTHER,emptyList(),""));val owner=Any();session.owner=owner
        val input=Element.fromJson(mapOf("type" to "text-input","attributeName" to "text","placeholder" to "","style" to mapOf("textColor" to "#ff0000","backgroundColor" to "#000000","size" to mapOf("width" to 200,"height" to 100))))
        rule.setContent {MaterialTheme {CompositionLocalProvider(LocalFormOwner provides owner) {Box(Modifier.fillMaxSize().padding(top=120.dp)) {GravityTextInput(input,session)}}}}
        rule.mainClock.autoAdvance=false
        rule.onNode(hasSetTextAction()).performClick();rule.mainClock.advanceTimeByFrame()
        rule.onNode(hasSetTextAction()).assertIsFocused()
        val pixels=rule.onNode(hasSetTextAction()).captureToImage().toPixelMap()
        var red=0;for(y in 0 until pixels.height) for(x in 0 until pixels.width) {val c=pixels[x,y];if(c.red>.8f && c.green<.2f && c.blue<.2f) red++}
        assertTrue("Configured red cursor must be visible on the black empty input",red>0)
    }
    @Test fun largeCounterAndMinimumHintBothFitAtDoubledTextScale() {
        val session=FormSession(PageContext(ContextType.OTHER,emptyList(),""));val owner=Any();session.owner=owner
        val input=Element.fromJson(mapOf("type" to "text-input","attributeName" to "text","placeholder" to "Counter","minLength" to 2,"maxLength" to Int.MAX_VALUE))
        val content=CampaignContent("counter",null,DeliveryMethod.MODAL,"native",null,Variables(null,listOf(input),null,null,null,null),null,null,null,null)
        rule.setContent {
            CompositionLocalProvider(LocalFormSession provides session,LocalFormOwner provides owner,LocalDensity provides Density(LocalDensity.current.density,2f)) {
                Box(Modifier.fillMaxSize().padding(top=120.dp)) {
                    MaterialTheme {Column(Modifier.width(180.dp).height(250.dp).testTag("counter-viewport").verticalScroll(rememberScrollState())) {GravityElements(content,Campaign(null,emptyList()),{})}}
                }
            }
        }
        val viewport=rule.onNodeWithTag("counter-viewport").getUnclippedBoundsInRoot()
        for(label in listOf("Минимум 2 символа","0/2147483647")) {
            val node=rule.onNodeWithText(label);node.assertIsDisplayed()
            val bounds=node.getUnclippedBoundsInRoot()
            assertTrue("$label must fit in the viewport",bounds.top>=viewport.top && bounds.bottom<=viewport.bottom && bounds.left>=viewport.left && bounds.right<=viewport.right)
        }
    }
    @Test fun nonFormHostHidesInputsAndLeavesSubmitInert() {
        var clicks=0
        val elements=listOf(Element.fromJson(mapOf("type" to "text-input","attributeName" to "text","placeholder" to "Hidden input")),
            Element.fromJson(mapOf("type" to "button","text" to "Inert","onClick" to mapOf("action" to "submit_form","event" to mapOf("type" to "x","name" to "X"),"default" to mapOf("do" to listOf(mapOf("effect" to "close")))))))
        val content=CampaignContent("inline",null,DeliveryMethod.INLINE,"native",null,Variables(null,elements,null,null,null,null),null,null,null,null)
        val parentSession=FormSession(PageContext(ContextType.OTHER,emptyList(),"/parent"))
        val owner=Any();parentSession.owner=owner
        rule.setContent {CompositionLocalProvider(LocalFormSession provides parentSession,LocalFormOwner provides owner) {Column {GravityElements(content,Campaign(null,emptyList()),{clicks++})}}}
        rule.onNodeWithContentDescription("Hidden input").assertDoesNotExist();rule.onNodeWithText("Inert").assertIsNotEnabled();assertEquals(0,clicks)
    }
    @Test fun itemChildActionsKeepTheirIdAndOuterRowBackgroundFillsHeight() {
        val actions=mutableListOf<OnClickModel>()
        val template=mapOf("frameUI" to mapOf("container" to mapOf("style" to mapOf("size" to mapOf("width" to 80,"height" to 50),"cornerRadius" to 8),"onClick" to mapOf("action" to "copy","copyData" to "container"))),
            "elements" to listOf(mapOf("type" to "button","text" to "label","onClick" to mapOf("action" to "copy","copyData" to "child"))))
        val element=Element.fromJson(mapOf("type" to "itemsContainer","style" to mapOf("size" to mapOf("height" to 120),"backgroundColor" to "#ff0000"),"itemCard" to mapOf("template" to template)))
        val item=Item("actual-id",mapOf("label" to "Child"))
        rule.setContent { MaterialTheme {Box(Modifier.size(200.dp,120.dp).testTag("row")) {ItemsRow(element,listOf(item),{actions+=it})}} }
        rule.onAllNodes(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role,androidx.compose.ui.semantics.Role.Button)).assertCountEquals(2)
        rule.onNodeWithText("Child").performClick()
        assertEquals(1,actions.size);assertEquals("child",actions.single().copyData);assertEquals("actual-id",actions.single().itemId)
        val pixels=rule.onNodeWithTag("row").captureToImage().toPixelMap()
        assertEquals(Color.Red,pixels[pixels.width-2,pixels.height-2])
    }

}
