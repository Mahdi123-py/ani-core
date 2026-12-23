package com.example.ui.onboarding

import android.animation.ValueAnimator
import android.content.Context
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.AniCliGreen
import com.example.ui.theme.AniCoreTeal
import com.example.ui.theme.LocalGlassPalette
import com.example.ui.theme.LocalIsDarkTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Checks Android's system reduced-motion setting safely.
 */
@Composable
fun rememberReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    val inInspection = LocalInspectionMode.current
    return remember(context, inInspection) {
        if (inInspection) {
            false
        } else {
            runCatching {
                val scale = Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
                )
                scale == 0f || !ValueAnimator.areAnimatorsEnabled()
            }.getOrDefault(false)
        }
    }
}

/**
 * Slide 1 — Animated Ani-Core brand logo reveal using the real bundled
 * R.drawable.ic_anicore_logo ("Ani- / Core." wordmark on white square).
 */
@Composable
fun WelcomeLogoAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outlineVariant
    val isDark = LocalIsDarkTheme.current

    val revealScale = remember { Animatable(if (reducedMotion) 1f else 0.84f) }
    val revealAlpha = remember { Animatable(if (reducedMotion) 1f else 0f) }

    LaunchedEffect(isActive, reducedMotion) {
        if (reducedMotion) {
            revealScale.snapTo(1f)
            revealAlpha.snapTo(1f)
        } else if (isActive) {
            revealAlpha.snapTo(0f)
            revealScale.snapTo(0.84f)
            revealAlpha.animateTo(1f, tween(durationMillis = 480, easing = FastOutSlowInEasing))
            revealScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                )
            )
        }
    }

    val pulse = if (reducedMotion) {
        0.5f
    } else {
        val inf = rememberInfiniteTransition(label = "logo_pulse")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "logo_pulse_phase"
        ).value
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(230.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.30f

            // Subtle architectural concentric rings
            drawCircle(
                color = outline.copy(alpha = if (isDark) 0.32f else 0.45f),
                radius = baseRadius * 1.48f,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )
            drawCircle(
                color = primary.copy(alpha = if (isDark) 0.24f else 0.22f),
                radius = baseRadius * 1.24f,
                center = center,
                style = Stroke(
                    width = 1.2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), pulse * 44f)
                )
            )

            // Expanding soft ripple
            if (!reducedMotion) {
                val rippleProgress = pulse
                drawCircle(
                    color = primary.copy(alpha = (1f - rippleProgress) * 0.16f),
                    radius = baseRadius * (1.02f + rippleProgress * 0.56f),
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx())
                )
            }

            // Orbiting minimal dot
            val angle = pulse * 2f * PI.toFloat()
            val orbitR = baseRadius * 1.48f
            val dotPos = Offset(
                x = center.x + cos(angle) * orbitR,
                y = center.y + sin(angle) * orbitR
            )
            drawCircle(
                color = primary.copy(alpha = 0.72f),
                radius = 4.dp.toPx(),
                center = dotPos
            )
        }

        Surface(
            shape = RoundedCornerShape(30.dp),
            color = Color.White,
            shadowElevation = if (isDark) 12.dp else 6.dp,
            modifier = Modifier
                .size(116.dp)
                .scale(revealScale.value)
                .alpha(revealAlpha.value)
                .border(
                    width = 1.dp,
                    color = outline.copy(alpha = if (isDark) 0.35f else 0.6f),
                    shape = RoundedCornerShape(30.dp)
                )
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_anicore_logo),
                contentDescription = "Ani-Core Logo",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp)
                    .clip(RoundedCornerShape(26.dp))
            )
        }
    }
}

/**
 * Slide 2 — Multi-provider discovery convergence animation.
 */
