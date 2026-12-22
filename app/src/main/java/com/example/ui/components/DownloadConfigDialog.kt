package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.models.AudioVariantOption
import com.example.data.models.EpisodeItem
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import com.example.data.repository.AnimeRepository
import com.example.download.DownloadManager
import com.example.download.model.DownloadSelectionValidation
import com.example.download.model.DownloadSubtitleOption
import com.example.download.model.QualityOption
import com.example.download.storage.DownloadStorage
import com.example.translation.TranslationEngine
import com.example.translation.TranslationPipelineException
import com.example.translation.model.TargetLanguage
import com.example.translation.model.TranslationErrorInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Compact Material 3 Download Configuration Popup.
 *
 * Flow:
 * Episode card -> Download popup -> Resolve real provider stream & inspect qualities via ani-cli ->
 * Select quality -> Select subtitle (None, source subtitles, or cached AI translations) ->
 * Optional Translate Subtitle (reusing TranslationEngine & TranslatedSubtitleCache) ->
 * Press Download -> Enqueue & start download.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadConfigDialog(
    animeId: String,
    animeTitle: String,
    episode: EpisodeItem,
    animeAliases: List<String>,
    repository: AnimeRepository,
    onDismiss: () -> Unit,
    onConfirmDownload: (
        resolvedStream: PlaybackStream,
        selectedQuality: QualityOption,
        selectedSubtitle: DownloadSubtitleOption
    ) -> Unit = { _, _, _ -> },
    onConfirmDownloadWithQualities: ((
        resolvedStream: PlaybackStream,
        selectedQuality: QualityOption,
        selectedSubtitle: DownloadSubtitleOption,
        availableQualities: List<QualityOption>
    ) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val translationEngine = remember { TranslationEngine(context) }
    val downloadManager = remember { DownloadManager.getInstance(context) }
    val allDownloads by downloadManager.downloadsFlow.collectAsState()
    val allEpisodeMetadata by downloadManager.repository.episodeMetadataFlow.collectAsState()

    var inventoryVersion by remember { mutableIntStateOf(0) }
    val episodeInventory = remember(animeId, animeTitle, episode.number, allDownloads, allEpisodeMetadata, inventoryVersion) {
        downloadManager.getEpisodeLocalInventory(animeId, episode.number, animeTitle)
    }

    var isLoadingStream by remember { mutableStateOf(true) }
    var isSwitchingAudioVariant by remember { mutableStateOf(false) }
    var resolveError by remember { mutableStateOf<String?>(null) }
    var resolvedStream by remember { mutableStateOf<PlaybackStream?>(null) }
    var availableAudioVariants by remember {
        mutableStateOf(repository.getCachedAudioVariants(animeId))
    }
    var selectedDownloadAudioVariant by remember {
        mutableStateOf<AudioVariantOption?>(null)
    }
    var audioResolveGeneration by remember { mutableIntStateOf(0) }
    var audioSwitchJob by remember { mutableStateOf<Job?>(null) }

    var availableQualities by remember { mutableStateOf<List<QualityOption>>(emptyList()) }
    var selectedQuality by remember { mutableStateOf<QualityOption?>(null) }

    var subtitleOptions by remember { mutableStateOf<List<DownloadSubtitleOption>>(emptyList()) }
    var selectedSubtitle by remember { mutableStateOf<DownloadSubtitleOption?>(null) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var validationMessage by remember { mutableStateOf<String?>(null) }
    var showDeleteEpisodeDialog by remember { mutableStateOf(false) }

    // AI Subtitle Translation state (reuses TranslationEngine & SubtitleTranslationDialogs)
    var showLanguageSelectDialog by remember { mutableStateOf(false) }
    var isTranslating by remember { mutableStateOf(false) }
    var translationCurrentProgress by remember { mutableIntStateOf(0) }
    var translationTotalProgress by remember { mutableIntStateOf(0) }
    var translationProviderName by remember { mutableStateOf("") }
    var translationStatusText by remember { mutableStateOf("") }
    var translationError by remember { mutableStateOf<String?>(null) }
    var translationErrorInfo by remember { mutableStateOf<TranslationErrorInfo?>(null) }
    var lastTargetLanguage by remember { mutableStateOf<TargetLanguage?>(null) }
    var lastSelectedProviderId by remember { mutableStateOf<String?>(null) }
    var translationJob by remember { mutableStateOf<Job?>(null) }

    // Helper to build the combined subtitle options list: None + Source tracks + Cached AI tracks + Local inventory tracks
    fun buildSubtitleOptions(stream: PlaybackStream?): List<DownloadSubtitleOption> {
        val options = mutableListOf<DownloadSubtitleOption>()
        options.add(
            DownloadSubtitleOption(
                language = "none",
                label = "None (No subtitle)",
                url = "",
                isNone = true,
                isAiTranslated = false
            )
        )

        val sourceSubs = stream?.subtitles.orEmpty()
        for (sub in sourceSubs) {
            if (sub.url.isNotBlank()) {
                val isCachedAi = sub.url.startsWith("file://") || sub.label.contains("AI", ignoreCase = true)
                options.add(
                    DownloadSubtitleOption(
                        language = sub.language,
                        label = sub.label,
                        url = sub.url,
                        isNone = false,
                        isAiTranslated = isCachedAi
                    )
                )
            }
        }

        val cachedAiTracks = translationEngine.cache.getCachedTracksForEpisode(
            animeId = animeId,
            episodeNumber = episode.number
        )
        for (aiTrack in cachedAiTracks) {
            if (options.none { it.url == aiTrack.url || it.label.equals(aiTrack.label, ignoreCase = true) }) {
                options.add(
                    DownloadSubtitleOption(
                        language = aiTrack.language,
                        label = aiTrack.label,
                        url = aiTrack.url,
                        isNone = false,
                        isAiTranslated = true
                    )
                )
            }
        }

        val currentInventory = downloadManager.getEpisodeLocalInventory(animeId, episode.number, animeTitle)
        for ((_, localSubFile) in currentInventory.localSubtitleFilesByLabel) {
            if (downloadManager.isValidLocalFile(localSubFile)) {
                val stem = localSubFile.nameWithoutExtension.trim()
                val inferredLang = DownloadStorage.inferLanguageCodeFromSubtitleName(stem)
                val isAi = stem.contains("(AI)", ignoreCase = true) || stem.startsWith("✨")
                val alreadyPresent = options.any { opt ->
                    !opt.isNone && (
                        opt.label.replace("✨", "").trim().equals(stem.replace("✨", "").trim(), ignoreCase = true) ||
                            (!isAi && !opt.isAiTranslated && opt.language.equals(inferredLang, ignoreCase = true))
                        )
                }
                if (stem.isNotBlank() && !alreadyPresent) {
                    options.add(
                        DownloadSubtitleOption(
                            language = inferredLang,
                            label = stem,
                            url = localSubFile.toURI().toString(),
                            isNone = false,
                            isAiTranslated = isAi
                        )
                    )
                }
            }
        }

        return options
    }

    // Resolve stream and inspect actual qualities from provider / ani-cli
    LaunchedEffect(episode.id, refreshTrigger) {
        if (resolvedStream == null) {
            isLoadingStream = true
            resolveError = null
            val requestGen = ++audioResolveGeneration
            try {
                val requestedVariantId = selectedDownloadAudioVariant?.id
                    ?: repository.getSelectedAudioVariantId(animeId)
                val stream = repository.resolveStream(
                    episode = episode.copy(animeId = animeId),
                    animeTitle = animeTitle,
                    animeAliases = animeAliases,
                    requestedAudioVariantId = requestedVariantId,
                    persistSelection = false
                )
                if (requestGen != audioResolveGeneration) return@LaunchedEffect
                if (stream == null || stream.url.isBlank()) {
                    resolveError = "Could not resolve media stream from ${episode.source.displayName}."
                } else {
                    val discoveredVariants = stream.availableAudioVariants.ifEmpty {
                        repository.getCachedAudioVariants(animeId)
                    }
                    availableAudioVariants = discoveredVariants
                    val activeVariant = stream.selectedAudioVariant
                        ?: discoveredVariants.firstOrNull { it.id == requestedVariantId }
                        ?: discoveredVariants.firstOrNull()
                    selectedDownloadAudioVariant = activeVariant
                    val effectiveStream = if (activeVariant != null) {
                        stream.copy(selectedAudioVariant = activeVariant)
                    } else {
                        stream
                    }
                    resolvedStream = effectiveStream

                    val inspectedQualities = repository.inspectStreamQualities(effectiveStream)
                        .filter { !it.isNone && !QualityOption.isNoneQuality(it.label) }
                    val qualitiesWithNone = listOf(QualityOption.NONE) + inspectedQualities
                    availableQualities = qualitiesWithNone

                    val currentInv = downloadManager.getEpisodeLocalInventory(animeId, episode.number, animeTitle)
                    selectedQuality = inspectedQualities.firstOrNull { !currentInv.isQualityDownloaded(it, activeVariant) }
                        ?: inspectedQualities.firstOrNull()
                        ?: QualityOption.NONE

                    val subOpts = buildSubtitleOptions(effectiveStream)
                    subtitleOptions = subOpts
                    // Default selection: first available real subtitle if present, else None
                    selectedSubtitle = subOpts.firstOrNull { !it.isNone && !currentInv.isSubtitleDownloaded(it) }
                        ?: subOpts.firstOrNull { !it.isNone }
                        ?: subOpts.first()
                }
            } catch (e: Exception) {
                if (requestGen == audioResolveGeneration) {
                    resolveError = e.message ?: "Failed to inspect stream options."
                }
            } finally {
                if (requestGen == audioResolveGeneration) {
                    isLoadingStream = false
                }
            }
        } else {
            val subOpts = buildSubtitleOptions(resolvedStream)
            subtitleOptions = subOpts
            if (selectedSubtitle == null || subOpts.none { it.url == selectedSubtitle?.url && it.isNone == selectedSubtitle?.isNone }) {
                selectedSubtitle = subOpts.firstOrNull { !it.isNone } ?: subOpts.first()
            }
        }
    }

    fun selectDownloadAudioVariant(variant: AudioVariantOption) {
        if (selectedDownloadAudioVariant?.id == variant.id && !isSwitchingAudioVariant && resolvedStream != null) {
            return
        }
        val previousVariant = selectedDownloadAudioVariant
        val previousQualityLabel = selectedQuality?.label
        val previousQualityIsNone = selectedQuality?.isNone == true
        val previousSub = selectedSubtitle
        selectedDownloadAudioVariant = variant
        validationMessage = null

        audioSwitchJob?.cancel()
        val requestGen = ++audioResolveGeneration
        isSwitchingAudioVariant = true
        audioSwitchJob = scope.launch {
            try {
                val stream = repository.resolveStream(
                    episode = episode.copy(animeId = animeId),
                    animeTitle = animeTitle,
                    animeAliases = animeAliases,
                    requestedAudioVariantId = variant.id,
                    persistSelection = false,
                    allowFallback = false
                )
                if (requestGen != audioResolveGeneration) return@launch
                val resolvedAudio = stream?.selectedAudioVariant
                if (stream == null || stream.url.isBlank()) {
                    selectedDownloadAudioVariant = previousVariant
                    validationMessage = "${variant.label} is unavailable for this episode."
                    return@launch
                }
                val matchesVariant = if (variant.isSub) {
                    resolvedAudio == null || resolvedAudio.isSub
                } else {
                    resolvedAudio != null && !resolvedAudio.isSub &&
                        (resolvedAudio.id.equals(variant.id, ignoreCase = true) ||
                            resolvedAudio.serverMode.equals(variant.serverMode, ignoreCase = true))
                }
                if (!matchesVariant) {
                    selectedDownloadAudioVariant = previousVariant
                    validationMessage = "${variant.label} is unavailable for this episode."
                    return@launch
                }

                val activeVariant = stream.selectedAudioVariant ?: variant
                selectedDownloadAudioVariant = activeVariant
                val effectiveStream = stream.copy(selectedAudioVariant = activeVariant)
                resolvedStream = effectiveStream
                if (stream.availableAudioVariants.isNotEmpty()) {
                    availableAudioVariants = stream.availableAudioVariants
                }

                val inspectedQualities = repository.inspectStreamQualities(effectiveStream)
                    .filter { !it.isNone && !QualityOption.isNoneQuality(it.label) }
                val qualitiesWithNone = listOf(QualityOption.NONE) + inspectedQualities
                availableQualities = qualitiesWithNone

                val currentInv = downloadManager.getEpisodeLocalInventory(animeId, episode.number, animeTitle)
                selectedQuality = when {
                    previousQualityIsNone -> QualityOption.NONE
                    !previousQualityLabel.isNullOrBlank() -> {
                        inspectedQualities.firstOrNull { it.label.equals(previousQualityLabel, ignoreCase = true) }
                            ?: inspectedQualities.firstOrNull { !currentInv.isQualityDownloaded(it, activeVariant) }
                            ?: inspectedQualities.firstOrNull()
                            ?: QualityOption.NONE
                    }
                    else -> {
                        inspectedQualities.firstOrNull { !currentInv.isQualityDownloaded(it, activeVariant) }
                            ?: inspectedQualities.firstOrNull()
                            ?: QualityOption.NONE
                    }
                }

                val subOpts = buildSubtitleOptions(effectiveStream)
                subtitleOptions = subOpts
                selectedSubtitle = if (previousSub != null) {
                    subOpts.firstOrNull {
                        it.isNone == previousSub.isNone &&
                            (it.label.equals(previousSub.label, ignoreCase = true) ||
                                it.language.equals(previousSub.language, ignoreCase = true))
                    } ?: subOpts.firstOrNull { !it.isNone } ?: subOpts.first()
                } else {
                    subOpts.firstOrNull { !it.isNone } ?: subOpts.first()
                }
            } catch (e: Exception) {
                if (requestGen == audioResolveGeneration) {
                    selectedDownloadAudioVariant = previousVariant
                    validationMessage = e.message ?: "Failed to resolve ${variant.label} stream."
                }
            } finally {
                if (requestGen == audioResolveGeneration) {
                    isSwitchingAudioVariant = false
                }
            }
        }
    }

    // Determine source subtitle track for AI translation
    val sourceSubtitles: List<SubtitleTrack> = remember(resolvedStream) {
        resolvedStream?.subtitles?.filter { !it.url.startsWith("file://") }.orEmpty()
    }

    val activeSourceSubtitleForTranslation: SubtitleTrack? = remember(selectedSubtitle, sourceSubtitles) {
        val current = selectedSubtitle
        if (current != null && !current.isNone && !current.isAiTranslated) {
            sourceSubtitles.firstOrNull { it.url == current.url } ?: sourceSubtitles.firstOrNull()
        } else {
            sourceSubtitles.firstOrNull { it.language.startsWith("en", ignoreCase = true) }
                ?: sourceSubtitles.firstOrNull()
        }
    }

    fun startTranslation(targetLang: TargetLanguage, providerId: String) {
        if (isTranslating && translationJob?.isActive == true) return
        val sourceTrack = activeSourceSubtitleForTranslation ?: return
        lastTargetLanguage = targetLang
        lastSelectedProviderId = providerId
        translationError = null
        translationErrorInfo = null

        // Check existing cache first
        val existingCached = translationEngine.cache.getCachedTrack(
            animeId = animeId,
            episodeNumber = episode.number,
            targetLanguage = targetLang.code
        )
        if (existingCached != null) {
            val updatedList = buildSubtitleOptions(resolvedStream)
            subtitleOptions = updatedList
            selectedSubtitle = updatedList.firstOrNull { it.url == existingCached.url }
            return
        }

        isTranslating = true
        translationCurrentProgress = 0
        translationTotalProgress = 0
        translationProviderName = translationEngine.providerManager.repository.getProviderConfig(providerId)?.displayName.orEmpty()
        translationStatusText = "Fetching source subtitle..."

        translationJob = scope.launch {
            try {
                val result = translationEngine.translateSubtitleTrack(
                    animeId = animeId,
                    episodeNumber = episode.number,
                    sourceTrack = sourceTrack,
                    targetLanguageCode = targetLang.code,
                    targetLanguageDisplayName = targetLang.displayName,
                    providerId = providerId,
                    headers = resolvedStream?.headers.orEmpty(),
                    onProgress = { cur, tot, prov, status ->
                        translationCurrentProgress = cur
                        translationTotalProgress = tot
                        translationProviderName = prov
                        translationStatusText = status
                    }
                )
                result.onSuccess { translatedTrack ->
                    isTranslating = false
                    val updatedList = buildSubtitleOptions(resolvedStream)
                    subtitleOptions = updatedList
                    selectedSubtitle = updatedList.firstOrNull { it.url == translatedTrack.url }
                }.onFailure { err ->
                    if (err is TranslationPipelineException) {
                        translationErrorInfo = err.info
                        translationError = err.info.userSummary
                    } else {
                        translationError = err.message ?: "Subtitle translation failed."
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                isTranslating = false
                throw e
            } catch (t: Throwable) {
                translationError = t.message ?: "Subtitle translation failed."
            }
        }
    }

    Dialog(
        onDismissRequest = {
            if (!isTranslating) onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .testTag("download_config_dialog"),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Download Episode",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "$animeTitle • Ep ${episode.number}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("download_dialog_close")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close download popup"
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Episode info card
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = episode.title.ifBlank { "Episode ${episode.number}" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sourceSubtitle = when (episode.source) {
                                com.example.data.models.AnimeSource.MIRURO -> "Source: Miruro (ani-cli v5.2)"
                                com.example.data.models.AnimeSource.HIANIME,
                                com.example.data.models.AnimeSource.ANI_CLI -> "Source: HiAnime (legacy v5.1)"
                                com.example.data.models.AnimeSource.ANIMEKO -> "Source: Animeko"
                            }
                            Text(
                                text = sourceSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (episodeInventory.hasAnyLocalVideo || episodeInventory.hasAnyLocalSubtitle) {
                            IconButton(
                                onClick = { showDeleteEpisodeDialog = true },
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("dialog_delete_episode_downloads_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete Episode Downloads",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                when {
                    isLoadingStream -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(36.dp),
                                strokeWidth = 3.dp
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Inspecting available qualities & subtitles...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    resolveError != null -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = resolveError ?: "Unable to resolve episode stream",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                OutlinedButton(
                                    onClick = {
                                        resolvedStream = null
                                        refreshTrigger++
                                    },
                                    modifier = Modifier.testTag("download_retry_resolve_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Retry")
                                }
                            }
                        }
                    }

                    else -> {
                        // 0. Audio / Dub Selector (when multiple audio variants are available)
                        if (availableAudioVariants.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.RecordVoiceOver,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Audio / Dub",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                if (isSwitchingAudioVariant) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Resolving Dub...",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))

                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("download_audio_variant_selector"),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                availableAudioVariants.forEach { variant ->
                                    val isSelected = selectedDownloadAudioVariant?.id == variant.id ||
                                        (selectedDownloadAudioVariant == null && variant.isSub)
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = { selectDownloadAudioVariant(variant) },
                                        label = {
                                            Text(
                                                text = variant.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        ),
                                        modifier = Modifier.testTag("download_audio_chip_${variant.id}")
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(14.dp))
                        }

                        // 1. Quality Selector
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.HighQuality,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Video Quality",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            availableQualities.forEach { qualityOpt ->
                                val isSelected = selectedQuality == qualityOpt
                                val isQualityDownloaded = !qualityOpt.isNone &&
                                    episodeInventory.isQualityDownloaded(qualityOpt, selectedDownloadAudioVariant)
                                FilterChip(
                                    selected = isSelected,
                                    onClick = {
                                        selectedQuality = qualityOpt
                                        validationMessage = null
                                    },
                                    label = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = qualityOpt.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                            )
                                            if (isQualityDownloaded) {
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Icon(
                                                    imageVector = Icons.Default.CheckCircle,
                                                    contentDescription = "${qualityOpt.label} Downloaded",
                                                    tint = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier
                                                        .size(14.dp)
                                                        .testTag("quality_downloaded_${qualityOpt.label}")
                                                )
                                            }
                                        }
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    ),
                                    modifier = Modifier.testTag("quality_chip_${qualityOpt.label}")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Spacer(modifier = Modifier.height(14.dp))

                        // 2. Subtitle Selector + Translate Subtitle action
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Subtitles,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Subtitle Track",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            if (activeSourceSubtitleForTranslation != null) {
                                TextButton(
                                    onClick = {
                                        translationError = null
                                        translationErrorInfo = null
                                        showLanguageSelectDialog = true
                                    },
                                    modifier = Modifier.testTag("download_translate_subtitle_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Translate,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.tertiary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Translate Subtitle",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            }
                        }

                        if (activeSourceSubtitleForTranslation == null) {
                            Text(
                                text = "No source subtitle track is available from this provider to translate.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
                            )
                        }

                        if (translationError != null && !isTranslating) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = translationError.orEmpty(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 200.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            subtitleOptions.forEach { subOpt ->
                                val isSelected = selectedSubtitle == subOpt
                                val isSubDownloaded = !subOpt.isNone && episodeInventory.isSubtitleDownloaded(subOpt)
                                val borderColor = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                }
                                val bgColor = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(bgColor)
                                        .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                                        .clickable {
                                            selectedSubtitle = subOpt
                                            validationMessage = null
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                        .testTag("subtitle_option_${subOpt.language}_${subOpt.isNone}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                subOpt.isNone -> Icons.Default.SubtitlesOff
                                                subOpt.isAiTranslated -> Icons.Default.AutoAwesome
                                                else -> Icons.Default.Subtitles
                                            },
                                            contentDescription = null,
                                            tint = when {
                                                subOpt.isAiTranslated -> MaterialTheme.colorScheme.tertiary
                                                isSelected -> MaterialTheme.colorScheme.primary
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = subOpt.label,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                if (isSubDownloaded) {
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = MaterialTheme.colorScheme.primaryContainer,
                                                        modifier = Modifier.testTag("subtitle_downloaded_${subOpt.language}")
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Default.CheckCircle,
                                                                contentDescription = "${subOpt.label} Downloaded",
                                                                tint = MaterialTheme.colorScheme.primary,
                                                                modifier = Modifier.size(11.dp)
                                                            )
                                                            Spacer(modifier = Modifier.width(3.dp))
                                                            Text(
                                                                text = "Downloaded",
                                                                fontSize = 10.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = MaterialTheme.colorScheme.primary
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            val subtitleDesc = when {
                                                subOpt.isNone -> "Do not download or attach any subtitle"
                                                subOpt.isAiTranslated -> "Cached AI translation (${subOpt.language})"
                                                else -> "Provider subtitle (${subOpt.language})"
                                            }
                                            Text(
                                                text = subtitleDesc,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        if (validationMessage != null) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.8f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("download_validation_message")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = validationMessage.orEmpty(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        // 3. Action buttons (Cancel & Confirm Download)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("download_cancel_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Cancel")
                            }

                            Button(
                                onClick = {
                                    val baseStream = resolvedStream ?: return@Button
                                    val stream = if (selectedDownloadAudioVariant != null) {
                                        baseStream.copy(selectedAudioVariant = selectedDownloadAudioVariant)
                                    } else {
                                        baseStream
                                    }
                                    val qOpt = selectedQuality ?: availableQualities.firstOrNull { !it.isNone }
                                        ?: QualityOption(label = stream.quality.ifBlank { "Auto" }, height = 0, streamUrl = stream.url)
                                    val sOpt = selectedSubtitle ?: DownloadSubtitleOption(
                                        language = "none",
                                        label = "None (No subtitle)",
                                        url = "",
                                        isNone = true
                                    )
                                    val validation = downloadManager.validateDownloadSelection(
                                        animeId = animeId,
                                        animeTitle = animeTitle,
                                        episodeNumber = episode.number,
                                        qualityOption = qOpt,
                                        subtitleOption = sOpt,
                                        audioVariant = stream.selectedAudioVariant
                                    )
                                    when (validation) {
                                        is DownloadSelectionValidation.BothNone -> {
                                            validationMessage = validation.message
                                        }
                                        is DownloadSelectionValidation.AlreadyDownloaded -> {
                                            validationMessage = validation.message
                                        }
                                        is DownloadSelectionValidation.Valid -> {
                                            validationMessage = null
                                            val realQualities = availableQualities.filter { !it.isNone && !QualityOption.isNoneQuality(it.label) }
                                            if (onConfirmDownloadWithQualities != null) {
                                                onConfirmDownloadWithQualities(stream, qOpt, sOpt, realQualities)
                                            } else {
                                                onConfirmDownload(stream, qOpt, sOpt)
                                            }
                                        }
                                    }
                                },
                                enabled = !isSwitchingAudioVariant,
                                modifier = Modifier
                                    .weight(1.3f)
                                    .height(48.dp)
                                    .testTag("confirm_download_button"),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Download",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Reuse existing SubtitleLanguageSelectDialog for choosing target language + explicit provider
    if (showLanguageSelectDialog && activeSourceSubtitleForTranslation != null) {
        val validProviders = remember(showLanguageSelectDialog) {
            translationEngine.providerManager.getValidProviders()
        }
        SubtitleLanguageSelectDialog(
            validProviders = validProviders,
            initialSelectedProviderId = lastSelectedProviderId
                ?: translationEngine.providerManager.repository.getLastSelectedProviderId(),
            onDismiss = { showLanguageSelectDialog = false },
            onTranslationStart = { targetLang, chosenProvider ->
                showLanguageSelectDialog = false
                startTranslation(targetLang, chosenProvider.id)
            }
        )
    }

    // Reuse existing SubtitleTranslationProgressDialog while translating or displaying error details
    if (isTranslating) {
        SubtitleTranslationProgressDialog(
            currentProgress = translationCurrentProgress,
            totalProgress = translationTotalProgress,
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
                isTranslating = false
                translationError = "Translation cancelled."
            },
            onDismissError = {
                isTranslating = false
            }
        )
    }

    if (showDeleteEpisodeDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteEpisodeDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text("Delete Episode Downloads?")
            },
            text = {
                Text("Are you sure you want to delete all downloaded videos and subtitles for $animeTitle • Episode ${episode.number}?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteEpisodeDialog = false
                        scope.launch {
                            downloadManager.deleteEpisodeDownloads(
                                animeId = animeId,
                                animeTitle = animeTitle,
                                episodeNumber = episode.number
                            )
                            inventoryVersion++
                            validationMessage = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("dialog_confirm_delete_episode_button")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteEpisodeDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
