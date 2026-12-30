package com.example

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import com.example.data.lists.AnimeListManager
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.AudioVariantOption
import com.example.data.models.ContinuationButtonState
import com.example.data.models.EpisodeItem
import com.example.data.models.EpisodeWatchProgress
import com.example.data.models.HistoryItem
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import com.example.data.models.computeEpisodeProgressFraction
import com.example.data.repository.AnimeRepository
import com.example.data.schedule.AniListScheduleService
import com.example.data.schedule.ReleaseScheduleRepository
import com.example.data.schedule.database.TrackedCalendarAnimeDao
import com.example.data.schedule.database.TrackedCalendarAnimeEntity
import com.example.data.bangumi.BangumiService
import com.example.ui.components.EpisodeNavigationHelper
import com.example.ui.components.Media3PlayerView
import com.example.ui.screens.DetailScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.AnimekoTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class EpisodeWatchProgressTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = composeTestRule.activity.applicationContext
        AnimeListManager.resetForTesting()
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("anicore_user_lists", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        AnimeListManager.resetForTesting()
    }

    private fun makeOfflineScheduleRepository(): ReleaseScheduleRepository {
        val entriesFlow = MutableStateFlow<List<TrackedCalendarAnimeEntity>>(emptyList())
        val fakeDao = object : TrackedCalendarAnimeDao {
            override fun observeAll(): Flow<List<TrackedCalendarAnimeEntity>> = entriesFlow
            override suspend fun getAllOnce(): List<TrackedCalendarAnimeEntity> = entriesFlow.value
            override fun observeIsTracked(animeId: String): Flow<Boolean> =
                entriesFlow.map { list -> list.any { it.animeId == animeId } }
            override suspend fun getById(animeId: String): TrackedCalendarAnimeEntity? =
                entriesFlow.value.firstOrNull { it.animeId == animeId }
            override suspend fun insertIfAbsent(entity: TrackedCalendarAnimeEntity): Long {
                if (entriesFlow.value.any { it.animeId == entity.animeId }) return -1L
                entriesFlow.value = entriesFlow.value + entity
                return 1L
            }
            override suspend fun insertAll(entities: List<TrackedCalendarAnimeEntity>) {
                val map = entriesFlow.value.associateBy { it.animeId }.toMutableMap()
                entities.forEach { map[it.animeId] = it }
                entriesFlow.value = map.values.toList()
            }
            override suspend fun update(entity: TrackedCalendarAnimeEntity) {
                entriesFlow.value = entriesFlow.value.map { if (it.animeId == entity.animeId) entity else it }
            }
            override suspend fun deleteById(animeId: String): Int {
                val before = entriesFlow.value.size
                entriesFlow.value = entriesFlow.value.filterNot { it.animeId == animeId }
                return before - entriesFlow.value.size
            }
            override suspend fun deleteAll(): Int {
                val count = entriesFlow.value.size
                entriesFlow.value = emptyList()
                return count
            }
        }
        val offlineClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { _ -> throw IOException("offline test mode") }
            .build()
        return ReleaseScheduleRepository(
            context = context,
            trackedDao = fakeDao,
            aniListService = AniListScheduleService(clientProvider = { offlineClient }),
            bangumiService = BangumiService(clientProvider = { offlineClient })
        )
    }

    private fun makeEpisodes(animeId: String, count: Int, source: AnimeSource = AnimeSource.ANIMEKO): List<EpisodeItem> {
        return (1..count).map { num ->
            EpisodeItem(
                id = "${animeId}_ep_$num",
                number = num.toString(),
                title = "Episode $num",
                source = source,
                animeId = animeId
            )
        }
    }

    private fun makeFakeRepo(
        episodesByAnime: Map<String, List<EpisodeItem>> = emptyMap(),
        trending: List<AnimeItem> = emptyList()
    ): AnimeRepository {
        return object : AnimeRepository(context = context) {
            override suspend fun getTrendingAnimeko(): List<AnimeItem> = trending

            override suspend fun getSubjectDetails(id: String, source: AnimeSource): AnimeItem? {
                return trending.firstOrNull { it.id == id }
            }

            override suspend fun getEpisodes(
                animeId: String,
                source: AnimeSource,
                animeTitle: String,
                animeAliases: List<String>
            ): List<EpisodeItem> = episodesByAnime[animeId].orEmpty()

            override suspend fun getAvailableAudioVariants(
                animeId: String,
                episode: EpisodeItem,
                animeTitle: String,
                animeAliases: List<String>
            ): List<AudioVariantOption> = listOf(AudioVariantOption.SUB_ORIGINAL)

            override suspend fun resolveStream(
                episode: EpisodeItem,
                animeTitle: String,
                animeAliases: List<String>,
                requestedAudioVariantId: String?,
                persistSelection: Boolean,
                allowFallback: Boolean
            ): PlaybackStream {
                return PlaybackStream(
                    url = "https://cdn.example.com/hls/${episode.id}/master.m3u8",
                    subtitles = listOf(
                        SubtitleTrack(
                            language = "en",
                            label = "English",
                            url = "https://cdn.example.com/subs/en.vtt",
                            isDefault = true
                        )
                    )
                )
            }
        }
    }

    private fun hasProgressFraction(expected: Float, tolerance: Float = 0.02f): SemanticsMatcher {
        return SemanticsMatcher("ProgressBarRangeInfo current ~ $expected") { node ->
            val info = node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) ?: return@SemanticsMatcher false
            kotlin.math.abs(info.current - expected) <= tolerance
        }
    }

    private fun <T> androidx.compose.ui.semantics.SemanticsConfiguration.getOrNull(
        key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>
    ): T? = if (contains(key)) get(key) else null

    private class FakePlayerProxy {
        val listeners = CopyOnWriteArrayList<Player.Listener>()
        var playbackState: Int = Player.STATE_READY
        var playWhenReady: Boolean = true
        var isPlaying: Boolean = true
        var currentPositionMs: Long = 10_000L
        var durationMs: Long = 120_000L
        var trackSelectionParameters: TrackSelectionParameters = TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT

        val player: ExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)
        ) { _, method, args ->
            when (method.name) {
                "addListener" -> {
                    (args?.getOrNull(0) as? Player.Listener)?.let { listeners.addIfAbsent(it) }
                    Unit
                }
                "removeListener" -> {
                    (args?.getOrNull(0) as? Player.Listener)?.let { listeners.remove(it) }
                    Unit
                }
                "getApplicationLooper" -> Looper.getMainLooper()
                "getPlaybackState" -> playbackState
                "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> {
                    playWhenReady = (args?.getOrNull(0) as? Boolean) ?: false
                    Unit
                }
                "isPlaying" -> isPlaying
                "getCurrentPosition", "getContentPosition" -> currentPositionMs
                "getDuration", "getContentDuration" -> durationMs
                "getBufferedPosition", "getContentBufferedPosition" -> 30_000L
                "isLoading", "isCurrentMediaItemLive", "isDeviceMuted", "isCurrentMediaItemDynamic",
                "isCurrentMediaItemSeekable", "hasPreviousMediaItem", "hasNextMediaItem", "isPlayingAd",
                "getShuffleModeEnabled" -> false
                "isCommandAvailable" -> true
                "getAvailableCommands" -> Player.Commands.EMPTY
                "getCurrentTracks" -> Tracks.EMPTY
                "getTrackSelectionParameters" -> trackSelectionParameters
                "setTrackSelectionParameters" -> {
                    (args?.getOrNull(0) as? TrackSelectionParameters)?.let { trackSelectionParameters = it }
                    Unit
                }
                "getCurrentTimeline" -> Timeline.EMPTY
                "getVideoSize" -> VideoSize.UNKNOWN
                "getCurrentCues" -> CueGroup.EMPTY_TIME_ZERO
                "getMediaMetadata", "getPlaylistMetadata" -> MediaMetadata.EMPTY
                "getAudioAttributes" -> AudioAttributes.DEFAULT
                "getDeviceInfo" -> DeviceInfo.UNKNOWN
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getRepeatMode" -> Player.REPEAT_MODE_OFF
                "getVolume" -> 1f
                "getSeekBackIncrement", "getSeekForwardIncrement" -> 10_000L
                "getMaxSeekToPreviousPosition" -> 3_000L
                "getCurrentAdGroupIndex", "getCurrentAdIndexInAdGroup" -> -1
                "seekTo" -> {
                    val posArg = args?.lastOrNull() as? Long
                    if (posArg != null) {
                        currentPositionMs = posArg.coerceAtLeast(0L)
                    }
                    Unit
                }
                "equals" -> false
                "hashCode" -> System.identityHashCode(this)
                "toString" -> "FakeExoPlayer"
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    String::class.java -> ""
                    Void.TYPE -> Unit
                    else -> null
                }
            }
        } as ExoPlayer

        fun simulateEnded(genuinePlayback: Boolean) {
            if (genuinePlayback) {
                isPlaying = true
                playWhenReady = true
                playbackState = Player.STATE_READY
                currentPositionMs = durationMs / 2
                listeners.forEach {
                    it.onPlaybackStateChanged(Player.STATE_READY)
                    it.onIsPlayingChanged(true)
                }
            }
            currentPositionMs = durationMs
            isPlaying = false
            if (!genuinePlayback) {
                playWhenReady = false
            }
            playbackState = Player.STATE_ENDED
            listeners.forEach {
                it.onIsPlayingChanged(false)
                it.onPlaybackStateChanged(Player.STATE_ENDED)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 1. Continuation Decision Rules & Boundary Unit Tests
    // -------------------------------------------------------------------------

    @Test
    fun `resolveContinuationState handles unwatched, partial, next-after-completed, multiple unfinished, and final episode`() {
        val episodes = makeEpisodes("anime_1", 3)

        // Unwatched -> Watch Episode 1
        val unwatched = EpisodeNavigationHelper.resolveContinuationState(episodes, emptyList(), "anime_1")
        assertTrue(unwatched is ContinuationButtonState.InitialStart)
        assertEquals("1", unwatched?.episode?.number)

        // Partial Ep 2 -> Resume Ep 2 at saved position
        val ep2Partial = EpisodeWatchProgress(
            animeId = "anime_1",
            stableEpisodeId = "anime_1_ep_2",
            episodeNumber = "2",
            normalizedEpisodeNumber = "2",
            positionMs = 450_000L,
            durationMs = 1_400_000L,
            isCompleted = false,
            lastUpdatedTimestamp = 2000L
        )
        val resumeEp2 = EpisodeNavigationHelper.resolveContinuationState(episodes, listOf(ep2Partial), "anime_1")
        assertTrue(resumeEp2 is ContinuationButtonState.ResumeUnfinished)
        assertEquals("2", resumeEp2?.episode?.number)
        assertEquals(450_000L, (resumeEp2 as ContinuationButtonState.ResumeUnfinished).resumePositionMs)

        // Multiple unfinished (Ep 1 earlier, Ep 3 later) -> prefers most recently active Ep 3
        val ep1Earlier = ep2Partial.copy(
            stableEpisodeId = "anime_1_ep_1",
            episodeNumber = "1",
            normalizedEpisodeNumber = "1",
            positionMs = 120_000L,
            lastUpdatedTimestamp = 1000L
        )
        val ep3Latest = ep2Partial.copy(
            stableEpisodeId = "anime_1_ep_3",
            episodeNumber = "3",
            normalizedEpisodeNumber = "3",
            positionMs = 300_000L,
            lastUpdatedTimestamp = 3000L
        )
        val multiUnfinished = EpisodeNavigationHelper.resolveContinuationState(
            episodes,
            listOf(ep1Earlier, ep2Partial, ep3Latest),
            "anime_1"
        )
        assertTrue(multiUnfinished is ContinuationButtonState.ResumeUnfinished)
        assertEquals("3", multiUnfinished?.episode?.number)

        // Completed Ep 2 with Ep 3 unwatched -> Continue Watching from Episode 3
        val ep2Completed = ep2Partial.copy(isCompleted = true, positionMs = 1_400_000L, lastUpdatedTimestamp = 4000L)
        val nextAfterCompleted = EpisodeNavigationHelper.resolveContinuationState(episodes, listOf(ep2Completed), "anime_1")
        assertTrue(nextAfterCompleted is ContinuationButtonState.NextAfterCompleted)
        assertEquals("3", nextAfterCompleted?.episode?.number)

        // Completed final Ep 3 (no Ep 4 exists!) -> never invents Ep 4, falls back safely
        val ep3Completed = ep2Completed.copy(
            stableEpisodeId = "anime_1_ep_3",
            episodeNumber = "3",
            normalizedEpisodeNumber = "3",
            lastUpdatedTimestamp = 5000L
        )
        val afterFinal = EpisodeNavigationHelper.resolveContinuationState(
            episodes,
            listOf(ep2Completed, ep3Completed),
            "anime_1"
        )
        assertTrue(afterFinal is ContinuationButtonState.RewatchCompleted)
        assertEquals("1", afterFinal?.episode?.number)

        // Missing episodes -> returns null safely without inventing Ep 1
        assertNull(EpisodeNavigationHelper.resolveContinuationState(emptyList(), listOf(ep2Partial), "anime_1"))
    }

    // -------------------------------------------------------------------------
    // 2. Completion vs Near-End Seek, Unknown Duration, & Cross-Episode Isolation
    // -------------------------------------------------------------------------

    @Test
    fun `seeking near end does NOT mark completed, only genuine STATE_ENDED marks completed, and handles unknown duration`() {
        val repo = AnimeRepository(context)
        repo.addToHistory(
            HistoryItem(
                animeId = "show_seek",
                title = "Seek Guard Anime",
                coverUrl = "https://cdn.example.com/seek.jpg",
                episodeNumber = "1",
                source = AnimeSource.ANIMEKO,
                episodeId = "show_seek_ep_1",
                positionMs = 10_000L,
                durationMs = 100_000L
            )
        )

        // User seeks to 98% (98s / 100s) without playback ending -> must remain unfinished
        repo.updateProgress("show_seek", "1", 98_000L, 100_000L, episodeId = "show_seek_ep_1")
        val afterSeek = repo.getEpisodeProgress("show_seek", EpisodeItem("show_seek_ep_1", "1", "Ep 1", AnimeSource.ANIMEKO, animeId = "show_seek"))
        assertNotNull(afterSeek)
        assertFalse("Seeking near end must NOT mark episode completed", afterSeek!!.isCompleted)
        assertEquals(98, afterSeek.progressPercent)
        assertEquals(98_000L, repo.getSavedPosition("show_seek", "1", episodeId = "show_seek_ep_1"))

        // Unknown / invalid duration does not crash and safely reports 0%
        assertEquals(0f, computeEpisodeProgressFraction(50_000L, 0L, isCompleted = false), 0.0001f)
        assertEquals(0f, computeEpisodeProgressFraction(50_000L, -100L, isCompleted = false), 0.0001f)
        // Yet genuine completion with unknown duration still produces 100% completed state
        repo.markEpisodeCompleted(
            animeId = "show_seek",
            episodeNumber = "2",
            durationMs = 0L,
            episodeId = "show_seek_ep_2",
            title = "Seek Guard Anime"
        )
        val ep2UnknownDur = repo.getEpisodeProgress("show_seek", EpisodeItem("show_seek_ep_2", "2", "Ep 2", AnimeSource.ANIMEKO, animeId = "show_seek"))
        assertTrue(ep2UnknownDur!!.isCompleted)
        assertEquals(1.0f, ep2UnknownDur.progressFraction, 0.0001f)

        // Genuine completion resets saved resume position to 0 for rewatching Ep 1
        repo.markEpisodeCompleted(
            animeId = "show_seek",
            episodeNumber = "1",
            durationMs = 100_000L,
            episodeId = "show_seek_ep_1",
            title = "Seek Guard Anime"
        )
        val afterComplete = repo.getEpisodeProgress("show_seek", EpisodeItem("show_seek_ep_1", "1", "Ep 1", AnimeSource.ANIMEKO, animeId = "show_seek"))
        assertTrue(afterComplete!!.isCompleted)
        assertEquals(100, afterComplete.progressPercent)
        assertEquals(0L, repo.getSavedPosition("show_seek", "1", episodeId = "show_seek_ep_1"))
    }

    @Test
    fun `Media3PlayerView invokes onPlaybackCompleted ONLY on genuine playback completion`() {
        val fakePlayer = FakePlayerProxy()
        var completedCount = 0

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = PlaybackStream(url = "https://cdn.example.com/ep1.m3u8"),
                    title = "Completion Guard Test",
                    subtitle = "Episode 1",
                    animeId = "guard_anime",
                    episodeNumber = "1",
                    exoPlayerOverride = fakePlayer.player,
                    onPlaybackCompleted = { _, _ -> completedCount++ },
                    onBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // Non-playing STATE_ENDED (e.g., idle/paused seek edge) must NOT invoke completion
        composeTestRule.runOnIdle {
            fakePlayer.simulateEnded(genuinePlayback = false)
        }
        composeTestRule.waitForIdle()
        assertEquals(0, completedCount)

        // Genuine active playback reaching STATE_ENDED MUST invoke completion
        composeTestRule.runOnIdle {
            fakePlayer.simulateEnded(genuinePlayback = true)
        }
        composeTestRule.waitForIdle()
        assertEquals(1, completedCount)
    }

    @Test
    fun `per-episode isolation, cross-source title matching, restart persistence, and legacy migration preserve data`() {
        // Pre-populate legacy continue_watching_history BEFORE AnimeRepository initializes
        val legacyJson = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("animeId", "legacy_42")
                    put("title", "Legacy Show")
                    put("coverUrl", "https://cdn.example.com/legacy.jpg")
                    put("episodeNumber", "2")
                    put("source", AnimeSource.ANIMEKO.name)
                    put("episodeId", "legacy_42_ep_2")
                    put("episodeTitle", "Second Episode")
                    put("timestamp", 1_700_000_000_000L)
                    put("positionMs", 650_000L)
                    put("durationMs", 1_000_000L)
                }
            )
        }.toString()
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit()
            .putString("continue_watching_history", legacyJson)
            .commit()

        val repo1 = AnimeRepository(context)
        val migratedList = repo1.getProgressForAnime("legacy_42")
        assertEquals(1, migratedList.size)
        assertEquals(650_000L, migratedList.first().positionMs)
        assertEquals(65, migratedList.first().progressPercent)
        assertFalse(migratedList.first().isCompleted)

        // Add independent progress for Ep 1 (completed) and Ep 2 (partial), leave Ep 3 unwatched
        repo1.markEpisodeCompleted(
            animeId = "legacy_42",
            episodeNumber = "1",
            durationMs = 1_000_000L,
            episodeId = "legacy_42_ep_1",
            title = "Legacy Show"
        )
        repo1.updateProgress("legacy_42", "2", 720_000L, 1_000_000L, episodeId = "legacy_42_ep_2")
        repo1.cacheAnimeEpisodes("legacy_42", makeEpisodes("legacy_42", 3))

        // Simulate app restart with fresh repository instance
        val repo2 = AnimeRepository(context)
        val restored = repo2.getProgressForAnime("legacy_42")
        assertEquals(2, restored.size)
        assertEquals(0L, repo2.getSavedPosition("legacy_42", "1"))
        assertEquals(720_000L, repo2.getSavedPosition("legacy_42", "2"))
        assertEquals(0L, repo2.getSavedPosition("legacy_42", "3"))

        // Cross-source lookup: ANI_CLI entry with matching normalized anime title resolves Ep 2 progress
        assertEquals(
            720_000L,
            repo2.getSavedPosition(
                animeId = "anicli_legacy-show",
                episodeNumber = "2",
                source = AnimeSource.ANI_CLI,
                animeTitle = "Legacy Show"
            )
        )
    }

    // -------------------------------------------------------------------------
    // 3. UI & Navigation Flow Verification (Home Continue Watching + DetailScreen)
    // -------------------------------------------------------------------------

    @Test
    fun `tapping Continue Watching opens DetailScreen without auto-playing player and advances subtitle cleanly`() {
        val anime = AnimeItem(
            id = "anime_nav",
            title = "Frieren: Beyond Journey's End",
            coverUrl = "https://cdn.example.com/frieren.jpg",
            source = AnimeSource.ANIMEKO
        )
        val eps = makeEpisodes(anime.id, 4)
        val repo = makeFakeRepo(episodesByAnime = mapOf(anime.id to eps), trending = listOf(anime))

        // Partially watch Episode 2 (600s / 1000s = 60%)
        repo.addToHistory(
            HistoryItem(
                animeId = anime.id,
                title = anime.title,
                coverUrl = anime.coverUrl,
                episodeNumber = "2",
                source = anime.source,
                episodeId = "anime_nav_ep_2",
                positionMs = 600_000L,
                durationMs = 1_000_000L
            )
        )
        repo.cacheAnimeEpisodes(anime.id, eps)

        var selectedDetailAnime by mutableStateOf<AnimeItem?>(null)
        var launchedPlayCalls = 0
        var lastPlayedEp = ""
        var lastResumePos = -1L

        composeTestRule.setContent {
            AnimekoTheme {
                if (selectedDetailAnime == null) {
                    HomeScreen(
                        repository = repo,
                        onAnimeClick = { selectedDetailAnime = it },
                        onContinueWatchingClick = { entry ->
                            selectedDetailAnime = AnimeItem(
                                id = entry.animeId,
                                title = entry.title,
                                coverUrl = entry.coverUrl,
                                source = entry.source
                            )
                        }
                    )
                } else {
                    DetailScreen(
                        anime = selectedDetailAnime!!,
                        repository = repo,
                        scheduleRepositoryOverride = makeOfflineScheduleRepository(),
                        onBack = { selectedDetailAnime = null },
                        onPlayStream = { _, epNum, _, pos ->
                            launchedPlayCalls++
                            lastPlayedEp = epNum
                            lastResumePos = pos
                        },
                        onPlayEpisodeWithStream = { ep, _, pos, _ ->
                            launchedPlayCalls++
                            lastPlayedEp = ep.number
                            lastResumePos = pos
                        }
                    )
                }
            }
        }

        // HomeScreen renders a single grouped Continue Watching card showing Episode 2 and 60% progress
        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithTag("continue_watching_card_${anime.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("continue_watching_card_${anime.id}")
            .assertIsDisplayed()
            .assertTextContains("Episode 2", substring = true)
            .performClick()

        composeTestRule.waitForIdle()

        // Clicking Continue Watching MUST open DetailScreen and MUST NOT auto-play!
        assertEquals(anime.id, selectedDetailAnime?.id)
        assertEquals("Tapping Continue Watching must NOT start playback directly", 0, launchedPlayCalls)

        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithTag("watch_first_episode_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("watch_first_episode_button")
            .assertIsDisplayed()
            .assertTextContains("Continue Watching from Episode 2", substring = true)

        // Clicking the primary CTA starts Ep 2 at saved resume position 600_000L
        composeTestRule.onNodeWithTag("watch_first_episode_button").performClick()
        composeTestRule.waitUntil(3_000L) { launchedPlayCalls == 1 }
        assertEquals("2", lastPlayedEp)
        assertEquals(600_000L, lastResumePos)
    }

    @Test
    fun `DetailScreen renders per-episode progress bars, completion checkmark only on completed episodes, and updates CTA after completion`() {
        val anime = AnimeItem(
            id = "anime_ui",
            title = "Dungeon Meshi",
            coverUrl = "https://cdn.example.com/meshi.jpg",
            source = AnimeSource.ANIMEKO
        )
        // Include a duplicate Ep 2 entry to confirm deduplication works in DetailScreen
        val eps = listOf(
            EpisodeItem(id = "anime_ui_ep_1", number = "1", title = "Hot Pot", source = AnimeSource.ANIMEKO, animeId = anime.id),
            EpisodeItem(id = "anime_ui_ep_2", number = "2", title = "Roast Basilisk", source = AnimeSource.ANIMEKO, animeId = anime.id),
            EpisodeItem(id = "anime_ui_ep_2_dup", number = "02", title = "Roast Basilisk Dup", source = AnimeSource.ANIMEKO, animeId = anime.id),
            EpisodeItem(id = "anime_ui_ep_3", number = "3", title = "Living Armor", source = AnimeSource.ANIMEKO, animeId = anime.id)
        )
        val repo = makeFakeRepo(episodesByAnime = mapOf(anime.id to eps), trending = listOf(anime))

        // Ep 1 completed (100% + checkmark), Ep 2 partial (50%), Ep 3 unwatched (0%)
        repo.markEpisodeCompleted(
            animeId = anime.id,
            episodeNumber = "1",
            durationMs = 1_000_000L,
            episodeId = "anime_ui_ep_1",
            title = anime.title
        )
        repo.updateProgress(anime.id, "2", 500_000L, 1_000_000L, episodeId = "anime_ui_ep_2")

        var playedEpNum = ""
        var playedResumeMs = -1L

        composeTestRule.setContent {
            AnimekoTheme {
                DetailScreen(
                    anime = anime,
                    repository = repo,
                    scheduleRepositoryOverride = makeOfflineScheduleRepository(),
                    onBack = {},
                    onPlayStream = { _, epNum, _, pos ->
                        playedEpNum = epNum
                        playedResumeMs = pos
                    },
                    onPlayEpisodeWithStream = { ep, _, pos, _ ->
                        playedEpNum = ep.number
                        playedResumeMs = pos
                    }
                )
            }
        }

        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithTag("episode_card_1").fetchSemanticsNodes().isNotEmpty()
        }

        // Duplicate Ep 02 was deduplicated out -> only Ep 1, 2, 3 render
        composeTestRule.onAllNodesWithTag("episode_card_02").assertCountEquals(0)

        // Primary CTA: Ep 2 is unfinished -> "Continue Watching from Episode 2"
        composeTestRule.onNodeWithTag("watch_first_episode_button")
            .assertIsDisplayed()
            .assertTextContains("Continue Watching from Episode 2", substring = true)

        // Ep 1: scroll card into view, progress bar 1.0f AND completion checkmark visible
        composeTestRule.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(hasTestTag("episode_card_1"))
        composeTestRule.onNodeWithTag("episode_completed_check_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("episode_progress_bar_1").assert(hasProgressFraction(1.0f))

        // Ep 2: scroll card into view, progress bar 0.50f AND NO completion checkmark
        composeTestRule.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(hasTestTag("episode_card_2"))
        composeTestRule.onAllNodesWithTag("episode_completed_check_2").assertCountEquals(0)
        composeTestRule.onNodeWithTag("episode_progress_bar_2").assert(hasProgressFraction(0.50f))

        // Ep 3: scroll to Ep 3, progress bar 0.0f AND NO completion checkmark
        composeTestRule.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(hasTestTag("episode_progress_bar_3"))
        composeTestRule.onAllNodesWithTag("episode_completed_check_3").assertCountEquals(0)
        composeTestRule.onNodeWithTag("episode_progress_bar_3").assert(hasProgressFraction(0.0f))

        // Now complete Ep 2 -> CTA immediately switches to "Continue Watching from Episode 3" at 0L
        composeTestRule.runOnIdle {
            repo.markEpisodeCompleted(
                animeId = anime.id,
                episodeNumber = "2",
                durationMs = 1_000_000L,
                episodeId = "anime_ui_ep_2",
                title = anime.title
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(hasTestTag("watch_first_episode_button"))
        composeTestRule.onNodeWithTag("watch_first_episode_button")
            .assertIsDisplayed()
            .assertTextContains("Continue Watching from Episode 3", substring = true)

        // Checkmark now appears on Ep 2 as well
        composeTestRule.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(hasTestTag("episode_card_2"))
        composeTestRule.onNodeWithTag("episode_completed_check_2").assertIsDisplayed()

        // Tap primary button -> plays Episode 3 from 0L
        composeTestRule.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(hasTestTag("watch_first_episode_button"))
        composeTestRule.onNodeWithTag("watch_first_episode_button").performClick()
        composeTestRule.waitUntil(3_000L) { playedEpNum == "3" }
        assertEquals("3", playedEpNum)
        assertEquals(0L, playedResumeMs)
    }
}
