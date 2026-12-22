package com.example.download.model

import com.example.data.models.AnimeSource
import com.example.data.models.SubtitleTrack
import org.json.JSONArray
import org.json.JSONObject

enum class DownloadState {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELED,
    MISSING;

    val isActive: Boolean get() = this == DOWNLOADING || this == QUEUED
}

typealias DownloadStatus = DownloadState

enum class MediaSourceType {
    HLS_SEGMENTED,
    DIRECT_MEDIA
}

data class QualityOption(
    val label: String,
    val resolution: String = "",
    val height: Int = 0,
    val bandwidth: Long = 0L,
    val streamUrl: String = "",
    val isMasterVariant: Boolean = false,
    val isNone: Boolean = false
) {
    companion object {
        val NONE = QualityOption(
            label = "None",
            resolution = "",
            height = 0,
            bandwidth = 0L,
            streamUrl = "",
            isMasterVariant = false,
            isNone = true
        )

        fun isNoneQuality(qualityLabel: String): Boolean {
            val cleaned = qualityLabel.trim()
            return cleaned.equals("None", ignoreCase = true) ||
                cleaned.equals("None (No video)", ignoreCase = true)
        }
    }
}

data class DownloadSubtitleOption(
    val language: String,
    val label: String,
    val url: String,
    val isNone: Boolean = false,
    val isAiTranslated: Boolean = false,
    val isDefault: Boolean = false
) {
    fun toSubtitleTrack(): SubtitleTrack? {
        if (isNone || url.isBlank()) return null
        return SubtitleTrack(
            language = language,
            label = label,
            url = url,
            isDefault = isDefault
        )
    }

    companion object {
        val NONE = DownloadSubtitleOption(
            language = "none",
            label = "None (No subtitle)",
            url = "",
            isNone = true,
            isAiTranslated = false,
            isDefault = false
        )

        fun fromSubtitleTrack(track: SubtitleTrack): DownloadSubtitleOption {
            val isAi = track.label.startsWith("✨") || track.label.contains("(AI)", ignoreCase = true)
            return DownloadSubtitleOption(
                language = track.language,
                label = track.label,
                url = track.url,
                isNone = false,
                isAiTranslated = isAi,
                isDefault = track.isDefault
            )
        }
    }
}

sealed class SubtitleSelection {
    data object None : SubtitleSelection()
    data class External(val track: SubtitleTrack) : SubtitleSelection()
    data class AiTranslated(val track: SubtitleTrack) : SubtitleSelection()

    val label: String
        get() = when (this) {
            is None -> "None"
            is External -> track.label
            is AiTranslated -> track.label
        }

    fun toOption(): DownloadSubtitleOption = when (this) {
        is None -> DownloadSubtitleOption.NONE
        is External -> DownloadSubtitleOption.fromSubtitleTrack(track).copy(isAiTranslated = false)
        is AiTranslated -> DownloadSubtitleOption.fromSubtitleTrack(track).copy(isAiTranslated = true)
    }
}

