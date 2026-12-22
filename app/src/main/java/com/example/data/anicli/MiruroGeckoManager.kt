package com.example.data.anicli

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class MiruroPageInspection(
    val url: String,
    val title: String,
    val readyState: String,
    val isChallenge: Boolean,
    val hasItemsMarker: Boolean,
    val hasZeroResultsText: Boolean,
    val domResultCount: Int
)

data class MiruroPageExtraction(
    val url: String,
    val title: String,
    val readyState: String,
    val isChallenge: Boolean,
    val hasItemsMarker: Boolean,
    val hasZeroResultsText: Boolean,
    val html: String,
    val domItems: List<MiruroDomSearchEntry>,
    val homeSections: List<MiruroDomHomeSection> = emptyList(),
    val listingItems: List<MiruroDomSearchEntry> = emptyList(),
    val categoryLinks: List<MiruroCategoryLinkEntry> = emptyList(),
    val pagination: MiruroPaginationInfo = MiruroPaginationInfo()
)

data class MiruroDomSearchEntry(
    val id: String,
    val title: String,
    val poster: String,
    val rating: Double = 0.0,
    val episodes: Int = 0,
    val year: String = ""
)

data class MiruroDomHomeSection(
    val title: String,
    val items: List<MiruroDomSearchEntry>,
    val viewAllUrl: String = ""
)

data class MiruroCategoryLinkEntry(
    val title: String,
    val url: String
)

data class MiruroPaginationInfo(
    val page: Int = 1,
    val hasNextPage: Boolean = false,
    val nextUrl: String = ""
)

enum class MiruroSessionProbeResult {
    REUSABLE,
    NO_LIVE_SESSION,
    CHALLENGE_REQUIRED,
    FAILED
}

/**
 * Manages a single shared Mozilla [GeckoRuntime] and verified non-private [GeckoSession]
 * for Miruro access.
 *
 * Architecture:
 * - **Verification gate**: Inspects the actual active [GeckoSession] (HTTPS Miruro origin,
 *   non-blank non-challenge title, completed load, and live `miruro_bridge` DOM inspection
 *   when connected). Never uses `GeckoWebExecutor.fetch()` as the verification gate.
 * - **Search & page transport ([MiruroBrowserTransport])**: Navigates the **exact same
 *   verified [GeckoSession]** to `https://miruro.cx/search?q=...` (and `/watch/...`) as a
 *   normal top-level browser navigation, then extracts page content via the session-scoped
 *   built-in `miruro_bridge` content script (`nativeMessagingFromContent`).
 * - **No cookie extraction, no Chrome UA spoofing, no silent `GeckoWebExecutor` fallback.**
 */
class MiruroGeckoManager private constructor(private val appContext: Context) {

    interface BrowserDialogCallbacks {
        fun onLocationChanged(url: String)
        fun onPageStart(url: String)
        fun onProgressChange(progress: Int)
        fun onPageStop(success: Boolean)
        fun onTitleChange(title: String?)
        fun onChallengeObserved() {}
    }

    val verificationController = MiruroVerificationController()
    val verificationState: StateFlow<MiruroVerificationState> = verificationController.state
    val verificationError: StateFlow<String?> = verificationController.lastError
    val autoPromptSuppressed: StateFlow<Boolean> = verificationController.autoPromptSuppressed

    private val _isRuntimeInitialized = MutableStateFlow(false)
    val isRuntimeInitialized: StateFlow<Boolean> = _isRuntimeInitialized.asStateFlow()

    private val _isClearingData = MutableStateFlow(false)
    val isClearingData: StateFlow<Boolean> = _isClearingData.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _diagnostics = MutableStateFlow(MiruroRuntimeDiagnostics())
    val diagnostics: StateFlow<MiruroRuntimeDiagnostics> = _diagnostics.asStateFlow()

    @Volatile
    private var runtime: GeckoRuntime? = null

    @Volatile
    private var bridgeExtension: WebExtension? = null

    @Volatile
    private var activeVerificationSession: GeckoSession? = null

    @Volatile
    private var retainedVerifiedSession: GeckoSession? = null

    @Volatile
    private var activeBridgePort: WebExtension.Port? = null

    @Volatile
    private var bridgePortReadySignal: CompletableDeferred<WebExtension.Port> = CompletableDeferred()

    @Volatile
    private var dialogCallbacks: BrowserDialogCallbacks? = null

    @Volatile
    private var activeNavigationWaiter: CompletableDeferred<Boolean>? = null

    @Volatile
    private var activeNavigationStarted: Boolean = false

    @Volatile
    private var verifiedSessionIdentityRef: GeckoSession? = null

    @Volatile
    private var knownSessionOpen: Boolean = false

    @Volatile
    private var latestLoadErrorMessage: String? = null

    @Volatile
    private var latestPageUrl: String = ""

    @Volatile
    private var latestPageTitle: String? = null

    @Volatile
    private var latestIsLoading: Boolean = false

    @Volatile
    private var latestLoadSucceeded: Boolean = true

    @Volatile
    private var sawChallengeInCurrentFlow: Boolean = false

    private val requestCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val runtimeMutex = Mutex()
    private val navigationMutex = Mutex()
    private val pendingInspections = ConcurrentHashMap<String, CompletableDeferred<MiruroPageInspection>>()
    private val pendingExtractions = ConcurrentHashMap<String, CompletableDeferred<MiruroPageExtraction>>()
    private val pendingRevealAcks = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    val httpTransport: MiruroHttpTransport = MiruroBrowserTransport()

    /**
     * Lazily initializes the single shared [GeckoRuntime] and awaits installation of the
     * narrowly scoped `miruro_bridge` built-in WebExtension before pages are loaded.
     */
    suspend fun ensureRuntime(): GeckoRuntime = runtimeMutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            val existingRuntime = runtime
            if (existingRuntime != null) {
                ensureBridgeExtensionInstalled(existingRuntime)
                return@withContext existingRuntime
            }

