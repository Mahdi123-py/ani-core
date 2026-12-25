package com.example.data.anicli

import android.util.Log
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeRating
import com.example.data.models.AnimeSource
import com.example.data.models.AudioVariantOption
import com.example.data.models.EpisodeItem
import com.example.data.models.PlaybackStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Legacy optional HiAnime provider wrapping Ani-Core's preserved HiAnime/ZokoAnime
 * scraping engine (aligned with upstream `pystardust/ani-cli` v5.1 / 5.1.8, commit `7867d3b3`).
 *
 * This provider is never initialized or queried by search unless the user explicitly enables
 * HiAnime in Provider Settings.
 */
class HiAnimeProvider(
    private val serviceProvider: () -> AniCliService
) : AnimeProvider {

    constructor(service: AniCliService) : this(serviceProvider = { service })

    private val service: AniCliService by lazy { serviceProvider() }

    override val source: AnimeSource = AnimeSource.HIANIME
    override val displayName: String = "HiAnime"
    override val engineVersion: String = AnimeProviderManager.HIANIME_ENGINE_VERSION

    override suspend fun search(query: String): List<AnimeItem> {
        return service.search(query).map { item ->
            val cleanDesc = AnimeDescriptionSanitizer.clean(item.description)
            if (item.source == AnimeSource.HIANIME && item.description == cleanDesc) item
            else item.copy(
                source = AnimeSource.HIANIME,
                description = cleanDesc
            )
        }
    }

    override suspend fun getEpisodes(animeId: String): List<EpisodeItem> {
        return service.getEpisodes(animeId).map { ep ->
            ep.copy(
                source = AnimeSource.HIANIME,
                animeId = animeId
            )
        }
    }

    override suspend fun getSubjectDetails(animeId: String): AnimeItem? {
        val html = service.fetchDetailsPageHtml(animeId).orEmpty()
        val parsedDescription = AnimeDescriptionSanitizer.extractFromHtml(html)
        val parsedRating = service.parseScoreFromHtml(html)
        val eps = getEpisodes(animeId)
        val cleanTitle = animeId
            .substringBeforeLast("-")
            .replace("-", " ")
            .split(" ")
            .joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
            .ifBlank { animeId }
        return AnimeItem(
            id = animeId,
            title = cleanTitle,
            coverUrl = DEFAULT_COVER_URL,
            rating = parsedRating?.normalizedOutOfTen ?: 0.0,
            episodesCount = eps.size,
            source = AnimeSource.HIANIME,
            description = parsedDescription,
            numericId = animeId.substringAfterLast("-", ""),
            ratingInfo = parsedRating
        )
    }

    override suspend fun resolveStream(
        episodeId: String,
        mode: String,
        requestedAudioVariantId: String?,
        streamClient: OkHttpClient?
    ): PlaybackStream? {
        return if (streamClient != null) {
            service.resolveStream(
                episodeId = episodeId,
                mode = mode,
                requestedAudioVariantId = requestedAudioVariantId,
                streamClient = streamClient
            )
        } else {
            service.resolveStream(
                episodeId = episodeId,
                mode = mode,
                requestedAudioVariantId = requestedAudioVariantId
            )
        }
    }

    suspend fun getHomeCategories(): List<com.example.data.models.HomeCategory> {
        return service.fetchHomeSections()
    }

    suspend fun getSupplementalHomeCategories(
        existingIds: Set<String>,
        existingTitles: Set<String>
    ): List<com.example.data.models.HomeCategory> {
        return service.fetchSupplementalHomeCategories(existingIds, existingTitles)
    }

    companion object {
        internal const val DEFAULT_COVER_URL =
            "https://cdn.anipixcdn.co/thumbnail/71a3cb155f8dc89bf3d0365288219936.jpg"
    }
}

/**
 * Modern primary Ani-CLI provider implementing the Miruro source introduced in upstream
 * `pystardust/ani-cli` v5.2.0 (commit `90238a891fbf96291b7dccf8f2fb2fa16638ddb0`, with
 * compatible v5.2.4 `61606c9c` quality sorting and empty-episode handling).
 *
 * Strictly isolated from legacy HiAnime IDs and endpoints:
 * - Search: `GET {baseUrl}/search?q={query}`
 * - Episodes: `GET {baseUrl}/watch/{showId}/x?ep=1`
 * - Media/Streams: `GET {baseUrl}/watch/{showId}/x?ep={epNo}`
 * - Composite anime ID format: `{anilistId}:{miruroShowId}:{malId}` (or `{anilistId}:{miruroShowId}`)
 * - Episode ID format: `miruro:{miruroShowId}:ep:{episodeNumber}`
 */
