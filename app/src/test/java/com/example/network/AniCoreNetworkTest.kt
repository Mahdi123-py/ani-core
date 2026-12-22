package com.example.network

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.net.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AniCoreNetworkTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        AniCoreNetworkManager.resetForTesting()
    }

    @Test
    fun `test 1 fresh installation - Internal VPN is OFF by default and routes are direct`() {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.setInternalVpnEnabled(false)

        assertFalse("Internal VPN must be OFF by default", networkManager.isInternalVpnEnabled.value)
        assertFalse("API Tunnel must be OFF by default", networkManager.isApiTunnelEnabled.value)
        assertEquals(VpnState.DISABLED, networkManager.vpnState.value)
        assertEquals(TunnelStatus.DISABLED, networkManager.providerTunnelStatus.value)
        assertEquals(TunnelStatus.DISABLED, networkManager.apiTunnelStatus.value)

        // All routes return direct client with NO proxy
        val directClient = networkManager.getOkHttpClient(NetworkRouteType.DIRECT)
        val providerClient = networkManager.getOkHttpClient(NetworkRouteType.PROVIDER)
        val apiClient = networkManager.getOkHttpClient(NetworkRouteType.API)

        assertNull("Direct client must not have a proxy", directClient.proxy)
        assertNull("Provider client must not have a proxy when VPN is OFF", providerClient.proxy)
        assertNull("API client must not have a proxy when VPN is OFF", apiClient.proxy)
    }

    @Test
    fun `test 2 provider tunnel connected - routes provider traffic through SOCKS5 1819`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.aetherBridge.testSimulationMode = true
        networkManager.aetherBridge.simulateFailure = false

        networkManager.setInternalVpnEnabled(true)
        delay(250) // Allow async transition

        assertTrue(networkManager.isInternalVpnEnabled.value)
        assertEquals(VpnState.CONNECTED, networkManager.vpnState.value)
        assertEquals(TunnelStatus.CONNECTED, networkManager.providerTunnelStatus.value)

        val providerClient = networkManager.getOkHttpClient(NetworkRouteType.PROVIDER)
        assertNotNull("Provider client must have proxy configured", providerClient.proxy)
        assertEquals(Proxy.Type.SOCKS, providerClient.proxy?.type())

        val socketAddress = providerClient.proxy?.address() as? InetSocketAddress
        assertNotNull(socketAddress)
        assertEquals(1819, socketAddress?.port)
    }

    @Test
    fun `test 3 API tunnel disabled while provider tunnel is connected`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.aetherBridge.testSimulationMode = true
        networkManager.aetherBridge.simulateFailure = false

        networkManager.setApiTunnelEnabled(false)
        networkManager.setInternalVpnEnabled(true)
        delay(250)

        assertEquals(TunnelStatus.CONNECTED, networkManager.providerTunnelStatus.value)
        assertEquals(TunnelStatus.DISABLED, networkManager.apiTunnelStatus.value)
    }

    @Test
    fun `test 4 API tunnel enabled - uses dedicated API route on 1821`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.aetherBridge.testSimulationMode = true
        networkManager.aetherBridge.simulateFailure = false

        networkManager.setApiTunnelEnabled(true)
        networkManager.setInternalVpnEnabled(true)
        delay(250)

        assertEquals(TunnelStatus.CONNECTED, networkManager.providerTunnelStatus.value)
        assertEquals(TunnelStatus.CONNECTED, networkManager.apiTunnelStatus.value)

        val apiClient = networkManager.getOkHttpClient(NetworkRouteType.API)
        assertNotNull("API client must have a proxy", apiClient.proxy)
        assertEquals(Proxy.Type.SOCKS, apiClient.proxy?.type())

        val socketAddress = apiClient.proxy?.address() as? InetSocketAddress
        assertNotNull(socketAddress)
        assertEquals(1821, socketAddress?.port)
    }

    @Test
    fun `test 5 disable Internal VPN restores direct routes cleanly`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.aetherBridge.testSimulationMode = true

        networkManager.setInternalVpnEnabled(true)
        delay(250)
        assertEquals(VpnState.CONNECTED, networkManager.vpnState.value)

        networkManager.setInternalVpnEnabled(false)
        delay(100)

        assertEquals(VpnState.DISABLED, networkManager.vpnState.value)
        assertEquals(TunnelStatus.DISABLED, networkManager.providerTunnelStatus.value)
        assertEquals(TunnelStatus.DISABLED, networkManager.apiTunnelStatus.value)

        val providerClient = networkManager.getOkHttpClient(NetworkRouteType.PROVIDER)
        assertNull("Provider client must revert to direct when disabled", providerClient.proxy)
    }

    @Test
    fun `test 6 failure handling - sets ERROR state without crashing`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.aetherBridge.testSimulationMode = false
        networkManager.aetherBridge.simulateFailure = true

        networkManager.setInternalVpnEnabled(true)
        delay(150)

        assertEquals(VpnState.ERROR, networkManager.vpnState.value)
        assertEquals(TunnelStatus.ERROR, networkManager.providerTunnelStatus.value)
        assertNotNull(networkManager.diagnosticInfo.value.lastError)
    }

    @Test
    fun `test 7 configuration persistence across settings change`() {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.setInternalVpnEnabled(true)
        networkManager.setApiTunnelEnabled(false)

        val prefs = context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE)
        assertTrue(prefs.getBoolean("internal_vpn_enabled", false))
        assertFalse(prefs.getBoolean("api_tunnel_enabled", true))

        networkManager.setInternalVpnEnabled(false)
        assertFalse(prefs.getBoolean("internal_vpn_enabled", true))
    }

    @Test
    fun `test 8 separate aether-core log stream captures and isolates native engine output`() {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.clearLogs()

        val coreEntry = NetworkLogEntry(
            timestamp = "12:00:00.123",
            message = "[+] using cloudflare edge 162.159.192.1:2408",
            isError = false,
            source = "AetherCore",
            level = "INFO"
        )
        networkManager.addCoreLog(coreEntry)

        assertEquals(1, networkManager.aetherCoreLogs.value.size)
        assertEquals(coreEntry.message, networkManager.aetherCoreLogs.value.first().message)
        assertEquals("AetherCore", networkManager.aetherCoreLogs.value.first().source)
        // Manager logs should remain separate
        assertEquals(0, networkManager.logs.value.size)

        networkManager.clearCoreLogs()
        assertEquals(0, networkManager.aetherCoreLogs.value.size)
    }

    @Test
    fun `test 9 scan mode configuration and persistence`() {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        assertEquals(AetherScanMode.BALANCED, networkManager.scanMode.value)

        networkManager.setScanMode(AetherScanMode.TURBO)
        assertEquals(AetherScanMode.TURBO, networkManager.scanMode.value)

        val prefs = context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE)
        assertEquals(AetherScanMode.TURBO.name, prefs.getString("aether_scan_mode", null))

        networkManager.setScanMode(AetherScanMode.BALANCED)
        assertEquals(AetherScanMode.BALANCED, networkManager.scanMode.value)
    }

    @Test
    fun `test 10 API route fallback to provider tunnel when internal VPN is on`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.aetherBridge.testSimulationMode = true

        // Provider tunnel is connected, but API tunnel is off
        networkManager.setApiTunnelEnabled(false)
        networkManager.setInternalVpnEnabled(true)
        delay(250)

        // API route must gracefully fall back to active Provider Tunnel (1819) rather than breaking
        val apiClient = networkManager.getOkHttpClient(NetworkRouteType.API)
        assertNotNull("API client should have fallback proxy", apiClient.proxy)
        val socketAddress = apiClient.proxy?.address() as? InetSocketAddress
        assertEquals(1819, socketAddress?.port)
    }

    @Test
    fun `test 11 Aether v2_5_0 version and commit verification in diagnostics`() {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        val diag = networkManager.diagnosticInfo.value

        assertEquals("2.5.0", diag.aetherVersion)
        assertTrue("Commit must contain 88393a6", diag.aetherCommit.contains("88393a6"))
    }

    @Test
    fun `test 12 advanced mode persistence and preset application`() {
        val networkManager = AniCoreNetworkManager.getInstance(context)

        // 1. Initial configuration must be Default Preset (Safe defaults)
        val initialConfig = networkManager.aetherAdvancedConfig.value
        assertFalse(initialConfig.isAdvancedModeEnabled)
        assertEquals(AetherProtocol.WIREGUARD, initialConfig.protocol)
        assertEquals(AetherPreset.DEFAULT, initialConfig.preset)
        assertEquals(5, initialConfig.wireGuard.keepaliveSecs)
        assertEquals(2097152, initialConfig.performance.tcpRxBuffer)

        // 2. Apply Performance Preset
        val perfPreset = AetherAdvancedConfig.performancePreset()
        val updateErr = networkManager.updateAetherAdvancedConfig(perfPreset)
        assertNull("Performance preset must validate cleanly", updateErr)

        val updated = networkManager.aetherAdvancedConfig.value
        assertTrue(updated.isAdvancedModeEnabled)
        assertEquals(AetherPreset.PERFORMANCE, updated.preset)
        assertEquals(AetherScanMode.TURBO, updated.scanMode)
        assertEquals(4194304, updated.performance.tcpRxBuffer)
        assertEquals(3, updated.wireGuard.keepaliveSecs)

        // 3. Verify persistence across fresh instances
        AniCoreNetworkManager.resetForTesting()
        val freshManager = AniCoreNetworkManager.getInstance(context)
        val persisted = freshManager.aetherAdvancedConfig.value
        assertTrue("Advanced mode state must persist", persisted.isAdvancedModeEnabled)
        assertEquals(AetherPreset.PERFORMANCE, persisted.preset)
        assertEquals(AetherScanMode.TURBO, persisted.scanMode)
        assertEquals(4194304, persisted.performance.tcpRxBuffer)

        // 4. Reset to safe defaults
        freshManager.resetAdvancedConfigToDefaults()
        val resetConfig = freshManager.aetherAdvancedConfig.value
        assertFalse(resetConfig.isAdvancedModeEnabled)
        assertEquals(AetherProtocol.WIREGUARD, resetConfig.protocol)
        assertEquals(AetherPreset.DEFAULT, resetConfig.preset)
        assertEquals(2097152, resetConfig.performance.tcpRxBuffer)
    }

    @Test
    fun `test 13 advanced config validation prevents invalid parameters`() {
        val networkManager = AniCoreNetworkManager.getInstance(context)

        // Invalid keepalive (< 1)
        val invalidWg = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            wireGuard = WireGuardSettings(keepaliveSecs = 0)
        )
        val err1 = networkManager.updateAetherAdvancedConfig(invalidWg)
        assertNotNull("Invalid keepalive must be rejected", err1)

        // Invalid peer address format
        val invalidPeer = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            wireGuard = WireGuardSettings(peerOverride = "invalid_endpoint_no_port")
        )
        val err2 = networkManager.updateAetherAdvancedConfig(invalidPeer)
        assertNotNull("Invalid peer format must be rejected", err2)

        // Invalid TCP buffer size (< 64KB)
        val invalidBuf = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            performance = PerformanceSettings(tcpRxBuffer = 1024)
        )
        val err3 = networkManager.updateAetherAdvancedConfig(invalidBuf)
        assertNotNull("Invalid buffer must be rejected", err3)
    }

    @Test
    fun `test 14 aether config mapper translates typed parameters to CLI args and env`() {
        val configFile = java.io.File(context.filesDir, "aether.toml")
        val psiphonDir = java.io.File(context.filesDir, "aether-psiphon")
        val psiphonBin = java.io.File(context.filesDir, "libpsiphon.so")

        // Test MASQUE HTTP/2 with fragmentation mapping
        val masqueConfig = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.MASQUE,
            ipMode = AetherIpMode.DUAL,
            noizeProfile = AetherNoizeProfile.GFW,
            masque = MasqueSettings(
                useHttp2 = true,
                h2Fragmentation = true,
                h2FragmentSize = "16-32",
                h2FragmentDelayMs = "2-10",
                customDns = "1.1.1.1,1.0.0.1"
            ),
            performance = PerformanceSettings(
                perfProfile = AetherPerfProfile.HIGH,
                tcpRxBuffer = 4194304
            )
        )

        val mapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "/data/app/libaether.so",
            configFile = configFile,
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = true,
            psiphonBinary = psiphonBin,
            psiphonDir = psiphonDir,
            config = masqueConfig,
            basicScanMode = AetherScanMode.BALANCED
        )

        // Verify CLI args
        assertTrue("Must include --masque", mapped.commandArgs.contains("--masque"))
        assertTrue("Must include --dual", mapped.commandArgs.contains("--dual"))
        assertTrue("Must include --http2", mapped.commandArgs.contains("--http2"))
        assertTrue("Must include --fragment", mapped.commandArgs.contains("--fragment"))
        assertTrue("Must include --fragment-size", mapped.commandArgs.contains("--fragment-size"))
        assertTrue("Must include --noize", mapped.commandArgs.contains("--noize"))
        assertTrue("Must include gfw", mapped.commandArgs.contains("gfw"))
        assertTrue("Must include --dns", mapped.commandArgs.contains("--dns"))
        assertTrue("Must include 1.1.1.1,1.0.0.1", mapped.commandArgs.contains("1.1.1.1,1.0.0.1"))
        assertTrue("Must include --psiphon", mapped.commandArgs.contains("--psiphon"))

        // Verify Environment Variables
        assertEquals("4194304", mapped.environmentVars["AETHER_NETSTACK_TCP_RX"])
        assertEquals("1", mapped.environmentVars["AETHER_ROUTE_SNIFF"])
    }

    @Test
    fun `test 15 verify official Aether donation addresses match repository and AniCore developer addresses are restored`() {
        val aether = com.example.ui.screens.settings.DonationCatalog.aetherProject
        val map = aether.addresses.associate { it.symbol to it.address }
        assertEquals("TRxVSHcoADZnBfztFmFb2TQopusAwWYEVR", map["TRX"])
        assertEquals("bc1qnjnvzsa5avgj7n0uy383cv5zdxfjnvvp257egm", map["BTC"])
        assertEquals("UQAH75bXaaRUhZMwiF0ZujOXFDDmvLSPASKoOsWF0HNasiaM", map["TON"])

        val aniCoreDev = com.example.ui.screens.settings.DonationCatalog.aniCoreDeveloper
        val devMap = aniCoreDev.addresses.associate { it.symbol to it.address }
        assertEquals(4, aniCoreDev.addresses.size)
        assertEquals("TFazdGbmCtR16EuN3AWNB1FzhbMLkM6JSA", devMap["TRX"])
        assertEquals("bc1q64m6s0ck83sheuvvsd3xv3hk343junldt603jc", devMap["BTC"])
        assertEquals("UQAwTrlPlyTTWJN6-bFAi-KbnXqmasSk0hxad-5AbcEaMSSn", devMap["TON"])
        assertEquals(
            "44whEmCPppfUA2sHhiz9FmhvFzy8R5kyUM5hnm89qHpfHr3XCGSMJyCPCnveZLuuoyQPhW9GZYr62aREUch4hpqsFwPpiyr",
            devMap["XMR"]
        )
        assertNull("AniCore developer temporary updating notice must be cleared", aniCoreDev.statusNotice)
    }

    @Test
    fun `test 16 verifyProxyRoute returns false when no SOCKS5 server is listening`() = runBlocking {
        val bridge = AetherNativeBridge(context)
        val isListening = bridge.verifyProxyRoute("127.0.0.1", 19876)
        assertFalse("verifyProxyRoute must return false when no SOCKS5 listener is active", isListening)
    }

    @Test
    fun `test 17 connecting tunnel populates Aether core logs and manager logs in real time`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.clearLogs()
        networkManager.aetherBridge.testSimulationMode = true
        networkManager.aetherBridge.simulateFailure = false

        networkManager.setInternalVpnEnabled(true)
        delay(250)

        assertEquals(VpnState.CONNECTED, networkManager.vpnState.value)
        assertEquals(RouteState.ROUTE_ACTIVE, networkManager.providerRouteState.value)
        assertTrue("Aether core logs must not be empty after connecting", networkManager.aetherCoreLogs.value.isNotEmpty())
        assertTrue(
            "Aether core logs must include v2.5.0 startup banner",
            networkManager.aetherCoreLogs.value.any { it.message.contains("Aether v2.5.0") }
        )
        assertTrue(
            "Aether core logs must include SOCKS5 readiness log",
            networkManager.aetherCoreLogs.value.any { it.message.contains("socks5 server listening on 127.0.0.1:1819") }
        )
        assertTrue("Manager logs must not be empty", networkManager.logs.value.isNotEmpty())
    }

    @Test
    fun `test 18 startup failure logs error to core logs and keeps routes direct`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.clearLogs()
        networkManager.aetherBridge.testSimulationMode = false
        networkManager.aetherBridge.simulateFailure = true

        networkManager.setInternalVpnEnabled(true)
        delay(150)

        assertEquals(VpnState.ERROR, networkManager.vpnState.value)
        assertEquals(TunnelStatus.ERROR, networkManager.providerTunnelStatus.value)
        assertEquals(RouteState.ROUTE_ERROR, networkManager.providerRouteState.value)
        assertTrue(
            "Core logs must contain the startup error entry",
            networkManager.aetherCoreLogs.value.any { it.isError }
        )
        assertNull(
            "Provider client must not route to dead proxy when VPN is in ERROR state",
            networkManager.getOkHttpClient(TrafficPurpose.PROVIDER).proxy
        )
    }

    @Test
    fun `test 19 unexpected core termination after connect transitions state to ERROR and reverts routes`() = runBlocking {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.clearLogs()
        networkManager.aetherBridge.testSimulationMode = true
        networkManager.aetherBridge.simulateFailure = false
        networkManager.aetherBridge.simulatedExitAfterConnectMs = 150L

        networkManager.setInternalVpnEnabled(true)
        delay(80)
        assertEquals(VpnState.CONNECTED, networkManager.vpnState.value)

        // Wait for simulated unexpected process exit
        delay(220)
        assertEquals(VpnState.ERROR, networkManager.vpnState.value)
        assertEquals(TunnelStatus.ERROR, networkManager.providerTunnelStatus.value)
        assertNull(
            "Traffic must revert to direct client when Aether core terminates unexpectedly",
            networkManager.getOkHttpClient(TrafficPurpose.PROVIDER).proxy
        )
        assertTrue(
            "Core logs must record unexpected process exit",
            networkManager.aetherCoreLogs.value.any { it.isError && it.message.contains("exited unexpectedly") }
        )
    }

    @Test
    fun `test 20 Aether v2_4_0 mapper omits removed --no-fragment flag when h2Fragmentation is disabled`() {
        val configFile = java.io.File(context.filesDir, "aether.toml")
        val psiphonDir = java.io.File(context.filesDir, "aether-psiphon")

        val masqueNoFragConfig = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.MASQUE,
            masque = MasqueSettings(
                useHttp2 = true,
                h2Fragmentation = false
            )
        )

        val mapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "/data/app/libaether.so",
            configFile = configFile,
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = psiphonDir,
            config = masqueNoFragConfig,
            basicScanMode = AetherScanMode.BALANCED
        )

        assertFalse("Must NOT pass removed --no-fragment flag in v2.4.0", mapped.commandArgs.contains("--no-fragment"))
        assertFalse("Must NOT pass --fragment when disabled", mapped.commandArgs.contains("--fragment"))
        assertEquals("0", mapped.environmentVars["AETHER_MASQUE_H2_FRAGMENT"])
    }

    @Test
    fun `test 21 AetherNativeBridge discovers packaged v2_4_0 libaether and libpsiphon binaries`() {
        val bridge = AetherNativeBridge(context)
        val aetherBin = bridge.getAetherBinary()
        val psiphonBin = bridge.getPsiphonBinary()

        assertNotNull("libaether.so must be discovered", aetherBin)
        assertTrue("libaether.so must exist and be non-empty", aetherBin!!.exists() && aetherBin.length() > 1_000_000L)
        assertNotNull("libpsiphon.so must be discovered", psiphonBin)
        assertTrue("libpsiphon.so must exist and be non-empty", psiphonBin!!.exists() && psiphonBin.length() > 1_000_000L)
    }

    @Test
    fun `test 22 verified ironclad scan modes and explicit noize off mapping`() {
        val configFile = java.io.File(context.filesDir, "aether.toml")
        val psiphonDir = java.io.File(context.filesDir, "aether-psiphon")

        val verifiedConfig = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.MASQUE,
            scanMode = AetherScanMode.VERIFIED,
            noizeProfile = AetherNoizeProfile.OFF,
            masque = MasqueSettings(
                useHttp2 = false,
                peerOverride = "162.159.198.1:443",
                masqueSni = "cdn.example.com"
            )
        )

        val mapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "/data/app/libaether.so",
            configFile = configFile,
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = psiphonDir,
            config = verifiedConfig,
            basicScanMode = AetherScanMode.IRONCLAD
        )

        assertTrue(mapped.commandArgs.contains("--verified"))
        val noizeIdx = mapped.commandArgs.indexOf("--noize")
        assertTrue("Must explicitly emit --noize even when OFF", noizeIdx >= 0)
        assertEquals("off", mapped.commandArgs[noizeIdx + 1])
        assertTrue(mapped.commandArgs.contains("--peer"))
        assertTrue(mapped.commandArgs.contains("162.159.198.1:443"))
        assertTrue(mapped.commandArgs.contains("--masque-sni"))
        assertTrue(mapped.commandArgs.contains("cdn.example.com"))
    }

    @Test
    fun `test 23 gool classic vs MASQUE-carried mapping and MIM mapping`() {
        val configFile = java.io.File(context.filesDir, "aether.toml")
        val psiphonDir = java.io.File(context.filesDir, "aether-psiphon")

        // 1. Default gool (WireGuard inside MASQUE) must NOT emit --wiw-outer
        val defaultGool = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.GOOL,
            gool = GoolSettings(
                classicMode = false,
                outerPeer = "162.159.198.1:443",
                innerPeer = "188.114.96.1:2408"
            )
        )
        val mappedDefaultGool = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = configFile,
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = psiphonDir,
            config = defaultGool,
            basicScanMode = AetherScanMode.BALANCED
        )
        assertFalse("Non-classic gool must NOT emit --wiw-outer", mappedDefaultGool.commandArgs.contains("--wiw-outer"))
        assertFalse("Non-classic gool must NOT emit --gool-classic", mappedDefaultGool.commandArgs.contains("--gool-classic"))
        assertTrue(mappedDefaultGool.commandArgs.contains("--gool-peer"))
        assertTrue(mappedDefaultGool.commandArgs.contains("--peer"))

        // 2. Classic gool (WireGuard in WireGuard) must emit --gool-classic, --wiw-outer, --wiw-inner
        val classicGool = defaultGool.copy(gool = defaultGool.gool.copy(classicMode = true))
        val mappedClassicGool = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = configFile,
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = psiphonDir,
            config = classicGool,
            basicScanMode = AetherScanMode.BALANCED
        )
        assertTrue(mappedClassicGool.commandArgs.contains("--gool-classic"))
        assertTrue(mappedClassicGool.commandArgs.contains("--wiw-outer"))
        assertTrue(mappedClassicGool.commandArgs.contains("--wiw-inner"))

        // 3. MIM must map --mim-outer, --mim-inner, carrier flags & SNI
        val mimConfig = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.MIM,
            masque = MasqueSettings(useHttp2 = true, h2Fragmentation = true, masqueSni = "edge.example.org"),
            mim = MimSettings(outerPeer = "162.159.198.1:443", innerPeer = "162.159.197.2:443")
        )
        val mappedMim = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = configFile,
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = psiphonDir,
            config = mimConfig,
            basicScanMode = AetherScanMode.BALANCED
        )
        assertTrue(mappedMim.commandArgs.contains("--mim"))
        assertTrue(mappedMim.commandArgs.contains("--mim-outer"))
        assertTrue(mappedMim.commandArgs.contains("--mim-inner"))
        assertTrue(mappedMim.commandArgs.contains("--http2"))
        assertTrue(mappedMim.commandArgs.contains("--fragment"))
        assertTrue(mappedMim.commandArgs.contains("--masque-sni"))
    }

    @Test
    fun `test 24 TX buffer default 524288, MIM persistence, and strengthened validation`() {
        val defaultCfg = AetherAdvancedConfig.defaultPreset()
        assertEquals(524288, defaultCfg.performance.tcpTxBuffer)
        assertEquals(524288, AdvancedAetherConfig().tcpTxBuffer)

        // Valid bracketed IPv6 peer must pass
        assertNull(
            defaultCfg.copy(wireGuard = WireGuardSettings(peerOverride = "[2606:4700:d0::a29f:c001]:2408")).validate()
        )

        // Identical gool/mim hops must fail
        assertNotNull(
            defaultCfg.copy(
                protocol = AetherProtocol.MIM,
                mim = MimSettings(outerPeer = "162.159.198.1:443", innerPeer = "162.159.198.1:443")
            ).validate()
        )

        // Invalid fragment range ("32-16") when HTTP/2 fragmentation enabled must fail
        assertNotNull(
            defaultCfg.copy(
                masque = MasqueSettings(useHttp2 = true, h2Fragmentation = true, h2FragmentSize = "32-16")
            ).validate()
        )

        // Invalid half-close or cooldown must fail
        assertNotNull(defaultCfg.copy(networkProxy = NetworkProxySettings(halfCloseSecs = 2)).validate())
        assertNotNull(defaultCfg.copy(wireGuard = WireGuardSettings(endpointCooldownSecs = 5)).validate())

        // Invalid Psiphon region must fail
        assertNotNull(defaultCfg.copy(psiphonRegion = "USA").validate())

        // MIM and MASQUE SNI persist cleanly across manager reload
        val manager = AniCoreNetworkManager.getInstance(context)
        val customMim = defaultCfg.copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.MIM,
            masque = MasqueSettings(masqueSni = "cf.example.net", peerOverride = "162.159.198.2:443"),
            mim = MimSettings(outerPeer = "162.159.198.1:443", innerPeer = "162.159.197.2:443")
        )
        assertNull(manager.updateAetherAdvancedConfig(customMim))

        AniCoreNetworkManager.resetForTesting()
        val reloaded = AniCoreNetworkManager.getInstance(context).aetherAdvancedConfig.value
        assertEquals(AetherProtocol.MIM, reloaded.protocol)
        assertEquals("cf.example.net", reloaded.masque.masqueSni)
        assertEquals("162.159.198.2:443", reloaded.masque.peerOverride)
        assertEquals("162.159.198.1:443", reloaded.mim.outerPeer)
        assertEquals("162.159.197.2:443", reloaded.mim.innerPeer)
    }

    @Test
    fun `test 25 v2_5_0 migration maps legacy warp to WireGuard and legacy quicV2Opener to AetherOpener`() {
        val prefs = context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("adv_transport", "warp")
            .putBoolean("adv_masque_quic_v2", false)
            .putBoolean("adv_enabled", true)
            .putString("adv_masque_sni", "www.cloudflare.com")
            .putString("adv_wg_peer", "162.159.192.1:2408")
            .commit()

        AniCoreNetworkManager.resetForTesting()
        val cfg = AniCoreNetworkManager.getInstance(context).aetherAdvancedConfig.value

        assertEquals(AetherProtocol.WIREGUARD, cfg.protocol)
        assertEquals(AetherOpener.OFF, cfg.masque.opener)
        assertEquals("www.cloudflare.com", cfg.masque.masqueSni)
        assertEquals("162.159.192.1:2408", cfg.wireGuard.peerOverride)
        assertEquals("auto", cfg.gool.nat64)
        assertEquals("", cfg.masque.handshakeVia)

        // Schema version updated and normalized values written back
        assertEquals(2, prefs.getInt("adv_config_schema_version", 0))
        assertEquals("WIREGUARD", prefs.getString("adv_transport", null))
        assertEquals("off", prefs.getString("adv_masque_opener", null))
    }

    @Test
    fun `test 26 v2_5_0 legacy quicV2Opener true migrates to AUTO without losing existing identity file`() {
        val identityFile = java.io.File(context.filesDir, "aether.toml")
        val sentinelContent = "private_key = \"PRESERVE_ME\"\n"
        identityFile.writeText(sentinelContent)

        val prefs = context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("adv_transport", "MASQUE")
            .putBoolean("adv_masque_quic_v2", true)
            .commit()

        AniCoreNetworkManager.resetForTesting()
        val manager = AniCoreNetworkManager.getInstance(context)
        assertEquals(AetherProtocol.MASQUE, manager.aetherAdvancedConfig.value.protocol)
        assertEquals(AetherOpener.AUTO, manager.aetherAdvancedConfig.value.masque.opener)

        manager.resetAdvancedConfigToDefaults()
        assertTrue("Identity file must survive config reset", identityFile.exists())
        assertEquals(sentinelContent, identityFile.readText())
        identityFile.delete()
    }

    @Test
    fun `test 27 v2_5_0 opener mapping applies only to HTTP3 and omits removed flags`() {
        val configFile = java.io.File(context.filesDir, "aether.toml")
        val psiphonDir = java.io.File(context.filesDir, "aether-psiphon")

        for (opener in AetherOpener.entries) {
            val h3Cfg = AetherAdvancedConfig.defaultPreset().copy(
                isAdvancedModeEnabled = true,
                protocol = AetherProtocol.MASQUE,
                masque = MasqueSettings(useHttp2 = false, opener = opener)
            )
            val mapped = AetherConfigMapper.mapToExecution(
                aetherBinaryPath = "libaether.so",
                configFile = configFile,
                providerPort = 1819,
                apiPort = 1821,
                enableApiTunnel = false,
                psiphonBinary = null,
                psiphonDir = psiphonDir,
                config = h3Cfg,
                basicScanMode = AetherScanMode.BALANCED
            )
            val idx = mapped.commandArgs.indexOf("--opener")
            assertTrue("--opener must be emitted for HTTP/3", idx >= 0)
            assertEquals(opener.id, mapped.commandArgs[idx + 1])
            assertEquals(opener.id, mapped.environmentVars["AETHER_OPENER"])
            assertFalse("Must not emit --no-quic-v2 when using --opener", mapped.commandArgs.contains("--no-quic-v2"))
            assertFalse("Must never emit --no-fragment", mapped.commandArgs.contains("--no-fragment"))
            assertFalse("Must never emit --api-fragment", mapped.commandArgs.contains("--api-fragment"))
            assertFalse("Must never emit --enroll-address", mapped.commandArgs.contains("--enroll-address"))
            assertNull("Must never set AETHER_ENROLL_ADDRESS", mapped.environmentVars["AETHER_ENROLL_ADDRESS"])
        }

        // HTTP/2 must NOT emit --opener or --handshake-via
        val h2Cfg = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.MASQUE,
            masque = MasqueSettings(useHttp2 = true, opener = AetherOpener.STUN, handshakeVia = "DE")
        )
        val mappedH2 = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = configFile,
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = psiphonDir,
            config = h2Cfg,
            basicScanMode = AetherScanMode.BALANCED
        )
        assertFalse("HTTP/2 must not emit --opener", mappedH2.commandArgs.contains("--opener"))
        assertFalse("HTTP/2 must not emit --handshake-via", mappedH2.commandArgs.contains("--handshake-via"))
    }

    @Test
    fun `test 28 v2_5_0 masque-sni supports auto single and comma-separated lists and rejects invalid inputs`() {
        val base = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.MASQUE
        )
        assertNull(base.copy(masque = MasqueSettings(masqueSni = "")).validate())
        assertNull(base.copy(masque = MasqueSettings(masqueSni = "auto")).validate())
        assertNull(base.copy(masque = MasqueSettings(masqueSni = "www.cloudflare.com")).validate())
        assertNull(base.copy(masque = MasqueSettings(masqueSni = "www.cloudflare.com, cdnjs.cloudflare.com")).validate())

        assertNotNull("auto mixed with hostname must fail", base.copy(masque = MasqueSettings(masqueSni = "auto,www.cloudflare.com")).validate())
        assertNotNull("IP literal must fail", base.copy(masque = MasqueSettings(masqueSni = "1.1.1.1")).validate())
        assertNotNull("Empty list item must fail", base.copy(masque = MasqueSettings(masqueSni = "www.cloudflare.com,")).validate())

        val mapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = java.io.File(context.filesDir, "aether.toml"),
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = java.io.File(context.filesDir, "aether-psiphon"),
            config = base.copy(masque = MasqueSettings(masqueSni = " www.cloudflare.com , cdnjs.cloudflare.com , www.cloudflare.com ")),
            basicScanMode = AetherScanMode.BALANCED
        )
        val idx = mapped.commandArgs.indexOf("--masque-sni")
        assertTrue(idx >= 0)
        assertEquals("www.cloudflare.com,cdnjs.cloudflare.com", mapped.commandArgs[idx + 1])
    }

    @Test
    fun `test 29 v2_5_0 gool nat64 validation and conditional mapping`() {
        val goolBase = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.GOOL
        )
        assertNull(goolBase.copy(gool = GoolSettings(nat64 = "auto")).validate())
        assertNull(goolBase.copy(gool = GoolSettings(nat64 = "off")).validate())
        assertNull(goolBase.copy(gool = GoolSettings(nat64 = "NL,GB,FI,US")).validate())
        assertNull(goolBase.copy(gool = GoolSettings(nat64 = "2a00:1098:2b::1:0:0/96")).validate())
        assertNull(goolBase.copy(gool = GoolSettings(nat64 = "NL,2a00:1098:2b::1:0:0/96")).validate())

        // UK is not accepted by upstream nat64.rs — must use GB
        assertNotNull("UK must be rejected in favor of GB", goolBase.copy(gool = GoolSettings(nat64 = "UK")).validate())
        assertNotNull("Non-/96 prefix must be rejected", goolBase.copy(gool = GoolSettings(nat64 = "2a00:1098:2b::/64")).validate())

        // Non-classic gool emits --nat64
        val mappedGool = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = java.io.File(context.filesDir, "aether.toml"),
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = java.io.File(context.filesDir, "aether-psiphon"),
            config = goolBase.copy(gool = GoolSettings(classicMode = false, nat64 = "gb, fi")),
            basicScanMode = AetherScanMode.BALANCED
        )
        val natIdx = mappedGool.commandArgs.indexOf("--nat64")
        assertTrue(natIdx >= 0)
        assertEquals("GB,FI", mappedGool.commandArgs[natIdx + 1])

        // Classic gool must NOT emit --nat64
        val mappedClassic = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = java.io.File(context.filesDir, "aether.toml"),
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = null,
            psiphonDir = java.io.File(context.filesDir, "aether-psiphon"),
            config = goolBase.copy(gool = GoolSettings(classicMode = true, nat64 = "GB")),
            basicScanMode = AetherScanMode.BALANCED
        )
        assertFalse("Classic gool must not emit --nat64", mappedClassic.commandArgs.contains("--nat64"))
    }

    @Test
    fun `test 30 v2_5_0 handshake-via restrictions psiphon-bin native-lib-dir and credential redaction`() {
        val base = AetherAdvancedConfig.defaultPreset().copy(
            isAdvancedModeEnabled = true,
            protocol = AetherProtocol.MASQUE,
            ipMode = AetherIpMode.V4,
            masque = MasqueSettings(useHttp2 = false, handshakeVia = "DE")
        )
        assertNull(base.validate())
        assertNotNull("Must reject handshake-via on WireGuard", base.copy(protocol = AetherProtocol.WIREGUARD).validate())
        assertNotNull("Must reject handshake-via on HTTP/2", base.copy(masque = MasqueSettings(useHttp2 = true, handshakeVia = "DE")).validate())
        assertNotNull("Must reject handshake-via on IPv6-only", base.copy(ipMode = AetherIpMode.V6).validate())
        assertNotNull("Must reject handshake-via on classic gool", base.copy(protocol = AetherProtocol.GOOL, gool = GoolSettings(classicMode = true)).validate())
        assertNotNull("Must reject invalid handshake-via value", base.copy(masque = MasqueSettings(handshakeVia = "invalid")).validate())
        assertNull("Must accept socks5:// URL with credentials", base.copy(masque = MasqueSettings(handshakeVia = "socks5://user:pass@127.0.0.1:1080")).validate())

        val psiphonBin = java.io.File(context.filesDir, "libpsiphon.so")
        val nativeDir = java.io.File(context.filesDir, "lib/arm64")
        val mapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = java.io.File(context.filesDir, "aether.toml"),
            providerPort = 1819,
            apiPort = 1821,
            enableApiTunnel = false,
            psiphonBinary = psiphonBin,
            psiphonDir = java.io.File(context.filesDir, "aether-psiphon"),
            config = base,
            basicScanMode = AetherScanMode.BALANCED,
            nativeLibDir = nativeDir
        )
        assertTrue(mapped.commandArgs.contains("--handshake-via"))
        assertTrue(mapped.commandArgs.contains("DE"))
        assertTrue("Region handshake-via must pass --psiphon-bin even when API tunnel is off", mapped.commandArgs.contains("--psiphon-bin"))
        assertFalse("Must not enable --psiphon API tunnel when only handshake-via is set", mapped.commandArgs.contains("--psiphon"))
        assertTrue(mapped.commandArgs.contains("--native-lib-dir"))
        assertEquals(nativeDir.absolutePath, mapped.environmentVars["AETHER_NATIVE_LIB_DIR"])

        // Credential redaction check
        val bridge = AetherNativeBridge(context)
        val redacted = bridge.redactCommandArgs(
            listOf("libaether.so", "--handshake-via", "socks5://alice:s3cr3t@127.0.0.1:1080", "--access-secret", "tok123")
        )
        assertEquals("socks5://***@127.0.0.1:1080", redacted[2])
        assertEquals("***REDACTED***", redacted[4])
    }

    @Test
    fun `test 31 packaged arm64-v8a and x86_64 v2_5_0 binaries exist and are ELF PIE`() {
        val abis = listOf("arm64-v8a", "x86_64")
        for (abi in abis) {
            val baseDir = listOf(java.io.File("src/main/jniLibs/$abi"), java.io.File("app/src/main/jniLibs/$abi"))
                .firstOrNull { it.exists() }
            assertNotNull("jniLibs directory missing for ABI $abi", baseDir)
            for (name in listOf("libaether.so", "libpsiphon.so")) {
                val bin = java.io.File(baseDir!!, name)
                assertTrue("$abi/$name must exist and be > 10MB", bin.exists() && bin.length() > 10_000_000L)
                bin.inputStream().use { ins ->
                    val hdr = ByteArray(18)
                    val read = ins.read(hdr)
                    assertEquals(18, read)
                    assertEquals(0x7f.toByte(), hdr[0])
                    assertEquals('E'.code.toByte(), hdr[1])
                    assertEquals('L'.code.toByte(), hdr[2])
                    assertEquals('F'.code.toByte(), hdr[3])
                    // e_type == 3 (ET_DYN / PIE) in little-endian at offset 16..17
                    val eType = (hdr[16].toInt() and 0xFF) or ((hdr[17].toInt() and 0xFF) shl 8)
                    assertEquals("$abi/$name must be PIE (ET_DYN=3) for modern Android compatibility", 3, eType)
                }
            }
        }
    }
}
