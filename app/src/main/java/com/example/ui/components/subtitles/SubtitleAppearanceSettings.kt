package com.example.ui.components.subtitles

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.media3.ui.CaptionStyleCompat

enum class SubtitleFontWeight(val label: String, val androidTypefaceStyle: Int, val composeWeight: FontWeight) {
    NORMAL("Normal", Typeface.NORMAL, FontWeight.Normal),
    MEDIUM("Medium", Typeface.NORMAL, FontWeight.Medium),
    BOLD("Bold", Typeface.BOLD, FontWeight.Bold)
}

enum class SubtitleFontFamilyOption(val label: String, val composeFamily: FontFamily, val androidTypeface: Typeface) {
    DEFAULT("Default", FontFamily.Default, Typeface.DEFAULT),
    SANS_SERIF("Sans-Serif", FontFamily.SansSerif, Typeface.SANS_SERIF),
    SERIF("Serif", FontFamily.Serif, Typeface.SERIF),
    MONOSPACE("Monospace", FontFamily.Monospace, Typeface.MONOSPACE)
}

enum class SubtitleTextColorPreset(val label: String, val argb: Int, val composeColor: Color) {
    WHITE("White", AndroidColor.WHITE, Color.White),
    YELLOW("Yellow", AndroidColor.parseColor("#FFEB3B"), Color(0xFFFFEB3B)),
    CYAN("Cyan", AndroidColor.parseColor("#00E5FF"), Color(0xFF00E5FF)),
    GREEN("Green", AndroidColor.parseColor("#69F0AE"), Color(0xFF69F0AE))
}

enum class SubtitlePreset(val label: String, val description: String) {
    DEFAULT("Default", "Balanced, readable subtitles"),
    HIGH_CONTRAST("High Contrast", "Strong outline and high readability"),
    MINIMAL("Minimal", "Transparent background with clean text"),
    LARGE_TEXT("Large Text", "Increased subtitle size for easier viewing")
}

