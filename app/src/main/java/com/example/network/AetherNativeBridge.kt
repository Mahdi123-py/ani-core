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
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile
import javax.net.ssl.SSLException

class AetherNativeBridge(private val context: Context) {

    companion object {
        private const val TAG = "AetherNativeBridge"
        const val PROVIDER_HOST = "127.0.0.1"
        const val PROVIDER_PORT = 1819
        const val PROVIDER_HTTP_PORT = 1820
        const val API_PORT = 1821
        const val DEFAULT_READINESS_PROBE_URL = "https://1.1.1.1/cdn-cgi/trace"
        const val AETHER_VERSION = "2.5.0"
        const val AETHER_COMMIT = "88393a6 (v2.5.0 official release)"

        private val ANSI_REGEX = Regex("\u001B\\[[;\\d]*[ -/]*[@-~]")
        private val ENV_LOGGER_REGEX = Regex("^\\[(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d+Z)\\s+(ERROR|WARN|INFO|DEBUG|TRACE)\\s+[^\\]]+]\\s*(.*)$")
        private val EDGE_REGEX = Regex("(?:using cloudflare edge|using forced peer|cached endpoint|assigned endpoint)\\s+([0-9a-fA-F.:\\[\\]]+:\\d+)", RegexOption.IGNORE_CASE)
        private val RTT_REGEX = Regex("rtt[=:\\s]+([0-9.]+\\s*(?:ms|s|µs|us))", RegexOption.IGNORE_CASE)
        private val SENSITIVE_ARG_FLAGS = setOf("--access-secret", "--access-token")
        private val PROXY_URL_ARG_FLAGS = setOf("--handshake-via", "--upstream")
        private val URL_CREDS_REGEX = Regex("(socks5h?|https?)://([^/@\\s]+)@", RegexOption.IGNORE_CASE)
        private val SENSITIVE_QUERY_REGEX = Regex("([?&](?:token|api_key|apikey|key|secret|auth|sig|signature|cookie|session)=)([^&\\s]+)", RegexOption.IGNORE_CASE)
        private val SENSITIVE_HEADER_REGEX = Regex("(Authorization|Cookie|Set-Cookie)\\s*:\\s*(?:(?:Bearer|Basic|Digest|Token)\\s+)?\\S+", RegexOption.IGNORE_CASE)

        internal val INHERITED_PROXY_ENV_KEYS = listOf(
            "AETHER_UPSTREAM",
            "AETHER_HTTP_PROXY",
            "HTTP_PROXY",
            "HTTPS_PROXY",
            "ALL_PROXY",
            "http_proxy",
            "https_proxy",
            "all_proxy"
        )

        /**
         * Strips any inherited outbound proxy environment variables (without logging their values)
         * before applying the explicitly mapped Aether configuration.
         *
         * Returns the names of removed keys for non-sensitive diagnostic logging.
         */
        internal fun scrubAndApplyProcessEnv(
            env: MutableMap<String, String>,
            mappedEnv: Map<String, String>,
            filesDir: String,
            cacheDir: String
        ): List<String> {
            val removedKeys = mutableListOf<String>()
            for (key in INHERITED_PROXY_ENV_KEYS) {
                if (env.containsKey(key)) {
                    env.remove(key)
                    removedKeys.add(key)
                }
            }
            env.putAll(mappedEnv)
            if (!mappedEnv.containsKey("NO_PROXY") && env["NO_PROXY"].isNullOrBlank()) {
                env["NO_PROXY"] = "127.0.0.1,localhost"
            }
            env["HOME"] = filesDir
            env["TMPDIR"] = cacheDir
            env["RUST_BACKTRACE"] = "1"
            return removedKeys
        }

        /**
         * Computes a startup watchdog deadline that accommodates Aether's real endpoint-discovery
         * scan budgets (plus multi-profile retry margin) rather than killing discovery mid-scan.
         */
        internal fun computeStartupDeadlineSecs(
            aetherAdvancedConfig: AetherAdvancedConfig,
            basicScanMode: AetherScanMode
        ): Int {
            val effectiveScanMode = if (aetherAdvancedConfig.isAdvancedModeEnabled) {
                aetherAdvancedConfig.scanMode
            } else {
                basicScanMode
            }
            val effectiveProtocol = if (aetherAdvancedConfig.isAdvancedModeEnabled) {
                aetherAdvancedConfig.protocol
            } else {
                AetherProtocol.WIREGUARD
            }
            val isMasqueCarrier = effectiveProtocol == AetherProtocol.MASQUE ||
                effectiveProtocol == AetherProtocol.MIM ||
                (effectiveProtocol == AetherProtocol.GOOL && !aetherAdvancedConfig.gool.classicMode)

            val scanBudgetSecs = when (effectiveScanMode) {
                AetherScanMode.TURBO -> 60
                AetherScanMode.VERIFIED -> 90
                AetherScanMode.BALANCED -> if (isMasqueCarrier) 150 else 120
                AetherScanMode.IRONCLAD -> 210
                AetherScanMode.THOROUGH -> 320
            }
            return if (aetherAdvancedConfig.isAdvancedModeEnabled) {
                val configuredBudget = aetherAdvancedConfig.masque.startupSecs +
                    aetherAdvancedConfig.wireGuard.validateSecs + 60
                maxOf(scanBudgetSecs, configuredBudget)
            } else {
                scanBudgetSecs
            }
        }

        internal fun isDiscoveryFailureMessage(lowerMsg: String): Boolean =
            lowerMsg.contains("no usable warp endpoint") ||
                lowerMsg.contains("no usable wireguard endpoint") ||
                lowerMsg.contains("no usable masque gateway") ||
                lowerMsg.contains("found no data-plane endpoint") ||
                lowerMsg.contains("failed with every aethernoize profile") ||
                lowerMsg.contains("no longer answers")

        internal fun isLocalListenerMessage(lowerMsg: String): Boolean =
            lowerMsg.contains("socks5 server listening on") ||
                lowerMsg.contains("http proxy listening on") ||
                lowerMsg.contains("ignoring an unparsable http proxy address") ||
                lowerMsg.contains("already in use")

        /**
         * Reads the ELF header (`e_machine`) of [file] and returns the corresponding Android ABI name,
         * or `null` if the file does not exist, cannot be read, or is not a recognized ELF binary.
         */
        internal fun readElfAbi(file: File): String? {
            if (!file.exists() || !file.isFile || file.length() < 20L) return null
            return runCatching {
                val header = ByteArray(20)
                val read = RandomAccessFile(file, "r").use { raf ->
                    raf.read(header)
                }
                if (read < 20) return@runCatching null
                // Verify ELF magic: 0x7F 'E' 'L' 'F'
                if (header[0] != 0x7F.toByte() ||
                    header[1] != 'E'.code.toByte() ||
                    header[2] != 'L'.code.toByte() ||
                    header[3] != 'F'.code.toByte()
                ) {
                    return@runCatching null
                }
                val eiData = header[5].toInt() and 0xFF
                val eMachine = when (eiData) {
                    1 -> ((header[19].toInt() and 0xFF) shl 8) or (header[18].toInt() and 0xFF) // Little-endian
                    2 -> ((header[18].toInt() and 0xFF) shl 8) or (header[19].toInt() and 0xFF) // Big-endian
                    else -> return@runCatching null
                }
                when (eMachine) {
                    183 -> "arm64-v8a"
                    40 -> "armeabi-v7a"
                    62 -> "x86_64"
                    3 -> "x86"
                    else -> "elf-machine-$eMachine"
                }
            }.getOrNull()
        }

        internal fun resolveHostAbi(osArch: String? = System.getProperty("os.arch")): String {
            val normalized = osArch.orEmpty().lowercase(Locale.US)
            return when {
                normalized.contains("aarch64") || normalized.contains("arm64") -> "arm64-v8a"
                normalized.contains("arm") -> "armeabi-v7a"
                normalized.contains("amd64") || normalized.contains("x86_64") || normalized.contains("x64") -> "x86_64"
                normalized.contains("x86") || normalized.contains("i386") || normalized.contains("i686") -> "x86"
                else -> "x86_64"
            }
        }

        internal fun selectBinaryFromDirectories(
            directories: List<File>,
            binaryName: String,
            supportedAbis: List<String>
        ): File? {
            var fallbackReadable: File? = null
            for (dir in directories) {
                val candidate = File(dir, binaryName)
                if (!candidate.exists() || !candidate.isFile || candidate.length() <= 0L) continue
                val elfAbi = readElfAbi(candidate)
                if (elfAbi != null && elfAbi in supportedAbis) {
                    return candidate
                }
                if (fallbackReadable == null && elfAbi == null) {
                    // Preserve compatibility with non-ELF placeholder files in unit tests
                    fallbackReadable = candidate
                }
            }
            return fallbackReadable
        }

        internal fun listPackagedAbis(apkPath: String?, binaryName: String): List<String> {
            if (apkPath.isNullOrBlank()) return emptyList()
            val apkFile = File(apkPath)
            if (!apkFile.exists() || !apkFile.isFile) return emptyList()
            return runCatching {
                ZipFile(apkFile).use { zip ->
                    val suffix = "/$binaryName"
                    zip.entries().asSequence()
                        .map { it.name }
                        .filter { it.startsWith("lib/") && it.endsWith(suffix) }
                        .map { it.removePrefix("lib/").removeSuffix(suffix) }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .sorted()
                        .toList()
                }
            }.getOrDefault(emptyList())
        }
    }

