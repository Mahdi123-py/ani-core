package com.example.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.CoreVersionInfo
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassTopBar

private data class HelpSectionMeta(
    val id: String,
    val title: String,
    val subtitle: String,
    val searchKeywords: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpSettingsPage(
    onBack: () -> Unit,
    onOpenAppTour: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uriHandler = LocalUriHandler.current
    var searchQuery by remember { mutableStateOf("") }

    val sections = remember {
        listOf(
            HelpSectionMeta(
                id = "getting_started",
                title = "Getting Started",
                subtitle = "Navigation, Continue Watching, lists & App Tour",
                searchKeywords = "welcome home calendar search settings continue watching favorites custom lists tour onboarding start"
            ),
            HelpSectionMeta(
                id = "anime_providers",
                title = "Anime Providers",
                subtitle = "Miruro (default), Animeko catalog & optional HiAnime",
                searchKeywords = "miruro animeko bangumi hianime legacy source provider search ratings synopsis description"
            ),
            HelpSectionMeta(
                id = "browser_verification",
                title = "Browser Verification",
                subtitle = "Mozilla GeckoView checks for Miruro & clearing site data",
                searchKeywords = "geckoview cloudflare verification browser popup challenge 403 session expired cookies clear data"
            ),
            HelpSectionMeta(
                id = "player_controls",
                title = "Player and Subtitles",
                subtitle = "Playback, Audio/Dub, subtitle delay, styling & Auto Next",
                searchKeywords = "video player media3 exoplayer fullscreen rotation audio dub quality subtitles delay cc auto next countdown seek keep awake"
            ),
            HelpSectionMeta(
                id = "downloads",
                title = "Downloads",
                subtitle = "Background queue, pause/resume, Wi-Fi Only & storage folder",
                searchKeywords = "offline download queue pause resume cancel retry wifi folder storage sidecar subtitles anicore"
            ),
            HelpSectionMeta(
                id = "ai_translation",
                title = "AI Subtitle Translation",
                subtitle = "Google AI Studio setup, NVIDIA NIM, custom endpoints & cache",
                searchKeywords = "ai studio gemini api key translate subtitle nvidia nim openai compatible model discovery chunk cache 401 403 404 429 quota billing"
            ),
            HelpSectionMeta(
                id = "internal_vpn",
                title = "Network and Aether",
                subtitle = "Aether v${CoreVersionInfo.AETHER_VERSION}, Provider/API tunnels, scan modes & flags",
                searchKeywords = "aether vpn proxy socks5 1819 1821 psiphon warp wireguard masque quic h2 sni opener handshake-via fragment nat64 gool mim noize netstack"
            ),
            HelpSectionMeta(
                id = "troubleshooting",
                title = "Troubleshooting",
                subtitle = "Search, verification, playback, downloads, AI & tunnel fixes",
                searchKeywords = "fix error problem failed empty results blank timeout retry 403 401 404 429 buffer subtitle"
            ),
            HelpSectionMeta(
                id = "release_calendar",
                title = "Release Calendar & Countdown",
                subtitle = "Independent manual tracking of airing episodes",
                searchKeywords = "calendar schedule airing countdown independent favorites watchlists remove"
            ),
            HelpSectionMeta(
                id = "donations_info",
                title = "Donations & Developer Attribution",
                subtitle = "Separate support sections for CluvexStudio and Ani-Core",
                searchKeywords = "donate support cluvexstudio aether developer trx btc ton xmr"
            ),
            HelpSectionMeta(
                id = "core_versions",
                title = "About and Core Versions",
                subtitle = "Installed app, engine, browser, native core & library versions",
                searchKeywords = "version core build aether psiphon geckoview miruro hianime media3 okhttp room coil lottie abi arm64 x86_64 license"
            )
        )
    }

    val expandedState = remember {
        mutableStateMapOf<String, Boolean>().apply {
            sections.forEach { put(it.id, it.id == "ai_translation") }
        }
    }

    val trimmedQuery = searchQuery.trim().lowercase()
    val visibleSections = remember(trimmedQuery, sections) {
        if (trimmedQuery.isEmpty()) {
            sections
        } else {
            sections.filter {
                it.title.lowercase().contains(trimmedQuery) ||
                    it.subtitle.lowercase().contains(trimmedQuery) ||
                    it.searchKeywords.lowercase().contains(trimmedQuery)
            }
        }
    }

    val visibleIds = visibleSections.map { it.id }
    val allExpanded = visibleIds.isNotEmpty() && visibleIds.all { expandedState[it] == true }

    fun openExternalUrl(url: String) {
        runCatching { uriHandler.openUri(url) }
    }

    fun isSectionExpanded(id: String): Boolean {
        return trimmedQuery.isNotEmpty() || (expandedState[id] == true)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            GlassTopBar(
                title = "Help & User Guide",
                subtitle = "Offline docs matched to this Ani-Core build",
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("help_settings_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            val target = !allExpanded
                            sections.forEach { expandedState[it.id] = target }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("help_toggle_all_button")
                    ) {
                        Text(if (allExpanded) "Collapse All" else "Expand All")
                    }
                }
            )
        },
        modifier = modifier
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Search box (offline, instant filtering)
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                placeholder = { Text("Search Help (e.g. GeckoView, Aether, API key)") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier.testTag("help_search_clear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear search"
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("help_search_input")
            )

            // Intro overview banner
            GlassPanel(
                shape = RoundedCornerShape(16.dp),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Built offline for Ani-Core v${CoreVersionInfo.APP_VERSION} (Aether v${CoreVersionInfo.AETHER_VERSION}, GeckoView ${CoreVersionInfo.GECKOVIEW_VERSION.substringBefore('.')}). No network request is needed to read this guide.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = 17.sp
                    )
                }
            }

            if (visibleSections.isEmpty()) {
                GlassPanel(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("help_empty_search_state")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "No matching help topics",
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Try searching for Miruro, GeckoView, subtitles, downloads, AI, or Aether.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            visibleSections.forEach { meta ->
                when (meta.id) {
                    "getting_started" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.Explore,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "Navigation Tabs",
                            detail = "Move between Home, Calendar, Search, and Settings from the bottom navigation bar (or side navigation rail on tablets)."
                        )
                        HelpBulletItem(
                            label = "Continue Watching",
                            detail = "Tapping an anime in Continue Watching opens its Detail page so you can review episodes, progress, synopsis, and ratings before resuming playback."
                        )
                        HelpBulletItem(
                            label = "Favorites & Custom Watchlists",
                            detail = "On any anime Detail page, tap Save to add or remove shows from Favorites or create custom lists."
                        )
                        if (onOpenAppTour != null) {
                            OutlinedButton(
                                onClick = onOpenAppTour,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("help_replay_app_tour_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Replay App Tour", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    "anime_providers" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.Public,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "Miruro (Default, ${CoreVersionInfo.MIRURO_ENGINE})",
                            detail = "Primary native Kotlin provider used for search, streaming, and downloads. Uses Ani-Core's embedded GeckoView session when a browser check is required."
                        )
                        HelpBulletItem(
                            label = "Animeko / Bangumi (Catalog & Metadata)",
                            detail = "Queries Bangumi (api.bgm.tv) for anime metadata, ratings, descriptions/synopsis, and airing schedule entries."
                        )
                        HelpBulletItem(
                            label = "HiAnime (Optional Legacy, ${CoreVersionInfo.HIANIME_ENGINE})",
                            detail = "Disabled by default. Toggle it under Settings -> Sources & Providers to include HiAnime as a separate section in Search without merging entries across providers."
                        )
                        HelpBulletItem(
                            label = "Metadata Consistency & Availability",
                            detail = "Ratings and descriptions are displayed whenever reliably returned by a provider or matched metadata. Results and stream availability depend on third-party sites and network conditions."
                        )
                    }

                    "browser_verification" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.VerifiedUser,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "Why verification appears",
                            detail = "Miruro may occasionally present a Cloudflare check (HTTP 403). Ani-Core opens a compact embedded Mozilla GeckoView (${CoreVersionInfo.GECKOVIEW_VERSION}) popup so you can complete it manually."
                        )
                        HelpBulletItem(
                            label = "How to complete it",
                            detail = "Wait for the check to finish inside the popup, then confirm when prompted. Ani-Core retains that verified browser session locally and runs Miruro search through it."
                        )
                        HelpBulletItem(
                            label = "Session privacy & reset",
                            detail = "Cookies and site data stay inside Ani-Core's private GeckoView profile on your device. If a session expires or behaves unexpectedly, go to Settings -> Sources & Providers -> Clear Miruro Browser Data and retry."
                        )
                    }

                    "player_controls" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.PlayArrow,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "Fullscreen, Rotation & Seek",
                            detail = "Video playback runs in immersive fullscreen powered by Media3/ExoPlayer (${CoreVersionInfo.MEDIA3_VERSION}). Tap the screen for Previous Episode, Rewind 10s, Play/Pause, Forward 10s, Next Episode, timeline scrubbing, and Landscape/Portrait lock."
                        )
                        HelpBulletItem(
                            label = "Audio / Dub & Quality",
                            detail = "Use the top overlay controls to change resolution or switch Audio / Dub tracks whenever multiple tracks are provided by the source."
                        )
                        HelpBulletItem(
                            label = "Subtitles & Timing Delay",
                            detail = "Tap Subtitles (CC) to pick a track, run AI Subtitle Translation, or adjust Subtitle Delay when captions lead or lag behind audio. Customize size, color, background, and vertical position in Settings -> Player -> Advanced Subtitle Controls."
                        )
                        HelpBulletItem(
                            label = "Playback Behavior",
                            detail = "Under Settings -> Player -> Playback Behavior you can toggle Keep Screen Awake, Save Playback Progress, and Auto Play Next Episode (shows a 10-second Play Now / Cancel countdown when an episode finishes)."
                        )
                    }

                    "downloads" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.Download,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "Starting an Offline Download",
                            detail = "On any anime Detail page, tap Download on an episode card to select video quality and optional subtitle tracks (including translated subtitles when available)."
                        )
                        HelpBulletItem(
                            label = "Background Service & Queue Tabs",
                            detail = "Downloads run in a background service with live progress and notification updates. Manage jobs in Settings -> Downloads using All, Active, Queued, Completed, and Failed tabs with Pause, Resume, Cancel, Retry, Wi-Fi Only, and concurrency options."
                        )
                        HelpBulletItem(
                            label = "Storage Location",
                            detail = "Saved videos and sidecar subtitles are stored under Downloads/AniCore/<Anime Name>/ and show a Downloaded indicator when played offline."
                        )
                    }

                    "ai_translation" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.Key,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        Text(
                            text = "Google AI Studio API Key Setup",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Google AI Studio generates personal Gemini Developer API keys. Ani-Core connects using your own key directly—no Ani-Core account or proxy server is involved. Keys are stored locally with device-backed secure storage.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 17.sp
                        )

                        HelpLinkButton(
                            label = "Open Google AI Studio (aistudio.google.com)",
                            url = "https://aistudio.google.com/",
                            onClick = { openExternalUrl("https://aistudio.google.com/") },
                            testTag = "help_link_aistudio"
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                        HelpNumberedStep(
                            number = 1,
                            title = "Sign in to Google AI Studio",
                            detail = "Open the link above and sign in with your Google account."
                        )
                        HelpNumberedStep(
                            number = 2,
                            title = "Create an API key",
                            detail = "Select Get API key -> Create API key and choose or create a Google Cloud project."
                        )
                        HelpNumberedStep(
                            number = 3,
                            title = "Configure in Ani-Core",
                            detail = "Go to Settings -> AI & Translation, open Google AI Studio, and paste your key without extra spaces."
                        )
                        HelpNumberedStep(
                            number = 4,
                            title = "Select or discover a model",
                            detail = "Default is ${CoreVersionInfo.GEMINI_DEFAULT_MODEL}. Tap Discover Models once your key is saved to list available models, or enter a custom model ID."
                        )
                        HelpNumberedStep(
                            number = 5,
                            title = "Test Connection",
                            detail = "Tap Test Connection inside the provider card to verify credentials, model availability, and network routing."
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                        Text(
                            text = "Additional Providers & Caching",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        HelpBulletItem(
                            label = "NVIDIA NIM & OpenAI-Compatible Endpoints",
                            detail = "Add custom providers under Settings -> AI & Translation using NVIDIA NIM (${CoreVersionInfo.NVIDIA_NIM_ENDPOINT}) or any OpenAI-compatible Chat Completions base URL, model ID, and API key."
                        )
                        HelpBulletItem(
                            label = "Chunked Translation & Local Cache",
                            detail = "Subtitles are translated in chunks with live progress and retry recovery—completed chunks are kept if a request is cancelled or rate-limited. Finished translations are cached locally for instant offline reuse without spending extra quota."
                        )

                        // Security Warning Card
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Security,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = "Keep Your API Key Private",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = "Never share your API key publicly or include it in screenshots. If a key is exposed, revoke or delete it immediately in your provider's dashboard.",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        lineHeight = 16.sp
                                    )
                                }
                            }
                        }

                        // Quota & Billing Note
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "Quotas & Billing Note",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = "External AI translation providers are not bundled with Ani-Core. Free-tier availability, rate limits, and token pricing depend on each provider's current policies and your account.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 16.sp
                                )
                                HelpLinkButton(
                                    label = "View Gemini API Rate Limits & Quotas",
                                    url = "https://ai.google.dev/gemini-api/docs/rate-limits",
                                    onClick = { openExternalUrl("https://ai.google.dev/gemini-api/docs/rate-limits") },
                                    testTag = "help_link_gemini_limits"
                                )
                            }
                        }
                    }

                    "internal_vpn" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.VpnKey,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "Provider Tunnel (127.0.0.1:${CoreVersionInfo.PROVIDER_TUNNEL_PORT})",
                            detail = "Optional app-local SOCKS5 tunnel powered by Aether v${CoreVersionInfo.AETHER_VERSION} (libaether.so) — no system-wide Android VPN permission required. Routes provider HTTP, subtitles, and Media3/OkHttpDataSource video streams."
                        )
                        HelpBulletItem(
                            label = "API Tunnel (127.0.0.1:${CoreVersionInfo.API_TUNNEL_PORT})",
                            detail = "Chains Psiphon-over-WARP for AI translation endpoints when direct AI API access is restricted. If unavailable, API requests fall back to the Provider Tunnel."
                        )
                        HelpBulletItem(
                            label = "5 Edge Scan Modes",
                            detail = "Choose Balanced, Turbo, Thorough, Verified, or Ironclad depending on network filtering. When Advanced Mode is active, it uses the scan mode set inside Advanced Aether Settings."
                        )
                        HelpBulletItem(
                            label = "Verified Aether v${CoreVersionInfo.AETHER_VERSION} Capabilities",
                            detail = "Supports WireGuard, MASQUE (QUIC / HTTP-2), TLS SNI override (--masque-sni), HTTP/3 flow openers (--opener: auto, stun, quic-v2), helper handshake routing (--handshake-via), traffic shaping (--noize), TLS ClientHello fragmentation (--fragment — omitting it disables fragmentation), gool nested hops with NAT64 (${CoreVersionInfo.SUPPORTED_NAT64_COUNTRIES.joinToString(", ")}), MASQUE-in-MASQUE (--mim), and TCP netstack buffers."
                        )
                        HelpBulletItem(
                            label = "No Guarantees & Native Helper Note",
                            detail = "Effectiveness depends on local network policies and upstream Cloudflare/endpoint availability. The bundled libpsiphon.so binary reports Go toolchain go1.26.11 without an embedded upstream release tag."
                        )
                    }

                    "troubleshooting" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.Build,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "Provider search fails or returns empty results",
                            detail = "Check your internet connection, try toggling Internal VPN (Provider Tunnel) if sources are filtered on your network, or verify whether Miruro requires a browser check."
                        )
                        HelpBulletItem(
                            label = "Miruro verification fails or loops",
                            detail = "Ensure the check completes fully in the GeckoView popup before confirming. If it keeps failing, go to Settings -> Sources & Providers -> Clear Miruro Browser Data and retry."
                        )
                        HelpBulletItem(
                            label = "Playback errors or missing subtitles",
                            detail = "Switch stream quality or audio track if available. If captions are out of sync, open Subtitles (CC) and adjust Subtitle Delay. If a stream stalls behind a tunnel, try switching Edge Scan Mode in VPN & Network."
                        )
                        HelpBulletItem(
                            label = "Interrupted downloads",
                            detail = "Check the Failed or Active tab in Settings -> Downloads, verify Wi-Fi Only isn't blocking mobile data, confirm storage space, and tap Retry."
                        )
                        HelpBulletItem(
                            label = "AI translation errors (401 / 403 / 404 / 429)",
                            detail = "401: invalid or revoked API key — recopy cleanly. 403: region/permission block — try API Tunnel in VPN & Network. 404: retired model ID — run Discover Models or pick ${CoreVersionInfo.GEMINI_DEFAULT_MODEL}. 429: rate/quota limit — wait and retry; completed chunks stay saved."
                        )
                        HelpBulletItem(
                            label = "Aether tunnel connection failures",
                            detail = "Open Settings -> VPN & Network -> Connection & Core Logs (Aether Core tab) to inspect libaether.so output. Switch Edge Scan Mode (e.g., Thorough or Ironclad) or disable overrides in Advanced Aether Settings and tap Retry."
                        )
                    }

                    "release_calendar" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.CalendarMonth,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "Explicit Manual Tracking",
                            detail = "Use the Calendar tab to follow upcoming airing episodes and countdown timers for anime you explicitly add."
                        )
                        HelpBulletItem(
                            label = "Independent from Favorites & Watchlists",
                            detail = "Adding or removing an anime in Favorites or custom lists never modifies your Release Calendar automatically. Use Add Anime in Calendar or Add to Release Calendar on an anime's Detail page."
                        )
                        HelpBulletItem(
                            label = "Removing Entries Safely",
                            detail = "Removing an item from Release Calendar keeps your Favorites, custom lists, and watch history untouched."
                        )
                    }

                    "donations_info" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.Favorite,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        HelpBulletItem(
                            label = "CluvexStudio — Aether Project",
                            detail = "Lists the verified official Aether project addresses (TRX, BTC, TON) and links to the upstream repository and community."
                        )
                        HelpBulletItem(
                            label = "A man from somewhere — AniCore Developer",
                            detail = "Kept strictly separate from upstream Aether attribution. Lists verified developer donation addresses (TRX, BTC, TON, XMR) under Settings -> Donations."
                        )
                    }

                    "core_versions" -> ExpandableHelpSection(
                        meta = meta,
                        icon = Icons.Default.Info,
                        isExpanded = isSectionExpanded(meta.id),
                        onToggle = { expandedState[meta.id] = !(expandedState[meta.id] ?: false) }
                    ) {
                        CoreVersionInfo.allComponents.forEachIndexed { index, component ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = component.name,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = component.version,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Text(
                                    text = if (component.notes.isNotBlank()) "${component.role} • ${component.notes}" else component.role,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ExpandableHelpSection(
    meta: HelpSectionMeta,
    icon: ImageVector,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit
) {
    GlassPanel(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("help_section_${meta.id}")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable(onClick = onToggle)
                    .testTag("help_section_header_${meta.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = meta.title,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = meta.subtitle,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Icon(
                    imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (isExpanded) "Collapse ${meta.title}" else "Expand ${meta.title}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    content()
                }
            }
        }
    }
}

@Composable
private fun HelpNumberedStep(
    number: Int,
    title: String,
    detail: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = number.toString(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = detail,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 17.sp
            )
        }
    }
}

@Composable
private fun HelpBulletItem(
    label: String,
    detail: String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "• $label",
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = detail,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 17.sp,
            modifier = Modifier.padding(start = 10.dp)
        )
    }
}

@Composable
private fun HelpLinkButton(
    label: String,
    url: String,
    onClick: () -> Unit,
    testTag: String
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = "Open $url",
            modifier = Modifier.size(16.dp)
        )
    }
}
