package com.example.ui.components.design

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalGlassPalette
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * Provides an optional shared [HazeState] so chrome elements (bars, floating pills,
 * overlays) blur real underlying content without duplicating blur sources.
 */
val LocalHazeState = staticCompositionLocalOf<HazeState?> { null }

/**
 * Real RenderEffect backdrop blur is hardware-accelerated on Android 12+ (API 31).
 * Older devices automatically receive a crisp, fast translucent scrim fallback.
 */
fun supportsHardwareBlur(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * Applies Ani-Core's restrained frosted glass surface treatment.
 * Uses Haze when [hazeState] is provided on API 31+, otherwise falls back cleanly
 * to a translucent tinted surface with hairline border.
 */
@Composable
fun Modifier.aniCoreGlass(
    shape: Shape = RoundedCornerShape(20.dp),
    hazeState: HazeState? = LocalHazeState.current,
    blurRadius: Dp = 20.dp,
    tintColor: Color = LocalGlassPalette.current.panelTint,
    fallbackColor: Color = LocalGlassPalette.current.panelFallback,
    borderColor: Color = LocalGlassPalette.current.borderLight,
    borderWidth: Dp = 0.8.dp,
    noiseFactor: Float = 0.025f,
): Modifier {
    val useBlur = hazeState != null && supportsHardwareBlur()
    val base = this
        .clip(shape)
        .then(
            if (useBlur) {
                Modifier.hazeEffect(
                    state = hazeState,
                    style = HazeStyle(
                        backgroundColor = fallbackColor,
                        tints = listOf(HazeTint(tintColor)),
                        blurRadius = blurRadius,
                        noiseFactor = noiseFactor,
                    )
                )
            } else {
                Modifier.background(fallbackColor, shape)
            }
        )
    return if (borderWidth > 0.dp && borderColor.alpha > 0f) {
        base.border(BorderStroke(borderWidth, borderColor), shape)
    } else {
        base
    }
}

/**
 * Subtle translucent card container used for settings groups, filter strips,
 * and secondary floating panels. Does NOT run expensive blur on every list card.
 */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    tint: Color = LocalGlassPalette.current.panelFallback,
    borderColor: Color = LocalGlassPalette.current.borderSubtle,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = tint,
        border = BorderStroke(0.8.dp, borderColor),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(content = content)
    }
}

/**
 * Glass container with real Haze backdrop blur for elevated overlays, sheets,
 * floating action strips, and dialogs.
 */
@Composable
fun GlassContainer(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    hazeState: HazeState? = LocalHazeState.current,
    blurRadius: Dp = 22.dp,
    tintColor: Color = LocalGlassPalette.current.dialogTint,
    fallbackColor: Color = LocalGlassPalette.current.dialogFallback,
    borderColor: Color = LocalGlassPalette.current.borderLight,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier.aniCoreGlass(
            shape = shape,
            hazeState = hazeState,
            blurRadius = blurRadius,
            tintColor = tintColor,
            fallbackColor = fallbackColor,
            borderColor = borderColor,
        ),
        content = {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                content()
            }
        }
    )
}

/**
 * Frosted top navigation bar that gracefully blurs scrolling content behind it on API 31+
 * and renders a crisp translucent header with a hairline bottom divider on older devices.
 */
@Composable
fun GlassTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    hazeState: HazeState? = LocalHazeState.current,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val glass = LocalGlassPalette.current
    val useBlur = hazeState != null && supportsHardwareBlur()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (useBlur) {
                    Modifier.hazeEffect(
                        state = hazeState,
                        style = HazeStyle(
                            backgroundColor = MaterialTheme.colorScheme.background,
                            tints = listOf(HazeTint(glass.barTint)),
                            blurRadius = 22.dp,
                            noiseFactor = 0.02f,
                        )
                    )
                } else {
                    Modifier.background(
                        Brush.verticalGradient(
                            colors = listOf(glass.barFallback, glass.barFallback.copy(alpha = 0.90f))
                        )
                    )
                }
            )
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (navigationIcon != null) {
                    navigationIcon()
                    Spacer(Modifier.width(4.dp))
                } else {
                    Spacer(Modifier.width(8.dp))
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.6.dp)
                    .background(glass.borderSubtle)
            )
        }
    }
}

/**
 * Compact frosted pill badge for ratings, source labels, status tags, and metadata.
 */
@Composable
fun GlassPillBadge(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.88f),
    borderColor: Color = LocalGlassPalette.current.borderSubtle,
    content: @Composable RowScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        border = BorderStroke(0.6.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}
