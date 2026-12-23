package com.example.ui.onboarding

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.core.CoreVersionInfo
import com.example.data.anicli.AnimeProviderManager
import com.example.ui.screens.settings.AboutSettingsPage
import com.example.ui.screens.settings.HelpSettingsPage
import com.example.ui.theme.AnimekoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class OnboardingAndDocsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        OnboardingPreferences.reset(context)
        context.getSharedPreferences(AnimeProviderManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        AnimeProviderManager.resetForTesting()
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun onboardingPreferences_tracksVersionedCompletion_withoutTouchingUserSettings() {
        val appPrefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        appPrefs.edit().putBoolean("player_auto_next_episode", false).putString("custom_marker", "keep_me").commit()

        assertTrue(OnboardingPreferences.shouldShowOnboarding(context))
        assertEquals(0, OnboardingPreferences.getCompletedVersion(context))

        OnboardingPreferences.markCompleted(context, version = 1)
        assertFalse(OnboardingPreferences.shouldShowOnboarding(context, currentVersion = 1))
        assertTrue(OnboardingPreferences.shouldShowOnboarding(context, currentVersion = 2))

        // Existing user preferences remain untouched
        assertFalse(appPrefs.getBoolean("player_auto_next_episode", true))
        assertEquals("keep_me", appPrefs.getString("custom_marker", null))
    }

    @Test
    fun onboardingScreen_navigatesAllSlides_persistsOnGetStarted_andOmitsUnimplementedFeatures() {
        var finished = false
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                OnboardingScreen(
                    onFinished = { finished = true },
                    isReplay = false
                )
            }
        }
        composeTestRule.waitForIdle()

        // Slide 1
        composeTestRule.onNodeWithTag("onboarding_slide_title_welcome").assertIsDisplayed()
        composeTestRule.onNodeWithText("Meet Ani-Core").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 / 9").assertIsDisplayed()
        composeTestRule.onNodeWithTag("onboarding_previous_button").assertDoesNotExist()

        // Walk through all 9 slides using Next
        val expectedTitles = listOf(
            "welcome" to "Meet Ani-Core",
            "providers" to "Discover Across Sources",
            "hianime" to "Add HiAnime",
            "player" to "Watch Your Way",
            "downloads" to "Download & Watch Offline",
            "ai_translation" to "AI Subtitle Translation",
            "library" to "Stay Organized",
            "aether" to "Powered by Aether",
            "ready" to "Ready to Explore?"
        )

        expectedTitles.forEachIndexed { index, (id, title) ->
            composeTestRule.onNodeWithTag("onboarding_slide_title_$id").assertIsDisplayed()
            composeTestRule.onNodeWithText(title).assertIsDisplayed()
            composeTestRule.onNodeWithText("${index + 1} / 9").assertIsDisplayed()

            // Verify no fabricated Intro/Outro Skip claim exists on any slide
            assertTrue(
                composeTestRule.onAllNodesWithText("Intro/Outro Skip", substring = true, ignoreCase = true)
                    .fetchSemanticsNodes().isEmpty()
            )
            assertTrue(
                composeTestRule.onAllNodesWithText("Smart Intro", substring = true, ignoreCase = true)
                    .fetchSemanticsNodes().isEmpty()
            )

            if (index < expectedTitles.lastIndex) {
                composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
                composeTestRule.waitForIdle()
            }
        }

        // Navigate back once with Previous and forward again
        composeTestRule.onNodeWithTag("onboarding_previous_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("onboarding_slide_title_aether").assertIsDisplayed()

        composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("onboarding_slide_title_ready").assertIsDisplayed()

        // Finish with Get Started
        composeTestRule.onNodeWithTag("onboarding_get_started_button").performClick()
        composeTestRule.waitForIdle()

        assertTrue(finished)
        assertFalse(OnboardingPreferences.shouldShowOnboarding(context))
        assertTrue(OnboardingPreferences.isHiAnimePromptHandled(context))
    }

    @Test
    fun onboardingScreen_skipPersistsFirstLaunch_andDarkThemeRendersCleanly() {
        var finished = false
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                OnboardingScreen(
                    onFinished = { finished = true },
                    isReplay = false
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("onboarding_skip_button").performClick()
        composeTestRule.waitForIdle()

        assertTrue(finished)
        assertFalse(OnboardingPreferences.shouldShowOnboarding(context))
    }

    @Test
    fun onboardingScreen_replayMode_doesNotMutateCompletedVersion() {
        OnboardingPreferences.reset(context)
        var closed = false
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                OnboardingScreen(
                    onFinished = { closed = true },
                    isReplay = true
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("onboarding_skip_button").performClick()
        composeTestRule.waitForIdle()

        assertTrue(closed)
        assertEquals(0, OnboardingPreferences.getCompletedVersion(context))
    }

    @Test
    fun aboutSettingsPage_showsAppTourAndAccurateCoreVersions() {
        var tourOpened = false
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = false, dynamicColor = false) {
                AboutSettingsPage(
                    onBack = {},
                    onOpenAppTour = { tourOpened = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("about_app_version_text").assertIsDisplayed()
        composeTestRule.onNodeWithText(CoreVersionInfo.appVersionSummary()).assertIsDisplayed()
        composeTestRule.onNodeWithTag("about_app_tour_button").performScrollTo().performClick()
        assertTrue(tourOpened)

        composeTestRule.onNodeWithTag("about_core_versions_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("v${CoreVersionInfo.AETHER_VERSION}").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(CoreVersionInfo.GECKOVIEW_VERSION).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Tag unavailable").performScrollTo().assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithText("go1.26.11", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
        assertTrue(
            composeTestRule.onAllNodesWithText("4.8.0-anicli", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun helpSettingsPage_supportsSearch_expandAll_accurateDocs_andReplayAppTour() {
        var tourOpened = false
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                HelpSettingsPage(
                    onBack = {},
                    onOpenAppTour = { tourOpened = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Expand all and verify requested sections exist
        composeTestRule.onNodeWithTag("help_toggle_all_button").performClick()
        composeTestRule.waitForIdle()

        listOf(
            "getting_started",
            "anime_providers",
            "browser_verification",
            "player_controls",
            "downloads",
            "ai_translation",
            "internal_vpn",
            "troubleshooting",
            "release_calendar",
            "donations_info",
            "core_versions"
        ).forEach { id ->
            composeTestRule.onNodeWithTag("help_section_$id").performScrollTo().assertIsDisplayed()
        }

        // Verify accurate details and absence of removed/unimplemented claims
        composeTestRule.onNodeWithText("Downloads/AniCore/<Anime Name>/", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithText(CoreVersionInfo.GECKOVIEW_VERSION, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
        assertTrue(
            composeTestRule.onAllNodesWithText("Intro/Outro Skip", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            composeTestRule.onAllNodesWithText("--no-fragment", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )

        // Replay App Tour button in Getting Started works
        composeTestRule.onNodeWithTag("help_replay_app_tour_button").performScrollTo().performClick()
        assertTrue(tourOpened)

        // Offline search filtering works cleanly
        composeTestRule.onNodeWithTag("help_search_input").performScrollTo().performTextInput("GeckoView")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("help_section_browser_verification").assertIsDisplayed()
        composeTestRule.onNodeWithTag("help_section_downloads").assertDoesNotExist()

        // Empty search state when nothing matches
        composeTestRule.onNodeWithTag("help_search_clear_button").performClick()
        composeTestRule.onNodeWithTag("help_search_input").performTextInput("zzzz-no-such-topic")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("help_empty_search_state").assertIsDisplayed()
    }
}
