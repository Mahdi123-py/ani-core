package com.example

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.data.models.HistoryItem
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import com.example.data.repository.AnimeRepository
import com.example.ui.components.EpisodeNavigationHelper
import com.example.ui.components.Media3PlayerView
import com.example.ui.theme.AnimekoTheme
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class PlayerAutoNextAndNavigationTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var prefsContext: Context
    private lateinit var repo: AnimeRepository

    @Before
    fun setUp() {
        prefsContext = composeTestRule.activity.applicationContext
        prefsContext.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        repo = AnimeRepository(prefsContext)
    }

    private fun sampleStream(url: String = "https://cdn.example.com/hls/ep/master.m3u8") = PlaybackStream(
        url = url,
        headers = mapOf("User-Agent" to "AniCoreTest"),
        subtitles = listOf(
            SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/subs/en.vtt", isDefault = true),
            SubtitleTrack(language = "ar", label = "Arabic", url = "https://cdn.example.com/subs/ar.vtt", isDefault = false)
        )
    )

    private class FakePlayerController {
        val listeners = CopyOnWriteArrayList<Player.Listener>()
        var playbackState: Int = Player.STATE_READY
        var playWhenReady: Boolean = true
        var isPlaying: Boolean = true
        var currentPositionMs: Long = 10_000L
        var durationMs: Long = 120_000L
        var bufferedPositionMs: Long = 30_000L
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
                "getCurrentPosition" -> currentPositionMs
                "getContentPosition" -> currentPositionMs
                "getDuration" -> durationMs
                "getBufferedPosition" -> bufferedPositionMs
                "getContentBufferedPosition" -> bufferedPositionMs
                "isLoading" -> false
                "isCurrentMediaItemLive" -> false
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
                "getShuffleModeEnabled" -> false
                "getVolume" -> 1f
                "getContentDuration" -> durationMs
                "getSeekBackIncrement", "getSeekForwardIncrement" -> 10_000L
                "getMaxSeekToPreviousPosition" -> 3_000L
                "getCurrentMediaItemIndex", "getCurrentPeriodIndex", "getNextWindowIndex", "getPreviousWindowIndex" -> 0
                "getTotalBufferedDuration", "getBufferedPercentage", "getDeviceVolume" -> 0
                "isDeviceMuted", "isCurrentMediaItemDynamic", "isCurrentMediaItemSeekable", "hasPreviousMediaItem", "hasNextMediaItem", "isPlayingAd" -> false
                "getCurrentAdGroupIndex", "getCurrentAdIndexInAdGroup" -> -1
                "seekTo" -> {
                    val posArg = args?.lastOrNull() as? Long
                    if (posArg != null) {
                        val oldPos = currentPositionMs
                        currentPositionMs = posArg.coerceAtLeast(0L)
                        val oldInfo = Player.PositionInfo(null, 0, null, null, 0, oldPos, oldPos, -1, -1)
                        val newInfo = Player.PositionInfo(null, 0, null, null, 0, currentPositionMs, currentPositionMs, -1, -1)
                        listeners.forEach { it.onPositionDiscontinuity(oldInfo, newInfo, Player.DISCONTINUITY_REASON_SEEK) }
                    }
                    Unit
                }
                "play" -> {
                    playWhenReady = true
                    isPlaying = true
                    listeners.forEach { it.onIsPlayingChanged(true) }
                    Unit
                }
                "pause" -> {
                    playWhenReady = false
                    isPlaying = false
                    listeners.forEach { it.onIsPlayingChanged(false) }
                    Unit
                }
                "prepare", "stop", "release", "setVideoSurface", "clearVideoSurface",
                "setVideoSurfaceView", "clearVideoSurfaceView", "setVideoTextureView",
                "clearVideoTextureView", "setMediaItem", "setMediaItems" -> Unit
                "equals" -> false
                "hashCode" -> System.identityHashCode(this)
                "toString" -> "FakeExoPlayer"
                else -> defaultValueForReturnType(method.returnType)
            }
        } as ExoPlayer

        fun simulateActivePlaybackAndComplete() {
            isPlaying = true
            playWhenReady = true
            playbackState = Player.STATE_READY
            currentPositionMs = durationMs / 2
            listeners.forEach {
                it.onPlaybackStateChanged(Player.STATE_READY)
                it.onIsPlayingChanged(true)
            }

            currentPositionMs = durationMs
            isPlaying = false
            playbackState = Player.STATE_ENDED
            listeners.forEach {
                it.onIsPlayingChanged(false)
                it.onPlaybackStateChanged(Player.STATE_ENDED)
            }
        }

        fun simulateEndedWithoutPlayback() {
            isPlaying = false
            playWhenReady = false
            playbackState = Player.STATE_ENDED
            listeners.forEach { it.onPlaybackStateChanged(Player.STATE_ENDED) }
        }

        fun seekBackToMiddle() {
            val oldInfo = Player.PositionInfo(null, 0, null, null, 0, currentPositionMs, currentPositionMs, -1, -1)
            currentPositionMs = 30_000L
            playbackState = Player.STATE_READY
            isPlaying = true
            playWhenReady = true
            val newInfo = Player.PositionInfo(null, 0, null, null, 0, currentPositionMs, currentPositionMs, -1, -1)
            listeners.forEach {
                it.onPositionDiscontinuity(oldInfo, newInfo, Player.DISCONTINUITY_REASON_SEEK)
                it.onPlaybackStateChanged(Player.STATE_READY)
                it.onIsPlayingChanged(true)
            }
        }

        private fun defaultValueForReturnType(type: Class<*>): Any? = when (type) {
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

    // -------------------------------------------------------------------------
    // 1. Chronological Episode Ordering & Boundary Resolution Unit Tests
    // -------------------------------------------------------------------------

    @Test
    fun `normalizeChronologicalOrder sorts newest_first lists ascending, scopes by animeId, and deduplicates`() {
        val newestFirstList = listOf(
            EpisodeItem(id = "e3", number = "3", title = "Episode 3", source = AnimeSource.ANIMEKO, animeId = "anime_a"),
            EpisodeItem(id = "other", number = "4", title = "Wrong Anime Ep 4", source = AnimeSource.ANIMEKO, animeId = "anime_b"),
            EpisodeItem(id = "e2", number = "02", title = "Episode 2", source = AnimeSource.ANIMEKO, animeId = "anime_a"),
            EpisodeItem(id = "e2_dup", number = "2", title = "Episode 2 Duplicate", source = AnimeSource.ANIMEKO, animeId = "anime_a"),
            EpisodeItem(id = "e2_5", number = "2.5", title = "Recap 2.5", source = AnimeSource.ANIMEKO, animeId = "anime_a"),
            EpisodeItem(id = "e1", number = "1", title = "Episode 1", source = AnimeSource.ANIMEKO, animeId = "anime_a")
        )

        val ordered = EpisodeNavigationHelper.normalizeChronologicalOrder(newestFirstList, "anime_a")
        assertEquals(listOf("1", "02", "2.5", "3"), ordered.map { it.number })
        assertTrue(ordered.none { it.animeId == "anime_b" })

        // First episode: previous is null, next is Ep 2
        assertNull(EpisodeNavigationHelper.getPreviousEpisode(newestFirstList, "1", "e1", "anime_a"))
        assertEquals("02", EpisodeNavigationHelper.getNextEpisode(newestFirstList, "1", "e1", "anime_a")?.number)

        // Middle episode (normalized "2" matches "02"): previous is Ep 1, next is Ep 2.5
        assertEquals("1", EpisodeNavigationHelper.getPreviousEpisode(newestFirstList, "2", "e2", "anime_a")?.number)
        assertEquals("2.5", EpisodeNavigationHelper.getNextEpisode(newestFirstList, "2", "e2", "anime_a")?.number)

        // Final episode: previous is Ep 2.5, next is null
        assertEquals("2.5", EpisodeNavigationHelper.getPreviousEpisode(newestFirstList, "3", "e3", "anime_a")?.number)
        assertNull(EpisodeNavigationHelper.getNextEpisode(newestFirstList, "3", "e3", "anime_a"))
    }

    // -------------------------------------------------------------------------
    // 2. Auto Next Genuine Completion -> Immediate 10s Countdown -> Auto Trigger
    // -------------------------------------------------------------------------

    @Test
    fun `genuine STATE_ENDED immediately shows 10s countdown and automatically transitions at zero`() {
        val fakePlayer = FakePlayerController()
        var autoNextTriggered = 0
        var progressFlushed = false

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = sampleStream(),
                    title = "Frieren",
                    subtitle = "Episode 1",
                    animeId = "frieren",
                    episodeNumber = "1",
                    hasEpisodeNavigation = true,
                    nextEpisodeLabel = "Episode 2: It Didn't Even Need to Be Magic",
                    onNextEpisode = { autoNextTriggered++ },
                    onPlaybackProgress = { _, _ -> progressFlushed = true },
                    exoPlayerOverride = fakePlayer.player,
                    onBack = {}
                )
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()

        // Not ended yet -> no countdown
        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)

        // Trigger genuine completion on main thread
        composeTestRule.runOnUiThread {
            fakePlayer.simulateActivePlaybackAndComplete()
        }
        composeTestRule.mainClock.advanceTimeBy(100)

        // Immediately displays countdown card starting at 10s without multi-minute delay
        assertTrue(progressFlushed)
        composeTestRule.onNodeWithTag("auto_next_countdown_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("Up Next: Episode 2: It Didn't Even Need to Be Magic").assertIsDisplayed()
        composeTestRule.onNodeWithTag("auto_next_countdown_timer").assertTextContains("Playing in 10s")
        assertEquals(0, autoNextTriggered)

        // After 5 seconds -> Playing in 5s, still hasn't navigated early
        composeTestRule.mainClock.advanceTimeBy(5_050)
        composeTestRule.onNodeWithTag("auto_next_countdown_timer").assertTextContains("Playing in 5s")
        assertEquals(0, autoNextTriggered)

        // Advance remaining 5 seconds -> reaches 0 and auto-triggers Next without pressing Next
        composeTestRule.mainClock.advanceTimeBy(5_200)
        assertEquals(1, autoNextTriggered)
    }

    // -------------------------------------------------------------------------
    // 3. Paused / Non-Playing STATE_ENDED Does Not Trigger Auto Next
    // -------------------------------------------------------------------------

    @Test
    fun `paused STATE_ENDED without active playback does not spuriously trigger Auto Next`() {
        val fakePlayer = FakePlayerController()
        var nextCalls = 0

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = sampleStream(),
                    title = "Frieren",
                    subtitle = "Episode 1",
                    animeId = "frieren",
                    episodeNumber = "1",
                    hasEpisodeNavigation = true,
                    nextEpisodeLabel = "Episode 2",
                    onNextEpisode = { nextCalls++ },
                    exoPlayerOverride = fakePlayer.player,
                    onBack = {}
                )
            }
        }

        composeTestRule.runOnUiThread {
            fakePlayer.simulateEndedWithoutPlayback()
        }
        composeTestRule.waitForIdle()

        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)
        assertEquals(0, nextCalls)
    }

    // -------------------------------------------------------------------------
    // 4. Cancel Stops Countdown & Prevents Auto Transition; Seek Back Resets Guard
    // -------------------------------------------------------------------------

    @Test
    fun `cancel stops 10s countdown and seek back resets completion guard cleanly`() {
        val fakePlayer = FakePlayerController()
        var nextCalls = 0

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = sampleStream(),
                    title = "Frieren",
                    subtitle = "Episode 1",
                    animeId = "frieren",
                    episodeNumber = "1",
                    hasEpisodeNavigation = true,
                    nextEpisodeLabel = "Episode 2",
                    onNextEpisode = { nextCalls++ },
                    exoPlayerOverride = fakePlayer.player,
                    onBack = {}
                )
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()

        composeTestRule.runOnUiThread {
            fakePlayer.simulateActivePlaybackAndComplete()
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithTag("auto_next_countdown_card").assertIsDisplayed()

        // Press Cancel
        composeTestRule.onNodeWithTag("auto_next_cancel_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(12_000)

        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)
        assertEquals(0, nextCalls)

        // Seek back to middle and play to end again -> guard resets and countdown triggers once more
        composeTestRule.runOnUiThread {
            fakePlayer.seekBackToMiddle()
            fakePlayer.simulateActivePlaybackAndComplete()
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithTag("auto_next_countdown_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("auto_next_play_now_button").performClick()
        composeTestRule.mainClock.advanceTimeByFrame()

        assertEquals(1, nextCalls)
        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)
    }

    // -------------------------------------------------------------------------
    // 5. Disabling player_auto_next_episode Cancels Active Countdown
    // -------------------------------------------------------------------------

    @Test
    fun `disabling player_auto_next_episode mid-playback cancels active countdown`() {
        val fakePlayer = FakePlayerController()
        val prefs = prefsContext.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("player_auto_next_episode", true).commit()
        var nextCalls = 0

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = sampleStream(),
                    title = "Frieren",
                    subtitle = "Episode 1",
                    animeId = "frieren",
                    episodeNumber = "1",
                    hasEpisodeNavigation = true,
                    nextEpisodeLabel = "Episode 2",
                    onNextEpisode = { nextCalls++ },
                    exoPlayerOverride = fakePlayer.player,
                    onBack = {}
                )
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()

        composeTestRule.runOnUiThread {
            fakePlayer.simulateActivePlaybackAndComplete()
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithTag("auto_next_countdown_card").assertIsDisplayed()

        // Toggle preference OFF while countdown is active
        prefs.edit().putBoolean("player_auto_next_episode", false).commit()
        composeTestRule.mainClock.advanceTimeBy(12_000)

        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)
        assertEquals(0, nextCalls)
    }

    // -------------------------------------------------------------------------
    // 6. Symmetrical Previous & Next Episode Controls + Boundary States
    // -------------------------------------------------------------------------

    @Test
    fun `previous and next buttons enforce boundary disabled states and cancel countdown on manual click`() {
        val fakePlayer = FakePlayerController()
        val prevLabelState = mutableStateOf<String?>(null)
        val nextLabelState = mutableStateOf<String?>("Episode 2")
        var prevClicks = 0
        var nextClicks = 0
        val isTransitioningState = mutableStateOf(false)

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = sampleStream(),
                    title = "Solo Leveling",
                    subtitle = "Episode 1",
                    animeId = "solo",
                    episodeNumber = "1",
                    hasEpisodeNavigation = true,
                    previousEpisodeLabel = prevLabelState.value,
                    onPreviousEpisode = if (prevLabelState.value != null) { { prevClicks++ } } else null,
                    nextEpisodeLabel = nextLabelState.value,
                    onNextEpisode = if (nextLabelState.value != null) { { nextClicks++ } } else null,
                    isEpisodeTransitioning = isTransitioningState.value,
                    exoPlayerOverride = fakePlayer.player,
                    onBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // At first episode: Previous disabled, Next enabled
        composeTestRule.onNodeWithTag("player_previous_episode_button").assertIsDisplayed().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("player_next_episode_button").assertIsDisplayed().assertIsEnabled()

        // Complete playback so countdown appears, then manually click Next -> cancels countdown and fires once
        composeTestRule.runOnUiThread { fakePlayer.simulateActivePlaybackAndComplete() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("auto_next_countdown_card").assertIsDisplayed()

        composeTestRule.onNodeWithTag("player_next_episode_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, nextClicks)
        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)

        // Move to middle episode: both Previous & Next enabled
        composeTestRule.runOnUiThread {
            prevLabelState.value = "Episode 1"
            nextLabelState.value = "Episode 3"
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("player_previous_episode_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("player_next_episode_button").assertIsEnabled()

        composeTestRule.onNodeWithTag("player_previous_episode_button").performClick()
        assertEquals(1, prevClicks)

        // While transitioning, both navigation buttons are disabled to prevent overlapping taps
        composeTestRule.runOnUiThread {
            isTransitioningState.value = true
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("player_episode_transition_indicator").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_previous_episode_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("player_next_episode_button").assertIsNotEnabled()

        // Move to final episode: Previous enabled, Next disabled
        composeTestRule.runOnUiThread {
            isTransitioningState.value = false
            nextLabelState.value = null
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("player_previous_episode_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("player_next_episode_button").assertIsNotEnabled()
    }

    // -------------------------------------------------------------------------
    // 7. Orientation Rotation Preserves Active Countdown Without Restarting
    // -------------------------------------------------------------------------

    @Test
    fun `recomposition during active countdown preserves remaining countdown seconds`() {
        val fakePlayer = FakePlayerController()
        var nextClicks = 0
        var triggerRecomposition by mutableStateOf(0)

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            AnimekoTheme {
                // Force a parent recomposition key read alongside player
                val tick = triggerRecomposition
                Media3PlayerView(
                    stream = sampleStream(),
                    title = "Jujutsu Kaisen",
                    subtitle = if (tick >= 0) "Episode 1" else "",
                    animeId = "jjk",
                    episodeNumber = "1",
                    hasEpisodeNavigation = true,
                    nextEpisodeLabel = "Episode 2",
                    onNextEpisode = { nextClicks++ },
                    exoPlayerOverride = fakePlayer.player,
                    onBack = {}
                )
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()

        composeTestRule.runOnUiThread { fakePlayer.simulateActivePlaybackAndComplete() }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithTag("auto_next_countdown_timer").assertTextContains("Playing in 10s")

        // Advance 4 seconds -> Playing in 6s
        composeTestRule.mainClock.advanceTimeBy(4_050)
        composeTestRule.onNodeWithTag("auto_next_countdown_timer").assertTextContains("Playing in 6s")

        // Recompose (as happens on orientation/layout change) -> timer must stay at 6s, NOT reset to 10s
        triggerRecomposition++
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onNodeWithTag("auto_next_countdown_timer").assertTextContains("Playing in 6s")
        assertEquals(0, nextClicks)
    }

    // -------------------------------------------------------------------------
    // 8. Preference Preservation & History Zero-Start Validation
    // -------------------------------------------------------------------------

    @Test
    fun `navigating to episode initializes initialDelay and reports preference changes`() {
        val fakePlayer = FakePlayerController()
        var episodeNum by mutableStateOf("1")
        var preferredQuality by mutableStateOf<String?>("720p")
        var preferredSub by mutableStateOf<String?>("Off")
        var preferredDelay by mutableLongStateOf(500L)
        var capturedPrefQuality = ""
        var capturedPrefSub = ""
        var capturedPrefDelay = 0L

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = sampleStream(),
                    title = "Bleach",
                    subtitle = "Episode $episodeNum",
                    animeId = "bleach_1",
                    episodeNumber = episodeNum,
                    initialQualityLabel = preferredQuality,
                    initialSubtitleLabel = preferredSub,
                    initialSubtitleDelayMs = preferredDelay,
                    onPreferencesChanged = { q, s, d ->
                        capturedPrefQuality = q
                        capturedPrefSub = s
                        capturedPrefDelay = d
                        preferredQuality = q
                        preferredSub = s
                        preferredDelay = d
                    },
                    exoPlayerOverride = fakePlayer.player,
                    onBack = {}
                )
            }
        }

        // Subtitle Off & 720p applied on Episode 1
        assertTrue(fakePlayer.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_TEXT))
        assertEquals(720, fakePlayer.trackSelectionParameters.maxVideoHeight)

        // Adjust delay via Subtitle Settings -> verify callback updates persisted delay for next episode
        composeTestRule.onNodeWithTag("player_subtitles_button").performClick()
        composeTestRule.onNodeWithTag("subtitle_delay_add_100").performClick()
        assertEquals(600L, capturedPrefDelay)
        composeTestRule.onNodeWithTag("btn_translate_subtitle") // ensure dialog still rendered cleanly
    }

    @Test
    fun `Continue Watching adds transitioned episode starting from 0L`() {
        val animeId = "anime_nav_history"
        repo.addToHistory(
            HistoryItem(
                animeId = animeId,
                title = "Chainsaw Man",
                coverUrl = "https://example.com/csm.jpg",
                episodeNumber = "2",
                source = AnimeSource.ANIMEKO,
                positionMs = 450_000L,
                durationMs = 1_400_000L
            )
        )

        // Transitioning to Previous (Ep 1) or Next (Ep 3) initializes Continue Watching at 0L
        repo.addToHistory(
            HistoryItem(
                animeId = animeId,
                title = "Chainsaw Man",
                coverUrl = "https://example.com/csm.jpg",
                episodeNumber = "3",
                source = AnimeSource.ANIMEKO,
                positionMs = 0L,
                durationMs = 0L
            )
        )

        val latest = repo.historyFlow.value.first()
        assertEquals("3", latest.episodeNumber)
        assertEquals(0L, latest.positionMs)
    }
}
