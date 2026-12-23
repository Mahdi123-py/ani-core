package com.example.data.anicli

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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

enum class GlobalVerificationState {
    UNKNOWN,
    CHECKING_SESSION,
    SESSION_READY,
    VERIFICATION_REQUIRED,
    MANUAL_VERIFICATION_REQUIRED,
    MANUAL_VERIFICATION_IN_PROGRESS,
    VERIFICATION_COMPLETED,
    SESSION_EXPIRED,
    VERIFICATION_FAILED
}

enum class MiruroOperationType {
    HOME,
    SEARCH,
    DETAILS,
    EPISODES,
    SUBTITLES,
    PLAYBACK
}

data class PendingMiruroOperation(
    val id: String,
    val type: MiruroOperationType,
    val label: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

interface MiruroSessionProbeAdapter {
    fun hasRetainedLiveSession(): Boolean
    fun canProbePersistedSession(): Boolean = false
    suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult
    fun onBrowserDataCleared() {}
}

/**
 * Single centralized coordinator for Miruro browser session verification across Ani-Core
 * (Home, Search, Details, Episodes, Subtitles, Playback, and Next/Previous Episode).
 *
 * Design guarantees:
 * - Always wraps the existing [MiruroGeckoManager] / retained GeckoSession; never creates
 *   a second browser engine or falls back to OkHttp / GeckoWebExecutor.
 * - Single-flight coordination: concurrent Miruro requests share ONE session check and
 *   ONE manual browser verification popup.
 * - Never exposes cookies, session IDs, or challenge credentials in UI state or logs.
 * - Never uses `runBlocking` on the main thread.
 */
class GlobalVerificationManager internal constructor(
    private val probeAdapter: MiruroSessionProbeAdapter,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private val checkMutex = Mutex()
    private var inFlightCheck: CompletableDeferred<Boolean>? = null
    private var everVerifiedInLifecycle = false
    private var sessionKnownReusable = false
    private var legacySyncJob: kotlinx.coroutines.Job? = null

    private val _state = MutableStateFlow(GlobalVerificationState.UNKNOWN)
    val state: StateFlow<GlobalVerificationState> = _state.asStateFlow()

    private val _showBrowserDialog = MutableStateFlow(false)
    val showBrowserDialog: StateFlow<Boolean> = _showBrowserDialog.asStateFlow()

    private val _dialogInitialUrl = MutableStateFlow(MiruroProvider.DEFAULT_BASE_URL)
    val dialogInitialUrl: StateFlow<String> = _dialogInitialUrl.asStateFlow()

    private val _pendingOperations = MutableStateFlow<List<PendingMiruroOperation>>(emptyList())
    val pendingOperations: StateFlow<List<PendingMiruroOperation>> = _pendingOperations.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _verificationEpoch = MutableStateFlow(0L)
    val verificationEpoch: StateFlow<Long> = _verificationEpoch.asStateFlow()

    private val _isIndicatorVisible = MutableStateFlow(false)
    val isIndicatorVisible: StateFlow<Boolean> = _isIndicatorVisible.asStateFlow()

    /**
     * Registers a pending Miruro operation without starting a popup loop.
     */
    fun registerPendingOperation(operation: PendingMiruroOperation) {
        _pendingOperations.update { current ->
            val filtered = current.filterNot { it.id == operation.id }
            (filtered + operation).takeLast(12)
        }
    }

    fun clearPendingOperation(id: String) {
        _pendingOperations.update { current -> current.filterNot { it.id == id } }
    }

    fun clearPendingOperationsOfType(type: MiruroOperationType) {
        _pendingOperations.update { current -> current.filterNot { it.type == type } }
    }

    /**
     * Called when any Miruro operation detects a Cloudflare challenge or missing session.
     * Single-flight: checks if an existing retained GeckoSession is already reusable first.
     * Returns `true` if a reusable verified session is ready immediately, or `false` if
     * manual browser verification is required (with the operation kept pending).
     */
    suspend fun ensureSessionOrRequestVerification(
        operation: PendingMiruroOperation,
        targetUrl: String = MiruroProvider.DEFAULT_BASE_URL
    ): Boolean {
        registerPendingOperation(operation)

        if (_state.value == GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS) {
            return false
        }

        val existingDeferred = checkMutex.withLock {
            val active = inFlightCheck
            if (active != null && !active.isCompleted) {
                active
            } else {
                val created = CompletableDeferred<Boolean>()
                inFlightCheck = created
                null
            }
        }

        if (existingDeferred != null) {
            return existingDeferred.await()
        }

        val ownDeferred = checkMutex.withLock { inFlightCheck } ?: return false
        return try {
            _lastError.value = null
            _state.value = GlobalVerificationState.CHECKING_SESSION
            _isIndicatorVisible.value = true

            val probeResult = if (probeAdapter.hasRetainedLiveSession() || probeAdapter.canProbePersistedSession()) {
                probeAdapter.probeExistingSession(targetUrl)
            } else {
                MiruroSessionProbeResult.NO_LIVE_SESSION
            }

            when (probeResult) {
                MiruroSessionProbeResult.REUSABLE -> {
                    everVerifiedInLifecycle = true
                    sessionKnownReusable = true
                    _lastError.value = null
                    _showBrowserDialog.value = false
                    _state.value = GlobalVerificationState.VERIFICATION_COMPLETED
                    _verificationEpoch.update { it + 1L }
                    _pendingOperations.value = emptyList()
                    scheduleCompletedAutoDismiss()
                    ownDeferred.complete(true)
                    true
                }
                MiruroSessionProbeResult.CHALLENGE_REQUIRED,
                MiruroSessionProbeResult.NO_LIVE_SESSION -> {
                    sessionKnownReusable = false
                    val wasReady = everVerifiedInLifecycle
                    _state.value = if (wasReady) {
                        GlobalVerificationState.SESSION_EXPIRED
                    } else {
                        GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED
                    }
                    _dialogInitialUrl.value = sanitizeTargetUrl(targetUrl)
                    _isIndicatorVisible.value = true
                    ownDeferred.complete(false)
                    false
                }
                MiruroSessionProbeResult.FAILED -> {
                    sessionKnownReusable = false
                    _lastError.value = "Could not check your Miruro session. Please retry."
                    _state.value = GlobalVerificationState.VERIFICATION_FAILED
                    _dialogInitialUrl.value = sanitizeTargetUrl(targetUrl)
                    _isIndicatorVisible.value = true
                    ownDeferred.complete(false)
                    false
                }
            }
        } catch (ce: CancellationException) {
            ownDeferred.cancel(ce)
            throw ce
        } catch (t: Throwable) {
            _lastError.value = t.message ?: "Unable to verify Miruro session."
            _state.value = GlobalVerificationState.VERIFICATION_FAILED
            _isIndicatorVisible.value = true
            ownDeferred.complete(false)
            false
        } finally {
            checkMutex.withLock {
                if (inFlightCheck === ownDeferred) {
                    inFlightCheck = null
                }
            }
        }
    }

    /**
     * Marks that a live Miruro response failed with a Cloudflare challenge without forcing
     * an immediate browser popup loop. Triggers a single-flight session check.
     */
    fun notifyChallengeDetected(
        operation: PendingMiruroOperation,
        targetUrl: String = MiruroProvider.DEFAULT_BASE_URL
    ) {
        registerPendingOperation(operation)
        val current = _state.value
        if (current == GlobalVerificationState.CHECKING_SESSION ||
            current == GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS
        ) {
            return
        }
        scope.launch {
            ensureSessionOrRequestVerification(operation = operation, targetUrl = targetUrl)
        }
    }

    /**
     * Opens the single shared manual verification browser dialog.
     */
    fun requestManualVerification(initialUrl: String = MiruroProvider.DEFAULT_BASE_URL) {
        _dialogInitialUrl.value = sanitizeTargetUrl(initialUrl)
        _lastError.value = null
        _state.value = GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS
        _showBrowserDialog.value = true
        _isIndicatorVisible.value = true
    }

    /**
     * Probes any live or persisted GeckoView session first, and only opens the manual
     * verification browser dialog if the session is actually missing or challenged.
     * Transient errors (FAILED) never force open a Cloudflare verification dialog.
     */
    fun requestVerificationIfNeeded(initialUrl: String = MiruroProvider.DEFAULT_BASE_URL) {
        val sanitizedUrl = sanitizeTargetUrl(initialUrl)
        val op = _pendingOperations.value.lastOrNull() ?: PendingMiruroOperation(
            id = "verification_check",
            type = MiruroOperationType.HOME,
            label = "Miruro access"
        )
        scope.launch {
            val reused = ensureSessionOrRequestVerification(op, sanitizedUrl)
            val currentState = _state.value
            if (!reused &&
                (currentState == GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED ||
                    currentState == GlobalVerificationState.SESSION_EXPIRED)
            ) {
                requestManualVerification(sanitizedUrl)
            }
        }
    }

    /**
     * Retries session verification after a failure or expiration.
     * Opens the manual browser dialog only when the probe confirms a challenge or missing session.
     */
    fun retryVerification(targetUrl: String = _dialogInitialUrl.value) {
        val sanitizedUrl = sanitizeTargetUrl(targetUrl)
        val op = _pendingOperations.value.lastOrNull() ?: PendingMiruroOperation(
            id = "manual_retry",
            type = MiruroOperationType.HOME,
            label = "Miruro access"
        )
        scope.launch {
            val reused = ensureSessionOrRequestVerification(op, sanitizedUrl)
            val currentState = _state.value
            if (!reused &&
                currentState != GlobalVerificationState.VERIFICATION_FAILED &&
                (currentState == GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED ||
                    currentState == GlobalVerificationState.SESSION_EXPIRED)
            ) {
                requestManualVerification(sanitizedUrl)
            }
        }
    }

    fun onManualVerificationSucceeded() {
        everVerifiedInLifecycle = true
        sessionKnownReusable = true
        _showBrowserDialog.value = false
        _lastError.value = null
        _state.value = GlobalVerificationState.VERIFICATION_COMPLETED
        _isIndicatorVisible.value = true
        _verificationEpoch.update { it + 1L }
        _pendingOperations.value = emptyList()
        scheduleCompletedAutoDismiss()
    }

    fun onManualVerificationCancelled() {
        _showBrowserDialog.value = false
        if (_state.value == GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS) {
            if (sessionKnownReusable && probeAdapter.hasRetainedLiveSession()) {
                everVerifiedInLifecycle = true
                _state.value = GlobalVerificationState.SESSION_READY
                _lastError.value = null
                _isIndicatorVisible.value = false
            } else {
                _state.value = if (everVerifiedInLifecycle) {
                    GlobalVerificationState.SESSION_EXPIRED
                } else {
                    GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED
                }
                _isIndicatorVisible.value = _pendingOperations.value.isNotEmpty()
            }
        }
    }

    fun onManualVerificationFailed(message: String?) {
        sessionKnownReusable = false
        _showBrowserDialog.value = false
        _lastError.value = message?.takeIf { it.isNotBlank() } ?: "Verification could not be completed."
        _state.value = GlobalVerificationState.VERIFICATION_FAILED
        _isIndicatorVisible.value = true
    }

    fun onHealthyMiruroResponse() {
        everVerifiedInLifecycle = true
        sessionKnownReusable = true
        if (_state.value != GlobalVerificationState.SESSION_READY &&
            _state.value != GlobalVerificationState.VERIFICATION_COMPLETED
        ) {
            _state.value = GlobalVerificationState.SESSION_READY
            _lastError.value = null
            _isIndicatorVisible.value = false
        }
    }

    fun onBrowserDataCleared() {
        everVerifiedInLifecycle = false
        sessionKnownReusable = false
        _showBrowserDialog.value = false
        _lastError.value = null
        _pendingOperations.value = emptyList()
        _state.value = GlobalVerificationState.UNKNOWN
        _isIndicatorVisible.value = false
        probeAdapter.onBrowserDataCleared()
    }

    fun dismissIndicator() {
        if (_state.value != GlobalVerificationState.CHECKING_SESSION &&
            _state.value != GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS
        ) {
            _isIndicatorVisible.value = false
        }
    }

    fun bindLegacyStateFlow(legacyFlow: StateFlow<MiruroVerificationState>) {
        legacySyncJob?.cancel()
        syncFromLegacyState(legacyFlow.value)
        legacySyncJob = scope.launch {
            legacyFlow.collect { legacyState ->
                syncFromLegacyState(legacyState)
            }
        }
    }

    fun syncFromLegacyState(legacyState: MiruroVerificationState) {
        if (_state.value == GlobalVerificationState.CHECKING_SESSION ||
            _state.value == GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS
        ) {
            return
        }
        when (legacyState) {
            MiruroVerificationState.VERIFIED -> {
                everVerifiedInLifecycle = true
                sessionKnownReusable = true
                if (_state.value == GlobalVerificationState.UNKNOWN ||
                    _state.value == GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED ||
                    _state.value == GlobalVerificationState.SESSION_EXPIRED ||
                    _state.value == GlobalVerificationState.VERIFICATION_FAILED
                ) {
                    _state.value = GlobalVerificationState.SESSION_READY
                    _lastError.value = null
                    _isIndicatorVisible.value = false
                }
            }
            MiruroVerificationState.CHALLENGE_DETECTED -> {
                sessionKnownReusable = false
                if (_state.value == GlobalVerificationState.UNKNOWN ||
                    _state.value == GlobalVerificationState.SESSION_READY
                ) {
                    _state.value = if (everVerifiedInLifecycle) {
                        GlobalVerificationState.SESSION_EXPIRED
                    } else {
                        GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED
                    }
                    _isIndicatorVisible.value = true
                }
            }
            MiruroVerificationState.SESSION_EXPIRED -> {
                sessionKnownReusable = false
                if (_state.value != GlobalVerificationState.VERIFICATION_COMPLETED) {
                    _state.value = GlobalVerificationState.SESSION_EXPIRED
                    _isIndicatorVisible.value = true
                }
            }
            MiruroVerificationState.VERIFICATION_FAILED -> {
                sessionKnownReusable = false
                if (_state.value == GlobalVerificationState.UNKNOWN ||
                    _state.value == GlobalVerificationState.SESSION_READY
                ) {
                    _state.value = GlobalVerificationState.VERIFICATION_FAILED
                }
            }
            else -> Unit
        }
    }

    private fun scheduleCompletedAutoDismiss() {
        val completedEpoch = _verificationEpoch.value
        scope.launch {
            delay(2_400L)
            if (_verificationEpoch.value == completedEpoch &&
                _state.value == GlobalVerificationState.VERIFICATION_COMPLETED
            ) {
                _state.value = GlobalVerificationState.SESSION_READY
                _isIndicatorVisible.value = false
            }
        }
    }

    private fun sanitizeTargetUrl(rawUrl: String): String {
        return if (MiruroGeckoManager.isAllowedMiruroBridgeUrl(rawUrl)) {
            rawUrl
        } else {
            MiruroProvider.DEFAULT_BASE_URL
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: GlobalVerificationManager? = null

        fun getInstance(context: Context): GlobalVerificationManager {
            val appContext = context.applicationContext ?: context
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: createForContext(appContext).also { INSTANCE = it }
            }
        }

        private fun createForContext(appContext: Context): GlobalVerificationManager {
            val clearingFlag = java.util.concurrent.atomic.AtomicBoolean(false)
            val adapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean {
                    val mgr = MiruroGeckoManager.getInstance(appContext)
                    return mgr.hasLiveVerifiedSession()
                }

                override fun canProbePersistedSession(): Boolean = true

                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult {
                    val mgr = MiruroGeckoManager.getInstance(appContext)
                    return mgr.probeExistingSessionForReuse(targetUrl)
                }

                override fun onBrowserDataCleared() {
                    MiruroScopedCookieJar.sharedStore.clear()
                    if (!clearingFlag.compareAndSet(false, true)) return
                    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
                        try {
                            MiruroGeckoManager.getInstance(appContext).clearMiruroBrowserData()
                        } finally {
                            clearingFlag.set(false)
                        }
                    }
                }
            }
            val manager = GlobalVerificationManager(probeAdapter = adapter)
            val geckoManager = MiruroGeckoManager.getInstance(appContext)
            manager.bindLegacyStateFlow(geckoManager.verificationState)
            return manager
        }

        fun resetForTesting() {
            synchronized(this) {
                INSTANCE = null
            }
        }
    }
}
