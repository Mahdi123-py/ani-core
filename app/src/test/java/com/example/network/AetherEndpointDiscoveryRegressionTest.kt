package com.example.network

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AetherEndpointDiscoveryRegressionTest {

    private fun testContext(): Context = RuntimeEnvironment.getApplication()

    @Test
    fun `default config is pure SOCKS5 and never emits http proxy or upstream`() {
        val basic = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = File("aether.toml"),
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = File("psiphon"),
            config = AetherAdvancedConfig(isAdvancedModeEnabled = false),
            basicScanMode = AetherScanMode.BALANCED
        )

        val args = basic.commandArgs
        val bindIdx = args.indexOf("--bind")
        assertTrue("Expected --bind SOCKS5 listener flag", bindIdx >= 0)
        assertEquals("127.0.0.1:${AetherNativeBridge.PROVIDER_PORT}", args[bindIdx + 1])
        assertFalse("Default pure SOCKS5 mode must not emit --http-proxy", args.contains("--http-proxy"))
        assertFalse("Must never emit --upstream", args.contains("--upstream"))
        assertFalse("Must never emit AETHER_UPSTREAM", basic.environmentVars.containsKey("AETHER_UPSTREAM"))
        assertFalse("Must never emit AETHER_HTTP_PROXY", basic.environmentVars.containsKey("AETHER_HTTP_PROXY"))
        assertTrue("Basic mode should preserve WireGuard", args.contains("--wireguard"))
        assertFalse("Must not force HTTP/2 in basic mode", args.contains("--http2"))
    }

    @Test
    fun `explicit http proxy opt-in is strictly local listener and never emits upstream`() {
        val mapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = File("aether.toml"),
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = File("psiphon"),
            config = AetherAdvancedConfig(isAdvancedModeEnabled = false),
            basicScanMode = AetherScanMode.BALANCED,
            providerHttpPort = AetherNativeBridge.PROVIDER_HTTP_PORT
        )

        val args = mapped.commandArgs
        val httpProxyIdx = args.indexOf("--http-proxy")
        assertTrue("Expected --http-proxy local listener flag when explicitly passed", httpProxyIdx >= 0)
        assertEquals("127.0.0.1:${AetherNativeBridge.PROVIDER_HTTP_PORT}", args[httpProxyIdx + 1])
        assertFalse("Must never emit --upstream", args.contains("--upstream"))
        assertFalse("Must never emit AETHER_UPSTREAM", mapped.environmentVars.containsKey("AETHER_UPSTREAM"))
        assertFalse("Must never emit AETHER_HTTP_PROXY", mapped.environmentVars.containsKey("AETHER_HTTP_PROXY"))
    }

    @Test
    fun `http proxy port never collides with psiphon bind port`() {
        val mapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = File("aether.toml"),
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            enableApiTunnel = true,
            psiphonBinary = File("libpsiphon.so"),
            psiphonDir = File("psiphon"),
            config = AetherAdvancedConfig(isAdvancedModeEnabled = false),
            basicScanMode = AetherScanMode.BALANCED,
            providerHttpPort = AetherNativeBridge.API_PORT
        )

        assertTrue("Psiphon bind must be present on apiPort", mapped.commandArgs.contains("--psiphon-bind"))
        assertFalse(
            "Must not bind --http-proxy to the same port as --psiphon-bind",
            mapped.commandArgs.contains("--http-proxy")
        )
    }

    @Test
    fun `masque and gool protocol defaults remain intact without forcing http2`() {
        val masqueMapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = File("aether.toml"),
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = File("psiphon"),
            config = AetherAdvancedConfig(
                isAdvancedModeEnabled = true,
                protocol = AetherProtocol.MASQUE,
                masque = MasqueSettings(useHttp2 = false)
            ),
            basicScanMode = AetherScanMode.BALANCED
        )
        assertTrue(masqueMapped.commandArgs.contains("--masque"))
        assertTrue(masqueMapped.commandArgs.contains("--quic"))
        assertFalse(masqueMapped.commandArgs.contains("--http2"))
        assertFalse(masqueMapped.commandArgs.contains("--upstream"))

        val goolMapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = File("aether.toml"),
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = File("psiphon"),
            config = AetherAdvancedConfig(
                isAdvancedModeEnabled = true,
                protocol = AetherProtocol.GOOL
            ),
            basicScanMode = AetherScanMode.BALANCED
        )
        assertTrue(goolMapped.commandArgs.contains("--gool"))
        assertFalse(goolMapped.commandArgs.contains("--upstream"))
    }

    @Test
    fun `scrubAndApplyProcessEnv strips inherited outbound proxy vars and preserves mapped env`() {
        val env = mutableMapOf(
            "AETHER_UPSTREAM" to "http://10.0.0.1:8888",
            "AETHER_HTTP_PROXY" to "127.0.0.1:9999",
            "HTTP_PROXY" to "http://user:pass@proxy.local:3128",
            "HTTPS_PROXY" to "http://proxy.local:3128",
            "ALL_PROXY" to "socks5://proxy.local:1080",
            "http_proxy" to "http://proxy.local:3128",
            "https_proxy" to "http://proxy.local:3128",
            "all_proxy" to "socks5://proxy.local:1080",
            "PATH" to "/system/bin"
        )
        val mappedEnv = mapOf(
            "AETHER_LOG_LEVEL" to "info",
            "AETHER_PERF_PROFILE" to "high"
        )

        val removed = AetherNativeBridge.scrubAndApplyProcessEnv(
            env = env,
            mappedEnv = mappedEnv,
            filesDir = "/tmp/files",
            cacheDir = "/tmp/cache"
        )

        assertEquals(AetherNativeBridge.INHERITED_PROXY_ENV_KEYS.toSet(), removed.toSet())
        for (key in AetherNativeBridge.INHERITED_PROXY_ENV_KEYS) {
            assertFalse("Inherited proxy var $key must be removed", env.containsKey(key))
        }
        assertEquals("127.0.0.1,localhost", env["NO_PROXY"])
        assertEquals("info", env["AETHER_LOG_LEVEL"])
        assertEquals("high", env["AETHER_PERF_PROFILE"])
        assertEquals("/system/bin", env["PATH"])
        assertEquals("/tmp/files", env["HOME"])
        assertEquals("/tmp/cache", env["TMPDIR"])
    }

    @Test
    fun `startup watchdog deadline covers Aether scan budgets`() {
        assertTrue(
            "Basic BALANCED WireGuard must exceed Aether's 80s per-profile deadline",
            AetherNativeBridge.computeStartupDeadlineSecs(
                AetherAdvancedConfig(isAdvancedModeEnabled = false),
                AetherScanMode.BALANCED
            ) >= 120
        )
        assertTrue(
            "Advanced BALANCED MASQUE must exceed Aether's 120s deadline",
            AetherNativeBridge.computeStartupDeadlineSecs(
                AetherAdvancedConfig(
                    isAdvancedModeEnabled = true,
                    protocol = AetherProtocol.MASQUE,
                    scanMode = AetherScanMode.BALANCED
                ),
                AetherScanMode.BALANCED
            ) >= 150
        )
        assertTrue(
            "IRONCLAD must exceed Aether's 180s deadline",
            AetherNativeBridge.computeStartupDeadlineSecs(
                AetherAdvancedConfig(
                    isAdvancedModeEnabled = true,
                    protocol = AetherProtocol.WIREGUARD,
                    scanMode = AetherScanMode.IRONCLAD
                ),
                AetherScanMode.BALANCED
            ) >= 210
        )
        assertTrue(
            "THOROUGH must exceed Aether's 300s deadline",
            AetherNativeBridge.computeStartupDeadlineSecs(
                AetherAdvancedConfig(
                    isAdvancedModeEnabled = true,
                    protocol = AetherProtocol.MASQUE,
                    scanMode = AetherScanMode.THOROUGH
                ),
                AetherScanMode.BALANCED
            ) >= 320
        )
        assertTrue(
            "VERIFIED must provide sufficient discovery window",
            AetherNativeBridge.computeStartupDeadlineSecs(
                AetherAdvancedConfig(
                    isAdvancedModeEnabled = true,
                    scanMode = AetherScanMode.VERIFIED
                ),
                AetherScanMode.BALANCED
            ) >= 90
        )
        assertTrue(
            "TURBO must provide at least 60s window",
            AetherNativeBridge.computeStartupDeadlineSecs(
                AetherAdvancedConfig(
                    isAdvancedModeEnabled = true,
                    scanMode = AetherScanMode.TURBO
                ),
                AetherScanMode.BALANCED
            ) >= 60
        )
    }

    @Test
    fun `diagnostic classifiers separate discovery failures from local listener events`() {
        assertTrue(AetherNativeBridge.isDiscoveryFailureMessage("[-] no usable wireguard endpoint found: timeout"))
        assertTrue(AetherNativeBridge.isDiscoveryFailureMessage("[-] profile 'off' found no data-plane endpoint: deadline"))
        assertTrue(AetherNativeBridge.isDiscoveryFailureMessage("[-] cached endpoint 162.159.192.1:2408 no longer answers"))
        assertFalse(AetherNativeBridge.isDiscoveryFailureMessage("[+] http proxy listening on 127.0.0.1:1820"))

        assertTrue(AetherNativeBridge.isLocalListenerMessage("[+] socks5 server listening on 127.0.0.1:1819"))
        assertTrue(AetherNativeBridge.isLocalListenerMessage("[+] http proxy listening on 127.0.0.1:1820"))
        assertTrue(AetherNativeBridge.isLocalListenerMessage("[-] ignoring an unparsable http proxy address: bad"))
        assertTrue(AetherNativeBridge.isLocalListenerMessage("address already in use"))
        assertFalse(AetherNativeBridge.isLocalListenerMessage("[-] no usable masque gateway found"))
    }

    @Test
    fun `stopTunnel clears providerHttpProxyReady state`() {
        val bridge = AetherNativeBridge(testContext())
        bridge.stopTunnel()
        assertFalse(bridge.isProviderHttpProxyReady())
        assertFalse(bridge.isProcessRunning())
    }

    @Test
    fun `miruro resolver proxy summary identifies SOCKS5 and DIRECT accurately`() {
        val provider = com.example.data.anicli.MiruroProvider()
        val socksProxy = java.net.Proxy(
            java.net.Proxy.Type.SOCKS,
            java.net.InetSocketAddress("127.0.0.1", AetherNativeBridge.PROVIDER_PORT)
        )
        assertEquals("SOCKS:1819", provider.formatProxySummary(socksProxy))
        assertEquals("DIRECT", provider.formatProxySummary(java.net.Proxy.NO_PROXY))
        assertEquals("DIRECT", provider.formatProxySummary(null))
    }
}
