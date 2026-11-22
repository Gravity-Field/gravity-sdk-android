package ai.gravityfield.gravity_sdk.assistant.access

import ai.gravityfield.gravity_sdk.utils.Logger
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Strings encrypted with an AES-GCM key from Android Keystore and kept in private preferences.
 * Unreadable entries, for example after the key was lost, are dropped. Calls block on disk.
 */
@RequiresApi(Build.VERSION_CODES.M)
internal class EncryptedPreferences(context: Context) {

    companion object {
        private const val TAG = "AssistantStorage"
        private const val PREFERENCES = "gravity_assistant_sessions"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "gravity_assistant_sessions"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
    }

    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    @Synchronized
    fun read(key: String): String? {
        val name = entryName(key)
        val stored = preferences.getString(name, null) ?: return null
        return try {
            val secretKey = existingKey() ?: throw IllegalStateException("No key")
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val ivSize = bytes[0].toInt()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, bytes, 1, ivSize))
            String(cipher.doFinal(bytes, 1 + ivSize, bytes.size - 1 - ivSize), Charsets.UTF_8)
        } catch (e: Exception) {
            Logger.i(TAG, "Stored value is unreadable: ${e.javaClass.simpleName}")
            commit(preferences.edit().remove(name))
            null
        }
    }

    /** A value that cannot be encrypted is not persisted. */
    @Synchronized
    fun write(key: String, value: String) {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))

            val bytes = byteArrayOf(iv.size.toByte()) + iv + encrypted
            commit(preferences.edit().putString(entryName(key), Base64.encodeToString(bytes, Base64.NO_WRAP)))
        } catch (e: Exception) {
            Logger.i(TAG, "Value is kept in memory only: ${e.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun remove(key: String) {
        commit(preferences.edit().remove(entryName(key)))
    }

    /** Writes synchronously, so a change is on disk before the call returns. */
    private fun commit(editor: SharedPreferences.Editor) {
        if (!editor.commit()) Logger.i(TAG, "Preferences change is not saved to disk")
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    /** Hashed so that section and uid are not stored in plain text. */
    private fun entryName(key: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
