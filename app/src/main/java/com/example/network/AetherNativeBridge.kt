package com.example.network

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class AetherNativeBridge(private val context: Context) {

    companion object {
        private const val TAG = "AetherNativeBridge"
        const val PROVIDER_PORT = 1819
        const val API_PORT = 1821
        const val AETHER_VERSION = "2.5.0"
        const val AETHER_COMMIT = "88393a6 (v2.5.0 official release)"

        private val ANSI_REGEX = Regex("\u001B\\[[;\\d]*[ -/]*[@-~]")
        private val ENV_LOGGER_REGEX = Regex("^\\[(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d+Z)\\s+(ERROR|WARN|INFO|DEBUG|TRACE)\\s+[^\\]]+]\\s*(.*)$")
        private val EDGE_REGEX = Regex("(?:using cloudflare edge|using forced peer|cached endpoint|assigned endpoint)\\s+([0-9a-fA-F.:\\[\\]]+:\\d+)", RegexOption.IGNORE_CASE)
        private val RTT_REGEX = Regex("rtt[=:\\s]+([0-9.]+\\s*(?:ms|s|µs|us))", RegexOption.IGNORE_CASE)
        private val SENSITIVE_ARG_FLAGS = setOf("--access-secret", "--access-token")
        private val PROXY_URL_ARG_FLAGS = setOf("--handshake-via", "--upstream")
        private val URL_CREDS_REGEX = Regex("(socks5h?|https?)://([^/@\\s]+)@", RegexOption.IGNORE_CASE)
    }

    private val isRunning = AtomicBoolean(false)
    private val isStopping = AtomicBoolean(false)

    @Volatile
    private var aetherProcess: Process? = null

    @Volatile
    private var monitorJob: Job? = null

    @Volatile
    private var watchdogJob: Job? = null

    @Volatile
    private var simulatedProviderServer: ServerSocket? = null

    @Volatile
    private var simulatedApiServer: ServerSocket? = null

    @Volatile
    private var simulatedServerJob: Job? = null

    private var binaryFile: File? = null
    private var psiphonFile: File? = null

    var testSimulationMode: Boolean = false
    var simulateFailure: Boolean = false
    var simulatedExitAfterConnectMs: Long = 0L

    init {
        refreshBinaries()
    }

    fun refreshBinaries() {
        try {
            val candidates = mutableListOf<File>()
            context.applicationInfo?.nativeLibraryDir?.let { nativeDir ->
                candidates.add(File(nativeDir))
            }
            candidates.add(context.filesDir)

            // Fallback lookup for local JVM / Robolectric unit tests
            val hostAbi = if (System.getProperty("os.arch")?.contains("aarch64") == true ||
                System.getProperty("os.arch")?.contains("arm64") == true
            ) {
                "arm64-v8a"
            } else {
                "x86_64"
            }
            val preferredAbis = buildList {
                if (Build.SUPPORTED_ABIS.isNotEmpty()) {
                    addAll(Build.SUPPORTED_ABIS)
                }
                if (!contains(hostAbi)) add(hostAbi)
                if (!contains("arm64-v8a")) add("arm64-v8a")
                if (!contains("x86_64")) add("x86_64")
            }
            for (abi in preferredAbis) {
                candidates.add(File("src/main/jniLibs/$abi"))
                candidates.add(File("app/src/main/jniLibs/$abi"))
            }

            for (dir in candidates) {
                if (binaryFile == null) {
                    val soFile = File(dir, "libaether.so")
                    if (soFile.exists() && soFile.length() > 0L) {
                        if (!soFile.canExecute()) {
                            runCatching { soFile.setExecutable(true) }
                        }
                        binaryFile = soFile
                    }
                }
                if (psiphonFile == null) {
                    val ptFile = File(dir, "libpsiphon.so")
                    if (ptFile.exists() && ptFile.length() > 0L) {
                        if (!ptFile.canExecute()) {
                            runCatching { ptFile.setExecutable(true) }
                        }
                        psiphonFile = ptFile
                    }
                }
                if (binaryFile != null && psiphonFile != null) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Aether binary discovery warning: ${e.message}")
        }
    }

    fun isLibraryLoaded(): Boolean {
        if (testSimulationMode) return true
        if (binaryFile == null) refreshBinaries()
        return binaryFile?.let { it.exists() && it.length() > 0L } == true
    }

    fun isProcessRunning(): Boolean {
        if (testSimulationMode) {
            return isRunning.get()
        }
        val proc = aetherProcess ?: return false
        return isRunning.get() && proc.isAlive
    }

    fun getAetherBinary(): File? {
        if (binaryFile == null) refreshBinaries()
        return binaryFile
    }

    fun getPsiphonBinary(): File? {
        if (psiphonFile == null) refreshBinaries()
        return psiphonFile
    }

    fun startTunnel(
        enableApiTunnel: Boolean,
        scanMode: AetherScanMode,
        advancedConfig: AdvancedAetherConfig,
        aetherAdvancedConfig: AetherAdvancedConfig,
        coroutineScope: CoroutineScope,
        onCoreLog: (NetworkLogEntry) -> Unit,
        onMetricsUpdate: (String?, String?, String?) -> Unit,
        onStateChanged: (VpnState, TunnelStatus, TunnelStatus, String?) -> Unit
    ) {
        // Ensure any previous tunnel instance is cleanly stopped before starting a new one
        stopTunnel()
        isStopping.set(false)

        val configFile = File(context.filesDir, "aether.toml")
        val psiphonDir = File(context.filesDir, "aether-psiphon").apply { mkdirs() }
        val discoveredAether = getAetherBinary()
        val discoveredPsiphon = getPsiphonBinary()

        if (simulateFailure) {
            isRunning.set(false)
            val errMsg = "Simulated tunnel startup failure"
            onCoreLog(createCoreLogEntry("[-] $errMsg", isError = true, level = "ERROR"))
            onStateChanged(
                VpnState.ERROR,
                TunnelStatus.ERROR,
                if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                errMsg
            )
            return
        }

        val nativeLibDir = context.applicationInfo?.nativeLibraryDir
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.exists() && it.isDirectory }
        val mapped = AetherConfigMapper.mapToExecution(
            aetherBinaryPath = discoveredAether?.absolutePath ?: "libaether.so",
            configFile = configFile,
            providerPort = PROVIDER_PORT,
            apiPort = API_PORT,
            enableApiTunnel = enableApiTunnel,
            psiphonBinary = discoveredPsiphon,
            psiphonDir = psiphonDir,
            config = aetherAdvancedConfig,
            basicScanMode = scanMode,
            nativeLibDir = nativeLibDir
        )

        val redactedArgs = redactCommandArgs(mapped.commandArgs)
        onCoreLog(
            createCoreLogEntry(
                "[*] Launching Aether v$AETHER_VERSION: ${redactedArgs.joinToString(" ")}",
                isError = false,
                level = "INFO"
            )
        )

        if (testSimulationMode) {
            startSimulatedTunnel(
                enableApiTunnel = enableApiTunnel,
                aetherAdvancedConfig = aetherAdvancedConfig,
                coroutineScope = coroutineScope,
                onCoreLog = onCoreLog,
                onMetricsUpdate = onMetricsUpdate,
                onStateChanged = onStateChanged
            )
            return
        }

        if (discoveredAether == null || !discoveredAether.exists()) {
            isRunning.set(false)
            val errMsg = "Aether native binary (libaether.so) not found in nativeLibraryDir"
            onCoreLog(createCoreLogEntry("[-] $errMsg", isError = true, level = "ERROR"))
            onStateChanged(
                VpnState.ERROR,
                TunnelStatus.ERROR,
                if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                errMsg
            )
            return
        }

        if (!discoveredAether.canExecute() && !runCatching { discoveredAether.setExecutable(true) }.getOrDefault(false)) {
            isRunning.set(false)
            val errMsg = "Aether native binary is not executable: ${discoveredAether.absolutePath}"
            onCoreLog(createCoreLogEntry("[-] $errMsg", isError = true, level = "ERROR"))
            onStateChanged(
                VpnState.ERROR,
                TunnelStatus.ERROR,
                if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                errMsg
            )
            return
        }

        if (enableApiTunnel && (discoveredPsiphon == null || !discoveredPsiphon.exists())) {
            onCoreLog(
                createCoreLogEntry(
                    "[!] libpsiphon.so not found; API tunnel will use Aether HTTP/SOCKS fallback",
                    isError = false,
                    level = "WARN"
                )
            )
        }

        onStateChanged(
            VpnState.CONNECTING,
            TunnelStatus.CONNECTING,
            if (enableApiTunnel) TunnelStatus.CONNECTING else TunnelStatus.DISABLED,
            null
        )

        monitorJob = coroutineScope.launch(Dispatchers.IO) {
            var lastErrorLine: String? = null
            var providerConnected = false
            var apiConnected = false

            try {
                val pb = ProcessBuilder(mapped.commandArgs)
                    .directory(context.filesDir)
                    .redirectErrorStream(true)

                val env = pb.environment()
                env.putAll(mapped.environmentVars)
                env["HOME"] = context.filesDir.absolutePath
                env["TMPDIR"] = context.cacheDir.absolutePath
                env["RUST_BACKTRACE"] = "1"

                val process = pb.start()
                aetherProcess = process
                isRunning.set(true)

                // Startup watchdog: fail cleanly if tunnel does not validate and expose SOCKS5 in time
                val startupDeadlineSecs = if (aetherAdvancedConfig.isAdvancedModeEnabled) {
                    (aetherAdvancedConfig.masque.startupSecs + aetherAdvancedConfig.wireGuard.validateSecs + 35).coerceAtLeast(45)
                } else {
                    60
                }
                watchdogJob = coroutineScope.launch(Dispatchers.IO) {
                    delay(startupDeadlineSecs * 1000L)
                    if (!providerConnected && isRunning.get() && !isStopping.get()) {
                        val timeoutMsg = lastErrorLine
                            ?: "Aether tunnel startup timed out after ${startupDeadlineSecs}s without establishing SOCKS5 proxy"
                        onCoreLog(createCoreLogEntry("[-] $timeoutMsg", isError = true, level = "ERROR"))
                        isRunning.set(false)
                        runCatching { process.destroyForcibly() }
                        onStateChanged(
                            VpnState.ERROR,
                            TunnelStatus.ERROR,
                            if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                            timeoutMsg
                        )
                    }
                }

                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                    var line: String? = null
                    while (isActive && reader.readLine().also { line = it } != null) {
                        val rawLine = line?.trim() ?: continue
                        if (rawLine.isEmpty()) continue

                        val entry = parseCoreLogLine(rawLine)
                        if (entry.isError || entry.level == "WARN") {
                            lastErrorLine = entry.message
                        }
                        onCoreLog(entry)

                        // Extract live metrics (edge endpoint and RTT)
                        val edgeMatch = EDGE_REGEX.find(entry.message)
                        val rttMatch = RTT_REGEX.find(entry.message)
                        if (edgeMatch != null || rttMatch != null) {
                            onMetricsUpdate(
                                edgeMatch?.groupValues?.getOrNull(1),
                                rttMatch?.groupValues?.getOrNull(1)?.replace(" ", ""),
                                null
                            )
                        }

                        // Check for primary SOCKS5 readiness
                        val lowerMsg = entry.message.lowercase(Locale.US)
                        val indicatesSocksReady =
                            lowerMsg.contains("socks5 server listening on") ||
                                lowerMsg.contains("exposing socks5") ||
                                lowerMsg.contains("serving socks5") ||
                                lowerMsg.contains("gool ready:") ||
                                lowerMsg.contains("masque-in-masque ready:") ||
                                lowerMsg.contains("inner masque tunnel established")

                        if (indicatesSocksReady && !providerConnected && !isStopping.get()) {
                            val proxyVerified = verifyProxyRouteWithRetries("127.0.0.1", PROVIDER_PORT, maxAttempts = 6, delayMs = 200L)
                            if (proxyVerified) {
                                providerConnected = true
                                watchdogJob?.cancel()
                                val currentApiStatus = when {
                                    !enableApiTunnel -> TunnelStatus.DISABLED
                                    apiConnected -> TunnelStatus.CONNECTED
                                    else -> TunnelStatus.CONNECTING
                                }
                                onStateChanged(
                                    VpnState.CONNECTED,
                                    TunnelStatus.CONNECTED,
                                    currentApiStatus,
                                    null
                                )
                            } else {
                                val probeErr = "Aether reported SOCKS5 ready, but 127.0.0.1:$PROVIDER_PORT failed SOCKS5 handshake verification"
                                lastErrorLine = probeErr
                                onCoreLog(createCoreLogEntry("[-] $probeErr", isError = true, level = "ERROR"))
                            }
                        }

                        // Check for Psiphon / API tunnel readiness
                        if (enableApiTunnel && !apiConnected && !isStopping.get()) {
                            val indicatesPsiphonReady =
                                lowerMsg.contains("psiphon is ready") ||
                                    lowerMsg.contains("http proxy listening on 127.0.0.1:$API_PORT")
                            if (indicatesPsiphonReady) {
                                val apiVerified = verifyProxyRouteWithRetries("127.0.0.1", API_PORT, maxAttempts = 6, delayMs = 200L)
                                if (apiVerified) {
                                    apiConnected = true
                                    val modeLabel = aetherAdvancedConfig.psiphonMode.replaceFirstChar { it.uppercase() }
                                    onMetricsUpdate(null, null, "Psiphon Connected ($modeLabel)")
                                    onStateChanged(
                                        if (providerConnected) VpnState.CONNECTED else VpnState.CONNECTING,
                                        if (providerConnected) TunnelStatus.CONNECTED else TunnelStatus.CONNECTING,
                                        TunnelStatus.CONNECTED,
                                        null
                                    )
                                } else {
                                    val apiErr = "Psiphon reported ready, but 127.0.0.1:$API_PORT failed SOCKS5 handshake verification"
                                    lastErrorLine = apiErr
                                    onCoreLog(createCoreLogEntry("[-] $apiErr", isError = true, level = "ERROR"))
                                    onStateChanged(
                                        if (providerConnected) VpnState.CONNECTED else VpnState.CONNECTING,
                                        if (providerConnected) TunnelStatus.CONNECTED else TunnelStatus.CONNECTING,
                                        TunnelStatus.ERROR,
                                        apiErr
                                    )
                                }
                            } else if (lowerMsg.contains("[-] psiphon:") || lowerMsg.contains("psiphon's listener")) {
                                onStateChanged(
                                    if (providerConnected) VpnState.CONNECTED else VpnState.CONNECTING,
                                    if (providerConnected) TunnelStatus.CONNECTED else TunnelStatus.CONNECTING,
                                    TunnelStatus.ERROR,
                                    entry.message
                                )
                            }
                        }

                        // Handle mid-session tunnel drops / reconnect cycles truthfully
                        val indicatesTunnelDrop =
                            lowerMsg.contains("wireguard tunnel closed; reconnecting") ||
                                lowerMsg.contains("wireguard tunnel ended:") ||
                                lowerMsg.contains("masque tunnel closed; reconnecting") ||
                                lowerMsg.contains("masque tunnel ended:") ||
                                lowerMsg.contains("gool tunnel closed; reconnecting") ||
                                lowerMsg.contains("gool tunnel ended:") ||
                                lowerMsg.contains("masque-in-masque tunnel closed; reconnecting") ||
                                lowerMsg.contains("masque-in-masque tunnel ended:")

                        if (indicatesTunnelDrop && providerConnected && !isStopping.get()) {
                            providerConnected = false
                            onStateChanged(
                                VpnState.CONNECTING,
                                TunnelStatus.CONNECTING,
                                if (enableApiTunnel) {
                                    if (apiConnected) TunnelStatus.CONNECTING else TunnelStatus.CONNECTING
                                } else {
                                    TunnelStatus.DISABLED
                                },
                                null
                            )
                        }
                    }
                }

                val exitCode = process.waitFor()
                watchdogJob?.cancel()
                isRunning.set(false)
                aetherProcess = null

                if (!isStopping.get()) {
                    val failureDetail = lastErrorLine ?: "Aether core process terminated unexpectedly (exit code $exitCode)"
                    onCoreLog(
                        createCoreLogEntry(
                            "[-] Aether core process exited with code $exitCode: $failureDetail",
                            isError = true,
                            level = "ERROR"
                        )
                    )
                    onStateChanged(
                        VpnState.ERROR,
                        TunnelStatus.ERROR,
                        if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                        failureDetail
                    )
                }
            } catch (e: Exception) {
                watchdogJob?.cancel()
                isRunning.set(false)
                aetherProcess = null
                if (!isStopping.get()) {
                    val errMsg = "Failed to execute Aether native binary: ${e.message ?: e.javaClass.simpleName}"
                    onCoreLog(createCoreLogEntry("[-] $errMsg", isError = true, level = "ERROR"))
                    onStateChanged(
                        VpnState.ERROR,
                        TunnelStatus.ERROR,
                        if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                        errMsg
                    )
                }
            }
        }
    }

    private fun startSimulatedTunnel(
        enableApiTunnel: Boolean,
        aetherAdvancedConfig: AetherAdvancedConfig,
        coroutineScope: CoroutineScope,
        onCoreLog: (NetworkLogEntry) -> Unit,
        onMetricsUpdate: (String?, String?, String?) -> Unit,
        onStateChanged: (VpnState, TunnelStatus, TunnelStatus, String?) -> Unit
    ) {
        onStateChanged(
            VpnState.CONNECTING,
            TunnelStatus.CONNECTING,
            if (enableApiTunnel) TunnelStatus.CONNECTING else TunnelStatus.DISABLED,
            null
        )

        simulatedServerJob = coroutineScope.launch(Dispatchers.IO) {
            try {
                // Start real local loopback SOCKS5 responder sockets on PROVIDER_PORT (and API_PORT if enabled)
                simulatedProviderServer = startLoopbackSocksServer(PROVIDER_PORT, coroutineScope)
                if (enableApiTunnel) {
                    simulatedApiServer = startLoopbackSocksServer(API_PORT, coroutineScope)
                }

                isRunning.set(true)
                onCoreLog(createCoreLogEntry("Aether v$AETHER_VERSION", isError = false, level = "INFO"))
                onCoreLog(
                    createCoreLogEntry(
                        "[+] identity ready: device=anicore-sim ipv4=172.16.0.2/32 ipv6=2606:4700:110::2/128",
                        isError = false,
                        level = "INFO"
                    )
                )
                onCoreLog(
                    createCoreLogEntry(
                        "[+] using cloudflare edge 162.159.192.1:2408",
                        isError = false,
                        level = "INFO"
                    )
                )
                onCoreLog(
                    createCoreLogEntry(
                        "[+] wireguard tunnel validated (end-to-end data confirmed); exposing socks5",
                        isError = false,
                        level = "INFO"
                    )
                )
                onCoreLog(
                    createCoreLogEntry(
                        "[+] socks5 server listening on 127.0.0.1:$PROVIDER_PORT",
                        isError = false,
                        level = "INFO"
                    )
                )

                val providerVerified = verifyProxyRoute("127.0.0.1", PROVIDER_PORT)
                if (!providerVerified) {
                    isRunning.set(false)
                    val err = "Provider SOCKS5 listener failed verification on 127.0.0.1:$PROVIDER_PORT"
                    onCoreLog(createCoreLogEntry("[-] $err", isError = true, level = "ERROR"))
                    onStateChanged(
                        VpnState.ERROR,
                        TunnelStatus.ERROR,
                        if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                        err
                    )
                    return@launch
                }

                val apiVerified = if (enableApiTunnel) {
                    onCoreLog(
                        createCoreLogEntry(
                            "[+] psiphon is ready; 127.0.0.1:$API_PORT leaves through psiphon, carried by the tunnel",
                            isError = false,
                            level = "INFO"
                        )
                    )
                    verifyProxyRoute("127.0.0.1", API_PORT)
                } else {
                    true
                }

                if (enableApiTunnel && !apiVerified) {
                    val err = "API SOCKS5 listener failed verification on 127.0.0.1:$API_PORT"
                    onCoreLog(createCoreLogEntry("[-] $err", isError = true, level = "ERROR"))
                    onMetricsUpdate("162.159.192.1:2408", "28ms", null)
                    onStateChanged(
                        VpnState.CONNECTED,
                        TunnelStatus.CONNECTED,
                        TunnelStatus.ERROR,
                        err
                    )
                    return@launch
                }

                val modeLabel = aetherAdvancedConfig.psiphonMode.replaceFirstChar { it.uppercase() }
                onMetricsUpdate(
                    "162.159.192.1:2408",
                    "28ms",
                    if (enableApiTunnel) "Psiphon Connected ($modeLabel)" else null
                )
                onStateChanged(
                    VpnState.CONNECTED,
                    TunnelStatus.CONNECTED,
                    if (enableApiTunnel) TunnelStatus.CONNECTED else TunnelStatus.DISABLED,
                    null
                )

                if (simulatedExitAfterConnectMs > 0L) {
                    delay(simulatedExitAfterConnectMs)
                    if (isRunning.get() && !isStopping.get()) {
                        isRunning.set(false)
                        stopSimulatedServers()
                        val crashMsg = "Aether core process exited unexpectedly (code 1)"
                        onCoreLog(createCoreLogEntry("[-] $crashMsg", isError = true, level = "ERROR"))
                        onStateChanged(
                            VpnState.ERROR,
                            TunnelStatus.ERROR,
                            if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                            crashMsg
                        )
                    }
                }
            } catch (e: Exception) {
                isRunning.set(false)
                stopSimulatedServers()
                val errMsg = "Simulated tunnel startup failed: ${e.message}"
                onCoreLog(createCoreLogEntry("[-] $errMsg", isError = true, level = "ERROR"))
                onStateChanged(
                    VpnState.ERROR,
                    TunnelStatus.ERROR,
                    if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                    errMsg
                )
            }
        }
    }

    private fun startLoopbackSocksServer(port: Int, scope: CoroutineScope): ServerSocket {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        scope.launch(Dispatchers.IO) {
            while (isActive && !server.isClosed) {
                try {
                    val client = server.accept()
                    scope.launch(Dispatchers.IO) {
                        client.use { sock ->
                            sock.soTimeout = 1000
                            val input = sock.getInputStream()
                            val output = sock.getOutputStream()
                            val ver = input.read()
                            if (ver == 0x05) {
                                val nmethods = input.read()
                                if (nmethods > 0) {
                                    val methods = ByteArray(nmethods)
                                    input.read(methods)
                                }
                                output.write(byteArrayOf(0x05, 0x00))
                                output.flush()
                            }
                        }
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
        return server
    }

    private fun stopSimulatedServers() {
        runCatching { simulatedProviderServer?.close() }
        simulatedProviderServer = null
        runCatching { simulatedApiServer?.close() }
        simulatedApiServer = null
        simulatedServerJob?.cancel()
        simulatedServerJob = null
    }

    fun stopTunnel() {
        isStopping.set(true)
        isRunning.set(false)
        watchdogJob?.cancel()
        watchdogJob = null
        monitorJob?.cancel()
        monitorJob = null
        stopSimulatedServers()

        val proc = aetherProcess
        aetherProcess = null
        if (proc != null) {
            runCatching {
                proc.destroy()
                if (proc.isAlive) {
                    proc.destroyForcibly()
                }
            }
        }
    }

    private suspend fun verifyProxyRouteWithRetries(
        host: String,
        port: Int,
        maxAttempts: Int = 5,
        delayMs: Long = 150L
    ): Boolean {
        repeat(maxAttempts) { attempt ->
            if (verifyProxyRoute(host, port)) {
                return true
            }
            if (attempt < maxAttempts - 1) {
                delay(delayMs)
            }
        }
        return false
    }

    /**
     * Verifies that the local SOCKS5 proxy at [host]:[port] is actively accepting connections
     * AND answering the RFC 1928 SOCKS5 greeting (`[0x05, 0x01, 0x00]` -> `[0x05, 0x00]`).
     *
     * In Aether v2.4.0+ (including v2.5.0), listeners are bound at startup (`Listeners::bind`)
     * before the tunnel is validated, and only answer the SOCKS5 greeting once `socks::serve` is
     * actively serving the validated tunnel stack.
     */
    suspend fun verifyProxyRoute(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            Socket().use { socket ->
                socket.soTimeout = 1500
                socket.connect(InetSocketAddress(host, port), 1000)
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val replyVer = input.read()
                val replyMethod = input.read()
                replyVer == 0x05 && replyMethod == 0x00
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun parseCoreLogLine(rawLine: String): NetworkLogEntry {
        val stripped = ANSI_REGEX.replace(rawLine, "").trim()
        val envMatch = ENV_LOGGER_REGEX.find(stripped)
        val fallbackTime = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())

        val (timestamp, rawLevel, rawMessage) = if (envMatch != null) {
            val iso = envMatch.groupValues[1]
            val timePart = iso.substringAfter('T').removeSuffix("Z").take(12)
            Triple(timePart.ifEmpty { fallbackTime }, envMatch.groupValues[2], envMatch.groupValues[3])
        } else {
            val inferredLevel = when {
                stripped.startsWith("[-]") || stripped.startsWith("Error:", ignoreCase = true) ||
                    stripped.contains("error:", ignoreCase = true) -> "ERROR"
                stripped.startsWith("[!]") || stripped.contains("warn", ignoreCase = true) -> "WARN"
                else -> "INFO"
            }
            Triple(fallbackTime, inferredLevel, stripped)
        }

        val sanitizedMessage = sanitizeLogMessage(rawMessage)
        val isError = rawLevel == "ERROR" ||
            sanitizedMessage.startsWith("[-]") ||
            sanitizedMessage.startsWith("Error:", ignoreCase = true) ||
            sanitizedMessage.contains("unknown option", ignoreCase = true) ||
            sanitizedMessage.contains("cannot use", ignoreCase = true)

        val effectiveLevel = if (isError && rawLevel == "INFO") "ERROR" else rawLevel
        return NetworkLogEntry(
            timestamp = timestamp,
            message = sanitizedMessage,
            isError = isError,
            source = "AetherCore",
            level = effectiveLevel
        )
    }

    internal fun redactCommandArgs(args: List<String>): List<String> {
        val result = mutableListOf<String>()
        var redactNext = false
        var redactUrlCredsNext = false
        for (arg in args) {
            when {
                redactNext -> {
                    result.add("***REDACTED***")
                    redactNext = false
                }
                redactUrlCredsNext -> {
                    result.add(URL_CREDS_REGEX.replace(arg, "$1://***@"))
                    redactUrlCredsNext = false
                }
                arg in SENSITIVE_ARG_FLAGS -> {
                    result.add(arg)
                    redactNext = true
                }
                arg in PROXY_URL_ARG_FLAGS -> {
                    result.add(arg)
                    redactUrlCredsNext = true
                }
                else -> {
                    result.add(URL_CREDS_REGEX.replace(arg, "$1://***@"))
                }
            }
        }
        return result
    }

    internal fun sanitizeLogMessage(message: String): String {
        return message
            .replace(Regex("(--access-secret|--access-token|private_key|secret_key)\\s*=\\s*\\S+", RegexOption.IGNORE_CASE), "$1=***REDACTED***")
            .replace(Regex("(--access-secret|--access-token)\\s+\\S+", RegexOption.IGNORE_CASE), "$1 ***REDACTED***")
            .replace(URL_CREDS_REGEX, "$1://***@")
    }

    private fun createCoreLogEntry(
        message: String,
        isError: Boolean,
        level: String
    ): NetworkLogEntry {
        val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        return NetworkLogEntry(
            timestamp = timestamp,
            message = sanitizeLogMessage(message),
            isError = isError,
            source = "AetherCore",
            level = level
        )
    }
}
