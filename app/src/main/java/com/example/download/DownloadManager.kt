package com.example.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.data.anicli.AniCliService
import com.example.data.models.EpisodeItem
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import com.example.data.repository.AnimeRepository
import com.example.download.database.DownloadRepository
import com.example.download.model.DownloadRecord
import com.example.download.model.DownloadSelectionValidation
import com.example.download.model.DownloadState
import com.example.download.model.DownloadSubtitleOption
import com.example.download.model.EpisodeLocalInventory
import com.example.download.model.MediaSourceType
import com.example.download.model.PlaybackSessionResolution
import com.example.download.model.QualityOption
import com.example.download.model.ResolvedQualityOption
import com.example.download.model.ResolvedSubtitleOption
import com.example.download.service.DownloadForegroundService
import com.example.download.service.DownloadNotificationManager
import com.example.download.storage.DownloadStorage
import com.example.network.AniCoreNetworkManager
import com.example.network.TrafficPurpose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates episode downloads in AniCore by delegating quality inspection (`select_quality`)
 * and stream/subtitle downloading (`download`) to [AniCliService] — the project's native
 * Kotlin port of `pystardust/ani-cli` (v4.8.0-anicli).
 */
class DownloadManager(private val context: Context) {

    companion object {
        private const val TAG = "AniCoreDownloader"

        @Volatile
        private var INSTANCE: DownloadManager? = null

        fun getInstance(context: Context): DownloadManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DownloadManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private data class ActiveSubtitleJob(
        val job: Job,
        val animeId: String,
        val animeTitle: String,
        val episodeNumber: String,
        val notificationId: String
    )

    val repository = DownloadRepository.getInstance(context)
    val notificationManager = DownloadNotificationManager(context)
    private val networkManager = AniCoreNetworkManager.getInstance(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Map of active video download jobs keyed by downloadId
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val downloadStateLock = Any()

    // Map of active subtitle-only download jobs keyed by subtitle task ID
    private val activeSubtitleJobs = ConcurrentHashMap<String, ActiveSubtitleJob>()
    private val _activeSubtitleTaskCountFlow = MutableStateFlow(0)
    val activeSubtitleTaskCountFlow: StateFlow<Int> = _activeSubtitleTaskCountFlow.asStateFlow()

    // Set of episode lock keys currently undergoing synchronized episode deletion
    private val deletingEpisodes = ConcurrentHashMap.newKeySet<String>()
    private val _deletingEpisodesFlow = MutableStateFlow<Set<String>>(emptySet())
    val deletingEpisodesFlow: StateFlow<Set<String>> = _deletingEpisodesFlow.asStateFlow()

    val downloadsFlow: StateFlow<List<DownloadRecord>> = repository.downloadsFlow

    private fun getAniCliService(): AniCliService {
        return AniCliService(clientProvider = { networkManager.getOkHttpClient(TrafficPurpose.STREAM) })
    }

    init {
        scope.launch {
            processQueue()
        }
    }

    private fun episodeLockKey(animeId: String, episodeNumber: String): String {
        return "${animeId.trim()}_${DownloadStorage.formatEpisodeFolder(episodeNumber).uppercase()}"
    }

    private fun episodeTitleLockKey(animeTitle: String, episodeNumber: String): String {
        return "title_${DownloadStorage.sanitizeFileName(animeTitle).lowercase()}_${DownloadStorage.formatEpisodeFolder(episodeNumber).uppercase()}"
    }

    fun isEpisodeDeleting(animeId: String, episodeNumber: String, animeTitle: String = ""): Boolean {
        if (deletingEpisodes.contains(episodeLockKey(animeId, episodeNumber))) return true
        if (animeTitle.isNotBlank() && deletingEpisodes.contains(episodeTitleLockKey(animeTitle, episodeNumber))) return true
        return false
    }

    fun hasActiveOrQueuedDownloads(): Boolean {
        if (activeJobs.isNotEmpty() || activeSubtitleJobs.isNotEmpty()) return true
        return repository.recordsFlow.value.any {
            it.status == DownloadState.DOWNLOADING || it.status == DownloadState.QUEUED
        }
    }

    private fun activeVideoTaskCount(): Int {
        return repository.recordsFlow.value.count {
            it.status == DownloadState.DOWNLOADING || it.status == DownloadState.QUEUED
        }
    }

    fun ensureQueueProcessing() {
        triggerQueueProcessing()
    }

    /**
     * Reactive flow of the download record for a specific episode.
     */
    fun getEpisodeDownloadRecordFlow(animeId: String, episodeNumber: String): Flow<DownloadRecord?> {
        return downloadsFlow.map { list ->
            list.firstOrNull {
                it.animeId == animeId && it.episodeNumber.trim() == episodeNumber.trim()
            }
        }
    }

    /**
     * Checks if current connection is Wi-Fi or Ethernet.
     */
    fun isConnectedToWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun miruroScopedMediaFetcher(): com.example.data.anicli.MiruroScopedMediaFetcher? {
        return runCatching {
            val gecko = com.example.data.anicli.MiruroGeckoManager.getInstance(context)
            if (gecko.hasInitializedRuntime() && !networkManager.shouldBypassGeckoMediaForAether()) {
                gecko
            } else {
                null
            }
        }.getOrNull()
    }

    /**
     * Inspects available quality options from a resolved [PlaybackStream] using [AniCliService].
     */
    suspend fun inspectAvailableQualities(stream: PlaybackStream): List<QualityOption> {
        val streamClient = networkManager.getOkHttpClient(TrafficPurpose.STREAM)
        return getAniCliService().inspectAvailableQualities(
            stream = stream,
            streamClient = streamClient,
            scopedMediaFetcher = miruroScopedMediaFetcher()
        )
    }

    suspend fun inspectAvailableQualities(
        streamUrl: String,
        headers: Map<String, String> = emptyMap()
    ): List<QualityOption> {
        if (streamUrl.isBlank()) return emptyList()
        return inspectAvailableQualities(PlaybackStream(url = streamUrl, headers = headers))
    }

    private fun resolveSubtitleExtension(url: String): String {
        val cleanPath = url.substringBefore("?").substringBefore("#").trim().lowercase()
        return when {
            cleanPath.endsWith(".srt") -> "srt"
            cleanPath.endsWith(".ass") -> "ass"
            cleanPath.endsWith(".ssa") -> "ssa"
            else -> "vtt"
        }
    }

    private fun resolveDownloadIdForEpisodeAndQuality(
        animeId: String,
        episodeNumber: String,
        qualityLabel: String,
        provider: String = ""
    ): Pair<String, DownloadRecord?> {
        val baseId = "dl_${animeId.hashCode().toUInt()}_${episodeNumber.trim()}"
        val normRequestedQuality = EpisodeLocalInventory.normalizeQualityLabel(qualityLabel)
        val normRequestedProvider = if (provider.isNotBlank()) DownloadStorage.normalizeProviderToken(provider) else ""
        val episodeRecords = repository.getRecordsForEpisode(animeId, episodeNumber)

        // Check if there is already a record for the same quality + provider
        val matchingQualityRecord = episodeRecords.firstOrNull { rec ->
            val recProvider = DownloadStorage.normalizeProviderToken(rec.provider)
            val providerMatch = normRequestedProvider.isBlank() || recProvider == normRequestedProvider
            providerMatch && EpisodeLocalInventory.normalizeQualityLabel(rec.quality) == normRequestedQuality
        }
        if (matchingQualityRecord != null) {
            return matchingQualityRecord.downloadId to matchingQualityRecord
        }

        // If no record exists at all for this episode, use the canonical baseId
        val baseRecord = repository.getRecord(baseId)
        if (baseRecord == null) {
            return baseId to null
        }

        // If baseRecord is not completed (e.g. canceled or failed) and user is starting a new download, reuse baseId
        if (baseRecord.status == DownloadState.CANCELED || baseRecord.status == DownloadState.MISSING) {
            return baseId to baseRecord
        }

        // Another quality/language/provider is already downloaded/active: use a qualified ID so all coexist
        val qualitySuffix = DownloadStorage.sanitizeFileName(normRequestedQuality.lowercase())
        val providerSuffix = if (normRequestedProvider.isNotBlank() &&
            normRequestedProvider != DownloadStorage.normalizeProviderToken(baseRecord.provider)
        ) {
            "_${normRequestedProvider.lowercase()}"
        } else {
            ""
        }
        val qualifiedId = "${baseId}_$qualitySuffix$providerSuffix"
        return qualifiedId to repository.getRecord(qualifiedId)
    }

    /**
     * Validates the user's video quality and subtitle selection against the episode's verified local inventory.
     *
     * Rules:
     * - `Video = None` + `Subtitle = None` -> [DownloadSelectionValidation.BothNone]
     * - `Video = selected` + `Subtitle = None`:
     *   - If video already downloaded -> [DownloadSelectionValidation.AlreadyDownloaded]
     *   - Else -> [DownloadSelectionValidation.Valid] (downloadVideo = true, downloadSubtitle = false)
     * - `Video = None` + `Subtitle = selected`:
     *   - If subtitle already downloaded -> [DownloadSelectionValidation.AlreadyDownloaded]
     *   - Else -> [DownloadSelectionValidation.Valid] (downloadVideo = false, downloadSubtitle = true)
     * - `Video = selected` + `Subtitle = selected`:
     *   - If both already downloaded -> [DownloadSelectionValidation.AlreadyDownloaded]
     *   - If video already downloaded & subtitle not downloaded -> [DownloadSelectionValidation.Valid] (downloadVideo = false, downloadSubtitle = true, skippedExistingVideo = true)
     *   - If subtitle already downloaded & video not downloaded -> [DownloadSelectionValidation.Valid] (downloadVideo = true, downloadSubtitle = false, skippedExistingSubtitle = true)
     *   - If neither downloaded -> [DownloadSelectionValidation.Valid] (downloadVideo = true, downloadSubtitle = true)
     */
    fun validateDownloadSelection(
        animeId: String,
        animeTitle: String = "",
        episodeNumber: String,
        qualityOption: QualityOption,
        subtitleOption: DownloadSubtitleOption,
        audioVariant: com.example.data.models.AudioVariantOption? = null
    ): DownloadSelectionValidation {
        val isVideoNone = qualityOption.isNone || QualityOption.isNoneQuality(qualityOption.label)
        val isSubNone = subtitleOption.isNone ||
            subtitleOption.language.equals("none", ignoreCase = true) ||
            subtitleOption.url.isBlank()

        if (isVideoNone && isSubNone) {
            return DownloadSelectionValidation.BothNone(
                "Please select at least a video quality or a subtitle to download."
            )
        }

        val inventory = getEpisodeLocalInventory(animeId, episodeNumber, animeTitle)
        val videoAlreadyDownloaded = !isVideoNone && inventory.isQualityDownloaded(qualityOption, audioVariant)
        val subAlreadyDownloaded = !isSubNone && inventory.isSubtitleDownloaded(subtitleOption)
        val displayQualityLabel = if (!isVideoNone && audioVariant != null && !audioVariant.isSub) {
            EpisodeLocalInventory.qualifyWithAudioVariant(qualityOption.label, audioVariant)
        } else {
            qualityOption.label
        }

        return when {
            !isVideoNone && isSubNone -> {
                if (videoAlreadyDownloaded) {
                    DownloadSelectionValidation.AlreadyDownloaded(
                        "$displayQualityLabel video is already downloaded."
                    )
                } else {
                    DownloadSelectionValidation.Valid(
                        downloadVideo = true,
                        downloadSubtitle = false
                    )
                }
            }
            isVideoNone && !isSubNone -> {
                if (subAlreadyDownloaded) {
                    DownloadSelectionValidation.AlreadyDownloaded(
                        "${subtitleOption.label} subtitle is already downloaded."
                    )
                } else {
                    DownloadSelectionValidation.Valid(
                        downloadVideo = false,
                        downloadSubtitle = true
                    )
                }
            }
            else -> {
                when {
                    videoAlreadyDownloaded && subAlreadyDownloaded -> {
                        DownloadSelectionValidation.AlreadyDownloaded(
                            "$displayQualityLabel video and ${subtitleOption.label} subtitle are already downloaded."
                        )
                    }
                    videoAlreadyDownloaded && !subAlreadyDownloaded -> {
                        DownloadSelectionValidation.Valid(
                            downloadVideo = false,
                            downloadSubtitle = true,
                            skippedExistingVideo = true
                        )
                    }
                    !videoAlreadyDownloaded && subAlreadyDownloaded -> {
                        DownloadSelectionValidation.Valid(
                            downloadVideo = true,
                            downloadSubtitle = false,
                            skippedExistingSubtitle = true
                        )
                    }
                    else -> {
                        DownloadSelectionValidation.Valid(
                            downloadVideo = true,
                            downloadSubtitle = true
                        )
                    }
                }
            }
        }
    }

    /**
     * Downloads only a subtitle track into `<Anime Name>/E<ep>/Subtitles/` without creating
     * a video download task or touching any existing video files in `Videos/`.
     * If the selected subtitle file already exists and is valid on disk, preserves it without overwriting.
     */
    suspend fun downloadSubtitleOnly(
        animeId: String,
        animeTitle: String,
        episode: EpisodeItem,
        stream: PlaybackStream,
        subtitleOption: DownloadSubtitleOption,
        availableQualities: List<QualityOption> = emptyList(),
        streamClient: okhttp3.OkHttpClient? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (isEpisodeDeleting(animeId, episode.number, animeTitle)) {
                throw IllegalStateException("Episode downloads are currently being deleted.")
            }
            if (subtitleOption.isNone ||
                subtitleOption.language.equals("none", ignoreCase = true) ||
                subtitleOption.url.isBlank()
            ) {
                throw IllegalArgumentException("Subtitle-only download requires a valid non-None subtitle option.")
            }

            val inventory = getEpisodeLocalInventory(animeId, episode.number, animeTitle)
            val existingSubFile = inventory.getDownloadedSubtitleFile(subtitleOption)
            if (existingSubFile != null && isValidLocalFile(existingSubFile)) {
                repository.recordDownloadedSubtitle(
                    animeId = animeId,
                    animeTitle = animeTitle,
                    episodeNumber = episode.number,
                    subtitleOption = subtitleOption,
                    subtitleFile = existingSubFile,
                    sourceUrl = stream.url,
                    headers = stream.headers,
                    availableSubtitles = stream.subtitles,
                    availableQualities = availableQualities.filter { !it.isNone && !QualityOption.isNoneQuality(it.label) }
                )
                return@runCatching existingSubFile
            }

            val subExt = resolveSubtitleExtension(subtitleOption.url)
            val destSubFile = DownloadStorage.getSubtitleDestinationFile(
                context = context,
                animeTitle = animeTitle,
                episodeNumber = episode.number,
                languageCode = subtitleOption.language,
                subtitleLabel = subtitleOption.label,
                extension = subExt
            )

            if (isValidLocalFile(destSubFile)) {
                repository.recordDownloadedSubtitle(
                    animeId = animeId,
                    animeTitle = animeTitle,
                    episodeNumber = episode.number,
                    subtitleOption = subtitleOption,
                    subtitleFile = destSubFile,
                    sourceUrl = stream.url,
                    headers = stream.headers,
                    availableSubtitles = stream.subtitles,
                    availableQualities = availableQualities.filter { !it.isNone && !QualityOption.isNoneQuality(it.label) }
                )
                return@runCatching destSubFile
            }

            val subNotifId = "sub_${animeId.hashCode().toUInt()}_${DownloadStorage.formatEpisodeFolder(episode.number)}_${DownloadStorage.sanitizeFileName(subtitleOption.language)}"
            val subNotifRecord = DownloadRecord(
                downloadId = subNotifId,
                animeId = animeId,
                animeTitle = animeTitle,
                episodeId = episode.id,
                episodeNumber = episode.number,
                episodeTitle = episode.title,
                provider = episode.source.displayName,
                sourceUrl = stream.url,
                quality = "None",
                subtitleFilePath = destSubFile.absolutePath,
                selectedSubtitleLang = subtitleOption.language,
                selectedSubtitleLabel = subtitleOption.label,
                selectedSubtitleUrl = subtitleOption.url,
                status = DownloadState.DOWNLOADING
            )
            notificationManager.showManagedProgress(
                record = subNotifRecord,
                activePhase = DownloadNotificationManager.PHASE_SUBTITLE,
                force = true,
                activeTaskCount = activeVideoTaskCount() + activeSubtitleJobs.size.coerceAtLeast(1)
            )

            val client = streamClient ?: networkManager.getOkHttpClient(TrafficPurpose.STREAM)
            val aniCli = getAniCliService()
            val downloaded = try {
                aniCli.downloadSubtitle(
                    subtitleOption = subtitleOption,
                    headers = stream.headers,
                    destinationSubFile = destSubFile,
                    streamClient = client,
                    scopedMediaFetcher = miruroScopedMediaFetcher()
                ).getOrElse { throw it }
            } catch (e: Exception) {
                notificationManager.cancel(subNotifId)
                throw e
            }

            if (isEpisodeDeleting(animeId, episode.number, animeTitle)) {
                if (downloaded != null && downloaded.exists()) downloaded.delete()
                if (destSubFile.exists()) destSubFile.delete()
                notificationManager.cancel(subNotifId)
                throw CancellationException("Episode deletion started during subtitle download.")
            }

            if (downloaded == null || !isValidLocalFile(downloaded)) {
                notificationManager.cancel(subNotifId)
                throw IllegalStateException("Downloaded subtitle file failed validation: ${destSubFile.absolutePath}")
            }

            repository.recordDownloadedSubtitle(
                animeId = animeId,
                animeTitle = animeTitle,
                episodeNumber = episode.number,
                subtitleOption = subtitleOption,
                subtitleFile = downloaded,
                sourceUrl = stream.url,
                headers = stream.headers,
                availableSubtitles = stream.subtitles,
                availableQualities = availableQualities.filter { !it.isNone && !QualityOption.isNoneQuality(it.label) }
            )
            notificationManager.showCompleted(
                subNotifRecord.copy(
                    status = DownloadState.COMPLETED,
                    downloadedBytes = downloaded.length(),
                    totalBytes = downloaded.length()
                )
            )
            downloaded
        }
    }

    /**
     * Validates and executes a download selection request (Video + Subtitle, Video Only, or Subtitle Only).
     */
    suspend fun executeDownloadRequest(
        animeId: String,
        animeTitle: String,
        animeCoverUrl: String,
        episode: EpisodeItem,
        stream: PlaybackStream,
        qualityOption: QualityOption,
        subtitleOption: DownloadSubtitleOption,
        availableQualities: List<QualityOption> = emptyList(),
        streamClient: okhttp3.OkHttpClient? = null
    ): DownloadSelectionValidation {
        val validation = validateDownloadSelection(
            animeId = animeId,
            animeTitle = animeTitle,
            episodeNumber = episode.number,
            qualityOption = qualityOption,
            subtitleOption = subtitleOption,
            audioVariant = stream.selectedAudioVariant
        )
        if (validation is DownloadSelectionValidation.Valid) {
            if (!validation.downloadVideo && validation.downloadSubtitle) {
                downloadSubtitleOnly(
                    animeId = animeId,
                    animeTitle = animeTitle,
                    episode = episode,
                    stream = stream,
                    subtitleOption = subtitleOption,
                    availableQualities = availableQualities,
                    streamClient = streamClient
                ).getOrThrow()
            } else if (validation.downloadVideo) {
                enqueueDownloadWithOption(
                    animeId = animeId,
                    animeTitle = animeTitle,
                    animeCoverUrl = animeCoverUrl,
                    episode = episode,
                    stream = stream,
                    qualityOption = qualityOption,
                    subtitleOption = subtitleOption,
                    availableQualities = availableQualities
                )
            }
        }
        return validation
    }

    /**
     * Enqueues an episode download with a user-selected [QualityOption] and [DownloadSubtitleOption] from the Download Popup.
     * Supports:
     * - Video + Subtitle
     * - Video Only (`subtitleOption.isNone == true`)
     * - Subtitle Only (`qualityOption.isNone == true`)
     * - Duplicate prevention when one or both selected components are already downloaded on disk.
     */
    fun enqueueDownloadWithOption(
        animeId: String,
        animeTitle: String,
        animeCoverUrl: String,
        episode: EpisodeItem,
        stream: PlaybackStream,
        qualityOption: QualityOption,
        subtitleOption: DownloadSubtitleOption,
        availableQualities: List<QualityOption> = emptyList()
    ): String {
        val validation = validateDownloadSelection(
            animeId = animeId,
            animeTitle = animeTitle,
            episodeNumber = episode.number,
            qualityOption = qualityOption,
            subtitleOption = subtitleOption,
            audioVariant = stream.selectedAudioVariant
        )

        when (validation) {
            is DownloadSelectionValidation.BothNone -> {
                Log.w(TAG, "Rejected download request: both video quality and subtitle are None")
                return ""
            }
            is DownloadSelectionValidation.AlreadyDownloaded -> {
                Log.d(TAG, "Skipped duplicate download: ${validation.message}")
                if (qualityOption.isNone || QualityOption.isNoneQuality(qualityOption.label)) {
                    return "sub_${animeId.hashCode().toUInt()}_${episode.number.trim()}"
                }
                val rawQ = qualityOption.label.ifBlank { stream.quality }.ifBlank { "Auto" }
                val effectiveQ = EpisodeLocalInventory.qualifyWithAudioVariant(rawQ, stream.selectedAudioVariant)
                val (existingId, _) = resolveDownloadIdForEpisodeAndQuality(
                    animeId,
                    episode.number,
                    effectiveQ
                )
                return existingId
            }
            is DownloadSelectionValidation.Valid -> {
                if (!validation.downloadVideo && validation.downloadSubtitle) {
                    if (isEpisodeDeleting(animeId, episode.number, animeTitle)) {
                        return ""
                    }
                    val subTaskKey = "sub_${animeId.hashCode().toUInt()}_${DownloadStorage.formatEpisodeFolder(episode.number)}_${DownloadStorage.sanitizeFileName(subtitleOption.language)}"
                    // Subtitle-only download (either quality == None, or video quality was already downloaded)
                    // If the subtitle source is already a local cached AI file (file://), copy synchronously so it's immediately ready
                    if (subtitleOption.url.trim().startsWith("file:", ignoreCase = true)) {
                        runCatching {
                            val subExt = resolveSubtitleExtension(subtitleOption.url)
                            val destSubFile = DownloadStorage.getSubtitleDestinationFile(
                                context = context,
                                animeTitle = animeTitle,
                                episodeNumber = episode.number,
                                languageCode = subtitleOption.language,
                                subtitleLabel = subtitleOption.label,
                                extension = subExt
                            )
                            if (!isValidLocalFile(destSubFile)) {
                                val url = subtitleOption.url.trim()
                                val sourceFile = runCatching { File(java.net.URI(url)) }.getOrNull()
                                    ?: File(android.net.Uri.parse(url).path ?: url.removePrefix("file://").removePrefix("file:"))
                                if (sourceFile.exists() && sourceFile.length() > 0L) {
                                    destSubFile.parentFile?.mkdirs()
                                    sourceFile.copyTo(destSubFile, overwrite = false)
                                }
                            }
                            if (isValidLocalFile(destSubFile) && !isEpisodeDeleting(animeId, episode.number, animeTitle)) {
                                repository.recordDownloadedSubtitle(
                                    animeId = animeId,
                                    animeTitle = animeTitle,
                                    episodeNumber = episode.number,
                                    subtitleOption = subtitleOption,
                                    subtitleFile = destSubFile,
                                    sourceUrl = stream.url,
                                    headers = stream.headers,
                                    availableSubtitles = stream.subtitles,
                                    availableQualities = availableQualities.filter { !it.isNone && !QualityOption.isNoneQuality(it.label) }
                                )
                            }
                        }
                    } else if (!activeSubtitleJobs.containsKey(subTaskKey)) {
                        DownloadForegroundService.startServiceSafely(context)
                        val job = scope.launch {
                            try {
                                downloadSubtitleOnly(
                                    animeId = animeId,
                                    animeTitle = animeTitle,
                                    episode = episode,
                                    stream = stream,
                                    subtitleOption = subtitleOption,
                                    availableQualities = availableQualities
                                )
                            } finally {
                                activeSubtitleJobs.remove(subTaskKey)
                                _activeSubtitleTaskCountFlow.value = activeSubtitleJobs.size
                            }
                        }
                        activeSubtitleJobs[subTaskKey] = ActiveSubtitleJob(
                            job = job,
                            animeId = animeId,
                            animeTitle = animeTitle,
                            episodeNumber = episode.number,
                            notificationId = subTaskKey
                        )
                        _activeSubtitleTaskCountFlow.value = activeSubtitleJobs.size
                    }
                    return "sub_${animeId.hashCode().toUInt()}_${episode.number.trim()}"
                }
            }
        }

        if (isEpisodeDeleting(animeId, episode.number, animeTitle)) {
            Log.w(TAG, "Rejected download request while episode is being deleted: $animeTitle Ep ${episode.number}")
            return ""
        }

        val rawQuality = qualityOption.label.ifBlank { stream.quality }.ifBlank { "Auto" }
        val effectiveQuality = EpisodeLocalInventory.qualifyWithAudioVariant(rawQuality, stream.selectedAudioVariant)
        val (downloadId, existing) = resolveDownloadIdForEpisodeAndQuality(
            animeId = animeId,
            episodeNumber = episode.number,
            qualityLabel = effectiveQuality,
            provider = episode.source.displayName
        )

        if (existing != null) {
            if (existing.status == DownloadState.COMPLETED && isValidLocalFile(File(existing.filePath))) {
                Log.d(TAG, "Episode quality already completed: $downloadId")
                return downloadId
            }
            if (existing.status == DownloadState.DOWNLOADING || existing.status == DownloadState.QUEUED) {
                return downloadId
            }
            if (existing.status == DownloadState.PAUSED) {
                resumeDownload(downloadId)
                return downloadId
            }
        }

        val resolvedUrl = qualityOption.streamUrl.ifBlank { stream.url }
        val isHls = resolvedUrl.contains(".m3u8", ignoreCase = true) || stream.url.contains(".m3u8", ignoreCase = true)
        val ext = if (isHls) "ts" else "mp4"
        val destFile = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = animeTitle,
            episodeNumber = episode.number,
            extension = ext,
            quality = effectiveQuality,
            provider = episode.source.displayName,
            audioLabel = stream.selectedAudioVariant?.label.orEmpty()
        )
        val tempFile = DownloadStorage.getTempFile(context, downloadId, destFile)

        val subArr = JSONArray()
        val subtitleDestPath: String
        val selectedSubLang: String
        val selectedSubLabel: String
        val selectedSubUrl: String

        if (subtitleOption.isNone || subtitleOption.url.isBlank()) {
            subtitleDestPath = ""
            selectedSubLang = "none"
            selectedSubLabel = "None"
            selectedSubUrl = ""
        } else {
            val existingSubInInventory = getEpisodeLocalInventory(animeId, episode.number, animeTitle)
                .getDownloadedSubtitleFile(subtitleOption)
            val subExt = resolveSubtitleExtension(subtitleOption.url)
            val subFile = existingSubInInventory ?: DownloadStorage.getSubtitleDestinationFile(
                context = context,
                animeTitle = animeTitle,
                episodeNumber = episode.number,
                languageCode = subtitleOption.language,
                subtitleLabel = subtitleOption.label,
                extension = subExt
            )
            subtitleDestPath = subFile.absolutePath
            selectedSubLang = subtitleOption.language
            selectedSubLabel = subtitleOption.label
            selectedSubUrl = subtitleOption.url

            val sObj = JSONObject().apply {
                put("language", subtitleOption.language)
                put("label", subtitleOption.label)
                put("url", if (isValidLocalFile(subFile)) subFile.toURI().toString() else subtitleOption.url)
                put("isDefault", true)
            }
            subArr.put(sObj)
        }

        val nonNoneQualities = availableQualities.filter { !it.isNone && !QualityOption.isNoneQuality(it.label) }
            .ifEmpty { listOf(qualityOption) }
        val preservedBytes = if (tempFile.exists() && tempFile.isFile) tempFile.length() else 0L

        val record = DownloadRecord(
            downloadId = downloadId,
            animeId = animeId,
            animeTitle = animeTitle,
            animeCoverUrl = animeCoverUrl,
            episodeId = episode.id,
            episodeNumber = episode.number,
            episodeTitle = episode.title,
            provider = episode.source.displayName,
            sourceUrl = stream.url,
            resolvedMediaUrl = resolvedUrl,
            quality = effectiveQuality,
            filePath = destFile.absolutePath,
            tempFilePath = tempFile.absolutePath,
            subtitleFilePath = subtitleDestPath,
            selectedSubtitleLabel = selectedSubLabel,
            selectedSubtitleLang = selectedSubLang,
            selectedSubtitleUrl = selectedSubUrl,
            status = DownloadState.QUEUED,
            downloadedBytes = preservedBytes,
            totalBytes = existing?.totalBytes?.takeIf { preservedBytes > 0L } ?: 0L,
            totalSegments = existing?.totalSegments?.takeIf { preservedBytes > 0L } ?: 0,
            downloadedSegments = existing?.downloadedSegments?.takeIf { preservedBytes > 0L } ?: 0,
            speedBytesPerSec = 0L,
            etaSeconds = -1L,
            mediaType = if (isHls) MediaSourceType.HLS_SEGMENTED else MediaSourceType.DIRECT_MEDIA,
            headers = stream.headers,
            subtitlesJson = subArr.toString(),
            availableSubtitlesJson = DownloadRecord.encodeSubtitles(stream.subtitles),
            availableQualitiesJson = DownloadRecord.encodeQualities(nonNoneQualities),
            selectedAudioVariantId = stream.selectedAudioVariant?.id ?: "sub",
            selectedAudioVariantLabel = stream.selectedAudioVariant?.label ?: "Sub (Original)",
            selectedAudioUri = stream.selectedAudioVariant?.audioUri ?: "",
            errorMessage = null
        )

        repository.saveOrUpdate(record)
        notificationManager.showManagedProgress(
            record = record,
            force = true,
            activeTaskCount = activeVideoTaskCount()
        )
        triggerQueueProcessing()
        return downloadId
    }

