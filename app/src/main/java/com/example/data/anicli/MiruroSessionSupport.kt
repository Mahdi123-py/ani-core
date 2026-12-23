package com.example.data.anicli

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Strict origin/domain policy restricting Miruro browser session credentials and
 * browser-backed fetches exclusively to HTTPS `miruro.cx` and its subdomains.
 *
 * Prevents Miruro cookies (including Cloudflare clearance cookies) from ever being
 * sent to third-party CDNs, HiAnime, Animeko/Bangumi, AniList, or AI translation APIs.
 */
object MiruroHostPolicy {
    const val BASE_DOMAIN = "miruro.cx"

    fun isMiruroHost(rawHost: String?): Boolean {
        val host = rawHost?.trim()?.lowercase()?.trimEnd('.') ?: return false
        if (host.isBlank()) return false
        return host == BASE_DOMAIN || host.endsWith(".$BASE_DOMAIN")
    }

    fun isMiruroUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val httpUrl = rawUrl.trim().toHttpUrlOrNull()
        if (httpUrl != null) {
            return isMiruroHost(httpUrl.host)
        }
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        return isMiruroHost(uri.host)
    }

    fun isMiruroHttpsUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val httpUrl = rawUrl.trim().toHttpUrlOrNull()
        if (httpUrl != null) {
            return httpUrl.isHttps && isMiruroHost(httpUrl.host)
        }
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && isMiruroHost(uri.host)
    }

    fun isMiruroHttpsUrl(url: HttpUrl): Boolean {
        return url.isHttps && isMiruroHost(url.host)
    }
}

/**
 * Thread-safe, strictly scoped cookie store for `miruro.cx` and `*.miruro.cx` only.
 *
 * Guarantees:
 * - Rejects storing or returning cookies for any non-Miruro host.
 * - Enforces OkHttp's RFC domain, path, `Secure`, and expiration checks on every read.
 * - Handles `Set-Cookie` overwrites and deletions (`max-age=0` / expired).
 * - Never exposes cookie names or values in diagnostics or `toString()`.
 */
class MiruroScopedCookieStore(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class CookieKey(
        val name: String,
        val domain: String,
        val path: String
    )

    private val entries = ConcurrentHashMap<CookieKey, Cookie>()

    fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!MiruroHostPolicy.isMiruroHttpsUrl(url) || cookies.isEmpty()) return
        val now = clockMs()
        for (cookie in cookies) {
            val cookieDomain = cookie.domain.trim().lowercase().trimStart('.')
            // Reject cookies whose domain attribute escapes miruro.cx.
            if (!MiruroHostPolicy.isMiruroHost(cookieDomain)) continue
            if (!cookie.matches(url)) continue
            val key = CookieKey(
                name = cookie.name,
                domain = cookieDomain,
                path = cookie.path
            )
            if (cookie.expiresAt <= now) {
                entries.remove(key)
            } else {
                entries[key] = cookie
            }
        }
    }

    fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!MiruroHostPolicy.isMiruroHost(url.host)) return emptyList()
        val now = clockMs()
        val result = mutableListOf<Cookie>()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val cookie = entry.value
            if (cookie.expiresAt <= now) {
                iterator.remove()
                continue
            }
            if (cookie.secure && !url.isHttps) continue
            if (cookie.matches(url)) {
                result.add(cookie)
            }
        }
        return result
    }

    fun cookieCountFor(rawUrl: String): Int {
        val url = rawUrl.toHttpUrlOrNull() ?: return 0
        return loadForRequest(url).size
    }

    fun hasValidCookiesFor(rawUrl: String): Boolean = cookieCountFor(rawUrl) > 0

    fun clear() {
        entries.clear()
    }

    override fun toString(): String = "MiruroScopedCookieStore(entries=${entries.size})"
}

/**
 * OkHttp [CookieJar] adapter backed by [MiruroScopedCookieStore].
 *
 * Non-Miruro hosts always receive `emptyList()` and their `Set-Cookie` headers are ignored,
 * guaranteeing zero credential leakage across providers or third-party CDNs.
 */
class MiruroScopedCookieJar(
    val store: MiruroScopedCookieStore = sharedStore
) : CookieJar {
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        store.saveFromResponse(url, cookies)
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        return store.loadForRequest(url)
    }

    companion object {
        val sharedStore = MiruroScopedCookieStore()
    }
}

/**
 * Resolves and validates relative and protocol-relative stream/subtitle URLs while
 * preserving signed query parameters verbatim.
 */
object MiruroUrlResolver {

