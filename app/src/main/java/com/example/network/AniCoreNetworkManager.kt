package com.example.network

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.example.data.anicli.MiruroGeckoManager
import com.example.data.anicli.MiruroScopedCookieJar
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class AniCoreNetworkManager private constructor(private val context: Context) {

    companion object {
        private const val TAG = "AniCoreNetworkManager"
        private const val PREFS_NAME = "anicore_network"
        private const val KEY_INTERNAL_VPN_ENABLED = "internal_vpn_enabled"
        private const val KEY_API_TUNNEL_ENABLED = "api_tunnel_enabled"
        private const val KEY_SCAN_MODE = "aether_scan_mode"
        const val KEY_SHOW_VPN_QUICK_ACCESS = "show_vpn_quick_access"

        // Advanced configuration keys
        private const val KEY_ADV_CONFIG_SCHEMA_VERSION = "adv_config_schema_version"
        private const val CURRENT_ADV_CONFIG_SCHEMA_VERSION = 2
        private const val KEY_ADV_ENABLED = "adv_enabled"
        private const val KEY_ADV_PRESET = "adv_preset"
        private const val KEY_ADV_TRANSPORT = "adv_transport"
        private const val KEY_ADV_IP_MODE = "adv_ip_mode"
        private const val KEY_ADV_SCAN_MODE = "adv_scan_mode"
        private const val KEY_ADV_NOIZE = "adv_noize"
        private const val KEY_ADV_QUICK_RECONNECT = "adv_quick_reconnect"
        private const val KEY_ADV_LOG_LEVEL = "adv_log_level"

        // WireGuard sub-keys
        private const val KEY_ADV_KEEPALIVE = "adv_keepalive"
        private const val KEY_ADV_WG_NO_PROFILE_RETRY = "adv_wg_no_profile_retry"
        private const val KEY_ADV_WG_DATA_CHECK = "adv_wg_data_check"
        private const val KEY_ADV_WG_VALIDATE_SECS = "adv_wg_validate_secs"
        private const val KEY_ADV_WG_RECONNECT_SECS = "adv_wg_reconnect_secs"
        private const val KEY_ADV_WG_ENDPOINT_COOLDOWN = "adv_wg_endpoint_cooldown"
        private const val KEY_ADV_WG_PEER = "adv_wg_peer"

        // MASQUE sub-keys
        private const val KEY_ADV_MASQUE_USE_H2 = "adv_masque_use_h2"
        private const val KEY_ADV_MASQUE_QUIC_V2 = "adv_masque_quic_v2" // Legacy v2.4.0 key (migrated to opener)
        private const val KEY_ADV_MASQUE_OPENER = "adv_masque_opener"
        private const val KEY_ADV_MASQUE_HANDSHAKE_VIA = "adv_masque_handshake_via"
        private const val KEY_ADV_MASQUE_DATA_CHECK = "adv_masque_data_check"
        private const val KEY_ADV_MASQUE_VALIDATE_SECS = "adv_masque_validate_secs"
        private const val KEY_ADV_MASQUE_STARTUP_SECS = "adv_masque_startup_secs"
        private const val KEY_ADV_MASQUE_RECONNECT_SECS = "adv_masque_reconnect_secs"
        private const val KEY_ADV_MASQUE_H2_FRAGMENT = "adv_masque_h2_fragment"
        private const val KEY_ADV_MASQUE_H2_FRAG_SIZE = "adv_masque_h2_frag_size"
        private const val KEY_ADV_MASQUE_H2_FRAG_DELAY = "adv_masque_h2_frag_delay"
        private const val KEY_ADV_MASQUE_H2_PEER = "adv_masque_h2_peer"
        private const val KEY_ADV_MASQUE_PEER = "adv_masque_peer"
        private const val KEY_ADV_MASQUE_SNI = "adv_masque_sni"
        private const val KEY_ADV_MASQUE_DNS = "adv_masque_dns"

        // gool sub-keys
        private const val KEY_ADV_GOOL_CLASSIC = "adv_gool_classic"
        private const val KEY_ADV_GOOL_NAT64 = "adv_gool_nat64"
        private const val KEY_ADV_GOOL_INNER = "adv_gool_inner"
        private const val KEY_ADV_GOOL_OUTER = "adv_gool_outer"

        // MIM sub-keys
        private const val KEY_ADV_MIM_OUTER = "adv_mim_outer"
        private const val KEY_ADV_MIM_INNER = "adv_mim_inner"

        // Network / Proxy sub-keys
        private const val KEY_ADV_NET_ROUTE_SNIFF = "adv_net_route_sniff"
        private const val KEY_ADV_NET_SNIFF_MS = "adv_net_sniff_ms"
        private const val KEY_ADV_NET_TCP_CONNECT = "adv_net_tcp_connect"
        private const val KEY_ADV_NET_HALF_CLOSE = "adv_net_half_close"

        // Performance sub-keys
        private const val KEY_ADV_PERF_PROFILE = "adv_perf_profile"
        private const val KEY_ADV_RX_BUF = "adv_rx_buf"
        private const val KEY_ADV_TX_BUF = "adv_tx_buf"
        private const val KEY_ADV_MAX_CLIENTS = "adv_max_clients"
        private const val KEY_ADV_TCP_KEEPALIVE = "adv_tcp_keepalive"

        // Psiphon API layer sub-keys
        private const val KEY_ADV_PSIPHON_MODE = "adv_psiphon_mode"
        private const val KEY_ADV_PSIPHON_REGION = "adv_psiphon_region"
        private const val KEY_ADV_PSIPHON_CDN_SETS = "adv_psiphon_cdn_sets"

        @Volatile
        private var INSTANCE: AniCoreNetworkManager? = null

        fun getInstance(context: Context): AniCoreNetworkManager {
            val appContext = context.applicationContext ?: context
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AniCoreNetworkManager(appContext).also { INSTANCE = it }
            }
        }

        fun resetForTesting() {
            synchronized(this) {
                INSTANCE?.aetherBridge?.stopTunnel()
                INSTANCE = null
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val aetherBridge = AetherNativeBridge(context)

    // Base direct OkHttpClient (isolated connection pool & dispatcher strictly for direct traffic).
    // Uses a strictly Miruro-scoped CookieJar (only https://miruro.cx and https://*.miruro.cx).
    private val directClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(MiruroScopedCookieJar())
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 12
            }
        )
        .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .addInterceptor(createRouteLoggingInterceptor(TrafficPurpose.PROVIDER, "DIRECT", "direct", null))
        .build()

    // Dedicated independent route clients & isolated ConnectionPools (never shared with directClient)
    private val lifecycleMutex = Mutex()
    private val activeSessionEpoch = AtomicLong(0L)

    @Volatile
    private var providerConnectionPool: ConnectionPool? = null
    @Volatile
    private var streamConnectionPool: ConnectionPool? = null
    @Volatile
    private var apiConnectionPool: ConnectionPool? = null

    @Volatile
    private var providerTunneledClient: OkHttpClient? = null
    @Volatile
    private var streamTunneledClient: OkHttpClient? = null
    @Volatile
    private var apiTunneledClient: OkHttpClient? = null

    // Readiness & probe diagnostics
    private val _readinessStage = MutableStateFlow(ProxyReadinessStage.IDLE)
    val readinessStage: StateFlow<ProxyReadinessStage> = _readinessStage.asStateFlow()

    private val _lastProxyProbeResult = MutableStateFlow<ProxyProbeResult?>(null)
    val lastProxyProbeResult: StateFlow<ProxyProbeResult?> = _lastProxyProbeResult.asStateFlow()

    // State flows
    private val _isInternalVpnEnabled = MutableStateFlow(prefs.getBoolean(KEY_INTERNAL_VPN_ENABLED, false))
    val isInternalVpnEnabled: StateFlow<Boolean> = _isInternalVpnEnabled.asStateFlow()

    private val _isApiTunnelEnabled = MutableStateFlow(prefs.getBoolean(KEY_API_TUNNEL_ENABLED, false))
    val isApiTunnelEnabled: StateFlow<Boolean> = _isApiTunnelEnabled.asStateFlow()

    private val _showVpnQuickAccess = MutableStateFlow(prefs.getBoolean(KEY_SHOW_VPN_QUICK_ACCESS, true))
    val showVpnQuickAccess: StateFlow<Boolean> = _showVpnQuickAccess.asStateFlow()

    private val initialScanMode = try {
        AetherScanMode.valueOf(prefs.getString(KEY_SCAN_MODE, AetherScanMode.BALANCED.name) ?: AetherScanMode.BALANCED.name)
    } catch (_: Exception) {
        AetherScanMode.BALANCED
    }
    private val _scanMode = MutableStateFlow(initialScanMode)
    val scanMode: StateFlow<AetherScanMode> = _scanMode.asStateFlow()

    // Advanced Aether configuration state
    private val initialAetherAdvancedConfig = loadAetherAdvancedConfigFromPrefs()
    private val _aetherAdvancedConfig = MutableStateFlow(initialAetherAdvancedConfig)
    val aetherAdvancedConfig: StateFlow<AetherAdvancedConfig> = _aetherAdvancedConfig.asStateFlow()

    // Backward-compatibility legacy state flow
    private val initialAdvancedConfig = initialAetherAdvancedConfig.toLegacy()
    private val _advancedConfig = MutableStateFlow(initialAdvancedConfig)
    val advancedConfig: StateFlow<AdvancedAetherConfig> = _advancedConfig.asStateFlow()

    private val _vpnState = MutableStateFlow(VpnState.DISABLED)
    val vpnState: StateFlow<VpnState> = _vpnState.asStateFlow()

    private val _providerTunnelStatus = MutableStateFlow(TunnelStatus.DISABLED)
    val providerTunnelStatus: StateFlow<TunnelStatus> = _providerTunnelStatus.asStateFlow()

    private val _apiTunnelStatus = MutableStateFlow(TunnelStatus.DISABLED)
    val apiTunnelStatus: StateFlow<TunnelStatus> = _apiTunnelStatus.asStateFlow()

    // Route states (strictly distinguished by purpose)
    private val _providerRouteState = MutableStateFlow(RouteState.NOT_CONFIGURED)
    val providerRouteState: StateFlow<RouteState> = _providerRouteState.asStateFlow()

    private val _apiRouteState = MutableStateFlow(RouteState.NOT_CONFIGURED)
    val apiRouteState: StateFlow<RouteState> = _apiRouteState.asStateFlow()

    private val _mediaStreamRouteState = MutableStateFlow(RouteState.NOT_CONFIGURED)
    val mediaStreamRouteState: StateFlow<RouteState> = _mediaStreamRouteState.asStateFlow()

    // Diagnostic logs (bounded circular lists)
    private val _logs = MutableStateFlow<List<NetworkLogEntry>>(emptyList())
    val logs: StateFlow<List<NetworkLogEntry>> = _logs.asStateFlow()

    private val _aetherCoreLogs = MutableStateFlow<List<NetworkLogEntry>>(emptyList())
    val aetherCoreLogs: StateFlow<List<NetworkLogEntry>> = _aetherCoreLogs.asStateFlow()

    // Live edge metrics reported from Aether Rust core
    private val _connectedEdge = MutableStateFlow<String?>(null)
    private val _wireguardRtt = MutableStateFlow<String?>(null)
    private val _psiphonStatus = MutableStateFlow<String?>(null)
    private val _latestTimingResult = MutableStateFlow<RouteTimingResult?>(null)

    private val _diagnosticInfo = MutableStateFlow(
        NetworkDiagnosticInfo(
            nativeBinaryPath = aetherBridge.getAetherBinary()?.absolutePath,
            isPsiphonLayerAvailable = aetherBridge.getPsiphonBinary() != null,
            isNativeLibraryLoaded = aetherBridge.isLibraryLoaded(),
            activeProtocol = "WireGuard (${initialScanMode.displayName.lowercase()}, IPv4)",
            activeScanMode = initialScanMode.displayName.lowercase(),
            advancedConfig = initialAdvancedConfig
        )
    )
    val diagnosticInfo: StateFlow<NetworkDiagnosticInfo> = _diagnosticInfo.asStateFlow()

    init {
        addLog("AniCore NetworkManager initialized. Aether native binary: ${aetherBridge.getAetherBinary()?.name ?: "pending"}")
        if (_isInternalVpnEnabled.value) {
            addLog("Restoring persisted VPN state: starting tunnel...")
            startVpnInternal()
        }
    }

    fun reloadSettingsFromPreferences() {
        _isInternalVpnEnabled.value = prefs.getBoolean(KEY_INTERNAL_VPN_ENABLED, false)
        _isApiTunnelEnabled.value = prefs.getBoolean(KEY_API_TUNNEL_ENABLED, false)
        _showVpnQuickAccess.value = prefs.getBoolean(KEY_SHOW_VPN_QUICK_ACCESS, true)
        _scanMode.value = try {
            AetherScanMode.valueOf(
                prefs.getString(KEY_SCAN_MODE, AetherScanMode.BALANCED.name) ?: AetherScanMode.BALANCED.name
            )
        } catch (_: Exception) {
            AetherScanMode.BALANCED
        }
        val advConfig = loadAetherAdvancedConfigFromPrefs()
        _aetherAdvancedConfig.value = advConfig
        _advancedConfig.value = advConfig.toLegacy()
    }

    private fun loadAetherAdvancedConfigFromPrefs(): AetherAdvancedConfig {
        val storedSchemaVersion = prefs.getInt(KEY_ADV_CONFIG_SCHEMA_VERSION, 1)
        val rawProto = prefs.getString(KEY_ADV_TRANSPORT, AetherProtocol.WIREGUARD.name)
        val proto = AetherProtocol.fromPersistedName(rawProto)
        var migrated = storedSchemaVersion < CURRENT_ADV_CONFIG_SCHEMA_VERSION

        if (rawProto != null && rawProto != proto.name && rawProto.trim().lowercase() in setOf("warp", "wg")) {
            migrated = true
        }

        val ipMode = try {
            AetherIpMode.valueOf(prefs.getString(KEY_ADV_IP_MODE, AetherIpMode.V4.name) ?: AetherIpMode.V4.name)
        } catch (_: Exception) {
            AetherIpMode.V4
        }

        val scan = try {
            AetherScanMode.valueOf(prefs.getString(KEY_ADV_SCAN_MODE, AetherScanMode.BALANCED.name) ?: AetherScanMode.BALANCED.name)
        } catch (_: Exception) {
            AetherScanMode.BALANCED
        }

        val noize = try {
            AetherNoizeProfile.valueOf(prefs.getString(KEY_ADV_NOIZE, AetherNoizeProfile.OFF.name) ?: AetherNoizeProfile.OFF.name)
        } catch (_: Exception) {
            AetherNoizeProfile.OFF
        }

        val preset = try {
            AetherPreset.valueOf(prefs.getString(KEY_ADV_PRESET, AetherPreset.DEFAULT.name) ?: AetherPreset.DEFAULT.name)
        } catch (_: Exception) {
            AetherPreset.DEFAULT
        }

        val logLevel = try {
            AetherLogLevel.valueOf(prefs.getString(KEY_ADV_LOG_LEVEL, AetherLogLevel.INFO.name) ?: AetherLogLevel.INFO.name)
        } catch (_: Exception) {
            AetherLogLevel.INFO
        }

        val perfProfile = try {
            AetherPerfProfile.valueOf(prefs.getString(KEY_ADV_PERF_PROFILE, AetherPerfProfile.HIGH.name) ?: AetherPerfProfile.HIGH.name)
        } catch (_: Exception) {
            AetherPerfProfile.HIGH
        }

        val rawOpener = prefs.getString(KEY_ADV_MASQUE_OPENER, null)
        val opener = AetherOpener.fromPersistedName(rawOpener) ?: run {
            if (prefs.contains(KEY_ADV_MASQUE_QUIC_V2)) {
                migrated = true
                // Preserve pre-v2.5.0 intent: false explicitly disabled opener packets
                if (prefs.getBoolean(KEY_ADV_MASQUE_QUIC_V2, true)) AetherOpener.AUTO else AetherOpener.OFF
            } else {
                AetherOpener.AUTO
            }
        }

        val rawNat64 = prefs.getString(KEY_ADV_GOOL_NAT64, "auto") ?: "auto"
        val normalizedNat64 = if (isValidNat64Spec(rawNat64)) normalizeNat64Spec(rawNat64) else "auto"

        val rawHandshakeVia = prefs.getString(KEY_ADV_MASQUE_HANDSHAKE_VIA, "") ?: ""
        val sanitizedHandshakeVia = if (isValidHandshakeVia(rawHandshakeVia)) rawHandshakeVia.trim() else ""

        if (migrated) {
            prefs.edit().apply {
                putInt(KEY_ADV_CONFIG_SCHEMA_VERSION, CURRENT_ADV_CONFIG_SCHEMA_VERSION)
                putString(KEY_ADV_TRANSPORT, proto.name)
                putString(KEY_ADV_MASQUE_OPENER, opener.id)
                putString(KEY_ADV_GOOL_NAT64, normalizedNat64)
                putString(KEY_ADV_MASQUE_HANDSHAKE_VIA, sanitizedHandshakeVia)
                apply()
            }
        }

        return AetherAdvancedConfig(
            isAdvancedModeEnabled = prefs.getBoolean(KEY_ADV_ENABLED, false),
            preset = preset,
            protocol = proto,
            ipMode = ipMode,
            scanMode = scan,
            noizeProfile = noize,
            quickReconnect = prefs.getBoolean(KEY_ADV_QUICK_RECONNECT, true),
            logLevel = logLevel,
            wireGuard = WireGuardSettings(
                keepaliveSecs = prefs.getInt(KEY_ADV_KEEPALIVE, 5),
                noProfileRetry = prefs.getBoolean(KEY_ADV_WG_NO_PROFILE_RETRY, false),
                dataCheck = prefs.getBoolean(KEY_ADV_WG_DATA_CHECK, true),
                validateSecs = prefs.getInt(KEY_ADV_WG_VALIDATE_SECS, 10),
                reconnectSecs = prefs.getInt(KEY_ADV_WG_RECONNECT_SECS, 2),
                endpointCooldownSecs = prefs.getInt(KEY_ADV_WG_ENDPOINT_COOLDOWN, 300),
                peerOverride = prefs.getString(KEY_ADV_WG_PEER, "") ?: ""
            ),
            masque = MasqueSettings(
                useHttp2 = prefs.getBoolean(KEY_ADV_MASQUE_USE_H2, false),
                opener = opener,
                handshakeVia = sanitizedHandshakeVia,
                dataCheck = prefs.getBoolean(KEY_ADV_MASQUE_DATA_CHECK, true),
                validateSecs = prefs.getInt(KEY_ADV_MASQUE_VALIDATE_SECS, 10),
                startupSecs = prefs.getInt(KEY_ADV_MASQUE_STARTUP_SECS, 30),
                reconnectSecs = prefs.getInt(KEY_ADV_MASQUE_RECONNECT_SECS, 2),
                h2Fragmentation = prefs.getBoolean(KEY_ADV_MASQUE_H2_FRAGMENT, true),
                h2FragmentSize = prefs.getString(KEY_ADV_MASQUE_H2_FRAG_SIZE, "16-32") ?: "16-32",
                h2FragmentDelayMs = prefs.getString(KEY_ADV_MASQUE_H2_FRAG_DELAY, "2-10") ?: "2-10",
                h2PeerOverride = prefs.getString(KEY_ADV_MASQUE_H2_PEER, "") ?: "",
                peerOverride = prefs.getString(KEY_ADV_MASQUE_PEER, "") ?: "",
                masqueSni = prefs.getString(KEY_ADV_MASQUE_SNI, "") ?: "",
                customDns = prefs.getString(KEY_ADV_MASQUE_DNS, "") ?: ""
            ),
            gool = GoolSettings(
                classicMode = prefs.getBoolean(KEY_ADV_GOOL_CLASSIC, false),
                nat64 = normalizedNat64,
                innerPeer = prefs.getString(KEY_ADV_GOOL_INNER, "") ?: "",
                outerPeer = prefs.getString(KEY_ADV_GOOL_OUTER, "") ?: ""
            ),
            mim = MimSettings(
                outerPeer = prefs.getString(KEY_ADV_MIM_OUTER, "") ?: "",
                innerPeer = prefs.getString(KEY_ADV_MIM_INNER, "") ?: ""
            ),
            networkProxy = NetworkProxySettings(
                routeSniffing = prefs.getBoolean(KEY_ADV_NET_ROUTE_SNIFF, true),
                sniffTimeoutMs = prefs.getInt(KEY_ADV_NET_SNIFF_MS, 400),
                tcpConnectTimeoutSecs = prefs.getInt(KEY_ADV_NET_TCP_CONNECT, 30),
                halfCloseSecs = prefs.getInt(KEY_ADV_NET_HALF_CLOSE, 30)
            ),
            performance = PerformanceSettings(
                perfProfile = perfProfile,
                tcpRxBuffer = prefs.getInt(KEY_ADV_RX_BUF, 2097152),
                tcpTxBuffer = prefs.getInt(KEY_ADV_TX_BUF, 524288).let { if (it == 512488) 524288 else it },
                maxClients = prefs.getInt(KEY_ADV_MAX_CLIENTS, 1024),
                tcpKeepaliveSecs = prefs.getInt(KEY_ADV_TCP_KEEPALIVE, 60)
            ),
            psiphonMode = prefs.getString(KEY_ADV_PSIPHON_MODE, "auto") ?: "auto",
            psiphonRegion = prefs.getString(KEY_ADV_PSIPHON_REGION, "") ?: "",
            psiphonCdnSets = prefs.getString(KEY_ADV_PSIPHON_CDN_SETS, "") ?: ""
        )
    }

    private fun loadAdvancedConfigFromPrefs(): AdvancedAetherConfig {
        return loadAetherAdvancedConfigFromPrefs().toLegacy()
    }

    fun updateAetherAdvancedConfig(newConfig: AetherAdvancedConfig): String? {
        val validationError = newConfig.validate()
        if (validationError != null) {
            addLog("Advanced configuration validation failed: $validationError", isError = true)
            return validationError
        }

        prefs.edit().apply {
            putInt(KEY_ADV_CONFIG_SCHEMA_VERSION, CURRENT_ADV_CONFIG_SCHEMA_VERSION)
            putBoolean(KEY_ADV_ENABLED, newConfig.isAdvancedModeEnabled)
            putString(KEY_ADV_PRESET, newConfig.preset.name)
            putString(KEY_ADV_TRANSPORT, newConfig.protocol.name)
            putString(KEY_ADV_IP_MODE, newConfig.ipMode.name)
            putString(KEY_ADV_SCAN_MODE, newConfig.scanMode.name)
            putString(KEY_ADV_NOIZE, newConfig.noizeProfile.name)
            putBoolean(KEY_ADV_QUICK_RECONNECT, newConfig.quickReconnect)
            putString(KEY_ADV_LOG_LEVEL, newConfig.logLevel.name)

            // WireGuard
            putInt(KEY_ADV_KEEPALIVE, newConfig.wireGuard.keepaliveSecs)
            putBoolean(KEY_ADV_WG_NO_PROFILE_RETRY, newConfig.wireGuard.noProfileRetry)
            putBoolean(KEY_ADV_WG_DATA_CHECK, newConfig.wireGuard.dataCheck)
            putInt(KEY_ADV_WG_VALIDATE_SECS, newConfig.wireGuard.validateSecs)
            putInt(KEY_ADV_WG_RECONNECT_SECS, newConfig.wireGuard.reconnectSecs)
            putInt(KEY_ADV_WG_ENDPOINT_COOLDOWN, newConfig.wireGuard.endpointCooldownSecs)
            putString(KEY_ADV_WG_PEER, newConfig.wireGuard.peerOverride)

            // MASQUE
            putBoolean(KEY_ADV_MASQUE_USE_H2, newConfig.masque.useHttp2)
            putString(KEY_ADV_MASQUE_OPENER, newConfig.masque.opener.id)
            putBoolean(KEY_ADV_MASQUE_QUIC_V2, newConfig.masque.opener == AetherOpener.AUTO || newConfig.masque.opener == AetherOpener.QUIC_V2)
            putString(KEY_ADV_MASQUE_HANDSHAKE_VIA, newConfig.masque.handshakeVia.trim())
            putBoolean(KEY_ADV_MASQUE_DATA_CHECK, newConfig.masque.dataCheck)
            putInt(KEY_ADV_MASQUE_VALIDATE_SECS, newConfig.masque.validateSecs)
            putInt(KEY_ADV_MASQUE_STARTUP_SECS, newConfig.masque.startupSecs)
            putInt(KEY_ADV_MASQUE_RECONNECT_SECS, newConfig.masque.reconnectSecs)
            putBoolean(KEY_ADV_MASQUE_H2_FRAGMENT, newConfig.masque.h2Fragmentation)
            putString(KEY_ADV_MASQUE_H2_FRAG_SIZE, newConfig.masque.h2FragmentSize)
            putString(KEY_ADV_MASQUE_H2_FRAG_DELAY, newConfig.masque.h2FragmentDelayMs)
            putString(KEY_ADV_MASQUE_H2_PEER, newConfig.masque.h2PeerOverride)
            putString(KEY_ADV_MASQUE_PEER, newConfig.masque.peerOverride)
            putString(KEY_ADV_MASQUE_SNI, normalizeMasqueSniList(newConfig.masque.masqueSni))
            putString(KEY_ADV_MASQUE_DNS, newConfig.masque.customDns)

            // gool
            putBoolean(KEY_ADV_GOOL_CLASSIC, newConfig.gool.classicMode)
            putString(KEY_ADV_GOOL_NAT64, normalizeNat64Spec(newConfig.gool.nat64))
            putString(KEY_ADV_GOOL_INNER, newConfig.gool.innerPeer)
            putString(KEY_ADV_GOOL_OUTER, newConfig.gool.outerPeer)

            // MIM
            putString(KEY_ADV_MIM_OUTER, newConfig.mim.outerPeer)
            putString(KEY_ADV_MIM_INNER, newConfig.mim.innerPeer)

            // Network / Proxy
            putBoolean(KEY_ADV_NET_ROUTE_SNIFF, newConfig.networkProxy.routeSniffing)
            putInt(KEY_ADV_NET_SNIFF_MS, newConfig.networkProxy.sniffTimeoutMs)
            putInt(KEY_ADV_NET_TCP_CONNECT, newConfig.networkProxy.tcpConnectTimeoutSecs)
            putInt(KEY_ADV_NET_HALF_CLOSE, newConfig.networkProxy.halfCloseSecs)

            // Performance
            putString(KEY_ADV_PERF_PROFILE, newConfig.performance.perfProfile.name)
            putInt(KEY_ADV_RX_BUF, newConfig.performance.tcpRxBuffer)
            putInt(KEY_ADV_TX_BUF, newConfig.performance.tcpTxBuffer)
            putInt(KEY_ADV_MAX_CLIENTS, newConfig.performance.maxClients)
            putInt(KEY_ADV_TCP_KEEPALIVE, newConfig.performance.tcpKeepaliveSecs)

            // Psiphon
            putString(KEY_ADV_PSIPHON_MODE, newConfig.psiphonMode)
            putString(KEY_ADV_PSIPHON_REGION, newConfig.psiphonRegion)
            putString(KEY_ADV_PSIPHON_CDN_SETS, newConfig.psiphonCdnSets)
            apply()
        }

        _aetherAdvancedConfig.value = newConfig
        _advancedConfig.value = newConfig.toLegacy()
        addLog("[TrafficManager] Advanced Aether config updated: transport=${newConfig.protocol.displayName}, ip=${newConfig.ipMode.displayName}, scan=${newConfig.scanMode.displayName}, noize=${newConfig.noizeProfile.displayName}, advancedMode=${newConfig.isAdvancedModeEnabled}")

        if (_isInternalVpnEnabled.value && (_vpnState.value == VpnState.CONNECTED || _vpnState.value == VpnState.STARTING || _vpnState.value == VpnState.CONNECTING)) {
            addLog("Restarting tunnel to apply new advanced Aether settings...")
            restartVpnInternal()
        } else {
            updateDiagnostics(null)
        }
        return null
    }

    fun resetAdvancedConfigToDefaults() {
        val defaultConfig = AetherAdvancedConfig.defaultPreset()
        updateAetherAdvancedConfig(defaultConfig)
        addLog("Advanced Aether configuration reset to known-safe defaults.")
    }

    fun updateAdvancedConfig(newConfig: AdvancedAetherConfig): String? {
        val converted = AetherAdvancedConfig(
            isAdvancedModeEnabled = newConfig.isAdvancedModeEnabled,
            protocol = AetherProtocol.fromPersistedName(newConfig.transport),
            ipMode = when (newConfig.ipMode.lowercase()) {
                "v6" -> AetherIpMode.V6
                "dual" -> AetherIpMode.DUAL
                else -> AetherIpMode.V4
            },
            scanMode = newConfig.scanMode,
            noizeProfile = when (newConfig.noizeProfile.lowercase()) {
                "light" -> AetherNoizeProfile.LIGHT
                "firewall" -> AetherNoizeProfile.FIREWALL
                "balanced" -> AetherNoizeProfile.BALANCED
                "gfw" -> AetherNoizeProfile.GFW
                "aggressive" -> AetherNoizeProfile.AGGRESSIVE
                else -> AetherNoizeProfile.OFF
            },
            quickReconnect = newConfig.quickReconnect,
            wireGuard = WireGuardSettings(keepaliveSecs = newConfig.keepaliveSecs),
            performance = PerformanceSettings(
                tcpRxBuffer = newConfig.tcpRxBuffer,
                tcpTxBuffer = newConfig.tcpTxBuffer
            ),
            psiphonMode = newConfig.psiphonMode,
            psiphonRegion = newConfig.psiphonRegion,
            psiphonCdnSets = newConfig.psiphonCdnSets
        )
        return updateAetherAdvancedConfig(converted)
    }

    fun addLog(message: String, isError: Boolean = false) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val entry = NetworkLogEntry(time, message, isError, source = "AniCore", level = if (isError) "ERROR" else "INFO")
        _logs.update { current ->
            (current + entry).takeLast(100)
        }
        if (isError) Log.e(TAG, message) else Log.i(TAG, message)
        updateDiagnostics(lastError = if (isError) message else null)
    }

    fun addCoreLog(entry: NetworkLogEntry) {
        _aetherCoreLogs.update { current ->
            (current + entry).takeLast(250)
        }
        updateDiagnostics(null)
    }

    fun clearLogs() {
        _logs.value = emptyList()
        _aetherCoreLogs.value = emptyList()
        updateDiagnostics(null)
    }

    fun clearManagerLogs() {
        _logs.value = emptyList()
        updateDiagnostics(null)
    }

    fun clearCoreLogs() {
        _aetherCoreLogs.value = emptyList()
        updateDiagnostics(null)
    }

    fun setScanMode(mode: AetherScanMode) {
        prefs.edit().putString(KEY_SCAN_MODE, mode.name).apply()
        _scanMode.value = mode
        addLog("WireGuard scan mode set to ${mode.displayName} (${mode.description})")
        if (_isInternalVpnEnabled.value && (_vpnState.value == VpnState.CONNECTED || _vpnState.value == VpnState.STARTING || _vpnState.value == VpnState.CONNECTING)) {
            addLog("Restarting tunnel to apply new scan mode...")
            restartVpnInternal()
        } else {
            updateDiagnostics(null)
        }
    }

    fun setInternalVpnEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INTERNAL_VPN_ENABLED, enabled).commit()
        if (_isInternalVpnEnabled.value == enabled && _vpnState.value != VpnState.ERROR) return
        _isInternalVpnEnabled.value = enabled

        if (enabled) {
            addLog("User enabled Internal VPN (${activeTransportShortLabel()} Provider Tunnel)")
            startVpnInternal()
        } else {
            addLog("User disabled Internal VPN. Stopping tunnel...")
            stopVpnInternal()
        }
    }

    /**
     * Controls visibility of the floating VPN quick-access control only.
     * Never starts, stops, or disconnects an active VPN tunnel.
     */
    fun setShowVpnQuickAccess(visible: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_VPN_QUICK_ACCESS, visible).commit()
        _showVpnQuickAccess.value = visible
        addLog("VPN quick-access overlay visibility set to $visible (tunnel state unchanged)")
    }

    fun setApiTunnelEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_API_TUNNEL_ENABLED, enabled).commit()
        if (_isApiTunnelEnabled.value == enabled && _vpnState.value != VpnState.ERROR) return
        _isApiTunnelEnabled.value = enabled

        if (enabled && !_isInternalVpnEnabled.value) {
            addLog("Enabling API Tunnel requires base Provider Tunnel; starting ${activeTransportShortLabel()} base tunnel automatically")
            setInternalVpnEnabled(true)
            return
        }

        // If VPN is currently connected or starting, reconfigure tunnel cleanly
        if (_isInternalVpnEnabled.value && (_vpnState.value == VpnState.CONNECTED || _vpnState.value == VpnState.STARTING || _vpnState.value == VpnState.CONNECTING)) {
            addLog("Reconfiguring tunnel stack for API tunnel status: $enabled")
            restartVpnInternal()
        }
    }

    fun retryProviderTunnel() {
        addLog("Manual Retry requested for Provider Tunnel")
        _isInternalVpnEnabled.value = true
        prefs.edit().putBoolean(KEY_INTERNAL_VPN_ENABLED, true).commit()
        restartVpnInternal()
    }

    fun retryApiTunnel() {
        addLog("Manual Retry requested for API Tunnel")
        _isApiTunnelEnabled.value = true
        prefs.edit().putBoolean(KEY_API_TUNNEL_ENABLED, true).commit()
        if (!_isInternalVpnEnabled.value) {
            _isInternalVpnEnabled.value = true
            prefs.edit().putBoolean(KEY_INTERNAL_VPN_ENABLED, true).commit()
        }
        restartVpnInternal()
    }

    private fun restartVpnInternal() {
        // Bump epoch immediately before acquiring mutex so in-flight callbacks from old session are ignored right away
        activeSessionEpoch.incrementAndGet()
        scope.launch {
            lifecycleMutex.withLock {
                stopVpnLocked(transitionToDisabled = false)
                if (_isInternalVpnEnabled.value) {
                    startVpnLocked()
                }
            }
        }
    }

    private fun startVpnInternal() {
        activeSessionEpoch.incrementAndGet()
        scope.launch {
            lifecycleMutex.withLock {
                if (_isInternalVpnEnabled.value) {
                    startVpnLocked()
                }
            }
        }
    }

    private fun stopVpnInternal() {
        activeSessionEpoch.incrementAndGet()
        scope.launch {
            lifecycleMutex.withLock {
                stopVpnLocked(transitionToDisabled = true)
            }
        }
    }

    private fun startVpnLocked() {
        val myEpoch = activeSessionEpoch.incrementAndGet()
        retireTunneledClients(reason = "starting new session epoch=$myEpoch")

        _vpnState.value = VpnState.STARTING
        _providerTunnelStatus.value = TunnelStatus.CONNECTING
        _apiTunnelStatus.value = if (_isApiTunnelEnabled.value) TunnelStatus.CONNECTING else TunnelStatus.DISABLED
        _providerRouteState.value = RouteState.NOT_CONFIGURED
        _apiRouteState.value = RouteState.NOT_CONFIGURED
        _mediaStreamRouteState.value = RouteState.NOT_CONFIGURED
        _readinessStage.value = ProxyReadinessStage.IDLE
        _lastProxyProbeResult.value = null

        val currentMode = _scanMode.value
        val currentAdv = _advancedConfig.value
        val currentAetherAdv = _aetherAdvancedConfig.value
        val activeTransportDesc = if (currentAetherAdv.isAdvancedModeEnabled) currentAetherAdv.protocol.displayName else "WireGuard (${currentMode.displayName.lowercase()})"
        addLog("Starting Aether core process (epoch=$myEpoch, $activeTransportDesc, High Performance buffers)...")
        updateDiagnostics(null)

        aetherBridge.startTunnel(
            enableApiTunnel = _isApiTunnelEnabled.value,
            scanMode = currentMode,
            advancedConfig = currentAdv,
            aetherAdvancedConfig = currentAetherAdv,
            coroutineScope = scope,
            onCoreLog = { entry ->
                if (activeSessionEpoch.get() == myEpoch) {
                    addCoreLog(entry)
                }
            },
            onMetricsUpdate = { edge, rtt, psiphon ->
                if (activeSessionEpoch.get() != myEpoch) return@startTunnel
                if (edge != null) _connectedEdge.value = edge
                if (rtt != null) _wireguardRtt.value = rtt
                if (psiphon != null) _psiphonStatus.value = psiphon
                updateDiagnostics(null)
            },
            onReadinessStageChanged = { stage, probe ->
                if (activeSessionEpoch.get() != myEpoch) return@startTunnel
                _readinessStage.value = stage
                if (probe != null) _lastProxyProbeResult.value = probe
                updateDiagnostics(null)
            },
            sessionEpochOverride = myEpoch
        ) { state, provStatus, apiStatus, errorMsg ->
            if (activeSessionEpoch.get() != myEpoch) return@startTunnel
            val prevVpnState = _vpnState.value
            val prevApiStatus = _apiTunnelStatus.value

            if (state == VpnState.CONNECTED && prevVpnState != VpnState.CONNECTED) {
                // Build & attach isolated tunneled clients BEFORE exposing VpnState.CONNECTED
                initTunneledClients(myEpoch)
                _providerTunnelStatus.value = provStatus
                _apiTunnelStatus.value = apiStatus
                _vpnState.value = VpnState.CONNECTED
                notifyMiruroRoutingWarning(vpnConnected = true)
                addLog("Aether tunnel verified & clients ready (epoch=$myEpoch). Confirming route states...")
                scope.launch {
                    verifyRoutesAsync(myEpoch)
                }
            } else if (state == VpnState.CONNECTED && apiStatus == TunnelStatus.CONNECTED && prevApiStatus != TunnelStatus.CONNECTED) {
                _providerTunnelStatus.value = provStatus
                _apiTunnelStatus.value = apiStatus
                _vpnState.value = state
                addLog("Psiphon API tunnel established (epoch=$myEpoch). Verifying API route...")
                scope.launch {
                    verifyApiRouteAsync(myEpoch)
                }
            } else if (state == VpnState.CONNECTING && prevVpnState == VpnState.CONNECTED) {
                // Evict stale sockets immediately on mid-session drop so reconnect never reuses dead connections
                retireTunneledClients(reason = "mid-session drop/reconnect epoch=$myEpoch")
                _providerTunnelStatus.value = provStatus
                _apiTunnelStatus.value = apiStatus
                _vpnState.value = state
                _providerRouteState.value = RouteState.ROUTE_READY
                _mediaStreamRouteState.value = RouteState.ROUTE_READY
                addLog("Aether tunnel reconnecting to edge; evicted stale tunneled sockets...")
            } else if (state == VpnState.CONNECTED && apiStatus == TunnelStatus.ERROR) {
                _providerTunnelStatus.value = provStatus
                _apiTunnelStatus.value = apiStatus
                _vpnState.value = state
                _apiRouteState.value = RouteState.ROUTE_ERROR
                apiConnectionPool?.evictAll()
                apiConnectionPool = null
                apiTunneledClient = null
                val err = errorMsg ?: "Psiphon over WARP route failed"
                addLog(err, isError = true)
                updateDiagnostics(lastRouteError = err)
            } else if (state == VpnState.ERROR) {
                retireTunneledClients(reason = "tunnel error epoch=$myEpoch")
                _providerTunnelStatus.value = provStatus
                _apiTunnelStatus.value = apiStatus
                _vpnState.value = state
                notifyMiruroRoutingWarning(vpnConnected = false)
                _providerRouteState.value = RouteState.ROUTE_ERROR
                _apiRouteState.value = if (_isApiTunnelEnabled.value) RouteState.ROUTE_ERROR else RouteState.NOT_CONFIGURED
                _mediaStreamRouteState.value = RouteState.ROUTE_ERROR
                _readinessStage.value = ProxyReadinessStage.FAILED
                addLog("Tunnel failure (epoch=$myEpoch): ${errorMsg ?: "Unknown error"}", isError = true)
            } else {
                _providerTunnelStatus.value = provStatus
                _apiTunnelStatus.value = apiStatus
                _vpnState.value = state
            }

            updateDiagnostics(errorMsg)
        }
    }

    private fun stopVpnLocked(transitionToDisabled: Boolean) {
        _vpnState.value = VpnState.STOPPING
        updateDiagnostics(null)

        aetherBridge.stopTunnel()
        retireTunneledClients(reason = if (transitionToDisabled) "VPN disabled" else "tunnel restart")

        _providerTunnelStatus.value = TunnelStatus.DISABLED
        _apiTunnelStatus.value = TunnelStatus.DISABLED
        _providerRouteState.value = RouteState.NOT_CONFIGURED
        _apiRouteState.value = RouteState.NOT_CONFIGURED
        _mediaStreamRouteState.value = RouteState.NOT_CONFIGURED
        _readinessStage.value = ProxyReadinessStage.IDLE
        _lastProxyProbeResult.value = null
        _connectedEdge.value = null
        _wireguardRtt.value = null
        _psiphonStatus.value = null
        notifyMiruroRoutingWarning(vpnConnected = false)

        if (transitionToDisabled) {
            _vpnState.value = VpnState.DISABLED
            addLog("Internal VPN cleanly stopped. Traffic reverted to direct route.")
        }
        updateDiagnostics(null)
    }

    private fun retireTunneledClients(reason: String) {
        val hadAny = providerConnectionPool != null || streamConnectionPool != null || apiConnectionPool != null ||
            providerTunneledClient != null || streamTunneledClient != null || apiTunneledClient != null
        runCatching { providerConnectionPool?.evictAll() }
        runCatching { streamConnectionPool?.evictAll() }
        runCatching { apiConnectionPool?.evictAll() }
        providerConnectionPool = null
        streamConnectionPool = null
        apiConnectionPool = null
        providerTunneledClient = null
        streamTunneledClient = null
        apiTunneledClient = null
        if (hadAny) {
            addLog("[TrafficManager] Evicted tunneled connection pools ($reason)")
        }
    }

    private fun activeTransportShortLabel(): String {
        val adv = _aetherAdvancedConfig.value
        return if (adv.isAdvancedModeEnabled) adv.protocol.displayName else "WireGuard"
    }

    @Volatile
    private var lastStreamLogKey: String = ""
    private val lastStreamLogTimeMs = AtomicLong(0L)

    private fun createRouteLoggingInterceptor(
        purpose: TrafficPurpose,
        routeName: String,
        clientIdentity: String,
        proxySummary: String?
    ): Interceptor {
        return Interceptor { chain ->
            val request = chain.request()
            val providerLabel = activeTransportShortLabel()
            val transport = when {
                clientIdentity == "direct" -> "Direct"
                purpose == TrafficPurpose.AI_API && _isApiTunnelEnabled.value && _apiTunnelStatus.value == TunnelStatus.CONNECTED ->
                    "Psiphon-over-WARP"
                else -> providerLabel
            }
            // Sanitize: log only scheme/host (never tokens, cookies, auth headers, or sensitive query parameters)
            val host = request.url.host
            val startMs = System.currentTimeMillis()
            val proxyLabel = proxySummary ?: "none"

            fun logLine(message: String, isError: Boolean = false) {
                if (purpose == TrafficPurpose.STREAM && !isError) {
                    val now = System.currentTimeMillis()
                    val key = "$routeName|$clientIdentity|$host"
                    val prevTime = lastStreamLogTimeMs.get()
                    if (key != lastStreamLogKey || now - prevTime >= 3000L) {
                        lastStreamLogKey = key
                        lastStreamLogTimeMs.set(now)
                        addLog(message, isError = false)
                    }
                } else {
                    addLog(message, isError = isError)
                }
            }

            try {
                val response = chain.proceed(request)
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                logLine(
                    "[TrafficManager] purpose=${purpose.name} route=$routeName client=$clientIdentity " +
                        "proxy=$proxyLabel transport=$transport host=$host code=${response.code} elapsed=${elapsed}ms"
                )
                response
            } catch (e: Exception) {
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val kind = aetherBridge.classifyProxyException(e)
                val sanitizedErr = aetherBridge.sanitizeLogMessage(e.message ?: e.javaClass.simpleName)
                logLine(
                    "[TrafficManager] FAILED purpose=${purpose.name} route=$routeName client=$clientIdentity " +
                        "proxy=$proxyLabel transport=$transport host=$host kind=$kind elapsed=${elapsed}ms err=$sanitizedErr",
                    isError = true
                )
                throw e
            }
        }
    }

    private fun initTunneledClients(sessionEpoch: Long) {
        retireTunneledClients(reason = "rebuild for epoch=$sessionEpoch")

        val loopbackAddr = InetAddress.getByName(AetherNativeBridge.PROVIDER_HOST)
        val providerProxy = Proxy(
            Proxy.Type.SOCKS,
            InetSocketAddress(loopbackAddr, AetherNativeBridge.PROVIDER_PORT)
        )
        val providerProxyDesc = "SOCKS5@${AetherNativeBridge.PROVIDER_HOST}:${AetherNativeBridge.PROVIDER_PORT}"

        val newProviderPool = ConnectionPool(8, 5, TimeUnit.MINUTES)
        val newStreamPool = ConnectionPool(12, 5, TimeUnit.MINUTES)
        val newApiPool = ConnectionPool(4, 3, TimeUnit.MINUTES)

        providerConnectionPool = newProviderPool
        streamConnectionPool = newStreamPool
        apiConnectionPool = newApiPool

        // 1. Dedicated Provider Client (isolated ConnectionPool & Dispatcher — never shared with directClient)
        providerTunneledClient = OkHttpClient.Builder()
            .cookieJar(MiruroScopedCookieJar())
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 48
                    maxRequestsPerHost = 10
                }
            )
            .connectionPool(newProviderPool)
            .proxy(providerProxy)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .addInterceptor(createRouteLoggingInterceptor(TrafficPurpose.PROVIDER, "PROVIDER", "provider-tunneled#e$sessionEpoch", providerProxyDesc))
            .build()

        // 2. Dedicated Media Stream Client (isolated pool for ExoPlayer HLS segments, manifests, subtitles)
        streamTunneledClient = OkHttpClient.Builder()
            .cookieJar(MiruroScopedCookieJar())
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 12
                }
            )
            .connectionPool(newStreamPool)
            .proxy(providerProxy)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .addInterceptor(createRouteLoggingInterceptor(TrafficPurpose.STREAM, "PROVIDER", "stream-tunneled#e$sessionEpoch", providerProxyDesc))
            .build()

        // 3. Dedicated AI/API Client (Google AI Studio, NVIDIA NIM, OpenAI-compatible subtitle translation)
        val useApiPort = _isApiTunnelEnabled.value
        val apiUsesHttp = useApiPort && aetherBridge.isApiTunnelHttpProxyMode()
        val apiProxy = if (useApiPort) {
            Proxy(
                if (apiUsesHttp) Proxy.Type.HTTP else Proxy.Type.SOCKS,
                InetSocketAddress(loopbackAddr, AetherNativeBridge.API_PORT)
            )
        } else {
            providerProxy
        }
        val apiProxyDesc = if (useApiPort) {
            "${if (apiUsesHttp) "HTTP" else "SOCKS5"}@${AetherNativeBridge.PROVIDER_HOST}:${AetherNativeBridge.API_PORT}"
        } else {
            providerProxyDesc
        }
        apiTunneledClient = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 24
                    maxRequestsPerHost = 6
                }
            )
            .connectionPool(newApiPool)
            .proxy(apiProxy)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .addInterceptor(createRouteLoggingInterceptor(TrafficPurpose.AI_API, "API", "api-tunneled#e$sessionEpoch", apiProxyDesc))
            .build()

        _providerRouteState.value = RouteState.ROUTE_READY
        _mediaStreamRouteState.value = RouteState.ROUTE_READY
        if (_isApiTunnelEnabled.value) {
            _apiRouteState.value = RouteState.ROUTE_READY
        }

        addLog("Provider HTTP client attached to $providerProxyDesc (epoch=$sessionEpoch)")
        addLog("Stream HTTP client attached to $providerProxyDesc (epoch=$sessionEpoch)")
        if (_isApiTunnelEnabled.value) {
            addLog("API HTTP client attached to $apiProxyDesc (epoch=$sessionEpoch)")
        }
    }

    private fun buildTunnelUnavailableClient(purpose: TrafficPurpose): OkHttpClient {
        val state = _vpnState.value
        val routeState = when (purpose) {
            TrafficPurpose.PROVIDER -> _providerRouteState.value
            TrafficPurpose.STREAM -> _mediaStreamRouteState.value
            TrafficPurpose.AI_API -> _apiRouteState.value
        }
        val reason = _diagnosticInfo.value.lastError
            ?: when (state) {
                VpnState.STARTING, VpnState.CONNECTING -> "Aether tunnel is still establishing or verifying SOCKS5 readiness"
                VpnState.ERROR -> "Aether tunnel failed; refusing silent direct bypass"
                VpnState.STOPPING -> "Aether tunnel is stopping"
                else -> "Aether tunnel is not ready"
            }
        // Intentionally NO proxy set (proxy == null) so callers inspecting proxy see no dead route,
        // while the interceptor strictly throws TunnelUnavailableException rather than sending traffic directly.
        return OkHttpClient.Builder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .addInterceptor {
                addLog(
                    "[TrafficManager] BLOCKED purpose=${purpose.name} client=tunnel-unavailable " +
                        "vpnState=$state routeState=$routeState host=${it.request().url.host} (no direct fallback while Aether enabled)",
                    isError = true
                )
                throw TunnelUnavailableException(reason, state, routeState, purpose)
            }
            .build()
    }

    private suspend fun verifyRoutesAsync(sessionEpoch: Long) {
        if (activeSessionEpoch.get() != sessionEpoch) return
        val useGreetingOnly = aetherBridge.testSimulationMode &&
            aetherBridge.httpProbeOverride == null &&
            !aetherBridge.requireSimulatedHttpProbe

        val probeResult = if (useGreetingOnly) {
            val ok = aetherBridge.verifyProxyRoute(AetherNativeBridge.PROVIDER_HOST, AetherNativeBridge.PROVIDER_PORT)
            ProxyProbeResult(
                stage = if (ok) ProxyReadinessStage.PROXY_HTTP_VERIFIED else ProxyReadinessStage.FAILED,
                failureKind = if (ok) ProxyFailureKind.NONE else ProxyFailureKind.SOCKS_HANDSHAKE_FAILED,
                host = AetherNativeBridge.PROVIDER_HOST,
                port = AetherNativeBridge.PROVIDER_PORT,
                errorMessage = if (ok) null else "SOCKS5 handshake failed"
            )
        } else {
            val cached = _lastProxyProbeResult.value
            if (cached != null && cached.isReady && cached.port == AetherNativeBridge.PROVIDER_PORT) {
                cached
            } else {
                aetherBridge.verifyFullProxyReadiness(
                    host = AetherNativeBridge.PROVIDER_HOST,
                    port = AetherNativeBridge.PROVIDER_PORT,
                    isHttpProxy = false
                )
            }
        }

        if (activeSessionEpoch.get() != sessionEpoch) return
        _lastProxyProbeResult.value = probeResult

        if (probeResult.isReady) {
            _readinessStage.value = ProxyReadinessStage.PROXY_HTTP_VERIFIED
            _providerRouteState.value = RouteState.ROUTE_ACTIVE
            _mediaStreamRouteState.value = RouteState.ROUTE_ACTIVE
            addLog("Provider route confirmed ACTIVE on ${AetherNativeBridge.PROVIDER_HOST}:${AetherNativeBridge.PROVIDER_PORT} (epoch=$sessionEpoch)")
            addLog("Stream media route confirmed ACTIVE on ${AetherNativeBridge.PROVIDER_HOST}:${AetherNativeBridge.PROVIDER_PORT} (epoch=$sessionEpoch)")
        } else {
            retireTunneledClients(reason = "route probe failed epoch=$sessionEpoch")
            _readinessStage.value = ProxyReadinessStage.FAILED
            _vpnState.value = VpnState.ERROR
            _providerTunnelStatus.value = TunnelStatus.ERROR
            _providerRouteState.value = RouteState.ROUTE_ERROR
            _mediaStreamRouteState.value = RouteState.ROUTE_ERROR
            aetherBridge.stopTunnel()
            val err = "Provider proxy route probe failed on ${AetherNativeBridge.PROVIDER_HOST}:${AetherNativeBridge.PROVIDER_PORT} (${probeResult.failureKind}): ${probeResult.errorMessage ?: "failed"}"
            addLog(err, isError = true)
            updateDiagnostics(lastError = err, lastRouteError = err)
            return
        }

        if (_isApiTunnelEnabled.value) {
            if (_apiTunnelStatus.value == TunnelStatus.CONNECTED) {
                verifyApiRouteAsync(sessionEpoch)
            } else {
                _apiRouteState.value = RouteState.ROUTE_READY
                addLog("API route waiting for Psiphon tunnel establishment on port ${AetherNativeBridge.API_PORT}")
            }
        }
        updateDiagnostics(null)
    }

    private suspend fun verifyApiRouteAsync(sessionEpoch: Long) {
        if (activeSessionEpoch.get() != sessionEpoch) return
        val useGreetingOnly = aetherBridge.testSimulationMode &&
            aetherBridge.httpProbeOverride == null &&
            !aetherBridge.requireSimulatedHttpProbe
        val isHttp = aetherBridge.isApiTunnelHttpProxyMode()
        val apiSuccess = if (useGreetingOnly) {
            aetherBridge.verifyProxyRoute(AetherNativeBridge.PROVIDER_HOST, AetherNativeBridge.API_PORT)
        } else {
            aetherBridge.verifyFullProxyReadiness(
                host = AetherNativeBridge.PROVIDER_HOST,
                port = AetherNativeBridge.API_PORT,
                isHttpProxy = isHttp
            ).isReady
        }
        if (activeSessionEpoch.get() != sessionEpoch) return
        if (apiSuccess) {
            _apiRouteState.value = RouteState.ROUTE_ACTIVE
            addLog("API route confirmed ACTIVE on ${AetherNativeBridge.PROVIDER_HOST}:${AetherNativeBridge.API_PORT} (mode=${if (isHttp) "HTTP" else "SOCKS5"})")
        } else {
            _apiRouteState.value = RouteState.ROUTE_ERROR
            apiConnectionPool?.evictAll()
            apiConnectionPool = null
            apiTunneledClient = null
            val err = "API proxy route probe failed on ${AetherNativeBridge.PROVIDER_HOST}:${AetherNativeBridge.API_PORT}"
            addLog(err, isError = true)
            updateDiagnostics(lastRouteError = err)
        }
        updateDiagnostics(null)
    }

    suspend fun runRouteLatencyProbe(
        purpose: TrafficPurpose,
        targetUrl: String = "https://1.1.1.1/cdn-cgi/trace"
    ): RouteTimingResult = withContext(Dispatchers.IO) {
        val client = getOkHttpClient(purpose)
        val transportUsed = when (purpose) {
            TrafficPurpose.PROVIDER, TrafficPurpose.STREAM -> {
                if (_vpnState.value == VpnState.CONNECTED) "WireGuard" else "Direct"
            }
            TrafficPurpose.AI_API -> {
                if (_isApiTunnelEnabled.value && _apiTunnelStatus.value == TunnelStatus.CONNECTED) {
                    "Psiphon-over-WARP"
                } else if (_vpnState.value == VpnState.CONNECTED) {
                    "WireGuard-Fallback"
                } else {
                    "Direct"
                }
            }
        }

        var dnsLookupMs = 0L
        var connectMs = 0L
        var tlsMs = 0L
        var ttfbMs = 0L
        var totalMs = 0L
        var isSuccess = false
        var errorMsg: String? = null

        val startTime = System.currentTimeMillis()
        var dnsStart = 0L
        var connectStart = 0L
        var tlsStart = 0L
        var requestSentTime = 0L

        val eventListener = object : EventListener() {
            override fun dnsStart(call: Call, domainName: String) {
                dnsStart = System.currentTimeMillis()
            }
            override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
                dnsLookupMs = (System.currentTimeMillis() - dnsStart).coerceAtLeast(0L)
            }
            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                connectStart = System.currentTimeMillis()
            }
            override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
                connectMs = (System.currentTimeMillis() - connectStart).coerceAtLeast(0L)
            }
            override fun secureConnectStart(call: Call) {
                tlsStart = System.currentTimeMillis()
            }
            override fun secureConnectEnd(call: Call, handshake: Handshake?) {
                tlsMs = (System.currentTimeMillis() - tlsStart).coerceAtLeast(0L)
            }
            override fun requestHeadersEnd(call: Call, request: Request) {
                requestSentTime = System.currentTimeMillis()
            }
            override fun responseHeadersStart(call: Call) {
                ttfbMs = if (requestSentTime > 0) (System.currentTimeMillis() - requestSentTime).coerceAtLeast(0L) else 0L
            }
        }

        val timedClient = client.newBuilder()
            .eventListener(eventListener)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

        val uri = try { URI(targetUrl) } catch (_: Exception) { URI("https://1.1.1.1") }
        val host = uri.host ?: "1.1.1.1"

        try {
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", "AniCore-Diagnostic/1.0")
                .build()

            timedClient.newCall(req).execute().use { response ->
                isSuccess = response.isSuccessful
                val body = response.body?.string().orEmpty()
                totalMs = System.currentTimeMillis() - startTime
                if (ttfbMs == 0L) ttfbMs = totalMs / 2
                addLog("[TrafficManager Diagnostic] purpose=${purpose.name} route=${if (purpose == TrafficPurpose.AI_API) "API" else "PROVIDER"} transport=$transportUsed total=${totalMs}ms dns=${dnsLookupMs}ms connect=${connectMs}ms tls=${tlsMs}ms ttfb=${ttfbMs}ms")
            }
        } catch (e: Exception) {
            totalMs = System.currentTimeMillis() - startTime
            errorMsg = e.message ?: "Probe failed"
            addLog("[TrafficManager Diagnostic] Probe failed for ${purpose.name}: $errorMsg", isError = true)
        }

        val result = RouteTimingResult(
            purpose = purpose,
            targetHost = host,
            dnsLookupMs = dnsLookupMs,
            tcpConnectMs = connectMs,
            tlsHandshakeMs = tlsMs,
            timeToFirstByteMs = ttfbMs,
            totalTimeMs = totalMs,
            isSuccessful = isSuccess,
            transportUsed = transportUsed,
            errorMessage = errorMsg
        )
        _latestTimingResult.value = result
        updateDiagnostics()
        result
    }

    private fun updateDiagnostics(lastError: String? = null, lastRouteError: String? = null) {
        val vpnOn = _vpnState.value == VpnState.CONNECTED
        val advConfig = _aetherAdvancedConfig.value
        val adv = _advancedConfig.value
        val transportDisplay = if (advConfig.isAdvancedModeEnabled) {
            if (advConfig.protocol == AetherProtocol.MASQUE && advConfig.masque.useHttp2) {
                "MASQUE (HTTP/2)"
            } else if (advConfig.protocol == AetherProtocol.MASQUE) {
                "MASQUE (QUIC)"
            } else {
                advConfig.protocol.displayName
            }
        } else {
            "WireGuard"
        }
        val protocolName = if (advConfig.isAdvancedModeEnabled) {
            "$transportDisplay (${advConfig.scanMode.displayName.lowercase()}, ${advConfig.ipMode.displayName})"
        } else {
            "WireGuard (${_scanMode.value.displayName.lowercase()}, IPv4)"
        }

        val provDetails = RouteDetails(
            purpose = TrafficPurpose.PROVIDER,
            targetRouteName = "Provider Route",
            activeTransport = if (vpnOn) transportDisplay else "Direct",
            proxyPort = if (vpnOn) AetherNativeBridge.PROVIDER_PORT else null,
            state = _providerRouteState.value,
            description = "Anime metadata scraping & catalog search"
        )

        val streamDetails = RouteDetails(
            purpose = TrafficPurpose.STREAM,
            targetRouteName = "Stream Route",
            activeTransport = if (vpnOn) transportDisplay else "Direct",
            proxyPort = if (vpnOn) AetherNativeBridge.PROVIDER_PORT else null,
            state = _mediaStreamRouteState.value,
            description = "ExoPlayer video segments & subtitles (Dedicated provider route)"
        )

        val apiTransport = when {
            vpnOn && _isApiTunnelEnabled.value && _apiTunnelStatus.value == TunnelStatus.CONNECTED -> "Psiphon-over-WARP"
            vpnOn -> "$transportDisplay-Fallback"
            else -> "Direct"
        }
        val apiPort = when {
            vpnOn && _isApiTunnelEnabled.value && _apiTunnelStatus.value == TunnelStatus.CONNECTED -> AetherNativeBridge.API_PORT
            vpnOn -> AetherNativeBridge.PROVIDER_PORT
            else -> null
        }
        val apiDetails = RouteDetails(
            purpose = TrafficPurpose.AI_API,
            targetRouteName = "API Route",
            activeTransport = apiTransport,
            proxyPort = apiPort,
            state = _apiRouteState.value,
            description = "Subtitle AI translation models & APIs"
        )

        _diagnosticInfo.value = NetworkDiagnosticInfo(
            vpnState = _vpnState.value,
            providerStatus = _providerTunnelStatus.value,
            apiStatus = _apiTunnelStatus.value,
            providerRouteState = _providerRouteState.value,
            apiRouteState = _apiRouteState.value,
            mediaStreamRouteState = _mediaStreamRouteState.value,
            providerPort = AetherNativeBridge.PROVIDER_PORT,
            apiPort = AetherNativeBridge.API_PORT,
            isCoreRunning = aetherBridge.isProcessRunning(),
            isNativeLibraryLoaded = aetherBridge.isLibraryLoaded(),
            isProviderHttpClientConfigured = providerTunneledClient != null,
            isMediaStreamClientConfigured = streamTunneledClient != null || providerTunneledClient != null,
            isApiHttpClientConfigured = apiTunneledClient != null,
            lastError = lastError ?: _diagnosticInfo.value.lastError,
            lastRouteError = lastRouteError ?: _diagnosticInfo.value.lastRouteError,
            activeProtocol = protocolName,
            activeScanMode = if (adv.isAdvancedModeEnabled) adv.scanMode.displayName.lowercase() else _scanMode.value.displayName.lowercase(),
            perfProfile = if (adv.isAdvancedModeEnabled) "Advanced (${adv.tcpRxBuffer / 1024}KB RX)" else "High Performance (2MB TCP Window)",
            aetherVersion = AetherNativeBridge.AETHER_VERSION,
            aetherCommit = AetherNativeBridge.AETHER_COMMIT,
            nativeBinaryPath = aetherBridge.getAetherBinary()?.absolutePath,
            isPsiphonLayerAvailable = aetherBridge.getPsiphonBinary() != null,
            connectedEdgeEndpoint = _connectedEdge.value,
            wireguardRtt = _wireguardRtt.value,
            psiphonDetail = _psiphonStatus.value,
            logs = _logs.value,
            aetherCoreLogs = _aetherCoreLogs.value,
            providerRouteDetails = provDetails,
            streamRouteDetails = streamDetails,
            apiRouteDetails = apiDetails,
            latestTimingResult = _latestTimingResult.value,
            advancedConfig = adv,
            aetherAdvancedConfig = _aetherAdvancedConfig.value,
            readinessStage = _readinessStage.value,
            lastProxyProbeResult = _lastProxyProbeResult.value,
            tunnelSessionEpoch = activeSessionEpoch.get()
        )
    }

    /**
     * Waits until Aether provider tunnel is verified & clients are attached, or until [timeoutMs] elapses.
     * Returns true immediately if VPN is disabled or already connected & ready.
     */
    suspend fun awaitTunnelReady(timeoutMs: Long = 15_000L): Boolean {
        if (!_isInternalVpnEnabled.value) return true
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!_isInternalVpnEnabled.value) return true
            if (isVpnConnectedForRoutingCheck() && providerTunneledClient != null) return true
            if (_vpnState.value == VpnState.ERROR) return false
            delay(50L)
        }
        return isVpnConnectedForRoutingCheck() && providerTunneledClient != null
    }

    /**
     * Resolves the dedicated OkHttpClient for the explicit traffic purpose.
     * - When Internal VPN is OFF: ALL purposes transparently use [directClient].
     * - When Internal VPN is ON: NEVER silently fall back to [directClient]. If the tunnel is still
     *   connecting, reconnecting, or in ERROR, returns a non-proxied guard client that throws
     *   [TunnelUnavailableException] cleanly instead of bypassing Aether.
     *
     * Core Architectural Rule:
     * TrafficPurpose.PROVIDER and TrafficPurpose.STREAM ALWAYS route through ProviderRoute (WireGuard/MASQUE/etc).
     * Enabling Psiphon over WARP (API tunnel) NEVER affects Provider or Stream traffic.
     */
    fun getOkHttpClient(purpose: TrafficPurpose): OkHttpClient {
        if (!_isInternalVpnEnabled.value) {
            return directClient
        }

        val ready = _vpnState.value == VpnState.CONNECTED &&
            aetherBridge.isProcessRunning() &&
            _providerRouteState.value != RouteState.ROUTE_ERROR

        if (!ready) {
            return buildTunnelUnavailableClient(purpose)
        }

        return when (purpose) {
            TrafficPurpose.PROVIDER -> providerTunneledClient ?: buildTunnelUnavailableClient(purpose)
            TrafficPurpose.STREAM -> streamTunneledClient ?: providerTunneledClient ?: buildTunnelUnavailableClient(purpose)
            TrafficPurpose.AI_API -> {
                if (_isApiTunnelEnabled.value && _apiTunnelStatus.value == TunnelStatus.CONNECTED && _apiRouteState.value != RouteState.ROUTE_ERROR) {
                    apiTunneledClient ?: providerTunneledClient ?: buildTunnelUnavailableClient(purpose)
                } else if (_providerTunnelStatus.value == TunnelStatus.CONNECTED) {
                    // Route through active provider tunnel if API tunnel is disabled or not yet connected
                    providerTunneledClient ?: buildTunnelUnavailableClient(purpose)
                } else {
                    buildTunnelUnavailableClient(purpose)
                }
            }
        }
    }

    /**
     * Clears any in-memory cookies scoped to Miruro (`miruro.cx` / `*.miruro.cx`).
     */
    fun clearMiruroScopedCookies() {
        MiruroScopedCookieJar.sharedStore.clear()
    }

    /**
     * Returns true when Aether VPN is actively connected and routing OkHttp STREAM/PROVIDER
     * traffic through SOCKS5. GeckoView 143 lacks a per-runtime SOCKS5 proxy API, so callers
     * use this to detect potential exit-IP mismatch between GeckoSession and OkHttp.
     */
    fun isVpnConnectedForRoutingCheck(): Boolean {
        return _vpnState.value == VpnState.CONNECTED &&
            aetherBridge.isProcessRunning() &&
            _providerRouteState.value != RouteState.ROUTE_ERROR
    }

    /**
     * Returns true whenever Aether VPN is enabled (including STARTING/CONNECTING/ERROR) or active,
     * so Miruro media/subtitle/download paths stay on the OkHttp Aether-enforced route rather than
     * slipping out directly through GeckoWebExecutor during startup or reconnect races.
     */
    fun shouldBypassGeckoMediaForAether(): Boolean {
        return _isInternalVpnEnabled.value || isVpnConnectedForRoutingCheck()
    }

    private fun notifyMiruroRoutingWarning(vpnConnected: Boolean) {
        runCatching {
            val gecko = MiruroGeckoManager.getInstance(context)
            if (gecko.hasInitializedRuntime()) {
                gecko.updateVpnRoutingMismatchWarning(vpnConnected)
            }
        }
    }

    /**
     * Backward-compatibility wrapper for legacy route types.
     */
    fun getOkHttpClient(route: NetworkRouteType): OkHttpClient {
        return when (route) {
            NetworkRouteType.DIRECT -> directClient
            NetworkRouteType.PROVIDER -> getOkHttpClient(TrafficPurpose.PROVIDER)
            NetworkRouteType.API -> getOkHttpClient(TrafficPurpose.AI_API)
        }
    }
}
