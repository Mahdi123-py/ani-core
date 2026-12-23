package com.example.network

import java.io.IOException

enum class VpnState {
    DISABLED,
    STARTING,
    CONNECTING,
    CONNECTED,
    STOPPING,
    DISCONNECTED,
    ERROR
}

enum class TunnelStatus {
    DISABLED,
    CONNECTING,
    CONNECTED,
    ERROR
}

enum class RouteState {
    NOT_CONFIGURED,
    ROUTE_READY,
    ROUTE_ACTIVE,
    ROUTE_ERROR
}

enum class ProxyReadinessStage {
    IDLE,
    PROCESS_STARTED,
    TUNNEL_ESTABLISHED,
    SOCKS_LISTENER_OPEN,
    SOCKS_HANDSHAKE_OK,
    PROXY_HTTP_VERIFIED,
    FAILED
}

enum class ProxyFailureKind {
    NONE,
    PROXY_CONNECT_FAILED,
    SOCKS_HANDSHAKE_FAILED,
    DNS_FAILED,
    REMOTE_CONNECT_FAILED,
    TLS_FAILED,
    HTTP_ERROR,
    TIMEOUT
}

data class ProxyProbeResult(
    val stage: ProxyReadinessStage,
    val failureKind: ProxyFailureKind = ProxyFailureKind.NONE,
    val host: String,
    val port: Int,
    val tcpConnectMs: Long = 0L,
    val handshakeMs: Long = 0L,
    val httpMs: Long = 0L,
    val totalMs: Long = 0L,
    val httpCode: Int? = null,
    val errorMessage: String? = null
) {
    val isReady: Boolean
        get() = stage == ProxyReadinessStage.PROXY_HTTP_VERIFIED && failureKind == ProxyFailureKind.NONE
}

class TunnelUnavailableException(
    val reason: String,
    val vpnState: VpnState,
    val routeState: RouteState,
    val purpose: TrafficPurpose
) : IOException("Aether VPN is enabled but unavailable for $purpose (vpnState=$vpnState, routeState=$routeState): $reason")

enum class TrafficPurpose {
    PROVIDER,
    STREAM,
    AI_API
}

enum class NetworkRouteType {
    DIRECT,
    PROVIDER,
    API
}

data class RouteDetails(
    val purpose: TrafficPurpose,
    val targetRouteName: String,
    val activeTransport: String,
    val proxyPort: Int?,
    val state: RouteState = RouteState.NOT_CONFIGURED,
    val description: String = ""
)

data class RouteTimingResult(
    val purpose: TrafficPurpose,
    val targetHost: String,
    val dnsLookupMs: Long,
    val tcpConnectMs: Long,
    val tlsHandshakeMs: Long,
    val timeToFirstByteMs: Long,
    val totalTimeMs: Long,
    val isSuccessful: Boolean,
    val transportUsed: String,
    val errorMessage: String? = null
)

data class AdvancedAetherConfig(
    val transport: String = "wireguard", // wireguard, masque, gool, mim
    val ipMode: String = "v4",           // v4, v6, dual
    val scanMode: AetherScanMode = AetherScanMode.BALANCED,
    val noizeProfile: String = "off",    // off, light, balanced, firewall, gfw, aggressive
    val keepaliveSecs: Int = 5,
    val tcpRxBuffer: Int = 2097152,      // 2MB
    val tcpTxBuffer: Int = 524288,       // 512KB
    val quickReconnect: Boolean = true,
    val psiphonMode: String = "auto",    // auto, cdn, direct
    val psiphonRegion: String = "",      // e.g. "US", "DE" or empty for auto
    val psiphonCdnSets: String = "",     // e.g. "cloudflare,fastly"
    val isAdvancedModeEnabled: Boolean = false
) {
    fun validate(): String? {
        if (keepaliveSecs < 1 || keepaliveSecs > 120) return "Keepalive interval must be between 1 and 120 seconds"
        if (tcpRxBuffer < 65536 || tcpRxBuffer > 16777216) return "TCP RX window must be between 64KB and 16MB"
        if (tcpTxBuffer < 65536 || tcpTxBuffer > 8388608) return "TCP TX window must be between 64KB and 8MB"
        val normalizedPsiphonMode = psiphonMode.trim().lowercase()
        if (normalizedPsiphonMode !in setOf("auto", "cdn", "direct")) {
            return "Psiphon API mode must be auto, cdn, or direct"
        }
        return null
    }
}

