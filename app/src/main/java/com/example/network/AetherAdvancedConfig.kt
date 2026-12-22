package com.example.network

/**
 * Advanced Aether Transport protocols supported by Aether v2.5.0.
 * Note: In v2.5.0, legacy `--protocol warp` maps to WireGuard.
 */
enum class AetherProtocol(val id: String, val flag: String, val displayName: String, val description: String) {
    WIREGUARD("wireguard", "--wireguard", "WireGuard", "Classic high-throughput UDP WireGuard/WARP tunnel"),
    MASQUE("masque", "--masque", "MASQUE", "Encrypted CONNECT-IP over QUIC / HTTP-3 (or HTTP-2)"),
    GOOL("gool", "--gool", "gool", "WireGuard WARP tunnel nested inside MASQUE (NAT64 exit selection)"),
    MIM("mim", "--mim", "MASQUE-in-MASQUE", "Two MASQUE hops with nested tunnels for dual-hop egress");

    companion object {
        fun fromPersistedName(raw: String?): AetherProtocol {
            return when (raw?.trim()?.lowercase()) {
                "masque" -> MASQUE
                "gool", "wiw" -> GOOL
                "mim", "masque-in-masque" -> MIM
                "wireguard", "wg", "warp", null, "" -> WIREGUARD
                else -> runCatching { valueOf(raw.trim().uppercase()) }.getOrDefault(WIREGUARD)
            }
        }
    }
}

/**
 * UDP opener strategy for MASQUE HTTP/3 (QUIC) flows in Aether v2.5.0 (`--opener`).
 * Does not apply to HTTP/2 (TCP).
 */
enum class AetherOpener(val id: String, val displayName: String, val description: String) {
    AUTO("auto", "Auto (STUN + QUIC v2)", "Sends STUN + QUIC v2; scan also tries without STUN"),
    STUN("stun", "STUN Only", "Sends a STUN connectivity check before HTTP/3 traffic"),
    QUIC_V2("quic-v2", "QUIC v2 Only", "Sends a QUIC v2 version-negotiation bait packet first"),
    OFF("off", "Off", "Sends no opener packets before HTTP/3 handshake");

    companion object {
        fun fromPersistedName(raw: String?): AetherOpener? {
            return when (raw?.trim()?.lowercase()) {
                "auto" -> AUTO
                "stun" -> STUN
                "quic-v2", "quic_v2" -> QUIC_V2
                "off", "none" -> OFF
                null, "" -> null
                else -> runCatching { valueOf(raw.trim().uppercase()) }.getOrNull()
            }
        }
    }
}

/**
 * Supported built-in public NAT64 country codes in Aether v2.5.0 (`aether/src/nat64.rs`).
 */
val SUPPORTED_NAT64_COUNTRIES: List<String> = listOf("NL", "GB", "FI", "US")

/**
 * IP version scanning & connection selection.
 */
enum class AetherIpMode(val id: String, val flag: String, val displayName: String) {
    V4("v4", "-4", "IPv4 Only"),
    V6("v6", "-6", "IPv6 Only"),
    DUAL("dual", "--dual", "Dual Stack (IPv4 + IPv6)")
}

/**
 * Obfuscation / Noize profiles supported by Aether v2.5.0.
 */
enum class AetherNoizeProfile(val id: String, val displayName: String, val description: String) {
    OFF("off", "Off", "Standard protocol framing without synthetic padding"),
    LIGHT("light", "Light", "Minimal padding injection for low latency"),
    FIREWALL("firewall", "Firewall", "Balanced pattern padding for standard stateful firewalls"),
    BALANCED("balanced", "Balanced", "Moderate statistical jitter and padding (recommended)"),
    GFW("gfw", "GFW", "Heavy packet dispersion and handshake transformation"),
    AGGRESSIVE("aggressive", "Aggressive", "Maximum entropy noise and fragment scattering")
}

/**
 * Resource / performance profile for Aether Rust runtime.
 */