    private val isRunning = AtomicBoolean(false)
    private val isStopping = AtomicBoolean(false)
    private val sessionEpoch = AtomicLong(0L)

    @Volatile
    private var aetherProcess: Process? = null

    @Volatile
    private var monitorJob: Job? = null

    @Volatile
    private var watchdogJob: Job? = null

    @Volatile
    private var providerVerifyJob: Job? = null

    @Volatile
    private var apiVerifyJob: Job? = null

    @Volatile
    private var simulatedProviderServer: ServerSocket? = null

    @Volatile
    private var simulatedApiServer: ServerSocket? = null

    @Volatile
    private var simulatedServerJob: Job? = null

    @Volatile
    private var lastApiUsesHttpProxy: Boolean = false

    @Volatile
    private var activeProviderHttpPort: Int = 0

    private val providerHttpProxyReady = AtomicBoolean(false)

    private var binaryFile: File? = null
    private var psiphonFile: File? = null

    var testSimulationMode: Boolean = false
    var simulateFailure: Boolean = false
    var simulatedExitAfterConnectMs: Long = 0L
    var readinessProbeUrl: String = DEFAULT_READINESS_PROBE_URL
    var requireSimulatedHttpProbe: Boolean = false
    var httpProbeOverride: (suspend (host: String, port: Int, isHttpProxy: Boolean) -> ProxyProbeResult)? = null

    init {
        refreshBinaries()
    }

    fun currentSessionEpoch(): Long = sessionEpoch.get()

    fun getActiveProviderHost(): String = PROVIDER_HOST

    fun getActiveProviderPort(): Int = PROVIDER_PORT

    fun isApiTunnelHttpProxyMode(): Boolean = lastApiUsesHttpProxy

    fun getActiveProviderHttpPort(): Int = activeProviderHttpPort

    fun isProviderHttpProxyReady(): Boolean = providerHttpProxyReady.get()

    private fun getSupportedAbis(): List<String> {
        val reported = Build.SUPPORTED_ABIS?.filter { !it.isNullOrBlank() }.orEmpty()
        return if (reported.isNotEmpty()) {
            reported
        } else {
            listOf(resolveHostAbi())
        }
    }

    private fun isUsableBinary(file: File?, supportedAbis: List<String>): Boolean {
        if (file == null || !file.exists() || !file.isFile || file.length() <= 0L) return false
        val elfAbi = readElfAbi(file) ?: return false
        return elfAbi in supportedAbis
    }