class MiruroProvider(
    private val clientProvider: (() -> OkHttpClient)? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val hlsHelperProvider: () -> AniCliService = { AniCliService(clientProvider = clientProvider) },
    private val transportProvider: (() -> MiruroHttpTransport)? = null,
    private val userAgentProvider: () -> String? = { null },
    private val scopedMediaFetcherProvider: () -> MiruroScopedMediaFetcher? = { null }
) : AnimeProvider {

    private val httpClient: OkHttpClient get() = clientProvider?.invoke() ?: client
    private val defaultTransport: MiruroHttpTransport by lazy {
        OkHttpMiruroTransport(clientProvider = clientProvider, fallbackClient = client)
    }
    internal val activeTransport: MiruroHttpTransport
        get() = transportProvider?.invoke() ?: defaultTransport

    private val hlsHelper: AniCliService by lazy { hlsHelperProvider() }

    override val source: AnimeSource = AnimeSource.MIRURO
    override val displayName: String = "Miruro"
    override val engineVersion: String = AnimeProviderManager.MIRURO_ENGINE_VERSION

    @Volatile
    var lastCloudflareBlocked: Boolean = false
        private set

    @Volatile
    var lastSearchDiagnostics: MiruroSearchDiagnostics? = null
        private set

    @Volatile
    var lastStreamResolutionError: MiruroSearchException? = null
        private set

    private data class CachedEpisodes(
        val episodes: List<EpisodeItem>,
        val storedAtMs: Long
    )

    private val watchEpisodesCache = ConcurrentHashMap<String, CachedEpisodes>()

    class CloudflareBlockedException(message: String) : Exception(message)

    internal data class ParsedSearchOutcome(
        val items: List<AnimeItem>,
        val hasItemsMarker: Boolean,
        val hasZeroResultIndicator: Boolean,
        val rawEntryCount: Int,
        val responseFormat: String,
        val isMalformedArray: Boolean = false
    )

    internal fun buildSearchUrl(query: String): String {
        val normalizedBase = baseUrl.trim().trimEnd('/').toHttpUrl()
        return normalizedBase.newBuilder()
            .addPathSegment("search")
            .addQueryParameter("q", query.trim())
            .build()
            .toString()
    }

    override suspend fun search(query: String): List<AnimeItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            lastSearchDiagnostics = null
            return@withContext emptyList()
        }

        val url = buildSearchUrl(trimmed)
        val startedNanos = System.nanoTime()
        val transport = activeTransport

        fun elapsedMs(): Long = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)

        val fetched = try {
            fetchSearchPage(transport, url)
        } catch (e: MiruroSearchException) {
            val diag = MiruroSearchDiagnostics(
                requestUrl = url,
                finalUrl = e.finalUrl,
                httpCode = e.httpCode,
                contentType = e.contentType,
                durationMs = elapsedMs(),
                responseFormat = classifyResponseFormat(e.contentType, ""),
                isCloudflareChallenge = e.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                hasItemsMarker = false,
                rawEntryCount = 0,
                convertedCount = 0,
                failureKind = e.kind,
                transportName = transport.transportName,
                sanitizedExcerpt = sanitizeExcerpt(e.message)
            )
            lastSearchDiagnostics = diag
            logSearchDiagnostics(diag, e)
            throw e
        } catch (e: SocketTimeoutException) {
            lastCloudflareBlocked = false
            val ex = MiruroSearchException(
                kind = MiruroFailureKind.TIMEOUT,
                message = "Miruro search timed out.",
                cause = e
            )
            val diag = MiruroSearchDiagnostics(
                requestUrl = url,
                finalUrl = null,
                httpCode = null,
                contentType = null,
                durationMs = elapsedMs(),
                responseFormat = "none",
                isCloudflareChallenge = false,
                hasItemsMarker = false,
                rawEntryCount = 0,
                convertedCount = 0,
                failureKind = MiruroFailureKind.TIMEOUT,
                transportName = transport.transportName,
                sanitizedExcerpt = sanitizeExcerpt(e.message.orEmpty())
            )
            lastSearchDiagnostics = diag
            logSearchDiagnostics(diag, ex)
            throw ex
        } catch (e: IOException) {
            lastCloudflareBlocked = false
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "network error"
            val ex = MiruroSearchException(
                kind = MiruroFailureKind.NETWORK_ERROR,
                message = "Unable to reach Miruro: $detail",
                cause = e
            )
            val diag = MiruroSearchDiagnostics(
                requestUrl = url,
                finalUrl = null,
                httpCode = null,
                contentType = null,
                durationMs = elapsedMs(),
                responseFormat = "none",
                isCloudflareChallenge = false,
                hasItemsMarker = false,
                rawEntryCount = 0,
                convertedCount = 0,
                failureKind = MiruroFailureKind.NETWORK_ERROR,
                transportName = transport.transportName,
                sanitizedExcerpt = sanitizeExcerpt(detail)
            )
            lastSearchDiagnostics = diag
            logSearchDiagnostics(diag, ex)
            throw ex
        }

        val outcome = parseSearchResponseDetailed(fetched.body, fetched.contentType)
        val durationMs = elapsedMs()
        val excerpt = sanitizeExcerpt(fetched.body)

        if (!outcome.hasItemsMarker && !outcome.hasZeroResultIndicator) {
            val ex = MiruroSearchException(
                kind = MiruroFailureKind.UNEXPECTED_FORMAT,
                message = "Miruro returned an unexpected response format without search data.",
                httpCode = fetched.httpCode,
                finalUrl = fetched.finalUrl,
                contentType = fetched.contentType
            )
            val diag = MiruroSearchDiagnostics(
                requestUrl = url,
                finalUrl = fetched.finalUrl,
                httpCode = fetched.httpCode,
                contentType = fetched.contentType,
                durationMs = durationMs,
                responseFormat = outcome.responseFormat,
                isCloudflareChallenge = false,
                hasItemsMarker = false,
                rawEntryCount = 0,
                convertedCount = 0,
                failureKind = MiruroFailureKind.UNEXPECTED_FORMAT,
                transportName = transport.transportName,
                sanitizedExcerpt = excerpt
            )
            lastSearchDiagnostics = diag
            logSearchDiagnostics(diag, ex)
            throw ex
        }

        if (outcome.isMalformedArray || (outcome.hasItemsMarker && outcome.rawEntryCount > 0 && outcome.items.isEmpty())) {
            val message = if (outcome.isMalformedArray) {
                "Miruro returned a truncated or malformed search payload."
            } else {
                "Miruro returned ${outcome.rawEntryCount} search entries, but none could be parsed."
            }
            val ex = MiruroSearchException(
                kind = MiruroFailureKind.PARSE_ERROR,
                message = message,
                httpCode = fetched.httpCode,
                finalUrl = fetched.finalUrl,
                contentType = fetched.contentType
            )
            val diag = MiruroSearchDiagnostics(
                requestUrl = url,
                finalUrl = fetched.finalUrl,
                httpCode = fetched.httpCode,
                contentType = fetched.contentType,
                durationMs = durationMs,
                responseFormat = outcome.responseFormat,
                isCloudflareChallenge = false,
                hasItemsMarker = true,
                rawEntryCount = outcome.rawEntryCount,
                convertedCount = 0,
                failureKind = MiruroFailureKind.PARSE_ERROR,
                transportName = transport.transportName,
                sanitizedExcerpt = excerpt
            )
            lastSearchDiagnostics = diag
            logSearchDiagnostics(diag, ex)
            throw ex
        }

        val diag = MiruroSearchDiagnostics(
            requestUrl = url,
            finalUrl = fetched.finalUrl,
            httpCode = fetched.httpCode,
            contentType = fetched.contentType,
            durationMs = durationMs,
            responseFormat = outcome.responseFormat,
            isCloudflareChallenge = false,
            hasItemsMarker = outcome.hasItemsMarker,
            rawEntryCount = outcome.rawEntryCount,
            convertedCount = outcome.items.size,
            failureKind = null,
            transportName = transport.transportName,
            sanitizedExcerpt = excerpt
        )
        lastSearchDiagnostics = diag
        logSearchDiagnostics(diag, null)
        outcome.items
    }

    override suspend fun getEpisodes(animeId: String): List<EpisodeItem> = withContext(Dispatchers.IO) {
        val showId = extractShowId(animeId)
        if (showId.isBlank()) return@withContext emptyList()
        val cached = watchEpisodesCache[showId]
        if (cached != null && (System.currentTimeMillis() - cached.storedAtMs) < WATCH_CACHE_TTL_MS) {
            return@withContext cached.episodes.map { it.copy(animeId = animeId) }
        }
        runCatching {
            val url = "${baseUrl.trimEnd('/')}/watch/$showId/x?ep=1"
            val html = fetchPage(url)
            parseEpisodesResponse(html, animeId).also { eps ->
                if (eps.isNotEmpty()) {
                    watchEpisodesCache[showId] = CachedEpisodes(eps, System.currentTimeMillis())
                }
            }
        }.getOrElse { error ->
            if (error is CloudflareBlockedException) {
                Log.w(TAG, "Miruro getEpisodes blocked by Cloudflare challenge: ${error.message}")
                throw MiruroSearchException(
                    kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                    message = error.message ?: "Miruro requires browser verification.",
                    httpCode = 403,
                    cause = error
                )
            } else if (error is MiruroSearchException && error.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                throw error
            } else {
                Log.e(TAG, "Miruro getEpisodes failed safely: ${error.message}", error)
            }
            emptyList()
        }
    }

    override suspend fun getSubjectDetails(animeId: String): AnimeItem? = withContext(Dispatchers.IO) {
        val showId = extractShowId(animeId)
        if (showId.isBlank()) return@withContext null
        val url = "${baseUrl.trimEnd('/')}/watch/$showId/x?ep=1"
        val html = try {
            fetchPage(url)
        } catch (ce: CloudflareBlockedException) {
            Log.w(TAG, "Miruro getSubjectDetails blocked by Cloudflare challenge: ${ce.message}")
            throw MiruroSearchException(
                kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                message = ce.message ?: "Miruro requires browser verification.",
                httpCode = 403,
                cause = ce
            )
        } catch (me: MiruroSearchException) {
            if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) throw me
            Log.w(TAG, "Miruro getSubjectDetails failed safely: ${me.message}")
            ""
        } catch (e: Exception) {
            Log.w(TAG, "Miruro getSubjectDetails failed safely: ${e.message}")
            ""
        }
        val eps = if (html.isNotBlank()) {
            parseEpisodesResponse(html, animeId).also { parsed ->
                if (parsed.isNotEmpty()) {
                    watchEpisodesCache[showId] = CachedEpisodes(parsed, System.currentTimeMillis())
                }
            }
        } else {
            emptyList()
        }
        parseSubjectDetailsFromHtml(html = html, animeId = animeId, episodesCount = eps.size)
    }

    internal fun parseSubjectDetailsFromHtml(
        html: String,
        animeId: String,
        episodesCount: Int = 0
    ): AnimeItem {
        val showId = extractShowId(animeId)
        val numericMalId = extractMalId(animeId).ifBlank { extractAniListId(animeId) }
        val fallbackTitle = showId
            .replace("-", " ")
            .split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
            .ifBlank { animeId }

        val rawInlineDescription = if (html.isNotBlank()) {
            findJsField(html, "description")
                ?: findJsField(html, "synopsis")
                ?: findJsField(html, "overview")
                ?: findJsField(html, "summary")
        } else null
        val description = AnimeDescriptionSanitizer.clean(
            rawInlineDescription?.let(::unescapeJsString)
        ).ifBlank {
            AnimeDescriptionSanitizer.extractFromHtml(html)
        }

        val rawCover = if (html.isNotBlank()) {
            findJsField(html, "cover")
                ?: findJsField(html, "poster")
                ?: findJsField(html, "poster_url")
                ?: findJsField(html, "cover_url")
                ?: extractMetaPropertyContent(html, "og:image")
        } else null
        val coverUrl = MiruroPosterUrlResolver.resolvePosterUrl(
            rawUrl = rawCover?.let(::unescapeJsString),
            baseUrl = baseUrl
        )

        val year = if (html.isNotBlank()) {
            findJsField(html, "seasonYear")
                ?: findJsField(html, "year")
                ?: Regex("""(?:^|[,{;\s])"?(?:seasonYear|year)"?\s*:\s*(\d{4})\b""")
                    .find(html)?.groupValues?.getOrNull(1)
                ?: ""
        } else ""

        val ratingInfo = if (html.isNotBlank()) extractMiruroRatingFromHtml(html) else null

        return AnimeItem(
            id = animeId,
            title = fallbackTitle,
            coverUrl = coverUrl,
            rating = ratingInfo?.normalizedOutOfTen ?: 0.0,
            episodesCount = episodesCount,
            source = AnimeSource.MIRURO,
            year = year.take(4),
            description = description,
            numericId = numericMalId,
            ratingInfo = ratingInfo
        )
    }

    internal fun extractMiruroRatingFromHtml(html: String): AnimeRating? {
        val avgRaw = findJsField(html, "averageScore")?.toDoubleOrNull()
            ?: Regex("""(?:^|[,{;\s])"?averageScore"?\s*:\s*(\d+(?:\.\d+)?)\b""")
                .find(html)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        if (avgRaw != null && avgRaw > 0.0) {
            AnimeRating.fromScore(
                rawValue = avgRaw,
                scale = 100,
                source = "Miruro",
                voteCount = null,
                isExternal = false
            )?.let { return it }
        }
        val scoreRaw = findJsField(html, "score")?.toDoubleOrNull()
            ?: Regex("""(?:^|[,{;\s])"?score"?\s*:\s*(\d+(?:\.\d+)?)\b""")
                .find(html)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        if (scoreRaw != null && scoreRaw > 0.0) {
            val scale = if (scoreRaw > 10.0) 100 else 10
            AnimeRating.fromScore(
                rawValue = scoreRaw,
                scale = scale,
                source = "Miruro",
                voteCount = null,
                isExternal = false
            )?.let { return it }
        }
        return null
    }

    private fun extractMetaPropertyContent(html: String, propertyName: String): String? {
        val pattern = Pattern.compile(
            """<meta[^>]+property=["']${Pattern.quote(propertyName)}["'][^>]+content=["']([^"']*)["'][^>]*>|<meta[^>]+content=["']([^"']*)["'][^>]+property=["']${Pattern.quote(propertyName)}["'][^>]*>""",
            Pattern.CASE_INSENSITIVE
        )
        val m = pattern.matcher(html)
        return if (m.find()) (m.group(1) ?: m.group(2)) else null
    }

    override suspend fun resolveStream(
        episodeId: String,
        mode: String,
        requestedAudioVariantId: String?,
        streamClient: OkHttpClient?
    ): PlaybackStream? = withContext(Dispatchers.IO) {
        val parsedRef = parseEpisodeId(episodeId) ?: return@withContext null
        val (showId, epNo) = parsedRef
        val activeStreamClient = streamClient ?: httpClient
        val scopedFetcher = scopedMediaFetcherProvider()
        val sessionUa = runCatching { userAgentProvider() }.getOrNull()?.takeIf { it.isNotBlank() }
        lastStreamResolutionError = null

        val startedNanos = System.nanoTime()
        fun elapsedMs(): Long = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
        try {
            val pageUrl = "${baseUrl.trimEnd('/')}/watch/$showId/x?ep=$epNo"
            val streamProxyLabel = formatProxySummary(activeStreamClient.proxy)
            val routeLabel = if (streamProxyLabel.startsWith("SOCKS")) "INTERNAL_SOCKS5" else if (streamProxyLabel == "DIRECT") "DIRECT_OR_EXTERNAL" else streamProxyLabel
            safeLog(
                Log.INFO,
                "[MiruroResolver] stage=START seq=1 ep=$epNo mode=$mode method=GET " +
                    "transport=${activeTransport.transportName} route=$routeLabel " +
                    "hasScopedFetcher=${scopedFetcher != null} streamProxy=$streamProxyLabel " +
                    "host=${MiruroDiagnosticsSanitizer.sanitizeHost(pageUrl)}"
            )
            val html = fetchPage(pageUrl)
            val parsedTracks = parseMediaTracks(html, pageUrl)
            val hasTracksKey = html.contains("tracks:[") || html.contains("\"tracks\":[")
            val hasStreamsKey = html.contains("streams:[") || html.contains("\"streams\":[")
            val hasChallengeHint = MiruroChallengeDetector.isChallengeHtml(html)
            safeLog(
                Log.INFO,
                "[MiruroResolver] stage=PAGE_FETCH seq=2 ep=$epNo host=${MiruroDiagnosticsSanitizer.sanitizeHost(pageUrl)} " +
                    "ms=${elapsedMs()} htmlLen=${html.length} parsedTracks=${parsedTracks.size} " +
                    "hasTracksKey=$hasTracksKey hasStreamsKey=$hasStreamsKey hasChallengeHint=$hasChallengeHint"
            )
            if (parsedTracks.isEmpty()) {
                val excerpt = sanitizeExcerpt(html, maxLen = 160)
                val emptyErr = MiruroSearchException(
                    kind = MiruroFailureKind.PARSE_ERROR,
                    message = "No playable tracks parsed from Miruro watch page (htmlLen=${html.length}, hasTracks=$hasTracksKey, hasStreams=$hasStreamsKey, transport=${activeTransport.transportName})."
                )
                lastStreamResolutionError = emptyErr
                safeLog(
                    Log.WARN,
                    "[MiruroResolver] stage=EXTRACT_EMPTY seq=2 ep=$epNo host=${MiruroDiagnosticsSanitizer.sanitizeHost(pageUrl)} " +
                        "htmlLen=${html.length} hasTracksKey=$hasTracksKey hasStreamsKey=$hasStreamsKey " +
                        "excerpt=$excerpt"
                )
                return@withContext null
            }

            val availableModes = LinkedHashSet<String>()
            if (parsedTracks.any { it.trackKind == "ssub" || it.trackKind == "sub" }) {
                availableModes.add("sub")
            }
            if (parsedTracks.any { it.trackKind == "dub" }) {
                availableModes.add("dub")
            }

            val wantsDub = (!requestedAudioVariantId.isNullOrBlank() &&
                !requestedAudioVariantId.equals("sub", ignoreCase = true)) ||
                mode.equals("dub", ignoreCase = true)

            val wantedKinds = if (wantsDub) {
                listOf("dub", "ssub", "sub")
            } else {
                listOf("ssub", "sub", "dub")
            }

            data class CandidateResolution(
                val stream: PlaybackStream,
                val trackKind: String,
                val resolutionHeight: Int
            )

            val candidates = mutableListOf<CandidateResolution>()
            var challengeEncountered: MiruroSearchException? = null
            var lastPlaylistFailure: MiruroSearchException? = null

            for (kind in wantedKinds) {
                val trackBlock = parsedTracks.firstOrNull { it.trackKind == kind } ?: continue
                for (server in trackBlock.servers) {
                    val subtitleFallbackReferer = server.referer.takeIf { MiruroHostPolicy.isMiruroUrl(it) }.orEmpty()
                    val resolvedSubtitles = server.subtitles.mapNotNull { sub ->
                        val resolvedSubUrl = MiruroUrlResolver.resolveMediaUrl(
                            rawUrl = sub.url,
                            baseUrl = pageUrl,
                            fallbackReferer = subtitleFallbackReferer
                        ) ?: return@mapNotNull null
                        sub.copy(url = resolvedSubUrl)
                    }

                    for (mediaStream in server.streams) {
                        val streamUrl = MiruroUrlResolver.resolveMediaUrl(
                            rawUrl = mediaStream.url,
                            baseUrl = pageUrl,
                            fallbackReferer = server.referer
                        ) ?: continue

                        val headers = MiruroHeaderPolicy.buildMediaHeaders(
                            targetUrl = streamUrl,
                            referer = server.referer,
                            origin = server.origin,
                            baseUrl = pageUrl,
                            sessionUserAgent = sessionUa ?: USER_AGENT
                        )
                        val isHls = mediaStream.format.contains("hls", ignoreCase = true) ||
                            streamUrl.contains(".m3u8", ignoreCase = true)

                        if (isHls) {
                            val isMiruroHost = MiruroHostPolicy.isMiruroHttpsUrl(streamUrl)
                            val useBrowserScoped = isMiruroHost && scopedFetcher != null
                            val activeProxyLabel = if (useBrowserScoped) "GECKO" else formatProxySummary(activeStreamClient.proxy)
                            val cookieCount = if (isMiruroHost) MiruroScopedCookieJar.sharedStore.cookieCountFor(streamUrl) else 0
                            safeLog(
                                Log.INFO,
                                "[MiruroResolver] stage=CANDIDATE seq=3 ep=$epNo kind=$kind server=${server.name} " +
                                    "host=${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)} isMiruroHost=$isMiruroHost " +
                                    "route=${if (useBrowserScoped) "GECKO" else "OKHTTP"} proxy=$activeProxyLabel " +
                                    "hasOkHttpCookies=${cookieCount > 0} subs=${resolvedSubtitles.size} " +
                                    MiruroDiagnosticsSanitizer.headerPresenceSummary(headers)
                            )
                            val playlistText = try {
                                if (isMiruroHost && scopedFetcher != null) {
                                    val resp = scopedFetcher.fetch(streamUrl, headers)
                                    val looksChallenge = MiruroChallengeDetector.isChallengeResponse(
                                        httpCode = resp.httpCode,
                                        headers = resp.headers,
                                        body = resp.body
                                    )
                                    safeLog(
                                        if (resp.httpCode in 200..299 && !looksChallenge) Log.INFO else Log.WARN,
                                        "[MiruroResolver] stage=PLAYLIST_GECKO seq=4 ep=$epNo " +
                                            "host=${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)} " +
                                            "status=${resp.httpCode} cf=$looksChallenge ct=${resp.contentType.orEmpty()} " +
                                            "bodyLen=${resp.body.length} hasM3u=${resp.body.contains("#EXTM3U")} " +
                                            MiruroDiagnosticsSanitizer.headerPresenceSummary(headers)
                                    )
                                    if (looksChallenge) {
                                        val ex = MiruroSearchException(
                                            kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                                            message = "Miruro stream playlist requires browser verification.",
                                            httpCode = resp.httpCode
                                        )
                                        challengeEncountered = ex
                                        continue
                                    }
                                    if (resp.httpCode !in 200..299) {
                                        lastPlaylistFailure = MiruroSearchException(
                                            kind = MiruroFailureKind.HTTP_ERROR,
                                            message = "Miruro playlist HTTP ${resp.httpCode} via GECKO (${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)}).",
                                            httpCode = resp.httpCode,
                                            contentType = resp.contentType
                                        )
                                        continue
                                    }
                                    resp.body
                                } else {
                                    fetchRawWithHeaders(activeStreamClient, streamUrl, headers)
                                }
                            } catch (cf: CloudflareBlockedException) {
                                val ex = MiruroSearchException(
                                    kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                                    message = cf.message ?: "Miruro stream playlist requires browser verification.",
                                    httpCode = 403,
                                    cause = cf
                                )
                                challengeEncountered = ex
                                safeLog(
                                    Log.WARN,
                                    "[MiruroResolver] stage=PLAYLIST_CF seq=4 ep=$epNo " +
                                        "host=${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)} " +
                                        "route=${if (useBrowserScoped) "GECKO" else "OKHTTP"} proxy=$activeProxyLabel " +
                                        "hasOkHttpCookies=${cookieCount > 0} " +
                                        MiruroDiagnosticsSanitizer.headerPresenceSummary(headers),
                                    cf
                                )
                                continue
                            } catch (e: Exception) {
                                val httpCode = Regex("""HTTP (\d{3})""").find(e.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
                                val failureKind = when {
                                    e is SocketTimeoutException -> MiruroFailureKind.TIMEOUT
                                    httpCode != null -> MiruroFailureKind.HTTP_ERROR
                                    else -> MiruroFailureKind.NETWORK_ERROR
                                }
                                val detailMsg = if (httpCode != null) {
                                    "Playlist HTTP $httpCode via $activeProxyLabel (${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)}, hasOkHttpCookies=${cookieCount > 0})"
                                } else {
                                    "Playlist ${e.javaClass.simpleName} via $activeProxyLabel (${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)}): ${MiruroDiagnosticsSanitizer.sanitizeText(e.message.orEmpty(), 120)}"
                                }
                                lastPlaylistFailure = MiruroSearchException(
                                    kind = failureKind,
                                    message = detailMsg,
                                    httpCode = httpCode,
                                    cause = e
                                )
                                safeLog(
                                    Log.WARN,
                                    "[MiruroResolver] stage=PLAYLIST_FAIL seq=4 ep=$epNo " +
                                        "host=${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)} " +
                                        "route=${if (useBrowserScoped) "GECKO" else "OKHTTP"} proxy=$activeProxyLabel " +
                                        "kind=$failureKind httpCode=$httpCode errType=${e.javaClass.simpleName} " +
                                        "err=${MiruroDiagnosticsSanitizer.sanitizeText(e.message.orEmpty())}",
                                    e
                                )
                                continue
                            }
                            if (!playlistText.contains("#EXTM3U")) {
                                val excerpt = sanitizeExcerpt(playlistText, maxLen = 160)
                                lastPlaylistFailure = MiruroSearchException(
                                    kind = MiruroFailureKind.UNEXPECTED_FORMAT,
                                    message = "Playlist response was not M3U8 via $activeProxyLabel (${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)}, bodyLen=${playlistText.length})."
                                )
                                safeLog(
                                    Log.WARN,
                                    "[MiruroResolver] stage=PLAYLIST_NON_M3U seq=4 ep=$epNo " +
                                        "host=${MiruroDiagnosticsSanitizer.sanitizeHost(streamUrl)} " +
                                        "route=${if (useBrowserScoped) "GECKO" else "OKHTTP"} proxy=$activeProxyLabel " +
                                        "bodyLen=${playlistText.length} excerpt=$excerpt"
                                )
                                continue
                            }

                            val variants = hlsHelper.parseMasterPlaylistVariants(streamUrl, playlistText)
                            val audioTracks = hlsHelper.parseMasterPlaylistAudioTracks(streamUrl, playlistText)
                            val hasMasterSubtitles = playlistText.contains("#EXT-X-MEDIA:TYPE=SUBTITLES", ignoreCase = true)
                            val hasMasterRenditions = audioTracks.isNotEmpty() || hasMasterSubtitles
                            val bestVariant = variants.firstOrNull()
                            val chosenUrl = if (hasMasterRenditions) streamUrl else (bestVariant?.streamUrl ?: streamUrl)
                            val chosenQuality = if (hasMasterRenditions) {
                                "Auto"
                            } else {
                                bestVariant?.label?.takeIf { it.isNotBlank() } ?: "Auto"
                            }
                            val height = bestVariant?.height ?: parseQualityHeight(chosenQuality)

                            val audioVariants = hlsHelper.buildAudioVariants(
                                availableServerModes = availableModes,
                                audioTracks = audioTracks,
                                defaultAudioFromEmbed = null
                            )
                            val selectedVariant = hlsHelper.matchAudioVariant(
                                variants = audioVariants,
                                requestedVariantId = requestedAudioVariantId,
                                requestedMode = if (kind == "dub") "dub" else "sub"
                            )

                            candidates.add(
                                CandidateResolution(
                                    stream = PlaybackStream(
                                        url = chosenUrl,
                                        quality = chosenQuality,
                                        headers = headers,
                                        subtitles = resolvedSubtitles,
                                        availableAudioVariants = audioVariants,
                                        selectedAudioVariant = selectedVariant,
                                        hasSeparateAudioTracks = audioTracks.isNotEmpty()
                                    ),
                                    trackKind = kind,
                                    resolutionHeight = height
                                )
                            )
                        } else {
                            val qualityLabel = mediaStream.quality.ifBlank { "default" }
                            val height = parseQualityHeight(qualityLabel)
                            val audioVariants = buildBasicAudioVariants(availableModes)
                            val selectedVariant = hlsHelper.matchAudioVariant(
                                variants = audioVariants,
                                requestedVariantId = requestedAudioVariantId,
                                requestedMode = if (kind == "dub") "dub" else "sub"
                            )
                            candidates.add(
                                CandidateResolution(
                                    stream = PlaybackStream(
                                        url = streamUrl,
                                        quality = qualityLabel,
                                        headers = headers,
                                        subtitles = resolvedSubtitles,
                                        availableAudioVariants = audioVariants,
                                        selectedAudioVariant = selectedVariant,
                                        hasSeparateAudioTracks = false
                                    ),
                                    trackKind = kind,
                                    resolutionHeight = height
                                )
                            )
                        }
                    }
                }
                if (candidates.isNotEmpty()) break
            }

            if (candidates.isEmpty()) {
                val fatal = challengeEncountered ?: lastPlaylistFailure
                safeLog(
                    Log.WARN,
                    "[MiruroResolver] stage=RESULT status=FAILED ep=$epNo " +
                        "failureKind=${fatal?.kind ?: "NO_CANDIDATES"} httpCode=${fatal?.httpCode} " +
                        "reason=${MiruroDiagnosticsSanitizer.sanitizeText(fatal?.message ?: "no usable stream candidates")}"
                )
                if (fatal != null) {
                    lastStreamResolutionError = fatal
                    if (fatal.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                        throw fatal
                    }
                }
                return@withContext null
            }

            // Prefer highest resolution; tie-break by preferring streams that carry subtitles
            // (matching upstream ani-cli v5.2 select_quality behavior).
            val best = candidates.sortedWith(
                compareByDescending<CandidateResolution> { it.resolutionHeight }
                    .thenByDescending { it.stream.subtitles.isNotEmpty() }
            ).first()

            val subHosts = best.stream.subtitles
                .map { MiruroDiagnosticsSanitizer.sanitizeHost(it.url) }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(",")
            safeLog(
                Log.INFO,
                "[MiruroResolver] stage=RESULT seq=5 status=OK ep=$epNo ms=${elapsedMs()} " +
                    "kind=${best.trackKind} quality=${best.stream.quality} " +
                    "streamHost=${MiruroDiagnosticsSanitizer.sanitizeHost(best.stream.url)} " +
                    "audioVariants=${best.stream.availableAudioVariants.size} " +
                    "hasSeparateAudio=${best.stream.hasSeparateAudioTracks} " +
                    "subs=${best.stream.subtitles.size} subHosts=[$subHosts] " +
                    "proxy=${formatProxySummary(activeStreamClient.proxy)} " +
                    MiruroDiagnosticsSanitizer.headerPresenceSummary(best.stream.headers)
            )
            best.stream
        } catch (ce: CancellationException) {
            throw ce
        } catch (cf: CloudflareBlockedException) {
            val ex = MiruroSearchException(
                kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                message = cf.message ?: "Miruro requires browser verification before playing this episode.",
                httpCode = 403,
                cause = cf
            )
            lastStreamResolutionError = ex
            safeLog(Log.WARN, "[MiruroResolver] stage=EXCEPTION status=CF ep=$epNo ms=${elapsedMs()}", cf)
            throw ex
        } catch (me: MiruroSearchException) {
            lastStreamResolutionError = me
            if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                throw me
            }
            safeLog(
                Log.WARN,
                "[MiruroResolver] stage=EXCEPTION status=SEARCH_EX ep=$epNo ms=${elapsedMs()} " +
                    "kind=${me.kind} httpCode=${me.httpCode} " +
                    "msg=${MiruroDiagnosticsSanitizer.sanitizeText(me.message)}",
                me
            )
            null
        } catch (error: Exception) {
            lastStreamResolutionError = MiruroSearchException(
                kind = if (error is SocketTimeoutException) MiruroFailureKind.TIMEOUT else MiruroFailureKind.NETWORK_ERROR,
                message = "${error.javaClass.simpleName}: ${MiruroDiagnosticsSanitizer.sanitizeText(error.message.orEmpty(), 140)}",
                cause = error
            )
            safeLog(
                Log.ERROR,
                "[MiruroResolver] stage=EXCEPTION status=ERROR ep=$epNo ms=${elapsedMs()} " +
                    "errType=${error.javaClass.simpleName} " +
                    "err=${MiruroDiagnosticsSanitizer.sanitizeText(error.message.orEmpty())}",
                error
            )
            null
        }
    }

    internal fun parseSearchResponse(html: String): List<AnimeItem> {
        return parseSearchResponseDetailed(html, contentType = null).items
    }

    internal fun parseSearchResponseDetailed(
        body: String,
        contentType: String?
    ): ParsedSearchOutcome {
        val responseFormat = classifyResponseFormat(contentType, body)
        val arrayContent = extractArrayBlock(body, "items")
        if (arrayContent == null) {
            val hasUnclosedItemsMarker = ITEMS_ARRAY_KEY_PATTERN.matcher(body).find()
            if (hasUnclosedItemsMarker) {
                return ParsedSearchOutcome(
                    items = emptyList(),
                    hasItemsMarker = true,
                    hasZeroResultIndicator = false,
                    rawEntryCount = 0,
                    responseFormat = responseFormat,
                    isMalformedArray = true
                )
            }
            val hasEntityItems = extractArrayBlock(body, "entityItems") != null
            val hasExplicitZeroMessage = body.contains("no results found", ignoreCase = true) ||
                body.contains("no anime found", ignoreCase = true) ||
                body.contains("\"total\":0") ||
                body.contains("total:0")
            return ParsedSearchOutcome(
                items = emptyList(),
                hasItemsMarker = false,
                hasZeroResultIndicator = hasEntityItems || hasExplicitZeroMessage,
                rawEntryCount = 0,
                responseFormat = responseFormat
            )
        }

        val rawObjects = splitTopLevelObjects(arrayContent)
        val items = mutableListOf<AnimeItem>()
        val seenIds = HashSet<String>()

        for (rawObject in rawObjects) {
            val entry = rawObject.trim()
            if (entry.isBlank()) continue

            val showId = findTopLevelJsStringField(entry, "id")
                ?.let(::unescapeJsString)
                ?.trim()
                .orEmpty()
            if (showId.isBlank()) continue

            val externalBlock = extractTopLevelObjectBlock(entry, "external_ids")
            val anilistId = externalBlock?.let {
                findTopLevelArrayFirstScalar(it, "anilist") ?: findTopLevelJsScalarField(it, "anilist")
            }.orEmpty().trim()
            val malId = externalBlock?.let {
                findTopLevelArrayFirstScalar(it, "mal") ?: findTopLevelJsScalarField(it, "mal")
            }.orEmpty().trim()

            val titleBlock = extractTopLevelObjectBlock(entry, "title")
            val englishTitle = titleBlock?.let { findTopLevelJsStringField(it, "english") }.orEmpty()
            val romajiTitle = titleBlock?.let { findTopLevelJsStringField(it, "romaji") }.orEmpty()
            val nativeTitle = titleBlock?.let { findTopLevelJsStringField(it, "native") }.orEmpty()
            val plainTitle = if (titleBlock == null) {
                findTopLevelJsStringField(entry, "title").orEmpty()
            } else {
                ""
            }
            val displayTitle = englishTitle
                .ifBlank { romajiTitle }
                .ifBlank { nativeTitle }
                .ifBlank { plainTitle }
            if (displayTitle.isBlank()) continue

            val compositeId = buildCompositeId(anilistId, showId, malId)
            if (!seenIds.add(compositeId)) continue

            val rawCoverUrl = (
                findTopLevelJsStringField(entry, "cover")
                    ?: findTopLevelJsStringField(entry, "poster")
                    ?: findTopLevelJsStringField(entry, "poster_url")
                    ?: findTopLevelJsStringField(entry, "cover_url")
                    ?: findTopLevelJsStringField(entry, "thumbnail")
                    ?: findTopLevelJsStringField(entry, "image")
                    ?: findTopLevelJsStringField(entry, "img")
                    ?: extractTopLevelObjectBlock(entry, "coverImage")?.let {
                        findTopLevelJsStringField(it, "extraLarge")
                            ?: findTopLevelJsStringField(it, "large")
                            ?: findTopLevelJsStringField(it, "medium")
                    }
                    ?: extractTopLevelObjectBlock(entry, "image")?.let {
                        findTopLevelJsStringField(it, "extraLarge")
                            ?: findTopLevelJsStringField(it, "large")
                            ?: findTopLevelJsStringField(it, "medium")
                    }
                    ?: ""
                ).let(::unescapeJsString).trim()
            val coverUrl = MiruroPosterUrlResolver.resolvePosterUrl(rawCoverUrl, baseUrl)

            val rawDescription = (
                findTopLevelJsStringField(entry, "description")
                    ?: findTopLevelJsStringField(entry, "synopsis")
                    ?: findTopLevelJsStringField(entry, "overview")
                    ?: findTopLevelJsStringField(entry, "summary")
                )?.let(::unescapeJsString)
            val cleanDescription = AnimeDescriptionSanitizer.clean(rawDescription)

            val year = findTopLevelJsNumericField(entry, "seasonYear")
                ?: findTopLevelJsNumericField(entry, "year")
                ?: ""

            val episodesCount = findTopLevelJsNumericField(entry, "episodes")
                ?.toDoubleOrNull()
                ?.toInt()
                ?: 0
            val averageScoreRaw = findTopLevelJsNumericField(entry, "averageScore")?.toDoubleOrNull()
            val scoreRaw = findTopLevelJsNumericField(entry, "score")?.toDoubleOrNull()
            val ratingInfo = when {
                averageScoreRaw != null && averageScoreRaw > 0.0 -> AnimeRating.fromScore(
                    rawValue = averageScoreRaw,
                    scale = 100,
                    source = "Miruro",
                    voteCount = null,
                    isExternal = false
                )
                scoreRaw != null && scoreRaw > 0.0 -> AnimeRating.fromScore(
                    rawValue = scoreRaw,
                    scale = if (scoreRaw > 10.0) 100 else 10,
                    source = "Miruro",
                    voteCount = null,
                    isExternal = false
                )
                else -> null
            }

            val cleanDisplayTitle = unescapeJsString(displayTitle).trim()
            val cleanEnglishTitle = unescapeJsString(englishTitle).trim()
            val cleanRomajiTitle = unescapeJsString(romajiTitle).trim()
            val cleanNativeTitle = unescapeJsString(nativeTitle).trim()
            if (cleanDisplayTitle.isBlank()) continue

            val aliases = buildList {
                if (cleanEnglishTitle.isNotBlank()) add(cleanEnglishTitle)
                if (cleanRomajiTitle.isNotBlank() && !cleanRomajiTitle.equals(cleanEnglishTitle, ignoreCase = true)) {
                    add(cleanRomajiTitle)
                }
                if (cleanNativeTitle.isNotBlank()) add(cleanNativeTitle)
            }

            items.add(
                AnimeItem(
                    id = compositeId,
                    title = cleanDisplayTitle,
                    nativeTitle = cleanNativeTitle,
                    englishTitle = cleanEnglishTitle,
                    aliases = aliases,
                    coverUrl = coverUrl,
                    rating = ratingInfo?.normalizedOutOfTen ?: 0.0,
                    episodesCount = episodesCount,
                    source = AnimeSource.MIRURO,
                    year = year,
                    description = cleanDescription,
                    numericId = malId.ifBlank { anilistId },
                    ratingInfo = ratingInfo
                )
            )
        }

        val withPoster = items.count { it.coverUrl.isNotBlank() }
        val sampleHost = items.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl
            ?.let { runCatching { URI(it).host }.getOrNull() }
        runCatching {
            Log.d(TAG, "[Miruro] posters=$withPoster/${items.size} samplePosterHost=${sampleHost ?: "none"}")
        }

        return ParsedSearchOutcome(
            items = items,
            hasItemsMarker = true,
            hasZeroResultIndicator = rawObjects.isEmpty() && arrayContent.trim().isEmpty(),
            rawEntryCount = rawObjects.size,
            responseFormat = responseFormat
        )
    }

    internal fun parseEpisodesResponse(html: String, animeId: String): List<EpisodeItem> {
        val showId = extractShowId(animeId)
        val pattern = Pattern.compile("""(?:[,{;"]number"?[:=]\s*|\.number=)(\d+(?:\.\d+)?)""")
        val matcher = pattern.matcher(html)
        val uniqueNumbers = LinkedHashSet<String>()
        while (matcher.find()) {
            val num = matcher.group(1)?.trim().orEmpty()
            if (num.isNotBlank()) {
                uniqueNumbers.add(num)
            }
        }
        val sortedNumbers = uniqueNumbers.sortedBy { it.toDoubleOrNull() ?: Double.MAX_VALUE }
        return sortedNumbers.map { num ->
            EpisodeItem(
                id = encodeEpisodeId(showId, num),
                number = num,
                title = "Episode $num",
                source = AnimeSource.MIRURO,
                animeId = animeId
            )
        }
    }

    internal data class ParsedMiruroStream(
        val url: String,
        val format: String,
        val quality: String
    )

    internal data class ParsedMiruroServer(
        val name: String,
        val referer: String,
        val origin: String,
        val streams: List<ParsedMiruroStream>,
        val subtitles: List<com.example.data.models.SubtitleTrack>
    )

    internal data class ParsedMiruroTrack(
        val trackKind: String,
        val servers: List<ParsedMiruroServer>
    )

    internal fun parseMediaTracks(
        html: String,
        pageBaseUrl: String = baseUrl
    ): List<ParsedMiruroTrack> {
        val tracksMarker = if (html.contains("tracks:[")) "tracks:[" else if (html.contains("\"tracks\":[")) "\"tracks\":[" else return emptyList()
        val hoistedPrefix = html.substringBefore(tracksMarker)
        val tracksRegion = extractArrayBlock(html, "tracks")
            ?: html.substringAfter(tracksMarker).let { after ->
                val configIdx = listOf(after.indexOf("],config:"), after.indexOf("],\"config\":"))
                    .filter { it >= 0 }
                    .minOrNull()
                if (configIdx != null) after.substring(0, configIdx) else after
            }

        val trackSplit = Regex("""(?=\{\s*"?track"?\s*:\s*")""")
        val rawTracks = tracksRegion.split(trackSplit).filter { it.contains("track") }
        val result = mutableListOf<ParsedMiruroTrack>()

        for (rawTrack in rawTracks) {
            val trackKind = findJsField(rawTrack, "track")?.lowercase().orEmpty()
            if (trackKind.isBlank()) continue

            val provSplit = Regex("""(?=\{\s*"?provider"?\s*:\s*")""")
            val rawProviders = rawTrack.split(provSplit).filter { it.contains("provider") }
            val servers = mutableListOf<ParsedMiruroServer>()

            for (rawProv in rawProviders) {
                val provSubtitles = extractSubtitles(rawProv, hoistedPrefix, pageBaseUrl)

                val srvSplit = Regex("""(?=\{\s*"?server"?\s*:\s*")""")
                val rawServers = rawProv.split(srvSplit).filter { it.contains("server") }
                for (rawSrv in rawServers) {
                    val srvName = findJsField(rawSrv, "server").orEmpty()
                    if (srvName.isBlank()) continue
                    val referer = unescapeJsString(findJsField(rawSrv, "Referer").orEmpty())
                    val origin = unescapeJsString(
                        findJsField(rawSrv, "Origin").orEmpty()
                            .ifBlank { MiruroUrlResolver.extractOrigin(referer) }
                    )

                    val streamsBody = extractArrayBlock(rawSrv, "streams") ?: continue
                    val streamEntries = splitTopLevelObjects(streamsBody)
                        .ifEmpty { streamsBody.split(Regex("""\}\s*,\s*\{""")) }
                    val parsedStreams = mutableListOf<ParsedMiruroStream>()
                    for (rawStream in streamEntries) {
                        val rawUrl = findJsField(rawStream, "url").orEmpty()
                        if (rawUrl.isBlank()) continue
                        val unescapedUrl = unescapeJsString(rawUrl)
                        val resolvedUrl = MiruroUrlResolver.resolveMediaUrl(
                            rawUrl = unescapedUrl,
                            baseUrl = pageBaseUrl,
                            fallbackReferer = referer
                        ) ?: unescapedUrl
                        val sFormat = findJsField(rawStream, "format").orEmpty()
                        val sQuality = findJsField(rawStream, "quality").orEmpty()
                        parsedStreams.add(
                            ParsedMiruroStream(
                                url = resolvedUrl,
                                format = sFormat,
                                quality = sQuality
                            )
                        )
                    }
                    if (parsedStreams.isNotEmpty()) {
                        servers.add(
                            ParsedMiruroServer(
                                name = srvName,
                                referer = referer,
                                origin = origin,
                                streams = parsedStreams,
                                subtitles = provSubtitles.map { sub ->
                                    val subFallbackReferer = referer.takeIf { MiruroHostPolicy.isMiruroUrl(it) }.orEmpty()
                                    val resolvedSub = MiruroUrlResolver.resolveMediaUrl(
                                        rawUrl = sub.url,
                                        baseUrl = pageBaseUrl,
                                        fallbackReferer = subFallbackReferer
                                    ) ?: sub.url
                                    sub.copy(url = resolvedSub)
                                }
                            )
                        )
                    }
                }
            }

            if (servers.isNotEmpty()) {
                result.add(ParsedMiruroTrack(trackKind = trackKind, servers = servers))
            }
        }

        return result
    }

    private fun extractSubtitles(
        providerChunk: String,
        hoistedPrefix: String,
        pageBaseUrl: String = baseUrl
    ): List<com.example.data.models.SubtitleTrack> {
        val tracks = mutableListOf<com.example.data.models.SubtitleTrack>()
        val seenUrls = HashSet<String>()

        fun collectFromBlock(block: String) {
            val entries = splitTopLevelObjects(block)
                .ifEmpty { block.split(Regex("""\}\s*,\s*\{""")) }
            for (raw in entries) {
                val fileUrl = findJsField(raw, "file")
                    ?: findJsField(raw, "url")
                    ?: findJsField(raw, "src")
                    ?: continue
                val unescaped = unescapeJsString(fileUrl)
                val cleanUrl = MiruroUrlResolver.resolveMediaUrl(
                    rawUrl = unescaped,
                    baseUrl = pageBaseUrl
                ) ?: unescaped
                if (cleanUrl.isBlank() || !seenUrls.add(cleanUrl)) continue
                val lang = (findJsField(raw, "language") ?: findJsField(raw, "lang"))
                    .orEmpty()
                    .ifBlank { "und" }
                val label = (findJsField(raw, "label") ?: findJsField(raw, "name"))
                    .orEmpty()
                    .ifBlank { lang }
                val isDefault = raw.contains(Regex("""(?:default|"default"|'default')\s*:\s*true"""))
                tracks.add(
                    com.example.data.models.SubtitleTrack(
                        language = lang,
                        label = label,
                        url = cleanUrl,
                        isDefault = isDefault
                    )
                )
            }
        }

        val inlineSubBody = extractArrayBlock(providerChunk, "subtitles")
        if (inlineSubBody != null) {
            collectFromBlock(inlineSubBody)
        }

        if (tracks.isEmpty()) {
            val refMatcher = Pattern.compile("""(?:subtitles|"subtitles")\s*:\s*([a-zA-Z_$][\w$]*)[,}]""")
                .matcher(providerChunk)
            if (refMatcher.find()) {
                val varName = refMatcher.group(1).orEmpty()
                if (varName.isNotBlank() && varName != "null" && varName != "undefined") {
                    val hoistedPattern = Pattern.compile(
                        Pattern.quote(varName) + """\[\d+\]\s*=\s*\{"""
                    )
                    val hMatcher = hoistedPattern.matcher(hoistedPrefix)
                    val hoistedBlock = StringBuilder()
                    while (hMatcher.find()) {
                        val objStart = hMatcher.end()
                        val objEnd = findMatchingDelimiter(hoistedPrefix, objStart, '{', '}')
                        if (objEnd == -1) continue
                        if (hoistedBlock.isNotEmpty()) hoistedBlock.append("},{")
                        hoistedBlock.append(hoistedPrefix.substring(objStart, objEnd))
                    }
                    if (hoistedBlock.isNotEmpty()) {
                        collectFromBlock(hoistedBlock.toString())
                    }
                }
            }
        }

        // Sort English default tracks first, matching upstream preference
        return tracks.sortedWith(
            compareByDescending<com.example.data.models.SubtitleTrack> {
                it.isDefault && (it.language.startsWith("en", true) || it.label.contains("english", true))
            }.thenByDescending {
                it.language.startsWith("en", true) || it.label.contains("english", true)
            }.thenByDescending { it.isDefault }
        )
    }

    private fun buildBasicAudioVariants(availableModes: Set<String>): List<AudioVariantOption> {
        val list = mutableListOf(AudioVariantOption.SUB_ORIGINAL)
        if ("dub" in availableModes) {
            list.add(AudioVariantOption.ENGLISH_DUB)
        }
        return list
    }

    private suspend fun fetchSearchPage(
        transport: MiruroHttpTransport,
        url: String
    ): MiruroHttpResponse {
        val headers = if (transport.usesCustomUserAgent) {
            mapOf("User-Agent" to USER_AGENT)
        } else {
            emptyMap()
        }
        val response = transport.get(
            url = url,
            headers = headers,
            timeoutMs = MiruroHttpTransport.DEFAULT_TIMEOUT_MS
        )
        if (transport.isChallengeResponse(response.httpCode, response.headers, response.body)) {
            lastCloudflareBlocked = true
            transport.onChallengeDetected()
            throw MiruroSearchException(
                kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                message = "Miruro requires browser verification (Cloudflare challenge, HTTP ${response.httpCode}).",
                httpCode = response.httpCode,
                finalUrl = response.finalUrl,
                contentType = response.contentType
            )
        }
        if (!response.isSuccessful) {
            lastCloudflareBlocked = false
            throw MiruroSearchException(
                kind = MiruroFailureKind.HTTP_ERROR,
                message = "Miruro returned HTTP ${response.httpCode}.",
                httpCode = response.httpCode,
                finalUrl = response.finalUrl,
                contentType = response.contentType
            )
        }
        lastCloudflareBlocked = false
        transport.onVerifiedResponseReceived()
        return response
    }

    private suspend fun fetchPage(url: String): String {
        val transport = activeTransport
        val headers = if (transport.usesCustomUserAgent) {
            mapOf("User-Agent" to USER_AGENT)
        } else {
            emptyMap()
        }
        val response = transport.get(
            url = url,
            headers = headers,
            timeoutMs = MiruroHttpTransport.DEFAULT_TIMEOUT_MS
        )
        if (transport.isChallengeResponse(response.httpCode, response.headers, response.body)) {
            lastCloudflareBlocked = true
            transport.onChallengeDetected()
            throw CloudflareBlockedException("Cloudflare challenge received from $url (HTTP ${response.httpCode})")
        }
        if (!response.isSuccessful) {
            lastCloudflareBlocked = false
            throw IOException("Miruro HTTP ${response.httpCode} for $url")
        }
        lastCloudflareBlocked = false
        transport.onVerifiedResponseReceived()
        return response.body
    }

    private fun classifyResponseFormat(contentType: String?, body: String): String {
        val ct = contentType.orEmpty().lowercase()
        val trimmed = body.trimStart()
        return when {
            ct.contains("application/json") || trimmed.startsWith("{") || trimmed.startsWith("[") -> "json"
            ct.contains("text/html") || trimmed.startsWith("<!doctype", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true) -> "html"
            trimmed.isEmpty() -> "empty"
            else -> "other"
        }
    }

    private fun sanitizeExcerpt(raw: String, maxLen: Int = 180): String {
        if (raw.isBlank()) return ""
        val cleaned = raw
            .replace(Regex("""nonce="[^"]*""""), "nonce=\"[redacted]\"")
            .replace(Regex("""(?i)cf_clearance=[^;\s"']+"""), "cf_clearance=[redacted]")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return if (cleaned.length <= maxLen) cleaned else cleaned.substring(0, maxLen) + "..."
    }

    private fun logSearchDiagnostics(diag: MiruroSearchDiagnostics, error: Throwable?) {
        val msg = "[Miruro] route=${diag.transportName} provider=Miruro url=${diag.requestUrl} final=${diag.finalUrl} " +
            "status=${diag.httpCode} ct=${diag.contentType} ms=${diag.durationMs} fmt=${diag.responseFormat} " +
            "cf=${diag.isCloudflareChallenge} itemsMarker=${diag.hasItemsMarker} " +
            "raw=${diag.rawEntryCount} resultCount=${diag.convertedCount} " +
            "failure=${diag.failureKind} excerpt=${diag.sanitizedExcerpt}"
        try {
            when {
                diag.isCloudflareChallenge || diag.failureKind == MiruroFailureKind.HTTP_ERROR ||
                    diag.failureKind == MiruroFailureKind.UNEXPECTED_FORMAT ||
                    diag.failureKind == MiruroFailureKind.PARSE_ERROR ||
                    diag.failureKind == MiruroFailureKind.TIMEOUT -> Log.w(TAG, msg)
                error != null -> Log.e(TAG, msg, error)
                else -> Log.i(TAG, msg)
            }
        } catch (_: RuntimeException) {
            // Safe in plain JVM unit tests without android.util.Log stubs.
        }
    }

    internal fun formatProxySummary(proxy: Proxy?): String {
        if (proxy == null || proxy.type() == Proxy.Type.DIRECT) return "DIRECT"
        val addr = proxy.address() as? InetSocketAddress
        return if (addr != null) "${proxy.type()}:${addr.port}" else proxy.type().name
    }

    private fun fetchRawWithHeaders(
        streamClient: OkHttpClient,
        url: String,
        headers: Map<String, String>
    ): String {
        val sanitizedHeaders = MiruroHeaderPolicy.sanitizeHeadersForDestination(url, headers)
        val sanitizedTarget = MiruroDiagnosticsSanitizer.sanitizeUrl(url)
        val targetHost = MiruroDiagnosticsSanitizer.sanitizeHost(url)
        val proxySummary = formatProxySummary(streamClient.proxy)
        val dnsEvents = mutableListOf<String>()
        val connectEvents = mutableListOf<String>()
        var tlsSummary = "none"

        val instrumentedClient = streamClient.newBuilder()
            .eventListener(object : EventListener() {
                override fun dnsStart(call: Call, domainName: String) {
                    dnsEvents.add("start:$domainName")
                }

                override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
                    dnsEvents.add("ok:$domainName(${inetAddressList.size})")
                }

                override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                    connectEvents.add("${proxy.type()}:${inetSocketAddress.port}")
                }

                override fun secureConnectEnd(call: Call, handshake: okhttp3.Handshake?) {
                    tlsSummary = handshake?.tlsVersion?.javaName ?: "ok"
                }

                override fun connectFailed(
                    call: Call,
                    inetSocketAddress: InetSocketAddress,
                    proxy: Proxy,
                    protocol: okhttp3.Protocol?,
                    ioe: IOException
                ) {
                    connectEvents.add("fail:${proxy.type()}:${ioe.javaClass.simpleName}")
                }
            })
            .build()

        val builder = Request.Builder().url(url)
        sanitizedHeaders.forEach { (k, v) -> builder.header(k, v) }
        if (MiruroHeaderPolicy.findHeaderIgnoreCase(sanitizedHeaders, "User-Agent").isNullOrBlank()) {
            val fallbackUa = runCatching { userAgentProvider() }.getOrNull()?.takeIf { it.isNotBlank() } ?: USER_AGENT
            builder.header("User-Agent", fallbackUa)
        }
        try {
            instrumentedClient.newCall(builder.build()).execute().use { response ->
                val redirects = mutableListOf<String>()
                var prior = response.priorResponse
                while (prior != null) {
                    val loc = prior.header("Location")?.let { MiruroDiagnosticsSanitizer.sanitizeUrl(it) }
                    redirects.add("${prior.code}->${loc ?: "n/a"}")
                    prior = prior.priorResponse
                }
                val respHeaders = LinkedHashMap<String, String>()
                response.headers.forEach { pair -> respHeaders[pair.first] = pair.second }
                val body = response.body?.string().orEmpty()
                val contentType = response.header("Content-Type").orEmpty()
                val isChallenge = MiruroChallengeDetector.isChallengeResponse(response.code, respHeaders, body)
                val finalSanitized = MiruroDiagnosticsSanitizer.sanitizeUrl(response.request.url.toString())
                val excerptSuffix = if (!response.isSuccessful || isChallenge || !body.contains("#EXTM3U")) {
                    " excerpt=${sanitizeExcerpt(body, maxLen = 160)}"
                } else {
                    ""
                }
                safeLog(
                    if (response.isSuccessful && !isChallenge) Log.INFO else Log.WARN,
                    "[MiruroResolver] stage=PLAYLIST_HTTP method=GET host=$targetHost url=$sanitizedTarget " +
                        "final=$finalSanitized status=${response.code} ct=$contentType cf=$isChallenge " +
                        "proxy=$proxySummary dns=[${dnsEvents.joinToString(",")}] " +
                        "connect=[${connectEvents.joinToString(",")}] tls=$tlsSummary " +
                        "redirects=[${redirects.reversed().joinToString(",")}] " +
                        "bodyLen=${body.length} hasM3u=${body.contains("#EXTM3U")} " +
                        MiruroDiagnosticsSanitizer.headerPresenceSummary(sanitizedHeaders) +
                        excerptSuffix
                )
                if (isChallenge) {
                    throw CloudflareBlockedException("Miruro resource requires browser verification (HTTP ${response.code}).")
                }
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} fetching $sanitizedTarget")
                }
                return body
            }
        } catch (ce: CloudflareBlockedException) {
            throw ce
        } catch (e: Exception) {
            safeLog(
                Log.WARN,
                "[MiruroResolver] stage=PLAYLIST_ERROR method=GET host=$targetHost url=$sanitizedTarget " +
                    "proxy=$proxySummary dns=[${dnsEvents.joinToString(",")}] " +
                    "connect=[${connectEvents.joinToString(",")}] tls=$tlsSummary " +
                    "errType=${e.javaClass.simpleName} " +
                    "err=${MiruroDiagnosticsSanitizer.sanitizeText(e.message.orEmpty())}",
                e
            )
            throw e
        }
    }

    private fun safeLog(priority: Int, message: String, error: Throwable? = null) {
        try {
            when (priority) {
                Log.ERROR -> if (error != null) Log.e(TAG, message, error) else Log.e(TAG, message)
                Log.WARN -> if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
                else -> Log.i(TAG, message)
            }
        } catch (_: RuntimeException) {
            // Safe in plain JVM unit tests without android.util.Log stubs.
        }
    }

    private fun extractArrayBlock(text: String, key: String): String? {
        val pattern = if (key == "items") {
            ITEMS_ARRAY_KEY_PATTERN
        } else {
            Pattern.compile("""(?:^|[,{;>(\s])(?:"${Pattern.quote(key)}"|'${Pattern.quote(key)}'|${Pattern.quote(key)})\s*:\s*\[""")
        }
        val matcher = pattern.matcher(text)
        while (matcher.find()) {
            val start = matcher.end()
            val end = findMatchingDelimiter(text, start, '[', ']')
            if (end != -1) {
                return text.substring(start, end)
            }
        }
        return null
    }

    private fun splitTopLevelObjects(arrayContent: String): List<String> {
        val objects = mutableListOf<String>()
        var i = 0
        val n = arrayContent.length
        while (i < n) {
            val ch = arrayContent[i]
            if (ch == '"' || ch == '\'') {
                i = skipQuotedString(arrayContent, i, ch)
                continue
            }
            if (ch == '{') {
                val closeIdx = findMatchingDelimiter(arrayContent, i + 1, '{', '}')
                if (closeIdx == -1) break
                objects.add(arrayContent.substring(i + 1, closeIdx))
                i = closeIdx + 1
                continue
            }
            i++
        }
        return objects
    }

    private fun extractTopLevelObjectBlock(objBody: String, key: String): String? {
        val valueStart = findTopLevelPropertyValueStart(objBody, key) ?: return null
        if (valueStart >= objBody.length || objBody[valueStart] != '{') return null
        val closeIdx = findMatchingDelimiter(objBody, valueStart + 1, '{', '}')
        return if (closeIdx != -1) objBody.substring(valueStart + 1, closeIdx) else null
    }

    private fun findTopLevelJsStringField(objBody: String, key: String): String? {
        val valueStart = findTopLevelPropertyValueStart(objBody, key) ?: return null
        if (valueStart >= objBody.length) return null
        val quote = objBody[valueStart]
        if (quote != '"' && quote != '\'') return null
        val endAfterQuote = skipQuotedString(objBody, valueStart, quote)
        return if (endAfterQuote > valueStart + 1 && objBody[endAfterQuote - 1] == quote) {
            objBody.substring(valueStart + 1, endAfterQuote - 1)
        } else {
            null
        }
    }

    private fun findTopLevelJsNumericField(objBody: String, key: String): String? {
        val valueStart = findTopLevelPropertyValueStart(objBody, key) ?: return null
        var i = valueStart
        if (i < objBody.length && objBody[i] == '-') i++
        val digitsStart = i
        while (i < objBody.length && objBody[i].isDigit()) i++
        if (i == digitsStart) return null
        if (i < objBody.length && objBody[i] == '.') {
            val dotPos = i
            i++
            val fracStart = i
            while (i < objBody.length && objBody[i].isDigit()) i++
            if (i == fracStart) i = dotPos
        }
        return objBody.substring(valueStart, i)
    }

    private fun findTopLevelJsScalarField(objBody: String, key: String): String? {
        return findTopLevelJsStringField(objBody, key) ?: findTopLevelJsNumericField(objBody, key)
    }

    private fun findTopLevelArrayFirstScalar(objBody: String, key: String): String? {
        val valueStart = findTopLevelPropertyValueStart(objBody, key) ?: return null
        if (valueStart >= objBody.length || objBody[valueStart] != '[') return null
        val closeIdx = findMatchingDelimiter(objBody, valueStart + 1, '[', ']')
        if (closeIdx == -1) return null
        val inner = objBody.substring(valueStart + 1, closeIdx).trimStart()
        if (inner.isEmpty()) return null
        val first = inner[0]
        return when {
            first == '"' || first == '\'' -> {
                val endAfterQuote = skipQuotedString(inner, 0, first)
                if (endAfterQuote > 1 && inner[endAfterQuote - 1] == first) {
                    inner.substring(1, endAfterQuote - 1)
                } else {
                    null
                }
            }
            first.isDigit() -> {
                var i = 0
                while (i < inner.length && inner[i].isDigit()) i++
                inner.substring(0, i)
            }
            else -> null
        }
    }

    private fun findTopLevelPropertyValueStart(objBody: String, targetKey: String): Int? {
        var i = 0
        val n = objBody.length
        while (i < n) {
            while (i < n && (objBody[i].isWhitespace() || objBody[i] == ',')) i++
            if (i >= n) break

            val key: String
            val ch = objBody[i]
            if (ch == '"' || ch == '\'') {
                val endAfterQuote = skipQuotedString(objBody, i, ch)
                if (endAfterQuote <= i + 1 || objBody[endAfterQuote - 1] != ch) return null
                key = objBody.substring(i + 1, endAfterQuote - 1)
                i = endAfterQuote
            } else if (isJsIdentStart(ch)) {
                val start = i
                i++
                while (i < n && isJsIdentPart(objBody[i])) i++
                key = objBody.substring(start, i)
            } else {
                i = skipSingleValue(objBody, i)
                continue
            }

            while (i < n && objBody[i].isWhitespace()) i++
            if (i >= n || objBody[i] != ':') {
                i = skipSingleValue(objBody, i)
                continue
            }
            i++
            while (i < n && objBody[i].isWhitespace()) i++
            if (key == targetKey) return i
            i = skipSingleValue(objBody, i)
        }
        return null
    }

    private fun skipSingleValue(text: String, start: Int): Int {
        if (start >= text.length) return text.length
        val ch = text[start]
        return when {
            ch == '"' || ch == '\'' -> skipQuotedString(text, start, ch)
            ch == '{' -> {
                val end = findMatchingDelimiter(text, start + 1, '{', '}')
                if (end == -1) text.length else end + 1
            }
            ch == '[' -> {
                val end = findMatchingDelimiter(text, start + 1, '[', ']')
                if (end == -1) text.length else end + 1
            }
            else -> {
                var i = start
                while (i < text.length && text[i] != ',' && text[i] != '}' && text[i] != ']') {
                    if (text[i] == '"' || text[i] == '\'') {
                        i = skipQuotedString(text, i, text[i])
                    } else if (text[i] == '{') {
                        val end = findMatchingDelimiter(text, i + 1, '{', '}')
                        i = if (end == -1) text.length else end + 1
                    } else if (text[i] == '[') {
                        val end = findMatchingDelimiter(text, i + 1, '[', ']')
                        i = if (end == -1) text.length else end + 1
                    } else {
                        i++
                    }
                }
                i
            }
        }
    }

    private fun skipQuotedString(text: String, openQuoteIdx: Int, quote: Char): Int {
        var i = openQuoteIdx + 1
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == quote) return i + 1
            i++
        }
        return n
    }

    private fun findMatchingDelimiter(text: String, startAfterOpen: Int, open: Char, close: Char): Int {
        var depth = 1
        var i = startAfterOpen
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (c == '"' || c == '\'') {
                i = skipQuotedString(text, i, c)
                continue
            }
            when (c) {
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    private fun isJsIdentStart(ch: Char): Boolean = ch.isLetter() || ch == '_' || ch == '$'
    private fun isJsIdentPart(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_' || ch == '$'

    private fun findJsField(text: String, key: String): String? {
        val pattern = Pattern.compile(
            """(?:^|[,{;\s])["']?${Pattern.quote(key)}["']?\s*:\s*(?:"((?:\\.|[^"\\])*)"|'((?:\\.|[^'\\])*)')"""
        )
        val matcher = pattern.matcher(text)
        return if (matcher.find()) matcher.group(1) ?: matcher.group(2) else null
    }

    private fun extractOriginFromUrl(url: String): String {
        val matcher = Pattern.compile("""^(https?://[^/]+)""").matcher(url)
        return if (matcher.find()) matcher.group(1).orEmpty() else ""
    }

    private fun parseQualityHeight(label: String): Int {
        return Regex("""(\d{3,4})p?""").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    private fun unescapeJsString(input: String): String {
        if (!input.contains('\\') && !input.contains('&')) return input
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '\\' && i + 1 < input.length) {
                val next = input[i + 1]
                when (next) {
                    '/' -> { sb.append('/'); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '\'' -> { sb.append('\''); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 < input.length) {
                            val hex = input.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                sb.append(c)
                                i++
                            }
                        } else {
                            sb.append(c)
                            i++
                        }
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    suspend fun getHomeFeed(): com.example.data.models.MiruroHomeFeedPayload = withContext(Dispatchers.IO) {
        val transport = activeTransport
        val headers = if (transport.usesCustomUserAgent) {
            mapOf("User-Agent" to USER_AGENT, "Accept" to "text/html,application/json")
        } else {
            mapOf("Accept" to "text/html,application/json")
        }
        val response = transport.get(
            url = baseUrl,
            headers = headers,
            timeoutMs = MiruroHttpTransport.DEFAULT_TIMEOUT_MS
        )
        if (response.httpCode == 403 ||
            MiruroChallengeDetector.isChallengeResponse(response.httpCode, response.headers, response.body)
        ) {
            lastCloudflareBlocked = true
            transport.onChallengeDetected()
            throw MiruroSearchException(
                kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                message = "Miruro requires browser verification to load home categories.",
                httpCode = response.httpCode
            )
        }
        if (response.httpCode !in 200..299) {
            throw MiruroSearchException(
                kind = MiruroFailureKind.HTTP_ERROR,
                message = "Miruro returned HTTP ${response.httpCode}.",
                httpCode = response.httpCode
            )
        }
        lastCloudflareBlocked = false
        transport.onVerifiedResponseReceived()
        parseHomeFeedResponse(response.body, response.finalUrl.ifBlank { baseUrl }, sortCanonically = true)
    }

    suspend fun getHomeCategories(): List<com.example.data.models.HomeCategory> {
        return getHomeFeed().categories
    }

    /**
     * Fetches a single discovered Miruro category/ranking/browse page through the active
     * transport (verified GeckoSession on Android) with pagination metadata.
     * Throws [MiruroSearchException] on Cloudflare 403 so callers can stop probing cleanly.
     */
    suspend fun fetchCategoryPage(
        url: String,
        categoryId: String,
        categoryTitle: String,
        page: Int = 1
    ): com.example.data.models.HomeCategory? = withContext(Dispatchers.IO) {
        val targetUrl = buildPaginatedUrl(url, page)
        if (!isSafeSameOriginCategoryUrl(targetUrl)) return@withContext null

        val transport = activeTransport
        val headers = if (transport.usesCustomUserAgent) {
            mapOf("User-Agent" to USER_AGENT, "Accept" to "text/html,application/json")
        } else {
            mapOf("Accept" to "text/html,application/json")
        }
        val response = transport.get(
            url = targetUrl,
            headers = headers,
            timeoutMs = MiruroHttpTransport.DEFAULT_TIMEOUT_MS
        )
        if (response.httpCode == 403 ||
            MiruroChallengeDetector.isChallengeResponse(response.httpCode, response.headers, response.body)
        ) {
            lastCloudflareBlocked = true
            transport.onChallengeDetected()
            throw MiruroSearchException(
                kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                message = "Miruro requires browser verification to load $categoryTitle.",
                httpCode = response.httpCode,
                finalUrl = response.finalUrl
            )
        }
        if (response.httpCode !in 200..299) {
            return@withContext null
        }
        lastCloudflareBlocked = false
        transport.onVerifiedResponseReceived()
        parseCategoryListingResponse(
            body = response.body,
            sourceUrl = response.finalUrl.ifBlank { targetUrl },
            categoryId = categoryId,
            categoryTitle = categoryTitle,
            baseCategoryUrl = url,
            requestedPage = page
        )
    }

    suspend fun getSupplementalHomeCategories(
        discoveredLinks: List<com.example.data.models.MiruroCategoryLink>,
        existingIds: Set<String>,
        existingTitles: Set<String>,
        maxCategories: Int = MAX_SUPPLEMENTAL_CATEGORIES
    ): List<com.example.data.models.HomeCategory> = withContext(Dispatchers.IO) {
        val normalizedTitles = existingTitles.map { normalizeCategoryTitleKey(it) }.toSet()
        val candidates = discoveredLinks
            .distinctBy { it.url.trim().lowercase() }
            .filter { link ->
                link.id !in existingIds &&
                    normalizeCategoryTitleKey(link.title) !in normalizedTitles &&
                    isSafeSameOriginCategoryUrl(link.url)
            }
            .take(maxCategories.coerceAtLeast(0))

        val loaded = mutableListOf<com.example.data.models.HomeCategory>()
        for (link in candidates) {
            val category = try {
                fetchCategoryPage(
                    url = link.url,
                    categoryId = link.id,
                    categoryTitle = link.title,
                    page = 1
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (me: MiruroSearchException) {
                if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) throw me
                null
            } catch (_: Throwable) {
                null
            }
            if (category != null && category.items.isNotEmpty()) {
                loaded.add(category)
            }
        }
        com.example.data.models.MiruroHomeCategoryOrdering.sortAndDeduplicate(loaded)
    }

    internal fun buildPaginatedUrl(rawUrl: String, page: Int): String {
        val trimmed = rawUrl.trim()
        if (page <= 1) return trimmed
        return runCatching {
            trimmed.toHttpUrl().newBuilder()
                .setQueryParameter("page", page.toString())
                .build()
                .toString()
        }.getOrDefault(trimmed)
    }

    private fun isSafeSameOriginCategoryUrl(rawUrl: String): Boolean {
        val baseHost = runCatching { URI(baseUrl).host?.lowercase() }.getOrNull() ?: return false
        val parsed = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        if (!parsed.scheme.equals("https", ignoreCase = true) &&
            !parsed.scheme.equals("http", ignoreCase = true)
        ) return false
        val host = parsed.host?.lowercase().orEmpty()
        if (host != baseHost && !host.endsWith(".$baseHost")) return false
        // Reject arbitrary non-category paths only when targeting production miruro.cx
        return if (baseHost == MiruroGeckoManager.MIRURO_BASE_DOMAIN || baseHost.endsWith(".${MiruroGeckoManager.MIRURO_BASE_DOMAIN}")) {
            MiruroGeckoManager.isAllowedMiruroBridgeUrl(rawUrl)
        } else {
            true
        }
    }

    internal fun parseHomeSectionsResponse(
        body: String,
        sourceUrl: String
    ): List<com.example.data.models.HomeCategory> {
        return parseHomeFeedResponse(body, sourceUrl).categories
    }

    internal fun parseHomeFeedResponse(
        body: String,
        sourceUrl: String,
        sortCanonically: Boolean = false
    ): com.example.data.models.MiruroHomeFeedPayload {
        val trimmed = body.trim()
        if (trimmed.isBlank()) {
            return com.example.data.models.MiruroHomeFeedPayload(emptyList(), emptyList())
        }

        val domCategories = mutableListOf<com.example.data.models.HomeCategory>()
        val discoveredLinks = mutableListOf<com.example.data.models.MiruroCategoryLink>()
        var htmlToInspect = trimmed

        if (trimmed.startsWith("{")) {
            val parsed = runCatching { org.json.JSONObject(trimmed) }.getOrNull()
            if (parsed != null) {
                val embeddedHtml = parsed.optString("html", "")
                htmlToInspect = embeddedHtml.ifBlank { "" }

                val arr = parsed.optJSONArray("homeSections")
                if (arr != null) {
                    val seenIds = HashSet<String>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val title = obj.optString("title", "").trim()
                        val viewAllUrl = obj.optString("viewAllUrl", "").trim().takeIf { it.isNotBlank() }
                        val items = parseJsonItemsArray(obj.optJSONArray("items"), sourceUrl)
                        val catKey = com.example.data.models.MiruroHomeCategoryOrdering.categoryIdForTitle(title)
                        if (title.isNotBlank() && items.isNotEmpty() && seenIds.add(catKey)) {
                            domCategories.add(
                                com.example.data.models.HomeCategory(
                                    id = catKey,
                                    title = title,
                                    source = AnimeSource.MIRURO,
                                    items = items,
                                    sourceUrl = viewAllUrl,
                                    currentPage = 1,
                                    hasNextPage = viewAllUrl != null
                                )
                            )
                        }
                    }
                }

                val linksArr = parsed.optJSONArray("categoryLinks")
                if (linksArr != null) {
                    val seenUrls = HashSet<String>()
                    for (i in 0 until linksArr.length()) {
                        val linkObj = linksArr.optJSONObject(i) ?: continue
                        val linkTitle = linkObj.optString("title", "").trim()
                        val linkUrl = linkObj.optString("url", "").trim()
                        if (linkTitle.isBlank() || linkUrl.isBlank()) continue
                        if (!seenUrls.add(linkUrl.lowercase())) continue
                        discoveredLinks.add(
                            com.example.data.models.MiruroCategoryLink(
                                id = com.example.data.models.MiruroHomeCategoryOrdering.categoryIdForTitle(linkTitle),
                                title = linkTitle,
                                url = linkUrl
                            )
                        )
                    }
                }
            }
        }

        // Also parse named structured JS/JSON arrays inside SSR HTML payloads (e.g. SvelteKit hydration)
        val structuredCategories = if (htmlToInspect.isNotBlank()) {
            extractStructuredHomeCategoriesFromScript(htmlToInspect, sourceUrl)
        } else {
            emptyList()
        }

        val combined = when {
            domCategories.isNotEmpty() && structuredCategories.isNotEmpty() -> {
                mergeDomAndStructuredCategories(domCategories, structuredCategories)
            }
            domCategories.isNotEmpty() -> domCategories
            structuredCategories.isNotEmpty() -> structuredCategories
            else -> emptyList()
        }

        if (combined.isNotEmpty()) {
            val finalCats = if (sortCanonically) {
                com.example.data.models.MiruroHomeCategoryOrdering.sortAndDeduplicate(combined)
            } else {
                com.example.data.models.FeaturedCarouselBuilder.deduplicateCategories(combined)
            }
            return com.example.data.models.MiruroHomeFeedPayload(
                categories = finalCats,
                discoveredLinks = mergeCategoryLinksWithSectionUrls(discoveredLinks, finalCats)
            )
        }

        // Fallback: parse sectioned HTML headings followed by /watch/, /anime/, /info/ cards
        val fallbackHtml = htmlToInspect.ifBlank { trimmed }
        val fallbackCats = extractHtmlFallbackHomeCategories(fallbackHtml, sourceUrl)
        val finalFallback = if (sortCanonically) {
            com.example.data.models.MiruroHomeCategoryOrdering.sortAndDeduplicate(fallbackCats)
        } else {
            com.example.data.models.FeaturedCarouselBuilder.deduplicateCategories(fallbackCats)
        }
        return com.example.data.models.MiruroHomeFeedPayload(
            categories = finalFallback,
            discoveredLinks = mergeCategoryLinksWithSectionUrls(discoveredLinks, finalFallback)
        )
    }

    internal fun parseCategoryListingResponse(
        body: String,
        sourceUrl: String,
        categoryId: String,
        categoryTitle: String,
        baseCategoryUrl: String,
        requestedPage: Int
    ): com.example.data.models.HomeCategory? {
        val trimmed = body.trim()
        if (trimmed.isBlank()) return null

        var items: List<AnimeItem> = emptyList()
        var hasNextPage = false
        var nextPageUrl: String? = null
        var currentPage = requestedPage.coerceAtLeast(1)

        if (trimmed.startsWith("{")) {
            val json = runCatching { org.json.JSONObject(trimmed) }.getOrNull()
            if (json != null) {
                val jsonItems = parseJsonItemsArray(json.optJSONArray("items"), sourceUrl)
                val html = json.optString("html", "")
                val htmlItems = if (html.isNotBlank()) {
                    parseSearchResponseDetailed(html, "text/html").items
                        .ifEmpty { extractMiruroItemsFromHtmlChunk(html, sourceUrl) }
                } else {
                    emptyList()
                }
                items = if (htmlItems.isNotEmpty() && jsonItems.isNotEmpty()) {
                    enrichDomItemsWithStructured(jsonItems, htmlItems)
                } else {
                    jsonItems.ifEmpty { htmlItems }
                }
                val pag = json.optJSONObject("pagination")
                if (pag != null) {
                    currentPage = pag.optInt("page", currentPage).coerceAtLeast(1)
                    val candidateNext = pag.optString("nextUrl", "").trim().takeIf { it.isNotBlank() }
                    nextPageUrl = candidateNext
                    hasNextPage = pag.optBoolean("hasNextPage", false) && candidateNext != null
                }
            }
        } else {
            val detailed = parseSearchResponseDetailed(trimmed, "text/html")
            items = detailed.items.ifEmpty { extractMiruroItemsFromHtmlChunk(trimmed, sourceUrl) }
            val nextHref = extractHtmlNextPageUrl(trimmed, sourceUrl)
            if (!nextHref.isNullOrBlank()) {
                hasNextPage = true
                nextPageUrl = nextHref
            }
        }

        val cleanItems = items
            .filter { it.id.isNotBlank() && it.title.isNotBlank() }
            .distinctBy { it.id }
        if (cleanItems.isEmpty()) return null

        return com.example.data.models.HomeCategory(
            id = categoryId,
            title = categoryTitle,
            source = AnimeSource.MIRURO,
            items = cleanItems,
            sourceUrl = baseCategoryUrl,
            currentPage = currentPage,
            hasNextPage = hasNextPage,
            nextPageUrl = nextPageUrl
        )
    }

    private fun parseJsonItemsArray(arr: org.json.JSONArray?, sourceUrl: String): List<AnimeItem> {
        if (arr == null) return emptyList()
        val items = mutableListOf<AnimeItem>()
        val seenItemIds = HashSet<String>()
        for (j in 0 until arr.length()) {
            val itemObj = arr.optJSONObject(j) ?: continue
            val rawId = itemObj.optString("id", "").trim()
            val rawTitle = itemObj.optString("title", "").trim()
            if (rawId.isBlank() || rawTitle.isBlank() || !seenItemIds.add(rawId)) continue
            val poster = MiruroPosterUrlResolver.resolvePosterUrl(
                itemObj.optString("poster", ""),
                sourceUrl
            )
            val rawRating = itemObj.optDouble("rating", 0.0).takeIf { it.isFinite() && it > 0.0 }
            val ratingInfo = rawRating?.let {
                val scale = if (it > 10.0) 100 else 10
                AnimeRating.fromScore(rawValue = it, scale = scale, source = "Miruro", voteCount = null, isExternal = false)
            }
            items.add(
                AnimeItem(
                    id = rawId,
                    title = rawTitle,
                    coverUrl = poster,
                    rating = ratingInfo?.normalizedOutOfTen ?: 0.0,
                    episodesCount = itemObj.optInt("episodes", 0).coerceAtLeast(0),
                    source = AnimeSource.MIRURO,
                    year = itemObj.optString("year", "").trim().take(4),
                    numericId = extractAniListId(rawId),
                    ratingInfo = ratingInfo
                )
            )
        }
        return items
    }

    private fun extractStructuredHomeCategoriesFromScript(
        html: String,
        sourceUrl: String
    ): List<com.example.data.models.HomeCategory> {
        val categories = mutableListOf<com.example.data.models.HomeCategory>()
        val seenIds = HashSet<String>()

        // 1. Named collection arrays commonly emitted by Miruro / SvelteKit SSR data
        for ((fieldKey, displayTitle) in STRUCTURED_SECTION_KEYS) {
            val arrayBody = extractArrayBlock(html, fieldKey) ?: continue
            val items = parseAnimeItemsFromArrayBody(arrayBody)
            if (items.size >= 2) {
                val catId = com.example.data.models.MiruroHomeCategoryOrdering.categoryIdForTitle(displayTitle)
                if (seenIds.add(catId)) {
                    categories.add(
                        com.example.data.models.HomeCategory(
                            id = catId,
                            title = displayTitle,
                            source = AnimeSource.MIRURO,
                            items = items
                        )
                    )
                }
            }
        }

        // 2. Explicit section objects array (e.g., sections:[{title:"Trending", items:[...]}])
        for (wrapperKey in listOf("sections", "homeSections", "collections", "rows", "carousels")) {
            val wrapperArray = extractArrayBlock(html, wrapperKey) ?: continue
            val sectionObjects = splitTopLevelObjects(wrapperArray)
            for (secObj in sectionObjects) {
                val rawTitle = (
                    findTopLevelJsStringField(secObj, "title")
                        ?: findTopLevelJsStringField(secObj, "heading")
                        ?: findTopLevelJsStringField(secObj, "label")
                        ?: findTopLevelJsStringField(secObj, "name")
                    )?.let(::unescapeJsString)?.trim().orEmpty()
                if (rawTitle.length < 3 || rawTitle.length > 52) continue
                val itemsBody = extractArrayBlock(secObj, "items")
                    ?: extractArrayBlock(secObj, "data")
                    ?: extractArrayBlock(secObj, "results")
                    ?: extractArrayBlock(secObj, "anime")
                    ?: continue
                val items = parseAnimeItemsFromArrayBody(itemsBody)
                if (items.size >= 2) {
                    val catId = com.example.data.models.MiruroHomeCategoryOrdering.categoryIdForTitle(rawTitle)
                    val viewAllRaw = (
                        findTopLevelJsStringField(secObj, "viewAllUrl")
                            ?: findTopLevelJsStringField(secObj, "url")
                            ?: findTopLevelJsStringField(secObj, "href")
                        )?.let(::unescapeJsString)?.trim().orEmpty()
                    val resolvedViewAll = if (viewAllRaw.isNotBlank()) {
                        runCatching { URI(sourceUrl).resolve(viewAllRaw).toString() }.getOrNull()
                            ?.takeIf { isSafeSameOriginCategoryUrl(it) }
                    } else null
                    if (seenIds.add(catId)) {
                        categories.add(
                            com.example.data.models.HomeCategory(
                                id = catId,
                                title = rawTitle,
                                source = AnimeSource.MIRURO,
                                items = items,
                                sourceUrl = resolvedViewAll,
                                currentPage = 1,
                                hasNextPage = resolvedViewAll != null
                            )
                        )
                    }
                }
            }
        }

        return categories
    }

    private fun parseAnimeItemsFromArrayBody(arrayContent: String): List<AnimeItem> {
        val rawObjects = splitTopLevelObjects(arrayContent)
        val items = mutableListOf<AnimeItem>()
        val seenIds = HashSet<String>()
        for (rawObject in rawObjects) {
            val item = parseAnimeItemFromJsObject(rawObject) ?: continue
            if (seenIds.add(item.id)) {
                items.add(item)
            }
            if (items.size >= 24) break
        }
        return items
    }

    private fun parseAnimeItemFromJsObject(rawObject: String): AnimeItem? {
        val entry = rawObject.trim()
        if (entry.isBlank()) return null

        val showId = findTopLevelJsStringField(entry, "id")
            ?.let(::unescapeJsString)
            ?.trim()
            .orEmpty()
        if (showId.isBlank()) return null

        val externalBlock = extractTopLevelObjectBlock(entry, "external_ids")
        val anilistId = externalBlock?.let {
            findTopLevelArrayFirstScalar(it, "anilist") ?: findTopLevelJsScalarField(it, "anilist")
        }.orEmpty().trim()
        val malId = externalBlock?.let {
            findTopLevelArrayFirstScalar(it, "mal") ?: findTopLevelJsScalarField(it, "mal")
        }.orEmpty().trim()

        val titleBlock = extractTopLevelObjectBlock(entry, "title")
        val englishTitle = titleBlock?.let { findTopLevelJsStringField(it, "english") }.orEmpty()
        val romajiTitle = titleBlock?.let { findTopLevelJsStringField(it, "romaji") }.orEmpty()
        val nativeTitle = titleBlock?.let { findTopLevelJsStringField(it, "native") }.orEmpty()
        val plainTitle = if (titleBlock == null) {
            findTopLevelJsStringField(entry, "title").orEmpty()
        } else {
            ""
        }
        val displayTitle = englishTitle
            .ifBlank { romajiTitle }
            .ifBlank { nativeTitle }
            .ifBlank { plainTitle }
        if (displayTitle.isBlank()) return null

        val compositeId = buildCompositeId(anilistId, showId, malId)
        val rawCoverUrl = (
            findTopLevelJsStringField(entry, "cover")
                ?: findTopLevelJsStringField(entry, "poster")
                ?: findTopLevelJsStringField(entry, "poster_url")
                ?: findTopLevelJsStringField(entry, "cover_url")
                ?: findTopLevelJsStringField(entry, "thumbnail")
                ?: findTopLevelJsStringField(entry, "image")
                ?: findTopLevelJsStringField(entry, "img")
                ?: extractTopLevelObjectBlock(entry, "coverImage")?.let {
                    findTopLevelJsStringField(it, "extraLarge")
                        ?: findTopLevelJsStringField(it, "large")
                        ?: findTopLevelJsStringField(it, "medium")
                }
                ?: extractTopLevelObjectBlock(entry, "image")?.let {
                    findTopLevelJsStringField(it, "extraLarge")
                        ?: findTopLevelJsStringField(it, "large")
                        ?: findTopLevelJsStringField(it, "medium")
                }
                ?: ""
            ).let(::unescapeJsString).trim()
        val coverUrl = MiruroPosterUrlResolver.resolvePosterUrl(rawCoverUrl, baseUrl)

        val rawDescription = (
            findTopLevelJsStringField(entry, "description")
                ?: findTopLevelJsStringField(entry, "synopsis")
                ?: findTopLevelJsStringField(entry, "overview")
                ?: findTopLevelJsStringField(entry, "summary")
            )?.let(::unescapeJsString)
        val cleanDescription = AnimeDescriptionSanitizer.clean(rawDescription)

        val year = findTopLevelJsNumericField(entry, "seasonYear")
            ?: findTopLevelJsNumericField(entry, "year")
            ?: ""

        val episodesCount = findTopLevelJsNumericField(entry, "episodes")
            ?.toDoubleOrNull()
            ?.toInt()
            ?: 0
        val averageScoreRaw = findTopLevelJsNumericField(entry, "averageScore")?.toDoubleOrNull()
        val scoreRaw = findTopLevelJsNumericField(entry, "score")?.toDoubleOrNull()
        val ratingInfo = when {
            averageScoreRaw != null && averageScoreRaw > 0.0 -> AnimeRating.fromScore(
                rawValue = averageScoreRaw,
                scale = 100,
                source = "Miruro",
                voteCount = null,
                isExternal = false
            )
            scoreRaw != null && scoreRaw > 0.0 -> AnimeRating.fromScore(
                rawValue = scoreRaw,
                scale = if (scoreRaw > 10.0) 100 else 10,
                source = "Miruro",
                voteCount = null,
                isExternal = false
            )
            else -> null
        }

        val cleanDisplayTitle = unescapeJsString(displayTitle).trim()
        val cleanEnglishTitle = unescapeJsString(englishTitle).trim()
        val cleanRomajiTitle = unescapeJsString(romajiTitle).trim()
        val cleanNativeTitle = unescapeJsString(nativeTitle).trim()
        if (cleanDisplayTitle.isBlank()) return null

        val aliases = buildList {
            if (cleanEnglishTitle.isNotBlank()) add(cleanEnglishTitle)
            if (cleanRomajiTitle.isNotBlank() && !cleanRomajiTitle.equals(cleanEnglishTitle, ignoreCase = true)) {
                add(cleanRomajiTitle)
            }
            if (cleanNativeTitle.isNotBlank()) add(cleanNativeTitle)
        }

        return AnimeItem(
            id = compositeId,
            title = cleanDisplayTitle,
            nativeTitle = cleanNativeTitle,
            englishTitle = cleanEnglishTitle,
            aliases = aliases,
            coverUrl = coverUrl,
            rating = ratingInfo?.normalizedOutOfTen ?: 0.0,
            episodesCount = episodesCount,
            source = AnimeSource.MIRURO,
            year = year,
            description = cleanDescription,
            numericId = malId.ifBlank { anilistId },
            ratingInfo = ratingInfo
        )
    }

    private fun enrichDomItemsWithStructured(
        domItems: List<AnimeItem>,
        structuredItems: List<AnimeItem>
    ): List<AnimeItem> {
        val byShowId = structuredItems.associateBy { extractShowId(it.id).lowercase() }
        val byTitle = structuredItems.associateBy { it.title.trim().lowercase() }
        return domItems.map { dom ->
            val match = byShowId[extractShowId(dom.id).lowercase()]
                ?: byTitle[dom.title.trim().lowercase()]
            if (match != null) {
                match.mergeMetadataFrom(dom, AnimeDescriptionSanitizer::clean).copy(
                    source = AnimeSource.MIRURO,
                    coverUrl = match.coverUrl.ifBlank { dom.coverUrl }
                )
            } else {
                dom
            }
        }
    }

    private fun mergeDomAndStructuredCategories(
        domCategories: List<com.example.data.models.HomeCategory>,
        structuredCategories: List<com.example.data.models.HomeCategory>
    ): List<com.example.data.models.HomeCategory> {
        val allStructuredItems = structuredCategories.flatMap { it.items }
        val structuredByKey = structuredCategories.associateBy { normalizeCategoryTitleKey(it.title) }
        val merged = mutableListOf<com.example.data.models.HomeCategory>()
        val usedStructuredIds = HashSet<String>()

        for (domCat in domCategories) {
            val matchingStructured = structuredByKey[normalizeCategoryTitleKey(domCat.title)]
            if (matchingStructured != null) {
                usedStructuredIds.add(matchingStructured.id)
                val enriched = enrichDomItemsWithStructured(domCat.items, matchingStructured.items)
                merged.add(
                    domCat.copy(
                        items = enriched,
                        sourceUrl = domCat.sourceUrl ?: matchingStructured.sourceUrl,
                        hasNextPage = domCat.hasNextPage || matchingStructured.hasNextPage
                    )
                )
            } else {
                merged.add(domCat.copy(items = enrichDomItemsWithStructured(domCat.items, allStructuredItems)))
            }
        }

        // Append any structured SSR categories that were not yet rendered in DOM (e.g. collapsed tabs/below fold)
        for (sCat in structuredCategories) {
            if (sCat.id !in usedStructuredIds) {
                merged.add(sCat)
            }
        }
        return merged
    }

    private fun mergeCategoryLinksWithSectionUrls(
        discoveredLinks: List<com.example.data.models.MiruroCategoryLink>,
        categories: List<com.example.data.models.HomeCategory>
    ): List<com.example.data.models.MiruroCategoryLink> {
        val seenUrls = HashSet<String>()
        val result = mutableListOf<com.example.data.models.MiruroCategoryLink>()
        for (link in discoveredLinks) {
            if (seenUrls.add(link.url.lowercase())) {
                result.add(link)
            }
        }
        for (cat in categories) {
            val url = cat.sourceUrl ?: continue
            if (seenUrls.add(url.lowercase())) {
                result.add(com.example.data.models.MiruroCategoryLink(cat.id, cat.title, url))
            }
        }
        return result
    }

    private fun normalizeCategoryTitleKey(title: String): String {
        return title.trim().lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    private fun extractMiruroItemsFromHtmlChunk(chunk: String, sourceUrl: String): List<AnimeItem> {
        val anchorPattern = Pattern.compile(
            """<a[^>]+href="[^"]*/(?:watch|anime|info|title)/([^"/?#]+)[^"]*"[^>]*>([\s\S]*?)</a>""",
            Pattern.CASE_INSENSITIVE
        )
        val imgPattern = Pattern.compile(
            """<img[^>]+(?:src|data-src|data-lazy-src)="([^"]+)"(?:\s+[^>]*alt="([^"]*)")?""",
            Pattern.CASE_INSENSITIVE
        )
        val matcher = anchorPattern.matcher(chunk)
        val list = mutableListOf<AnimeItem>()
        val seen = HashSet<String>()
        while (matcher.find() && list.size < 24) {
            val id = matcher.group(1).orEmpty().trim()
            if (id.isBlank() || id.equals("x", ignoreCase = true) || !seen.add(id)) continue
            val inner = matcher.group(2).orEmpty()
            val im = imgPattern.matcher(inner)
            var poster = ""
            var altTitle = ""
            if (im.find()) {
                poster = MiruroPosterUrlResolver.resolvePosterUrl(im.group(1).orEmpty(), sourceUrl)
                altTitle = im.group(2).orEmpty()
            }
            val textTitle = inner.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
            val title = (altTitle.ifBlank { textTitle })
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .trim()
            if (title.isBlank() || title.length > 140) continue
            list.add(
                AnimeItem(
                    id = id,
                    title = title,
                    coverUrl = poster,
                    rating = 0.0,
                    source = AnimeSource.MIRURO,
                    numericId = extractAniListId(id)
                )
            )
        }
        return list
    }

    private fun extractHtmlFallbackHomeCategories(
        htmlToParse: String,
        sourceUrl: String
    ): List<com.example.data.models.HomeCategory> {
        val sectionChunks = htmlToParse.split(Regex("""(?=<section\b)""", RegexOption.IGNORE_CASE))
        val headingPattern = Pattern.compile("""<h[1-4][^>]*>([\s\S]*?)</h[1-4]>""", Pattern.CASE_INSENSITIVE)
        val viewAllPattern = Pattern.compile(
            """<a[^>]+href="([^"]+)"[^>]*>[\s\S]*?(?:view all|see all|more)[\s\S]*?</a>""",
            Pattern.CASE_INSENSITIVE
        )
        val sectionedCategories = mutableListOf<com.example.data.models.HomeCategory>()
        for (chunk in sectionChunks) {
            if (!chunk.startsWith("<section", ignoreCase = true)) continue
            val hMatch = headingPattern.matcher(chunk)
            if (!hMatch.find()) continue
            val rawHeading = hMatch.group(1).orEmpty()
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("""\b(?:view all|see all|show more|more)\b""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+"), " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .trim()
            if (rawHeading.length < 3 || rawHeading.length > 48) continue
            val secItems = extractMiruroItemsFromHtmlChunk(chunk, sourceUrl)
            if (secItems.size >= 2) {
                val vm = viewAllPattern.matcher(chunk)
                val viewAllUrl = if (vm.find()) {
                    runCatching { URI(sourceUrl).resolve(vm.group(1).orEmpty()).toString() }.getOrNull()
                        ?.takeIf { isSafeSameOriginCategoryUrl(it) }
                } else null
                sectionedCategories.add(
                    com.example.data.models.HomeCategory(
                        id = com.example.data.models.MiruroHomeCategoryOrdering.categoryIdForTitle(rawHeading),
                        title = rawHeading,
                        source = AnimeSource.MIRURO,
                        items = secItems,
                        sourceUrl = viewAllUrl,
                        currentPage = 1,
                        hasNextPage = viewAllUrl != null
                    )
                )
            }
        }
        if (sectionedCategories.isNotEmpty()) {
            return sectionedCategories
        }

        val items = extractMiruroItemsFromHtmlChunk(htmlToParse, sourceUrl)
        return if (items.isNotEmpty()) {
            listOf(
                com.example.data.models.HomeCategory(
                    id = "miruro:featured",
                    title = "Featured on Miruro",
                    source = AnimeSource.MIRURO,
                    items = items
                )
            )
        } else {
            emptyList()
        }
    }

    private fun extractHtmlNextPageUrl(html: String, sourceUrl: String): String? {
        val relNext = Pattern.compile(
            """<a[^>]+rel=["']next["'][^>]+href=["']([^"']+)["']|<a[^>]+href=["']([^"']+)["'][^>]+rel=["']next["']""",
            Pattern.CASE_INSENSITIVE
        ).matcher(html)
        if (relNext.find()) {
            val raw = relNext.group(1) ?: relNext.group(2) ?: ""
            return runCatching { URI(sourceUrl).resolve(raw).toString() }.getOrNull()
                ?.takeIf { isSafeSameOriginCategoryUrl(it) }
        }
        return null
    }

    companion object {
        private const val TAG = "MiruroProvider"
        private const val WATCH_CACHE_TTL_MS = 60_000L
        const val MAX_SUPPLEMENTAL_CATEGORIES = 8
        internal val STRUCTURED_SECTION_KEYS: List<Pair<String, String>> = listOf(
            "latestEpisodes" to "Latest Episodes",
            "latest_episodes" to "Latest Episodes",
            "recentEpisodes" to "Latest Episodes",
            "recentlyUpdated" to "Recently Updated",
            "recently_updated" to "Recently Updated",
            "trending" to "Trending",
            "trendingAnime" to "Trending",
            "topAiring" to "Top Airing",
            "currentlyAiring" to "Currently Airing",
            "airing" to "Currently Airing",
            "recentlyAdded" to "Recently Added",
            "recently_added" to "Recently Added",
            "newReleases" to "Recently Added",
            "popular" to "Most Popular",
            "mostPopular" to "Most Popular",
            "popularAnime" to "Most Popular",
            "topRated" to "Top Rated",
            "top_rated" to "Top Rated",
            "highestRated" to "Top Rated",
            "topAnime" to "Top Rated",
            "mostWatched" to "Most Watched",
            "most_watched" to "Most Watched",
            "mostViewed" to "Most Watched",
            "mostFavorited" to "Most Favorited",
            "mostFavorite" to "Most Favorited",
            "favorites" to "Most Favorited",
            "seasonal" to "Seasonal",
            "thisSeason" to "Seasonal",
            "upcoming" to "Upcoming",
            "topUpcoming" to "Upcoming",
            "top_upcoming" to "Upcoming",
            "completed" to "Completed",
            "finished" to "Completed",
            "justFinished" to "Completed",
            "recentlyCompleted" to "Completed",
            "movies" to "Movies",
            "topMovies" to "Movies",
            "ova" to "OVA",
            "ona" to "ONA",
            "specials" to "Specials"
        )
        private val ITEMS_ARRAY_KEY_PATTERN: Pattern =
            Pattern.compile("""(?:^|[,{;>(\s])(?:"items"|'items'|items)\s*:\s*\[""")
        const val DEFAULT_BASE_URL = "https://miruro.cx"
        const val EPISODE_ID_PREFIX = "miruro:"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        fun buildCompositeId(anilistId: String, showId: String, malId: String): String {
            return when {
                anilistId.isNotBlank() && malId.isNotBlank() -> "$anilistId:$showId:$malId"
                anilistId.isNotBlank() -> "$anilistId:$showId"
                malId.isNotBlank() -> "$showId:$malId"
                else -> showId
            }
        }

        fun extractAniListId(compositeId: String): String {
            val parts = compositeId.split(":")
            return if (parts.size >= 2 && parts[0].all { it.isDigit() }) parts[0] else ""
        }

        fun extractShowId(compositeId: String): String {
            val trimmed = compositeId.trim()
            if (trimmed.isBlank()) return ""
            val parts = trimmed.split(":")
            return when {
                parts.size >= 3 -> parts[1]
                parts.size == 2 -> if (parts[0].all { it.isDigit() }) parts[1] else parts[0]
                else -> trimmed
            }.trim()
        }

        fun extractMalId(compositeId: String): String {
            val parts = compositeId.split(":")
            return if (parts.size >= 3 && parts[2].all { it.isDigit() }) parts[2] else ""
        }

        fun encodeEpisodeId(showId: String, episodeNumber: String): String {
            return "$EPISODE_ID_PREFIX$showId:ep:$episodeNumber"
        }

        fun parseEpisodeId(episodeId: String): Pair<String, String>? {
            val trimmed = episodeId.trim()
            if (!trimmed.startsWith(EPISODE_ID_PREFIX)) return null
            val body = trimmed.removePrefix(EPISODE_ID_PREFIX)
            val markerIdx = body.lastIndexOf(":ep:")
            if (markerIdx <= 0) return null
            val showId = body.substring(0, markerIdx).trim()
            val epNo = body.substring(markerIdx + 4).trim()
            if (showId.isBlank() || epNo.isBlank()) return null
            return showId to epNo
        }
    }
}
