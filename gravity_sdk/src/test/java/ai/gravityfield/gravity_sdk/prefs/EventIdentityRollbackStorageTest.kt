package ai.gravityfield.gravity_sdk.prefs

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventIdentityRollbackStorageTest {
    // The origin/main reader uses this exact key and getString, with no decoding.
    private fun legacyRead(preferences: SharedPreferences): String? =
        preferences.getString("gravity_user_id", null)

    @Test fun legacyReaderKeepsReadingPlainUidThroughQueueIdentityOperations() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)
        preferences.edit().clear().putString("gravity_user_id", "001:legacy").commit()
        try {
            val storage = SharedPreferencesUserIdStorage(preferences)
            assertEquals("001:legacy", storage.read())
            storage.writeEventLifetime("lifetime-1")
            assertEquals("001:legacy", legacyRead(preferences))
            storage.changeIdentity("restored:日本語", "lifetime-2")
            assertEquals("restored:日本語", legacyRead(preferences))
            assertEquals("lifetime-2", preferences.getString("gravity_event_identity_lifetime", null))
            storage.write("server:{plain}")
            assertEquals("server:{plain}", legacyRead(preferences))
            assertEquals("lifetime-2", storage.readEventLifetime())
            storage.changeIdentity(null, "lifetime-3")
            assertNull(legacyRead(preferences))
            assertEquals("lifetime-3", preferences.getString("gravity_event_identity_lifetime", null))
        } finally { preferences.edit().clear().commit() }
    }

    @Test fun legacyWriterRemainsReadableWithoutReplacingTheSeparateToken() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            SharedPreferencesUserIdStorage(preferences).changeIdentity("current", "separate-token")
            // A rolled-back SDK can write its plain UID without understanding the queue token.
            preferences.edit().putString("gravity_user_id", "rollback-uid").commit()
            val reopened = SharedPreferencesUserIdStorage(preferences)
            assertEquals("rollback-uid", reopened.read())
            assertEquals("separate-token", reopened.readEventLifetime())
        } finally { preferences.edit().clear().commit() }
    }
}
