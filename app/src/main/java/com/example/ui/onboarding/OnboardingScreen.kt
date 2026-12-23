package com.example.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.data.anicli.AnimeProviderManager
import com.example.network.AniCoreNetworkManager
import com.example.ui.components.DonationAddressRow
import com.example.ui.screens.settings.DonationCatalog
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

data class OnboardingSlide(
    val id: String,
    val eyebrow: String,
    val title: String,
    val subtitle: String,
    val note: String? = null
)

val aniCoreOnboardingSlides = listOf(
    OnboardingSlide(
        id = "welcome",
        eyebrow = "Welcome",
        title = "Meet Ani-Core",
        subtitle = "Your anime experience, brought together in one place."
    ),
    OnboardingSlide(
        id = "providers",
        eyebrow = "Discovery",
        title = "Discover Across Sources",
        subtitle = "Miruro is your primary Home and streaming provider, paired with Animeko's Bangumi catalog and release schedule. You can also add HiAnime next or anytime in Settings.",
        note = "Source availability and results depend on each provider."
    ),
    OnboardingSlide(
        id = "hianime",
        eyebrow = "Additional Provider",
        title = "Add HiAnime",
        subtitle = "HiAnime is an optional additional anime provider you can include alongside Miruro in supported Home sections, Search, and provider filters.",
        note = "Miruro stays your primary Home provider either way. Change this anytime in Settings → Sources & Providers."
    ),
    OnboardingSlide(
        id = "player",
        eyebrow = "Playback",
        title = "Watch Your Way",
        subtitle = "Choose audio tracks when offered by the source, customize subtitle appearance and timing delay, seek in 10s steps, jump between episodes, and use Auto Play Next Episode with a 10-second countdown."
    ),
    OnboardingSlide(
        id = "downloads",
        eyebrow = "Offline",
        title = "Download & Watch Offline",
        subtitle = "Save episodes in the background with live progress, pause/resume, retry, and Wi-Fi Only controls. Files and sidecar subtitles stay neatly organized in Downloads/AniCore/<Anime Name>/.",
        note = "Offline availability varies by provider and content."
    ),
    OnboardingSlide(
        id = "ai_translation",
        eyebrow = "Subtitles",
        title = "AI Subtitle Translation",
        subtitle = "Translate subtitles using Google AI Studio, NVIDIA NIM, or any custom OpenAI-compatible provider with chunk-based progress, retry recovery, and local caching.",
        note = "Bring your own API key. External provider quotas and pricing apply."
    ),
    OnboardingSlide(
        id = "library",
        eyebrow = "Organization",
        title = "Stay Organized",
        subtitle = "Pick up from Continue Watching, manage Favorites and custom lists, view ratings and descriptions where available, and track airing episodes with the independent Release Calendar."
    ),
    OnboardingSlide(
        id = "aether",
        eyebrow = "Networking • AGPL-3.0",
        title = "Powered by Aether",
        subtitle = "Aether is an open-source censorship-circumvention core by CluvexStudio, integrated directly into Ani-Core to provide an optional internal tunnel when networks restrict anime providers.",
        note = "Attribution: CluvexStudio — Aether (AGPL-3.0). Contributions go directly to the Aether maintainer."
    ),
    OnboardingSlide(
        id = "ready",
        eyebrow = "Get Started",
        title = "Ready to Explore?",
        subtitle = "Everything is ready. Discover your next anime. When needed, Ani-Core includes in-app Miruro browser verification via GeckoView and an optional internal Aether tunnel.",
        note = "Network connectivity and third-party availability cannot be guaranteed."
    )
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    isReplay: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reducedMotion = rememberReducedMotionEnabled()
    val slides = remember { aniCoreOnboardingSlides }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { slides.size })
    val isLastSlide = pagerState.currentPage == slides.lastIndex

    fun finishOnboarding() {
        if (!isReplay) {
            OnboardingPreferences.markCompleted(context)
            OnboardingPreferences.markHiAnimePromptHandled(context)
        }
        onFinished()
    }

    BackHandler {
        if (pagerState.currentPage > 0) {
            scope.launch {
                val target = pagerState.currentPage - 1
                if (reducedMotion) pagerState.scrollToPage(target) else pagerState.animateScrollToPage(target)
            }
        } else if (isReplay) {
            onFinished()
        }
    }

    val bg = MaterialTheme.colorScheme.background
    val primarySoft = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(primarySoft, bg, bg)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("onboarding_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 560.dp)
                .align(Alignment.Center)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar: step indicator label & Skip button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${pagerState.currentPage + 1} / ${slides.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("onboarding_step_counter")
                )

                if (!isLastSlide || isReplay) {
                    TextButton(
                        onClick = { finishOnboarding() },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("onboarding_skip_button")
                    ) {
                        Text(
                            text = if (isReplay) "Close" else "Skip",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Spacer(Modifier.width(48.dp))
                }
            }

            // Pager content
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("onboarding_pager")
            ) { page ->
                val slide = slides[page]
                val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                    .absoluteValue
                    .coerceIn(0f, 1f)

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .graphicsLayer {
                            if (!reducedMotion) {
                                val scale = 0.94f + (1f - pageOffset) * 0.06f
                                scaleX = scale
                                scaleY = scale
                                alpha = 0.45f + (1f - pageOffset) * 0.55f
                            }
                        }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val isCurrent = pagerState.currentPage == page
                    when (slide.id) {
                        "welcome" -> WelcomeLogoAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                        "providers" -> MultiProviderAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                        "hianime" -> HiAnimeProviderAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                        "player" -> PlayerControlsAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                        "downloads" -> OfflineDownloadAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                        "ai_translation" -> AiTranslationAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                        "library" -> LibraryOrganizationAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                        "aether" -> AetherTunnelAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                        else -> ConnectivityAndFinishAnimation(isActive = isCurrent, reducedMotion = reducedMotion)
                    }

                    Spacer(Modifier.height(20.dp))

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = slide.eyebrow,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }

                    Spacer(Modifier.height(14.dp))

                    Text(
                        text = slide.title,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("onboarding_slide_title_${slide.id}")
                    )

                    Spacer(Modifier.height(10.dp))

                    Text(
                        text = slide.subtitle,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        lineHeight = 23.sp,
                        modifier = Modifier
                            .fillMaxWidth(0.95f)
                            .padding(horizontal = 4.dp)
                    )

                    if (!slide.note.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = slide.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(0.9f)
                        )
                    }

                    if (slide.id == "hianime") {
                        Spacer(Modifier.height(14.dp))
                        HiAnimeOnboardingExtras(
                            isReplay = isReplay,
                            modifier = Modifier.fillMaxWidth(0.96f)
                        )
                    }

                    if (slide.id == "aether") {
                        Spacer(Modifier.height(14.dp))
                        AetherOnboardingExtras(
                            isReplay = isReplay,
                            modifier = Modifier.fillMaxWidth(0.96f)
                        )
                    }
                }
            }

            // Page indicator pills
            Row(
                modifier = Modifier
                    .padding(vertical = 18.dp)
                    .semantics {
                        contentDescription = "Page ${pagerState.currentPage + 1} of ${slides.size}"
                    }
                    .testTag("onboarding_page_indicators"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(slides.size) { index ->
                    val selected = pagerState.currentPage == index
                    val width by animateDpAsState(
                        targetValue = if (selected) 26.dp else 8.dp,
                        animationSpec = if (reducedMotion) tween(0) else spring(stiffness = Spring.StiffnessMediumLow),
                        label = "indicator_width_$index"
                    )
                    val color by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        },
                        animationSpec = tween(if (reducedMotion) 0 else 220),
                        label = "indicator_color_$index"
                    )
                    Box(
                        modifier = Modifier
                            .height(8.dp)
                            .width(width)
                            .clip(CircleShape)
                            .background(color)
                    )
                }
            }

            // Bottom navigation controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (pagerState.currentPage > 0) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val prev = pagerState.currentPage - 1
                                if (reducedMotion) pagerState.scrollToPage(prev) else pagerState.animateScrollToPage(prev)
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .height(50.dp)
                            .weight(1f)
                            .testTag("onboarding_previous_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Previous", fontWeight = FontWeight.SemiBold)
                    }
                }

                Button(
                    onClick = {
                        if (isLastSlide) {
                            finishOnboarding()
                        } else {
                            scope.launch {
                                val next = pagerState.currentPage + 1
                                if (reducedMotion) pagerState.scrollToPage(next) else pagerState.animateScrollToPage(next)
                            }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .height(50.dp)
                        .weight(if (pagerState.currentPage > 0) 1.4f else 1f)
                        .testTag(if (isLastSlide) "onboarding_get_started_button" else "onboarding_next_button")
                ) {
                    Text(
                        text = if (isLastSlide) "Get Started" else "Next",
                        fontWeight = FontWeight.SemiBold
                    )
                    if (!isLastSlide) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HiAnimeOnboardingExtras(
    isReplay: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val providerManager = remember(context) { AnimeProviderManager.getInstance(context) }
    val hiAnimeEnabled by providerManager.isHiAnimeEnabled.collectAsState()
    var replayPreviewSelection by remember { mutableStateOf<Boolean?>(null) }
    val selectedEnabled = if (isReplay) (replayPreviewSelection ?: hiAnimeEnabled) else hiAnimeEnabled

    fun applyChoice(enable: Boolean) {
        if (isReplay) {
            replayPreviewSelection = enable
        } else {
            providerManager.setHiAnimeEnabled(enable)
            OnboardingPreferences.markHiAnimePromptHandled(context)
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Would you like to enable HiAnime as an extra provider?",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )

            // Primary recommended option
            val enableModifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .testTag("onboarding_hianime_enable_button")
            if (selectedEnabled) {
                Button(
                    onClick = { applyChoice(true) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = enableModifier
                ) {
                    Text(
                        text = "Enable HiAnime",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.22f)
                    ) {
                        Text(
                            text = "Recommended",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            } else {
                FilledTonalButton(
                    onClick = { applyChoice(true) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = enableModifier
                ) {
                    Text(
                        text = "Enable HiAnime",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "Recommended",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Secondary option
            val disableModifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("onboarding_hianime_disable_button")
            if (!selectedEnabled) {
                FilledTonalButton(
                    onClick = { applyChoice(false) },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    modifier = disableModifier
                ) {
                    Text(
                        text = "Keep HiAnime disabled",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            } else {
                OutlinedButton(
                    onClick = { applyChoice(false) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = disableModifier
                ) {
                    Text(
                        text = "Keep HiAnime disabled",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            Text(
                text = if (isReplay) {
                    "Preview only: replaying the tour will not change your saved HiAnime setting in Settings."
                } else if (selectedEnabled) {
                    "HiAnime is enabled. It will load alongside Miruro in Home and Search."
                } else {
                    "HiAnime stays off. Ani-Core will skip HiAnime requests and hide its sections and filters."
                },
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun AetherOnboardingExtras(
    isReplay: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val networkManager = remember(context) { AniCoreNetworkManager.getInstance(context) }
    val showVpnQuickAccess by networkManager.showVpnQuickAccess.collectAsState()
    val aether = DonationCatalog.aetherProject
    var showDonations by remember { mutableStateOf(false) }
    var replayPreviewSelection by remember { mutableStateOf<Boolean?>(null) }
    val selectedVisible = if (isReplay) (replayPreviewSelection ?: showVpnQuickAccess) else showVpnQuickAccess

    fun openExternalUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, "Unable to open link", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // VPN Quick Access choice card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Would you like to keep VPN quick access visible inside Ani-Core?",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val keepSelected = selectedVisible
                    if (keepSelected) {
                        Button(
                            onClick = {
                                if (isReplay) {
                                    replayPreviewSelection = true
                                } else {
                                    networkManager.setShowVpnQuickAccess(true)
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("aether_vpn_keep_visible_button")
                        ) {
                            Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Keep Visible", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                if (isReplay) {
                                    replayPreviewSelection = true
                                } else {
                                    networkManager.setShowVpnQuickAccess(true)
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("aether_vpn_keep_visible_button")
                        ) {
                            Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Keep Visible", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }

                    val hideSelected = !selectedVisible
                    if (hideSelected) {
                        FilledTonalButton(
                            onClick = {
                                if (isReplay) {
                                    replayPreviewSelection = false
                                } else {
                                    networkManager.setShowVpnQuickAccess(false)
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("aether_vpn_not_now_button")
                        ) {
                            Icon(Icons.Rounded.VisibilityOff, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Not Now", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                if (isReplay) {
                                    replayPreviewSelection = false
                                } else {
                                    networkManager.setShowVpnQuickAccess(false)
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("aether_vpn_not_now_button")
                        ) {
                            Icon(Icons.Rounded.VisibilityOff, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Not Now", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
                Text(
                    text = if (isReplay) {
                        "Preview only: replaying the tour will not change your saved VPN quick-access setting in Settings."
                    } else {
                        "Controls overlay visibility only. Hiding never disconnects an active VPN; full VPN controls remain in Settings."
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Official GitHub & Telegram links (only verified links from DonationCatalog.aetherProject)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            aether.links.forEachIndexed { idx, link ->
                val shortLabel = if (link.url.contains("github.com", ignoreCase = true)) {
                    "GitHub"
                } else {
                    "Telegram"
                }
                OutlinedButton(
                    onClick = { openExternalUrl(link.url) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag(if (idx == 0) "aether_github_link" else "aether_telegram_link")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = link.label,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(shortLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }

        // Optional expandable verified donation section
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    onClick = { showDonations = !showDonations },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("aether_donations_toggle")
                ) {
                    Text(
                        text = "Optional: Support Aether (CluvexStudio)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = if (showDonations) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (showDonations) "Hide donation addresses" else "Show donation addresses",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                AnimatedVisibility(visible = showDonations) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        aether.addresses.forEach { entry ->
                            DonationAddressRow(
                                cryptoName = entry.symbol,
                                networkLabel = entry.networkLabel,
                                address = entry.address,
                                copyButtonTestTag = "onboarding_copy_aether_${entry.symbol.lowercase()}",
                                onCopied = { symbol ->
                                    Toast.makeText(context, "$symbol address copied", Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

