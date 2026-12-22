package com.example.data.metadata

import com.example.data.anicli.AnimeDescriptionSanitizer
import com.example.data.anicli.MiruroProvider
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeRating
import com.example.data.models.AnimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

sealed class ExternalMetadataResult {
    data class Matched(
        val externalId: Int,
        val matchedBy: MatchMethod,
        val rating: AnimeRating?,
        val description: String,
        val fetchedAtMs: Long
    ) : ExternalMetadataResult()

    data class Unavailable(
        val reason: String,
        val cacheable: Boolean
    ) : ExternalMetadataResult()
}

enum class MatchMethod {
    ANILIST_ID,
    MAL_ID,
    STRICT_TITLE
}

/**
 * Conservative external metadata fallback backed by AniList's public GraphQL API
 * (`https://graphql.anilist.co`, already used by `AniListScheduleService`; zero API keys).
 *
 * Design guarantees:
 * - Only called when a provider item genuinely lacks a valid rating or description.
 * - Never overwrites valid direct provider ratings or descriptions.
 * - Prefers verified exact external IDs (`anilistId` / `malId` from Miruro's composite ID).
 *   Never assumes Bangumi or HiAnime numeric IDs are AniList/MAL IDs.
 * - For title-based fallback, enforces strict normalized title/alias similarity, year alignment,
 *   season/part checks, and an ambiguity margin — rejecting uncertain matches.
 * - Never treats `popularity` or `favourites` as a rating, and never invents vote counts.
 * - Preserves AniList's native `/100` scale and attributes `source = "AniList"`.
 */