    fun resolveMediaUrl(
        rawUrl: String,
        baseUrl: String,
        fallbackReferer: String = ""
    ): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase()
        if (lower.startsWith("javascript:") ||
            lower.startsWith("data:") ||
            lower.startsWith("blob:") ||
            lower.startsWith("about:")
        ) {
            return null
        }

        // Fast-path: preserve valid absolute http(s) URLs verbatim so signed query strings
        // are never re-encoded or reordered.
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            return trimmed.takeIf { it.toHttpUrlOrNull() != null }
        }

        if (trimmed.startsWith("//")) {
            val withScheme = "https:$trimmed"
            return withScheme.takeIf { it.toHttpUrlOrNull() != null }
        }

        val anchorCandidate = fallbackReferer.trim().takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        } ?: baseUrl.trim().takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        } ?: return null

        val anchorUrl = anchorCandidate.toHttpUrlOrNull() ?: return null
        val resolved = anchorUrl.resolve(trimmed) ?: return null
        if (!resolved.scheme.equals("https", ignoreCase = true) &&
            !resolved.scheme.equals("http", ignoreCase = true)
        ) {
            return null
        }
        return resolved.toString()
    }

    fun extractOrigin(rawUrl: String): String {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return ""
        val defaultPort = (parsed.scheme == "https" && parsed.port == 443) ||
            (parsed.scheme == "http" && parsed.port == 80)
        return if (defaultPort) {
            "${parsed.scheme}://${parsed.host}"
        } else {
            "${parsed.scheme}://${parsed.host}:${parsed.port}"
        }
    }

    fun defaultRefererFor(baseUrl: String, targetUrl: String): String {
        val trimmedBase = baseUrl.trim().trimEnd('/')
        return if (MiruroHostPolicy.isMiruroUrl(targetUrl) && trimmedBase.isNotBlank()) {
            "$trimmedBase/"
        } else {
            ""
        }
    }
}

/**
 * Header normalization and scoping policy for Miruro stream, download, and subtitle requests.
 */
object MiruroHeaderPolicy {
    private val SENSITIVE_HEADERS = setOf(
        "cookie",
        "authorization",
        "proxy-authorization",
        "host",
        "content-length"
    )

    fun buildMediaHeaders(
        targetUrl: String,
        providerHeaders: Map<String, String> = emptyMap(),
        referer: String = "",
        origin: String = "",
        baseUrl: String = MiruroProvider.DEFAULT_BASE_URL,
        sessionUserAgent: String? = null
    ): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val isMiruroTarget = MiruroHostPolicy.isMiruroUrl(targetUrl)

        // Preserve legitimate provider headers first.
        providerHeaders.forEach { (rawKey, rawValue) ->
            val k = rawKey.trim()
            val v = rawValue.trim()
            if (k.isBlank() || v.isBlank()) return@forEach
            val lk = k.lowercase()
            if (lk in SENSITIVE_HEADERS && !isMiruroTarget) return@forEach
            if (lk == "host" || lk == "content-length") return@forEach
            out[k] = v
        }

        // Apply real GeckoView User-Agent when available instead of a mismatched hardcoded Chrome UA.
        val effectiveUa = sessionUserAgent?.trim()?.takeIf { it.isNotBlank() }
            ?: findHeaderIgnoreCase(out, "User-Agent")
        if (!effectiveUa.isNullOrBlank()) {
            removeHeaderIgnoreCase(out, "User-Agent")
            out["User-Agent"] = effectiveUa
        }

        val resolvedReferer = referer.trim()
            .ifBlank { findHeaderIgnoreCase(out, "Referer").orEmpty() }
            .ifBlank { MiruroUrlResolver.defaultRefererFor(baseUrl, targetUrl) }
        if (resolvedReferer.isNotBlank()) {
            removeHeaderIgnoreCase(out, "Referer")
            out["Referer"] = resolvedReferer
        }

        val resolvedOrigin = origin.trim()
            .ifBlank { findHeaderIgnoreCase(out, "Origin").orEmpty() }
            .ifBlank {
                if (resolvedReferer.isNotBlank()) MiruroUrlResolver.extractOrigin(resolvedReferer) else ""
            }
        if (resolvedOrigin.isNotBlank()) {
            removeHeaderIgnoreCase(out, "Origin")
            out["Origin"] = resolvedOrigin
        }

