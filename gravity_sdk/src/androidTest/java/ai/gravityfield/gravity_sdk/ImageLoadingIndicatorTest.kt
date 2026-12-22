package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.Element
import ai.gravityfield.gravity_sdk.network.toMap
import ai.gravityfield.gravity_sdk.ui.gravity_elements.GravityImage
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ImageLoadingIndicatorTest {
    @get:Rule val rule=createAndroidComposeRule<ComponentActivity>()
    private lateinit var server:ImageFixtureServer
    @org.junit.Before fun startServer() {server=ImageFixtureServer()}
    @org.junit.After fun stopServer() {server.close()}
    private val progress=SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    private fun show(path:String=server.url+"/slow8.png",autoHeight:Boolean=false) {
        val test=InstrumentationRegistry.getInstrumentation().context
        val raw=JSONObject(test.assets.open("render-owner-image.json").bufferedReader().use { it.readText() })
            .getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0)
            .getJSONObject("variables").getJSONArray("elements").getJSONObject(0)
        raw.put("src",path+"?r="+java.util.UUID.randomUUID())
        if(autoHeight) raw.getJSONObject("style").getJSONObject("size").remove("height")
        val element=Element.fromJson(raw.toMap())
        rule.runOnUiThread { rule.activity.actionBar?.hide() }
        rule.setContent { androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.lightColorScheme(primary = Color(0xff008000))) { Box(Modifier.size(320.dp,220.dp).background(Color(0xffeeeeee)).testTag("frame")) {
            Column(Modifier.fillMaxSize().padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Box(Modifier.testTag("image-slot")) { GravityImage(element,{}) }
            }
        } } }
    }
    @Test fun pendingImageShows36dpThemeIndicatorThenTheImage() {
        show()
        rule.waitUntil(4000) { rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1 }
        val bounds=rule.onNode(progress,true).fetchSemanticsNode().boundsInRoot
        val slot=rule.onNodeWithTag("image-slot").fetchSemanticsNode().boundsInRoot
        val density=rule.activity.resources.displayMetrics.density
        assertEquals(36*density,bounds.width,1f);assertEquals(36*density,bounds.height,1f)
        assertEquals(slot.center.x,bounds.center.x,1f);assertEquals(slot.center.y,bounds.center.y,1f)
        rule.mainClock.advanceTimeBy(200); rule.waitForIdle()
        screenshot("image-loading")
        val image=rule.onNode(progress,true).captureToImage().toPixelMap()
        var purple=false
        for(y in 0 until image.height) for(x in 0 until image.width) {
            val c=image[x,y]; if(kotlin.math.abs(c.red-0f)<.04 && kotlin.math.abs(c.green-128/255f)<.04 && kotlin.math.abs(c.blue-0f)<.04)purple=true
        }
        assertTrue("Loading color follows MaterialTheme.primary",purple)
        rule.waitUntil(15000) { rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).isEmpty() && loaded() }
        screenshot("image-loaded")
    }
    @Test fun indicatorIsGrayWhereTheAppThemeIsNotVisible() {
        val element=Element.fromJson(mapOf("type" to "image","src" to (server.url+"/slow8.png?gray="+java.util.UUID.randomUUID()),"style" to emptyMap<String,Any>()))
        rule.runOnUiThread { rule.activity.actionBar?.hide() }
        rule.setContent { Box(Modifier.size(320.dp,220.dp).background(Color.White),contentAlignment=Alignment.Center) { GravityImage(element,{}) } }
        rule.waitUntil(4000) { rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1 }
        rule.mainClock.advanceTimeBy(200); rule.waitForIdle()
        val image=rule.onNode(progress,true).captureToImage().toPixelMap()
        var gray=false
        for(y in 0 until image.height) for(x in 0 until image.width) {
            val c=image[x,y]; if(kotlin.math.abs(c.red-138/255f)<.04 && kotlin.math.abs(c.green-138/255f)<.04 && kotlin.math.abs(c.blue-142/255f)<.04)gray=true
        }
        assertTrue("Without an app theme the indicator is gray",gray)
    }
    @Test fun automaticHeightKeepsTheLoadedAspectRatio() {
        show(autoHeight=true)
        rule.waitUntil(4000) { rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1 }
        rule.waitUntil(15000) { rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).isEmpty() && loaded() }
        assertEquals(160*rule.activity.resources.displayMetrics.density,rule.onNodeWithTag("image-slot").fetchSemanticsNode().boundsInRoot.height,1f)
    }
    @Test fun unsizedLoadingImageFillsItsBounded320dpColumn() {
        val element=Element.fromJson(mapOf("type" to "image","src" to (server.url+"/slow8.png?unsized="+java.util.UUID.randomUUID()),"style" to emptyMap<String,Any>()))
        rule.setContent { Column(Modifier.width(320.dp)) {Box(Modifier.testTag("image-slot")){GravityImage(element,{})}} }
        rule.waitUntil(4000){rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1}
        val slot=rule.onNodeWithTag("image-slot").fetchSemanticsNode().boundsInRoot
        val density=rule.activity.resources.displayMetrics.density
        assertEquals(320*density,slot.width,1f);assertEquals(36*density,slot.height,1f)
    }
    @Test fun unsizedLoadingImageInSnackbarLikeRowWraps36dp() {
        val element=Element.fromJson(mapOf("type" to "image","src" to (server.url+"/slow8.png?row="+java.util.UUID.randomUUID()),"style" to emptyMap<String,Any>()))
        rule.setContent { Row(Modifier.width(320.dp)) {
            Column { Box(Modifier.testTag("image-slot")){GravityImage(element,{},inRow=true)} }
            Column(Modifier.weight(1f)) { androidx.compose.material3.Text("Snackbar text") }
        } }
        rule.waitUntil(4000){rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1}
        val slot=rule.onNodeWithTag("image-slot").fetchSemanticsNode().boundsInRoot
        val density=rule.activity.resources.displayMetrics.density
        assertEquals(36*density,slot.width,1f);assertEquals(36*density,slot.height,1f)
        rule.onNodeWithText("Snackbar text").assertIsDisplayed()
    }
    @Test fun bothRealSnackbarFormatsLeaveSpaceForTextWhileUnsizedImageLoads() {
        val test=InstrumentationRegistry.getInstrumentation().context
        val raw=JSONObject(test.assets.open("render-owner-image.json").bufferedReader().use{it.readText()})
        val variables=raw.getJSONArray("payload").getJSONObject(0).getJSONArray("contents").getJSONObject(0).getJSONObject("variables")
        variables.put("elements",org.json.JSONArray().put(JSONObject().put("type","image").put("src",server.url+"/slow8.png?snackbar="+java.util.UUID.randomUUID()).put("style",JSONObject())).put(JSONObject().put("type","text").put("text","Snackbar text").put("style",JSONObject())))
        val campaign=ai.gravityfield.gravity_sdk.network.Campaign.fromJson(raw.toMap())
        val content=campaign.payload.first().contents.first()
        val format=androidx.compose.runtime.mutableStateOf(1)
        rule.setContent { Box(Modifier.width(352.dp)) {
            if(format.value==1) ai.gravityfield.gravity_sdk.ui.GravitySnackbarContent1(content,campaign,{})
            else ai.gravityfield.gravity_sdk.ui.GravitySnackbarContent2(content,campaign,{})
        } }
        for(number in 1..2) {
            rule.runOnIdle{format.value=number}
            rule.waitUntil(4000){rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1}
            rule.onNodeWithText("Snackbar text").assertIsDisplayed()
            assertTrue(rule.onNodeWithText("Snackbar text").fetchSemanticsNode().boundsInRoot.width>0)
            val bounds=rule.onNode(progress,true).fetchSemanticsNode().boundsInRoot
            val density=rule.activity.resources.displayMetrics.density
            assertEquals(36*density,bounds.width,1f);assertEquals(36*density,bounds.height,1f)
        }
    }
    @Test fun failedImageLeavesItsOriginalBlankArea() {
        show(server.url+"/missing.png")
        rule.waitUntil(5000) { rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).isEmpty() }
        assertEquals(160*rule.activity.resources.displayMetrics.density,rule.onNodeWithTag("image-slot").fetchSemanticsNode().boundsInRoot.height,1f)
    }
    @Test fun smallPictureShrinksIndicatorAndRemainsClickable() {
        val element=Element.fromJson(mapOf("type" to "image", "src" to (server.url+"/slow8.png?small"),
            "onClick" to mapOf("actions" to emptyList<Any>()),
            "style" to mapOf("size" to mapOf("width" to 10, "height" to 20))))
        var clicked=false
        rule.setContent { Box(Modifier.testTag("image-slot")) { GravityImage(element,{clicked=true}) } }
        rule.waitUntil(4000){rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1}
        val bounds=rule.onNode(progress,true).fetchSemanticsNode().boundsInRoot
        val density=rule.activity.resources.displayMetrics.density
        assertEquals(10*density,bounds.width,1f); assertEquals(10*density,bounds.height,1f)
        rule.onNodeWithTag("image-slot").performTouchInput { click() }
        assertTrue(clicked)
    }

    @Test fun unsizedFailureCollapsesLoadingHeight() {
        val element=Element.fromJson(mapOf("type" to "image", "src" to (server.url+"/missing.png"), "style" to emptyMap<String,Any>()))
        rule.setContent { Box(Modifier.testTag("image-slot")){GravityImage(element,{})} }
        rule.waitUntil(5000){rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).isEmpty()}
        assertEquals(0f,rule.onNodeWithTag("image-slot").fetchSemanticsNode().boundsInRoot.height,1f)
    }

    @Test fun memoryCachedPictureHasNoIndicatorOnRecreation() {
        val element=Element.fromJson(mapOf("type" to "image", "src" to (server.url+"/slow8.png?cached"),
            "style" to mapOf("size" to mapOf("width" to 280, "height" to 160))))
        val generation=androidx.compose.runtime.mutableStateOf(0)
        rule.setContent { androidx.compose.runtime.key(generation.value) {
            Box(Modifier.testTag("image-slot")){GravityImage(element,{})}
        } }
        rule.waitUntil(4000){rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()}
        rule.waitUntil(15000){rule.onAllNodes(progress,true).fetchSemanticsNodes(atLeastOneRootRequired=false).isEmpty()}
        rule.mainClock.autoAdvance=false
        rule.runOnIdle { generation.value++ }
        repeat(3) {
            rule.mainClock.advanceTimeByFrame()
            rule.waitForIdle()
            rule.onAllNodes(progress,true).assertCountEquals(0)
        }
        rule.mainClock.autoAdvance=true
    }

    private fun loaded():Boolean { val p=rule.onNodeWithTag("frame").captureToImage().toPixelMap();val density=rule.activity.resources.displayMetrics.density;val c=p[(22*density).toInt(),(22*density).toInt()];return kotlin.math.abs(c.red-238/255f)+kotlin.math.abs(c.green-238/255f)+kotlin.math.abs(c.blue-238/255f)>.25 }
    private fun outputDir()=java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"render-owner").apply { mkdirs() }
    private fun screenshot(name:String) {java.io.File(outputDir(),"android-$name.png").outputStream().use {rule.onNodeWithTag("frame").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}}
}
