package com.example.translation.model

data class SubtitleCue(
    val id: Int,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val text: String,
    val meta: String = ""
)

data class TranslationEntry(
    val id: Int,
    val text: String
)

data class TranslatedEntry(
    val id: Int,
    val translation: String
)

data class TranslationRequest(
    val entries: List<TranslationEntry>,
    val sourceLanguage: String = "auto",
    val targetLanguage: String,
    val targetLanguageName: String = targetLanguage,
    val contextEntries: List<TranslationEntry> = emptyList(),
    val chunkIndex: Int = 1,
    val totalChunks: Int = 1,
    val elapsedMillis: Long = 0L
)

sealed class TranslationResult {
    data class Success(
        val translations: List<TranslatedEntry>,
        val providerName: String
    ) : TranslationResult()

    data class Error(
        val message: String,
        val isRetryable: Boolean = true,
        val isAuthError: Boolean = false,
        val isQuotaError: Boolean = false,
        val httpStatusCode: Int? = null,
        val stage: String = "Network request",
        val providerName: String = "",
        val modelName: String = "",
        val retryAfterSeconds: Long? = null,
        val quotaMetric: String? = null
    ) : TranslationResult()
}

enum class TranslationState {
    IDLE,
    RUNNING,
    COMPLETED,
    FAILED_WAITING_FOR_USER
}

data class TranslationErrorInfo(
    val userSummary: String,
    val provider: String,
    val model: String,
    val chunkInfo: String = "N/A",
    val httpStatus: String = "N/A",
    val stage: String,
    val errorMessage: String,
    val exceptionClass: String = "",
    val exceptionMessage: String = "",
    val causeChain: String = "",
    val rootCause: String = "",
    val stackTrace: String = "",
    val location: String = "",
    val completedCues: String = "",
    val remainingCues: String = "",
    val retryAfterSeconds: Long? = null
)

fun sanitizeDiagnosticText(text: String): String {
    return text
        .replace(Regex("(?i)(api[_-]?key|key)=[a-zA-Z0-9_\\-]+"), "$1=REDACTED")
        .replace(Regex("AIzaSy[a-zA-Z0-9_\\-]{33}"), "REDACTED_API_KEY")
        .replace(Regex("nvapi-[a-zA-Z0-9_\\-]{8,}"), "REDACTED_API_KEY")
        .replace(Regex("sk-[a-zA-Z0-9_\\-]{8,}"), "REDACTED_API_KEY")
        .replace(Regex("Bearer\\s+[a-zA-Z0-9_\\-\\.]+"), "Bearer REDACTED")
}

fun createTranslationErrorInfo(
    userSummary: String,
    provider: String,
    model: String,
    stage: String,
    throwable: Throwable?,
    chunkInfo: String = "N/A",
    httpStatus: String = "N/A",
    customErrorMessage: String? = null,
    completedCues: String = "",
    remainingCues: String = "",
    retryAfterSeconds: Long? = null
): TranslationErrorInfo {
    val exceptionClass = throwable?.javaClass?.name.orEmpty()
    val rawMsg = throwable?.localizedMessage ?: throwable?.message ?: customErrorMessage.orEmpty()
    val sanitizedMsg = sanitizeDiagnosticText(rawMsg)

    // Build cause chain
    val causes = mutableListOf<String>()
    var curr = throwable?.cause
    var depth = 0
    var rootCauseException: Throwable? = null
    while (curr != null && depth < 10) {
        rootCauseException = curr
        val currMsg = curr.localizedMessage ?: curr.message ?: curr.javaClass.simpleName
        causes.add("${curr.javaClass.simpleName}: ${sanitizeDiagnosticText(currMsg)}")
        curr = curr.cause
        depth++
    }
    val causeChain = causes.joinToString(" -> ")
    val rootCauseStr = if (rootCauseException != null) {
        val rootMsg = rootCauseException.localizedMessage ?: rootCauseException.message ?: ""
        "${rootCauseException.javaClass.name}${if (rootMsg.isNotBlank()) ": ${sanitizeDiagnosticText(rootMsg)}" else ""}"
    } else ""

    // Stack trace sanitized
    val stackTraceStr = throwable?.let { t ->
        val sw = java.io.StringWriter()
        val pw = java.io.PrintWriter(sw)
        t.printStackTrace(pw)
        sanitizeDiagnosticText(sw.toString()).take(2500)
    }.orEmpty()

    // Location (first frame in com.example)
    val location = throwable?.stackTrace?.firstOrNull { elem ->
        elem.className.startsWith("com.example.")
    }?.let { "${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})" }.orEmpty()

    return TranslationErrorInfo(
        userSummary = userSummary,
        provider = provider,
        model = model,
        chunkInfo = chunkInfo,
        httpStatus = httpStatus,
        stage = stage,
        errorMessage = sanitizedMsg.ifBlank { "Unknown error" },
        exceptionClass = exceptionClass,
        exceptionMessage = sanitizedMsg,
        causeChain = causeChain,
        rootCause = rootCauseStr,
        stackTrace = stackTraceStr,
        location = location,
        completedCues = completedCues,
        remainingCues = remainingCues,
        retryAfterSeconds = retryAfterSeconds
    )
}

