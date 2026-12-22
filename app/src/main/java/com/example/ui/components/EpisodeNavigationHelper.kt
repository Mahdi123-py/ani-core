package com.example.ui.components

import com.example.data.models.ContinuationButtonState
import com.example.data.models.EpisodeItem
import com.example.data.models.EpisodeWatchProgress

/**
 * Pure helper for chronological episode ordering, boundary detection,
 * per-episode progress matching, and continuation resolution within an anime.
 */
object EpisodeNavigationHelper {

    /**
     * Normalizes an episode list into chronological ascending order (Ep 1, Ep 2, ...)
     * regardless of the UI display sort order (`oldest_first` vs `newest_first`),
     * filters out episodes explicitly belonging to a different animeId when provided,
     * and deduplicates repeated entries.
     */
    fun normalizeChronologicalOrder(
        episodes: List<EpisodeItem>,
        currentAnimeId: String = ""
    ): List<EpisodeItem> {
        if (episodes.isEmpty()) return emptyList()
        val scoped = if (currentAnimeId.isNotBlank()) {
            episodes.filter { it.animeId.isBlank() || it.animeId == currentAnimeId }
        } else {
            episodes
        }
        val deduplicated = scoped.distinctBy { ep ->
            val normNum = normalizeEpisodeNumber(ep.number)
            if (normNum.isNotBlank()) normNum else ep.id
        }
        return deduplicated
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<EpisodeItem>>(
                    { parseSortableEpisodeNumber(it.value.number) },
                    { it.index }
                )
            )
            .map { it.value }
    }

    /**
     * Deduplicates episodes while preserving either ascending or descending UI sort order.
     */
    fun deduplicateEpisodes(
        episodes: List<EpisodeItem>,
        currentAnimeId: String = ""
    ): List<EpisodeItem> {
        if (episodes.isEmpty()) return emptyList()
        val scoped = if (currentAnimeId.isNotBlank()) {
            episodes.filter { it.animeId.isBlank() || it.animeId == currentAnimeId }
        } else {
            episodes
        }
        return scoped.distinctBy { ep ->
            val normNum = normalizeEpisodeNumber(ep.number)
            if (normNum.isNotBlank()) normNum else ep.id
        }
    }

    fun normalizeEpisodeNumber(number: String): String {
        val trimmed = number.trim()
        if (trimmed.isEmpty()) return ""
        val asDouble = trimmed.toDoubleOrNull()
        if (asDouble != null) {
            return if (asDouble % 1.0 == 0.0) {
                asDouble.toLong().toString()
            } else {
                asDouble.toBigDecimal().stripTrailingZeros().toPlainString()
            }
        }
        val stripped = trimmed.trimStart('0')
        return stripped.ifEmpty { "0" }
    }

    fun canonicalEpisodeKey(
        animeId: String,
        episodeNumber: String,
        episodeId: String = ""
    ): String {
        val cleanAnimeId = animeId.trim()
        val normNum = normalizeEpisodeNumber(episodeNumber)
        return if (normNum.isNotBlank()) {
            "$cleanAnimeId#ep_$normNum"
        } else {
            "$cleanAnimeId#id_${episodeId.trim()}"
        }
    }

    fun normalizeTitleKey(title: String): String {
        return title
            .replace(Regex("""\s*\([^)]*\)"""), " ")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
            .lowercase()
    }

    fun parseSortableEpisodeNumber(number: String): Double {
        val trimmed = number.trim()
        trimmed.toDoubleOrNull()?.let { return it }
        val match = Regex("""\d+(?:\.\d+)?""").find(trimmed)
        return match?.value?.toDoubleOrNull() ?: Double.MAX_VALUE
    }

    fun findProgressForEpisode(
        episode: EpisodeItem,
        progressList: List<EpisodeWatchProgress>
    ): EpisodeWatchProgress? {
        if (progressList.isEmpty()) return null
        val normNum = normalizeEpisodeNumber(episode.number)
        if (episode.id.isNotBlank()) {
            val byId = progressList.firstOrNull { prog ->
                prog.stableEpisodeId == episode.id &&
                    (normNum.isBlank() || prog.normalizedEpisodeNumber == normNum)
            }
            if (byId != null) return byId
        }
        if (normNum.isNotBlank()) {
            return progressList.firstOrNull { it.normalizedEpisodeNumber == normNum }
        }
        return null
    }

    /**
     * Resolves the single authoritative continuation decision shared between
     * Continue Watching and the Anime Details primary CTA button:
     * 1. If the most recently active episode is unfinished, resume it.
     * 2. If the latest watched episode is completed, advance to the next available uncompleted episode.
     * 3. If several episodes have unfinished progress, prefer the most recently active unfinished one.
     * 4. If no watch progress exists, start from the first available episode.
     * 5. Never invent an episode number or select an invalid episode when episodes are missing/empty.
     */
    fun resolveContinuationState(
        episodes: List<EpisodeItem>,
        progressList: List<EpisodeWatchProgress>,
        animeId: String = ""
    ): ContinuationButtonState? {
        val ordered = normalizeChronologicalOrder(episodes, animeId)
        if (ordered.isEmpty()) return null

        if (progressList.isEmpty()) {
            return ContinuationButtonState.InitialStart(ordered.first())
        }

        val sortedByActivity = progressList.sortedByDescending { it.lastUpdatedTimestamp }
        val latest = sortedByActivity.first()

        fun findEpisodeMatchingProgress(prog: EpisodeWatchProgress): Int {
            if (prog.stableEpisodeId.isNotBlank()) {
                val idxById = ordered.indexOfFirst { ep ->
                    ep.id == prog.stableEpisodeId &&
                        (prog.normalizedEpisodeNumber.isBlank() ||
                            normalizeEpisodeNumber(ep.number) == prog.normalizedEpisodeNumber)
                }
                if (idxById >= 0) return idxById
            }
            if (prog.normalizedEpisodeNumber.isNotBlank()) {
                return ordered.indexOfFirst { ep ->
                    normalizeEpisodeNumber(ep.number) == prog.normalizedEpisodeNumber
                }
            }
            return -1
        }

        fun safeResumePosition(prog: EpisodeWatchProgress): Long {
            return if (prog.isCompleted) 0L else prog.positionMs.coerceAtLeast(0L)
        }

        val mostRecentUnfinishedPair = sortedByActivity
            .asSequence()
            .filter { !it.isCompleted }
            .mapNotNull { prog ->
                val idx = findEpisodeMatchingProgress(prog)
                if (idx >= 0) ordered[idx] to prog else null
            }
            .firstOrNull()

        if (!latest.isCompleted) {
            val idx = findEpisodeMatchingProgress(latest)
            if (idx >= 0) {
                return ContinuationButtonState.ResumeUnfinished(
                    episode = ordered[idx],
                    resumePositionMs = safeResumePosition(latest)
                )
            }
            if (mostRecentUnfinishedPair != null) {
                return ContinuationButtonState.ResumeUnfinished(
                    episode = mostRecentUnfinishedPair.first,
                    resumePositionMs = safeResumePosition(mostRecentUnfinishedPair.second)
                )
            }
            return ContinuationButtonState.InitialStart(ordered.first())
        }

        // Latest active episode was completed -> advance to next available uncompleted episode
        val latestIdx = findEpisodeMatchingProgress(latest)
        val nextEpisode = if (latestIdx >= 0) {
            ordered.drop(latestIdx + 1).firstOrNull { candidate ->
                findProgressForEpisode(candidate, progressList)?.isCompleted != true
            }
        } else {
            val latestSortable = parseSortableEpisodeNumber(latest.episodeNumber)
            ordered.firstOrNull { candidate ->
                parseSortableEpisodeNumber(candidate.number) > latestSortable &&
                    findProgressForEpisode(candidate, progressList)?.isCompleted != true
            }
        }

        if (nextEpisode != null) {
            val nextProg = findProgressForEpisode(nextEpisode, progressList)
            return if (nextProg != null && !nextProg.isCompleted && nextProg.positionMs > 0L) {
                ContinuationButtonState.ResumeUnfinished(
                    episode = nextEpisode,
                    resumePositionMs = safeResumePosition(nextProg)
                )
            } else {
                ContinuationButtonState.NextAfterCompleted(
                    episode = nextEpisode,
                    completedEpisodeNumber = latest.episodeNumber
                )
            }
        }

        // No next episode exists after the latest completed episode (e.g. final/only episode completed)
        if (mostRecentUnfinishedPair != null && mostRecentUnfinishedPair.second.positionMs > 0L) {
            return ContinuationButtonState.ResumeUnfinished(
                episode = mostRecentUnfinishedPair.first,
                resumePositionMs = safeResumePosition(mostRecentUnfinishedPair.second)
            )
        }

        return ContinuationButtonState.RewatchCompleted(
            episode = ordered.first(),
            lastCompletedEpisodeNumber = latest.episodeNumber
        )
    }

    fun findCurrentEpisodeIndex(
        episodes: List<EpisodeItem>,
        currentEpisodeNumber: String,
        currentEpisodeId: String = ""
    ): Int {
        if (episodes.isEmpty()) return -1
        if (currentEpisodeId.isNotBlank()) {
            val byId = episodes.indexOfFirst { it.id == currentEpisodeId }
            if (byId >= 0) return byId
        }
        val trimmed = currentEpisodeNumber.trim()
        val norm = normalizeEpisodeNumber(trimmed)
        return episodes.indexOfFirst { ep ->
            ep.number.trim() == trimmed ||
                (norm.isNotBlank() && normalizeEpisodeNumber(ep.number) == norm)
        }
    }

    fun getPreviousEpisode(
        episodes: List<EpisodeItem>,
        currentEpisodeNumber: String,
        currentEpisodeId: String = "",
        currentAnimeId: String = ""
    ): EpisodeItem? {
        val ordered = normalizeChronologicalOrder(episodes, currentAnimeId)
        val curIdx = findCurrentEpisodeIndex(ordered, currentEpisodeNumber, currentEpisodeId)
        return if (curIdx > 0 && curIdx <= ordered.lastIndex) {
            ordered[curIdx - 1]
        } else {
            null
        }
    }

    fun getNextEpisode(
        episodes: List<EpisodeItem>,
        currentEpisodeNumber: String,
        currentEpisodeId: String = "",
        currentAnimeId: String = ""
    ): EpisodeItem? {
        val ordered = normalizeChronologicalOrder(episodes, currentAnimeId)
        val curIdx = findCurrentEpisodeIndex(ordered, currentEpisodeNumber, currentEpisodeId)
        return if (curIdx in 0 until ordered.lastIndex) {
            ordered[curIdx + 1]
        } else {
            null
        }
    }

    fun formatEpisodeLabel(episode: EpisodeItem): String {
        return episode.title.takeIf { it.isNotBlank() } ?: "Episode ${episode.number}"
    }
}
