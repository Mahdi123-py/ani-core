package com.example.data.anicli

import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.data.models.PlaybackStream
import okhttp3.OkHttpClient

/**
 * Common contract for ani-cli-backed streaming providers.
 *
 * Implementations stay strictly isolated so modern Miruro scraping (ani-cli v5.2+)
 * and optional legacy HiAnime scraping (ani-cli v5.1.x) never leak assumptions or
 * provider-specific IDs into each other.
 */
interface AnimeProvider {
    val source: AnimeSource
    val displayName: String
    val engineVersion: String

    suspend fun search(query: String): List<AnimeItem>

    suspend fun getEpisodes(animeId: String): List<EpisodeItem>

    suspend fun getSubjectDetails(animeId: String): AnimeItem?

    suspend fun resolveStream(
        episodeId: String,
        mode: String = "sub",
        requestedAudioVariantId: String? = null,
        streamClient: OkHttpClient? = null
    ): PlaybackStream?
}