data class SubtitleAppearanceSettings(
    val fontSizeSp: Float = 18f,
    val fontWeight: SubtitleFontWeight = SubtitleFontWeight.BOLD,
    val textColor: SubtitleTextColorPreset = SubtitleTextColorPreset.WHITE,
    val backgroundOpacity: Float = 0f, // 0f = fully transparent, 1f = solid black
    val outlineEnabled: Boolean = true,
    val shadowEnabled: Boolean = true,
    val fontFamily: SubtitleFontFamilyOption = SubtitleFontFamilyOption.DEFAULT,
    val verticalPositionFraction: Float = 0.20f // 0f = bottom, 1f = high
) {
    fun toCaptionStyleCompat(): CaptionStyleCompat {
        val foregroundColor = textColor.argb
        val bgAlpha = (backgroundOpacity.coerceIn(0f, 1f) * 255).toInt()
        val backgroundColor = AndroidColor.argb(bgAlpha, 0, 0, 0)
        val windowColor = AndroidColor.TRANSPARENT

        val edgeType = when {
            outlineEnabled -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
            shadowEnabled -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            else -> CaptionStyleCompat.EDGE_TYPE_NONE
        }
        val edgeColor = if (outlineEnabled || shadowEnabled) AndroidColor.BLACK else AndroidColor.TRANSPARENT

        val baseTypeface = fontFamily.androidTypeface
        val styledTypeface = Typeface.create(baseTypeface, fontWeight.androidTypefaceStyle)

        return CaptionStyleCompat(
            foregroundColor,
            backgroundColor,
            windowColor,
            edgeType,
            edgeColor,
            styledTypeface
        )
    }

    fun applyPreset(preset: SubtitlePreset): SubtitleAppearanceSettings {
        return when (preset) {
            SubtitlePreset.DEFAULT -> SubtitleAppearanceSettings(
                fontSizeSp = 18f,
                fontWeight = SubtitleFontWeight.BOLD,
                textColor = SubtitleTextColorPreset.WHITE,
                backgroundOpacity = 0.25f,
                outlineEnabled = true,
                shadowEnabled = true,
                fontFamily = SubtitleFontFamilyOption.DEFAULT,
                verticalPositionFraction = verticalPositionFraction
            )
            SubtitlePreset.HIGH_CONTRAST -> SubtitleAppearanceSettings(
                fontSizeSp = 20f,
                fontWeight = SubtitleFontWeight.BOLD,
                textColor = SubtitleTextColorPreset.YELLOW,
                backgroundOpacity = 0.85f,
                outlineEnabled = true,
                shadowEnabled = true,
                fontFamily = SubtitleFontFamilyOption.DEFAULT,
                verticalPositionFraction = verticalPositionFraction
            )
            SubtitlePreset.MINIMAL -> SubtitleAppearanceSettings(
                fontSizeSp = 16f,
                fontWeight = SubtitleFontWeight.NORMAL,
                textColor = SubtitleTextColorPreset.WHITE,
                backgroundOpacity = 0f,
                outlineEnabled = true,
                shadowEnabled = false,
                fontFamily = SubtitleFontFamilyOption.SANS_SERIF,
                verticalPositionFraction = verticalPositionFraction
            )
            SubtitlePreset.LARGE_TEXT -> SubtitleAppearanceSettings(
                fontSizeSp = 26f,
                fontWeight = SubtitleFontWeight.BOLD,
                textColor = SubtitleTextColorPreset.WHITE,
                backgroundOpacity = 0.35f,
                outlineEnabled = true,
                shadowEnabled = true,
                fontFamily = SubtitleFontFamilyOption.DEFAULT,
                verticalPositionFraction = verticalPositionFraction
            )
        }
    }

    fun saveToPreferences(prefs: SharedPreferences) {
        prefs.edit()
            .putFloat(KEY_FONT_SIZE, fontSizeSp)
            .putString(KEY_FONT_WEIGHT, fontWeight.name)
            .putString(KEY_TEXT_COLOR, textColor.name)
            .putFloat(KEY_BG_OPACITY, backgroundOpacity)
            .putBoolean(KEY_OUTLINE, outlineEnabled)
            .putBoolean(KEY_SHADOW, shadowEnabled)
            .putString(KEY_FONT_FAMILY, fontFamily.name)
            .putFloat(KEY_VERTICAL_POSITION, verticalPositionFraction)
            .apply()
    }

    companion object {
        const val KEY_FONT_SIZE = "subtitle_font_size_sp"
        const val KEY_FONT_WEIGHT = "subtitle_font_weight"
        const val KEY_TEXT_COLOR = "subtitle_text_color"
        const val KEY_BG_OPACITY = "subtitle_bg_opacity"
        const val KEY_OUTLINE = "subtitle_outline_enabled"
        const val KEY_SHADOW = "subtitle_shadow_enabled"
        const val KEY_FONT_FAMILY = "subtitle_font_family"
        const val KEY_VERTICAL_POSITION = "subtitle_vertical_position"

        fun loadFromPreferences(prefs: SharedPreferences): SubtitleAppearanceSettings {
            val fontSize = prefs.getFloat(KEY_FONT_SIZE, 18f)
            val weightStr = prefs.getString(KEY_FONT_WEIGHT, SubtitleFontWeight.BOLD.name)
            val colorStr = prefs.getString(KEY_TEXT_COLOR, SubtitleTextColorPreset.WHITE.name)
            val bgOpacity = prefs.getFloat(KEY_BG_OPACITY, 0f)
            val outline = prefs.getBoolean(KEY_OUTLINE, true)
            val shadow = prefs.getBoolean(KEY_SHADOW, true)
            val familyStr = prefs.getString(KEY_FONT_FAMILY, SubtitleFontFamilyOption.DEFAULT.name)
            val verticalPos = prefs.getFloat(KEY_VERTICAL_POSITION, 0.20f)

            val weight = runCatching { SubtitleFontWeight.valueOf(weightStr ?: "") }.getOrDefault(SubtitleFontWeight.BOLD)
            val color = runCatching { SubtitleTextColorPreset.valueOf(colorStr ?: "") }.getOrDefault(SubtitleTextColorPreset.WHITE)
            val family = runCatching { SubtitleFontFamilyOption.valueOf(familyStr ?: "") }.getOrDefault(SubtitleFontFamilyOption.DEFAULT)

            return SubtitleAppearanceSettings(
                fontSizeSp = fontSize.coerceIn(12f, 36f),
                fontWeight = weight,
                textColor = color,
                backgroundOpacity = bgOpacity.coerceIn(0f, 1f),
                outlineEnabled = outline,
                shadowEnabled = shadow,
                fontFamily = family,
                verticalPositionFraction = verticalPos.coerceIn(0f, 1f)
            )
        }
    }
}