        return out
    }

    /**
     * Filters outbound headers for a specific destination URL, ensuring `Cookie` and
     * `Authorization` are never leaked from one host to an unrelated third-party domain.
     */
    fun sanitizeHeadersForDestination(
        targetUrl: String,
        headers: Map<String, String>,
        fallbackUserAgent: String? = null
    ): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val isMiruroTarget = MiruroHostPolicy.isMiruroUrl(targetUrl)
        headers.forEach { (rawKey, rawValue) ->
            val k = rawKey.trim()
            val v = rawValue.trim()
            if (k.isBlank() || v.isBlank()) return@forEach
            val lk = k.lowercase()
            if (lk == "host" || lk == "content-length") return@forEach
            if (!isMiruroTarget && (lk == "cookie" || lk == "authorization" || lk == "proxy-authorization")) {
                return@forEach
            }
            out[k] = v
        }
        val existingUa = findHeaderIgnoreCase(out, "User-Agent")
        if (existingUa.isNullOrBlank() && !fallbackUserAgent.isNullOrBlank()) {
            out["User-Agent"] = fallbackUserAgent.trim()
        }
        return out
    }

    fun findHeaderIgnoreCase(headers: Map<String, String>, name: String): String? {
        return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private fun removeHeaderIgnoreCase(headers: MutableMap<String, String>, name: String) {
        val keys = headers.keys.filter { it.equals(name, ignoreCase = true) }
        keys.forEach { headers.remove(it) }
    }
}

enum class MiruroSubtitleFailureKind {
    MALFORMED_URL,
    CLOUDFLARE_CHALLENGE,
    FORBIDDEN_403,
    NOT_FOUND_404,
    EXPIRED_URL,
    HTML_ERROR_PAGE,
    EMPTY_RESPONSE,
    UNSUPPORTED_FORMAT,
    NETWORK_ERROR,
    TIMEOUT,
    HTTP_ERROR
}

class MiruroSubtitleException(
    val kind: MiruroSubtitleFailureKind,
    override val message: String,
    val httpCode: Int? = null,
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * Classifies subtitle HTTP responses and validates payload format before handing content
 * to the subtitle parser or translation engine.
 */
object MiruroSubtitleValidator {
    private val SRT_TIMESTAMP_REGEX = Regex("""\d{1,2}:\d{2}:\d{2}[,.]\d{3}\s*-->\s*\d{1,2}:\d{2}:\d{2}[,.]\d{3}""")
    private val VTT_TIMESTAMP_REGEX = Regex("""\d{1,2}:\d{2}[.,]\d{3}\s*-->\s*\d{1,2}:\d{2}[.,]\d{3}""")

    fun classifyHttpFailure(
        httpCode: Int,
        headers: Map<String, String>,
        bodySample: String,
        sanitizedTarget: String
    ): MiruroSubtitleException {
        if (MiruroChallengeDetector.isChallengeResponse(httpCode, headers, bodySample)) {
            return MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.CLOUDFLARE_CHALLENGE,
                message = "Cloudflare verification required for subtitle ($httpCode) at $sanitizedTarget",
                httpCode = httpCode
            )
        }
        return when (httpCode) {
            403 -> MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.FORBIDDEN_403,
                message = "Subtitle access denied (HTTP 403) at $sanitizedTarget",
                httpCode = httpCode
            )
            404 -> MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.NOT_FOUND_404,
                message = "Subtitle resource not found (HTTP 404) at $sanitizedTarget",
                httpCode = httpCode
            )
            410 -> MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.EXPIRED_URL,
                message = "Subtitle URL has expired (HTTP 410) at $sanitizedTarget",
                httpCode = httpCode
            )
            else -> MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.HTTP_ERROR,
                message = "Subtitle download failed (HTTP $httpCode) at $sanitizedTarget",
                httpCode = httpCode
            )
        }
    }

    /**
     * Ensures [rawBody] is genuine subtitle content (WebVTT, SRT, or ASS/SSA) rather than
     * blank text, an HTML error page, or a Cloudflare challenge page.
     */
    fun validateSubtitleBody(
        rawBody: String,
        headers: Map<String, String> = emptyMap(),
        sanitizedTarget: String = ""
    ): String {
        val cleaned = rawBody.removePrefix("\uFEFF")
        val trimmed = cleaned.trimStart()
        if (trimmed.isBlank()) {
            throw MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.EMPTY_RESPONSE,
                message = "Subtitle response was empty${if (sanitizedTarget.isNotBlank()) " ($sanitizedTarget)" else ""}."
            )
        }

        if (MiruroChallengeDetector.isChallengeResponse(200, headers, trimmed)) {
            throw MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.CLOUDFLARE_CHALLENGE,
                message = "Subtitle endpoint returned a Cloudflare challenge page."
            )
        }

        val lowerHead = trimmed.take(512).lowercase()
        val looksLikeHtml = lowerHead.startsWith("<!doctype html") ||
            lowerHead.startsWith("<html") ||
            lowerHead.startsWith("<head") ||
            lowerHead.startsWith("<body") ||
            lowerHead.contains("<title>") && lowerHead.contains("</title>")
        if (looksLikeHtml) {
            throw MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.HTML_ERROR_PAGE,
                message = "Subtitle endpoint returned an HTML error page instead of subtitle cues."
            )
        }

        val isWebVtt = trimmed.startsWith("WEBVTT", ignoreCase = true)
        val isAssSsa = trimmed.startsWith("[Script Info]", ignoreCase = true) ||
            trimmed.contains("\n[Events]", ignoreCase = true) ||
            trimmed.contains("\nDialogue:", ignoreCase = true)
        val isSrtOrVttCue = SRT_TIMESTAMP_REGEX.containsMatchIn(trimmed) ||
            VTT_TIMESTAMP_REGEX.containsMatchIn(trimmed)

        if (!isWebVtt && !isAssSsa && !isSrtOrVttCue) {
            throw MiruroSubtitleException(
                kind = MiruroSubtitleFailureKind.UNSUPPORTED_FORMAT,
                message = "Subtitle response did not match WebVTT, SRT, or ASS/SSA format."
            )
        }
        return cleaned
    }
}

