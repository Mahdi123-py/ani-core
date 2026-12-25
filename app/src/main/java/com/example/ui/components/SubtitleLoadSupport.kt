package com.example.ui.components

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import com.example.data.anicli.AniCliService
import com.example.data.anicli.MiruroDiagnosticsSanitizer
import com.example.data.anicli.MiruroGeckoManager
import com.example.data.anicli.MiruroHeaderPolicy
import com.example.data.anicli.MiruroHostPolicy
import com.example.data.anicli.MiruroProvider
import com.example.data.anicli.MiruroSubtitleValidator
import com.example.data.anicli.MiruroUrlResolver
import com.example.network.AniCoreNetworkManager
import com.example.network.TrafficPurpose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/**
 * Shared helpers for normalizing, building, sniffing, and recovering remote subtitle tracks
 * for Media3/ExoPlayer—keeping Miruro browser-backed subtitle loading aligned with
 * `TranslationEngine.fetchSubtitleContent()` without duplicating networking or session logic.
 */
internal object SubtitleLoadSupport {
    private const val TAG = "SubtitleLoadSupport"
    private const val CACHE_DIR_NAME = "playback_subtitles"
    internal const val MAX_SUBTITLE_BYTES = 5L * 1024L * 1024L
    private const val DEFAULT_FALLBACK_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val SRT_COMMA_TIMESTAMP_REGEX =
        Regex("""\d{1,2}:\d{2}:\d{2},\d{3}\s*-->\s*\d{1,2}:\d{2}:\d{2},\d{3}""")
    private val VTT_DOT_TIMESTAMP_REGEX =
        Regex("""\d{1,2}:\d{2}(?::\d{2})?\.\d{3}\s*-->\s*\d{1,2}:\d{2}(?::\d{2})?\.\d{3}""")

    data class CachedSubtitleResult(
        val fileUri: String,
        val mimeType: String,
        val sizeBytes: Int
    )

