package com.zuby.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.zuby.app.agent.SpeechLanguage
import com.zuby.app.model.ApiKeys
import com.zuby.app.model.Models
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts small pieces of data with an AES key that never leaves the phone's Android Keystore.
 * Each [alias] is its own key.
 */
class Sealer(private val alias: String) {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    /** The 12-byte IV followed by the sealed bytes. */
    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    /** Null when the data can't be opened, for example after the key was reset. */
    fun open(sealed: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
        cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

/** The API keys, each encrypted with a key that never leaves the phone's Android Keystore. */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val sealer = Sealer(ALIAS)

    var openRouterKey: String
        get() = read(OPENROUTER)
        set(value) = write(OPENROUTER, value)

    /** The user's own free Google AI Studio key, for the free brain. */
    var geminiKey: String
        get() = read(GEMINI)
        set(value) = write(GEMINI, value)

    private fun read(name: String): String {
        val stored = prefs.getString(name, null) ?: return ""
        val bytes = try {
            Base64.decode(stored, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            return ""
        }
        return sealer.open(bytes)?.toString(Charsets.UTF_8)?.let { ApiKeys.clean(it) } ?: ""
    }

    private fun write(name: String, value: String) {
        val clean = ApiKeys.clean(value)
        if (clean.isEmpty()) {
            prefs.edit().remove(name).apply()
            return
        }
        val sealed = sealer.seal(clean.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    companion object {
        // Kept the same as earlier ZUBY builds so an existing OpenRouter key still opens.
        private const val ALIAS = "zuby_secrets"
        private const val OPENROUTER = "openrouter"
        private const val GEMINI = "gemini"
    }
}

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var primaryModel: String
        get() = prefs.getString("model_main", Models.DEFAULT_MAIN) ?: Models.DEFAULT_MAIN
        set(value) = prefs.edit().putString("model_main", value.trim()).apply()

    var fallbackModel: String
        get() = prefs.getString("model_backup", Models.DEFAULT_BACKUP) ?: Models.DEFAULT_BACKUP
        set(value) = prefs.edit().putString("model_backup", value.trim()).apply()

    var language: String
        get() = prefs.getString("language", SpeechLanguage.AUTO) ?: SpeechLanguage.AUTO
        set(value) = prefs.edit().putString("language", value.trim()).apply()

    /** Ask for a yes before sending, calling, posting or deleting. Off: a 3-second countdown instead. */
    var askFirst: Boolean
        get() = prefs.getBoolean("ask_first", true)
        set(value) = prefs.edit().putBoolean("ask_first", value).apply()

    /** Use the free Google AI Studio tier as the brain when there's no OpenRouter key, or as the backup. */
    var freeBrain: Boolean
        get() = prefs.getBoolean("free_brain", false)
        set(value) = prefs.edit().putBoolean("free_brain", value).apply()

    var freeBrainModel: String
        get() = prefs.getString("free_brain_model", Models.FREE_GEMINI) ?: Models.FREE_GEMINI
        set(value) = prefs.edit().putString("free_brain_model", value.trim().ifEmpty { Models.FREE_GEMINI }).apply()

    /** Only start a voice command after hearing the wake word. Off by default to save battery. */
    var wakeWord: Boolean
        get() = prefs.getBoolean("wake_word", false)
        set(value) = prefs.edit().putBoolean("wake_word", value).apply()

    /** The wake phrase; "zuby" / "hey zuby" are always accepted too. */
    var wakePhrase: String
        get() = prefs.getString("wake_phrase", "hey zuby") ?: "hey zuby"
        set(value) = prefs.edit().putString("wake_phrase", value.trim().ifEmpty { "hey zuby" }).apply()

    /** Accent color name for buttons and highlights. */
    var accent: String
        get() = prefs.getString("accent", "lime") ?: "lime"
        set(value) = prefs.edit().putString("accent", value).apply()
}