data class DownloadRecord(
    val downloadId: String,
    val animeId: String,
    val animeTitle: String,
    val animeCoverUrl: String = "",
    val episodeId: String,
    val episodeNumber: String,
    val episodeTitle: String,
    val provider: String = AnimeSource.MIRURO.displayName,
    val sourceUrl: String,
    val resolvedMediaUrl: String = sourceUrl,
    val quality: String = "Auto",
    val filePath: String = "",
    val tempFilePath: String = "",
    val subtitleFilePath: String = "",
    val selectedSubtitleLabel: String = "None",
    val selectedSubtitleLang: String = "none",
    val selectedSubtitleUrl: String = "",
    val status: DownloadState = DownloadState.QUEUED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val totalSegments: Int = 0,
    val downloadedSegments: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val mediaType: MediaSourceType = if (sourceUrl.contains(".m3u8", ignoreCase = true)) {
        MediaSourceType.HLS_SEGMENTED
    } else {
        MediaSourceType.DIRECT_MEDIA
    },
    val headers: Map<String, String> = emptyMap(),
    val subtitlesJson: String = "[]",
    val availableSubtitlesJson: String = "[]",
    val availableQualitiesJson: String = "[]",
    val selectedAudioVariantId: String = "sub",
    val selectedAudioVariantLabel: String = "Sub (Original)",
    val selectedAudioUri: String = "",
    val etag: String = "",
    val lastModified: String = "",
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val progressFraction: Float
        get() = when {
            status == DownloadState.COMPLETED -> 1f
            totalSegments > 0 -> (downloadedSegments.toFloat() / totalSegments.toFloat()).coerceIn(0f, 1f)
            totalBytes > 0L -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

    val progressPercent: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)

    val isIndeterminate: Boolean
        get() = status == DownloadState.DOWNLOADING && totalBytes <= 0L && totalSegments <= 0

    fun parseSubtitles(): List<SubtitleTrack> = parseSubtitlesArray(subtitlesJson)

    fun parseAvailableSubtitles(): List<SubtitleTrack> = parseSubtitlesArray(availableSubtitlesJson)

    fun parseAvailableQualities(): List<QualityOption> {
        if (availableQualitiesJson.isBlank()) return emptyList()
        val list = mutableListOf<QualityOption>()
        try {
            val arr = JSONArray(availableQualitiesJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val label = obj.optString("label")
                if (label.isNotBlank()) {
                    list.add(
                        QualityOption(
                            label = label,
                            resolution = obj.optString("resolution", ""),
                            height = obj.optInt("height", 0),
                            bandwidth = obj.optLong("bandwidth", 0L),
                            streamUrl = obj.optString("streamUrl", ""),
                            isMasterVariant = obj.optBoolean("isMasterVariant", false)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun parseSubtitlesArray(rawJson: String): List<SubtitleTrack> {
        if (rawJson.isBlank()) return emptyList()
        val list = mutableListOf<SubtitleTrack>()
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url")
                if (url.isNotBlank()) {
                    list.add(
                        SubtitleTrack(
                            language = obj.optString("language", "en"),
                            label = obj.optString("label", "Subtitle"),
                            url = url,
                            isDefault = obj.optBoolean("isDefault", false)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun formattedSpeed(): String {
        if (speedBytesPerSec <= 0L || status != DownloadState.DOWNLOADING) return ""
        val kb = speedBytesPerSec / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) {
            String.format("%.1f MB/s", mb)
        } else {
            String.format("%.0f KB/s", kb)
        }
    }

    fun formattedSize(): String {
        if (totalBytes > 0L) {
            val downMb = downloadedBytes / (1024.0 * 1024.0)
            val totMb = totalBytes / (1024.0 * 1024.0)
            return String.format("%.1f MB / %.1f MB", downMb, totMb)
        } else if (downloadedBytes > 0L) {
            val downMb = downloadedBytes / (1024.0 * 1024.0)
            return if (totalSegments > 0) {
                String.format("%.1f MB (%d/%d segs)", downMb, downloadedSegments, totalSegments)
            } else {
                String.format("%.1f MB", downMb)
            }
        }
        return ""
    }

    fun formattedEta(): String {
        if (etaSeconds <= 0L || etaSeconds > 86_400L || status != DownloadState.DOWNLOADING) return ""
        val min = etaSeconds / 60
        val sec = etaSeconds % 60
        return if (min > 0) "${min}m ${sec}s left" else "${sec}s left"
    }

    companion object {
        fun encodeSubtitles(subtitles: List<SubtitleTrack>): String {
            val arr = JSONArray()
            subtitles.forEach { sub ->
                val obj = JSONObject().apply {
                    put("language", sub.language)
                    put("label", sub.label)
                    put("url", sub.url)
                    put("isDefault", sub.isDefault)
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        fun encodeQualities(qualities: List<QualityOption>): String {
            val arr = JSONArray()
            qualities.forEach { q ->
                val obj = JSONObject().apply {
                    put("label", q.label)
                    put("resolution", q.resolution)
                    put("height", q.height)
                    put("bandwidth", q.bandwidth)
                    put("streamUrl", q.streamUrl)
                    put("isMasterVariant", q.isMasterVariant)
                }
                arr.put(obj)
            }
            return arr.toString()
        }
    }
}

typealias DownloadItem = DownloadRecord

/**
 * Responsibility 2: Local download inventory for a single episode.
 * Tracks verified local video files (by quality) and verified local subtitle files independently.
 */
data class EpisodeLocalInventory(
    val animeId: String,
    val episodeNumber: String,
    val localVideoByQuality: Map<String, java.io.File> = emptyMap(),
    val defaultLocalQuality: String? = null,
    val defaultLocalVideoFile: java.io.File? = null,
    val localSubtitleFilesByLabel: Map<String, java.io.File> = emptyMap(),
    val localSubtitleFilesByLang: Map<String, java.io.File> = emptyMap(),
    val explicitlySelectedNoneSubtitle: Boolean = false,
    val onlineSourceUrl: String = "",
    val onlineHeaders: Map<String, String> = emptyMap(),
    val knownOnlineSubtitles: List<SubtitleTrack> = emptyList(),
    val knownOnlineQualities: List<QualityOption> = emptyList()
) {
    fun isQualityDownloaded(qualityLabel: String, height: Int = 0): Boolean {
        if (QualityOption.isNoneQuality(qualityLabel)) return false
        val norm = normalizeQualityLabel(qualityLabel, height)
        val file = localVideoByQuality[norm] ?: return false
        return file.exists() && file.isFile && file.length() > 0L
    }

    fun isQualityDownloaded(option: QualityOption): Boolean {
        if (option.isNone || QualityOption.isNoneQuality(option.label)) return false
        return isQualityDownloaded(option.label, option.height)
    }

    fun isQualityDownloaded(
        option: QualityOption,
        audioVariant: com.example.data.models.AudioVariantOption?
    ): Boolean {
        if (option.isNone || QualityOption.isNoneQuality(option.label)) return false
        return getLocalVideoFileForQuality(option.label, option.height, audioVariant) != null
    }

    fun getLocalVideoFileForQuality(qualityLabel: String, height: Int = 0): java.io.File? {
        if (QualityOption.isNoneQuality(qualityLabel)) return null
        val norm = normalizeQualityLabel(qualityLabel, height)
        localVideoByQuality[norm]?.takeIf { it.exists() && it.isFile && it.length() > 0L }?.let { return it }
        return null
    }

    fun getLocalVideoFileForQuality(
        qualityLabel: String,
        height: Int = 0,
        audioVariant: com.example.data.models.AudioVariantOption?
    ): java.io.File? {
        if (QualityOption.isNoneQuality(qualityLabel)) return null
        val effectiveHeight = if (height > 0) height else extractHeight(qualityLabel)
        val baseLabel = if (effectiveHeight > 0 && extractDubQualifier(qualityLabel) == null) {
            "${effectiveHeight}p"
        } else {
            qualityLabel
        }
        val qualified = qualifyWithAudioVariant(baseLabel, audioVariant)
        getLocalVideoFileForQuality(qualified, 0)?.let { return it }

        // Fuzzy match by height + normalized audio/dub token so e.g. "English (Dub)" matches "English Dub"
        if (audioVariant != null && !audioVariant.isSub) {
            val targetToken = normalizeDubToken(audioVariant.shortLabel.ifBlank { audioVariant.label })
            val idToken = normalizeDubToken(audioVariant.id.removePrefix("dub:").removePrefix("dub_"))
            val matched = localVideoByQuality.entries.firstOrNull { (key, file) ->
                if (!file.exists() || !file.isFile || file.length() <= 0L) return@firstOrNull false
                val keyHeight = extractHeight(key)
                val heightMatches = if (effectiveHeight > 0) keyHeight == effectiveHeight else keyHeight == 0
                if (!heightMatches) return@firstOrNull false
                val keyDub = extractDubQualifier(key) ?: return@firstOrNull false
                val keyToken = normalizeDubToken(keyDub)
                keyToken.isNotBlank() && (
                    keyToken == targetToken ||
                        (idToken.isNotBlank() && keyToken == idToken) ||
                        (targetToken.isNotBlank() && (keyToken.startsWith(targetToken) || targetToken.startsWith(keyToken)))
                    )
            }
            if (matched != null) return matched.value
        } else if (audioVariant == null || audioVariant.isSub) {
            // Exact non-dub match for Sub (Original)
            val matched = localVideoByQuality.entries.firstOrNull { (key, file) ->
                if (!file.exists() || !file.isFile || file.length() <= 0L) return@firstOrNull false
                if (extractDubQualifier(key) != null) return@firstOrNull false
                val keyHeight = extractHeight(key)
                if (effectiveHeight > 0) keyHeight == effectiveHeight else keyHeight == 0
            }
            if (matched != null) return matched.value
        }
        return null
    }

    fun getLocalSubtitleFile(label: String, language: String, url: String = ""): java.io.File? {
        if (url.startsWith("file:")) {
            val f = runCatching { java.io.File(java.net.URI(url)) }.getOrNull()
                ?: java.io.File(url.removePrefix("file://").removePrefix("file:"))
            if (f.exists() && f.isFile && f.length() > 0L && !f.name.endsWith(".part") && !f.name.endsWith(".tmp")) {
                return f
            }
            return null
        }
        val rawKey = label.trim().lowercase()
        val cleanKey = label.replace("✨", "").trim().lowercase()
        val byLabel = localSubtitleFilesByLabel[rawKey] ?: localSubtitleFilesByLabel[cleanKey]
        if (byLabel != null && byLabel.exists() && byLabel.isFile && byLabel.length() > 0L) {
            return byLabel
        }
        val normLang = language.trim().lowercase()
        if (normLang.isNotBlank() && normLang != "und" && normLang != "none" && !label.startsWith("✨")) {
            val byLang = localSubtitleFilesByLang[normLang]
            if (byLang != null && byLang.exists() && byLang.isFile && byLang.length() > 0L) {
                return byLang
            }
        }
        return null
    }

    fun isSubtitleDownloaded(label: String, language: String, url: String = ""): Boolean {
        return getLocalSubtitleFile(label, language, url) != null
    }

    /**
     * Checks whether a [DownloadSubtitleOption] has a verified completed subtitle file in the
     * episode's local download inventory (`<Anime>/<Episode>/Subtitles/`).
     * Excludes `None` and temporary translation cache files that have not yet been saved into `Subtitles/`.
     */
    fun getDownloadedSubtitleFile(option: DownloadSubtitleOption): java.io.File? {
        if (option.isNone || option.language.equals("none", ignoreCase = true)) return null
        val rawKey = option.label.trim().lowercase()
        val cleanKey = option.label.replace("✨", "").trim().lowercase()
        val byRaw = localSubtitleFilesByLabel[rawKey]
        if (byRaw != null && byRaw.exists() && byRaw.isFile && byRaw.length() > 0L &&
            !byRaw.name.endsWith(".part") && !byRaw.name.endsWith(".tmp")
        ) {
            return byRaw
        }
        val byClean = localSubtitleFilesByLabel[cleanKey]
        if (byClean != null && byClean.exists() && byClean.isFile && byClean.length() > 0L &&
            !byClean.name.endsWith(".part") && !byClean.name.endsWith(".tmp")
        ) {
            return byClean
        }
        val normLang = option.language.trim().lowercase()
        if (normLang.isNotBlank() && normLang != "und" && normLang != "none" && !option.isAiTranslated && !option.label.startsWith("✨")) {
            val byLang = localSubtitleFilesByLang[normLang]
            if (byLang != null && byLang.exists() && byLang.isFile && byLang.length() > 0L &&
                !byLang.name.endsWith(".part") && !byLang.name.endsWith(".tmp")
            ) {
                return byLang
            }
        }
        if (option.url.startsWith("file:")) {
            val f = runCatching { java.io.File(java.net.URI(option.url)) }.getOrNull()
                ?: java.io.File(option.url.removePrefix("file://").removePrefix("file:"))
            if (f.exists() && f.isFile && f.length() > 0L &&
                !f.name.endsWith(".part") && !f.name.endsWith(".tmp") &&
                com.example.download.storage.DownloadStorage.isInEpisodeSubtitlesDirectory(f)
            ) {
                return f
            }
        }
        return null
    }

    val hasAnyLocalVideo: Boolean
        get() = localVideoByQuality.values.any { it.exists() && it.isFile && it.length() > 0L }

    val hasAnyLocalSubtitle: Boolean
        get() = localSubtitleFilesByLabel.values.any { it.exists() && it.isFile && it.length() > 0L }

    fun isSubtitleDownloaded(option: DownloadSubtitleOption): Boolean {
        return getDownloadedSubtitleFile(option) != null
    }

    companion object {
        fun normalizeDubToken(raw: String): String {
            return raw.lowercase()
                .replace("(", " ")
                .replace(")", " ")
                .replace("_", " ")
                .replace("-", " ")
                .replace(Regex("""\bdub\b|\boriginal\b|\baudio\b"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }

        fun extractHeight(qualityLabel: String): Int {
            com.example.download.storage.DownloadStorage.parseVideoFileMetadata(
                qualityLabel.replace("(Offline)", "", ignoreCase = true).trim()
            )?.let { parsed ->
                if (!parsed.isLegacyName) return parsed.height
            }
            val match = Regex("""(\d{3,4})\s*p""", RegexOption.IGNORE_CASE).find(qualityLabel)
            return match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }

        fun extractDubQualifier(qualityLabel: String): String? {
            val cleaned = qualityLabel.replace("(Offline)", "", ignoreCase = true).trim()
            val parenMatch = Regex("""\(([^()]*\bDub)\)""", RegexOption.IGNORE_CASE).find(cleaned)
            if (parenMatch != null) {
                return parenMatch.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            }
            com.example.download.storage.DownloadStorage.parseVideoFileMetadata(cleaned)?.let { parsed ->
                if (!parsed.dubQualifier.isNullOrBlank()) return parsed.dubQualifier
            }
            val underscoreMatch = Regex("""^(?:\d{3,4}p|Auto)_(.+_Dub)$""", RegexOption.IGNORE_CASE).find(cleaned)
            if (underscoreMatch != null) {
                return underscoreMatch.groupValues.getOrNull(1)?.replace('_', ' ')?.trim()?.takeIf { it.isNotBlank() }
            }
            return null
        }

        fun qualifyWithAudioVariant(
            qualityLabel: String,
            audioVariant: com.example.data.models.AudioVariantOption?
        ): String {
            val baseNorm = normalizeQualityLabel(qualityLabel)
            if (baseNorm == "None" || audioVariant == null || audioVariant.isSub) {
                return baseNorm
            }
            if (extractDubQualifier(baseNorm) != null) {
                return baseNorm
            }
            val rawDub = audioVariant.shortLabel.trim().ifBlank { audioVariant.label.trim() }
                .replace("(", "")
                .replace(")", "")
                .replace(Regex("\\s+"), " ")
                .trim()
            val dubLabel = if (rawDub.endsWith("Dub", ignoreCase = true)) {
                rawDub
            } else {
                "$rawDub Dub"
            }
            return "$baseNorm ($dubLabel)"
        }

        fun normalizeQualityLabel(qualityLabel: String, height: Int = 0): String {
            if (QualityOption.isNoneQuality(qualityLabel)) return "None"
            val cleanedInput = qualityLabel.replace("(Offline)", "", ignoreCase = true).trim()
            val parsedMeta = com.example.download.storage.DownloadStorage.parseVideoFileMetadata(cleanedInput)
            if (parsedMeta != null && !parsedMeta.isLegacyName) {
                return parsedMeta.qualityLabel
            }
            val dubQualifier = extractDubQualifier(cleanedInput)
            val suffix = if (!dubQualifier.isNullOrBlank()) " ($dubQualifier)" else ""
            if (height > 0) return "${height}p$suffix"
            val extracted = extractHeight(cleanedInput)
            if (extracted > 0) return "${extracted}p$suffix"
            val cleaned = cleanedInput
                .replace(Regex("""\([^()]*\bDub\)""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (cleaned.isBlank() ||
                cleaned.equals("Auto", ignoreCase = true) ||
                cleaned.contains("Auto", ignoreCase = true)
            ) {
                return "Auto$suffix"
            }
            return "$cleaned$suffix"
        }
    }
}

data class DownloadedSubtitleEntry(
    val label: String,
    val language: String,
    val filePath: String,
    val sourceUrl: String = "",
    val isAiTranslated: Boolean = false
)

data class EpisodeDownloadMetadata(
    val animeId: String,
    val animeTitle: String,
    val episodeNumber: String,
    val sourceUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val availableSubtitlesJson: String = "[]",
    val availableQualitiesJson: String = "[]",
    val downloadedSubtitles: List<DownloadedSubtitleEntry> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis()
)

sealed class DownloadSelectionValidation {
    data class Valid(
        val downloadVideo: Boolean,
        val downloadSubtitle: Boolean,
        val skippedExistingVideo: Boolean = false,
        val skippedExistingSubtitle: Boolean = false
    ) : DownloadSelectionValidation()

    data class BothNone(
        val message: String = "Please select at least a video quality or a subtitle to download."
    ) : DownloadSelectionValidation()

    data class AlreadyDownloaded(
        val message: String
    ) : DownloadSelectionValidation()
}

data class ResolvedQualityOption(
    val label: String,
    val height: Int,
    val isSelected: Boolean,
    val isDownloaded: Boolean,
    val localFileUrl: String = "",
    val onlineStreamUrl: String = ""
)

data class ResolvedSubtitleOption(
    val label: String,
    val language: String,
    val resolvedUrl: String,
    val onlineUrl: String = "",
    val isDownloaded: Boolean = false,
    val isSelected: Boolean = false,
    val isDefault: Boolean = false,
    val isAiTranslated: Boolean = false
) {
    fun toSubtitleTrack(isDefault: Boolean = this.isDefault): SubtitleTrack {
        return SubtitleTrack(
            language = language,
            label = label,
            url = resolvedUrl,
            isDefault = isDefault
        )
    }
}

/**
 * Responsibility 1 + 2 + 3:
 * Combines available options, local download inventory, and playback source resolution.
 */
data class PlaybackSessionResolution(
    val inventory: EpisodeLocalInventory,
    val availableQualities: List<ResolvedQualityOption>,
    val selectedQualityLabel: String,
    val activeVideoUrl: String,
    val isPlayingLocalVideo: Boolean,
    val videoHeightConstraint: Int,
    val onlineHeaders: Map<String, String>,
    val availableSubtitles: List<ResolvedSubtitleOption>,
    val selectedSubtitleLabel: String,
    val selectedSubtitle: ResolvedSubtitleOption?,
    val onlineStreamUrl: String = inventory.onlineSourceUrl
)

