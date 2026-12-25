@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package com.example.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.util.TypedValue
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import android.util.Log
import com.example.data.models.SubtitleTrack
import com.example.translation.TranslationEngine
import com.example.translation.TranslationPipelineException
import com.example.translation.model.TargetLanguage
import com.example.translation.model.TranslationErrorInfo
import com.example.translation.model.TranslationState
import com.example.translation.model.createTranslationErrorInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.media3.common.Timeline
import kotlinx.coroutines.isActive
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.ui.PlayerView
import com.example.data.anicli.MiruroDiagnosticsSanitizer
import com.example.data.models.AudioVariantOption
import com.example.data.models.PlaybackStream
import com.example.download.model.QualityOption
import com.example.network.AniCoreNetworkManager
import com.example.network.NetworkRouteType
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.delay

data class SubtitleTrackInfo(
    val id: String,
    val label: String,
    val language: String,
    val isSelected: Boolean,
    val trackGroup: TrackGroup? = null,
    val trackIndex: Int = 0,
    val isDownloaded: Boolean = false,
    val resolvedUrl: String = "",
    val onlineUrl: String = ""
)

data class QualityTrackInfo(
    val label: String,
    val height: Int,
    val isSelected: Boolean,
    val isDownloaded: Boolean = false,
    val localFileUrl: String = "",
    val onlineStreamUrl: String = ""
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findActivity()
    else -> null
}

private data class Media3PlayerRequest(
    val stream: PlaybackStream,
    val title: String,
    val subtitle: String,
    val animeId: String,
    val episodeNumber: String,
    val initialPositionMs: Long,
    val onlineStream: PlaybackStream?,
    val onlineQualities: List<QualityOption>,
    val availableAudioVariants: List<AudioVariantOption>,
    val selectedAudioVariant: AudioVariantOption?,
    val onResolveAudioVariantStream: (suspend (AudioVariantOption) -> PlaybackStream?)?,
    val onAudioVariantSelected: ((AudioVariantOption, Long) -> Unit)?,
    val onPlaybackProgress: ((positionMs: Long, durationMs: Long) -> Unit)?,
    val onPlaybackCompleted: ((positionMs: Long, durationMs: Long) -> Unit)?,
    val initialQualityLabel: String?,
    val initialSubtitleLabel: String?,
    val initialSubtitleDelayMs: Long,
    val onPreferencesChanged: ((qualityLabel: String, subtitleLabel: String, subtitleDelayMs: Long) -> Unit)?,
    val hasEpisodeNavigation: Boolean,
    val previousEpisodeLabel: String?,
    val onPreviousEpisode: (() -> Unit)?,
    val nextEpisodeLabel: String?,
    val onNextEpisode: (() -> Unit)?,
    val isEpisodeTransitioning: Boolean,
    val episodeTransitionError: String?,
    val onDismissEpisodeTransitionError: (() -> Unit)?,
    val animeTitle: String,
    val offlineLocalFilePath: String,
    val isExplicitOfflineLaunch: Boolean,
    val exoPlayerOverride: ExoPlayer?,
    val onBack: () -> Unit
)

@OptIn(UnstableApi::class, ExperimentalMaterial3Api::class)
@Composable
fun Media3PlayerView(
    stream: PlaybackStream,
    title: String,
    subtitle: String = "",
    animeId: String = "",
    episodeNumber: String = "",
    initialPositionMs: Long = 0L,
    onlineStream: PlaybackStream? = null,
    onlineQualities: List<QualityOption> = emptyList(),
    availableAudioVariants: List<AudioVariantOption> = onlineStream?.availableAudioVariants?.ifEmpty { stream.availableAudioVariants }
        ?: stream.availableAudioVariants,
    selectedAudioVariant: AudioVariantOption? = onlineStream?.selectedAudioVariant ?: stream.selectedAudioVariant,
    onResolveAudioVariantStream: (suspend (AudioVariantOption) -> PlaybackStream?)? = null,
    onAudioVariantSelected: ((AudioVariantOption, Long) -> Unit)? = null,
    onPlaybackProgress: ((positionMs: Long, durationMs: Long) -> Unit)? = null,
    onPlaybackCompleted: ((positionMs: Long, durationMs: Long) -> Unit)? = null,
    initialQualityLabel: String? = null,
    initialSubtitleLabel: String? = null,
    initialSubtitleDelayMs: Long = 0L,
    onPreferencesChanged: ((qualityLabel: String, subtitleLabel: String, subtitleDelayMs: Long) -> Unit)? = null,
    hasEpisodeNavigation: Boolean = false,
    previousEpisodeLabel: String? = null,
    onPreviousEpisode: (() -> Unit)? = null,
    nextEpisodeLabel: String? = null,
    onNextEpisode: (() -> Unit)? = null,
    isEpisodeTransitioning: Boolean = false,
    episodeTransitionError: String? = null,
    onDismissEpisodeTransitionError: (() -> Unit)? = null,
    animeTitle: String = "",
    offlineLocalFilePath: String = "",
    isExplicitOfflineLaunch: Boolean = false,
    @VisibleForTesting exoPlayerOverride: ExoPlayer? = null,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val request = Media3PlayerRequest(
        stream = stream,
        title = title,
        subtitle = subtitle,
        animeId = animeId,
        episodeNumber = episodeNumber,
        initialPositionMs = initialPositionMs,
        onlineStream = onlineStream,
        onlineQualities = onlineQualities,
        availableAudioVariants = availableAudioVariants,
        selectedAudioVariant = selectedAudioVariant,
        onResolveAudioVariantStream = onResolveAudioVariantStream,
        onAudioVariantSelected = onAudioVariantSelected,
        onPlaybackProgress = onPlaybackProgress,
        onPlaybackCompleted = onPlaybackCompleted,
        initialQualityLabel = initialQualityLabel,
        initialSubtitleLabel = initialSubtitleLabel,
        initialSubtitleDelayMs = initialSubtitleDelayMs,
        onPreferencesChanged = onPreferencesChanged,
        hasEpisodeNavigation = hasEpisodeNavigation,
        previousEpisodeLabel = previousEpisodeLabel,
        onPreviousEpisode = onPreviousEpisode,
        nextEpisodeLabel = nextEpisodeLabel,
        onNextEpisode = onNextEpisode,
        isEpisodeTransitioning = isEpisodeTransitioning,
        episodeTransitionError = episodeTransitionError,
        onDismissEpisodeTransitionError = onDismissEpisodeTransitionError,
        animeTitle = animeTitle,
        offlineLocalFilePath = offlineLocalFilePath,
        isExplicitOfflineLaunch = isExplicitOfflineLaunch,
        exoPlayerOverride = exoPlayerOverride,
        onBack = onBack
    )
    Media3PlayerViewContent(request = request, modifier = modifier)
}

