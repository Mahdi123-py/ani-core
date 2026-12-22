package com.example.data.bangumi

import android.util.Log
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeRating
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class BangumiService(
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    private val httpClient: OkHttpClient get() = clientProvider?.invoke() ?: client
    private val userAgent = "Animeko/4.8.0 (Android; OpenAni/Animeko)"

    suspend fun getTrending(): List<AnimeItem> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://api.bgm.tv/calendar")
                .header("User-Agent", userAgent)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    logWarning("getTrending failed with HTTP ${response.code}")
                    return@withContext getFallbackTrending()
                }
                val body = response.body?.string() ?: return@withContext getFallbackTrending()
                val array = JSONArray(body)
                val items = mutableListOf<AnimeItem>()

                for (i in 0 until array.length()) {
                    val dayObj = array.optJSONObject(i) ?: continue
                    val animeList = dayObj.optJSONArray("items") ?: continue
                    for (j in 0 until animeList.length()) {
                        try {
                            val item = animeList.optJSONObject(j) ?: continue
                            val id = item.optLong("id", 0L).takeIf { it > 0L }?.toString() ?: continue
                            val nativeName = item.optNonNullString("name")
                            val name = item.optNonNullString("name_cn").takeIf { it.isNotBlank() }
                                ?: nativeName
                            val cover = extractCoverUrl(item)
                            val ratingInfo = runCatching { extractBangumiRating(item) }.getOrNull()
                            val summary = item.optNonNullString("summary")
                            val airDate = item.optNonNullString("air_date")

                            if (name.isNotBlank() && cover.isNotBlank()) {
                                items.add(
                                    AnimeItem(
                                        id = id,
                                        title = name,
                                        nativeTitle = nativeName,
                                        coverUrl = cover,
                                        rating = ratingInfo?.normalizedOutOfTen ?: 0.0,
                                        source = AnimeSource.ANIMEKO,
                                        year = airDate.take(4),
                                        description = com.example.data.anicli.AnimeDescriptionSanitizer.clean(summary),
                                        numericId = id,
                                        ratingInfo = ratingInfo
                                    )
                                )
                            }
                        } catch (e: Exception) {
                            logWarning("Skipping malformed trending item at [$i][$j]", e)
                        }
                    }
                }
                if (items.isNotEmpty()) items.take(20) else getFallbackTrending()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            logWarning("getTrending failed: ${e.message}", e)
            getFallbackTrending()
        }
    }

    suspend fun search(query: String): List<AnimeItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val request = Request.Builder()
                .url("https://api.bgm.tv/search/subject/$encoded?type=2&responseGroup=large")
                .header("User-Agent", userAgent)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val message = "Animeko (Bangumi) search failed with HTTP ${response.code}"
                    logWarning(message)
                    throw IOException(message)
                }
                val body = response.body?.string() ?: return@withContext emptyList()
                if (body.isBlank()) return@withContext emptyList()
                val root = JSONObject(body)
                val list = root.optJSONArray("list") ?: return@withContext emptyList()
                val result = mutableListOf<AnimeItem>()

                for (i in 0 until list.length()) {
                    try {
                        val item = list.optJSONObject(i) ?: continue
                        val id = item.optLong("id", 0L).takeIf { it > 0L }?.toString() ?: continue
                        val nativeName = item.optNonNullString("name")
                        val name = item.optNonNullString("name_cn").takeIf { it.isNotBlank() }
                            ?: nativeName
                        if (name.isBlank()) continue
                        val cover = extractCoverUrl(item)
                        val ratingInfo = runCatching { extractBangumiRating(item) }.getOrNull()
                        val summary = item.optNonNullString("summary")
                        val airDate = item.optNonNullString("air_date")

                        result.add(
                            AnimeItem(
                                id = id,
                                title = name,
                                nativeTitle = nativeName,
                                coverUrl = cover,
                                rating = ratingInfo?.normalizedOutOfTen ?: 0.0,
                                source = AnimeSource.ANIMEKO,
                                year = airDate.take(4),
                                description = com.example.data.anicli.AnimeDescriptionSanitizer.clean(summary),
                                numericId = id,
                                ratingInfo = ratingInfo
                            )
                        )
                    } catch (e: Exception) {
                        logWarning("Skipping malformed search item at index $i", e)
                    }
                }
                result
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            logWarning("search('$query') failed: ${e.message}", e)
            throw e
        }
    }

    suspend fun getSubjectDetails(id: String): AnimeItem? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://api.bgm.tv/v0/subjects/$id")
                .header("User-Agent", userAgent)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    logWarning("getSubjectDetails('$id') failed with HTTP ${response.code}")
                    return@withContext null
                }
                val body = response.body?.string() ?: return@withContext null
                val obj = JSONObject(body)
                val nativeName = obj.optNonNullString("name")
                val name = obj.optNonNullString("name_cn").takeIf { it.isNotBlank() } ?: nativeName
                val cover = extractCoverUrl(obj)
                val ratingInfo = runCatching { extractBangumiRating(obj) }.getOrNull()
                val summary = obj.optNonNullString("summary")
                val date = obj.optNonNullString("date")
                val eps = obj.optInt("eps", 0)

            val tagsArray = obj.optJSONArray("tags")
            val tags = mutableListOf<String>()
            if (tagsArray != null) {
                for (k in 0 until minOf(tagsArray.length(), 6)) {
                    val tagName = tagsArray.optJSONObject(k)?.optString("name")
                    if (!tagName.isNullOrBlank()) tags.add(tagName)
                }
            }

            val infobox = obj.optJSONArray("infobox")
            val aliases = mutableListOf<String>()
            var englishTitle = ""
            if (infobox != null) {
                for (i in 0 until infobox.length()) {
                    val infoObj = infobox.optJSONObject(i) ?: continue
                    val key = infoObj.optString("key")
                    if (key == "别名" || key == "英文名" || key == "English" || key == "Title") {
                        val value = infoObj.opt("value")
                        if (value is JSONArray) {
                            for (j in 0 until value.length()) {
                                val item = value.opt(j)
                                val aliasStr = if (item is JSONObject) item.optString("v") else item.toString()
                                if (aliasStr.isNotBlank()) {
                                    aliases.add(aliasStr)
                                    if (englishTitle.isBlank() && aliasStr.matches(Regex("[A-Za-z0-9 :\\-_!]+"))) {
                                        englishTitle = aliasStr
                                    }
                                }
                            }
                        } else if (value != null) {
                            val aliasStr = value.toString()
                            if (aliasStr.isNotBlank()) {
                                aliases.add(aliasStr)
                                if (englishTitle.isBlank() && aliasStr.matches(Regex("[A-Za-z0-9 :\\-_!]+"))) {
                                    englishTitle = aliasStr
                                }
                            }
                        }
                    }
                }
            }

                AnimeItem(
                    id = id,
                    title = name,
                    nativeTitle = nativeName,
                    englishTitle = englishTitle,
                    aliases = aliases,
                    coverUrl = cover,
                    rating = ratingInfo?.normalizedOutOfTen ?: 0.0,
                    episodesCount = eps,
                    source = AnimeSource.ANIMEKO,
                    year = date.take(4),
                    description = com.example.data.anicli.AnimeDescriptionSanitizer.clean(summary),
                    genres = tags,
                    numericId = id,
                    ratingInfo = ratingInfo
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            logWarning("getSubjectDetails('$id') failed: ${e.message}", e)
            null
        }
    }

    internal fun extractBangumiRating(obj: JSONObject): AnimeRating? {
        val ratingObj = obj.optJSONObject("rating") ?: return null
        val score = ratingObj.optDouble("score", 0.0)
        val totalVotes = if (ratingObj.has("total") && !ratingObj.isNull("total")) {
            ratingObj.optInt("total", 0).takeIf { it > 0 }
        } else {
            null
        }
        return AnimeRating.fromScore(
            rawValue = score,
            scale = 10,
            source = SOURCE_BANGUMI,
            voteCount = totalVotes,
            isExternal = false
        )
    }

    private fun JSONObject.optNonNullString(key: String): String {
        if (!has(key) || isNull(key)) return ""
        return optString(key, "").takeUnless { it == "null" }.orEmpty()
    }

    private fun extractCoverUrl(item: JSONObject): String {
        val images = item.optJSONObject("images") ?: return ""
        val raw = images.optNonNullString("large").takeIf { it.isNotBlank() }
            ?: images.optNonNullString("common").takeIf { it.isNotBlank() }
            ?: images.optNonNullString("medium").takeIf { it.isNotBlank() }
            ?: ""
        return raw.replace("http://", "https://")
    }

    private fun logWarning(message: String, cause: Throwable? = null) {
        runCatching {
            if (cause != null) Log.w("BangumiService", message, cause)
            else Log.w("BangumiService", message)
        }
    }

    companion object {
        const val SOURCE_BANGUMI = "Bangumi"
    }

    suspend fun getEpisodes(
        subjectId: String,
        animeTitle: String = "",
        animeAliases: List<String> = emptyList()
    ): List<EpisodeItem> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://api.bgm.tv/v0/episodes?subject_id=$subjectId&limit=100")
                .header("User-Agent", userAgent)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    logWarning("getEpisodes('$subjectId') failed with HTTP ${response.code}")
                    return@withContext emptyList()
                }
                val body = response.body?.string() ?: return@withContext emptyList()
                val root = JSONObject(body)
                val data = root.optJSONArray("data") ?: return@withContext emptyList()
                val list = mutableListOf<EpisodeItem>()

                for (i in 0 until data.length()) {
                    val ep = data.optJSONObject(i) ?: continue
                    val epId = ep.optLong("id").toString()
                    val epSort = ep.optInt("sort", i + 1).toString()
                    val epName = ep.optNonNullString("name_cn").takeIf { it.isNotBlank() }
                        ?: ep.optNonNullString("name").takeIf { it.isNotBlank() }
                        ?: "Episode $epSort"

                    list.add(
                        EpisodeItem(
                            id = epId,
                            number = epSort,
                            title = epName,
                            source = AnimeSource.ANIMEKO,
                            animeId = subjectId,
                            animeTitle = animeTitle,
                            animeAliases = animeAliases
                        )
                    )
                }
                list
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            logWarning("getEpisodes('$subjectId') failed: ${e.message}", e)
            emptyList()
        }
    }

    /**
     * Queries Bangumi episode metadata for verified calendar dates (`airdate`, YYYY-MM-DD).
     * Bangumi episode responses do not provide exact broadcast timestamps/timezones, so this
     * intentionally returns SchedulePrecision.DATE_ONLY_NO_TIME rather than synthesizing a countdown.
     */
    suspend fun getSubjectScheduleDateOnly(
        subjectId: String,
        title: String = "",
        nowUtcMillis: Long = System.currentTimeMillis()
    ): com.example.data.schedule.ScheduleFetchResult = withContext(Dispatchers.IO) {
        val numericId = subjectId.trim()
        if (!numericId.all { it.isDigit() } || numericId.isBlank()) {
            return@withContext com.example.data.schedule.ScheduleFetchResult.NotMatched("Not a numeric Bangumi ID")
        }

        try {
            val request = Request.Builder()
                .url("https://api.bgm.tv/v0/episodes?subject_id=$numericId&type=0&limit=100")
                .header("User-Agent", userAgent)
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext com.example.data.schedule.ScheduleFetchResult.NetworkError("HTTP ${response.code}")
                }
                val root = JSONObject(body)
                val data = root.optJSONArray("data")
                    ?: return@withContext com.example.data.schedule.ScheduleFetchResult.NotMatched("No episodes data")

                val dateNodes = mutableListOf<com.example.data.models.ScheduledEpisodeEntry>()
                for (i in 0 until data.length()) {
                    val ep = data.optJSONObject(i) ?: continue
                    val epSort = ep.optInt("sort", ep.optInt("ep", -1))
                    val airdate = ep.optString("airdate", "").trim()
                    if (epSort > 0 && com.example.data.schedule.ReleaseTimeCalculator.parseIsoDate(airdate) != null) {
                        dateNodes.add(
                            com.example.data.models.ScheduledEpisodeEntry(
                                episodeNumber = epSort,
                                airingAtUtcMillis = null,
                                localDateIso = airdate,
                                precision = com.example.data.models.SchedulePrecision.DATE_ONLY_NO_TIME
                            )
                        )
                    }
                }

                if (dateNodes.isEmpty()) {
                    return@withContext com.example.data.schedule.ScheduleFetchResult.NotMatched("No episode dates published")
                }

                val sorted = dateNodes.sortedBy { it.localDateIso }
                val upcomingOrToday = sorted.firstOrNull { node ->
                    val delta = com.example.data.schedule.ReleaseTimeCalculator.calendarDaysFromToday(
                        node.localDateIso!!,
                        nowUtcMillis
                    )
                    delta != null && delta >= 0
                }

                if (upcomingOrToday != null) {
                    com.example.data.schedule.ScheduleFetchResult.Success(
                        com.example.data.models.AnimeReleaseSchedule(
                            animeId = subjectId,
                            matchedTitle = title,
                            airingStatus = com.example.data.models.AiringStatus.RELEASING,
                            nextEpisodeNumber = upcomingOrToday.episodeNumber,
                            nextAiringAtUtcMillis = null,
                            nextLocalDateIso = upcomingOrToday.localDateIso,
                            totalEpisodes = sorted.size,
                            precision = com.example.data.models.SchedulePrecision.DATE_ONLY_NO_TIME,
                            scheduleNodes = sorted,
                            sourceName = "Bangumi",
                            fetchedAtUtcMillis = nowUtcMillis,
                            isFromCache = false,
                            statusNote = "Exact release time unavailable"
                        )
                    )
                } else {
                    com.example.data.schedule.ScheduleFetchResult.Success(
                        com.example.data.models.AnimeReleaseSchedule(
                            animeId = subjectId,
                            matchedTitle = title,
                            airingStatus = com.example.data.models.AiringStatus.FINISHED,
                            nextEpisodeNumber = null,
                            nextAiringAtUtcMillis = null,
                            nextLocalDateIso = null,
                            totalEpisodes = sorted.size,
                            precision = com.example.data.models.SchedulePrecision.UNAVAILABLE,
                            scheduleNodes = emptyList(),
                            sourceName = "Bangumi",
                            fetchedAtUtcMillis = nowUtcMillis,
                            isFromCache = false,
                            statusNote = "No upcoming episodes scheduled"
                        )
                    )
                }
            }
        } catch (e: Exception) {
            com.example.data.schedule.ScheduleFetchResult.NetworkError(e.message ?: "Bangumi network error")
        }
    }

    private fun getFallbackTrending(): List<AnimeItem> {
        return listOf(
            AnimeItem(
                id = "467461",
                title = "Dandadan (胆大党)",
                nativeTitle = "ダンダダン",
                coverUrl = "https://lain.bgm.tv/pic/cover/l/44/7d/467461_HHw4K.jpg",
                rating = 8.4,
                source = AnimeSource.ANIMEKO,
                year = "2024",
                description = "Momo Ayase and Ken Takakura encounter occult mysteries, aliens, and yokai in a wild supernatural adventure.",
                genres = listOf("Action", "Comedy", "Supernatural"),
                numericId = "467461"
            ),
            AnimeItem(
                id = "425998",
                title = "Re:Zero Season 3",
                nativeTitle = "Re:ゼロから始める異世界生活 3rd season",
                coverUrl = "https://lain.bgm.tv/pic/cover/l/26/d6/425998_dnzr8.jpg",
                rating = 8.3,
                source = AnimeSource.ANIMEKO,
                year = "2024",
                description = "Subaru Natsuki continues his struggle against fate and despair in the city of Priestella.",
                genres = listOf("Fantasy", "Drama", "Psychological"),
                numericId = "425998"
            ),
            AnimeItem(
                id = "464376",
                title = "Makeine: Too Many Losing Heroines!",
                nativeTitle = "負けヒロインが多すぎる！",
                coverUrl = "https://lain.bgm.tv/pic/cover/l/e4/dc/464376_NsZRw.jpg",
                rating = 8.2,
                source = AnimeSource.ANIMEKO,
                year = "2024",
                description = "High school student Kazuhiko Nukumizu observes the romantic misadventures of popular losing heroines.",
                genres = listOf("Comedy", "Romance", "School"),
                numericId = "464376"
            ),
            AnimeItem(
                id = "389156",
                title = "Orb: On the Movements of the Earth",
                nativeTitle = "チ。 ―地球の運動について―",
                coverUrl = "https://lain.bgm.tv/pic/cover/l/5f/84/389156_J4gqQ.jpg",
                rating = 8.6,
                source = AnimeSource.ANIMEKO,
                year = "2024",
                description = "In 15th-century Europe, heretics risk death to prove heliocentrism and uncover the truth of the cosmos.",
                genres = listOf("Historical", "Drama"),
                numericId = "389156"
            ),
            AnimeItem(
                id = "364450",
                title = "Bleach: Thousand-Year Blood War",
                nativeTitle = "BLEACH 千年血戦篇",
                coverUrl = "https://lain.bgm.tv/pic/cover/l/2c/8e/364450_51F4Z.jpg",
                rating = 8.5,
                source = AnimeSource.ANIMEKO,
                year = "2024",
                description = "The final battle between the Soul Reapers and the Quincy empire reaches its climax.",
                genres = listOf("Action", "Shounen", "Supernatural"),
                numericId = "364450"
            )
        )
    }
}
