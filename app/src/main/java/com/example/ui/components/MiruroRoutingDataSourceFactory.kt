package com.example.ui.components

import android.net.Uri
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.example.data.anicli.MiruroDiagnosticsSanitizer
import com.example.data.anicli.MiruroGeckoManager
import com.example.data.anicli.MiruroHeaderPolicy
import com.example.data.anicli.MiruroHostPolicy
import com.example.data.anicli.MiruroProvider
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InputStream

/**
 * Media3 [DataSource.Factory] that routes strictly HTTPS `miruro.cx` / `*.miruro.cx` requests
 * through [MiruroGeckoManager.openMiruroMediaStream] when the shared GeckoRuntime is already
 * initialized and Aether VPN is not routing OkHttp separately.
 *
 * All other hosts (third-party video CDNs, HiAnime, Animeko, local files) and VPN-tunneled
 * requests delegate straight to [fallbackFactory].
 */
@UnstableApi
internal class MiruroRoutingDataSourceFactory(
    private val fallbackFactory: DataSource.Factory,
    private val geckoManager: MiruroGeckoManager?,
    private val isVpnConnected: () -> Boolean,
    private val defaultHeaders: Map<String, String> = emptyMap()
) : DataSource.Factory {

    override fun createDataSource(): DataSource {
        val fallback = fallbackFactory.createDataSource()
        val mgr = geckoManager ?: return fallback
        return MiruroRoutingDataSource(
            fallback = fallback,
            geckoManager = mgr,
            isVpnConnected = isVpnConnected,
            defaultHeaders = defaultHeaders
        )
    }
}

internal object MiruroRoutingHelpers {
    private val TEXT_OR_PLAYLIST_CONTENT_HINTS = listOf(
        "text/",
        "vtt",
        "subrip",
        "srt",
        "ssa",
        "ass",
        "ttml",
        "xml",
        "mpegurl",
        "m3u8",
        "json"
    )

    fun prepareMiruroRequestHeaders(
        urlString: String,
        defaultHeaders: Map<String, String>,
        requestHeaders: Map<String, String>,
        dataSpecPosition: Long,
        dataSpecLength: Long,
        defaultBaseUrl: String = MiruroProvider.DEFAULT_BASE_URL
    ): LinkedHashMap<String, String> {
        val combined = LinkedHashMap<String, String>()
        defaultHeaders.forEach { (k, v) -> combined[k] = v }
        requestHeaders.forEach { (k, v) -> combined[k] = v }
        val effective = SubtitleLoadSupport.buildMiruroEffectiveHeaders(
            targetUrl = urlString,
            headers = combined,
            defaultBaseUrl = defaultBaseUrl
        )
        if (dataSpecPosition > 0L && MiruroHeaderPolicy.findHeaderIgnoreCase(effective, "Range") == null) {
            val end = if (dataSpecLength != C.LENGTH_UNSET.toLong()) {
                (dataSpecPosition + dataSpecLength - 1L).toString()
            } else {
                ""
            }
            effective["Range"] = "bytes=$dataSpecPosition-$end"
        }
        return effective
    }

    /**
     * Returns true when `Content-Length` cannot safely bound the decompressed stream returned
     * by GeckoView's Necko engine (e.g., `Content-Encoding: gzip/br/deflate` or text/subtitle/
     * playlist bodies that GeckoView transparently decompresses while potentially preserving wire
     * headers).
     */
    fun shouldUnsetContentLength(headers: Map<String, String>): Boolean {
        val contentEncoding = MiruroHeaderPolicy.findHeaderIgnoreCase(headers, "Content-Encoding")
            ?.trim()
            ?.lowercase()
            .orEmpty()
        if (contentEncoding.isNotBlank() && contentEncoding != "identity") {
            return true
        }
        val contentType = MiruroHeaderPolicy.findHeaderIgnoreCase(headers, "Content-Type")
            ?.trim()
            ?.lowercase()
            .orEmpty()
        return TEXT_OR_PLAYLIST_CONTENT_HINTS.any { hint -> contentType.contains(hint) }
    }