    fun refreshBinaries() {
        try {
            val supportedAbis = getSupportedAbis()

            // Re-validate cached handles so deleted/empty/wrong-ABI binaries are never reused
            if (!isUsableBinary(binaryFile, supportedAbis)) {
                binaryFile = null
            }
            if (!isUsableBinary(psiphonFile, supportedAbis)) {
                psiphonFile = null
            }

            val candidates = mutableListOf<File>()
            val nativeLibDirPath = context.applicationInfo?.nativeLibraryDir
            if (!nativeLibDirPath.isNullOrBlank()) {
                candidates.add(File(nativeLibDirPath))
            }
            candidates.add(context.filesDir)

            // Fallback lookup for local JVM / Robolectric unit tests (never hardcode arm64-v8a)
            val hostAbi = resolveHostAbi()
            val jvmLookupAbis = buildList {
                addAll(supportedAbis)
                if (!contains(hostAbi)) add(hostAbi)
                for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64")) {
                    if (!contains(abi)) add(abi)
                }
            }
            for (abi in jvmLookupAbis) {
                candidates.add(File("src/main/jniLibs/$abi"))
                candidates.add(File("app/src/main/jniLibs/$abi"))
            }

            val effectiveAcceptedAbis = if (!nativeLibDirPath.isNullOrBlank() && File(nativeLibDirPath).isDirectory) {
                supportedAbis
            } else {
                jvmLookupAbis
            }

            if (binaryFile == null) {
                val chosen = selectBinaryFromDirectories(candidates, "libaether.so", effectiveAcceptedAbis)
                if (chosen != null) {
                    if (!chosen.canExecute()) {
                        runCatching { chosen.setExecutable(true) }
                    }
                    binaryFile = chosen
                }
            }
            if (psiphonFile == null) {
                val chosen = selectBinaryFromDirectories(candidates, "libpsiphon.so", effectiveAcceptedAbis)
                if (chosen != null) {
                    if (!chosen.canExecute()) {
                        runCatching { chosen.setExecutable(true) }
                    }
                    psiphonFile = chosen
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Aether binary discovery warning: ${e.message}")
        }
    }

    fun isLibraryLoaded(): Boolean {
        if (testSimulationMode) return true
        val supportedAbis = getSupportedAbis()
        if (!isUsableBinary(binaryFile, supportedAbis)) refreshBinaries()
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
        onReadinessStageChanged: ((ProxyReadinessStage, ProxyProbeResult?) -> Unit)? = null,
        sessionEpochOverride: Long? = null,
        onStateChanged: (VpnState, TunnelStatus, TunnelStatus, String?) -> Unit
    ) {
        // Ensure any previous tunnel instance is cleanly stopped before starting a new one
        stopTunnel()
        val myEpoch = sessionEpochOverride ?: sessionEpoch.incrementAndGet()
        if (sessionEpochOverride != null) {
            sessionEpoch.set(sessionEpochOverride)
        }
        isStopping.set(false)

        fun isCurrentSession(): Boolean = sessionEpoch.get() == myEpoch && !isStopping.get()

        val configFile = File(context.filesDir, "aether.toml")
        val psiphonDir = File(context.filesDir, "aether-psiphon").apply { mkdirs() }
        val discoveredAether = getAetherBinary()
        val discoveredPsiphon = getPsiphonBinary()
        lastApiUsesHttpProxy = enableApiTunnel && (discoveredPsiphon == null || !discoveredPsiphon.exists())
        activeProviderHttpPort = if (lastApiUsesHttpProxy) API_PORT else 0
        providerHttpProxyReady.set(false)

        if (simulateFailure) {
            isRunning.set(false)
            val errMsg = "Simulated tunnel startup failure"
            onCoreLog(createCoreLogEntry("[-] $errMsg", isError = true, level = "ERROR"))
            onReadinessStageChanged?.invoke(ProxyReadinessStage.FAILED, null)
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
            nativeLibDir = nativeLibDir,
            providerHttpPort = null
        )

        val redactedArgs = redactCommandArgs(mapped.commandArgs)
        onCoreLog(
            createCoreLogEntry(
                "[*] Launching Aether v$AETHER_VERSION (epoch=$myEpoch): ${redactedArgs.joinToString(" ")}",
                isError = false,
                level = "INFO"
            )
        )
        onCoreLog(
            createCoreLogEntry(
                "[*] Listener config: local SOCKS5=$PROVIDER_HOST:$PROVIDER_PORT, " +
                    "local provider HTTP CONNECT=disabled, " +
                    "API HTTP fallback=${if (lastApiUsesHttpProxy) "$PROVIDER_HOST:$API_PORT" else "disabled"}, " +
                    "outbound upstream=none (direct discovery)",
                isError = false,
                level = "INFO"
            )
        )

        if (testSimulationMode) {
            startSimulatedTunnel(
                myEpoch = myEpoch,
                enableApiTunnel = enableApiTunnel,
                aetherAdvancedConfig = aetherAdvancedConfig,
                coroutineScope = coroutineScope,
                onCoreLog = onCoreLog,
                onMetricsUpdate = onMetricsUpdate,
                onReadinessStageChanged = onReadinessStageChanged,
                onStateChanged = onStateChanged
            )
            return
        }

        val supportedAbis = getSupportedAbis()
        val nativeDirStr = context.applicationInfo?.nativeLibraryDir
        val selectedAetherAbi = discoveredAether?.let { readElfAbi(it) } ?: "unknown"
        val selectedPsiphonAbi = discoveredPsiphon?.let { readElfAbi(it) } ?: "none"
        onCoreLog(
            createCoreLogEntry(
                "[*] ABI check: device=${supportedAbis.joinToString(",")} nativeDir=${nativeDirStr ?: "n/a"} " +
                    "aether=${discoveredAether?.name ?: "missing"}($selectedAetherAbi, ${discoveredAether?.length() ?: 0L}B) " +
                    "psiphon=${discoveredPsiphon?.name ?: "missing"}($selectedPsiphonAbi, ${discoveredPsiphon?.length() ?: 0L}B)",
                isError = false,
                level = "INFO"
            )
        )
        val primaryDeviceAbi = supportedAbis.firstOrNull()
        if (discoveredAether != null &&
            primaryDeviceAbi != null &&
            selectedAetherAbi != "unknown" &&
            selectedAetherAbi != primaryDeviceAbi
        ) {
            val packagedAbis = listPackagedAbis(context.applicationInfo?.sourceDir, "libaether.so")
            onCoreLog(
                createCoreLogEntry(
                    "[!] ABI mismatch: loaded $selectedAetherAbi binary on $primaryDeviceAbi device " +
                        "(packaged ABIs: ${packagedAbis.ifEmpty { listOf("unknown") }.joinToString(",")}). " +
                        "If upgraded from a different ABI APK, uninstall and reinstall the matching or Universal APK.",
                    isError = false,
                    level = "WARN"
                )
            )
        }

        if (discoveredAether == null || !discoveredAether.exists()) {
            isRunning.set(false)
            val packagedAbis = listPackagedAbis(context.applicationInfo?.sourceDir, "libaether.so")
            val errMsg = "Aether native binary (libaether.so) not found for device ABIs " +
                "${supportedAbis.joinToString(",")} (nativeLibraryDir=${nativeDirStr ?: "n/a"}, " +
                "packaged=${packagedAbis.ifEmpty { listOf("none") }.joinToString(",")})"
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
            val errMsg = "Aether native binary is not executable: ${discoveredAether.absolutePath} (abi=$selectedAetherAbi)"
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

        val isApiHttpProxy = lastApiUsesHttpProxy
        monitorJob = coroutineScope.launch(Dispatchers.IO) {
            var lastFatalErrorLine: String? = null
            var lastWarningLine: String? = null
            val providerConnected = AtomicBoolean(false)
            val apiConnected = AtomicBoolean(false)
            val timedOut = AtomicBoolean(false)
            var currentProcess: Process? = null

            try {
                val pb = ProcessBuilder(mapped.commandArgs)
                    .directory(context.filesDir)
                    .redirectErrorStream(true)

                val env = pb.environment()
                val scrubbedKeys = scrubAndApplyProcessEnv(
                    env = env,
                    mappedEnv = mapped.environmentVars,
                    filesDir = context.filesDir.absolutePath,
                    cacheDir = context.cacheDir.absolutePath
                )
                if (scrubbedKeys.isNotEmpty()) {
                    onCoreLog(
                        createCoreLogEntry(
                            "[*] Cleared inherited outbound proxy env var(s): ${scrubbedKeys.joinToString(", ")}",
                            isError = false,
                            level = "INFO"
                        )
                    )
                }

                val process = pb.start()
                currentProcess = process
                if (sessionEpoch.get() != myEpoch || isStopping.get()) {
                    runCatching { process.destroyForcibly() }
                    return@launch
                }
                aetherProcess = process
                isRunning.set(true)
                onReadinessStageChanged?.invoke(ProxyReadinessStage.PROCESS_STARTED, null)

                // Startup watchdog: sized to Aether's actual endpoint scan budgets so discovery is not killed mid-scan
                val startupDeadlineSecs = computeStartupDeadlineSecs(aetherAdvancedConfig, scanMode)
                onCoreLog(
                    createCoreLogEntry(
                        "[*] Startup watchdog set to ${startupDeadlineSecs}s for discovery + validation",
                        isError = false,
                        level = "INFO"
                    )
                )
                watchdogJob = coroutineScope.launch(Dispatchers.IO) {
                    delay(startupDeadlineSecs * 1000L)
                    if (!providerConnected.get() && sessionEpoch.get() == myEpoch && isRunning.get() && !isStopping.get()) {
                        timedOut.set(true)
                        val detail = lastFatalErrorLine ?: lastWarningLine
                        val timeoutMsg = if (detail != null) {
                            "Aether tunnel startup timed out after ${startupDeadlineSecs}s (last core message: $detail)"
                        } else {
                            "Aether tunnel startup timed out after ${startupDeadlineSecs}s without discovering and validating a usable endpoint"
                        }
                        onCoreLog(createCoreLogEntry("[-] $timeoutMsg", isError = true, level = "ERROR"))
                        isRunning.set(false)
                        providerHttpProxyReady.set(false)
                        runCatching { process.destroyForcibly() }
                        onReadinessStageChanged?.invoke(ProxyReadinessStage.FAILED, null)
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
                    while (isActive && sessionEpoch.get() == myEpoch && reader.readLine().also { line = it } != null) {
                        val rawLine = line?.trim() ?: continue
                        if (rawLine.isEmpty()) continue
                        if (sessionEpoch.get() != myEpoch || isStopping.get()) break

                        val entry = parseCoreLogLine(rawLine)
                        val lowerMsg = entry.message.lowercase(Locale.US)
                        val isDiscoveryWarn = isDiscoveryFailureMessage(lowerMsg)
                        if (entry.isError && !isDiscoveryWarn) {
                            lastFatalErrorLine = entry.message
                        } else if (entry.isError || entry.level == "WARN") {
                            lastWarningLine = entry.message
                        }
                        onCoreLog(entry)

                        // Emit clear stage markers separating endpoint discovery from local listener binding
                        when {
                            isDiscoveryWarn -> onCoreLog(
                                createCoreLogEntry(
                                    "[!] [Stage:Discovery] Endpoint discovery warning (not a local HTTP proxy error)",
                                    isError = false,
                                    level = "WARN"
                                )
                            )
                            isLocalListenerMessage(lowerMsg) -> onCoreLog(
                                createCoreLogEntry(
                                    "[*] [Stage:Listener] Local proxy listener update: ${entry.message}",
                                    isError = lowerMsg.contains("already in use") || lowerMsg.contains("unparsable"),
                                    level = if (lowerMsg.contains("already in use") || lowerMsg.contains("unparsable")) "ERROR" else "INFO"
                                )
                            )
                        }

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

                        val indicatesTunnelEstablished =
                            lowerMsg.contains("wireguard tunnel validated") ||
                                lowerMsg.contains("masque tunnel validated") ||
                                lowerMsg.contains("gool ready:") ||
                                lowerMsg.contains("masque-in-masque ready:") ||
                                lowerMsg.contains("inner masque tunnel established")
                        val indicatesSocksReady =
                            lowerMsg.contains("socks5 server listening on") ||
                                lowerMsg.contains("exposing socks5") ||
                                lowerMsg.contains("serving socks5") ||
                                indicatesTunnelEstablished

                        if (indicatesTunnelEstablished && !providerConnected.get()) {
                            onReadinessStageChanged?.invoke(ProxyReadinessStage.TUNNEL_ESTABLISHED, null)
                        }

                        // Single-flight readiness verification loop (TCP listener -> SOCKS5 handshake -> HTTP probe)
                        if (indicatesSocksReady && !providerConnected.get() && providerVerifyJob?.isActive != true) {
                            providerVerifyJob = coroutineScope.launch(Dispatchers.IO) {
                                val probe = verifyFullProxyReadinessWithRetries(
                                    host = PROVIDER_HOST,
                                    port = PROVIDER_PORT,
                                    probeUrl = readinessProbeUrl,
                                    isHttpProxy = false,
                                    maxAttempts = 25,
                                    delayMs = 300L,
                                    shouldContinue = { sessionEpoch.get() == myEpoch && !isStopping.get() && !providerConnected.get() },
                                    onStage = { stage, partial ->
                                        if (sessionEpoch.get() == myEpoch && !isStopping.get()) {
                                            onReadinessStageChanged?.invoke(stage, partial)
                                        }
                                    }
                                )
                                if (sessionEpoch.get() != myEpoch || isStopping.get()) return@launch
                                if (probe.isReady) {
                                    // Pure SOCKS5 mode: mark tunnel connected and cancel watchdog immediately
                                    // once SOCKS5 on PROVIDER_PORT (1819) passes end-to-end readiness.
                                    providerHttpProxyReady.set(false)
                                    providerConnected.set(true)
                                    watchdogJob?.cancel()
                                    onCoreLog(
                                        createCoreLogEntry(
                                            "[+] Provider SOCKS5 proxy ready at $PROVIDER_HOST:$PROVIDER_PORT (mode=SOCKS5, stage=${probe.stage}, tcp=${probe.tcpConnectMs}ms, hs=${probe.handshakeMs}ms, http=${probe.httpMs}ms, code=${probe.httpCode ?: "ok"})",
                                            isError = false,
                                            level = "INFO"
                                        )
                                    )
                                    onReadinessStageChanged?.invoke(ProxyReadinessStage.PROXY_HTTP_VERIFIED, probe)
                                    val currentApiStatus = when {
                                        !enableApiTunnel -> TunnelStatus.DISABLED
                                        apiConnected.get() -> TunnelStatus.CONNECTED
                                        else -> TunnelStatus.CONNECTING
                                    }
                                    onStateChanged(
                                        VpnState.CONNECTED,
                                        TunnelStatus.CONNECTED,
                                        currentApiStatus,
                                        null
                                    )
                                } else {
                                    val probeErr = "Provider proxy failed readiness at $PROVIDER_HOST:$PROVIDER_PORT " +
                                        "(stage=${probe.stage}, kind=${probe.failureKind}): ${probe.errorMessage ?: "no response"}"
                                    lastWarningLine = probeErr
                                    onCoreLog(createCoreLogEntry("[-] $probeErr", isError = true, level = "ERROR"))
                                }
                            }
                        }

                        // Check for Psiphon / API tunnel readiness
                        if (enableApiTunnel && !apiConnected.get() && !isStopping.get()) {
                            val indicatesPsiphonReady =
                                lowerMsg.contains("psiphon is ready") ||
                                    lowerMsg.contains("http proxy listening on 127.0.0.1:$API_PORT")
                            if (indicatesPsiphonReady && apiVerifyJob?.isActive != true) {
                                apiVerifyJob = coroutineScope.launch(Dispatchers.IO) {
                                    val apiProbe = verifyFullProxyReadinessWithRetries(
                                        host = PROVIDER_HOST,
                                        port = API_PORT,
                                        probeUrl = readinessProbeUrl,
                                        isHttpProxy = isApiHttpProxy,
                                        maxAttempts = 20,
                                        delayMs = 300L,
                                        shouldContinue = { sessionEpoch.get() == myEpoch && !isStopping.get() && !apiConnected.get() }
                                    )
                                    if (sessionEpoch.get() != myEpoch || isStopping.get()) return@launch
                                    if (apiProbe.isReady) {
                                        apiConnected.set(true)
                                        val modeLabel = aetherAdvancedConfig.psiphonMode.replaceFirstChar { it.uppercase() }
                                        onCoreLog(
                                            createCoreLogEntry(
                                                "[+] API proxy ready at $PROVIDER_HOST:$API_PORT (mode=${if (isApiHttpProxy) "HTTP" else "SOCKS5"}, http=${apiProbe.httpMs}ms)",
                                                isError = false,
                                                level = "INFO"
                                            )
                                        )
                                        onMetricsUpdate(null, null, "Psiphon Connected ($modeLabel)")
                                        onStateChanged(
                                            if (providerConnected.get()) VpnState.CONNECTED else VpnState.CONNECTING,
                                            if (providerConnected.get()) TunnelStatus.CONNECTED else TunnelStatus.CONNECTING,
                                            TunnelStatus.CONNECTED,
                                            null
                                        )
                                    } else {
                                        val apiErr = "API proxy failed readiness on $PROVIDER_HOST:$API_PORT " +
                                            "(mode=${if (isApiHttpProxy) "HTTP" else "SOCKS5"}, kind=${apiProbe.failureKind}): ${apiProbe.errorMessage ?: "no response"}"
                                        lastWarningLine = apiErr
                                        onCoreLog(createCoreLogEntry("[-] $apiErr", isError = true, level = "ERROR"))
                                        onStateChanged(
                                            if (providerConnected.get()) VpnState.CONNECTED else VpnState.CONNECTING,
                                            if (providerConnected.get()) TunnelStatus.CONNECTED else TunnelStatus.CONNECTING,
                                            TunnelStatus.ERROR,
                                            apiErr
                                        )
                                    }
                                }
                            } else if (lowerMsg.contains("[-] psiphon:") || lowerMsg.contains("psiphon's listener")) {
                                onStateChanged(
                                    if (providerConnected.get()) VpnState.CONNECTED else VpnState.CONNECTING,
                                    if (providerConnected.get()) TunnelStatus.CONNECTED else TunnelStatus.CONNECTING,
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

                        if (indicatesTunnelDrop && providerConnected.get() && sessionEpoch.get() == myEpoch && !isStopping.get()) {
                            providerConnected.set(false)
                            providerHttpProxyReady.set(false)
                            providerVerifyJob?.cancel()
                            onReadinessStageChanged?.invoke(ProxyReadinessStage.TUNNEL_ESTABLISHED, null)
                            onStateChanged(
                                VpnState.CONNECTING,
                                TunnelStatus.CONNECTING,
                                if (enableApiTunnel) TunnelStatus.CONNECTING else TunnelStatus.DISABLED,
                                null
                            )
                        }
                    }
                }

                val exitCode = process.waitFor()
                if (sessionEpoch.get() != myEpoch) return@launch
                watchdogJob?.cancel()
                providerVerifyJob?.cancel()
                apiVerifyJob?.cancel()
                isRunning.set(false)
                providerHttpProxyReady.set(false)
                if (aetherProcess === currentProcess) {
                    aetherProcess = null
                }

                if (!isStopping.get() && !timedOut.get()) {
                    val failureDetail = lastFatalErrorLine ?: lastWarningLine
                        ?: "Aether core process terminated unexpectedly (exit code $exitCode)"
                    onCoreLog(
                        createCoreLogEntry(
                            "[-] Aether core process exited with code $exitCode: $failureDetail",
                            isError = true,
                            level = "ERROR"
                        )
                    )
                    onReadinessStageChanged?.invoke(ProxyReadinessStage.FAILED, null)
                    onStateChanged(
                        VpnState.ERROR,
                        TunnelStatus.ERROR,
                        if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                        failureDetail
                    )
                }
            } catch (e: Exception) {
                if (sessionEpoch.get() != myEpoch) return@launch
                watchdogJob?.cancel()
                providerVerifyJob?.cancel()
                apiVerifyJob?.cancel()
                isRunning.set(false)
                providerHttpProxyReady.set(false)
                if (aetherProcess === currentProcess) {
                    aetherProcess = null
                }
                if (!isStopping.get() && !timedOut.get()) {
                    val errMsg = "Failed to execute Aether native binary: ${e.message ?: e.javaClass.simpleName}"
                    onCoreLog(createCoreLogEntry("[-] $errMsg", isError = true, level = "ERROR"))
                    onReadinessStageChanged?.invoke(ProxyReadinessStage.FAILED, null)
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
        myEpoch: Long,
        enableApiTunnel: Boolean,
        aetherAdvancedConfig: AetherAdvancedConfig,
        coroutineScope: CoroutineScope,
        onCoreLog: (NetworkLogEntry) -> Unit,
        onMetricsUpdate: (String?, String?, String?) -> Unit,
        onReadinessStageChanged: ((ProxyReadinessStage, ProxyProbeResult?) -> Unit)?,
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

                if (sessionEpoch.get() != myEpoch || isStopping.get()) {
                    stopSimulatedServers()
                    return@launch
                }

                isRunning.set(true)
                onReadinessStageChanged?.invoke(ProxyReadinessStage.PROCESS_STARTED, null)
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
                onReadinessStageChanged?.invoke(ProxyReadinessStage.TUNNEL_ESTABLISHED, null)
                onCoreLog(
                    createCoreLogEntry(
                        "[+] socks5 server listening on $PROVIDER_HOST:$PROVIDER_PORT",
                        isError = false,
                        level = "INFO"
                    )
                )

                val useFullHttpProbe = httpProbeOverride != null || requireSimulatedHttpProbe
                val providerProbe = if (useFullHttpProbe) {
                    verifyFullProxyReadiness(
                        host = PROVIDER_HOST,
                        port = PROVIDER_PORT,
                        probeUrl = readinessProbeUrl,
                        isHttpProxy = false,
                        onStage = { stage, partial ->
                            if (sessionEpoch.get() == myEpoch && !isStopping.get()) {
                                onReadinessStageChanged?.invoke(stage, partial)
                            }
                        }
                    )
                } else {
                    val ok = verifyProxyRoute(PROVIDER_HOST, PROVIDER_PORT)
                    ProxyProbeResult(
                        stage = if (ok) ProxyReadinessStage.PROXY_HTTP_VERIFIED else ProxyReadinessStage.FAILED,
                        failureKind = if (ok) ProxyFailureKind.NONE else ProxyFailureKind.SOCKS_HANDSHAKE_FAILED,
                        host = PROVIDER_HOST,
                        port = PROVIDER_PORT,
                        errorMessage = if (ok) null else "SOCKS5 handshake failed"
                    )
                }

                if (sessionEpoch.get() != myEpoch || isStopping.get()) return@launch
                if (!providerProbe.isReady) {
                    isRunning.set(false)
                    stopSimulatedServers()
                    val err = "Provider SOCKS5 listener failed verification on $PROVIDER_HOST:$PROVIDER_PORT (${providerProbe.failureKind}): ${providerProbe.errorMessage ?: "failed"}"
                    onCoreLog(createCoreLogEntry("[-] $err", isError = true, level = "ERROR"))
                    onReadinessStageChanged?.invoke(ProxyReadinessStage.FAILED, providerProbe)
                    onStateChanged(
                        VpnState.ERROR,
                        TunnelStatus.ERROR,
                        if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                        err
                    )
                    return@launch
                }
                onReadinessStageChanged?.invoke(ProxyReadinessStage.PROXY_HTTP_VERIFIED, providerProbe)

                val apiProbe = if (enableApiTunnel) {
                    onCoreLog(
                        createCoreLogEntry(
                            "[+] psiphon is ready; $PROVIDER_HOST:$API_PORT leaves through psiphon, carried by the tunnel",
                            isError = false,
                            level = "INFO"
                        )
                    )
                    if (useFullHttpProbe) {
                        verifyFullProxyReadiness(
                            host = PROVIDER_HOST,
                            port = API_PORT,
                            probeUrl = readinessProbeUrl,
                            isHttpProxy = false
                        )
                    } else {
                        val ok = verifyProxyRoute(PROVIDER_HOST, API_PORT)
                        ProxyProbeResult(
                            stage = if (ok) ProxyReadinessStage.PROXY_HTTP_VERIFIED else ProxyReadinessStage.FAILED,
                            failureKind = if (ok) ProxyFailureKind.NONE else ProxyFailureKind.SOCKS_HANDSHAKE_FAILED,
                            host = PROVIDER_HOST,
                            port = API_PORT
                        )
                    }
                } else {
                    ProxyProbeResult(ProxyReadinessStage.PROXY_HTTP_VERIFIED, ProxyFailureKind.NONE, PROVIDER_HOST, API_PORT)
                }

                if (sessionEpoch.get() != myEpoch || isStopping.get()) return@launch
                if (enableApiTunnel && !apiProbe.isReady) {
                    val err = "API SOCKS5 listener failed verification on $PROVIDER_HOST:$API_PORT"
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
                    if (sessionEpoch.get() == myEpoch && isRunning.get() && !isStopping.get()) {
                        isRunning.set(false)
                        stopSimulatedServers()
                        val crashMsg = "Aether core process exited unexpectedly (code 1)"
                        onCoreLog(createCoreLogEntry("[-] $crashMsg", isError = true, level = "ERROR"))
                        onReadinessStageChanged?.invoke(ProxyReadinessStage.FAILED, null)
                        onStateChanged(
                            VpnState.ERROR,
                            TunnelStatus.ERROR,
                            if (enableApiTunnel) TunnelStatus.ERROR else TunnelStatus.DISABLED,
                            crashMsg
                        )
                    }
                }
            } catch (e: Exception) {
                if (sessionEpoch.get() != myEpoch) return@launch
                isRunning.set(false)
                stopSimulatedServers()
                val errMsg = "Simulated tunnel startup failed: ${e.message}"
                onCoreLog(createCoreLogEntry("[-] $errMsg", isError = true, level = "ERROR"))
                onReadinessStageChanged?.invoke(ProxyReadinessStage.FAILED, null)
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
        server.bind(InetSocketAddress(InetAddress.getByName(PROVIDER_HOST), port))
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
        sessionEpoch.incrementAndGet()
        isStopping.set(true)
        isRunning.set(false)
        providerHttpProxyReady.set(false)
        watchdogJob?.cancel()
        watchdogJob = null
        providerVerifyJob?.cancel()
        providerVerifyJob = null
        apiVerifyJob?.cancel()
        apiVerifyJob = null
        monitorJob?.cancel()
        monitorJob = null
        stopSimulatedServers()

        val proc = aetherProcess
        aetherProcess = null
        if (proc != null) {
            runCatching {
                proc.destroy()
                if (!proc.waitFor(500L, TimeUnit.MILLISECONDS) && proc.isAlive) {
                    proc.destroyForcibly()
                    proc.waitFor(500L, TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    suspend fun verifyTcpListenerOpen(
        host: String,
        port: Int,
        timeoutMs: Int = 1000
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getByName(host), port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun verifySocks5Handshake(
        host: String,
        port: Int,
        connectTimeoutMs: Int = 1000,
        readTimeoutMs: Int = 1500
    ): Pair<Boolean, ProxyFailureKind> = withContext(Dispatchers.IO) {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(InetAddress.getByName(host), port), connectTimeoutMs)
        } catch (e: SocketTimeoutException) {
            return@withContext false to ProxyFailureKind.TIMEOUT
        } catch (_: Exception) {
            return@withContext false to ProxyFailureKind.PROXY_CONNECT_FAILED
        }
        try {
            socket.use { sock ->
                sock.soTimeout = readTimeoutMs
                val out = sock.getOutputStream()
                val input = sock.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val replyVer = input.read()
                val replyMethod = input.read()
                if (replyVer == 0x05 && replyMethod == 0x00) {
                    true to ProxyFailureKind.NONE
                } else {
                    false to ProxyFailureKind.SOCKS_HANDSHAKE_FAILED
                }
            }
        } catch (_: SocketTimeoutException) {
            false to ProxyFailureKind.TIMEOUT
        } catch (_: Exception) {
            false to ProxyFailureKind.SOCKS_HANDSHAKE_FAILED
        }
    }

    suspend fun verifyHttpThroughProxy(
        host: String,
        port: Int,
        probeUrl: String = readinessProbeUrl,
        isHttpProxy: Boolean = false,
        timeoutMs: Long = 5000L
    ): ProxyProbeResult = withContext(Dispatchers.IO) {
        val override = httpProbeOverride
        if (override != null) {
            return@withContext override(host, port, isHttpProxy)
        }
        val startMs = System.currentTimeMillis()
        val proxyAddr = InetSocketAddress(InetAddress.getByName(host), port)
        val proxyType = if (isHttpProxy) Proxy.Type.HTTP else Proxy.Type.SOCKS
        val probeClient = OkHttpClient.Builder()
            .proxy(Proxy(proxyType, proxyAddr))
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 1500L, TimeUnit.MILLISECONDS)
            .build()
        try {
            val req = Request.Builder()
                .url(probeUrl)
                .header("User-Agent", "AniCore-ProxyProbe/1.0")
                .header("Connection", "close")
                .build()
            probeClient.newCall(req).execute().use { resp ->
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                // Any valid HTTP response (including 2xx/3xx/403/404 from target) proves end-to-end proxy transport works.
                if (resp.code in 200..499) {
                    ProxyProbeResult(
                        stage = ProxyReadinessStage.PROXY_HTTP_VERIFIED,
                        failureKind = ProxyFailureKind.NONE,
                        host = host,
                        port = port,
                        httpMs = elapsed,
                        totalMs = elapsed,
                        httpCode = resp.code
                    )
                } else {
                    ProxyProbeResult(
                        stage = ProxyReadinessStage.SOCKS_HANDSHAKE_OK,
                        failureKind = ProxyFailureKind.HTTP_ERROR,
                        host = host,
                        port = port,
                        httpMs = elapsed,
                        totalMs = elapsed,
                        httpCode = resp.code,
                        errorMessage = "Proxy HTTP probe received HTTP ${resp.code}"
                    )
                }
            }
        } catch (e: Exception) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            val kind = classifyProxyException(e)
            ProxyProbeResult(
                stage = if (isHttpProxy) ProxyReadinessStage.SOCKS_LISTENER_OPEN else ProxyReadinessStage.SOCKS_HANDSHAKE_OK,
                failureKind = kind,
                host = host,
                port = port,
                httpMs = elapsed,
                totalMs = elapsed,
                errorMessage = sanitizeLogMessage(e.message ?: e.javaClass.simpleName)
            )
        } finally {
            runCatching { probeClient.dispatcher.executorService.shutdown() }
            runCatching { probeClient.connectionPool.evictAll() }
        }
    }

    internal fun classifyProxyException(e: Throwable): ProxyFailureKind {
        val msg = e.message.orEmpty().lowercase(Locale.US)
        return when {
            e is UnknownHostException || msg.contains("host unreachable") || msg.contains("unable to resolve") || msg.contains("dns") ->
                ProxyFailureKind.DNS_FAILED
            e is SSLException || msg.contains("ssl") || msg.contains("tls") || msg.contains("certificate") ->
                ProxyFailureKind.TLS_FAILED
            e is SocketTimeoutException || msg.contains("timed out") || msg.contains("timeout") ->
                ProxyFailureKind.TIMEOUT
            msg.contains("socks") || msg.contains("malformed") || msg.contains("invalid version") || msg.contains("auth") ->
                ProxyFailureKind.SOCKS_HANDSHAKE_FAILED
            e is ConnectException && msg.contains("127.0.0.1") ->
                ProxyFailureKind.PROXY_CONNECT_FAILED
            e is ConnectException || e is SocketException || msg.contains("refused") || msg.contains("reset") || msg.contains("closed") ->
                ProxyFailureKind.REMOTE_CONNECT_FAILED
            else -> ProxyFailureKind.REMOTE_CONNECT_FAILED
        }
    }

    suspend fun verifyFullProxyReadiness(
        host: String,
        port: Int,
        probeUrl: String = readinessProbeUrl,
        isHttpProxy: Boolean = false,
        timeoutMs: Long = 5000L,
        onStage: ((ProxyReadinessStage, ProxyProbeResult?) -> Unit)? = null
    ): ProxyProbeResult {
        val startMs = System.currentTimeMillis()
        val tcpStart = System.currentTimeMillis()
        val tcpOpen = verifyTcpListenerOpen(host, port)
        val tcpMs = (System.currentTimeMillis() - tcpStart).coerceAtLeast(0L)
        if (!tcpOpen) {
            return ProxyProbeResult(
                stage = ProxyReadinessStage.FAILED,
                failureKind = ProxyFailureKind.PROXY_CONNECT_FAILED,
                host = host,
                port = port,
                tcpConnectMs = tcpMs,
                totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                errorMessage = "Proxy TCP listener not accepting connections at $host:$port"
            )
        }
        onStage?.invoke(
            ProxyReadinessStage.SOCKS_LISTENER_OPEN,
            ProxyProbeResult(ProxyReadinessStage.SOCKS_LISTENER_OPEN, ProxyFailureKind.NONE, host, port, tcpConnectMs = tcpMs)
        )

        var handshakeMs = 0L
        if (!isHttpProxy) {
            val hsStart = System.currentTimeMillis()
            val (hsOk, hsFailure) = verifySocks5Handshake(host, port)
            handshakeMs = (System.currentTimeMillis() - hsStart).coerceAtLeast(0L)
            if (!hsOk) {
                return ProxyProbeResult(
                    stage = ProxyReadinessStage.SOCKS_LISTENER_OPEN,
                    failureKind = hsFailure,
                    host = host,
                    port = port,
                    tcpConnectMs = tcpMs,
                    handshakeMs = handshakeMs,
                    totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                    errorMessage = "SOCKS5 handshake failed at $host:$port ($hsFailure)"
                )
            }
            onStage?.invoke(
                ProxyReadinessStage.SOCKS_HANDSHAKE_OK,
                ProxyProbeResult(ProxyReadinessStage.SOCKS_HANDSHAKE_OK, ProxyFailureKind.NONE, host, port, tcpConnectMs = tcpMs, handshakeMs = handshakeMs)
            )
        }

        val httpResult = verifyHttpThroughProxy(host, port, probeUrl, isHttpProxy, timeoutMs = timeoutMs)
        val totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        return httpResult.copy(
            tcpConnectMs = tcpMs,
            handshakeMs = handshakeMs,
            totalMs = totalMs
        )
    }

    private suspend fun verifyFullProxyReadinessWithRetries(
        host: String,
        port: Int,
        probeUrl: String,
        isHttpProxy: Boolean,
        maxAttempts: Int = 25,
        delayMs: Long = 300L,
        timeoutMs: Long = 5000L,
        shouldContinue: () -> Boolean = { true },
        onStage: ((ProxyReadinessStage, ProxyProbeResult?) -> Unit)? = null
    ): ProxyProbeResult {
        var lastResult = ProxyProbeResult(
            stage = ProxyReadinessStage.FAILED,
            failureKind = ProxyFailureKind.PROXY_CONNECT_FAILED,
            host = host,
            port = port,
            errorMessage = "Verification cancelled before first attempt"
        )
        repeat(maxAttempts) { attempt ->
            if (!shouldContinue()) return lastResult
            lastResult = verifyFullProxyReadiness(host, port, probeUrl, isHttpProxy, timeoutMs = timeoutMs, onStage = onStage)
            if (lastResult.isReady) {
                return lastResult
            }
            if (attempt < maxAttempts - 1 && shouldContinue()) {
                delay(delayMs)
            }
        }
        return lastResult
    }

    /**
     * Verifies that the local SOCKS5 proxy at [host]:[port] is actively accepting connections
     * AND answering the RFC 1928 SOCKS5 greeting (`[0x05, 0x01, 0x00]` -> `[0x05, 0x00]`).
     *
     * In Aether v2.4.0+ (including v2.5.0), listeners are bound at startup (`Listeners::bind`)
     * before the tunnel is validated, and only answer the SOCKS5 greeting once `socks::serve` is
     * actively serving the validated tunnel stack.
     */
    suspend fun verifyProxyRoute(host: String, port: Int): Boolean =
        verifySocks5Handshake(host, port).first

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
            .replace(SENSITIVE_QUERY_REGEX, "$1***REDACTED***")
            .replace(SENSITIVE_HEADER_REGEX, "$1: ***REDACTED***")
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