enum class AetherScanMode(val flag: String, val displayName: String, val description: String) {
    BALANCED("--balanced", "Balanced", "Tests candidates and selects lowest latency edge"),
    TURBO("--turbo", "Turbo", "Connects to first responding edge (fast startup)"),
    THOROUGH("--thorough", "Thorough", "Sweeps wide IP ranges when restricted"),
    VERIFIED("--verified", "Verified", "Probes verified Cloudflare ranges for filtered networks"),
    IRONCLAD("--ironclad", "Ironclad", "Deep multi-subnet sweep when standard ranges fail")
}

data class NetworkLogEntry(
    val timestamp: String,
    val message: String,
    val isError: Boolean = false,
    val source: String = "AniCore",
    val level: String = "INFO"
)

data class NetworkDiagnosticInfo(
    val vpnState: VpnState = VpnState.DISABLED,
    val providerStatus: TunnelStatus = TunnelStatus.DISABLED,
    val apiStatus: TunnelStatus = TunnelStatus.DISABLED,
    val providerRouteState: RouteState = RouteState.NOT_CONFIGURED,
    val apiRouteState: RouteState = RouteState.NOT_CONFIGURED,
    val mediaStreamRouteState: RouteState = RouteState.NOT_CONFIGURED,
    val providerPort: Int = 1819,
    val apiPort: Int = 1821,
    val isCoreRunning: Boolean = false,
    val isNativeLibraryLoaded: Boolean = true,
    val isProviderHttpClientConfigured: Boolean = false,
    val isMediaStreamClientConfigured: Boolean = false,
    val isApiHttpClientConfigured: Boolean = false,
    val lastError: String? = null,
    val lastRouteError: String? = null,
    val activeProtocol: String = "WireGuard (balanced, IPv4)",
    val activeScanMode: String = "balanced",
    val perfProfile: String = "High Performance (2MB TCP Window)",
    val aetherVersion: String = AetherNativeBridge.AETHER_VERSION,
    val aetherCommit: String = AetherNativeBridge.AETHER_COMMIT,
    val nativeBinaryPath: String? = null,
    val isPsiphonLayerAvailable: Boolean = false,
    val connectedEdgeEndpoint: String? = null,
    val wireguardRtt: String? = null,
    val psiphonDetail: String? = null,
    val logs: List<NetworkLogEntry> = emptyList(),
    val aetherCoreLogs: List<NetworkLogEntry> = emptyList(),
    val providerRouteDetails: RouteDetails = RouteDetails(TrafficPurpose.PROVIDER, "Provider Route", "Direct", null, RouteState.NOT_CONFIGURED, "Anime metadata scraping & catalog search"),
    val streamRouteDetails: RouteDetails = RouteDetails(TrafficPurpose.STREAM, "Stream Route", "Direct", null, RouteState.NOT_CONFIGURED, "ExoPlayer video segments & subtitles"),
    val apiRouteDetails: RouteDetails = RouteDetails(TrafficPurpose.AI_API, "API Route", "Direct", null, RouteState.NOT_CONFIGURED, "Subtitle AI translation models & APIs"),
    val latestTimingResult: RouteTimingResult? = null,
    val advancedConfig: AdvancedAetherConfig = AdvancedAetherConfig(),
    val aetherAdvancedConfig: AetherAdvancedConfig = AetherAdvancedConfig(),
    val readinessStage: ProxyReadinessStage = ProxyReadinessStage.IDLE,
    val lastProxyProbeResult: ProxyProbeResult? = null,
    val tunnelSessionEpoch: Long = 0L
)