    /**
     * Initiates an episode download request (compatible with SubtitleTrack or default stream subtitles).
     */
    fun enqueueDownload(
        animeId: String,
        animeTitle: String,
        animeCoverUrl: String,
        episode: EpisodeItem,
        stream: PlaybackStream,
        quality: String = "Auto",
        selectedSubtitle: SubtitleTrack? = null
    ): String {
        if (isEpisodeDeleting(animeId, episode.number, animeTitle)) {
            Log.w(TAG, "Rejected download request while episode is being deleted: $animeTitle Ep ${episode.number}")
            return ""
        }
        val rawQuality = quality.ifBlank { stream.quality }.ifBlank { "Auto" }
        val effectiveQuality = EpisodeLocalInventory.qualifyWithAudioVariant(rawQuality, stream.selectedAudioVariant)
        val (downloadId, existing) = resolveDownloadIdForEpisodeAndQuality(
            animeId = animeId,
            episodeNumber = episode.number,
            qualityLabel = effectiveQuality,
            provider = episode.source.displayName
        )

        if (existing != null) {
            if (existing.status == DownloadState.COMPLETED && isValidLocalFile(File(existing.filePath))) {
                Log.d(TAG, "Episode quality already completed: $downloadId")
                return downloadId
            }
            if (existing.status == DownloadState.DOWNLOADING || existing.status == DownloadState.QUEUED) {
                return downloadId
            }
            if (existing.status == DownloadState.PAUSED) {
                resumeDownload(downloadId)
                return downloadId
            }
        }

        val subArr = JSONArray()
        val subsToStore = if (selectedSubtitle != null) {
            listOf(selectedSubtitle)
        } else {
            stream.subtitles
        }

        for (sub in subsToStore) {
            val sObj = JSONObject().apply {
                put("language", sub.language)
                put("label", sub.label)
                put("url", sub.url)
                put("isDefault", sub.isDefault)
            }
            subArr.put(sObj)
        }

        val isHls = stream.url.contains(".m3u8", ignoreCase = true)
        val destFile = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = animeTitle,
            episodeNumber = episode.number,
            extension = if (isHls) "ts" else "mp4",
            quality = effectiveQuality,
            provider = episode.source.displayName,
            audioLabel = stream.selectedAudioVariant?.label.orEmpty()
        )
        val tempFile = DownloadStorage.getTempFile(context, downloadId, destFile)

