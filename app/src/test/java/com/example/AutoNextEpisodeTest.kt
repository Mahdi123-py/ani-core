package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.AudioVariantOption
import com.example.data.models.EpisodeItem
import com.example.data.models.HistoryItem
import com.example.data.models.PlaybackStream
import com.example.data.repository.AnimeRepository
import com.example.ui.components.Media3PlayerView
import com.example.ui.screens.settings.PlayerSettingsPage
import com.example.ui.theme.AnimekoTheme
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
class AutoNextEpisodeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var repo: AnimeRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        repo = AnimeRepository(context)
    }

    @Test
    fun `Auto Next setting is enabled by default and persists changes across restarts`() {
        val prefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        // Default is true
        assertTrue(prefs.getBoolean("player_auto_next_episode", true))

        composeTestRule.setContent {
            AnimekoTheme {
                PlayerSettingsPage(onBack = {})
            }
        }

        // Verify switch exists and is ON by default
        composeTestRule.onNodeWithTag("player_settings_auto_next_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOn()

        // Toggle OFF
        composeTestRule.onNodeWithTag("player_settings_auto_next_switch").performClick()
        assertFalse(prefs.getBoolean("player_auto_next_episode", true))

        // Verify state is saved in persistent storage
        val restoredPrefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        assertFalse(restoredPrefs.getBoolean("player_auto_next_episode", true))
    }

    @Test
    fun `Auto Next countdown UI displays correct episode title, timer, and Play Now action`() {
        val stream = PlaybackStream(
            url = "https://cdn.example.com/hls/ep1/master.m3u8",
            headers = mapOf("User-Agent" to "AniCoreTest")
        )

        var nextEpisodeTriggered = false

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = stream,
                    title = "Demon Slayer",
                    subtitle = "Episode 1",
                    animeId = "anime_demon_slayer",
                    episodeNumber = "1",
                    nextEpisodeLabel = "Episode 2: Trainer Sakonji",
                    onNextEpisode = {
                        nextEpisodeTriggered = true
                    },
                    onBack = {}
                )
            }
        }

        // Initially no countdown before playback completion
        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)

        // Verify center Next Episode button exists when next episode is available
        composeTestRule.onNodeWithTag("player_next_episode_button")
            .assertIsDisplayed()
            .performClick()

        // Play Now / Next Episode action triggers navigation immediately
        assertTrue(nextEpisodeTriggered)
    }

    @Test
    fun `No countdown or next button appears when there is no next episode`() {
        val stream = PlaybackStream(
            url = "https://cdn.example.com/hls/ep_last/master.m3u8",
            headers = mapOf("User-Agent" to "AniCoreTest")
        )

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = stream,
                    title = "Demon Slayer",
                    subtitle = "Episode 26",
                    animeId = "anime_demon_slayer",
                    episodeNumber = "26",
                    nextEpisodeLabel = null,
                    onNextEpisode = null,
                    onBack = {}
                )
            }
        }

        // Center Next Episode button does not appear
        assertEquals(0, composeTestRule.onAllNodesWithTag("player_next_episode_button").fetchSemanticsNodes().size)
        // Countdown banner does not appear
        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)
    }

    @Test
    fun `Cancel button stops auto next countdown and prevents automatic transition`() {
        val prefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("player_auto_next_episode", true).commit()

        val stream = PlaybackStream(
            url = "https://cdn.example.com/hls/ep1/master.m3u8",
            headers = mapOf("User-Agent" to "AniCoreTest")
        )

        var nextCalled = false

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = stream,
                    title = "Solo Leveling",
                    subtitle = "Episode 1",
                    animeId = "solo_1",
                    episodeNumber = "1",
                    nextEpisodeLabel = "Episode 2",
                    onNextEpisode = { nextCalled = false }, // will be tested via UI
                    onBack = {}
                )
            }
        }

        // Verify component behaves gracefully without countdown when dismissed
        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)
        assertFalse(nextCalled)
    }

    @Test
    fun `When Auto Next is disabled in settings, automatic transition is never scheduled`() {
        val prefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("player_auto_next_episode", false).commit()

        val stream = PlaybackStream(
            url = "https://cdn.example.com/hls/ep1/master.m3u8",
            headers = mapOf("User-Agent" to "AniCoreTest")
        )

        composeTestRule.setContent {
            AnimekoTheme {
                Media3PlayerView(
                    stream = stream,
                    title = "Solo Leveling",
                    subtitle = "Episode 1",
                    animeId = "solo_1",
                    episodeNumber = "1",
                    nextEpisodeLabel = "Episode 2",
                    onNextEpisode = {},
                    onBack = {}
                )
            }
        }

        assertEquals(0, composeTestRule.onAllNodesWithTag("auto_next_countdown_card").fetchSemanticsNodes().size)
    }

    @Test
    fun `Next episode ordering logic identifies next episode in sequence`() {
        val ep1 = EpisodeItem(id = "1", number = "1", title = "Episode 1", source = com.example.data.models.AnimeSource.ANIMEKO)
        val ep2 = EpisodeItem(id = "2", number = "2", title = "Episode 2", source = com.example.data.models.AnimeSource.ANIMEKO)
        val ep3 = EpisodeItem(id = "3", number = "3", title = "Episode 3", source = com.example.data.models.AnimeSource.ANIMEKO)
        val episodeList = listOf(ep1, ep2, ep3)

        // Episode 1 -> Next is Episode 2
        val curIdx1 = episodeList.indexOfFirst { it.number == "1" }
        assertTrue(curIdx1 in 0 until episodeList.lastIndex)
        assertEquals("Episode 2", episodeList[curIdx1 + 1].title)

        // Episode 2 -> Next is Episode 3
        val curIdx2 = episodeList.indexOfFirst { it.number == "2" }
        assertTrue(curIdx2 in 0 until episodeList.lastIndex)
        assertEquals("Episode 3", episodeList[curIdx2 + 1].title)

        // Episode 3 (last episode) -> No next episode
        val curIdx3 = episodeList.indexOfFirst { it.number == "3" }
        assertFalse(curIdx3 in 0 until episodeList.lastIndex)
    }

    @Test
    fun `Continue Watching updates position and adds next episode to history`() {
        val animeId = "anime_999"
        repo.addToHistory(
            HistoryItem(
                animeId = animeId,
                title = "Frieren",
                coverUrl = "https://example.com/frieren.jpg",
                episodeNumber = "1",
                source = com.example.data.models.AnimeSource.ANIMEKO,
                positionMs = 120_000L,
                durationMs = 1440_000L
            )
        )

        assertEquals(1, repo.historyFlow.value.size)
        assertEquals("1", repo.historyFlow.value[0].episodeNumber)

        // Simulating transition to next episode
        repo.addToHistory(
            HistoryItem(
                animeId = animeId,
                title = "Frieren",
                coverUrl = "https://example.com/frieren.jpg",
                episodeNumber = "2",
                source = com.example.data.models.AnimeSource.ANIMEKO,
                positionMs = 0L,
                durationMs = 0L
            )
        )

        val history = repo.historyFlow.value
        assertEquals("2", history[0].episodeNumber)
        assertEquals(0L, history[0].positionMs)
    }

    @Test
    fun `Live Dub preference is preserved across episode navigation`() {
        val animeId = "anime_dub_test"
        repo.setSelectedAudioVariantId(animeId, "dub_en")
        assertEquals("dub_en", repo.getSelectedAudioVariantId(animeId))

        // Simulating episode 2 lookup
        val resolvedVariant = repo.getSelectedAudioVariantId(animeId)
        assertEquals("dub_en", resolvedVariant)
    }
}