enum class AetherPerfProfile(val id: String, val flag: String, val displayName: String) {
    AUTO("auto", "", "Auto-detect (System RAM & CPU)"),
    LOW("low", "--perf low", "Low (Energy saving / Low RAM)"),
    MEDIUM("medium", "--perf medium", "Medium (Standard mobile usage)"),
    HIGH("high", "--perf high", "High (Maximum throughput & TCP window)")
}

/**
 * Log level for the Aether native core.
 */
enum class AetherLogLevel(val id: String, val flag: String, val displayName: String) {
    ERROR("error", "--log-level error", "Error"),
    WARN("warn", "--log-level warn", "Warn"),
    INFO("info", "--log-level info", "Info (Default)"),
    DEBUG("debug", "--log-level debug", "Debug (Troubleshooting)"),
    TRACE("trace", "--log-level trace", "Trace (Full packet internals)")
}

/**
 * Presets for Advanced Aether Configuration.
 */
enum class AetherPreset(val displayName: String, val description: String) {
    DEFAULT("Default", "Standard working AniCore configuration: WireGuard IPv4 Balanced"),
    PERFORMANCE("Performance", "Turbo scan, 4MB TCP buffer, minimal keepalive, high throughput"),
    COMPATIBILITY("Compatibility", "Thorough scan, GFW noize obfuscation, HTTP/2 MASQUE fallback"),
    CUSTOM("Custom", "Custom user-defined transport parameters")
}

/**
 * Validates an optional IP:PORT or [IPv6]:PORT string with valid port range 1..65535.
 */
internal fun isValidEndpointFormat(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return true
    if (trimmed.startsWith("[")) {
        val closeIdx = trimmed.indexOf(']')
        if (closeIdx <= 1 || closeIdx + 2 > trimmed.length || trimmed[closeIdx + 1] != ':') return false
        val ipv6Host = trimmed.substring(1, closeIdx)
        val port = trimmed.substring(closeIdx + 2).toIntOrNull() ?: return false
        return ipv6Host.contains(':') && !ipv6Host.any { it.isWhitespace() } && port in 1..65535
    }
    val parts = trimmed.split(":")
    if (parts.size != 2) return false
    val host = parts[0].trim()
    val port = parts[1].trim().toIntOrNull() ?: return false
    if (port !in 1..65535) return false
    val octets = host.split(".")
    if (octets.size != 4) return false
    return octets.all { seg ->
        val num = seg.toIntOrNull()
        num != null && num in 0..255
    }
}

/**
 * Validates a positive integer ("16") or inclusive range ("16-32") with min <= max.
 */
internal fun isValidPositiveRangeSpec(raw: String, maxAllowed: Int): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    val parts = trimmed.split("-")
    return when (parts.size) {
        1 -> {
            val v = parts[0].toIntOrNull() ?: return false
            v in 1..maxAllowed
        }
        2 -> {
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            a in 1..b && b <= maxAllowed
        }
        else -> false
    }
}

internal fun isValidSniHostname(raw: String): Boolean {
    val trimmed = raw.trim().removeSuffix(".")
    if (trimmed.isEmpty()) return false
    if (trimmed.length > 253) return false
    if (trimmed.any { it.isWhitespace() } || trimmed.contains('/') || trimmed.contains(':') || trimmed.contains(',')) return false
    if (trimmed.endsWith('.') || !trimmed.contains('.')) return false
    // Reject bare IPv4 literals
    val ipv4 = trimmed.split(".")
    if (ipv4.size == 4 && ipv4.all { seg -> seg.toIntOrNull()?.let { it in 0..255 } == true }) return false
    val labels = trimmed.split('.')
    return labels.all { label ->
        label.isNotEmpty() && label.length <= 63 &&
            !label.startsWith('-') && !label.endsWith('-') &&
            label.all { it.isLetterOrDigit() || it == '-' }
    }
}

/**
 * Validates Aether v2.5.0 `--masque-sni`: empty (uses core default auto), standalone `auto`,
 * single domain name, or comma-separated list of domain names (`auto` cannot be mixed).
 */
