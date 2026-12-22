package com.example.data.models

import java.util.Locale

enum class AnimeSource(val displayName: String, val badgeText: String) {
    ANIMEKO("Animeko", "Animeko"),
    MIRURO("Miruro", "Miruro"),
    HIANIME("HiAnime", "HiAnime"),
    /**
     * Legacy persisted identifier from pre-Miruro builds where ani-cli pointed to HiAnime.
     * Kept for backward compatibility with saved favorites, watch history, Continue Watching,
     * and Release Calendar entries; always routes to [HiAnimeProvider] rather than Miruro.
     */
    ANI_CLI("HiAnime", "HiAnime");

    val isHiAnimeFamily: Boolean
        get() = this == HIANIME || this == ANI_CLI

    val isMiruro: Boolean
        get() = this == MIRURO

    val isAniCliFamily: Boolean
        get() = this == MIRURO || this == HIANIME || this == ANI_CLI

    companion object {
        fun fromStoredName(raw: String?): AnimeSource {
            if (raw.isNullOrBlank()) return ANIMEKO
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: ANIMEKO
        }

        fun fromProviderLabel(label: String?): AnimeSource {
            val normalized = label.orEmpty().trim().lowercase()
            return when {
                normalized.contains("miruro") -> MIRURO
                normalized.contains("hianime") -> HIANIME
                normalized.contains("ani-cli") -> ANI_CLI
                else -> ANIMEKO
            }
        }
    }
}

data class AnimeRating(
    val value: Double,
    val scale: Int = 10,
    val source: String = "",
    val voteCount: Int? = null,
    val lastUpdated: Long = System.currentTimeMillis(),
    val isExternal: Boolean = false
) {
    val isValid: Boolean
        get() = value.isFinite() && value > 0.0 && scale > 0 && value <= scale.toDouble()

    /**
     * Normalized /10 score used strictly for cross-provider sorting and legacy `AnimeItem.rating`.
     * Never display this value as if it were the provider's original scale.
     */
    val normalizedOutOfTen: Double
        get() = if (!isValid) 0.0 else (value / scale.toDouble() * 10.0).coerceIn(0.0, 10.0)

    /**
     * Compact badge format preserving the original rating scale (e.g. `8.7/10`, `86/100`).
     */
    fun formatCompact(): String {
        if (!isValid) return ""
        val formattedValue = if (scale >= 100) {
            if (value % 1.0 == 0.0) value.toInt().toString()
            else String.format(Locale.US, "%.1f", value)
        } else {
            String.format(Locale.US, "%.1f", value)
        }
        return "$formattedValue/$scale"
    }

    /**
     * Detailed display format including scale, source attribution, and optional vote count
     * (e.g. `8.7/10 · Bangumi (12.4K votes)` or `86/100 · AniList`).
     */
    fun formatDetailed(): String {
        if (!isValid) return ""
        val parts = buildList {
            add(formatCompact())
            if (source.isNotBlank()) add(source.trim())
        }.joinToString(" · ")
        val votesLabel = formatVoteCount(voteCount)
        return if (votesLabel != null) "$parts ($votesLabel)" else parts
    }

    companion object {
        fun fromScore(
            rawValue: Double?,
            scale: Int,
            source: String,
            voteCount: Int? = null,
            lastUpdated: Long = System.currentTimeMillis(),
            isExternal: Boolean = false
        ): AnimeRating? {
            if (rawValue == null || !rawValue.isFinite() || rawValue <= 0.0 || scale <= 0) return null
            if (rawValue > scale.toDouble()) return null
            return AnimeRating(
                value = rawValue,
                scale = scale,
                source = source.trim(),
                voteCount = voteCount?.takeIf { it > 0 },
                lastUpdated = lastUpdated,
                isExternal = isExternal
            )
        }

        internal fun formatVoteCount(count: Int?): String? {
            if (count == null || count <= 0) return null
            return when {
                count >= 1_000_000 -> String.format(Locale.US, "%.1fM votes", count / 1_000_000.0)
                count >= 1_000 -> String.format(Locale.US, "%.1fK votes", count / 1_000.0)
                count == 1 -> "1 vote"
                else -> "$count votes"
            }
        }
    }
}

data class AnimeItem(
    val id: String,
    val title: String,
    val nativeTitle: String = "",
    val englishTitle: String = "",
    val aliases: List<String> = emptyList(),
    val coverUrl: String,
    val rating: Double = 0.0,
    val episodesCount: Int = 0,
    val source: AnimeSource = AnimeSource.ANIMEKO,
    val year: String = "",
    val description: String = "",
    val genres: List<String> = emptyList(),
    val numericId: String = "",
    val ratingInfo: AnimeRating? = null
) {
    /**
     * Returns structured rating metadata when present and valid, or derives a /10 fallback
     * from the legacy [rating] field for older cached/persisted items.
     */
    val effectiveRating: AnimeRating?
        get() = ratingInfo?.takeIf { it.isValid }
            ?: AnimeRating.fromScore(
                rawValue = rating,
                scale = 10,
                source = source.displayName,
                voteCount = null,
                lastUpdated = 0L,
                isExternal = false
            )

    /**
     * Merges missing metadata fields from [other] without ever overwriting valid existing
     * provider data (descriptions, ratings, titles, covers, or genres) with empty or lower-priority values.
     */
    fun mergeMetadataFrom(
        other: AnimeItem,
        descriptionCleaner: (String) -> String = { it.trim() }
    ): AnimeItem {
        val currentDesc = descriptionCleaner(description)
        val incomingDesc = descriptionCleaner(other.description)
        val currentRating = effectiveRating
        val incomingRating = other.effectiveRating
        val mergedRating = when {
            currentRating != null && !currentRating.isExternal -> currentRating
            currentRating != null && incomingRating != null && !incomingRating.isExternal -> incomingRating
            currentRating != null -> currentRating
            else -> incomingRating
        }
        return copy(
            title = title.ifBlank { other.title },
            nativeTitle = nativeTitle.ifBlank { other.nativeTitle },
            englishTitle = englishTitle.ifBlank { other.englishTitle },
            aliases = if (aliases.isNotEmpty()) aliases else other.aliases,
            coverUrl = coverUrl.ifBlank { other.coverUrl },
            rating = mergedRating?.normalizedOutOfTen ?: 0.0,
            ratingInfo = mergedRating,
            episodesCount = if (episodesCount > 0) episodesCount else other.episodesCount,
            year = year.ifBlank { other.year },
            description = currentDesc.ifBlank { incomingDesc },
            genres = if (genres.isNotEmpty()) genres else other.genres,
            numericId = numericId.ifBlank { other.numericId }
        )
    }
}

