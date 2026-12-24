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
import com.example.translation.security.SecureKeyStorage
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
import java.util.concurrent.atomic.AtomicInteger

class GoogleAIStudioProvider(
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

    override val id: String = TranslationProviderConfig.GOOGLE_AI_STUDIO_ID
    override val displayName: String = "Google AI Studio"

    private val activeRequests = AtomicInteger(0)
    private val totalRequestCounter = AtomicInteger(0)

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        val CURATED_MODELS = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-pro",
            "gemini-2.0-flash",
            "gemini-1.5-flash",
            "gemini-1.5-pro"
        )
    }

    private val prefs = context.getSharedPreferences("anicore_settings", Context.MODE_PRIVATE)

    fun getSelectedModel(): String {
        val stored = prefs.getString("google_ai_model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        // Normalize legacy invalid placeholder if present
        if (stored == "gemini-3.5-flash" || stored == "gemini-3.1-pro-preview") {
            return DEFAULT_MODEL
        }
        return stored.trim().removePrefix("models/").ifEmpty { DEFAULT_MODEL }
    }

    fun setSelectedModel(model: String) {
        val clean = model.trim().removePrefix("models/").ifEmpty { DEFAULT_MODEL }
        prefs.edit().putString("google_ai_model", clean).apply()
    }

    override fun isConfigured(): Boolean {
        val key = SecureKeyStorage.getGoogleApiKey(context)
        return key.isNotBlank()
    }

    /**
     * Queries Google AI Studio's models endpoint to discover models available to the user's API key.
     * Returns a list of text/chat model IDs that support content generation, filtering out
     * image, embedding, audio, speech, TTS, and specialized non-text models.
     */
    suspend fun discoverAvailableModels(): List<String> = withContext(Dispatchers.IO) {
        val apiKey = SecureKeyStorage.getGoogleApiKey(context).trim()
        if (apiKey.isBlank()) return@withContext CURATED_MODELS

        val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey"
        val httpRequest = try {
            Request.Builder().url(url).get().build()
        } catch (_: Exception) {
            return@withContext CURATED_MODELS
        }

        try {
            httpClient.newCall(httpRequest).execute().use { response ->
                if (!response.isSuccessful) return@withContext CURATED_MODELS
                val body = response.body?.string().orEmpty()
                val root = JSONObject(body)
                val modelsArr = root.optJSONArray("models") ?: return@withContext CURATED_MODELS

                val excludedSubstrings = listOf(
                    "embedding", "embed", "imagen", "image", "audio", "speech", "tts",
                    "chirp", "whisper", "aqa", "robot", "bison", "gecko", "vision"
                )

                val discovered = mutableListOf<String>()
                for (i in 0 until modelsArr.length()) {
                    val mObj = modelsArr.optJSONObject(i) ?: continue
                    val name = mObj.optString("name", "").removePrefix("models/")
                    val lowerName = name.lowercase()

                    // Exclude non-text, image, audio, vision-only, or embedding models
                    if (excludedSubstrings.any { lowerName.contains(it) }) continue

                    val methods = mObj.optJSONArray("supportedGenerationMethods")
                    var supportsGenerate = false
                    if (methods != null) {
                        for (j in 0 until methods.length()) {
                            if (methods.optString(j) == "generateContent") {
                                supportsGenerate = true
                                break
                            }
                        }
                    }
                    if (supportsGenerate && name.isNotBlank() && (lowerName.startsWith("gemini") || lowerName.startsWith("gemma"))) {
                        discovered.add(name)
                    }
                }

                val allModels = (CURATED_MODELS + discovered).distinct()
                allModels.sortedWith(
                    compareByDescending<String> { it == DEFAULT_MODEL }
                        .thenByDescending { it.contains("2.5") }
                        .thenByDescending { it.contains("2.0") }
                        .thenByDescending { it.contains("1.5") }
                        .thenByDescending { it.contains("flash") }
                        .thenBy { it }
                )
            }
        } catch (_: Exception) {
            CURATED_MODELS
        }
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        val snapshot = ProviderExecutionSnapshot(
            config = TranslationProviderConfig(
                id = id,
                apiType = TranslationApiType.GOOGLE_AI_STUDIO,
                displayName = displayName,
                modelId = getSelectedModel(),
                baseUrl = TranslationApiType.GOOGLE_AI_STUDIO.defaultBaseUrl,
                isBuiltIn = true,
                hasApiKey = isConfigured()
            ),
            apiKey = SecureKeyStorage.getGoogleApiKey(context).trim()
        )
        return translate(request, snapshot)
    }

    override suspend fun translate(
        request: TranslationRequest,
        snapshot: ProviderExecutionSnapshot
    ): TranslationResult = withContext(Dispatchers.IO) {
        val apiKey = snapshot.apiKey.trim()
        val providerLabel = snapshot.config.displayName.ifBlank { displayName }
        val model = snapshot.config.modelId.trim().removePrefix("models/").ifEmpty { DEFAULT_MODEL }

        if (apiKey.isBlank()) {
            return@withContext TranslationResult.Error(
                message = "$providerLabel API key is not configured.",
                isAuthError = true,
                isRetryable = false,
                providerName = providerLabel,
                modelName = model,
                stage = "Configuration"
            )
        }

        val baseEndpoint = snapshot.config.baseUrl.trimEnd('/').ifBlank {
            TranslationApiType.GOOGLE_AI_STUDIO.defaultBaseUrl
        }
        val endpoint = "$baseEndpoint/models/$model:generateContent?key=$apiKey"

        val systemInstruction = TranslationPromptBuilder.buildSystemInstruction(
            sourceLang = request.sourceLanguage,
            targetLang = request.targetLanguageName
        )
        val userContent = TranslationPromptBuilder.buildUserContent(request)

        val jsonBody = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().apply {
                    put(JSONObject().apply { put("text", systemInstruction) })
                })
            })
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", userContent) })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("responseMimeType", "application/json")
                put("responseSchema", JSONObject().apply {
                    put("type", "ARRAY")
                    put("description", "List of translated subtitle cues")
                    put("items", JSONObject().apply {
                        put("type", "OBJECT")
                        put("properties", JSONObject().apply {
                            put("id", JSONObject().apply {
                                put("type", "INTEGER")
                                put("description", "The subtitle cue ID matching the requested input")
                            })
                            put("text", JSONObject().apply {
                                put("type", "STRING")
                                put("description", "The translated dialogue text")
                            })
                        })
                        put("required", JSONArray().apply {
                            put("id")
                            put("text")
                        })
                    })
                })
                put("temperature", 0.2)
            })
            put("safetySettings", JSONArray().apply {
                val categories = listOf(
                    "HARM_CATEGORY_HARASSMENT",
                    "HARM_CATEGORY_HATE_SPEECH",
                    "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                    "HARM_CATEGORY_DANGEROUS_CONTENT"
                )
                for (cat in categories) {
                    put(JSONObject().apply {
                        put("category", cat)
                        put("threshold", "BLOCK_ONLY_HIGH")
                    })
                }
            })
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val httpRequest = try {
            Request.Builder()
                .url(endpoint)
                .post(jsonBody.toString().toRequestBody(mediaType))
                .build()
        } catch (e: Exception) {
            Log.e("Translation", "[Translation] ERROR: Failed to build HTTP request: ${e.localizedMessage}")
            return@withContext TranslationResult.Error(
                message = "Invalid Google AI Studio configuration: ${e.localizedMessage}",
                isRetryable = false,
                providerName = displayName,
                modelName = model,
                stage = "Request preparation"
            )
        }

        val active = activeRequests.incrementAndGet()
        val reqNumber = totalRequestCounter.incrementAndGet()
        val startTime = System.currentTimeMillis()
        val inputChars = userContent.length + systemInstruction.length
        val estimatedTokens = (inputChars / 4).coerceAtLeast(1)
        val elapsedSec = request.elapsedMillis / 1000

        Log.i("Translation", "[Gemini] Request started")
        Log.i("Translation", "[Gemini] Chunk = ${request.chunkIndex}/${request.totalChunks}")
        Log.i("Translation", "[Gemini] Input characters = $inputChars")
        Log.i("Translation", "[Gemini] Estimated tokens = $estimatedTokens")
        Log.i("Translation", "[Gemini] Active requests = $active")
        Log.i("Translation", "[Gemini] Elapsed translation time = ${elapsedSec}s")

        try {
            val providerLabelShown = providerLabel
            httpClient.newCall(httpRequest).execute().use { response ->
                val responseBody = response.body?.string().orEmpty()
                val code = response.code
                Log.i("Translation", "[Translation] HTTP status: $code")

                if (!response.isSuccessful) {
                    val msg = sanitizeDiagnosticText(extractErrorMessage(responseBody))
                    Log.e("Translation", "[Translation] ERROR: $providerLabelShown returned HTTP $code: $msg")
                    return@withContext when (code) {
                        400 -> {
                            if (msg.contains("API_KEY_INVALID", ignoreCase = true) || msg.contains("API key not valid", ignoreCase = true)) {
                                TranslationResult.Error(
                                    message = "$providerLabelShown authentication failed: invalid API key.",
                                    isAuthError = true,
                                    isRetryable = false,
                                    httpStatusCode = code,
                                    providerName = providerLabelShown,
                                    modelName = model,
                                    stage = "Authentication"
                                )
                            } else if (msg.contains("is not found", ignoreCase = true) || msg.contains("not supported", ignoreCase = true)) {
                                TranslationResult.Error(
                                    message = "$providerLabelShown model '$model' not found or unsupported: $msg",
                                    isRetryable = false,
                                    httpStatusCode = code,
                                    providerName = providerLabelShown,
                                    modelName = model,
                                    stage = "Model validation"
                                )
                            } else {
                                TranslationResult.Error(
                                    message = "$providerLabelShown request rejected ($code): $msg",
                                    isRetryable = true,
                                    httpStatusCode = code,
                                    providerName = providerLabelShown,
                                    modelName = model,
                                    stage = "Network request"
                                )
                            }
                        }
                        401, 403 -> TranslationResult.Error(
                            message = "$providerLabelShown authentication failed ($code). Check your API key.",
                            isAuthError = true,
                            isRetryable = false,
                            httpStatusCode = code,
                            providerName = providerLabelShown,
                            modelName = model,
                            stage = "Authentication"
                        )
                        404 -> TranslationResult.Error(
                            message = "$providerLabelShown model '$model' not found (HTTP 404).",
                            isRetryable = false,
                            httpStatusCode = code,
                            providerName = providerLabelShown,
                            modelName = model,
                            stage = "Model lookup"
                        )
                        429 -> {
                            val retryHeader = response.header("Retry-After") ?: response.header("retry-after")
                            val (parsedRetryDelay, safeQuotaInfo) = extractQuotaDetails(responseBody)
                            val effectiveRetryAfter = retryHeader ?: parsedRetryDelay ?: "N/A"

                            Log.w("Translation", "[Gemini] Rate limited")
                            Log.w("Translation", "[Gemini] HTTP = 429")
                            Log.w("Translation", "[Gemini] Retry-After = $effectiveRetryAfter")
                            Log.w("Translation", "[Gemini] Chunk = ${request.chunkIndex}/${request.totalChunks}")
                            Log.w("Translation", "[Gemini] Request count = $reqNumber")
                            Log.w("Translation", "[Gemini] Active requests = $active")
                            Log.w("Translation", "[Gemini] Safe quota information = ${safeQuotaInfo ?: "RESOURCE_EXHAUSTED"}")

                            val quotaMsg = buildString {
                                append("$providerLabelShown quota exceeded (rate limit 429).")
                                if (msg.isNotBlank() && msg != "HTTP error" && msg != "Unknown error") {
                                    append(" $msg")
                                }
                                if (effectiveRetryAfter != "N/A") {
                                    append(" Retry-After: $effectiveRetryAfter.")
                                }
                                if (!safeQuotaInfo.isNullOrBlank()) {
                                    append(" Quota detail: $safeQuotaInfo.")
                                }
                            }
                            val retrySec = effectiveRetryAfter.removeSuffix("s").toDoubleOrNull()?.toLong()
                                ?: parsedRetryDelay?.removeSuffix("s")?.toDoubleOrNull()?.toLong()
                                ?: Regex("([0-9]+(?:\\.[0-9]+)?)\\s*s").find(msg)?.groupValues?.get(1)?.toDoubleOrNull()?.toLong()

                            TranslationResult.Error(
                                message = quotaMsg,
                                isQuotaError = true,
                                isRetryable = false,
                                httpStatusCode = code,
                                providerName = providerLabelShown,
                                modelName = model,
                                stage = "Rate limiting",
                                retryAfterSeconds = retrySec,
                                quotaMetric = safeQuotaInfo
                            )
                        }
                        500, 502, 503, 504 -> {
                            val retryHeader = response.header("Retry-After") ?: response.header("retry-after")
                            val retrySec = retryHeader?.trim()?.removeSuffix("s")?.toDoubleOrNull()?.toLong()?.coerceAtLeast(1L)
                            TranslationResult.Error(
                                message = "$providerLabelShown server temporarily unavailable ($code).",
                                isRetryable = true,
                                httpStatusCode = code,
                                providerName = providerLabelShown,
                                modelName = model,
                                stage = "Provider server",
                                retryAfterSeconds = retrySec
                            )
                        }
                        else -> TranslationResult.Error(
                            message = "$providerLabelShown error HTTP $code: $msg",
                            isRetryable = code !in setOf(400, 401, 403, 404, 422, 429),
                            httpStatusCode = code,
                            providerName = providerLabelShown,
                            modelName = model,
                            stage = "Network request"
                        )
                    }
                }

                val duration = System.currentTimeMillis() - startTime
                Log.i("Translation", "[Gemini] Request succeeded")
                Log.i("Translation", "[Gemini] HTTP = 200")
                Log.i("Translation", "[Gemini] Duration = ${duration}ms")

                Log.i("Translation", "[Translation] Response received")
                val textContent = extractGeminiResponseText(responseBody)
                if (textContent.isNullOrBlank()) {
                    Log.e("Translation", "[Translation] ERROR: Model returned empty response content")
                    return@withContext TranslationResult.Error(
                        message = "$providerLabelShown returned an empty response.",
                        isRetryable = true,
                        httpStatusCode = code,
                        providerName = providerLabelShown,
                        modelName = model,
                        stage = "Response extraction"
                    )
                }

                Log.i("Translation", "[Translation] Response parsing started")
                Log.i("Translation", "[Translation] JSON validation started")
                val expectedIds = request.entries.map { it.id }.toSet()
                when (val validation = TranslationValidator.validate(textContent, expectedIds)) {
                    is ValidationResult.Success -> {
                        Log.i("Translation", "[Translation] JSON validation successful")
                        TranslationResult.Success(
                            translations = validation.entries,
                            providerName = providerLabelShown
                        )
                    }
                    is ValidationResult.Failure -> {
                        Log.e("Translation", "[Translation] ERROR: JSON validation failed: ${validation.reason}")
                        TranslationResult.Error(
                            message = "Invalid JSON structure from model: ${validation.reason}",
                            isRetryable = true,
                            httpStatusCode = code,
                            providerName = providerLabelShown,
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
            Log.e("Translation", "[Translation] ERROR: Unexpected exception in $providerLabel: $safeMsg")
            TranslationResult.Error(
                message = "Unexpected error in $providerLabel: $safeMsg",
                isRetryable = true,
                providerName = providerLabel,
                modelName = model,
                stage = "Provider execution"
            )
        } finally {
            activeRequests.decrementAndGet()
        }
    }

    override suspend fun testConnection(): ProviderTestResult {
        val snapshot = ProviderExecutionSnapshot(
            config = TranslationProviderConfig(
                id = id,
                apiType = TranslationApiType.GOOGLE_AI_STUDIO,
                displayName = displayName,
                modelId = getSelectedModel(),
                baseUrl = TranslationApiType.GOOGLE_AI_STUDIO.defaultBaseUrl,
                isBuiltIn = true,
                hasApiKey = isConfigured()
            ),
            apiKey = SecureKeyStorage.getGoogleApiKey(context).trim()
        )
        return testConnection(snapshot)
    }

    override suspend fun testConnection(snapshot: ProviderExecutionSnapshot): ProviderTestResult = withContext(Dispatchers.IO) {
        val apiKey = snapshot.apiKey.trim()
        if (apiKey.isBlank()) {
            return@withContext ProviderTestResult(false, "No API key entered. Please enter your Google AI Studio API key.")
        }

        val model = snapshot.config.modelId.trim().removePrefix("models/").ifEmpty { DEFAULT_MODEL }
        if (model.isBlank()) {
            return@withContext ProviderTestResult(false, "No model configured. Select or enter a model ID.")
        }

        val baseEndpoint = snapshot.config.baseUrl.trimEnd('/').ifBlank {
            TranslationApiType.GOOGLE_AI_STUDIO.defaultBaseUrl
        }
        val endpoint = "$baseEndpoint/models/$model:generateContent?key=$apiKey"
        val testBody = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply {
                            put("text", "Return exactly:\nOK")
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("maxOutputTokens", 10)
                put("temperature", 0.0)
            })
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val httpRequest = try {
            Request.Builder()
                .url(endpoint)
                .post(testBody.toString().toRequestBody(mediaType))
                .build()
        } catch (e: Exception) {
            return@withContext ProviderTestResult(false, "Invalid configuration: ${sanitizeDiagnosticText(e.localizedMessage.orEmpty())}")
        }

        try {
            httpClient.newCall(httpRequest).execute().use { response ->
                val code = response.code
                val responseBody = response.body?.string().orEmpty()

                if (!response.isSuccessful) {
                    val msg = sanitizeDiagnosticText(extractErrorMessage(responseBody))
                    return@withContext when {
                        code == 400 && (msg.contains("API_KEY_INVALID", ignoreCase = true) || msg.contains("API key not valid", ignoreCase = true)) -> {
                            ProviderTestResult(
                                false,
                                "❌ Authentication failed\nProvider: Google AI Studio\nHTTP status: $code\nError: $msg\nRecommendation: Check the API key entered in Settings."
                            )
                        }
                        code == 400 || code == 404 -> {
                            ProviderTestResult(
                                false,
                                "❌ Model unavailable\nProvider: Google AI Studio\nModel: $model\nHTTP status: $code\nError: $msg\nRecommendation: The configured model '$model' could not be used with the supplied credentials."
                            )
                        }
                        code == 401 || code == 403 -> {
                            ProviderTestResult(
                                false,
                                "❌ Authentication failed\nProvider: Google AI Studio\nHTTP status: $code\nError: $msg\nRecommendation: Check your Google AI Studio API key and project permissions."
                            )
                        }
                        code == 429 -> {
                            ProviderTestResult(
                                false,
                                "❌ Quota exceeded\nProvider: Google AI Studio\nModel: $model\nHTTP status: 429\nError: $msg\nRecommendation: Google AI Studio rate limit reached. Check your quota or try again in a few moments."
                            )
                        }
                        else -> {
                            ProviderTestResult(
                                false,
                                "❌ Connection test failed\nProvider: Google AI Studio\nModel: $model\nHTTP status: $code\nError: $msg"
                            )
                        }
                    }
                }

                val text = extractGeminiResponseText(responseBody)
                if (text.isNullOrBlank()) {
                    ProviderTestResult(
                        false,
                        "❌ Empty response\nProvider: Google AI Studio\nModel: $model\nHTTP status: 200\nError: The model returned an empty generation response."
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
                "❌ Network error\nProvider: Google AI Studio\nModel: $model\nError: ${sanitizeDiagnosticText(e.localizedMessage ?: "Connection timed out")}\nRecommendation: Check your internet connection."
            )
        } catch (e: Exception) {
            ProviderTestResult(
                false,
                "❌ Connection error\nProvider: Google AI Studio\nModel: $model\nError: ${sanitizeDiagnosticText(e.localizedMessage.orEmpty())}"
            )
        }
    }

    private fun extractGeminiResponseText(json: String): String? {
        return try {
            val root = JSONObject(json)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val first = candidates.getJSONObject(0)
            val content = first.optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            if (parts.length() == 0) return null

            val sb = java.lang.StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val text = part.optString("text", "")
                if (text.isNotEmpty()) {
                    sb.append(text)
                }
            }
            sb.toString().ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractErrorMessage(json: String): String {
        return try {
            val root = JSONObject(json)
            val error = root.optJSONObject("error")
            error?.optString("message") ?: "Unknown error"
        } catch (_: Exception) {
            "HTTP error"
        }
    }

    private fun extractQuotaDetails(json: String): Pair<String?, String?> {
        return try {
            val root = JSONObject(json)
            val error = root.optJSONObject("error") ?: return Pair(null, null)
            val details = error.optJSONArray("details")
            var retryDelay: String? = null
            var quotaInfo: String? = null

            if (details != null) {
                for (i in 0 until details.length()) {
                    val detail = details.optJSONObject(i) ?: continue
                    val type = detail.optString("@type", "")
                    if (type.contains("RetryInfo", ignoreCase = true)) {
                        val delay = detail.optString("retryDelay", "")
                        if (delay.isNotBlank()) retryDelay = delay
                    }
                    if (type.contains("QuotaFailure", ignoreCase = true)) {
                        val violations = detail.optJSONArray("violations")
                        if (violations != null && violations.length() > 0) {
                            val firstV = violations.optJSONObject(0)
                            val desc = firstV?.optString("description", "")
                            if (!desc.isNullOrBlank()) {
                                quotaInfo = desc.replace(Regex("consumer\\s+'[^']+'"), "consumer 'REDACTED'")
                            }
                        }
                    }
                    if (type.contains("ErrorInfo", ignoreCase = true) && quotaInfo == null) {
                        val reason = detail.optString("reason", "")
                        val metadata = detail.optJSONObject("metadata")
                        val metric = metadata?.optString("quota_metric", "") ?: ""
                        val limit = metadata?.optString("quota_limit", "") ?: ""
                        if (reason.isNotBlank() || metric.isNotBlank()) {
                            quotaInfo = listOf(reason, metric, limit).filter { it.isNotBlank() }.joinToString(", ")
                        }
                    }
                }
            }
            Pair(retryDelay, quotaInfo)
        } catch (_: Exception) {
            Pair(null, null)
        }
    }
}
