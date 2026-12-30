package com.example.data.repository

import android.content.Context
import com.example.data.anicli.AniCliService
import com.example.data.anicli.AnimeProvider
import com.example.data.anicli.AnimeProviderManager
import com.example.data.anicli.HiAnimeProvider
import com.example.data.anicli.MiruroGeckoManager
import com.example.data.anicli.MiruroProvider
import com.example.data.anicli.MiruroVerificationController
import com.example.data.anicli.MiruroVerificationState
import com.example.data.anicli.OkHttpMiruroTransport
import com.example.data.bangumi.BangumiService
import com.example.data.metadata.ExternalMetadataEnricher
import kotlinx.coroutines.CancellationException
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.AudioVariantOption
import com.example.data.models.ContinuationButtonState
import com.example.data.models.ContinueWatchingEntry
import com.example.data.models.EpisodeItem
import com.example.data.models.EpisodeWatchProgress
import com.example.data.models.HistoryItem
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import com.example.ui.components.EpisodeNavigationHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

open class AnimeRepository(
    private var context: Context? = null,
    private val bangumiService: BangumiService = BangumiService(
        clientProvider = {
            context?.let { ctx ->
                com.example.network.AniCoreNetworkManager.getInstance(ctx)
                    .getOkHttpClient(com.example.network.TrafficPurpose.PROVIDER)
            } ?: okhttp3.OkHttpClient()
        }
    ),
    private val aniCliService: AniCliService = AniCliService(
        clientProvider = {
            context?.let { ctx ->
                com.example.network.AniCoreNetworkManager.getInstance(ctx)
                    .getOkHttpClient(com.example.network.TrafficPurpose.PROVIDER)
            } ?: okhttp3.OkHttpClient()
        }
    ),
    miruroProvider: AnimeProvider? = null,
    private val hiAnimeProviderFactory: () -> AnimeProvider = { HiAnimeProvider(aniCliService) },
    initialProviderManager: AnimeProviderManager? = null,
    externalMetadataEnricher: ExternalMetadataEnricher? = null
) {
    /**
     * IMPORTANT: Constructed inside the class body (NOT in a constructor default-parameter lambda)
     * so `transportProvider` and `clientProvider` read the mutable `this.context` field AFTER
     * `initPersistence(appContext)` runs. Previously, Kotlin's default-argument lambda captured
     * the initial `context = null` parameter, silently routing Android Miruro searches through
     * `OkHttpMiruroTransport` even after `GeckoSession` completed verification.
     */
    private val resolvedMiruroProvider: AnimeProvider = miruroProvider ?: MiruroProvider(
        clientProvider = {
            this.context?.let { ctx ->
                com.example.network.AniCoreNetworkManager.getInstance(ctx)
                    .getOkHttpClient(com.example.network.TrafficPurpose.PROVIDER)
            } ?: okhttp3.OkHttpClient()
        },
        hlsHelperProvider = { aniCliService },
        transportProvider = {
            val ctx = this.context
            if (ctx != null) {
                MiruroGeckoManager.getInstance(ctx).httpTransport
            } else {
                OkHttpMiruroTransport()
            }
        },
        userAgentProvider = {
            this.context?.let { ctx ->
                MiruroGeckoManager.getInstance(ctx).getResolvedUserAgent()
            }
        },
        scopedMediaFetcherProvider = {
            val ctx = this.context ?: return@MiruroProvider null
            val net = com.example.network.AniCoreNetworkManager.getInstance(ctx)
            val gecko = MiruroGeckoManager.getInstance(ctx)
            // Keep Aether VPN SOCKS5 routing authoritative whenever enabled or connected; use GeckoWebExecutor
            // only when runtime is initialized and Aether VPN is disabled.
            if (gecko.hasInitializedRuntime() && !net.shouldBypassGeckoMediaForAether()) {
                gecko
            } else {
                null
            }
        }
    )

    private val metadataEnricher: ExternalMetadataEnricher = externalMetadataEnricher
        ?: ExternalMetadataEnricher(
            clientProvider = {
                this.context?.let { ctx ->
                    com.example.network.AniCoreNetworkManager.getInstance(ctx)
                        .getOkHttpClient(com.example.network.TrafficPurpose.PROVIDER)
                } ?: okhttp3.OkHttpClient()
            }
        )

    @Volatile
    private var providerManager: AnimeProviderManager? =
        initialProviderManager ?: context?.let { AnimeProviderManager.getInstance(it) }

    private val defaultHiAnimeDisabledFlow = MutableStateFlow(false)
    private val defaultMiruroVerificationFlow = MutableStateFlow(MiruroVerificationState.NOT_REQUIRED)

    // Lazily created only when HiAnime is enabled or an explicit legacy/HiAnime item is accessed.
    private val lazyHiAnimeProvider: AnimeProvider by lazy { hiAnimeProviderFactory() }

    open val isHiAnimeEnabledFlow: StateFlow<Boolean>
        get() = providerManager?.isHiAnimeEnabled ?: defaultHiAnimeDisabledFlow

    open val miruroVerificationState: StateFlow<MiruroVerificationState>
        get() = context?.let { MiruroGeckoManager.getInstance(it).verificationState }
            ?: defaultMiruroVerificationFlow

    open fun getMiruroGeckoManager(): MiruroGeckoManager? =
        context?.let { MiruroGeckoManager.getInstance(it) }

    open fun getMiruroTransportName(): String =
        (resolvedMiruroProvider as? MiruroProvider)?.activeTransport?.transportName
            ?: resolvedMiruroProvider.javaClass.simpleName

    open fun getMiruroVerificationController(): MiruroVerificationController? =
        getMiruroGeckoManager()?.verificationController

    open fun getLastMiruroStreamError(): com.example.data.anicli.MiruroSearchException? =
        (resolvedMiruroProvider as? MiruroProvider)?.lastStreamResolutionError

    open suspend fun clearMiruroBrowserData(): Boolean =
        getMiruroGeckoManager()?.clearMiruroBrowserData() ?: false

    open fun isHiAnimeEnabled(): Boolean = providerManager?.isHiAnimeEnabled?.value ?: false

    open fun getProviderManager(): AnimeProviderManager? = providerManager

    fun setProviderManager(manager: AnimeProviderManager) {
        providerManager = manager
    }
    private val _historyFlow = MutableStateFlow<List<HistoryItem>>(emptyList())
    val historyFlow: StateFlow<List<HistoryItem>> = _historyFlow.asStateFlow()

    private val _episodeProgressFlow = MutableStateFlow<Map<String, EpisodeWatchProgress>>(emptyMap())
    val episodeProgressFlow: StateFlow<Map<String, EpisodeWatchProgress>> = _episodeProgressFlow.asStateFlow()

    private val _continueWatchingFlow = MutableStateFlow<List<ContinueWatchingEntry>>(emptyList())
    val continueWatchingFlow: StateFlow<List<ContinueWatchingEntry>> = _continueWatchingFlow.asStateFlow()

    private val _knownEpisodesByAnime = ConcurrentHashMap<String, List<EpisodeItem>>()
    private val selectedAudioVariants = ConcurrentHashMap<String, String>()
    private val discoveredVariantsByAnime = ConcurrentHashMap<String, List<AudioVariantOption>>()
    private val persistenceLock = Any()

    init {
        loadHistory()
    }

    fun initPersistence(appContext: Context) {
        context = appContext.applicationContext
        if (providerManager == null) {
            providerManager = AnimeProviderManager.getInstance(appContext)
        }
        loadHistory()
    }

    fun reloadFromPreferences() {
        selectedAudioVariants.clear()
        loadHistory()
    }

    fun getSelectedAudioVariantId(animeId: String): String {
        val key = animeId.trim()
        if (key.isBlank()) return "sub"
        selectedAudioVariants[key]?.let { return it }
        val prefs = context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs?.getString("$KEY_SELECTED_AUDIO_PREFIX$key", null)?.trim()
        if (!saved.isNullOrBlank()) {
            selectedAudioVariants[key] = saved
            return saved
        }
        return "sub"
    }

    fun setSelectedAudioVariantId(animeId: String, variantId: String) {
        val key = animeId.trim()
        if (key.isBlank()) return
        val normalized = variantId.trim().ifBlank { "sub" }
        selectedAudioVariants[key] = normalized
        try {
            val prefs = context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs?.edit()?.putString("$KEY_SELECTED_AUDIO_PREFIX$key", normalized)?.apply()
        } catch (_: Exception) {
        }
    }

    fun getCachedAudioVariants(animeId: String): List<AudioVariantOption> {
        val key = animeId.trim()
        if (key.isBlank()) return emptyList()
        return discoveredVariantsByAnime[key].orEmpty()
    }

    open suspend fun getAvailableAudioVariants(
        animeId: String,
        episode: EpisodeItem,
        animeTitle: String = "",
        animeAliases: List<String> = emptyList()
    ): List<AudioVariantOption> {
        val key = animeId.trim().ifBlank { episode.animeId.trim() }
        if (key.isNotBlank()) {
            discoveredVariantsByAnime[key]?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        val stream = resolveStream(
            episode = if (episode.animeId.isNotBlank()) episode else episode.copy(animeId = key),
            animeTitle = animeTitle,
            animeAliases = animeAliases
        )
        val variants = stream?.availableAudioVariants?.takeIf { it.isNotEmpty() }
            ?: listOf(AudioVariantOption.SUB_ORIGINAL)
        if (key.isNotBlank()) {
            discoveredVariantsByAnime[key] = variants
        }
        return variants
    }

    private fun getStreamOkHttpClient(): okhttp3.OkHttpClient? {
        return context?.let { ctx ->
            com.example.network.AniCoreNetworkManager.getInstance(ctx)
                .getOkHttpClient(com.example.network.TrafficPurpose.STREAM)
        }
    }

    private data class CachedHomeCategories(
        val categories: List<com.example.data.models.HomeCategory>,
        val cachedAtMs: Long
    )

    private val homeCategoryCache = ConcurrentHashMap<AnimeSource, CachedHomeCategories>()
    private val homeCacheTtlMs = 5 * 60_000L

    open suspend fun getTrendingAnimeko(): List<AnimeItem> {
        return bangumiService.getTrending()
    }

    open suspend fun getHomeCategoriesAnimeko(forceRefresh: Boolean = false): List<com.example.data.models.HomeCategory> {
        if (!forceRefresh) {
            homeCategoryCache[AnimeSource.ANIMEKO]?.takeIf {
                System.currentTimeMillis() - it.cachedAtMs < homeCacheTtlMs
            }?.let { return it.categories }
        }
        val trending = bangumiService.getTrending()
        val categories = if (trending.isNotEmpty()) {
            listOf(
                com.example.data.models.HomeCategory(
                    id = "animeko:airing_schedule",
                    title = "Seasonal & Airing",
                    source = AnimeSource.ANIMEKO,
                    items = trending
                )
            )
        } else {
            emptyList()
        }
        if (categories.isNotEmpty()) {
            homeCategoryCache[AnimeSource.ANIMEKO] = CachedHomeCategories(categories, System.currentTimeMillis())
        }
        return categories
    }

    private data class CachedSingleHomeCategory(
        val category: com.example.data.models.HomeCategory,
        val cachedAtMs: Long
    )

    private data class CachedMiruroLinks(
        val links: List<com.example.data.models.MiruroCategoryLink>,
        val cachedAtMs: Long
    )

    private val miruroDiscoveredLinksCache = java.util.concurrent.atomic.AtomicReference<CachedMiruroLinks?>(null)
    private val miruroSupplementalCategoryCache = ConcurrentHashMap<String, CachedSingleHomeCategory>()
    private val miruroPaginationCache = ConcurrentHashMap<String, CachedSingleHomeCategory>()
    private val miruroCategoryCacheTtlMs = 10 * 60_000L

    private fun ensureMiruroBrowserSessionOnAndroid(provider: MiruroProvider) {
        if (context != null) {
            val activeTransportName = provider.activeTransport.transportName
            if (activeTransportName != MiruroGeckoManager.TRANSPORT_BROWSER_SESSION) {
                throw IllegalStateException(
                    "[Miruro] Invalid transport route on Android: expected " +
                        "${MiruroGeckoManager.TRANSPORT_BROWSER_SESSION} but got $activeTransportName"
                )
            }
        }
    }

    open suspend fun getHomeCategoriesMiruro(forceRefresh: Boolean = false): List<com.example.data.models.HomeCategory> {
        if (!forceRefresh) {
            homeCategoryCache[AnimeSource.MIRURO]?.takeIf {
                System.currentTimeMillis() - it.cachedAtMs < homeCacheTtlMs
            }?.let { return it.categories }
        }
        val provider = resolvedMiruroProvider
        if (provider is MiruroProvider) {
            ensureMiruroBrowserSessionOnAndroid(provider)
            val payload = provider.getHomeFeed()
            val now = System.currentTimeMillis()
            if (payload.categories.isNotEmpty()) {
                homeCategoryCache[AnimeSource.MIRURO] = CachedHomeCategories(payload.categories, now)
            }
            if (payload.discoveredLinks.isNotEmpty()) {
                miruroDiscoveredLinksCache.set(CachedMiruroLinks(payload.discoveredLinks, now))
            } else if (forceRefresh) {
                miruroDiscoveredLinksCache.set(null)
            }
            return payload.categories
        }
        return emptyList()
    }

    open fun getDiscoveredMiruroCategoryLinks(): List<com.example.data.models.MiruroCategoryLink> {
        return miruroDiscoveredLinksCache.get()?.takeIf {
            System.currentTimeMillis() - it.cachedAtMs < miruroCategoryCacheTtlMs
        }?.links.orEmpty()
    }

    open suspend fun fetchMiruroCategoryLink(
        link: com.example.data.models.MiruroCategoryLink,
        forceRefresh: Boolean = false
    ): com.example.data.models.HomeCategory? {
        val cacheKey = link.url.trim().lowercase()
        if (!forceRefresh) {
            miruroSupplementalCategoryCache[cacheKey]?.takeIf {
                System.currentTimeMillis() - it.cachedAtMs < miruroCategoryCacheTtlMs
            }?.let { return it.category }
        }
        val provider = resolvedMiruroProvider as? MiruroProvider ?: return null
        ensureMiruroBrowserSessionOnAndroid(provider)
        val fetched = provider.fetchCategoryPage(
            url = link.url,
            categoryId = link.id,
            categoryTitle = link.title,
            page = 1
        )
        if (fetched != null && fetched.items.isNotEmpty()) {
            miruroSupplementalCategoryCache[cacheKey] = CachedSingleHomeCategory(fetched, System.currentTimeMillis())
        }
        return fetched
    }

    open suspend fun loadMiruroCategoryNextPage(
        category: com.example.data.models.HomeCategory
    ): com.example.data.models.HomeCategory? {
        if (category.source != AnimeSource.MIRURO) return null
        val provider = resolvedMiruroProvider as? MiruroProvider ?: return null
        val baseUrl = category.sourceUrl?.takeIf { it.isNotBlank() }
            ?: category.nextPageUrl?.takeIf { it.isNotBlank() }
            ?: return null
        val requestedPage = (category.currentPage + 1).coerceAtLeast(2)
        val targetUrl = category.nextPageUrl?.takeIf { it.isNotBlank() }
            ?: provider.buildPaginatedUrl(baseUrl, requestedPage)
        val cacheKey = "${targetUrl.trim().lowercase()}#$requestedPage"
        ensureMiruroBrowserSessionOnAndroid(provider)

        val fetchedPage = miruroPaginationCache[cacheKey]?.takeIf {
            System.currentTimeMillis() - it.cachedAtMs < miruroCategoryCacheTtlMs
        }?.category ?: provider.fetchCategoryPage(
            url = targetUrl,
            categoryId = category.id,
            categoryTitle = category.title,
            page = requestedPage
        )?.also { pageCat ->
            if (pageCat.items.isNotEmpty()) {
                miruroPaginationCache[cacheKey] = CachedSingleHomeCategory(pageCat, System.currentTimeMillis())
            }
        } ?: return category.copy(hasNextPage = false, nextPageUrl = null)

        val existingIds = category.items.map { it.id }.toSet()
        val genuinelyNewItems = fetchedPage.items.filter { it.id !in existingIds }
        if (genuinelyNewItems.isEmpty()) {
            return category.copy(
                hasNextPage = false,
                nextPageUrl = null,
                isLoadingMore = false,
                loadMoreError = null
            )
        }
        val mergedItems = (category.items + genuinelyNewItems).distinctBy { it.id }
        val resolvedNextUrl = fetchedPage.nextPageUrl?.takeIf {
            it.isNotBlank() && !it.equals(targetUrl, ignoreCase = true)
        }
        return category.copy(
            items = mergedItems,
            sourceUrl = baseUrl,
            currentPage = fetchedPage.currentPage.coerceAtLeast(requestedPage),
            hasNextPage = fetchedPage.hasNextPage && resolvedNextUrl != null,
            nextPageUrl = resolvedNextUrl,
            isLoadingMore = false,
            loadMoreError = null
        )
    }

    open suspend fun getHomeCategoriesHiAnime(forceRefresh: Boolean = false): List<com.example.data.models.HomeCategory> {
        if (!isHiAnimeEnabled()) return emptyList()
        if (!forceRefresh) {
            homeCategoryCache[AnimeSource.HIANIME]?.takeIf {
                System.currentTimeMillis() - it.cachedAtMs < homeCacheTtlMs
            }?.let { return it.categories }
        }
        val provider = lazyHiAnimeProvider
        val categories = if (provider is HiAnimeProvider) {
            provider.getHomeCategories()
        } else {
            emptyList()
        }
        if (categories.isNotEmpty()) {
            homeCategoryCache[AnimeSource.HIANIME] = CachedHomeCategories(categories, System.currentTimeMillis())
        }
        return categories
    }

    private val hiAnimeSupplementalCache = java.util.concurrent.atomic.AtomicReference<CachedHomeCategories?>(null)

    open suspend fun getSupplementalHomeCategoriesHiAnime(
        existingIds: Set<String>,
        existingTitles: Set<String>,
        forceRefresh: Boolean = false
    ): List<com.example.data.models.HomeCategory> {
        if (!isHiAnimeEnabled()) return emptyList()
        if (!forceRefresh) {
            hiAnimeSupplementalCache.get()?.takeIf {
                System.currentTimeMillis() - it.cachedAtMs < homeCacheTtlMs
            }?.let { return it.categories }
        }
        val provider = lazyHiAnimeProvider
        val categories = if (provider is HiAnimeProvider) {
            provider.getSupplementalHomeCategories(existingIds, existingTitles)
        } else {
            emptyList()
        }
        if (categories.isNotEmpty()) {
            hiAnimeSupplementalCache.set(CachedHomeCategories(categories, System.currentTimeMillis()))
        }
        return categories
    }

    open fun clearHomeCategoryCache(source: AnimeSource? = null) {
        if (source == null) {
            homeCategoryCache.clear()
            hiAnimeSupplementalCache.set(null)
            miruroDiscoveredLinksCache.set(null)
            miruroSupplementalCategoryCache.clear()
            miruroPaginationCache.clear()
        } else {
            homeCategoryCache.remove(source)
            if (source == AnimeSource.HIANIME) hiAnimeSupplementalCache.set(null)
            if (source == AnimeSource.MIRURO) {
                miruroDiscoveredLinksCache.set(null)
                miruroSupplementalCategoryCache.clear()
                miruroPaginationCache.clear()
            }
        }
    }

    open suspend fun searchAnimeko(query: String): List<AnimeItem> {
        return bangumiService.search(query)
    }

    open suspend fun searchMiruro(query: String): List<AnimeItem> {
        val ctx = context
        val provider = resolvedMiruroProvider
        if (ctx != null && provider is MiruroProvider) {
            val activeTransportName = provider.activeTransport.transportName
            if (activeTransportName != MiruroGeckoManager.TRANSPORT_BROWSER_SESSION) {
                throw IllegalStateException(
                    "[Miruro] Invalid transport route on Android: expected " +
                        "${MiruroGeckoManager.TRANSPORT_BROWSER_SESSION} but got $activeTransportName"
                )
            }
        }
        return provider.search(query)
    }

    open suspend fun searchHiAnime(query: String): List<AnimeItem> {
        if (!isHiAnimeEnabled()) return emptyList()
        return lazyHiAnimeProvider.search(query)
    }

    /**
     * Searches the primary Ani-CLI core (Miruro v5.2).
     * Never queries HiAnime even if HiAnime is enabled.
     */
    open suspend fun searchAniCli(query: String): List<AnimeItem> {
        return searchMiruro(query)
    }

    open suspend fun getSubjectDetails(id: String, source: AnimeSource): AnimeItem? {
        return when (source) {
            AnimeSource.ANIMEKO -> bangumiService.getSubjectDetails(id)
            AnimeSource.MIRURO -> resolvedMiruroProvider.getSubjectDetails(id)
            AnimeSource.HIANIME -> lazyHiAnimeProvider.getSubjectDetails(id)
            AnimeSource.ANI_CLI -> lazyHiAnimeProvider.getSubjectDetails(id)?.copy(source = AnimeSource.ANI_CLI)
        }
    }

    /**
     * Fetches missing provider details and, only when rating or description is still absent,
     * attempts a conservative AniList lookup. Never overwrites valid direct provider metadata.
     */
    open suspend fun enrichAnimeMetadata(anime: AnimeItem): AnimeItem {
        val cleanedDesc = com.example.data.anicli.AnimeDescriptionSanitizer.clean(anime.description)
        val sanitizedBase = if (cleanedDesc != anime.description) anime.copy(description = cleanedDesc) else anime

        val needsProviderDetails =
            sanitizedBase.description.isBlank() ||
                sanitizedBase.effectiveRating == null ||
                (sanitizedBase.aliases.isEmpty() && sanitizedBase.source == AnimeSource.ANIMEKO)

        val afterProvider = if (needsProviderDetails) {
            val fetched = runCatching {
                getSubjectDetails(sanitizedBase.id, sanitizedBase.source)
            }.getOrNull()
            if (fetched != null) {
                sanitizedBase.mergeMetadataFrom(
                    other = fetched,
                    descriptionCleaner = com.example.data.anicli.AnimeDescriptionSanitizer::clean
                )
            } else {
                sanitizedBase
            }
        } else {
            sanitizedBase
        }

        val stillMissing =
            afterProvider.effectiveRating == null ||
                afterProvider.description.isBlank()
        return if (stillMissing) {
            runCatching { metadataEnricher.enrichIfNeeded(afterProvider) }.getOrDefault(afterProvider)
        } else {
            afterProvider
        }
    }

    open suspend fun getEpisodes(
        animeId: String,
        source: AnimeSource,
        animeTitle: String = "",
        animeAliases: List<String> = emptyList()
    ): List<EpisodeItem> {
        return when (source) {
            AnimeSource.ANIMEKO -> {
                val eps = bangumiService.getEpisodes(animeId, animeTitle, animeAliases)
                if (eps.isNotEmpty()) eps else createFallbackEpisodes(animeId, source, animeTitle)
            }
            AnimeSource.MIRURO -> {
                val eps = resolvedMiruroProvider.getEpisodes(animeId)
                if (eps.isNotEmpty()) eps else createFallbackEpisodes(animeId, source, animeTitle)
            }
            AnimeSource.HIANIME -> {
                val eps = lazyHiAnimeProvider.getEpisodes(animeId)
                if (eps.isNotEmpty()) eps else createFallbackEpisodes(animeId, source, animeTitle)
            }
            AnimeSource.ANI_CLI -> {
                val eps = lazyHiAnimeProvider.getEpisodes(animeId).map { it.copy(source = AnimeSource.ANI_CLI) }
                if (eps.isNotEmpty()) eps else createFallbackEpisodes(animeId, source, animeTitle)
            }
        }
    }

    open suspend fun resolveStream(
        episode: EpisodeItem,
        animeTitle: String = "",
        animeAliases: List<String> = emptyList(),
        requestedAudioVariantId: String? = null,
        persistSelection: Boolean = true,
        allowFallback: Boolean = true
    ): PlaybackStream? {
        val effectiveAnimeId = episode.animeId.trim()
        val effectiveVariantId = requestedAudioVariantId?.trim()?.takeIf { it.isNotBlank() }
            ?: (if (effectiveAnimeId.isNotBlank()) getSelectedAudioVariantId(effectiveAnimeId) else "sub")
        val mode = if (!effectiveVariantId.equals("sub", ignoreCase = true)) "dub" else "sub"
        val streamClient = getStreamOkHttpClient()

        fun onStreamResolved(stream: PlaybackStream): PlaybackStream {
            if (effectiveAnimeId.isNotBlank() && stream.availableAudioVariants.isNotEmpty()) {
                discoveredVariantsByAnime[effectiveAnimeId] = stream.availableAudioVariants
            }
            if (persistSelection && !requestedAudioVariantId.isNullOrBlank() && effectiveAnimeId.isNotBlank()) {
                val resolvedVariant = stream.selectedAudioVariant
                val wantsDub = !effectiveVariantId.equals("sub", ignoreCase = true)
                val matchesRequest = if (wantsDub) {
                    resolvedVariant != null && !resolvedVariant.isSub
                } else {
                    resolvedVariant == null || resolvedVariant.isSub
                }
                if (matchesRequest) {
                    setSelectedAudioVariantId(effectiveAnimeId, resolvedVariant?.id ?: effectiveVariantId)
                }
            }
            return stream
        }

        suspend fun resolveFromProvider(provider: AnimeProvider, epId: String): PlaybackStream? {
            return provider.resolveStream(
                episodeId = epId,
                mode = mode,
                requestedAudioVariantId = effectiveVariantId,
                streamClient = streamClient
            )
        }

        when (episode.source) {
            AnimeSource.MIRURO -> {
                val stream = try {
                    resolveFromProvider(resolvedMiruroProvider, episode.id)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (me: com.example.data.anicli.MiruroSearchException) {
                    throw me
                }
                if (stream != null) {
                    return onStreamResolved(stream)
                }
                // Never mask a failed Miruro stream with a sample BigBuckBunny video.
                return null
            }
            AnimeSource.HIANIME, AnimeSource.ANI_CLI -> {
                // Explicit HiAnime/legacy item routing remains available even if HiAnime is
                // toggled off during playback so active sessions and saved items keep working.
                val stream = resolveFromProvider(lazyHiAnimeProvider, episode.id)
                if (stream != null) {
                    return onStreamResolved(stream)
                }
            }
            AnimeSource.ANIMEKO -> {
                // Priority candidate search titles
                val candidates = mutableListOf<String>()
                if (animeTitle.isNotBlank()) candidates.add(animeTitle)
                if (episode.animeTitle.isNotBlank()) candidates.add(episode.animeTitle)
                candidates.addAll(animeAliases)
                candidates.addAll(episode.animeAliases)

                // Clean title: remove parenthesized parts or subtitles e.g. " (胆大党)" or ": Sennen Kessen-hen"
                for (cand in candidates.toList()) {
                    val cleanNoParen = cand.replace(Regex("\\s*\\([^)]*\\)"), "").trim()
                    if (cleanNoParen.isNotBlank() && cleanNoParen != cand) {
                        candidates.add(cleanNoParen)
                    }
                    if (cand.contains(":")) {
                        val prefix = cand.substringBefore(":").trim()
                        if (prefix.isNotBlank()) candidates.add(prefix)
                    }
                }

                val distinctCandidates = candidates.distinct().filter { it.isNotBlank() }
                val epNumNorm = episode.number.trim().trimStart('0')

                // 1. Primary default provider: Miruro (ani-cli v5.2)
                for (cand in distinctCandidates) {
                    val results = try {
                        resolvedMiruroProvider.search(cand)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (me: com.example.data.anicli.MiruroSearchException) {
                        if (me.kind == com.example.data.anicli.MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                            throw me
                        }
                        emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                    val targetId = results.firstOrNull()?.id ?: continue
                    val eps = resolvedMiruroProvider.getEpisodes(targetId)
                    val matchedEp = eps.firstOrNull { it.number.trim().trimStart('0') == epNumNorm }
                        ?: eps.firstOrNull { it.number == episode.number }
                        ?: eps.firstOrNull()
                    if (matchedEp != null) {
                        val stream = resolveFromProvider(resolvedMiruroProvider, matchedEp.id)
                        if (stream != null) {
                            return onStreamResolved(stream)
                        }
                    }
                }

                // 2. Optional secondary fallback: HiAnime ONLY if explicitly enabled by user.
                if (isHiAnimeEnabled()) {
                    for (cand in distinctCandidates) {
                        val results = lazyHiAnimeProvider.search(cand)
                        val targetSlug = results.firstOrNull()?.id ?: continue
                        val eps = lazyHiAnimeProvider.getEpisodes(targetSlug)
                        val matchedEp = eps.firstOrNull { it.number.trim().trimStart('0') == epNumNorm }
                            ?: eps.firstOrNull { it.number == episode.number }
                            ?: eps.firstOrNull()
                        if (matchedEp != null) {
                            val stream = resolveFromProvider(lazyHiAnimeProvider, matchedEp.id)
                            if (stream != null) {
                                return onStreamResolved(stream)
                            }
                        }
                    }
                }
            }
        }

        // Fallback stream if upstream provider is unavailable
        return if (allowFallback) getFallbackStream(episode) else null
    }

    fun getAniCliService(): AniCliService = aniCliService

    open suspend fun inspectStreamQualities(stream: PlaybackStream): List<com.example.download.model.QualityOption> {
        val streamClient = getStreamOkHttpClient()
        return if (streamClient != null) {
            aniCliService.inspectAvailableQualities(stream, streamClient)
        } else {
            aniCliService.inspectAvailableQualities(stream)
        }
    }

    private fun getFallbackStream(episode: EpisodeItem): PlaybackStream {
        return PlaybackStream(
            url = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
            quality = "1080p (HD)",
            headers = emptyMap(),
            subtitles = listOf(
                SubtitleTrack(
                    language = "en",
                    label = "English",
                    url = "https://raw.githubusercontent.com/brenopolanski/html5-video-webvtt-example/master/subtitles/subtitles-en.vtt",
                    isDefault = true
                )
            )
        )
    }

    fun getSavedPosition(
        animeId: String,
        episodeNumber: String,
        episodeId: String = "",
        source: AnimeSource? = null,
        animeTitle: String = ""
    ): Long {
        val progress = findEpisodeProgressInternal(
            animeId = animeId,
            episodeNumber = episodeNumber,
            episodeId = episodeId,
            animeTitle = animeTitle,
            source = source
        )
        if (progress != null) {
            if (progress.isCompleted) return 0L
            return progress.positionMs.coerceAtLeast(0L)
        }

        val normEp = EpisodeNavigationHelper.normalizeEpisodeNumber(episodeNumber)
        val item = _historyFlow.value.firstOrNull {
            it.animeId == animeId &&
                (it.episodeNumber == episodeNumber ||
                    EpisodeNavigationHelper.normalizeEpisodeNumber(it.episodeNumber) == normEp)
        } ?: return 0L

        if (item.isCompleted) return 0L
        return item.positionMs.coerceAtLeast(0L)
    }

    fun getProgressForAnime(
        animeId: String,
        animeTitle: String = "",
        source: AnimeSource? = null
    ): List<EpisodeWatchProgress> {
        val cleanId = animeId.trim()
        val allValues = _episodeProgressFlow.value.values
        val direct = if (cleanId.isNotBlank()) {
            allValues.filter { it.animeId == cleanId }
        } else {
            emptyList()
        }
        if (direct.isNotEmpty() || animeTitle.isBlank() || source == null) {
            return direct
        }
        val titleKey = EpisodeNavigationHelper.normalizeTitleKey(animeTitle)
        if (titleKey.isBlank()) return emptyList()
        return allValues
            .filter { it.source != source && EpisodeNavigationHelper.normalizeTitleKey(it.animeTitle) == titleKey }
            .groupBy { it.normalizedEpisodeNumber.ifBlank { it.stableEpisodeId } }
            .values
            .mapNotNull { group -> group.maxByOrNull { it.lastUpdatedTimestamp } }
    }

    fun getEpisodeProgress(
        animeId: String,
        episode: EpisodeItem,
        animeTitle: String = "",
        source: AnimeSource? = episode.source
    ): EpisodeWatchProgress? {
        val progressList = getProgressForAnime(animeId, animeTitle, source)
        return EpisodeNavigationHelper.findProgressForEpisode(episode, progressList)
    }

    fun resolveContinuation(
        animeId: String,
        episodes: List<EpisodeItem>,
        animeTitle: String = "",
        source: AnimeSource? = null
    ): ContinuationButtonState? {
        val progressList = getProgressForAnime(animeId, animeTitle, source)
        return EpisodeNavigationHelper.resolveContinuationState(
            episodes = episodes,
            progressList = progressList,
            animeId = animeId
        )
    }

    fun cacheAnimeEpisodes(
        animeId: String,
        episodes: List<EpisodeItem>,
        persist: Boolean = true
    ) {
        val cleanId = animeId.trim()
        if (cleanId.isBlank() || episodes.isEmpty()) return
        val normalized = EpisodeNavigationHelper.normalizeChronologicalOrder(episodes, cleanId)
        if (normalized.isEmpty()) return
        _knownEpisodesByAnime[cleanId] = normalized
        if (persist) {
            saveKnownEpisodesCache()
        }
        recomputeContinueWatching()
    }

    fun addToHistory(item: HistoryItem) {
        synchronized(persistenceLock) {
            val cleanAnimeId = item.animeId.trim()
            val normEp = EpisodeNavigationHelper.normalizeEpisodeNumber(item.episodeNumber)
            val now = if (item.timestamp > 0L) item.timestamp else System.currentTimeMillis()
            val current = _historyFlow.value.toMutableList()
            val existingIndex = current.indexOfFirst {
                it.animeId == cleanAnimeId &&
                    (it.episodeNumber == item.episodeNumber ||
                        EpisodeNavigationHelper.normalizeEpisodeNumber(it.episodeNumber) == normEp)
            }
            val finalItem = if (existingIndex >= 0) {
                val existing = current.removeAt(existingIndex)
                item.copy(
                    animeId = cleanAnimeId,
                    timestamp = now,
                    positionMs = if (item.positionMs > 0L) item.positionMs else existing.positionMs,
                    durationMs = if (item.durationMs > 0L) item.durationMs else existing.durationMs,
                    episodeId = if (item.episodeId.isNotBlank()) item.episodeId else existing.episodeId,
                    episodeTitle = if (item.episodeTitle.isNotBlank()) item.episodeTitle else existing.episodeTitle,
                    isCompleted = item.isCompleted || existing.isCompleted
                )
            } else {
                item.copy(animeId = cleanAnimeId, timestamp = now)
            }
            current.add(0, finalItem)
            _historyFlow.value = current.take(50)

            val key = EpisodeNavigationHelper.canonicalEpisodeKey(
                animeId = cleanAnimeId,
                episodeNumber = finalItem.episodeNumber,
                episodeId = finalItem.episodeId
            )
            val progressMap = _episodeProgressFlow.value.toMutableMap()
            val existingProg = progressMap[key]
            val mergedCompleted = finalItem.isCompleted || (existingProg?.isCompleted == true)
            val mergedPosition = if (mergedCompleted && existingProg?.isCompleted == true && finalItem.positionMs == 0L) {
                existingProg.positionMs
            } else if (finalItem.positionMs > 0L || existingProg == null) {
                finalItem.positionMs.coerceAtLeast(0L)
            } else {
                existingProg.positionMs
            }
            val mergedDuration = if (finalItem.durationMs > 0L) {
                finalItem.durationMs
            } else {
                existingProg?.durationMs ?: 0L
            }
            progressMap[key] = EpisodeWatchProgress(
                animeId = cleanAnimeId,
                stableEpisodeId = finalItem.episodeId.ifBlank { existingProg?.stableEpisodeId ?: key },
                episodeNumber = finalItem.episodeNumber,
                normalizedEpisodeNumber = normEp.ifBlank { finalItem.episodeNumber.trim() },
                episodeTitle = finalItem.episodeTitle.ifBlank { existingProg?.episodeTitle.orEmpty() },
                animeTitle = finalItem.title.ifBlank { existingProg?.animeTitle.orEmpty() },
                coverUrl = finalItem.coverUrl.ifBlank { existingProg?.coverUrl.orEmpty() },
                source = finalItem.source,
                positionMs = mergedPosition,
                durationMs = mergedDuration,
                isCompleted = mergedCompleted,
                lastUpdatedTimestamp = now
            )
            _episodeProgressFlow.value = pruneProgressMap(progressMap)

            saveHistory()
            saveEpisodeProgress()
            recomputeContinueWatching()
        }
    }

    fun updateProgress(
        animeId: String,
        episodeNumber: String,
        positionMs: Long,
        durationMs: Long,
        episodeId: String = "",
        allowZeroPosition: Boolean = false
    ) {
        if (animeId.isBlank() || episodeNumber.isBlank()) return
        if (positionMs < 0L) return
        if (positionMs == 0L && !allowZeroPosition) return

        synchronized(persistenceLock) {
            val cleanAnimeId = animeId.trim()
            val normEp = EpisodeNavigationHelper.normalizeEpisodeNumber(episodeNumber)
            val now = System.currentTimeMillis()
            val key = EpisodeNavigationHelper.canonicalEpisodeKey(
                animeId = cleanAnimeId,
                episodeNumber = episodeNumber,
                episodeId = episodeId
            )

            val current = _historyFlow.value.toMutableList()
            val index = current.indexOfFirst {
                it.animeId == cleanAnimeId &&
                    (it.episodeNumber == episodeNumber ||
                        EpisodeNavigationHelper.normalizeEpisodeNumber(it.episodeNumber) == normEp)
            }
            val oldHistory = if (index >= 0) current[index] else null
            if (oldHistory != null) {
                val updatedHistory = oldHistory.copy(
                    positionMs = positionMs,
                    durationMs = if (durationMs > 0L) durationMs else oldHistory.durationMs,
                    episodeId = episodeId.ifBlank { oldHistory.episodeId },
                    timestamp = now
                )
                if (index == 0) {
                    current[0] = updatedHistory
                } else {
                    current.removeAt(index)
                    current.add(0, updatedHistory)
                }
                _historyFlow.value = current
            }

            val progressMap = _episodeProgressFlow.value.toMutableMap()
            val existingProg = progressMap[key] ?: findEpisodeProgressInternal(
                animeId = cleanAnimeId,
                episodeNumber = episodeNumber,
                episodeId = episodeId
            )
            if (existingProg != null || oldHistory != null || cleanAnimeId.isNotBlank()) {
                val resolvedTitle = existingProg?.animeTitle?.ifBlank { oldHistory?.title.orEmpty() }
                    ?: oldHistory?.title.orEmpty()
                val resolvedCover = existingProg?.coverUrl?.ifBlank { oldHistory?.coverUrl.orEmpty() }
                    ?: oldHistory?.coverUrl.orEmpty()
                val resolvedEpTitle = existingProg?.episodeTitle?.ifBlank { oldHistory?.episodeTitle.orEmpty() }
                    ?: oldHistory?.episodeTitle.orEmpty()
                val resolvedDuration = when {
                    durationMs > 0L -> durationMs
                    existingProg != null && existingProg.durationMs > 0L -> existingProg.durationMs
                    else -> oldHistory?.durationMs ?: 0L
                }
                val keepCompleted = existingProg?.isCompleted == true || oldHistory?.isCompleted == true
                progressMap[key] = EpisodeWatchProgress(
                    animeId = cleanAnimeId,
                    stableEpisodeId = episodeId.ifBlank {
                        existingProg?.stableEpisodeId ?: oldHistory?.episodeId ?: key
                    },
                    episodeNumber = existingProg?.episodeNumber?.ifBlank { episodeNumber } ?: episodeNumber,
                    normalizedEpisodeNumber = normEp.ifBlank { episodeNumber.trim() },
                    episodeTitle = resolvedEpTitle,
                    animeTitle = resolvedTitle,
                    coverUrl = resolvedCover,
                    source = existingProg?.source ?: oldHistory?.source ?: AnimeSource.ANIMEKO,
                    positionMs = positionMs.coerceAtLeast(0L),
                    durationMs = resolvedDuration,
                    isCompleted = keepCompleted,
                    lastUpdatedTimestamp = now
                )
                _episodeProgressFlow.value = pruneProgressMap(progressMap)
            }

            saveHistory()
            saveEpisodeProgress()
            recomputeContinueWatching()
        }
    }

    /**
     * Marks a specific episode as genuinely completed upon Media3 `Player.STATE_ENDED`.
     * Never inferred from casual seeking near the end.
     */
    fun markEpisodeCompleted(
        animeId: String,
        episodeNumber: String,
        durationMs: Long,
        episodeId: String = "",
        title: String = "",
        coverUrl: String = "",
        source: AnimeSource = AnimeSource.ANIMEKO,
        episodeTitle: String = ""
    ) {
        if (animeId.isBlank() || episodeNumber.isBlank()) return
        synchronized(persistenceLock) {
            val cleanAnimeId = animeId.trim()
            val normEp = EpisodeNavigationHelper.normalizeEpisodeNumber(episodeNumber)
            val now = System.currentTimeMillis()
            val key = EpisodeNavigationHelper.canonicalEpisodeKey(
                animeId = cleanAnimeId,
                episodeNumber = episodeNumber,
                episodeId = episodeId
            )

            val progressMap = _episodeProgressFlow.value.toMutableMap()
            val existingProg = progressMap[key] ?: findEpisodeProgressInternal(
                animeId = cleanAnimeId,
                episodeNumber = episodeNumber,
                episodeId = episodeId
            )

            val current = _historyFlow.value.toMutableList()
            val index = current.indexOfFirst {
                it.animeId == cleanAnimeId &&
                    (it.episodeNumber == episodeNumber ||
                        EpisodeNavigationHelper.normalizeEpisodeNumber(it.episodeNumber) == normEp)
            }
            val oldHistory = if (index >= 0) current.removeAt(index) else null

            val resolvedDuration = when {
                durationMs > 0L -> durationMs
                existingProg != null && existingProg.durationMs > 0L -> existingProg.durationMs
                else -> oldHistory?.durationMs ?: 0L
            }
            val finalPos = if (resolvedDuration > 0L) {
                resolvedDuration
            } else {
                existingProg?.positionMs ?: oldHistory?.positionMs ?: 0L
            }
            val resolvedTitle = title.ifBlank {
                existingProg?.animeTitle?.ifBlank { oldHistory?.title.orEmpty() }
                    ?: oldHistory?.title.orEmpty()
            }
            val resolvedCover = coverUrl.ifBlank {
                existingProg?.coverUrl?.ifBlank { oldHistory?.coverUrl.orEmpty() }
                    ?: oldHistory?.coverUrl.orEmpty()
            }
            val resolvedEpTitle = episodeTitle.ifBlank {
                existingProg?.episodeTitle?.ifBlank { oldHistory?.episodeTitle.orEmpty() }
                    ?: oldHistory?.episodeTitle.orEmpty()
            }
            val resolvedEpId = episodeId.ifBlank {
                existingProg?.stableEpisodeId ?: oldHistory?.episodeId ?: key
            }
            val resolvedSource = existingProg?.source ?: oldHistory?.source ?: source

            val completedHistory = HistoryItem(
                animeId = cleanAnimeId,
                title = resolvedTitle,
                coverUrl = resolvedCover,
                episodeNumber = existingProg?.episodeNumber?.ifBlank { episodeNumber } ?: episodeNumber,
                source = resolvedSource,
                timestamp = now,
                positionMs = finalPos,
                durationMs = resolvedDuration,
                episodeId = resolvedEpId,
                episodeTitle = resolvedEpTitle,
                isCompleted = true
            )
            current.add(0, completedHistory)
            _historyFlow.value = current.take(50)

            progressMap[key] = EpisodeWatchProgress(
                animeId = cleanAnimeId,
                stableEpisodeId = resolvedEpId,
                episodeNumber = completedHistory.episodeNumber,
                normalizedEpisodeNumber = normEp.ifBlank { episodeNumber.trim() },
                episodeTitle = resolvedEpTitle,
                animeTitle = resolvedTitle,
                coverUrl = resolvedCover,
                source = resolvedSource,
                positionMs = finalPos,
                durationMs = resolvedDuration,
                isCompleted = true,
                lastUpdatedTimestamp = now
            )
            _episodeProgressFlow.value = pruneProgressMap(progressMap)

            saveHistory()
            saveEpisodeProgress()
            recomputeContinueWatching()
        }
    }

    private fun findEpisodeProgressInternal(
        animeId: String,
        episodeNumber: String,
        episodeId: String = "",
        animeTitle: String = "",
        source: AnimeSource? = null
    ): EpisodeWatchProgress? {
        val candidates = getProgressForAnime(animeId, animeTitle, source)
        if (candidates.isEmpty()) return null
        val normEp = EpisodeNavigationHelper.normalizeEpisodeNumber(episodeNumber)
        if (episodeId.isNotBlank()) {
            val byId = candidates.firstOrNull { prog ->
                prog.stableEpisodeId == episodeId &&
                    (normEp.isBlank() || prog.normalizedEpisodeNumber == normEp)
            }
            if (byId != null) return byId
        }
        if (normEp.isNotBlank()) {
            return candidates.firstOrNull { it.normalizedEpisodeNumber == normEp }
        }
        return null
    }

    private fun pruneProgressMap(
        map: MutableMap<String, EpisodeWatchProgress>
    ): Map<String, EpisodeWatchProgress> {
        if (map.size <= MAX_EPISODE_PROGRESS_RECORDS) return map.toMap()
        val sortedKeysToDrop = map.entries
            .sortedBy { it.value.lastUpdatedTimestamp }
            .take(map.size - MAX_EPISODE_PROGRESS_RECORDS)
            .map { it.key }
        sortedKeysToDrop.forEach { map.remove(it) }
        return map.toMap()
    }

    private fun recomputeContinueWatching() {
        val allProgress = _episodeProgressFlow.value.values
        if (allProgress.isEmpty()) {
            _continueWatchingFlow.value = emptyList()
            return
        }
        val grouped = allProgress
            .filter { it.animeId.isNotBlank() }
            .groupBy { it.animeId }

        val entries = grouped.mapNotNull { (animeId, records) ->
            val latest = records.maxByOrNull { it.lastUpdatedTimestamp } ?: return@mapNotNull null
            val displayTitle = records.firstOrNull { it.animeTitle.isNotBlank() }?.animeTitle ?: latest.animeTitle
            val displayCover = records.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl ?: latest.coverUrl
            val cachedEpisodes = _knownEpisodesByAnime[animeId].orEmpty()

            if (cachedEpisodes.isNotEmpty()) {
                val decision = EpisodeNavigationHelper.resolveContinuationState(
                    episodes = cachedEpisodes,
                    progressList = records,
                    animeId = animeId
                )
                when (decision) {
                    is ContinuationButtonState.ResumeUnfinished -> {
                        val matchedProg = EpisodeNavigationHelper.findProgressForEpisode(decision.episode, records)
                        ContinueWatchingEntry(
                            animeId = animeId,
                            title = displayTitle,
                            coverUrl = displayCover,
                            source = latest.source,
                            displayEpisodeNumber = decision.episode.number,
                            displayEpisodeTitle = decision.episode.title,
                            isNextEpisodeAfterCompletion = false,
                            isAllCompleted = false,
                            resumePositionMs = decision.resumePositionMs,
                            durationMs = matchedProg?.durationMs ?: 0L,
                            progressFraction = matchedProg?.progressFraction ?: 0f,
                            lastUpdatedTimestamp = latest.lastUpdatedTimestamp
                        )
                    }
                    is ContinuationButtonState.NextAfterCompleted -> {
                        ContinueWatchingEntry(
                            animeId = animeId,
                            title = displayTitle,
                            coverUrl = displayCover,
                            source = latest.source,
                            displayEpisodeNumber = decision.episode.number,
                            displayEpisodeTitle = decision.episode.title,
                            isNextEpisodeAfterCompletion = true,
                            isAllCompleted = false,
                            resumePositionMs = 0L,
                            durationMs = 0L,
                            progressFraction = 0f,
                            lastUpdatedTimestamp = latest.lastUpdatedTimestamp
                        )
                    }
                    is ContinuationButtonState.RewatchCompleted -> {
                        ContinueWatchingEntry(
                            animeId = animeId,
                            title = displayTitle,
                            coverUrl = displayCover,
                            source = latest.source,
                            displayEpisodeNumber = decision.lastCompletedEpisodeNumber,
                            displayEpisodeTitle = latest.episodeTitle,
                            isNextEpisodeAfterCompletion = false,
                            isAllCompleted = true,
                            resumePositionMs = 0L,
                            durationMs = latest.durationMs,
                            progressFraction = 1f,
                            lastUpdatedTimestamp = latest.lastUpdatedTimestamp
                        )
                    }
                    is ContinuationButtonState.InitialStart, null -> {
                        ContinueWatchingEntry(
                            animeId = animeId,
                            title = displayTitle,
                            coverUrl = displayCover,
                            source = latest.source,
                            displayEpisodeNumber = latest.episodeNumber,
                            displayEpisodeTitle = latest.episodeTitle,
                            isNextEpisodeAfterCompletion = false,
                            isAllCompleted = latest.isCompleted,
                            resumePositionMs = if (latest.isCompleted) 0L else latest.positionMs,
                            durationMs = latest.durationMs,
                            progressFraction = latest.progressFraction,
                            lastUpdatedTimestamp = latest.lastUpdatedTimestamp
                        )
                    }
                }
            } else {
                ContinueWatchingEntry(
                    animeId = animeId,
                    title = displayTitle,
                    coverUrl = displayCover,
                    source = latest.source,
                    displayEpisodeNumber = latest.episodeNumber,
                    displayEpisodeTitle = latest.episodeTitle,
                    isNextEpisodeAfterCompletion = false,
                    isAllCompleted = latest.isCompleted,
                    resumePositionMs = if (latest.isCompleted) 0L else latest.positionMs,
                    durationMs = latest.durationMs,
                    progressFraction = latest.progressFraction,
                    lastUpdatedTimestamp = latest.lastUpdatedTimestamp
                )
            }
        }.sortedByDescending { it.lastUpdatedTimestamp }

        _continueWatchingFlow.value = entries
    }

    private fun saveHistory() {
        val ctx = context ?: return
        try {
            val jsonArray = JSONArray()
            _historyFlow.value.forEach { item ->
                val obj = JSONObject().apply {
                    put("animeId", item.animeId)
                    put("title", item.title)
                    put("coverUrl", item.coverUrl)
                    put("episodeNumber", item.episodeNumber)
                    put("source", item.source.name)
                    put("timestamp", item.timestamp)
                    put("positionMs", item.positionMs)
                    put("durationMs", item.durationMs)
                    put("episodeId", item.episodeId)
                    put("episodeTitle", item.episodeTitle)
                    put("isCompleted", item.isCompleted)
                }
                jsonArray.put(obj)
            }
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_CONTINUE_WATCHING, jsonArray.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun saveEpisodeProgress() {
        val ctx = context ?: return
        try {
            val jsonArray = JSONArray()
            _episodeProgressFlow.value.values.forEach { prog ->
                val obj = JSONObject().apply {
                    put("animeId", prog.animeId)
                    put("stableEpisodeId", prog.stableEpisodeId)
                    put("episodeNumber", prog.episodeNumber)
                    put("normalizedEpisodeNumber", prog.normalizedEpisodeNumber)
                    put("episodeTitle", prog.episodeTitle)
                    put("animeTitle", prog.animeTitle)
                    put("coverUrl", prog.coverUrl)
                    put("source", prog.source.name)
                    put("positionMs", prog.positionMs)
                    put("durationMs", prog.durationMs)
                    put("isCompleted", prog.isCompleted)
                    put("lastUpdatedTimestamp", prog.lastUpdatedTimestamp)
                }
                jsonArray.put(obj)
            }
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_EPISODE_PROGRESS, jsonArray.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun saveKnownEpisodesCache() {
        val ctx = context ?: return
        try {
            val root = JSONObject()
            _knownEpisodesByAnime.entries.take(100).forEach { (animeId, episodes) ->
                val arr = JSONArray()
                episodes.forEach { ep ->
                    arr.put(JSONObject().apply {
                        put("id", ep.id)
                        put("number", ep.number)
                        put("title", ep.title)
                        put("source", ep.source.name)
                    })
                }
                root.put(animeId, arr)
            }
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_KNOWN_EPISODES, root.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun loadHistory() {
        val ctx = context ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // 1. Load known episode cache if present
        try {
            val knownJson = prefs.getString(KEY_KNOWN_EPISODES, null)
            if (!knownJson.isNullOrBlank()) {
                val root = JSONObject(knownJson)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val animeId = keys.next()
                    val arr = root.optJSONArray(animeId) ?: continue
                    val list = mutableListOf<EpisodeItem>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val srcStr = o.optString("source", AnimeSource.ANIMEKO.name)
                        val src = AnimeSource.fromStoredName(srcStr)
                        list.add(
                            EpisodeItem(
                                id = o.optString("id", ""),
                                number = o.optString("number", ""),
                                title = o.optString("title", ""),
                                source = src,
                                animeId = animeId
                            )
                        )
                    }
                    if (list.isNotEmpty()) {
                        _knownEpisodesByAnime[animeId] = EpisodeNavigationHelper.normalizeChronologicalOrder(list, animeId)
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 2. Load legacy continue watching history non-destructively
        val legacyHistoryList = mutableListOf<HistoryItem>()
        try {
            val jsonStr = prefs.getString(KEY_CONTINUE_WATCHING, null)
            if (!jsonStr.isNullOrBlank()) {
                val array = JSONArray(jsonStr)
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val animeId = obj.optString("animeId", "").trim()
                    if (animeId.isBlank()) continue
                    val title = obj.optString("title", "")
                    val coverUrl = obj.optString("coverUrl", "")
                    val episodeNumber = obj.optString("episodeNumber", "1")
                    val sourceStr = obj.optString("source", AnimeSource.ANIMEKO.name)
                    val source = AnimeSource.fromStoredName(sourceStr)
                    val timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                    val positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L)
                    val durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L)
                    val episodeId = obj.optString("episodeId", "")
                    val episodeTitle = obj.optString("episodeTitle", "")
                    val isCompleted = if (obj.has("isCompleted")) {
                        obj.optBoolean("isCompleted", false)
                    } else {
                        // Legacy upgrade: respect prior within-5s completion inference for already-saved records only
                        durationMs > 0L && positionMs >= (durationMs - 5000L).coerceAtLeast(0L)
                    }

                    legacyHistoryList.add(
                        HistoryItem(
                            animeId = animeId,
                            title = title,
                            coverUrl = coverUrl,
                            episodeNumber = episodeNumber,
                            source = source,
                            timestamp = timestamp,
                            positionMs = positionMs,
                            durationMs = durationMs,
                            episodeId = episodeId,
                            episodeTitle = episodeTitle,
                            isCompleted = isCompleted
                        )
                    )
                }
                _historyFlow.value = legacyHistoryList
            }
        } catch (_: Exception) {
            // Gracefully handle corrupted saved data
        }

        // 3. Load dedicated per-episode progress records and backfill any un-migrated legacy entries
        val progressMap = linkedMapOf<String, EpisodeWatchProgress>()
        var backfilledLegacy = false
        try {
            val progJson = prefs.getString(KEY_EPISODE_PROGRESS, null)
            if (!progJson.isNullOrBlank()) {
                val arr = JSONArray(progJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val animeId = obj.optString("animeId", "").trim()
                    val episodeNumber = obj.optString("episodeNumber", "")
                    if (animeId.isBlank() || episodeNumber.isBlank()) continue
                    val stableEpId = obj.optString("stableEpisodeId", "")
                    val normEp = obj.optString(
                        "normalizedEpisodeNumber",
                        EpisodeNavigationHelper.normalizeEpisodeNumber(episodeNumber)
                    )
                    val srcStr = obj.optString("source", AnimeSource.ANIMEKO.name)
                    val source = AnimeSource.fromStoredName(srcStr)
                    val key = EpisodeNavigationHelper.canonicalEpisodeKey(animeId, episodeNumber, stableEpId)
                    progressMap[key] = EpisodeWatchProgress(
                        animeId = animeId,
                        stableEpisodeId = stableEpId.ifBlank { key },
                        episodeNumber = episodeNumber,
                        normalizedEpisodeNumber = normEp.ifBlank { episodeNumber.trim() },
                        episodeTitle = obj.optString("episodeTitle", ""),
                        animeTitle = obj.optString("animeTitle", ""),
                        coverUrl = obj.optString("coverUrl", ""),
                        source = source,
                        positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                        durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                        isCompleted = obj.optBoolean("isCompleted", false),
                        lastUpdatedTimestamp = obj.optLong("lastUpdatedTimestamp", 0L)
                    )
                }
            }
        } catch (_: Exception) {
        }

        legacyHistoryList.forEach { legacy ->
            val key = EpisodeNavigationHelper.canonicalEpisodeKey(
                animeId = legacy.animeId,
                episodeNumber = legacy.episodeNumber,
                episodeId = legacy.episodeId
            )
            if (!progressMap.containsKey(key)) {
                val normEp = EpisodeNavigationHelper.normalizeEpisodeNumber(legacy.episodeNumber)
                progressMap[key] = EpisodeWatchProgress(
                    animeId = legacy.animeId,
                    stableEpisodeId = legacy.episodeId.ifBlank { key },
                    episodeNumber = legacy.episodeNumber,
                    normalizedEpisodeNumber = normEp.ifBlank { legacy.episodeNumber.trim() },
                    episodeTitle = legacy.episodeTitle,
                    animeTitle = legacy.title,
                    coverUrl = legacy.coverUrl,
                    source = legacy.source,
                    positionMs = legacy.positionMs,
                    durationMs = legacy.durationMs,
                    isCompleted = legacy.isCompleted,
                    lastUpdatedTimestamp = legacy.timestamp
                )
                backfilledLegacy = true
            }
        }

        _episodeProgressFlow.value = progressMap
        if (backfilledLegacy) {
            saveEpisodeProgress()
        }
        recomputeContinueWatching()
    }

    private fun createFallbackEpisodes(
        animeId: String,
        source: AnimeSource,
        animeTitle: String = ""
    ): List<EpisodeItem> {
        return (1..12).map { epNum ->
            EpisodeItem(
                id = "${animeId}_$epNum",
                number = epNum.toString(),
                title = "Episode $epNum",
                source = source,
                animeId = animeId,
                animeTitle = animeTitle
            )
        }
    }

    private fun String.capitalizeWords(): String = split(" ").joinToString(" ") { word ->
        word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

    companion object {
        private const val PREFS_NAME = "animeko_settings"
        private const val KEY_CONTINUE_WATCHING = "continue_watching_history"
        private const val KEY_EPISODE_PROGRESS = "episode_watch_progress_v1"
        private const val KEY_KNOWN_EPISODES = "known_episodes_v1"
        private const val KEY_SELECTED_AUDIO_PREFIX = "selected_audio_variant_"
        private const val MAX_EPISODE_PROGRESS_RECORDS = 2000
    }
}
