package com.example.data.anicli

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Explicit lifecycle state for user-completed Miruro browser verification.
 *
 * A session is only marked [VERIFIED] after real navigation completes on Miruro and an
 * authenticated/session-bearing Gecko request returns a non-challenge 2xx response.
 */
enum class MiruroVerificationState {
    NOT_REQUIRED,
    CHALLENGE_DETECTED,
    WAITING_FOR_USER,
    VERIFYING,
    VERIFIED,
    VERIFICATION_FAILED,
    SESSION_EXPIRED
}

enum class MiruroBrowserPageState {
    IDLE,
    LOADING,
    CHALLENGE_ACTIVE,
    MIRURO_PAGE_LOADED,
    NAVIGATION_FAILED
}

/**
 * Non-sensitive runtime & synchronization diagnostics for Miruro's GeckoView stack.
 * Never stores cookies, Set-Cookie headers, cf_clearance values, or challenge tokens.
 */
data class MiruroRuntimeDiagnostics(
    val runtimeIdentityHash: String? = null,
    val executorIdentityHash: String? = null,
    val executorMatchesRuntime: Boolean = false,
    val activeSessionIdentityHash: String? = null,
    val activeSessionPrivateMode: Boolean? = null,
    val activeSessionContextId: String? = null,
    val lastFetchFlags: Int? = null,
    val lastUserAgentOverridden: Boolean = false,
    val lastTransportUsed: String = "none",
    val lastProbeHttpCode: Int? = null,
    val lastProbeFinalUrl: String? = null,
    val lastProbeContentType: String? = null,
    val lastProbeWasChallenge: Boolean? = null,
    val lastProbeRedirected: Boolean? = null,
    val lastBrowserUrl: String? = null,
    val lastBrowserTitle: String? = null,
    val browserPageState: MiruroBrowserPageState = MiruroBrowserPageState.IDLE,
    val bridgeInstalled: Boolean = false,
    val bridgeConnected: Boolean = false,
    val persistedProfileProbed: Boolean = false,
    val restoredFromPersistedProfile: Boolean = false,
    val lastInvalidationReason: String? = null,
    val lastProbeFailureKind: String? = null,
    val resolvedUserAgentPresent: Boolean = false,
    val vpnRoutingMismatchWarning: Boolean = false
)

enum class MiruroFailureKind {
    NETWORK_ERROR,
    TIMEOUT,
    HTTP_ERROR,
    CLOUDFLARE_CHALLENGE,
    UNEXPECTED_FORMAT,
    PARSE_ERROR
}

data class MiruroHttpResponse(
    val httpCode: Int,
    val finalUrl: String,
    val contentType: String?,
    val headers: Map<String, String>,
    val body: String
) {
    val isSuccessful: Boolean get() = httpCode in 200..299

    fun headerIgnoreCase(name: String): String? {
        return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }
}

class MiruroSearchException(
    val kind: MiruroFailureKind,
    override val message: String,
    val httpCode: Int? = null,
    val finalUrl: String? = null,
    val contentType: String? = null,
    cause: Throwable? = null
) : IOException(message, cause)

data class MiruroSearchDiagnostics(
    val requestUrl: String,
    val finalUrl: String?,
    val httpCode: Int?,
    val contentType: String?,
    val durationMs: Long,
    val responseFormat: String,
    val isCloudflareChallenge: Boolean,
    val hasItemsMarker: Boolean,
    val rawEntryCount: Int,
    val convertedCount: Int,
    val failureKind: MiruroFailureKind?,
    val transportName: String,
    val sanitizedExcerpt: String
)

/**
 * Shared Cloudflare challenge detection helper used by both HTTP transport and page verification.
 * Never logs or exposes cookie values, clearance tokens, or challenge nonces.
 */
