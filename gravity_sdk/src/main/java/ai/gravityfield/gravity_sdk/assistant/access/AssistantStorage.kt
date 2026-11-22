package ai.gravityfield.gravity_sdk.assistant.access

import ai.gravityfield.gravity_sdk.network.GuestSession
import android.content.Context
import android.os.Build
import org.json.JSONObject

/** Guest sessions by section and uid. Calls may block on disk and must run off the main thread. */
internal interface GuestSessionStorage {

    fun read(key: String): GuestSession?

    fun write(key: String, session: GuestSession)

    /** Removes the session only if it still holds [accessToken]. */
    fun remove(key: String, accessToken: String)
}

/** Dialog to resume after a restart; [sessionId] binds a guest dialog to its session. */
internal data class ResumeBinding(
    val threadId: String,
    val updatedAtMillis: Long,
    val sessionId: String?,
)

/** Resume bindings by section, uid and access mode. Calls may block on disk and must run off the main thread. */
internal interface ResumeBindingStorage {

    fun read(key: String): ResumeBinding?

    fun write(key: String, binding: ResumeBinding)

    fun remove(key: String)
}

/**
 * Process-wide persistent assistant data. Encrypted with an Android Keystore key on API 23+;
 * below that, and before initialization, values live only as long as the process.
 */
internal object AssistantSecureStorage {

    @Volatile
    var preferences: EncryptedPreferences? = null
        private set

    fun initialize(context: Context) {
        if (preferences != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        synchronized(this) {
            if (preferences == null) preferences = EncryptedPreferences(context.applicationContext)
        }
    }
}

internal object AssistantSessionStore : GuestSessionStorage {

    private const val PREFIX = "guest:"

    private val memory = mutableMapOf<String, GuestSession>()

    @Synchronized
    override fun read(key: String): GuestSession? {
        memory[key]?.let { return it }
        val stored = AssistantSecureStorage.preferences?.read(PREFIX + key) ?: return null
        return try {
            val json = JSONObject(stored)
            GuestSession(
                sessionId = json.getString("sessionId"),
                accessToken = json.getString("accessToken"),
                resourceId = json.getString("resourceId"),
            ).also { memory[key] = it }
        } catch (e: Exception) {
            AssistantSecureStorage.preferences?.remove(PREFIX + key)
            null
        }
    }

    @Synchronized
    override fun write(key: String, session: GuestSession) {
        memory[key] = session
        val json = JSONObject()
            .put("sessionId", session.sessionId)
            .put("accessToken", session.accessToken)
            .put("resourceId", session.resourceId)
        AssistantSecureStorage.preferences?.write(PREFIX + key, json.toString())
    }

    @Synchronized
    override fun remove(key: String, accessToken: String) {
        if (read(key)?.accessToken != accessToken) return
        memory.remove(key)
        AssistantSecureStorage.preferences?.remove(PREFIX + key)
    }
}

internal object AssistantResumeStore : ResumeBindingStorage {

    private const val PREFIX = "resume:"

    private val memory = mutableMapOf<String, ResumeBinding>()

    @Synchronized
    override fun read(key: String): ResumeBinding? {
        memory[key]?.let { return it }
        val stored = AssistantSecureStorage.preferences?.read(PREFIX + key) ?: return null
        return try {
            val json = JSONObject(stored)
            ResumeBinding(
                threadId = json.getString("threadId"),
                updatedAtMillis = json.getLong("updatedAt"),
                sessionId = json.optString("sessionId").takeIf { it.isNotEmpty() },
            ).also { memory[key] = it }
        } catch (e: Exception) {
            AssistantSecureStorage.preferences?.remove(PREFIX + key)
            null
        }
    }

    @Synchronized
    override fun write(key: String, binding: ResumeBinding) {
        memory[key] = binding
        val json = JSONObject()
            .put("threadId", binding.threadId)
            .put("updatedAt", binding.updatedAtMillis)
            .put("sessionId", binding.sessionId ?: "")
        AssistantSecureStorage.preferences?.write(PREFIX + key, json.toString())
    }

    @Synchronized
    override fun remove(key: String) {
        memory.remove(key)
        AssistantSecureStorage.preferences?.remove(PREFIX + key)
    }
}
