package com.example.network

import java.io.File

/**
 * Maps typed [AetherAdvancedConfig] into exact CLI arguments and environment variables
 * supported by Aether v2.5.0.
 */
object AetherConfigMapper {

    data class MappedExecutionConfig(
        val commandArgs: List<String>,
        val environmentVars: Map<String, String>
    )

    fun mapToExecution(
        aetherBinaryPath: String,
        configFile: File,
        providerPort: Int,
        apiPort: Int,
        enableApiTunnel: Boolean,
        psiphonBinary: File?,
        psiphonDir: File,
        config: AetherAdvancedConfig,
        basicScanMode: AetherScanMode,
        nativeLibDir: File? = null,
        providerHttpPort: Int? = null
    ): MappedExecutionConfig {
        val args = mutableListOf<String>()
        val env = mutableMapOf<String, String>()

        args.add(aetherBinaryPath)

        // 1. Base SOCKS5 bind and Config file
        args.addAll(listOf("--bind", "127.0.0.1:$providerPort"))
        args.addAll(listOf("--config", configFile.absolutePath))
        if (nativeLibDir != null) {
            args.addAll(listOf("--native-lib-dir", nativeLibDir.absolutePath))
            env["AETHER_NATIVE_LIB_DIR"] = nativeLibDir.absolutePath
        }

        if (!config.isAdvancedModeEnabled) {
            // Basic Mode: Safe defaults (WireGuard, IPv4, Basic Scan, 5s keepalive)
            args.add("--wireguard")
            args.add(basicScanMode.flag)
            args.add("-4")
            args.addAll(listOf("--keepalive", "5"))
            args.add("--quick-reconnect")

            env["AETHER_PERF_PROFILE"] = "high"
            env["AETHER_NETSTACK_TCP_RX"] = "2097152"
            env["AETHER_NETSTACK_TCP_TX"] = "524288"
            env["AETHER_LOG_LEVEL"] = "info"
            env["RUST_LOG"] = "info,aether=debug"
        } else {
            // Advanced Mode: Map fine-grained parameters to Aether v2.5.0 CLI & Env

            // Protocol
            args.add(config.protocol.flag)

            // IP Mode
            args.add(config.ipMode.flag)

            // Scan Mode
            args.add(config.scanMode.flag)

            // Obfuscation / Noize (always pass explicit profile, including "off", so core does not fall back to default "balanced"/"firewall")
            args.addAll(listOf("--noize", config.noizeProfile.id))

            // Quick Reconnect
            if (config.quickReconnect) {
                args.add("--quick-reconnect")
            } else {
                args.add("--no-quick-reconnect")
            }

            // Log Level
            if (config.logLevel != AetherLogLevel.INFO) {
                args.addAll(listOf("--log-level", config.logLevel.id))
            }

            // Protocol-specific parameters:
            when (config.protocol) {
                AetherProtocol.WIREGUARD -> {
                    val wg = config.wireGuard
                    args.addAll(listOf("--keepalive", wg.keepaliveSecs.toString()))
                    if (wg.noProfileRetry) {
                        args.add("--no-profile-retry")
                    }
                    if (!wg.dataCheck) {
                        args.add("--no-data-check")
                    }
                    args.addAll(listOf("--validate-secs", wg.validateSecs.toString()))
                    args.addAll(listOf("--reconnect-secs", wg.reconnectSecs.toString()))
                    if (wg.peerOverride.isNotBlank()) {
                        args.addAll(listOf("--peer", wg.peerOverride.trim()))
                    }
                    env["AETHER_WG_ENDPOINT_COOLDOWN_SECS"] = wg.endpointCooldownSecs.toString()
                }

                AetherProtocol.MASQUE -> {
                    appendMasqueCarrierArgs(
                        args = args,
                        env = env,
                        m = config.masque,
                        ipMode = config.ipMode,
                        includeCarrierPeers = true
                    )
                }

                AetherProtocol.GOOL -> {
                    val g = config.gool
                    if (g.classicMode) {
                        args.add("--gool-classic")
                        if (g.innerPeer.isNotBlank()) {
                            args.addAll(listOf("--wiw-inner", g.innerPeer.trim()))
                        }
                        if (g.outerPeer.isNotBlank()) {
                            args.addAll(listOf("--wiw-outer", g.outerPeer.trim()))
                        }
                        if (!config.wireGuard.dataCheck) {
                            args.add("--no-data-check")
                        }
                        args.addAll(listOf("--validate-secs", config.wireGuard.validateSecs.toString()))
                        args.addAll(listOf("--reconnect-secs", config.wireGuard.reconnectSecs.toString()))
                    } else {
                        // Default gool: WireGuard wrapped inside a MASQUE outer carrier with NAT64 exit support
                        appendMasqueCarrierArgs(
                            args = args,
                            env = env,
                            m = config.masque,
                            ipMode = config.ipMode,
                            includeCarrierPeers = false
                        )
                        val normalizedNat64 = normalizeNat64Spec(g.nat64)
                        args.addAll(listOf("--nat64", normalizedNat64))
                        env["AETHER_NAT64"] = normalizedNat64
                        if (g.innerPeer.isNotBlank()) {
                            args.addAll(listOf("--gool-peer", g.innerPeer.trim()))
                        }
                        if (g.outerPeer.isNotBlank()) {
                            val outerFlag = if (config.masque.useHttp2) "--h2-peer" else "--peer"
                            args.addAll(listOf(outerFlag, g.outerPeer.trim()))
                        }
                    }
                    args.addAll(listOf("--keepalive", config.wireGuard.keepaliveSecs.toString()))
                }

                AetherProtocol.MIM -> {
                    val m = config.masque
                    val mim = config.mim
                    appendMasqueCarrierArgs(
                        args = args,
                        env = env,
                        m = m,
                        ipMode = config.ipMode,
                        includeCarrierPeers = false
                    )
                    if (mim.outerPeer.isNotBlank()) {
                        args.addAll(listOf("--mim-outer", mim.outerPeer.trim()))
                    }
                    if (mim.innerPeer.isNotBlank()) {
                        args.addAll(listOf("--mim-inner", mim.innerPeer.trim()))
                    }
                }
            }

            // Performance & Netstack tuning
            val perf = config.performance
            if (perf.perfProfile != AetherPerfProfile.AUTO) {
                args.addAll(listOf("--perf", perf.perfProfile.id))
            }
            env["AETHER_NETSTACK_TCP_RX"] = perf.tcpRxBuffer.toString()
            env["AETHER_NETSTACK_TCP_TX"] = perf.tcpTxBuffer.toString()
            env["AETHER_MAX_CLIENTS"] = perf.maxClients.toString()
            env["AETHER_TCP_KEEPALIVE_SECS"] = perf.tcpKeepaliveSecs.toString()

            // Network & Proxy environment
            val net = config.networkProxy
            env["AETHER_ROUTE_SNIFF"] = if (net.routeSniffing) "1" else "0"
            env["AETHER_ROUTE_SNIFF_MS"] = net.sniffTimeoutMs.toString()
            env["AETHER_TCP_CONNECT_SECS"] = net.tcpConnectTimeoutSecs.toString()
            env["AETHER_HALF_CLOSE_SECS"] = net.halfCloseSecs.toString()

            env["AETHER_LOG_LEVEL"] = config.logLevel.id
            env["RUST_LOG"] = "info,aether=${config.logLevel.id}"
        }

        // Secondary Tunnel / Psiphon API Layer mapping (unchanged routing isolation)
        val needsPsiphonHelperForHandshake = config.isAdvancedModeEnabled &&
            !config.masque.useHttp2 &&
            config.ipMode != AetherIpMode.V6 &&
            (config.protocol == AetherProtocol.MASQUE ||
                config.protocol == AetherProtocol.MIM ||
                (config.protocol == AetherProtocol.GOOL && !config.gool.classicMode)) &&
            isHandshakeViaRegion(config.masque.handshakeVia)

        if (enableApiTunnel && psiphonBinary != null) {
            args.addAll(listOf(
                "--psiphon",
                "--psiphon-bin", psiphonBinary.absolutePath,
                "--psiphon-bind", "127.0.0.1:$apiPort"
            ))
            if (config.isAdvancedModeEnabled) {
                val normalizedMode = config.psiphonMode.trim().lowercase()
                if (normalizedMode != "auto") {
                    args.addAll(listOf("--psiphon-mode", normalizedMode))
                }
                if (config.psiphonRegion.isNotBlank()) {
                    args.addAll(listOf("--psiphon-region", config.psiphonRegion.trim().uppercase()))
                }
                if (config.psiphonCdnSets.isNotBlank()) {
                    args.addAll(listOf("--psiphon-cdn-sets", config.psiphonCdnSets.trim()))
                }
            }
        } else {
            if (needsPsiphonHelperForHandshake && psiphonBinary != null) {
                // v2.5.0 no longer loads psiphon-tunnel-core from cwd; provide explicit binary path for --handshake-via <CC>
                args.addAll(listOf("--psiphon-bin", psiphonBinary.absolutePath))
            }
            if (enableApiTunnel) {
                args.addAll(listOf("--http-proxy", "127.0.0.1:$apiPort"))
            }
        }

        // Expose Aether v2.5.0 native HTTP CONNECT proxy when not already bound on apiPort fallback
        val alreadyBoundHttpProxy = args.contains("--http-proxy")
        val conflictsWithPsiphonBind = enableApiTunnel && psiphonBinary != null && providerHttpPort == apiPort
        if (!alreadyBoundHttpProxy &&
            !conflictsWithPsiphonBind &&
            providerHttpPort != null &&
            providerHttpPort > 0 &&
            providerHttpPort != providerPort
        ) {
            args.addAll(listOf("--http-proxy", "127.0.0.1:$providerHttpPort"))
        }

        env["AETHER_PSIPHON_DIR"] = psiphonDir.absolutePath
        env["AETHER_PSIPHON_READY_SECS"] = "180"

        return MappedExecutionConfig(
            commandArgs = args,
            environmentVars = env
        )
    }