internal fun isValidMasqueSniList(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.equals("auto", ignoreCase = true)) return true
    val pieces = trimmed.split(",").map { it.trim() }
    if (pieces.any { it.isEmpty() }) return false
    if (pieces.any { it.equals("auto", ignoreCase = true) }) return false
    return pieces.all { isValidSniHostname(it) }
}

internal fun normalizeMasqueSniList(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.equals("auto", ignoreCase = true)) return "auto"
    return trimmed.split(",")
        .map { it.trim().removeSuffix(".") }
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString(",")
}

/**
 * Validates an IPv6 address or `/96` prefix as accepted by Aether v2.5.0 `nat64::parse_prefix`.
 */
internal fun isValidIpv6Nat64Prefix(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    val slashIdx = trimmed.indexOf('/')
    val addrPart = if (slashIdx >= 0) {
        val lenPart = trimmed.substring(slashIdx + 1).trim()
        if (lenPart != "96") return false
        trimmed.substring(0, slashIdx).trim()
    } else {
        trimmed
    }
    val bareAddr = addrPart.removePrefix("[").removeSuffix("]")
    if (bareAddr.isEmpty() || !bareAddr.contains(':') || bareAddr.contains('%') || bareAddr.any { it.isWhitespace() }) {
        return false
    }
    // Validate IPv6 syntax strictly via Inet6Address check without DNS lookups
    if (!bareAddr.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) return false
    val doubleColonCount = Regex("::").findAll(bareAddr).count()
    if (doubleColonCount > 1) return false
    val groups = bareAddr.split(":").filter { it.isNotEmpty() }
    if (groups.any { it.length > 4 }) return false
    return if (doubleColonCount == 1) groups.size <= 7 else groups.size == 8
}

/**
 * Validates Aether v2.5.0 `--nat64`: empty/`auto`, `off`, or comma-separated list of
 * built-in country codes (`NL`, `GB`, `FI`, `US`) and/or IPv6 `/96` prefixes.
 */
internal fun isValidNat64Spec(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.equals("auto", ignoreCase = true) || trimmed.equals("off", ignoreCase = true)) {
        return true
    }
    val items = trimmed.split(",").map { it.trim() }
    if (items.any { it.isEmpty() }) return false
    return items.all { item ->
        if (item.length == 2 && item.all { it in 'a'..'z' || it in 'A'..'Z' }) {
            item.uppercase() in SUPPORTED_NAT64_COUNTRIES
        } else {
            isValidIpv6Nat64Prefix(item)
        }
    }
}

internal fun normalizeNat64Spec(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.equals("auto", ignoreCase = true)) return "auto"
    if (trimmed.equals("off", ignoreCase = true)) return "off"
    return trimmed.split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { item ->
            if (item.length == 2 && item.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                item.uppercase()
            } else {
                val bare = item.removePrefix("[").removeSuffix("]")
                if (bare.contains('/')) bare else "$bare/96"
            }
        }
        .distinct()
        .joinToString(",")
}

internal fun isHandshakeViaRegion(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.length == 2 && trimmed.all { it in 'a'..'z' || it in 'A'..'Z' }
}

/**
 * Validates Aether v2.5.0 `--handshake-via`: empty, 2-letter region code (e.g. `DE`),
 * or a `socks5://` / `socks5h://` / `http://` proxy URL with host and valid port.
 */
internal fun isValidHandshakeVia(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return true
    if (isHandshakeViaRegion(trimmed)) return true
    val lower = trimmed.lowercase()
    if (!lower.startsWith("socks5://") && !lower.startsWith("socks5h://") && !lower.startsWith("http://")) {
        return false
    }
    val afterScheme = trimmed.substringAfter("://")
    if (afterScheme.isEmpty() || afterScheme.any { it.isWhitespace() }) return false
    val hostPortPart = afterScheme.substringAfterLast('@').substringBefore('/')
    if (hostPortPart.isEmpty()) return false
    return if (hostPortPart.startsWith("[")) {
        val close = hostPortPart.indexOf(']')
        if (close <= 1 || close + 2 > hostPortPart.length || hostPortPart[close + 1] != ':') return false
        val port = hostPortPart.substring(close + 2).toIntOrNull() ?: return false
        port in 1..65535
    } else {
        val host = hostPortPart.substringBeforeLast(':', "")
        val portStr = hostPortPart.substringAfterLast(':', "")
        val port = portStr.toIntOrNull() ?: return false
        host.isNotEmpty() && port in 1..65535
    }
}

