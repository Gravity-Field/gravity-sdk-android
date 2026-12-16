package ai.gravityfield.sdk

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** Applies large text before Activity/theme resource access, without changing device settings. */
class AccessibleTooltipDemoActivity : TooltipDemoActivity() {
    override fun attachBaseContext(newBase: Context) {
        val configuration=Configuration(newBase.resources.configuration).apply {
            fontScale=2f
            setLayoutDirection(Locale("ar"))
        }
        super.attachBaseContext(newBase.createConfigurationContext(configuration))
    }
}
