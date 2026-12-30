package com.sultan.aiaagent.ai

import com.sultan.aiaagent.core.agent.ModelRoute
import com.sultan.aiaagent.core.llm.ClaudeProvider
import com.sultan.aiaagent.core.llm.Endpoint
import com.sultan.aiaagent.core.llm.ErrorKind
import com.sultan.aiaagent.core.llm.GeminiProvider
import com.sultan.aiaagent.core.llm.LlmException
import com.sultan.aiaagent.core.llm.LlmProvider
import com.sultan.aiaagent.core.llm.ModelInfo
import com.sultan.aiaagent.core.llm.OpenAiProvider
import com.sultan.aiaagent.core.llm.ProviderId
import com.sultan.aiaagent.core.local.LocalEngine
import com.sultan.aiaagent.core.local.LocalProvider
import com.sultan.aiaagent.data.SecretStore
import com.sultan.aiaagent.data.SettingsStore
import okhttp3.OkHttpClient

/** Builds the active provider and its fallbacks from the user's settings. */
class ProviderManager(
    private val settings: SettingsStore,
    private val secrets: SecretStore,
    private val client: OkHttpClient,
    private val local: LocalEngine,
) {
    fun isConfigured(id: ProviderId): Boolean =
        if (id == ProviderId.LOCAL) settings.value.config(id).model.isNotBlank() else secrets.has(SecretStore.apiKey(id))

    fun model(id: ProviderId): String = settings.value.config(id).model.ifBlank {
        when (id) {
            ProviderId.CLAUDE -> ClaudeProvider.DEFAULT_MODEL
            ProviderId.OPENAI -> OpenAiProvider.DEFAULT_MODEL
            ProviderId.GEMINI -> GeminiProvider.DEFAULT_MODEL
            ProviderId.LOCAL -> ""
        }
    }

    fun provider(id: ProviderId): LlmProvider {
        if (id == ProviderId.LOCAL) return LocalProvider(local)
        val config = settings.value.config(id)
        val secret = secrets.get(SecretStore.apiKey(id)) ?: throw LlmException(ErrorKind.NOT_CONFIGURED, "No API key is configured for ${id.label}")
        fun endpoint(default: String) = Endpoint(config.baseUrl.ifBlank { default }, secret, config.viaProxy && config.baseUrl.isNotBlank())
        return when (id) {
            ProviderId.CLAUDE -> ClaudeProvider(endpoint(ClaudeProvider.DEFAULT_BASE_URL), client)
            ProviderId.OPENAI -> OpenAiProvider(endpoint(OpenAiProvider.DEFAULT_BASE_URL), client)
            else -> GeminiProvider(endpoint(GeminiProvider.DEFAULT_BASE_URL), client)
        }
    }

    /** The active provider first. Others follow only when the user switched automatic fallback on. */
    fun routes(): List<ModelRoute> {
        val s = settings.value
        val ids = listOf(s.provider) + if (s.automaticFallback) ProviderId.entries.filter { it != s.provider } else emptyList()
        return ids.filter(::isConfigured).mapNotNull { id ->
            val p = try { provider(id) } catch (e: LlmException) { if (id == s.provider && !s.automaticFallback) throw e else null }
            p?.let { ModelRoute(it, model(id), s.config(id).effort.ifBlank { null }) }
        }
    }

    /** Lists models, which proves address and key without spending tokens. */
    suspend fun test(id: ProviderId): List<ModelInfo> = provider(id).listModels()
}