internal fun isValidDnsList(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return true
    val tokens = trimmed.split(",").map { it.trim() }
    if (tokens.any { it.isEmpty() || it.any { ch -> ch.isWhitespace() } }) return false
    return tokens.all { token ->
        val ipv4 = token.split(".")
        (ipv4.size == 4 && ipv4.all { seg -> seg.toIntOrNull()?.let { it in 0..255 } == true }) ||
            (token.contains(':') && token.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' })
    }
}

/**
 * Sub-config for WireGuard transport.
 */
data class WireGuardSettings(
    val keepaliveSecs: Int = 5,
    val noProfileRetry: Boolean = false,
    val dataCheck: Boolean = true,
    val validateSecs: Int = 10,
    val reconnectSecs: Int = 2,
    val endpointCooldownSecs: Int = 300,
    val peerOverride: String = "" // e.g. 162.159.192.1:2408
) {
    fun validate(): String? {
        if (keepaliveSecs < 1 || keepaliveSecs > 120) return "WireGuard keepalive must be between 1 and 120 seconds"
        if (validateSecs < 1 || validateSecs > 60) return "Validation timeout must be between 1 and 60 seconds"
        if (reconnectSecs < 1 || reconnectSecs > 60) return "Reconnect delay must be between 1 and 60 seconds"
        if (endpointCooldownSecs < 10 || endpointCooldownSecs > 3600) return "Endpoint cooldown must be between 10 and 3600 seconds"
        if (!isValidEndpointFormat(peerOverride)) {
            return "WireGuard peer override must be in format 'IP:PORT' or '[IPv6]:PORT' (e.g. 162.159.192.1:2408)"
        }
        return null
    }
}

/**
 * Sub-config for MASQUE transport (Aether v2.5.0).
 */
data class MasqueSettings(
    val useHttp2: Boolean = false,
    val opener: AetherOpener = AetherOpener.AUTO,
    val handshakeVia: String = "", // Optional: 2-letter region (e.g. DE) or socks5:// / http:// proxy URL (H3 & IPv4/Dual only)
    val dataCheck: Boolean = true,
    val validateSecs: Int = 10,
    val startupSecs: Int = 30,
    val reconnectSecs: Int = 2,
    val h2Fragmentation: Boolean = true,
    val h2FragmentSize: String = "16-32",
    val h2FragmentDelayMs: String = "2-10",
    val h2PeerOverride: String = "",
    val peerOverride: String = "",
    val masqueSni: String = "", // Empty = core default auto; or single domain, comma-separated list, or "auto"
    val customDns: String = "" // comma-separated resolvers inside tunnel, e.g. 1.1.1.1,1.0.0.1
) {
    fun validate(): String? {
        if (validateSecs < 1 || validateSecs > 60) return "MASQUE validation timeout must be between 1 and 60s"
        if (startupSecs < 5 || startupSecs > 120) return "MASQUE startup timeout must be between 5 and 120s"
        if (reconnectSecs < 1 || reconnectSecs > 60) return "MASQUE reconnect delay must be between 1 and 60s"
        if (useHttp2 && h2Fragmentation) {
            if (!isValidPositiveRangeSpec(h2FragmentSize, maxAllowed = 1400)) {
                return "Fragment size must be a positive number or range like '16-32'"
            }
            if (!isValidPositiveRangeSpec(h2FragmentDelayMs, maxAllowed = 5000)) {
                return "Fragment delay must be a positive number or range like '2-10'"
            }
        }
        if (!isValidEndpointFormat(h2PeerOverride)) {
            return "MASQUE HTTP/2 peer override must be in format 'IP:PORT' or '[IPv6]:PORT'"
        }
        if (!isValidEndpointFormat(peerOverride)) {
            return "MASQUE QUIC peer override must be in format 'IP:PORT' or '[IPv6]:PORT'"
        }
        if (!isValidMasqueSniList(masqueSni)) {
            return "MASQUE SNI must be 'auto', a valid domain name, or a comma-separated list of domain names"
        }
        if (!isValidHandshakeVia(handshakeVia)) {
            return "Handshake Via must be a 2-letter region (e.g. DE) or a socks5:// / http:// proxy URL with port"
        }
        if (!isValidDnsList(customDns)) {
            return "Custom DNS resolvers must be comma-separated IPs (e.g. 1.1.1.1,1.0.0.1)"
        }
        return null
    }
}

/**
 * Sub-config for gool / nested transport (Aether v2.5.0).
 */
data class GoolSettings(
    val classicMode: Boolean = false, // false = WireGuard in MASQUE; true = WireGuard in WireGuard
    val nat64: String = "auto", // auto | off | NL,GB,FI,US | IPv6 /96 prefixes (non-classic gool only)
    val innerPeer: String = "",
    val outerPeer: String = ""
) {
    fun validate(): String? {
        if (!isValidEndpointFormat(innerPeer)) {
            return "gool inner peer must be in format 'IP:PORT' or '[IPv6]:PORT'"
        }
        if (!isValidEndpointFormat(outerPeer)) {
            return "gool outer peer must be in format 'IP:PORT' or '[IPv6]:PORT'"
        }
        if (innerPeer.isNotBlank() && outerPeer.isNotBlank() && innerPeer.trim() == outerPeer.trim()) {
            return "gool outer and inner endpoints must point to different endpoints"
        }
        if (!isValidNat64Spec(nat64)) {
            return "NAT64 must be 'auto', 'off', countries from NL/GB/FI/US (use GB for UK), or IPv6 /96 prefixes"
        }
        return null
    }
}

/**
 * Sub-config for MASQUE-in-MASQUE dual-hop nested transport.
 */
data class MimSettings(
    val outerPeer: String = "",
    val innerPeer: String = ""
) {
    fun validate(): String? {
        if (!isValidEndpointFormat(outerPeer)) {
            return "MIM outer peer must be in format 'IP:PORT' or '[IPv6]:PORT'"
        }
        if (!isValidEndpointFormat(innerPeer)) {
            return "MIM inner peer must be in format 'IP:PORT' or '[IPv6]:PORT'"
        }
        if (outerPeer.isNotBlank() && innerPeer.isNotBlank() && outerPeer.trim() == innerPeer.trim()) {
            return "MIM outer and inner endpoints must point to different endpoints"
        }
        return null
    }
}

/**
 * Sub-config for Network & Proxy endpoints.
 */
data class NetworkProxySettings(
    val routeSniffing: Boolean = true,
    val sniffTimeoutMs: Int = 400,
    val tcpConnectTimeoutSecs: Int = 30,
    val halfCloseSecs: Int = 30
) {
    fun validate(): String? {
        if (sniffTimeoutMs < 50 || sniffTimeoutMs > 5000) return "Route sniff timeout must be between 50 and 5000ms"
        if (tcpConnectTimeoutSecs < 5 || tcpConnectTimeoutSecs > 120) return "TCP connect timeout must be between 5 and 120s"
        if (halfCloseSecs < 5 || halfCloseSecs > 300) return "TCP half-close grace must be between 5 and 300s"
        return null
    }
}

/**
 * Sub-config for Performance & Netstack tuning.
 */
data class PerformanceSettings(
    val perfProfile: AetherPerfProfile = AetherPerfProfile.HIGH,
    val tcpRxBuffer: Int = 2097152, // 2MB
    val tcpTxBuffer: Int = 524288,  // 512KB
    val maxClients: Int = 1024,
    val tcpKeepaliveSecs: Int = 60
) {
    fun validate(): String? {
        if (tcpRxBuffer < 65536 || tcpRxBuffer > 16777216) return "TCP RX buffer must be between 64KB and 16MB"
        if (tcpTxBuffer < 65536 || tcpTxBuffer > 8388608) return "TCP TX buffer must be between 64KB and 8MB"
        if (maxClients < 64 || maxClients > 8192) return "Max clients must be between 64 and 8192"
        if (tcpKeepaliveSecs < 5 || tcpKeepaliveSecs > 600) return "TCP keepalive must be between 5 and 600s"
        return null
    }
}

/**
 * Authoritative Model for Advanced Aether Configuration.
 */
data class AetherAdvancedConfig(
    val isAdvancedModeEnabled: Boolean = false,
    val preset: AetherPreset = AetherPreset.DEFAULT,
    val protocol: AetherProtocol = AetherProtocol.WIREGUARD,
    val ipMode: AetherIpMode = AetherIpMode.V4,
    val scanMode: AetherScanMode = AetherScanMode.BALANCED,
    val noizeProfile: AetherNoizeProfile = AetherNoizeProfile.OFF,
    val quickReconnect: Boolean = true,
    val logLevel: AetherLogLevel = AetherLogLevel.INFO,
    val wireGuard: WireGuardSettings = WireGuardSettings(),
    val masque: MasqueSettings = MasqueSettings(),
    val gool: GoolSettings = GoolSettings(),
    val mim: MimSettings = MimSettings(),
    val networkProxy: NetworkProxySettings = NetworkProxySettings(),
    val performance: PerformanceSettings = PerformanceSettings(),
    // Psiphon API-tunnel layer parameters (for secondary tunnel)
    val psiphonMode: String = "auto",
    val psiphonRegion: String = "",
    val psiphonCdnSets: String = ""
) {
    /**
     * Converts to backward-compatible legacy [AdvancedAetherConfig] struct.
     */
    fun toLegacy(): AdvancedAetherConfig {
        return AdvancedAetherConfig(
            transport = protocol.id,
            ipMode = ipMode.id,
            scanMode = scanMode,
            noizeProfile = noizeProfile.id,
            keepaliveSecs = wireGuard.keepaliveSecs,
            tcpRxBuffer = performance.tcpRxBuffer,
            tcpTxBuffer = performance.tcpTxBuffer,
            quickReconnect = quickReconnect,
            psiphonMode = psiphonMode,
            psiphonRegion = psiphonRegion,
            psiphonCdnSets = psiphonCdnSets,
            isAdvancedModeEnabled = isAdvancedModeEnabled
        )
    }

    fun validate(): String? {
        val wgErr = wireGuard.validate()
        if (wgErr != null) return wgErr

        val masqueErr = masque.validate()
        if (masqueErr != null) return masqueErr

        val goolErr = gool.validate()
        if (goolErr != null) return goolErr

        val mimErr = mim.validate()
        if (mimErr != null) return mimErr

        val netErr = networkProxy.validate()
        if (netErr != null) return netErr

        val perfErr = performance.validate()
        if (perfErr != null) return perfErr

        val normalizedPsiphonMode = psiphonMode.trim().lowercase()
        if (normalizedPsiphonMode !in setOf("auto", "cdn", "direct")) {
            return "Psiphon API tunnel mode must be 'auto', 'cdn', or 'direct'"
        }
        val regionTrimmed = psiphonRegion.trim()
        if (regionTrimmed.isNotEmpty() && (regionTrimmed.length != 2 || !regionTrimmed.all { it in 'a'..'z' || it in 'A'..'Z' })) {
            return "Psiphon region must be a 2-letter country code (e.g. US, DE) or blank for automatic"
        }
        if (psiphonCdnSets.isNotBlank()) {
            val sets = psiphonCdnSets.trim().split(",").map { it.trim() }
            if (sets.any { it.isEmpty() || it.any { ch -> ch.isWhitespace() } }) {
                return "Psiphon CDN sets must be comma-separated identifiers (e.g. cloudflare,fastly)"
            }
        }

        // Cross-field checks for Aether v2.5.0 --handshake-via
        if (masque.handshakeVia.isNotBlank()) {
            val carriesMasque = protocol == AetherProtocol.MASQUE ||
                protocol == AetherProtocol.MIM ||
                (protocol == AetherProtocol.GOOL && !gool.classicMode)
            if (!carriesMasque) {
                return "Handshake Via requires MASQUE, gool (MASQUE), or MIM — not available for ${protocol.displayName}"
            }
            if (masque.useHttp2) {
                return "Handshake Via is HTTP/3 (QUIC) only and cannot be combined with HTTP/2"
            }
            if (ipMode == AetherIpMode.V6) {
                return "Handshake Via requires IPv4 gateways and cannot be used with IPv6 Only"
            }
            if (protocol == AetherProtocol.MASQUE && masque.peerOverride.trim().startsWith("[")) {
                return "Handshake Via requires an IPv4 MASQUE gateway, not an IPv6 peer"
            }
            if (protocol == AetherProtocol.MIM && mim.outerPeer.trim().startsWith("[")) {
                return "Handshake Via requires an IPv4 MIM outer gateway, not an IPv6 peer"
            }
            if (protocol == AetherProtocol.GOOL && !gool.classicMode && gool.outerPeer.trim().startsWith("[")) {
                return "Handshake Via requires an IPv4 gool outer gateway, not an IPv6 peer"
            }
        }

        return null
    }

    companion object {
        fun defaultPreset(): AetherAdvancedConfig {
            return AetherAdvancedConfig(
                isAdvancedModeEnabled = false,
                preset = AetherPreset.DEFAULT,
                protocol = AetherProtocol.WIREGUARD,
                ipMode = AetherIpMode.V4,
                scanMode = AetherScanMode.BALANCED,
                noizeProfile = AetherNoizeProfile.OFF,
                quickReconnect = true,
                logLevel = AetherLogLevel.INFO,
                wireGuard = WireGuardSettings(keepaliveSecs = 5),
                masque = MasqueSettings(),
                gool = GoolSettings(),
                mim = MimSettings(),
                networkProxy = NetworkProxySettings(),
                performance = PerformanceSettings(
                    perfProfile = AetherPerfProfile.HIGH,
                    tcpRxBuffer = 2097152,
                    tcpTxBuffer = 524288
                )
            )
        }

        fun performancePreset(): AetherAdvancedConfig {
            return AetherAdvancedConfig(
                isAdvancedModeEnabled = true,
                preset = AetherPreset.PERFORMANCE,
                protocol = AetherProtocol.WIREGUARD,
                ipMode = AetherIpMode.V4,
                scanMode = AetherScanMode.TURBO,
                noizeProfile = AetherNoizeProfile.OFF,
                quickReconnect = true,
                logLevel = AetherLogLevel.INFO,
                wireGuard = WireGuardSettings(keepaliveSecs = 3),
                masque = MasqueSettings(),
                gool = GoolSettings(),
                mim = MimSettings(),
                networkProxy = NetworkProxySettings(),
                performance = PerformanceSettings(
                    perfProfile = AetherPerfProfile.HIGH,
                    tcpRxBuffer = 4194304, // 4MB
                    tcpTxBuffer = 1048576, // 1MB
                    maxClients = 2048
                )
            )
        }

        fun compatibilityPreset(): AetherAdvancedConfig {
            return AetherAdvancedConfig(
                isAdvancedModeEnabled = true,
                preset = AetherPreset.COMPATIBILITY,
                protocol = AetherProtocol.MASQUE,
                ipMode = AetherIpMode.V4,
                scanMode = AetherScanMode.THOROUGH,
                noizeProfile = AetherNoizeProfile.GFW,
                quickReconnect = false,
                logLevel = AetherLogLevel.DEBUG,
                wireGuard = WireGuardSettings(),
                masque = MasqueSettings(
                    useHttp2 = true,
                    h2Fragmentation = true,
                    h2FragmentSize = "16-32",
                    h2FragmentDelayMs = "2-10"
                ),
                gool = GoolSettings(),
                mim = MimSettings(),
                networkProxy = NetworkProxySettings(),
                performance = PerformanceSettings(
                    perfProfile = AetherPerfProfile.MEDIUM,
                    tcpRxBuffer = 1048576,
                    tcpTxBuffer = 262144
                )
            )
        }
    }
}
