package com.example.data.schedule

import com.example.data.models.AiringStatus
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeReleaseSchedule
import com.example.data.models.SchedulePrecision
import com.example.data.models.ScheduledEpisodeEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class ScheduleFetchResult {
    data class Success(val schedule: AnimeReleaseSchedule) : ScheduleFetchResult()
    data class NotMatched(val reason: String) : ScheduleFetchResult()
    data class NetworkError(val message: String) : ScheduleFetchResult()
}

/**
 * Fetches trustworthy airing timestamps from AniList's public GraphQL API.
 * Strictly validates candidate title matches and season alignment so unrelated shows
 * are never attached to a tracked anime.
 */
class AniListScheduleService(
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val endpointUrl: String = DEFAULT_ENDPOINT,
    private val fallbackClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
) {
    private val httpClient: OkHttpClient get() = clientProvider?.invoke() ?: fallbackClient

    suspend fun fetchScheduleForAnime(
        anime: AnimeItem,
        nowUtcMillis: Long = System.currentTimeMillis()
    ): ScheduleFetchResult = withContext(Dispatchers.IO) {
        val searchQueries = buildCandidateQueries(anime)
        if (searchQueries.isEmpty()) {
            return@withContext ScheduleFetchResult.NotMatched("No searchable title")
        }

        var lastNetworkError: String? = null
        for (queryTerm in searchQueries) {
            when (val result = queryAniList(queryTerm, anime, nowUtcMillis)) {
                is ScheduleFetchResult.Success -> return@withContext result
                is ScheduleFetchResult.NotMatched -> continue
                is ScheduleFetchResult.NetworkError -> {
                    lastNetworkError = result.message
                    break
                }
            }
        }

        if (lastNetworkError != null) {
            ScheduleFetchResult.NetworkError(lastNetworkError)
        } else {
            ScheduleFetchResult.NotMatched("No reliable AniList match for ${anime.title}")
        }
    }

    private fun queryAniList(
        searchTerm: String,
        targetAnime: AnimeItem,
        nowUtcMillis: Long
    ): ScheduleFetchResult {
        return try {
            val payload = JSONObject().apply {
                put("query", ANILIST_SCHEDULE_QUERY)
                put("variables", JSONObject().apply {
                    put("search", searchTerm)
                })
            }
            val requestBody = payload.toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())

            val request = Request.Builder()
                .url(endpointUrl)
                .header("Accept", "application/json")
                .header("User-Agent", "AniCore/1.0 (Android)")
                .post(requestBody)
                .build()

            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return ScheduleFetchResult.NetworkError("HTTP ${response.code}")
                }
                if (rawBody.isBlank()) {
                    return ScheduleFetchResult.NetworkError("Empty response")
                }

                val parsed = parseGraphQlResponse(rawBody, targetAnime, nowUtcMillis)
                parsed
            }
        } catch (e: Exception) {
            ScheduleFetchResult.NetworkError(e.message ?: "Network failure")
        }
    }

    internal fun parseGraphQlResponse(
        jsonBody: String,
        targetAnime: AnimeItem,
        nowUtcMillis: Long = System.currentTimeMillis()
    ): ScheduleFetchResult {
        val root = try {
            JSONObject(jsonBody)
        } catch (e: Exception) {
            return ScheduleFetchResult.NetworkError("Malformed JSON: ${e.message}")
        }

        val errors = root.optJSONArray("errors")
        if (errors != null && errors.length() > 0 && root.isNull("data")) {
            val msg = errors.optJSONObject(0)?.optString("message").orEmpty().ifBlank { "API error" }
            return ScheduleFetchResult.NetworkError(msg)
        }

        val page = root.optJSONObject("data")?.optJSONObject("Page")
            ?: return ScheduleFetchResult.NotMatched("Missing Page payload")
        val mediaArray = page.optJSONArray("media") ?: JSONArray()
        if (mediaArray.length() == 0) {
            return ScheduleFetchResult.NotMatched("No candidates returned")
        }

        val candidates = mutableListOf<Pair<Double, JSONObject>>()
        for (i in 0 until mediaArray.length()) {
            val media = mediaArray.optJSONObject(i) ?: continue
            val score = scoreCandidateMatch(targetAnime, media)
            if (score >= MIN_CONFIDENCE_SCORE) {
                candidates.add(score to media)
            }
        }

        val bestMedia = candidates.maxByOrNull { it.first }?.second
            ?: return ScheduleFetchResult.NotMatched("No candidate passed title verification")

        return ScheduleFetchResult.Success(mapMediaToSchedule(targetAnime.id, bestMedia, nowUtcMillis))
    }

    private fun mapMediaToSchedule(
        animeId: String,
        media: JSONObject,
        nowUtcMillis: Long
    ): AnimeReleaseSchedule {
        val titleObj = media.optJSONObject("title")
        val matchedTitle = titleObj?.optString("english")?.takeIf { it.isNotBlank() && it != "null" }
            ?: titleObj?.optString("romaji")?.takeIf { it.isNotBlank() && it != "null" }
            ?: titleObj?.optString("native")?.takeIf { it.isNotBlank() && it != "null" }
            ?: ""

        val status = when (media.optString("status").uppercase()) {
            "RELEASING" -> AiringStatus.RELEASING
            "NOT_YET_RELEASED" -> AiringStatus.NOT_YET_RELEASED
            "FINISHED" -> AiringStatus.FINISHED
            "HIATUS" -> AiringStatus.HIATUS
            "CANCELLED" -> AiringStatus.CANCELLED
            else -> AiringStatus.UNKNOWN
        }

        val totalEpisodes = if (media.isNull("episodes")) null else media.optInt("episodes").takeIf { it > 0 }

        val nodesList = mutableListOf<ScheduledEpisodeEntry>()
        val scheduleNodes = media.optJSONObject("airingSchedule")?.optJSONArray("nodes")
        if (scheduleNodes != null) {
            for (i in 0 until scheduleNodes.length()) {
                val node = scheduleNodes.optJSONObject(i) ?: continue
                val epNum = node.optInt("episode", -1)
                val airingAtSec = node.optLong("airingAt", -1L)
                if (epNum > 0 && airingAtSec > 0L) {
                    val millis = airingAtSec * 1000L
                    nodesList.add(
                        ScheduledEpisodeEntry(
                            episodeNumber = epNum,
                            airingAtUtcMillis = millis,
                            localDateIso = ReleaseTimeCalculator.toLocalDateIso(millis),
                            precision = SchedulePrecision.EXACT_UTC_INSTANT
                        )
                    )
                }
            }
        }

        val nextObj = media.optJSONObject("nextAiringEpisode")
        val nextEpFromObj = nextObj?.optInt("episode", -1)?.takeIf { it > 0 }
        val nextSecFromObj = nextObj?.optLong("airingAt", -1L)?.takeIf { it > 0L }
        val nextMillisFromObj = nextSecFromObj?.times(1000L)

        if (nextEpFromObj != null && nextMillisFromObj != null &&
            nodesList.none { it.episodeNumber == nextEpFromObj && it.airingAtUtcMillis == nextMillisFromObj }
        ) {
            nodesList.add(
                ScheduledEpisodeEntry(
                    episodeNumber = nextEpFromObj,
                    airingAtUtcMillis = nextMillisFromObj,
                    localDateIso = ReleaseTimeCalculator.toLocalDateIso(nextMillisFromObj),
                    precision = SchedulePrecision.EXACT_UTC_INSTANT
                )
            )
        }

        val dedupedNodes = nodesList
            .distinctBy { "${it.episodeNumber}_${it.airingAtUtcMillis}" }
            .sortedBy { it.airingAtUtcMillis ?: Long.MAX_VALUE }

        val upcomingNode = dedupedNodes.firstOrNull { (it.airingAtUtcMillis ?: 0L) > nowUtcMillis }
        val effectiveNextEp = upcomingNode?.episodeNumber ?: nextEpFromObj
        val effectiveNextMillis = upcomingNode?.airingAtUtcMillis ?: nextMillisFromObj

        // Also check startDate if NOT_YET_RELEASED with no exact nextAiringEpisode yet
        val startDateIso = extractFuzzyDateIso(media.optJSONObject("startDate"))

        return when {
            effectiveNextMillis != null && effectiveNextEp != null -> {
                AnimeReleaseSchedule(
                    animeId = animeId,
                    matchedTitle = matchedTitle,
                    airingStatus = status,
                    nextEpisodeNumber = effectiveNextEp,
                    nextAiringAtUtcMillis = effectiveNextMillis,
                    nextLocalDateIso = ReleaseTimeCalculator.toLocalDateIso(effectiveNextMillis),
                    totalEpisodes = totalEpisodes,
                    precision = SchedulePrecision.EXACT_UTC_INSTANT,
                    scheduleNodes = dedupedNodes,
                    sourceName = "AniList",
                    fetchedAtUtcMillis = nowUtcMillis,
                    isFromCache = false
                )
            }
            dedupedNodes.isNotEmpty() -> {
                // Keep exact nodes (e.g., episode aired earlier today!) so Today's Released badge remains accurate
                val latest = dedupedNodes.last()
                AnimeReleaseSchedule(
                    animeId = animeId,
                    matchedTitle = matchedTitle,
                    airingStatus = status,
                    nextEpisodeNumber = latest.episodeNumber,
                    nextAiringAtUtcMillis = latest.airingAtUtcMillis,
                    nextLocalDateIso = latest.localDateIso,
                    totalEpisodes = totalEpisodes,
                    precision = SchedulePrecision.EXACT_UTC_INSTANT,
                    scheduleNodes = dedupedNodes,
                    sourceName = "AniList",
                    fetchedAtUtcMillis = nowUtcMillis,
                    isFromCache = false
                )
            }
            status == AiringStatus.NOT_YET_RELEASED && startDateIso != null -> {
                AnimeReleaseSchedule(
                    animeId = animeId,
                    matchedTitle = matchedTitle,
                    airingStatus = status,
                    nextEpisodeNumber = 1,
                    nextAiringAtUtcMillis = null,
                    nextLocalDateIso = startDateIso,
                    totalEpisodes = totalEpisodes,
                    precision = SchedulePrecision.DATE_ONLY_NO_TIME,
                    scheduleNodes = listOf(
                        ScheduledEpisodeEntry(
                            episodeNumber = 1,
                            airingAtUtcMillis = null,
                            localDateIso = startDateIso,
                            precision = SchedulePrecision.DATE_ONLY_NO_TIME
                        )
                    ),
                    sourceName = "AniList",
                    fetchedAtUtcMillis = nowUtcMillis,
                    isFromCache = false,
                    statusNote = "Exact broadcast time unavailable"
                )
            }
            else -> {
                val note = when (status) {
                    AiringStatus.FINISHED -> "Series finished airing"
                    AiringStatus.CANCELLED -> "Series cancelled"
                    AiringStatus.HIATUS -> "Currently on hiatus — no release date announced"
                    AiringStatus.NOT_YET_RELEASED -> "Premiere date not announced yet"
                    else -> "Next episode schedule not announced"
                }
                AnimeReleaseSchedule(
                    animeId = animeId,
                    matchedTitle = matchedTitle,
                    airingStatus = status,
                    nextEpisodeNumber = null,
                    nextAiringAtUtcMillis = null,
                    nextLocalDateIso = null,
                    totalEpisodes = totalEpisodes,
                    precision = SchedulePrecision.UNAVAILABLE,
                    scheduleNodes = emptyList(),
                    sourceName = "AniList",
                    fetchedAtUtcMillis = nowUtcMillis,
                    isFromCache = false,
                    statusNote = note
                )
            }
        }
    }

    private fun extractFuzzyDateIso(obj: JSONObject?): String? {
        if (obj == null) return null
        val y = if (obj.isNull("year")) null else obj.optInt("year", -1).takeIf { it > 1900 }
        val m = if (obj.isNull("month")) null else obj.optInt("month", -1).takeIf { it in 1..12 }
        val d = if (obj.isNull("day")) null else obj.optInt("day", -1).takeIf { it in 1..31 }
        if (y == null || m == null || d == null) return null
        return String.format(java.util.Locale.US, "%04d-%02d-%02d", y, m, d)
    }

    private fun buildCandidateQueries(anime: AnimeItem): List<String> {
        val raw = mutableListOf<String>()
        if (anime.nativeTitle.isNotBlank()) raw.add(anime.nativeTitle)
        if (anime.englishTitle.isNotBlank()) raw.add(anime.englishTitle)
        if (anime.title.isNotBlank()) {
            raw.add(anime.title)
            val stripped = anime.title.replace(Regex("\\s*\\([^)]*\\)"), "").trim()
            if (stripped.isNotBlank()) raw.add(stripped)
        }
        anime.aliases.forEach { alias ->
            if (alias.isNotBlank()) raw.add(alias.trim())
        }
        return raw.distinct().take(4)
    }

    internal fun scoreCandidateMatch(anime: AnimeItem, media: JSONObject): Double {
        val animeTitles = buildSet {
            add(anime.title)
            add(anime.nativeTitle)
            add(anime.englishTitle)
            addAll(anime.aliases)
            val stripped = anime.title.replace(Regex("\\s*\\([^)]*\\)"), "").trim()
            if (stripped.isNotBlank()) add(stripped)
        }.mapNotNull { normalizeTitle(it).takeIf { norm -> norm.isNotBlank() } }.toSet()

        if (animeTitles.isEmpty()) return 0.0

        val candidateTitles = mutableListOf<String>()
        val titleObj = media.optJSONObject("title")
        if (titleObj != null) {
            listOf("romaji", "english", "native").forEach { key ->
                val v = titleObj.optString(key)
                if (v.isNotBlank() && v != "null") candidateTitles.add(v)
            }
        }
        val synonyms = media.optJSONArray("synonyms")
        if (synonyms != null) {
            for (i in 0 until synonyms.length()) {
                val syn = synonyms.optString(i)
                if (syn.isNotBlank() && syn != "null") candidateTitles.add(syn)
            }
        }

        val normalizedCandidates = candidateTitles
            .mapNotNull { normalizeTitle(it).takeIf { norm -> norm.isNotBlank() } }
            .distinct()

        if (normalizedCandidates.isEmpty()) return 0.0

        var bestScore = 0.0
        for (aTitle in animeTitles) {
            for (cTitle in normalizedCandidates) {
                val seasonMismatch = hasSeasonMismatch(aTitle, cTitle)
                if (aTitle == cTitle && !seasonMismatch) {
                    return 1.0
                }
                val tokenScore = tokenJaccard(aTitle, cTitle)
                val adjusted = if (seasonMismatch) tokenScore * 0.45 else tokenScore
                if (adjusted > bestScore) {
                    bestScore = adjusted
                }
            }
        }

        // Small year bonus if matching exact release year (within +/-1 year tolerance for seasonal boundaries)
        val targetYear = anime.year.trim().toIntOrNull()
        val mediaYear = media.optJSONObject("startDate")?.optInt("year", 0)?.takeIf { it > 0 }
        if (targetYear != null && mediaYear != null && bestScore >= 0.55) {
            if (kotlin.math.abs(targetYear - mediaYear) <= 1) {
                bestScore = (bestScore + 0.1).coerceAtMost(0.99)
            } else {
                bestScore *= 0.8
            }
        }

        return bestScore
    }

    private fun normalizeTitle(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[’'`]"), "")
            .replace(Regex("[^\\p{L}\\p{Nd}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun tokenJaccard(a: String, b: String): Double {
        val tokensA = a.split(" ").filter { it.isNotBlank() }.toSet()
        val tokensB = b.split(" ").filter { it.isNotBlank() }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0
        val intersection = tokensA.intersect(tokensB).size
        val union = tokensA.union(tokensB).size
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    private fun hasSeasonMismatch(a: String, b: String): Boolean {
        val seasonRegex = Regex("(?:season\\s*|s|part\\s*|cour\\s*)(\\d+)|\\b(\\d+)(?:nd|rd|th)\\s+season")
        val numsA = seasonRegex.findAll(a).mapNotNull { m ->
            m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toIntOrNull()
        }.toSet()
        val numsB = seasonRegex.findAll(b).mapNotNull { m ->
            m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toIntOrNull()
        }.toSet()
        if (numsA.isEmpty() && numsB.isEmpty()) return false
        if (numsA != numsB) return true
        return false
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://graphql.anilist.co"
        private const val MIN_CONFIDENCE_SCORE = 0.72

        private val ANILIST_SCHEDULE_QUERY = """
            query (${'$'}search: String) {
              Page(page: 1, perPage: 6) {
                media(search: ${'$'}search, type: ANIME) {
                  id
                  status
                  episodes
                  title {
                    romaji
                    english
                    native
                  }
                  synonyms
                  startDate {
                    year
                    month
                    day
                  }
                  nextAiringEpisode {
                    episode
                    airingAt
                  }
                  airingSchedule(perPage: 25) {
                    nodes {
                      episode
                      airingAt
                    }
                  }
                }
              }
            }
        """.trimIndent()
    }
}
