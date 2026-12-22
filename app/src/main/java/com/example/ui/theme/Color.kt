package com.example.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// Neutral Slate / Zinc Dark Fallback Tokens (API < 31 or non-dynamic)
val NeutralDarkBg = Color(0xFF0E1013)
val NeutralDarkSurface = Color(0xFF14171C)
val NeutralDarkSurfaceLow = Color(0xFF181C22)
val NeutralDarkSurfaceContainer = Color(0xFF1E2229)
val NeutralDarkSurfaceHigh = Color(0xFF262B34)
val NeutralDarkSurfaceHighest = Color(0xFF303640)
val NeutralDarkInk = Color(0xFFECEEF2)
val NeutralDarkInkSecondary = Color(0xFFA6ADB8)
val NeutralDarkOutline = Color(0xFF383F4B)
val NeutralDarkOutlineSubtle = Color(0xFF252A33)

// Neutral Paper / Zinc Light Fallback Tokens (API < 31 or non-dynamic)
val NeutralLightBg = Color(0xFFF6F7F9)
val NeutralLightSurface = Color(0xFFFFFFFF)
val NeutralLightSurfaceLow = Color(0xFFF1F3F6)
val NeutralLightSurfaceContainer = Color(0xFFEAEDF2)
val NeutralLightSurfaceHigh = Color(0xFFE2E6EC)
val NeutralLightSurfaceHighest = Color(0xFFD8DDE5)
val NeutralLightInk = Color(0xFF15181E)
val NeutralLightInkSecondary = Color(0xFF535B66)
val NeutralLightOutline = Color(0xFFBDC4CF)
val NeutralLightOutlineSubtle = Color(0xFFDEE2E8)

// Restrained Slate-Blue Accents (fallback only; Android 12+ uses system dynamic colors)
val NeutralAccentDark = Color(0xFF8AB4C9)
val NeutralAccentDarkOn = Color(0xFF0D2835)
val NeutralAccentDarkContainer = Color(0xFF213C4B)
val NeutralAccentDarkOnContainer = Color(0xFFD3E9F4)

val NeutralAccentLight = Color(0xFF2F5D75)
val NeutralAccentLightOn = Color(0xFFFFFFFF)
val NeutralAccentLightContainer = Color(0xFFD5E8F3)
val NeutralAccentLightOnContainer = Color(0xFF0A2A3B)

// Semantic Status Tokens (meaningful status indicators only)
val AniCliGreen = Color(0xFF16A34A)
val AniCliBadgeBg = Color(0xFF064E3B)
val AniCoreAmber = Color(0xFFD99418)
val AniCoreCrimson = Color(0xFFD94A5A)
val AniCoreCrimsonContainerDark = Color(0xFF3F171D)
val AniCoreCrimsonContainerLight = Color(0xFFFCE8EB)
val AniCoreTeal = Color(0xFF2A9D8F)

// Backward-compatible semantic aliases (mapped to neutral tokens — no forced purple)
val AniCoreVoid = NeutralDarkBg
val AniCoreViolet = NeutralAccentDark
val AniCoreVioletDeep = NeutralAccentLight
val AnimekoPrimary = NeutralAccentLight
val AnimekoPrimaryDark = NeutralAccentDark
val AnimekoSecondary = AniCoreTeal
val AnimekoSecondaryDark = Color(0xFF69C3B8)
val AnimekoTertiary = AniCoreTeal
val SurfaceDark = NeutralDarkBg
val SurfaceDarkLow = NeutralDarkSurfaceLow
val SurfaceDarkHigh = NeutralDarkSurfaceHigh
val SurfaceDarkHighest = NeutralDarkSurfaceHighest

/**
 * Adaptive translucent glass tokens derived from the active [ColorScheme]
 * (supports Android 12+ Material You dynamic color in both light and dark modes).
 */
@Immutable
data class GlassPalette(
    val isDark: Boolean,
    val barTint: Color,
    val barFallback: Color,
    val panelTint: Color,
    val panelFallback: Color,
    val dialogTint: Color,
    val dialogFallback: Color,
    val chipTint: Color,
    val playerOverlayTint: Color,
    val borderLight: Color,
    val borderSubtle: Color,
    val borderAccent: Color,
    val highlightTop: Color,
    val scrimTop: Color,
    val scrimBottom: Color,
) {
    companion object {
        fun fromColorScheme(colorScheme: ColorScheme, isDark: Boolean): GlassPalette {
            return if (isDark) {
                GlassPalette(
                    isDark = true,
                    barTint = colorScheme.surface.copy(alpha = 0.78f),
                    barFallback = colorScheme.surface.copy(alpha = 0.94f),
                    panelTint = colorScheme.surfaceContainerLow.copy(alpha = 0.72f),
                    panelFallback = colorScheme.surfaceContainerLow.copy(alpha = 0.92f),
                    dialogTint = colorScheme.surfaceContainer.copy(alpha = 0.86f),
                    dialogFallback = colorScheme.surfaceContainer.copy(alpha = 0.98f),
                    chipTint = colorScheme.surfaceContainerHigh.copy(alpha = 0.75f),
                    playerOverlayTint = Color(0xB80A0C0F),
                    borderLight = colorScheme.onSurface.copy(alpha = 0.14f),
                    borderSubtle = colorScheme.outlineVariant.copy(alpha = 0.55f),
                    borderAccent = colorScheme.primary.copy(alpha = 0.38f),
                    highlightTop = Color.White.copy(alpha = 0.08f),
                    scrimTop = colorScheme.background.copy(alpha = 0.76f),
                    scrimBottom = colorScheme.background.copy(alpha = 0.95f),
                )
            } else {
                GlassPalette(
                    isDark = false,
                    barTint = colorScheme.surface.copy(alpha = 0.82f),
                    barFallback = colorScheme.surface.copy(alpha = 0.95f),
                    panelTint = colorScheme.surface.copy(alpha = 0.86f),
                    panelFallback = colorScheme.surfaceContainerLow.copy(alpha = 0.96f),
                    dialogTint = colorScheme.surface.copy(alpha = 0.92f),
                    dialogFallback = colorScheme.surface.copy(alpha = 0.99f),
                    chipTint = colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                    playerOverlayTint = Color(0xB80A0C0F),
                    borderLight = colorScheme.onSurface.copy(alpha = 0.10f),
                    borderSubtle = colorScheme.outlineVariant.copy(alpha = 0.65f),
                    borderAccent = colorScheme.primary.copy(alpha = 0.32f),
                    highlightTop = Color.White.copy(alpha = 0.55f),
                    scrimTop = colorScheme.background.copy(alpha = 0.72f),
                    scrimBottom = colorScheme.background.copy(alpha = 0.96f),
                )
            }
        }
    }
}

val AniCoreGlassPalette = GlassPalette.fromColorScheme(
    colorScheme = androidx.compose.material3.darkColorScheme(
        primary = NeutralAccentDark,
        background = NeutralDarkBg,
        surface = NeutralDarkSurface,
        surfaceContainerLow = NeutralDarkSurfaceLow,
        surfaceContainer = NeutralDarkSurfaceContainer,
        surfaceContainerHigh = NeutralDarkSurfaceHigh,
        onSurface = NeutralDarkInk,
        outlineVariant = NeutralDarkOutlineSubtle,
    ),
    isDark = true
)
