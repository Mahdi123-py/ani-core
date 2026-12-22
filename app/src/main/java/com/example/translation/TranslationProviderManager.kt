package com.example.translation

import android.content.Context
import com.example.translation.model.ProviderExecutionSnapshot
import com.example.translation.model.ProviderTestResult
import com.example.translation.model.TranslationApiType
import com.example.translation.model.TranslationProviderConfig
import com.example.translation.model.TranslationRequest
import com.example.translation.model.TranslationResult
import com.example.translation.providers.GoogleAIStudioProvider
import com.example.translation.providers.OpenAiCompatibleProvider
import okhttp3.OkHttpClient

/**
 * Coordinates explicit provider resolution and strategy dispatch.
 *
 * Strictly executes ONLY the explicitly selected provider (or pre-captured job snapshot).
 * Never performs automatic cross-provider fallback, hidden priority selection, or OpenCode routing.
 */
class TranslationProviderManager(
    private val context: Context,
    val repository: TranslationProviderRepository = TranslationProviderRepository(context),
    val googleProvider: GoogleAIStudioProvider = GoogleAIStudioProvider(context),
    val openAiCompatibleProvider: OpenAiCompatibleProvider = OpenAiCompatibleProvider(context)
) {

    constructor(
        context: Context,
        clientOverride: OkHttpClient
    ) : this(
        context = context,
        repository = TranslationProviderRepository(context),
        googleProvider = GoogleAIStudioProvider(context, clientOverride),
        openAiCompatibleProvider = OpenAiCompatibleProvider(context, clientOverride)
    )

    fun getAllProviders(): List<TranslationProviderConfig> = repository.getAllProviders()

    fun getValidProviders(): List<TranslationProviderConfig> = repository.getValidProviders()

    fun resolveSnapshot(providerId: String): ProviderExecutionSnapshot? {
        if (providerId.isBlank()) return null
        return repository.getExecutionSnapshot(providerId)
    }

    suspend fun translate(
        request: TranslationRequest,
        providerId: String,
        snapshotOverride: ProviderExecutionSnapshot? = null,
        onProviderStatus: ((providerName: String, statusMessage: String) -> Unit)? = null
    ): TranslationResult {
        val snapshot = snapshotOverride ?: resolveSnapshot(providerId)
        if (snapshot == null) {
            val configuredConfig = repository.getProviderConfig(providerId)
            val name = configuredConfig?.displayName ?: "Selected Provider"
            val reason = configuredConfig?.needsAttentionReason
                ?: if (providerId.isBlank()) {
                    "No translation provider was selected."
                } else {
                    "Selected provider is not configured or no longer exists."
                }
            return TranslationResult.Error(
                message = reason,
                isAuthError = true,
                isRetryable = false,
                providerName = name,
                modelName = configuredConfig?.modelId.orEmpty(),
                stage = "Configuration"
            )
        }

        val providerDisplayName = snapshot.config.displayName
        onProviderStatus?.invoke(providerDisplayName, "Contacting $providerDisplayName...")

        return when (snapshot.config.apiType) {
            TranslationApiType.GOOGLE_AI_STUDIO -> googleProvider.translate(request, snapshot)
            TranslationApiType.NVIDIA_NIM,
            TranslationApiType.OPENAI_COMPATIBLE -> openAiCompatibleProvider.translate(request, snapshot)
        }
    }

    suspend fun testConnection(
        config: TranslationProviderConfig,
        apiKey: String
    ): ProviderTestResult {
        val snapshot = ProviderExecutionSnapshot(config = config, apiKey = apiKey.trim())
        return when (config.apiType) {
            TranslationApiType.GOOGLE_AI_STUDIO -> googleProvider.testConnection(snapshot)
            TranslationApiType.NVIDIA_NIM,
            TranslationApiType.OPENAI_COMPATIBLE -> openAiCompatibleProvider.testConnection(snapshot)
        }
    }

    suspend fun testConnectionById(providerId: String): ProviderTestResult {
        val snapshot = repository.getExecutionSnapshot(providerId)
            ?: return ProviderTestResult(
                false,
                repository.getProviderConfig(providerId)?.needsAttentionReason
                    ?: "Provider configuration is incomplete or missing."
            )
        return testConnection(snapshot.config, snapshot.apiKey)
    }
}
