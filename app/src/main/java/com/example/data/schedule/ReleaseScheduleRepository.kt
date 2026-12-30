package com.example.data.schedule

import android.content.Context
import com.example.data.bangumi.BangumiService
import com.example.data.database.AniCoreDatabase
import com.example.data.models.AiringStatus
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeReleaseSchedule
import com.example.data.models.AnimeSource
import com.example.data.models.SchedulePrecision
import com.example.data.models.ScheduledEpisodeEntry
import com.example.data.models.TrackedCalendarEntry
import com.example.data.schedule.database.TrackedCalendarAnimeDao
import com.example.data.schedule.database.TrackedCalendarAnimeEntity
import com.example.network.AniCoreNetworkManager
import com.example.network.TrafficPurpose
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

data class ScheduleRefreshSummary(
    val lastAttemptUtcMillis: Long = 0L,
    val lastSuccessUtcMillis: Long = 0L,
    val isRefreshing: Boolean = false,
    val hasNetworkError: Boolean = false,
    val errorMessage: String? = null,
    val hasCachedFallback: Boolean = false
)

/**
 * Manages the user's independent Release Calendar tracking collection (backed by Room's
 * [TrackedCalendarAnimeDao]) and resolves verified airing schedules / countdowns without
 * coupling to Favorites, custom Watchlists, or Watch History.
 */
