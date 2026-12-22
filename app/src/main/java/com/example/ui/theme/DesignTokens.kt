package com.example.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/**
 * Centralized minimalist design tokens for spacing, sizing, corner radii, and motion.
 */
object AniCoreSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object AniCoreRadius {
    val xs = 6.dp
    val sm = 10.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val pill = 999.dp
}

object AniCoreIconSize {
    val sm = 16.dp
    val md = 20.dp
    val lg = 24.dp
    val nav = 22.dp
}

object AniCoreMotion {
    const val FastMs = 180
    const val StandardMs = 260
    const val SlowMs = 340

    fun <T> standardTween() = tween<T>(durationMillis = StandardMs)
    fun <T> fastTween() = tween<T>(durationMillis = FastMs)

    fun <T> standardSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium
    )

    fun slideOffsetSpring() = spring<IntOffset>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow
    )
}
