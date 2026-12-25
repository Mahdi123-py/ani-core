package com.example.data.anicli

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.data.repository.AnimeRepository
import com.example.download.model.DownloadSubtitleOption
import com.example.ui.screens.SearchViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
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
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MiruroSessionAndMediaRepairTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        MiruroScopedCookieJar.sharedStore.clear()
        GlobalVerificationManager.resetForTesting()
    }

    @After
    fun tearDown() {
        MiruroScopedCookieJar.sharedStore.clear()
        GlobalVerificationManager.resetForTesting()
    }

    // 1. Persisted session reuse on cold start without an in-memory live session ref
    @Test
    fun persistedSession_isProbedAndReusedOnColdStart() = runTest {
        val probeCount = AtomicInteger(0)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = false
                override fun canProbePersistedSession(): Boolean = true
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult {
                    probeCount.incrementAndGet()
                    return MiruroSessionProbeResult.REUSABLE
                }
            },
            scope = TestScope(dispatcher)
        )

        val reusable = mgr.ensureSessionOrRequestVerification(
            operation = PendingMiruroOperation("home", MiruroOperationType.HOME, "Home")
        )
        assertTrue(reusable)
        assertEquals(1, probeCount.get())
        assertEquals(GlobalVerificationState.VERIFICATION_COMPLETED, mgr.state.value)
        assertFalse(mgr.showBrowserDialog.value)
    }

    // 2. requestVerificationIfNeeded checks persisted session first instead of popping dialog immediately
    @Test
    fun requestVerificationIfNeeded_doesNotOpenDialogWhenPersistedSessionIsValid() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = false
                override fun canProbePersistedSession(): Boolean = true
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult =
                    MiruroSessionProbeResult.REUSABLE
            },
            scope = TestScope(dispatcher)
        )

        mgr.requestVerificationIfNeeded()
        advanceUntilIdle()

        assertFalse(mgr.showBrowserDialog.value)
        // advanceUntilIdle() also completes the 2.4s auto-dismiss timer to SESSION_READY
        assertEquals(GlobalVerificationState.SESSION_READY, mgr.state.value)
    }

    // 3. Opening dialog over an already-verified session preserves VERIFIED when preserveVerified = true
    @Test
    fun controller_onDialogOpenedWithPreserveVerified_keepsVerifiedState() {
        val controller = MiruroVerificationController()
        controller.onVerifiedResponseReceived()
        assertEquals(MiruroVerificationState.VERIFIED, controller.state.value)

        controller.onDialogOpened(preserveVerified = true)
        assertEquals(MiruroVerificationState.VERIFIED, controller.state.value)

        // Default preserveVerified = false retains backwards-compatible behavior for challenge flows
        controller.onChallengeDetected()
        assertEquals(MiruroVerificationState.SESSION_EXPIRED, controller.state.value)
        controller.onDialogOpened()
        assertEquals(MiruroVerificationState.WAITING_FOR_USER, controller.state.value)
    }

    // 4. Dismissing dialog with a valid session preserves VERIFIED and does not suppress future prompts
    @Test
    fun controller_onDialogDismissedWithValidSession_preservesVerifiedAndPrompting() {
        val controller = MiruroVerificationController()
        controller.onVerifiedResponseReceived()
        controller.onDialogDismissed(hasValidSession = true)

        assertEquals(MiruroVerificationState.VERIFIED, controller.state.value)
        assertFalse(controller.autoPromptSuppressed.value)
    }

    // 5. Cancelling manual verification while a live verified session exists returns to SESSION_READY
    @Test
    fun globalVerificationManager_cancelOverLiveSession_returnsToSessionReady() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = true
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult =
                    MiruroSessionProbeResult.REUSABLE
            },
            scope = TestScope(dispatcher)
        )

        // Mark session genuinely reusable first
        assertTrue(mgr.ensureSessionOrRequestVerification(PendingMiruroOperation("ok", MiruroOperationType.HOME, "Home")))
        mgr.requestManualVerification()
        assertTrue(mgr.showBrowserDialog.value)
        mgr.onManualVerificationCancelled()

        assertFalse(mgr.showBrowserDialog.value)
        assertEquals(GlobalVerificationState.SESSION_READY, mgr.state.value)
        assertFalse(mgr.isIndicatorVisible.value)
    }

    // 6. Expired session transitions to SESSION_EXPIRED and requests manual verification
    @Test
    fun globalVerificationManager_expiredSession_requestsManualVerification() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var probe = MiruroSessionProbeResult.REUSABLE
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = true
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult = probe
            },
            scope = TestScope(dispatcher)
        )

        assertTrue(mgr.ensureSessionOrRequestVerification(PendingMiruroOperation("h", MiruroOperationType.HOME, "Home")))
        probe = MiruroSessionProbeResult.CHALLENGE_REQUIRED
        assertFalse(mgr.ensureSessionOrRequestVerification(PendingMiruroOperation("p", MiruroOperationType.PLAYBACK, "Ep 1")))
        assertEquals(GlobalVerificationState.SESSION_EXPIRED, mgr.state.value)

        mgr.requestVerificationIfNeeded()
        advanceUntilIdle()
        assertTrue(mgr.showBrowserDialog.value)
        assertEquals(GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS, mgr.state.value)
    }

    // 7. Transient probe errors never become Cloudflare challenges or force-open the browser dialog
    @Test
    fun transientProbeFailure_doesNotTriggerChallengeOrDialog() = runTest {
        val controller = MiruroVerificationController()
        controller.onTransientProbeFailure("HTTP 502 from upstream")
        assertEquals(MiruroVerificationState.VERIFICATION_FAILED, controller.state.value)
        assertFalse(controller.autoPromptSuppressed.value)

        val dispatcher = StandardTestDispatcher(testScheduler)
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = false
                override fun canProbePersistedSession(): Boolean = true
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult =
                    MiruroSessionProbeResult.FAILED
            },
            scope = TestScope(dispatcher)
        )

        mgr.retryVerification()
        advanceUntilIdle()
        assertEquals(GlobalVerificationState.VERIFICATION_FAILED, mgr.state.value)
        assertFalse(mgr.showBrowserDialog.value)

        mgr.requestVerificationIfNeeded()
        advanceUntilIdle()
        assertEquals(GlobalVerificationState.VERIFICATION_FAILED, mgr.state.value)
        assertFalse(mgr.showBrowserDialog.value)
    }

    // 8. SearchScreen global handoff does not call onUserCancelled or flip autoPromptSuppressed
    @Test
    fun searchViewModel_handoffToGlobalHost_doesNotSuppressAutoPrompts() {
        val controller = MiruroVerificationController()
        val fakeRepo = object : AnimeRepository() {
            override fun getMiruroVerificationController(): MiruroVerificationController = controller
        }
        val vm = SearchViewModel(fakeRepo, SavedStateHandle())
        vm.requestManualVerification(openGlobalDialog = null)
        assertTrue(vm.uiState.value.showVerificationDialog)

        vm.dismissLocalVerificationPromptForGlobalHost()
        assertFalse(vm.uiState.value.showVerificationDialog)
        assertNull(vm.uiState.value.pendingVerificationQuery)
        assertFalse(controller.autoPromptSuppressed.value)
    }

    // 9. Clearing browser data clears scoped cookies and resets GlobalVerificationManager
    @Test
    fun clearBrowserData_clearsScopedCookiesAndResetsCoordinator() = runTest {
        val miruroUrl = "https://miruro.cx/watch/123".toHttpUrl()
        val cookie = Cookie.parse(miruroUrl, "cf_clearance=secret123; Path=/; Secure")!!
        MiruroScopedCookieJar.sharedStore.saveFromResponse(miruroUrl, listOf(cookie))
        assertEquals(1, MiruroScopedCookieJar.sharedStore.loadForRequest(miruroUrl).size)

        var clearCallbackInvoked = false
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = true
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult =
                    MiruroSessionProbeResult.REUSABLE
                override fun onBrowserDataCleared() {
                    clearCallbackInvoked = true
                    MiruroScopedCookieJar.sharedStore.clear()
                }
            },
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )

        mgr.onManualVerificationSucceeded()
        mgr.onBrowserDataCleared()

        assertTrue(clearCallbackInvoked)
        assertTrue(MiruroScopedCookieJar.sharedStore.loadForRequest(miruroUrl).isEmpty())
        assertEquals(GlobalVerificationState.UNKNOWN, mgr.state.value)
        assertFalse(mgr.isIndicatorVisible.value)
    }

    // 10. Continuous synchronization between legacy MiruroVerificationState flow and GlobalVerificationManager
    @Test
    fun bindLegacyStateFlow_continuouslySynchronizesGlobalState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val legacyFlow = MutableStateFlow(MiruroVerificationState.NOT_REQUIRED)
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = false
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult =
                    MiruroSessionProbeResult.NO_LIVE_SESSION
            },
            scope = TestScope(dispatcher)
        )

        mgr.bindLegacyStateFlow(legacyFlow)
        advanceUntilIdle()
        assertEquals(GlobalVerificationState.UNKNOWN, mgr.state.value)

        legacyFlow.value = MiruroVerificationState.VERIFIED
        advanceUntilIdle()
        assertEquals(GlobalVerificationState.SESSION_READY, mgr.state.value)

        legacyFlow.value = MiruroVerificationState.CHALLENGE_DETECTED
        advanceUntilIdle()
        assertEquals(GlobalVerificationState.SESSION_EXPIRED, mgr.state.value)
        assertTrue(mgr.isIndicatorVisible.value)

        legacyFlow.value = MiruroVerificationState.VERIFIED
        advanceUntilIdle()
        assertEquals(GlobalVerificationState.SESSION_READY, mgr.state.value)
        assertFalse(mgr.isIndicatorVisible.value)
    }

    // 11. Scoped cookie jar strictly matches miruro.cx / *.miruro.cx and leaks ZERO cookies elsewhere
    @Test
    fun scopedCookieJar_strictlyEnforcesHostPathSecureExpiryAndBlocksThirdParties() {
        val now = 1_700_000_000_000L
        var clockNow = now
        val store = MiruroScopedCookieStore(clockMs = { clockNow })
        val jar = MiruroScopedCookieJar(store)
        val rootUrl = "https://miruro.cx/watch/1".toHttpUrl()
        val subUrl = "https://api.miruro.cx/v1/stream".toHttpUrl()
        val httpUrl = "http://miruro.cx/watch/1".toHttpUrl()
        val restrictedPathUrl = "https://miruro.cx/subs/ep1.vtt".toHttpUrl()
        val thirdPartyCdn = "https://cdn.example-video.net/master.m3u8".toHttpUrl()
        val hiAnimeUrl = "https://hianime.at/search?keyword=naruto".toHttpUrl()
        val animekoUrl = "https://api.bgm.tv/v0/subjects".toHttpUrl()
        val geminiUrl = "https://generativelanguage.googleapis.com/v1beta/models".toHttpUrl()
        val spoofUrl = "https://evil-miruro.cx/watch/1".toHttpUrl()

        val rootCookie = Cookie.parse(rootUrl, "cf_clearance=tok_root; Domain=miruro.cx; Path=/; Secure")!!
        val subsCookie = Cookie.parse(restrictedPathUrl, "subs_only=tok_sub; Path=/subs; Secure")!!
        store.saveFromResponse(rootUrl, listOf(rootCookie))
        store.saveFromResponse(restrictedPathUrl, listOf(subsCookie))

        // Matching HTTPS root and subdomain receive root cookie
        assertEquals(listOf("cf_clearance"), jar.loadForRequest(subUrl).map { it.name })
        assertEquals(setOf("cf_clearance", "subs_only"), store.loadForRequest(restrictedPathUrl).map { it.name }.toSet())
        assertEquals(listOf("cf_clearance"), store.loadForRequest(rootUrl).map { it.name })

        // Non-HTTPS rejected even for miruro.cx
        assertTrue(store.loadForRequest(httpUrl).isEmpty())

        // Third parties, spoof domains, HiAnime, Animeko, and AI APIs receive ZERO cookies
        assertTrue(jar.loadForRequest(thirdPartyCdn).isEmpty())
        assertTrue(jar.loadForRequest(hiAnimeUrl).isEmpty())
        assertTrue(jar.loadForRequest(animekoUrl).isEmpty())
        assertTrue(jar.loadForRequest(geminiUrl).isEmpty())
        assertTrue(jar.loadForRequest(spoofUrl).isEmpty())

        // Attempt to save cookies from a non-Miruro host is ignored
        jar.saveFromResponse(thirdPartyCdn, listOf(Cookie.parse(thirdPartyCdn, "tracker=evil; Path=/; Secure")!!))
        assertTrue(jar.loadForRequest(thirdPartyCdn).isEmpty())

        // Overwrite and expiration deletion
        clockNow = now + 1000L
        store.saveFromResponse(
            rootUrl,
            listOf(Cookie.parse(rootUrl, "cf_clearance=tok_new; Domain=miruro.cx; Path=/; Secure")!!)
        )
        assertEquals("tok_new", store.loadForRequest(rootUrl).first { it.name == "cf_clearance" }.value)

        clockNow = now + 2000L
        val expired = Cookie.Builder()
            .name("cf_clearance")
            .value("")
            .domain("miruro.cx")
            .path("/")
            .secure()
            .expiresAt(now - 10_000L)
            .build()
        store.saveFromResponse(rootUrl, listOf(expired))
        assertTrue(store.loadForRequest(rootUrl).none { it.name == "cf_clearance" })
        // toString must never leak raw cookie values
        assertFalse(store.toString().contains("tok_new"))
        assertFalse(store.toString().contains("tok_sub"))
    }

    // 12. URL resolution preserves signed query parameters verbatim
    @Test
    fun urlResolver_resolvesRelativeUrlsAndPreservesSignedQueries() {
        val base = "https://miruro.cx/watch/naruto/x?ep=1"
        assertEquals(
            "https://miruro.cx/api/subs/ep1.vtt?sig=AbC%2B123%3D&exp=999999",
            MiruroUrlResolver.resolveMediaUrl("/api/subs/ep1.vtt?sig=AbC%2B123%3D&exp=999999", base)
        )
        assertEquals(
            "https://cdn.example.net/v/master.m3u8?token=a%2Fb%3Dc&Policy=xyz~123",
            MiruroUrlResolver.resolveMediaUrl("https://cdn.example.net/v/master.m3u8?token=a%2Fb%3Dc&Policy=xyz~123", base)
        )
        assertEquals(
            "https://static.miruro.cx/subs/en.vtt?k=1",
            MiruroUrlResolver.resolveMediaUrl("//static.miruro.cx/subs/en.vtt?k=1", base)
        )
    }

    // 13. Header policy uses session UA, adds safe same-origin defaults, and strips credentials on third-party hosts
    @Test
    fun headerPolicy_usesSessionUaPreservesOriginAndStripsCredentialsForThirdParty() {
        val geckoUa = "Mozilla/5.0 (Android 14; Mobile; rv:143.0) Gecko/143.0 Firefox/143.0"
        val miruroHeaders = MiruroHeaderPolicy.buildMediaHeaders(
            targetUrl = "https://miruro.cx/api/stream/ep1.m3u8",
            referer = "",
            origin = "",
            baseUrl = "https://miruro.cx/watch/naruto/x?ep=1",
            sessionUserAgent = geckoUa
        )
        assertEquals(geckoUa, miruroHeaders["User-Agent"])
        assertEquals("https://miruro.cx/watch/naruto/x?ep=1/", miruroHeaders["Referer"])
        assertEquals("https://miruro.cx", miruroHeaders["Origin"])

        val rawWithCreds = mapOf(
            "User-Agent" to geckoUa,
            "Origin" to "https://miruro.cx",
            "Referer" to "https://miruro.cx/",
            "Cookie" to "cf_clearance=SUPER_SECRET",
            "Authorization" to "Bearer SECRET_TOKEN",
            "Host" to "miruro.cx",
            "Content-Length" to "123",
            "X-Custom-Header" to "keep-me"
        )
        val thirdPartySanitized = MiruroHeaderPolicy.sanitizeHeadersForDestination(
            "https://cdn.other.net/subs/en.vtt",
            rawWithCreds
        )
        assertFalse(thirdPartySanitized.containsKey("Cookie"))
        assertFalse(thirdPartySanitized.containsKey("Authorization"))
        assertFalse(thirdPartySanitized.containsKey("Host"))
        assertFalse(thirdPartySanitized.containsKey("Content-Length"))
        assertEquals("https://miruro.cx", thirdPartySanitized["Origin"])
        assertEquals("keep-me", thirdPartySanitized["X-Custom-Header"])
    }

    // 14. MiruroProvider.parseMediaTracks handles nested brackets and escaped strings without truncation
    @Test
    fun parseMediaTracks_handlesNestedBracketsAndEscapedStrings() {
        val html = """
            <script>
            var data = {
                tracks:[{
                    track:"sub",
                    providers:[{
                        provider:"alpha",
                        subtitles:[{file:"/subs/en.vtt?label=a[1]&sig=x%3D",language:"en",label:"English [CC]",default:true}],
                        servers:[{
                            server:"primary",
                            Referer:"https://miruro.cx/embed/1",
                            Origin:"https://miruro.cx",
                            streams:[{url:"https://miruro.cx/m3u8/ep1.m3u8?meta=[hd]&sig=AbC%3D",format:"hls",quality:"1080p"}]
                        }]
                    }]
                }],
                config:{}
            };
            </script>
        """.trimIndent()

        val provider = MiruroProvider(baseUrl = "https://miruro.cx")
        val tracks = provider.parseMediaTracks(html, "https://miruro.cx/watch/test/x?ep=1")
        assertEquals(1, tracks.size)
        val srv = tracks.first().servers.first()
        assertEquals("https://miruro.cx/m3u8/ep1.m3u8?meta=[hd]&sig=AbC%3D", srv.streams.first().url)
        assertEquals("https://miruro.cx/subs/en.vtt?label=a[1]&sig=x%3D", srv.subtitles.first().url)
        assertEquals("https://miruro.cx", srv.origin)
    }

    // 15. MiruroProvider.resolveStream & AnimeRepository.resolveStream propagate Cloudflare challenges (no BigBuckBunny masking!)
    @Test
    fun resolveStream_propagatesCloudflareChallengeWithoutBigBuckBunnyFallback() = runTest {
        val challengeTransport = object : MiruroHttpTransport {
            override val transportName: String = "FakeChallenge"
            override val verificationState = MutableStateFlow(MiruroVerificationState.CHALLENGE_DETECTED)
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long): MiruroHttpResponse {
                return MiruroHttpResponse(
                    httpCode = 403,
                    finalUrl = url,
                    contentType = "text/html",
                    headers = emptyMap(),
                    body = "<!DOCTYPE html><html><head><title>Just a moment...</title></head><body>cf-challenge</body></html>"
                )
            }
        }
        val provider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            transportProvider = { challengeTransport }
        )
        val repo = AnimeRepository(miruroProvider = provider)
        val ep = EpisodeItem(
            id = "miruro:naruto:ep:1",
            number = "1",
            title = "Episode 1",
            animeId = "20:naruto:20",
            source = AnimeSource.MIRURO
        )

        var caught: MiruroSearchException? = null
        try {
            repo.resolveStream(ep, allowFallback = true)
        } catch (e: MiruroSearchException) {
            caught = e
        }
        assertNotNull("Expected MiruroSearchException instead of BigBuckBunny fallback", caught)
        assertEquals(MiruroFailureKind.CLOUDFLARE_CHALLENGE, caught!!.kind)

        var epCaught: MiruroSearchException? = null
        try {
            provider.getEpisodes("20:naruto:20")
        } catch (e: MiruroSearchException) {
            epCaught = e
        }
        assertNotNull(epCaught)
        assertEquals(MiruroFailureKind.CLOUDFLARE_CHALLENGE, epCaught!!.kind)
    }

    // 16. Failed Miruro stream resolution returns null instead of BigBuckBunny even with allowFallback = true
    @Test
    fun animeRepository_failedMiruroStream_neverReturnsBigBuckBunny() = runTest {
        val emptyTransport = object : MiruroHttpTransport {
            override val transportName: String = "FakeEmpty"
            override val verificationState = MutableStateFlow(MiruroVerificationState.VERIFIED)
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long): MiruroHttpResponse {
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = url,
                    contentType = "text/html",
                    headers = emptyMap(),
                    body = "<html><title>Watch</title><body>no tracks</body></html>"
                )
            }
        }
        val provider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            transportProvider = { emptyTransport }
        )
        val repo = AnimeRepository(miruroProvider = provider)
        val ep = EpisodeItem(
            id = "miruro:naruto:ep:2",
            number = "2",
            title = "Episode 2",
            animeId = "20:naruto:20",
            source = AnimeSource.MIRURO
        )
        val resolved = repo.resolveStream(ep, allowFallback = true)
        assertNull(resolved)
    }

    // 17. Subtitle validation distinguishes challenge, 403 forbidden, 404, 410, HTML error, unsupported format, and valid VTT/SRT/ASS
    @Test
    fun subtitleValidator_classifiesFailuresAndValidFormats() {
        val challenge = MiruroSubtitleValidator.classifyHttpFailure(
            httpCode = 403,
            headers = mapOf("Content-Type" to "text/html"),
            bodySample = "<html><title>Just a moment...</title><body>cf-turnstile</body></html>",
            sanitizedTarget = "https://miruro.cx/subs/ep1.vtt"
        )
        assertEquals(MiruroSubtitleFailureKind.CLOUDFLARE_CHALLENGE, challenge.kind)

        val forbidden = MiruroSubtitleValidator.classifyHttpFailure(403, mapOf("Content-Type" to "text/plain"), "Access denied", "https://miruro.cx/subs/ep1.vtt")
        assertEquals(MiruroSubtitleFailureKind.FORBIDDEN_403, forbidden.kind)

        val notFound = MiruroSubtitleValidator.classifyHttpFailure(404, mapOf("Content-Type" to "text/plain"), "Not Found", "https://miruro.cx/subs/ep1.vtt")
        assertEquals(MiruroSubtitleFailureKind.NOT_FOUND_404, notFound.kind)

        val expired = MiruroSubtitleValidator.classifyHttpFailure(410, mapOf("Content-Type" to "text/plain"), "Gone", "https://miruro.cx/subs/ep1.vtt")
        assertEquals(MiruroSubtitleFailureKind.EXPIRED_URL, expired.kind)

        val htmlErr = runCatching {
            MiruroSubtitleValidator.validateSubtitleBody("<!DOCTYPE html><html><body>500 Error</body></html>", mapOf("Content-Type" to "text/html"))
        }.exceptionOrNull() as? MiruroSubtitleException
        assertEquals(MiruroSubtitleFailureKind.HTML_ERROR_PAGE, htmlErr?.kind)

        val unsupportedErr = runCatching {
            MiruroSubtitleValidator.validateSubtitleBody("random non subtitle payload", mapOf("Content-Type" to "text/plain"))
        }.exceptionOrNull() as? MiruroSubtitleException
        assertEquals(MiruroSubtitleFailureKind.UNSUPPORTED_FORMAT, unsupportedErr?.kind)

        assertTrue(
            MiruroSubtitleValidator.validateSubtitleBody("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello", mapOf("Content-Type" to "text/vtt")).startsWith("WEBVTT")
        )
        assertTrue(
            MiruroSubtitleValidator.validateSubtitleBody("1\n00:00:01,000 --> 00:00:03,000\nHello", mapOf("Content-Type" to "application/x-subrip")).contains("-->")
        )
        assertTrue(
            MiruroSubtitleValidator.validateSubtitleBody("[Script Info]\nTitle: Test\n[Events]\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,Hi", mapOf("Content-Type" to "text/x-ssa")).startsWith("[Script Info]")
        )
    }

    // 18. AniCliService.downloadSubtitle rejects HTML challenge pages and forwards Origin header
    @Test
    fun aniCliService_downloadSubtitle_forwardsOriginAndRejectsHtmlChallenge() = runTest {
        var capturedOrigin: String? = null
        var capturedUa: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                capturedOrigin = chain.request().header("Origin")
                capturedUa = chain.request().header("User-Agent")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/html")
                    .body("<html><title>Just a moment...</title></html>".toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()

        val tempFile = File.createTempFile("miruro_sub_test_", ".vtt")
        tempFile.delete()
        try {
            val service = AniCliService(clientProvider = { client })
            val result = service.downloadSubtitle(
                subtitleOption = DownloadSubtitleOption(
                    language = "en",
                    label = "English",
                    url = "https://miruro.cx/subs/ep1.vtt"
                ),
                headers = mapOf(
                    "User-Agent" to "GeckoCustom/143.0",
                    "Origin" to "https://miruro.cx",
                    "Referer" to "https://miruro.cx/watch/1"
                ),
                destinationSubFile = tempFile,
                streamClient = client
            )
            assertTrue(result.isFailure)
            assertEquals("https://miruro.cx", capturedOrigin)
            assertEquals("GeckoCustom/143.0", capturedUa)
            val ex = result.exceptionOrNull() as? MiruroSubtitleException
            assertEquals(MiruroSubtitleFailureKind.CLOUDFLARE_CHALLENGE, ex?.kind)
        } finally {
            tempFile.delete()
        }
    }

    // 19. AniCliService.downloadSubtitle succeeds via scopedMediaFetcher for Miruro URL
    @Test
    fun aniCliService_downloadSubtitle_usesScopedFetcherForMiruroUrl() = runTest {
        var fetcherUsed = false
        val fakeFetcher = object : MiruroScopedMediaFetcher {
            override suspend fun fetch(url: String, headers: Map<String, String>, timeoutMs: Long): MiruroHttpResponse {
                fetcherUsed = true
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = url,
                    contentType = "text/vtt",
                    headers = emptyMap(),
                    body = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nLine one"
                )
            }
        }
        val failingOkHttp = OkHttpClient.Builder()
            .addInterceptor { throw IOException("Should not call OkHttp when scoped fetcher handles Miruro URL") }
            .build()

        val tempFile = File.createTempFile("miruro_sub_ok_", ".vtt")
        tempFile.delete()
        try {
            val service = AniCliService(clientProvider = { failingOkHttp })
            val result = service.downloadSubtitle(
                subtitleOption = DownloadSubtitleOption(
                    language = "en",
                    label = "English",
                    url = "https://miruro.cx/subs/ep2.vtt"
                ),
                headers = mapOf("Referer" to "https://miruro.cx/watch/2"),
                destinationSubFile = tempFile,
                streamClient = failingOkHttp,
                scopedMediaFetcher = fakeFetcher
            )
            assertTrue(result.isSuccess)
            assertTrue(fetcherUsed)
            assertTrue(tempFile.readText().startsWith("WEBVTT"))
        } finally {
            tempFile.delete()
        }
    }

    // 20. MiruroDiagnosticsSanitizer redacts cookies, tokens, and signed query values
    @Test
    fun diagnosticsSanitizer_redactsSensitiveQueryAndText() {
        val rawUrl = "https://miruro.cx/stream/ep1.m3u8?token=SECRET123&sig=ABC456&ep=1&cf_clearance=CLEAR789"
        val sanitizedUrl = MiruroDiagnosticsSanitizer.sanitizeUrl(rawUrl)
        assertFalse(sanitizedUrl.contains("SECRET123"))
        assertFalse(sanitizedUrl.contains("ABC456"))
        assertFalse(sanitizedUrl.contains("CLEAR789"))
        assertTrue(sanitizedUrl.contains("ep=<present>"))
        assertTrue(sanitizedUrl.contains("[redacted]"))

        val rawText = "Cookie: cf_clearance=SUPER_SECRET_COOKIE; Authorization: Bearer MY_JWT_TOKEN"
        val sanitizedText = MiruroDiagnosticsSanitizer.sanitizeText(rawText)
        assertFalse(sanitizedText.contains("SUPER_SECRET_COOKIE"))
        assertFalse(sanitizedText.contains("MY_JWT_TOKEN"))
    }

    // 21. Empty watch-page tracks record PARSE_ERROR on AnimeRepository.getLastMiruroStreamError() without BigBuckBunny fallback
    @Test
    fun animeRepository_emptyTracks_recordsParseErrorWithoutBigBuckBunny() = runTest {
        val emptyTransport = object : MiruroHttpTransport {
            override val transportName: String = "FakeGecko"
            override val verificationState = MutableStateFlow(MiruroVerificationState.VERIFIED)
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long): MiruroHttpResponse {
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = url,
                    contentType = "text/html",
                    headers = emptyMap(),
                    body = "<html><title>Watch</title><body>no tracks payload here</body></html>"
                )
            }
        }
        val provider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            transportProvider = { emptyTransport }
        )
        val repo = AnimeRepository(miruroProvider = provider)
        val ep = EpisodeItem(
            id = "miruro:naruto:ep:3",
            number = "3",
            title = "Episode 3",
            animeId = "20:naruto:20",
            source = AnimeSource.MIRURO
        )

        val resolved = repo.resolveStream(ep, allowFallback = true)
        assertNull(resolved)
        val lastError = repo.getLastMiruroStreamError()
        assertNotNull(lastError)
        assertEquals(MiruroFailureKind.PARSE_ERROR, lastError!!.kind)
        assertTrue(lastError.message.contains("htmlLen="))
        assertTrue(lastError.message.contains("hasTracks=false"))
        assertTrue(lastError.message.contains("hasStreams=false"))
        assertTrue(lastError.message.contains("FakeGecko"))
    }

    // 22. HTTP 403/404 and non-M3U8 playlist responses preserve concrete failure diagnostics without leaking secrets
    @Test
    fun resolveStream_httpErrorsAndNonM3u_populateDiagnosticErrorWithoutLeakingSecrets() = runTest {
        val watchHtml = """
            <script>
            var data = {
                tracks:[{
                    track:"sub",
                    providers:[{
                        provider:"alpha",
                        subtitles:[],
                        servers:[{
                            server:"primary",
                            Referer:"https://miruro.cx/watch/naruto/x?ep=4",
                            Origin:"https://miruro.cx",
                            streams:[{
                                url:"https://miruro.cx/m3u8/ep4.m3u8?token=SUPER_SECRET_TOKEN&sig=SIG_SECRET",
                                format:"hls",
                                quality:"1080p"
                            }]
                        }]
                    }]
                }]
            };
            </script>
        """.trimIndent()
        val fakeTransport = object : MiruroHttpTransport {
            override val transportName: String = "FakeGecko"
            override val verificationState = MutableStateFlow(MiruroVerificationState.VERIFIED)
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long): MiruroHttpResponse {
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = url,
                    contentType = "text/html",
                    headers = emptyMap(),
                    body = watchHtml
                )
            }
        }
        val socksProxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 1819))
        val provider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            transportProvider = { fakeTransport },
            scopedMediaFetcherProvider = { null }
        )

        fun clientReturning(code: Int, contentType: String, body: String): OkHttpClient =
            OkHttpClient.Builder()
                .proxy(socksProxy)
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Status $code")
                        .header("Content-Type", contentType)
                        .body(body.toResponseBody(contentType.toMediaType()))
                        .build()
                }
                .build()

        // HTTP 403 (non-Cloudflare plain forbidden)
        val res403 = provider.resolveStream(
            episodeId = "miruro:naruto:ep:4",
            mode = "sub",
            requestedAudioVariantId = null,
            streamClient = clientReturning(403, "text/plain", "Forbidden token=BODY_SECRET")
        )
        assertNull(res403)
        val err403 = provider.lastStreamResolutionError
        assertNotNull(err403)
        assertEquals(MiruroFailureKind.HTTP_ERROR, err403!!.kind)
        assertEquals(403, err403.httpCode)
        assertTrue(err403.message.contains("403"))
        assertTrue(err403.message.contains("SOCKS:1819"))
        assertTrue(err403.message.contains("miruro.cx"))
        assertTrue(err403.message.contains("hasOkHttpCookies=false"))
        assertFalse(err403.message.contains("SUPER_SECRET_TOKEN"))
        assertFalse(err403.message.contains("SIG_SECRET"))
        assertFalse(err403.message.contains("BODY_SECRET"))

        // HTTP 404
        val res404 = provider.resolveStream(
            episodeId = "miruro:naruto:ep:4",
            mode = "sub",
            requestedAudioVariantId = null,
            streamClient = clientReturning(404, "text/plain", "Not Found")
        )
        assertNull(res404)
        val err404 = provider.lastStreamResolutionError
        assertNotNull(err404)
        assertEquals(MiruroFailureKind.HTTP_ERROR, err404!!.kind)
        assertEquals(404, err404.httpCode)
        assertTrue(err404.message.contains("404"))
        assertTrue(err404.message.contains("SOCKS:1819"))

        // HTTP 200 non-M3U8 body
        val resNonM3u = provider.resolveStream(
            episodeId = "miruro:naruto:ep:4",
            mode = "sub",
            requestedAudioVariantId = null,
            streamClient = clientReturning(200, "text/plain", "unexpected plain payload")
        )
        assertNull(resNonM3u)
        val errNonM3u = provider.lastStreamResolutionError
        assertNotNull(errNonM3u)
        assertEquals(MiruroFailureKind.UNEXPECTED_FORMAT, errNonM3u!!.kind)
        assertTrue(errNonM3u.message.contains("SOCKS:1819"))
        assertTrue(errNonM3u.message.contains("bodyLen=24"))
    }

    // 23. resolveStream routes playlist fetch through supplied SOCKS5 client when scoped fetcher is null
    @Test
    fun resolveStream_usesSuppliedSocksProxyClientWhenScopedFetcherIsNull() = runTest {
        val watchHtml = """
            <script>
            var data = {
                tracks:[{
                    track:"sub",
                    providers:[{
                        provider:"alpha",
                        subtitles:[],
                        servers:[{
                            server:"primary",
                            Referer:"https://miruro.cx/watch/naruto/x?ep=5",
                            Origin:"https://miruro.cx",
                            streams:[{
                                url:"https://miruro.cx/m3u8/master.m3u8",
                                format:"hls",
                                quality:"1080p"
                            }]
                        }]
                    }]
                }]
            };
            </script>
        """.trimIndent()
        val fakeTransport = object : MiruroHttpTransport {
            override val transportName: String = "FakeGecko"
            override val verificationState = MutableStateFlow(MiruroVerificationState.VERIFIED)
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long): MiruroHttpResponse {
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = url,
                    contentType = "text/html",
                    headers = emptyMap(),
                    body = watchHtml
                )
            }
        }
        val defaultHttpClient = OkHttpClient.Builder()
            .addInterceptor { throw IOException("Default client must not bypass supplied SOCKS5 client") }
            .build()
        val socksClientCalls = AtomicInteger(0)
        val socksClient = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 1819)))
            .addInterceptor { chain ->
                socksClientCalls.incrementAndGet()
                val m3u = """
                    #EXTM3U
                    #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080
                    https://cdn.example.net/v/1080p.m3u8
                """.trimIndent()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/vnd.apple.mpegurl")
                    .body(m3u.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
            }
            .build()

        val provider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            client = defaultHttpClient,
            transportProvider = { fakeTransport },
            scopedMediaFetcherProvider = { null }
        )
        val stream = provider.resolveStream(
            episodeId = "miruro:naruto:ep:5",
            mode = "sub",
            requestedAudioVariantId = null,
            streamClient = socksClient
        )

        assertNotNull(stream)
        assertEquals(1, socksClientCalls.get())
        assertEquals("https://cdn.example.net/v/1080p.m3u8", stream!!.url)
        assertEquals("1080p", stream.quality)
    }
}