    fun resolveBytesRemaining(
        dataSpecLength: Long,
        dataSpecPosition: Long,
        httpCode: Int,
        headers: Map<String, String>
    ): Long {
        if (dataSpecLength != C.LENGTH_UNSET.toLong()) {
            return dataSpecLength
        }
        if (shouldUnsetContentLength(headers)) {
            return C.LENGTH_UNSET.toLong()
        }
        val contentLength = MiruroHeaderPolicy.findHeaderIgnoreCase(headers, "Content-Length")
            ?.trim()
            ?.toLongOrNull()
        return if (contentLength != null && contentLength > 0L) {
            if (httpCode == 200 && dataSpecPosition > 0L) {
                (contentLength - dataSpecPosition).coerceAtLeast(0L)
            } else {
                contentLength
            }
        } else {
            C.LENGTH_UNSET.toLong()
        }
    }

    fun sanitizeResponseHeadersForStream(
        headers: Map<String, String>,
        unsetLength: Boolean
    ): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        headers.forEach { (k, v) ->
            if (unsetLength && (k.equals("content-encoding", ignoreCase = true) ||
                    k.equals("content-length", ignoreCase = true))
            ) {
                return@forEach
            }
            out[k] = listOf(v)
        }
        return out
    }
}

@UnstableApi
private class MiruroRoutingDataSource(
    private val fallback: DataSource,
    private val geckoManager: MiruroGeckoManager,
    private val isVpnConnected: () -> Boolean,
    private val defaultHeaders: Map<String, String>
) : BaseDataSource(/* isNetwork = */ true) {

    private var activeDelegate: DataSource? = null
    private var activeStreamResponse: MiruroGeckoManager.ScopedStreamResponse? = null
    private var activeInputStream: InputStream? = null
    private var currentUri: Uri? = null
    private var responseHeaders: Map<String, List<String>> = emptyMap()
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var openedViaGecko = false

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        val urlString = uri.toString()
        val isMiruroHttps = MiruroHostPolicy.isMiruroHttpsUrl(urlString)
        val hasRuntime = geckoManager.hasInitializedRuntime()
        val vpnBypass = isVpnConnected()
        val offMain = Looper.myLooper() != Looper.getMainLooper()
        val shouldUseGecko = isMiruroHttps && hasRuntime && !vpnBypass && offMain

        if (!shouldUseGecko) {
            if (isMiruroHttps) {
                Log.d(
                    TAG,
                    "[Miruro] mediaRoute=FALLBACK url=${MiruroDiagnosticsSanitizer.sanitizeUrl(urlString)} " +
                        "runtime=$hasRuntime vpnBypass=$vpnBypass offMain=$offMain"
                )
            }
            openedViaGecko = false
            activeDelegate = fallback
            return fallback.open(dataSpec)
        }

        transferInitializing(dataSpec)
        val sanitizedHeaders = MiruroRoutingHelpers.prepareMiruroRequestHeaders(
            urlString = urlString,
            defaultHeaders = defaultHeaders,
            requestHeaders = dataSpec.httpRequestHeaders,
            dataSpecPosition = dataSpec.position,
            dataSpecLength = dataSpec.length
        )

        val resp = try {
            runBlocking {
                geckoManager.openMiruroMediaStream(
                    url = urlString,
                    headers = sanitizedHeaders
                )
            }
        } catch (io: IOException) {
            Log.w(
                TAG,
                "[Miruro] mediaRoute=GECKO openFailed url=${MiruroDiagnosticsSanitizer.sanitizeUrl(urlString)} " +
                    "error=${io.javaClass.simpleName}: ${MiruroDiagnosticsSanitizer.sanitizeText(io.message.orEmpty())}"
            )
            throw HttpDataSource.HttpDataSourceException(
                io,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        } catch (e: Exception) {
            Log.w(
                TAG,
                "[Miruro] mediaRoute=GECKO openError url=${MiruroDiagnosticsSanitizer.sanitizeUrl(urlString)} " +
                    "error=${e.javaClass.simpleName}: ${MiruroDiagnosticsSanitizer.sanitizeText(e.message.orEmpty())}"
            )
            throw HttpDataSource.HttpDataSourceException(
                IOException("Miruro browser stream open failed (${MiruroDiagnosticsSanitizer.sanitizeUrl(urlString)})", e),
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        if (resp.httpCode !in 200..299) {
            val headerLists = resp.headers.mapValues { listOf(it.value) }
            val code = resp.httpCode
            Log.w(
                TAG,
                "[Miruro] mediaRoute=GECKO status=$code url=${MiruroDiagnosticsSanitizer.sanitizeUrl(urlString)} " +
                    "ct=${resp.contentType.orEmpty()} " +
                    MiruroDiagnosticsSanitizer.headerPresenceSummary(sanitizedHeaders)
            )
            runCatching { resp.close() }
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                null,
                null,
                headerLists,
                dataSpec,
                ByteArray(0)
            )
        }

        val stream = resp.bodyStream
            ?: run {
                runCatching { resp.close() }
                throw IOException("Empty response stream for ${MiruroDiagnosticsSanitizer.sanitizeUrl(urlString)}")
            }

        // If the server returned 200 instead of 206 for a ranged request, skip to position manually.
        if (dataSpec.position > 0L && resp.httpCode == 200) {
            var remainingToSkip = dataSpec.position
            val skipBuf = ByteArray(8192)
            while (remainingToSkip > 0L) {
                val read = stream.read(skipBuf, 0, minOf(skipBuf.size.toLong(), remainingToSkip).toInt())
                if (read == -1) break
                remainingToSkip -= read
            }
        }

        val unsetLength = dataSpec.length == C.LENGTH_UNSET.toLong() &&
            MiruroRoutingHelpers.shouldUnsetContentLength(resp.headers)

        activeStreamResponse = resp
        activeInputStream = stream
        currentUri = Uri.parse(resp.finalUrl.ifBlank { urlString })
        responseHeaders = MiruroRoutingHelpers.sanitizeResponseHeadersForStream(resp.headers, unsetLength)
        bytesRemaining = MiruroRoutingHelpers.resolveBytesRemaining(
            dataSpecLength = dataSpec.length,
            dataSpecPosition = dataSpec.position,
            httpCode = resp.httpCode,
            headers = resp.headers
        )
        Log.d(
            TAG,
            "[Miruro] mediaRoute=GECKO status=${resp.httpCode} url=${MiruroDiagnosticsSanitizer.sanitizeUrl(urlString)} " +
                "ct=${resp.contentType.orEmpty()} " +
                "ce=${MiruroHeaderPolicy.findHeaderIgnoreCase(resp.headers, "Content-Encoding").orEmpty()} " +
                "bytesRemaining=$bytesRemaining unsetLength=$unsetLength " +
                MiruroDiagnosticsSanitizer.headerPresenceSummary(sanitizedHeaders)
        )
        openedViaGecko = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!openedViaGecko) {
            return activeDelegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        }
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = activeInputStream ?: return C.RESULT_END_OF_INPUT
        val maxRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        val bytesRead = stream.read(buffer, offset, maxRead)
        if (bytesRead == -1) {
            return C.RESULT_END_OF_INPUT
        }
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= bytesRead
        }
        bytesTransferred(bytesRead)
        return bytesRead
    }

    override fun getUri(): Uri? {
        return if (openedViaGecko) currentUri else activeDelegate?.uri
    }

    override fun getResponseHeaders(): Map<String, List<String>> {
        return if (openedViaGecko) responseHeaders else activeDelegate?.responseHeaders ?: emptyMap()
    }

    override fun close() {
        if (openedViaGecko) {
            openedViaGecko = false
            currentUri = null
            responseHeaders = emptyMap()
            try {
                activeInputStream?.close()
            } finally {
                activeInputStream = null
                runCatching { activeStreamResponse?.close() }
                activeStreamResponse = null
                transferEnded()
            }
        } else {
            activeDelegate?.close()
            activeDelegate = null
        }
    }

    private companion object {
        const val TAG = "MiruroRoutingDS"
    }
}
