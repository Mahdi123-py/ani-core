package com.example.translation

import android.content.Context
import com.example.translation.model.ProviderExecutionSnapshot
import com.example.translation.model.TranslationApiType
import com.example.translation.model.TranslationProviderConfig
import com.example.translation.model.validateCustomProviderFields
import com.example.translation.providers.GoogleAIStudioProvider
import com.example.translation.security.SecureKeyStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Single source of truth for persisted AI translation provider configurations.
 *
 * Non-secret metadata (ID, API type, display name, model ID, endpoint URL) is stored as JSON in
 * SharedPreferences (`anicore_settings`), while API keys are stored strictly encrypted per providerId
 * in [SecureKeyStorage].
 */
class TranslationProviderRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "anicore_settings"
        private const val KEY_CUSTOM_PROVIDERS = "translation_custom_providers_v1"
        private const val KEY_SELECTED_PROVIDER_ID = "translation_selected_provider_id_v1"
        private const val KEY_MIGRATED_V1 = "translation_providers_migrated_v1"

        // Legacy single-provider keys (preserved only for one-time migration)
        private const val LEGACY_CUSTOM_ENABLED = "custom_provider_enabled"
        private const val LEGACY_CUSTOM_NAME = "custom_provider_name"
        private const val LEGACY_CUSTOM_URL = "custom_provider_url"
        private const val LEGACY_CUSTOM_MODEL = "custom_provider_model"
        private const val LEGACY_GOOGLE_MODEL = "google_ai_model"
    }

    private val _providersFlow = MutableStateFlow<List<TranslationProviderConfig>>(emptyList())
    val providersFlow: StateFlow<List<TranslationProviderConfig>> = _providersFlow.asStateFlow()

    init {
        migrateLegacyConfigurationIfNeeded()
        refresh()
    }

    fun refresh() {
        _providersFlow.value = buildAllProvidersList()
    }

    fun getGoogleModel(): String {
        val stored = prefs.getString(LEGACY_GOOGLE_MODEL, GoogleAIStudioProvider.DEFAULT_MODEL)
            ?: GoogleAIStudioProvider.DEFAULT_MODEL
        if (stored == "gemini-3.5-flash" || stored == "gemini-3.1-pro-preview") {
            return GoogleAIStudioProvider.DEFAULT_MODEL
        }
        return stored.trim().removePrefix("models/").ifEmpty { GoogleAIStudioProvider.DEFAULT_MODEL }
    }

    fun getGoogleProviderConfig(): TranslationProviderConfig {
        val apiKey = SecureKeyStorage.getGoogleApiKey(appContext).trim()
        val model = getGoogleModel()
        val attention = when {
            apiKey.isBlank() -> "API key not configured"
            model.isBlank() -> "Model ID not configured"
            else -> null
        }
        return TranslationProviderConfig(
            id = TranslationProviderConfig.GOOGLE_AI_STUDIO_ID,
            apiType = TranslationApiType.GOOGLE_AI_STUDIO,
            displayName = "Google AI Studio",
            modelId = model,
            baseUrl = TranslationApiType.GOOGLE_AI_STUDIO.defaultBaseUrl,
            isBuiltIn = true,
            hasApiKey = apiKey.isNotBlank(),
            needsAttentionReason = attention
        )
    }

    fun getCustomProviders(): List<TranslationProviderConfig> {
        val rawJson = prefs.getString(KEY_CUSTOM_PROVIDERS, null).orEmpty()
        if (rawJson.isBlank()) return emptyList()

        return try {
            val array = JSONArray(rawJson)
            val result = mutableListOf<TranslationProviderConfig>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                if (id.isBlank()) continue
                val apiType = TranslationApiType.fromName(obj.optString("apiType", ""))
                val displayName = obj.optString("displayName", "").trim()
                val modelId = obj.optString("modelId", "").trim()
                val baseUrl = obj.optString("baseUrl", "").trim()
                val attentionAttr = obj.optString("needsAttentionReason", "").trim().ifBlank { null }
                val apiKey = SecureKeyStorage.getProviderApiKey(appContext, id).trim()

                val computedAttention = attentionAttr ?: when {
                    displayName.isBlank() -> "Display Name is missing"
                    apiKey.isBlank() -> "API key is missing"
                    modelId.isBlank() -> "Model ID is missing"
                    !TranslationProviderConfig.isValidHttpUrl(baseUrl) -> "Valid Base URL is missing"
                    else -> null
                }

                result.add(
                    TranslationProviderConfig(
                        id = id,
                        apiType = apiType,
                        displayName = displayName.ifBlank { apiType.label },
                        modelId = modelId,
                        baseUrl = baseUrl,
                        isBuiltIn = false,
                        hasApiKey = apiKey.isNotBlank(),
                        needsAttentionReason = computedAttention
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun buildAllProvidersList(): List<TranslationProviderConfig> {
        return listOf(getGoogleProviderConfig()) + getCustomProviders()
    }

    fun getAllProviders(): List<TranslationProviderConfig> {
        val list = buildAllProvidersList()
        _providersFlow.value = list
        return list
    }

    fun getValidProviders(): List<TranslationProviderConfig> {
        return getAllProviders().filter { it.isCompleteAndValid }
    }

    fun getProviderConfig(providerId: String): TranslationProviderConfig? {
        return getAllProviders().firstOrNull { it.id == providerId }
    }

    fun getExecutionSnapshot(providerId: String): ProviderExecutionSnapshot? {
        val config = getProviderConfig(providerId) ?: return null
        if (!config.isCompleteAndValid) return null
        val apiKey = SecureKeyStorage.getProviderApiKey(appContext, config.id).trim()
        if (apiKey.isBlank()) return null
        return ProviderExecutionSnapshot(config = config, apiKey = apiKey)
    }

    fun addCustomProvider(
        apiType: TranslationApiType,
        displayName: String,
        apiKey: String,
        modelId: String,
        baseUrl: String
    ): Result<TranslationProviderConfig> {
        val cleanName = displayName.trim()
        val cleanKey = apiKey.trim()
        val cleanModel = modelId.trim()
        val cleanUrl = baseUrl.trim()

        val validation = validateCustomProviderFields(apiType, cleanName, cleanKey, cleanModel, cleanUrl)
        if (!validation.isValid) {
            return Result.failure(IllegalArgumentException(validation.errorMessage ?: "Invalid provider configuration."))
        }

        val id = "provider_${UUID.randomUUID()}"
        SecureKeyStorage.saveProviderApiKey(appContext, id, cleanKey)

        val newConfig = TranslationProviderConfig(
            id = id,
            apiType = apiType,
            displayName = cleanName,
            modelId = cleanModel,
            baseUrl = cleanUrl,
            isBuiltIn = false,
            hasApiKey = true,
            needsAttentionReason = null
        )

        val updatedList = getCustomProviders() + newConfig
        persistCustomProviders(updatedList)
        refresh()
        return Result.success(newConfig)
    }

    fun updateCustomProvider(
        providerId: String,
        apiType: TranslationApiType,
        displayName: String,
        apiKey: String,
        modelId: String,
        baseUrl: String
    ): Result<TranslationProviderConfig> {
        val existing = getCustomProviders()
        val targetIndex = existing.indexOfFirst { it.id == providerId }
        if (targetIndex < 0) {
            return Result.failure(IllegalArgumentException("Provider not found."))
        }

        val cleanName = displayName.trim()
        val cleanKey = apiKey.trim()
        val cleanModel = modelId.trim()
        val cleanUrl = baseUrl.trim()

        val validation = validateCustomProviderFields(apiType, cleanName, cleanKey, cleanModel, cleanUrl)
        if (!validation.isValid) {
            return Result.failure(IllegalArgumentException(validation.errorMessage ?: "Invalid provider configuration."))
        }

        SecureKeyStorage.saveProviderApiKey(appContext, providerId, cleanKey)

        val updatedConfig = TranslationProviderConfig(
            id = providerId,
            apiType = apiType,
            displayName = cleanName,
            modelId = cleanModel,
            baseUrl = cleanUrl,
            isBuiltIn = false,
            hasApiKey = true,
            needsAttentionReason = null
        )

        val mutable = existing.toMutableList()
        mutable[targetIndex] = updatedConfig
        persistCustomProviders(mutable)
        refresh()
        return Result.success(updatedConfig)
    }

    fun removeCustomProvider(providerId: String) {
        if (providerId == TranslationProviderConfig.GOOGLE_AI_STUDIO_ID) return
        val updated = getCustomProviders().filterNot { it.id == providerId }
        SecureKeyStorage.removeProviderApiKey(appContext, providerId)
        persistCustomProviders(updated)
        if (getLastSelectedProviderId() == providerId) {
            prefs.edit().remove(KEY_SELECTED_PROVIDER_ID).apply()
        }
        refresh()
    }

    fun getLastSelectedProviderId(): String? {
        return prefs.getString(KEY_SELECTED_PROVIDER_ID, null)?.trim()?.ifBlank { null }
    }

    fun setLastSelectedProviderId(providerId: String) {
        prefs.edit().putString(KEY_SELECTED_PROVIDER_ID, providerId.trim()).apply()
    }

    private fun persistCustomProviders(providers: List<TranslationProviderConfig>) {
        val array = JSONArray()
        for (provider in providers) {
            array.put(
                JSONObject().apply {
                    put("id", provider.id)
                    put("apiType", provider.apiType.name)
                    put("displayName", provider.displayName)
                    put("modelId", provider.modelId)
                    put("baseUrl", provider.baseUrl)
                    if (!provider.needsAttentionReason.isNullOrBlank()) {
                        put("needsAttentionReason", provider.needsAttentionReason)
                    }
                }
            )
        }
        prefs.edit().putString(KEY_CUSTOM_PROVIDERS, array.toString()).apply()
    }

    /**
     * One-time safe migration from legacy single custom provider + OpenCode removal.
     * Google AI Studio API key & model remain preserved in their existing storage slots.
     */
    private fun migrateLegacyConfigurationIfNeeded() {
        if (prefs.getBoolean(KEY_MIGRATED_V1, false)) {
            return
        }

        // Remove any lingering legacy OpenCode key so it can never be reused anywhere
        SecureKeyStorage.clearLegacyOpenCodeApiKey(appContext)

        val hadCustomProvidersAlready = !prefs.getString(KEY_CUSTOM_PROVIDERS, null).isNullOrBlank()
        if (!hadCustomProvidersAlready) {
            val legacyEnabled = prefs.getBoolean(LEGACY_CUSTOM_ENABLED, false)
            val legacyName = prefs.getString(LEGACY_CUSTOM_NAME, null)?.trim().orEmpty()
            val legacyUrl = prefs.getString(LEGACY_CUSTOM_URL, null)?.trim().orEmpty()
            val legacyModel = prefs.getString(LEGACY_CUSTOM_MODEL, null)?.trim().orEmpty()
            val legacyKey = SecureKeyStorage.getCustomApiKey(appContext).trim()

            val hasNonDefaultCustomSettings =
                legacyEnabled ||
                    legacyKey.isNotBlank() ||
                    (legacyName.isNotBlank() && legacyName != "Custom Provider") ||
                    (legacyUrl.isNotBlank() && legacyUrl != "https://api.openai.com/v1") ||
                    (legacyModel.isNotBlank() && legacyModel != "gpt-4o-mini")

            if (hasNonDefaultCustomSettings) {
                val inferredType = if (legacyUrl.contains("integrate.api.nvidia.com", ignoreCase = true)) {
                    TranslationApiType.NVIDIA_NIM
                } else {
                    TranslationApiType.OPENAI_COMPATIBLE
                }
                val resolvedUrl = legacyUrl.ifBlank {
                    if (inferredType == TranslationApiType.NVIDIA_NIM) TranslationApiType.NVIDIA_NIM.defaultBaseUrl else ""
                }
                val resolvedModel = legacyModel.ifBlank { "" }
                val resolvedName = legacyName.ifBlank {
                    if (inferredType == TranslationApiType.NVIDIA_NIM) "NVIDIA NIM" else "Migrated Custom Provider"
                }

                val missing = buildList {
                    if (legacyKey.isBlank()) add("API key")
                    if (resolvedModel.isBlank()) add("Model ID")
                    if (!TranslationProviderConfig.isValidHttpUrl(resolvedUrl)) add("Base URL")
                }

                val id = "migrated_${UUID.randomUUID()}"
                if (legacyKey.isNotBlank()) {
                    SecureKeyStorage.saveProviderApiKey(appContext, id, legacyKey)
                }

                val migratedConfig = TranslationProviderConfig(
                    id = id,
                    apiType = inferredType,
                    displayName = resolvedName,
                    modelId = resolvedModel,
                    baseUrl = resolvedUrl,
                    isBuiltIn = false,
                    hasApiKey = legacyKey.isNotBlank(),
                    needsAttentionReason = if (missing.isNotEmpty()) {
                        "Migrated configuration needs ${missing.joinToString(", ")}"
                    } else {
                        null
                    }
                )
                persistCustomProviders(listOf(migratedConfig))
            }
        }

        // Clear legacy custom flags/key only after new store has been written
        SecureKeyStorage.clearLegacyCustomApiKey(appContext)
        prefs.edit()
            .remove(LEGACY_CUSTOM_ENABLED)
            .putBoolean(KEY_MIGRATED_V1, true)
            .apply()
    }
}
