package com.example.network

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AetherIntegrationRegressionTest {

    private lateinit var context: Context
    private val testResources = mutableListOf<Closeable>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE).edit().clear().commit()
        AniCoreNetworkManager.resetForTesting()
    }

    @After
    fun tearDown() {
        AniCoreNetworkManager.resetForTesting()
        testResources.forEach { runCatching { it.close() } }
        testResources.clear()
    }

    private enum class ProxyMode {
        FULL_HTTP_200,
        DROP_BEFORE_HANDSHAKE,
        DROP_AFTER_HANDSHAKE
    }

    private class LocalSocks5TestProxy(
        @Volatile var mode: ProxyMode = ProxyMode.FULL_HTTP_200
    ) : Closeable {
        val server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        val port: Int = server.localPort
        val acceptedConnections = AtomicInteger(0)
        val observedAtyp = CopyOnWriteArrayList<Int>()
        val observedHosts = CopyOnWriteArrayList<String>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        init {
            scope.launch {
                while (isActive && !server.isClosed) {
                    val sock = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    acceptedConnections.incrementAndGet()
                    scope.launch {
                        sock.use { client ->
                            runCatching {
                                client.soTimeout = 3000
                                val input = client.getInputStream()
                                val output = client.getOutputStream()

                                if (mode == ProxyMode.DROP_BEFORE_HANDSHAKE) {
                                    return@use
                                }

                                val ver = input.read()
                                if (ver != 0x05) return@use
                                val nmethods = input.read()
                                if (nmethods > 0) {
                                    val methods = ByteArray(nmethods)
                                    var read = 0
                                    while (read < nmethods) {
                                        val r = input.read(methods, read, nmethods - read)
                                        if (r <= 0) return@use
                                        read += r
                                    }
                                }
                                output.write(byteArrayOf(0x05, 0x00))
                                output.flush()

                                if (mode == ProxyMode.DROP_AFTER_HANDSHAKE) {
                                    return@use
                                }

                                // Read SOCKS5 CONNECT request header: VER CMD RSV ATYP
                                val reqVer = input.read()
                                val reqCmd = input.read()
                                input.read() // RSV
                                val atyp = input.read()
                                if (reqVer != 0x05 || reqCmd != 0x01 || atyp < 0) return@use
                                observedAtyp.add(atyp)

                                val targetHost = when (atyp) {
                                    0x01 -> {
                                        val addr = ByteArray(4)
                                        if (!readFully(input, addr)) return@use
                                        addr.joinToString(".") { (it.toInt() and 0xFF).toString() }
                                    }
                                    0x03 -> {
                                        val len = input.read()
                                        if (len <= 0) return@use
                                        val hostBytes = ByteArray(len)
                                        if (!readFully(input, hostBytes)) return@use
                                        String(hostBytes, Charsets.UTF_8)
                                    }
                                    0x04 -> {
                                        val addr = ByteArray(16)
                                        if (!readFully(input, addr)) return@use
                                        "ipv6"
                                    }
                                    else -> return@use
                                }
                                observedHosts.add(targetHost)

                                // Read 2-byte port
                                val portBytes = ByteArray(2)
                                if (!readFully(input, portBytes)) return@use

                                // Send SOCKS5 success reply (0.0.0.0:0)
                                output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                                output.flush()

                                // Read HTTP request headers until blank line
                                val headerBuf = StringBuilder()
                                while (headerBuf.length < 8192) {
                                    val b = input.read()
                                    if (b == -1) break
                                    headerBuf.append(b.toChar())
                                    if (headerBuf.endsWith("\r\n\r\n")) break
                                }

                                val body = "ok:$targetHost"
                                val response = "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: text/plain\r\n" +
                                    "Content-Length: ${body.toByteArray().size}\r\n" +
                                    "Connection: close\r\n\r\n$body"
                                output.write(response.toByteArray(Charsets.UTF_8))
                                output.flush()
                            }
                        }
                    }
                }
            }
        }

        private fun readFully(input: java.io.InputStream, buf: ByteArray): Boolean {
            var offset = 0
            while (offset < buf.size) {
                val n = input.read(buf, offset, buf.size - offset)
                if (n <= 0) return false
                offset += n
            }
            return true
        }

        override fun close() {
            runCatching { server.close() }
            scope.cancel()
        }
    }

    @Test
    fun `1 startup with immediate provider request fails cleanly with TunnelUnavailableException instead of direct bypass`() = runBlocking {
        val nm = AniCoreNetworkManager.getInstance(context)
        nm.aetherBridge.testSimulationMode = true
        nm.aetherBridge.requireSimulatedHttpProbe = true
        nm.aetherBridge.httpProbeOverride = { host, port, _ ->
            delay(400)
            ProxyProbeResult(ProxyReadinessStage.PROXY_HTTP_VERIFIED, ProxyFailureKind.NONE, host, port, httpCode = 200)
        }

        nm.setInternalVpnEnabled(true)
        // Immediately fire a provider request while tunnel is still starting/probing
        val client = nm.getOkHttpClient(TrafficPurpose.PROVIDER)
        try {
            client.newCall(Request.Builder().url("http://provider.invalid/test").build()).execute()
            fail("Expected TunnelUnavailableException while Aether is enabled and still starting")
        } catch (e: TunnelUnavailableException) {
            assertEquals(TrafficPurpose.PROVIDER, e.purpose)
            assertTrue(e.message.orEmpty().contains("Aether VPN is enabled"))
        }

        // Wait for tunnel to become ready and verify subsequent requests get tunneled client
        assertTrue(nm.awaitTunnelReady(timeoutMs = 2000L))
        val readyClient = nm.getOkHttpClient(TrafficPurpose.PROVIDER)
        assertEquals(Proxy.Type.SOCKS, readyClient.proxy?.type())
        assertEquals(AetherNativeBridge.PROVIDER_PORT, (readyClient.proxy?.address() as InetSocketAddress).port)
    }

    @Test
    fun `2 full readiness probe verifies TCP listener, SOCKS5 handshake, and HTTP through proxy`() = runBlocking {
        val proxy = LocalSocks5TestProxy(ProxyMode.FULL_HTTP_200).also { testResources.add(it) }
        val bridge = AetherNativeBridge(context)
        val stages = mutableListOf<ProxyReadinessStage>()

        val result = bridge.verifyFullProxyReadiness(
            host = "127.0.0.1",
            port = proxy.port,
            probeUrl = "http://probe.anicore.test/health",
            isHttpProxy = false,
            onStage = { stage, _ -> stages.add(stage) }
        )

        assertTrue("Expected full HTTP readiness to pass", result.isReady)
        assertEquals(ProxyReadinessStage.PROXY_HTTP_VERIFIED, result.stage)
        assertEquals(200, result.httpCode)
        assertTrue(stages.contains(ProxyReadinessStage.SOCKS_LISTENER_OPEN))
        assertTrue(stages.contains(ProxyReadinessStage.SOCKS_HANDSHAKE_OK))
    }

    @Test
    fun `3 listener unavailable reports PROXY_CONNECT_FAILED`() = runBlocking {
        val bridge = AetherNativeBridge(context)
        val unusedPort = ServerSocket(0).use { it.localPort }

        val result = bridge.verifyFullProxyReadiness("127.0.0.1", unusedPort, "http://probe.anicore.test/")
        assertFalse(result.isReady)
        assertEquals(ProxyReadinessStage.FAILED, result.stage)
        assertEquals(ProxyFailureKind.PROXY_CONNECT_FAILED, result.failureKind)
    }

    @Test
    fun `4 listener open but handshake fails reports SOCKS_HANDSHAKE_FAILED`() = runBlocking {
        val proxy = LocalSocks5TestProxy(ProxyMode.DROP_BEFORE_HANDSHAKE).also { testResources.add(it) }
        val bridge = AetherNativeBridge(context)

        val result = bridge.verifyFullProxyReadiness("127.0.0.1", proxy.port, "http://probe.anicore.test/")
        assertFalse(result.isReady)
        assertEquals(ProxyReadinessStage.SOCKS_LISTENER_OPEN, result.stage)
        assertEquals(ProxyFailureKind.SOCKS_HANDSHAKE_FAILED, result.failureKind)
    }

    @Test
    fun `5 handshake succeeds but HTTP fails through proxy does not report PROXY_HTTP_VERIFIED`() = runBlocking {
        val proxy = LocalSocks5TestProxy(ProxyMode.DROP_AFTER_HANDSHAKE).also { testResources.add(it) }
        val bridge = AetherNativeBridge(context)

        val result = bridge.verifyFullProxyReadiness("127.0.0.1", proxy.port, "http://probe.anicore.test/")
        assertFalse(result.isReady)
        assertEquals(ProxyReadinessStage.SOCKS_HANDSHAKE_OK, result.stage)
        assertTrue(result.failureKind != ProxyFailureKind.NONE)
    }

    @Test
    fun `6 DNS hostname resolution is delegated over SOCKS5 using ATYP 0x03`() = runBlocking {
        val proxy = LocalSocks5TestProxy(ProxyMode.FULL_HTTP_200).also { testResources.add(it) }
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(InetAddress.getByName("127.0.0.1"), proxy.port)))
            .build()

        val testDomain = "nonexistent-anime-host.invalid"
        client.newCall(Request.Builder().url("http://$testDomain/feed").build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("ok:$testDomain", resp.body?.string())
        }

        assertTrue("Expected ATYP=0x03 (domain name) sent over SOCKS5", proxy.observedAtyp.contains(0x03))
        assertTrue("Expected exact hostname forwarded over SOCKS5", proxy.observedHosts.contains(testDomain))
    }

    @Test
    fun `7 reconnect rebuilds isolated tunneled clients with new session epoch and separate connection pool`() = runBlocking {
        val nm = AniCoreNetworkManager.getInstance(context)
        nm.aetherBridge.testSimulationMode = true
        nm.aetherBridge.simulateFailure = false

        nm.setInternalVpnEnabled(true)
        assertTrue(nm.awaitTunnelReady(2000L))
        val directClient = nm.getOkHttpClient(NetworkRouteType.DIRECT)
        val firstProviderClient = nm.getOkHttpClient(TrafficPurpose.PROVIDER)
        val firstStreamClient = nm.getOkHttpClient(TrafficPurpose.STREAM)
        val firstEpoch = nm.diagnosticInfo.value.tunnelSessionEpoch

        assertNotSame(
            "Provider tunneled client must NOT share ConnectionPool with directClient",
            directClient.connectionPool,
            firstProviderClient.connectionPool
        )
        assertNotSame(
            "Stream tunneled client must NOT share ConnectionPool with provider tunneled client",
            firstProviderClient.connectionPool,
            firstStreamClient.connectionPool
        )

        nm.retryProviderTunnel()
        delay(250)
        assertTrue(nm.awaitTunnelReady(2000L))
        val secondProviderClient = nm.getOkHttpClient(TrafficPurpose.PROVIDER)
        val secondEpoch = nm.diagnosticInfo.value.tunnelSessionEpoch

        assertTrue("Reconnect must increment tunnel session epoch", secondEpoch > firstEpoch)
        assertNotSame("Reconnect must rebuild provider OkHttpClient", firstProviderClient, secondProviderClient)
        assertNotSame(
            "Reconnect must create a fresh ConnectionPool (evicting old sockets)",
            firstProviderClient.connectionPool,
            secondProviderClient.connectionPool
        )
    }

    @Test
    fun `8 rapid start and stop cycles do not leave stale state or running tunnel`() = runBlocking {
        val nm = AniCoreNetworkManager.getInstance(context)
        nm.aetherBridge.testSimulationMode = true
        nm.aetherBridge.simulateFailure = false

        repeat(5) {
            nm.setInternalVpnEnabled(true)
            delay(20)
            nm.setInternalVpnEnabled(false)
            delay(20)
        }
        delay(300)

        assertFalse(nm.isInternalVpnEnabled.value)
        assertEquals(VpnState.DISABLED, nm.vpnState.value)
        assertFalse(nm.aetherBridge.isProcessRunning())
        assertNull(nm.getOkHttpClient(TrafficPurpose.PROVIDER).proxy)
    }

    @Test
    fun `9 direct-only route stays direct even while Aether VPN is connected`() = runBlocking {
        val nm = AniCoreNetworkManager.getInstance(context)
        nm.aetherBridge.testSimulationMode = true
        nm.setInternalVpnEnabled(true)
        assertTrue(nm.awaitTunnelReady(2000L))

        val directClient = nm.getOkHttpClient(NetworkRouteType.DIRECT)
        val providerClient = nm.getOkHttpClient(TrafficPurpose.PROVIDER)
        val streamClient = nm.getOkHttpClient(TrafficPurpose.STREAM)
        val apiClient = nm.getOkHttpClient(TrafficPurpose.AI_API)

        assertNull("DIRECT route must remain unproxied", directClient.proxy)
        assertEquals(1819, (providerClient.proxy?.address() as InetSocketAddress).port)
        assertEquals(1819, (streamClient.proxy?.address() as InetSocketAddress).port)
        assertEquals(1819, (apiClient.proxy?.address() as InetSocketAddress).port)
    }

    @Test
    fun `10 Aether enabled and failed blocks traffic instead of silent direct fallback`() = runBlocking {
        val nm = AniCoreNetworkManager.getInstance(context)
        nm.aetherBridge.testSimulationMode = false
        nm.aetherBridge.simulateFailure = true

        nm.setInternalVpnEnabled(true)
        delay(200)
        assertEquals(VpnState.ERROR, nm.vpnState.value)
        assertTrue(nm.isInternalVpnEnabled.value)

        for (purpose in TrafficPurpose.entries) {
            val client = nm.getOkHttpClient(purpose)
            assertNull("Error state client exposes no dead proxy", client.proxy)
            try {
                client.newCall(Request.Builder().url("http://blocked.invalid/test").build()).execute()
                fail("Expected TunnelUnavailableException for $purpose when Aether enabled and in ERROR")
            } catch (e: TunnelUnavailableException) {
                assertEquals(purpose, e.purpose)
                assertEquals(VpnState.ERROR, e.vpnState)
            }
        }
    }

    @Test
    fun `11 shouldBypassGeckoMediaForAether returns true whenever Aether enabled including starting and error`() = runBlocking {
        val nm = AniCoreNetworkManager.getInstance(context)
        assertFalse("Disabled Aether must allow GeckoView media route when disabled", nm.shouldBypassGeckoMediaForAether())

        nm.aetherBridge.testSimulationMode = false
        nm.aetherBridge.simulateFailure = true
        nm.setInternalVpnEnabled(true)
        assertTrue("Enabled Aether must block GeckoView bypass immediately", nm.shouldBypassGeckoMediaForAether())
        delay(150)
        assertEquals(VpnState.ERROR, nm.vpnState.value)
        assertTrue("Enabled Aether in ERROR must still block GeckoView bypass", nm.shouldBypassGeckoMediaForAether())

        nm.setInternalVpnEnabled(false)
        delay(150)
        assertFalse("Disabling Aether restores GeckoView media eligibility", nm.shouldBypassGeckoMediaForAether())
    }

    @Test
    fun `12 log sanitization strips tokens, API keys, cookies, and auth headers`() {
        val bridge = AetherNativeBridge(context)
        val raw = "GET https://api.example.com/v1?token=superSecret123&api_key=AIzaSySecretKey999&sig=abc " +
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9 Cookie: cf_clearance=topsecret"
        val sanitized = bridge.sanitizeLogMessage(raw)

        assertFalse(sanitized.contains("superSecret123"))
        assertFalse(sanitized.contains("AIzaSySecretKey999"))
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(sanitized.contains("topsecret"))
        assertTrue(sanitized.contains("***REDACTED***"))
    }
}
