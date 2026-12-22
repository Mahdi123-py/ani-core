package com.example

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import com.example.ui.components.Media3PlayerView
import com.example.ui.components.subtitles.SubtitleAppearanceSettings
import com.example.ui.theme.AnimekoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class PlayerFullscreenRotationRegressionTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var prefsContext: Context

    @Before
    fun setUp() {
        prefsContext = composeTestRule.activity.applicationContext
        prefsContext.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun testStream() = PlaybackStream(
        url = "https://cdn.example.com/hls/ep1/master.m3u8",
        headers = mapOf("User-Agent" to "AniCoreTest"),
        subtitles = listOf(
            SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/subs/en.vtt", isDefault = true),
            SubtitleTrack(language = "fa", label = "Persian (AI)", url = "https://cdn.example.com/subs/fa.vtt")
        )
    )

    @Test
    fun `entering player activates immersive fullscreen even when LocalContext wraps configuration context`() {
        val activity = composeTestRule.activity
        var showPlayer by mutableStateOf(true)

        composeTestRule.setContent {
            val wrappedContext = AniCoreApplication.enforceEnglishLocale(activity)
            AnimekoTheme {
                CompositionLocalProvider(LocalContext provides wrappedContext) {
                    if (showPlayer) {
                        Media3PlayerView(
                            stream = testStream(),
                            title = "Frieren",
                            subtitle = "Episode 1",
                            animeId = "frieren_1",
                            episodeNumber = "1",
                            onBack = { showPlayer = false }
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        val insetsController = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        assertEquals(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            insetsController.systemBarsBehavior
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            assertEquals(
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
                activity.window.attributes.layoutInDisplayCutoutMode
            )
        }
        assertTrue((activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)

        // Exit player via back button and verify restoration
        composeTestRule.onNodeWithTag("player_back_button").performClick()
        composeTestRule.waitForIdle()

        assertFalse(showPlayer)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
        assertEquals(WindowInsetsControllerCompat.BEHAVIOR_DEFAULT, insetsController.systemBarsBehavior)
        assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Reopen player and verify immersive mode activates again
        showPlayer = true
        composeTestRule.waitForIdle()
        assertEquals(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            insetsController.systemBarsBehavior
        )
    }

    @Test
    fun `rotation button toggles portrait to landscape and back without resetting player or subtitle state`() {
        val activity = composeTestRule.activity

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = testStream(),
                    title = "Solo Leveling",
                    subtitle = "Episode 2",
                    animeId = "solo_2",
                    episodeNumber = "2",
                    onBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // Initially portrait
        assertNotEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
        composeTestRule.onNodeWithTag("player_rotation_button").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Switch to Landscape").assertIsDisplayed()

        // Open Subtitle Settings, adjust delay (+500ms) and preset, then close dialog
        composeTestRule.onNodeWithTag("player_subtitles_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("subtitle_delay_add_500").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("subtitle_preset_large_text").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("subtitle_delay_value_text").performScrollTo().assertTextContains("+500 ms")
        composeTestRule.onNodeWithText("Done").performClick()
        composeTestRule.waitForIdle()

        // Immersive mode remains active after closing Subtitle Settings dialog
        val insetsController = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        assertEquals(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            insetsController.systemBarsBehavior
        )

        // 1st rotation click -> requests sensor landscape
        composeTestRule.onNodeWithTag("player_rotation_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)

        // 2nd rapid rotation click (even before configuration callback finishes) -> requests portrait
        composeTestRule.onNodeWithTag("player_rotation_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)

        // 3rd click -> back to sensor landscape
        composeTestRule.onNodeWithTag("player_rotation_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)

        // Simulate Android dispatching the landscape Configuration change without recreating Activity
        composeTestRule.runOnUiThread {
            val landscapeConfig = Configuration(activity.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
                screenWidthDp = 891
                screenHeightDp = 411
            }
            @Suppress("DEPRECATION")
            activity.resources.updateConfiguration(landscapeConfig, activity.resources.displayMetrics)
            activity.onConfigurationChanged(landscapeConfig)
        }
        composeTestRule.waitForIdle()

        // Verify Subtitle Settings & delay remain intact after rotation
        composeTestRule.onNodeWithTag("player_subtitles_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("subtitle_delay_value_text").assertTextContains("+500 ms")
        composeTestRule.onNodeWithTag("subtitle_preview_box").assertIsDisplayed()
        val savedSettings = SubtitleAppearanceSettings.loadFromPreferences(
            prefsContext.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        )
        assertEquals(26f, savedSettings.fontSizeSp)

        // Rotate while Subtitle Settings dialog is open -> verify no crash and controls remain intact
        composeTestRule.runOnUiThread {
            val portraitConfig = Configuration(activity.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_PORTRAIT
                screenWidthDp = 411
                screenHeightDp = 891
            }
            @Suppress("DEPRECATION")
            activity.resources.updateConfiguration(portraitConfig, activity.resources.displayMetrics)
            activity.onConfigurationChanged(portraitConfig)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("subtitle_delay_value_text").assertTextContains("+500 ms")
        composeTestRule.onNodeWithText("Done").performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, composeTestRule.onAllNodesWithTag("player_rotation_button").fetchSemanticsNodes().size)
    }
}