data class EpisodeItem(
    val id: String,
    val number: String,
    val title: String,
    val source: AnimeSource,
    val isFiller: Boolean = false,
    val animeId: String = "",
    val animeTitle: String = "",
    val animeAliases: List<String> = emptyList(),
    val serverHash: String = ""
)

data class SubtitleTrack(
    val language: String,
    val label: String,
    val url: String,
    val isDefault: Boolean = false
)

data class HlsAudioTrack(
    val groupId: String = "aud",
    val name: String,
    val language: String,
    val isDefault: Boolean = false,
    val autoSelect: Boolean = true,
    val uri: String = ""
)

data class AudioVariantOption(
    val id: String = "sub",
    val label: String = "Sub (Original)",
    val shortLabel: String = label.replace("(", "").replace(")", "").replace(Regex("\\s+"), " ").trim(),
    val serverMode: String = "sub",
    val languageCode: String = "ja",
    val audioTrackName: String = "",
    val audioGroupId: String = "",
    val audioUri: String = "",
    val isSub: Boolean = false,
    val isDefault: Boolean = false
) {
    companion object {
        val SUB_ORIGINAL = AudioVariantOption(
            id = "sub",
            label = "Sub (Original)",
            shortLabel = "Sub (Original)",
            serverMode = "sub",
            languageCode = "ja",
            audioTrackName = "Japanese",
            audioGroupId = "",
            audioUri = "",
            isSub = true,
            isDefault = true
        )

        val ENGLISH_DUB = AudioVariantOption(
            id = "dub:eng:english",
            label = "English Dub",
            shortLabel = "English Dub",
            serverMode = "dub",
            languageCode = "eng",
            audioTrackName = "English",
            audioGroupId = "",
            audioUri = "",
            isSub = false,
            isDefault = false
        )
    }
}

data class PlaybackStream(
    val url: String,
    val quality: String = "Auto",
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val availableAudioVariants: List<AudioVariantOption> = emptyList(),
    val selectedAudioVariant: AudioVariantOption? = null,
    val hasSeparateAudioTracks: Boolean = false
)

data class HistoryItem(
    val animeId: String,
    val title: String,
    val coverUrl: String,
    val episodeNumber: String,
    val source: AnimeSource,
    val timestamp: Long = System.currentTimeMillis(),
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val episodeId: String = "",
    val episodeTitle: String = "",
    val isCompleted: Boolean = false
) {
    val progressFraction: Float
        get() = computeEpisodeProgressFraction(positionMs, durationMs, isCompleted)
}

data class EpisodeWatchProgress(
    val animeId: String,
    val stableEpisodeId: String,
    val episodeNumber: String,
    val normalizedEpisodeNumber: String,
    val episodeTitle: String = "",
    val animeTitle: String = "",
    val coverUrl: String = "",
    val source: AnimeSource = AnimeSource.ANIMEKO,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isCompleted: Boolean = false,
    val lastUpdatedTimestamp: Long = System.currentTimeMillis()
) {
    val progressFraction: Float
        get() = computeEpisodeProgressFraction(positionMs, durationMs, isCompleted)

    val progressPercent: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)
}

sealed class ContinuationButtonState {
    abstract val episode: EpisodeItem

    data class InitialStart(override val episode: EpisodeItem) : ContinuationButtonState()

    data class ResumeUnfinished(
        override val episode: EpisodeItem,
        val resumePositionMs: Long
    ) : ContinuationButtonState()

    data class NextAfterCompleted(
        override val episode: EpisodeItem,
        val completedEpisodeNumber: String
    ) : ContinuationButtonState()

    data class RewatchCompleted(
        override val episode: EpisodeItem,
        val lastCompletedEpisodeNumber: String
    ) : ContinuationButtonState()
}

data class ContinueWatchingEntry(
    val animeId: String,
    val title: String,
    val coverUrl: String,
    val source: AnimeSource,
    val displayEpisodeNumber: String,
    val displayEpisodeTitle: String = "",
    val isNextEpisodeAfterCompletion: Boolean = false,
    val isAllCompleted: Boolean = false,
    val resumePositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val progressFraction: Float = 0f,
    val lastUpdatedTimestamp: Long = System.currentTimeMillis()
)

fun computeEpisodeProgressFraction(
    positionMs: Long,
    durationMs: Long,
    isCompleted: Boolean
): Float {
    if (isCompleted) return 1f
    if (durationMs <= 0L || positionMs <= 0L) return 0f
    return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 0.99f)
}