    private fun appendMasqueCarrierArgs(
        args: MutableList<String>,
        env: MutableMap<String, String>,
        m: MasqueSettings,
        ipMode: AetherIpMode,
        includeCarrierPeers: Boolean = true
    ) {
        if (m.useHttp2) {
            args.add("--http2")
            if (m.h2Fragmentation) {
                args.add("--fragment")
                env["AETHER_MASQUE_H2_FRAGMENT"] = "1"
                if (m.h2FragmentSize.isNotBlank()) {
                    args.addAll(listOf("--fragment-size", m.h2FragmentSize.trim()))
                }
                if (m.h2FragmentDelayMs.isNotBlank()) {
                    args.addAll(listOf("--fragment-delay", m.h2FragmentDelayMs.trim()))
                }
            } else {
                // In Aether v2.4.0+, --no-fragment was removed; omitting --fragment leaves fragmentation off
                env["AETHER_MASQUE_H2_FRAGMENT"] = "0"
            }
            if (includeCarrierPeers && m.h2PeerOverride.isNotBlank()) {
                args.addAll(listOf("--h2-peer", m.h2PeerOverride.trim()))
            }
        } else {
            args.add("--quic")
            args.addAll(listOf("--opener", m.opener.id))
            env["AETHER_OPENER"] = m.opener.id

            val trimmedVia = m.handshakeVia.trim()
            if (trimmedVia.isNotEmpty() && ipMode != AetherIpMode.V6) {
                val normalizedVia = if (isHandshakeViaRegion(trimmedVia)) trimmedVia.uppercase() else trimmedVia
                args.addAll(listOf("--handshake-via", normalizedVia))
                env["AETHER_HANDSHAKE_VIA"] = normalizedVia
            }

            if (includeCarrierPeers && m.peerOverride.isNotBlank()) {
                args.addAll(listOf("--peer", m.peerOverride.trim()))
            }
        }
        val normalizedSni = normalizeMasqueSniList(m.masqueSni)
        if (normalizedSni.isNotEmpty()) {
            args.addAll(listOf("--masque-sni", normalizedSni))
        }
        if (!m.dataCheck) {
            args.add("--no-data-check")
        }
        args.addAll(listOf("--validate-secs", m.validateSecs.toString()))
        args.addAll(listOf("--startup-secs", m.startupSecs.toString()))
        args.addAll(listOf("--reconnect-secs", m.reconnectSecs.toString()))
        if (m.customDns.isNotBlank()) {
            args.addAll(listOf("--dns", m.customDns.trim()))
        }
    }

    fun formatCommandPreview(
        config: AetherAdvancedConfig,
        basicScanMode: AetherScanMode,
        enableApiTunnel: Boolean,
        providerPort: Int = AetherNativeBridge.PROVIDER_PORT,
        apiPort: Int = AetherNativeBridge.API_PORT,
        providerHttpPort: Int? = null
    ): String {
        val mapped = mapToExecution(
            aetherBinaryPath = "libaether.so",
            configFile = File("aether.toml"),
            providerPort = providerPort,
            apiPort = apiPort,
            enableApiTunnel = enableApiTunnel,
            psiphonBinary = if (enableApiTunnel) File("libpsiphon.so") else null,
            psiphonDir = File("aether-psiphon"),
            config = config,
            basicScanMode = basicScanMode,
            providerHttpPort = providerHttpPort
        )
        return mapped.commandArgs.drop(1).joinToString(" ")
    }
}