data class ProviderTestResult(
    val isSuccess: Boolean,
    val message: String
)

enum class TranslationApiType(
    val label: String,
    val description: String,
    val defaultBaseUrl: String
) {
    GOOGLE_AI_STUDIO(
        label = "Google AI Studio",
        description = "Direct Gemini API integration",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta"
    ),
    NVIDIA_NIM(
        label = "NVIDIA NIM",
        description = "NVIDIA NIM OpenAI-compatible Chat Completions API",
        defaultBaseUrl = "https://integrate.api.nvidia.com/v1"
    ),
    OPENAI_COMPATIBLE(
        label = "OpenAI-Compatible",
        description = "Any OpenAI Chat Completions compatible API endpoint",
        defaultBaseUrl = ""
    );

    companion object {
        fun fromName(raw: String?): TranslationApiType {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OPENAI_COMPATIBLE
        }
    }
}

data class TranslationProviderConfig(
    val id: String,
    val apiType: TranslationApiType,
    val displayName: String,
    val modelId: String,
    val baseUrl: String = "",
    val isBuiltIn: Boolean = false,
    val hasApiKey: Boolean = false,
    val needsAttentionReason: String? = null
) {
    val isCompleteAndValid: Boolean
        get() = needsAttentionReason == null &&
            displayName.isNotBlank() &&
            modelId.isNotBlank() &&
            hasApiKey &&
            (apiType == TranslationApiType.GOOGLE_AI_STUDIO || isValidHttpUrl(baseUrl))

    fun selectorDisplayTitle(): String = "${displayName.trim()} (${modelId.trim()})"

    companion object {
        const val GOOGLE_AI_STUDIO_ID = "google_ai_studio"

        fun isValidHttpUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (trimmed.isBlank()) return false
            val parsed = okhttp3.HttpUrl.run {
                trimmed.toHttpUrlOrNull()
            } ?: return false
            return (parsed.scheme == "http" || parsed.scheme == "https") && parsed.host.isNotBlank()
        }
    }
}

data class ProviderExecutionSnapshot(
    val config: TranslationProviderConfig,
    val apiKey: String
) {
    override fun toString(): String {
        return "ProviderExecutionSnapshot(id=${config.id}, apiType=${config.apiType}, displayName=${config.displayName}, modelId=${config.modelId})"
    }
}

data class ProviderValidationResult(
    val isValid: Boolean,
    val errorMessage: String? = null
)

fun validateCustomProviderFields(
    apiType: TranslationApiType,
    displayName: String,
    apiKey: String,
    modelId: String,
    baseUrl: String
): ProviderValidationResult {
    if (apiType == TranslationApiType.GOOGLE_AI_STUDIO) {
        return ProviderValidationResult(false, "Custom provider form supports NVIDIA NIM or OpenAI-Compatible providers.")
    }
    if (displayName.isBlank()) {
        return ProviderValidationResult(false, "Display Name is required.")
    }
    if (apiKey.isBlank()) {
        return ProviderValidationResult(false, "API Key is required.")
    }
    if (modelId.isBlank()) {
        return ProviderValidationResult(false, "Model ID is required.")
    }
    if (baseUrl.isBlank()) {
        return ProviderValidationResult(false, "Base URL / API Endpoint is required.")
    }
    if (!TranslationProviderConfig.isValidHttpUrl(baseUrl)) {
        return ProviderValidationResult(false, "Enter a valid http:// or https:// Base URL.")
    }
    return ProviderValidationResult(true, null)
}

data class TargetLanguage(
    val code: String,
    val displayName: String,
    val nativeName: String
) {
    val fullLabel: String
        get() = if (displayName.equals(nativeName, ignoreCase = true)) {
            displayName
        } else {
            "$displayName ($nativeName)"
        }
}
