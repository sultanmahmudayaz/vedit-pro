package com.sultan.aiaagent.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.sultan.aiaagent.core.llm.ModelPrice
import com.sultan.aiaagent.core.llm.ProviderId
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable data class Price(val input: Double, val output: Double) { fun toModelPrice() = ModelPrice(input, output) }

@Serializable
data class ProviderConfig(
    val model: String = "",
    /** Empty uses the provider's own address. */
    val baseUrl: String = "",
    /** The address is the owner's backend proxy, which holds the real API key. */
    val viaProxy: Boolean = false,
    val effort: String = "",
    val price: Price? = null,
)

@Serializable
data class LocalConfig(
    val contextSize: Int = 4096,
    val threads: Int = 4,
    val temperature: Float = 0.6f,
    val topP: Float = 0.9f,
    val maxTokens: Int = 512,
    val unloadAfterMinutes: Int = 5,
)

@Serializable
data class AppSettings(
    val bangla: Boolean = false,
    /** system, light or dark */
    val theme: String = "system",
    val onboarded: Boolean = false,
    val provider: ProviderId = ProviderId.CLAUDE,
    val providers: Map<ProviderId, ProviderConfig> = emptyMap(),
    val automaticFallback: Boolean = false,
    val quickCommands: Boolean = true,
    val local: LocalConfig = LocalConfig(),
    val voiceLanguage: String = "bn-BD",
    val speakReplies: Boolean = true,
    val continuousVoice: Boolean = false,
    val useMemory: Boolean = true,
    val agentMayRemember: Boolean = true,
    val floatingButton: Boolean = false,
    val externalTrigger: Boolean = false,
    val appLock: Boolean = false,
    val maxSteps: Int = 25,
) {
    fun config(id: ProviderId) = providers[id] ?: ProviderConfig()
    fun with(id: ProviderId, change: ProviderConfig.() -> ProviderConfig) = copy(providers = providers + (id to config(id).change()))
}

/** Interface language, readable from composables and services alike. */
object Lang {
    var bangla by mutableStateOf(false)
        internal set
}

fun tr(en: String, bn: String): String = if (Lang.bangla) bn else en

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val state = MutableStateFlow(load())
    val flow: StateFlow<AppSettings> = state.asStateFlow()
    val value get() = state.value

    init { Lang.bangla = value.bangla }

    private fun load() = prefs.getString("json", null)
        ?.let { runCatching { json.decodeFromString<AppSettings>(it) }.getOrNull() } ?: AppSettings()

    @Synchronized
    fun update(change: (AppSettings) -> AppSettings) {
        val next = change(state.value)
        prefs.edit { putString("json", json.encodeToString(next)) }
        state.value = next
        Lang.bangla = next.bangla
    }
}

/** API keys and tokens, encrypted with a key that never leaves the Android Keystore. */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build(),
            )
        }.generateKey()
    }

    private val mutableChanges = MutableStateFlow(0)
    /** Counts saved and deleted keys, so that a screen showing which providers are set up can follow. */
    val changes = mutableChanges.asStateFlow()

    fun has(name: String) = prefs.contains(name)

    @Synchronized
    fun put(name: String, value: String?) {
        if (value.isNullOrBlank()) { prefs.edit { remove(name) }; mutableChanges.value++; return }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()); updateAAD(name.toByteArray()) }
        val data = cipher.iv + cipher.doFinal(value.trim().toByteArray())
        prefs.edit { putString(name, Base64.encodeToString(data, Base64.NO_WRAP)) }
        mutableChanges.value++
    }

    /** Null when nothing is stored or the Keystore key was lost (for example after restoring to another phone). */
    @Synchronized
    fun get(name: String): String? {
        val data = prefs.getString(name, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, IV))
            cipher.updateAAD(name.toByteArray())
            cipher.doFinal(data, IV, data.size - IV).decodeToString()
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    companion object {
        private const val ALIAS = "sultan-secrets"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV = 12
        const val TRIGGER_TOKEN = "trigger-token"
        fun apiKey(id: ProviderId) = "api-key-${id.name}"
    }
}