    /**
     * Normalizes protocol-relative (`//...`) subtitle URLs to HTTPS and rejects blank or
     * non-media schemes (`javascript:`, `data:`, `blob:`, `about:`).
     */
    fun normalizeSubtitleUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase()
        if (lower.startsWith("javascript:") ||
            lower.startsWith("data:") ||
            lower.startsWith("blob:") ||
            lower.startsWith("about:")
        ) {
            return null
        }
        return if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
    }

    fun isRemoteHttpUrl(rawUrl: String?): Boolean {
        val normalized = normalizeSubtitleUrl(rawUrl) ?: return false
        return normalized.startsWith("https://", ignoreCase = true) ||
            normalized.startsWith("http://", ignoreCase = true)
    }

    /**
     * Extracts the URL path without query string or fragment using pure string logic so
     * unit tests run identically on JVM and Android.
     */
    private fun extractCleanPath(url: String): String {
        val withoutHash = url.substringBefore('#')
        val withoutQuery = withoutHash.substringBefore('?')
        val schemeEnd = withoutQuery.indexOf("://")
        return if (schemeEnd >= 0) {
            val slashIdx = withoutQuery.indexOf('/', schemeEnd + 3)
            if (slashIdx >= 0) withoutQuery.substring(slashIdx) else ""
        } else {
            withoutQuery
        }
    }

    /**
     * Returns true when [url] explicitly declares a recognized subtitle file extension in its
     * path (ignoring query strings and fragments).
     */
    fun hasExplicitSubtitleExtension(url: String): Boolean {
        val lowerPath = extractCleanPath(url.trim()).lowercase()
        return lowerPath.endsWith(".vtt") ||
            lowerPath.endsWith(".srt") ||
            lowerPath.endsWith(".ass") ||
            lowerPath.endsWith(".ssa") ||
            lowerPath.endsWith(".ttml") ||
            lowerPath.endsWith(".xml") ||
            lowerPath.endsWith(".dfxp")
    }

    /**
     * URL-only MIME type resolution safe for pure JVM execution.
     */
    fun resolveSubtitleMimeTypeFromUrl(url: String): String {
        val cleanPath = extractCleanPath(url.trim()).lowercase()
        return when {
            cleanPath.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            cleanPath.endsWith(".ass") || cleanPath.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            cleanPath.endsWith(".ttml") || cleanPath.endsWith(".xml") || cleanPath.endsWith(".dfxp") ->
                MimeTypes.APPLICATION_TTML
            cleanPath.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            else -> {
                val rawLower = url.lowercase()
                when {
                    rawLower.contains(".srt") -> MimeTypes.APPLICATION_SUBRIP
                    rawLower.contains(".ass") || rawLower.contains(".ssa") -> MimeTypes.TEXT_SSA
                    rawLower.contains(".ttml") || rawLower.contains(".dfxp") -> MimeTypes.APPLICATION_TTML
                    else -> MimeTypes.TEXT_VTT
                }
            }
        }
    }

    /**
     * Detects the authoritative Media3 subtitle MIME type using actual body content first,
     * then HTTP `Content-Type`, then URL extension fallback.
     */
    fun detectSubtitleMimeType(
        url: String,
        contentType: String? = null,
        bodySample: String? = null
    ): String {
        val cleanedBody = bodySample?.removePrefix("\uFEFF")?.trimStart().orEmpty()
        if (cleanedBody.isNotBlank()) {
            val head = cleanedBody.take(1024)
            val lowerHead = head.lowercase()
            when {
                cleanedBody.startsWith("WEBVTT", ignoreCase = true) -> return MimeTypes.TEXT_VTT
                lowerHead.startsWith("[script info]") ||
                    cleanedBody.contains("\n[Events]", ignoreCase = true) ||
                    cleanedBody.contains("\nDialogue:", ignoreCase = true) -> return MimeTypes.TEXT_SSA
                lowerHead.startsWith("<tt") ||
                    lowerHead.contains("http://www.w3.org/ns/ttml") ||
                    lowerHead.contains("<tt:") -> return MimeTypes.APPLICATION_TTML
                SRT_COMMA_TIMESTAMP_REGEX.containsMatchIn(head) -> return MimeTypes.APPLICATION_SUBRIP
                VTT_DOT_TIMESTAMP_REGEX.containsMatchIn(head) -> return MimeTypes.TEXT_VTT
            }
        }

        val lowerCt = contentType?.lowercase().orEmpty()
        when {
            lowerCt.contains("text/vtt") || lowerCt.contains("webvtt") -> return MimeTypes.TEXT_VTT
            lowerCt.contains("subrip") || lowerCt.contains("text/srt") || lowerCt.contains("application/srt") ->
                return MimeTypes.APPLICATION_SUBRIP
            lowerCt.contains("text/x-ssa") || lowerCt.contains("text/x-ass") ||
                lowerCt.contains("application/x-ass") || lowerCt.contains("application/x-ssa") ->
                return MimeTypes.TEXT_SSA
            lowerCt.contains("ttml") || lowerCt.contains("dfxp") -> return MimeTypes.APPLICATION_TTML
        }

        return resolveSubtitleMimeTypeFromUrl(url)
    }

    /**
     * Normalizes BOM, line endings, and leading blank lines so Media3's strict parsers
     * (especially `WebvttParser`) accept valid Miruro subtitle payloads cleanly.
     */
    fun normalizeSubtitleContentForMedia3(rawBody: String, mimeType: String): String {
        val normalized = rawBody
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        val trimmedLeading = normalized.trimStart('\n', '\t', ' ')
        return when (mimeType) {
            MimeTypes.TEXT_VTT -> {
                if (trimmedLeading.startsWith("WEBVTT", ignoreCase = true)) {
                    trimmedLeading
                } else if (VTT_DOT_TIMESTAMP_REGEX.containsMatchIn(trimmedLeading)) {
                    "WEBVTT\n\n$trimmedLeading"
                } else {
                    trimmedLeading
                }
            }
            MimeTypes.APPLICATION_SUBRIP -> trimmedLeading
            else -> normalized.trimStart()
        }
    }

    fun extensionForMimeType(mimeType: String): String = when (mimeType) {
        MimeTypes.APPLICATION_SUBRIP -> "srt"
        MimeTypes.TEXT_SSA -> "ass"
        MimeTypes.APPLICATION_TTML -> "ttml"
        else -> "vtt"
    }

    /**
     * Deduplicates HTTP headers case-insensitively (later entries win) so GeckoView's
     * `WebRequest.Builder.addHeader` never receives duplicate `Referer`/`Origin`/`User-Agent`.
     */
    fun deduplicateHeadersCaseInsensitive(headers: Map<String, String>): LinkedHashMap<String, String> {
        val keyByLower = LinkedHashMap<String, String>()
        val valuesByLower = LinkedHashMap<String, String>()
        headers.forEach { (rawKey, rawValue) ->
            val k = rawKey.trim()
            val v = rawValue.trim()
            if (k.isBlank() || v.isBlank()) return@forEach
            val lk = k.lowercase()
            if (keyByLower.containsKey(lk)) {
                keyByLower.remove(lk)
                valuesByLower.remove(lk)
            }
            keyByLower[lk] = k
            valuesByLower[lk] = v
        }
        val out = LinkedHashMap<String, String>()
        keyByLower.forEach { (lk, originalKey) ->
            val value = valuesByLower[lk]
            if (value != null) out[originalKey] = value
        }
        return out
    }

    /**
     * Builds destination-safe headers for Miruro and external subtitle/media requests, matching
     * `TranslationEngine.fetchSubtitleContent()` by filling default `Referer`, `Origin`, and
     * `User-Agent` when missing on HTTPS `miruro.cx` destinations.
     */
    fun buildMiruroEffectiveHeaders(
        targetUrl: String,
        headers: Map<String, String>,
        fallbackUserAgent: String? = null,
        defaultBaseUrl: String = MiruroProvider.DEFAULT_BASE_URL
    ): LinkedHashMap<String, String> {
        val deduped = deduplicateHeadersCaseInsensitive(headers)
        val out = MiruroHeaderPolicy.sanitizeHeadersForDestination(
            targetUrl = targetUrl,
            headers = deduped,
            fallbackUserAgent = fallbackUserAgent
        )
        if (MiruroHostPolicy.isMiruroHttpsUrl(targetUrl)) {
            if (MiruroHeaderPolicy.findHeaderIgnoreCase(out, "Referer").isNullOrBlank()) {
                val defaultRef = MiruroUrlResolver.defaultRefererFor(defaultBaseUrl, targetUrl)
                if (defaultRef.isNotBlank()) out["Referer"] = defaultRef
            }
            if (MiruroHeaderPolicy.findHeaderIgnoreCase(out, "Origin").isNullOrBlank()) {
                val referer = MiruroHeaderPolicy.findHeaderIgnoreCase(out, "Referer").orEmpty()
                val origin = MiruroUrlResolver.extractOrigin(referer)
                if (origin.isNotBlank()) out["Origin"] = origin
            }
        }
        return out
    }

    fun buildMedia3SubtitleConfiguration(
        rawUrl: String,
        language: String,
        label: String,
        isSelected: Boolean,
        id: String? = null,
        mimeTypeOverride: String? = null
    ): MediaItem.SubtitleConfiguration? {
        val normalized = normalizeSubtitleUrl(rawUrl) ?: return null
        val uri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return null
        val resolvedMime = mimeTypeOverride?.takeIf { it.isNotBlank() }
            ?: resolveSubtitleMimeType(normalized)
        val stableId = id?.takeIf { it.isNotBlank() }
            ?: "${label.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_")}_${language.trim().lowercase()}"
        return MediaItem.SubtitleConfiguration.Builder(uri)
            .setId(stableId)
            .setMimeType(resolvedMime)
            .setLanguage(language.ifBlank { "und" })
            .setLabel(label)
            .setSelectionFlags(if (isSelected) C.SELECTION_FLAG_DEFAULT else 0)
            .build()
    }

    /**
     * Fetches a remote subtitle track using the same GeckoView-backed + header-scoped +
     * format-validated pipeline as `TranslationEngine.fetchSubtitleContent()`, sniffs its true
     * format from body bytes, normalizes it for Media3, and stores it in app cache.
     */
    suspend fun fetchAndCacheSubtitleForPlayback(
        context: Context,
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = MAX_SUBTITLE_BYTES
    ): CachedSubtitleResult? = withContext(Dispatchers.IO) {
        val normalizedUrl = normalizeSubtitleUrl(rawUrl) ?: return@withContext null
        if (!isRemoteHttpUrl(normalizedUrl)) return@withContext null

        val isMiruroHost = MiruroHostPolicy.isMiruroHttpsUrl(normalizedUrl)
        val geckoManager = if (isMiruroHost) {
            runCatching { MiruroGeckoManager.getInstance(context) }.getOrNull()
        } else {
            null
        }
        val netManager = runCatching { AniCoreNetworkManager.getInstance(context) }.getOrNull()
        val outgoingHeaders = buildMiruroEffectiveHeaders(
            targetUrl = normalizedUrl,
            headers = headers,
            fallbackUserAgent = geckoManager?.getResolvedUserAgent()?.takeIf { it.isNotBlank() }
                ?: DEFAULT_FALLBACK_UA
        )
        val sanitizedUrl = MiruroDiagnosticsSanitizer.sanitizeUrl(normalizedUrl)
        val useBrowserScoped = isMiruroHost &&
            geckoManager != null &&
            geckoManager.hasInitializedRuntime() &&
            netManager?.shouldBypassGeckoMediaForAether() != true

        try {
            val (httpCode, contentType, respHeaders, rawBody) = if (useBrowserScoped && geckoManager != null) {
                geckoManager.openMiruroMediaStream(
                    url = normalizedUrl,
                    headers = outgoingHeaders
                ).use { resp ->
                    val text = resp.bodyStream?.let { stream ->
                        AniCliService.readBoundedUtf8(stream, maxBytes)
                    }.orEmpty()
                    FetchPayload(resp.httpCode, resp.contentType, resp.headers, text)
                }
            } else {
                val reqBuilder = Request.Builder().url(normalizedUrl)
                outgoingHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
                val client = netManager?.getOkHttpClient(TrafficPurpose.STREAM)
                    ?: return@withContext null
                client.newCall(reqBuilder.build()).execute().use { response ->
                    val map = LinkedHashMap<String, String>()
                    response.headers.forEach { (k, v) ->
                        if (!k.equals("set-cookie", ignoreCase = true) && !k.equals("cookie", ignoreCase = true)) {
                            map[k] = v
                        }
                    }
                    val text = response.body?.byteStream()?.let { stream ->
                        AniCliService.readBoundedUtf8(stream, maxBytes)
                    }.orEmpty()
                    FetchPayload(response.code, response.header("Content-Type"), map, text)
                }
            }

            if (httpCode !in 200..299) {
                Log.w(
                    TAG,
                    "[Subtitle] fallbackFetch failed url=$sanitizedUrl status=$httpCode " +
                        "viaGecko=$useBrowserScoped ct=${contentType.orEmpty()} " +
                        MiruroDiagnosticsSanitizer.headerPresenceSummary(outgoingHeaders)
                )
                return@withContext null
            }

            val validated = MiruroSubtitleValidator.validateSubtitleBody(
                rawBody = rawBody,
                headers = respHeaders,
                sanitizedTarget = sanitizedUrl
            )
            val mimeType = detectSubtitleMimeType(
                url = normalizedUrl,
                contentType = contentType,
                bodySample = validated
            )
            val normalizedBody = normalizeSubtitleContentForMedia3(validated, mimeType)
            val ext = extensionForMimeType(mimeType)
            val cacheDir = File(context.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
            val keyHash = sha256Short("$normalizedUrl|$mimeType")
            val targetFile = File(cacheDir, "$keyHash.$ext")
            val tempFile = File(cacheDir, "$keyHash.$ext.tmp")
            val bytes = normalizedBody.toByteArray(Charsets.UTF_8)
            tempFile.writeBytes(bytes)
            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                targetFile.writeBytes(bytes)
                tempFile.delete()
            }
            Log.i(
                TAG,
                "[Subtitle] fallbackFetch ok url=$sanitizedUrl status=$httpCode viaGecko=$useBrowserScoped " +
                    "detectedMime=$mimeType bytes=${bytes.size} " +
                    MiruroDiagnosticsSanitizer.headerPresenceSummary(outgoingHeaders)
            )
            CachedSubtitleResult(
                fileUri = targetFile.toURI().toString(),
                mimeType = mimeType,
                sizeBytes = bytes.size
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(
                TAG,
                "[Subtitle] fallbackFetch error url=$sanitizedUrl viaGecko=$useBrowserScoped " +
                    "error=${t.javaClass.simpleName}: ${MiruroDiagnosticsSanitizer.sanitizeText(t.message.orEmpty())}"
            )
            null
        }
    }

    private data class FetchPayload(
        val httpCode: Int,
        val contentType: String?,
        val headers: Map<String, String>,
        val body: String
    )

    private fun sha256Short(input: String): String {
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            md.digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(24)
        }.getOrElse { input.hashCode().toUInt().toString(16) }
    }
}
