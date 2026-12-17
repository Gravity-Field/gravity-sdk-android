package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions
import ai.gravityfield.gravity_sdk.ui.*
import ai.gravityfield.gravity_sdk.utils.Logger
import android.view.LayoutInflater
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class InlineListImpressionsDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var server: RecordingServer? = null
    @After fun cleanup() {
        server?.stop()
        rule.runOnUiThread { if(GravitySDK.isInitialized) GravitySDK.instance.dispose() }
        GravitySDK.instance.errorReportingEnabled = true
    }
    @Test fun exactHalfAndRemountKeepOnePairOfEvents() {
        val load = InlineListImpressions()
        val offset = mutableStateOf(51)
        val mounted = mutableStateOf(true)
        val impressions = AtomicInteger(); val visible = AtomicInteger()
        rule.setContent {
            Box(Modifier.size(100.dp).clipToBounds()) {
                if(mounted.value) Box(Modifier.offset(x=offset.value.dp)) {
                    InlineListCardImpressions(load,"a",{ impressions.incrementAndGet() },{ visible.incrementAndGet() }) { Box(Modifier.size(100.dp)) }
                }
            }
        }
        rule.waitUntil(5000) { impressions.get()==1 }
        rule.waitForIdle(); assertEquals(0,visible.get())
        rule.runOnIdle { offset.value=50 }
        rule.waitUntil(5000) { visible.get()==1 }
        rule.runOnIdle { mounted.value=false }; rule.waitForIdle()
        rule.runOnIdle { mounted.value=true; offset.value=0 }; rule.waitForIdle()
        assertEquals(1,impressions.get()); assertEquals(1,visible.get())
    }
    @Test fun mountedHiddenCardHasNoVisibleImpressionAndNewLoadResets() {
        val load = mutableStateOf(InlineListImpressions())
        val offset=mutableStateOf(200)
        val impressions=AtomicInteger(); val visible=AtomicInteger()
        rule.setContent { Box(Modifier.size(100.dp).clipToBounds()) {
            Box(Modifier.offset(x=offset.value.dp)) {
                InlineListCardImpressions(load.value,"a",{ impressions.incrementAndGet() },{ visible.incrementAndGet() }) { Box(Modifier.size(100.dp)) }
            }
        } }
        rule.waitUntil(5000) { impressions.get()==1 }; rule.waitForIdle(); assertEquals(0,visible.get())
        rule.runOnIdle { offset.value=0 }; rule.waitUntil(5000) { visible.get()==1 }
        rule.runOnIdle { load.value=InlineListImpressions() }
        rule.waitUntil(5000) { impressions.get()==2 && visible.get()==2 }
    }
    @Test fun oldPageAnswerCannotRenderOrEmitAfterReload() {
        val events=CopyOnWriteArrayList<TrackingEvent>()
        val fixture=RecordingServer().also { server=it;it.start() }
        val release=java.util.concurrent.CountDownLatch(1)
        val oldStarted=java.util.concurrent.CountDownLatch(1)
        fixture.chooseResponder={ body ->
            val unit=body.optJSONArray("data")?.optJSONObject(0) ?: body
            val context=body.optJSONObject("ctx") ?: unit.optJSONObject("ctx")
            val old=context?.optString("location")=="/old"
            if(old) {oldStarted.countDown();release.await(5,java.util.concurrent.TimeUnit.SECONDS)}
            val id=if(old) "old-card" else "new-card"
            JSONArray("""[{"payload":[{"campaignId":"list","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"$id","contentType":"native","deliveryMethod":"inline","events":[{"type":"impression","urls":["${fixture.url}/$id"]}],"variables":{"onImpression":{"action":"impression"},"frameUI":{"container":{"style":{"size":{"width":200,"height":100}}}},"elements":[{"type":"text","text":"$id"}]}}]}]}]""")
        }
        GravitySDK.instance.errorReportingEnabled=false
        rule.runOnUiThread { GravitySDK.initialize(rule.activity,"local","late-list-${java.util.UUID.randomUUID()}",{ events+=it });GravitySDK.instance.setOptions(null,null,fixture.url);GravitySDK.instance.setUser("owner","ses") }
        var host:GravityInlineListView?=null
        val page=PageContext(ContextType.OTHER,emptyList(),"/old")
        try {
            rule.setContent { AndroidView(factory={ context -> (LayoutInflater.from(context).inflate(ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list,null) as GravityInlineListView).apply { host=this;init(page) } }) }
            val blocked=oldStarted.await(5,java.util.concurrent.TimeUnit.SECONDS)
            assertTrue("The old-context request must actually be blocked before reloading; outer ctx="+
                fixture.recorded.map { it.body.optJSONObject("ctx")?.optString("location") }, blocked)
            rule.runOnIdle { host!!.init(page.copy(location="/new")) }
            rule.waitUntil(5000) { events.filterIsInstance<ContentImpressionEvent>().any { it.content.contentId=="new-card" } }
            rule.waitUntil(5000) { rule.onAllNodesWithText("new-card").fetchSemanticsNodes(atLeastOneRootRequired = false).size==1 }
            release.countDown();rule.waitForIdle()
            rule.onNodeWithText("new-card").assertExists();rule.onNodeWithText("old-card").assertDoesNotExist()
            assertEquals(listOf("new-card"),events.filterIsInstance<ContentImpressionEvent>().map { it.content.contentId })
        } finally { release.countDown() }
    }
    @Test fun listRemountKeepsLoadAndPageChangesStartFreshAnalytics() {
        val events=CopyOnWriteArrayList<TrackingEvent>()
        val fixture=RecordingServer().also { server=it;it.start() }
        fixture.chooseData=JSONArray("""[{"payload":[{"campaignId":"list","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"card-a","contentType":"native","deliveryMethod":"inline","events":[{"type":"impression","urls":["${fixture.url}/impression"]},{"type":"visible_impression","urls":["${fixture.url}/visible"]}],"variables":{"onImpression":{"action":"impression"},"onVisibleImpression":{"action":"visible_impression"},"frameUI":{"container":{"style":{"size":{"width":200,"height":100}}}},"elements":[{"type":"text","text":"Card A"}]}}]}]}]""")
        GravitySDK.instance.errorReportingEnabled=false
        rule.runOnUiThread { GravitySDK.initialize(rule.activity,"local","list-${java.util.UUID.randomUUID()}",{ events+=it });GravitySDK.instance.setOptions(null,null,fixture.url);GravitySDK.instance.setUser("owner","ses") }
        val mounted=mutableStateOf(true)
        val otherGroup=mutableStateOf(false)
        var host:GravityInlineListView?=null
        val page=PageContext(ContextType.OTHER,emptyList(),"/a")
        rule.setContent { if(mounted.value) key(otherGroup.value) { AndroidView(factory={ context -> LayoutInflater.from(context).inflate(if(otherGroup.value) ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list_other else ai.gravityfield.gravity_sdk.test.R.layout.inline_impression_list,null).let { (it as GravityInlineListView).apply { host=this;init(page) } } }) } }
        fun count()=events.count { it is ContentImpressionEvent } to events.count { it is ContentVisibleImpressionEvent }
        rule.waitUntil(8000) { count()==(1 to 1) }
        rule.runOnIdle { mounted.value=false }; rule.waitForIdle()
        rule.runOnIdle { mounted.value=true }; rule.onNodeWithText("Card A").assertExists();rule.waitForIdle()
        assertEquals(1 to 1,count()); assertEquals(1,fixture.recorded.count { it.path.endsWith("/choose") })
        rule.runOnIdle { host!!.init(page.copy(location="/b")) }
        rule.waitUntil(8000) { count()==(2 to 2) }
        rule.runOnIdle { host!!.init(page) }
        rule.waitUntil(8000) { count()==(3 to 3) }
        assertEquals(2,fixture.recorded.count { it.path.endsWith("/choose") })
        rule.runOnIdle { host!!.init(page) }; rule.waitForIdle(); assertEquals(3 to 3,count())
        val rules=listOf(RtRule(type="filter",conditions=emptyList()))
        rule.runOnIdle { host!!.setRules(rules) }; rule.waitUntil(8000) { count()==(4 to 4) }
        rule.runOnIdle { host!!.setRules(rules.toList()) }; rule.waitForIdle(); assertEquals(4 to 4,count())
        rule.runOnIdle { host!!.setRules(null) }; rule.waitUntil(8000) { count()==(5 to 5) }
        assertEquals(3,fixture.recorded.count { it.path.endsWith("/choose") })
        rule.runOnIdle { otherGroup.value=true }; rule.waitUntil(8000) { count()==(6 to 6) }
        rule.runOnIdle { otherGroup.value=true }; rule.waitForIdle(); assertEquals(6 to 6,count())
        assertEquals(4,fixture.recorded.count { it.path.endsWith("/choose") })
        rule.waitUntil(8000) { fixture.recorded.count { it.path=="/impression" }==6 && fixture.recorded.count { it.path=="/visible" }==6 }
    }
}
