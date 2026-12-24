package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.ui.components.design.LocalHazeState
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.models.AnimeItem
import com.example.data.models.PlaybackStream
import com.example.data.repository.AnimeRepository
import com.example.ui.components.AnimekoNavigationBar
import com.example.ui.components.AnimekoNavigationRail
import com.example.ui.components.AnimekoTopAppBar
import com.example.ui.components.FloatingVpnIndicator
import com.example.ui.components.Media3PlayerView
import com.example.ui.components.NavTab
import com.example.ui.screens.DetailScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.MyListsScreen
import com.example.ui.screens.ReleaseCalendarScreen
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AniCoreMotion
import com.example.ui.theme.AnimekoTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.anicli.AnimeProviderManager
import com.example.data.anicli.GlobalVerificationManager
import com.example.data.anicli.MiruroFailureKind
import com.example.data.anicli.MiruroOperationType
import com.example.data.anicli.MiruroSearchException
import com.example.data.anicli.PendingMiruroOperation
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.download.DownloadManager
import com.example.network.AniCoreNetworkManager
import com.example.ui.components.EpisodeNavigationHelper
import com.example.ui.components.FloatingOverlayLayout
import com.example.ui.components.FloatingStatusOverlayStack
import com.example.ui.components.GlobalMiruroVerificationIndicator
import com.example.ui.components.MiruroVerificationDialog
import com.example.ui.onboarding.OnboardingPreferences
import com.example.ui.onboarding.OnboardingScreen
import com.example.ui.screens.SearchViewModel
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Alignment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class ActivePlayback(
    val stream: PlaybackStream,
    val title: String,
    val subtitle: String,
    val animeId: String = "",
    val episodeNumber: String = "",
    val initialPositionMs: Long = 0L,
    val isLocalFile: Boolean = false,
    val episode: EpisodeItem? = null,
    val animeTitle: String = "",
    val animeAliases: List<String> = emptyList(),
    val episodeList: List<EpisodeItem> = emptyList(),
    val coverUrl: String = "",
    val preferredQualityLabel: String? = null,
    val preferredSubtitleLabel: String? = null,
    val preferredSubtitleDelayMs: Long = 0L,
    val preferredAudioVariant: com.example.data.models.AudioVariantOption? = null,
    val offlineDownloadId: String = "",
    val offlineLocalFilePath: String = "",
    val isExplicitOfflineLaunch: Boolean = false
)

data class OpenDownloadsRequest(
    val downloadId: String = "",
    val animeId: String = "",
    val episodeNumber: String = "",
    val requestToken: Long = System.nanoTime()
)

