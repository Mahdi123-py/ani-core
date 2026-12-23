package com.example.ui.components

import android.net.Uri
import android.os.Looper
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
        val shouldUseGecko =
            MiruroHostPolicy.isMiruroHttpsUrl(urlString) &&
                geckoManager.hasInitializedRuntime() &&
                !isVpnConnected() &&
                Looper.myLooper() != Looper.getMainLooper()

        if (!shouldUseGecko) {
            openedViaGecko = false
            activeDelegate = fallback
            return fallback.open(dataSpec)
        }

        transferInitializing(dataSpec)
        val mergedHeaders = LinkedHashMap<String, String>()
        defaultHeaders.forEach { (k, v) -> mergedHeaders[k] = v }
        dataSpec.httpRequestHeaders.forEach { (k, v) -> mergedHeaders[k] = v }
        if (dataSpec.position > 0L && MiruroHeaderPolicy.findHeaderIgnoreCase(mergedHeaders, "Range") == null) {
            val end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                (dataSpec.position + dataSpec.length - 1L).toString()
            } else {
                ""
            }
            mergedHeaders["Range"] = "bytes=${dataSpec.position}-$end"
        }

        val resp = try {
            runBlocking {
                geckoManager.openMiruroMediaStream(
                    url = urlString,
                    headers = MiruroHeaderPolicy.sanitizeHeadersForDestination(urlString, mergedHeaders)
                )
            }
        } catch (io: IOException) {
            throw HttpDataSource.HttpDataSourceException(
                io,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        } catch (e: Exception) {
            throw HttpDataSource.HttpDataSourceException(
                IOException("Miruro browser stream open failed (${MiruroDiagnosticsSanitizer.sanitizeUrl(urlString)})", e),
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        if (resp.httpCode !in 200..299) {
            val headerLists = resp.headers.mapValues { listOf(it.value) }
            val code = resp.httpCode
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

        activeStreamResponse = resp
        activeInputStream = stream
        currentUri = Uri.parse(resp.finalUrl.ifBlank { urlString })
        responseHeaders = resp.headers.mapValues { listOf(it.value) }
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            val contentLength = resp.headers.entries
                .firstOrNull { it.key.equals("content-length", ignoreCase = true) }
                ?.value
                ?.toLongOrNull()
            if (contentLength != null && contentLength >= 0L) {
                if (resp.httpCode == 200 && dataSpec.position > 0L) {
                    (contentLength - dataSpec.position).coerceAtLeast(0L)
                } else {
                    contentLength
                }
            } else {
                C.LENGTH_UNSET.toLong()
            }
        }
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
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                return C.RESULT_END_OF_INPUT
            }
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
}