class ExternalMetadataEnricher(
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val endpointUrl: String = DEFAULT_ENDPOINT,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val fallbackClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    private val httpClient: OkHttpClient get() = clientProvider?.invoke() ?: fallbackClient

    private data class CacheEntry(
        val result: ExternalMetadataResult,
        val expiresAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ExternalMetadataResult>>()

    fun clearCache() {
        cache.clear()
        inFlight.clear()
    }

    /**
     * Enriches [anime] with missing rating and/or description from AniList without overwriting
     * any valid direct provider values.
     */
    suspend fun enrichIfNeeded(anime: AnimeItem): AnimeItem {
        val currentDesc = AnimeDescriptionSanitizer.clean(anime.description)
        val currentRating = anime.effectiveRating
        val needsRating = currentRating == null
        val needsDescription = currentDesc.isBlank()
        if (!needsRating && !needsDescription) {
            return if (currentDesc != anime.description) anime.copy(description = currentDesc) else anime
        }

        return when (val result = fetchMetadata(anime)) {
            is ExternalMetadataResult.Matched -> {
                val mergedRating = currentRating ?: result.rating
                val mergedDesc = currentDesc.ifBlank { result.description }
                anime.copy(
                    rating = mergedRating?.normalizedOutOfTen ?: 0.0,
                    ratingInfo = mergedRating,
                    description = mergedDesc
                )
            }
            is ExternalMetadataResult.Unavailable -> {
                if (currentDesc != anime.description) anime.copy(description = currentDesc) else anime
            }
        }
    }

    suspend fun fetchMetadata(anime: AnimeItem): ExternalMetadataResult = withContext(Dispatchers.IO) {
        val cacheKey = "${anime.source.name}:${anime.id.trim()}"
        val now = clockMs()
        cache[cacheKey]?.let { entry ->
            if (now < entry.expiresAtMs) return@withContext entry.result
        }

        val newDeferred = CompletableDeferred<ExternalMetadataResult>()
        val existingDeferred = inFlight.putIfAbsent(cacheKey, newDeferred)
        if (existingDeferred != null) {
            return@withContext existingDeferred.await()
        }

        try {
            val result = executeLookup(anime, now)
            val ttl = when (result) {
                is ExternalMetadataResult.Matched -> POSITIVE_CACHE_TTL_MS
                is ExternalMetadataResult.Unavailable -> if (result.cacheable) NEGATIVE_CACHE_TTL_MS else 0L
            }
            if (ttl > 0L) {
                cache[cacheKey] = CacheEntry(result = result, expiresAtMs = now + ttl)
            }
            newDeferred.complete(result)
            result
        } catch (ce: CancellationException) {
            newDeferred.cancel(ce)
            throw ce
        } catch (e: Exception) {
            val err = ExternalMetadataResult.Unavailable(
                reason = e.message ?: "External lookup failed",
                cacheable = false
            )
            newDeferred.complete(err)
            err
        } finally {
            inFlight.remove(cacheKey, newDeferred)
        }
    }

    private fun executeLookup(anime: AnimeItem, nowMs: Long): ExternalMetadataResult {
        if (anime.source == AnimeSource.MIRURO) {
            val anilistId = MiruroProvider.extractAniListId(anime.id).toIntOrNull()?.takeIf { it > 0 }
            val malId = MiruroProvider.extractMalId(anime.id).toIntOrNull()?.takeIf { it > 0 }
            if (anilistId != null) {
                when (val byId = queryById(anilistId = anilistId, malId = null, nowMs = nowMs)) {
                    is ExternalMetadataResult.Matched -> return byId
                    is ExternalMetadataResult.Unavailable -> if (!byId.cacheable) return byId
                }
            }
            if (malId != null) {
                when (val byMal = queryById(anilistId = null, malId = malId, nowMs = nowMs)) {
                    is ExternalMetadataResult.Matched -> return byMal
                    is ExternalMetadataResult.Unavailable -> if (!byMal.cacheable) return byMal
                }
            }
        }

        val queries = buildCandidateQueries(anime)
        if (queries.isEmpty()) {
            return ExternalMetadataResult.Unavailable("No searchable title", cacheable = true)
        }

        var lastNetworkError: ExternalMetadataResult.Unavailable? = null
        var lastReason = "No high-confidence AniList match"
        for (queryTerm in queries) {
            when (val res = queryBySearch(queryTerm, anime, nowMs)) {
                is ExternalMetadataResult.Matched -> return res
                is ExternalMetadataResult.Unavailable -> {
                    if (!res.cacheable) {
                        lastNetworkError = res
                        break
                    } else {
                        lastReason = res.reason
                    }
                }
            }
        }

        return lastNetworkError ?: ExternalMetadataResult.Unavailable(lastReason, cacheable = true)
    }

    private fun queryById(
        anilistId: Int?,
        malId: Int?,
        nowMs: Long
    ): ExternalMetadataResult {
        val (query, variables, method) = when {
            anilistId != null -> Triple(
                QUERY_BY_ANILIST_ID,
                JSONObject().put("id", anilistId),
                MatchMethod.ANILIST_ID
            )
            malId != null -> Triple(
                QUERY_BY_MAL_ID,
                JSONObject().put("idMal", malId),
                MatchMethod.MAL_ID
            )
            else -> return ExternalMetadataResult.Unavailable("Missing external ID", cacheable = true)
        }

        val responseJson = executeGraphQl(query, variables)
            ?: return ExternalMetadataResult.Unavailable("Network error querying AniList by ID", cacheable = false)
        val media = responseJson.optJSONObject("data")?.optJSONObject("Media")
            ?: return ExternalMetadataResult.Unavailable("AniList ID not found", cacheable = true)
        return parseMediaObject(media, method, nowMs)
            ?: ExternalMetadataResult.Unavailable("AniList media missing metadata", cacheable = true)
    }

    private fun queryBySearch(
        searchTerm: String,
        target: AnimeItem,
        nowMs: Long
    ): ExternalMetadataResult {
        val variables = JSONObject().put("search", searchTerm)
        val responseJson = executeGraphQl(QUERY_BY_SEARCH, variables)
            ?: return ExternalMetadataResult.Unavailable("Network error querying AniList search", cacheable = false)
        val mediaArray = responseJson.optJSONObject("data")
            ?.optJSONObject("Page")
            ?.optJSONArray("media")
            ?: return ExternalMetadataResult.Unavailable("Empty AniList search response", cacheable = true)

        val selected = selectBestConservativeMatch(target, mediaArray)
            ?: return ExternalMetadataResult.Unavailable("No unambiguous AniList match for '$searchTerm'", cacheable = true)

        return parseMediaObject(selected, MatchMethod.STRICT_TITLE, nowMs)
            ?: ExternalMetadataResult.Unavailable("Matched AniList media lacked rating/description", cacheable = true)
    }

    private fun executeGraphQl(query: String, variables: JSONObject): JSONObject? {
        return try {
            val payload = JSONObject().apply {
                put("query", query)
                put("variables", variables)
            }
            val body = payload.toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url(endpointUrl)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", "AniCore/1.0 (Android)")
                .post(body)
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val raw = response.body?.string().orEmpty()
                if (raw.isBlank()) return null
                val json = JSONObject(raw)
                if (json.optJSONArray("errors") != null && json.isNull("data")) return null
                json
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseMediaObject(
        media: JSONObject,
        method: MatchMethod,
        nowMs: Long
    ): ExternalMetadataResult.Matched? {
        val externalId = media.optInt("id", 0)
        if (externalId <= 0) return null

        val avgScore = if (media.has("averageScore") && !media.isNull("averageScore")) {
            media.optDouble("averageScore", 0.0)
        } else {
            0.0
        }
        val rating = AnimeRating.fromScore(
            rawValue = avgScore,
            scale = 100,
            source = SOURCE_ANILIST,
            voteCount = null,
            lastUpdated = nowMs,
            isExternal = true
        )

        val rawDesc = if (media.has("description") && !media.isNull("description")) {
            media.optString("description", "")
        } else {
            ""
        }
        val cleanDesc = AnimeDescriptionSanitizer.clean(rawDesc)

        if (rating == null && cleanDesc.isBlank()) return null
        return ExternalMetadataResult.Matched(
            externalId = externalId,
            matchedBy = method,
            rating = rating,
            description = cleanDesc,
            fetchedAtMs = nowMs
        )
    }

    internal fun selectBestConservativeMatch(target: AnimeItem, candidates: JSONArray): JSONObject? {
        val targetTitles = collectTargetTitles(target)
        if (targetTitles.isEmpty()) return null
        val targetYear = target.year.trim().take(4).toIntOrNull()?.takeIf { it in 1950..2100 }
        val normalizedTargets = targetTitles.map(::normalizeTitle).filter { it.isNotBlank() }.toSet()
        if (normalizedTargets.isEmpty()) return null

        data class ScoredCandidate(val obj: JSONObject, val score: Double)
        val scored = mutableListOf<ScoredCandidate>()

        for (i in 0 until candidates.length()) {
            val media = candidates.optJSONObject(i) ?: continue
            val candidateYear = media.optJSONObject("startDate")?.optInt("year", 0)?.takeIf { it > 0 }

            if (targetYear != null && candidateYear != null && abs(targetYear - candidateYear) >= 2) {
                continue
            }

            val candidateTitles = collectCandidateTitles(media)
            val normalizedCandidates = candidateTitles.map(::normalizeTitle).filter { it.isNotBlank() }.toSet()
            if (normalizedCandidates.isEmpty()) continue

            val primaryTarget = normalizeTitle(target.englishTitle.ifBlank { target.title })
            val primaryCand = normalizeTitle(
                media.optJSONObject("title")?.let {
                    it.optString("english").ifBlank { it.optString("romaji") }
                }.orEmpty()
            )
            if (hasSeasonMismatch(primaryTarget, primaryCand)) continue

            val candFormat = media.optString("format", "").uppercase(Locale.US)
            if (hasInstallmentMarkerMismatch(primaryTarget, candFormat)) continue

            var bestTitleScore = 0.0
            for (t in normalizedTargets) {
                for (c in normalizedCandidates) {
                    val sim = computeTitleSimilarity(t, c)
                    if (sim > bestTitleScore) bestTitleScore = sim
                }
            }

            val requiredTitleScore = if (targetYear != null && candidateYear != null && targetYear == candidateYear) {
                MIN_SCORE_WITH_EXACT_YEAR
            } else {
                MIN_SCORE_WITHOUT_EXACT_YEAR
            }
            if (bestTitleScore < requiredTitleScore) continue

            val yearBonus = when {
                targetYear != null && candidateYear != null && targetYear == candidateYear -> 0.12
                else -> 0.0
            }
            val finalScore = (bestTitleScore + yearBonus).coerceAtMost(1.0)
            scored.add(ScoredCandidate(media, finalScore))
        }

        if (scored.isEmpty()) return null
        val sorted = scored.sortedByDescending { it.score }
        val top = sorted[0]
        if (sorted.size >= 2) {
            val runnerUp = sorted[1]
            if (top.score - runnerUp.score < AMBIGUITY_MARGIN) return null
        }
        return top.obj
    }

    private fun buildCandidateQueries(anime: AnimeItem): List<String> {
        return listOf(anime.englishTitle, anime.title, anime.nativeTitle)
            .plus(anime.aliases)
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinctBy { it.lowercase(Locale.US) }
            .take(3)
    }

    private fun collectTargetTitles(anime: AnimeItem): List<String> {
        return buildList {
            if (anime.title.isNotBlank()) add(anime.title)
            if (anime.englishTitle.isNotBlank()) add(anime.englishTitle)
            if (anime.nativeTitle.isNotBlank()) add(anime.nativeTitle)
            addAll(anime.aliases.filter { it.isNotBlank() })
        }
    }

    private fun collectCandidateTitles(media: JSONObject): List<String> {
        return buildList {
            val titleObj = media.optJSONObject("title")
            if (titleObj != null) {
                titleObj.optString("romaji").takeIf { it.isNotBlank() && it != "null" }?.let(::add)
                titleObj.optString("english").takeIf { it.isNotBlank() && it != "null" }?.let(::add)
                titleObj.optString("native").takeIf { it.isNotBlank() && it != "null" }?.let(::add)
            }
            val synonyms = media.optJSONArray("synonyms")
            if (synonyms != null) {
                for (i in 0 until synonyms.length()) {
                    synonyms.optString(i).takeIf { it.isNotBlank() && it != "null" }?.let(::add)
                }
            }
        }
    }

    private fun normalizeTitle(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(Regex("""\([^)]*\)|\[[^\]]*]"""), " ")
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun computeTitleSimilarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 0.90
        if (hasSeasonMismatch(a, b)) return 0.0
        val tokensA = a.split(' ').filter { it.isNotBlank() }.toSet()
        val tokensB = b.split(' ').filter { it.isNotBlank() }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0
        val intersection = tokensA.intersect(tokensB).size
        val union = tokensA.union(tokensB).size
        if (union == 0) return 0.0
        val jaccard = intersection.toDouble() / union.toDouble()
        return jaccard * 0.88
    }

    private fun hasSeasonMismatch(a: String, b: String): Boolean {
        val seasonRegex = Regex("""(?:season\s*|s|part\s*|cour\s*)(\d+)|\b(\d+)(?:nd|rd|th)\s+season""")
        val numsA = seasonRegex.findAll(a).mapNotNull { m ->
            m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toIntOrNull()
        }.toSet()
        val numsB = seasonRegex.findAll(b).mapNotNull { m ->
            m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toIntOrNull()
        }.toSet()
        if (numsA.isEmpty() && numsB.isEmpty()) return false
        return numsA != numsB
    }

    private fun hasInstallmentMarkerMismatch(normalizedTitle: String, candidateFormat: String): Boolean {
        if (candidateFormat.isBlank()) return false
        val asksMovie = Regex("""\b(movie|film)\b""").containsMatchIn(normalizedTitle)
        if (asksMovie && candidateFormat != "MOVIE") return true
        val asksOva = Regex("""\bova\b""").containsMatchIn(normalizedTitle)
        if (asksOva && candidateFormat != "OVA" && candidateFormat != "SPECIAL") return true
        return false
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://graphql.anilist.co"
        const val SOURCE_ANILIST = "AniList"

        private const val POSITIVE_CACHE_TTL_MS = 6L * 60 * 60 * 1000
        private const val NEGATIVE_CACHE_TTL_MS = 30L * 60 * 1000
        private const val MIN_SCORE_WITH_EXACT_YEAR = 0.78
        private const val MIN_SCORE_WITHOUT_EXACT_YEAR = 0.88
        private const val AMBIGUITY_MARGIN = 0.08

        private val QUERY_BY_ANILIST_ID = """
            query (${'$'}id: Int) {
              Media(id: ${'$'}id, type: ANIME) {
                id
                averageScore
                description(asHtml: false)
              }
            }
        """.trimIndent()

        private val QUERY_BY_MAL_ID = """
            query (${'$'}idMal: Int) {
              Media(idMal: ${'$'}idMal, type: ANIME) {
                id
                averageScore
                description(asHtml: false)
              }
            }
        """.trimIndent()

        private val QUERY_BY_SEARCH = """
            query (${'$'}search: String) {
              Page(page: 1, perPage: 6) {
                media(search: ${'$'}search, type: ANIME) {
                  id
                  format
                  averageScore
                  description(asHtml: false)
                  title {
                    romaji
                    english
                    native
                  }
                  synonyms
                  startDate {
                    year
                  }
                }
              }
            }
        """.trimIndent()
    }
}