@Composable
fun MultiProviderAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val outline = MaterialTheme.colorScheme.outlineVariant

    val entry = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(isActive, reducedMotion) {
        if (reducedMotion) {
            entry.snapTo(1f)
        } else if (isActive) {
            entry.snapTo(0f)
            entry.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
        }
    }

    val drift = if (reducedMotion) {
        0f
    } else {
        val inf = rememberInfiniteTransition(label = "provider_drift")
        inf.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(3200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "provider_drift_y"
        ).value
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Unified search bar mock
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = surfaceHigh,
                modifier = Modifier
                    .fillMaxWidth(0.86f)
                    .alpha(entry.value)
                    .border(1.dp, outline.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .height(8.dp)
                            .fillMaxWidth(0.55f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(primary.copy(alpha = 0.25f))
                    )
                    Spacer(Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(AniCliGreen.copy(alpha = 0.85f))
                    )
                }
            }

            // Provider cards row with staggered arrival
            val cards = listOf(
                Triple("Miruro", "Default", Icons.Rounded.VideoLibrary) to AniCliGreen,
                Triple("Animeko", "Catalog", Icons.Rounded.Storage) to primary,
                Triple("HiAnime", "Optional", Icons.Rounded.Public) to MaterialTheme.colorScheme.secondary
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(0.92f)
            ) {
                cards.forEachIndexed { idx, (meta, accent) ->
                    val (name, badge, icon) = meta
                    val stagger = ((entry.value - idx * 0.14f) / 0.72f).coerceIn(0f, 1f)
                    val direction = if (idx % 2 == 0) -1 else 1
                    val yBob = if (reducedMotion) 0f else drift * 2.5f * direction
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                alpha = stagger
                                translationX = (1f - stagger) * 32f * direction
                                translationY = yBob
                            }
                            .border(
                                1.dp,
                                accent.copy(alpha = if (idx == 0) 0.35f else 0.20f),
                                RoundedCornerShape(14.dp)
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(accent.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = when (idx) {
                                        0 -> "Browser-verified streaming & search"
                                        1 -> "Bangumi ratings, synopsis & schedule"
                                        else -> "Optional extra source (Recommended)"
                                    },
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = accent.copy(alpha = 0.15f)
                            ) {
                                Text(
                                    text = badge,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accent,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Slide 3 — Player controls & subtitle customization mockup.
 * Intentionally excludes any unimplemented features (e.g. no Intro/Outro Skip).
 */
@Composable
fun PlayerControlsAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val outline = MaterialTheme.colorScheme.outlineVariant
    val isDark = LocalIsDarkTheme.current

    val progress = if (reducedMotion) {
        0.58f
    } else {
        val inf = rememberInfiniteTransition(label = "player_progress")
        inf.animateFloat(
            initialValue = 0.18f,
            targetValue = 0.88f,
            animationSpec = infiniteRepeatable(
                animation = tween(5200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "player_timeline"
        ).value
    }

    val captionPhase = if (reducedMotion) 0 else ((progress * 3f).toInt() % 3)
    val captions = listOf(
        "Custom size, color & vertical position",
        "Fine-tune subtitle timing delay anytime",
        "Seamless Auto Next with 10s countdown"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp)
            .padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Minimal 16:9 viewport card
        Box(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .height(166.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(
                    Brush.linearGradient(
                        if (isDark) {
                            listOf(Color(0xFF1A2026), Color(0xFF111519))
                        } else {
                            listOf(Color(0xFF232C34), Color(0xFF182026))
                        }
                    )
                )
                .border(1.dp, outline.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
        ) {
            // Top subtle pill badges
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PlayerMiniBadge(icon = Icons.Rounded.GraphicEq, label = "Audio")
                PlayerMiniBadge(icon = Icons.Rounded.ClosedCaption, label = "CC")
            }

            // Auto-next pill
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color.White.copy(alpha = 0.14f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Auto Next • 10s",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                }
            }

            // Center play circle
            Surface(
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.18f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(46.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            // Animated subtitle line
            AnimatedContent(
                targetState = captions[captionPhase],
                transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(250)) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 26.dp, start = 14.dp, end = 14.dp),
                label = "caption_preview"
            ) { line ->
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.62f)
                ) {
                    Text(
                        text = line,
                        fontSize = 11.sp,
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Playback timeline slider bar
            LinearProgressIndicator(
                progress = { progress },
                color = primary,
                trackColor = Color.White.copy(alpha = 0.24f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
            )
        }

        Spacer(Modifier.height(12.dp))

        // Feature chip row
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("Prev / Next Ep", "10s Seek", "Keep Awake").forEach { label ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = surfaceHigh
                ) {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerMiniBadge(icon: ImageVector, label: String) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color.White.copy(alpha = 0.14f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(12.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(label, fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.Medium)
        }
    }
}

/**
 * Slide 4 — Offline download queue and folder organization animation.
 */
@Composable
fun OfflineDownloadAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outlineVariant

    val dlProgress = if (reducedMotion) {
        0.72f
    } else {
        val inf = rememberInfiniteTransition(label = "dl_progress")
        inf.animateFloat(
            initialValue = 0.15f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(3600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "dl_bar"
        ).value
    }

    val isComplete = dlProgress > 0.94f

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp)
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Active Download Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .border(1.dp, outline.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background((if (isComplete) AniCliGreen else primary).copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isComplete) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                            contentDescription = null,
                            tint = if (isComplete) AniCliGreen else primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Episode 04 • 1080p",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (isComplete) "Saved for offline playback" else "Downloading in background • ${(dlProgress * 100).roundToInt()}%",
                            fontSize = 11.5.sp,
                            color = if (isComplete) AniCliGreen else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                LinearProgressIndicator(
                    progress = { dlProgress },
                    color = if (isComplete) AniCliGreen else primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf("Pause / Resume", "Wi-Fi Only", "Sidecar Subs").forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = tag,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Storage path pill
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .border(1.dp, outline.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Downloads/AniCore/<Anime Name>/",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Slide 5 — AI subtitle translation chunk pipeline & local cache animation.
 */
@Composable
fun AiTranslationAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outlineVariant

    val flowPhase = if (reducedMotion) {
        0.7f
    } else {
        val inf = rememberInfiniteTransition(label = "ai_flow")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(2800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "ai_flow_progress"
        ).value
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp)
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Source Subtitle Card
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .border(1.dp, outline.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.ClosedCaption,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = "00:01:14 -> 00:01:17",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "The morning train arrives right on time.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Animated transfer connector
        Box(
            modifier = Modifier
                .height(48.dp)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(width = 4.dp, height = 44.dp)) {
                drawLine(
                    color = outline.copy(alpha = 0.5f),
                    start = Offset(size.width / 2f, 0f),
                    end = Offset(size.width / 2f, size.height),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
                val dotY = flowPhase * size.height
                drawCircle(
                    color = primary,
                    radius = 4.dp.toPx(),
                    center = Offset(size.width / 2f, dotY)
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = primary.copy(alpha = 0.14f),
                modifier = Modifier.offset { IntOffset(x = 68, y = 0) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = primary,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Chunked • Retryable",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primary
                    )
                }
            }
        }

        // Translated Subtitle Card
        val translatedAlpha = if (reducedMotion) 1f else (0.55f + 0.45f * sin(flowPhase * PI.toFloat()).coerceAtLeast(0f))
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = primary.copy(alpha = 0.10f),
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .alpha(translatedAlpha)
                .border(1.dp, primary.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Translate,
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Translated Subtitle • Cached locally",
                        fontSize = 10.sp,
                        color = primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Use your own Google AI Studio or compatible API key.",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Google AI Studio", "NVIDIA NIM", "OpenAI-Compatible").forEach { provider ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = provider,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

/**
 * Slide 6 — Library organization: Continue Watching, Calendar, Ratings & Descriptions.
 */
@Composable
fun LibraryOrganizationAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outlineVariant

    val enter = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(isActive, reducedMotion) {
        if (reducedMotion) {
            enter.snapTo(1f)
        } else if (isActive) {
            enter.snapTo(0f)
            enter.animateTo(1f, tween(620, easing = FastOutSlowInEasing))
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp)
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
    ) {
        // Continue Watching Card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .graphicsLayer {
                    alpha = enter.value
                    translationY = (1f - enter.value) * 18f
                }
                .border(1.dp, outline.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Continue Watching",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = AniCoreTeal.copy(alpha = 0.16f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = AniCoreTeal,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "Ratings",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AniCoreTeal
                            )
                        }
                    }
                }
                Text(
                    text = "Episode progress, provider details, and synopsis in one view.",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinearProgressIndicator(
                    progress = { 0.64f * enter.value },
                    color = primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
            }
        }

        // Release Calendar Mini Card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .graphicsLayer {
                    val s = ((enter.value - 0.18f) / 0.82f).coerceIn(0f, 1f)
                    alpha = s
                    translationY = (1f - s) * 18f
                }
                .border(1.dp, outline.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(primary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CalendarMonth,
                        contentDescription = null,
                        tint = primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Release Calendar",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Track airing schedules independently from Favorites & lists.",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Slide 7 — Connectivity (Aether + GeckoView verification) & Ready to Explore.
 */
@Composable
fun ConnectivityAndFinishAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outlineVariant

    val orbit = if (reducedMotion) {
        0.25f
    } else {
        val inf = rememberInfiniteTransition(label = "ready_orbit")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(4800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "ready_orbit_angle"
        ).value
    }

    val badges = listOf(
        Triple(Icons.Rounded.VerifiedUser, "Browser Check", AniCliGreen),
        Triple(Icons.Rounded.Security, "Aether Tunnel", primary),
        Triple(Icons.Rounded.Tune, "Your Settings", MaterialTheme.colorScheme.secondary)
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(164.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val maxR = size.minDimension * 0.44f
                drawCircle(
                    color = outline.copy(alpha = 0.4f),
                    radius = maxR,
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )
                drawCircle(
                    color = primary.copy(alpha = 0.28f),
                    radius = maxR * 0.72f,
                    center = center,
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), orbit * 36f)
                    )
                )
                val angle = orbit * 2f * PI.toFloat()
                drawCircle(
                    color = primary,
                    radius = 4.dp.toPx(),
                    center = Offset(
                        x = center.x + cos(angle) * maxR,
                        y = center.y + sin(angle) * maxR
                    )
                )
            }

            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .size(72.dp)
                    .border(1.dp, primary.copy(alpha = 0.35f), RoundedCornerShape(24.dp))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = primary,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            badges.forEach { (icon, label, tint) ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = tint.copy(alpha = 0.12f),
                    modifier = Modifier.border(1.dp, tint.copy(alpha = 0.25f), RoundedCornerShape(999.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = label,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tint
                        )
                    }
                }
            }
        }
    }
}

/**
 * Dedicated Aether slide — lightweight custom networking animation showing
 * Ani-Core -> Aether Encrypted Tunnel -> Provider Edge.
 */
@Composable
fun AetherTunnelAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outlineVariant
    val isDark = LocalIsDarkTheme.current

    val packetPhase = if (reducedMotion) {
        0.5f
    } else {
        val inf = rememberInfiniteTransition(label = "aether_packet")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "aether_packet_phase"
        ).value
    }

    val pulse = if (reducedMotion) {
        0.4f
    } else {
        val inf = rememberInfiniteTransition(label = "aether_pulse")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "aether_pulse_val"
        ).value
    }

    val enterScale = remember { Animatable(if (reducedMotion) 1f else 0.9f) }
    LaunchedEffect(isActive, reducedMotion) {
        if (reducedMotion) {
            enterScale.snapTo(1f)
        } else if (isActive) {
            enterScale.snapTo(0.9f)
            enterScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(210.dp)
            .padding(horizontal = 12.dp)
            .scale(enterScale.value),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .height(126.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val y = size.height / 2f
                val leftX = size.width * 0.14f
                val midX = size.width * 0.50f
                val rightX = size.width * 0.86f

                // Subtle tunnel rail
                drawLine(
                    color = outline.copy(alpha = if (isDark) 0.45f else 0.6f),
                    start = Offset(leftX, y),
                    end = Offset(rightX, y),
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), packetPhase * 44f)
                )

                // Active encrypted middle segment highlight
                drawLine(
                    color = primary.copy(alpha = 0.25f + 0.18f * pulse),
                    start = Offset(midX - 48.dp.toPx(), y),
                    end = Offset(midX + 48.dp.toPx(), y),
                    strokeWidth = 10.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // Shield halo ring behind center Aether node
                drawCircle(
                    color = primary.copy(alpha = 0.12f + 0.10f * pulse),
                    radius = (34f + 6f * pulse).dp.toPx(),
                    center = Offset(midX, y)
                )
                drawCircle(
                    color = primary.copy(alpha = 0.35f),
                    radius = 30.dp.toPx(),
                    center = Offset(midX, y),
                    style = Stroke(width = 1.4.dp.toPx())
                )

                // Flowing packets (2 offset packets moving left -> right)
                val p1X = leftX + (rightX - leftX) * packetPhase
                val p2Phase = (packetPhase + 0.5f) % 1f
                val p2X = leftX + (rightX - leftX) * p2Phase

                drawCircle(
                    color = if (p1X in (midX - 24f)..(rightX)) AniCliGreen else primary,
                    radius = 4.5.dp.toPx(),
                    center = Offset(p1X, y)
                )
                drawCircle(
                    color = if (p2X in (midX - 24f)..(rightX)) AniCliGreen.copy(alpha = 0.75f) else primary.copy(alpha = 0.75f),
                    radius = 3.5.dp.toPx(),
                    center = Offset(p2X, y)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AetherNodeCard(
                    icon = Icons.Rounded.VideoLibrary,
                    label = "Ani-Core",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .size(56.dp)
                        .border(1.2.dp, primary.copy(alpha = 0.5f), CircleShape)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = "Aether Core Tunnel",
                            tint = primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                AetherNodeCard(
                    icon = Icons.Rounded.Public,
                    label = "Edge",
                    tint = AniCliGreen
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("WireGuard / MASQUE", "Psiphon API", "AGPL-3.0").forEach { tag ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = tag,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AetherNodeCard(
    icon: ImageVector,
    label: String,
    tint: Color
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 2.dp,
        modifier = Modifier.border(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
            RoundedCornerShape(14.dp)
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Dedicated HiAnime onboarding slide — minimal animation showing Miruro staying primary
 * while HiAnime joins cleanly as an optional additional source.
 */
@Composable
fun HiAnimeProviderAnimation(
    isActive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val outline = MaterialTheme.colorScheme.outlineVariant

    val enter = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(isActive, reducedMotion) {
        if (reducedMotion) {
            enter.snapTo(1f)
        } else if (isActive) {
            enter.snapTo(0f)
            enter.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
        }
    }

    val pulse = if (reducedMotion) {
        0.5f
    } else {
        val inf = rememberInfiniteTransition(label = "hianime_pulse")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "hianime_pulse_val"
        ).value
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(210.dp)
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
    ) {
        // Primary Miruro card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .graphicsLayer {
                    alpha = enter.value
                    translationY = (1f - enter.value) * -12f
                }
                .border(1.dp, AniCliGreen.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(AniCliGreen.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideoLibrary,
                        contentDescription = null,
                        tint = AniCliGreen,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Miruro",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Primary Home & streaming source",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = AniCliGreen.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = "Primary",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AniCliGreen,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }

        // Subtle connector dot
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(primary.copy(alpha = 0.35f + 0.45f * pulse))
        )

        // Optional HiAnime card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .graphicsLayer {
                    val s = ((enter.value - 0.16f) / 0.84f).coerceIn(0f, 1f)
                    alpha = s
                    translationY = (1f - s) * 14f
                }
                .border(
                    width = 1.dp,
                    color = primary.copy(alpha = 0.35f + 0.25f * pulse),
                    shape = RoundedCornerShape(16.dp)
                )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(secondary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        tint = secondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "HiAnime",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Optional extra Home & search source",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = primary.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "Recommended",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}