        val primarySub = selectedSubtitle ?: stream.subtitles.firstOrNull()
        val subtitleDestPath = if (primarySub != null && primarySub.url.isNotBlank()) {
            val subExt = resolveSubtitleExtension(primarySub.url)
            DownloadStorage.getSubtitleDestinationFile(
                context = context,
                animeTitle = animeTitle,
                episodeNumber = episode.number,
                languageCode = primarySub.language,
                subtitleLabel = primarySub.label,
                extension = subExt
            ).absolutePath
        } else {
            ""
        }

        val preservedBytes = if (tempFile.exists() && tempFile.isFile) tempFile.length() else 0L

        val record = DownloadRecord(
            downloadId = downloadId,
            animeId = animeId,
            animeTitle = animeTitle,
            animeCoverUrl = animeCoverUrl,
            episodeId = episode.id,
            episodeNumber = episode.number,
            episodeTitle = episode.title,
            provider = episode.source.displayName,
            sourceUrl = stream.url,
            resolvedMediaUrl = stream.url,
            quality = effectiveQuality,
            filePath = destFile.absolutePath,
            tempFilePath = tempFile.absolutePath,
            subtitleFilePath = subtitleDestPath,
            selectedSubtitleLang = primarySub?.language ?: "none",
            selectedSubtitleLabel = primarySub?.label ?: "None",
            selectedSubtitleUrl = primarySub?.url ?: "",
            status = DownloadState.QUEUED,
            downloadedBytes = preservedBytes,
            totalBytes = existing?.totalBytes?.takeIf { preservedBytes > 0L } ?: 0L,
            totalSegments = existing?.totalSegments?.takeIf { preservedBytes > 0L } ?: 0,
            downloadedSegments = existing?.downloadedSegments?.takeIf { preservedBytes > 0L } ?: 0,
            mediaType = if (isHls) MediaSourceType.HLS_SEGMENTED else MediaSourceType.DIRECT_MEDIA,
            headers = stream.headers,
            subtitlesJson = subArr.toString(),
            availableSubtitlesJson = DownloadRecord.encodeSubtitles(stream.subtitles),
            errorMessage = null
        )

