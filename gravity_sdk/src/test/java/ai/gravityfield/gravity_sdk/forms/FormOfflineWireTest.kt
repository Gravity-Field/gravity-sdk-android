package ai.gravityfield.gravity_sdk.forms

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.*
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import org.robolectric.Robolectric
import java.io.File
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
@OptIn(ExperimentalCoroutinesApi::class)
class FormOfflineWireTest {
    @get:org.junit.Rule val sdkConfiguration = ai.gravityfield.gravity_sdk.SdkConfigurationRule()
    @Test fun sdkSubmitPersistsAndRetriesThroughReleaseOutbox() = runBlocking {
        val records = CopyOnWriteArrayList<JSONObject>()
        var online = false
        val server = HeadlessRecordingServer { path, body ->
            assertEquals("/event", path)
            records += body
            if (online) 200 to "{}" else 503 to "{}"
        }
        val host = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        Dispatchers.setMain(Dispatchers.Unconfined)
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        try {
            val key = "submit-outbox-${java.util.UUID.randomUUID()}"
            GravitySDK.initialize(host.get(), key, "forms", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.setUser("current-form-user", "current-form-session")
            val content = CampaignContent.fromJson(mapOf("contentId" to "form", "contentType" to "native",
                "deliveryMethod" to "modal", "variables" to mapOf("elements" to listOf(
                    mapOf("type" to "text-input", "attributeName" to "feedback")))))
            val session = FormSession(PageContext(ContextType.OTHER, emptyList(), "/form"))
            session.edit("feedback", "queued feedback")
            val binding = FormBinding(session, content, Campaign(null, emptyList()),
                ModalImpressionSession { false }, sdk.userIdentitySnapshot(), null)
            session.owner = binding.token
            val action = OnClickModel.fromJson(mapOf("action" to "submit_form",
                "event" to mapOf("type" to "survey", "name" to "Survey"),
                "default" to mapOf("do" to listOf(mapOf("effect" to "close")))))
            GravitySDK::class.java.getDeclaredMethod("submitForm", FormBinding::class.java,
                OnClickModel::class.java, android.content.Context::class.java).apply { isAccessible = true }
                .invoke(sdk, binding, action, host.get())
            withTimeout(10_000) { while (sdk.getPendingDeliveries() != 1 || records.isEmpty()) delay(20) }
            val scope = GravitySDK::class.java.getDeclaredField("persistenceScope").apply { isAccessible = true }
                .get(null) as CoroutineScope
            withTimeout(10_000) { scope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
            val hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest((key + "\u0000forms").toByteArray()).joinToString("") { "%02x".format(it) }
            val stored = File(host.get().noBackupFilesDir, "gravity-events/$hash.json")
            assertTrue("The release outbox must persist the submitted field", stored.readText().contains("queued feedback"))
            assertEquals("current-form-user", records.first().getJSONObject("user").getString("custom"))
            assertEquals("current-form-session", records.first().getJSONObject("user").getString("ses"))
            assertTrue(session.finished)
            online = true
            sdk.flushQueue()
            assertEquals(0, sdk.getPendingDeliveries())
            assertEquals(2, records.size)
            assertEquals(records.first().toString(), records.last().toString())
            assertEquals("queued feedback", records.last().getJSONArray("data").getJSONObject(0)
                .getJSONObject("customProps").getString("feedback"))
        } finally {
            GravitySDK.instance.dispose()
            server.stop()
            Dispatchers.resetMain()
            host.pause().stop().destroy()
        }
    }
    @Test fun acceptedCustomIdentitySurvivesSetUserBeforeSend() = acceptedIdentitySurvivesChangeBeforeSend(false, false)
    @Test fun acceptedCustomIdentitySurvivesResetUserBeforeSend() = acceptedIdentitySurvivesChangeBeforeSend(false, true)
    @Test fun acceptedAnonymousIdentitySurvivesSetUserBeforeSend() = acceptedIdentitySurvivesChangeBeforeSend(true, false)
    @Test fun acceptedAnonymousIdentitySurvivesResetUserBeforeSend() = acceptedIdentitySurvivesChangeBeforeSend(true, true)

    private fun acceptedIdentitySurvivesChangeBeforeSend(anonymous: Boolean, reset: Boolean) = runBlocking {
        val records = CopyOnWriteArrayList<JSONObject>()
        val online = java.util.concurrent.atomic.AtomicBoolean(false)
        val release = java.util.concurrent.CountDownLatch(1)
        val blocked = java.util.concurrent.CountDownLatch(1)
        val server = HeadlessRecordingServer { path, body ->
            if (path == "/visit") 200 to """{"user":{"uid":"accepted-uid","ses":"accepted-anonymous-session"},"campaigns":[]}"""
            else {
                assertEquals("/event", path)
                records += body
                if (online.get()) 200 to "{}" else 503 to "{}"
            }
        }
        val host = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        Dispatchers.setMain(Dispatchers.Unconfined)
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        val scope = GravitySDK::class.java.getDeclaredField("persistenceScope").apply { isAccessible = true }.get(null) as CoroutineScope
        try {
            GravitySDK.initialize(host.get(), "accepted-form-${java.util.UUID.randomUUID()}", "forms", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(Options(isReturnCounter = true, isReturnUserInfo = true), null, server.url)
            val page = PageContext(ContextType.OTHER, emptyList(), "/accepted-form")
            sdk.resetUser()
            if (anonymous) {
                sdk.restoreUserId("accepted-uid")
                sdk.trackViewNoShow(page)
            } else sdk.setUser("accepted-custom", "accepted-custom-session")
            val acceptedUser = sdk.userIdentitySnapshot().knownUser!!
            val content = CampaignContent.fromJson(mapOf("contentId" to "form", "contentType" to "native",
                "deliveryMethod" to "modal", "variables" to mapOf("elements" to listOf(
                    mapOf("type" to "text-input", "attributeName" to "feedback")))))
            val session = FormSession(page).apply { edit("feedback", "accepted feedback") }
            val binding = FormBinding(session, content, Campaign(null, emptyList()),
                ModalImpressionSession { false }, sdk.userIdentitySnapshot(), null)
            session.owner = binding.token
            val action = OnClickModel.fromJson(mapOf("action" to "submit_form",
                "event" to mapOf("type" to "survey", "name" to "Survey"),
                "default" to mapOf("do" to listOf(mapOf("effect" to "close")))))
            val dispatcher = GravitySDK::class.java.getDeclaredField("deliveryDispatcher").apply { isAccessible = true }
                .get(null) as CoroutineDispatcher
            dispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
                blocked.countDown()
                check(release.await(20, java.util.concurrent.TimeUnit.SECONDS))
            })
            assertTrue(blocked.await(5, java.util.concurrent.TimeUnit.SECONDS))
            GravitySDK::class.java.getDeclaredMethod("submitForm", FormBinding::class.java,
                OnClickModel::class.java, android.content.Context::class.java).apply { isAccessible = true }
                .invoke(sdk, binding, action, host.get())
            assertTrue("Submission must be accepted before identity changes", session.finished)
            assertTrue("No send may overtake the dispatcher latch", records.isEmpty())
            if (reset) sdk.resetUser() else sdk.setUser("replacement-custom", "replacement-session")
            sdk.setOptions(Options(), null, server.url)
            release.countDown()
            withTimeout(10_000) { scope.coroutineContext[Job]!!.children.toList().joinAll() }
            assertEquals(1, records.size)
            assertEquals(1, sdk.getPendingDeliveries())
            online.set(true)
            sdk.flushQueue()
            assertEquals(0, sdk.getPendingDeliveries())
            assertEquals(2, records.size)
            for (record in records) {
                val user = record.getJSONObject("user")
                assertEquals("Accepted custom identity", acceptedUser.custom, user.optString("custom").takeUnless { user.isNull("custom") })
                assertEquals("Accepted session", acceptedUser.ses, user.getString("ses"))
                assertEquals("Accepted uid", acceptedUser.uid, user.optString("uid").takeUnless { user.isNull("uid") })
                assertTrue("Accepted counter option", record.getJSONObject("options").getBoolean("isReturnCounter"))
                assertTrue("Accepted user-info option", record.getJSONObject("options").getBoolean("isReturnUserInfo"))
            }
            assertEquals(records.first().toString(), records.last().toString())
        } finally {
            release.countDown()
            withTimeout(10_000) { scope.coroutineContext[Job]!!.children.toList().joinAll() }
            GravitySDK.instance.dispose(); server.stop(); Dispatchers.resetMain()
            host.pause().stop().destroy()
        }
    }
    @Test fun acceptedSnapshotPersistsThroughResetAndReplayWithoutRepeatingEffects() = runBlocking {
        val records=CopyOnWriteArrayList<JSONObject>();var online=false
        val server=HeadlessRecordingServer { path,body -> assertEquals("/event",path);records+=body; if(online) 200 to "{}" else 503 to "{}" }
        GravitySDK.instance.errorReportingEnabled=false;server.start()
        try {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(),"forms-${java.util.UUID.randomUUID()}","form-section",{})
            val sdk=GravitySDK.instance;sdk.setOptions(null,null,server.url);sdk.offlineQueueSettings=OfflineQueueSettings();sdk.setUser("form-owner","s")
            val session=FormSession(PageContext(ContextType.PRODUCT,listOf("sku"),"/form"));session.edit("feedback"," raw\ntext ")
            val input=Element.fromJson(mapOf("type" to "text-input","attributeName" to "feedback"))
            val action=FormSubmit.parse(mapOf("event" to mapOf("type" to "survey-v1","name" to "Survey"),"default" to mapOf("do" to listOf(mapOf("effect" to "close")))))
            var effects=0;var tracking=0;var delivery:Deferred<Unit>?=null
            session.submit(action,listOf(input),"campaign-1","experience-1",{tracking++},{ event -> delivery=async {
                sdk.triggerEventNoShow(listOf(event),session.pageContext); Unit
            } },{effects++},{},{})
            delivery!!.await();assertEquals(1,sdk.getPendingDeliveries());assertEquals(1,effects);assertEquals(1,tracking)
            assertTrue(session.finished);assertEquals("true",session.state["submitted"])
            val original=records.single().toString()
            val data=records.single().getJSONArray("data").getJSONObject(0)
            assertEquals(" raw\ntext ",data.getJSONObject("customProps").getString("feedback"))
            assertEquals("campaign-1",data.getJSONObject("customProps").getString("campaignId"));assertFalse(data.getJSONObject("customProps").has("submitted"))
            assertEquals("form-owner",records.single().getJSONObject("user").getString("custom"))
            sdk.resetUser();sdk.restoreUserId("replacement");online=true;sdk.flushQueue()
            assertEquals(0,sdk.getPendingDeliveries());assertTrue(records.size>=2);assertTrue(records.all { it.toString()==original })
            assertEquals(1,effects);assertEquals(1,tracking)
        } finally { GravitySDK.instance.dispose();server.stop();GravitySDK.instance.errorReportingEnabled=true }
    }
}
