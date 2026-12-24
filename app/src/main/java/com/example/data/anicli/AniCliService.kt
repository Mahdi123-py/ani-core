package com.example.data.anicli

import android.util.Base64
import android.util.Log
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.AudioVariantOption
import com.example.data.models.EpisodeItem
import com.example.data.models.HlsAudioTrack
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Native Kotlin implementation of the ani-cli scraping and stream resolution engine.
 * Fully isolated - errors will never crash the application.
 */
class AniCliService(
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val httpClient: OkHttpClient get() = clientProvider?.invoke() ?: client

    companion object {
        private const val TAG = "AniCliService"
        private const val BASE_URL = "https://hianime.at"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        private val XOR_KEY = "otaku-embed-v1".toByteArray(Charsets.UTF_8)
        private const val STREAM_IO_BUFFER_BYTES = 256 * 1024
        private const val STREAM_CHUNK_BYTES = 64 * 1024
        private const val PROGRESS_EMIT_INTERVAL_MS = 350L
        private const val META_SYNC_INTERVAL_MS = 1000L
        private const val HLS_PIPELINE_CONCURRENCY = 2
        internal const val MAX_SUBTITLE_BYTES = 16L * 1024L * 1024L

        internal fun readBoundedUtf8(
            input: java.io.InputStream,
            maxBytes: Long = MAX_SUBTITLE_BYTES
        ): String {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw java.io.IOException("Subtitle response exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MB)")
                }
                out.write(buf, 0, read)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private data class FetchedHlsSegment(
        val videoFile: java.io.File,
        val audioFile: java.io.File?
    )

    suspend fun search(query: String): List<AnimeItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "$BASE_URL/search?keyword=$encoded"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", BASE_URL)
                .build()

            val response = httpClient.newCall(request).execute()
            val html = response.body?.string() ?: return@runCatching emptyList()

            parseSearchHtml(html)
        }.getOrElse { error ->
            Log.e(TAG, "ani-cli search failed safely: ${error.message}", error)
            emptyList()
        }
    }

    private fun parseSearchHtml(html: String): List<AnimeItem> {
        val items = mutableListOf<AnimeItem>()
        // Flatten or process sections
        val cleanHtml = if (html.contains("id=\"main-sidebar\"")) {
            html.substringBefore("id=\"main-sidebar\"")
        } else {
            html
        }

        // Regex to extract cards
        val cardPattern = Pattern.compile(
            """<div class="flw-item[\s\S]*?<h3 class="film-name">\s*<a\s+href="[^"]*/([^"/]+)"\s+title="([^"]+)"""",
            Pattern.CASE_INSENSITIVE
        )
        val matcher = cardPattern.matcher(cleanHtml)
        val posterPattern = Pattern.compile("""<img[^>]+src="([^"]+)"""", Pattern.CASE_INSENSITIVE)

        while (matcher.find()) {
            val cardChunk = matcher.group(0).orEmpty()
            val slugWithId = matcher.group(1).orEmpty()
            val title = matcher.group(2).orEmpty()

            val pMatcher = posterPattern.matcher(cardChunk)
            val posterUrl = if (pMatcher.find()) pMatcher.group(1).orEmpty() else ""
            val numericId = slugWithId.substringAfterLast("-", "")

            if (slugWithId.isNotBlank() && title.isNotBlank()) {
                val realRating = parseScoreFromHtml(cardChunk)
                items.add(
                    AnimeItem(
                        id = slugWithId,
                        title = unescapeHtml(title),
                        coverUrl = posterUrl.ifBlank { "https://cdn.anipixcdn.co/thumbnail/71a3cb155f8dc89bf3d0365288219936.jpg" },
                        rating = realRating?.normalizedOutOfTen ?: 0.0,
                        source = AnimeSource.ANI_CLI,
                        numericId = numericId,
                        description = "",
                        ratingInfo = realRating
                    )
                )
            }
        }

        // Fallback pattern if first pattern didn't match
        if (items.isEmpty()) {
            val fallbackPattern = Pattern.compile(
                """<h3 class="film-name">\s*<a[^>]*href="[^"]*/([^"/]+)"[^>]*title="([^"]+)"""",
                Pattern.CASE_INSENSITIVE
            )
            val fbMatcher = fallbackPattern.matcher(cleanHtml)
            while (fbMatcher.find()) {
                val slug = fbMatcher.group(1).orEmpty()
                val title = fbMatcher.group(2).orEmpty()
                val numericId = slug.substringAfterLast("-", "")
                items.add(
                    AnimeItem(
                        id = slug,
                        title = unescapeHtml(title),
                        coverUrl = "https://cdn.anipixcdn.co/thumbnail/71a3cb155f8dc89bf3d0365288219936.jpg",
                        rating = 0.0,
                        source = AnimeSource.ANI_CLI,
                        numericId = numericId,
                        description = "",
                        ratingInfo = null
                    )
                )
            }
        }

        return items
    }

    /**
     * Fetches the live HiAnime homepage (`https://hianime.at/home`) and extracts only
     * the real sections present in the returned HTML (e.g., Trending, Top Airing,
     * Most Popular, Latest Episode). Returns an empty list on error rather than
     * fabricating placeholder entries.
     */
    suspend fun fetchHomeSections(): List<com.example.data.models.HomeCategory> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$BASE_URL/home")
            .header("User-Agent", USER_AGENT)
            .header("Referer", BASE_URL)
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use emptyList()
            val html = response.body?.string().orEmpty()
            if (html.isBlank()) return@use emptyList()
            parseHomeSectionsHtml(html)
        }
    }

    internal fun parseHomeSectionsHtml(html: String): List<com.example.data.models.HomeCategory> {
        if (html.isBlank()) return emptyList()
        val sections = mutableListOf<com.example.data.models.HomeCategory>()
        val seenSectionTitles = HashSet<String>()

        // 1. Trending carousel/slider (if present)
        val trendingBlockPattern = Pattern.compile(
            """id="trending-home"[\s\S]*?(?=<div[^>]+id="anime-featured"|<section[^>]+class="block_area|$)""",
            Pattern.CASE_INSENSITIVE
        )
        val trendingMatcher = trendingBlockPattern.matcher(html)
        if (trendingMatcher.find()) {
            val trendingItems = parseHomeCardItems(
                chunk = trendingMatcher.group(0).orEmpty(),
                isTrendingSlider = true
            )
            if (trendingItems.isNotEmpty()) {
                seenSectionTitles.add("trending")
                sections.add(
                    com.example.data.models.HomeCategory(
                        id = "hianime:trending",
                        title = "Trending",
                        source = AnimeSource.HIANIME,
                        items = trendingItems
                    )
                )
            }
        }

        // 2. Featured columns (Top Airing, Most Popular, Most Favorite, Latest Completed)
        val featuredSplit = html.split(Regex("""(?=<div[^>]*class="[^"]*anif-block-header[^"]*")""", RegexOption.IGNORE_CASE))
        val featuredHeaderPattern = Pattern.compile(
            """<div[^>]*class="[^"]*anif-block-header[^"]*"[^>]*>([\s\S]*?)</div>\s*<div[^>]*class="[^"]*anif-block-ul[^"]*"[^>]*>([\s\S]*)""",
            Pattern.CASE_INSENSITIVE
        )
        for (chunk in featuredSplit) {
            if (!chunk.contains("anif-block-header", ignoreCase = true)) continue
            val fm = featuredHeaderPattern.matcher(chunk)
            if (!fm.find()) continue
            val rawTitle = unescapeHtml(fm.group(1).orEmpty().replace(Regex("<[^>]+>"), "")).trim()
            val key = rawTitle.lowercase()
            if (rawTitle.isBlank() || key in seenSectionTitles) continue
            val rawBody = fm.group(2).orEmpty()
            val boundedBody = if (rawBody.contains("<ul", ignoreCase = true)) {
                rawBody.substringBefore("</ul>")
            } else {
                rawBody.substringBefore("<section").substringBefore("<div id=\"main-content\"")
            }
            val blockItems = parseHomeCardItems(boundedBody, isTrendingSlider = false)
            if (blockItems.isNotEmpty()) {
                seenSectionTitles.add(key)
                sections.add(
                    com.example.data.models.HomeCategory(
                        id = "hianime:${key.replace(Regex("[^a-z0-9]+"), "_")}",
                        title = rawTitle,
                        source = AnimeSource.HIANIME,
                        items = blockItems
                    )
                )
            }
        }

        // 3. Main grid sections (<section class="block_area block_area_home"> ... <h2 class="cat-heading">Title</h2>)
        val sectionSplit = html.split(Regex("""(?=<section\b[^>]*block_area)""", RegexOption.IGNORE_CASE))
        val headingPattern = Pattern.compile(
            """<h2[^>]*class="[^"]*cat-heading[^"]*"[^>]*>([\s\S]*?)</h2>""",
            Pattern.CASE_INSENSITIVE
        )
        for (chunk in sectionSplit) {
            if (!chunk.contains("block_area", ignoreCase = true)) continue
            val hMatcher = headingPattern.matcher(chunk)
            if (!hMatcher.find()) continue
            val rawTitle = unescapeHtml(hMatcher.group(1).orEmpty().replace(Regex("<[^>]+>"), "")).trim()
            val key = rawTitle.lowercase()
            if (rawTitle.isBlank() || key in seenSectionTitles) continue
            if (key.contains("genre")) continue

            val items = parseSearchHtml(chunk).map { it.copy(source = AnimeSource.HIANIME) }
                .distinctBy { it.id }
            if (items.isNotEmpty()) {
                seenSectionTitles.add(key)
                sections.add(
                    com.example.data.models.HomeCategory(
                        id = "hianime:${key.replace(Regex("[^a-z0-9]+"), "_")}",
                        title = rawTitle,
                        source = AnimeSource.HIANIME,
                        items = items
                    )
                )
            }
        }

        return com.example.data.models.FeaturedCarouselBuilder.deduplicateCategories(sections)
    }

    /**
     * Standard HiAnime listing endpoints fetched independently as supplemental sections
     * only when not already present in the `/home` HTML response. Any endpoint that returns
     * non-2xx, empty HTML, or fails to parse is silently skipped so nothing is fabricated.
     */
    suspend fun fetchSupplementalHomeCategories(
        existingIds: Set<String>,
        existingTitles: Set<String>
    ): List<com.example.data.models.HomeCategory> = coroutineScope {
        val candidates = listOf(
            Triple("/top-airing", "hianime:top_airing", "Top Airing"),
            Triple("/most-popular", "hianime:most_popular", "Most Popular"),
            Triple("/most-favorite", "hianime:most_favorite", "Most Favorite"),
            Triple("/recently-updated", "hianime:recently_updated", "Recently Updated"),
            Triple("/recently-added", "hianime:recently_added", "Recently Added"),
            Triple("/completed", "hianime:completed", "Completed"),
            Triple("/top-upcoming", "hianime:top_upcoming", "Top Upcoming")
        )
        val normalizedExistingTitles = existingTitles.map { it.trim().lowercase() }.toSet()
        val deferreds = candidates
            .filter { (_, id, title) ->
                id !in existingIds && title.lowercase() !in normalizedExistingTitles
            }
            .map { (path, id, title) ->
                async(Dispatchers.IO) {
                    runCatching { fetchCategoryPage(path, id, title) }.getOrNull()
                }
            }
        com.example.data.models.FeaturedCarouselBuilder.deduplicateCategories(
            deferreds.mapNotNull { it.await() }
        )
    }

    suspend fun fetchCategoryPage(
        path: String,
        categoryId: String,
        categoryTitle: String
    ): com.example.data.models.HomeCategory? = withContext(Dispatchers.IO) {
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        val request = Request.Builder()
            .url("$BASE_URL$cleanPath")
            .header("User-Agent", USER_AGENT)
            .header("Referer", BASE_URL)
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val html = response.body?.string().orEmpty()
            if (html.isBlank()) return@use null
            val items = parseSearchHtml(html)
                .map { it.copy(source = AnimeSource.HIANIME) }
                .distinctBy { it.id }
                .take(24)
            if (items.isEmpty()) return@use null
            com.example.data.models.HomeCategory(
                id = categoryId,
                title = categoryTitle,
                source = AnimeSource.HIANIME,
                items = items
            )
        }
    }

    private fun parseHomeCardItems(chunk: String, isTrendingSlider: Boolean): List<AnimeItem> {
        val results = mutableListOf<AnimeItem>()
        val seenIds = HashSet<String>()
        val itemPattern = if (isTrendingSlider) {
            Pattern.compile(
                """<div class="swiper-slide item"[\s\S]*?class="film-title[^"]*"[^>]*>([^<]+)<[\s\S]*?<a[^>]+href="[^"]*/([^"/]+)"[^>]*class="film-poster"[\s\S]*?<img[^>]+(?:data-src|src)="([^"]+)"""",
                Pattern.CASE_INSENSITIVE
            )
        } else {
            Pattern.compile(
                """<li[\s\S]*?<img[^>]+(?:data-src|src)="([^"]+)"[\s\S]*?<h3 class="film-name">\s*<a[^>]+href="[^"]*/([^"/]+)"[^>]+title="([^"]+)"""",
                Pattern.CASE_INSENSITIVE
            )
        }
        val matcher = itemPattern.matcher(chunk)
        while (matcher.find()) {
            val rawTitle: String
            val slug: String
            val poster: String
            if (isTrendingSlider) {
                rawTitle = matcher.group(1).orEmpty()
                slug = matcher.group(2).orEmpty()
                poster = matcher.group(3).orEmpty()
            } else {
                poster = matcher.group(1).orEmpty()
                slug = matcher.group(2).orEmpty()
                rawTitle = matcher.group(3).orEmpty()
            }
            val cleanSlug = slug.substringBefore("?").substringBefore("#").trim()
            val cleanTitle = unescapeHtml(rawTitle).trim()
            if (cleanSlug.isBlank() || cleanTitle.isBlank() || !seenIds.add(cleanSlug)) continue
            results.add(
                AnimeItem(
                    id = cleanSlug,
                    title = cleanTitle,
                    coverUrl = resolveHiAnimePoster(poster),
                    rating = 0.0,
                    source = AnimeSource.HIANIME,
                    numericId = cleanSlug.substringAfterLast("-", ""),
                    description = "",
                    ratingInfo = null
                )
            )
        }

        // Fallback if trending markup places poster link before film-title
        if (results.isEmpty() && isTrendingSlider) {
            val altPattern = Pattern.compile(
                """<a[^>]+href="[^"]*/([^"/]+)"[^>]*class="film-poster"[^>]*>[\s\S]*?<img[^>]+(?:data-src|src)="([^"]+)"[^>]*alt="([^"]+)"""",
                Pattern.CASE_INSENSITIVE
            )
            val altMatcher = altPattern.matcher(chunk)
            while (altMatcher.find()) {
                val slug = altMatcher.group(1).orEmpty().substringBefore("?").trim()
                val poster = altMatcher.group(2).orEmpty()
                val title = unescapeHtml(altMatcher.group(3).orEmpty()).trim()
                if (slug.isBlank() || title.isBlank() || !seenIds.add(slug)) continue
                results.add(
                    AnimeItem(
                        id = slug,
                        title = title,
                        coverUrl = resolveHiAnimePoster(poster),
                        rating = 0.0,
                        source = AnimeSource.HIANIME,
                        numericId = slug.substringAfterLast("-", ""),
                        description = "",
                        ratingInfo = null
                    )
                )
            }
        }
        return results
    }

    private fun resolveHiAnimePoster(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("http", ignoreCase = true) -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "$BASE_URL$trimmed"
            else -> ""
        }
    }

    /**
     * Conservatively extracts a real numeric review score from HiAnime HTML if present.
     * Deliberately ignores `.tick-rate` (age certification badges like `18+`) and returns null
     * when no authentic numeric rating is present rather than fabricating one.
     */
    internal fun parseScoreFromHtml(html: String): com.example.data.models.AnimeRating? {
        if (html.isBlank()) return null

        val malScorePattern = Pattern.compile(
            """MAL\s*Score\s*:?\s*</[^>]+>\s*<[^>]+>\s*(\d+(?:\.\d+)?)\s*(?:/\s*(10|100))?""",
            Pattern.CASE_INSENSITIVE
        )
        malScorePattern.matcher(html).let { m ->
            if (m.find()) {
                val value = m.group(1)?.toDoubleOrNull()
                val explicitScale = m.group(2)?.toIntOrNull()
                val scale = explicitScale ?: if (value != null && value > 10.0) 100 else 10
                val rating = com.example.data.models.AnimeRating.fromScore(
                    rawValue = value,
                    scale = scale,
                    source = "MAL",
                    voteCount = null,
                    isExternal = false
                )
                if (rating != null) return rating
            }
        }

        val jsonLdPattern = Pattern.compile(
            """"ratingValue"\s*:\s*"?(\d+(?:\.\d+)?)"?(?:[\s\S]{0,120}?"bestRating"\s*:\s*"?(10|100)"?)?""",
            Pattern.CASE_INSENSITIVE
        )
        jsonLdPattern.matcher(html).let { m ->
            if (m.find()) {
                val value = m.group(1)?.toDoubleOrNull()
                val explicitScale = m.group(2)?.toIntOrNull()
                val scale = explicitScale ?: if (value != null && value > 10.0) 100 else 10
                val rating = com.example.data.models.AnimeRating.fromScore(
                    rawValue = value,
                    scale = scale,
                    source = "HiAnime",
                    voteCount = null,
                    isExternal = false
                )
                if (rating != null) return rating
            }
        }

        val dataScorePattern = Pattern.compile(
            """data-score=["'](\d+(?:\.\d+)?)["']""",
            Pattern.CASE_INSENSITIVE
        )
        dataScorePattern.matcher(html).let { m ->
            if (m.find()) {
                val value = m.group(1)?.toDoubleOrNull()
                val scale = if (value != null && value > 10.0) 100 else 10
                val rating = com.example.data.models.AnimeRating.fromScore(
                    rawValue = value,
                    scale = scale,
                    source = "HiAnime",
                    voteCount = null,
                    isExternal = false
                )
                if (rating != null) return rating
            }
        }

        return null
    }

    suspend fun getEpisodes(animeSlug: String): List<EpisodeItem> = withContext(Dispatchers.IO) {
        runCatching {
            val numericId = animeSlug.substringAfterLast("-", "")
            if (numericId.isBlank()) return@runCatching emptyList()

            val url = "$BASE_URL/api/theme/episode/list/$numericId"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$BASE_URL/$animeSlug")
                .header("X-Requested-With", "XMLHttpRequest")
                .build()

            val response = httpClient.newCall(request).execute()
            val jsonStr = response.body?.string() ?: return@runCatching emptyList()
            val jsonObj = JSONObject(jsonStr)
            val html = jsonObj.optString("html", "")

            parseEpisodesHtml(html, animeSlug)
        }.getOrElse { error ->
            Log.e(TAG, "ani-cli getEpisodes failed safely: ${error.message}", error)
            emptyList()
        }
    }

    suspend fun fetchDetailsPageHtml(animeSlug: String): String? = withContext(Dispatchers.IO) {
        val slug = animeSlug.trim().trimStart('/')
        if (slug.isBlank()) return@withContext null
        runCatching {
            val request = Request.Builder()
                .url("$BASE_URL/$slug")
                .header("User-Agent", USER_AGENT)
                .header("Referer", BASE_URL)
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                response.body?.string()
            }
        }.getOrNull()
    }

    private fun parseEpisodesHtml(html: String, animeSlug: String): List<EpisodeItem> {
        val list = mutableListOf<EpisodeItem>()
        // Match each ep-item anchor regardless of attribute ordering
        val itemPattern = Pattern.compile("""<a[^>]*class="[^"]*ep-item[^"]*"[^>]*>""", Pattern.CASE_INSENSITIVE)
        val matcher = itemPattern.matcher(html)
        val numPattern = Pattern.compile("""data-number="([^"]+)"""")
        val idPattern = Pattern.compile("""data-id="([0-9]+)"""")
        val titlePattern = Pattern.compile("""title="([^"]+)"""")

        while (matcher.find()) {
            val tag = matcher.group(0) ?: continue
            val numMatcher = numPattern.matcher(tag)
            val idMatcher = idPattern.matcher(tag)
            val titleMatcher = titlePattern.matcher(tag)

            if (idMatcher.find() && numMatcher.find()) {
                val dataId = idMatcher.group(1) ?: continue
                val number = numMatcher.group(1) ?: continue
                val title = if (titleMatcher.find()) titleMatcher.group(1).orEmpty() else "Episode $number"

                list.add(
                    EpisodeItem(
                        id = dataId,
                        number = number,
                        title = if (title.isNotBlank()) unescapeHtml(title) else "Episode $number",
                        source = AnimeSource.ANI_CLI,
                        animeId = animeSlug
                    )
                )
            }
        }
        return list
    }

    suspend fun discoverAudioVariants(
        episodeId: String,
        streamClient: OkHttpClient = httpClient
    ): List<AudioVariantOption> = withContext(Dispatchers.IO) {
        val stream = resolveStream(
            episodeId = episodeId,
            mode = "sub",
            requestedAudioVariantId = "sub",
            streamClient = streamClient
        )
        stream?.availableAudioVariants?.takeIf { it.isNotEmpty() }
            ?: listOf(AudioVariantOption.SUB_ORIGINAL)
    }

    suspend fun resolveStream(
        episodeId: String,
        mode: String = "sub",
        requestedAudioVariantId: String? = null,
        streamClient: OkHttpClient = httpClient
    ): PlaybackStream? =
        withContext(Dispatchers.IO) {
            runCatching {
                val serversUrl = "$BASE_URL/api/theme/episode/servers?episodeId=$episodeId"
                val serversRequest = Request.Builder()
                    .url(serversUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .build()

                val serversResponse = httpClient.newCall(serversRequest).execute()
                val jsonStr = serversResponse.body?.string() ?: return@runCatching null
                val jsonObj = JSONObject(jsonStr)
                val html = jsonObj.optString("html", "")

                val availableModes = parseAvailableServerModes(html)
                val wantsDub = (!requestedAudioVariantId.isNullOrBlank() &&
                    !requestedAudioVariantId.equals("sub", ignoreCase = true)) ||
                    mode.equals("dub", ignoreCase = true)
                val preferredMode = if (wantsDub && "dub" in availableModes) "dub" else "sub"

                // Try preferred mode first, then fallback modes
                val modesToTry = listOf(preferredMode, "sub", "raw", "dub").distinct()
                var resolvedPair: Pair<PlaybackStream, String?>? = null
                var resolvedServerMode = preferredMode

                for (tryMode in modesToTry) {
                    val hashes = parseServerHashes(html, tryMode)
                    for (hash in hashes) {
                        val pair = resolveFromHashWithDefaultAudio(hash)
                        if (pair != null) {
                            resolvedPair = pair
                            resolvedServerMode = tryMode
                            break
                        }
                    }
                    if (resolvedPair != null) break
                }

                // Fallback: try ANY data-hash in the HTML
                if (resolvedPair == null) {
                    val genericHashes = parseAllServerHashes(html)
                    for (hash in genericHashes) {
                        val pair = resolveFromHashWithDefaultAudio(hash)
                        if (pair != null) {
                            resolvedPair = pair
                            break
                        }
                    }
                }

                val (initialStream, defaultAudioName) = resolvedPair ?: return@runCatching null

                // Inspect master playlist for #EXT-X-MEDIA:TYPE=AUDIO renditions if HLS
                var audioTracks = if (initialStream.url.contains(".m3u8", ignoreCase = true)) {
                    fetchAndParseAudioTracks(initialStream, streamClient)
                } else {
                    emptyList()
                }

                // If we resolved 'sub' first and it has no separate audio tracks, also inspect 'dub'
                // when available so multi-dub tracks on the dub server are always discovered.
                var cachedDubPair: Pair<PlaybackStream, String?>? =
                    if (resolvedServerMode == "dub") resolvedPair else null
                var effectiveDefaultAudioName = defaultAudioName

                if (audioTracks.isEmpty() && resolvedServerMode != "dub" && "dub" in availableModes) {
                    val dubHashes = parseServerHashes(html, "dub")
                    for (hash in dubHashes) {
                        val pair = resolveFromHashWithDefaultAudio(hash)
                        if (pair != null) {
                            cachedDubPair = pair
                            if (pair.first.url.contains(".m3u8", ignoreCase = true)) {
                                val dubTracks = fetchAndParseAudioTracks(pair.first, streamClient)
                                if (dubTracks.isNotEmpty()) {
                                    audioTracks = dubTracks
                                }
                            }
                            if (effectiveDefaultAudioName.isNullOrBlank() && !pair.second.isNullOrBlank()) {
                                effectiveDefaultAudioName = pair.second
                            }
                            break
                        }
                    }
                }

                val availableVariants = buildAudioVariants(
                    availableServerModes = availableModes,
                    audioTracks = audioTracks,
                    defaultAudioFromEmbed = effectiveDefaultAudioName
                )
                val selectedVariant = matchAudioVariant(
                    variants = availableVariants,
                    requestedVariantId = requestedAudioVariantId,
                    requestedMode = mode
                )

                var activeStream = initialStream
                var activeHasSeparateAudioTracks = audioTracks.isNotEmpty()

                if (selectedVariant.isSub) {
                    // If Sub (Original) was selected and has no dedicated Japanese track in audioTracks,
                    // ensure we use the 'sub' server stream when available.
                    if (selectedVariant.audioGroupId.isBlank() &&
                        resolvedServerMode != "sub" &&
                        "sub" in availableModes
                    ) {
                        val subHashes = parseServerHashes(html, "sub")
                        for (hash in subHashes) {
                            val pair = resolveFromHashWithDefaultAudio(hash)
                            if (pair != null) {
                                activeStream = pair.first
                                resolvedServerMode = "sub"
                                activeHasSeparateAudioTracks = false
                                break
                            }
                        }
                    }
                } else {
                    // A Dub variant was selected; ensure we use the 'dub' server stream when available
                    // if we initially resolved 'sub'.
                    if (resolvedServerMode != "dub" && "dub" in availableModes) {
                        val dubPair = cachedDubPair ?: run {
                            var found: Pair<PlaybackStream, String?>? = null
                            for (hash in parseServerHashes(html, "dub")) {
                                val pair = resolveFromHashWithDefaultAudio(hash)
                                if (pair != null) {
                                    found = pair
                                    break
                                }
                            }
                            found
                        }
                        if (dubPair != null) {
                            activeStream = dubPair.first
                            resolvedServerMode = "dub"
                        }
                    }
                }

                // Ensure subtitles are preserved even when resolved from a 'dub' server block
                // where ZokoAnime omits the subtitles array.
                var effectiveSubtitles = activeStream.subtitles
                if (effectiveSubtitles.isEmpty() && resolvedServerMode != "sub" && "sub" in availableModes) {
                    if (initialStream.subtitles.isNotEmpty()) {
                        effectiveSubtitles = initialStream.subtitles
                    } else {
                        val subHashes = parseServerHashes(html, "sub")
                        for (hash in subHashes) {
                            val subPair = resolveFromHashWithDefaultAudio(hash)
                            if (subPair != null && subPair.first.subtitles.isNotEmpty()) {
                                effectiveSubtitles = subPair.first.subtitles
                                break
                            }
                        }
                    }
                }

                activeStream.copy(
                    subtitles = effectiveSubtitles,
                    availableAudioVariants = availableVariants,
                    selectedAudioVariant = selectedVariant,
                    hasSeparateAudioTracks = activeHasSeparateAudioTracks
                )
            }.getOrElse { error ->
                Log.e(TAG, "ani-cli resolveStream failed safely: ${error.message}", error)
                null
            }
        }

    fun parseAvailableServerModes(html: String): Set<String> {
        val modes = LinkedHashSet<String>()
        val pattern = Pattern.compile("""data-type="([^"]+)"""", Pattern.CASE_INSENSITIVE)
        val matcher = pattern.matcher(html)
        while (matcher.find()) {
            val type = matcher.group(1)?.trim()?.lowercase()
            if (!type.isNullOrBlank()) {
                modes.add(type)
            }
        }
        return modes
    }

    private suspend fun fetchAndParseAudioTracks(
        stream: PlaybackStream,
        streamClient: OkHttpClient,
        scopedMediaFetcher: MiruroScopedMediaFetcher? = null
    ): List<HlsAudioTrack> {
        return runCatching {
            val sanitized = MiruroHeaderPolicy.sanitizeHeadersForDestination(stream.url, stream.headers)
            val body = if (scopedMediaFetcher != null && MiruroHostPolicy.isMiruroHttpsUrl(stream.url)) {
                val resp = scopedMediaFetcher.fetch(stream.url, sanitized)
                if (resp.httpCode !in 200..299) return@runCatching emptyList()
                resp.body
            } else {
                val reqBuilder = Request.Builder().url(stream.url)
                if (MiruroHeaderPolicy.findHeaderIgnoreCase(sanitized, "User-Agent").isNullOrBlank()) {
                    reqBuilder.header("User-Agent", USER_AGENT)
                }
                sanitized.forEach { (k, v) -> reqBuilder.header(k, v) }
                streamClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching emptyList()
                    resp.body?.string().orEmpty()
                }
            }
            parseMasterPlaylistAudioTracks(stream.url, body)
        }.getOrDefault(emptyList())
    }

    /**
     * Parses `#EXT-X-MEDIA:TYPE=AUDIO` renditions from an HLS master playlist.
     */
    fun parseMasterPlaylistAudioTracks(
        masterUrl: String,
        playlistContent: String
    ): List<HlsAudioTrack> {
        if (!playlistContent.contains("#EXT-X-MEDIA:TYPE=AUDIO", ignoreCase = true)) {
            return emptyList()
        }

        val tracks = mutableListOf<HlsAudioTrack>()
        val groupRegex = Regex("""GROUP-ID="([^"]+)"""", RegexOption.IGNORE_CASE)
        val nameRegex = Regex("""NAME="([^"]+)"""", RegexOption.IGNORE_CASE)
        val langRegex = Regex("""LANGUAGE="([^"]+)"""", RegexOption.IGNORE_CASE)
        val defaultRegex = Regex("""DEFAULT=(YES|NO)""", RegexOption.IGNORE_CASE)
        val autoSelectRegex = Regex("""AUTOSELECT=(YES|NO)""", RegexOption.IGNORE_CASE)
        val uriRegex = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE)

        for (rawLine in playlistContent.lines()) {
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) ||
                !line.contains("TYPE=AUDIO", ignoreCase = true)
            ) {
                continue
            }

            val groupId = groupRegex.find(line)?.groupValues?.getOrNull(1)?.trim() ?: "aud"
            val name = nameRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val language = langRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val isDefault = defaultRegex.find(line)?.groupValues?.getOrNull(1)?.equals("YES", ignoreCase = true) == true
            val autoSelect = autoSelectRegex.find(line)?.groupValues?.getOrNull(1)?.equals("NO", ignoreCase = true) != true
            val rawUri = uriRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val resolvedUri = if (rawUri.isNotBlank()) resolveRelativeUri(masterUrl, rawUri) else ""

            if (name.isNotBlank() || language.isNotBlank()) {
                val effectiveName = name.ifBlank { language.uppercase() }
                val effectiveLang = language.ifBlank { "und" }
                if (tracks.none { it.name.equals(effectiveName, ignoreCase = true) && it.language.equals(effectiveLang, ignoreCase = true) }) {
                    tracks.add(
                        HlsAudioTrack(
                            groupId = groupId,
                            name = effectiveName,
                            language = effectiveLang,
                            isDefault = isDefault,
                            autoSelect = autoSelect,
                            uri = resolvedUri
                        )
                    )
                }
            }
        }

        return tracks
    }

    private fun isOriginalJapaneseTrack(track: HlsAudioTrack): Boolean {
        val lang = track.language.trim().lowercase()
        val name = track.name.trim()
        return lang in setOf("ja", "jpn", "jp") ||
            name.equals("Japanese", ignoreCase = true) ||
            name.contains("Original", ignoreCase = true)
    }

    /**
     * Builds the list of genuinely available audio/dub options for an episode based on
     * the provider's server modes (`sub`, `dub`) and any `#EXT-X-MEDIA:TYPE=AUDIO` renditions
     * present in the HLS master playlist. Never fabricates dub options when none exist.
     */
    fun buildAudioVariants(
        availableServerModes: Set<String>,
        audioTracks: List<HlsAudioTrack>,
        defaultAudioFromEmbed: String? = null
    ): List<AudioVariantOption> {
        val normModes = availableServerModes.map { it.trim().lowercase() }.toSet()

        if (audioTracks.isNotEmpty()) {
            val jaTrack = audioTracks.firstOrNull { isOriginalJapaneseTrack(it) }
            val dubTracks = audioTracks.filter { !isOriginalJapaneseTrack(it) }

            if (dubTracks.isNotEmpty()) {
                val list = mutableListOf<AudioVariantOption>()
                val subServerMode = if ("sub" in normModes) "sub" else "dub"
                list.add(
                    AudioVariantOption(
                        id = "sub",
                        label = "Sub (Original)",
                        serverMode = subServerMode,
                        languageCode = jaTrack?.language?.lowercase() ?: "ja",
                        audioTrackName = jaTrack?.name ?: "Japanese",
                        audioUri = jaTrack?.uri.orEmpty(),
                        isSub = true,
                        isDefault = true
                    )
                )

                val dubServerMode = if ("dub" in normModes) "dub" else subServerMode
                for (track in dubTracks) {
                    val cleanName = track.name.trim()
                    val langCode = track.language.trim().lowercase().ifBlank { "und" }
                    val label = if (cleanName.endsWith("Dub", ignoreCase = true)) {
                        cleanName
                    } else {
                        "$cleanName Dub"
                    }
                    val id = "dub:$langCode:$cleanName"
                    list.add(
                        AudioVariantOption(
                            id = id,
                            label = label,
                            serverMode = dubServerMode,
                            languageCode = langCode,
                            audioTrackName = cleanName,
                            audioUri = track.uri,
                            isSub = false,
                            isDefault = false
                        )
                    )
                }
                return list
            }
        }

        // Muxed audio stream (no multi-audio #EXT-X-MEDIA:TYPE=AUDIO dub tracks)
        val result = mutableListOf(AudioVariantOption.SUB_ORIGINAL)
        if ("dub" in normModes) {
            val embedAudioName = defaultAudioFromEmbed
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) && !it.equals("Japanese", ignoreCase = true) }
                ?: "English"
            val dubLabel = if (embedAudioName.endsWith("Dub", ignoreCase = true)) {
                embedAudioName
            } else {
                "$embedAudioName Dub"
            }
            result.add(
                AudioVariantOption(
                    id = "dub",
                    label = dubLabel,
                    serverMode = "dub",
                    languageCode = "en",
                    audioTrackName = embedAudioName,
                    audioUri = "",
                    isSub = false,
                    isDefault = false
                )
            )
        }
        return result
    }

    /**
     * Resolves the requested audio/dub variant against the episode's available variants,
     * falling back safely when a specific variant is unavailable on a given episode.
     */
    fun matchAudioVariant(
        variants: List<AudioVariantOption>,
        requestedVariantId: String?,
        requestedMode: String = "sub"
    ): AudioVariantOption {
        if (variants.isEmpty()) return AudioVariantOption.SUB_ORIGINAL
        val req = requestedVariantId?.trim().orEmpty()

        if (req.isNotBlank()) {
            // 1. Exact ID match
            variants.firstOrNull { it.id.equals(req, ignoreCase = true) }?.let { return it }
            // 2. Exact label match
            variants.firstOrNull { it.label.equals(req, ignoreCase = true) }?.let { return it }

            if (req.equals("sub", ignoreCase = true)) {
                return variants.firstOrNull { it.isSub } ?: variants.first()
            }

            if (req.equals("dub", ignoreCase = true)) {
                return variants.firstOrNull {
                    !it.isSub && (it.languageCode.equals("en", ignoreCase = true) || it.audioTrackName.equals("English", ignoreCase = true))
                } ?: variants.firstOrNull { !it.isSub } ?: variants.first()
            }

            if (req.startsWith("dub:", ignoreCase = true)) {
                val parts = req.split(":", limit = 3)
                val reqLang = parts.getOrNull(1)?.trim().orEmpty()
                val reqName = parts.getOrNull(2)?.trim().orEmpty()
                if (reqName.isNotBlank()) {
                    variants.firstOrNull { !it.isSub && it.audioTrackName.equals(reqName, ignoreCase = true) }?.let { return it }
                }
                if (reqLang.isNotBlank()) {
                    variants.firstOrNull { !it.isSub && it.languageCode.equals(reqLang, ignoreCase = true) }?.let { return it }
                }
                return variants.firstOrNull {
                    !it.isSub && (it.languageCode.equals("en", ignoreCase = true) || it.audioTrackName.equals("English", ignoreCase = true))
                } ?: variants.firstOrNull { !it.isSub } ?: variants.first()
            }
        }

        if (requestedMode.equals("dub", ignoreCase = true)) {
            return variants.firstOrNull {
                !it.isSub && (it.languageCode.equals("en", ignoreCase = true) || it.audioTrackName.equals("English", ignoreCase = true))
            } ?: variants.firstOrNull { !it.isSub } ?: variants.first()
        }

        return variants.firstOrNull { it.isSub } ?: variants.first()
    }

    private fun parseServerHashes(html: String, mode: String): List<String> {
        val hashes = mutableListOf<String>()

        // Look for ZokoAnime first (as ani-cli prefers ZokoAnime because it uses the otaku-embed-v1 key)
        val zokoPattern = Pattern.compile(
            """data-type="$mode"[^>]*data-server-name="ZokoAnime"[^>]*data-hash="([^"]+)"""",
            Pattern.CASE_INSENSITIVE
        )
        val zokoMatcher = zokoPattern.matcher(html)
        if (zokoMatcher.find()) {
            hashes.add(zokoMatcher.group(1)!!)
        }

        // Also extract other servers for the desired mode
        val allServersPattern = Pattern.compile(
            """data-type="$mode"[^>]*data-hash="([^"]+)"""",
            Pattern.CASE_INSENSITIVE
        )
        val matcher = allServersPattern.matcher(html)
        while (matcher.find()) {
            val hash = matcher.group(1) ?: continue
            if (!hashes.contains(hash)) {
                hashes.add(hash)
            }
        }

        return hashes
    }

    private fun parseAllServerHashes(html: String): List<String> {
        val hashes = mutableListOf<String>()
        val pattern = Pattern.compile("""data-hash="([^"]+)"""", Pattern.CASE_INSENSITIVE)
        val matcher = pattern.matcher(html)
        while (matcher.find()) {
            val hash = matcher.group(1) ?: continue
            if (!hashes.contains(hash)) {
                hashes.add(hash)
            }
        }
        return hashes
    }

    private fun resolveFromHash(hash: String): PlaybackStream? {
        return resolveFromHashWithDefaultAudio(hash)?.first
    }

    private fun resolveFromHashWithDefaultAudio(hash: String): Pair<PlaybackStream, String?>? {
        return runCatching {
            val decodedUrl = String(Base64.decode(hash, Base64.DEFAULT)).trim()
            if (!decodedUrl.startsWith("http")) return null

            val referer = if (decodedUrl.contains("//")) {
                val proto = decodedUrl.substringBefore("//")
                val host = decodedUrl.substringAfter("//").substringBefore("/")
                "$proto//$host/"
            } else {
                "https://zokoanime.video/"
            }

            val embedReq = Request.Builder()
                .url(decodedUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", BASE_URL)
                .build()

            val embedResp = httpClient.newCall(embedReq).execute()
            val embedHtml = embedResp.body?.string() ?: return null

            // Find window.__P = "..."
            val blobPattern = Pattern.compile("""window\.__P\s*=\s*"([^"]+)"""")
            val blobMatcher = blobPattern.matcher(embedHtml)
            if (!blobMatcher.find()) return null

            val blobBase64 = blobMatcher.group(1) ?: return null
            val rawBytes = Base64.decode(blobBase64, Base64.DEFAULT)

            // XOR decryption with otaku-embed-v1
            val decryptedBytes = ByteArray(rawBytes.size)
            for (i in rawBytes.indices) {
                decryptedBytes[i] = (rawBytes[i].toInt() xor XOR_KEY[i % XOR_KEY.size].toInt()).toByte()
            }

            val decryptedJson = String(decryptedBytes, Charsets.UTF_8)
            val json = JSONObject(decryptedJson)
            val m3u8Src = json.optString("src", "")
            if (m3u8Src.isBlank()) return null

            val defaultAudio = if (json.isNull("default_audio")) {
                null
            } else {
                json.optString("default_audio", "").takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            }

            val subtitlesList = mutableListOf<SubtitleTrack>()
            val subsArray = json.optJSONArray("subtitles")
            if (subsArray != null) {
                for (s in 0 until subsArray.length()) {
                    val subObj = subsArray.optJSONObject(s) ?: continue
                    val rawUrl = subObj.optString("src").ifBlank {
                        subObj.optString("file").ifBlank {
                            subObj.optString("url", "")
                        }
                    }.trim()
                    if (rawUrl.isBlank()) continue
                    val cleanUrl = if (rawUrl.startsWith("//")) "https:$rawUrl" else rawUrl
                    subtitlesList.add(
                        SubtitleTrack(
                            language = subObj.optString("lang", "en"),
                            label = subObj.optString("label", "English"),
                            url = cleanUrl,
                            isDefault = subObj.optBoolean("default", false)
                        )
                    )
                }
            }

            PlaybackStream(
                url = m3u8Src,
                quality = "Auto (HLS)",
                headers = mapOf(
                    "Referer" to referer,
                    "User-Agent" to USER_AGENT
                ),
                subtitles = subtitlesList
            ) to defaultAudio
        }.getOrNull()
    }

    /**
     * Native Kotlin adaptation of ani-cli's `select_quality` master playlist inspection.
     * Inspects the actual resolved stream (either an HLS master playlist `.m3u8` or a direct media file)
     * and returns ONLY the quality options genuinely offered by the source.
     */
    suspend fun inspectAvailableQualities(
        stream: PlaybackStream,
        streamClient: OkHttpClient = httpClient,
        scopedMediaFetcher: MiruroScopedMediaFetcher? = null
    ): List<com.example.download.model.QualityOption> = withContext(Dispatchers.IO) {
        inspectAvailableQualitiesWithPlaylist(stream, streamClient, scopedMediaFetcher).first
    }

    private suspend fun inspectAvailableQualitiesWithPlaylist(
        stream: PlaybackStream,
        streamClient: OkHttpClient = httpClient,
        scopedMediaFetcher: MiruroScopedMediaFetcher? = null
    ): Pair<List<com.example.download.model.QualityOption>, Pair<String, String>?> = withContext(Dispatchers.IO) {
        val url = stream.url.trim()
        if (url.isBlank()) return@withContext emptyList<com.example.download.model.QualityOption>() to null

        val isHls = url.contains(".m3u8", ignoreCase = true)
        if (!isHls) {
            val label = stream.quality.ifBlank { "Source (Direct MP4)" }
            return@withContext listOf(
                com.example.download.model.QualityOption(
                    label = label,
                    resolution = label,
                    height = extractHeightFromLabel(label),
                    streamUrl = url,
                    isMasterVariant = false
                )
            ) to null
        }

        runCatching {
            val sanitized = MiruroHeaderPolicy.sanitizeHeadersForDestination(url, stream.headers)
            val body = if (scopedMediaFetcher != null && MiruroHostPolicy.isMiruroHttpsUrl(url)) {
                val resp = scopedMediaFetcher.fetch(url, sanitized)
                if (resp.httpCode !in 200..299) {
                    return@runCatching listOf(
                        com.example.download.model.QualityOption(
                            label = "best (Auto HLS)",
                            resolution = "Auto",
                            streamUrl = url,
                            isMasterVariant = false
                        )
                    ) to null
                }
                resp.body
            } else {
                val reqBuilder = Request.Builder().url(url)
                if (MiruroHeaderPolicy.findHeaderIgnoreCase(sanitized, "User-Agent").isNullOrBlank()) {
                    reqBuilder.header("User-Agent", USER_AGENT)
                }
                sanitized.forEach { (k, v) -> reqBuilder.header(k, v) }

                streamClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@runCatching listOf(
                            com.example.download.model.QualityOption(
                                label = "best (Auto HLS)",
                                resolution = "Auto",
                                streamUrl = url,
                                isMasterVariant = false
                            )
                        ) to null
                    }
                    resp.body?.string().orEmpty()
                }
            }
            val prefetched = if (body.isNotBlank()) url to body else null
            val variants = parseMasterPlaylistVariants(url, body)
            if (variants.isNotEmpty()) {
                variants to prefetched
            } else {
                listOf(
                    com.example.download.model.QualityOption(
                        label = stream.quality.ifBlank { "Source (HLS)" },
                        resolution = "Source",
                        streamUrl = url,
                        isMasterVariant = false
                    )
                ) to prefetched
            }
        }.getOrElse {
            listOf(
                com.example.download.model.QualityOption(
                    label = stream.quality.ifBlank { "Auto (HLS)" },
                    resolution = "Auto",
                    streamUrl = url,
                    isMasterVariant = false
                )
            ) to null
        }
    }

    /**
     * Parses `#EXT-X-STREAM-INF` blocks from an HLS master playlist, matching ani-cli's
     * resolution extraction regex and sorting descending by height.
     */
    fun parseMasterPlaylistVariants(
        masterUrl: String,
        playlistContent: String
    ): List<com.example.download.model.QualityOption> {
        if (!playlistContent.contains("#EXT-X-STREAM-INF")) return emptyList()

        val lines = playlistContent.lines().map { it.trim() }
        val variants = mutableListOf<com.example.download.model.QualityOption>()
        val resRegex = Regex("""RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE)
        val bwRegex = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                val resMatch = resRegex.find(line)
                val bwMatch = bwRegex.find(line)
                val width = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val height = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                val bandwidth = bwMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L

                // Find next non-comment, non-empty URI line
                var j = i + 1
                while (j < lines.size && (lines[j].isBlank() || lines[j].startsWith("#"))) {
                    j++
                }
                if (j < lines.size) {
                    val variantUri = resolveRelativeUri(masterUrl, lines[j])
                    val label = when {
                        height > 0 -> "${height}p"
                        bandwidth > 0 -> "${bandwidth / 1000} kbps"
                        else -> "Variant ${variants.size + 1}"
                    }
                    val resolutionStr = if (width > 0 && height > 0) "${width}x${height}" else label
                    variants.add(
                        com.example.download.model.QualityOption(
                            label = label,
                            resolution = resolutionStr,
                            height = height,
                            bandwidth = bandwidth,
                            streamUrl = variantUri,
                            isMasterVariant = true
                        )
                    )
                    i = j
                }
            }
            i++
        }

        return variants
            .distinctBy { it.label to it.streamUrl }
            .sortedWith(compareByDescending<com.example.download.model.QualityOption> { it.height }.thenByDescending { it.bandwidth })
    }

    /**
     * Native Kotlin implementation of ani-cli's `select_quality()` function:
     * - `best` / `Auto`: selects highest resolution (`head -n 1`)
     * - `worst`: selects lowest resolution (`tail -n 1`)
     * - `<height>` (e.g. `1080p`, `720p`, `480p`, `360p`): matches the requested height or falls back to `best`.
     */
    suspend fun selectQuality(
        stream: PlaybackStream,
        requestedQuality: String,
        streamClient: OkHttpClient = httpClient
    ): com.example.download.model.QualityOption = withContext(Dispatchers.IO) {
        selectQualityWithPlaylist(stream, requestedQuality, streamClient).first
    }

    private suspend fun selectQualityWithPlaylist(
        stream: PlaybackStream,
        requestedQuality: String,
        streamClient: OkHttpClient = httpClient,
        scopedMediaFetcher: MiruroScopedMediaFetcher? = null
    ): Pair<com.example.download.model.QualityOption, Pair<String, String>?> = withContext(Dispatchers.IO) {
        val (available, prefetched) = inspectAvailableQualitiesWithPlaylist(stream, streamClient, scopedMediaFetcher)
        if (available.isEmpty()) {
            return@withContext com.example.download.model.QualityOption(
                label = requestedQuality.ifBlank { "Auto" },
                streamUrl = stream.url
            ) to prefetched
        }
        val normReq = requestedQuality.trim().lowercase()
        val chosen = when {
            normReq.isBlank() || normReq == "best" || normReq.startsWith("auto") -> available.first()
            normReq == "worst" -> available.last()
            else -> {
                val targetHeight = extractHeightFromLabel(normReq)
                available.firstOrNull { it.label.equals(requestedQuality, ignoreCase = true) }
                    ?: available.firstOrNull { targetHeight > 0 && it.height == targetHeight }
                    ?: available.firstOrNull { it.label.lowercase().contains(normReq.removeSuffix("p")) }
                    ?: available.first()
            }
        }
        chosen to prefetched
    }

    private fun extractHeightFromLabel(label: String): Int {
        val m = Regex("""(\d{3,4})p?""").find(label)
        return m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    data class HlsMediaPlaylist(
        val mediaPlaylistUrl: String,
        val initSegmentUrl: String? = null,
        val keyUrl: String? = null,
        val keyIvHex: String? = null,
        val segmentUrls: List<String>
    )

    fun parseMediaPlaylist(playlistUrl: String, content: String): HlsMediaPlaylist {
        val lines = content.lines().map { it.trim() }
        var initSegmentUrl: String? = null
        var keyUrl: String? = null
        var keyIvHex: String? = null
        val segmentUrls = mutableListOf<String>()

        val uriAttrRegex = Regex("""URI="([^"]+)"""")
        val ivAttrRegex = Regex("""IV=0x([0-9a-fA-F]+)""")

        for (line in lines) {
            if (line.isBlank()) continue
            if (line.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                val uri = uriAttrRegex.find(line)?.groupValues?.getOrNull(1)
                if (!uri.isNullOrBlank()) {
                    initSegmentUrl = resolveRelativeUri(playlistUrl, uri)
                }
            } else if (line.startsWith("#EXT-X-KEY:", ignoreCase = true) && line.contains("METHOD=AES-128", ignoreCase = true)) {
                val uri = uriAttrRegex.find(line)?.groupValues?.getOrNull(1)
                if (!uri.isNullOrBlank()) {
                    keyUrl = resolveRelativeUri(playlistUrl, uri)
                }
                keyIvHex = ivAttrRegex.find(line)?.groupValues?.getOrNull(1)
            } else if (!line.startsWith("#")) {
                segmentUrls.add(resolveRelativeUri(playlistUrl, line))
            }
        }

        return HlsMediaPlaylist(
            mediaPlaylistUrl = playlistUrl,
            initSegmentUrl = initSegmentUrl,
            keyUrl = keyUrl,
            keyIvHex = keyIvHex,
            segmentUrls = segmentUrls
        )
    }

    fun resolveRelativeUri(baseUrl: String, relativeOrAbsolute: String): String {
        val trimmed = relativeOrAbsolute.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        if (trimmed.startsWith("//")) {
            val scheme = baseUrl.substringBefore("://", "https")
            return "$scheme:$trimmed"
        }
        return try {
            java.net.URI(baseUrl).resolve(trimmed).toString()
        } catch (_: Exception) {
            val baseDir = baseUrl.substringBefore("?").substringBeforeLast("/", baseUrl)
            if (trimmed.startsWith("/")) {
                val schemeHost = Regex("""^(https?://[^/]+)""").find(baseUrl)?.groupValues?.getOrNull(1) ?: baseDir
                "$schemeHost$trimmed"
            } else {
                "$baseDir/$trimmed"
            }
        }
    }

    /**
     * Native Kotlin adaptation of ani-cli's `download()` function:
     * ```sh
     * download() {
     *   case $1 in
     *     *m3u8*) ... ;;
     *     *) ... ;;
     *   esac
     * }
     * ```
     * Executes multi-fragment HLS download (with `--fragment-retries` and segment resume) for `*m3u8*` streams,
     * and resumable HTTP Range streaming (`--continue`) for direct media files (`*`), using the stream's
     * Referer & User-Agent headers on AniCore's STREAM network route.
     */
    suspend fun download(
        stream: PlaybackStream,
        selectedQuality: String,
        destinationFile: java.io.File,
        tempFile: java.io.File,
        streamClient: OkHttpClient = httpClient,
        isPaused: () -> Boolean = { false },
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (
            downloadedBytes: Long,
            totalBytes: Long,
            downloadedSegments: Int,
            totalSegments: Int,
            speedBytesPerSec: Long,
            etaSeconds: Long
        ) -> Unit,
        scopedMediaFetcher: MiruroScopedMediaFetcher? = null
    ): Result<java.io.File> = withContext(Dispatchers.IO) {
        runCatching {
            val parentDir = destinationFile.parentFile
            if (parentDir != null && !parentDir.exists()) {
                parentDir.mkdirs()
            }
            if (parentDir != null && !com.example.download.storage.DownloadStorageHelper.hasAvailableBytes(parentDir, 20L * 1024L * 1024L)) {
                throw java.io.IOException("Insufficient storage space in ${parentDir.absolutePath}")
            }

            val (resolvedOption, prefetchedPlaylist) = selectQualityWithPlaylist(stream, selectedQuality, streamClient, scopedMediaFetcher)
            val targetUrl = resolvedOption.streamUrl.ifBlank { stream.url }
            val isM3u8 = targetUrl.contains(".m3u8", ignoreCase = true) || stream.url.contains(".m3u8", ignoreCase = true)
            val separateAudioPlaylistUrl = stream.selectedAudioVariant?.audioUri
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { rawUri -> resolveRelativeUri(stream.url, rawUri) }
                .orEmpty()

            if (isM3u8) {
                downloadHlsStream(
                    mediaOrMasterUrl = targetUrl,
                    prefetchedPlaylist = prefetchedPlaylist,
                    separateAudioPlaylistUrl = separateAudioPlaylistUrl,
                    headers = stream.headers,
                    destinationFile = destinationFile,
                    tempFile = tempFile,
                    streamClient = streamClient,
                    isPaused = isPaused,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                    scopedMediaFetcher = scopedMediaFetcher
                )
            } else {
                downloadDirectStream(
                    mediaUrl = targetUrl,
                    headers = stream.headers,
                    destinationFile = destinationFile,
                    tempFile = tempFile,
                    streamClient = streamClient,
                    isPaused = isPaused,
                    isCancelled = isCancelled,
                    onProgress = onProgress
                )
            }
        }
    }

    private suspend fun downloadHlsStream(
        mediaOrMasterUrl: String,
        prefetchedPlaylist: Pair<String, String>? = null,
        separateAudioPlaylistUrl: String = "",
        headers: Map<String, String>,
        destinationFile: java.io.File,
        tempFile: java.io.File,
        streamClient: OkHttpClient,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onProgress: suspend (Long, Long, Int, Int, Long, Long) -> Unit,
        scopedMediaFetcher: MiruroScopedMediaFetcher? = null
    ): java.io.File {
        fun buildReq(url: String): Request {
            val sanitized = MiruroHeaderPolicy.sanitizeHeadersForDestination(url, headers)
            val b = Request.Builder().url(url)
            if (MiruroHeaderPolicy.findHeaderIgnoreCase(sanitized, "User-Agent").isNullOrBlank()) {
                b.header("User-Agent", USER_AGENT)
            }
            sanitized.forEach { (k, v) -> b.header(k, v) }
            return b.build()
        }

        suspend fun fetchPlaylistText(url: String, errorLabel: String): String {
            if (scopedMediaFetcher != null && MiruroHostPolicy.isMiruroHttpsUrl(url)) {
                val sanitized = MiruroHeaderPolicy.sanitizeHeadersForDestination(url, headers)
                val resp = scopedMediaFetcher.fetch(url, sanitized)
                if (resp.httpCode !in 200..299) {
                    throw java.io.IOException("$errorLabel (HTTP ${resp.httpCode})")
                }
                return resp.body.ifBlank { throw java.io.IOException("Empty HLS playlist response") }
            }
            return streamClient.newCall(buildReq(url)).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw java.io.IOException("$errorLabel (HTTP ${resp.code})")
                }
                resp.body?.string() ?: throw java.io.IOException("Empty HLS playlist response")
            }
        }

        // 1. Reuse prefetched playlist if available for the same URL to eliminate duplicate GET RTT
        val initialText = if (prefetchedPlaylist != null && prefetchedPlaylist.first == mediaOrMasterUrl && prefetchedPlaylist.second.isNotBlank()) {
            prefetchedPlaylist.second
        } else {
            fetchPlaylistText(mediaOrMasterUrl, "Failed to fetch HLS playlist")
        }

        if (!initialText.trimStart().startsWith("#EXTM3U")) {
            throw java.io.IOException("Invalid HLS response: expected #EXTM3U manifest, got non-playlist payload")
        }

        // If master playlist, select highest/first variant
        val (activePlaylistUrl, mediaPlaylistText) = if (initialText.contains("#EXT-X-STREAM-INF")) {
            val variants = parseMasterPlaylistVariants(mediaOrMasterUrl, initialText)
            val chosen = variants.firstOrNull()
                ?: throw java.io.IOException("HLS master playlist contained no playable variant streams")
            val variantBody = fetchPlaylistText(chosen.streamUrl, "Failed to fetch HLS variant playlist")
            chosen.streamUrl to variantBody
        } else {
            mediaOrMasterUrl to initialText
        }

        val parsed = parseMediaPlaylist(activePlaylistUrl, mediaPlaylistText)
        if (parsed.segmentUrls.isEmpty()) {
            throw java.io.IOException("HLS media playlist contains 0 segments")
        }

        // Optional AES-128 key fetch
        val aesKeyBytes: ByteArray? = parsed.keyUrl?.let { kUrl ->
            streamClient.newCall(buildReq(kUrl)).execute().use { resp ->
                if (!resp.isSuccessful) throw java.io.IOException("Failed to fetch HLS AES-128 key (HTTP ${resp.code})")
                resp.body?.bytes()
            }
        }

        // Optional separate #EXT-X-MEDIA:TYPE=AUDIO playlist for demuxed multi-dub streams
        val audioParsed: HlsMediaPlaylist? = if (
            separateAudioPlaylistUrl.isNotBlank() &&
            separateAudioPlaylistUrl != activePlaylistUrl
        ) {
            runCatching {
                val audioText = streamClient.newCall(buildReq(separateAudioPlaylistUrl)).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                }
                if (!audioText.isNullOrBlank() && audioText.trimStart().startsWith("#EXTM3U")) {
                    parseMediaPlaylist(separateAudioPlaylistUrl, audioText).takeIf { it.segmentUrls.isNotEmpty() }
                } else {
                    null
                }
            }.getOrNull()
        } else {
            null
        }

        val audioAesKeyBytes: ByteArray? = audioParsed?.keyUrl?.let { kUrl ->
            runCatching {
                streamClient.newCall(buildReq(kUrl)).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body?.bytes()
                }
            }.getOrNull()
        }

        tempFile.parentFile?.mkdirs()
        val metaFile = com.example.download.storage.DownloadStorage.getMetaFile(tempFile)
        val totalSegments = parsed.segmentUrls.size
        var completedSegments = 0
        var totalBytesWritten = 0L

        if (tempFile.exists() && metaFile.exists()) {
            runCatching {
                val rawMeta = metaFile.readText().trim()
                var savedSegs = 0
                var verifiedBytes = -1L
                var savedTotalSegs = totalSegments
                if (rawMeta.startsWith("{")) {
                    val metaJson = JSONObject(rawMeta)
                    savedSegs = metaJson.optInt("completedSegments", 0)
                    verifiedBytes = metaJson.optLong("verifiedBytes", -1L)
                    savedTotalSegs = metaJson.optInt("totalSegments", totalSegments)
                } else {
                    savedSegs = rawMeta.toIntOrNull() ?: 0
                    verifiedBytes = tempFile.length()
                }

                if (savedTotalSegs == totalSegments &&
                    savedSegs in 1..totalSegments &&
                    tempFile.length() > 0L &&
                    (verifiedBytes <= 0L || tempFile.length() >= verifiedBytes)
                ) {
                    if (verifiedBytes > 0L && tempFile.length() > verifiedBytes) {
                        java.io.RandomAccessFile(tempFile, "rw").use { raf ->
                            raf.setLength(verifiedBytes)
                        }
                    }
                    completedSegments = savedSegs
                    totalBytesWritten = tempFile.length()
                } else {
                    tempFile.delete()
                    metaFile.delete()
                }
            }.onFailure {
                tempFile.delete()
                metaFile.delete()
            }
        } else if (tempFile.exists()) {
            tempFile.delete()
        }

        fun writeHlsMeta(doneSegs: Int, bytesWritten: Long) {
            runCatching {
                val obj = JSONObject().apply {
                    put("type", "HLS")
                    put("playlistUrl", activePlaylistUrl)
                    put("completedSegments", doneSegs)
                    put("totalSegments", totalSegments)
                    put("verifiedBytes", bytesWritten)
                }
                metaFile.writeText(obj.toString())
            }
        }

        val startTimeMs = System.currentTimeMillis()
        var sessionBytes = 0L

        if (completedSegments > 0 && completedSegments < totalSegments) {
            val avgBytesPerSeg = totalBytesWritten / completedSegments.coerceAtLeast(1)
            val estimatedTotalBytes = avgBytesPerSeg * totalSegments
            onProgress(totalBytesWritten, estimatedTotalBytes, completedSegments, totalSegments, 0L, -1L)
        }

        if (completedSegments < totalSegments) {
            val segTempDir = java.io.File(tempFile.parentFile, "${tempFile.name}.segs")
            if (segTempDir.exists()) {
                segTempDir.deleteRecursively()
            }
            segTempDir.mkdirs()

            try {
                BufferedOutputStream(
                    java.io.FileOutputStream(tempFile, completedSegments > 0),
                    STREAM_IO_BUFFER_BYTES
                ).use { out ->
                    // Stream initialization map segment if starting from segment 0
                    if (completedSegments == 0 && !parsed.initSegmentUrl.isNullOrBlank()) {
                        if (isPaused()) {
                            throw DownloadPausedException("Download paused before init segment")
                        }
                        if (isCancelled()) {
                            out.close()
                            tempFile.delete()
                            metaFile.delete()
                            throw java.util.concurrent.CancellationException("Download canceled")
                        }
                        val initFile = java.io.File(segTempDir, "init.seg")
                        try {
                            fetchSegmentToFileWithRetries(
                                client = streamClient,
                                request = buildReq(parsed.initSegmentUrl),
                                targetFile = initFile,
                                maxRetries = 5,
                                isPaused = isPaused,
                                isCancelled = isCancelled
                            )
                            val initBytesWritten = appendFileToStream(initFile, out)
                            out.flush()
                            totalBytesWritten += initBytesWritten
                            sessionBytes += initBytesWritten
                        } finally {
                            initFile.delete()
                        }
                    }

                    var committedSegments = completedSegments
                    var lastMetaSyncTimeMs = startTimeMs

                    try {
                        coroutineScope {
                            val pending = ArrayDeque<Pair<Int, kotlinx.coroutines.Deferred<FetchedHlsSegment>>>()
                            var nextToSchedule = completedSegments

                            fun cleanupPendingFiles() {
                                pending.forEach { it.second.cancel() }
                            }

                            fun scheduleNextBatch() {
                                while (pending.size < HLS_PIPELINE_CONCURRENCY &&
                                    nextToSchedule < totalSegments &&
                                    !isPaused() &&
                                    !isCancelled()
                                ) {
                                    val idx = nextToSchedule++
                                    val deferred = async(Dispatchers.IO) {
                                        val videoTask = async(Dispatchers.IO) {
                                            val videoTarget = java.io.File(segTempDir, "v_$idx.seg")
                                            if (aesKeyBytes != null && aesKeyBytes.size == 16) {
                                                val rawEnc = java.io.File(segTempDir, "v_$idx.enc")
                                                try {
                                                    fetchSegmentToFileWithRetries(
                                                        client = streamClient,
                                                        request = buildReq(parsed.segmentUrls[idx]),
                                                        targetFile = rawEnc,
                                                        maxRetries = 5,
                                                        isPaused = isPaused,
                                                        isCancelled = isCancelled
                                                    )
                                                    decryptFileAes128(rawEnc, videoTarget, aesKeyBytes, parsed.keyIvHex, idx)
                                                } finally {
                                                    rawEnc.delete()
                                                }
                                            } else {
                                                fetchSegmentToFileWithRetries(
                                                    client = streamClient,
                                                    request = buildReq(parsed.segmentUrls[idx]),
                                                    targetFile = videoTarget,
                                                    maxRetries = 5,
                                                    isPaused = isPaused,
                                                    isCancelled = isCancelled
                                                )
                                            }
                                            videoTarget
                                        }

                                        val audioTask = if (audioParsed != null && idx < audioParsed.segmentUrls.size) {
                                            val audioSegUrl = audioParsed.segmentUrls[idx]
                                            async(Dispatchers.IO) {
                                                val audioTarget = java.io.File(segTempDir, "a_$idx.seg")
                                                runCatching {
                                                    if (audioAesKeyBytes != null && audioAesKeyBytes.size == 16) {
                                                        val rawEnc = java.io.File(segTempDir, "a_$idx.enc")
                                                        try {
                                                            fetchSegmentToFileWithRetries(
                                                                client = streamClient,
                                                                request = buildReq(audioSegUrl),
                                                                targetFile = rawEnc,
                                                                maxRetries = 5,
                                                                isPaused = isPaused,
                                                                isCancelled = isCancelled
                                                            )
                                                            decryptFileAes128(rawEnc, audioTarget, audioAesKeyBytes, audioParsed.keyIvHex, idx)
                                                        } finally {
                                                            rawEnc.delete()
                                                        }
                                                    } else {
                                                        fetchSegmentToFileWithRetries(
                                                            client = streamClient,
                                                            request = buildReq(audioSegUrl),
                                                            targetFile = audioTarget,
                                                            maxRetries = 5,
                                                            isPaused = isPaused,
                                                            isCancelled = isCancelled
                                                        )
                                                    }
                                                    audioTarget
                                                }.getOrElse { ex ->
                                                    audioTarget.delete()
                                                    if (ex is DownloadPausedException ||
                                                        ex is java.util.concurrent.CancellationException
                                                    ) {
                                                        throw ex
                                                    }
                                                    null
                                                }
                                            }
                                        } else {
                                            null
                                        }

                                        FetchedHlsSegment(
                                            videoFile = videoTask.await(),
                                            audioFile = audioTask?.await()
                                        )
                                    }
                                    pending.addLast(idx to deferred)
                                }
                            }

                            scheduleNextBatch()
                            while (pending.isNotEmpty()) {
                                val (segIdx, deferred) = pending.removeFirst()
                                if (isPaused()) {
                                    cleanupPendingFiles()
                                    out.flush()
                                    writeHlsMeta(committedSegments, totalBytesWritten)
                                    throw DownloadPausedException("Download paused at segment $segIdx/$totalSegments")
                                }
                                if (isCancelled()) {
                                    cleanupPendingFiles()
                                    out.close()
                                    tempFile.delete()
                                    metaFile.delete()
                                    throw java.util.concurrent.CancellationException("Download canceled")
                                }

                                val fetched = deferred.await()
                                try {
                                    if (isPaused()) {
                                        cleanupPendingFiles()
                                        out.flush()
                                        writeHlsMeta(committedSegments, totalBytesWritten)
                                        throw DownloadPausedException("Download paused at segment $segIdx/$totalSegments")
                                    }
                                    if (isCancelled()) {
                                        cleanupPendingFiles()
                                        out.close()
                                        tempFile.delete()
                                        metaFile.delete()
                                        throw java.util.concurrent.CancellationException("Download canceled")
                                    }

                                    var writtenNow = appendFileToStream(fetched.videoFile, out)
                                    val audioFile = fetched.audioFile
                                    if (audioFile != null && audioFile.exists() && audioFile.length() > 0L) {
                                        writtenNow += appendFileToStream(audioFile, out)
                                    }
                                    totalBytesWritten += writtenNow
                                    sessionBytes += writtenNow
                                    committedSegments = segIdx + 1
                                } finally {
                                    fetched.videoFile.delete()
                                    fetched.audioFile?.delete()
                                }

                                val now = System.currentTimeMillis()
                                if (now - lastMetaSyncTimeMs >= META_SYNC_INTERVAL_MS || committedSegments == totalSegments) {
                                    out.flush()
                                    writeHlsMeta(committedSegments, totalBytesWritten)
                                    lastMetaSyncTimeMs = now
                                }

                                val elapsedSec = ((now - startTimeMs) / 1000.0).coerceAtLeast(0.2)
                                val speed = (sessionBytes / elapsedSec).toLong()
                                val avgBytesPerSeg = totalBytesWritten / committedSegments.coerceAtLeast(1)
                                val estimatedTotalBytes = avgBytesPerSeg * totalSegments
                                val remainingBytes = (estimatedTotalBytes - totalBytesWritten).coerceAtLeast(0L)
                                val eta = if (speed > 0L) remainingBytes / speed else -1L

                                onProgress(
                                    totalBytesWritten,
                                    estimatedTotalBytes,
                                    committedSegments,
                                    totalSegments,
                                    speed,
                                    eta
                                )

                                scheduleNextBatch()
                            }
                        }
                        out.flush()
                        writeHlsMeta(committedSegments, totalBytesWritten)
                    } catch (pe: DownloadPausedException) {
                        out.flush()
                        writeHlsMeta(committedSegments, totalBytesWritten)
                        throw pe
                    } catch (ce: java.util.concurrent.CancellationException) {
                        if (isPaused()) {
                            out.flush()
                            writeHlsMeta(committedSegments, totalBytesWritten)
                            throw DownloadPausedException("Download paused at segment $committedSegments/$totalSegments")
                        }
                        out.close()
                        tempFile.delete()
                        metaFile.delete()
                        throw ce
                    } catch (e: Exception) {
                        if (isPaused()) {
                            out.flush()
                            writeHlsMeta(committedSegments, totalBytesWritten)
                            throw DownloadPausedException("Download paused at segment $committedSegments/$totalSegments")
                        }
                        if (isCancelled()) {
                            out.close()
                            tempFile.delete()
                            metaFile.delete()
                            throw java.util.concurrent.CancellationException("Download canceled")
                        }
                        out.flush()
                        writeHlsMeta(committedSegments, totalBytesWritten)
                        throw e
                    }
                }
            } finally {
                segTempDir.deleteRecursively()
            }
        }

        if (isPaused()) {
            writeHlsMeta(totalSegments, totalBytesWritten)
            throw DownloadPausedException("Download paused before finalization")
        }
        if (isCancelled()) {
            tempFile.delete()
            metaFile.delete()
            throw java.util.concurrent.CancellationException("Download canceled")
        }

        val minValidBytes = minOf(100L * 1024L, totalBytesWritten.takeIf { it > 0L } ?: (100L * 1024L))
        if (!com.example.download.storage.DownloadStorageHelper.isValidMediaFile(tempFile, minBytes = minValidBytes)) {
            tempFile.delete()
            metaFile.delete()
            throw java.io.IOException("Downloaded HLS stream failed media verification (corrupted or incomplete)")
        }

        val finalized = com.example.download.storage.DownloadStorageHelper.finalizeTempFile(tempFile, destinationFile)
        metaFile.delete()
        return finalized
    }

    private fun appendFileToStream(source: java.io.File, out: BufferedOutputStream): Long {
        if (!source.exists()) return 0L
        val buf = ByteArray(STREAM_CHUNK_BYTES)
        var total = 0L
        java.io.FileInputStream(source).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                out.write(buf, 0, read)
                total += read
            }
        }
        return total
    }

    internal suspend fun fetchSegmentToFileWithRetries(
        client: OkHttpClient,
        request: Request,
        targetFile: java.io.File,
        maxRetries: Int = 5,
        isPaused: () -> Boolean = { false },
        isCancelled: () -> Boolean = { false }
    ): Long {
        var lastError: Exception? = null
        val activeJob = currentCoroutineContext()[Job]
        for (attempt in 1..maxRetries) {
            if (isPaused()) {
                throw DownloadPausedException("Segment download paused")
            }
            if (isCancelled()) {
                throw java.util.concurrent.CancellationException("Segment download canceled")
            }
            val call = client.newCall(request)
            val cancelHandle = activeJob?.invokeOnCompletion { call.cancel() }
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw java.io.IOException("Segment HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw java.io.IOException("Empty segment body")
                    var bytesWritten = 0L
                    val buf = ByteArray(STREAM_CHUNK_BYTES)
                    targetFile.parentFile?.mkdirs()
                    BufferedOutputStream(java.io.FileOutputStream(targetFile), STREAM_CHUNK_BYTES).use { out ->
                        body.byteStream().use { input ->
                            while (true) {
                                if (isPaused()) {
                                    throw DownloadPausedException("Segment download paused")
                                }
                                if (isCancelled()) {
                                    throw java.util.concurrent.CancellationException("Segment download canceled")
                                }
                                val read = input.read(buf)
                                if (read == -1) break
                                out.write(buf, 0, read)
                                bytesWritten += read
                            }
                        }
                        out.flush()
                    }
                    if (bytesWritten > 0L) {
                        return bytesWritten
                    }
                    targetFile.delete()
                    throw java.io.IOException("Empty segment body")
                }
            } catch (pe: DownloadPausedException) {
                targetFile.delete()
                throw pe
            } catch (ce: java.util.concurrent.CancellationException) {
                targetFile.delete()
                throw ce
            } catch (e: Exception) {
                targetFile.delete()
                if (isPaused()) {
                    throw DownloadPausedException("Segment download paused")
                }
                if (isCancelled()) {
                    throw java.util.concurrent.CancellationException("Segment download canceled")
                }
                lastError = e
                if (attempt < maxRetries) {
                    delay(200L * attempt)
                }
            } finally {
                cancelHandle?.dispose()
            }
        }
        throw lastError ?: java.io.IOException("Segment download failed after $maxRetries retries")
    }

    internal fun decryptFileAes128(
        encryptedFile: java.io.File,
        outputFile: java.io.File,
        keyBytes: ByteArray,
        ivHex: String?,
        segmentSequence: Int
    ) {
        try {
            val ivBytes = if (!ivHex.isNullOrBlank() && ivHex.length == 32) {
                ByteArray(16) { idx ->
                    ivHex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            } else {
                java.nio.ByteBuffer.allocate(16).putLong(8, segmentSequence.toLong()).array()
            }
            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            val secretKey = javax.crypto.spec.SecretKeySpec(keyBytes, "AES")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secretKey, javax.crypto.spec.IvParameterSpec(ivBytes))
            val buf = ByteArray(STREAM_CHUNK_BYTES)
            javax.crypto.CipherInputStream(java.io.FileInputStream(encryptedFile), cipher).use { cis ->
                BufferedOutputStream(java.io.FileOutputStream(outputFile), STREAM_CHUNK_BYTES).use { out ->
                    while (true) {
                        val read = cis.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                    }
                    out.flush()
                }
            }
        } catch (_: Exception) {
            outputFile.delete()
            if (!encryptedFile.renameTo(outputFile)) {
                encryptedFile.copyTo(outputFile, overwrite = true)
            }
        }
    }

    private suspend fun downloadDirectStream(
        mediaUrl: String,
        headers: Map<String, String>,
        destinationFile: java.io.File,
        tempFile: java.io.File,
        streamClient: OkHttpClient,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onProgress: suspend (Long, Long, Int, Int, Long, Long) -> Unit,
        allowRangeRequest: Boolean = true
    ): java.io.File {
        tempFile.parentFile?.mkdirs()
        val metaFile = com.example.download.storage.DownloadStorage.getMetaFile(tempFile)

        var savedUrl = ""
        var savedTotalBytes = -1L
        var savedEtag = ""
        var savedLastModified = ""

        if (metaFile.exists()) {
            runCatching {
                val raw = metaFile.readText().trim()
                if (raw.startsWith("{")) {
                    val obj = JSONObject(raw)
                    savedUrl = obj.optString("url", "")
                    savedTotalBytes = obj.optLong("totalBytes", -1L)
                    savedEtag = obj.optString("etag", "")
                    savedLastModified = obj.optString("lastModified", "")
                }
            }
        }

        if (!allowRangeRequest) {
            if (tempFile.exists()) tempFile.delete()
            if (metaFile.exists()) metaFile.delete()
            savedTotalBytes = -1L
            savedEtag = ""
            savedLastModified = ""
        } else if (tempFile.exists() && savedUrl.isNotBlank() && savedUrl != mediaUrl) {
            // URL changed since partial download was saved; start clean
            tempFile.delete()
            metaFile.delete()
            savedTotalBytes = -1L
            savedEtag = ""
            savedLastModified = ""
        }

        var existingBytes = if (allowRangeRequest && tempFile.exists() && tempFile.isFile) tempFile.length() else 0L
        if (existingBytes > 0L && savedTotalBytes > 0L) {
            if (existingBytes == savedTotalBytes) {
                val minValid = minOf(100L * 1024L, savedTotalBytes)
                if (com.example.download.storage.DownloadStorageHelper.isValidMediaFile(tempFile, minBytes = minValid)) {
                    val finalized = com.example.download.storage.DownloadStorageHelper.finalizeTempFile(tempFile, destinationFile)
                    metaFile.delete()
                    return finalized
                }
            } else if (existingBytes > savedTotalBytes) {
                // Corrupt oversized partial file; reset cleanly
                tempFile.delete()
                metaFile.delete()
                existingBytes = 0L
            }
        }

        fun writeDirectMeta(currentBytes: Long, total: Long, etagVal: String, lastModVal: String) {
            runCatching {
                val obj = JSONObject().apply {
                    put("type", "DIRECT")
                    put("url", mediaUrl)
                    put("downloadedBytes", currentBytes)
                    put("totalBytes", total)
                    put("etag", etagVal)
                    put("lastModified", lastModVal)
                }
                metaFile.writeText(obj.toString())
            }
        }

        val reqBuilder = Request.Builder().url(mediaUrl)
        reqBuilder.header("User-Agent", headers["User-Agent"] ?: USER_AGENT)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        var restartWithoutRange = false
        val directCall = streamClient.newCall(reqBuilder.build())
        val activeJob = currentCoroutineContext()[Job]
        val cancelHandle = activeJob?.invokeOnCompletion { directCall.cancel() }

        try {
            directCall.execute().use { resp ->
                if (resp.code == 416) {
                    // 416 Range Not Satisfiable: check if partial file is already complete and valid
                    val contentRange = resp.header("Content-Range").orEmpty()
                    val remoteTotal = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE)
                        .find(contentRange)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: savedTotalBytes

                    if (existingBytes > 0L && (remoteTotal <= 0L || existingBytes == remoteTotal)) {
                        val minValid = if (remoteTotal > 0L) minOf(100L * 1024L, remoteTotal) else minOf(100L * 1024L, existingBytes)
                        if (com.example.download.storage.DownloadStorageHelper.isValidMediaFile(tempFile, minBytes = minValid)) {
                            onProgress(existingBytes, existingBytes, 0, 0, 0L, 0L)
                            val finalized = com.example.download.storage.DownloadStorageHelper.finalizeTempFile(tempFile, destinationFile)
                            metaFile.delete()
                            return finalized
                        }
                    }
                    // Otherwise local partial file is out of sync; restart cleanly from 0
                    restartWithoutRange = true
                    return@use
                }

                if (!resp.isSuccessful) {
                    throw java.io.IOException("Direct media download failed (HTTP ${resp.code})")
                }

                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.contains("text/html")) {
                    throw java.io.IOException("Provider returned an HTML error page instead of media stream")
                }

                val respEtag = resp.header("ETag").orEmpty()
                val respLastModified = resp.header("Last-Modified").orEmpty()

                // Verify validator consistency when resuming with 206 Partial Content
                if (existingBytes > 0L && resp.code == 206) {
                    val etagMismatch = savedEtag.isNotBlank() && respEtag.isNotBlank() && savedEtag != respEtag
                    val lastModMismatch = savedEtag.isBlank() &&
                        savedLastModified.isNotBlank() &&
                        respLastModified.isNotBlank() &&
                        savedLastModified != respLastModified

                    val contentRangeHeader = resp.header("Content-Range").orEmpty()
                    val crMatch = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE).find(contentRangeHeader)
                    val rangeStart = crMatch?.groupValues?.getOrNull(1)?.toLongOrNull()
                    val offsetMismatch = rangeStart != null && rangeStart != existingBytes

                    if (etagMismatch || lastModMismatch || offsetMismatch) {
                        restartWithoutRange = true
                        return@use
                    }
                }

                // If existingBytes > 0 and server responded 200 OK, server ignored Range header:
                // Do NOT append full response to partial file; truncate tempFile and restart from 0.
                val isVerifiedPartial = existingBytes > 0L && resp.code == 206
                val appendMode = isVerifiedPartial
                val startOffset = if (appendMode) existingBytes else 0L

                val contentRangeHeader = resp.header("Content-Range").orEmpty()
                val crTotal = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)
                    .find(contentRangeHeader)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
                val headerContentLength = resp.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                val bodyContentLength = resp.body?.contentLength() ?: -1L
                val contentLength = if (headerContentLength > 0L) headerContentLength else bodyContentLength
                val totalBytes = when {
                    crTotal > 0L -> crTotal
                    contentLength > 0L -> startOffset + contentLength
                    appendMode && savedTotalBytes > 0L -> savedTotalBytes
                    else -> -1L
                }

                if (totalBytes > 0L && destinationFile.parentFile != null) {
                    if (!com.example.download.storage.DownloadStorageHelper.hasAvailableBytes(destinationFile.parentFile!!, totalBytes - startOffset)) {
                        throw java.io.IOException("Insufficient storage space for ${totalBytes / (1024 * 1024)} MB download")
                    }
                }

                val activeEtag = respEtag.ifBlank { savedEtag }
                val activeLastModified = respLastModified.ifBlank { savedLastModified }
                writeDirectMeta(startOffset, totalBytes, activeEtag, activeLastModified)

                if (startOffset > 0L) {
                    onProgress(startOffset, totalBytes.coerceAtLeast(0L), 0, 0, 0L, -1L)
                }

                val bodyStream = resp.body?.byteStream() ?: throw java.io.IOException("Empty media response stream")
                val buffer = ByteArray(STREAM_CHUNK_BYTES)
                var downloadedBytes = startOffset
                var sessionBytes = 0L
                val startTimeMs = System.currentTimeMillis()
                var lastEmitTimeMs = -1L
                var lastMetaSyncTimeMs = startTimeMs

                BufferedOutputStream(
                    java.io.FileOutputStream(tempFile, appendMode),
                    STREAM_IO_BUFFER_BYTES
                ).use { out ->
                    bodyStream.use { input ->
                        while (true) {
                            if (isPaused()) {
                                out.flush()
                                writeDirectMeta(downloadedBytes, totalBytes, activeEtag, activeLastModified)
                                throw DownloadPausedException("Download paused at $downloadedBytes bytes")
                            }
                            if (isCancelled()) {
                                out.close()
                                tempFile.delete()
                                metaFile.delete()
                                throw java.util.concurrent.CancellationException("Download canceled")
                            }

                            val read = try {
                                input.read(buffer)
                            } catch (e: Exception) {
                                out.flush()
                                writeDirectMeta(downloadedBytes, totalBytes, activeEtag, activeLastModified)
                                if (isPaused()) {
                                    throw DownloadPausedException("Download paused at $downloadedBytes bytes")
                                }
                                if (isCancelled()) {
                                    out.close()
                                    tempFile.delete()
                                    metaFile.delete()
                                    throw java.util.concurrent.CancellationException("Download canceled")
                                }
                                throw e
                            }

                            if (read == -1) break
                            out.write(buffer, 0, read)
                            downloadedBytes += read
                            sessionBytes += read

                            val now = System.currentTimeMillis()
                            val reachedEnd = totalBytes > 0L && downloadedBytes >= totalBytes
                            if (now - lastMetaSyncTimeMs >= META_SYNC_INTERVAL_MS || reachedEnd) {
                                out.flush()
                                writeDirectMeta(downloadedBytes, totalBytes, activeEtag, activeLastModified)
                                lastMetaSyncTimeMs = now
                            }

                            val shouldEmitInitial = lastEmitTimeMs < 0L && sessionBytes >= STREAM_CHUNK_BYTES
                            if (shouldEmitInitial ||
                                (lastEmitTimeMs >= 0L && now - lastEmitTimeMs >= PROGRESS_EMIT_INTERVAL_MS) ||
                                reachedEnd
                            ) {
                                lastEmitTimeMs = now
                                val elapsedSec = ((now - startTimeMs) / 1000.0).coerceAtLeast(0.2)
                                val speed = (sessionBytes / elapsedSec).toLong()
                                val eta = if (totalBytes > downloadedBytes && speed > 0L) {
                                    (totalBytes - downloadedBytes) / speed
                                } else {
                                    -1L
                                }
                                onProgress(downloadedBytes, totalBytes.coerceAtLeast(0L), 0, 0, speed, eta)
                            }
                        }
                        out.flush()
                    }
                }

                writeDirectMeta(downloadedBytes, totalBytes, activeEtag, activeLastModified)

            if (isPaused()) {
                throw DownloadPausedException("Download paused at $downloadedBytes bytes")
            }
            if (isCancelled()) {
                tempFile.delete()
                metaFile.delete()
                throw java.util.concurrent.CancellationException("Download canceled")
            }

            if (totalBytes > 0L && tempFile.length() != totalBytes) {
                throw java.io.IOException("Incomplete download: expected $totalBytes bytes, received ${tempFile.length()} bytes")
            }

            val minValidBytes = if (totalBytes > 0L) minOf(100L * 1024L, totalBytes) else 100L * 1024L
            if (!com.example.download.storage.DownloadStorageHelper.isValidMediaFile(tempFile, minBytes = minValidBytes)) {
                tempFile.delete()
                metaFile.delete()
                throw java.io.IOException("Downloaded file failed media integrity check")
            }
            }
        } finally {
            cancelHandle?.dispose()
        }

        if (restartWithoutRange) {
            return downloadDirectStream(
                mediaUrl = mediaUrl,
                headers = headers,
                destinationFile = destinationFile,
                tempFile = tempFile,
                streamClient = streamClient,
                isPaused = isPaused,
                isCancelled = isCancelled,
                onProgress = onProgress,
                allowRangeRequest = false
            )
        }

        val finalized = com.example.download.storage.DownloadStorageHelper.finalizeTempFile(tempFile, destinationFile)
        metaFile.delete()
        return finalized
    }

    /**
     * Downloads or copies the user-selected subtitle option (External source subtitle or cached AI translation)
     * into the episode's target subtitle file inside `<Episode>/Subtitles/`.
     * Writes to a `.part` file first and atomically finalizes only after verifying non-empty valid subtitle content.
     */
    suspend fun downloadSubtitle(
        subtitleOption: com.example.download.model.DownloadSubtitleOption,
        headers: Map<String, String>,
        destinationSubFile: java.io.File,
        streamClient: OkHttpClient = httpClient,
        scopedMediaFetcher: MiruroScopedMediaFetcher? = null
    ): Result<java.io.File?> = withContext(Dispatchers.IO) {
        if (subtitleOption.isNone || subtitleOption.url.isBlank()) {
            return@withContext Result.success(null)
        }
        runCatching {
            if (destinationSubFile.exists() &&
                destinationSubFile.isFile &&
                destinationSubFile.length() > 0L &&
                !destinationSubFile.name.endsWith(".part") &&
                !destinationSubFile.name.endsWith(".tmp")
            ) {
                return@runCatching destinationSubFile
            }
            destinationSubFile.parentFile?.mkdirs()
            val tempSubFile = java.io.File(destinationSubFile.parentFile, "${destinationSubFile.name}.part")
            try {
                val url = subtitleOption.url.trim()
                if (url.startsWith("file:", ignoreCase = true)) {
                    val sourceFile = runCatching { java.io.File(java.net.URI(url)) }.getOrNull()
                        ?: java.io.File(android.net.Uri.parse(url).path ?: url.removePrefix("file://").removePrefix("file:"))
                    if (!sourceFile.exists() || sourceFile.length() == 0L) {
                        throw java.io.IOException("Cached AI subtitle file not found at ${sourceFile.absolutePath}")
                    }
                    sourceFile.copyTo(tempSubFile, overwrite = true)
                    com.example.download.storage.DownloadStorageHelper.finalizeTempFile(tempSubFile, destinationSubFile)
                } else {
                    if (!url.startsWith("http://", ignoreCase = true) &&
                        !url.startsWith("https://", ignoreCase = true)
                    ) {
                        throw MiruroSubtitleException(
                            kind = MiruroSubtitleFailureKind.MALFORMED_URL,
                            message = "Unsupported subtitle URL scheme."
                        )
                    }
                    val sanitized = MiruroHeaderPolicy.sanitizeHeadersForDestination(url, headers).toMutableMap()
                    if (MiruroHeaderPolicy.findHeaderIgnoreCase(sanitized, "User-Agent").isNullOrBlank()) {
                        sanitized["User-Agent"] = USER_AGENT
                    }
                    if (MiruroHostPolicy.isMiruroHttpsUrl(url)) {
                        if (MiruroHeaderPolicy.findHeaderIgnoreCase(sanitized, "Referer").isNullOrBlank()) {
                            val defaultRef = MiruroUrlResolver.defaultRefererFor(MiruroProvider.DEFAULT_BASE_URL, url)
                            if (defaultRef.isNotBlank()) sanitized["Referer"] = defaultRef
                        }
                        if (MiruroHeaderPolicy.findHeaderIgnoreCase(sanitized, "Origin").isNullOrBlank()) {
                            val origin = MiruroUrlResolver.extractOrigin(
                                MiruroHeaderPolicy.findHeaderIgnoreCase(sanitized, "Referer").orEmpty()
                            )
                            if (origin.isNotBlank()) sanitized["Origin"] = origin
                        }
                    }

                    val (statusCode, respHeaders, text) = if (
                        scopedMediaFetcher != null && MiruroHostPolicy.isMiruroHttpsUrl(url)
                    ) {
                        val resp = scopedMediaFetcher.fetch(url, sanitized)
                        Triple(resp.httpCode, resp.headers, resp.body)
                    } else {
                        val reqBuilder = Request.Builder().url(url)
                        sanitized.forEach { (k, v) -> reqBuilder.header(k, v) }
                        streamClient.newCall(reqBuilder.build()).execute().use { resp ->
                            val hdrs = LinkedHashMap<String, String>()
                            resp.headers.forEach { pair -> hdrs[pair.first] = pair.second }
                            val bodyText = resp.body?.byteStream()?.use { stream ->
                                readBoundedUtf8(stream, MAX_SUBTITLE_BYTES)
                            }.orEmpty()
                            Triple(resp.code, hdrs, bodyText)
                        }
                    }

                    val sanitizedTarget = MiruroDiagnosticsSanitizer.sanitizeUrl(url)
                    if (statusCode !in 200..299) {
                        throw MiruroSubtitleValidator.classifyHttpFailure(
                            httpCode = statusCode,
                            headers = respHeaders,
                            bodySample = text,
                            sanitizedTarget = sanitizedTarget
                        )
                    }
                    val cleanedText = MiruroSubtitleValidator.validateSubtitleBody(
                        rawBody = text,
                        headers = respHeaders,
                        sanitizedTarget = sanitizedTarget
                    )
                    tempSubFile.writeText(cleanedText, Charsets.UTF_8)
                    com.example.download.storage.DownloadStorageHelper.finalizeTempFile(tempSubFile, destinationSubFile)
                }
            } catch (e: Exception) {
                if (tempSubFile.exists()) tempSubFile.delete()
                throw e
            }
        }
    }

    class DownloadPausedException(message: String) : Exception(message)

    private fun unescapeHtml(text: String): String {
        return text
            .replace("&#039;", "'")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#39;", "'")
    }
}