object MiruroChallengeDetector {
    fun isChallengeResponse(
        httpCode: Int,
        headers: Map<String, String>,
        body: String
    ): Boolean {
        val cfMitigated = headers.entries
            .firstOrNull { it.key.equals("cf-mitigated", ignoreCase = true) }
            ?.value
        if (cfMitigated.equals("challenge", ignoreCase = true)) return true
        if (isChallengeHtml(body)) return true
        if (httpCode == 403 || httpCode == 503) {
            if (body.contains("challenges.cloudflare.com", ignoreCase = true) ||
                body.contains("_cf_chl_opt", ignoreCase = true) ||
                body.contains("cf-chl-", ignoreCase = true) ||
                body.contains("Attention Required! | Cloudflare", ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    fun isChallengeHtml(body: String): Boolean {
        return body.contains("<title>Just a moment", ignoreCase = true) ||
            body.contains("<title>Attention Required! | Cloudflare</title>", ignoreCase = true)
    }

    fun isChallengePageTitle(title: String?): Boolean {
        if (title.isNullOrBlank()) return false
        val normalized = title.trim().lowercase()
        return normalized.contains("just a moment") ||
            normalized.contains("attention required") ||
            normalized.contains("checking your browser") ||
            normalized.contains("verify you are human") ||
            normalized.contains("security check") ||
            normalized.contains("ddos protection")
    }

    fun isMiruroHost(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val host = runCatching { java.net.URI(rawUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "miruro.cx" || host.endsWith(".miruro.cx")
    }

    fun isChallengeUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val parsed = runCatching { java.net.URI(rawUrl) }.getOrNull() ?: return false
        val host = parsed.host?.lowercase().orEmpty()
        val path = parsed.rawPath?.lowercase().orEmpty()
        if (host == "challenges.cloudflare.com" || host.endsWith(".cloudflare.com")) return true
        return path.startsWith("/cdn-cgi/challenge") || path.startsWith("/cdn-cgi/l/chk")
    }

    /**
     * Determines the earliest reliable signal that a user has completed Cloudflare verification
     * and control has returned to Miruro — without waiting for the entire homepage DOM to finish
     * rendering.
     *
     * Rules:
     * - Never auto-complete on failed loads, non-Miruro hosts, `/cdn-cgi/` URLs, blank titles,
     *   or Cloudflare challenge titles.
     * - If a challenge was genuinely observed earlier ([sawChallengeSignal] == true), a non-blank
     *   non-challenge title arriving on HTTPS `miruro.cx` is accepted immediately (even while
     *   remaining subresources/DOM are still loading).
     * - Otherwise (no challenge shown — clearance already valid), wait for `isLoading == false`
     *   with a real non-challenge title on HTTPS `miruro.cx`.
     */
    fun shouldAutoCompleteVerification(
        url: String?,
        title: String?,
        isLoading: Boolean,
        lastLoadSucceeded: Boolean,
        sawChallengeSignal: Boolean
    ): Boolean {
        if (!lastLoadSucceeded) return false
        if (url.isNullOrBlank()) return false
        val parsed = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        if (!parsed.scheme.equals("https", ignoreCase = true)) return false
        val host = parsed.host?.lowercase().orEmpty()
        if (host != "miruro.cx" && !host.endsWith(".miruro.cx")) return false
        if (isChallengeUrl(url)) return false
        if (title.isNullOrBlank()) return false
        if (isChallengePageTitle(title)) return false
        return if (sawChallengeSignal) true else !isLoading
    }

    /**
     * Classifies visible GeckoSession state conservatively so blank titles or initial
     * challenge redirects are never mistaken for completed human verification.
     */
    fun classifyBrowserPageState(
        url: String?,
        title: String?,
        isLoading: Boolean,
        lastLoadSucceeded: Boolean
    ): MiruroBrowserPageState {
        if (isLoading) return MiruroBrowserPageState.LOADING
        if (!lastLoadSucceeded) return MiruroBrowserPageState.NAVIGATION_FAILED
        if (isChallengePageTitle(title)) return MiruroBrowserPageState.CHALLENGE_ACTIVE
        if (isMiruroHost(url) && !title.isNullOrBlank()) return MiruroBrowserPageState.MIRURO_PAGE_LOADED
        if (!url.isNullOrBlank()) return MiruroBrowserPageState.CHALLENGE_ACTIVE
        return MiruroBrowserPageState.IDLE
    }
}

/**
 * Dedicated networking abstraction for Miruro endpoints.
 * Keeps HiAnime, Animeko/Bangumi, downloads, VPN, and Media3 on their existing OkHttp stacks.
 */
interface MiruroHttpTransport {
    val transportName: String
    val verificationState: StateFlow<MiruroVerificationState>

    /**
     * Whether callers may supply a custom User-Agent header.
     * GeckoView transports MUST return false so `GeckoWebExecutor` always sends the exact
     * native Gecko User-Agent used by `GeckoSession` (Cloudflare binds clearance cookies to UA).
     */
    val usesCustomUserAgent: Boolean get() = true

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): MiruroHttpResponse

    fun isChallengeResponse(
        httpCode: Int,
        headers: Map<String, String>,
        body: String
    ): Boolean = MiruroChallengeDetector.isChallengeResponse(httpCode, headers, body)

    fun onChallengeDetected() {}
    fun onVerifiedResponseReceived() {}

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L
    }
}

/**
 * Manages Miruro verification state transitions safely without popup loops or false positives.
 */
class MiruroVerificationController(
    initialState: MiruroVerificationState = MiruroVerificationState.NOT_REQUIRED
) {
    private val _state = MutableStateFlow(initialState)
    val state: StateFlow<MiruroVerificationState> = _state.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _autoPromptSuppressed = MutableStateFlow(false)
    val autoPromptSuppressed: StateFlow<Boolean> = _autoPromptSuppressed.asStateFlow()

    fun onChallengeDetected() {
        val current = _state.value
        val next = when (current) {
            MiruroVerificationState.VERIFIED -> MiruroVerificationState.SESSION_EXPIRED
            MiruroVerificationState.WAITING_FOR_USER,
            MiruroVerificationState.VERIFYING -> current
            else -> MiruroVerificationState.CHALLENGE_DETECTED
        }
        _state.value = next
    }

    /**
     * Marks that the verification dialog became visible.
     * When [preserveVerified] is true and the controller is already [MiruroVerificationState.VERIFIED],
     * opening the dialog does NOT downgrade the verified session to [MiruroVerificationState.WAITING_FOR_USER].
     */
    fun onDialogOpened(preserveVerified: Boolean = false) {
        _lastError.value = null
        if (preserveVerified && _state.value == MiruroVerificationState.VERIFIED) {
            return
        }
        _state.value = MiruroVerificationState.WAITING_FOR_USER
    }

    /**
     * Handles dialog dismissal separately from explicit cancellation of an unverified challenge.
     * If a valid session is still retained ([hasValidSession] == true), state remains [MiruroVerificationState.VERIFIED]
     * and [autoPromptSuppressed] is not tripped.
     */
    fun onDialogDismissed(hasValidSession: Boolean) {
        if (hasValidSession) {
            _lastError.value = null
            _autoPromptSuppressed.value = false
            _state.value = MiruroVerificationState.VERIFIED
        } else {
            onUserCancelled()
        }
    }

    fun onVerifyingSession() {
        _lastError.value = null
        _state.value = MiruroVerificationState.VERIFYING
    }

    fun onVerificationProbeSucceeded() {
        _lastError.value = null
        _autoPromptSuppressed.value = false
        _state.value = MiruroVerificationState.VERIFIED
    }

    fun onVerificationProbeFailed(reason: String) {
        _lastError.value = reason
        _state.value = MiruroVerificationState.VERIFICATION_FAILED
    }

    /**
     * Records a transient browser/network/404/bridge-timeout error without turning an
     * otherwise valid session into a Cloudflare challenge or SESSION_EXPIRED state.
     */
    fun onTransientProbeFailure(reason: String) {
        _lastError.value = reason
        if (_state.value != MiruroVerificationState.VERIFIED) {
            _state.value = MiruroVerificationState.VERIFICATION_FAILED
        }
    }

    fun onVerifiedResponseReceived() {
        if (_state.value != MiruroVerificationState.VERIFIED) {
            _lastError.value = null
            _autoPromptSuppressed.value = false
            _state.value = MiruroVerificationState.VERIFIED
        }
    }

    fun onUserCancelled() {
        _autoPromptSuppressed.value = true
        if (_state.value == MiruroVerificationState.WAITING_FOR_USER ||
            _state.value == MiruroVerificationState.VERIFYING
        ) {
            _state.value = MiruroVerificationState.CHALLENGE_DETECTED
        }
    }

    fun resetSuppressionForManualAction() {
        _autoPromptSuppressed.value = false
    }

    fun onBrowserDataCleared() {
        _lastError.value = null
        _autoPromptSuppressed.value = false
        _state.value = MiruroVerificationState.NOT_REQUIRED
    }
}

/**
 * Standard OkHttp implementation used only when no GeckoRuntime context is supplied
 * (for example in JVM unit tests or direct constructor injection).
 */
class OkHttpMiruroTransport(
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val fallbackClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
    private val verificationController: MiruroVerificationController = MiruroVerificationController()
) : MiruroHttpTransport {

    override val transportName: String = "okhttp"
    override val verificationState: StateFlow<MiruroVerificationState> = verificationController.state

    private val client: OkHttpClient get() = clientProvider?.invoke() ?: fallbackClient

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long
    ): MiruroHttpResponse = withContext(Dispatchers.IO) {
        val activeClient = if (timeoutMs != MiruroHttpTransport.DEFAULT_TIMEOUT_MS) {
            client.newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
        } else {
            client
        }

        val reqBuilder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        try {
            activeClient.newCall(reqBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                val headerMap = LinkedHashMap<String, String>()
                for (name in response.headers.names()) {
                    headerMap[name] = response.headers[name].orEmpty()
                }
                MiruroHttpResponse(
                    httpCode = response.code,
                    finalUrl = response.request.url.toString(),
                    contentType = response.header("Content-Type"),
                    headers = headerMap,
                    body = body
                )
            }
        } catch (e: SocketTimeoutException) {
            throw e
        } catch (e: IOException) {
            throw e
        }
    }

    override fun onChallengeDetected() {
        verificationController.onChallengeDetected()
    }

    override fun onVerifiedResponseReceived() {
        verificationController.onVerifiedResponseReceived()
    }
}
