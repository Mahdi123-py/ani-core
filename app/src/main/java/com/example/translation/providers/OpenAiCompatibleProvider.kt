package com.example.translation.providers

import android.content.Context
import android.util.Log
import com.example.translation.model.ProviderExecutionSnapshot
import com.example.translation.model.ProviderTestResult
import com.example.translation.model.TranslationApiType
import com.example.translation.model.TranslationProviderConfig
import com.example.translation.model.TranslationRequest
import com.example.translation.model.TranslationResult
import com.example.translation.model.sanitizeDiagnosticText
import com.example.translation.prompt.TranslationPromptBuilder
import com.example.translation.validation.TranslationValidator
import com.example.translation.validation.ValidationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Strategy implementation for OpenAI-compatible Chat Completions providers,
 * including NVIDIA NIM (`https://integrate.api.nvidia.com/v1/chat/completions`)
 * and user-configured OpenAI-compatible endpoints.
 *
 * Always executes strictly from the passed [ProviderExecutionSnapshot] so in-flight jobs
 * are isolated from concurrent edits and never fall back across providers.
 */
class OpenAiCompatibleProvider(
    private val context: Context,
    private val clientOverride: OkHttpClient? = null
) : TranslationProvider {

    private val fallbackClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val httpClient: OkHttpClient
        get() = clientOverride ?: runCatching {
            com.example.network.AniCoreNetworkManager.getInstance(context)
                .getOkHttpClient(com.example.network.TrafficPurpose.AI_API)
        }.getOrNull() ?: fallbackClient

    override val id: String = "openai_compatible"
    override val displayName: String = "OpenAI-Compatible"

    override fun isConfigured(): Boolean = false

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        return TranslationResult.Error(
            message = "No explicit OpenAI-compatible provider snapshot selected.",
            isAuthError = true,
            isRetryable = false,
            providerName = displayName,
            stage = "Configuration"
        )
    }

    override suspend fun testConnection(): ProviderTestResult {
        return ProviderTestResult(false, "Select or enter a custom provider configuration to test.")
    }

    override suspend fun translate(
        request: TranslationRequest,
        snapshot: ProviderExecutionSnapshot
    ): TranslationResult = withContext(Dispatchers.IO) {
        val config = snapshot.config
        val providerLabel = config.displayName.ifBlank { config.apiType.label }
        val model = config.modelId.trim()
        val apiKey = snapshot.apiKey.trim()
        val endpoint = resolveChatCompletionsEndpoint(config)

        if (apiKey.isBlank()) {
            return@withContext TranslationResult.Error(
                message = "$providerLabel API key is missing.",
                isAuthError = true,
                isRetryable = false,
                providerName = providerLabel,
                modelName = model,
                stage = "Configuration"
            )
        }
        if (model.isBlank()) {
            return@withContext TranslationResult.Error(
                message = "$providerLabel model ID is missing.",
                isRetryable = false,
                providerName = providerLabel,
                modelName = model,
                stage = "Configuration"
            )
        }
        if (endpoint == null) {
            return@withContext TranslationResult.Error(
                message = "$providerLabel endpoint URL is invalid or missing.",
                isRetryable = false,
                providerName = providerLabel,
                modelName = model,
                stage = "Endpoint configuration"
            )
        }

        val systemInstruction = TranslationPromptBuilder.buildSystemInstruction(
            sourceLang = request.sourceLanguage,
            targetLang = request.targetLanguageName
        )
        val userContent = TranslationPromptBuilder.buildUserContent(request)

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemInstruction)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", userContent)
            })
        }

        val jsonBody = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            put("temperature", 0.2)
            put("stream", false)
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val httpRequest = try {
            Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "application/json")
                .post(jsonBody.toString().toRequestBody(mediaType))
                .build()
        } catch (e: Exception) {
            return@withContext TranslationResult.Error(
                message = "Invalid $providerLabel request configuration: ${sanitizeDiagnosticText(e.localizedMessage.orEmpty())}",
                isRetryable = false,
                providerName = providerLabel,
                modelName = model,
                stage = "Endpoint configuration"
            )
        }

        Log.i("Translation", "[Translation] Request started for $providerLabel (${config.apiType.label}) model=$model chunk=${request.chunkIndex}/${request.totalChunks}")
        try {
            httpClient.newCall(httpRequest).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                val code = response.code
                Log.i("Translation", "[Translation] HTTP status from $providerLabel: $code")

                if (!response.isSuccessful) {
                    val safeDetail = sanitizeDiagnosticText(extractErrorMessage(bodyStr))
                    Log.e("Translation", "[Translation] ERROR: $providerLabel returned HTTP $code: $safeDetail")
                    return@withContext mapHttpError(
                        code = code,
                        bodyStr = bodyStr,
                        safeDetail = safeDetail,
                        retryAfterHeader = response.header("Retry-After") ?: response.header("retry-after"),
                        providerLabel = providerLabel,
                        model = model
                    )
                }

                if (looksLikeHtmlOrNotFound(bodyStr)) {
                    return@withContext TranslationResult.Error(
                        message = "$providerLabel endpoint returned an unexpected HTML/non-JSON response. Check the Base URL.",
                        isRetryable = false,
                        httpStatusCode = code,
                        providerName = providerLabel,
                        modelName = model,
                        stage = "Endpoint configuration"
                    )
                }

                val textContent = extractMessageContent(bodyStr)
                if (textContent.isNullOrBlank()) {
                    Log.e("Translation", "[Translation] ERROR: $providerLabel returned empty message content")
                    return@withContext TranslationResult.Error(
                        message = "$providerLabel returned an invalid or empty response payload.",
                        isRetryable = true,
                        httpStatusCode = code,
                        providerName = providerLabel,
                        modelName = model,
                        stage = "Response extraction"
                    )
                }

                val expectedIds = request.entries.map { it.id }.toSet()
                when (val validation = TranslationValidator.validate(textContent, expectedIds)) {
                    is ValidationResult.Success -> {
                        TranslationResult.Success(
                            translations = validation.entries,
                            providerName = providerLabel
                        )
                    }
                    is ValidationResult.Failure -> {
                        Log.e("Translation", "[Translation] ERROR: JSON validation failed for $providerLabel: ${validation.reason}")
                        TranslationResult.Error(
                            message = "Invalid JSON structure from $providerLabel: ${validation.reason}",
                            isRetryable = true,
                            httpStatusCode = code,
                            providerName = providerLabel,
                            modelName = model,
                            stage = "JSON parsing"
                        )
                    }
                }
            }
        } catch (e: IOException) {
            val safeMsg = sanitizeDiagnosticText(e.localizedMessage ?: "timeout")
            Log.e("Translation", "[Translation] ERROR: Network error connecting to $providerLabel: $safeMsg")
            TranslationResult.Error(
                message = "Network error connecting to $providerLabel: $safeMsg",
                isRetryable = true,
                providerName = providerLabel,
                modelName = model,
                stage = "Network connection"
            )
        } catch (e: Exception) {
            val safeMsg = sanitizeDiagnosticText(e.localizedMessage ?: "unexpected error")
            Log.e("Translation", "[Translation] ERROR: $providerLabel failure: $safeMsg")
            TranslationResult.Error(
                message = "$providerLabel error: $safeMsg",
                isRetryable = true,
                providerName = providerLabel,
                modelName = model,
                stage = "Provider execution"
            )
        }
    }

    override suspend fun testConnection(snapshot: ProviderExecutionSnapshot): ProviderTestResult = withContext(Dispatchers.IO) {
        val config = snapshot.config
        val providerLabel = config.displayName.ifBlank { config.apiType.label }
        val model = config.modelId.trim()
        val apiKey = snapshot.apiKey.trim()
        val endpoint = resolveChatCompletionsEndpoint(config)

        if (endpoint == null) {
            return@withContext ProviderTestResult(false, "❌ Invalid Base URL\nEnter a valid http:// or https:// endpoint URL.")
        }
        if (model.isBlank()) {
            return@withContext ProviderTestResult(false, "❌ Missing Model ID\nEnter a valid model identifier.")
        }
        if (apiKey.isBlank()) {
            return@withContext ProviderTestResult(false, "❌ Missing API Key\nEnter an API key for $providerLabel.")
        }

        val testBody = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "Return exactly:\nOK")
                })
            })
            put("max_tokens", 10)
            put("temperature", 0.0)
            put("stream", false)
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val httpRequest = try {
            Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "application/json")
                .post(testBody.toString().toRequestBody(mediaType))
                .build()
        } catch (e: Exception) {
            return@withContext ProviderTestResult(
                false,
                "❌ Invalid configuration\n${sanitizeDiagnosticText(e.localizedMessage.orEmpty())}"
            )
        }

        try {
            httpClient.newCall(httpRequest).execute().use { response ->
                val code = response.code
                val bodyStr = response.body?.string().orEmpty()
                val safeDetail = sanitizeDiagnosticText(extractErrorMessage(bodyStr))

                if (!response.isSuccessful) {
                    return@withContext when {
                        code == 401 || code == 403 -> {
                            ProviderTestResult(
                                false,
                                "❌ Authentication failed\nProvider: $providerLabel\nHTTP status: $code\nError: $safeDetail\nRecommendation: Check your API key."
                            )
                        }
                        code == 404 && !safeDetail.contains("model", ignoreCase = true) && !bodyStr.contains("model", ignoreCase = true) -> {
                            ProviderTestResult(
                                false,
                                "❌ Invalid endpoint or resource not found\nProvider: $providerLabel\nHTTP status: 404\nError: $safeDetail\nRecommendation: Verify the Base URL (${config.baseUrl})."
                            )
                        }
                        code == 404 || safeDetail.contains("model", ignoreCase = true) || safeDetail.contains("not found", ignoreCase = true) -> {
                            ProviderTestResult(
                                false,
                                "❌ Model unavailable\nProvider: $providerLabel\nModel: $model\nHTTP status: $code\nError: $safeDetail"
                            )
                        }
                        code == 429 -> {
                            ProviderTestResult(
                                false,
                                "❌ Rate limit exceeded\nProvider: $providerLabel\nModel: $model\nHTTP status: 429\nError: $safeDetail"
                            )
                        }
                        else -> {
                            ProviderTestResult(
                                false,
                                "❌ Connection test failed\nProvider: $providerLabel\nModel: $model\nHTTP status: $code\nError: $safeDetail"
                            )
                        }
                    }
                }

                if (looksLikeHtmlOrNotFound(bodyStr)) {
                    return@withContext ProviderTestResult(
                        false,
                        "❌ Invalid endpoint response\nProvider: $providerLabel\nError: Endpoint returned HTML or non-JSON content."
                    )
                }

                val content = extractMessageContent(bodyStr)
                if (content.isNullOrBlank()) {
                    ProviderTestResult(
                        false,
                        "❌ Empty response\nProvider: $providerLabel\nModel: $model\nError: The API returned an empty or malformed response."
                    )
                } else {
                    ProviderTestResult(
                        true,
                        "✓ Connection successful\n✓ Authentication successful\n✓ Model '$model' available"
                    )
                }
            }
        } catch (e: IOException) {
            ProviderTestResult(
                false,
                "❌ Network error\nProvider: $providerLabel\nModel: $model\nError: ${sanitizeDiagnosticText(e.localizedMessage ?: "Connection timed out")}"
            )
        } catch (e: Exception) {
            ProviderTestResult(
                false,
                "❌ Connection error\nProvider: $providerLabel\nModel: $model\nError: ${sanitizeDiagnosticText(e.localizedMessage.orEmpty())}"
            )
        }
    }

    internal fun resolveChatCompletionsEndpoint(config: TranslationProviderConfig): String? {
        val raw = config.baseUrl.trim().ifBlank {
            if (config.apiType == TranslationApiType.NVIDIA_NIM) {
                TranslationApiType.NVIDIA_NIM.defaultBaseUrl
            } else {
                ""
            }
        }
        if (!TranslationProviderConfig.isValidHttpUrl(raw)) return null
        val trimmed = raw.trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    private fun mapHttpError(
        code: Int,
        bodyStr: String,
        safeDetail: String,
        retryAfterHeader: String?,
        providerLabel: String,
        model: String
    ): TranslationResult.Error {
        return when (code) {
            401, 403 -> TranslationResult.Error(
                message = "$providerLabel authentication failed ($code): $safeDetail",
                isAuthError = true,
                isRetryable = false,
                httpStatusCode = code,
                providerName = providerLabel,
                modelName = model,
                stage = "Authentication"
            )
            400, 422 -> {
                val isModelIssue = safeDetail.contains("model", ignoreCase = true) ||
                    safeDetail.contains("not found", ignoreCase = true) ||
                    safeDetail.contains("unsupported", ignoreCase = true)
                TranslationResult.Error(
                    message = if (isModelIssue) {
                        "$providerLabel model '$model' rejected ($code): $safeDetail"
                    } else {
                        "$providerLabel request rejected ($code): $safeDetail"
                    },
                    isRetryable = false,
                    httpStatusCode = code,
                    providerName = providerLabel,
                    modelName = model,
                    stage = if (isModelIssue) "Model lookup" else "Request validation"
                )
            }
            404 -> {
                val mentionsModel = safeDetail.contains("model", ignoreCase = true) ||
                    bodyStr.contains("model", ignoreCase = true)
                TranslationResult.Error(
                    message = if (mentionsModel) {
                        "$providerLabel model '$model' not found (HTTP 404): $safeDetail"
                    } else {
                        "$providerLabel endpoint not found (HTTP 404). Verify Base URL."
                    },
                    isRetryable = false,
                    httpStatusCode = code,
                    providerName = providerLabel,
                    modelName = model,
                    stage = if (mentionsModel) "Model lookup" else "Endpoint configuration"
                )
            }
            429 -> {
                val retrySec = retryAfterHeader?.trim()?.toLongOrNull()
                val msg = buildString {
                    append("$providerLabel rate limit exceeded (429).")
                    if (safeDetail.isNotBlank() && safeDetail != "HTTP error") {
                        append(" $safeDetail")
                    }
                    if (retrySec != null) {
                        append(" Retry-After: ${retrySec}s.")
                    }
                }
                TranslationResult.Error(
                    message = msg,
                    isQuotaError = true,
                    isRetryable = false,
                    httpStatusCode = code,
                    providerName = providerLabel,
                    modelName = model,
                    stage = "Rate limiting",
                    retryAfterSeconds = retrySec
                )
            }
            in 500..599 -> {
                val retrySec = retryAfterHeader?.trim()?.removeSuffix("s")?.toDoubleOrNull()?.toLong()?.coerceAtLeast(1L)
                TranslationResult.Error(
                    message = "$providerLabel server error ($code): $safeDetail",
                    isRetryable = true,
                    httpStatusCode = code,
                    providerName = providerLabel,
                    modelName = model,
                    stage = "Provider server",
                    retryAfterSeconds = retrySec
                )
            }
            else -> TranslationResult.Error(
                message = "$providerLabel returned HTTP $code: $safeDetail",
                isRetryable = true,
                httpStatusCode = code,
                providerName = providerLabel,
                modelName = model,
                stage = "Network request"
            )
        }
    }

    private fun looksLikeHtmlOrNotFound(body: String): Boolean {
        val trimmed = body.trim()
        return trimmed.equals("Not Found", ignoreCase = true) ||
            trimmed.startsWith("<!DOCTYPE", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
    }

    private fun extractMessageContent(json: String): String? {
        return try {
            val root = JSONObject(json)
            val choices = root.optJSONArray("choices") ?: return null
            if (choices.length() == 0) return null
            val choice = choices.getJSONObject(0)
            val message = choice.optJSONObject("message") ?: return null
            message.optString("content").ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractErrorMessage(body: String): String {
        val trimmed = body.trim()
        if (trimmed.isBlank()) return "Empty error response"
        return try {
            val root = JSONObject(trimmed)
            val errorObj = root.optJSONObject("error")
            val msg = errorObj?.optString("message")?.ifBlank { null }
                ?: root.optString("detail").ifBlank { null }
                ?: root.optString("message").ifBlank { null }
                ?: trimmed.take(200)
            msg
        } catch (_: Exception) {
            trimmed.take(200)
        }
    }
}
