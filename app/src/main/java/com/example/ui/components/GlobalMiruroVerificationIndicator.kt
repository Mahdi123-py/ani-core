package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.data.anicli.GlobalVerificationState
import com.example.ui.components.design.aniCoreGlass
import com.example.ui.theme.AniCliGreen
import com.example.ui.theme.AniCoreAmber
import com.example.ui.theme.AniCoreCrimson
import com.example.ui.theme.LocalGlassPalette

/**
 * Shared layout metrics and stacking container for Ani-Core's bottom-right floating controls
 * ([GlobalMiruroVerificationIndicator] stacked immediately above [FloatingVpnIndicator]).
 */
object FloatingOverlayLayout {
    val StartMargin: Dp = 16.dp
    val EndMargin: Dp = 16.dp
    val BottomMarginWithBar: Dp = 82.dp
    val BottomMarginNoBar: Dp = 18.dp
    val StackSpacing: Dp = 10.dp
    val VerificationMaxWidth: Dp = 320.dp
    const val OverlayZIndex: Float = 10f
    const val VerificationZIndex: Float = 1f
}

@Composable
fun FloatingStatusOverlayStack(
    bottomMargin: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .zIndex(FloatingOverlayLayout.OverlayZIndex)
            .windowInsetsPadding(
                WindowInsets.navigationBars.union(
                    WindowInsets.displayCutout.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                    )
                )
            )
            .imePadding()
            .padding(
                start = FloatingOverlayLayout.StartMargin,
                end = FloatingOverlayLayout.EndMargin,
                bottom = bottomMargin
            )
            .testTag("floating_status_overlay_stack"),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(
            space = FloatingOverlayLayout.StackSpacing,
            alignment = Alignment.Bottom
        ),
        content = content
    )
}

/**
 * Compact, reusable floating Miruro verification pill matching [FloatingVpnIndicator]'s
 * glassmorphic style. Positioned in the bottom-right corner via [FloatingStatusOverlayStack]
 * so it sits cleanly above the VPN indicator and never overlaps the Search sidebar.
 */
@Composable
fun GlobalMiruroVerificationIndicator(
    state: GlobalVerificationState,
    isVisible: Boolean,
    lastError: String?,
    onOpenVerification: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shouldShow = isVisible && state != GlobalVerificationState.UNKNOWN &&
        state != GlobalVerificationState.SESSION_READY

    AnimatedVisibility(
        visible = shouldShow,
        enter = fadeIn(tween(180)) + slideInVertically { it / 2 },
        exit = fadeOut(tween(180)) + slideOutVertically { it / 2 },
        modifier = modifier.zIndex(FloatingOverlayLayout.VerificationZIndex)
    ) {
        val glass = LocalGlassPalette.current
        val (accentColor, message, clickableAction) = when (state) {
            GlobalVerificationState.CHECKING_SESSION -> Triple(
                AniCoreAmber,
                "Checking your existing Miruro browser session...",
                null
            )
            GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED -> Triple(
                AniCoreAmber,
                "Tap to open the browser and complete verification.",
                onOpenVerification
            )
            GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS -> Triple(
                AniCoreAmber,
                "Completing Miruro verification...",
                onOpenVerification
            )
            GlobalVerificationState.VERIFICATION_COMPLETED -> Triple(
                AniCliGreen,
                "Miruro verified. Resuming pending requests.",
                null
            )
            GlobalVerificationState.VERIFICATION_FAILED -> Triple(
                AniCoreCrimson,
                lastError?.takeIf { it.isNotBlank() } ?: "Miruro verification failed.",
                onRetry
            )
            GlobalVerificationState.VERIFICATION_REQUIRED,
            GlobalVerificationState.SESSION_EXPIRED -> Triple(
                AniCoreAmber,
                "Miruro requires browser verification to continue.",
                onOpenVerification
            )
            else -> Triple(AniCoreAmber, "", null)
        }

        val spinAngle = if (state == GlobalVerificationState.CHECKING_SESSION) {
            val transition = rememberInfiniteTransition(label = "miruro_check_spin")
            val angle by transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1200, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "miruro_check_angle"
            )
            angle
        } else {
            0f
        }

        val shape = RoundedCornerShape(999.dp)
        Box(
            modifier = Modifier
                .widthIn(max = FloatingOverlayLayout.VerificationMaxWidth)
                .heightIn(min = 48.dp)
                .minimumInteractiveComponentSize()
                .clip(shape)
                .aniCoreGlass(
                    shape = shape,
                    tintColor = glass.panelTint.copy(alpha = 0.96f),
                    borderColor = accentColor.copy(alpha = 0.45f)
                )
                .then(
                    if (clickableAction != null) {
                        Modifier.clickable(onClick = clickableAction)
                    } else {
                        Modifier
                    }
                )
                .semantics { contentDescription = message }
                .testTag("global_miruro_verification_indicator")
        ) {
            Row(
                modifier = Modifier.padding(
                    start = 14.dp,
                    end = if (state == GlobalVerificationState.VERIFICATION_FAILED) 6.dp else 14.dp,
                    top = 8.dp,
                    bottom = 8.dp
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val icon = when (state) {
                    GlobalVerificationState.CHECKING_SESSION -> Icons.Rounded.Sync
                    GlobalVerificationState.VERIFICATION_COMPLETED -> Icons.Rounded.CheckCircle
                    GlobalVerificationState.VERIFICATION_FAILED -> Icons.Rounded.ErrorOutline
                    else -> Icons.Rounded.Security
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = spinAngle }
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (state == GlobalVerificationState.VERIFICATION_FAILED) {
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("global_verification_retry_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Retry", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
