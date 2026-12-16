package ai.gravityfield.gravity_sdk.network
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class RequestTransportRecoveryDeviceTest : RequestTransportContract() {
    override fun context(): Context = InstrumentationRegistry.getInstrumentation().targetContext
}