        repository.saveOrUpdate(record)
        notificationManager.showManagedProgress(
            record = record,
            force = true,
            activeTaskCount = activeVideoTaskCount()
        )
        triggerQueueProcessing()
        return downloadId
    }

    /**
     * Resolves the stream via the existing repository and enqueues download.
     */
    suspend fun resolveAndEnqueue(
        animeRepository: AnimeRepository,
        animeId: String,
        animeTitle: String,
        animeCoverUrl: String,
        animeAliases: List<String>,
        episode: EpisodeItem,
        selectedQuality: String = "Auto",
        selectedSubtitle: SubtitleTrack? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val stream = animeRepository.resolveStream(episode, animeTitle, animeAliases)
                ?: throw IllegalStateException("Could not resolve playable media stream from ${episode.source.displayName}")

            if (stream.url.isBlank()) {
                throw IllegalStateException("Resolved media URL is empty")
            }

            enqueueDownload(
                animeId = animeId,
                animeTitle = animeTitle,
                animeCoverUrl = animeCoverUrl,
                episode = episode,
                stream = stream,
                quality = selectedQuality,
                selectedSubtitle = selectedSubtitle
            )
        }
    }

    /**
     * Pauses an active or queued download while preserving the partial `.part` file,
     * `.part.meta` resume metadata, and accumulated byte/segment progress, and updates
     * the task's notification to the Paused state with Resume and Cancel actions.
     */
    fun pauseDownload(downloadId: String) {
        synchronized(downloadStateLock) {
            val rec = repository.getRecord(downloadId)
            if (rec != null && (rec.status == DownloadState.DOWNLOADING || rec.status == DownloadState.QUEUED)) {
                val tempFile = if (rec.tempFilePath.isNotBlank()) File(rec.tempFilePath) else null
                val currentDiskBytes = if (tempFile != null && tempFile.exists()) {
                    maxOf(rec.downloadedBytes, tempFile.length())
                } else {
                    rec.downloadedBytes
                }
                val pausedRecord = rec.copy(
                    status = DownloadState.PAUSED,
                    downloadedBytes = currentDiskBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    updatedAt = System.currentTimeMillis()
                )
                // Mark PAUSED in repository BEFORE cancelling job so worker immediately sees isPaused() == true
                repository.saveOrUpdate(pausedRecord)
                notificationManager.showPaused(pausedRecord)
            }
            activeJobs.remove(downloadId)?.cancel()
        }
        triggerQueueProcessing()
    }

    fun pauseAllActive() {
        synchronized(downloadStateLock) {
            val records = repository.recordsFlow.value.filter {
                it.status == DownloadState.DOWNLOADING || it.status == DownloadState.QUEUED
            }
            for (rec in records) {
                val tempFile = if (rec.tempFilePath.isNotBlank()) File(rec.tempFilePath) else null
                val currentDiskBytes = if (tempFile != null && tempFile.exists()) {
                    maxOf(rec.downloadedBytes, tempFile.length())
                } else {
                    rec.downloadedBytes
                }
                val pausedRecord = rec.copy(
                    status = DownloadState.PAUSED,
                    downloadedBytes = currentDiskBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    updatedAt = System.currentTimeMillis()
                )
                repository.saveOrUpdate(pausedRecord)
                notificationManager.showPaused(pausedRecord)
            }
            val activeIds = activeJobs.keys.toList()
            activeIds.forEach { id ->
                activeJobs.remove(id)?.cancel()
            }
        }
    }

    /**
     * Resumes a paused or failed download from its existing partial `.part` file and saved offset.
     * Prevents duplicate action delivery from starting multiple copies of the same download,
     * and does NOT allow a cancelled download to accidentally resume.
     */
    fun resumeDownload(downloadId: String) {
        val resumedRecord: DownloadRecord? = synchronized(downloadStateLock) {
            val rec = repository.getRecord(downloadId) ?: return
            if (isEpisodeDeleting(rec.animeId, rec.episodeNumber, rec.animeTitle)) return
            if (rec.status == DownloadState.DOWNLOADING || rec.status == DownloadState.QUEUED || activeJobs.containsKey(downloadId)) {
                return
            }
            if (rec.status == DownloadState.PAUSED || rec.status == DownloadState.FAILED) {
                val destFile = if (rec.filePath.isNotBlank()) {
                    File(rec.filePath)
                } else {
                    DownloadStorage.getDestinationFile(
                        context = context,
                        animeTitle = rec.animeTitle,
                        episodeNumber = rec.episodeNumber,
                        extension = "mp4",
                        quality = rec.quality,
                        provider = rec.provider,
                        audioLabel = rec.selectedAudioVariantLabel
                    )
                }
                val tempFile = if (rec.tempFilePath.isNotBlank()) {
                    File(rec.tempFilePath)
                } else {
                    DownloadStorage.getTempFile(context, downloadId, destFile)
                }
                val preservedBytes = if (tempFile.exists() && tempFile.isFile) {
                    tempFile.length()
                } else {
                    0L
                }
                rec.copy(
                    status = DownloadState.QUEUED,
                    tempFilePath = tempFile.absolutePath,
                    downloadedBytes = preservedBytes,
                    totalBytes = if (preservedBytes > 0L) rec.totalBytes else 0L,
                    downloadedSegments = if (preservedBytes > 0L) rec.downloadedSegments else 0,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis()
                ).also { updated ->
                    repository.saveOrUpdate(updated)
                }
            } else {
                null
            }
        }
        if (resumedRecord != null) {
            notificationManager.showManagedProgress(
                record = resumedRecord,
                force = true,
                activeTaskCount = activeVideoTaskCount()
            )
            triggerQueueProcessing()
        }
    }

    fun retryDownload(downloadId: String) {
        val rec = repository.getRecord(downloadId) ?: return
        if (isEpisodeDeleting(rec.animeId, rec.episodeNumber, rec.animeTitle)) return
        if (rec.status == DownloadState.PAUSED || rec.status == DownloadState.FAILED) {
            resumeDownload(downloadId)
        } else if (rec.status == DownloadState.CANCELED || rec.status == DownloadState.MISSING) {
            val retriedRecord = synchronized(downloadStateLock) {
                val current = repository.getRecord(downloadId) ?: return
                if (current.status != DownloadState.CANCELED && current.status != DownloadState.MISSING) return
                current.copy(
                    status = DownloadState.QUEUED,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    downloadedSegments = 0,
                    totalSegments = 0,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis()
                ).also { updated ->
                    repository.saveOrUpdate(updated)
                }
            }
            notificationManager.showManagedProgress(
                record = retriedRecord,
                force = true,
                activeTaskCount = activeVideoTaskCount()
            )
            triggerQueueProcessing()
        }
    }

    /**
     * Cancels a single active, queued, or paused download task, deletes only its temporary/partial files,
     * removes its notification, and marks the task as CANCELED so it cannot accidentally resume or complete.
     * Does NOT cancel unrelated tasks or delete completed downloads for the same episode.
     */
    fun cancelDownload(downloadId: String) {
        val rec = synchronized(downloadStateLock) {
            val current = repository.getRecord(downloadId)
            if (current != null) {
                // Set status to CANCELED before cancelling job so worker sees isCancelled() == true
                repository.saveOrUpdate(
                    current.copy(
                        status = DownloadState.CANCELED,
                        downloadedBytes = 0L,
                        downloadedSegments = 0,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            activeJobs.remove(downloadId)?.cancel()
            current
        }
        notificationManager.cancel(downloadId)

        if (rec != null && rec.tempFilePath.isNotBlank()) {
            val tf = File(rec.tempFilePath)
            val mf = DownloadStorage.getMetaFile(tf)
            if (mf.exists()) mf.delete()
            if (tf.exists()) tf.delete()
            DownloadStorage.cleanupEmptyDirectories(tf.parentFile)
        }
        val fallbackTemp = DownloadStorage.getTempFile(context, downloadId)
        val fallbackMeta = DownloadStorage.getMetaFile(fallbackTemp)
        if (fallbackMeta.exists()) fallbackMeta.delete()
        if (fallbackTemp.exists()) fallbackTemp.delete()

        triggerQueueProcessing()
    }

    fun deleteDownload(downloadId: String) {
        val rec = repository.getRecord(downloadId)
        activeJobs.remove(downloadId)?.cancel()
        notificationManager.cancel(downloadId)
        if (rec != null && rec.tempFilePath.isNotBlank()) {
            val tf = File(rec.tempFilePath)
            val mf = DownloadStorage.getMetaFile(tf)
            if (mf.exists()) mf.delete()
            if (tf.exists()) tf.delete()
            DownloadStorage.cleanupEmptyDirectories(tf.parentFile)
        }
        val fallbackTemp = DownloadStorage.getTempFile(context, downloadId)
        val fallbackMeta = DownloadStorage.getMetaFile(fallbackTemp)
        if (fallbackMeta.exists()) fallbackMeta.delete()
        if (fallbackTemp.exists()) fallbackTemp.delete()
        repository.deleteDownload(downloadId)
        triggerQueueProcessing()
    }

    /**
     * Synchronized episode-level deletion:
     * 1. Blocks new downloads or resumptions targeting this episode until deletion finishes.
     * 2. Marks all download tasks for this episode as CANCELED so active workers stop writing immediately.
     * 3. Cancels and awaits termination (`join()`) of all active video and subtitle tasks for this episode.
     * 4. Cancels all notifications associated with the episode's tasks.
     * 5. Deletes the entire episode folder (`Downloads/AniCore/<Anime Name>/E<ep>/`, including `Videos/`,
     *    `Subtitles/`, completed files, `.part` files, and `.part.meta` files) while preserving the parent
     *    `<Anime Name>/` directory and all other episodes' directories.
     * 6. Removes all `DownloadRecord` and `EpisodeDownloadMetadata` entries for this episode from [DownloadRepository].
     */
    suspend fun deleteEpisodeDownloads(
        animeId: String,
        animeTitle: String = "",
        episodeNumber: String
    ): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        val resolvedTitle = animeTitle.takeIf { it.isNotBlank() }
            ?: repository.getEpisodeMetadata(animeId, episodeNumber)?.animeTitle?.takeIf { it.isNotBlank() }
            ?: repository.getRecordsForEpisode(animeId, episodeNumber).firstOrNull { it.animeTitle.isNotBlank() }?.animeTitle
            ?: repository.findAnimeTitleForId(animeId)
            ?: ""

        val lockKey1 = episodeLockKey(animeId, episodeNumber)
        val lockKey2 = if (resolvedTitle.isNotBlank()) episodeTitleLockKey(resolvedTitle, episodeNumber) else ""

        deletingEpisodes.add(lockKey1)
        if (lockKey2.isNotBlank()) deletingEpisodes.add(lockKey2)
        _deletingEpisodesFlow.value = deletingEpisodes.toSet()

        try {
            val episodeRecords = repository.getRecordsForEpisode(animeId, episodeNumber)

            // 1. Mark all records for this episode as CANCELED first so active workers immediately see isCancelled() == true
            for (rec in episodeRecords) {
                repository.saveOrUpdate(
                    rec.copy(
                        status = DownloadState.CANCELED,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                notificationManager.cancel(rec.downloadId)
            }

            // 2. Cancel and await termination of all active video download jobs for this episode
            val jobsToWait = mutableListOf<Job>()
            for (rec in episodeRecords) {
                activeJobs.remove(rec.downloadId)?.let { job ->
                    job.cancel()
                    jobsToWait.add(job)
                }
            }

            // 3. Cancel and await termination of any active subtitle-only download jobs for this episode
            val normFolder = DownloadStorage.formatEpisodeFolder(episodeNumber)
            val matchingSubJobEntries = activeSubtitleJobs.entries.filter { (_, subJob) ->
                (subJob.animeId == animeId || (resolvedTitle.isNotBlank() && subJob.animeTitle.equals(resolvedTitle, ignoreCase = true))) &&
                    DownloadStorage.formatEpisodeFolder(subJob.episodeNumber).equals(normFolder, ignoreCase = true)
            }
            for ((key, subJob) in matchingSubJobEntries) {
                activeSubtitleJobs.remove(key)
                notificationManager.cancel(subJob.notificationId)
                subJob.job.cancel()
                jobsToWait.add(subJob.job)
            }
            _activeSubtitleTaskCountFlow.value = activeSubtitleJobs.size

            // Wait until all active coroutines have finished closing their file handles
            for (job in jobsToWait) {
                runCatching { job.join() }
            }

            // 4. Remove any standalone temp/meta/output files referenced by records
            for (rec in episodeRecords) {
                if (rec.tempFilePath.isNotBlank()) {
                    val tf = File(rec.tempFilePath)
                    val mf = DownloadStorage.getMetaFile(tf)
                    if (mf.exists()) mf.delete()
                    if (tf.exists()) tf.delete()
                }
                val fallbackTemp = DownloadStorage.getTempFile(context, rec.downloadId)
                val fallbackMeta = DownloadStorage.getMetaFile(fallbackTemp)
                if (fallbackMeta.exists()) fallbackMeta.delete()
                if (fallbackTemp.exists()) fallbackTemp.delete()

                if (rec.filePath.isNotBlank()) {
                    val vf = File(rec.filePath)
                    if (vf.exists()) vf.delete()
                }
                if (rec.subtitleFilePath.isNotBlank()) {
                    val sf = File(rec.subtitleFilePath)
                    if (sf.exists()) sf.delete()
                }
            }

            // 5. Delete the entire episode folder (<Anime Name>/E<ep>/) while preserving <Anime Name>/ and sibling episodes
            val dirDeleted = if (resolvedTitle.isNotBlank()) {
                DownloadStorage.deleteEpisodeDirectory(
                    context = context,
                    animeTitle = resolvedTitle,
                    episodeNumber = episodeNumber
                )
            } else {
                true
            }

            // 6. Remove all DownloadRecords and EpisodeDownloadMetadata for this episode from DownloadRepository
            repository.deleteEpisodeRecordsAndMetadata(animeId, episodeNumber)

            // 7. Re-cancel notifications to ensure no stale notification remains
            for (rec in episodeRecords) {
                notificationManager.cancel(rec.downloadId)
            }

            triggerQueueProcessing()
            dirDeleted
        } finally {
            deletingEpisodes.remove(lockKey1)
            if (lockKey2.isNotBlank()) deletingEpisodes.remove(lockKey2)
            _deletingEpisodesFlow.value = deletingEpisodes.toSet()
        }
    }

    fun deleteEpisodeDownloadsAsync(
        animeId: String,
        animeTitle: String = "",
        episodeNumber: String,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        scope.launch {
            val deleted = deleteEpisodeDownloads(
                animeId = animeId,
                animeTitle = animeTitle,
                episodeNumber = episodeNumber
            )
            onComplete?.invoke(deleted)
        }
    }

    fun deleteAllDownloads() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        activeSubtitleJobs.values.forEach {
            notificationManager.cancel(it.notificationId)
            it.job.cancel()
        }
        activeSubtitleJobs.clear()
        _activeSubtitleTaskCountFlow.value = 0
        val all = repository.recordsFlow.value
        all.forEach { notificationManager.cancel(it.downloadId) }
        repository.deleteAllDownloads()
    }

    private fun triggerQueueProcessing() {
        scope.launch {
            processQueue()
        }
    }

    @Synchronized
    private fun canStartQueuedItem(item: DownloadRecord, maxConcurrent: Int): Boolean {
        if (activeJobs.size >= maxConcurrent) return false
        if (activeJobs.containsKey(item.downloadId)) return false
        if (isEpisodeDeleting(item.animeId, item.episodeNumber, item.animeTitle)) return false
        return true
    }

    private suspend fun processQueue() {
        val maxConcurrent = repository.getMaxConcurrent()
        if (activeJobs.size >= maxConcurrent) return

        if (repository.isWifiOnly() && !isConnectedToWifi()) {
            Log.d(TAG, "Download paused: Wi-Fi only enabled but no Wi-Fi active")
            return
        }

        val queuedItems = repository.recordsFlow.value
            .filter {
                it.status == DownloadState.QUEUED &&
                    !isEpisodeDeleting(it.animeId, it.episodeNumber, it.animeTitle)
            }
            .sortedBy { it.createdAt }

        if (queuedItems.isNotEmpty() || activeJobs.isNotEmpty()) {
            DownloadForegroundService.startServiceSafely(context)
        }

        for (item in queuedItems) {
            if (activeJobs.size >= maxConcurrent) break
            if (canStartQueuedItem(item, maxConcurrent)) {
                startDownloadTask(item)
            }
        }
    }

    private fun startDownloadTask(initialRecord: DownloadRecord) {
        val downloadId = initialRecord.downloadId
        synchronized(downloadStateLock) {
            if (activeJobs.containsKey(downloadId)) return
            val latestBeforeSchedule = repository.getRecord(downloadId) ?: return
            if (latestBeforeSchedule.status != DownloadState.QUEUED) return
            if (isEpisodeDeleting(latestBeforeSchedule.animeId, latestBeforeSchedule.episodeNumber, latestBeforeSchedule.animeTitle)) return

            val job = scope.launch(start = CoroutineStart.LAZY) {
                var destinationFile = File("")
                var tempFile = File("")
                var currentRecord = synchronized(downloadStateLock) {
                    val preStartRecord = repository.getRecord(downloadId) ?: return@synchronized null
                    if (preStartRecord.status != DownloadState.QUEUED ||
                        isEpisodeDeleting(preStartRecord.animeId, preStartRecord.episodeNumber, preStartRecord.animeTitle)
                    ) {
                        return@synchronized null
                    }

                    destinationFile = if (preStartRecord.filePath.isNotBlank()) {
                        File(preStartRecord.filePath)
                    } else {
                        val isHls = preStartRecord.resolvedMediaUrl.contains(".m3u8", ignoreCase = true) ||
                            preStartRecord.sourceUrl.contains(".m3u8", ignoreCase = true)
                        DownloadStorage.getDestinationFile(
                            context = context,
                            animeTitle = preStartRecord.animeTitle,
                            episodeNumber = preStartRecord.episodeNumber,
                            extension = if (isHls) "ts" else "mp4",
                            quality = preStartRecord.quality,
                            provider = preStartRecord.provider,
                            audioLabel = preStartRecord.selectedAudioVariantLabel
                        )
                    }

                    tempFile = if (preStartRecord.tempFilePath.isNotBlank()) {
                        File(preStartRecord.tempFilePath)
                    } else {
                        DownloadStorage.getTempFile(context, downloadId, destinationFile)
                    }

                    val initialDiskBytes = if (tempFile.exists() && tempFile.isFile) {
                        tempFile.length()
                    } else {
                        0L
                    }

                    preStartRecord.copy(
                        status = DownloadState.DOWNLOADING,
                        filePath = destinationFile.absolutePath,
                        tempFilePath = tempFile.absolutePath,
                        downloadedBytes = initialDiskBytes,
                        speedBytesPerSec = 0L,
                        errorMessage = null,
                        updatedAt = System.currentTimeMillis()
                    ).also { updated ->
                        repository.saveOrUpdate(updated)
                    }
                } ?: return@launch
                notificationManager.showManagedProgress(
                    record = currentRecord,
                    force = true,
                    activeTaskCount = activeVideoTaskCount()
                )

            try {
                if (!DownloadStorage.hasEnoughStorage(context)) {
                    throw IllegalStateException("Insufficient storage space to download episode.")
                }

                val streamClient = networkManager.getOkHttpClient(TrafficPurpose.STREAM)
                val aniCli = getAniCliService()

                val baseStream = PlaybackStream(
                    url = currentRecord.resolvedMediaUrl.ifBlank { currentRecord.sourceUrl },
                    quality = currentRecord.quality,
                    headers = currentRecord.headers,
                    selectedAudioVariant = if (
                        currentRecord.selectedAudioUri.isNotBlank() ||
                        !currentRecord.selectedAudioVariantId.equals("sub", ignoreCase = true)
                    ) {
                        com.example.data.models.AudioVariantOption(
                            id = currentRecord.selectedAudioVariantId,
                            label = currentRecord.selectedAudioVariantLabel,
                            shortLabel = currentRecord.selectedAudioVariantLabel,
                            isSub = currentRecord.selectedAudioVariantId.equals("sub", ignoreCase = true),
                            audioUri = currentRecord.selectedAudioUri
                        )
                    } else {
                        null
                    }
                )

                // 1. Download subtitle first if selected (and not None), reusing existing valid subtitle on resume
                var savedSubtitlePath = ""
                if (currentRecord.selectedSubtitleLang != "none" &&
                    currentRecord.selectedSubtitleUrl.isNotBlank() &&
                    currentRecord.subtitleFilePath.isNotBlank()
                ) {
                    val subFile = File(currentRecord.subtitleFilePath)
                    val subOpt = DownloadSubtitleOption(
                        language = currentRecord.selectedSubtitleLang,
                        label = currentRecord.selectedSubtitleLabel,
                        url = currentRecord.selectedSubtitleUrl,
                        isNone = false,
                        isAiTranslated = currentRecord.selectedSubtitleUrl.startsWith("file:") ||
                            currentRecord.selectedSubtitleLabel.startsWith("✨") ||
                            currentRecord.selectedSubtitleLabel.contains("(AI)", ignoreCase = true)
                    )
                    if (isValidLocalFile(subFile)) {
                        savedSubtitlePath = subFile.absolutePath
                        repository.recordDownloadedSubtitle(
                            animeId = currentRecord.animeId,
                            animeTitle = currentRecord.animeTitle,
                            episodeNumber = currentRecord.episodeNumber,
                            subtitleOption = subOpt,
                            subtitleFile = subFile,
                            sourceUrl = currentRecord.sourceUrl,
                            headers = currentRecord.headers,
                            availableSubtitles = currentRecord.parseAvailableSubtitles(),
                            availableQualities = currentRecord.parseAvailableQualities()
                        )
                    } else {
                        notificationManager.showManagedProgress(
                            record = currentRecord,
                            activePhase = DownloadNotificationManager.PHASE_SUBTITLE,
                            force = true,
                            activeTaskCount = activeVideoTaskCount()
                        )
                        val subRes = aniCli.downloadSubtitle(
                            subtitleOption = subOpt,
                            headers = currentRecord.headers,
                            destinationSubFile = subFile,
                            streamClient = streamClient,
                            scopedMediaFetcher = miruroScopedMediaFetcher()
                        )
                        val downloadedSub = subRes.getOrNull()
                        if (isEpisodeDeleting(currentRecord.animeId, currentRecord.episodeNumber, currentRecord.animeTitle)) {
                            if (downloadedSub != null && downloadedSub.exists()) downloadedSub.delete()
                            throw CancellationException("Episode deletion started during subtitle download.")
                        }
                        if (downloadedSub != null && isValidLocalFile(downloadedSub)) {
                            savedSubtitlePath = downloadedSub.absolutePath
                            repository.recordDownloadedSubtitle(
                                animeId = currentRecord.animeId,
                                animeTitle = currentRecord.animeTitle,
                                episodeNumber = currentRecord.episodeNumber,
                                subtitleOption = subOpt,
                                subtitleFile = downloadedSub,
                                sourceUrl = currentRecord.sourceUrl,
                                headers = currentRecord.headers,
                                availableSubtitles = currentRecord.parseAvailableSubtitles(),
                                availableQualities = currentRecord.parseAvailableQualities()
                            )
                        }
                    }
                }

                // Precompute deletion lock keys once instead of sanitizing strings on every hot-loop chunk
                val lockKey1 = episodeLockKey(currentRecord.animeId, currentRecord.episodeNumber)
                val lockKey2 = if (currentRecord.animeTitle.isNotBlank()) {
                    episodeTitleLockKey(currentRecord.animeTitle, currentRecord.episodeNumber)
                } else {
                    ""
                }
                fun isCurrentEpisodeDeleting(): Boolean {
                    return deletingEpisodes.contains(lockKey1) ||
                        (lockKey2.isNotBlank() && deletingEpisodes.contains(lockKey2))
                }

                var lastUiUpdateMs = 0L
                var lastDiskPersistMs = 0L

                // 2. Execute ani-cli's download() function for HLS (.m3u8) or direct media (.mp4)
                val result = aniCli.download(
                    stream = baseStream,
                    selectedQuality = currentRecord.quality,
                    destinationFile = destinationFile,
                    tempFile = tempFile,
                    streamClient = streamClient,
                    isPaused = {
                        val rec = repository.getRecordFast(downloadId)
                        rec?.status == DownloadState.PAUSED
                    },
                    isCancelled = {
                        val rec = repository.getRecordFast(downloadId)
                        rec == null ||
                            rec.status == DownloadState.CANCELED ||
                            isCurrentEpisodeDeleting()
                    },
                    onProgress = { downloadedBytes, totalBytes, downloadedSegments, totalSegments, speedBytesPerSec, etaSeconds ->
                        if (!isActive) return@download
                        val latest = repository.getRecordFast(downloadId) ?: return@download
                        if (latest.status == DownloadState.PAUSED ||
                            latest.status == DownloadState.CANCELED ||
                            isCurrentEpisodeDeleting()
                        ) {
                            return@download
                        }
                        val now = System.currentTimeMillis()
                        val isCompletionProgress = (totalBytes > 0L && downloadedBytes >= totalBytes) ||
                            (totalSegments > 0 && downloadedSegments >= totalSegments)
                        if (lastUiUpdateMs != 0L && !isCompletionProgress && (now - lastUiUpdateMs) < 350L) {
                            return@download
                        }
                        lastUiUpdateMs = now
                        val shouldPersistToDisk = isCompletionProgress || (now - lastDiskPersistMs) >= 2000L
                        if (shouldPersistToDisk) {
                            lastDiskPersistMs = now
                        }

                        val mediaType = if (totalSegments > 0 || baseStream.url.contains(".m3u8", ignoreCase = true)) {
                            MediaSourceType.HLS_SEGMENTED
                        } else {
                            MediaSourceType.DIRECT_MEDIA
                        }
                        currentRecord = currentRecord.copy(
                            status = DownloadState.DOWNLOADING,
                            downloadedBytes = downloadedBytes,
                            totalBytes = totalBytes,
                            totalSegments = totalSegments,
                            downloadedSegments = downloadedSegments,
                            speedBytesPerSec = speedBytesPerSec,
                            etaSeconds = etaSeconds,
                            mediaType = mediaType,
                            updatedAt = now
                        )
                        notificationManager.showManagedProgress(
                            record = currentRecord,
                            activePhase = DownloadNotificationManager.PHASE_VIDEO,
                            activeTaskCount = activeVideoTaskCount()
                        )
                        repository.saveOrUpdate(currentRecord, persistToDisk = shouldPersistToDisk)
                    },
                    scopedMediaFetcher = miruroScopedMediaFetcher()
                )

                val finalFile = result.getOrElse { throw it }

                // Verify task was not paused, cancelled, or deleted right as finalization completed
                val postDownloadState = repository.getRecord(downloadId)?.status
                if (postDownloadState == null ||
                    postDownloadState == DownloadState.CANCELED ||
                    isEpisodeDeleting(currentRecord.animeId, currentRecord.episodeNumber, currentRecord.animeTitle)
                ) {
                    if (finalFile.exists()) finalFile.delete()
                    notificationManager.cancel(downloadId)
                    return@launch
                }
                if (postDownloadState == DownloadState.PAUSED) {
                    return@launch
                }

                notificationManager.showManagedProgress(
                    record = currentRecord,
                    activePhase = DownloadNotificationManager.PHASE_FINALIZING,
                    isFinalizing = true,
                    force = true,
                    activeTaskCount = activeVideoTaskCount()
                )

                if (!isValidLocalFile(finalFile)) {
                    throw IllegalStateException("Finalized media file failed validation: ${finalFile.absolutePath}")
                }

                // Update subtitlesJson if we saved a local subtitle file so offline playback uses file://
                val updatedSubsJson = if (savedSubtitlePath.isNotBlank()) {
                    val localSubFile = File(savedSubtitlePath)
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("language", currentRecord.selectedSubtitleLang)
                                put("label", currentRecord.selectedSubtitleLabel)
                                put("url", localSubFile.toURI().toString())
                                put("isDefault", true)
                            }
                        )
                    }.toString()
                } else if (currentRecord.selectedSubtitleLang == "none") {
                    "[]"
                } else {
                    currentRecord.subtitlesJson
                }

                val isHls = finalFile.extension.equals("ts", ignoreCase = true)
                val completedRecord = currentRecord.copy(
                    status = DownloadState.COMPLETED,
                    downloadedBytes = finalFile.length(),
                    totalBytes = finalFile.length(),
                    filePath = finalFile.absolutePath,
                    subtitleFilePath = savedSubtitlePath,
                    subtitlesJson = updatedSubsJson,
                    mediaType = if (isHls) MediaSourceType.HLS_SEGMENTED else MediaSourceType.DIRECT_MEDIA,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis()
                )
                repository.saveOrUpdate(completedRecord)
                DownloadStorage.scanFile(
                    context,
                    finalFile,
                    if (isHls) "video/mp2t" else "video/mp4"
                )
                notificationManager.showCompleted(completedRecord)
                Log.d(TAG, "Download completed via ani-cli: ${finalFile.absolutePath} (${finalFile.length()} bytes)")
            } catch (pe: AniCliService.DownloadPausedException) {
                Log.d(TAG, "Download paused cleanly: $downloadId (${pe.message})")
                val latest = repository.getRecord(downloadId)
                if (latest != null && latest.status == DownloadState.PAUSED) {
                    val diskBytes = if (tempFile.exists()) maxOf(latest.downloadedBytes, tempFile.length()) else latest.downloadedBytes
                    val updatedPaused = latest.copy(
                        downloadedBytes = diskBytes,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAt = System.currentTimeMillis()
                    )
                    repository.saveOrUpdate(updatedPaused)
                    notificationManager.showPaused(updatedPaused)
                }
            } catch (ce: CancellationException) {
                Log.d(TAG, "Download job cancelled for $downloadId")
                val latest = repository.getRecord(downloadId)
                if (latest != null && latest.status == DownloadState.PAUSED) {
                    val diskBytes = if (tempFile.exists()) maxOf(latest.downloadedBytes, tempFile.length()) else latest.downloadedBytes
                    val updatedPaused = latest.copy(
                        downloadedBytes = diskBytes,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAt = System.currentTimeMillis()
                    )
                    repository.saveOrUpdate(updatedPaused)
                    notificationManager.showPaused(updatedPaused)
                } else if (latest == null ||
                    latest.status == DownloadState.CANCELED ||
                    isEpisodeDeleting(currentRecord.animeId, currentRecord.episodeNumber, currentRecord.animeTitle)
                ) {
                    val mf = DownloadStorage.getMetaFile(tempFile)
                    if (mf.exists()) mf.delete()
                    if (tempFile.exists()) tempFile.delete()
                    notificationManager.cancel(downloadId)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Download failed for $downloadId: ${e.message}", e)
                val latest = repository.getRecord(downloadId)
                if (latest != null &&
                    latest.status != DownloadState.PAUSED &&
                    latest.status != DownloadState.CANCELED &&
                    !isEpisodeDeleting(currentRecord.animeId, currentRecord.episodeNumber, currentRecord.animeTitle)
                ) {
                    val preservedDiskBytes = if (tempFile.exists()) maxOf(currentRecord.downloadedBytes, tempFile.length()) else currentRecord.downloadedBytes
                    val failedRecord = currentRecord.copy(
                        status = DownloadState.FAILED,
                        downloadedBytes = preservedDiskBytes,
                        errorMessage = e.message ?: "Network error during download",
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAt = System.currentTimeMillis()
                    )
                    repository.saveOrUpdate(failedRecord)
                    notificationManager.showFailed(failedRecord)
                }
            } finally {
                activeJobs.remove(downloadId)
                processQueue()
            }
        }
        activeJobs[downloadId] = job
        job.start()
        }
    }

    /**
     * Resolves local playback stream if episode has been downloaded and verified on disk.
     * Returns null if not downloaded or if the local file was deleted externally.
     */
    fun getLocalPlaybackStream(
        animeId: String,
        episodeNumber: String,
        requestedAudioVariant: com.example.data.models.AudioVariantOption? = null
    ): PlaybackStream? {
        val records = repository.getRecordsForEpisode(animeId, episodeNumber)
        val completedRecords = records.filter { it.status == DownloadState.COMPLETED }
        val record = if (requestedAudioVariant != null) {
            if (requestedAudioVariant.isSub) {
                completedRecords.firstOrNull { rec ->
                    EpisodeLocalInventory.extractDubQualifier(rec.quality) == null &&
                        rec.selectedAudioVariantId.equals("sub", ignoreCase = true)
                }
            } else {
                val targetToken = EpisodeLocalInventory.normalizeDubToken(
                    requestedAudioVariant.shortLabel.ifBlank { requestedAudioVariant.label }
                )
                val idToken = EpisodeLocalInventory.normalizeDubToken(
                    requestedAudioVariant.id.removePrefix("dub:").removePrefix("dub_")
                )
                completedRecords.firstOrNull { rec ->
                    val recDub = EpisodeLocalInventory.extractDubQualifier(rec.quality)
                    val recToken = recDub?.let { EpisodeLocalInventory.normalizeDubToken(it) }.orEmpty()
                    val recLabelToken = EpisodeLocalInventory.normalizeDubToken(rec.selectedAudioVariantLabel)
                    rec.selectedAudioVariantId.equals(requestedAudioVariant.id, ignoreCase = true) ||
                        (targetToken.isNotBlank() && (recToken == targetToken || recLabelToken == targetToken)) ||
                        (idToken.isNotBlank() && (recToken == idToken || recLabelToken == idToken))
                }
            }
        } else {
            completedRecords.firstOrNull() ?: records.firstOrNull()
        } ?: return null

        return buildLocalPlaybackStreamFromRecord(record, requestedAudioVariant)
    }

    sealed class OfflinePlaybackLaunchResult {
        data class Ready(
            val record: DownloadRecord,
            val stream: PlaybackStream,
            val baseQualityLabel: String,
            val preferredSubtitleLabel: String?,
            val availableOfflineAudioVariants: List<com.example.data.models.AudioVariantOption>
        ) : OfflinePlaybackLaunchResult()

        data class Unavailable(val reason: String) : OfflinePlaybackLaunchResult()
    }

    /**
     * Resolves an exact [DownloadRecord] selected from Download Manager for offline playback.
     * Never falls back to streaming when the local file is missing, deleted, incomplete, or invalid.
     */
    fun resolveOfflinePlaybackForRecord(downloadId: String): OfflinePlaybackLaunchResult {
        val record = repository.getRecord(downloadId)
            ?: return OfflinePlaybackLaunchResult.Unavailable("Download entry was not found.")
        if (record.status != DownloadState.COMPLETED) {
            return OfflinePlaybackLaunchResult.Unavailable(
                "This episode is not finished downloading yet (status: ${record.status.name.lowercase()})."
            )
        }
        val file = if (record.filePath.isNotBlank()) File(record.filePath) else null
        if (file == null || !isValidLocalFile(file)) {
            repository.saveOrUpdate(
                record.copy(
                    status = DownloadState.MISSING,
                    errorMessage = "Downloaded media file was moved, deleted, or is incomplete."
                )
            )
            return OfflinePlaybackLaunchResult.Unavailable(
                "Downloaded file is missing or incomplete. Please re-download to play offline."
            )
        }

        val stream = buildLocalPlaybackStreamFromRecord(record, requestedAudioVariant = null)
            ?: return OfflinePlaybackLaunchResult.Unavailable(
                "Could not open the downloaded file for offline playback."
            )

        val allOfflineVariants = buildAvailableOfflineAudioVariants(record.animeId, record.episodeNumber)
        val mergedVariants = if (allOfflineVariants.isNotEmpty()) {
            allOfflineVariants
        } else {
            listOfNotNull(stream.selectedAudioVariant)
        }
        val baseQualityHeight = EpisodeLocalInventory.extractHeight(record.quality)
        val baseQualityLabel = if (baseQualityHeight > 0) {
            "${baseQualityHeight}p"
        } else {
            val cleaned = EpisodeLocalInventory.normalizeQualityLabel(record.quality)
            if (cleaned.startsWith("Auto", ignoreCase = true)) "Auto" else cleaned.substringBefore(" (").trim().ifBlank { "Auto" }
        }
        val prefSub = when {
            record.selectedSubtitleLang.equals("none", ignoreCase = true) -> "Off"
            record.selectedSubtitleLabel.isNotBlank() && !record.selectedSubtitleLabel.equals("None", ignoreCase = true) ->
                record.selectedSubtitleLabel
            else -> null
        }

        return OfflinePlaybackLaunchResult.Ready(
            record = record,
            stream = stream.copy(availableAudioVariants = mergedVariants),
            baseQualityLabel = baseQualityLabel,
            preferredSubtitleLabel = prefSub,
            availableOfflineAudioVariants = mergedVariants
        )
    }

    fun buildAvailableOfflineAudioVariants(
        animeId: String,
        episodeNumber: String
    ): List<com.example.data.models.AudioVariantOption> {
        val completed = repository.getRecordsForEpisode(animeId, episodeNumber)
            .filter { it.status == DownloadState.COMPLETED && it.filePath.isNotBlank() && isValidLocalFile(File(it.filePath)) }
        val result = mutableListOf<com.example.data.models.AudioVariantOption>()
        for (rec in completed) {
            val variant = deriveAudioVariantFromRecord(rec)
            if (result.none { it.id.equals(variant.id, ignoreCase = true) }) {
                result.add(variant)
            }
        }
        return result
    }

    private fun deriveAudioVariantFromRecord(record: DownloadRecord): com.example.data.models.AudioVariantOption {
        val dubQualifier = EpisodeLocalInventory.extractDubQualifier(record.quality)
        return if (dubQualifier != null || !record.selectedAudioVariantId.equals("sub", ignoreCase = true)) {
            val label = record.selectedAudioVariantLabel.takeIf {
                it.isNotBlank() && !it.equals("Sub (Original)", ignoreCase = true)
            } ?: (dubQualifier ?: "Dub")
            val shortLabel = dubQualifier ?: label
            com.example.data.models.AudioVariantOption(
                id = record.selectedAudioVariantId.takeIf {
                    it.isNotBlank() && !it.equals("sub", ignoreCase = true)
                } ?: "dub:${EpisodeLocalInventory.normalizeDubToken(shortLabel).replace(' ', '_')}",
                label = label,
                shortLabel = shortLabel,
                isSub = false,
                serverMode = "dub",
                audioUri = record.selectedAudioUri
            )
        } else {
            com.example.data.models.AudioVariantOption.SUB_ORIGINAL
        }
    }

    private fun buildLocalPlaybackStreamFromRecord(
        record: DownloadRecord,
        requestedAudioVariant: com.example.data.models.AudioVariantOption?
    ): PlaybackStream? {
        if (record.status != DownloadState.COMPLETED) return null
        val file = File(record.filePath)
        if (!isValidLocalFile(file)) {
            repository.saveOrUpdate(record.copy(status = DownloadState.MISSING))
            return null
        }

        val subs = mutableListOf<SubtitleTrack>()
        // If user explicitly chose None, do not attach any subtitles
        if (record.selectedSubtitleLang != "none" || record.subtitlesJson != "[]") {
            if (record.subtitleFilePath.isNotBlank()) {
                val subFile = File(record.subtitleFilePath)
                if (isValidLocalFile(subFile)) {
                    val lang = record.selectedSubtitleLang.ifBlank { "en" }
                    val label = record.selectedSubtitleLabel.ifBlank { subFile.nameWithoutExtension }
                    subs.add(
                        SubtitleTrack(
                            language = lang,
                            label = label,
                            url = subFile.toURI().toString(),
                            isDefault = true
                        )
                    )
                }
            }

            if (subs.isEmpty()) {
                try {
                    val arr = JSONArray(record.subtitlesJson)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val subUrl = obj.optString("url")
                        if (subUrl.isNotBlank()) {
                            subs.add(
                                SubtitleTrack(
                                    language = obj.optString("language"),
                                    label = obj.optString("label"),
                                    url = subUrl,
                                    isDefault = obj.optBoolean("isDefault", false)
                                )
                            )
                        }
                    }
                } catch (_: Exception) {
                }
            }

            // Also include any additional local subtitles in <Episode>/Subtitles/
            if (record.animeTitle.isNotBlank()) {
                val subDir = DownloadStorage.getEpisodeSubtitlesDirectory(
                    context = context,
                    animeTitle = record.animeTitle,
                    episodeNumber = record.episodeNumber,
                    createIfMissing = false
                )
                if (subDir.exists() && subDir.isDirectory) {
                    val subFiles = subDir.listFiles()?.filter { isValidLocalFile(it) }.orEmpty()
                    for (sf in subFiles) {
                        val sfUri = sf.toURI().toString()
                        val sfLabel = sf.nameWithoutExtension
                        if (subs.none { it.url == sfUri || it.label.equals(sfLabel, ignoreCase = true) }) {
                            subs.add(
                                SubtitleTrack(
                                    language = DownloadStorage.inferLanguageCodeFromSubtitleName(sfLabel),
                                    label = sfLabel,
                                    url = sfUri,
                                    isDefault = subs.isEmpty()
                                )
                            )
                        }
                    }
                }
            }
        }

        val resolvedVariant = requestedAudioVariant ?: deriveAudioVariantFromRecord(record)

        return PlaybackStream(
            url = file.toURI().toString(),
            quality = "${record.quality} (Offline)",
            headers = emptyMap(),
            subtitles = subs,
            selectedAudioVariant = resolvedVariant
        )
    }

    /**
     * Checks whether a local file exists, is non-empty, is not an incomplete (.part/.tmp/.meta) file,
     * and is not an HTML/JSON error payload.
     */
    fun isValidLocalFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return false
        val nameLower = file.name.lowercase()
        if (nameLower.endsWith(".part") || nameLower.endsWith(".tmp") || nameLower.endsWith(".meta")) {
            return false
        }
        return try {
            val headerLen = minOf(file.length(), 256L).toInt()
            val headerBytes = ByteArray(headerLen)
            file.inputStream().use { it.read(headerBytes) }
            val headerStr = String(headerBytes, Charsets.UTF_8).trimStart().lowercase()
            !headerStr.startsWith("<!doctype html") &&
                !headerStr.startsWith("<html") &&
                !headerStr.startsWith("{\"error\"")
        } catch (_: Exception) {
            file.length() > 0L
        }
    }

    /**
     * Responsibility 2: Builds the verified local download inventory for an episode.
     * Tracks video quality files and subtitle files independently from repository records,
     * independent subtitle metadata, and the episode's `Videos/` and `Subtitles/` directories on disk.
     */
    fun getEpisodeLocalInventory(
        animeId: String,
        episodeNumber: String,
        animeTitle: String = ""
    ): EpisodeLocalInventory {
        val records = repository.getRecordsForEpisode(animeId, episodeNumber)
        val epMeta = repository.getEpisodeMetadata(animeId, episodeNumber)
        val fallbackAnimeTitle = animeTitle.takeIf { it.isNotBlank() }
            ?: epMeta?.animeTitle?.takeIf { it.isNotBlank() }
            ?: records.firstOrNull { it.animeTitle.isNotBlank() }?.animeTitle
            ?: repository.findAnimeTitleForId(animeId)
            ?: ""

        if (records.isEmpty() && epMeta == null && fallbackAnimeTitle.isBlank()) {
            return EpisodeLocalInventory(animeId = animeId, episodeNumber = episodeNumber)
        }

        val localVideoByQuality = LinkedHashMap<String, File>()
        var defaultLocalQuality: String? = null
        var defaultLocalVideoFile: File? = null
        val localSubtitleFilesByLabel = LinkedHashMap<String, File>()
        val localSubtitleFilesByLang = LinkedHashMap<String, File>()
        var hadCompletedRecordWithNoneSubtitle = false
        var onlineSourceUrl = ""
        var onlineHeaders: Map<String, String> = emptyMap()
        val knownOnlineSubtitles = mutableListOf<SubtitleTrack>()
        val knownOnlineQualities = mutableListOf<QualityOption>()

        fun registerSubtitleFile(label: String, language: String, subFile: File) {
            if (!isValidLocalFile(subFile)) return
            val rawKey = label.trim().lowercase()
            if (rawKey.isNotBlank() && rawKey != "none") {
                localSubtitleFilesByLabel.putIfAbsent(rawKey, subFile)
            }
            val cleanKey = label.replace("✨", "").trim().lowercase()
            if (cleanKey.isNotBlank() && cleanKey != "none") {
                localSubtitleFilesByLabel.putIfAbsent(cleanKey, subFile)
            }
            val langKey = language.trim().lowercase()
            val isAi = label.startsWith("✨") || label.contains("(AI)", ignoreCase = true)
            if (langKey.isNotBlank() && langKey != "none" && langKey != "und" && !isAi) {
                localSubtitleFilesByLang.putIfAbsent(langKey, subFile)
            }
        }

        for (rec in records) {
            if (onlineSourceUrl.isBlank() && rec.sourceUrl.startsWith("http", ignoreCase = true)) {
                onlineSourceUrl = rec.sourceUrl
            }
            if (onlineHeaders.isEmpty() && rec.headers.isNotEmpty()) {
                onlineHeaders = rec.headers
            }

            // 1. Video check (strictly requires COMPLETED state + valid file on disk)
            if (rec.status == DownloadState.COMPLETED) {
                val videoFile = if (rec.filePath.isNotBlank()) File(rec.filePath) else null
                if (videoFile != null && isValidLocalFile(videoFile)) {
                    val normQuality = EpisodeLocalInventory.normalizeQualityLabel(rec.quality)
                    localVideoByQuality.putIfAbsent(normQuality, videoFile)
                    if (defaultLocalVideoFile == null) {
                        defaultLocalQuality = normQuality
                        defaultLocalVideoFile = videoFile
                    }
                    if (rec.selectedSubtitleLang.equals("none", ignoreCase = true) && rec.subtitleFilePath.isBlank()) {
                        hadCompletedRecordWithNoneSubtitle = true
                    }
                } else {
                    repository.saveOrUpdate(rec.copy(status = DownloadState.MISSING))
                }
            }

            // 2. Subtitle check (independent of whether video is completed, requires valid local subtitle file on disk)
            if (!rec.selectedSubtitleLang.equals("none", ignoreCase = true) && rec.subtitleFilePath.isNotBlank()) {
                val subFile = File(rec.subtitleFilePath)
                registerSubtitleFile(rec.selectedSubtitleLabel, rec.selectedSubtitleLang, subFile)
            }

            // Inspect subtitlesJson: local file:// entries vs online http(s):// entries
            for (sub in rec.parseSubtitles()) {
                if (sub.url.startsWith("file:")) {
                    val subFile = runCatching { File(java.net.URI(sub.url)) }.getOrNull()
                        ?: File(sub.url.removePrefix("file://").removePrefix("file:"))
                    registerSubtitleFile(sub.label, sub.language, subFile)
                } else if (sub.url.startsWith("http", ignoreCase = true)) {
                    if (knownOnlineSubtitles.none { it.label.equals(sub.label, ignoreCase = true) && it.language.equals(sub.language, ignoreCase = true) }) {
                        knownOnlineSubtitles.add(sub)
                    }
                }
            }

            // Collect available online subtitles saved at enqueue time
            for (sub in rec.parseAvailableSubtitles()) {
                if (sub.url.startsWith("http", ignoreCase = true)) {
                    if (knownOnlineSubtitles.none { it.label.equals(sub.label, ignoreCase = true) && it.language.equals(sub.language, ignoreCase = true) }) {
                        knownOnlineSubtitles.add(sub)
                    }
                }
            }

            // Collect available online qualities saved at enqueue time
            for (q in rec.parseAvailableQualities()) {
                if (!q.isNone && !QualityOption.isNoneQuality(q.label)) {
                    if (knownOnlineQualities.none { it.label.equals(q.label, ignoreCase = true) && it.height == q.height }) {
                        knownOnlineQualities.add(q)
                    }
                }
            }
        }

        // 3. Incorporate independent episode/subtitle metadata from DownloadRepository
        if (epMeta != null) {
            if (onlineSourceUrl.isBlank() && epMeta.sourceUrl.startsWith("http", ignoreCase = true)) {
                onlineSourceUrl = epMeta.sourceUrl
            }
            if (onlineHeaders.isEmpty() && epMeta.headers.isNotEmpty()) {
                onlineHeaders = epMeta.headers
            }
            for (entry in epMeta.downloadedSubtitles) {
                if (entry.filePath.isNotBlank()) {
                    registerSubtitleFile(entry.label, entry.language, File(entry.filePath))
                }
            }
            try {
                val subArr = JSONArray(epMeta.availableSubtitlesJson)
                for (i in 0 until subArr.length()) {
                    val obj = subArr.optJSONObject(i) ?: continue
                    val sUrl = obj.optString("url")
                    if (sUrl.startsWith("http", ignoreCase = true)) {
                        val sTrack = SubtitleTrack(
                            language = obj.optString("language"),
                            label = obj.optString("label"),
                            url = sUrl,
                            isDefault = obj.optBoolean("isDefault", false)
                        )
                        if (knownOnlineSubtitles.none { it.label.equals(sTrack.label, ignoreCase = true) && it.language.equals(sTrack.language, ignoreCase = true) }) {
                            knownOnlineSubtitles.add(sTrack)
                        }
                    }
                }
            } catch (_: Exception) {
            }
            try {
                val qArr = JSONArray(epMeta.availableQualitiesJson)
                for (i in 0 until qArr.length()) {
                    val obj = qArr.optJSONObject(i) ?: continue
                    val qOpt = QualityOption(
                        label = obj.optString("label", "Auto"),
                        resolution = obj.optString("resolution", ""),
                        height = obj.optInt("height", 0),
                        bandwidth = obj.optLong("bandwidth", 0L),
                        streamUrl = obj.optString("streamUrl", ""),
                        isMasterVariant = obj.optBoolean("isMasterVariant", false)
                    )
                    if (!QualityOption.isNoneQuality(qOpt.label)) {
                        if (knownOnlineQualities.none { it.label.equals(qOpt.label, ignoreCase = true) && it.height == qOpt.height }) {
                            knownOnlineQualities.add(qOpt)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        // 4. Also scan the episode's Videos/ and Subtitles/ directories on disk if they exist
        val missingQualities = records.filter {
            it.status == DownloadState.MISSING ||
                (it.status == DownloadState.COMPLETED && (it.filePath.isBlank() || !isValidLocalFile(File(it.filePath))))
        }.map { EpisodeLocalInventory.normalizeQualityLabel(it.quality) }.toSet()

        if (fallbackAnimeTitle.isNotBlank()) {
            val videosDir = DownloadStorage.getEpisodeVideosDirectory(
                context = context,
                animeTitle = fallbackAnimeTitle,
                episodeNumber = episodeNumber,
                createIfMissing = false
            )
            if (videosDir.exists() && videosDir.isDirectory) {
                val videoFiles = videosDir.listFiles()?.filter { isValidLocalFile(it) }.orEmpty()
                for (vf in videoFiles) {
                    val normQuality = EpisodeLocalInventory.normalizeQualityLabel(vf.nameWithoutExtension)
                    if (normQuality !in missingQualities) {
                        localVideoByQuality.putIfAbsent(normQuality, vf)
                        if (defaultLocalVideoFile == null) {
                            defaultLocalQuality = normQuality
                            defaultLocalVideoFile = vf
                        }
                    }
                }
            }

            val subtitlesDir = DownloadStorage.getEpisodeSubtitlesDirectory(
                context = context,
                animeTitle = fallbackAnimeTitle,
                episodeNumber = episodeNumber,
                createIfMissing = false
            )
            if (subtitlesDir.exists() && subtitlesDir.isDirectory) {
                val subFiles = subtitlesDir.listFiles()?.filter { isValidLocalFile(it) }.orEmpty()
                for (sf in subFiles) {
                    val stem = sf.nameWithoutExtension.trim()
                    val inferredLang = DownloadStorage.inferLanguageCodeFromSubtitleName(stem)
                    registerSubtitleFile(stem, inferredLang, sf)
                }
            }
        }

        val explicitlySelectedNoneSubtitle = hadCompletedRecordWithNoneSubtitle && localSubtitleFilesByLabel.isEmpty()

        return EpisodeLocalInventory(
            animeId = animeId,
            episodeNumber = episodeNumber,
            localVideoByQuality = localVideoByQuality,
            defaultLocalQuality = defaultLocalQuality,
            defaultLocalVideoFile = defaultLocalVideoFile,
            localSubtitleFilesByLabel = localSubtitleFilesByLabel,
            localSubtitleFilesByLang = localSubtitleFilesByLang,
            explicitlySelectedNoneSubtitle = explicitlySelectedNoneSubtitle,
            onlineSourceUrl = onlineSourceUrl,
            onlineHeaders = onlineHeaders,
            knownOnlineSubtitles = knownOnlineSubtitles,
            knownOnlineQualities = knownOnlineQualities
        )
    }

    /**
     * Separates:
     * 1. Available options (all online qualities and subtitles + cached AI subtitles + downloaded local options),
     * 2. Local download inventory (which specific video qualities and subtitles exist locally and are valid),
     * 3. Playback source resolution (whether the selected quality or subtitle loads from file:// or http(s)://).
     */
    fun resolvePlaybackSession(
        animeId: String,
        episodeNumber: String,
        onlineStream: PlaybackStream? = null,
        availableOnlineQualities: List<QualityOption> = emptyList(),
        discoveredVideoHeights: Set<Int> = emptySet(),
        cachedAiSubtitles: List<SubtitleTrack> = emptyList(),
        requestedQuality: String? = null,
        requestedSubtitleLabel: String? = null,
        animeTitle: String = "",
        preferredLocalFilePath: String? = null,
        forceOfflineOnly: Boolean = false
    ): PlaybackSessionResolution {
        val inventory = getEpisodeLocalInventory(animeId, episodeNumber, animeTitle)
        val explicitPreferredFile = preferredLocalFilePath
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { isValidLocalFile(it) }
        val explicitPreferredRecord = explicitPreferredFile?.let { prefFile ->
            repository.getRecordsForEpisode(animeId, episodeNumber).firstOrNull {
                it.status == DownloadState.COMPLETED && it.filePath == prefFile.absolutePath
            }
        }
        val explicitPreferredHeight = when {
            explicitPreferredRecord != null -> EpisodeLocalInventory.extractHeight(explicitPreferredRecord.quality)
            explicitPreferredFile != null -> EpisodeLocalInventory.extractHeight(explicitPreferredFile.nameWithoutExtension)
            else -> 0
        }
        val explicitPreferredLabel = if (explicitPreferredHeight > 0) "${explicitPreferredHeight}p" else "Auto"

        val streamOnlineUrl = onlineStream?.url?.takeIf { it.startsWith("http", ignoreCase = true) }.orEmpty()
        val effectiveOnlineUrl = streamOnlineUrl.ifBlank { inventory.onlineSourceUrl }
        val effectiveHeaders = if (!onlineStream?.headers.isNullOrEmpty()) {
            onlineStream!!.headers
        } else {
            inventory.onlineHeaders
        }

        // Merge online quality metadata
        val mergedOnlineQualities = mutableListOf<QualityOption>()
        for (q in availableOnlineQualities + inventory.knownOnlineQualities) {
            val h = if (q.height > 0) q.height else EpisodeLocalInventory.extractHeight(q.label)
            if (mergedOnlineQualities.none { (if (it.height > 0) it.height else EpisodeLocalInventory.extractHeight(it.label)) == h && it.label == q.label }) {
                mergedOnlineQualities.add(if (q.height > 0) q else q.copy(height = h))
            }
        }

        val explicitOnlineHeights = (
            mergedOnlineQualities.map { it.height }.filter { it > 0 } +
                discoveredVideoHeights.filter { it > 0 }
            ).toSet()

        val baseOnlineHeights = if (explicitOnlineHeights.isNotEmpty()) {
            explicitOnlineHeights
        } else {
            setOf(1080, 720, 480, 360)
        }

        val localHeights = (
            inventory.localVideoByQuality.keys
                .map { EpisodeLocalInventory.extractHeight(it) }
                .filter { it > 0 } +
                listOfNotNull(explicitPreferredHeight.takeIf { it > 0 })
            ).toSet()

        val allHeights = (baseOnlineHeights + localHeights).sortedDescending()

        val activeAudioVariant = onlineStream?.selectedAudioVariant
        val isDubVariantActive = activeAudioVariant != null && !activeAudioVariant.isSub
        val hasSeparateAudioTracks = onlineStream?.hasSeparateAudioTracks == true

        // Determine selected quality
        val selectedQualityLabel = if (requestedQuality != null) {
            val baseNorm = EpisodeLocalInventory.normalizeQualityLabel(requestedQuality)
            val stripDub = EpisodeLocalInventory.extractHeight(baseNorm)
            if (stripDub > 0) "${stripDub}p" else if (baseNorm.startsWith("Auto", ignoreCase = true)) "Auto" else baseNorm
        } else if (explicitPreferredFile != null) {
            explicitPreferredLabel
        } else if (isDubVariantActive) {
            val targetToken = EpisodeLocalInventory.normalizeDubToken(
                activeAudioVariant!!.shortLabel.ifBlank { activeAudioVariant.label }
            )
            val idToken = EpisodeLocalInventory.normalizeDubToken(
                activeAudioVariant.id.removePrefix("dub:").removePrefix("dub_")
            )
            val matchingDubEntry = inventory.localVideoByQuality.keys.firstOrNull { key ->
                val qual = EpisodeLocalInventory.extractDubQualifier(key) ?: return@firstOrNull false
                val keyToken = EpisodeLocalInventory.normalizeDubToken(qual)
                keyToken.isNotBlank() && (
                    keyToken == targetToken ||
                        (idToken.isNotBlank() && keyToken == idToken) ||
                        (targetToken.isNotBlank() && (keyToken.startsWith(targetToken) || targetToken.startsWith(keyToken)))
                    )
            }
            if (matchingDubEntry != null) {
                val h = EpisodeLocalInventory.extractHeight(matchingDubEntry)
                if (h > 0) "${h}p" else "Auto"
            } else {
                "Auto"
            }
        } else {
            val defaultLocal = inventory.defaultLocalQuality
            if (defaultLocal != null && EpisodeLocalInventory.extractDubQualifier(defaultLocal) == null) {
                defaultLocal
            } else {
                "Auto"
            }
        }

        val selectedHeight = EpisodeLocalInventory.extractHeight(selectedQualityLabel)
        val matchesPreferredVariant = explicitPreferredRecord == null ||
            activeAudioVariant == null ||
            (activeAudioVariant.isSub && EpisodeLocalInventory.extractDubQualifier(explicitPreferredRecord.quality) == null) ||
            (!activeAudioVariant.isSub && (
                activeAudioVariant.id.equals(explicitPreferredRecord.selectedAudioVariantId, ignoreCase = true) ||
                    EpisodeLocalInventory.normalizeDubToken(
                        EpisodeLocalInventory.extractDubQualifier(explicitPreferredRecord.quality).orEmpty()
                    ) == EpisodeLocalInventory.normalizeDubToken(
                        activeAudioVariant.shortLabel.ifBlank { activeAudioVariant.label }
                    )
                ))
        val explicitFileMatchesSelection = explicitPreferredFile != null &&
            matchesPreferredVariant &&
            selectedQualityLabel == explicitPreferredLabel
        val localVideoFile = when {
            explicitFileMatchesSelection -> explicitPreferredFile
            else -> inventory.getLocalVideoFileForQuality(selectedQualityLabel, selectedHeight, activeAudioVariant)
        }

        val activeVideoUrl: String
        val isPlayingLocalVideo: Boolean
        val videoHeightConstraint: Int

        if (localVideoFile != null) {
            activeVideoUrl = localVideoFile.toURI().toString()
            isPlayingLocalVideo = true
            videoHeightConstraint = 0
        } else if (forceOfflineOnly) {
            // Strictly never silently fall back to streaming when Play Offline was explicitly selected
            if (requestedQuality == null && explicitPreferredFile != null) {
                activeVideoUrl = explicitPreferredFile.toURI().toString()
                isPlayingLocalVideo = true
                videoHeightConstraint = 0
            } else {
                activeVideoUrl = ""
                isPlayingLocalVideo = false
                videoHeightConstraint = selectedHeight
            }
        } else {
            val variantUrl = if (selectedHeight > 0 && !hasSeparateAudioTracks) {
                mergedOnlineQualities.firstOrNull { it.height == selectedHeight && it.streamUrl.startsWith("http", ignoreCase = true) }?.streamUrl
            } else {
                null
            }
            val candidateOnlineUrl = variantUrl?.takeIf { it.isNotBlank() } ?: effectiveOnlineUrl
            if (candidateOnlineUrl.isNotBlank()) {
                activeVideoUrl = candidateOnlineUrl
                isPlayingLocalVideo = false
                videoHeightConstraint = selectedHeight
            } else if (!isDubVariantActive && inventory.defaultLocalVideoFile != null) {
                // Offline fallback if no online URL is reachable
                activeVideoUrl = inventory.defaultLocalVideoFile.toURI().toString()
                isPlayingLocalVideo = true
                videoHeightConstraint = 0
            } else {
                activeVideoUrl = onlineStream?.url.orEmpty()
                isPlayingLocalVideo = activeVideoUrl.startsWith("file:")
                videoHeightConstraint = selectedHeight
            }
        }

        // Build available quality options list (Auto + sorted heights)
        val resolvedQualities = mutableListOf<ResolvedQualityOption>()
        val autoLocalFile = when {
            explicitPreferredFile != null && matchesPreferredVariant && explicitPreferredHeight == 0 -> explicitPreferredFile
            else -> inventory.getLocalVideoFileForQuality("Auto", 0, activeAudioVariant)
        }
        resolvedQualities.add(
            ResolvedQualityOption(
                label = "Auto",
                height = 0,
                isSelected = selectedQualityLabel == "Auto",
                isDownloaded = autoLocalFile != null,
                localFileUrl = autoLocalFile?.toURI()?.toString().orEmpty(),
                onlineStreamUrl = if (forceOfflineOnly) "" else effectiveOnlineUrl
            )
        )
        for (h in allHeights) {
            val qLabel = "${h}p"
            val qLocalFile = when {
                explicitPreferredFile != null && matchesPreferredVariant && explicitPreferredHeight == h -> explicitPreferredFile
                else -> inventory.getLocalVideoFileForQuality(qLabel, h, activeAudioVariant)
            }
            val qVariantUrl = if (forceOfflineOnly) {
                ""
            } else if (hasSeparateAudioTracks) {
                effectiveOnlineUrl
            } else {
                mergedOnlineQualities.firstOrNull { it.height == h && it.streamUrl.startsWith("http", ignoreCase = true) }?.streamUrl
                    ?: effectiveOnlineUrl
            }
            resolvedQualities.add(
                ResolvedQualityOption(
                    label = qLabel,
                    height = h,
                    isSelected = selectedQualityLabel == qLabel,
                    isDownloaded = qLocalFile != null,
                    localFileUrl = qLocalFile?.toURI()?.toString().orEmpty(),
                    onlineStreamUrl = qVariantUrl
                )
            )
        }

        // Build available subtitle options list (AI cached + online source subtitles + downloaded local subtitles)
        val onlineSubsPool = mutableListOf<SubtitleTrack>()
        for (s in onlineStream?.subtitles.orEmpty() + inventory.knownOnlineSubtitles) {
            if (s.url.startsWith("http", ignoreCase = true)) {
                if (onlineSubsPool.none { it.label.equals(s.label, ignoreCase = true) }) {
                    onlineSubsPool.add(s)
                }
            }
        }

        val combinedCandidateSubs = mutableListOf<SubtitleTrack>()
        // 1. Cached AI tracks
        for (aiSub in cachedAiSubtitles) {
            if (combinedCandidateSubs.none { it.label.equals(aiSub.label, ignoreCase = true) }) {
                combinedCandidateSubs.add(aiSub)
            }
        }
        // 2. Online source subtitles
        for (onSub in onlineSubsPool) {
            if (combinedCandidateSubs.none { it.label.equals(onSub.label, ignoreCase = true) }) {
                combinedCandidateSubs.add(onSub)
            }
        }
        // 3. Any additional subtitles passed on stream or in local inventory
        for (stSub in onlineStream?.subtitles.orEmpty()) {
            if (combinedCandidateSubs.none { it.label.equals(stSub.label, ignoreCase = true) }) {
                combinedCandidateSubs.add(stSub)
            }
        }
        for (rec in repository.getRecordsForEpisode(animeId, episodeNumber)) {
            if (!rec.selectedSubtitleLang.equals("none", ignoreCase = true) &&
                rec.subtitleFilePath.isNotBlank() &&
                rec.selectedSubtitleLabel.isNotBlank() &&
                !rec.selectedSubtitleLabel.equals("None", ignoreCase = true)
            ) {
                val subFile = File(rec.subtitleFilePath)
                if (isValidLocalFile(subFile) && combinedCandidateSubs.none { it.label.equals(rec.selectedSubtitleLabel, ignoreCase = true) }) {
                    combinedCandidateSubs.add(
                        SubtitleTrack(
                            language = rec.selectedSubtitleLang,
                            label = rec.selectedSubtitleLabel,
                            url = subFile.toURI().toString(),
                            isDefault = true
                        )
                    )
                }
            }
        }
        // 4. Any additional subtitle files present in the episode's Subtitles/ folder on disk
        for ((_, localSubFile) in inventory.localSubtitleFilesByLabel) {
            if (isValidLocalFile(localSubFile)) {
                val displayLabel = localSubFile.nameWithoutExtension.trim()
                val inferredLang = DownloadStorage.inferLanguageCodeFromSubtitleName(displayLabel)
                val alreadyListed = combinedCandidateSubs.any {
                    it.label.equals(displayLabel, ignoreCase = true) ||
                        it.url == localSubFile.toURI().toString()
                }
                if (displayLabel.isNotBlank() && !alreadyListed) {
                    combinedCandidateSubs.add(
                        SubtitleTrack(
                            language = inferredLang,
                            label = displayLabel,
                            url = localSubFile.toURI().toString(),
                            isDefault = combinedCandidateSubs.isEmpty()
                        )
                    )
                }
            }
        }

        val resolvedSubtitles = mutableListOf<ResolvedSubtitleOption>()
        for (candidate in combinedCandidateSubs) {
            val isAi = candidate.label.startsWith("✨") || candidate.label.contains("(AI)", ignoreCase = true)
            val localSubFile = inventory.getLocalSubtitleFile(candidate.label, candidate.language, candidate.url)
            val matchingOnlineUrl = onlineSubsPool.firstOrNull {
                it.label.equals(candidate.label, ignoreCase = true) ||
                    (!isAi && it.language.equals(candidate.language, ignoreCase = true))
            }?.url ?: (if (candidate.url.startsWith("http", ignoreCase = true)) candidate.url else "")

            if (localSubFile != null) {
                resolvedSubtitles.add(
                    ResolvedSubtitleOption(
                        label = candidate.label,
                        language = candidate.language,
                        resolvedUrl = localSubFile.toURI().toString(),
                        onlineUrl = matchingOnlineUrl,
                        isDownloaded = true,
                        isSelected = false,
                        isDefault = candidate.isDefault,
                        isAiTranslated = isAi
                    )
                )
            } else if (matchingOnlineUrl.isNotBlank()) {
                resolvedSubtitles.add(
                    ResolvedSubtitleOption(
                        label = candidate.label,
                        language = candidate.language,
                        resolvedUrl = matchingOnlineUrl,
                        onlineUrl = matchingOnlineUrl,
                        isDownloaded = false,
                        isSelected = false,
                        isDefault = candidate.isDefault,
                        isAiTranslated = isAi
                    )
                )
            }
        }

        // Determine active subtitle selection
        val targetSubtitleLabel: String = when {
            requestedSubtitleLabel != null -> {
                if (requestedSubtitleLabel.equals("Off", ignoreCase = true)) {
                    "Off"
                } else {
                    resolvedSubtitles.firstOrNull { it.label.equals(requestedSubtitleLabel, ignoreCase = true) }?.label ?: "Off"
                }
            }
            inventory.defaultLocalVideoFile != null && inventory.explicitlySelectedNoneSubtitle -> {
                "Off"
            }
            else -> {
                val downloadedNonAi = resolvedSubtitles.firstOrNull { it.isDownloaded && !it.isAiTranslated }
                val defaultSub = resolvedSubtitles.firstOrNull { it.isDefault }
                val firstSub = resolvedSubtitles.firstOrNull()
                (downloadedNonAi ?: defaultSub ?: firstSub)?.label ?: "Off"
            }
        }

        val finalSubtitles = resolvedSubtitles.map { sub ->
            sub.copy(isSelected = sub.label == targetSubtitleLabel)
        }
        val activeSub = finalSubtitles.firstOrNull { it.isSelected }

        return PlaybackSessionResolution(
            inventory = inventory,
            availableQualities = resolvedQualities,
            selectedQualityLabel = selectedQualityLabel,
            activeVideoUrl = activeVideoUrl,
            isPlayingLocalVideo = isPlayingLocalVideo,
            videoHeightConstraint = videoHeightConstraint,
            onlineHeaders = effectiveHeaders,
            availableSubtitles = finalSubtitles,
            selectedSubtitleLabel = targetSubtitleLabel,
            selectedSubtitle = activeSub,
            onlineStreamUrl = effectiveOnlineUrl
        )
    }

    fun resolvePlaybackSession(
        animeId: String,
        episodeNumber: String,
        onlineStreamUrl: String,
        onlineHeaders: Map<String, String> = emptyMap(),
        onlineSubtitles: List<SubtitleTrack> = emptyList(),
        cachedAiSubtitles: List<SubtitleTrack> = emptyList(),
        onlineQualities: List<QualityOption> = emptyList(),
        requestedQuality: String? = null,
        requestedSubtitleLabel: String? = null,
        selectedAudioVariant: com.example.data.models.AudioVariantOption? = null,
        hasSeparateAudioTracks: Boolean = false,
        animeTitle: String = "",
        preferredLocalFilePath: String? = null,
        forceOfflineOnly: Boolean = false
    ): PlaybackSessionResolution {
        val stream = if (onlineStreamUrl.isNotBlank() || onlineHeaders.isNotEmpty() || onlineSubtitles.isNotEmpty() || selectedAudioVariant != null) {
            PlaybackStream(
                url = onlineStreamUrl,
                headers = onlineHeaders,
                subtitles = onlineSubtitles,
                selectedAudioVariant = selectedAudioVariant,
                hasSeparateAudioTracks = hasSeparateAudioTracks
            )
        } else {
            null
        }
        return resolvePlaybackSession(
            animeId = animeId,
            episodeNumber = episodeNumber,
            onlineStream = stream,
            availableOnlineQualities = onlineQualities,
            cachedAiSubtitles = cachedAiSubtitles,
            requestedQuality = requestedQuality,
            requestedSubtitleLabel = requestedSubtitleLabel,
            animeTitle = animeTitle,
            preferredLocalFilePath = preferredLocalFilePath,
            forceOfflineOnly = forceOfflineOnly
        )
    }
}
