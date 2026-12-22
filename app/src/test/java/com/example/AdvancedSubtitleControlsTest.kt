package com.example

import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.subtitles.AdvancedSubtitleControlsSection
import com.example.ui.components.subtitles.SubtitleAppearanceSettings
import com.example.ui.components.subtitles.SubtitleFontFamilyOption
import com.example.ui.components.subtitles.SubtitleFontWeight
import com.example.ui.components.subtitles.SubtitlePreset
import com.example.ui.components.subtitles.SubtitleTextColorPreset
import com.example.ui.screens.settings.PlayerSettingsPage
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
class AdvancedSubtitleControlsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun testSubtitleAppearanceSettings_defaultsAndCaptionStyle() {
        val settings = SubtitleAppearanceSettings()
        assertEquals(18f, settings.fontSizeSp)
        assertEquals(SubtitleFontWeight.BOLD, settings.fontWeight)
        assertEquals(SubtitleTextColorPreset.WHITE, settings.textColor)
        assertEquals(0f, settings.backgroundOpacity)
        assertTrue(settings.outlineEnabled)
        assertTrue(settings.shadowEnabled)
        assertEquals(0.20f, settings.verticalPositionFraction)

        val captionStyle = settings.toCaptionStyleCompat()
        assertEquals(android.graphics.Color.WHITE, captionStyle.foregroundColor)
        assertEquals(androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE, captionStyle.edgeType)
    }

    @Test
    fun testSubtitleAppearanceSettings_persistence() {
        val prefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        val original = SubtitleAppearanceSettings(
            fontSizeSp = 24f,
            fontWeight = SubtitleFontWeight.NORMAL,
            textColor = SubtitleTextColorPreset.YELLOW,
            backgroundOpacity = 0.5f,
            outlineEnabled = false,
            shadowEnabled = true,
            fontFamily = SubtitleFontFamilyOption.MONOSPACE,
            verticalPositionFraction = 0.35f
        )
        original.saveToPreferences(prefs)

        val restored = SubtitleAppearanceSettings.loadFromPreferences(prefs)
        assertEquals(24f, restored.fontSizeSp)
        assertEquals(SubtitleFontWeight.NORMAL, restored.fontWeight)
        assertEquals(SubtitleTextColorPreset.YELLOW, restored.textColor)
        assertEquals(0.5f, restored.backgroundOpacity, 0.01f)
        assertFalse(restored.outlineEnabled)
        assertTrue(restored.shadowEnabled)
        assertEquals(SubtitleFontFamilyOption.MONOSPACE, restored.fontFamily)
        assertEquals(0.35f, restored.verticalPositionFraction, 0.01f)
    }

    @Test
    fun testSubtitlePresets_application() {
        val base = SubtitleAppearanceSettings(verticalPositionFraction = 0.30f)

        val highContrast = base.applyPreset(SubtitlePreset.HIGH_CONTRAST)
        assertEquals(20f, highContrast.fontSizeSp)
        assertEquals(SubtitleTextColorPreset.YELLOW, highContrast.textColor)
        assertEquals(0.85f, highContrast.backgroundOpacity, 0.01f)
        assertTrue(highContrast.outlineEnabled)
        assertEquals(0.30f, highContrast.verticalPositionFraction) // preserved position

        val minimal = base.applyPreset(SubtitlePreset.MINIMAL)
        assertEquals(16f, minimal.fontSizeSp)
        assertEquals(SubtitleFontWeight.NORMAL, minimal.fontWeight)
        assertEquals(0f, minimal.backgroundOpacity)
        assertEquals(0.30f, minimal.verticalPositionFraction)

        val largeText = base.applyPreset(SubtitlePreset.LARGE_TEXT)
        assertEquals(26f, largeText.fontSizeSp)
        assertEquals(0.30f, largeText.verticalPositionFraction)
    }

    @Test
    fun testAdvancedSubtitleControlsSection_UI_sync_and_presets() {
        var currentSettings by mutableStateOf(SubtitleAppearanceSettings())
        var currentDelay by mutableStateOf(0L)

        composeTestRule.setContent {
            AnimekoTheme {
                androidx.compose.foundation.layout.Column(
                    modifier = androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())
                ) {
                    AdvancedSubtitleControlsSection(
                        settings = currentSettings,
                        onSettingsChanged = { currentSettings = it },
                        subtitleDelayMs = currentDelay,
                        onDelayChanged = { currentDelay = it },
                        showPreview = true
                    )
                }
            }
        }

        // Verify Preview and Cards exist
        composeTestRule.onNodeWithTag("subtitle_preview_box").assertIsDisplayed()
        composeTestRule.onNodeWithTag("subtitle_sync_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("subtitle_presets_card").assertIsDisplayed()

        // 1. Test Subtitle Delay steps: +100ms, +500ms, -100ms, Reset
        composeTestRule.onNodeWithTag("subtitle_delay_add_100").performClick()
        assertEquals(100L, currentDelay)
        composeTestRule.onNodeWithTag("subtitle_delay_value_text").assertTextContains("+100 ms")

        composeTestRule.onNodeWithTag("subtitle_delay_add_500").performClick()
        assertEquals(600L, currentDelay)
        composeTestRule.onNodeWithTag("subtitle_delay_value_text").assertTextContains("+600 ms")

        composeTestRule.onNodeWithTag("subtitle_delay_sub_100").performClick()
        assertEquals(500L, currentDelay)

        // Reset Delay
        composeTestRule.onNodeWithTag("subtitle_delay_reset_button").performClick()
        assertEquals(0L, currentDelay)
        composeTestRule.onNodeWithTag("subtitle_delay_value_text").assertTextContains("0 ms")

        // 2. Test Applying Preset: High Contrast
        composeTestRule.onNodeWithTag("subtitle_preset_high_contrast").performClick()
        assertEquals(SubtitleTextColorPreset.YELLOW, currentSettings.textColor)
        assertEquals(20f, currentSettings.fontSizeSp)

        // 3. Customize after preset: change color to Cyan
        composeTestRule.onNodeWithTag("subtitle_color_cyan").performScrollTo().performClick()
        assertEquals(SubtitleTextColorPreset.CYAN, currentSettings.textColor)

        // Change weight to Normal
        composeTestRule.onNodeWithTag("subtitle_weight_normal").performScrollTo().performClick()
        assertEquals(SubtitleFontWeight.NORMAL, currentSettings.fontWeight)
    }

    @Test
    fun testPlayerSettingsPage_displaysAdvancedSubtitleControls() {
        val prefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)

        composeTestRule.setContent {
            AnimekoTheme {
                PlayerSettingsPage(onBack = {})
            }
        }

        // Verify title & controls are displayed in PlayerSettingsPage
        composeTestRule.onNodeWithText("Advanced Subtitle Controls").assertIsDisplayed()
        composeTestRule.onNodeWithTag("subtitle_preview_box").assertIsDisplayed()
        composeTestRule.onNodeWithTag("subtitle_presets_card").assertIsDisplayed()

        // Apply a preset and verify persistence in SharedPreferences
        composeTestRule.onNodeWithTag("subtitle_preset_large_text").performClick()
        val loaded = SubtitleAppearanceSettings.loadFromPreferences(prefs)
        assertEquals(26f, loaded.fontSizeSp)
        assertEquals(0.35f, loaded.backgroundOpacity, 0.01f)
    }
}
