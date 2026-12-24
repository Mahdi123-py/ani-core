package com.example

import androidx.media3.common.MimeTypes
import com.example.data.anicli.AniCliService
import com.example.network.AetherAdvancedConfig
import com.example.network.AetherConfigMapper
import com.example.network.AetherNativeBridge
import com.example.network.AetherScanMode
import com.example.translation.TranslationEngine
import com.example.translation.model.TranslationResult
import com.example.ui.components.NavTab
import com.example.ui.components.resolveSubtitleMimeType
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class ComprehensiveUpdateRegressionTest {

    // ---- TASK 1: Subtitle MIME resolution ----

    @Test
    fun resolveSubtitleMimeType_handlesFormatsAndQueryStrings() {
        assertEquals(MimeTypes.TEXT_VTT, resolveSubtitleMimeType("https://cdn.example/subs/en.vtt?token=abc#t=1"))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, resolveSubtitleMimeType("https://cdn.example/subs/en.srt?sig=xyz"))
        assertEquals(MimeTypes.TEXT_SSA, resolveSubtitleMimeType("https://cdn.example/subs/en.ass?v=2"))
        assertEquals(MimeTypes.TEXT_SSA, resolveSubtitleMimeType("https://cdn.example/subs/en.ssa"))
        assertEquals(MimeTypes.APPLICATION_TTML, resolveSubtitleMimeType("https://cdn.example/subs/en.ttml?exp=9"))
        assertEquals(MimeTypes.APPLICATION_TTML, resolveSubtitleMimeType("https://cdn.example/subs/en.xml"))
        assertEquals(MimeTypes.APPLICATION_TTML, resolveSubtitleMimeType("https://cdn.example/subs/en.dfxp"))
        assertEquals(MimeTypes.TEXT_VTT, resolveSubtitleMimeType("https://cdn.example/subs/unknown"))
    }

    // ---- TASK 2: AetherConfigMapper & loopback HTTP CONNECT proxy ----

    @Test
    fun aetherConfigMapper_emitsSingleHttpProxyFlag() {
        val config = AetherAdvancedConfig()
        val exec = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = File("aether.toml"),
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = File("aether-psiphon"),
            config = config,
            basicScanMode = AetherScanMode.BALANCED,
            providerHttpPort = AetherNativeBridge.PROVIDER_HTTP_PORT
        )
        val args = exec.commandArgs
        val httpProxyCount = args.count { it == "--http-proxy" }
        assertEquals("Should emit --http-proxy exactly once", 1, httpProxyCount)
        val idx = args.indexOf("--http-proxy")
        assertEquals("127.0.0.1:${AetherNativeBridge.PROVIDER_HTTP_PORT}", args[idx + 1])

        val apiFallbackExec = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = File("aether.toml"),
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            enableApiTunnel = true,
            psiphonBinary = null,
            psiphonDir = File("aether-psiphon"),
            config = config,
            basicScanMode = AetherScanMode.BALANCED,
            providerHttpPort = AetherNativeBridge.PROVIDER_HTTP_PORT
        )
        assertEquals(
            "Should not emit duplicate --http-proxy flags when apiPort uses http-proxy fallback",
            1,
            apiFallbackExec.commandArgs.count { it == "--http-proxy" }
        )
        val preview = AetherConfigMapper.formatCommandPreview(
            config = config,
            basicScanMode = AetherScanMode.BALANCED,
            enableApiTunnel = false,
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            providerHttpPort = AetherNativeBridge.PROVIDER_HTTP_PORT
        )
        assertTrue(preview.contains("--http-proxy 127.0.0.1:${AetherNativeBridge.PROVIDER_HTTP_PORT}"))
    }

    @Test
    fun loopbackHttpProxy_servesRequestViaOkHttp() {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress("127.0.0.1", 0))
        server.soTimeout = 5000
        val port = server.localPort
        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit<String> {
                server.accept().use { client ->
                    client.soTimeout = 5000
                    val reader = client.getInputStream().bufferedReader()
                    val requestLine = reader.readLine().orEmpty()
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                    }
                    val body = "proxy-ok"
                    val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    client.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    client.getOutputStream().flush()
                    requestLine
                }
            }

            val okClient = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .build()

            val req = Request.Builder().url("http://example.invalid/ping").build()
            okClient.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("proxy-ok", resp.body?.string())
            }
            val line = future.get(5, TimeUnit.SECONDS)
            assertTrue("Expected HTTP proxy GET request line, got: $line", line.startsWith("GET http://example.invalid/ping"))
        } finally {
            runCatching { server.close() }
            executor.shutdownNow()
        }
    }

    // ---- TASK 3: Translation retry policy & Retry-After cap ----

    @Test
    fun translationRetryPolicy_distinguishesTransientVsPermanentErrors() {
        assertTrue(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("503", isRetryable = true, httpStatusCode = 503)))
        assertTrue(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("500", isRetryable = true, httpStatusCode = 500)))
        assertTrue(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("502", isRetryable = true, httpStatusCode = 502)))
        assertTrue(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("408", isRetryable = true, httpStatusCode = 408)))
        assertTrue(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("timeout", isRetryable = true, httpStatusCode = null)))

        assertFalse(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("400", isRetryable = false, httpStatusCode = 400)))
        assertFalse(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("401", isRetryable = true, isAuthError = true, httpStatusCode = 401)))
        assertFalse(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("403", isRetryable = true, httpStatusCode = 403)))
        assertFalse(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("404", isRetryable = true, httpStatusCode = 404)))
        assertFalse(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("422", isRetryable = true, httpStatusCode = 422)))
        assertFalse(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("429", isRetryable = true, isQuotaError = true, httpStatusCode = 429)))
        assertFalse(TranslationEngine.isRetryableTranslationError(TranslationResult.Error("503 non-retry", isRetryable = false, httpStatusCode = 503)))
    }

    @Test
    fun computeRetryDelayMs_appliesBackoffJitterAndRetryAfterCap() {
        val d0 = TranslationEngine.computeRetryDelayMs(attemptIndex = 0, retryAfterSeconds = null, jitterMillis = 100L)
        val d1 = TranslationEngine.computeRetryDelayMs(attemptIndex = 1, retryAfterSeconds = null, jitterMillis = 100L)
        val d2 = TranslationEngine.computeRetryDelayMs(attemptIndex = 2, retryAfterSeconds = null, jitterMillis = 100L)
        assertEquals(1_600L, d0)
        assertEquals(3_100L, d1)
        assertEquals(6_100L, d2)

        assertEquals(5_000L, TranslationEngine.computeRetryDelayMs(attemptIndex = 0, retryAfterSeconds = 5L))
        assertEquals(TranslationEngine.MAX_RETRY_DELAY_MS, TranslationEngine.computeRetryDelayMs(attemptIndex = 0, retryAfterSeconds = 120L))
        assertEquals(24_500L, TranslationEngine.computeRetryDelayMs(attemptIndex = 10, retryAfterSeconds = null, jitterMillis = 500L))
    }

    // ---- TASK 4: Streaming AES-128 HLS decryption, disk fetch, & subtitle size cap ----

    @Test
    fun streamingAes128Decrypt_matchesOriginalPayload() {
        val tempDir = Files.createTempDirectory("anicore_hls_test").toFile()
        try {
            val key = ByteArray(16) { (it + 1).toByte() }
            val seq = 7
            val iv = ByteBuffer.allocate(16).putLong(8, seq.toLong()).array()
            val plaintext = ByteArray(192 * 1024) { (it % 251).toByte() }

            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val encrypted = cipher.doFinal(plaintext)

            val encFile = File(tempDir, "seg.enc").apply { writeBytes(encrypted) }
            val outFile = File(tempDir, "seg.dec")

            AniCliService().decryptFileAes128(encFile, outFile, key, null, seq)
            assertTrue("Decrypted output file must exist", outFile.exists())
            assertEquals(plaintext.size.toLong(), outFile.length())
            assertTrue(plaintext.contentEquals(outFile.readBytes()))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun fetchSegmentToFileWithRetries_streamsToDisk() = runBlocking {
        val tempDir = Files.createTempDirectory("anicore_seg_fetch").toFile()
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress("127.0.0.1", 0))
        server.soTimeout = 5000
        val payload = ByteArray(150 * 1024) { (it % 97).toByte() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                    }
                    val header = "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                    val os = socket.getOutputStream()
                    os.write(header.toByteArray(Charsets.UTF_8))
                    os.write(payload)
                    os.flush()
                }
            }
            val target = File(tempDir, "segment.ts")
            val written = AniCliService().fetchSegmentToFileWithRetries(
                client = OkHttpClient(),
                request = Request.Builder().url("http://127.0.0.1:${server.localPort}/seg.ts").build(),
                targetFile = target,
                maxRetries = 2
            )
            future.get(5, TimeUnit.SECONDS)
            assertEquals(payload.size.toLong(), written)
            assertTrue(payload.contentEquals(target.readBytes()))
        } finally {
            runCatching { server.close() }
            executor.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @Test(expected = IOException::class)
    fun readBoundedUtf8_rejectsOversizedSubtitle() {
        val oversized = ByteArray(1024) { 'a'.code.toByte() }
        AniCliService.readBoundedUtf8(ByteArrayInputStream(oversized), maxBytes = 256L)
    }

    @Test
    fun readBoundedUtf8_returnsValidSubtitleWithinCap() {
        val content = "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello world\n"
        val result = AniCliService.readBoundedUtf8(ByteArrayInputStream(content.toByteArray(Charsets.UTF_8)), maxBytes = 1024L)
        assertEquals(content, result)
    }

    // ---- TASK 5: NavTab includes MY_LISTS ----

    @Test
    fun navTab_containsMyListsBetweenCalendarAndSearch() {
        val tabs = NavTab.entries
        assertTrue(tabs.contains(NavTab.MY_LISTS))
        assertTrue(tabs.indexOf(NavTab.MY_LISTS) > tabs.indexOf(NavTab.CALENDAR))
        assertTrue(tabs.indexOf(NavTab.MY_LISTS) < tabs.indexOf(NavTab.SEARCH))
    }

    @Test
    fun aetherNativeBridge_exposesDistinctProxyPorts() {
        assertTrue(AetherNativeBridge.PROVIDER_HTTP_PORT > 0)
        assertTrue(AetherNativeBridge.PROVIDER_HTTP_PORT != AetherNativeBridge.PROVIDER_PORT)
        assertTrue(AetherNativeBridge.PROVIDER_HTTP_PORT != AetherNativeBridge.API_PORT)
    }
}
