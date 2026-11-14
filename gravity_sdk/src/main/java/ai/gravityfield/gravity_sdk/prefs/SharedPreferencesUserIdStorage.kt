package ai.gravityfield.gravity_sdk.prefs

import ai.gravityfield.gravity_sdk.session.UserIdStorage
import android.content.SharedPreferences
import java.io.IOException

/** Invoked only on the session storage IO queue; commit acknowledges durable identity changes. */
internal class SharedPreferencesUserIdStorage(private val preferences: SharedPreferences) : UserIdStorage {
    override fun read(): String? = try {
        preferences.getString(KEY, null)
    } catch (_: ClassCastException) {
        // A foreign value is not a UID; reset, restore or a server response can replace it.
        null
    }
    override fun write(uid: String) = change(uid, "Cannot persist server UID")
    override fun remove() = change(null, "Cannot remove server UID")

    override fun readEventLifetime(): String? = try {
        preferences.getString(LIFETIME_KEY, null)
    } catch (_: ClassCastException) { null }

    override fun writeEventLifetime(token: String) {
        val previous = readEventLifetime()
        try {
            if (!preferences.edit().putString(LIFETIME_KEY, token).commit())
                throw IOException("Cannot persist event identity lifetime")
        } catch (error: Exception) {
            try { lifetimeEditor(previous).apply() } catch (rollback: Exception) { error.addSuppressed(rollback) }
            throw error
        }
    }

    override fun changeIdentity(uid: String?, token: String) {
        val previousUid = read()
        val previousToken = readEventLifetime()
        try {
            // One SharedPreferences commit: a new UID can never coexist with the old token.
            if (!editor(uid).putString(LIFETIME_KEY, token).commit())
                throw IOException(if (uid == null) "Cannot remove server UID" else "Cannot persist server UID")
        } catch (error: Exception) {
            try {
                val rollback = editor(previousUid)
                if (previousToken == null) rollback.remove(LIFETIME_KEY) else rollback.putString(LIFETIME_KEY, previousToken)
                rollback.apply()
            } catch (rollback: Exception) { error.addSuppressed(rollback) }
            throw error
        }
    }

    private fun lifetimeEditor(token: String?): SharedPreferences.Editor = preferences.edit().let {
        if (token == null) it.remove(LIFETIME_KEY) else it.putString(LIFETIME_KEY, token)
    }

    private fun change(uid: String?, message: String) {
        val previous = read()
        try {
            if (!editor(uid).commit()) throw IOException(message)
        } catch (error: Exception) {
            // Android applies commitToMemory before disk IO, even when commit returns false.
            // Restore the process cache; failure of this best-effort rollback never hides the original error.
            try { editor(previous).apply() } catch (rollback: Exception) { error.addSuppressed(rollback) }
            throw error
        }
    }
    private fun editor(uid: String?): SharedPreferences.Editor = preferences.edit().let {
        if (uid == null) it.remove(KEY) else it.putString(KEY, uid)
    }
    private companion object {
        const val KEY = "gravity_user_id"
        const val LIFETIME_KEY = "gravity_event_identity_lifetime"
    }
}