@OptIn(UnstableApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Media3PlayerViewContent(
    request: Media3PlayerRequest,
    modifier: Modifier = Modifier
) {
    val stream = request.stream
    val title = request.title
    val subtitle = request.subtitle
    val onlineStream = request.onlineStream
    val offlineLocalFilePath = request.offlineLocalFilePath
    val isExplicitOfflineLaunch = request.isExplicitOfflineLaunch

    val context = LocalContext.current
    val view = LocalView.current
    val activity = LocalActivity.current
        ?: context.findActivity()
        ?: view.context.findActivity()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val density = LocalDensity.current

    val effectiveAnimeId = request.animeId.ifBlank { title.hashCode().toString() }
    val effectiveEpisodeNumber = request.episodeNumber.ifBlank { subtitle.hashCode().toString() }

    val downloadManager = remember { com.example.download.DownloadManager.getInstance(context) }
    val translationEngine = remember { TranslationEngine(context) }
    val coroutineScope = rememberCoroutineScope()

    var activeOnlineStream by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf(onlineStream ?: stream)
    }
    val offlineAudioVariants = remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath) {
        downloadManager.buildAvailableOfflineAudioVariants(effectiveAnimeId, effectiveEpisodeNumber)
    }
    val offlineAudioVariantIds = remember(offlineAudioVariants) {
        offlineAudioVariants.map { it.id.lowercase() }.toSet()
    }
    val mergedInitialAudioVariants = remember(request.availableAudioVariants, offlineAudioVariants) {
        (request.availableAudioVariants + offlineAudioVariants).distinctBy { it.id.lowercase() }
    }
    var activeAvailableAudioVariants by remember(effectiveAnimeId, effectiveEpisodeNumber, mergedInitialAudioVariants) {
        mutableStateOf(mergedInitialAudioVariants)
    }
    val hasSeparateAudioTracks = activeOnlineStream.hasSeparateAudioTracks || stream.hasSeparateAudioTracks
    var currentAudioVariant by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath) {
        mutableStateOf(request.selectedAudioVariant)
    }
    var showAudioDialog by remember { mutableStateOf(false) }
    var isSwitchingDub by remember { mutableStateOf(false) }
    var dubSwitchError by remember { mutableStateOf<String?>(null) }
    var dubSwitchGeneration by remember { mutableIntStateOf(0) }
    var dubSwitchJob by remember { mutableStateOf<Job?>(null) }

    var cachedAiSubtitles by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf(translationEngine.cache.getCachedTracksForEpisode(effectiveAnimeId, effectiveEpisodeNumber))
    }
    var discoveredOnlineQualities by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf(request.onlineQualities)
    }
    var discoveredVideoHeights by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf<Set<Int>>(emptySet())
    }
    var discoveredTextGroups by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf<Map<String, Pair<TrackGroup, Int>>>(emptyMap())
    }
    var pendingSubtitleSelection by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf<Pair<String, String>?>(null)
    }
    var cachedPlaybackSubtitles by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf<Map<String, SubtitleLoadSupport.CachedSubtitleResult>>(emptyMap())
    }
    val attemptedSubtitleRecoveries = remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableSetOf<String>()
    }
    var subtitleRecoveryTrigger by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf<Pair<String, String>?>(null)
    }

    fun buildSubtitleConfig(
        rawUrl: String,
        language: String,
        label: String,
        isSelected: Boolean,
        id: String? = null
    ): MediaItem.SubtitleConfiguration? {
        val normalized = SubtitleLoadSupport.normalizeSubtitleUrl(rawUrl) ?: return null
        val cached = cachedPlaybackSubtitles[normalized]
        return SubtitleLoadSupport.buildMedia3SubtitleConfiguration(
            rawUrl = cached?.fileUri ?: normalized,
            language = language,
            label = label,
            isSelected = isSelected,
            id = id,
            mimeTypeOverride = cached?.mimeType
        )
    }

    val effectiveAnimeTitle = request.animeTitle.ifBlank { title }
    val initialSession = remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        val combinedOnlineSubs = ((onlineStream?.subtitles ?: emptyList()) + stream.subtitles).distinctBy { it.label }
        val candidateSubs = (cachedAiSubtitles + combinedOnlineSubs).distinctBy { it.label }
        val initSubLabel = request.initialSubtitleLabel
        val requestedSubForInit = when {
            initSubLabel == null -> null
            initSubLabel.equals("Off", ignoreCase = true) -> "Off"
            else -> candidateSubs.firstOrNull { it.label.equals(initSubLabel, ignoreCase = true) }?.label
        }
        val rawOnlineUrl = onlineStream?.url?.takeIf { it.startsWith("http") }
            ?: stream.url.takeIf { it.startsWith("http") }
            ?: ""
        val combinedHeaders = (onlineStream?.headers ?: emptyMap()) + stream.headers
        downloadManager.resolvePlaybackSession(
            animeId = effectiveAnimeId,
            episodeNumber = effectiveEpisodeNumber,
            onlineStreamUrl = rawOnlineUrl,
            onlineHeaders = combinedHeaders,
            onlineSubtitles = combinedOnlineSubs,
            cachedAiSubtitles = cachedAiSubtitles,
            onlineQualities = discoveredOnlineQualities,
            requestedQuality = request.initialQualityLabel,
            requestedSubtitleLabel = requestedSubForInit,
            selectedAudioVariant = request.selectedAudioVariant,
            hasSeparateAudioTracks = hasSeparateAudioTracks,
            animeTitle = effectiveAnimeTitle,
            preferredLocalFilePath = offlineLocalFilePath.ifBlank { null },
            forceOfflineOnly = isExplicitOfflineLaunch
        )
    }

    var currentSession by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        mutableStateOf(initialSession)
    }
    var activeVideoUri by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        mutableStateOf(
            if (isExplicitOfflineLaunch) initialSession.activeVideoUrl
            else initialSession.activeVideoUrl.ifBlank { stream.url }
        )
    }
    var isPlayingLocalFile by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        mutableStateOf(initialSession.isPlayingLocalVideo || activeVideoUri.startsWith("file:"))
    }

    var activeSubtitleTracks by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        val resolvedTracks = initialSession.availableSubtitles.map { sub ->
            sub.toSubtitleTrack(isDefault = sub.label == initialSession.selectedSubtitleLabel)
        }
        val fallbackTracks = (cachedAiSubtitles + (onlineStream?.subtitles ?: emptyList()) + stream.subtitles)
            .distinctBy { it.label }
        mutableStateOf(if (resolvedTracks.isNotEmpty()) resolvedTracks else fallbackTracks)
    }

    var showLanguageSelectDialog by remember { mutableStateOf(false) }
    var isTranslating by remember { mutableStateOf(false) }
    var translationProgressCurrent by remember { mutableIntStateOf(0) }
    var translationProgressTotal by remember { mutableIntStateOf(0) }
    var translationProviderName by remember { mutableStateOf("") }
    var translationStatusText by remember { mutableStateOf("") }
    var translationError by remember { mutableStateOf<String?>(null) }
    var translationErrorInfo by remember { mutableStateOf<TranslationErrorInfo?>(null) }
    var translationJob by remember { mutableStateOf<Job?>(null) }
    var lastTargetLanguage by remember { mutableStateOf<TargetLanguage?>(null) }
    var lastSelectedProviderId by remember { mutableStateOf<String?>(null) }
    var translationState by remember { mutableStateOf(TranslationState.IDLE) }

    // Persistent storage for subtitle position & settings
    val prefs = remember { context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE) }
    var subtitleAppearance by remember {
        mutableStateOf(com.example.ui.components.subtitles.SubtitleAppearanceSettings.loadFromPreferences(prefs))
    }
    var subtitlePosition by remember {
        mutableFloatStateOf(subtitleAppearance.verticalPositionFraction)
    }
    var subtitleDelayMs by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableLongStateOf(request.initialSubtitleDelayMs)
    }
    val cueHistory = remember(effectiveAnimeId, effectiveEpisodeNumber) {
        java.util.concurrent.ConcurrentSkipListMap<Long, List<androidx.media3.common.text.Cue>>()
    }
    var delayedCues by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList())
    }
    var liveCues by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList())
    }
    var wasSubtitleDelayed by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf(false)
    }

    var autoNextEnabled by remember {
        mutableStateOf(prefs.getBoolean("player_auto_next_episode", true))
    }
    var showAutoNextCountdown by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf(false)
    }
    var hasCompletedPlayback by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf(false)
    }
    var autoNextCancelledForEpisode by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf(false)
    }
    var wasPlayingBeforeEnded by remember(effectiveAnimeId, effectiveEpisodeNumber) {
        mutableStateOf(false)
    }

    DisposableEffect(prefs) {
        autoNextEnabled = prefs.getBoolean("player_auto_next_episode", true)
        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPrefs, key ->
            if (key == null || key == "player_auto_next_episode") {
                val enabled = sharedPrefs.getBoolean("player_auto_next_episode", true)
                autoNextEnabled = enabled
                if (!enabled) {
                    showAutoNextCountdown = false
                }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        }
    }

    val latestOnNextEpisode by rememberUpdatedState(request.onNextEpisode)
    val latestOnPreviousEpisode by rememberUpdatedState(request.onPreviousEpisode)
    val latestNextEpisodeLabel by rememberUpdatedState(request.nextEpisodeLabel)
    val latestPreviousEpisodeLabel by rememberUpdatedState(request.previousEpisodeLabel)
    val latestIsEpisodeTransitioning by rememberUpdatedState(request.isEpisodeTransitioning)
    val latestAutoNextEnabled by rememberUpdatedState(autoNextEnabled)
    val latestOnPreferencesChanged by rememberUpdatedState(request.onPreferencesChanged)
    val latestOnPlaybackProgress by rememberUpdatedState(request.onPlaybackProgress)
    val latestOnPlaybackCompleted by rememberUpdatedState(request.onPlaybackCompleted)

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    var currentPosition by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var bufferedPosition by remember { mutableLongStateOf(0L) }
    var lastSavedPos by remember { mutableLongStateOf(0L) }
    var lastSaveTime by remember { mutableLongStateOf(0L) }
    var lastManualSeekNearEndAtMs by remember { mutableLongStateOf(0L) }
    var controlsVisible by remember { mutableStateOf(true) }
    var sliderPosition by remember { mutableFloatStateOf(0f) }
    var isDraggingSlider by remember { mutableStateOf(false) }
    val latestIsDraggingSlider by rememberUpdatedState(isDraggingSlider)

    // Dialog states for Subtitles & Quality
    var showSubtitleDialog by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var currentSubtitleLabel by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        mutableStateOf(initialSession.selectedSubtitleLabel)
    }
    var currentQualityLabel by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        mutableStateOf(initialSession.selectedQualityLabel)
    }
    var availableSubtitles by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        mutableStateOf(
            initialSession.availableSubtitles.mapIndexed { idx, sub ->
                SubtitleTrackInfo(
                    id = "init_$idx",
                    label = sub.label,
                    language = sub.language,
                    isSelected = sub.label == initialSession.selectedSubtitleLabel,
                    trackGroup = null,
                    trackIndex = idx,
                    isDownloaded = sub.isDownloaded,
                    resolvedUrl = sub.resolvedUrl,
                    onlineUrl = sub.onlineUrl
                )
            }
        )
    }
    var availableQualities by remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch) {
        mutableStateOf(
            initialSession.availableQualities.map { q ->
                QualityTrackInfo(
                    label = q.label,
                    height = q.height,
                    isSelected = q.isSelected,
                    isDownloaded = q.isDownloaded,
                    localFileUrl = q.localFileUrl,
                    onlineStreamUrl = q.onlineStreamUrl
                )
            }
        )
    }

    LaunchedEffect(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch, activeVideoUri) {
        if (isExplicitOfflineLaunch && activeVideoUri.isBlank()) {
            isBuffering = false
            isPlaying = false
            playbackError = "Downloaded file is missing or incomplete. Please re-download to play offline."
        }
    }

    fun recomputePlaybackSession(
        requestedQuality: String? = currentQualityLabel,
        requestedSubtitle: String? = currentSubtitleLabel,
        forceOfflineOnly: Boolean = false
    ): com.example.download.model.PlaybackSessionResolution {
        val combinedOnlineSubs = (activeOnlineStream.subtitles + (onlineStream?.subtitles ?: emptyList()) + stream.subtitles)
            .distinctBy { it.label }
        val rawOnlineUrl = activeOnlineStream.url.takeIf { it.startsWith("http") }
            ?: onlineStream?.url?.takeIf { it.startsWith("http") }
            ?: stream.url.takeIf { it.startsWith("http") }
            ?: currentSession.onlineStreamUrl
        val combinedHeaders = currentSession.onlineHeaders + (onlineStream?.headers ?: emptyMap()) + stream.headers + activeOnlineStream.headers
        val heightOptions = discoveredVideoHeights.map { h ->
            QualityOption(
                label = "${h}p",
                height = h,
                streamUrl = rawOnlineUrl
            )
        }
        val mergedQualities = (discoveredOnlineQualities + heightOptions).distinctBy { it.label }

        val resolved = downloadManager.resolvePlaybackSession(
            animeId = effectiveAnimeId,
            episodeNumber = effectiveEpisodeNumber,
            onlineStreamUrl = rawOnlineUrl,
            onlineHeaders = combinedHeaders,
            onlineSubtitles = combinedOnlineSubs,
            cachedAiSubtitles = cachedAiSubtitles,
            onlineQualities = mergedQualities,
            requestedQuality = requestedQuality,
            requestedSubtitleLabel = requestedSubtitle,
            selectedAudioVariant = currentAudioVariant,
            hasSeparateAudioTracks = hasSeparateAudioTracks,
            animeTitle = effectiveAnimeTitle,
            preferredLocalFilePath = offlineLocalFilePath.ifBlank { null },
            forceOfflineOnly = forceOfflineOnly
        )
        currentSession = resolved
        availableQualities = resolved.availableQualities.map { q ->
            QualityTrackInfo(
                label = q.label,
                height = q.height,
                isSelected = q.label == (requestedQuality ?: resolved.selectedQualityLabel),
                isDownloaded = q.isDownloaded,
                localFileUrl = q.localFileUrl,
                onlineStreamUrl = q.onlineStreamUrl
            )
        }
        val activeSub = requestedSubtitle ?: resolved.selectedSubtitleLabel
        availableSubtitles = resolved.availableSubtitles.mapIndexed { idx, sub ->
            val groupMatch = discoveredTextGroups[sub.label]
            SubtitleTrackInfo(
                id = "sub_$idx",
                label = sub.label,
                language = sub.language,
                isSelected = sub.label == activeSub,
                trackGroup = groupMatch?.first,
                trackIndex = groupMatch?.second ?: idx,
                isDownloaded = sub.isDownloaded,
                resolvedUrl = sub.resolvedUrl,
                onlineUrl = sub.onlineUrl
            )
        }
        return resolved
    }

    // Background inspection of online HLS master playlist qualities when available
    LaunchedEffect(currentSession.onlineStreamUrl) {
        val onlineUrl = currentSession.onlineStreamUrl
        if (onlineUrl.startsWith("http") && discoveredOnlineQualities.isEmpty()) {
            val inspected = downloadManager.inspectAvailableQualities(
                streamUrl = onlineUrl,
                headers = currentSession.onlineHeaders
            )
            if (inspected.isNotEmpty()) {
                discoveredOnlineQualities = inspected
                recomputePlaybackSession(
                    requestedQuality = currentQualityLabel,
                    requestedSubtitle = currentSubtitleLabel
                )
            }
        }
    }

    // Prevent the screen from turning off during active video playback
    DisposableEffect(activity, isPlaying) {
        val w = activity?.window
        if (isPlaying) {
            w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        onDispose {
            w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Immersive Fullscreen Mode management
    val window = activity?.window

    fun applyImmersiveFullscreen(targetWindow: Window) {
        WindowCompat.setDecorFitsSystemWindows(targetWindow, false)
        val insetsController = WindowCompat.getInsetsController(targetWindow, targetWindow.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = targetWindow.attributes
            if (lp.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                targetWindow.attributes = lp
            }
        }
    }

    DisposableEffect(activity, window) {
        val previousCutoutMode = if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode
        } else {
            0
        }

        val focusListener = if (window != null) {
            applyImmersiveFullscreen(window)
            ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) {
                    applyImmersiveFullscreen(window)
                }
            }.also { listener ->
                window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(listener)
            }
        } else {
            null
        }

        onDispose {
            if (window != null) {
                if (focusListener != null && window.decorView.viewTreeObserver.isAlive) {
                    window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
                }
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                insetsController.show(WindowInsetsCompat.Type.systemBars())

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val lp = window.attributes
                    if (lp.layoutInDisplayCutoutMode != previousCutoutMode) {
                        lp.layoutInDisplayCutoutMode = previousCutoutMode
                        window.attributes = lp
                    }
                }
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Reapply immersive mode across orientation changes and when overlay dialogs dismiss
    LaunchedEffect(
        isLandscape,
        showSubtitleDialog,
        showQualityDialog,
        showAudioDialog,
        showLanguageSelectDialog
    ) {
        if (window != null &&
            !showSubtitleDialog &&
            !showQualityDialog &&
            !showAudioDialog &&
            !showLanguageSelectDialog
        ) {
            applyImmersiveFullscreen(window)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (window != null) {
            applyImmersiveFullscreen(window)
        }
    }

    // Dynamic subtitle bottom padding & vertical translation calculation:
    // - Subtitles are never hidden behind controls when controls are visible
    // - User slider adjusts vertical position in real time
    // - Ratio and offset adapt correctly to both portrait and landscape
    val basePadding = if (controlsVisible) {
        if (isLandscape) 0.22f else 0.12f
    } else {
        if (isLandscape) 0.06f else 0.04f
    }
    val userOffset = subtitlePosition * (if (isLandscape) 0.35f else 0.28f)
    val effectiveSubtitlePaddingFraction = (basePadding + userOffset).coerceIn(0.04f, 0.70f)

    // Direct vertical translation in pixels for actual on-screen subtitle movement
    val maxOffsetDp = if (isLandscape) 120.dp else 200.dp
    val controlClearanceDp = if (controlsVisible) (if (isLandscape) 64.dp else 48.dp) else 0.dp
    val totalOffsetDp = controlClearanceDp + (maxOffsetDp * subtitlePosition)
    val computedOffsetPx = with(density) { totalOffsetDp.toPx() }

    // Orientation toggle handler
    fun toggleOrientation() {
        val act = activity ?: return
        val currentlyLandscape = when (act.requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> true
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT -> false
            else -> isLandscape
        }
        val next = if (currentlyLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (act.requestedOrientation != next) {
            act.requestedOrientation = next
        }
    }

    // Initialize ExoPlayer with custom HTTP headers for HLS (Referer / User-Agent) & Subtitles
    val ownsExoPlayer = request.exoPlayerOverride == null
    val exoPlayer = remember(effectiveAnimeId, effectiveEpisodeNumber, offlineLocalFilePath, isExplicitOfflineLaunch, request.exoPlayerOverride) {
        (request.exoPlayerOverride ?: run {
            val netManager = AniCoreNetworkManager.getInstance(context)
            val geckoManager = runCatching {
                com.example.data.anicli.MiruroGeckoManager.getInstance(context)
            }.getOrNull()
            val isMiruroMedia = com.example.data.anicli.MiruroHostPolicy.isMiruroHttpsUrl(stream.url) ||
                com.example.data.anicli.MiruroHostPolicy.isMiruroHttpsUrl(onlineStream?.url) ||
                stream.subtitles.any { com.example.data.anicli.MiruroHostPolicy.isMiruroHttpsUrl(it.url) } ||
                (onlineStream?.subtitles?.any { com.example.data.anicli.MiruroHostPolicy.isMiruroHttpsUrl(it.url) } == true)
            val callFactory = okhttp3.Call.Factory { request ->
                val outgoing = if (isMiruroMedia) {
                    val hdrMap = LinkedHashMap<String, String>()
                    request.headers.forEach { (k, v) -> hdrMap[k] = v }
                    val sanitized = SubtitleLoadSupport.buildMiruroEffectiveHeaders(
                        targetUrl = request.url.toString(),
                        headers = hdrMap,
                        fallbackUserAgent = geckoManager?.getResolvedUserAgent()
                    )
                    val rb = request.newBuilder()
                    request.headers.names().forEach { name -> rb.removeHeader(name) }
                    sanitized.forEach { (k, v) -> rb.header(k, v) }
                    rb.build()
                } else {
                    request
                }
                netManager
                    .getOkHttpClient(com.example.network.TrafficPurpose.STREAM)
                    .newCall(outgoing)
            }

            val mergedHeaders = SubtitleLoadSupport.deduplicateHeadersCaseInsensitive(
                initialSession.onlineHeaders + (onlineStream?.headers ?: emptyMap()) + stream.headers
            )
            val resolvedUa = com.example.data.anicli.MiruroHeaderPolicy.findHeaderIgnoreCase(mergedHeaders, "User-Agent")
                ?: (if (isMiruroMedia) geckoManager?.getResolvedUserAgent() else null)
                ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

            val httpDataSourceFactory = OkHttpDataSource.Factory(callFactory).apply {
                setUserAgent(resolvedUa)
                val reqHeaders = mutableMapOf<String, String>()
                mergedHeaders.forEach { (k, v) ->
                    reqHeaders[k] = v
                }
                if (reqHeaders.isNotEmpty()) {
                    setDefaultRequestProperties(reqHeaders)
                }
            }
            val routingDataSourceFactory = MiruroRoutingDataSourceFactory(
                fallbackFactory = httpDataSourceFactory,
                geckoManager = geckoManager,
                isVpnConnected = { netManager.shouldBypassGeckoMediaForAether() },
                defaultHeaders = mergedHeaders
            )

            val defaultDataSourceFactory = DefaultDataSource.Factory(context, routingDataSourceFactory)
            val mediaSourceFactory = DefaultMediaSourceFactory(context)
                .setDataSourceFactory(defaultDataSourceFactory)

            val loadControl = PlaybackBufferConfig.createLoadControl()

            ExoPlayer.Builder(context)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                .setUsePlatformDiagnostics(false)
                .build()
        }).apply {
            val paramsBuilder = trackSelectionParameters.buildUpon()
            if (currentAudioVariant != null && currentAudioVariant!!.languageCode.isNotBlank()) {
                paramsBuilder.setPreferredAudioLanguage(currentAudioVariant!!.languageCode)
            }
            val targetHeight = initialSession.videoHeightConstraint
            if (!initialSession.isPlayingLocalVideo && targetHeight > 0) {
                paramsBuilder
                    .setMaxVideoSize(Int.MAX_VALUE, targetHeight)
                    .setMinVideoSize(0, targetHeight)
            }
            val selectedSub = initialSession.selectedSubtitle
            if (initialSession.selectedSubtitleLabel == "Off") {
                paramsBuilder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                pendingSubtitleSelection = null
            } else if (selectedSub != null) {
                paramsBuilder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                if (selectedSub.language.isNotBlank()) {
                    paramsBuilder.setPreferredTextLanguage(selectedSub.language)
                }
                pendingSubtitleSelection = selectedSub.label to selectedSub.language
            }
            trackSelectionParameters = paramsBuilder.build()

            if (ownsExoPlayer) {
                val subtitleConfigs = activeSubtitleTracks.mapNotNull { sub ->
                    val isSubSelected = when {
                        initialSession.selectedSubtitleLabel.equals("Off", ignoreCase = true) -> false
                        selectedSub != null -> sub.label == selectedSub.label
                        else -> sub.isDefault
                    }
                    buildSubtitleConfig(
                        rawUrl = sub.url,
                        language = sub.language,
                        label = sub.label,
                        isSelected = isSubSelected
                    )
                }
                Log.d(
                    "Media3PlayerView",
                    "[Subtitle] init configs=${subtitleConfigs.size}/${activeSubtitleTracks.size} " +
                        "selected=${initialSession.selectedSubtitleLabel}"
                )

                val targetUri = if (isExplicitOfflineLaunch) {
                    initialSession.activeVideoUrl
                } else {
                    initialSession.activeVideoUrl.ifBlank { stream.url }
                }
                if (targetUri.isNotBlank()) {
                    val mediaItem = MediaItem.Builder()
                        .setUri(Uri.parse(targetUri))
                        .setSubtitleConfigurations(subtitleConfigs)
                        .build()

                    setMediaItem(mediaItem)
                    if (request.initialPositionMs > 0L) {
                        seekTo(request.initialPositionMs)
                    }
                    prepare()
                    playWhenReady = true
                }
            }
        }
    }

    fun normalizeIsoLanguage(raw: String): String {
        val base = raw.trim().lowercase().substringBefore('-').substringBefore('_')
        return when (base) {
            "eng", "en" -> "en"
            "jpn", "ja", "jp" -> "ja"
            "spa", "es" -> "es"
            "por", "pt" -> "pt"
            "ara", "ar" -> "ar"
            "fre", "fra", "fr" -> "fr"
            "ger", "deu", "de" -> "de"
            "ita", "it" -> "it"
            "rus", "ru" -> "ru"
            "hin", "hi" -> "hi"
            "pol", "pl" -> "pl"
            "tha", "th" -> "th"
            "tur", "tr" -> "tr"
            "vie", "vi" -> "vi"
            "ind", "id" -> "id"
            "kor", "ko" -> "ko"
            "chi", "zho", "zh" -> "zh"
            else -> base
        }
    }

    fun findMatchingAudioOverride(player: ExoPlayer, variant: AudioVariantOption?): TrackSelectionOverride? {
        if (variant == null) return null
        val audioGroups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isEmpty()) return null

        if (variant.audioTrackName.isNotBlank()) {
            for (group in audioGroups) {
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    if (fmt.label?.equals(variant.audioTrackName, ignoreCase = true) == true) {
                        return TrackSelectionOverride(group.mediaTrackGroup, listOf(i))
                    }
                }
            }
        }
        if (variant.languageCode.isNotBlank()) {
            val targetIso = normalizeIsoLanguage(variant.languageCode)
            for (group in audioGroups) {
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    val fmtIso = normalizeIsoLanguage(fmt.language.orEmpty())
                    if (fmtIso.isNotBlank() && fmtIso == targetIso) {
                        return TrackSelectionOverride(group.mediaTrackGroup, listOf(i))
                    }
                }
            }
        }
        return null
    }

    fun applyAudioVariantToPlayer(player: ExoPlayer, variant: AudioVariantOption?) {
        if (variant == null) return
        val builder = player.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)

        if (variant.languageCode.isNotBlank()) {
            builder.setPreferredAudioLanguage(variant.languageCode)
        }

        val matchedOverride = findMatchingAudioOverride(player, variant)
        if (matchedOverride != null) {
            builder.addOverride(matchedOverride)
        }

        player.trackSelectionParameters = builder.build()
    }

    fun applySubtitleSelectionToPlayer(
        player: ExoPlayer,
        targetLabel: String,
        targetLanguage: String
    ): Boolean {
        if (targetLabel.equals("Off", ignoreCase = true)) {
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            return true
        }
        val textGroups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        if (textGroups.isEmpty()) return false

        var matchedOverride: TrackSelectionOverride? = null
        // Pass 1: exact label match (prefer supported tracks)
        for (requireSupported in listOf(true, false)) {
            for (group in textGroups) {
                for (i in 0 until group.length) {
                    if (requireSupported && !group.isTrackSupported(i)) continue
                    val fmt = group.getTrackFormat(i)
                    if (fmt.label?.equals(targetLabel, ignoreCase = true) == true) {
                        matchedOverride = TrackSelectionOverride(group.mediaTrackGroup, listOf(i))
                        break
                    }
                }
                if (matchedOverride != null) break
            }
            if (matchedOverride != null) break
        }
        // Pass 2: ISO language match (prefer supported tracks)
        if (matchedOverride == null && targetLanguage.isNotBlank()) {
            val targetIso = normalizeIsoLanguage(targetLanguage)
            for (requireSupported in listOf(true, false)) {
                for (group in textGroups) {
                    for (i in 0 until group.length) {
                        if (requireSupported && !group.isTrackSupported(i)) continue
                        val fmt = group.getTrackFormat(i)
                        val fmtIso = normalizeIsoLanguage(fmt.language.orEmpty())
                        if (fmtIso.isNotBlank() && fmtIso == targetIso) {
                            matchedOverride = TrackSelectionOverride(group.mediaTrackGroup, listOf(i))
                            break
                        }
                    }
                    if (matchedOverride != null) break
                }
                if (matchedOverride != null) break
            }
        }
        if (matchedOverride != null) {
            val builder = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(matchedOverride)
            if (targetLanguage.isNotBlank()) {
                builder.setPreferredTextLanguage(targetLanguage)
            }
            player.trackSelectionParameters = builder.build()
            return true
        }
        return false
    }

    fun switchAudioVariantLive(variant: AudioVariantOption) {
        showAudioDialog = false
        dubSwitchError = null
        if (currentAudioVariant?.id == variant.id && !isSwitchingDub) {
            return
        }

        val resumePos = exoPlayer.currentPosition
            .coerceAtLeast(currentPosition)
            .coerceAtLeast(if (currentPosition == 0L) request.initialPositionMs else 0L)
        val wasPlaying = isPlaying
        val preservedSubtitleLabel = currentSubtitleLabel
        val preservedSubtitleLang = activeSubtitleTracks
            .firstOrNull { it.label == preservedSubtitleLabel }?.language.orEmpty()
        val preservedQualityLabel = currentQualityLabel
        val previousVariant = currentAudioVariant

        val inPlaceAudioMatch = if (exoPlayer.currentTracks.groups.count { it.type == C.TRACK_TYPE_AUDIO } > 0 &&
            (activeAvailableAudioVariants.size > 1 && variant.audioTrackName.isNotBlank())
        ) {
            val totalAudioTracks = exoPlayer.currentTracks.groups
                .filter { it.type == C.TRACK_TYPE_AUDIO }
                .sumOf { it.length }
            if (totalAudioTracks > 1) findMatchingAudioOverride(exoPlayer, variant) else null
        } else {
            null
        }
        if (inPlaceAudioMatch != null) {
            currentAudioVariant = variant
            applyAudioVariantToPlayer(exoPlayer, variant)
            request.onAudioVariantSelected?.invoke(variant, resumePos)
            return
        }

        dubSwitchJob?.cancel()
        val requestGen = ++dubSwitchGeneration

        dubSwitchJob = coroutineScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val resolver = request.onResolveAudioVariantStream
            if (resolver != null) {
                isSwitchingDub = true
                try {
                    val resolved = resolver.invoke(variant)
                    if (requestGen != dubSwitchGeneration) return@launch

                    val resolvedAudio = resolved?.selectedAudioVariant
                    if (resolved == null || resolved.url.isBlank()) {
                        currentAudioVariant = previousVariant
                        dubSwitchError = "${variant.label} is unavailable for this episode."
                        return@launch
                    }
                    val isCompatible = if (variant.isSub) {
                        resolvedAudio == null || resolvedAudio.isSub
                    } else {
                        resolvedAudio != null && !resolvedAudio.isSub &&
                            (resolvedAudio.id.equals(variant.id, ignoreCase = true) ||
                                resolvedAudio.serverMode.equals(variant.serverMode, ignoreCase = true))
                    }

                    if (!isCompatible) {
                        currentAudioVariant = previousVariant
                        dubSwitchError = "${variant.label} is unavailable for this episode."
                        return@launch
                    }

                    val activeVariant = resolved.selectedAudioVariant ?: variant
                    currentAudioVariant = activeVariant
                    activeOnlineStream = resolved
                    if (resolved.availableAudioVariants.isNotEmpty()) {
                        activeAvailableAudioVariants = resolved.availableAudioVariants
                    }
                    request.onAudioVariantSelected?.invoke(activeVariant, resumePos)

                    if (resolved.url.startsWith("http", ignoreCase = true)) {
                        val inspected = downloadManager.inspectAvailableQualities(
                            streamUrl = resolved.url,
                            headers = resolved.headers
                        )
                        if (requestGen != dubSwitchGeneration) return@launch
                        discoveredOnlineQualities = inspected
                        discoveredVideoHeights = emptySet()
                    }
                } catch (e: Exception) {
                    if (requestGen == dubSwitchGeneration) {
                        currentAudioVariant = previousVariant
                        dubSwitchError = e.message ?: "Failed to switch to ${variant.label}."
                        isSwitchingDub = false
                    }
                    return@launch
                } finally {
                    if (requestGen == dubSwitchGeneration) {
                        isSwitchingDub = false
                    }
                }
            } else {
                currentAudioVariant = variant
                request.onAudioVariantSelected?.invoke(variant, resumePos)
            }

            if (requestGen != dubSwitchGeneration) return@launch

            val updated = recomputePlaybackSession(
                requestedQuality = preservedQualityLabel,
                requestedSubtitle = preservedSubtitleLabel
            )
            currentQualityLabel = updated.selectedQualityLabel
            currentSubtitleLabel = updated.selectedSubtitleLabel
            activeSubtitleTracks = updated.availableSubtitles.map { sub ->
                sub.toSubtitleTrack(isDefault = sub.label == updated.selectedSubtitleLabel)
            }

            val targetVideoUrl = updated.activeVideoUrl.ifBlank {
                activeOnlineStream.url.ifBlank { stream.url }
            }

            if (targetVideoUrl.isNotBlank()) {
                val subConfigs = updated.availableSubtitles.mapNotNull { sub ->
                    buildSubtitleConfig(
                        rawUrl = sub.resolvedUrl,
                        language = sub.language,
                        label = sub.label,
                        isSelected = sub.label == updated.selectedSubtitleLabel
                    )
                }
                pendingSubtitleSelection = if (updated.selectedSubtitleLabel.equals("Off", ignoreCase = true)) {
                    null
                } else {
                    updated.selectedSubtitleLabel to (
                        updated.availableSubtitles.firstOrNull { it.label == updated.selectedSubtitleLabel }?.language
                            ?: preservedSubtitleLang
                    )
                }
                val newMediaItem = MediaItem.Builder()
                    .setUri(Uri.parse(targetVideoUrl))
                    .setSubtitleConfigurations(subConfigs)
                    .build()

                exoPlayer.setMediaItem(newMediaItem, resumePos)
                exoPlayer.prepare()
                exoPlayer.playWhenReady = wasPlaying
                currentPosition = resumePos
                activeVideoUri = targetVideoUrl
                isPlayingLocalFile = updated.isPlayingLocalVideo || targetVideoUrl.startsWith("file:")
            }

            applyAudioVariantToPlayer(exoPlayer, currentAudioVariant)

            val targetHeight = updated.videoHeightConstraint
            if (isPlayingLocalFile || targetHeight == 0) {
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                    .setMinVideoSize(0, 0)
                    .build()
            } else {
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .setMaxVideoSize(Int.MAX_VALUE, targetHeight)
                    .setMinVideoSize(0, targetHeight)
                    .build()
            }
        }
    }

    LaunchedEffect(exoPlayer, currentAudioVariant?.id) {
        applyAudioVariantToPlayer(exoPlayer, currentAudioVariant)
    }

    fun startTranslation(targetLang: TargetLanguage, providerId: String) {
        if (translationState == TranslationState.RUNNING && translationJob?.isActive == true) {
            return
        }
        lastTargetLanguage = targetLang
        lastSelectedProviderId = providerId
        translationState = TranslationState.RUNNING
        showLanguageSelectDialog = false
        isTranslating = true
        translationError = null
        translationErrorInfo = null
        translationProgressCurrent = 0
        translationProgressTotal = 0
        translationProviderName = translationEngine.providerManager.repository.getProviderConfig(providerId)?.displayName.orEmpty()
        translationStatusText = "Preparing subtitle translation..."

        val nonAiTracks = activeSubtitleTracks.filter {
            !it.label.startsWith("✨") && !translationEngine.cache.isCachedTranslatedFile(it.url)
        }
        val sourceTrack = nonAiTracks.firstOrNull { it.language.startsWith("en") }
            ?: nonAiTracks.firstOrNull { it.isDefault }
            ?: nonAiTracks.firstOrNull()

        if (sourceTrack == null) {
            isTranslating = false
            translationState = TranslationState.FAILED_WAITING_FOR_USER
            val onlyAiAvailable = activeSubtitleTracks.isNotEmpty()
            translationError = if (onlyAiAvailable) {
                "Only an AI-translated subtitle track is currently available; no original source subtitle track was found to translate."
            } else {
                "No source subtitle tracks available for this stream."
            }
            translationErrorInfo = TranslationErrorInfo(
                userSummary = if (onlyAiAvailable) "No original source subtitle track found." else "No source subtitle track found.",
                provider = "Local player",
                model = "N/A",
                chunkInfo = "0 / 0",
                httpStatus = "N/A",
                stage = "Track selection",
                errorMessage = translationError.orEmpty()
            )
            return
        }

        translationJob = coroutineScope.launch {
            try {
                val result = translationEngine.translateSubtitleTrack(
                    animeId = effectiveAnimeId,
                    episodeNumber = effectiveEpisodeNumber,
                    sourceTrack = sourceTrack,
                    targetLanguageCode = targetLang.code,
                    targetLanguageDisplayName = targetLang.displayName,
                    providerId = providerId,
                    headers = currentSession.onlineHeaders + (onlineStream?.headers ?: emptyMap()) + stream.headers,
                    onProgress = { current, total, provider, status ->
                        translationProgressCurrent = current
                        translationProgressTotal = total
                        translationProviderName = provider
                        translationStatusText = status
                    }
                )

                result.onSuccess { newTrack ->
                    isTranslating = false
                    translationState = TranslationState.COMPLETED
                    try {
                        val currentPos = exoPlayer.currentPosition
                        cachedAiSubtitles = listOf(newTrack) + cachedAiSubtitles.filter { it.label != newTrack.label }
                        val updatedTracks = listOf(newTrack) + activeSubtitleTracks.filter { it.label != newTrack.label }
                        val validTracks = updatedTracks.filter { it.url.isNotBlank() }
                        activeSubtitleTracks = validTracks
                        currentSubtitleLabel = newTrack.label
                        recomputePlaybackSession(
                            requestedQuality = currentQualityLabel,
                            requestedSubtitle = newTrack.label
                        )

                        val newConfigs = validTracks.mapNotNull { sub ->
                            try {
                                buildSubtitleConfig(
                                    rawUrl = sub.url,
                                    language = sub.language,
                                    label = sub.label,
                                    isSelected = sub.label == newTrack.label
                                )
                            } catch (e: Exception) {
                                Log.w("Media3PlayerView", "Skipping subtitle config for ${sub.label}: ${e.message}")
                                null
                            }
                        }

                        pendingSubtitleSelection = newTrack.label to newTrack.language
                        val newMediaItem = MediaItem.Builder()
                            .setUri(Uri.parse(activeVideoUri))
                            .setSubtitleConfigurations(newConfigs)
                            .build()

                        exoPlayer.setMediaItem(newMediaItem, currentPos)
                        exoPlayer.prepare()
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setPreferredTextLanguage(newTrack.language)
                            .build()
                        exoPlayer.play()
                        currentSubtitleLabel = newTrack.label
                        latestOnPreferencesChanged?.invoke(currentQualityLabel, newTrack.label, subtitleDelayMs)
                    } catch (e: Exception) {
                        Log.e("Media3PlayerView", "Error attaching translated subtitle to player", e)
                        translationState = TranslationState.FAILED_WAITING_FOR_USER
                        translationError = e.localizedMessage ?: "Failed to attach translated subtitle"
                        translationErrorInfo = TranslationErrorInfo(
                            userSummary = "Translation finished, but could not attach subtitle to player.",
                            provider = translationProviderName.ifBlank { "Local player" },
                            model = "N/A",
                            chunkInfo = "Done",
                            httpStatus = "N/A",
                            stage = "Player registration",
                            errorMessage = e.localizedMessage ?: "Player error"
                        )
                    }
                }.onFailure { e ->
                    isTranslating = false
                    if (e !is CancellationException) {
                        translationState = TranslationState.FAILED_WAITING_FOR_USER
                        if (e is TranslationPipelineException) {
                            translationErrorInfo = e.info
                            translationError = e.info.errorMessage
                        } else {
                            val info = createTranslationErrorInfo(
                                userSummary = "Translation failed.",
                                provider = translationProviderName.ifBlank { "Google AI Studio" },
                                model = "N/A",
                                stage = "Translation execution",
                                throwable = e,
                                customErrorMessage = e.localizedMessage ?: "Unknown failure"
                            )
                            translationErrorInfo = info
                            translationError = info.errorMessage
                        }
                    } else {
                        translationState = TranslationState.IDLE
                    }
                }
            } catch (e: CancellationException) {
                isTranslating = false
                translationState = TranslationState.IDLE
            } catch (t: Throwable) {
                isTranslating = false
                translationState = TranslationState.FAILED_WAITING_FOR_USER
                Log.e("Media3PlayerView", "Unhandled translation coroutine error", t)
                val info = createTranslationErrorInfo(
                    userSummary = "Unexpected error during translation.",
                    provider = translationProviderName.ifBlank { "Google AI Studio" },
                    model = "N/A",
                    stage = "Pipeline error",
                    throwable = t,
                    customErrorMessage = t.localizedMessage ?: t.javaClass.simpleName
                )
                translationErrorInfo = info
                translationError = info.errorMessage
            }
        }
    }

    fun flushProgress() {
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = exoPlayer.duration.coerceAtLeast(0L)
        // Guard against overwriting an existing saved resume position with 0ms before initial seek applies
        if (pos == 0L && request.initialPositionMs > 0L && !wasPlayingBeforeEnded) return
        if (pos > 0L || dur > 0L) {
            lastSavedPos = pos
            lastSaveTime = System.currentTimeMillis()
            latestOnPlaybackProgress?.invoke(pos, dur)
        }
    }

    // Exit handler restoring default orientation, system bars, and screen timeout
    fun handleExit() {
        translationJob?.cancel()
        flushProgress()
        if (window != null) {
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        request.onBack()
    }

    BackHandler {
        handleExit()
    }

    // Player events listener including track detection
    DisposableEffect(exoPlayer, ownsExoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing) {
                    wasPlayingBeforeEnded = true
                } else {
                    flushProgress()
                }
            }

            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                liveCues = cueGroup.cues
                val currentPtsUs = if (cueGroup.presentationTimeUs != androidx.media3.common.C.TIME_UNSET) {
                    cueGroup.presentationTimeUs
                } else {
                    exoPlayer.currentPosition * 1000L
                }
                cueHistory[currentPtsUs] = cueGroup.cues
                // Keep history trimmed to recent 10 minutes (600 seconds) to avoid unbounded growth
                val pruneThreshold = currentPtsUs - 600_000_000L
                while (cueHistory.isNotEmpty() && cueHistory.firstKey() < pruneThreshold) {
                    cueHistory.pollFirstEntry()
                }
            }

            override fun onIsLoadingChanged(isLoading: Boolean) {
                bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                duration = exoPlayer.duration.coerceAtLeast(0L)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                duration = exoPlayer.duration.coerceAtLeast(0L)
                bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                currentPosition = exoPlayer.currentPosition.coerceAtLeast(0L)
                bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                duration = exoPlayer.duration.coerceAtLeast(0L)
                if (duration > 0L &&
                    currentPosition < (duration - 2500L).coerceAtLeast(0L) &&
                    exoPlayer.playbackState != Player.STATE_ENDED
                ) {
                    hasCompletedPlayback = false
                    showAutoNextCountdown = false
                    autoNextCancelledForEpisode = false
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                duration = exoPlayer.duration.coerceAtLeast(0L)
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        isBuffering = true
                        playbackError = null
                    }
                    Player.STATE_READY -> {
                        isBuffering = false
                        playbackError = null
                        if (exoPlayer.isPlaying || exoPlayer.playWhenReady) {
                            wasPlayingBeforeEnded = true
                        }
                        if (duration > 0L && exoPlayer.currentPosition < (duration - 2500L).coerceAtLeast(0L)) {
                            hasCompletedPlayback = false
                        }
                    }
                    Player.STATE_ENDED -> {
                        isBuffering = false
                        isPlaying = false
                        flushProgress()
                        val dur = exoPlayer.duration.coerceAtLeast(0L)
                        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                        val notFromManualEndSeek = (System.currentTimeMillis() - lastManualSeekNearEndAtMs) > 1500L
                        val isGenuineCompletion = !latestIsDraggingSlider &&
                            notFromManualEndSeek &&
                            (wasPlayingBeforeEnded || exoPlayer.playWhenReady)
                        if (isGenuineCompletion) {
                            latestOnPlaybackCompleted?.invoke(pos.coerceAtLeast(dur), dur)
                        }
                        if (isGenuineCompletion &&
                            !hasCompletedPlayback &&
                            !autoNextCancelledForEpisode &&
                            latestAutoNextEnabled &&
                            latestOnNextEpisode != null &&
                            !latestNextEpisodeLabel.isNullOrBlank() &&
                            !latestIsEpisodeTransitioning
                        ) {
                            hasCompletedPlayback = true
                            showAutoNextCountdown = true
                        }
                    }
                    Player.STATE_IDLE -> {
                        isBuffering = false
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                playbackError = error.message ?: "Failed to play stream"
            }

            override fun onTracksChanged(tracks: Tracks) {
                // 1. Text tracks (Subtitles): capture ExoPlayer TrackGroups while preserving all online/local options
                val newTextGroups = mutableMapOf<String, Pair<TrackGroup, Int>>()
                var foundSelectedSub = false
                var activeSubName = currentSubtitleLabel

                for (group in tracks.groups) {
                    if (group.type == C.TRACK_TYPE_TEXT) {
                        for (i in 0 until group.length) {
                            val format = group.getTrackFormat(i)
                            val label = format.label?.takeIf { it.isNotBlank() }
                                ?: format.language?.takeIf { it.isNotBlank() }
                                ?: "Subtitle ${newTextGroups.size + 1}"
                            val isSelected = group.isTrackSelected(i)
                            if (isSelected) {
                                foundSelectedSub = true
                                activeSubName = label
                            }
                            newTextGroups[label] = group.mediaTrackGroup to i
                        }
                    }
                }
                discoveredTextGroups = newTextGroups
                val pendingSub = pendingSubtitleSelection
                if (pendingSub != null && newTextGroups.isNotEmpty()) {
                    val (targetLabel, targetLang) = pendingSub
                    if (applySubtitleSelectionToPlayer(exoPlayer, targetLabel, targetLang)) {
                        pendingSubtitleSelection = null
                        currentSubtitleLabel = targetLabel
                    }
                } else if (foundSelectedSub && !currentSubtitleLabel.equals("Off", ignoreCase = true)) {
                    currentSubtitleLabel = activeSubName
                }

                // 2. Video tracks (Quality): merge discovered heights without wiping out online qualities
                val heights = mutableSetOf<Int>()
                heights.addAll(discoveredVideoHeights)
                for (group in tracks.groups) {
                    if (group.type == C.TRACK_TYPE_VIDEO) {
                        for (i in 0 until group.length) {
                            val format = group.getTrackFormat(i)
                            if (format.height > 0) {
                                heights.add(format.height)
                            }
                        }
                    }
                }
                discoveredVideoHeights = heights
                applyAudioVariantToPlayer(exoPlayer, currentAudioVariant)
                recomputePlaybackSession(
                    requestedQuality = currentQualityLabel,
                    requestedSubtitle = currentSubtitleLabel
                )
            }
        }
        exoPlayer.addListener(listener)

        val analyticsListener = object : AnalyticsListener {
            override fun onTracksChanged(
                eventTime: AnalyticsListener.EventTime,
                tracks: Tracks
            ) {
                val textSummary = buildList {
                    for (group in tracks.groups) {
                        if (group.type == C.TRACK_TYPE_TEXT) {
                            for (i in 0 until group.length) {
                                val fmt = group.getTrackFormat(i)
                                add(
                                    "${fmt.label ?: fmt.language ?: "und"}" +
                                        "(mime=${fmt.sampleMimeType ?: fmt.containerMimeType ?: "?"}," +
                                        "sup=${group.isTrackSupported(i)},sel=${group.isTrackSelected(i)})"
                                )
                            }
                        }
                    }
                }
                if (textSummary.isNotEmpty() || activeSubtitleTracks.isNotEmpty()) {
                    Log.d(
                        "Media3PlayerView",
                        "[Subtitle] tracksChanged count=${textSummary.size} selectedUi=$currentSubtitleLabel " +
                            "tracks=[${textSummary.joinToString(", ")}]"
                    )
                }
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean
            ) {
                val failedUri = loadEventInfo.uri.toString()
                val normalizedFailed = SubtitleLoadSupport.normalizeSubtitleUrl(failedUri)
                val matchesSubtitleTrack = mediaLoadData.trackType == C.TRACK_TYPE_TEXT ||
                    (normalizedFailed != null && activeSubtitleTracks.any {
                        SubtitleLoadSupport.normalizeSubtitleUrl(it.url) == normalizedFailed
                    })
                if (!matchesSubtitleTrack) return

                val httpStatus = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                Log.w(
                    "Media3PlayerView",
                    "[Subtitle] loadError uri=${MiruroDiagnosticsSanitizer.sanitizeUrl(failedUri)} " +
                        "trackType=${mediaLoadData.trackType} httpStatus=$httpStatus canceled=$wasCanceled " +
                        "error=${error.javaClass.simpleName}: ${MiruroDiagnosticsSanitizer.sanitizeText(error.message.orEmpty())}"
                )
                if (normalizedFailed != null &&
                    SubtitleLoadSupport.isRemoteHttpUrl(normalizedFailed) &&
                    !cachedPlaybackSubtitles.containsKey(normalizedFailed) &&
                    attemptedSubtitleRecoveries.add(normalizedFailed)
                ) {
                    subtitleRecoveryTrigger = normalizedFailed to "load_error_${httpStatus ?: error.javaClass.simpleName}"
                }
            }
        }
        exoPlayer.addAnalyticsListener(analyticsListener)

        onDispose {
            flushProgress()
            exoPlayer.removeAnalyticsListener(analyticsListener)
            exoPlayer.removeListener(listener)
            if (ownsExoPlayer) {
                exoPlayer.release()
            }
        }
    }

    fun applyCachedSubtitleToPlayerIfActive(targetNormalizedUrl: String, cached: SubtitleLoadSupport.CachedSubtitleResult) {
        if (!ownsExoPlayer) return
        if (currentSubtitleLabel.equals("Off", ignoreCase = true)) return
        val selectedTrack = activeSubtitleTracks.firstOrNull {
            it.label.equals(currentSubtitleLabel, ignoreCase = true)
        } ?: return
        val selectedUrlNorm = SubtitleLoadSupport.normalizeSubtitleUrl(selectedTrack.url)
        val shouldReload = selectedUrlNorm == targetNormalizedUrl
        if (!shouldReload) return
        val targetVideoUrl = activeVideoUri.ifBlank { currentSession.activeVideoUrl }
        if (targetVideoUrl.isBlank()) return

        val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val wasPlaying = exoPlayer.playWhenReady
        val subConfigs = activeSubtitleTracks.mapNotNull { sub ->
            val subNorm = SubtitleLoadSupport.normalizeSubtitleUrl(sub.url)
            val override = if (subNorm == targetNormalizedUrl) cached else cachedPlaybackSubtitles[subNorm]
            SubtitleLoadSupport.buildMedia3SubtitleConfiguration(
                rawUrl = override?.fileUri ?: sub.url,
                language = sub.language,
                label = sub.label,
                isSelected = sub.label.equals(currentSubtitleLabel, ignoreCase = true),
                mimeTypeOverride = override?.mimeType
            )
        }
        pendingSubtitleSelection = selectedTrack.label to selectedTrack.language
        val newMediaItem = MediaItem.Builder()
            .setUri(Uri.parse(targetVideoUrl))
            .setSubtitleConfigurations(subConfigs)
            .build()
        exoPlayer.setMediaItem(newMediaItem, currentPos)
        exoPlayer.prepare()
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(selectedTrack.language)
            .build()
        applyAudioVariantToPlayer(exoPlayer, currentAudioVariant)
        exoPlayer.playWhenReady = wasPlaying
        Log.i(
            "Media3PlayerView",
            "[Subtitle] attached verified local subtitle label=${selectedTrack.label} mime=${cached.mimeType} bytes=${cached.sizeBytes}"
        )
    }

    // Reactive fallback: recover any remote subtitle that Media3 failed to load/parse
    LaunchedEffect(subtitleRecoveryTrigger, effectiveAnimeId, effectiveEpisodeNumber) {
        val (failedUrl, reason) = subtitleRecoveryTrigger ?: return@LaunchedEffect
        subtitleRecoveryTrigger = null
        if (!ownsExoPlayer || currentSubtitleLabel.equals("Off", ignoreCase = true)) return@LaunchedEffect
        if (cachedPlaybackSubtitles.containsKey(failedUrl)) return@LaunchedEffect
        val reqHeaders = SubtitleLoadSupport.deduplicateHeadersCaseInsensitive(
            currentSession.onlineHeaders + (onlineStream?.headers ?: emptyMap()) + stream.headers
        )
        Log.d(
            "Media3PlayerView",
            "[Subtitle] starting recovery reason=$reason url=${MiruroDiagnosticsSanitizer.sanitizeUrl(failedUrl)}"
        )
        val cached = SubtitleLoadSupport.fetchAndCacheSubtitleForPlayback(
            context = context,
            rawUrl = failedUrl,
            headers = reqHeaders
        ) ?: return@LaunchedEffect
        cachedPlaybackSubtitles = cachedPlaybackSubtitles + (failedUrl to cached)
        applyCachedSubtitleToPlayerIfActive(failedUrl, cached)
    }

    // Targeted sniff for extensionless remote subtitle URLs (where Media3 cannot infer SRT/ASS/SSA)
    LaunchedEffect(currentSubtitleLabel, activeSubtitleTracks, effectiveAnimeId, effectiveEpisodeNumber) {
        if (!ownsExoPlayer || currentSubtitleLabel.equals("Off", ignoreCase = true)) return@LaunchedEffect
        val selectedTrack = activeSubtitleTracks.firstOrNull {
            it.label.equals(currentSubtitleLabel, ignoreCase = true)
        } ?: return@LaunchedEffect
        val normalizedUrl = SubtitleLoadSupport.normalizeSubtitleUrl(selectedTrack.url) ?: return@LaunchedEffect
        if (!SubtitleLoadSupport.isRemoteHttpUrl(normalizedUrl)) return@LaunchedEffect
        if (SubtitleLoadSupport.hasExplicitSubtitleExtension(normalizedUrl)) return@LaunchedEffect
        if (cachedPlaybackSubtitles.containsKey(normalizedUrl)) return@LaunchedEffect
        if (!attemptedSubtitleRecoveries.add(normalizedUrl)) return@LaunchedEffect

        val reqHeaders = SubtitleLoadSupport.deduplicateHeadersCaseInsensitive(
            currentSession.onlineHeaders + (onlineStream?.headers ?: emptyMap()) + stream.headers
        )
        val cached = SubtitleLoadSupport.fetchAndCacheSubtitleForPlayback(
            context = context,
            rawUrl = normalizedUrl,
            headers = reqHeaders
        ) ?: return@LaunchedEffect
        cachedPlaybackSubtitles = cachedPlaybackSubtitles + (normalizedUrl to cached)
        applyCachedSubtitleToPlayerIfActive(normalizedUrl, cached)
    }

    // Periodic time progress updater with throttled persistence & buffer diagnostics
    LaunchedEffect(exoPlayer) {
        var lastDiagLogTime = 0L
        while (isActive) {
            if (!isDraggingSlider) {
                currentPosition = exoPlayer.currentPosition.coerceAtLeast(0L)
                duration = exoPlayer.duration.coerceAtLeast(0L)
                if (duration > 0) {
                    sliderPosition = (currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                }
            }
            bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L)
            if (duration <= 0L && exoPlayer.duration > 0L) {
                duration = exoPlayer.duration.coerceAtLeast(0L)
            }

            val now = System.currentTimeMillis()
            if (isPlaying) {
                if (now - lastSaveTime >= 3000L && abs(currentPosition - lastSavedPos) >= 1000L) {
                    flushProgress()
                }
            }

            // Periodic internal buffer diagnostic logging (every 5s when media is active)
            if (now - lastDiagLogTime >= 5000L && duration > 0L) {
                lastDiagLogTime = now
                val diag = PlaybackBufferConfig.getDiagnostic(
                    currentPositionMs = currentPosition,
                    bufferedPositionMs = bufferedPosition,
                    durationMs = duration,
                    isLoading = exoPlayer.isLoading,
                    isLive = exoPlayer.isCurrentMediaItemLive
                )
                Log.d("AniCorePlayer", "[Buffer Diagnostic] ${diag.formatSummary()} | Quality: $currentQualityLabel")
            }

            if (subtitleDelayMs != 0L) {
                val currentPtsUs = exoPlayer.currentPosition * 1000L
                val lookupTimeUs = currentPtsUs - (subtitleDelayMs * 1000L)
                val entry = cueHistory.floorEntry(lookupTimeUs)
                delayedCues = entry?.value ?: emptyList()
            }

            if (isPlaying) {
                delay(if (subtitleDelayMs != 0L) 100L else 500L)
            } else {
                delay(if (subtitleDelayMs != 0L) 100L else 1000L)
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        flushProgress()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        flushProgress()
    }

    // Auto-hide controls after 4 seconds of active playback
    LaunchedEffect(
        controlsVisible,
        isPlaying,
        isBuffering,
        playbackError,
        duration,
        isSwitchingDub,
        request.isEpisodeTransitioning,
        dubSwitchError,
        showAudioDialog,
        showQualityDialog,
        showSubtitleDialog
    ) {
        if (controlsVisible &&
            isPlaying &&
            !isBuffering &&
            playbackError == null &&
            duration > 0L &&
            !isSwitchingDub &&
            !request.isEpisodeTransitioning &&
            dubSwitchError == null &&
            !showAudioDialog &&
            !showQualityDialog &&
            !showSubtitleDialog
        ) {
            delay(4000)
            controlsVisible = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Video Surface with real-time subtitle position update and screen awake support
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                    keepScreenOn = isPlaying
                    subtitleView?.apply {
                        setStyle(subtitleAppearance.toCaptionStyleCompat())
                        setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleAppearance.fontSizeSp)
                        translationY = -computedOffsetPx
                        setBottomPaddingFraction(effectiveSubtitlePaddingFraction)
                        if (subtitleDelayMs != 0L) {
                            wasSubtitleDelayed = true
                            setCues(delayedCues)
                        }
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
            },
            update = { playerView ->
                if (playerView.player !== exoPlayer) {
                    playerView.player = exoPlayer
                }
                playerView.keepScreenOn = isPlaying
                playerView.subtitleView?.apply {
                    setStyle(subtitleAppearance.toCaptionStyleCompat())
                    setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleAppearance.fontSizeSp)
                    translationY = -computedOffsetPx
                    setBottomPaddingFraction(effectiveSubtitlePaddingFraction)
                    if (subtitleDelayMs != 0L) {
                        wasSubtitleDelayed = true
                        setCues(delayedCues)
                    } else if (wasSubtitleDelayed) {
                        wasSubtitleDelayed = false
                        setCues(liveCues)
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Tap backdrop to toggle player overlay controls without merging overlay semantics
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    controlsVisible = !controlsVisible
                }
        )

        // Loading Spinner
        if ((isBuffering || request.isEpisodeTransitioning) && playbackError == null) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(56.dp)
                        .let { mod ->
                            if (request.isEpisodeTransitioning) {
                                mod.testTag("player_episode_transition_indicator")
                            } else {
                                mod
                            }
                        }
                )
                if (request.isEpisodeTransitioning) {
                    Surface(
                        color = Color(0xC80C0D12),
                        border = androidx.compose.foundation.BorderStroke(0.8.dp, Color(0x2EFFFFFF)),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = "Loading episode...",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        // Episode Transition Error Banner
        val transitionErrorText = request.episodeTransitionError
        if (transitionErrorText != null && !request.isEpisodeTransitioning) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xE62A1014),
                border = androidx.compose.foundation.BorderStroke(0.8.dp, Color(0x66F05D75)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 72.dp, start = 20.dp, end = 20.dp)
                    .testTag("player_episode_transition_error")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Episode load error",
                        tint = Color(0xFFF05D75),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = transitionErrorText,
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val dismissTransitionError = request.onDismissEpisodeTransitionError
                    if (dismissTransitionError != null) {
                        TextButton(onClick = dismissTransitionError) {
                            Text("Dismiss", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Playback Error Banner
        if (playbackError != null) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xE0140A0E),
                border = androidx.compose.foundation.BorderStroke(0.9.dp, Color(0x55F05D75)),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Error",
                        tint = Color(0xFFF05D75),
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Unable to load stream",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = playbackError.orEmpty(),
                        color = Color(0xCCFFFFFF),
                        fontSize = 12.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = {
                            playbackError = null
                            isBuffering = true
                            exoPlayer.prepare()
                            exoPlayer.play()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Text("Retry Stream")
                    }
                }
            }
        }

        // Overlay Controls
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            0.0f to Color(0xC2000000),
                            0.30f to Color(0x4D000000),
                            0.70f to Color(0x4D000000),
                            1.0f to Color(0xD6000000)
                        )
                    )
                    .displayCutoutPadding()
            ) {
                // Top bar: Back, title, Subtitles, Quality, Orientation
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp, start = 8.dp, end = 12.dp)
                        .align(Alignment.TopStart),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { handleExit() },
                        modifier = Modifier.testTag("player_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                    val localDownloadedStream = remember(effectiveAnimeId, effectiveEpisodeNumber, currentAudioVariant?.id) {
                        downloadManager.getLocalPlaybackStream(
                            animeId = effectiveAnimeId,
                            episodeNumber = effectiveEpisodeNumber,
                            requestedAudioVariant = currentAudioVariant
                        )
                    }

                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (isPlayingLocalFile || localDownloadedStream != null) {
                                Spacer(Modifier.width(8.dp))
                                androidx.compose.material3.Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            val defaultDownloadedQuality = currentSession.availableQualities
                                                .firstOrNull { it.isDownloaded }?.label
                                            if (!isPlayingLocalFile && defaultDownloadedQuality != null) {
                                                val updated = recomputePlaybackSession(
                                                    requestedQuality = defaultDownloadedQuality,
                                                    requestedSubtitle = currentSubtitleLabel,
                                                    forceOfflineOnly = true
                                                )
                                                if (updated.activeVideoUrl.isBlank()) return@clickable
                                                val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                                                val subConfigs = updated.availableSubtitles.mapNotNull { sub ->
                                                    buildSubtitleConfig(
                                                        rawUrl = sub.resolvedUrl,
                                                        language = sub.language,
                                                        label = sub.label,
                                                        isSelected = sub.label == currentSubtitleLabel
                                                    )
                                                }
                                                pendingSubtitleSelection = if (currentSubtitleLabel.equals("Off", ignoreCase = true)) {
                                                    null
                                                } else {
                                                    currentSubtitleLabel to (
                                                        updated.availableSubtitles.firstOrNull { it.label == currentSubtitleLabel }?.language.orEmpty()
                                                    )
                                                }
                                                val localMediaItem = MediaItem.Builder()
                                                    .setUri(Uri.parse(updated.activeVideoUrl))
                                                    .setSubtitleConfigurations(subConfigs)
                                                    .build()
                                                exoPlayer.setMediaItem(localMediaItem, currentPos)
                                                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                    .buildUpon()
                                                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                                    .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                                                    .setMinVideoSize(0, 0)
                                                    .build()
                                                exoPlayer.prepare()
                                                exoPlayer.playWhenReady = isPlaying
                                                activeVideoUri = updated.activeVideoUrl
                                                isPlayingLocalFile = updated.isPlayingLocalVideo
                                                currentQualityLabel = updated.selectedQualityLabel
                                            }
                                        }
                                        .testTag("player_downloaded_pill")
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "Downloaded",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (subtitle.isNotBlank()) {
                                Text(
                                    text = subtitle,
                                    color = Color(0xBBFFFFFF),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (activeAvailableAudioVariants.size > 1 && currentAudioVariant != null) {
                                androidx.compose.material3.Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { showAudioDialog = true }
                                        .testTag("player_active_dub_badge")
                                ) {
                                    Text(
                                        text = currentAudioVariant!!.shortLabel.ifBlank { currentAudioVariant!!.label },
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            if (isSwitchingDub) {
                                Text(
                                    text = "Switching Audio...",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("player_switching_dub_indicator")
                                )
                            }
                        }
                        if (dubSwitchError != null) {
                            Text(
                                text = dubSwitchError!!,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clickable { dubSwitchError = null }
                                    .testTag("player_dub_switch_error")
                            )
                        }
                    }

                    // Audio / Dub Button (shown when one or more dub variants exist alongside Sub)
                    if (activeAvailableAudioVariants.size > 1) {
                        IconButton(
                            onClick = { showAudioDialog = true },
                            modifier = Modifier.testTag("player_audio_variant_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.RecordVoiceOver,
                                contentDescription = "Audio / Dub",
                                tint = if (currentAudioVariant != null && !currentAudioVariant!!.isSub) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    Color.White
                                }
                            )
                        }
                    }

                    // Subtitle Button
                    IconButton(
                        onClick = { showSubtitleDialog = true },
                        modifier = Modifier.testTag("player_subtitles_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Subtitles,
                            contentDescription = "Subtitles",
                            tint = if (currentSubtitleLabel != "Off") MaterialTheme.colorScheme.primary else Color.White
                        )
                    }

                    // Quality Button
                    IconButton(
                        onClick = { showQualityDialog = true },
                        modifier = Modifier.testTag("player_quality_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.HighQuality,
                            contentDescription = "Quality",
                            tint = if (currentQualityLabel != "Auto") MaterialTheme.colorScheme.primary else Color.White
                        )
                    }

                    // Visible Orientation Button
                    IconButton(
                        onClick = { toggleOrientation() },
                        modifier = Modifier.testTag("player_rotation_button")
                    ) {
                        Icon(
                            imageVector = if (isLandscape) Icons.Default.FullscreenExit else Icons.Default.ScreenRotation,
                            contentDescription = if (isLandscape) "Switch to Portrait" else "Switch to Landscape",
                            tint = Color.White
                        )
                    }
                }

                // Center Action Buttons: [Previous Episode], Seek -10s, Play/Pause, Seek +10s, [Next Episode]
                val showEpisodeNavButtons = request.hasEpisodeNavigation ||
                    request.previousEpisodeLabel != null ||
                    request.nextEpisodeLabel != null ||
                    request.onPreviousEpisode != null ||
                    request.onNextEpisode != null
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(
                        if (isLandscape) 24.dp else if (showEpisodeNavButtons) 12.dp else 24.dp
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showEpisodeNavButtons) {
                        val canGoPrevious = request.onPreviousEpisode != null &&
                            !request.previousEpisodeLabel.isNullOrBlank() &&
                            !request.isEpisodeTransitioning
                        IconButton(
                            onClick = {
                                showAutoNextCountdown = false
                                autoNextCancelledForEpisode = true
                                flushProgress()
                                latestOnPreviousEpisode?.invoke()
                            },
                            enabled = canGoPrevious,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("player_previous_episode_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = if (canGoPrevious) {
                                    "Previous Episode: ${request.previousEpisodeLabel}"
                                } else {
                                    "Previous Episode unavailable"
                                },
                                tint = if (canGoPrevious) Color.White else Color(0x55FFFFFF),
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            val newPos = (exoPlayer.currentPosition - 10000L).coerceAtLeast(0L)
                            exoPlayer.seekTo(newPos)
                            hasCompletedPlayback = false
                            autoNextCancelledForEpisode = false
                            showAutoNextCountdown = false
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Replay10,
                            contentDescription = "Rewind 10s",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.92f))
                            .border(
                                androidx.compose.foundation.BorderStroke(1.5.dp, Color(0x66FFFFFF)),
                                CircleShape
                            )
                            .clickable {
                                if (isPlaying) {
                                    exoPlayer.pause()
                                } else {
                                    exoPlayer.play()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            val maxDur = exoPlayer.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                            val targetPos = (exoPlayer.currentPosition + 10000L).coerceAtMost(maxDur)
                            if (maxDur < Long.MAX_VALUE && targetPos >= (maxDur - 1500L).coerceAtLeast(0L)) {
                                lastManualSeekNearEndAtMs = System.currentTimeMillis()
                            }
                            exoPlayer.seekTo(targetPos)
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Forward10,
                            contentDescription = "Forward 10s",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    if (showEpisodeNavButtons) {
                        val canGoNext = request.onNextEpisode != null &&
                            !request.nextEpisodeLabel.isNullOrBlank() &&
                            !request.isEpisodeTransitioning
                        IconButton(
                            onClick = {
                                showAutoNextCountdown = false
                                autoNextCancelledForEpisode = true
                                flushProgress()
                                latestOnNextEpisode?.invoke()
                            },
                            enabled = canGoNext,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("player_next_episode_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = if (canGoNext) {
                                    "Next Episode: ${request.nextEpisodeLabel}"
                                } else {
                                    "Next Episode unavailable"
                                },
                                tint = if (canGoNext) Color.White else Color(0x55FFFFFF),
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }

                // Bottom Timeline and Seekbar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 20.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatTime(currentPosition),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Current Quality badge
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xAA0C0D12),
                                border = androidx.compose.foundation.BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { showQualityDialog = true }
                            ) {
                                Text(
                                    text = currentQualityLabel,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                                )
                            }
                            // Current Subtitle badge
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xAA0C0D12),
                                border = androidx.compose.foundation.BorderStroke(0.75.dp, Color(0x33FFFFFF)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { showSubtitleDialog = true }
                            ) {
                                Text(
                                    text = "CC: $currentSubtitleLabel",
                                    color = Color(0xEEFFFFFF),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                                )
                            }
                            Text(
                                text = formatTime(duration),
                                color = Color(0xBBFFFFFF),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Slider(
                        value = sliderPosition,
                        onValueChange = {
                            isDraggingSlider = true
                            sliderPosition = it
                            if (showAutoNextCountdown) {
                                showAutoNextCountdown = false
                            }
                        },
                        onValueChangeFinished = {
                            isDraggingSlider = false
                            if (duration > 0) {
                                val targetMs = (sliderPosition * duration).toLong()
                                if (targetMs >= (duration - 1500L).coerceAtLeast(0L)) {
                                    lastManualSeekNearEndAtMs = System.currentTimeMillis()
                                }
                                exoPlayer.seekTo(targetMs)
                                if (targetMs < (duration - 2500L).coerceAtLeast(0L)) {
                                    hasCompletedPlayback = false
                                    autoNextCancelledForEpisode = false
                                    showAutoNextCountdown = false
                                }
                            }
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = Color(0x55FFFFFF)
                        ),
                        track = { sliderState ->
                            SliderDefaults.Track(
                                sliderState = sliderState,
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                    inactiveTrackColor = Color(0x55FFFFFF)
                                ),
                                modifier = Modifier.drawWithContent {
                                    drawContent()

                                    // MPV-inspired subtle buffered-progress indicator
                                    val bufferedFraction = PlaybackBufferConfig.calculateBufferedIndicator(
                                        currentPositionMs = currentPosition,
                                        bufferedPositionMs = bufferedPosition,
                                        durationMs = duration,
                                        isLive = exoPlayer.isCurrentMediaItemLive
                                    )

                                    if (bufferedFraction != null) {
                                        val playbackFraction = if (duration > 0L) {
                                            (currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                                        } else 0f

                                        val bufferedX = size.width * bufferedFraction
                                        val playbackX = size.width * playbackFraction

                                        // 1. Subtle, understated readahead tint inside the existing track
                                        if (bufferedX > playbackX) {
                                            drawRect(
                                                color = Color(0x18FFFFFF),
                                                topLeft = Offset(playbackX, 0f),
                                                size = Size(bufferedX - playbackX, size.height)
                                            )
                                        }

                                        // 2. MPV-style thin subtle vertical tick mark (│) at the buffer boundary
                                        drawLine(
                                            color = Color(0xAAFFFFFF),
                                            start = Offset(bufferedX, 0f),
                                            end = Offset(bufferedX, size.height),
                                            strokeWidth = 2.dp.toPx(),
                                            cap = StrokeCap.Round
                                        )
                                    }
                                }
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("player_progress_slider")
                    )
                }
            }
        }

        // Auto-Next Episode Countdown Card (10s isolated overlay)
        AutoNextCountdownOverlay(
            visible = showAutoNextCountdown && autoNextEnabled && !request.isEpisodeTransitioning,
            nextEpisodeLabel = request.nextEpisodeLabel,
            initialSeconds = 10,
            isTransitioning = request.isEpisodeTransitioning,
            onCancel = {
                showAutoNextCountdown = false
                autoNextCancelledForEpisode = true
            },
            onTriggerNext = {
                showAutoNextCountdown = false
                autoNextCancelledForEpisode = true
                flushProgress()
                latestOnNextEpisode?.invoke()
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(horizontal = 20.dp, vertical = 84.dp)
                .displayCutoutPadding()
        )

        // Subtitles Selection & Position Dialog
        if (showSubtitleDialog) {
            AlertDialog(
                onDismissRequest = { showSubtitleDialog = false },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Subtitles,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text("Subtitle Settings", fontWeight = FontWeight.Bold)
                    }
                },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // Advanced Subtitle Appearance, Positioning & Synchronization Controls
                        com.example.ui.components.subtitles.AdvancedSubtitleControlsSection(
                            settings = subtitleAppearance,
                            onSettingsChanged = { updated ->
                                subtitleAppearance = updated
                                subtitlePosition = updated.verticalPositionFraction
                                updated.saveToPreferences(prefs)
                            },
                            subtitleDelayMs = subtitleDelayMs,
                            onDelayChanged = { newDelay ->
                                subtitleDelayMs = newDelay
                                latestOnPreferencesChanged?.invoke(currentQualityLabel, currentSubtitleLabel, newDelay)
                            },
                            showPreview = true
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Section: AI Subtitle Translation
                        FilledTonalButton(
                            onClick = {
                                showSubtitleDialog = false
                                exoPlayer.pause()
                                showLanguageSelectDialog = true
                            },
                            enabled = activeSubtitleTracks.isNotEmpty() || availableSubtitles.isNotEmpty(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("btn_translate_subtitle")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Translate Subtitle (AI)", fontWeight = FontWeight.Bold)
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Section 2: Subtitle Tracks
                        Text(
                            text = "Tracks",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )

                        // Option: Off
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                        .buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                        .build()
                                    currentSubtitleLabel = "Off"
                                    latestOnPreferencesChanged?.invoke(currentQualityLabel, "Off", subtitleDelayMs)
                                    recomputePlaybackSession(
                                        requestedQuality = currentQualityLabel,
                                        requestedSubtitle = "Off"
                                    )
                                    showSubtitleDialog = false
                                }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Off",
                                color = if (currentSubtitleLabel == "Off") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (currentSubtitleLabel == "Off") FontWeight.Bold else FontWeight.Normal
                            )
                            if (currentSubtitleLabel == "Off") {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        // Available tracks, with AI-translated subtitles at the TOP and visually distinct
                        val sortedSubtitles = availableSubtitles.sortedByDescending { it.label.startsWith("✨") }
                        sortedSubtitles.forEach { track ->
                            val isAiTrack = track.label.startsWith("✨")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val updated = recomputePlaybackSession(
                                            requestedQuality = currentQualityLabel,
                                            requestedSubtitle = track.label
                                        )
                                        val matchedGroup = track.trackGroup ?: discoveredTextGroups[track.label]?.first
                                        val matchedIdx = discoveredTextGroups[track.label]?.second ?: track.trackIndex
                                        if (matchedGroup != null) {
                                            pendingSubtitleSelection = null
                                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                .buildUpon()
                                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                                .setOverrideForType(TrackSelectionOverride(matchedGroup, matchedIdx))
                                                .setPreferredTextLanguage(track.language)
                                                .build()
                                        } else {
                                            val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                                            pendingSubtitleSelection = track.label to track.language
                                            val subConfigs = updated.availableSubtitles.mapNotNull { sub ->
                                                buildSubtitleConfig(
                                                    rawUrl = sub.resolvedUrl,
                                                    language = sub.language,
                                                    label = sub.label,
                                                    isSelected = sub.label == track.label
                                                )
                                            }
                                            val rebuiltItem = MediaItem.Builder()
                                                .setUri(Uri.parse(activeVideoUri))
                                                .setSubtitleConfigurations(subConfigs)
                                                .build()
                                            exoPlayer.setMediaItem(rebuiltItem, currentPos)
                                            exoPlayer.prepare()
                                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                .buildUpon()
                                                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                                .setPreferredTextLanguage(track.language)
                                                .build()
                                            exoPlayer.playWhenReady = isPlaying
                                        }
                                        currentSubtitleLabel = track.label
                                        latestOnPreferencesChanged?.invoke(currentQualityLabel, track.label, subtitleDelayMs)
                                        showSubtitleDialog = false
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (isAiTrack) {
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            modifier = Modifier.padding(end = 6.dp)
                                        ) {
                                            Text(
                                                text = "AI",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = track.label,
                                        color = if (isAiTrack) MaterialTheme.colorScheme.primary else (if (currentSubtitleLabel == track.label) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface),
                                        fontWeight = if (isAiTrack || currentSubtitleLabel == track.label) FontWeight.Bold else FontWeight.Normal
                                    )
                                    if (track.isDownloaded) {
                                        Spacer(Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Default.DownloadDone,
                                            contentDescription = "Downloaded",
                                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                            modifier = Modifier
                                                .size(15.dp)
                                                .testTag("subtitle_downloaded_indicator_${track.label}")
                                        )
                                    }
                                }
                                if (currentSubtitleLabel == track.label) {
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
                    TextButton(onClick = { showSubtitleDialog = false }) {
                        Text("Done")
                    }
                }
            )
        }

        // Quality Selection Dialog
        if (showQualityDialog) {
            AlertDialog(
                onDismissRequest = { showQualityDialog = false },
                title = { Text("Quality", fontWeight = FontWeight.Bold) },
                text = {
                    val displayQualities = if (availableQualities.isNotEmpty()) {
                        availableQualities
                    } else {
                        listOf(
                            QualityTrackInfo("Auto", 0, currentQualityLabel == "Auto"),
                            QualityTrackInfo("1080p", 1080, currentQualityLabel == "1080p"),
                            QualityTrackInfo("720p", 720, currentQualityLabel == "720p"),
                            QualityTrackInfo("480p", 480, currentQualityLabel == "480p"),
                            QualityTrackInfo("360p", 360, currentQualityLabel == "360p")
                        )
                    }

                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        displayQualities.forEach { q ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val forceLocalOnly = q.isDownloaded || (isExplicitOfflineLaunch && q.onlineStreamUrl.isBlank())
                                        val updated = recomputePlaybackSession(
                                            requestedQuality = q.label,
                                            requestedSubtitle = currentSubtitleLabel,
                                            forceOfflineOnly = forceLocalOnly
                                        )
                                        currentQualityLabel = q.label
                                        val targetVideoUrl = if (q.isDownloaded && q.localFileUrl.isNotBlank()) {
                                            updated.activeVideoUrl.takeIf { it.startsWith("file:", ignoreCase = true) } ?: q.localFileUrl
                                        } else {
                                            updated.activeVideoUrl.ifBlank {
                                                if (isExplicitOfflineLaunch) {
                                                    ""
                                                } else {
                                                    q.onlineStreamUrl.ifBlank { currentSession.onlineStreamUrl.ifBlank { stream.url } }
                                                }
                                            }
                                        }
                                        if (targetVideoUrl.isBlank() && isExplicitOfflineLaunch) {
                                            playbackError = "Selected quality (${q.label}) is not downloaded for offline playback."
                                            isBuffering = false
                                            showQualityDialog = false
                                            return@clickable
                                        }
                                        val switchingSource = targetVideoUrl.isNotBlank() && targetVideoUrl != activeVideoUri
                                        if (switchingSource) {
                                            playbackError = null
                                            val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                                            val subConfigs = updated.availableSubtitles.mapNotNull { sub ->
                                                buildSubtitleConfig(
                                                    rawUrl = sub.resolvedUrl,
                                                    language = sub.language,
                                                    label = sub.label,
                                                    isSelected = sub.label == currentSubtitleLabel
                                                )
                                            }
                                            pendingSubtitleSelection = if (currentSubtitleLabel.equals("Off", ignoreCase = true)) {
                                                null
                                            } else {
                                                currentSubtitleLabel to (
                                                    updated.availableSubtitles.firstOrNull { it.label == currentSubtitleLabel }?.language.orEmpty()
                                                )
                                            }
                                            val newMediaItem = MediaItem.Builder()
                                                .setUri(Uri.parse(targetVideoUrl))
                                                .setSubtitleConfigurations(subConfigs)
                                                .build()
                                            exoPlayer.setMediaItem(newMediaItem, currentPos)
                                            exoPlayer.prepare()
                                            exoPlayer.playWhenReady = isPlaying
                                            activeVideoUri = targetVideoUrl
                                        }
                                        isPlayingLocalFile = updated.isPlayingLocalVideo || targetVideoUrl.startsWith("file:")

                                        if (isPlayingLocalFile || q.height == 0) {
                                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                .buildUpon()
                                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                                                .setMinVideoSize(0, 0)
                                                .build()
                                        } else {
                                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                .buildUpon()
                                                .setMaxVideoSize(Int.MAX_VALUE, q.height)
                                                .setMinVideoSize(0, q.height)
                                                .build()
                                        }
                                        latestOnPreferencesChanged?.invoke(q.label, currentSubtitleLabel, subtitleDelayMs)
                                        showQualityDialog = false
                                    }
                                    .padding(vertical = 12.dp, horizontal = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = q.label,
                                        color = if (currentQualityLabel == q.label) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        fontWeight = if (currentQualityLabel == q.label) FontWeight.Bold else FontWeight.Normal
                                    )
                                    if (q.isDownloaded) {
                                        Spacer(Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Default.DownloadDone,
                                            contentDescription = "Downloaded",
                                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                            modifier = Modifier
                                                .size(15.dp)
                                                .testTag("quality_downloaded_indicator_${q.label}")
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "Offline",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                        )
                                    }
                                }
                                if (currentQualityLabel == q.label) {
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
                    TextButton(onClick = { showQualityDialog = false }) {
                        Text("Close")
                    }
                }
            )
        }

        // Audio / Dub Variant Selection Dialog
        if (showAudioDialog && activeAvailableAudioVariants.size > 1) {
            AlertDialog(
                onDismissRequest = { showAudioDialog = false },
                title = { Text("Audio / Dub", fontWeight = FontWeight.Bold) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        activeAvailableAudioVariants.forEach { variant ->
                            val isSelected = currentAudioVariant?.id == variant.id ||
                                (currentAudioVariant == null && variant.isSub)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("player_audio_option_${variant.id}")
                                    .clickable {
                                        switchAudioVariantLive(variant)
                                    }
                                    .padding(vertical = 12.dp, horizontal = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = variant.label,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                    if (variant.id.lowercase() in offlineAudioVariantIds) {
                                        Spacer(Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Default.DownloadDone,
                                            contentDescription = "Downloaded",
                                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                            modifier = Modifier
                                                .size(15.dp)
                                                .testTag("audio_downloaded_indicator_${variant.id}")
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "Offline",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                        )
                                    }
                                }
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
                    TextButton(onClick = { showAudioDialog = false }) {
                        Text("Close")
                    }
                }
            )
        }

        if (showLanguageSelectDialog) {
            val validProviders = remember(showLanguageSelectDialog) {
                translationEngine.providerManager.getValidProviders()
            }
            SubtitleLanguageSelectDialog(
                validProviders = validProviders,
                initialSelectedProviderId = lastSelectedProviderId
                    ?: translationEngine.providerManager.repository.getLastSelectedProviderId(),
                onDismiss = { showLanguageSelectDialog = false },
                onTranslationStart = { targetLang, chosenProvider ->
                    startTranslation(targetLang, chosenProvider.id)
                }
            )
        }

        if (isTranslating || translationError != null || translationState == TranslationState.FAILED_WAITING_FOR_USER) {
            SubtitleTranslationProgressDialog(
                currentProgress = translationProgressCurrent,
                totalProgress = translationProgressTotal,
                providerName = translationProviderName,
                statusText = translationStatusText,
                errorMessage = translationError,
                errorInfo = translationErrorInfo,
                onRetry = {
                    val lang = lastTargetLanguage
                    val provId = lastSelectedProviderId
                    if (lang != null && provId != null) {
                        startTranslation(lang, provId)
                    }
                },
                onCancel = {
                    translationJob?.cancel()
                    translationState = TranslationState.IDLE
                    isTranslating = false
                    translationError = null
                    translationErrorInfo = null
                },
                onDismissError = {
                    translationState = TranslationState.IDLE
                    translationError = null
                    translationErrorInfo = null
                }
            )
        }
    }
}

private fun formatTime(millis: Long): String {
    if (millis <= 0) return "00:00"
    val totalSeconds = millis / 1000
    val minutes = totalSeconds / 60
    val remainingSeconds = totalSeconds % 60
    val hours = minutes / 60
    val remainingMinutes = minutes % 60

    return if (hours > 0) {
        String.format("%02d:%02d:%02d", hours, remainingMinutes, remainingSeconds)
    } else {
        String.format("%02d:%02d", remainingMinutes, remainingSeconds)
    }
}

@Composable
private fun AutoNextCountdownOverlay(
    visible: Boolean,
    nextEpisodeLabel: String?,
    initialSeconds: Int = 10,
    isTransitioning: Boolean = false,
    onCancel: () -> Unit,
    onTriggerNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible || nextEpisodeLabel.isNullOrBlank()) return

    var secondsLeft by rememberSaveable(nextEpisodeLabel) { mutableIntStateOf(initialSeconds) }
    val currentOnTriggerNext by rememberUpdatedState(onTriggerNext)

    LaunchedEffect(visible, nextEpisodeLabel) {
        if (visible && !isTransitioning) {
            while (secondsLeft > 0) {
                delay(1000L)
                if (secondsLeft > 0) {
                    secondsLeft -= 1
                }
            }
            if (secondsLeft <= 0) {
                currentOnTriggerNext()
            }
        }
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(0.9.dp, Color(0x33FFFFFF)),
        colors = CardDefaults.cardColors(containerColor = Color(0xE0141620)),
        modifier = modifier.testTag("auto_next_countdown_card")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Up Next: $nextEpisodeLabel",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Playing in ${secondsLeft}s",
                color = Color(0xBBFFFFFF),
                fontSize = 12.sp,
                modifier = Modifier.testTag("auto_next_countdown_timer")
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("auto_next_cancel_button")
                ) {
                    Text("Cancel", color = Color.White)
                }
                Button(
                    onClick = currentOnTriggerNext,
                    enabled = !isTransitioning,
                    modifier = Modifier.testTag("auto_next_play_now_button")
                ) {
                    Text("Play Now")
                }
            }
        }
    }
}

/**
 * Resolves the appropriate Media3 subtitle MIME type from a file or HTTP URL path,
 * safely ignoring query strings and fragments.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun resolveSubtitleMimeType(url: String): String {
    return SubtitleLoadSupport.resolveSubtitleMimeTypeFromUrl(url)
}

