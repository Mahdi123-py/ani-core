package com.example.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val LocalGlassPalette = staticCompositionLocalOf { AniCoreGlassPalette }
val LocalIsDarkTheme = staticCompositionLocalOf { false }

private val NeutralDarkColorScheme = darkColorScheme(
    primary = NeutralAccentDark,
    onPrimary = NeutralAccentDarkOn,
    primaryContainer = NeutralAccentDarkContainer,
    onPrimaryContainer = NeutralAccentDarkOnContainer,
    secondary = Color(0xFF9EB0BE),
    onSecondary = Color(0xFF15242E),
    secondaryContainer = Color(0xFF28343E),
    onSecondaryContainer = Color(0xFFD5E2EC),
    tertiary = AniCoreTeal,
    onTertiary = Color(0xFF062723),
    background = NeutralDarkBg,
    onBackground = NeutralDarkInk,
    surface = NeutralDarkSurface,
    onSurface = NeutralDarkInk,
    surfaceVariant = NeutralDarkSurfaceLow,
    onSurfaceVariant = NeutralDarkInkSecondary,
    surfaceContainerLowest = NeutralDarkBg,
    surfaceContainerLow = NeutralDarkSurfaceLow,
    surfaceContainer = NeutralDarkSurfaceContainer,
    surfaceContainerHigh = NeutralDarkSurfaceHigh,
    surfaceContainerHighest = NeutralDarkSurfaceHighest,
    outline = NeutralDarkOutline,
    outlineVariant = NeutralDarkOutlineSubtle,
    error = AniCoreCrimson,
    onError = Color.White,
    errorContainer = AniCoreCrimsonContainerDark,
    onErrorContainer = Color(0xFFFFD8DC),
)

private val NeutralLightColorScheme = lightColorScheme(
    primary = NeutralAccentLight,
    onPrimary = NeutralAccentLightOn,
    primaryContainer = NeutralAccentLightContainer,
    onPrimaryContainer = NeutralAccentLightOnContainer,
    secondary = Color(0xFF4D606E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9E4EC),
    onSecondaryContainer = Color(0xFF142530),
    tertiary = AniCoreTeal,
    onTertiary = Color.White,
    background = NeutralLightBg,
    onBackground = NeutralLightInk,
    surface = NeutralLightSurface,
    onSurface = NeutralLightInk,
    surfaceVariant = NeutralLightSurfaceLow,
    onSurfaceVariant = NeutralLightInkSecondary,
    surfaceContainerLowest = NeutralLightSurface,
    surfaceContainerLow = NeutralLightSurfaceLow,
    surfaceContainer = NeutralLightSurfaceContainer,
    surfaceContainerHigh = NeutralLightSurfaceHigh,
    surfaceContainerHighest = NeutralLightSurfaceHighest,
    outline = NeutralLightOutline,
    outlineVariant = NeutralLightOutlineSubtle,
    error = AniCoreCrimson,
    onError = Color.White,
    errorContainer = AniCoreCrimsonContainerLight,
    onErrorContainer = Color(0xFF4F0E18),
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun AnimekoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> NeutralDarkColorScheme
        else -> NeutralLightColorScheme
    }

    val glassPalette = remember(colorScheme, darkTheme) {
        GlassPalette.fromColorScheme(colorScheme, darkTheme)
    }

    // Keep system status bar & navigation bar icon contrast synced with light/dark theme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(
        LocalGlassPalette provides glassPalette,
        LocalIsDarkTheme provides darkTheme,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = AniCoreShapes,
            content = content
        )
    }
}
