package com.example.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import com.example.download.DownloadManager
import com.example.download.model.DownloadState
import com.example.ui.components.DownloadConfigDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.R
import com.example.data.anicli.GlobalVerificationManager
import com.example.data.anicli.MiruroFailureKind
import com.example.data.anicli.MiruroOperationType
import com.example.data.anicli.MiruroSearchException
import com.example.data.anicli.PendingMiruroOperation
import com.example.data.lists.AnimeListManager
import com.example.data.models.AiringStatus
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeReleaseSchedule
import com.example.data.models.AnimeSource
import com.example.data.models.AudioVariantOption
import com.example.data.models.ContinuationButtonState
import com.example.data.models.EpisodeItem
import com.example.data.models.HistoryItem
import com.example.data.models.PlaybackStream
import com.example.data.models.SchedulePrecision
import com.example.data.repository.AnimeRepository
import com.example.data.schedule.ReleaseScheduleRepository
import com.example.data.schedule.ReleaseTimeCalculator
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.alpha
import androidx.compose.material3.OutlinedTextFieldDefaults
import com.example.ui.components.EpisodeNavigationHelper
import com.example.ui.components.design.AnimeGenreChips
import com.example.ui.components.design.AnimeRatingBadge
import com.example.ui.components.design.AnimeSourceBadge
import com.example.ui.components.design.EpisodeListSkeleton
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassPillBadge
import com.example.ui.components.design.SectionHeader
import com.example.ui.components.design.pressScale
import androidx.compose.animation.animateContentSize
import androidx.compose.material3.HorizontalDivider
import com.example.ui.theme.AniCliGreen
import com.example.ui.theme.AniCoreMotion
import com.example.ui.theme.AniCoreTeal
import com.example.ui.theme.LocalGlassPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.TimeZone

enum class EpisodeSortOrder {
    OLDEST_FIRST,
    NEWEST_FIRST
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    anime: AnimeItem,
    repository: AnimeRepository,
    targetEpisodeNumber: String? = null,
    targetResumePosition: Long = 0L,
    onTargetConsumed: (() -> Unit)? = null,
    onBack: () -> Unit,
    onPlayStream: (stream: PlaybackStream, epNumber: String, epTitle: String, resumePosition: Long) -> Unit,
    onPlayEpisodeWithStream: ((episode: EpisodeItem, stream: PlaybackStream, resumePosition: Long, allEpisodes: List<EpisodeItem>) -> Unit)? = null,
    scheduleRepositoryOverride: ReleaseScheduleRepository? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var episodes by remember { mutableStateOf<List<EpisodeItem>>(emptyList()) }
    var isLoadingEpisodes by remember { mutableStateOf(true) }
    var resolvingEpId by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // Audio / Dub variant state (persisted per animeId via repository)
    var availableAudioVariants by remember(anime.id) {
        mutableStateOf(repository.getCachedAudioVariants(anime.id))
    }
    var selectedAudioVariantId by remember(anime.id) {
        mutableStateOf(repository.getSelectedAudioVariantId(anime.id))
    }
    var showAudioVariantDialog by remember { mutableStateOf(false) }

    // Episode Sort Order state (persisted)
    var sortOrder by remember {
        val saved = prefs.getString("episode_sort_order", "oldest_first")
        mutableStateOf(if (saved == "newest_first") EpisodeSortOrder.NEWEST_FIRST else EpisodeSortOrder.OLDEST_FIRST)
    }

    // Anime Lists state
    val listManager = remember { AnimeListManager.getInstance(context) }
    val userLists by listManager.listsFlow.collectAsState()
    val itemsInLists by listManager.itemsFlow.collectAsState()
    var showListDialog by remember { mutableStateOf(false) }
    var showCreateListDialog by remember { mutableStateOf(false) }
    var newListName by remember { mutableStateOf("") }

    val scheduleRepository = remember(context, scheduleRepositoryOverride) {
        scheduleRepositoryOverride ?: ReleaseScheduleRepository.getInstance(context)
    }
    val schedulesMap by scheduleRepository.schedulesFlow.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    var detailNowUtcMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var detailTimeZone by remember { mutableStateOf(TimeZone.getDefault()) }
    var isDetailResumed by remember { mutableStateOf(true) }

    DisposableEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
                detailNowUtcMillis = System.currentTimeMillis()
                detailTimeZone = TimeZone.getDefault()
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_TIME_CHANGED)
            addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isDetailResumed = true
                    detailNowUtcMillis = System.currentTimeMillis()
                    detailTimeZone = TimeZone.getDefault()
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    isDetailResumed = false
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var activeAnime by remember(anime) { mutableStateOf(anime) }
    val isTrackedInCalendar by scheduleRepository.observeIsTracked(activeAnime.id).collectAsState(initial = false)
    val animeSchedule = schedulesMap[activeAnime.id]

    val containingLists = remember(itemsInLists, activeAnime.id) {
        listManager.getListsContainingAnime(activeAnime.id)
    }

    LaunchedEffect(isDetailResumed, animeSchedule) {
        if (!isDetailResumed || animeSchedule?.precision != SchedulePrecision.EXACT_UTC_INSTANT) return@LaunchedEffect
        while (isActive) {
            val now = System.currentTimeMillis()
            detailNowUtcMillis = now
            delay(ReleaseTimeCalculator.computeNextTickerDelayMs(listOf(animeSchedule), now))
        }
    }

    val globalVerificationManager = remember(context) { GlobalVerificationManager.getInstance(context) }
    val verificationEpoch by globalVerificationManager.verificationEpoch.collectAsState()
    var detailNeedsVerification by remember(anime.id) { mutableStateOf(false) }

    LaunchedEffect(anime.id, verificationEpoch) {
        if (verificationEpoch > 0L && !detailNeedsVerification && episodes.isNotEmpty()) {
            return@LaunchedEffect
        }
        isLoadingEpisodes = true
        detailNeedsVerification = false
        val initialCleanDesc = com.example.data.anicli.AnimeDescriptionSanitizer.clean(anime.description)
        activeAnime = if (initialCleanDesc != anime.description) anime.copy(description = initialCleanDesc) else anime
        try {
            val fullAnime = repository.enrichAnimeMetadata(activeAnime)
            activeAnime = fullAnime
            launch {
                scheduleRepository.updateMetadataIfTracked(fullAnime)
                scheduleRepository.refreshSingleAnimeSchedule(fullAnime, forceRefresh = false)
            }
            val loadedEpisodes = repository.getEpisodes(anime.id, anime.source, fullAnime.title, fullAnime.aliases)
            episodes = loadedEpisodes
            repository.cacheAnimeEpisodes(fullAnime.id, loadedEpisodes)
            errorMessage = null

            if (loadedEpisodes.isNotEmpty()) {
                val firstEp = loadedEpisodes.first().let {
                    if (it.animeId.isNotBlank()) it else it.copy(animeId = fullAnime.id)
                }
                val discovered = repository.getAvailableAudioVariants(
                    animeId = fullAnime.id,
                    episode = firstEp,
                    animeTitle = fullAnime.title,
                    animeAliases = fullAnime.aliases
                )
                if (discovered.isNotEmpty()) {
                    availableAudioVariants = discovered
                    val matched = repository.getAniCliService().matchAudioVariant(discovered, selectedAudioVariantId)
                    selectedAudioVariantId = matched.id
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (me: MiruroSearchException) {
            if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                detailNeedsVerification = true
                errorMessage = "Miruro requires browser verification to load details and episodes."
                globalVerificationManager.notifyChallengeDetected(
                    operation = PendingMiruroOperation(
                        id = "details:${anime.id}",
                        type = MiruroOperationType.DETAILS,
                        label = anime.title
                    )
                )
            } else {
                errorMessage = me.message ?: "Unable to load episodes."
            }
        } catch (t: Throwable) {
            errorMessage = t.message ?: "Unable to load episodes."
        } finally {
            isLoadingEpisodes = false
        }
    }

    val activeAudioVariant = remember(availableAudioVariants, selectedAudioVariantId) {
        repository.getAniCliService().matchAudioVariant(availableAudioVariants, selectedAudioVariantId)
    }

    val episodeProgressMap by repository.episodeProgressFlow.collectAsState()
    val animeProgressList = remember(episodeProgressMap, activeAnime.id, activeAnime.title, activeAnime.source) {
        repository.getProgressForAnime(
            animeId = activeAnime.id,
            animeTitle = activeAnime.title,
            source = activeAnime.source
        )
    }

    // Deduplicated, locally sorted episodes for display
    val sortedEpisodes = remember(episodes, sortOrder, activeAnime.id) {
        val deduplicated = EpisodeNavigationHelper.deduplicateEpisodes(episodes, activeAnime.id)
        when (sortOrder) {
            EpisodeSortOrder.OLDEST_FIRST -> {
                deduplicated.sortedWith(compareBy { ep ->
                    EpisodeNavigationHelper.parseSortableEpisodeNumber(ep.number)
                })
            }
            EpisodeSortOrder.NEWEST_FIRST -> {
                deduplicated.sortedWith(compareByDescending { ep ->
                    EpisodeNavigationHelper.parseSortableEpisodeNumber(ep.number)
                })
            }
        }
    }

    // Chronological episode list (always ascending: Ep 1 -> Ep 2 -> ... -> Ep N) for Prev/Next navigation & continuation
    val chronologicalEpisodes = remember(episodes, activeAnime.id) {
        EpisodeNavigationHelper.normalizeChronologicalOrder(episodes, activeAnime.id)
    }

    val continuationState = remember(chronologicalEpisodes, animeProgressList, activeAnime.id) {
        EpisodeNavigationHelper.resolveContinuationState(
            episodes = chronologicalEpisodes,
            progressList = animeProgressList,
            animeId = activeAnime.id
        )
    }

    // Download Manager integration
    val downloadManager = remember { DownloadManager.getInstance(context) }
    val allDownloads by downloadManager.downloadsFlow.collectAsState()
    val animeDownloadsMap = remember(allDownloads, activeAnime.id) {
        allDownloads.filter { it.animeId == activeAnime.id }.associateBy { it.episodeNumber.trim() }
    }

    var downloadTargetEpisode by remember { mutableStateOf<EpisodeItem?>(null) }

    fun playEpisode(ep: EpisodeItem, requestedResumePosition: Long = -1L) {
        resolvingEpId = ep.id
        errorMessage = null
        scope.launch {
            try {
                val epWithAnimeId = if (ep.animeId.isNotBlank()) ep else ep.copy(animeId = activeAnime.id)
                val latestSelectedVariantId = repository.getSelectedAudioVariantId(activeAnime.id)
                if (latestSelectedVariantId != selectedAudioVariantId) {
                    selectedAudioVariantId = latestSelectedVariantId
                }
                val currentVariant = repository.getAniCliService()
                    .matchAudioVariant(availableAudioVariants, latestSelectedVariantId)

                val localStream = downloadManager.getLocalPlaybackStream(
                    animeId = activeAnime.id,
                    episodeNumber = ep.number,
                    requestedAudioVariant = currentVariant
                )?.let { ls ->
                    if (availableAudioVariants.isNotEmpty()) {
                        ls.copy(
                            availableAudioVariants = availableAudioVariants,
                            selectedAudioVariant = currentVariant
                        )
                    } else {
                        ls
                    }
                }

                val stream: PlaybackStream? = if (localStream != null && availableAudioVariants.size > 1) {
                    localStream
                } else {
                    val onlineResolved = repository.resolveStream(
                        episode = epWithAnimeId,
                        animeTitle = activeAnime.title,
                        animeAliases = activeAnime.aliases,
                        requestedAudioVariantId = latestSelectedVariantId
                    )
                    if (localStream != null && onlineResolved != null) {
                        localStream.copy(
                            availableAudioVariants = onlineResolved.availableAudioVariants,
                            selectedAudioVariant = onlineResolved.selectedAudioVariant ?: currentVariant
                        )
                    } else {
                        localStream ?: onlineResolved
                    }
                }

                if (stream != null) {
                    if (stream.availableAudioVariants.isNotEmpty()) {
                        availableAudioVariants = stream.availableAudioVariants
                    }
                    if (stream.selectedAudioVariant != null) {
                        selectedAudioVariantId = stream.selectedAudioVariant.id
                    }
                    val finalResumePos = if (requestedResumePosition >= 0L) {
                        requestedResumePosition
                    } else {
                        repository.getSavedPosition(
                            animeId = activeAnime.id,
                            episodeNumber = ep.number,
                            episodeId = ep.id,
                            source = activeAnime.source,
                            animeTitle = activeAnime.title
                        )
                    }
                    repository.addToHistory(
                        HistoryItem(
                            animeId = activeAnime.id,
                            title = activeAnime.title,
                            coverUrl = activeAnime.coverUrl,
                            episodeNumber = ep.number,
                            source = activeAnime.source,
                            episodeId = ep.id,
                            episodeTitle = ep.title,
                            positionMs = finalResumePos
                        )
                    )
                    if (onPlayEpisodeWithStream != null) {
                        val navList = chronologicalEpisodes.ifEmpty {
                            EpisodeNavigationHelper.normalizeChronologicalOrder(sortedEpisodes, activeAnime.id)
                        }
                        onPlayEpisodeWithStream(epWithAnimeId, stream, finalResumePos, navList)
                    } else {
                        onPlayStream(stream, ep.number, ep.title, finalResumePos)
                    }
                } else {
                    val failureDetail = if (ep.source == AnimeSource.MIRURO ||
                        activeAnime.source == AnimeSource.MIRURO ||
                        activeAnime.source == AnimeSource.ANIMEKO
                    ) {
                        repository.getLastMiruroStreamError()?.message?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                    errorMessage = if (failureDetail != null) {
                        "Could not resolve stream for ${ep.title}: $failureDetail"
                    } else {
                        "Could not resolve stream for ${ep.title}."
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (me: MiruroSearchException) {
                if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                    detailNeedsVerification = true
                    errorMessage = "Miruro requires browser verification to play ${ep.title}."
                    globalVerificationManager.notifyChallengeDetected(
                        operation = PendingMiruroOperation(
                            id = "playback:${activeAnime.id}:${ep.number}",
                            type = MiruroOperationType.PLAYBACK,
                            label = "${activeAnime.title} • Episode ${ep.number}"
                        )
                    )
                } else {
                    errorMessage = "Stream resolution error: ${me.message}"
                }
            } catch (e: Exception) {
                errorMessage = "Stream resolution error: ${e.message}"
            } finally {
                resolvingEpId = null
            }
        }
    }

    fun handleDownloadAction(ep: EpisodeItem) {
        // Always open the Download Configuration Popup so users can download additional
        // video qualities, additional subtitles, or independent subtitle tracks at any time.
        downloadTargetEpisode = ep
    }

    LaunchedEffect(episodes, targetEpisodeNumber) {
        if (!targetEpisodeNumber.isNullOrBlank() && episodes.isNotEmpty()) {
            val normTarget = targetEpisodeNumber.trim().trimStart('0')
            val matchedEp = episodes.firstOrNull {
                it.number == targetEpisodeNumber ||
                it.number.trim().trimStart('0') == normTarget
            }
            if (matchedEp != null) {
                onTargetConsumed?.invoke()
                playEpisode(matchedEp, requestedResumePosition = targetResumePosition)
            }
        }
    }

    val glass = LocalGlassPalette.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 44.dp)
        ) {
            // Adaptive Editorial Backdrop Header (works cleanly in Light & Dark Material You)
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    AsyncImage(
                        model = anime.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .matchParentSize()
                            .alpha(if (glass.isDark) 0.28f else 0.16f)
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to MaterialTheme.colorScheme.background.copy(alpha = 0.45f),
                                    0.55f to MaterialTheme.colorScheme.background.copy(alpha = 0.80f),
                                    1.0f to MaterialTheme.colorScheme.background
                                )
                            )
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.statusBars)
                    ) {
                        // Minimal Top Action Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(58.dp)
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.testTag("detail_back_button")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            IconButton(
                                onClick = { showListDialog = true },
                                modifier = Modifier.testTag("detail_bookmark_action")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (containingLists.isNotEmpty()) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)
                                            }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (containingLists.isNotEmpty()) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                        contentDescription = "Save to List",
                                        tint = if (containingLists.isNotEmpty()) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        // Borderless Poster & Clean Metadata
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            val posterShape = RoundedCornerShape(14.dp)
                            Box(
                                modifier = Modifier
                                    .width(116.dp)
                                    .aspectRatio(0.71f)
                                    .clip(posterShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            ) {
                                AsyncImage(
                                    model = anime.coverUrl,
                                    contentDescription = anime.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                val detailRating = activeAnime.effectiveRating
                                val metaLine = buildList {
                                    add(activeAnime.source.badgeText)
                                    if (activeAnime.year.isNotBlank()) add(activeAnime.year)
                                    detailRating?.let { add("★ ${it.formatCompact()}") }
                                }.joinToString("  •  ")

                                Text(
                                    text = metaLine,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("detail_meta_line")
                                )
                                if (detailRating != null && (detailRating.source.isNotBlank() || (detailRating.voteCount ?: 0) > 0)) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "Rating: ${detailRating.formatDetailed()}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("detail_rating_source")
                                    )
                                }

                                Spacer(Modifier.height(6.dp))

                                Text(
                                    text = anime.title,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )

                                if (anime.nativeTitle.isNotBlank() && anime.nativeTitle != anime.title) {
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = anime.nativeTitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (anime.genres.isNotEmpty()) {
                                    Spacer(Modifier.height(10.dp))
                                    AnimeGenreChips(genres = anime.genres, maxChips = 3)
                                }
                            }
                        }
                    }
                }
            }

            // Quick Play / Contextual Continuation & Add to List Buttons
            item {
                val activeContinuation = continuationState
                if (activeContinuation != null) {
                    val targetEp = activeContinuation.episode
                    val watchPrefix = stringResource(R.string.watch_now)
                    val buttonText = when (activeContinuation) {
                        is ContinuationButtonState.InitialStart -> "$watchPrefix ${targetEp.number}"
                        is ContinuationButtonState.ResumeUnfinished -> "Continue Watching from Episode ${targetEp.number}"
                        is ContinuationButtonState.NextAfterCompleted -> "Continue Watching from Episode ${targetEp.number}"
                        is ContinuationButtonState.RewatchCompleted -> "Rewatch Episode ${targetEp.number}"
                    }
                    val targetResumeMs = when (activeContinuation) {
                        is ContinuationButtonState.ResumeUnfinished -> activeContinuation.resumePositionMs
                        else -> 0L
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { playEpisode(targetEp, requestedResumePosition = targetResumeMs) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .pressScale(0.98f)
                                .testTag("watch_first_episode_button"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            enabled = resolvingEpId == null
                        ) {
                            if (resolvingEpId == targetEp.id) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(22.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = buttonText,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.5.sp,
                                    lineHeight = 17.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = { showListDialog = true },
                            modifier = Modifier
                                .heightIn(min = 50.dp)
                                .testTag("anime_lists_button"),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(
                                0.85.dp,
                                if (containingLists.isNotEmpty()) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                else glass.borderLight
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (containingLists.isNotEmpty()) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                else glass.chipTint.copy(alpha = 0.45f)
                            )
                        ) {
                            Icon(
                                imageVector = if (containingLists.isNotEmpty()) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = "Add to List",
                                tint = if (containingLists.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (containingLists.isNotEmpty()) "${containingLists.size} Lists" else "Save",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = if (containingLists.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                } else if (isLoadingEpisodes) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text(
                                text = "Loading episodes...",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                        }

                        OutlinedButton(
                            onClick = { showListDialog = true },
                            modifier = Modifier
                                .heightIn(min = 50.dp)
                                .testTag("anime_lists_button"),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.85.dp, glass.borderLight)
                        ) {
                            Icon(
                                imageVector = if (containingLists.isNotEmpty()) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = "Add to List",
                                tint = if (containingLists.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (containingLists.isNotEmpty()) "${containingLists.size} Lists" else "Save",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = if (containingLists.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // Independent Release Calendar tracking toggle (always visible, regardless of episodes/favorites)
            item {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            if (isTrackedInCalendar) {
                                scheduleRepository.removeFromCalendar(activeAnime.id)
                            } else {
                                val added = scheduleRepository.addToCalendar(activeAnime)
                                if (added) {
                                    scheduleRepository.refreshSingleAnimeSchedule(activeAnime, forceRefresh = false)
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 16.dp)
                        .heightIn(min = 48.dp)
                        .testTag("detail_calendar_track_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        0.85.dp,
                        if (isTrackedInCalendar) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                        else glass.borderSubtle
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isTrackedInCalendar) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            glass.panelFallback
                        }
                    )
                ) {
                    Icon(
                        imageVector = if (isTrackedInCalendar) Icons.Default.CheckCircle else Icons.Default.CalendarMonth,
                        contentDescription = if (isTrackedInCalendar) {
                            stringResource(R.string.in_release_calendar)
                        } else {
                            stringResource(R.string.add_to_release_calendar)
                        },
                        tint = if (isTrackedInCalendar) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isTrackedInCalendar) {
                            "${stringResource(R.string.in_release_calendar)} • Remove"
                        } else {
                            stringResource(R.string.add_to_release_calendar)
                        },
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = if (isTrackedInCalendar) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Next Episode Countdown / Airing Schedule Card (when schedule info exists)
            if (animeSchedule != null) {
                item {
                    DetailReleaseScheduleCard(
                        schedule = animeSchedule,
                        nowUtcMillis = detailNowUtcMillis,
                        timeZone = detailTimeZone
                    )
                }
            }

            // Error banner if stream resolution had issue
            if (errorMessage != null) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 14.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = errorMessage.orEmpty(),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            if (detailNeedsVerification) {
                                TextButton(
                                    onClick = { globalVerificationManager.requestVerificationIfNeeded() },
                                    modifier = Modifier.testTag("detail_verify_miruro_button")
                                ) {
                                    Text("Verify")
                                }
                            }
                        }
                    }
                }
            }

            // Expandable Synopsis (hides absent or legacy placeholder descriptions)
            val cleanSynopsis = com.example.data.anicli.AnimeDescriptionSanitizer.clean(activeAnime.description)
            if (cleanSynopsis.isNotBlank()) {
                item {
                    var synopsisExpanded by remember(activeAnime.id) { mutableStateOf(false) }
                    var hasOverflow by remember(activeAnime.id, cleanSynopsis) { mutableStateOf(cleanSynopsis.length > 140) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(AniCoreMotion.standardSpring())
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 20.dp)
                            .testTag("detail_synopsis_section")
                    ) {
                        SectionHeader(title = "Synopsis")
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = cleanSynopsis,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 22.sp,
                            maxLines = if (synopsisExpanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { result ->
                                if (!synopsisExpanded) {
                                    hasOverflow = result.hasVisualOverflow || cleanSynopsis.length > 140
                                }
                            }
                        )
                        if (hasOverflow) {
                            Spacer(Modifier.height(2.dp))
                            TextButton(
                                onClick = { synopsisExpanded = !synopsisExpanded },
                                modifier = Modifier
                                    .offset(x = (-12).dp)
                                    .testTag("detail_synopsis_toggle")
                            ) {
                                Text(
                                    text = if (synopsisExpanded) "Show less" else "Read more",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            // Episodes Section Header with Audio/Dub Selector & Episode Order Selector
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.episodes_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.width(8.dp))
                        GlassPillBadge(
                            containerColor = glass.chipTint,
                            borderColor = glass.borderSubtle
                        ) {
                            Text(
                                text = "${sortedEpisodes.size}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Audio / Dub Selector Chip (shown only when dub variants exist for this anime)
                        if (availableAudioVariants.size > 1) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (!activeAudioVariant.isSub) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                } else {
                                    glass.panelFallback
                                },
                                border = BorderStroke(
                                    0.75.dp,
                                    if (!activeAudioVariant.isSub) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                    else glass.borderSubtle
                                ),
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { showAudioVariantDialog = true }
                                    .testTag("detail_audio_variant_selector")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.RecordVoiceOver,
                                        contentDescription = "Select Audio or Dub",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = activeAudioVariant.label,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (!activeAudioVariant.isSub) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Compact Episode Order Toggle
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = glass.panelFallback,
                            border = BorderStroke(0.75.dp, glass.borderSubtle),
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    val nextOrder = if (sortOrder == EpisodeSortOrder.OLDEST_FIRST) {
                                        EpisodeSortOrder.NEWEST_FIRST
                                    } else {
                                        EpisodeSortOrder.OLDEST_FIRST
                                    }
                                    sortOrder = nextOrder
                                    prefs.edit().putString(
                                        "episode_sort_order",
                                        if (nextOrder == EpisodeSortOrder.NEWEST_FIRST) "newest_first" else "oldest_first"
                                    ).apply()
                                }
                                .testTag("episode_order_toggle")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SwapVert,
                                    contentDescription = "Toggle Order",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (sortOrder == EpisodeSortOrder.OLDEST_FIRST) "Oldest → Newest" else "Newest → Oldest",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (isLoadingEpisodes) {
                item {
                    EpisodeListSkeleton(
                        count = 5,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            } else {
                items(sortedEpisodes.size) { idx ->
                    val ep = sortedEpisodes[idx]
                    val isResolving = resolvingEpId == ep.id
                    val download = animeDownloadsMap[ep.number.trim()]
                    val downloadState = download?.status
                    val epProgress = remember(animeProgressList, ep.id, ep.number) {
                        EpisodeNavigationHelper.findProgressForEpisode(ep, animeProgressList)
                    }
                    val epProgressFraction = epProgress?.progressFraction ?: 0f
                    val epCompleted = epProgress?.isCompleted == true
                    val epProgressPercent = epProgress?.progressPercent ?: 0

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (isResolving) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                else Color.Transparent
                            )
                            .testTag("episode_card_${ep.number}")
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                // Left: Episode Info
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable(enabled = resolvingEpId == null) { playEpisode(ep) }
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (downloadState == DownloadState.COMPLETED) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainerHigh
                                            },
                                            modifier = Modifier.padding(end = 10.dp)
                                        ) {
                                            Text(
                                                text = ep.number,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.5.sp,
                                                color = if (downloadState == DownloadState.COMPLETED) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }

                                        Text(
                                            text = ep.title.ifBlank { "Episode ${ep.number}" },
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    if (download != null && downloadState != DownloadState.CANCELED && downloadState != DownloadState.MISSING) {
                                        Spacer(Modifier.height(4.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            when (downloadState) {
                                                DownloadState.COMPLETED -> {
                                                    val subBadge = if (download.selectedSubtitleLang != "none" && download.selectedSubtitleLabel.isNotBlank()) {
                                                        " • Sub: ${download.selectedSubtitleLabel}"
                                                    } else ""
                                                    Text(
                                                        text = "Downloaded • ${download.quality}$subBadge",
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                                DownloadState.DOWNLOADING -> {
                                                    val pct = download.progressPercent
                                                    val speedKb = download.speedBytesPerSec / 1024
                                                    val speedText = if (speedKb > 1024) String.format("%.1f MB/s", speedKb / 1024f) else "$speedKb KB/s"
                                                    Text(
                                                        text = "Downloading $pct% • $speedText",
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                                DownloadState.QUEUED -> {
                                                    Text(
                                                        text = "Queued for download (${download.quality})...",
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                DownloadState.PAUSED -> {
                                                    Text(
                                                        text = "Paused (${download.progressPercent}%) • Tap to resume",
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                DownloadState.FAILED -> {
                                                    Text(
                                                        text = "Failed • Tap download icon to retry",
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.error,
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                                else -> {}
                                            }
                                        }
                                    }
                                }

                                if (epCompleted) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = "Episode ${ep.number} completed",
                                        tint = AniCliGreen,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .testTag("episode_completed_check_${ep.number}")
                                    )
                                }

                                Spacer(Modifier.width(8.dp))

                                // Right: Two clearly visible actions (Play & Download) with min 48dp touch targets
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    // 1. Play action
                                    IconButton(
                                        onClick = { playEpisode(ep) },
                                        enabled = resolvingEpId == null,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("play_action_${ep.number}")
                                    ) {
                                        if (isResolving) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(20.dp),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Play Episode ${ep.number}",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(26.dp)
                                            )
                                        }
                                    }

                                    // 2. Download action (always visible and accessible to open the download popup)
                                    IconButton(
                                        onClick = { handleDownloadAction(ep) },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("download_action_${ep.number}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = "Download Episode ${ep.number}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                            }

                            // Subtle slim horizontal per-episode watch progress bar
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .height(2.5.dp)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                    .testTag("episode_progress_bar_${ep.number}")
                                    .semantics {
                                        progressBarRangeInfo = ProgressBarRangeInfo(epProgressFraction, 0f..1f)
                                        contentDescription = "Episode ${ep.number} progress: $epProgressPercent%"
                                    }
                            ) {
                                if (epProgressFraction > 0f) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(epProgressFraction)
                                            .height(2.5.dp)
                                            .background(
                                                if (epCompleted) AniCliGreen
                                                else MaterialTheme.colorScheme.primary
                                            )
                                    )
                                }
                            }
                            if (idx < sortedEpisodes.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                    modifier = Modifier.padding(horizontal = 20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Download Configuration Popup (Episode card -> Download popup -> Select quality & subtitle -> Optional AI translation -> Confirm Download)
    val activeDownloadEp = downloadTargetEpisode
    if (activeDownloadEp != null) {
        DownloadConfigDialog(
            animeId = activeAnime.id,
            animeTitle = activeAnime.title,
            episode = activeDownloadEp,
            animeAliases = activeAnime.aliases,
            repository = repository,
            onDismiss = { downloadTargetEpisode = null },
            onConfirmDownloadWithQualities = { resolvedStream, selectedQuality, selectedSubtitle, qualities ->
                downloadManager.enqueueDownloadWithOption(
                    animeId = activeAnime.id,
                    animeTitle = activeAnime.title,
                    animeCoverUrl = activeAnime.coverUrl,
                    episode = activeDownloadEp,
                    stream = resolvedStream,
                    qualityOption = selectedQuality,
                    subtitleOption = selectedSubtitle,
                    availableQualities = qualities
                )
                downloadTargetEpisode = null
            }
        )
    }

    // Modal Dialog: Add/Remove from Anime Lists
    if (showListDialog) {
        AlertDialog(
            onDismissRequest = { showListDialog = false },
            title = {
                Text("Add to Lists", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Choose which collections to add \"${activeAnime.title}\" to:",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))

                    userLists.forEach { list ->
                        val isChecked = containingLists.any { it.id == list.id }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    listManager.toggleAnimeInList(list.id, activeAnime)
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = {
                                    listManager.toggleAnimeInList(list.id, activeAnime)
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = list.name,
                                fontWeight = if (isChecked) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    FilledTonalButton(
                        onClick = { showCreateListDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Create New List")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showListDialog = false }) {
                    Text("Done", fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    // Dialog: Create New Anime List
    if (showCreateListDialog) {
        AlertDialog(
            onDismissRequest = {
                showCreateListDialog = false
                newListName = ""
            },
            title = { Text("New Anime List") },
            text = {
                Column {
                    Text(
                        text = "Enter a name for your custom collection (e.g. Rewatch, Action):",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = newListName,
                        onValueChange = { newListName = it },
                        label = { Text("List Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newListName.isNotBlank()) {
                            val created = listManager.createList(newListName.trim())
                            listManager.addAnimeToList(created.id, activeAnime)
                            showCreateListDialog = false
                            newListName = ""
                        }
                    },
                    enabled = newListName.isNotBlank()
                ) {
                    Text("Create & Add")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showCreateListDialog = false
                    newListName = ""
                }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Select Audio / Dub Variant
    if (showAudioVariantDialog && availableAudioVariants.size > 1) {
        AlertDialog(
            onDismissRequest = { showAudioVariantDialog = false },
            title = {
                Text("Select Audio / Dub", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .testTag("detail_audio_variant_dialog")
                ) {
                    Text(
                        text = "Choose an available audio track for ${activeAnime.title}:",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))

                    availableAudioVariants.forEach { variant ->
                        val isSelected = activeAudioVariant.id == variant.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("detail_audio_option_${variant.id}")
                                .clickable {
                                    selectedAudioVariantId = variant.id
                                    repository.setSelectedAudioVariantId(activeAnime.id, variant.id)
                                    showAudioVariantDialog = false
                                }
                                .padding(vertical = 10.dp, horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = variant.label,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 14.sp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAudioVariantDialog = false }) {
                    Text("Done", fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun DetailReleaseScheduleCard(
    schedule: AnimeReleaseSchedule,
    nowUtcMillis: Long,
    timeZone: TimeZone
) {
    val displayEp = ReleaseTimeCalculator.resolveDisplayEpisode(schedule, nowUtcMillis, timeZone)
    val shouldShow = displayEp != null ||
        schedule.airingStatus == AiringStatus.FINISHED ||
        schedule.airingStatus == AiringStatus.HIATUS ||
        schedule.airingStatus == AiringStatus.NOT_YET_RELEASED

    if (!shouldShow) return

    GlassPanel(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 14.dp)
            .testTag("detail_release_schedule_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = "Next Episode Schedule",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    when {
                        displayEp != null && displayEp.precision == SchedulePrecision.EXACT_UTC_INSTANT && displayEp.airingAtUtcMillis != null -> {
                            val countdown = ReleaseTimeCalculator.calculateCountdown(
                                targetUtcMillis = displayEp.airingAtUtcMillis,
                                nowUtcMillis = nowUtcMillis
                            )
                            val localDateTime = ReleaseTimeCalculator.formatLocalDateAndTime(
                                utcMillis = displayEp.airingAtUtcMillis,
                                timeZone = timeZone
                            )
                            Text(
                                text = if (countdown.isReleased) {
                                    "Episode ${displayEp.episodeNumber} Released"
                                } else {
                                    "Episode ${displayEp.episodeNumber} in ${countdown.verboseText}"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = if (countdown.isReleased) AniCliGreen else MaterialTheme.colorScheme.onSurface
                            )
                            val cacheNote = if (schedule.isFromCache) " • Cached" else ""
                            Text(
                                text = "Scheduled: $localDateTime$cacheNote",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        displayEp != null && displayEp.precision == SchedulePrecision.DATE_ONLY_NO_TIME && !displayEp.localDateIso.isNullOrBlank() -> {
                            val dateLabel = ReleaseTimeCalculator.formatLocalDateLabel(
                                dateIso = displayEp.localDateIso,
                                nowUtcMillis = nowUtcMillis,
                                timeZone = timeZone
                            )
                            Text(
                                text = "Episode ${displayEp.episodeNumber}: $dateLabel",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Exact release time unavailable",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        else -> {
                            Text(
                                text = schedule.airingStatus.displayLabel,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = schedule.statusNote.ifBlank { "No upcoming episode announced" },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
