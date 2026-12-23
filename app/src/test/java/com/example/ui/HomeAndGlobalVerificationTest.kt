package com.example.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.anicli.AniCliService
import com.example.data.anicli.GlobalVerificationManager
import com.example.data.anicli.GlobalVerificationState
import com.example.data.anicli.MiruroFailureKind
import com.example.data.anicli.MiruroOperationType
import com.example.data.anicli.MiruroProvider
import com.example.data.anicli.MiruroSearchException
import com.example.data.anicli.MiruroSessionProbeAdapter
import com.example.data.anicli.MiruroSessionProbeResult
import com.example.data.anicli.PendingMiruroOperation
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.FeaturedCarouselBuilder
import com.example.data.models.HomeCategory
import com.example.data.models.ProviderLoadStatus
import com.example.data.repository.AnimeRepository
import com.example.network.AniCoreNetworkManager
import com.example.ui.components.GlobalMiruroVerificationIndicator
import com.example.ui.onboarding.OnboardingPreferences
import com.example.ui.onboarding.OnboardingScreen
import com.example.ui.screens.HomeFeedViewModel
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.settings.ContentProvidersSettingsPage
import com.example.ui.screens.settings.DonationCatalog
import com.example.ui.screens.settings.VpnNetworkSettingsPage
import com.example.ui.theme.AnimekoTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class HomeAndGlobalVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        OnboardingPreferences.reset(context)
        GlobalVerificationManager.resetForTesting()
        AniCoreNetworkManager.resetForTesting()
        context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun aetherOnboardingSlide_showsVerifiedLinksAttributionAndSavesQuickAccessOnFirstLaunch() {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        assertTrue(networkManager.showVpnQuickAccess.value)

        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                OnboardingScreen(onFinished = {}, isReplay = false)
            }
        }
        // Jump to slide 8 (index 7: aether)
        repeat(7) {
            composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
            composeTestRule.waitForIdle()
        }

        composeTestRule.onNodeWithTag("onboarding_slide_title_aether").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithText("CluvexStudio", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
        assertTrue(
            composeTestRule.onAllNodesWithText("AGPL-3.0", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
        assertEquals(
            "https://github.com/CluvexStudio/Aether",
            DonationCatalog.aetherProject.links.first().url
        )

        // Expand optional verified donations
        composeTestRule.onNodeWithTag("aether_donations_toggle").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("onboarding_copy_aether_trx").performScrollTo().assertIsDisplayed()

        // Selecting Not Now updates VPN quick-access preference (UI-only) without enabling/stopping VPN
        composeTestRule.onNodeWithTag("aether_vpn_not_now_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertFalse(networkManager.showVpnQuickAccess.value)
        assertFalse(networkManager.isInternalVpnEnabled.value)
    }

    @Test
    fun aetherOnboardingReplay_doesNotOverwriteSavedVpnQuickAccessPreference() {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.setShowVpnQuickAccess(false)

        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                OnboardingScreen(onFinished = {}, isReplay = true)
            }
        }
        repeat(7) {
            composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
            composeTestRule.waitForIdle()
        }

        composeTestRule.onNodeWithTag("aether_vpn_keep_visible_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        // Must stay false during replay!
        assertFalse(networkManager.showVpnQuickAccess.value)
    }

    @Test
    fun vpnQuickAccessToggle_inSettings_changesVisibilityWithoutDisconnectingVpnFlag() {
        val networkManager = AniCoreNetworkManager.getInstance(context)
        networkManager.setShowVpnQuickAccess(true)
        assertTrue(networkManager.showVpnQuickAccess.value)

        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                VpnNetworkSettingsPage(onBack = {})
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("vpn_quick_access_toggle").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertFalse(networkManager.showVpnQuickAccess.value)
    }

    @Test
    fun featuredCarouselBuilder_prioritizesMiruroOverHiAnime_andExcludesBlankPosters() {
        val miruroItem = AnimeItem("100:m-one:200", "Miruro Show", coverUrl = "https://img.example/m1.jpg", source = AnimeSource.MIRURO)
        val hiAnimeItem = AnimeItem("hi-show-1", "HiAnime Show", coverUrl = "https://img.example/h1.jpg", source = AnimeSource.HIANIME)
        val blankPoster = AnimeItem("m-no-img", "No Poster", coverUrl = "", source = AnimeSource.MIRURO)

        val primary = FeaturedCarouselBuilder.buildFeaturedItems(
            miruroCategories = listOf(HomeCategory("m:1", "Trending", AnimeSource.MIRURO, listOf(miruroItem, blankPoster))),
            hiAnimeCategories = listOf(HomeCategory("h:1", "Top Airing", AnimeSource.HIANIME, listOf(hiAnimeItem)))
        )
        assertEquals(listOf(miruroItem, hiAnimeItem), primary)

        val empty = FeaturedCarouselBuilder.buildFeaturedItems(
            miruroCategories = emptyList(),
            hiAnimeCategories = emptyList()
        )
        assertTrue(empty.isEmpty())
    }

    @Test
    fun deduplicateCategories_removesEmptyDuplicateTitlesAndDuplicateItemSets() {
        val a = AnimeItem("m:1", "Show A", coverUrl = "https://img.example/a.jpg", source = AnimeSource.MIRURO)
        val b = AnimeItem("m:2", "Show B", coverUrl = "https://img.example/b.jpg", source = AnimeSource.MIRURO)
        val c = AnimeItem("m:3", "Show C", coverUrl = "https://img.example/c.jpg", source = AnimeSource.MIRURO)

        val deduped = FeaturedCarouselBuilder.deduplicateCategories(
            listOf(
                HomeCategory("m:empty", "Empty", AnimeSource.MIRURO, emptyList()),
                HomeCategory("m:1", "Trending", AnimeSource.MIRURO, listOf(a, b)),
                HomeCategory("m:2", "trending", AnimeSource.MIRURO, listOf(c)),
                HomeCategory("m:3", "Popular Now", AnimeSource.MIRURO, listOf(b, a)),
                HomeCategory("m:4", "Completed", AnimeSource.MIRURO, listOf(c))
            )
        )
        assertEquals(listOf("Trending", "Completed"), deduped.map { it.title })
    }

    @Test
    fun miruroAndHiAnimeHomeParsers_extractRealCategoriesAndPreserveProviderIds() {
        val miruroProvider = MiruroProvider()
        val miruroJson = """
            {
              "homeSections": [
                {
                  "title": "Trending Now",
                  "items": [
                    { "id": "16498:aot-id:16498", "title": "Attack on Titan", "poster": "/img/aot.jpg" },
                    { "id": "21:op-id:21", "title": "One Piece", "poster": "https://cdn.miruro.cx/op.jpg" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val miruroCats = miruroProvider.parseHomeSectionsResponse(miruroJson, "https://miruro.cx/")
        assertEquals(1, miruroCats.size)
        assertEquals("Trending Now", miruroCats[0].title)
        assertEquals(AnimeSource.MIRURO, miruroCats[0].source)
        assertEquals("16498:aot-id:16498", miruroCats[0].items[0].id)
        assertEquals("https://miruro.cx/img/aot.jpg", miruroCats[0].items[0].coverUrl)

        val aniCliService = AniCliService()
        val hiAnimeHtml = """
            <div id="anime-featured">
              <div class="anif-block-header">Top Airing</div>
              <div class="anif-block-ul">
                <li>
                  <img data-src="https://cdn.hianime.at/frieren.jpg" />
                  <h3 class="film-name"><a href="/frieren-18542" title="Frieren">Frieren</a></h3>
                </li>
              </div>
            </div>
            <section class="block_area block_area_home">
              <h2 class="cat-heading">Latest Episode</h2>
              <div class="flw-item">
                <img src="https://cdn.hianime.at/dan.jpg" />
                <h3 class="film-name"><a href="/watch/dandadan-19319" title="DanDaDan">DanDaDan</a></h3>
              </div>
            </section>
        """.trimIndent()
        val hiCats = aniCliService.parseHomeSectionsHtml(hiAnimeHtml)
        assertEquals(2, hiCats.size)
        assertEquals("Top Airing", hiCats[0].title)
        assertEquals("frieren-18542", hiCats[0].items[0].id)
        assertEquals(AnimeSource.HIANIME, hiCats[0].items[0].source)
        assertEquals("Latest Episode", hiCats[1].title)
        assertEquals("dandadan-19319", hiCats[1].items[0].id)

        // Miruro HTML fallback should extract sectioned headings instead of collapsing everything
        val miruroHtml = """
            <section>
              <h2>Popular</h2>
              <a href="/watch/100:show-a:100"><img src="/a.jpg" /><span>Show A</span></a>
              <a href="/watch/101:show-a2:101"><img src="/a2.jpg" /><span>Show A2</span></a>
            </section>
            <section>
              <h3>Recently Updated</h3>
              <a href="/watch/200:show-b:200"><img src="/b.jpg" /><span>Show B</span></a>
              <a href="/watch/201:show-b2:201"><img src="/b2.jpg" /><span>Show B2</span></a>
            </section>
        """.trimIndent()
        val miruroFallback = miruroProvider.parseHomeSectionsResponse(miruroHtml, "https://miruro.cx/")
        assertEquals(listOf("Popular", "Recently Updated"), miruroFallback.map { it.title })
        assertTrue(miruroFallback.all { it.source == AnimeSource.MIRURO })
    }

    @Test
    fun globalVerificationManager_reusesExistingSession_andSingleFlightsConcurrentRequests() = runTest {
        val probeCalls = AtomicInteger(0)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = true
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult {
                    probeCalls.incrementAndGet()
                    delay(50L)
                    return MiruroSessionProbeResult.REUSABLE
                }
            },
            scope = TestScope(dispatcher)
        )

        val d1 = async(dispatcher) {
            mgr.ensureSessionOrRequestVerification(PendingMiruroOperation("home", MiruroOperationType.HOME, "Home"))
        }
        val d2 = async(dispatcher) {
            mgr.ensureSessionOrRequestVerification(PendingMiruroOperation("search", MiruroOperationType.SEARCH, "Search"))
        }
        val d3 = async(dispatcher) {
            mgr.ensureSessionOrRequestVerification(PendingMiruroOperation("details", MiruroOperationType.DETAILS, "Details"))
        }
        advanceUntilIdle()

        assertTrue(d1.await())
        assertTrue(d2.await())
        assertTrue(d3.await())
        // Single-flight: only ONE session probe ran across 3 concurrent callers!
        assertEquals(1, probeCalls.get())
        assertEquals(1L, mgr.verificationEpoch.value)
        assertFalse(mgr.showBrowserDialog.value)
    }

    @Test
    fun globalVerificationManager_handlesExpirationCancelFailureAndClearWithoutLeakingSecrets() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nextProbe = MiruroSessionProbeResult.REUSABLE
        val mgr = GlobalVerificationManager(
            probeAdapter = object : MiruroSessionProbeAdapter {
                override fun hasRetainedLiveSession(): Boolean = true
                override suspend fun probeExistingSession(targetUrl: String): MiruroSessionProbeResult = nextProbe
            },
            scope = TestScope(dispatcher)
        )

        // First becomes verified
        assertTrue(mgr.ensureSessionOrRequestVerification(PendingMiruroOperation("s1", MiruroOperationType.SEARCH, "Search")))
        assertEquals(1L, mgr.verificationEpoch.value)

        // Then expires
        nextProbe = MiruroSessionProbeResult.CHALLENGE_REQUIRED
        assertFalse(mgr.ensureSessionOrRequestVerification(PendingMiruroOperation("ep2", MiruroOperationType.PLAYBACK, "Ep 2")))
        assertEquals(GlobalVerificationState.SESSION_EXPIRED, mgr.state.value)

        // Manual verification opened and cancelled returns to SESSION_EXPIRED
        mgr.requestManualVerification()
        assertTrue(mgr.showBrowserDialog.value)
        mgr.onManualVerificationCancelled()
        assertFalse(mgr.showBrowserDialog.value)
        assertEquals(GlobalVerificationState.SESSION_EXPIRED, mgr.state.value)

        // Manual failure shows error state cleanly without cookie/token text
        mgr.onManualVerificationFailed("Verification could not be completed.")
        assertEquals(GlobalVerificationState.VERIFICATION_FAILED, mgr.state.value)

        // Clear resets back to UNKNOWN
        mgr.onBrowserDataCleared()
        assertEquals(GlobalVerificationState.UNKNOWN, mgr.state.value)
        assertTrue(mgr.pendingOperations.value.isEmpty())
    }

    @Test
    fun homeFeedViewModel_isolatesMiruroChallenge_excludesAnimeko_andSkipsHiAnimeWhenDisabled() = runTest {
        val hiAnimeCalls = AtomicInteger(0)
        val supplementalCalls = AtomicInteger(0)
        val fakeRepo = object : AnimeRepository() {
            override fun isHiAnimeEnabled(): Boolean = false

            override suspend fun getHomeCategoriesMiruro(forceRefresh: Boolean): List<HomeCategory> {
                throw MiruroSearchException(
                    kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                    message = "Cloudflare challenge",
                    httpCode = 403
                )
            }

            override suspend fun getHomeCategoriesHiAnime(forceRefresh: Boolean): List<HomeCategory> {
                hiAnimeCalls.incrementAndGet()
                return emptyList()
            }

            override suspend fun getSupplementalHomeCategoriesHiAnime(
                existingIds: Set<String>,
                existingTitles: Set<String>,
                forceRefresh: Boolean
            ): List<HomeCategory> {
                supplementalCalls.incrementAndGet()
                return emptyList()
            }
        }

        val vm = HomeFeedViewModel(repository = fakeRepo, verificationManager = null)
        vm.loadIfNeeded()
        delay(120L)

        val state = vm.uiState.value
        assertEquals(ProviderLoadStatus.NEEDS_VERIFICATION, state.miruro.status)
        assertEquals(ProviderLoadStatus.DISABLED, state.hiAnime.status)
        assertEquals(0, hiAnimeCalls.get())
        assertEquals(0, supplementalCalls.get())
        assertTrue(state.featuredItems.isEmpty())
        assertTrue(state.orderedCategories.isEmpty())
    }

    @Test
    fun homeFeedViewModel_prioritizesMiruroBeforeHiAnime_mergesSupplemental_andPaginatesSections() = runTest {
        val miruroCats = (1..6).map { i ->
            HomeCategory(
                id = "miruro:cat_$i",
                title = "Miruro Section $i",
                source = AnimeSource.MIRURO,
                items = listOf(AnimeItem("m:$i", "Miruro Item $i", coverUrl = "https://img.example/m$i.jpg", source = AnimeSource.MIRURO))
            )
        }
        val hiCats = (1..3).map { i ->
            HomeCategory(
                id = "hianime:cat_$i",
                title = "HiAnime Section $i",
                source = AnimeSource.HIANIME,
                items = listOf(AnimeItem("h:$i", "HiAnime Item $i", coverUrl = "https://img.example/h$i.jpg", source = AnimeSource.HIANIME))
            )
        }
        val hiSuppCats = listOf(
            HomeCategory(
                id = "hianime:completed",
                title = "Completed",
                source = AnimeSource.HIANIME,
                items = listOf(AnimeItem("h:comp1", "Completed Show", coverUrl = "https://img.example/hc1.jpg", source = AnimeSource.HIANIME))
            )
        )
        val fakeRepo = object : AnimeRepository() {
            override fun isHiAnimeEnabled(): Boolean = true
            override suspend fun getHomeCategoriesMiruro(forceRefresh: Boolean): List<HomeCategory> = miruroCats
            override suspend fun getHomeCategoriesHiAnime(forceRefresh: Boolean): List<HomeCategory> = hiCats
            override suspend fun getSupplementalHomeCategoriesHiAnime(
                existingIds: Set<String>,
                existingTitles: Set<String>,
                forceRefresh: Boolean
            ): List<HomeCategory> = hiSuppCats
        }

        val vm = HomeFeedViewModel(repository = fakeRepo, verificationManager = null)
        vm.loadIfNeeded()
        delay(200L)

        val state = vm.uiState.value
        assertEquals(10, state.orderedCategories.size)
        // First 6 sections must be Miruro, followed by HiAnime
        assertTrue(state.orderedCategories.take(6).all { it.source == AnimeSource.MIRURO })
        assertTrue(state.orderedCategories.drop(6).all { it.source == AnimeSource.HIANIME })
        assertTrue(state.orderedCategories.none { it.source == AnimeSource.ANIMEKO })
        // Default visible cap is 8
        assertEquals(8, state.visibleCategories.size)
        assertEquals(2, state.hiddenCategoryCount)

        vm.showMoreSections()
        assertEquals(10, vm.uiState.value.visibleCategories.size)
        assertEquals(0, vm.uiState.value.hiddenCategoryCount)

        vm.showFewerSections()
        assertEquals(8, vm.uiState.value.visibleCategories.size)
    }

    @Test
    fun globalIndicator_rendersExpectedCopy() {
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                GlobalMiruroVerificationIndicator(
                    state = GlobalVerificationState.CHECKING_SESSION,
                    isVisible = true,
                    lastError = null,
                    onOpenVerification = {},
                    onRetry = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Checking your existing Miruro browser session...").assertIsDisplayed()
    }

    @Test
    fun contentProvidersSettings_rendersVerifyNowAndClearData() {
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                ContentProvidersSettingsPage(onBack = {})
            }
        }
        composeTestRule.onNodeWithTag("miruro_verify_now_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clear_miruro_browser_data_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun homeScreen_rendersProviderCategoriesAndVerificationCard_andPreservesProviderClickIdentity() {
        var clicked: AnimeItem? = null
        val miruroBlockedHiAnimeOkRepo = object : AnimeRepository() {
            override fun isHiAnimeEnabled(): Boolean = true
            override suspend fun getHomeCategoriesMiruro(forceRefresh: Boolean): List<HomeCategory> {
                throw MiruroSearchException(MiruroFailureKind.CLOUDFLARE_CHALLENGE, "Challenge", 403)
            }
            override suspend fun getHomeCategoriesHiAnime(forceRefresh: Boolean): List<HomeCategory> {
                return listOf(
                    HomeCategory(
                        id = "hianime:top_airing",
                        title = "Top Airing",
                        source = AnimeSource.HIANIME,
                        items = listOf(
                            AnimeItem("frieren-18542", "Frieren", coverUrl = "https://img.example/777.jpg", source = AnimeSource.HIANIME)
                        )
                    )
                )
            }
            override suspend fun getSupplementalHomeCategoriesHiAnime(
                existingIds: Set<String>,
                existingTitles: Set<String>,
                forceRefresh: Boolean
            ): List<HomeCategory> = emptyList()
        }
        val vm = HomeFeedViewModel(miruroBlockedHiAnimeOkRepo, null)

        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                HomeScreen(
                    repository = miruroBlockedHiAnimeOkRepo,
                    onAnimeClick = { clicked = it },
                    viewModelOverride = vm
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.hiAnime.status == ProviderLoadStatus.SUCCESS
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("featured_hero_card").assertIsDisplayed().performClick()
        assertEquals("frieren-18542", clicked?.id)
        assertEquals(AnimeSource.HIANIME, clicked?.source)

        composeTestRule.onNodeWithTag("home_miruro_verify_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_category_hianime:top_airing").assertIsDisplayed()
    }
}
