package com.example.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.SavedStateHandle
import com.example.core.CoreVersionInfo
import com.example.data.anicli.AnimeProviderManager
import com.example.data.anicli.GlobalVerificationState
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.HomeCategory
import com.example.data.repository.AnimeRepository
import com.example.network.AetherNativeBridge
import com.example.ui.components.AnimekoNavigationBar
import com.example.ui.components.AnimekoNavigationRail
import com.example.ui.components.AnimekoTopAppBar
import com.example.ui.components.FloatingOverlayLayout
import com.example.ui.components.FloatingStatusOverlayStack
import com.example.ui.components.FloatingVpnIndicator
import com.example.ui.components.GlobalMiruroVerificationIndicator
import com.example.ui.components.NavTab
import com.example.ui.onboarding.OnboardingPreferences
import com.example.ui.onboarding.OnboardingScreen
import com.example.ui.screens.HomeFeedViewModel
import com.example.ui.screens.SearchTab
import com.example.ui.screens.SearchViewModel
import com.example.ui.theme.AnimekoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class UniversalPopupAndHiAnimeOnboardingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        OnboardingPreferences.reset(context)
        context.getSharedPreferences(AnimeProviderManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        AnimeProviderManager.resetForTesting()
    }

    @Test
    fun aetherNativeBridge_readsRealElfAbis_andSelectsMatchingAbiWithoutHardcodingArm64() {
        assertTrue(CoreVersionInfo.SUPPORTED_ABIS.contains("arm64-v8a"))
        assertTrue(CoreVersionInfo.SUPPORTED_ABIS.contains("armeabi-v7a"))
        assertTrue(CoreVersionInfo.SUPPORTED_ABIS.contains("x86_64"))

        val baseDir = listOf(File("src/main/jniLibs"), File("app/src/main/jniLibs")).firstOrNull { it.isDirectory }
        assertTrue("Expected jniLibs directory to exist", baseDir != null)

        val expectedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        for (abi in expectedAbis) {
            val aether = File(baseDir, "$abi/libaether.so")
            val psiphon = File(baseDir, "$abi/libpsiphon.so")
            assertEquals("Unexpected ELF ABI for $aether", abi, AetherNativeBridge.readElfAbi(aether))
            assertEquals("Unexpected ELF ABI for $psiphon", abi, AetherNativeBridge.readElfAbi(psiphon))
        }

        // Verify selection respects device ABI order and never hardcodes arm64-v8a
        val dirs = expectedAbis.map { File(baseDir, it) }
        val armv7Pick = AetherNativeBridge.selectBinaryFromDirectories(dirs, "libaether.so", listOf("armeabi-v7a"))
        assertEquals("armeabi-v7a", armv7Pick?.let { AetherNativeBridge.readElfAbi(it) })

        val x8664Pick = AetherNativeBridge.selectBinaryFromDirectories(dirs, "libaether.so", listOf("x86_64"))
        assertEquals("x86_64", x8664Pick?.let { AetherNativeBridge.readElfAbi(it) })

        val arm64Pick = AetherNativeBridge.selectBinaryFromDirectories(dirs, "libaether.so", listOf("arm64-v8a"))
        assertEquals("arm64-v8a", arm64Pick?.let { AetherNativeBridge.readElfAbi(it) })

        // Verify invalid/non-ELF bytes return null
        val tempBad = File.createTempFile("bad_elf_", ".so")
        try {
            tempBad.writeBytes(byteArrayOf(0x01, 0x02, 0x03))
            assertNull(AetherNativeBridge.readElfAbi(tempBad))
        } finally {
            tempBad.delete()
        }
    }

    @Test
    fun floatingOverlayStack_positionsMiruroVerificationAboveVpnAtBottomRight() {
        var manualClicks = 0
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                Box(modifier = Modifier.fillMaxSize()) {
                    FloatingStatusOverlayStack(
                        bottomMargin = FloatingOverlayLayout.BottomMarginWithBar,
                        modifier = Modifier.align(Alignment.BottomEnd)
                    ) {
                        GlobalMiruroVerificationIndicator(
                            state = GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED,
                            isVisible = true,
                            lastError = null,
                            onOpenVerification = { manualClicks++ },
                            onRetry = {}
                        )
                        FloatingVpnIndicator(onOpenVpnSettings = {})
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        val verificationNode = composeTestRule.onNodeWithTag("global_miruro_verification_indicator")
        val vpnNode = composeTestRule.onNodeWithTag("floating_vpn_indicator")
        verificationNode.assertIsDisplayed()
        vpnNode.assertIsDisplayed()

        val verificationBounds = verificationNode.getUnclippedBoundsInRoot()
        val vpnBounds = vpnNode.getUnclippedBoundsInRoot()

        // Miruro verification popup sits strictly above the VPN indicator (no overlap)
        assertTrue(
            "Expected verification popup bottom (${verificationBounds.bottom}) to be <= VPN top (${vpnBounds.top})",
            verificationBounds.bottom <= vpnBounds.top
        )
        // Both sit in the bottom-right half of the screen
        assertTrue("Expected verification popup in bottom half", verificationBounds.top.value > 445f)
        assertTrue("Expected verification popup right-aligned", verificationBounds.right.value >= 380f)
        assertTrue("Expected VPN popup right-aligned", vpnBounds.right.value >= 380f)

        // Manual click action still works cleanly
        verificationNode.performClick()
        assertEquals(1, manualClicks)
    }

    @Test
    fun floatingOverlayStack_rendersVerificationCleanlyWhenVpnHidden_andSupportsRetry() {
        var retries = 0
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                Box(modifier = Modifier.fillMaxSize()) {
                    FloatingStatusOverlayStack(
                        bottomMargin = FloatingOverlayLayout.BottomMarginNoBar,
                        modifier = Modifier.align(Alignment.BottomEnd)
                    ) {
                        GlobalMiruroVerificationIndicator(
                            state = GlobalVerificationState.VERIFICATION_FAILED,
                            isVisible = true,
                            lastError = "Challenge expired",
                            onOpenVerification = {},
                            onRetry = { retries++ }
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        val verificationNode = composeTestRule.onNodeWithTag("global_miruro_verification_indicator")
        verificationNode.assertIsDisplayed()
        val bounds = verificationNode.getUnclippedBoundsInRoot()
        assertTrue("Expected popup in bottom-right region when VPN hidden", bounds.bottom.value > 700f)

        composeTestRule.onNodeWithTag("global_verification_retry_button").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun floatingOverlayStack_staysBottomRightAlignedAboveVpnAcrossTabsAndZOrder() {
        var currentTab by mutableStateOf(NavTab.HOME)
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useRail = maxWidth >= 600.dp && currentTab != NavTab.SETTINGS
                    val showBottomBar = !useRail && currentTab != NavTab.SETTINGS
                    val showTopBar = currentTab == NavTab.HOME || currentTab == NavTab.CALENDAR

                    Row(modifier = Modifier.fillMaxSize()) {
                        if (useRail) {
                            AnimekoNavigationRail(currentTab = currentTab, onTabSelected = { currentTab = it })
                        }
                        Scaffold(
                            modifier = Modifier.weight(1f),
                            topBar = {
                                if (showTopBar) {
                                    AnimekoTopAppBar(
                                        title = if (currentTab == NavTab.CALENDAR) "Schedule" else "Ani-Core",
                                        onSettingsClick = {}
                                    )
                                }
                            },
                            bottomBar = {
                                if (showBottomBar) {
                                    AnimekoNavigationBar(currentTab = currentTab, onTabSelected = { currentTab = it })
                                }
                            }
                        ) { paddingValues ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = if (showTopBar) paddingValues.calculateTopPadding() else 0.dp)
                            )
                        }
                    }

                    FloatingStatusOverlayStack(
                        bottomMargin = if (showBottomBar) {
                            FloatingOverlayLayout.BottomMarginWithBar
                        } else {
                            FloatingOverlayLayout.BottomMarginNoBar
                        },
                        modifier = Modifier.align(Alignment.BottomEnd)
                    ) {
                        GlobalMiruroVerificationIndicator(
                            state = GlobalVerificationState.VERIFICATION_REQUIRED,
                            isVisible = true,
                            lastError = null,
                            onOpenVerification = {},
                            onRetry = {}
                        )
                        if (currentTab != NavTab.SETTINGS) {
                            FloatingVpnIndicator(onOpenVpnSettings = {})
                        }
                    }
                }
            }
        }

        // Verify z-order constants keep verification above VPN and overlay stack above content
        assertTrue(FloatingOverlayLayout.OverlayZIndex > 0f)
        assertTrue(FloatingOverlayLayout.VerificationZIndex > 0f)

        // Check Home, Calendar, Search tabs (all show bottom bar + VPN below verification)
        for (tab in listOf(NavTab.HOME, NavTab.CALENDAR, NavTab.SEARCH)) {
            composeTestRule.runOnIdle { currentTab = tab }
            composeTestRule.waitForIdle()

            val verificationBounds = composeTestRule
                .onNodeWithTag("global_miruro_verification_indicator")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val vpnBounds = composeTestRule
                .onNodeWithTag("floating_vpn_indicator")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val navBarBounds = composeTestRule
                .onNodeWithTag("nav_tab_home")
                .getUnclippedBoundsInRoot()

            val gapDp = (vpnBounds.top - verificationBounds.bottom).value
            assertTrue("Tab $tab: expected >= 8dp gap above VPN, got ${gapDp}dp", gapDp >= 8f)
            assertTrue(
                "Tab $tab: right edges must align (${verificationBounds.right} vs ${vpnBounds.right})",
                kotlin.math.abs((verificationBounds.right - vpnBounds.right).value) <= 1f
            )
            assertTrue("Tab $tab: VPN popup must sit above bottom nav bar", vpnBounds.bottom <= navBarBounds.top)
            assertTrue("Tab $tab: verification popup must stay in bottom half", verificationBounds.top.value > 445f)
            assertTrue("Tab $tab: verification popup must stay near right edge", verificationBounds.right.value >= 390f)
        }

        // Check Settings tab (no bottom bar, VPN hidden, verification remains bottom-right)
        composeTestRule.runOnIdle { currentTab = NavTab.SETTINGS }
        composeTestRule.waitForIdle()
        val settingsBounds = composeTestRule
            .onNodeWithTag("global_miruro_verification_indicator")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Settings: expected verification popup in bottom-right", settingsBounds.bottom.value > 800f)
        assertTrue("Settings: expected right edge near screen end", settingsBounds.right.value >= 390f)
    }

    @Config(qualifiers = "w891dp-h411dp-land")
    @Test
    fun floatingOverlayStack_remainsBottomRightAboveVpnInLandscapeWithRail() {
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useRail = maxWidth >= 600.dp
                    val showBottomBar = !useRail
                    Row(modifier = Modifier.fillMaxSize()) {
                        if (useRail) {
                            AnimekoNavigationRail(currentTab = NavTab.HOME, onTabSelected = {})
                        }
                        Scaffold(modifier = Modifier.weight(1f)) { paddingValues ->
                            Box(modifier = Modifier.fillMaxSize().padding(paddingValues))
                        }
                    }
                    FloatingStatusOverlayStack(
                        bottomMargin = if (showBottomBar) {
                            FloatingOverlayLayout.BottomMarginWithBar
                        } else {
                            FloatingOverlayLayout.BottomMarginNoBar
                        },
                        modifier = Modifier.align(Alignment.BottomEnd)
                    ) {
                        GlobalMiruroVerificationIndicator(
                            state = GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED,
                            isVisible = true,
                            lastError = null,
                            onOpenVerification = {},
                            onRetry = {}
                        )
                        FloatingVpnIndicator(onOpenVpnSettings = {})
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        val verificationBounds = composeTestRule
            .onNodeWithTag("global_miruro_verification_indicator")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val vpnBounds = composeTestRule
            .onNodeWithTag("floating_vpn_indicator")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue("Landscape: verification must be above VPN", verificationBounds.bottom <= vpnBounds.top)
        assertTrue("Landscape: right edges must align", kotlin.math.abs((verificationBounds.right - vpnBounds.right).value) <= 1f)
        assertTrue("Landscape: verification must be in bottom half", verificationBounds.top.value > 205f)
        assertTrue("Landscape: right edge must sit near right edge of 891dp screen", verificationBounds.right.value >= 860f)
        assertTrue("Landscape: VPN popup must stay near bottom edge", vpnBounds.bottom.value >= 340f)
    }

    @Test
    fun hiAnimeOnboarding_showsRecommendedLabel_persistsChoices_andReplayDoesNotOverwrite() {
        val manager = AnimeProviderManager.getInstance(context)
        assertFalse(manager.isHiAnimeEnabled.value)
        assertFalse(manager.hasExplicitHiAnimeChoice())

        // 1. Fresh onboarding -> navigate to HiAnime slide (slide 3) and choose Enable
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                OnboardingScreen(onFinished = {}, isReplay = false)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("onboarding_slide_title_hianime").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithText("Recommended", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        )

        composeTestRule.onNodeWithTag("onboarding_hianime_enable_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(manager.isHiAnimeEnabled.value)
        assertTrue(manager.hasExplicitHiAnimeChoice())
        assertTrue(OnboardingPreferences.isHiAnimePromptHandled(context))

        // Choosing Keep disabled updates persistence accurately
        composeTestRule.onNodeWithTag("onboarding_hianime_disable_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        assertFalse(manager.isHiAnimeEnabled.value)
    }

    @Test
    fun hiAnimeOnboarding_replayMode_doesNotOverwriteSavedPreference() {
        val manager = AnimeProviderManager.getInstance(context)
        manager.setHiAnimeEnabled(false)
        OnboardingPreferences.markCompleted(context)

        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                OnboardingScreen(onFinished = {}, isReplay = true)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("onboarding_hianime_enable_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        // Saved setting remains disabled after replay preview tap
        assertFalse(manager.isHiAnimeEnabled.value)
    }

    @Test
    fun existingUserMigrationPrompt_triggersOnce_andRespectsExplicitSettings() {
        val manager = AnimeProviderManager.getInstance(context)

        // Fresh user sees full onboarding, not migration dialog
        assertFalse(OnboardingPreferences.shouldShowHiAnimePrompt(context, manager))

        // Returning user who completed onboarding v1 with no saved HiAnime choice sees prompt once
        OnboardingPreferences.markCompleted(context, version = 1)
        assertTrue(OnboardingPreferences.shouldShowHiAnimePrompt(context, manager))

        // Once handled (chosen or dismissed), never repeats
        OnboardingPreferences.markHiAnimePromptHandled(context)
        assertFalse(OnboardingPreferences.shouldShowHiAnimePrompt(context, manager))

        // Returning user who already explicitly saved a HiAnime choice in Settings is NOT prompted
        OnboardingPreferences.reset(context)
        OnboardingPreferences.markCompleted(context, version = 1)
        manager.setHiAnimeEnabled(true)
        assertFalse(OnboardingPreferences.shouldShowHiAnimePrompt(context, manager))
        assertTrue(manager.isHiAnimeEnabled.value)
    }

    @Test
    fun hiAnimeToggle_skipsAllHiAnimeRequestsWhenDisabled_andLoadsWithMiruroPrimaryWhenEnabled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val manager = AnimeProviderManager.createInMemory(hiAnimeEnabled = false)
            val hiAnimeHomeCalls = AtomicInteger(0)
            val hiAnimeSearchCalls = AtomicInteger(0)
            val miruroHomeCalls = AtomicInteger(0)

            val repo = object : AnimeRepository(context = null, initialProviderManager = manager) {
                override suspend fun getHomeCategoriesMiruro(forceRefresh: Boolean): List<HomeCategory> {
                    miruroHomeCalls.incrementAndGet()
                    return listOf(
                        HomeCategory(
                            id = "miruro_trending",
                            title = "Trending",
                            source = AnimeSource.MIRURO,
                            items = listOf(AnimeItem(id = "m1", title = "Miruro Show", coverUrl = "", source = AnimeSource.MIRURO))
                        )
                    )
                }

                override suspend fun getHomeCategoriesHiAnime(forceRefresh: Boolean): List<HomeCategory> {
                    hiAnimeHomeCalls.incrementAndGet()
                    return listOf(
                        HomeCategory(
                            id = "hi_trending",
                            title = "HiAnime Trending",
                            source = AnimeSource.HIANIME,
                            items = listOf(AnimeItem(id = "h1", title = "HiAnime Show", coverUrl = "", source = AnimeSource.HIANIME))
                        )
                    )
                }

                override suspend fun searchMiruro(query: String): List<AnimeItem> {
                    return listOf(AnimeItem(id = "m_s1", title = "Miruro Search Hit", coverUrl = "", source = AnimeSource.MIRURO))
                }

                override suspend fun searchHiAnime(query: String): List<AnimeItem> {
                    hiAnimeSearchCalls.incrementAndGet()
                    return listOf(AnimeItem(id = "h_s1", title = "HiAnime Search Hit", coverUrl = "", source = AnimeSource.HIANIME))
                }

                override suspend fun searchAnimeko(query: String): List<AnimeItem> = emptyList()
            }

            val homeVm = HomeFeedViewModel(repo)
            val searchVm = SearchViewModel(repo, SavedStateHandle())
            homeVm.loadIfNeeded()
            searchVm.onQueryChanged("frieren")
            searchVm.onTabSelected(SearchTab.BOTH)
            searchVm.performSearch("frieren")
            advanceUntilIdle()

            // Disabled: zero HiAnime calls on Home and Search
            assertEquals(0, hiAnimeHomeCalls.get())
            assertEquals(0, hiAnimeSearchCalls.get())
            assertTrue(miruroHomeCalls.get() > 0)
            assertFalse(searchVm.uiState.value.isHiAnimeEnabled)

            // Enable HiAnime: Home and Search now load HiAnime while Miruro stays primary
            manager.setHiAnimeEnabled(true)
            homeVm.syncHiAnimeEnabledState()
            advanceUntilIdle()
            searchVm.performSearch("frieren")
            advanceUntilIdle()

            assertTrue(hiAnimeHomeCalls.get() > 0)
            assertTrue(hiAnimeSearchCalls.get() > 0)
            assertTrue(homeVm.uiState.value.miruro.categories.isNotEmpty())
            assertTrue(homeVm.uiState.value.hiAnime.categories.isNotEmpty())
            assertEquals(AnimeSource.MIRURO, homeVm.uiState.value.orderedCategories.first().source)
            assertTrue(searchVm.uiState.value.isHiAnimeEnabled)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