class ReleaseScheduleRepository(
    context: Context,
    private val trackedDao: TrackedCalendarAnimeDao = AniCoreDatabase.getInstance(context).trackedCalendarAnimeDao(),
    private val aniListService: AniListScheduleService = AniListScheduleService(
        clientProvider = {
            AniCoreNetworkManager.getInstance(context.applicationContext)
                .getOkHttpClient(TrafficPurpose.PROVIDER)
        }
    ),
    private val bangumiService: BangumiService = BangumiService(
        clientProvider = {
            AniCoreNetworkManager.getInstance(context.applicationContext)
                .getOkHttpClient(TrafficPurpose.PROVIDER)
        }
    ),
    private val clockUtcMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _schedulesFlow = MutableStateFlow<Map<String, AnimeReleaseSchedule>>(emptyMap())
    val schedulesFlow: StateFlow<Map<String, AnimeReleaseSchedule>> = _schedulesFlow.asStateFlow()

    private val _refreshSummaryFlow = MutableStateFlow(ScheduleRefreshSummary())
    val refreshSummaryFlow: StateFlow<ScheduleRefreshSummary> = _refreshSummaryFlow.asStateFlow()

    private val _trackedMutationTick = MutableStateFlow(0L)

    /**
     * Reactive stream of exclusively user-tracked Release Calendar entries combined with
     * resolved schedule metadata. Never automatically populated from Favorites or Watchlists.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val trackedEntriesFlow: Flow<List<TrackedCalendarEntry>> = combine(
        merge(
            trackedDao.observeAll(),
            _trackedMutationTick.mapLatest { trackedDao.getAllOnce() }
        ).distinctUntilChanged(),
        _schedulesFlow
    ) { entities, schedules ->
        entities.map { entity ->
            TrackedCalendarEntry(
                anime = entity.toAnimeItem(),
                addedAtUtcMillis = entity.addedAtUtcMillis,
                schedule = schedules[entity.animeId]
            )
        }
    }

    init {
        loadCachedSchedules()
    }

    fun reloadFromStorage() {
        loadCachedSchedules()
        _trackedMutationTick.update { it + 1 }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeIsTracked(animeId: String): Flow<Boolean> {
        val cleanId = animeId.trim()
        if (cleanId.isBlank()) return flowOf(false)
        return merge(
            trackedDao.observeIsTracked(cleanId),
            _trackedMutationTick.mapLatest { trackedDao.getById(cleanId) != null }
        ).distinctUntilChanged()
    }

    suspend fun getTrackedAnimeOnce(): List<TrackedCalendarEntry> {
        val entities = trackedDao.getAllOnce()
        val schedules = _schedulesFlow.value
        return entities.map { entity ->
            TrackedCalendarEntry(
                anime = entity.toAnimeItem(),
                addedAtUtcMillis = entity.addedAtUtcMillis,
                schedule = schedules[entity.animeId]
            )
        }
    }

    /**
     * Adds [anime] explicitly to Release Calendar tracking.
     * Prevents duplicates via primary-key conflict ignore.
     * @return true if newly added, false if invalid ID or already tracked.
     */
    suspend fun addToCalendar(anime: AnimeItem): Boolean {
        val cleanId = anime.id.trim()
        if (cleanId.isBlank()) return false

        val entity = TrackedCalendarAnimeEntity.fromAnimeItem(
            anime = anime,
            addedAtUtcMillis = clockUtcMillis()
        )
        val rowId = trackedDao.insertIfAbsent(entity)
        if (rowId == -1L) {
            // Already tracked; enrich any previously missing metadata without duplicating or resetting addedAt
            val existing = trackedDao.getById(cleanId)
            if (existing != null) {
                val merged = existing.mergeMissingMetadataFrom(anime)
                if (merged != existing) {
                    trackedDao.update(merged)
                    _trackedMutationTick.update { it + 1 }
                }
            }
            return false
        }
        _trackedMutationTick.update { it + 1 }
        return true
    }

    /**
     * Removes [animeId] strictly from Release Calendar tracking.
     * Never deletes Favorites, Watchlist entries, Continue Watching, or Downloads.
     */
    suspend fun removeFromCalendar(animeId: String): Boolean {
        val cleanId = animeId.trim()
        if (cleanId.isBlank()) return false
        val removed = trackedDao.deleteById(cleanId) > 0
        if (removed) {
            _trackedMutationTick.update { it + 1 }
        }
        return removed
    }

    /**
     * Enriches tracked entry metadata (e.g. aliases or English title fetched on DetailScreen)
     * only if the user already tracks this anime in Release Calendar.
     */
    suspend fun updateMetadataIfTracked(anime: AnimeItem) {
        val cleanId = anime.id.trim()
        if (cleanId.isBlank()) return
        val existing = trackedDao.getById(cleanId) ?: return
        val merged = existing.mergeMissingMetadataFrom(anime)
        if (merged != existing) {
            trackedDao.update(merged)
            _trackedMutationTick.update { it + 1 }
        }
    }

    suspend fun refreshTrackedSchedules(forceRefresh: Boolean = true): ScheduleRefreshSummary {
        val tracked = getTrackedAnimeOnce()
        val now = clockUtcMillis()

        if (tracked.isEmpty()) {
            val summary = ScheduleRefreshSummary(
                lastAttemptUtcMillis = now,
                lastSuccessUtcMillis = _refreshSummaryFlow.value.lastSuccessUtcMillis,
                isRefreshing = false,
                hasNetworkError = false,
                errorMessage = null,
                hasCachedFallback = false
            )
            _refreshSummaryFlow.value = summary
            return summary
        }

        val itemsToFetch = if (forceRefresh) {
            tracked.map { it.anime }
        } else {
            tracked.mapNotNull { entry ->
                val cached = entry.schedule
                val isStale = cached == null || (now - cached.fetchedAtUtcMillis) > CACHE_TTL_MS
                if (isStale) entry.anime else null
            }
        }

        if (itemsToFetch.isEmpty()) {
            return _refreshSummaryFlow.value.copy(isRefreshing = false)
        }

        _refreshSummaryFlow.value = _refreshSummaryFlow.value.copy(
            isRefreshing = true,
            lastAttemptUtcMillis = now
        )

        val semaphore = Semaphore(4)
        val results = coroutineScope {
            itemsToFetch.map { anime ->
                async {
                    semaphore.withPermit {
                        anime to resolveSingleAnime(anime, now)
                    }
                }
            }.awaitAll()
        }

        val currentMap = _schedulesFlow.value.toMutableMap()
        var networkErrorCount = 0
        var lastErrorMsg: String? = null
        var anyFreshSuccess = false
        var anyCachedFallback = false

        results.forEach { (anime, resolution) ->
            when (resolution) {
                is SingleResolution.Fresh -> {
                    currentMap[anime.id] = resolution.schedule
                    anyFreshSuccess = true
                }
                is SingleResolution.Failed -> {
                    networkErrorCount++
                    lastErrorMsg = resolution.message
                    val existing = currentMap[anime.id]
                    if (existing != null) {
                        currentMap[anime.id] = existing.copy(isFromCache = true)
                        anyCachedFallback = true
                    }
                }
            }
        }

        _schedulesFlow.value = currentMap

        val allFailed = networkErrorCount == results.size && results.isNotEmpty()
        val partialFailure = networkErrorCount > 0 && !allFailed
        val finishNow = clockUtcMillis()
        val updatedLastSuccess = if (anyFreshSuccess) finishNow else _refreshSummaryFlow.value.lastSuccessUtcMillis

        persistSchedules(currentMap, updatedLastSuccess)

        val summary = ScheduleRefreshSummary(
            lastAttemptUtcMillis = finishNow,
            lastSuccessUtcMillis = updatedLastSuccess,
            isRefreshing = false,
            hasNetworkError = networkErrorCount > 0,
            errorMessage = when {
                allFailed -> lastErrorMsg ?: "Unable to reach schedule sources"
                partialFailure -> "Some schedules couldn't refresh ($networkErrorCount/${results.size})"
                else -> null
            },
            hasCachedFallback = anyCachedFallback || (networkErrorCount > 0 && currentMap.values.any { it.isFromCache })
        )
        _refreshSummaryFlow.value = summary
        return summary
    }

    suspend fun refreshSingleAnimeSchedule(anime: AnimeItem, forceRefresh: Boolean = false): AnimeReleaseSchedule? {
        val now = clockUtcMillis()
        val existing = _schedulesFlow.value[anime.id]
        if (!forceRefresh && existing != null && (now - existing.fetchedAtUtcMillis) <= CACHE_TTL_MS) {
            return existing
        }

        return when (val resolved = resolveSingleAnime(anime, now)) {
            is SingleResolution.Fresh -> {
                val updated = _schedulesFlow.value.toMutableMap()
                updated[anime.id] = resolved.schedule
                _schedulesFlow.value = updated
                persistSchedules(updated, _refreshSummaryFlow.value.lastSuccessUtcMillis)
                resolved.schedule
            }
            is SingleResolution.Failed -> {
                if (existing != null) {
                    val cachedCopy = existing.copy(isFromCache = true)
                    val updated = _schedulesFlow.value.toMutableMap()
                    updated[anime.id] = cachedCopy
                    _schedulesFlow.value = updated
                    cachedCopy
                } else {
                    null
                }
            }
        }
    }

    private sealed class SingleResolution {
        data class Fresh(val schedule: AnimeReleaseSchedule) : SingleResolution()
        data class Failed(val message: String) : SingleResolution()
    }

    private suspend fun resolveSingleAnime(anime: AnimeItem, nowUtcMillis: Long): SingleResolution {
        val aniListResult = aniListService.fetchScheduleForAnime(anime, nowUtcMillis)
        when (aniListResult) {
            is ScheduleFetchResult.Success -> {
                val schedule = aniListResult.schedule
                if (schedule.precision == SchedulePrecision.EXACT_UTC_INSTANT ||
                    schedule.precision == SchedulePrecision.DATE_ONLY_NO_TIME
                ) {
                    return SingleResolution.Fresh(schedule)
                }
                if (anime.source == AnimeSource.ANIMEKO && schedule.airingStatus != AiringStatus.FINISHED) {
                    val bgm = bangumiService.getSubjectScheduleDateOnly(
                        subjectId = anime.numericId.ifBlank { anime.id },
                        title = anime.title,
                        nowUtcMillis = nowUtcMillis
                    )
                    if (bgm is ScheduleFetchResult.Success &&
                        bgm.schedule.precision == SchedulePrecision.DATE_ONLY_NO_TIME
                    ) {
                        return SingleResolution.Fresh(bgm.schedule)
                    }
                }
                return SingleResolution.Fresh(schedule)
            }
            is ScheduleFetchResult.NotMatched -> {
                if (anime.source == AnimeSource.ANIMEKO || anime.numericId.isNotBlank()) {
                    val bgmResult = bangumiService.getSubjectScheduleDateOnly(
                        subjectId = anime.numericId.ifBlank { anime.id },
                        title = anime.title,
                        nowUtcMillis = nowUtcMillis
                    )
                    when (bgmResult) {
                        is ScheduleFetchResult.Success -> return SingleResolution.Fresh(bgmResult.schedule)
                        is ScheduleFetchResult.NetworkError -> return SingleResolution.Failed(bgmResult.message)
                        is ScheduleFetchResult.NotMatched -> Unit
                    }
                }
                return SingleResolution.Fresh(
                    AnimeReleaseSchedule(
                        animeId = anime.id,
                        matchedTitle = anime.title,
                        airingStatus = AiringStatus.UNKNOWN,
                        precision = SchedulePrecision.UNAVAILABLE,
                        sourceName = "AniList",
                        fetchedAtUtcMillis = nowUtcMillis,
                        isFromCache = false,
                        statusNote = "Schedule not available"
                    )
                )
            }
            is ScheduleFetchResult.NetworkError -> {
                if (anime.source == AnimeSource.ANIMEKO || anime.numericId.isNotBlank()) {
                    val bgmResult = bangumiService.getSubjectScheduleDateOnly(
                        subjectId = anime.numericId.ifBlank { anime.id },
                        title = anime.title,
                        nowUtcMillis = nowUtcMillis
                    )
                    if (bgmResult is ScheduleFetchResult.Success) {
                        return SingleResolution.Fresh(bgmResult.schedule)
                    }
                }
                return SingleResolution.Failed(aniListResult.message)
            }
        }
    }

    private fun loadCachedSchedules() {
        try {
            if (prefs.contains(LEGACY_KEY_EXCLUDED_IDS)) {
                prefs.edit().remove(LEGACY_KEY_EXCLUDED_IDS).apply()
            }
            val cacheJson = prefs.getString(KEY_SCHEDULES_CACHE, null)
            if (!cacheJson.isNullOrBlank()) {
                val arr = JSONArray(cacheJson)
                val map = linkedMapOf<String, AnimeReleaseSchedule>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val schedule = deserializeSchedule(obj) ?: continue
                    map[schedule.animeId] = schedule
                }
                _schedulesFlow.value = map
            }
            val lastSuccess = prefs.getLong(KEY_LAST_SUCCESS_UTC, 0L)
            if (lastSuccess > 0L) {
                _refreshSummaryFlow.value = _refreshSummaryFlow.value.copy(
                    lastSuccessUtcMillis = lastSuccess
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun persistSchedules(
        map: Map<String, AnimeReleaseSchedule>,
        lastSuccessUtcMillis: Long
    ) {
        try {
            val arr = JSONArray()
            map.values.forEach { schedule ->
                arr.put(serializeSchedule(schedule))
            }
            val editor = prefs.edit().putString(KEY_SCHEDULES_CACHE, arr.toString())
            if (lastSuccessUtcMillis > 0L) {
                editor.putLong(KEY_LAST_SUCCESS_UTC, lastSuccessUtcMillis)
            }
            editor.apply()
        } catch (_: Exception) {
        }
    }

    private fun serializeSchedule(s: AnimeReleaseSchedule): JSONObject {
        val nodesArr = JSONArray()
        s.scheduleNodes.forEach { n ->
            nodesArr.put(JSONObject().apply {
                put("episodeNumber", n.episodeNumber)
                if (n.airingAtUtcMillis != null) put("airingAtUtcMillis", n.airingAtUtcMillis)
                if (n.localDateIso != null) put("localDateIso", n.localDateIso)
                put("precision", n.precision.name)
            })
        }
        return JSONObject().apply {
            put("animeId", s.animeId)
            put("matchedTitle", s.matchedTitle)
            put("airingStatus", s.airingStatus.name)
            if (s.nextEpisodeNumber != null) put("nextEpisodeNumber", s.nextEpisodeNumber)
            if (s.nextAiringAtUtcMillis != null) put("nextAiringAtUtcMillis", s.nextAiringAtUtcMillis)
            if (s.nextLocalDateIso != null) put("nextLocalDateIso", s.nextLocalDateIso)
            if (s.totalEpisodes != null) put("totalEpisodes", s.totalEpisodes)
            put("precision", s.precision.name)
            put("scheduleNodes", nodesArr)
            put("sourceName", s.sourceName)
            put("fetchedAtUtcMillis", s.fetchedAtUtcMillis)
            put("statusNote", s.statusNote)
        }
    }

    private fun deserializeSchedule(obj: JSONObject): AnimeReleaseSchedule? {
        val animeId = obj.optString("animeId", "")
        if (animeId.isBlank()) return null

        val status = try {
            AiringStatus.valueOf(obj.optString("airingStatus", AiringStatus.UNKNOWN.name))
        } catch (_: Exception) {
            AiringStatus.UNKNOWN
        }
        val precision = try {
            SchedulePrecision.valueOf(obj.optString("precision", SchedulePrecision.UNAVAILABLE.name))
        } catch (_: Exception) {
            SchedulePrecision.UNAVAILABLE
        }

        val nodes = mutableListOf<ScheduledEpisodeEntry>()
        val nodesArr = obj.optJSONArray("scheduleNodes")
        if (nodesArr != null) {
            for (i in 0 until nodesArr.length()) {
                val nObj = nodesArr.optJSONObject(i) ?: continue
                val epNum = nObj.optInt("episodeNumber", -1)
                if (epNum <= 0) continue
                val nPrecision = try {
                    SchedulePrecision.valueOf(nObj.optString("precision", SchedulePrecision.UNAVAILABLE.name))
                } catch (_: Exception) {
                    SchedulePrecision.UNAVAILABLE
                }
                nodes.add(
                    ScheduledEpisodeEntry(
                        episodeNumber = epNum,
                        airingAtUtcMillis = if (nObj.has("airingAtUtcMillis")) nObj.optLong("airingAtUtcMillis") else null,
                        localDateIso = if (nObj.has("localDateIso")) nObj.optString("localDateIso") else null,
                        precision = nPrecision
                    )
                )
            }
        }

        return AnimeReleaseSchedule(
            animeId = animeId,
            matchedTitle = obj.optString("matchedTitle", ""),
            airingStatus = status,
            nextEpisodeNumber = if (obj.has("nextEpisodeNumber")) obj.optInt("nextEpisodeNumber") else null,
            nextAiringAtUtcMillis = if (obj.has("nextAiringAtUtcMillis")) obj.optLong("nextAiringAtUtcMillis") else null,
            nextLocalDateIso = if (obj.has("nextLocalDateIso")) obj.optString("nextLocalDateIso") else null,
            totalEpisodes = if (obj.has("totalEpisodes")) obj.optInt("totalEpisodes") else null,
            precision = precision,
            scheduleNodes = nodes,
            sourceName = obj.optString("sourceName", ""),
            fetchedAtUtcMillis = obj.optLong("fetchedAtUtcMillis", 0L),
            isFromCache = false,
            statusNote = obj.optString("statusNote", "")
        )
    }

    companion object {
        const val PREFS_NAME = "anicore_release_calendar"
        private const val LEGACY_KEY_EXCLUDED_IDS = "untracked_calendar_anime_ids"
        private const val KEY_SCHEDULES_CACHE = "cached_release_schedules"
        private const val KEY_LAST_SUCCESS_UTC = "last_success_utc"
        private const val CACHE_TTL_MS = 15 * 60 * 1000L

        @Volatile
        private var INSTANCE: ReleaseScheduleRepository? = null

        fun getInstance(context: Context): ReleaseScheduleRepository {
            val appCtx = context.applicationContext ?: context
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: ReleaseScheduleRepository(appCtx).also { INSTANCE = it }
            }
        }

        fun resetForTesting() {
            synchronized(this) {
                INSTANCE = null
                AniCoreDatabase.resetForTesting()
            }
        }
    }
}