class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_OPEN_DOWNLOADS = "com.example.action.OPEN_DOWNLOADS"
        const val EXTRA_OPEN_DOWNLOADS = "extra_open_downloads"
        const val EXTRA_DOWNLOAD_ID = "extra_download_id"
        const val EXTRA_ANIME_ID = "extra_anime_id"
        const val EXTRA_EPISODE_NUMBER = "extra_episode_number"

        fun createOpenDownloadsIntent(
            context: Context,
            downloadId: String = "",
            animeId: String = "",
            episodeNumber: String = ""
        ): Intent {
            return Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_DOWNLOADS
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_DOWNLOADS, true)
                if (downloadId.isNotBlank()) putExtra(EXTRA_DOWNLOAD_ID, downloadId)
                if (animeId.isNotBlank()) putExtra(EXTRA_ANIME_ID, animeId)
                if (episodeNumber.isNotBlank()) putExtra(EXTRA_EPISODE_NUMBER, episodeNumber)
            }
        }

        fun shouldOpenDownloads(intent: Intent?): Boolean {
            if (intent == null) return false
            return intent.action == ACTION_OPEN_DOWNLOADS ||
                intent.getBooleanExtra(EXTRA_OPEN_DOWNLOADS, false)
        }
    }

    private val repository = AnimeRepository()
    private val _openDownloadsRequestFlow = MutableStateFlow<OpenDownloadsRequest?>(null)
    val openDownloadsRequestFlow: StateFlow<OpenDownloadsRequest?> = _openDownloadsRequestFlow.asStateFlow()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AniCoreApplication.enforceEnglishLocale(newBase))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AniCoreApplication.enforceEnglishLocale(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AniCoreApplication.enforceEnglishLocale(this)
        enableEdgeToEdge()
        repository.initPersistence(applicationContext)
        handleNavigationIntent(intent)

        // Ensure obsolete UI language preference is removed if present
        getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit()
            .remove("app_language")
            .apply()

        setContent {
            val openDownloadsRequest by openDownloadsRequestFlow.collectAsState()

            val context = LocalContext.current
            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
                onResult = { /* Handled gracefully whether granted or denied */ }
            )
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        runCatching {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
            }

            // English locale is already enforced via attachBaseContext, onCreate, and onConfigurationChanged;
            // keep LocalContext as the Activity context so window/orientation/insets controllers work reliably.
            AnimekoTheme {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Ltr
                ) {
                    AnimekoApp(
                        repository = repository,
                        openDownloadsRequest = openDownloadsRequest,
                        onDownloadsRequestConsumed = {
                            _openDownloadsRequestFlow.value = null
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavigationIntent(intent)
    }

    fun handleNavigationIntent(intent: Intent?) {
        if (shouldOpenDownloads(intent)) {
            _openDownloadsRequestFlow.value = OpenDownloadsRequest(
                downloadId = intent?.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty(),
                animeId = intent?.getStringExtra(EXTRA_ANIME_ID).orEmpty(),
                episodeNumber = intent?.getStringExtra(EXTRA_EPISODE_NUMBER).orEmpty()
            )
        }
    }
}

private val AnimeItemSaver = listSaver<AnimeItem?, Any>(
    save = { item ->
        if (item == null) {
            emptyList()
        } else {
            val info = item.ratingInfo
            listOf(
                item.id,
                item.title,
                item.nativeTitle,
                item.englishTitle,
                ArrayList(item.aliases),
                item.coverUrl,
                item.rating,
                item.episodesCount,
                item.source.name,
                item.year,
                item.description,
                ArrayList(item.genres),
                item.numericId,
                info != null,
                info?.value ?: 0.0,
                info?.scale ?: 10,
                info?.source ?: "",
                info?.voteCount ?: -1,
                info?.lastUpdated ?: 0L,
                info?.isExternal ?: false
            )
        }
    },
    restore = { raw ->
        if (raw.isEmpty()) {
            null
        } else {
            @Suppress("UNCHECKED_CAST")
            val restoredRatingInfo = if (raw.size >= 20 && raw[13] as? Boolean == true) {
                val votes = (raw[17] as? Int)?.takeIf { it > 0 }
                com.example.data.models.AnimeRating.fromScore(
                    rawValue = raw[14] as? Double,
                    scale = (raw[15] as? Int) ?: 10,
                    source = (raw[16] as? String).orEmpty(),
                    voteCount = votes,
                    lastUpdated = (raw[18] as? Long) ?: 0L,
                    isExternal = (raw[19] as? Boolean) ?: false
                )
            } else {
                null
            }
            @Suppress("UNCHECKED_CAST")
            AnimeItem(
                id = raw[0] as String,
                title = raw[1] as String,
                nativeTitle = raw[2] as String,
                englishTitle = raw[3] as String,
                aliases = raw[4] as List<String>,
                coverUrl = raw[5] as String,
                rating = raw[6] as Double,
                episodesCount = raw[7] as Int,
                source = AnimeSource.fromStoredName(raw[8] as? String),
                year = raw[9] as String,
                description = raw[10] as String,
                genres = raw[11] as List<String>,
                numericId = raw[12] as String,
                ratingInfo = restoredRatingInfo
            )
        }
    }
)

@Composable
fun AnimekoApp(
    repository: AnimeRepository,
    openDownloadsRequest: OpenDownloadsRequest? = null,
    onDownloadsRequestConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloadManager = remember(context) { DownloadManager.getInstance(context) }
    val networkManager = remember(context) { AniCoreNetworkManager.getInstance(context) }
    val showVpnQuickAccess by networkManager.showVpnQuickAccess.collectAsState()
    val globalVerificationManager = remember(context) { GlobalVerificationManager.getInstance(context) }
    val globalVerificationState by globalVerificationManager.state.collectAsState()
    val globalVerificationVisible by globalVerificationManager.isIndicatorVisible.collectAsState()
    val globalVerificationError by globalVerificationManager.lastError.collectAsState()
    val showGlobalVerificationDialog by globalVerificationManager.showBrowserDialog.collectAsState()
    val globalDialogInitialUrl by globalVerificationManager.dialogInitialUrl.collectAsState()
    val globalVerificationEpoch by globalVerificationManager.verificationEpoch.collectAsState()
    var pendingEpisodeTransition by remember { mutableStateOf<Pair<EpisodeItem, ActivePlayback>?>(null) }
    var lastHandledVerificationEpoch by remember { mutableLongStateOf(globalVerificationEpoch) }
    val searchViewModel: SearchViewModel = viewModel(
        key = "main_search",
        factory = SearchViewModel.provideFactory(repository)
    )
    var currentTab by rememberSaveable {
        mutableStateOf(
            if (openDownloadsRequest != null) NavTab.SETTINGS else NavTab.HOME
        )
    }
    var previousContentTab by rememberSaveable { mutableStateOf(NavTab.HOME) }
    var initialSettingsCategory by rememberSaveable {
        mutableStateOf(
            if (openDownloadsRequest != null) {
                com.example.ui.screens.SettingsCategory.DOWNLOADS
            } else {
                com.example.ui.screens.SettingsCategory.MAIN
            }
        )
    }
    var highlightedDownloadId by rememberSaveable {
        mutableStateOf(openDownloadsRequest?.downloadId.orEmpty())
    }
    var selectedAnime by rememberSaveable(stateSaver = AnimeItemSaver) { mutableStateOf<AnimeItem?>(null) }
    var targetEpisodeNumber by rememberSaveable { mutableStateOf<String?>(null) }
    var targetResumePosition by rememberSaveable { mutableLongStateOf(0L) }
    var activePlayback by remember { mutableStateOf<ActivePlayback?>(null) }
    var episodeTransitionJob by remember { mutableStateOf<Job?>(null) }
    var episodeTransitionGeneration by remember { mutableIntStateOf(0) }
    var isTransitioningEpisode by remember { mutableStateOf(false) }
    var episodeTransitionError by remember { mutableStateOf<String?>(null) }
    var showOnboarding by remember {
        mutableStateOf(
            openDownloadsRequest == null && OnboardingPreferences.shouldShowOnboarding(context)
        )
    }
    var showAppTourReplay by remember { mutableStateOf(false) }
    val providerManager = remember(context) { AnimeProviderManager.getInstance(context) }
    var showHiAnimeMigrationPrompt by remember {
        mutableStateOf(
            openDownloadsRequest == null &&
                !showOnboarding &&
                OnboardingPreferences.shouldShowHiAnimePrompt(context, providerManager)
        )
    }

    fun cancelEpisodeTransition() {
        episodeTransitionJob?.cancel()
        episodeTransitionJob = null
        episodeTransitionGeneration++
        isTransitioningEpisode = false
        episodeTransitionError = null
        pendingEpisodeTransition = null
    }

    fun navigateToEpisode(
        targetEpisode: EpisodeItem,
        sourcePlayback: ActivePlayback
    ) {
        if (sourcePlayback.animeId.isNotBlank() &&
            targetEpisode.animeId.isNotBlank() &&
            targetEpisode.animeId != sourcePlayback.animeId
        ) {
            return
        }
        val latestPlayback = activePlayback ?: sourcePlayback
        episodeTransitionJob?.cancel()
        val requestGen = ++episodeTransitionGeneration
        isTransitioningEpisode = true
        episodeTransitionError = null

        val targetEpWithAnimeId = if (targetEpisode.animeId.isNotBlank()) {
            targetEpisode
        } else {
            targetEpisode.copy(animeId = latestPlayback.animeId)
        }
        val animeTitle = latestPlayback.animeTitle.ifBlank { latestPlayback.title }
        val targetLabel = EpisodeNavigationHelper.formatEpisodeLabel(targetEpisode)

        episodeTransitionJob = scope.launch {
            try {
                val currentVariantId = if (latestPlayback.animeId.isNotBlank()) {
                    repository.getSelectedAudioVariantId(latestPlayback.animeId)
                } else {
                    "sub"
                }
                val knownVariants = latestPlayback.stream.availableAudioVariants
                val matchedVariant = if (knownVariants.isNotEmpty()) {
                    repository.getAniCliService().matchAudioVariant(knownVariants, currentVariantId)
                } else {
                    null
                }

                // Local-first fast path: if the target episode is already downloaded locally, load immediately
                val localStream = if (latestPlayback.animeId.isNotBlank()) {
                    downloadManager.getLocalPlaybackStream(
                        animeId = latestPlayback.animeId,
                        episodeNumber = targetEpisode.number,
                        requestedAudioVariant = matchedVariant
                    )?.let { ls ->
                        if (knownVariants.isNotEmpty()) {
                            ls.copy(
                                availableAudioVariants = knownVariants,
                                selectedAudioVariant = matchedVariant ?: ls.selectedAudioVariant
                            )
                        } else {
                            ls
                        }
                    }
                } else {
                    null
                }

                val stream: PlaybackStream? = if (localStream != null) {
                    localStream
                } else {
                    withTimeoutOrNull(25_000L) {
                        repository.resolveStream(
                            episode = targetEpWithAnimeId,
                            animeTitle = animeTitle,
                            animeAliases = latestPlayback.animeAliases,
                            requestedAudioVariantId = currentVariantId,
                            persistSelection = true,
                            allowFallback = true
                        )
                    }
                }

                if (requestGen != episodeTransitionGeneration || activePlayback == null) {
                    return@launch
                }

                if (stream == null || stream.url.isBlank()) {
                    episodeTransitionError = "Unable to load $targetLabel. Check your connection and try again."
                    return@launch
                }

                val coverUrl = latestPlayback.coverUrl.ifBlank { selectedAnime?.coverUrl ?: "" }
                if (latestPlayback.animeId.isNotBlank()) {
                    repository.addToHistory(
                        com.example.data.models.HistoryItem(
                            animeId = latestPlayback.animeId,
                            title = animeTitle,
                            coverUrl = coverUrl,
                            episodeNumber = targetEpisode.number,
                            source = targetEpisode.source,
                            episodeId = targetEpisode.id,
                            episodeTitle = targetEpisode.title,
                            positionMs = 0L,
                            durationMs = 0L
                        )
                    )
                }

                val currentLatest = activePlayback ?: latestPlayback
                activePlayback = ActivePlayback(
                    stream = stream,
                    title = animeTitle,
                    subtitle = targetLabel,
                    animeId = currentLatest.animeId,
                    episodeNumber = targetEpisode.number,
                    initialPositionMs = 0L,
                    isLocalFile = stream.url.startsWith("file:", ignoreCase = true),
                    episode = targetEpWithAnimeId,
                    animeTitle = animeTitle,
                    animeAliases = currentLatest.animeAliases,
                    episodeList = currentLatest.episodeList,
                    coverUrl = coverUrl,
                    preferredQualityLabel = currentLatest.preferredQualityLabel,
                    preferredSubtitleLabel = currentLatest.preferredSubtitleLabel,
                    preferredSubtitleDelayMs = currentLatest.preferredSubtitleDelayMs
                )
            } catch (e: CancellationException) {
                throw e
            } catch (me: MiruroSearchException) {
                if (requestGen == episodeTransitionGeneration) {
                    if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                        // Keep activePlayback intact and resume the exact episode transition once verified.
                        pendingEpisodeTransition = targetEpisode to (activePlayback ?: latestPlayback)
                        episodeTransitionError = "Miruro requires browser verification to load $targetLabel."
                        globalVerificationManager.notifyChallengeDetected(
                            operation = PendingMiruroOperation(
                                id = "episode:${latestPlayback.animeId}:${targetEpisode.number}",
                                type = MiruroOperationType.PLAYBACK,
                                label = "$animeTitle • $targetLabel"
                            )
                        )
                    } else {
                        episodeTransitionError = "Failed to load $targetLabel: ${me.message ?: "Unknown error"}"
                    }
                }
            } catch (e: Exception) {
                if (requestGen == episodeTransitionGeneration) {
                    android.util.Log.e("MainActivity", "Failed to resolve episode stream", e)
                    episodeTransitionError = "Failed to load $targetLabel: ${e.message ?: "Unknown error"}"
                }
            } finally {
                if (requestGen == episodeTransitionGeneration) {
                    isTransitioningEpisode = false
                }
            }
        }
    }

    LaunchedEffect(globalVerificationEpoch) {
        if (globalVerificationEpoch > lastHandledVerificationEpoch) {
            lastHandledVerificationEpoch = globalVerificationEpoch
            val pending = pendingEpisodeTransition
            if (pending != null && activePlayback != null) {
                pendingEpisodeTransition = null
                navigateToEpisode(pending.first, activePlayback ?: pending.second)
            }
        }
    }

    LaunchedEffect(openDownloadsRequest?.requestToken) {
        if (openDownloadsRequest != null) {
            showOnboarding = false
            showAppTourReplay = false
            cancelEpisodeTransition()
            activePlayback = null
            selectedAnime = null
            targetEpisodeNumber = null
            targetResumePosition = 0L
            highlightedDownloadId = openDownloadsRequest.downloadId
            initialSettingsCategory = com.example.ui.screens.SettingsCategory.DOWNLOADS
            currentTab = NavTab.SETTINGS
            onDownloadsRequestConsumed()
        }
    }

    if (showOnboarding) {
        OnboardingScreen(
            onFinished = { showOnboarding = false },
            isReplay = false
        )
        return
    }

    if (showAppTourReplay) {
        OnboardingScreen(
            onFinished = { showAppTourReplay = false },
            isReplay = true
        )
        return
    }

    // Handle system back navigation
    BackHandler(enabled = activePlayback != null || selectedAnime != null || currentTab != NavTab.HOME) {
        when {
            activePlayback != null -> {
                cancelEpisodeTransition()
                activePlayback = null
            }
            selectedAnime != null -> {
                selectedAnime = null
                targetEpisodeNumber = null
                targetResumePosition = 0L
            }
            currentTab != NavTab.HOME -> {
                initialSettingsCategory = com.example.ui.screens.SettingsCategory.MAIN
                currentTab = NavTab.HOME
            }
        }
    }

    if (activePlayback != null) {
        val playback = activePlayback!!
        val previousEpisode = remember(playback.episodeNumber, playback.episode?.id, playback.episodeList, playback.animeId) {
            EpisodeNavigationHelper.getPreviousEpisode(
                episodes = playback.episodeList,
                currentEpisodeNumber = playback.episodeNumber,
                currentEpisodeId = playback.episode?.id.orEmpty(),
                currentAnimeId = playback.animeId
            )
        }
        val nextEpisode = remember(playback.episodeNumber, playback.episode?.id, playback.episodeList, playback.animeId) {
            EpisodeNavigationHelper.getNextEpisode(
                episodes = playback.episodeList,
                currentEpisodeNumber = playback.episodeNumber,
                currentEpisodeId = playback.episode?.id.orEmpty(),
                currentAnimeId = playback.animeId
            )
        }
        val previousEpisodeLabel = remember(previousEpisode) {
            previousEpisode?.let { EpisodeNavigationHelper.formatEpisodeLabel(it) }
        }
        val nextEpisodeLabel = remember(nextEpisode) {
            nextEpisode?.let { EpisodeNavigationHelper.formatEpisodeLabel(it) }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Media3PlayerView(
                stream = playback.stream,
                title = playback.title,
                subtitle = playback.subtitle,
                animeId = playback.animeId,
                animeTitle = playback.animeTitle.ifBlank { playback.title },
                episodeNumber = playback.episodeNumber,
                initialPositionMs = playback.initialPositionMs,
                selectedAudioVariant = playback.preferredAudioVariant ?: playback.stream.selectedAudioVariant,
                offlineLocalFilePath = playback.offlineLocalFilePath,
                isExplicitOfflineLaunch = playback.isExplicitOfflineLaunch,
                initialQualityLabel = playback.preferredQualityLabel,
                initialSubtitleLabel = playback.preferredSubtitleLabel,
                initialSubtitleDelayMs = playback.preferredSubtitleDelayMs,
                onPreferencesChanged = { qualityLabel, subtitleLabel, delayMs ->
                    activePlayback = activePlayback?.copy(
                        preferredQualityLabel = qualityLabel,
                        preferredSubtitleLabel = subtitleLabel,
                        preferredSubtitleDelayMs = delayMs
                    )
                },
                onPlaybackProgress = { posMs, durMs ->
                    if (playback.animeId.isNotBlank() && playback.episodeNumber.isNotBlank()) {
                        repository.updateProgress(
                            animeId = playback.animeId,
                            episodeNumber = playback.episodeNumber,
                            positionMs = posMs,
                            durationMs = durMs,
                            episodeId = playback.episode?.id.orEmpty()
                        )
                    }
                },
                onPlaybackCompleted = { _, durMs ->
                    if (playback.animeId.isNotBlank() && playback.episodeNumber.isNotBlank()) {
                        val completedSource = playback.episode?.source ?: when {
                            playback.animeId.startsWith("miruro:") -> com.example.data.models.AnimeSource.MIRURO
                            playback.animeId.startsWith("anicli_") -> com.example.data.models.AnimeSource.ANI_CLI
                            else -> com.example.data.models.AnimeSource.ANIMEKO
                        }
                        repository.markEpisodeCompleted(
                            animeId = playback.animeId,
                            episodeNumber = playback.episodeNumber,
                            durationMs = durMs,
                            episodeId = playback.episode?.id.orEmpty(),
                            title = playback.animeTitle.ifBlank { playback.title },
                            coverUrl = playback.coverUrl,
                            source = completedSource,
                            episodeTitle = playback.subtitle
                        )
                    }
                },
                onResolveAudioVariantStream = { variant ->
                    if (playback.animeId.isNotBlank() && playback.episodeNumber.isNotBlank()) {
                        val localVariantStream = downloadManager.getLocalPlaybackStream(
                            animeId = playback.animeId,
                            episodeNumber = playback.episodeNumber,
                            requestedAudioVariant = variant
                        )
                        if (localVariantStream != null) {
                            val mergedVariants = (playback.stream.availableAudioVariants +
                                downloadManager.buildAvailableOfflineAudioVariants(playback.animeId, playback.episodeNumber))
                                .distinctBy { it.id.lowercase() }
                            return@Media3PlayerView localVariantStream.copy(
                                availableAudioVariants = mergedVariants.ifEmpty { localVariantStream.availableAudioVariants },
                                selectedAudioVariant = localVariantStream.selectedAudioVariant ?: variant
                            )
                        }
                    }
                    val ep = playback.episode ?: EpisodeItem(
                        id = playback.episodeNumber,
                        number = playback.episodeNumber,
                        title = playback.subtitle,
                        source = when {
                            playback.animeId.startsWith("miruro:") -> com.example.data.models.AnimeSource.MIRURO
                            playback.animeId.startsWith("anicli_") -> com.example.data.models.AnimeSource.ANI_CLI
                            else -> com.example.data.models.AnimeSource.ANIMEKO
                        },
                        animeId = playback.animeId,
                        animeTitle = playback.animeTitle.ifBlank { playback.title },
                        animeAliases = playback.animeAliases
                    )
                    repository.resolveStream(
                        episode = ep.copy(animeId = playback.animeId),
                        animeTitle = playback.animeTitle.ifBlank { playback.title },
                        animeAliases = playback.animeAliases,
                        requestedAudioVariantId = variant.id,
                        persistSelection = true,
                        allowFallback = false
                    )
                },
                onAudioVariantSelected = { variant, _ ->
                    if (playback.animeId.isNotBlank()) {
                        repository.setSelectedAudioVariantId(playback.animeId, variant.id)
                    }
                },
                hasEpisodeNavigation = playback.episodeList.size > 1,
                previousEpisodeLabel = previousEpisodeLabel,
                onPreviousEpisode = if (previousEpisode != null) {
                    { navigateToEpisode(previousEpisode, playback) }
                } else {
                    null
                },
                nextEpisodeLabel = nextEpisodeLabel,
                onNextEpisode = if (nextEpisode != null) {
                    { navigateToEpisode(nextEpisode, playback) }
                } else {
                    null
                },
                isEpisodeTransitioning = isTransitioningEpisode,
                episodeTransitionError = episodeTransitionError,
                onDismissEpisodeTransitionError = { episodeTransitionError = null },
                onBack = {
                    cancelEpisodeTransition()
                    activePlayback = null
                }
            )

            FloatingStatusOverlayStack(
                bottomMargin = FloatingOverlayLayout.BottomMarginNoBar,
                modifier = Modifier.align(Alignment.BottomEnd)
            ) {
                GlobalMiruroVerificationIndicator(
                    state = globalVerificationState,
                    isVisible = globalVerificationVisible,
                    lastError = globalVerificationError,
                    onOpenVerification = { globalVerificationManager.requestVerificationIfNeeded() },
                    onRetry = { globalVerificationManager.retryVerification() }
                )
            }
        }
    } else {
        Box(modifier = Modifier.fillMaxSize()) {
            if (selectedAnime != null) {
                DetailScreen(
                    anime = selectedAnime!!,
                    repository = repository,
                    targetEpisodeNumber = targetEpisodeNumber,
                    targetResumePosition = targetResumePosition,
                    onTargetConsumed = {
                        targetEpisodeNumber = null
                        targetResumePosition = 0L
                    },
                    onBack = {
                        selectedAnime = null
                        targetEpisodeNumber = null
                        targetResumePosition = 0L
                    },
                    onPlayStream = { stream, epNumber, epTitle, resumePosition ->
                        cancelEpisodeTransition()
                        val isLocal = stream.url.startsWith("file:", ignoreCase = true)
                        val localPath = if (isLocal) {
                            runCatching { java.io.File(java.net.URI(stream.url)).absolutePath }.getOrDefault("")
                        } else {
                            ""
                        }
                        val preferredQuality = if (isLocal) {
                            val h = com.example.download.model.EpisodeLocalInventory.extractHeight(stream.quality)
                            if (h > 0) "${h}p" else "Auto"
                        } else {
                            null
                        }
                        activePlayback = ActivePlayback(
                            stream = stream,
                            title = selectedAnime!!.title,
                            subtitle = epTitle,
                            animeId = selectedAnime!!.id,
                            episodeNumber = epNumber,
                            initialPositionMs = resumePosition,
                            isLocalFile = isLocal,
                            animeTitle = selectedAnime!!.title,
                            animeAliases = selectedAnime!!.aliases,
                            coverUrl = selectedAnime!!.coverUrl,
                            preferredQualityLabel = preferredQuality,
                            preferredAudioVariant = stream.selectedAudioVariant,
                            offlineLocalFilePath = localPath
                        )
                    },
                    onPlayEpisodeWithStream = { ep, stream, resumePosition, allEpisodes ->
                        cancelEpisodeTransition()
                        val normalizedEpisodes = EpisodeNavigationHelper.normalizeChronologicalOrder(
                            episodes = allEpisodes,
                            currentAnimeId = selectedAnime!!.id
                        )
                        val isLocal = stream.url.startsWith("file:", ignoreCase = true)
                        val localPath = if (isLocal) {
                            runCatching { java.io.File(java.net.URI(stream.url)).absolutePath }.getOrDefault("")
                        } else {
                            ""
                        }
                        val preferredQuality = if (isLocal) {
                            val h = com.example.download.model.EpisodeLocalInventory.extractHeight(stream.quality)
                            if (h > 0) "${h}p" else "Auto"
                        } else {
                            null
                        }
                        activePlayback = ActivePlayback(
                            stream = stream,
                            title = selectedAnime!!.title,
                            subtitle = ep.title.ifBlank { "Episode ${ep.number}" },
                            animeId = selectedAnime!!.id,
                            episodeNumber = ep.number,
                            initialPositionMs = resumePosition,
                            isLocalFile = isLocal,
                            episode = ep.copy(animeId = selectedAnime!!.id),
                            animeTitle = selectedAnime!!.title,
                            animeAliases = selectedAnime!!.aliases,
                            episodeList = normalizedEpisodes,
                            coverUrl = selectedAnime!!.coverUrl,
                            preferredQualityLabel = preferredQuality,
                            preferredAudioVariant = stream.selectedAudioVariant,
                            offlineLocalFilePath = localPath
                        )
                    }
                )

                FloatingStatusOverlayStack(
                    bottomMargin = FloatingOverlayLayout.BottomMarginNoBar,
                    modifier = Modifier.align(Alignment.BottomEnd)
                ) {
                    GlobalMiruroVerificationIndicator(
                        state = globalVerificationState,
                        isVisible = globalVerificationVisible,
                        lastError = globalVerificationError,
                        onOpenVerification = { globalVerificationManager.requestVerificationIfNeeded() },
                        onRetry = { globalVerificationManager.retryVerification() }
                    )
                }
            } else {
                val openSettingsWith: (com.example.ui.screens.SettingsCategory) -> Unit = { category ->
                    if (currentTab != NavTab.SETTINGS) {
                        previousContentTab = currentTab
                    }
                    initialSettingsCategory = category
                    currentTab = NavTab.SETTINGS
                }

                BackHandler(enabled = currentTab == NavTab.SETTINGS && selectedAnime == null) {
                    currentTab = previousContentTab
                }

                val hazeState = remember { HazeState() }
                CompositionLocalProvider(
                    LocalHazeState provides hazeState
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val useRail = maxWidth >= 600.dp && currentTab != NavTab.SETTINGS
                        val showBottomBar = !useRail && currentTab != NavTab.SETTINGS
                        val showTopBar = currentTab == NavTab.HOME ||
                            currentTab == NavTab.CALENDAR ||
                            currentTab == NavTab.MY_LISTS
                        val topBarTitle = when (currentTab) {
                            NavTab.CALENDAR -> "Schedule"
                            NavTab.MY_LISTS -> "My Lists"
                            else -> "Ani-Core"
                        }

                        Row(modifier = Modifier.fillMaxSize()) {
                            if (useRail) {
                                AnimekoNavigationRail(
                                    currentTab = currentTab,
                                    onTabSelected = { tab ->
                                        previousContentTab = tab
                                        currentTab = tab
                                    }
                                )
                            }

                            Scaffold(
                                modifier = Modifier.weight(1f),
                                containerColor = MaterialTheme.colorScheme.background,
                                topBar = {
                                    if (showTopBar) {
                                        AnimekoTopAppBar(
                                            title = topBarTitle,
                                            onDownloadsClick = {
                                                openSettingsWith(com.example.ui.screens.SettingsCategory.DOWNLOADS)
                                            },
                                            onSettingsClick = {
                                                openSettingsWith(com.example.ui.screens.SettingsCategory.MAIN)
                                            }
                                        )
                                    }
                                },
                                bottomBar = {
                                    if (showBottomBar) {
                                        AnimekoNavigationBar(
                                            currentTab = currentTab,
                                            onTabSelected = { tab ->
                                                previousContentTab = tab
                                                currentTab = tab
                                            }
                                        )
                                    }
                                }
                            ) { paddingValues ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(top = if (showTopBar) paddingValues.calculateTopPadding() else 0.dp)
                                        .hazeSource(state = hazeState)
                                ) {
                                    AnimatedContent(
                                        targetState = currentTab,
                                        transitionSpec = {
                                            val isSettingsTransition =
                                                targetState == NavTab.SETTINGS || initialState == NavTab.SETTINGS
                                            if (isSettingsTransition) {
                                                if (targetState == NavTab.SETTINGS) {
                                                    (slideInHorizontally(AniCoreMotion.slideOffsetSpring()) { it / 4 } +
                                                        fadeIn(AniCoreMotion.fastTween())) togetherWith
                                                        fadeOut(AniCoreMotion.fastTween())
                                                } else {
                                                    fadeIn(AniCoreMotion.fastTween()) togetherWith
                                                        (slideOutHorizontally(AniCoreMotion.slideOffsetSpring()) { it / 4 } +
                                                            fadeOut(AniCoreMotion.fastTween()))
                                                }
                                            } else {
                                                val forward = targetState.ordinal > initialState.ordinal
                                                val dir = if (forward) 1 else -1
                                                (slideInHorizontally(AniCoreMotion.slideOffsetSpring()) { dir * (it / 8) } +
                                                    fadeIn(AniCoreMotion.fastTween())) togetherWith
                                                    (slideOutHorizontally(AniCoreMotion.slideOffsetSpring()) { -dir * (it / 8) } +
                                                        fadeOut(AniCoreMotion.fastTween()))
                                            }
                                        },
                                        label = "tab_switch"
                                    ) { tab ->
                                        when (tab) {
                                            NavTab.HOME -> HomeScreen(
                                                repository = repository,
                                                onAnimeClick = {
                                                    targetEpisodeNumber = null
                                                    targetResumePosition = 0L
                                                    selectedAnime = it
                                                },
                                                onContinueWatchingClick = { entry ->
                                                    targetEpisodeNumber = null
                                                    targetResumePosition = 0L
                                                    selectedAnime = AnimeItem(
                                                        id = entry.animeId,
                                                        title = entry.title,
                                                        coverUrl = entry.coverUrl,
                                                        source = entry.source
                                                    )
                                                }
                                            )
                                            NavTab.CALENDAR -> ReleaseCalendarScreen(
                                                animeRepository = repository,
                                                onAnimeClick = { animeItem ->
                                                    targetEpisodeNumber = null
                                                    targetResumePosition = 0L
                                                    selectedAnime = animeItem
                                                }
                                            )
                                            NavTab.MY_LISTS -> MyListsScreen(
                                                onAnimeClick = { animeItem ->
                                                    targetEpisodeNumber = null
                                                    targetResumePosition = 0L
                                                    selectedAnime = animeItem
                                                }
                                            )
                                            NavTab.SEARCH -> SearchScreen(
                                                repository = repository,
                                                viewModel = searchViewModel,
                                                onOpenDownloads = {
                                                    openSettingsWith(com.example.ui.screens.SettingsCategory.DOWNLOADS)
                                                },
                                                onOpenSettings = {
                                                    openSettingsWith(com.example.ui.screens.SettingsCategory.MAIN)
                                                },
                                                onAnimeClick = {
                                                    targetEpisodeNumber = null
                                                    targetResumePosition = 0L
                                                    selectedAnime = it
                                                },
                                                useGlobalVerificationHost = true
                                            )
                                            NavTab.SETTINGS -> SettingsScreen(
                                                initialCategory = initialSettingsCategory,
                                                highlightedDownloadId = highlightedDownloadId,
                                                onBackToApp = { currentTab = previousContentTab },
                                                onOpenAppTour = { showAppTourReplay = true },
                                                onPlayStream = { stream, epNumber, epTitle ->
                                                    activePlayback = ActivePlayback(
                                                        stream = stream,
                                                        title = epTitle,
                                                        subtitle = epNumber,
                                                        episodeNumber = epNumber,
                                                        isLocalFile = true
                                                    )
                                                },
                                                onPlayDownloadedRecord = { record, stream ->
                                                    val ready = downloadManager.resolveOfflinePlaybackForRecord(record.downloadId)
                                                        as? DownloadManager.OfflinePlaybackLaunchResult.Ready
                                                    val effectiveRecord = ready?.record ?: record
                                                    val effectiveStream = ready?.stream ?: stream
                                                    val baseQualityLabel = ready?.baseQualityLabel ?: run {
                                                        val h = com.example.download.model.EpisodeLocalInventory.extractHeight(effectiveRecord.quality)
                                                        if (h > 0) "${h}p" else "Auto"
                                                    }
                                                    val preferredSub = ready?.preferredSubtitleLabel ?: when {
                                                        effectiveRecord.selectedSubtitleLang.equals("none", ignoreCase = true) -> "Off"
                                                        effectiveRecord.selectedSubtitleLabel.isNotBlank() &&
                                                            !effectiveRecord.selectedSubtitleLabel.equals("None", ignoreCase = true) ->
                                                            effectiveRecord.selectedSubtitleLabel
                                                        else -> null
                                                    }
                                                    val sourceEnum = com.example.data.models.AnimeSource.fromProviderLabel(effectiveRecord.provider)
                                                    val savedPos = repository.getSavedPosition(
                                                        animeId = effectiveRecord.animeId,
                                                        episodeNumber = effectiveRecord.episodeNumber,
                                                        episodeId = effectiveRecord.episodeId,
                                                        source = sourceEnum,
                                                        animeTitle = effectiveRecord.animeTitle
                                                    )
                                                    val epLabel = effectiveRecord.episodeTitle.ifBlank { "Episode ${effectiveRecord.episodeNumber}" }
                                                    repository.addToHistory(
                                                        com.example.data.models.HistoryItem(
                                                            animeId = effectiveRecord.animeId,
                                                            title = effectiveRecord.animeTitle,
                                                            coverUrl = effectiveRecord.animeCoverUrl,
                                                            episodeNumber = effectiveRecord.episodeNumber,
                                                            source = sourceEnum,
                                                            episodeId = effectiveRecord.episodeId,
                                                            episodeTitle = epLabel,
                                                            positionMs = savedPos
                                                        )
                                                    )
                                                    val offlineEpisode = EpisodeItem(
                                                        id = effectiveRecord.episodeId.ifBlank { effectiveRecord.episodeNumber },
                                                        number = effectiveRecord.episodeNumber,
                                                        title = epLabel,
                                                        source = sourceEnum,
                                                        animeId = effectiveRecord.animeId,
                                                        animeTitle = effectiveRecord.animeTitle
                                                    )
                                                    activePlayback = ActivePlayback(
                                                        stream = effectiveStream,
                                                        title = effectiveRecord.animeTitle,
                                                        subtitle = epLabel,
                                                        animeId = effectiveRecord.animeId,
                                                        episodeNumber = effectiveRecord.episodeNumber,
                                                        initialPositionMs = savedPos,
                                                        isLocalFile = true,
                                                        episode = offlineEpisode,
                                                        animeTitle = effectiveRecord.animeTitle,
                                                        coverUrl = effectiveRecord.animeCoverUrl,
                                                        preferredQualityLabel = baseQualityLabel,
                                                        preferredSubtitleLabel = preferredSub,
                                                        preferredAudioVariant = effectiveStream.selectedAudioVariant,
                                                        offlineDownloadId = effectiveRecord.downloadId,
                                                        offlineLocalFilePath = effectiveRecord.filePath,
                                                        isExplicitOfflineLaunch = true
                                                    )
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Shared bottom-right overlay stack: Miruro verification pill above Floating VPN Indicator
                        FloatingStatusOverlayStack(
                            bottomMargin = if (showBottomBar) {
                                FloatingOverlayLayout.BottomMarginWithBar
                            } else {
                                FloatingOverlayLayout.BottomMarginNoBar
                            },
                            modifier = Modifier.align(Alignment.BottomEnd)
                        ) {
                            GlobalMiruroVerificationIndicator(
                                state = globalVerificationState,
                                isVisible = globalVerificationVisible,
                                lastError = globalVerificationError,
                                onOpenVerification = { globalVerificationManager.requestVerificationIfNeeded() },
                                onRetry = { globalVerificationManager.retryVerification() }
                            )

                            if (showVpnQuickAccess && currentTab != NavTab.SETTINGS) {
                                FloatingVpnIndicator(
                                    onOpenVpnSettings = {
                                        selectedAnime = null
                                        openSettingsWith(com.example.ui.screens.SettingsCategory.VPN_NETWORK)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // One-time HiAnime provider prompt for returning users upgrading from earlier versions
    if (showHiAnimeMigrationPrompt) {
        AlertDialog(
            onDismissRequest = {
                OnboardingPreferences.markHiAnimePromptHandled(context)
                showHiAnimeMigrationPrompt = false
            },
            title = {
                Text(
                    text = "Add HiAnime provider?",
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = "HiAnime is an optional additional anime provider you can enable alongside Miruro in Home, Search, and filters. Miruro stays your primary Home provider either way, and you can change this anytime in Settings."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        providerManager.setHiAnimeEnabled(true)
                        OnboardingPreferences.markHiAnimePromptHandled(context)
                        showHiAnimeMigrationPrompt = false
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("migration_hianime_enable_button")
                ) {
                    Text("Enable HiAnime", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.22f)
                    ) {
                        Text(
                            text = "Recommended",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        providerManager.setHiAnimeEnabled(false)
                        OnboardingPreferences.markHiAnimePromptHandled(context)
                        showHiAnimeMigrationPrompt = false
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("migration_hianime_disable_button")
                ) {
                    Text("Keep disabled")
                }
            },
            modifier = Modifier.testTag("migration_hianime_dialog")
        )
    }

    // Single app-level Miruro GeckoView verification dialog (shared by Home, Search, Details, Player)
    if (showGlobalVerificationDialog) {
        MiruroVerificationDialog(
            geckoManager = repository.getMiruroGeckoManager(),
            initialUrl = globalDialogInitialUrl,
            onVerified = { globalVerificationManager.onManualVerificationSucceeded() },
            onCancel = { globalVerificationManager.onManualVerificationCancelled() }
        )
    }
}
