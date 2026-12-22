package com.example.data.anicli

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.bangumi.BangumiService
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.data.models.PlaybackStream
import com.example.data.repository.AnimeRepository
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SearchTab
import com.example.ui.screens.SearchViewModel
import com.example.ui.theme.AnimekoTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MiruroGeckoVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private class StubMiruroTransport(
        private val controller: MiruroVerificationController = MiruroVerificationController(),
        private val handler: suspend (String) -> MiruroHttpResponse
    ) : MiruroHttpTransport {
        override val transportName: String = "stub-geckoview"
        override val verificationState: StateFlow<MiruroVerificationState> = controller.state

        val requests = mutableListOf<String>()

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Long
        ): MiruroHttpResponse {
            requests.add(url)
            return handler(url)
        }

        override fun onChallengeDetected() {
            controller.onChallengeDetected()
        }

        override fun onVerifiedResponseReceived() {
            controller.onVerifiedResponseReceived()
        }
    }

    private fun fakeBangumiClient(handler: (String) -> Pair<Int, String>): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                val (code, body) = handler(url)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
    }

    private class FakeAnimeRepository(
        private val controller: MiruroVerificationController = MiruroVerificationController(),
        private val miruroHandler: suspend (String) -> List<AnimeItem>,
        private val animekoHandler: suspend (String) -> List<AnimeItem> = { emptyList() },
        hiAnimeEnabled: Boolean = false
    ) : AnimeRepository(
        context = null,
        bangumiService = BangumiService(
            clientProvider = {
                OkHttpClient.Builder().addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
            }
        ),
        miruroProvider = object : AnimeProvider {
            override val source = AnimeSource.MIRURO
            override val displayName = "Miruro"
            override val engineVersion = AnimeProviderManager.MIRURO_ENGINE_VERSION
            override suspend fun search(query: String) = miruroHandler(query)
            override suspend fun getEpisodes(animeId: String) = emptyList<EpisodeItem>()
            override suspend fun getSubjectDetails(animeId: String): AnimeItem? = null
            override suspend fun resolveStream(
                episodeId: String,
                mode: String,
                requestedAudioVariantId: String?,
                streamClient: OkHttpClient?
            ): PlaybackStream? = null
        },
        initialProviderManager = AnimeProviderManager.createInMemory(hiAnimeEnabled)
    ) {
        override val miruroVerificationState: StateFlow<MiruroVerificationState> = controller.state
        override fun getMiruroVerificationController(): MiruroVerificationController = controller
        override suspend fun searchAnimeko(query: String): List<AnimeItem> = animekoHandler(query)
    }

    @Test
    fun `challenge detector recognizes Cloudflare headers and titles without flagging normal responses`() {
        assertTrue(
            MiruroChallengeDetector.isChallengeResponse(
                httpCode = 403,
                headers = mapOf("cf-mitigated" to "challenge"),
                body = "<html></html>"
            )
        )
        assertTrue(
            MiruroChallengeDetector.isChallengeResponse(
                httpCode = 403,
                headers = emptyMap(),
                body = "<html><head><title>Just a moment...</title></head></html>"
            )
        )
        assertTrue(
            MiruroChallengeDetector.isChallengeResponse(
                httpCode = 403,
                headers = emptyMap(),
                body = "<html><head><title>Attention Required! | Cloudflare</title></head></html>"
            )
        )
        assertTrue(
            MiruroChallengeDetector.isChallengeResponse(
                httpCode = 503,
                headers = emptyMap(),
                body = "<script src=\"https://challenges.cloudflare.com/turnstile/v0/api.js\"></script>"
            )
        )
        // Normal 403 without Cloudflare markers
        assertFalse(
            MiruroChallengeDetector.isChallengeResponse(
                httpCode = 403,
                headers = emptyMap(),
                body = "<html><body>Forbidden</body></html>"
            )
        )
        // Normal 429 rate limit
        assertFalse(
            MiruroChallengeDetector.isChallengeResponse(
                httpCode = 429,
                headers = emptyMap(),
                body = "Too many requests"
            )
        )
        // Normal 200 OK
        assertFalse(
            MiruroChallengeDetector.isChallengeResponse(
                httpCode = 200,
                headers = emptyMap(),
                body = "<html><title>Miruro Search</title></html>"
            )
        )
        assertTrue(MiruroChallengeDetector.isChallengePageTitle("Just a moment..."))
        assertTrue(MiruroChallengeDetector.isChallengePageTitle("Attention Required! | Cloudflare"))
        assertFalse(MiruroChallengeDetector.isChallengePageTitle("Miruro - Watch Anime"))
    }

    @Test
    fun `verification controller transitions cleanly and prevents popup loops on cancel`() {
        val controller = MiruroVerificationController()
        assertEquals(MiruroVerificationState.NOT_REQUIRED, controller.state.value)

        controller.onChallengeDetected()
        assertEquals(MiruroVerificationState.CHALLENGE_DETECTED, controller.state.value)

        controller.onDialogOpened()
        assertEquals(MiruroVerificationState.WAITING_FOR_USER, controller.state.value)

        controller.onUserCancelled()
        assertEquals(MiruroVerificationState.CHALLENGE_DETECTED, controller.state.value)
        assertTrue(controller.autoPromptSuppressed.value)

        controller.resetSuppressionForManualAction()
        assertFalse(controller.autoPromptSuppressed.value)

        controller.onVerifyingSession()
        assertEquals(MiruroVerificationState.VERIFYING, controller.state.value)

        controller.onVerificationProbeFailed("Still challenged")
        assertEquals(MiruroVerificationState.VERIFICATION_FAILED, controller.state.value)
        assertEquals("Still challenged", controller.lastError.value)

        controller.onVerificationProbeSucceeded()
        assertEquals(MiruroVerificationState.VERIFIED, controller.state.value)
        assertNull(controller.lastError.value)

        // Later challenge transitions VERIFIED -> SESSION_EXPIRED
        controller.onChallengeDetected()
        assertEquals(MiruroVerificationState.SESSION_EXPIRED, controller.state.value)

        controller.onBrowserDataCleared()
        assertEquals(MiruroVerificationState.NOT_REQUIRED, controller.state.value)
        assertFalse(controller.autoPromptSuppressed.value)
    }

    @Test
    fun `isAllowedVerificationUri permits only Miruro Cloudflare and about blank`() {
        val manager = MiruroGeckoManager.getInstance(context)
        assertTrue(manager.isAllowedVerificationUri("https://miruro.cx/"))
        assertTrue(manager.isAllowedVerificationUri("https://miruro.cx/search?q=Naruto"))
        assertTrue(manager.isAllowedVerificationUri("https://www.miruro.cx/watch/1"))
        assertTrue(manager.isAllowedVerificationUri("https://challenges.cloudflare.com/cdn-cgi/challenge-platform"))
        assertTrue(manager.isAllowedVerificationUri("about:blank"))

        assertFalse(manager.isAllowedVerificationUri("javascript:alert(1)"))
        assertFalse(manager.isAllowedVerificationUri("file:///etc/passwd"))
        assertFalse(manager.isAllowedVerificationUri("https://evil.example.com/miruro.cx"))
        assertFalse(manager.isAllowedVerificationUri("https://notmiruro.cx/"))
    }

    @Test
    fun `MiruroProvider encodes query safely parses complex items and redacts sensitive diagnostics`() = runBlocking {
        val controller = MiruroVerificationController()
        val html = """
            <html><head><title>Miruro</title></head><body>
            <script nonce="secret-nonce-value">
            window.__DATA__={items:[{"id":"solo-leveling","title":"Solo Leveling","score":8.5,"year":2024,"poster":"https://img.example/sl.jpg","nested":[{"a":"b, [not] {end}"}],"external_ids":{"anilist":151807,"mal":"52299"}},{"id":"escaped-quote","title":"Re:Zero \"Director's Cut\"","score":"9.0","year":"2020","external_ids":{}}]};
            </script></body></html>
        """.trimIndent()

        val transport = StubMiruroTransport(controller) {
            MiruroHttpResponse(
                httpCode = 200,
                finalUrl = "https://miruro.test/search?q=Solo+%26+Zero",
                contentType = "text/html; charset=utf-8",
                headers = mapOf("content-type" to "text/html; charset=utf-8"),
                body = html
            )
        }
        val provider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = { transport }
        )

        val results = provider.search("Solo & Zero")
        assertEquals("https://miruro.test/search?q=Solo%20%26%20Zero", transport.requests.single())
        assertEquals(2, results.size)
        assertEquals("151807:solo-leveling:52299", results[0].id)
        assertEquals("Solo Leveling", results[0].title)
        assertEquals(8.5, results[0].rating, 0.001)
        assertEquals("2024", results[0].year)
        assertEquals("escaped-quote", results[1].id)
        assertEquals("Re:Zero \"Director's Cut\"", results[1].title)
        assertEquals(MiruroVerificationState.VERIFIED, controller.state.value)

        // Diagnostics must redact cf_clearance and nonce values
        val diag = provider.lastSearchDiagnostics
        assertNotNull(diag)
        assertEquals("stub-geckoview", diag!!.transportName)
        assertFalse(diag.sanitizedExcerpt.contains("secret-nonce-value"))
    }

    @Test
    fun `MiruroProvider throws distinct typed failure kinds and never swallows errors as empty list`() = runBlocking {
        // 1. Timeout
        val timeoutProvider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = {
                StubMiruroTransport { throw SocketTimeoutException("timed out") }
            }
        )
        assertEquals(MiruroFailureKind.TIMEOUT, catchMiruroError { timeoutProvider.search("naruto") }.kind)

        // 2. Network error
        val networkProvider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = {
                StubMiruroTransport { throw IOException("no route to host") }
            }
        )
        assertEquals(MiruroFailureKind.NETWORK_ERROR, catchMiruroError { networkProvider.search("naruto") }.kind)

        // 3. HTTP error
        val httpProvider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = {
                StubMiruroTransport {
                    MiruroHttpResponse(500, "https://miruro.test/search?q=naruto", "text/plain", emptyMap(), "err")
                }
            }
        )
        assertEquals(MiruroFailureKind.HTTP_ERROR, catchMiruroError { httpProvider.search("naruto") }.kind)

        // 4. Cloudflare challenge with sensitive token in body (must not leak in exception)
        val cfProvider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = {
                StubMiruroTransport {
                    MiruroHttpResponse(
                        403,
                        "https://miruro.test/search?q=naruto",
                        "text/html",
                        mapOf("cf-mitigated" to "challenge"),
                        "<html><title>Just a moment...</title><script>cf_clearance=TOPSECRET123</script></html>"
                    )
                }
            }
        )
        val cfEx = catchMiruroError { cfProvider.search("naruto") }
        assertEquals(MiruroFailureKind.CLOUDFLARE_CHALLENGE, cfEx.kind)
        assertFalse(cfEx.message.contains("TOPSECRET123"))

        // 5. Malformed truncated items array -> PARSE_ERROR
        val parseProvider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = {
                StubMiruroTransport {
                    MiruroHttpResponse(
                        200,
                        "https://miruro.test/search?q=naruto",
                        "text/html",
                        emptyMap(),
                        "<script>items:[{\"id\":\"1\",\"title\":\"Naruto\"</script>"
                    )
                }
            }
        )
        assertEquals(MiruroFailureKind.PARSE_ERROR, catchMiruroError { parseProvider.search("naruto") }.kind)

        // 6. Unexpected format (no items marker and no zero-result text)
        val unexpectedProvider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = {
                StubMiruroTransport {
                    MiruroHttpResponse(
                        200,
                        "https://miruro.test/search?q=naruto",
                        "text/html",
                        emptyMap(),
                        "<html><body>Unrecognized landing page</body></html>"
                    )
                }
            }
        )
        assertEquals(MiruroFailureKind.UNEXPECTED_FORMAT, catchMiruroError { unexpectedProvider.search("naruto") }.kind)
    }

    @Test
    fun `SearchViewModel opens verification dialog once retries once on success and avoids loops on cancel`() = runBlocking {
        val controller = MiruroVerificationController()
        val callCount = AtomicInteger(0)
        val repo = FakeAnimeRepository(
            controller = controller,
            miruroHandler = { query ->
                val attempt = callCount.incrementAndGet()
                if (attempt == 1) {
                    controller.onChallengeDetected()
                    throw MiruroSearchException(
                        kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                        message = "Cloudflare verification required (HTTP 403)",
                        httpCode = 403
                    )
                } else {
                    listOf(
                        AnimeItem(
                            id = "1735:naruto:1735",
                            title = "Naruto ($query)",
                            coverUrl = "https://img.example/naruto.jpg",
                            source = AnimeSource.MIRURO
                        )
                    )
                }
            }
        )
        val vm = SearchViewModel(repo, SavedStateHandle())
        vm.onTabSelected(SearchTab.MIRURO)
        vm.performSearch("Naruto")

        // Wait briefly for coroutine
        val deadline = System.currentTimeMillis() + 3_000L
        while (vm.uiState.value.isSearching && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }

        // First search triggers challenge and opens dialog once
        assertEquals(1, callCount.get())
        assertTrue(vm.uiState.value.showVerificationDialog)
        assertEquals("Naruto", vm.uiState.value.pendingVerificationQuery)
        assertEquals(MiruroVerificationState.CHALLENGE_DETECTED, vm.uiState.value.verificationState)
        assertNotNull(vm.uiState.value.errorMessage)

        // Cancel preserves query and suppresses loop
        vm.onVerificationCancelled()
        assertFalse(vm.uiState.value.showVerificationDialog)
        assertEquals("Naruto", vm.uiState.value.inputQuery)
        assertTrue(controller.autoPromptSuppressed.value)

        // Simulate successful verification -> retries original query exactly once
        controller.onVerificationProbeSucceeded()
        vm.onVerificationSucceeded()
        val retryDeadline = System.currentTimeMillis() + 3_000L
        while (vm.uiState.value.isSearching && System.currentTimeMillis() < retryDeadline) {
            Thread.sleep(20)
        }

        assertEquals(2, callCount.get())
        assertFalse(vm.uiState.value.showVerificationDialog)
        assertEquals(1, vm.uiState.value.results.size)
        assertEquals("Naruto (Naruto)", vm.uiState.value.results.first().title)
        assertNull(vm.uiState.value.errorMessage)

        // Calling onVerificationSucceeded again does not re-trigger another retry for same query
        vm.onVerificationSucceeded()
        Thread.sleep(50)
        assertEquals(2, callCount.get())
    }

    @Test
    fun `BOTH tab preserves Animeko results and shows warning banner with Verify button when Miruro is challenged`() {
        val controller = MiruroVerificationController()
        val animekoItem = AnimeItem(
            id = "260",
            title = "Naruto",
            coverUrl = "https://img.example/bangumi.jpg",
            source = AnimeSource.ANIMEKO
        )
        val repo = FakeAnimeRepository(
            controller = controller,
            miruroHandler = {
                controller.onChallengeDetected()
                throw MiruroSearchException(
                    kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                    message = "Cloudflare verification required (HTTP 403)",
                    httpCode = 403
                )
            },
            animekoHandler = { listOf(animekoItem) }
        )
        val vm = SearchViewModel(repo, SavedStateHandle())

        composeTestRule.setContent {
            AnimekoTheme {
                SearchScreen(repository = repo, viewModel = vm, onAnimeClick = {})
            }
        }
        composeTestRule.runOnUiThread {
            vm.performSearch("Naruto")
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            !vm.uiState.value.isSearching && vm.uiState.value.hasSearched
        }
        // Dismiss auto-opened verification dialog to inspect warning banner beneath
        composeTestRule.runOnUiThread {
            vm.onVerificationCancelled()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("search_results_grid").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_provider_warning").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_verify_miruro_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_empty_state").assertDoesNotExist()
        assertEquals(listOf(animekoItem), vm.uiState.value.results)

        // Clicking Verify opens the dialog again manually
        composeTestRule.onNodeWithTag("search_verify_miruro_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("miruro_verification_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("Security check").assertIsDisplayed()
    }

    @Test
    fun `classifyBrowserPageState never treats blank title or challenge page as verified Miruro load`() {
        // Loading always stays LOADING
        assertEquals(
            MiruroBrowserPageState.LOADING,
            MiruroChallengeDetector.classifyBrowserPageState(
                url = "https://miruro.cx/",
                title = "Miruro",
                isLoading = true,
                lastLoadSucceeded = true
            )
        )
        // Failed load stays NAVIGATION_FAILED
        assertEquals(
            MiruroBrowserPageState.NAVIGATION_FAILED,
            MiruroChallengeDetector.classifyBrowserPageState(
                url = "https://miruro.cx/",
                title = "Miruro",
                isLoading = false,
                lastLoadSucceeded = false
            )
        )
        // Blank/null title on first onPageStop MUST NOT claim MIRURO_PAGE_LOADED!
        assertEquals(
            MiruroBrowserPageState.CHALLENGE_ACTIVE,
            MiruroChallengeDetector.classifyBrowserPageState(
                url = "https://miruro.cx/",
                title = null,
                isLoading = false,
                lastLoadSucceeded = true
            )
        )
        assertEquals(
            MiruroBrowserPageState.CHALLENGE_ACTIVE,
            MiruroChallengeDetector.classifyBrowserPageState(
                url = "https://miruro.cx/",
                title = "   ",
                isLoading = false,
                lastLoadSucceeded = true
            )
        )
        // Cloudflare challenge titles
        listOf("Just a moment...", "Attention Required! | Cloudflare", "Security Check", "Verify you are human").forEach { title ->
            assertEquals(
                MiruroBrowserPageState.CHALLENGE_ACTIVE,
                MiruroChallengeDetector.classifyBrowserPageState(
                    url = "https://miruro.cx/",
                    title = title,
                    isLoading = false,
                    lastLoadSucceeded = true
                )
            )
        }
        // Only non-challenge non-blank title on Miruro host qualifies as MIRURO_PAGE_LOADED
        assertEquals(
            MiruroBrowserPageState.MIRURO_PAGE_LOADED,
            MiruroChallengeDetector.classifyBrowserPageState(
                url = "https://miruro.cx/search?q=Naruto",
                title = "Miruro - Search Results",
                isLoading = false,
                lastLoadSucceeded = true
            )
        )
    }

    @Test
    fun `MiruroProvider omits Chrome User-Agent override when transport uses native Gecko UA`() = runBlocking {
        var capturedHeaders: Map<String, String> = emptyMap()
        val geckoLikeTransport = object : MiruroHttpTransport {
            override val transportName = "geckoview"
            override val verificationState: StateFlow<MiruroVerificationState> =
                MutableStateFlow(MiruroVerificationState.VERIFIED)
            override val usesCustomUserAgent: Boolean = false

            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Long
            ): MiruroHttpResponse {
                capturedHeaders = headers
                return MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = url,
                    contentType = "text/html",
                    headers = emptyMap(),
                    body = "<script>items:[]</script>"
                )
            }
        }
        val provider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = { geckoLikeTransport }
        )
        provider.search("Naruto")
        assertTrue(
            "GeckoView transport must never receive Chrome User-Agent override",
            capturedHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }
        )

        // Real MiruroGeckoManager singleton & transport contract
        val m1 = MiruroGeckoManager.getInstance(context)
        val m2 = MiruroGeckoManager.getInstance(context)
        assertTrue("MiruroGeckoManager must be a singleton", m1 === m2)
        assertFalse(
            "GeckoMiruroTransport must report usesCustomUserAgent = false",
            m1.httpTransport.usesCustomUserAgent
        )
    }

    @Test
    fun `isAllowedMiruroBridgeUrl restricts page-context fetch strictly to HTTPS Miruro endpoints`() {
        assertTrue(MiruroGeckoManager.isAllowedMiruroBridgeUrl("https://miruro.cx/"))
        assertTrue(MiruroGeckoManager.isAllowedMiruroBridgeUrl("https://miruro.cx/search?q=Naruto"))
        assertTrue(MiruroGeckoManager.isAllowedMiruroBridgeUrl("https://www.miruro.cx/watch/one-piece/x?ep=1"))

        assertFalse(MiruroGeckoManager.isAllowedMiruroBridgeUrl("http://miruro.cx/search?q=Naruto"))
        assertFalse(MiruroGeckoManager.isAllowedMiruroBridgeUrl("https://evil.example.com/search?q=Naruto"))
        assertFalse(MiruroGeckoManager.isAllowedMiruroBridgeUrl("https://miruro.cx.evil.com/search?q=Naruto"))
        assertFalse(MiruroGeckoManager.isAllowedMiruroBridgeUrl("https://miruro.cx/other/path"))
        assertFalse(MiruroGeckoManager.isAllowedMiruroBridgeUrl("javascript:alert(1)"))
        assertFalse(MiruroGeckoManager.isAllowedMiruroBridgeUrl("file:///etc/passwd"))
    }

    @Test
    fun `miruro_bridge WebExtension manifest has least privilege and no cookie permissions`() {
        val manifestText = context.assets.open("miruro_bridge/manifest.json")
            .bufferedReader().use { it.readText() }
        val json = org.json.JSONObject(manifestText)
        val perms = json.getJSONArray("permissions")
        val permList = (0 until perms.length()).map { perms.getString(it) }
        assertFalse("Bridge must not request cookies permission", permList.contains("cookies"))
        assertFalse("Bridge must not request tabs permission", permList.contains("tabs"))
        assertFalse("Bridge must not request all URLs", permList.any { it.contains("all_urls") || it == "*://*/*" })

        val matches = json.getJSONArray("content_scripts")
            .getJSONObject(0)
            .getJSONArray("matches")
        val matchList = (0 until matches.length()).map { matches.getString(it) }
        assertTrue(matchList.all { it.startsWith("https://") && it.contains("miruro.cx") })
    }

    @Test
    fun `session expiration shows error state with Verify action instead of empty state`() {
        val controller = MiruroVerificationController(MiruroVerificationState.VERIFIED)
        val repo = FakeAnimeRepository(
            controller = controller,
            miruroHandler = {
                controller.onChallengeDetected()
                throw MiruroSearchException(
                    kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                    message = "Miruro session expired (HTTP 403).",
                    httpCode = 403
                )
            }
        )
        val vm = SearchViewModel(repo, SavedStateHandle())
        composeTestRule.setContent {
            AnimekoTheme {
                SearchScreen(repository = repo, viewModel = vm, onAnimeClick = {})
            }
        }
        composeTestRule.runOnUiThread {
            vm.onTabSelected(SearchTab.MIRURO)
            vm.performSearch("One Piece")
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            !vm.uiState.value.isSearching && vm.uiState.value.hasSearched
        }
        assertEquals(MiruroVerificationState.SESSION_EXPIRED, controller.state.value)
        composeTestRule.runOnUiThread {
            vm.onVerificationCancelled()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("search_error_state").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_verify_miruro_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_empty_state").assertDoesNotExist()
        assertEquals("One Piece", vm.uiState.value.inputQuery)
    }

    @Test
    fun `buildResponseFromExtraction handles SSR HTML DOM cards challenge and zero results cleanly`() = runBlocking {
        // 1. SSR HTML with inline items:[ is preferred verbatim
        val ssrExtraction = MiruroPageExtraction(
            url = "https://miruro.cx/search?q=Naruto",
            title = "Miruro - Search",
            readyState = "complete",
            isChallenge = false,
            hasItemsMarker = true,
            hasZeroResultsText = false,
            html = "<script>items:[{id:\"naruto\",title:\"Naruto\",external_ids:{anilist:20,mal:20}}]</script>",
            domItems = listOf(MiruroDomSearchEntry("fallback-id", "Fallback", ""))
        )
        val ssrResp = MiruroGeckoManager.buildResponseFromExtraction(ssrExtraction, "https://miruro.cx/search?q=Naruto")
        assertEquals(200, ssrResp.httpCode)
        assertTrue(ssrResp.contentType!!.contains("text/html"))
        assertTrue(ssrResp.body.contains("external_ids"))

        // 2. Client-rendered DOM fallback produces clean JSON parsed directly by MiruroProvider
        val domExtraction = MiruroPageExtraction(
            url = "https://miruro.cx/search?q=Dandadan",
            title = "Miruro - Search",
            readyState = "complete",
            isChallenge = false,
            hasItemsMarker = false,
            hasZeroResultsText = false,
            html = "<html><body><div id='app'></div></body></html>",
            domItems = listOf(
                MiruroDomSearchEntry("dandadan", "DAN DA DAN", "https://img.example/ddd.jpg"),
                MiruroDomSearchEntry("naruto-shippuden", "Naruto Shippuden", "https://img.example/ns.jpg")
            )
        )
        val domResp = MiruroGeckoManager.buildResponseFromExtraction(domExtraction, "https://miruro.cx/search?q=Dandadan")
        assertEquals(200, domResp.httpCode)
        assertTrue(domResp.contentType!!.contains("application/json"))
        val provider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            transportProvider = {
                StubMiruroTransport { domResp }
            }
        )
        val parsedItems = provider.search("Dandadan")
        assertEquals(2, parsedItems.size)
        assertEquals("dandadan", parsedItems[0].id)
        assertEquals("DAN DA DAN", parsedItems[0].title)
        assertEquals(AnimeSource.MIRURO, parsedItems[0].source)

        // 3. Challenge page returns HTTP 403 + cf-mitigated header
        val cfExtraction = MiruroPageExtraction(
            url = "https://miruro.cx/search?q=Naruto",
            title = "Just a moment...",
            readyState = "complete",
            isChallenge = true,
            hasItemsMarker = false,
            hasZeroResultsText = false,
            html = "<html><title>Just a moment...</title></html>",
            domItems = emptyList()
        )
        val cfResp = MiruroGeckoManager.buildResponseFromExtraction(cfExtraction, "https://miruro.cx/search?q=Naruto")
        assertEquals(403, cfResp.httpCode)
        assertEquals("challenge", cfResp.headerIgnoreCase("cf-mitigated"))

        // 4. Genuine zero-result page returns HTTP 200 HTML parsed as emptyList
        val zeroExtraction = MiruroPageExtraction(
            url = "https://miruro.cx/search?q=zzzznotanime",
            title = "Miruro - Search",
            readyState = "complete",
            isChallenge = false,
            hasItemsMarker = false,
            hasZeroResultsText = true,
            html = "<html><body>No results found</body></html>",
            domItems = emptyList()
        )
        val zeroResp = MiruroGeckoManager.buildResponseFromExtraction(zeroExtraction, "https://miruro.cx/search?q=zzzznotanime")
        val zeroProvider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            transportProvider = { StubMiruroTransport { zeroResp } }
        )
        assertTrue(zeroProvider.search("zzzznotanime").isEmpty())
    }

    @Test
    fun `browser transport contract and content script enforce least privilege`() {
        val manager = MiruroGeckoManager.getInstance(context)
        assertEquals(MiruroGeckoManager.TRANSPORT_BROWSER_SESSION, manager.httpTransport.transportName)
        assertFalse(manager.httpTransport.usesCustomUserAgent)

        assertTrue(MiruroGeckoManager.isMiruroHttpsUrl("https://miruro.cx/"))
        assertTrue(MiruroGeckoManager.isMiruroHttpsUrl("https://www.miruro.cx/search?q=Naruto"))
        assertFalse(MiruroGeckoManager.isMiruroHttpsUrl("http://miruro.cx/"))
        assertFalse(MiruroGeckoManager.isMiruroHttpsUrl("https://example.com/"))

        val contentJs = context.assets.open("miruro_bridge/content.js")
            .bufferedReader().use { it.readText() }
        assertFalse("content.js must not read document.cookie", contentJs.contains("document.cookie"))
        assertFalse("content.js must not read localStorage", contentJs.contains("localStorage"))
        assertFalse("content.js must not use eval", contentJs.contains("eval("))
        assertFalse("content.js must not issue background fetch", contentJs.contains("window.fetch("))
    }

    @Test
    fun `AnimeRepository routes Miruro search to GeckoSession transport after late initPersistence`() {
        // Mimics MainActivity.kt:139 (AnimeRepository() constructed with context = null)
        val repo = AnimeRepository()
        assertEquals("okhttp", repo.getMiruroTransportName())

        // Mimics MainActivity.kt:156 (initPersistence called later with Application context)
        repo.initPersistence(context)
        assertEquals(MiruroGeckoManager.TRANSPORT_BROWSER_SESSION, repo.getMiruroTransportName())

        val manager = repo.getMiruroGeckoManager()
        assertNotNull(manager)
        assertTrue(manager === MiruroGeckoManager.getInstance(context))
        assertFalse(manager!!.hasLiveVerifiedSession())

        // Without a live verified GeckoSession, searchMiruro() must still route through
        // geckoview-browser-session (never OkHttp), hop to Main safely, and emit a challenge error.
        val ex = runOnDefaultAndPumpMain {
            catchMiruroError { repo.searchMiruro("Naruto") }
        }
        assertEquals(MiruroFailureKind.CLOUDFLARE_CHALLENGE, ex.kind)
        assertEquals(403, ex.httpCode)
        assertFalse(manager.hasLiveVerifiedSession())
        assertEquals(MiruroVerificationState.CHALLENGE_DETECTED, manager.verificationState.value)
    }

    @Test
    fun `AnimeRepository rejects non-browser MiruroProvider transport on Android context`() = runBlocking {
        val mismatchedProvider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            transportProvider = { OkHttpMiruroTransport() }
        )
        val repo = AnimeRepository(
            context = context,
            miruroProvider = mismatchedProvider
        )
        var threwGuard = false
        try {
            repo.searchMiruro("Naruto")
        } catch (e: IllegalStateException) {
            threwGuard = e.message?.contains(MiruroGeckoManager.TRANSPORT_BROWSER_SESSION) == true &&
                e.message?.contains("okhttp") == true
        }
        assertTrue("Expected guard to reject okhttp transport on Android context", threwGuard)
    }

    @Test
    fun `navigateAndExtractPage verifyActiveBrowserSession and hasLiveVerifiedSession never violate main thread from Dispatchers Default`() {
        val manager = MiruroGeckoManager.getInstance(context)
        // Construct a real GeckoSession (never calls native libxul until open()).
        // Calling GeckoSession.isOpen() directly off main thread invokes ThreadUtils.assertOnUiThread()
        // and throws IllegalThreadStateException.
        val realSession = org.mozilla.geckoview.GeckoSession()

        // Sanity check: confirm the real GeckoView 143 assertion triggers on a background worker thread.
        val directOffMainThrew = runOnDefaultAndPumpMain {
            try {
                realSession.isOpen
                false
            } catch (t: Throwable) {
                t.message?.contains("Expected thread", ignoreCase = true) == true ||
                    t.javaClass.simpleName.contains("Thread", ignoreCase = true)
            }
        }
        assertTrue("Expected GeckoSession.isOpen() off main thread to assert UI thread", directOffMainThrew)

        // Inject the real GeckoSession reference via reflection to simulate a retained session
        // being queried from Dispatchers.Default during search/verification.
        val retainedField = MiruroGeckoManager::class.java.getDeclaredField("retainedVerifiedSession")
        retainedField.isAccessible = true
        val verifiedRefField = MiruroGeckoManager::class.java.getDeclaredField("verifiedSessionIdentityRef")
        verifiedRefField.isAccessible = true
        val knownOpenField = MiruroGeckoManager::class.java.getDeclaredField("knownSessionOpen")
        knownOpenField.isAccessible = true

        try {
            retainedField.set(manager, realSession)
            verifiedRefField.set(manager, realSession)
            knownOpenField.setBoolean(manager, true)

            // 1. hasLiveVerifiedSession() from Dispatchers.Default must not crash on isOpen
            val liveCheck = runOnDefaultAndPumpMain {
                manager.hasLiveVerifiedSession()
            }
            assertTrue(liveCheck)

            // 2. navigateAndExtractPage() from Dispatchers.Default must hop to Main for isOpen()
            //    and return a clean 403 challenge response because the unopened session reports isOpen == false.
            val navResp = runOnDefaultAndPumpMain {
                manager.navigateAndExtractPage("https://miruro.cx/search?q=Naruto")
            }
            assertEquals(403, navResp.httpCode)
            assertEquals("challenge", navResp.headerIgnoreCase("cf-mitigated"))
            assertFalse(manager.hasLiveVerifiedSession())

            // 3. verifyActiveBrowserSession() from Dispatchers.Default must also hop to Main for isOpen()
            retainedField.set(manager, realSession)
            val verifyOk = runOnDefaultAndPumpMain {
                manager.verifyActiveBrowserSession("https://miruro.cx/")
            }
            assertFalse(verifyOk)
        } finally {
            retainedField.set(manager, null)
            verifiedRefField.set(manager, null)
            knownOpenField.setBoolean(manager, false)
        }
    }

    @Test
    fun `MiruroProvider executes transport and response parsing off Android main thread`() = runBlocking {
        val mainThread = android.os.Looper.getMainLooper().thread
        var transportThread: Thread? = null
        val provider = MiruroProvider(
            baseUrl = "https://miruro.test",
            transportProvider = {
                StubMiruroTransport {
                    transportThread = Thread.currentThread()
                    MiruroHttpResponse(
                        httpCode = 200,
                        finalUrl = "https://miruro.test/search?q=Naruto",
                        contentType = "text/html; charset=utf-8",
                        headers = emptyMap(),
                        body = "<script>items:[{\"id\":\"naruto\",\"title\":\"Naruto\"}]</script>"
                    )
                }
            }
        )
        val results = provider.search("Naruto")
        assertEquals(1, results.size)
        assertNotNull(transportThread)
        assertFalse("MiruroProvider.search() must run off the main thread", transportThread === mainThread)
    }

    @Test
    fun `shouldAutoCompleteVerification detects genuine challenge exit without waiting for full DOM load`() {
        // Challenge URLs are recognized properly
        assertTrue(MiruroChallengeDetector.isChallengeUrl("https://challenges.cloudflare.com/turnstile/v0/api.js"))
        assertTrue(MiruroChallengeDetector.isChallengeUrl("https://miruro.cx/cdn-cgi/challenge-platform/h/g/orchestrate"))
        assertFalse(MiruroChallengeDetector.isChallengeUrl("https://miruro.cx/"))
        assertFalse(MiruroChallengeDetector.isChallengeUrl("https://miruro.cx/search?q=Naruto"))

        // Never auto-complete on challenge title, blank title, challenge URL, HTTP, foreign host, or failed load
        assertFalse(
            MiruroChallengeDetector.shouldAutoCompleteVerification(
                url = "https://miruro.cx/",
                title = "Just a moment...",
                isLoading = true,
                lastLoadSucceeded = true,
                sawChallengeSignal = true
            )
        )
        assertFalse(
            MiruroChallengeDetector.shouldAutoCompleteVerification(
                url = "https://miruro.cx/",
                title = "",
                isLoading = true,
                lastLoadSucceeded = true,
                sawChallengeSignal = true
            )
        )
        assertFalse(
            MiruroChallengeDetector.shouldAutoCompleteVerification(
                url = "https://miruro.cx/cdn-cgi/challenge-platform/test",
                title = "Miruro",
                isLoading = true,
                lastLoadSucceeded = true,
                sawChallengeSignal = true
            )
        )
        assertFalse(
            MiruroChallengeDetector.shouldAutoCompleteVerification(
                url = "https://evil.example.com/",
                title = "Miruro",
                isLoading = false,
                lastLoadSucceeded = true,
                sawChallengeSignal = true
            )
        )
        assertFalse(
            MiruroChallengeDetector.shouldAutoCompleteVerification(
                url = "https://miruro.cx/",
                title = "Miruro - Watch Anime",
                isLoading = false,
                lastLoadSucceeded = false,
                sawChallengeSignal = true
            )
        )

        // FAST EXIT: After challenge was genuinely seen, a real non-challenge title on HTTPS miruro.cx
        // completes immediately even while subresources are still loading!
        assertTrue(
            MiruroChallengeDetector.shouldAutoCompleteVerification(
                url = "https://miruro.cx/",
                title = "Miruro - Watch Anime Online",
                isLoading = true,
                lastLoadSucceeded = true,
                sawChallengeSignal = true
            )
        )

        // Direct load without prior challenge waits until isLoading == false
        assertFalse(
            MiruroChallengeDetector.shouldAutoCompleteVerification(
                url = "https://miruro.cx/",
                title = "Miruro - Watch Anime Online",
                isLoading = true,
                lastLoadSucceeded = true,
                sawChallengeSignal = false
            )
        )
        assertTrue(
            MiruroChallengeDetector.shouldAutoCompleteVerification(
                url = "https://miruro.cx/",
                title = "Miruro - Watch Anime Online",
                isLoading = false,
                lastLoadSucceeded = true,
                sawChallengeSignal = false
            )
        )
    }

    @Test
    fun `MiruroPosterUrlResolver resolves relative protocol-relative srcset and skips placeholders`() {
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/bx20.jpg",
            MiruroPosterUrlResolver.resolvePosterUrl("https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/bx20.jpg")
        )
        assertEquals(
            "https://cdn.example.com/poster.webp",
            MiruroPosterUrlResolver.resolvePosterUrl("//cdn.example.com/poster.webp")
        )
        assertEquals(
            "https://miruro.cx/_next/image?url=https%3A%2F%2Fcdn.example%2Fp.jpg&w=384",
            MiruroPosterUrlResolver.resolvePosterUrl("/_next/image?url=https%3A%2F%2Fcdn.example%2Fp.jpg&amp;w=384")
        )
        assertEquals(
            "https://miruro.cx/images/poster-high.jpg",
            MiruroPosterUrlResolver.resolvePosterUrl("/images/poster-low.jpg 180w, /images/poster-high.jpg 720w")
        )
        assertEquals("", MiruroPosterUrlResolver.resolvePosterUrl("data:image/svg+xml;base64,PHN2Zz4="))
        assertEquals("", MiruroPosterUrlResolver.resolvePosterUrl("blob:https://miruro.cx/abc"))
        assertEquals("", MiruroPosterUrlResolver.resolvePosterUrl("/assets/blank.gif"))
        assertEquals("", MiruroPosterUrlResolver.resolvePosterUrl("javascript:alert(1)"))

        // Verify content.js handles lazy attributes and still keeps least privilege
        val contentJs = context.assets.open("miruro_bridge/content.js")
            .bufferedReader().use { it.readText() }
        assertTrue(contentJs.contains("currentSrc"))
        assertTrue(contentJs.contains("data-lazy-src"))
        assertTrue(contentJs.contains("data-original"))
        assertTrue(contentJs.contains("pickBestFromSrcset"))
        assertTrue(contentJs.contains("background-image"))
        assertFalse(contentJs.contains("document.cookie"))
        assertFalse(contentJs.contains("localStorage"))
        assertFalse(contentJs.contains("window.fetch("))
    }

    @Test
    fun `AnimeDescriptionSanitizer cleans HTML entities preserves paragraphs and rejects placeholders`() {
        assertTrue(AnimeDescriptionSanitizer.isPlaceholderDescription("Source: Miruro (ani-cli v5.2)"))
        assertTrue(AnimeDescriptionSanitizer.isPlaceholderDescription("Streamed via modern Miruro engine (v5.2.4)."))
        assertTrue(AnimeDescriptionSanitizer.isPlaceholderDescription("Source: HiAnime (legacy ani-cli v5.1)"))
        assertEquals("", AnimeDescriptionSanitizer.clean("Source: Miruro (ani-cli v5.2)"))

        val rawHtml = "<p>A young hero&#39;s journey.<br><br>Second paragraph with &quot;quotes&quot; &amp; <b>bold</b>!</p><script>alert(1)</script>"
        val cleaned = AnimeDescriptionSanitizer.clean(rawHtml)
        assertFalse(cleaned.contains("<p>"))
        assertFalse(cleaned.contains("<b>"))
        assertFalse(cleaned.contains("alert(1)"))
        assertTrue(cleaned.contains("hero's journey."))
        assertTrue(cleaned.contains("\"quotes\" & bold!"))
        assertTrue(cleaned.contains("\n\n"))

        val hiAnimeHtml = """<div class="film-description m-hide"><div class="text">Naruto Uzumaki&#x2019;s story begins in Konoha.</div></div>"""
        assertEquals("Naruto Uzumaki’s story begins in Konoha.", AnimeDescriptionSanitizer.extractFromHtml(hiAnimeHtml))

        val ogHtml = """<html><head><meta property="og:description" content="A long enough anime synopsis returned from page metadata."></head></html>"""
        assertEquals(
            "A long enough anime synopsis returned from page metadata.",
            AnimeDescriptionSanitizer.extractFromHtml(ogHtml)
        )
    }

    @Test
    fun `MiruroProvider resolves relative posters and extracts real descriptions without fake placeholders`() = runBlocking {
        val searchHtml = """
            <script>
            items:[
              {"id":"naruto","title":"Naruto","poster":"/images/naruto.jpg","description":"<p>Follow Naruto&amp;friends.<br>Become Hokage!</p>"},
              {"id":"no-desc","title":"No Desc Show","cover":"//cdn.example/no-desc.png"}
            ]
            </script>
        """.trimIndent()
        val provider = MiruroProvider(
            baseUrl = "https://miruro.cx",
            transportProvider = {
                StubMiruroTransport {
                    MiruroHttpResponse(200, "https://miruro.cx/search?q=Naruto", "text/html", emptyMap(), searchHtml)
                }
            }
        )
        val results = provider.search("Naruto")
        assertEquals(2, results.size)
        assertEquals("https://miruro.cx/images/naruto.jpg", results[0].coverUrl)
        assertEquals("Follow Naruto&friends.\nBecome Hokage!", results[0].description)
        assertEquals("https://cdn.example/no-desc.png", results[1].coverUrl)
        assertEquals("", results[1].description)

        val watchHtml = """
            <html><head><meta property="og:image" content="//cdn.example/watch-poster.jpg"></head>
            <body><script>var d={"synopsis":"<p>Real synopsis from watch page.</p>","year":2024};</script></body></html>
        """.trimIndent()
        val details = provider.parseSubjectDetailsFromHtml(watchHtml, "20:naruto:20", episodesCount = 12)
        assertEquals("Real synopsis from watch page.", details.description)
        assertEquals("https://cdn.example/watch-poster.jpg", details.coverUrl)
        assertEquals("2024", details.year)
        assertEquals(12, details.episodesCount)
    }

    private fun <T> runOnDefaultAndPumpMain(block: suspend () -> T): T {
        val deferred = kotlinx.coroutines.CompletableDeferred<T>()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            try {
                deferred.complete(block())
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            }
        }
        val deadline = System.currentTimeMillis() + 5_000L
        while (!deferred.isCompleted && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        if (!deferred.isCompleted) {
            job.cancel()
            throw AssertionError("Timed out awaiting Dispatchers.Default operation")
        }
        return runBlocking { deferred.await() }
    }

    private suspend fun catchMiruroError(block: suspend () -> Unit): MiruroSearchException {
        return try {
            block()
            throw AssertionError("Expected MiruroSearchException but call succeeded")
        } catch (e: MiruroSearchException) {
            e
        }
    }
}
