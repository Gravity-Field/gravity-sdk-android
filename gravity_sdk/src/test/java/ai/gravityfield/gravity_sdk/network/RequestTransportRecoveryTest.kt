package ai.gravityfield.gravity_sdk.network
import android.content.Context
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RequestTransportRecoveryTest : RequestTransportContract() {
    override fun context(): Context = RuntimeEnvironment.getApplication()
}