            val startNs = System.nanoTime()
            val settings = GeckoRuntimeSettings.Builder()
                .javaScriptEnabled(true)
                .consoleOutput(false)
                .build()
            val created = try {
                GeckoRuntime.create(appContext, settings)
            } catch (t: Throwable) {
                throw IOException(
                    "Failed to initialize Mozilla GeckoView runtime: ${t.message ?: t.javaClass.simpleName}",
                    t
                )
            }
            runtime = created
            _diagnostics.update {
                it.copy(
                    runtimeIdentityHash = identityHash(created),
                    executorIdentityHash = null,
                    executorMatchesRuntime = true
                )
            }
            ensureBridgeExtensionInstalled(created)
            _isRuntimeInitialized.value = true
            val initMs = (System.nanoTime() - startNs) / 1_000_000L
            Log.i(
                TAG,
                "Initialized shared GeckoRuntime (version=$GECKOVIEW_VERSION, runtime=${identityHash(created)}, initMs=$initMs)"
            )
            created
        }
    }

    private suspend fun ensureBridgeExtensionInstalled(targetRuntime: GeckoRuntime): WebExtension? {
        bridgeExtension?.let { return it }
        return try {
            val ext = awaitGeckoResult(
                targetRuntime.webExtensionController.ensureBuiltIn(BRIDGE_EXTENSION_URI, BRIDGE_EXTENSION_ID)
            )
            if (ext != null) {
                bridgeExtension = ext
                ext.setMessageDelegate(bridgeMessageDelegate, BRIDGE_NATIVE_APP)
                _diagnostics.update { it.copy(bridgeInstalled = true) }
                Log.i(TAG, "Installed Miruro bridge extension ($BRIDGE_EXTENSION_ID)")
            }
            ext
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Could not install Miruro bridge extension: ${t.message}")
            _diagnostics.update { it.copy(bridgeInstalled = false) }
            null
        }
    }

    private fun attachSessionDelegates(session: GeckoSession) {
        bridgeExtension?.let { ext ->
            // Required by Mozilla GeckoView for nativeMessagingFromContent!
            runCatching {
                session.webExtensionController.setMessageDelegate(
                    ext,
                    bridgeMessageDelegate,
                    BRIDGE_NATIVE_APP
                )
            }.onFailure { err ->
                Log.w(TAG, "Could not attach session bridge delegate: ${err.message}")
            }
        }

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val allowed = isAllowedVerificationUri(request.uri)
                return GeckoResult.fromValue(if (allowed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank()) {
                    latestPageUrl = url
                    if (MiruroChallengeDetector.isChallengeUrl(url)) {
                        sawChallengeInCurrentFlow = true
                        dialogCallbacks?.onChallengeObserved()
                    }
                    _diagnostics.update { it.copy(lastBrowserUrl = url) }
                    dialogCallbacks?.onLocationChanged(url)
                }
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                latestLoadSucceeded = false
                latestLoadErrorMessage = "Load error (category=${error.category}, code=${error.code})"
                activeNavigationWaiter?.complete(false)
                return null
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                latestPageUrl = url
                latestIsLoading = true
                latestLoadSucceeded = true
                latestLoadErrorMessage = null
                activeNavigationStarted = true
                if (MiruroChallengeDetector.isChallengeUrl(url)) {
                    sawChallengeInCurrentFlow = true
                    dialogCallbacks?.onChallengeObserved()
                }
                bridgePortReadySignal = CompletableDeferred()
                updateBrowserPageState(url, latestPageTitle, isLoading = true, lastLoadSucceeded = true)
                dialogCallbacks?.onPageStart(url)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                dialogCallbacks?.onProgressChange(progress.coerceIn(0, 100))
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                latestIsLoading = false
                latestLoadSucceeded = success
                updateBrowserPageState(latestPageUrl, latestPageTitle, isLoading = false, lastLoadSucceeded = success)
                dialogCallbacks?.onPageStop(success)
                if (activeNavigationStarted) {
                    activeNavigationWaiter?.complete(success)
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                latestPageTitle = title
                if (MiruroChallengeDetector.isChallengePageTitle(title)) {
                    sawChallengeInCurrentFlow = true
                    dialogCallbacks?.onChallengeObserved()
                }
                updateBrowserPageState(latestPageUrl, title, isLoading = latestIsLoading, lastLoadSucceeded = latestLoadSucceeded)
                dialogCallbacks?.onTitleChange(title)
            }
        }
    }

    private fun isAuthoritativeBridgeSender(sender: WebExtension.MessageSender): Boolean {
        val authoritative = retainedVerifiedSession ?: activeVerificationSession ?: return false
        val isOpen = if (isMainThread()) {
            authoritative.isOpen.also { knownSessionOpen = it }
        } else {
            knownSessionOpen
        }
        if (!isOpen) return false
        if (sender.session !== authoritative) return false
        return isMiruroHttpsUrl(sender.url)
    }

    private val bridgeMessageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            if (port.name != BRIDGE_NATIVE_APP) return
            if (!isAuthoritativeBridgeSender(port.sender)) {
                Log.w(
                    TAG,
                    "[Miruro] rejected bridge connect (sessionMatch=${port.sender.session === (retainedVerifiedSession ?: activeVerificationSession)}, " +
                        "miruroHttps=${isMiruroHttpsUrl(port.sender.url)})"
                )
                runCatching { port.disconnect() }
                return
            }
            activeBridgePort = port
            port.setDelegate(bridgePortDelegate)
            if (!bridgePortReadySignal.isCompleted) {
                bridgePortReadySignal.complete(port)
            }
            _diagnostics.update { it.copy(bridgeConnected = true) }
            Log.i(
                TAG,
                "[Miruro] bridgeConnected=true bridgeSessionMatch=true " +
                    "host=${runCatching { URI(port.sender.url).host }.getOrNull()}"
            )
        }
    }

    private val bridgePortDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            if (port !== activeBridgePort || !isAuthoritativeBridgeSender(port.sender)) {
                Log.w(TAG, "[Miruro] ignored bridge message from non-authoritative session")
                return
            }
            val json = message as? JSONObject ?: return
            val type = json.optString("type")
            val id = json.optString("id")
            when (type) {
                "PAGE_INSPECTION" -> {
                    val deferred = pendingInspections.remove(id) ?: return
                    if (!json.optBoolean("ok", false)) {
                        deferred.completeExceptionally(IOException(json.optString("error", "Inspection failed")))
                        return
                    }
                    deferred.complete(
                        MiruroPageInspection(
                            url = json.optString("url", ""),
                            title = json.optString("title", ""),
                            readyState = json.optString("readyState", ""),
                            isChallenge = json.optBoolean("isChallenge", false),
                            hasItemsMarker = json.optBoolean("hasItemsMarker", false),
                            hasZeroResultsText = json.optBoolean("hasZeroResultsText", false),
                            domResultCount = json.optInt("domResultCount", 0)
                        )
                    )
                }
                "REVEAL_ACK" -> {
                    pendingRevealAcks.remove(id)?.complete(true)
                }
                "PAGE_EXTRACTION" -> {
                    val deferred = pendingExtractions.remove(id) ?: return
                    if (!json.optBoolean("ok", false)) {
                        deferred.completeExceptionally(IOException(json.optString("error", "Extraction failed")))
                        return
                    }
                    fun parseEntryArray(arr: JSONArray?): List<MiruroDomSearchEntry> {
                        if (arr == null) return emptyList()
                        return buildList {
                            for (i in 0 until arr.length()) {
                                val obj = arr.optJSONObject(i) ?: continue
                                val itemId = obj.optString("id", "").trim()
                                val itemTitle = obj.optString("title", "").trim()
                                if (itemId.isNotBlank() && itemTitle.isNotBlank()) {
                                    add(
                                        MiruroDomSearchEntry(
                                            id = itemId,
                                            title = itemTitle,
                                            poster = obj.optString("poster", "").trim(),
                                            rating = obj.optDouble("rating", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                                            episodes = obj.optInt("episodes", 0).coerceAtLeast(0),
                                            year = obj.optString("year", "").trim().take(4)
                                        )
                                    )
                                }
                            }
                        }
                    }

                    val domItems = parseEntryArray(json.optJSONArray("domItems"))
                    val listingItems = parseEntryArray(json.optJSONArray("listingItems"))

                    val sectionsArr = json.optJSONArray("homeSections") ?: JSONArray()
                    val homeSections = buildList {
                        for (i in 0 until sectionsArr.length()) {
                            val secObj = sectionsArr.optJSONObject(i) ?: continue
                            val secTitle = secObj.optString("title", "").trim()
                            val items = parseEntryArray(secObj.optJSONArray("items"))
                            if (secTitle.isNotBlank() && items.isNotEmpty()) {
                                add(
                                    MiruroDomHomeSection(
                                        title = secTitle,
                                        items = items,
                                        viewAllUrl = secObj.optString("viewAllUrl", "").trim()
                                    )
                                )
                            }
                        }
                    }

                    val linksArr = json.optJSONArray("categoryLinks") ?: JSONArray()
                    val categoryLinks = buildList {
                        for (i in 0 until linksArr.length()) {
                            val linkObj = linksArr.optJSONObject(i) ?: continue
                            val linkTitle = linkObj.optString("title", "").trim()
                            val linkUrl = linkObj.optString("url", "").trim()
                            if (linkTitle.isNotBlank() && isAllowedMiruroBridgeUrl(linkUrl)) {
                                add(MiruroCategoryLinkEntry(title = linkTitle, url = linkUrl))
                            }
                        }
                    }

                    val pagObj = json.optJSONObject("pagination")
                    val pagination = if (pagObj != null) {
                        val nextUrl = pagObj.optString("nextUrl", "").trim()
                            .takeIf { it.isNotBlank() && isAllowedMiruroBridgeUrl(it) }.orEmpty()
                        MiruroPaginationInfo(
                            page = pagObj.optInt("page", 1).coerceAtLeast(1),
                            hasNextPage = pagObj.optBoolean("hasNextPage", false) && nextUrl.isNotBlank(),
                            nextUrl = nextUrl
                        )
                    } else {
                        MiruroPaginationInfo()
                    }

                    deferred.complete(
                        MiruroPageExtraction(
                            url = json.optString("url", ""),
                            title = json.optString("title", ""),
                            readyState = json.optString("readyState", ""),
                            isChallenge = json.optBoolean("isChallenge", false),
                            hasItemsMarker = json.optBoolean("hasItemsMarker", false),
                            hasZeroResultsText = json.optBoolean("hasZeroResultsText", false),
                            html = json.optString("html", ""),
                            domItems = domItems,
                            homeSections = homeSections,
                            listingItems = listingItems,
                            categoryLinks = categoryLinks,
                            pagination = pagination
                        )
                    )
                }
            }
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (activeBridgePort === port) {
                activeBridgePort = null
                _diagnostics.update { it.copy(bridgeConnected = false) }
            }
            val err = IOException("Miruro browser bridge disconnected")
            pendingInspections.keys.toList().forEach { k ->
                pendingInspections.remove(k)?.completeExceptionally(err)
            }
            pendingExtractions.keys.toList().forEach { k ->
                pendingExtractions.remove(k)?.completeExceptionally(err)
            }
            pendingRevealAcks.keys.toList().forEach { k ->
                pendingRevealAcks.remove(k)?.complete(false)
            }
        }
    }

    /**
     * Reuses the existing retained verified session if open, or opens a single non-private
     * [GeckoSession] (`usePrivateMode = false`, default `contextId = null`) bound to the
     * shared [GeckoRuntime] and `miruro_bridge` extension.
     */
    suspend fun createAndOpenVerificationSession(
        callbacks: BrowserDialogCallbacks? = null
    ): GeckoSession = withContext(Dispatchers.Main.immediate) {
        dialogCallbacks = callbacks
        sawChallengeInCurrentFlow = false
        latestPageTitle = null
        val activeRuntime = ensureRuntime()
        val existingRetained = retainedVerifiedSession
        val session = if (existingRetained != null && existingRetained.isOpen) {
            existingRetained
        } else {
            val sessionSettings = GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .build()
            GeckoSession(sessionSettings).also { it.open(activeRuntime) }
        }
        knownSessionOpen = true
        attachSessionDelegates(session)
        activeVerificationSession = session
        _diagnostics.update {
            it.copy(
                runtimeIdentityHash = identityHash(activeRuntime),
                executorIdentityHash = null,
                executorMatchesRuntime = true,
                activeSessionIdentityHash = identityHash(session),
                activeSessionPrivateMode = session.settings.usePrivateMode,
                activeSessionContextId = session.settings.contextId
            )
        }
        Log.i(
            TAG,
            "Opened verification GeckoSession (session=${identityHash(session)}, " +
                "runtime=${identityHash(activeRuntime)}, private=${session.settings.usePrivateMode}, " +
                "contextId=${session.settings.contextId ?: "default"}, bridgeInstalled=${bridgeExtension != null})"
        )
        verificationController.onDialogOpened()
        session
    }

    fun clearDialogCallbacks() {
        dialogCallbacks = null
    }

    fun updateBrowserPageState(
        url: String?,
        title: String?,
        isLoading: Boolean,
        lastLoadSucceeded: Boolean
    ): MiruroBrowserPageState {
        val state = MiruroChallengeDetector.classifyBrowserPageState(
            url = url,
            title = title,
            isLoading = isLoading,
            lastLoadSucceeded = lastLoadSucceeded
        )
        _diagnostics.update {
            it.copy(
                lastBrowserUrl = url ?: it.lastBrowserUrl,
                lastBrowserTitle = title ?: it.lastBrowserTitle,
                browserPageState = state
            )
        }
        return state
    }

    /**
     * Detaches the verification dialog's view while keeping verified sessions alive so
     * [MiruroBrowserTransport] executes subsequent searches inside the exact same
     * [GeckoSession]. Unverified sessions are closed cleanly.
     */
    fun releaseVerificationSession(session: GeckoSession?) {
        dialogCallbacks = null
        if (session == null) return
        if (verificationState.value == MiruroVerificationState.VERIFIED) {
            retainedVerifiedSession = session
            activeVerificationSession = null
            Log.i(TAG, "Retained verified GeckoSession (session=${identityHash(session)})")
            return
        }
        if (activeVerificationSession === session) activeVerificationSession = null
        if (retainedVerifiedSession === session) retainedVerifiedSession = null
        closeSessionQuietly(session)
    }

    private fun closeSessionQuietly(session: GeckoSession?) {
        if (session == null) return
        if (verifiedSessionIdentityRef === session) {
            verifiedSessionIdentityRef = null
        }
        knownSessionOpen = false
        activeBridgePort = null
        if (isMainThread()) {
            runCatching {
                session.stop()
                session.close()
            }.onFailure { err ->
                Log.w(TAG, "Error closing GeckoSession: ${err.message}")
            }
        } else {
            Log.w(TAG, "Skipped GeckoSession.close() from non-main thread=${Thread.currentThread().name}")
        }
        _diagnostics.update {
            it.copy(
                activeSessionIdentityHash = null,
                activeSessionPrivateMode = null,
                activeSessionContextId = null,
                bridgeConnected = false
            )
        }
    }

    fun hasLiveVerifiedSession(): Boolean {
        val verified = verifiedSessionIdentityRef ?: return false
        if (retainedVerifiedSession !== verified && activeVerificationSession !== verified) return false
        return if (isMainThread()) {
            verified.isOpen.also { knownSessionOpen = it }
        } else {
            knownSessionOpen
        }
    }

    /**
     * Verifies the **actual active [GeckoSession]** without making a separate
     * `GeckoWebExecutor.fetch()` request.
     *
     * Checks:
     * 1. Session exists and is open.
     * 2. Navigation finished cleanly on an HTTPS `miruro.cx` origin.
     * 3. Page title is non-blank and NOT a Cloudflare challenge title.
     * 4. If `miruro_bridge` is connected, runs a live DOM inspection (`INSPECT_PAGE`)
     *    confirming no Cloudflare challenge marker is displayed.
     */
    suspend fun verifyActiveBrowserSession(
        fallbackUrl: String = MiruroProvider.DEFAULT_BASE_URL
    ): Boolean {
        verificationController.onVerifyingSession()
        val (session, sessionOpen) = withContext(Dispatchers.Main.immediate) {
            val candidate = activeVerificationSession ?: retainedVerifiedSession
            val open = candidate?.isOpen == true
            knownSessionOpen = open
            Log.d(
                TAG,
                "[Miruro] operation=verifySession thread=${Thread.currentThread().name} " +
                    "isMain=${isMainThread()} session=${identityHash(candidate)} sessionOpen=$open"
            )
            candidate to open
        }
        if (session == null || !sessionOpen) {
            verificationController.onVerificationProbeFailed(
                "Verification browser session is not active. Reload and try again."
            )
            return false
        }

        if (latestIsLoading) {
            verificationController.onVerificationProbeFailed(
                "Miruro is still loading. Wait for the page to finish loading and tap Confirm & Continue."
            )
            return false
        }

        if (!latestLoadSucceeded) {
            verificationController.onVerificationProbeFailed(
                latestLoadErrorMessage ?: "Miruro failed to load in the browser."
            )
            return false
        }

        val currentUrl = latestPageUrl.ifBlank { fallbackUrl }
        val currentTitle = latestPageTitle
        if (!isMiruroHttpsUrl(currentUrl)) {
            verificationController.onVerificationProbeFailed(
                "Current page is not on HTTPS miruro.cx. Wait for Miruro to load and try again."
            )
            return false
        }

        if (MiruroChallengeDetector.isChallengePageTitle(currentTitle)) {
            verificationController.onVerificationProbeFailed(
                "Cloudflare verification is still active. Complete the check below until Miruro loads."
            )
            return false
        }

        if (currentTitle.isNullOrBlank()) {
            verificationController.onVerificationProbeFailed(
                "Waiting for Miruro page title to load. Try again in a moment."
            )
            return false
        }

        // If content script is already connected, inspect live DOM for challenge markers.
        val inspection = requestPageInspection(timeoutMs = 2_500L)
        if (inspection != null) {
            latestPageUrl = inspection.url.ifBlank { currentUrl }
            latestPageTitle = inspection.title.ifBlank { currentTitle }
            _diagnostics.update {
                it.copy(
                    lastBrowserUrl = latestPageUrl,
                    lastBrowserTitle = latestPageTitle,
                    lastTransportUsed = TRANSPORT_BROWSER_SESSION,
                    lastProbeHttpCode = if (inspection.isChallenge) 403 else 200,
                    lastProbeFinalUrl = latestPageUrl,
                    lastProbeContentType = "text/html",
                    lastProbeWasChallenge = inspection.isChallenge,
                    lastProbeRedirected = false
                )
            }
            if (inspection.isChallenge || !isMiruroHttpsUrl(inspection.url)) {
                verificationController.onVerificationProbeFailed(
                    "Cloudflare challenge is still displayed inside Miruro. Finish the check and tap Confirm & Continue."
                )
                return false
            }
        } else {
            _diagnostics.update {
                it.copy(
                    lastTransportUsed = TRANSPORT_BROWSER_SESSION,
                    lastProbeHttpCode = 200,
                    lastProbeFinalUrl = currentUrl,
                    lastProbeContentType = "text/html",
                    lastProbeWasChallenge = false,
                    lastProbeRedirected = false
                )
            }
        }

        retainedVerifiedSession = session
        verifiedSessionIdentityRef = session
        verificationController.onVerificationProbeSucceeded()
        Log.i(
            TAG,
            "[Miruro] verifiedSessionEstablished session=${identityHash(session)} " +
                "bridgeConnected=${activeBridgePort != null} url=$currentUrl"
        )
        return true
    }

    /**
     * Fast, non-blocking completion check triggered on genuine Cloudflare challenge exit
     * (when control returns to HTTPS `miruro.cx` with a real non-challenge title).
     * Does NOT wait for the full Miruro homepage DOM or images to finish rendering.
     */
    suspend fun autoVerifyCurrentSession(
        fallbackUrl: String = MiruroProvider.DEFAULT_BASE_URL,
        sawChallengeSignal: Boolean = sawChallengeInCurrentFlow
    ): Boolean {
        val (session, sessionOpen) = withContext(Dispatchers.Main.immediate) {
            val candidate = activeVerificationSession ?: retainedVerifiedSession
            val open = candidate?.isOpen == true
            knownSessionOpen = open
            candidate to open
        }
        if (session == null || !sessionOpen) return false

        val currentUrl = latestPageUrl.ifBlank { fallbackUrl }
        val currentTitle = latestPageTitle
        val eligible = MiruroChallengeDetector.shouldAutoCompleteVerification(
            url = currentUrl,
            title = currentTitle,
            isLoading = latestIsLoading,
            lastLoadSucceeded = latestLoadSucceeded,
            sawChallengeSignal = sawChallengeSignal
        )
        if (!eligible) return false

        // If miruro_bridge is already connected, perform a quick check to confirm no Turnstile
        // marker remains — never block waiting for full DOM/image load.
        if (activeBridgePort != null) {
            val inspection = requestPageInspection(timeoutMs = 700L)
            if (inspection != null) {
                if (inspection.isChallenge || !isMiruroHttpsUrl(inspection.url)) {
                    sawChallengeInCurrentFlow = true
                    return false
                }
            }
        }

        retainedVerifiedSession = session
        verifiedSessionIdentityRef = session
        _diagnostics.update {
            it.copy(
                lastBrowserUrl = currentUrl,
                lastBrowserTitle = currentTitle ?: it.lastBrowserTitle,
                lastTransportUsed = TRANSPORT_BROWSER_SESSION,
                lastProbeHttpCode = 200,
                lastProbeFinalUrl = currentUrl,
                lastProbeContentType = "text/html",
                lastProbeWasChallenge = false,
                lastProbeRedirected = false
            )
        }
        verificationController.onVerificationProbeSucceeded()
        Log.i(
            TAG,
            "[Miruro] autoVerifiedOnChallengeExit session=${identityHash(session)} " +
                "sawChallenge=$sawChallengeSignal loading=$latestIsLoading url=$currentUrl"
        )
        return true
    }

    /**
     * Checks whether the existing retained GeckoSession is still live and usable without
     * opening a browser popup or falling back to OkHttp / GeckoWebExecutor.
     *
     * All GeckoSession API checks execute strictly on [Dispatchers.Main.immediate].
     */
    suspend fun probeExistingSessionForReuse(
        targetUrl: String = MiruroProvider.DEFAULT_BASE_URL
    ): MiruroSessionProbeResult {
        val candidate = withContext(Dispatchers.Main.immediate) {
            val session = retainedVerifiedSession ?: activeVerificationSession
            val open = session?.isOpen == true
            knownSessionOpen = open
            if (session == null || !open) {
                verifiedSessionIdentityRef = null
                retainedVerifiedSession = null
                null
            } else {
                attachSessionDelegates(session)
                session
            }
        } ?: return MiruroSessionProbeResult.NO_LIVE_SESSION

        // Check live page state first if the bridge is already connected on a Miruro page.
        val currentUrl = latestPageUrl
        if (isMiruroHttpsUrl(currentUrl) && activeBridgePort != null) {
            val inspection = requestPageInspection(timeoutMs = 2_000L)
            if (inspection != null) {
                if (inspection.isChallenge || MiruroChallengeDetector.isChallengeUrl(inspection.url) ||
                    MiruroChallengeDetector.isChallengePageTitle(inspection.title)
                ) {
                    withContext(Dispatchers.Main.immediate) {
                        verificationController.onChallengeDetected()
                    }
                    return MiruroSessionProbeResult.CHALLENGE_REQUIRED
                }
                if (isMiruroHttpsUrl(inspection.url) && candidate === retainedVerifiedSession) {
                    withContext(Dispatchers.Main.immediate) {
                        verificationController.onVerificationProbeSucceeded()
                    }
                    return MiruroSessionProbeResult.REUSABLE
                }
            }
        }

        // Otherwise, perform a single lightweight check against the exact retained session.
        return try {
            val safeTarget = if (isAllowedMiruroBridgeUrl(targetUrl)) targetUrl else MiruroProvider.DEFAULT_BASE_URL
            val response = navigateAndExtractPage(url = safeTarget, timeoutMs = 12_000L)
            val isChallenge = response.httpCode == 403 ||
                MiruroChallengeDetector.isChallengeResponse(response.httpCode, response.headers, response.body)
            if (isChallenge) {
                withContext(Dispatchers.Main.immediate) {
                    verificationController.onChallengeDetected()
                }
                MiruroSessionProbeResult.CHALLENGE_REQUIRED
            } else if (response.httpCode in 200..299) {
                withContext(Dispatchers.Main.immediate) {
                    verifiedSessionIdentityRef = candidate
                    retainedVerifiedSession = candidate
                    verificationController.onVerificationProbeSucceeded()
                }
                MiruroSessionProbeResult.REUSABLE
            } else {
                MiruroSessionProbeResult.FAILED
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            MiruroSessionProbeResult.FAILED
        }
    }

    /**
     * Navigates the **exact verified [GeckoSession]** to [url] (top-level navigation)
     * and extracts page HTML / rendered search items through the restricted `miruro_bridge`.
     * Never falls back to `GeckoWebExecutor`.
     */
    suspend fun navigateAndExtractPage(
        url: String,
        timeoutMs: Long = MiruroHttpTransport.DEFAULT_TIMEOUT_MS
    ): MiruroHttpResponse = navigationMutex.withLock {
        val reqId = requestCounter.incrementAndGet()
        if (!isAllowedMiruroBridgeUrl(url)) {
            throw IOException("Blocked disallowed Miruro navigation URL.")
        }

        val loadWaiter = CompletableDeferred<Boolean>()
        // GeckoSession.isOpen() and delegate setters are @UiThread and assert main thread.
        // Combine the live session check, delegate attachment, and loadUri() into one Main hop
        // so callers on Dispatchers.IO never invoke GeckoSession.isOpen() on a worker thread.
        val session = withContext(Dispatchers.Main.immediate) {
            val candidate = retainedVerifiedSession ?: activeVerificationSession
            val sessionExists = candidate != null
            val sessionOpen = candidate?.isOpen == true
            knownSessionOpen = sessionOpen
            val verifiedMatch = candidate != null && candidate === verifiedSessionIdentityRef
            Log.i(
                TAG,
                "[Miruro] req=$reqId operation=navigate route=GECKO_SESSION provider=Miruro " +
                    "thread=${Thread.currentThread().name} isMain=${isMainThread()} " +
                    "state=${verificationState.value} session=${identityHash(candidate)} " +
                    "sessionExists=$sessionExists sessionOpen=$sessionOpen " +
                    "verifiedSessionMatch=$verifiedMatch requestedUrl=$url"
            )

            if (candidate == null || !sessionOpen) {
                // Never keep a stale VERIFIED status detached from a live GeckoSession.
                verifiedSessionIdentityRef = null
                retainedVerifiedSession = null
                verificationController.onChallengeDetected()
                return@withContext null
            }

            ensureRuntime()
            attachSessionDelegates(candidate)
            activeNavigationStarted = false
            activeNavigationWaiter = loadWaiter
            latestLoadErrorMessage = null
            latestLoadSucceeded = true
            latestIsLoading = true
            bridgePortReadySignal = CompletableDeferred()
            _diagnostics.update {
                it.copy(
                    lastTransportUsed = TRANSPORT_BROWSER_SESSION,
                    lastFetchFlags = null,
                    lastUserAgentOverridden = false
                )
            }
            candidate.loadUri(url)
            candidate
        }

        if (session == null) {
            return@withLock MiruroHttpResponse(
                httpCode = 403,
                finalUrl = url,
                contentType = "text/html",
                headers = mapOf("cf-mitigated" to "challenge"),
                body = "<html><title>Just a moment...</title></html>"
            )
        }

        try {
            val loadedOk = withTimeoutOrNull(timeoutMs) {
                loadWaiter.await()
            } ?: throw SocketTimeoutException("Miruro browser navigation timed out after ${timeoutMs}ms")

            if (!loadedOk) {
                throw IOException(latestLoadErrorMessage ?: "Miruro page failed to load in GeckoSession.")
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching { session.stop() }
            }
            throw ce
        } finally {
            if (activeNavigationWaiter === loadWaiter) {
                activeNavigationWaiter = null
                activeNavigationStarted = false
            }
        }

        val finalUrl = latestPageUrl.ifBlank { url }
        val titleAfterLoad = latestPageTitle

        if (MiruroChallengeDetector.isChallengePageTitle(titleAfterLoad)) {
            updateDiagnosticsForResult(finalUrl, 403, "text/html", isChallenge = true, requestedUrl = url)
            return@withLock MiruroHttpResponse(
                httpCode = 403,
                finalUrl = finalUrl,
                contentType = "text/html",
                headers = mapOf("cf-mitigated" to "challenge"),
                body = "<html><title>${titleAfterLoad.orEmpty()}</title></html>"
            )
        }

        // Wait briefly for the content script port to connect after document_end
        val port = activeBridgePort ?: withTimeoutOrNull(2_500L) {
            bridgePortReadySignal.await()
        }
        if (port == null) {
            throw IOException(
                "Miruro loaded in GeckoSession, but the page extraction bridge did not connect. Please retry."
            )
        }

        // Poll briefly while client-rendered search, homepage, or category listing content hydrates.
        val rawPath = runCatching { URI(url).rawPath.orEmpty() }.getOrDefault("")
        val rawQuery = runCatching { URI(url).rawQuery.orEmpty() }.getOrDefault("")
        val isSearchPage = rawPath.startsWith("/search")
        val isHomePage = isHomePagePath(url)
        val isListingPage = !isHomePage && !rawPath.startsWith("/watch/") &&
            (!isSearchPage || rawQuery.contains("sort=", true) || rawQuery.contains("status=", true) ||
                rawQuery.contains("format=", true) || rawQuery.contains("season=", true))

        // On the homepage, trigger a single read-only scroll-and-return pass so IntersectionObserver
        // sections mount into the DOM before finalizing extraction.
        var didRevealScroll = false
        val maxAttempts = when {
            isSearchPage -> 16
            isHomePage -> 14
            isListingPage -> 10
            else -> 4
        }
        var lastExtraction: MiruroPageExtraction? = null
        var previousHomeSectionSignature = ""
        var stableHomePolls = 0

        for (attempt in 0 until maxAttempts) {
            if (isHomePage && !didRevealScroll && attempt >= 1) {
                didRevealScroll = true
                requestRevealLazySections(port, timeoutMs = 1_200L)
                delay(420L)
            }
            val extraction = requestPageExtraction(port, timeoutMs = 4_000L)
                ?: throw IOException("Timed out reading Miruro page from GeckoSession.")
            lastExtraction = extraction

            if (extraction.isChallenge) {
                updateDiagnosticsForResult(extraction.url.ifBlank { finalUrl }, 403, "text/html", true, url)
                return@withLock MiruroHttpResponse(
                    httpCode = 403,
                    finalUrl = extraction.url.ifBlank { finalUrl },
                    contentType = "text/html",
                    headers = mapOf("cf-mitigated" to "challenge"),
                    body = extraction.html
                )
            }

            if (isHomePage) {
                val sig = "${extraction.homeSections.size}:${extraction.categoryLinks.size}:${extraction.homeSections.sumOf { it.items.size }}"
                if (sig == previousHomeSectionSignature && extraction.homeSections.isNotEmpty()) {
                    stableHomePolls++
                } else {
                    previousHomeSectionSignature = sig
                    stableHomePolls = 0
                }
            }

            val hasUsableData = when {
                isSearchPage -> extraction.hasItemsMarker ||
                    extraction.domItems.isNotEmpty() ||
                    extraction.hasZeroResultsText
                isHomePage -> didRevealScroll && extraction.homeSections.isNotEmpty() &&
                    ((extraction.homeSections.size >= 6 && stableHomePolls >= 2) || stableHomePolls >= 3)
                isListingPage -> extraction.hasItemsMarker ||
                    extraction.listingItems.isNotEmpty() ||
                    extraction.domItems.isNotEmpty() ||
                    extraction.hasZeroResultsText
                else -> true
            }

            if (hasUsableData && (extraction.readyState == "complete" || attempt >= 3)) {
                break
            }
            if (attempt < maxAttempts - 1) {
                delay(260L)
            }
        }

        val finalExtraction = lastExtraction
            ?: throw IOException("Could not extract Miruro page content from GeckoSession.")
        val response = buildResponseFromExtraction(finalExtraction, fallbackUrl = url)
        updateDiagnosticsForResult(
            finalUrl = response.finalUrl,
            httpCode = response.httpCode,
            contentType = response.contentType,
            isChallenge = response.httpCode == 403,
            requestedUrl = url
        )
        Log.i(
            TAG,
            "[Miruro] req=$reqId operation=extractResults route=GECKO_SESSION " +
                "thread=${Thread.currentThread().name} isMain=${isMainThread()} " +
                "navigationCompleted=true status=${response.httpCode} " +
                "finalUrl=${response.finalUrl} verifiedSessionMatch=${session === verifiedSessionIdentityRef} " +
                "bridgeSessionMatch=${activeBridgePort?.sender?.session === session} " +
                "hasItems=${finalExtraction.hasItemsMarker} domItems=${finalExtraction.domItems.size}"
        )
        response
    }

    private fun updateDiagnosticsForResult(
        finalUrl: String,
        httpCode: Int,
        contentType: String?,
        isChallenge: Boolean,
        requestedUrl: String
    ) {
        _diagnostics.update {
            it.copy(
                lastTransportUsed = TRANSPORT_BROWSER_SESSION,
                lastProbeHttpCode = httpCode,
                lastProbeFinalUrl = finalUrl,
                lastProbeContentType = contentType,
                lastProbeWasChallenge = isChallenge,
                lastProbeRedirected = !finalUrl.equals(requestedUrl, ignoreCase = true)
            )
        }
    }

    private suspend fun requestPageInspection(timeoutMs: Long): MiruroPageInspection? {
        val port = activeBridgePort ?: return null
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<MiruroPageInspection>()
        pendingInspections[id] = deferred
        return try {
            withContext(Dispatchers.Main.immediate) {
                port.postMessage(
                    JSONObject().apply {
                        put("type", "INSPECT_PAGE")
                        put("id", id)
                    }
                )
            }
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } finally {
            pendingInspections.remove(id)
        }
    }

    private suspend fun requestPageExtraction(
        port: WebExtension.Port,
        timeoutMs: Long
    ): MiruroPageExtraction? {
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<MiruroPageExtraction>()
        pendingExtractions[id] = deferred
        return try {
            withContext(Dispatchers.Main.immediate) {
                port.postMessage(
                    JSONObject().apply {
                        put("type", "EXTRACT_PAGE")
                        put("id", id)
                    }
                )
            }
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } finally {
            pendingExtractions.remove(id)
        }
    }

    private suspend fun requestRevealLazySections(
        port: WebExtension.Port,
        timeoutMs: Long
    ) {
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Boolean>()
        pendingRevealAcks[id] = deferred
        try {
            withContext(Dispatchers.Main.immediate) {
                port.postMessage(
                    JSONObject().apply {
                        put("type", "REVEAL_LAZY_SECTIONS")
                        put("id", id)
                    }
                )
            }
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort lazy section reveal only.
        } finally {
            pendingRevealAcks.remove(id)
        }
    }

    /**
     * Clears cookies, site data, and caches owned by `miruro.cx` inside the private Gecko profile.
     * Closes active and retained verification sessions first as required by GeckoView docs.
     */
    suspend fun clearMiruroBrowserData(): Boolean = withContext(Dispatchers.Main.immediate) {
        _isClearingData.value = true
        _statusMessage.value = null
        try {
            val active = activeVerificationSession
            val retained = retainedVerifiedSession
            activeVerificationSession = null
            retainedVerifiedSession = null
            activeBridgePort = null
            closeSessionQuietly(active)
            if (retained !== active) closeSessionQuietly(retained)

            val activeRuntime = ensureRuntime()
            val flags = StorageController.ClearFlags.COOKIES or
                StorageController.ClearFlags.SITE_DATA or
                StorageController.ClearFlags.ALL_CACHES
            awaitGeckoResult(
                activeRuntime.storageController.clearDataFromBaseDomain(MIRURO_BASE_DOMAIN, flags)
            )
            verificationController.onBrowserDataCleared()
            _diagnostics.update {
                it.copy(
                    activeSessionIdentityHash = null,
                    activeSessionPrivateMode = null,
                    activeSessionContextId = null,
                    browserPageState = MiruroBrowserPageState.IDLE,
                    bridgeConnected = false,
                    lastProbeHttpCode = null,
                    lastProbeWasChallenge = null
                )
            }
            _statusMessage.value = "Miruro browser data cleared."
            Log.i(TAG, "Cleared GeckoView site data for $MIRURO_BASE_DOMAIN")
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to clear Miruro browser data: ${t.message}")
            _statusMessage.value = "Could not clear Miruro browser data: ${t.message ?: "unknown error"}"
            false
        } finally {
            _isClearingData.value = false
        }
    }

    fun isAllowedVerificationUri(rawUri: String): Boolean {
        val uri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "https" && scheme != "http" && scheme != "about") return false
        if (scheme == "about") return rawUri.equals("about:blank", ignoreCase = true)
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank()) return false
        return host == MIRURO_BASE_DOMAIN ||
            host.endsWith(".$MIRURO_BASE_DOMAIN") ||
            host == "challenges.cloudflare.com" ||
            host.endsWith(".cloudflare.com")
    }

    /**
     * Browser-backed transport routing Miruro requests through the verified [GeckoSession]'s
     * own top-level navigation and read-only DOM extraction bridge.
     */
    inner class MiruroBrowserTransport : MiruroHttpTransport {
        override val transportName: String = TRANSPORT_BROWSER_SESSION
        override val verificationState: StateFlow<MiruroVerificationState> = verificationController.state
        override val usesCustomUserAgent: Boolean = false

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Long
        ): MiruroHttpResponse {
            return navigateAndExtractPage(url = url, timeoutMs = timeoutMs)
        }

        override fun onChallengeDetected() {
            verificationController.onChallengeDetected()
        }

        override fun onVerifiedResponseReceived() {
            verificationController.onVerifiedResponseReceived()
        }
    }

    private suspend fun <T> awaitGeckoResult(result: GeckoResult<T>): T {
        return suspendCancellableCoroutine { continuation ->
            result.accept(
                { value ->
                    if (continuation.isActive) {
                        @Suppress("UNCHECKED_CAST")
                        continuation.resume(value as T)
                    }
                },
                { throwable ->
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            throwable ?: IOException("GeckoView operation failed")
                        )
                    }
                }
            )
        }
    }

    companion object {
        private const val TAG = "MiruroGeckoManager"
        const val GECKOVIEW_VERSION = "143.0.20251003115653"
        const val MIRURO_BASE_DOMAIN = "miruro.cx"
        const val BRIDGE_EXTENSION_ID = "miruro-bridge@anicore.local"
        const val BRIDGE_EXTENSION_URI = "resource://android/assets/miruro_bridge/"
        const val BRIDGE_NATIVE_APP = "miruro_bridge"
        const val TRANSPORT_BROWSER_SESSION = "geckoview-browser-session"

        @Volatile
        private var INSTANCE: MiruroGeckoManager? = null

        fun getInstance(context: Context): MiruroGeckoManager {
            val appCtx = context.applicationContext ?: context
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: MiruroGeckoManager(appCtx).also { INSTANCE = it }
            }
        }

        fun isMiruroHttpsUrl(rawUrl: String?): Boolean {
            if (rawUrl.isNullOrBlank()) return false
            val parsed = runCatching { URI(rawUrl) }.getOrNull() ?: return false
            if (!parsed.scheme.equals("https", ignoreCase = true)) return false
            val host = parsed.host?.lowercase().orEmpty()
            return host == MIRURO_BASE_DOMAIN || host.endsWith(".$MIRURO_BASE_DOMAIN")
        }

        private val ALLOWED_BRIDGE_EXACT_PATHS = setOf(
            "/",
            "/home",
            "/en",
            "/en/home",
            "/search",
            "/browse",
            "/trending",
            "/popular",
            "/top-rated",
            "/top-airing",
            "/airing",
            "/recently-added",
            "/recently-updated",
            "/latest",
            "/latest-episodes",
            "/upcoming",
            "/completed",
            "/finished",
            "/movies",
            "/seasonal",
            "/schedule",
            "/most-watched",
            "/most-favorite",
            "/ova",
            "/ona",
            "/specials"
        )

        fun isHomePagePath(rawUrl: String): Boolean {
            val path = runCatching { URI(rawUrl).rawPath.orEmpty() }
                .getOrDefault("")
                .trimEnd('/')
                .ifBlank { "/" }
                .lowercase()
            return path == "/" || path == "/home" || path == "/en" || path == "/en/home"
        }

        /**
         * Strictly restricts browser-backed navigation to predefined HTTPS Miruro endpoints.
         */
        fun isAllowedMiruroBridgeUrl(rawUrl: String): Boolean {
            val parsed = runCatching { URI(rawUrl) }.getOrNull() ?: return false
            if (!parsed.scheme.equals("https", ignoreCase = true)) return false
            val host = parsed.host?.lowercase().orEmpty()
            if (host != MIRURO_BASE_DOMAIN && !host.endsWith(".$MIRURO_BASE_DOMAIN")) return false
            val path = parsed.rawPath?.takeIf { it.isNotBlank() }?.trimEnd('/')?.ifBlank { "/" }?.lowercase() ?: "/"
            if (path in ALLOWED_BRIDGE_EXACT_PATHS) return true
            if (path.startsWith("/watch/") || path.startsWith("/anime/") || path.startsWith("/info/") || path.startsWith("/title/")) {
                return true
            }
            return ALLOWED_BRIDGE_EXACT_PATHS.any { allowed ->
                allowed != "/" && allowed != "/search" && path.startsWith("$allowed/")
            }
        }

        private fun encodeEntriesJson(entries: List<MiruroDomSearchEntry>, finalUrl: String): JSONArray {
            val arr = JSONArray()
            entries.forEach { item ->
                arr.put(
                    JSONObject().apply {
                        put("id", item.id)
                        put("title", item.title)
                        val resolvedPoster = MiruroPosterUrlResolver.resolvePosterUrl(item.poster, finalUrl)
                        if (resolvedPoster.isNotBlank()) put("poster", resolvedPoster)
                        if (item.rating > 0.0) put("rating", item.rating)
                        if (item.episodes > 0) put("episodes", item.episodes)
                        if (item.year.isNotBlank()) put("year", item.year)
                    }
                )
            }
            return arr
        }

        /**
         * Pure conversion from a `miruro_bridge` extraction payload into [MiruroHttpResponse].
         * - Homepage: preserves BOTH `homeSections` and `categoryLinks` (plus bounded `html` for
         *   structured inline script metadata) so `items:[` in SSR never discards extracted sections.
         * - Search: prefers server-rendered / inline `items:[` HTML verbatim.
         * - Listing pages: returns structured `items` + `pagination` JSON (with `html` if available).
         */
        internal fun buildResponseFromExtraction(
            extraction: MiruroPageExtraction,
            fallbackUrl: String
        ): MiruroHttpResponse {
            val finalUrl = extraction.url.ifBlank { fallbackUrl }
            if (extraction.isChallenge) {
                return MiruroHttpResponse(
                    httpCode = 403,
                    finalUrl = finalUrl,
                    contentType = "text/html",
                    headers = mapOf("cf-mitigated" to "challenge"),
                    body = extraction.html
                )
            }

            if (isHomePagePath(finalUrl) && (extraction.homeSections.isNotEmpty() || extraction.categoryLinks.isNotEmpty())) {
                val sectionsJson = JSONArray()
                extraction.homeSections.forEach { section ->
                    sectionsJson.put(
                        JSONObject().apply {
                            put("title", section.title)
                            if (section.viewAllUrl.isNotBlank() && isAllowedMiruroBridgeUrl(section.viewAllUrl)) {
                                put("viewAllUrl", section.viewAllUrl)
                            }
                            put("items", encodeEntriesJson(section.items, finalUrl))
                        }
                    )
                }
                val linksJson = JSONArray()
                extraction.categoryLinks.forEach { link ->
                    if (link.title.isNotBlank() && isAllowedMiruroBridgeUrl(link.url)) {
                        linksJson.put(
                            JSONObject().apply {
                                put("title", link.title)
                                put("url", link.url)
                            }
                        )
                    }
                }
                val payload = JSONObject()
                    .put("isHomePage", true)
                    .put("homeSections", sectionsJson)
                    .put("categoryLinks", linksJson)
                if (extraction.html.isNotBlank()) {
                    payload.put("html", extraction.html.take(350_000))
                }
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = finalUrl,
                    contentType = "application/json; charset=utf-8",
                    headers = emptyMap(),
                    body = payload.toString()
                )
            }

            val rawPath = runCatching { URI(finalUrl).rawPath.orEmpty() }.getOrDefault("").lowercase()
            val rawQuery = runCatching { URI(finalUrl).rawQuery.orEmpty() }.getOrDefault("").lowercase()
            val isPlainSearch = rawPath.startsWith("/search") && (rawQuery.contains("q=") || rawQuery.contains("query="))

            if (isPlainSearch && (extraction.hasItemsMarker || extraction.hasZeroResultsText)) {
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = finalUrl,
                    contentType = "text/html; charset=utf-8",
                    headers = emptyMap(),
                    body = extraction.html
                )
            }

            if (extraction.listingItems.isNotEmpty() && !isPlainSearch) {
                val payload = JSONObject()
                    .put("items", encodeEntriesJson(extraction.listingItems, finalUrl))
                    .put(
                        "pagination",
                        JSONObject()
                            .put("page", extraction.pagination.page)
                            .put("hasNextPage", extraction.pagination.hasNextPage)
                            .put("nextUrl", extraction.pagination.nextUrl)
                    )
                if (extraction.hasItemsMarker && extraction.html.isNotBlank()) {
                    payload.put("html", extraction.html.take(350_000))
                }
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = finalUrl,
                    contentType = "application/json; charset=utf-8",
                    headers = emptyMap(),
                    body = payload.toString()
                )
            }

            if (extraction.hasItemsMarker || extraction.hasZeroResultsText) {
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = finalUrl,
                    contentType = "text/html; charset=utf-8",
                    headers = emptyMap(),
                    body = extraction.html
                )
            }
            if (extraction.domItems.isNotEmpty()) {
                val payload = JSONObject()
                    .put("items", encodeEntriesJson(extraction.domItems, finalUrl))
                    .put(
                        "pagination",
                        JSONObject()
                            .put("page", extraction.pagination.page)
                            .put("hasNextPage", extraction.pagination.hasNextPage)
                            .put("nextUrl", extraction.pagination.nextUrl)
                    )
                    .toString()
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = finalUrl,
                    contentType = "application/json; charset=utf-8",
                    headers = emptyMap(),
                    body = payload
                )
            }
            if (extraction.homeSections.isNotEmpty()) {
                val sectionsJson = JSONArray()
                extraction.homeSections.forEach { section ->
                    sectionsJson.put(
                        JSONObject().apply {
                            put("title", section.title)
                            if (section.viewAllUrl.isNotBlank() && isAllowedMiruroBridgeUrl(section.viewAllUrl)) {
                                put("viewAllUrl", section.viewAllUrl)
                            }
                            put("items", encodeEntriesJson(section.items, finalUrl))
                        }
                    )
                }
                val payload = JSONObject().put("homeSections", sectionsJson).toString()
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = finalUrl,
                    contentType = "application/json; charset=utf-8",
                    headers = emptyMap(),
                    body = payload
                )
            }
            return MiruroHttpResponse(
                httpCode = 200,
                finalUrl = finalUrl,
                contentType = "text/html; charset=utf-8",
                headers = emptyMap(),
                body = extraction.html
            )
        }

        private fun identityHash(obj: Any?): String? {
            return obj?.let { Integer.toHexString(System.identityHashCode(it)) }
        }

        private fun isMainThread(): Boolean {
            val mainLooper = Looper.getMainLooper() ?: return false
            return Thread.currentThread() === mainLooper.thread
        }
    }
}