/**
 * Redacts cookies, clearance tokens, nonces, and signed query parameter values from logs
 * and diagnostics while preserving destination host, sanitized path, and key names.
 */
object MiruroDiagnosticsSanitizer {
    private val SENSITIVE_QUERY_KEYS = setOf(
        "token", "sig", "signature", "expires", "expire", "exp", "key", "auth",
        "policy", "hdnts", "hdnea", "secret", "hash", "pass", "session", "sid",
        "cf_chl_tk", "cf_clearance", "s", "st", "e", "md5"
    )

    fun sanitizeUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        val parsed = rawUrl.trim().toHttpUrlOrNull()
        if (parsed == null) {
            return rawUrl.trim().substringBefore('?').substringBefore('#').take(160)
        }
        val queryKeys = parsed.queryParameterNames
        val sanitizedQuery = if (queryKeys.isEmpty()) {
            ""
        } else {
            queryKeys.sorted().joinToString("&", prefix = "?") { name ->
                if (name.lowercase() in SENSITIVE_QUERY_KEYS) {
                    "$name=[redacted]"
                } else {
                    "$name=<present>"
                }
            }
        }
        return "${parsed.scheme}://${parsed.host}${parsed.encodedPath}$sanitizedQuery"
    }

    fun sanitizeHost(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        return rawUrl.trim().toHttpUrlOrNull()?.host
            ?: runCatching { URI(rawUrl.trim()).host.orEmpty() }.getOrDefault("")
    }

    fun headerPresenceSummary(headers: Map<String, String>): String {
        val hasUa = MiruroHeaderPolicy.findHeaderIgnoreCase(headers, "User-Agent") != null
        val hasRef = MiruroHeaderPolicy.findHeaderIgnoreCase(headers, "Referer") != null
        val hasOrigin = MiruroHeaderPolicy.findHeaderIgnoreCase(headers, "Origin") != null
        val hasRange = MiruroHeaderPolicy.findHeaderIgnoreCase(headers, "Range") != null
        return "ua=$hasUa ref=$hasRef origin=$hasOrigin range=$hasRange"
    }

    fun sanitizeText(raw: String, maxLen: Int = 200): String {
        if (raw.isBlank()) return ""
        val cleaned = raw
            .replace(Regex("""nonce="[^"]*""""), "nonce=\"[redacted]\"")
            .replace(Regex("""(?i)(cookie|set-cookie|authorization)\s*[:=]\s*[^\r\n]+"""), "$1=[redacted]")
            .replace(Regex("""(?i)cf_clearance=[^;\s"']+"""), "cf_clearance=[redacted]")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return if (cleaned.length <= maxLen) cleaned else cleaned.substring(0, maxLen) + "..."
    }
}

/**
 * Abstraction for scoped, browser-backed media/subtitle fetches targeting `miruro.cx`
 * and `*.miruro.cx` through the shared verified GeckoRuntime.
 */
interface MiruroScopedMediaFetcher {
    suspend fun fetch(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = MiruroHttpTransport.DEFAULT_TIMEOUT_MS
    ): MiruroHttpResponse
}
