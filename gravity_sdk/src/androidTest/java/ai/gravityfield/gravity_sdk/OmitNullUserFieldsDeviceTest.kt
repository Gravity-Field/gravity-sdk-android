package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OmitNullUserFieldsDeviceTest {
    @Test fun realTransportOmitsAnonymousAndAbsentUserFieldsAcrossEndpoints() = runBlocking {
        val reporting=GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled=false
        val server=RecordingServer().also{it.start()}
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        GravitySDK.initialize(context,"local-key","local-section",{})
        val sdk=GravitySDK.instance;sdk.setOptions(null,null,server.url)
        val page=PageContext(ContextType.OTHER,emptyList(),"/user-wire")
        try {
            sdk.resetUser()
            sdk.trackViewNoShow(page)
            sdk.triggerEventNoShow(emptyList(),page)
            sdk.getContentBySelector("local",page)
            sdk.getContentByCampaignId("local",page)
            sdk.getContentByGroupSelector("local",page)
            sdk.setUser("custom-owner","custom-session")
            sdk.triggerEventNoShow(emptyList(),page)
            assertEquals(6,server.recorded.size)
            assertEquals(0,server.recorded.first().body.getJSONObject("user").length())
            server.recorded.drop(1).dropLast(1).forEach {
                assertEquals(setOf("uid","ses"),it.body.getJSONObject("user").keys().asSequence().toSet())
            }
            val custom=server.recorded.last().body.getJSONObject("user")
            assertEquals(setOf("custom","ses"),custom.keys().asSequence().toSet())
            assertEquals("custom-owner",custom.getString("custom"))
            for(request in server.recorded){
                val user=request.body.getJSONObject("user")
                assertFalse(user.keys().asSequence().any{user.get(it)==JSONObject.NULL})
                assertTrue(request.body.getJSONObject("device").has("tracking"))
            }
        }finally{sdk.dispose();server.stop();GravitySDK.instance.errorReportingEnabled=reporting}
    }
}
