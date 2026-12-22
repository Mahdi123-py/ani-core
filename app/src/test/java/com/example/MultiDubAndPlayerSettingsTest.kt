package com.example

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.anicli.AniCliService
import com.example.data.models.AudioVariantOption
import com.example.data.models.EpisodeItem
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import com.example.data.repository.AnimeRepository
import com.example.download.DownloadManager
import com.example.download.model.DownloadStatus
import com.example.download.model.EpisodeLocalInventory
import com.example.download.model.QualityOption
import com.example.download.storage.DownloadStorage
import com.example.ui.components.DownloadConfigDialog
import com.example.ui.components.Media3PlayerView
import com.example.ui.screens.settings.PlayerSettingsPage
import com.example.ui.theme.AnimekoTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class MultiDubAndPlayerSettingsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var aniCliService: AniCliService

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        aniCliService = AniCliService()
    }

    @Test
    fun `Task 1 - PlayerSettingsPage removes sample preview text while preserving all settings and controls`() {
        composeTestRule.setContent {
            AnimekoTheme {
                PlayerSettingsPage(onBack = {})
            }
        }
        composeTestRule.waitForIdle()

        // Verify the sample/placeholder text is completely removed
        assertEquals(
            0,
            composeTestRule.onAllNodesWithText("Preview Subtitle", substring = true).fetchSemanticsNodes().size
        )
        assertEquals(
            0,
            composeTestRule.onAllNodesWithText("زیرنویس نمونه", substring = true).fetchSemanticsNodes().size
        )

        // Verify all actual player settings, descriptions, and controls remain intact
        composeTestRule.onNodeWithText("Player Settings").assertIsDisplayed()
        composeTestRule.onNodeWithText("Vertical Subtitle Position").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_subtitle_position_slider").assertIsDisplayed()
        composeTestRule.onNodeWithText("Bottom").assertIsDisplayed()
        composeTestRule.onNodeWithText("Higher").assertIsDisplayed()
        composeTestRule.onNodeWithText("Keep Screen Awake").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Save Playback Progress").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `Phase E Scenario 1 - Anime with multiple dub variants parses all HLS audio renditions`() {
        // Real HiAnime / ZokoAnime master.m3u8 structure for multi-dub anime (Overgeared / epId=149892)
        val serversHtml = """
            <div class="ps_-block ps_-block-sub servers-sub">
                <div class="item server-item" data-type="sub" data-id="642001" data-server-id="4"><a>Server 1</a></div>
            </div>
            <div class="ps_-block ps_-block-sub servers-dub">
                <div class="item server-item" data-type="dub" data-id="642002" data-server-id="4"><a>Server 1</a></div>
            </div>
        """.trimIndent()

        val masterM3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Portuguese — Brazil",LANGUAGE="por",DEFAULT=YES,AUTOSELECT=YES,URI="aud/a0/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Spanish — Latin America",LANGUAGE="spa",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a1/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Spanish — Spain",LANGUAGE="spa",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a2/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Arabic",LANGUAGE="ara",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a3/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="eng",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a4/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="French",LANGUAGE="fre",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a5/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="German",LANGUAGE="ger",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a6/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Hindi",LANGUAGE="hin",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a7/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Italian",LANGUAGE="ita",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a8/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Polish",LANGUAGE="pol",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a9/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Russian",LANGUAGE="rus",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a10/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Thai",LANGUAGE="tha",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a11/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Turkish",LANGUAGE="tur",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a12/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Vietnamese",LANGUAGE="vie",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a13/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Indonesian",LANGUAGE="ind",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a14/index.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1920x1080,AUDIO="aud"
            vid/v0/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1400000,RESOLUTION=1280x720,AUDIO="aud"
            vid/v1/index.m3u8
        """.trimIndent()

        val modes = aniCliService.parseAvailableServerModes(serversHtml)
        assertEquals(setOf("sub", "dub"), modes)

        val tracks = aniCliService.parseMasterPlaylistAudioTracks(
            "https://s2.ExampleCdn.com/hls/149892/master.m3u8",
            masterM3u8
        )
        assertEquals(15, tracks.size)

        val variants = aniCliService.buildAudioVariants(
            availableServerModes = modes,
            audioTracks = tracks,
            defaultAudioFromEmbed = "Japanese"
        )

        // Sub (Original) + 15 dub tracks = 16 variants
        assertEquals(16, variants.size)
        assertEquals("sub", variants.first().id)
        assertEquals("Sub (Original)", variants.first().label)
        assertTrue(variants.first().isSub)

        val englishDub = variants.firstOrNull { it.audioTrackName == "English" }
        assertNotNull(englishDub)
        assertEquals("English Dub", englishDub?.label)
        assertEquals("eng", englishDub?.languageCode)
        assertFalse(englishDub?.isSub ?: true)

        val hindiDub = variants.firstOrNull { it.audioTrackName == "Hindi" }
        assertNotNull(hindiDub)
        assertEquals("Hindi Dub", hindiDub?.label)

        val spanishLatinDub = variants.firstOrNull { it.audioTrackName == "Spanish — Latin America" }
        val spanishSpainDub = variants.firstOrNull { it.audioTrackName == "Spanish — Spain" }
        assertNotNull(spanishLatinDub)
        assertNotNull(spanishSpainDub)
        // Distinct variant IDs even though both share languageCode="spa"
        assertTrue(spanishLatinDub?.id != spanishSpainDub?.id)
    }

    @Test
    fun `Phase E Scenario 2 - Anime with only one dub variant exposes Sub and single English Dub`() {
        // Case A: Muxed sub/dub servers (e.g., Dan Da Dan / Solo Leveling)
        val serversHtml = """
            <div class="item server-item" data-type="sub" data-id="55401" data-server-id="4"><a>Server 1</a></div>
            <div class="item server-item" data-type="dub" data-id="55402" data-server-id="4"><a>Server 1</a></div>
        """.trimIndent()
        val modes = aniCliService.parseAvailableServerModes(serversHtml)
        val muxedVariants = aniCliService.buildAudioVariants(
            availableServerModes = modes,
            audioTracks = emptyList(),
            defaultAudioFromEmbed = "Japanese"
        )
        assertEquals(2, muxedVariants.size)
        assertEquals("Sub (Original)", muxedVariants[0].label)
        assertEquals("sub", muxedVariants[0].serverMode)
        assertEquals("English Dub", muxedVariants[1].label)
        assertEquals("dub", muxedVariants[1].serverMode)
        assertFalse(muxedVariants[1].isSub)

        // Case B: 2-track HLS (Japanese + English, e.g., Black Clover Season 2)
        val twoTrackM3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Japanese",LANGUAGE="jpn",DEFAULT=YES,AUTOSELECT=YES,URI="aud/a0/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="eng",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a1/index.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080,AUDIO="aud"
            vid/v0/index.m3u8
        """.trimIndent()
        val twoTracks = aniCliService.parseMasterPlaylistAudioTracks(
            "https://s1.ExampleCdn.com/hls/149955/master.m3u8",
            twoTrackM3u8
        )
        val hlsSingleDubVariants = aniCliService.buildAudioVariants(
            availableServerModes = modes,
            audioTracks = twoTracks,
            defaultAudioFromEmbed = "Japanese"
        )
        assertEquals(2, hlsSingleDubVariants.size)
        assertEquals("Sub (Original)", hlsSingleDubVariants[0].label)
        assertEquals("Japanese", hlsSingleDubVariants[0].audioTrackName)
        assertEquals("English Dub", hlsSingleDubVariants[1].label)
        assertEquals("English", hlsSingleDubVariants[1].audioTrackName)
    }

    @Test
    fun `Phase E Scenario 3 - Anime with no dubbed version exposes only Sub and never fabricates dubs`() {
        // Real HiAnime sub-only servers response (e.g., Bocchi the Rock! epId=16335)
        val subOnlyServersHtml = """
            <div class="ps_-block ps_-block-sub servers-sub">
                <div class="item server-item" data-type="sub" data-id="112001" data-server-id="4"><a>Server 1</a></div>
                <div class="item server-item" data-type="sub" data-id="112002" data-server-id="1"><a>Server 2</a></div>
            </div>
        """.trimIndent()

        val modes = aniCliService.parseAvailableServerModes(subOnlyServersHtml)
        assertEquals(setOf("sub"), modes)

        val variants = aniCliService.buildAudioVariants(
            availableServerModes = modes,
            audioTracks = emptyList(),
            defaultAudioFromEmbed = "Japanese"
        )

        assertEquals(1, variants.size)
        assertEquals(AudioVariantOption.SUB_ORIGINAL.id, variants.single().id)
        assertEquals("Sub (Original)", variants.single().label)
        assertTrue(variants.single().isSub)
    }

    @Test
    fun `Phase E Scenarios 4, 5, 6, 7 - Switching dub variants, moving across episodes, and persisting across restarts`() {
        val repo1 = AnimeRepository()
        repo1.initPersistence(context)

        val animeId = "anicli_overgeared-10469"

        // Default before any user selection is Sub (Original) (Scenario 7)
        assertEquals(AudioVariantOption.SUB_ORIGINAL.id, repo1.getSelectedAudioVariantId(animeId))

        // Build multi-dub variants for Episode 1 & Episode 2
        val masterM3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Japanese",LANGUAGE="jpn",DEFAULT=YES,AUTOSELECT=YES,URI="aud/a0/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="eng",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a1/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="German",LANGUAGE="ger",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a2/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Hindi",LANGUAGE="hin",DEFAULT=NO,AUTOSELECT=YES,URI="aud/a3/index.m3u8"
        """.trimIndent()
        val tracks = aniCliService.parseMasterPlaylistAudioTracks("https://cdn.example.com/ep1/master.m3u8", masterM3u8)
        val ep1Variants = aniCliService.buildAudioVariants(setOf("sub", "dub"), tracks, "Japanese")

        // Scenario 4: Switch between two available dub variants (English Dub -> Hindi Dub)
        val englishVariant = ep1Variants.first { it.audioTrackName == "English" }
        val hindiVariant = ep1Variants.first { it.audioTrackName == "Hindi" }

        repo1.setSelectedAudioVariantId(animeId, englishVariant.id)
        assertEquals(englishVariant.id, repo1.getSelectedAudioVariantId(animeId))
        val matchedEnglish = aniCliService.matchAudioVariant(ep1Variants, repo1.getSelectedAudioVariantId(animeId), "sub")
        assertEquals("English Dub", matchedEnglish.label)

        // Now switch to Hindi Dub
        repo1.setSelectedAudioVariantId(animeId, hindiVariant.id)
        assertEquals(hindiVariant.id, repo1.getSelectedAudioVariantId(animeId))
        val matchedHindi = aniCliService.matchAudioVariant(ep1Variants, repo1.getSelectedAudioVariantId(animeId), "sub")
        assertEquals("Hindi Dub", matchedHindi.label)

        // Scenario 5: Moving from Episode 1 to Episode 2 preserves the selected Hindi Dub variant
        val ep2Tracks = aniCliService.parseMasterPlaylistAudioTracks("https://cdn.example.com/ep2/master.m3u8", masterM3u8)
        val ep2Variants = aniCliService.buildAudioVariants(setOf("sub", "dub"), ep2Tracks, "Japanese")
        val ep2Matched = aniCliService.matchAudioVariant(ep2Variants, repo1.getSelectedAudioVariantId(animeId), "sub")
        assertEquals("Hindi Dub", ep2Matched.label)
        assertEquals("Hindi", ep2Matched.audioTrackName)

        // And if Episode 3 only has Sub (Original), it falls back gracefully without crashing
        val ep3SubOnlyVariants = aniCliService.buildAudioVariants(setOf("sub"), emptyList(), "Japanese")
        val ep3Matched = aniCliService.matchAudioVariant(ep3SubOnlyVariants, repo1.getSelectedAudioVariantId(animeId), "sub")
        assertEquals("Sub (Original)", ep3Matched.label)

        // Scenario 6: Restarting the application (new AnimeRepository instance reading SharedPreferences)
        val repoAfterRestart = AnimeRepository()
        repoAfterRestart.initPersistence(context)
        assertEquals(hindiVariant.id, repoAfterRestart.getSelectedAudioVariantId(animeId))

        // Verify another anime's selection is completely independent
        val otherAnimeId = "anicli_dan-da-dan-86"
        assertEquals(AudioVariantOption.SUB_ORIGINAL.id, repoAfterRestart.getSelectedAudioVariantId(otherAnimeId))
    }

    @Test
    fun `Phase E Scenario 8 - Downloads and local playback isolate dub variants from subbed files and preserve audio tracks`() {
        val subVariant = AudioVariantOption.SUB_ORIGINAL
        val englishDub = AudioVariantOption(
            id = "dub:eng:english",
            label = "English Dub",
            languageCode = "eng",
            serverMode = "dub",
            audioTrackName = "English",
            isSub = false
        )
        val hindiDub = AudioVariantOption(
            id = "dub:hin:hindi",
            label = "Hindi Dub",
            languageCode = "hin",
            serverMode = "dub",
            audioTrackName = "Hindi",
            isSub = false
        )

        // 1. Sub (Original) keeps exact legacy quality label and file name ("720p.ts")
        val subQualified = EpisodeLocalInventory.qualifyWithAudioVariant("720p", subVariant)
        assertEquals("720p", subQualified)
        assertEquals("720p.ts", DownloadStorage.formatVideoFileName(subQualified, "ts"))

        // 2. Dubbed downloads get distinct qualified labels and filenames so they never overwrite Sub or each other
        val engQualified = EpisodeLocalInventory.qualifyWithAudioVariant("720p", englishDub)
        val hinQualified = EpisodeLocalInventory.qualifyWithAudioVariant("720p", hindiDub)
        assertEquals("720p (English Dub)", engQualified)
        assertEquals("720p (Hindi Dub)", hinQualified)

        val engFileName = DownloadStorage.formatVideoFileName(engQualified, "ts")
        val hinFileName = DownloadStorage.formatVideoFileName(hinQualified, "ts")
        assertEquals("720p_English_Dub.ts", engFileName)
        assertEquals("720p_Hindi_Dub.ts", hinFileName)
        assertTrue(engFileName != "720p.ts")
        assertTrue(engFileName != hinFileName)

        // 3. EpisodeLocalInventory maps each file to its own distinct normalized key
        val tempDir = File(context.cacheDir, "test_multidub_ep1").apply {
            deleteRecursively()
            mkdirs()
        }
        val subFile = File(tempDir, "720p.ts").apply { writeBytes(ByteArray(2048) { 0x47 }) }
        val engFile = File(tempDir, "720p_English_Dub.ts").apply { writeBytes(ByteArray(2048) { 0x47 }) }
        val hinFile = File(tempDir, "720p_Hindi_Dub.ts").apply { writeBytes(ByteArray(2048) { 0x47 }) }

        val subKey = EpisodeLocalInventory.normalizeQualityLabel(subFile.nameWithoutExtension)
        val engKey = EpisodeLocalInventory.normalizeQualityLabel(engFile.nameWithoutExtension)
        val hinKey = EpisodeLocalInventory.normalizeQualityLabel(hinFile.nameWithoutExtension)

        assertEquals("720p", subKey)
        assertEquals("720p (English Dub)", engKey)
        assertEquals("720p (Hindi Dub)", hinKey)

        // 4. DownloadManager.resolvePlaybackSession preserves master HLS URL + videoHeightConstraint for multi-audio streams
        val downloadManager = DownloadManager.getInstance(context)
        val multiAudioStream = PlaybackStream(
            url = "https://cdn.example.com/hls/149892/master.m3u8",
            quality = "Auto (HLS)",
            subtitles = listOf(SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/subs/en.vtt")),
            availableAudioVariants = listOf(subVariant, englishDub, hindiDub),
            selectedAudioVariant = englishDub,
            hasSeparateAudioTracks = true
        )
        val onlineQualities = listOf(
            QualityOption(label = "1080p", height = 1080, streamUrl = "https://cdn.example.com/hls/149892/vid/v0/index.m3u8"),
            QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/hls/149892/vid/v1/index.m3u8")
        )

        val session = downloadManager.resolvePlaybackSession(
            animeId = "anicli_overgeared-10469",
            episodeNumber = "99",
            onlineStream = multiAudioStream,
            availableOnlineQualities = onlineQualities,
            requestedQuality = "1080p"
        )

        // Online qualities on a multi-audio HLS stream must use the master playlist URL + videoHeightConstraint
        // so ExoPlayer retains the #EXT-X-MEDIA:TYPE=AUDIO group when switching quality
        assertEquals("https://cdn.example.com/hls/149892/master.m3u8", session.activeVideoUrl)
        assertEquals(1080, session.videoHeightConstraint)
        assertEquals("1080p", session.selectedQualityLabel)
        assertFalse(session.isPlayingLocalVideo)

        tempDir.deleteRecursively()
    }

    @Test
    fun `Live Dub Switching inside Player - switches Dub A to Dub B and back to Dub A while preserving position, subtitle, and quality`() {
        val repo = AnimeRepository()
        repo.initPersistence(context)
        val animeId = "anicli_solo-leveling-live-test"
        val episodeNumber = "5"

        val subVariant = AudioVariantOption.SUB_ORIGINAL
        val englishDub = AudioVariantOption.ENGLISH_DUB
        val hindiDub = AudioVariantOption(
            id = "dub:hin:hindi",
            label = "Hindi Dub",
            languageCode = "hin",
            serverMode = "dub",
            audioTrackName = "Hindi",
            audioGroupId = "aud",
            audioUri = "https://cdn.example.com/hls/ep5/aud/hin.m3u8",
            isSub = false
        )
        val unavailableSpanishDub = AudioVariantOption(
            id = "dub:spa:spanish",
            label = "Spanish Dub",
            languageCode = "spa",
            serverMode = "dub",
            audioTrackName = "Spanish",
            isSub = false
        )
        val allVariants = listOf(subVariant, englishDub, hindiDub, unavailableSpanishDub)
        val subtitles = listOf(
            SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/subs/en.vtt"),
            SubtitleTrack(language = "ar", label = "Arabic", url = "https://cdn.example.com/subs/ar.vtt")
        )

        val initialSubStream = PlaybackStream(
            url = "https://cdn.example.com/hls/ep5/sub/master.m3u8",
            quality = "Auto (HLS)",
            subtitles = subtitles,
            availableAudioVariants = allVariants,
            selectedAudioVariant = subVariant,
            hasSeparateAudioTracks = false
        )

        val resolvedRequests = mutableListOf<String>()
        var lastSelectedVariantCallback: AudioVariantOption? = null
        var lastReportedResumePos: Long = -1L

        try {
            composeTestRule.setContent {
                AnimekoTheme {
                    Media3PlayerView(
                        stream = initialSubStream,
                        title = "Solo Leveling",
                        subtitle = "EP 5",
                        animeId = animeId,
                        episodeNumber = episodeNumber,
                        initialPositionMs = 142_000L,
                        onAudioVariantSelected = { variant, resumePosMs ->
                            lastSelectedVariantCallback = variant
                            lastReportedResumePos = resumePosMs
                            repo.setSelectedAudioVariantId(animeId, variant.id)
                        },
                        onResolveAudioVariantStream = { requestedVariant ->
                            resolvedRequests.add(requestedVariant.id)
                            when (requestedVariant.id) {
                                subVariant.id -> initialSubStream
                                englishDub.id -> initialSubStream.copy(
                                    url = "https://cdn.example.com/hls/ep5/dub_en/master.m3u8",
                                    selectedAudioVariant = englishDub
                                )
                                hindiDub.id -> initialSubStream.copy(
                                    url = "https://cdn.example.com/hls/ep5/dub_multi/master.m3u8",
                                    selectedAudioVariant = hindiDub,
                                    hasSeparateAudioTracks = true
                                )
                                else -> null
                            }
                        },
                        onBack = {}
                    )
                }
            }
            composeTestRule.mainClock.autoAdvance = false
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.waitForIdle()

            // 1. Verify player starts on Dub A (Sub (Original))
            composeTestRule.onNodeWithTag("player_active_dub_badge")
                .assertIsDisplayed()
                .assertTextContains("Sub (Original)", substring = true)

            // 2. Open Audio / Dub dialog inside the player and switch from Dub A (Sub) to Dub B (English Dub)
            composeTestRule.onNodeWithTag("player_audio_variant_button").performClick()
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("player_audio_option_${englishDub.id}").performClick()
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.waitForIdle()

            // 3. Verify that the new Dub B stream was resolved, persisted, resumed near the previous timestamp, and applied to the active player UI
            assertTrue(resolvedRequests.contains(englishDub.id))
            assertEquals(englishDub.id, lastSelectedVariantCallback?.id)
            assertEquals(142_000L, lastReportedResumePos)
            assertEquals(englishDub.id, repo.getSelectedAudioVariantId(animeId))
            composeTestRule.onNodeWithTag("player_active_dub_badge")
                .assertIsDisplayed()
                .assertTextContains("English", substring = true)

            // 4. Test unavailable Dub (Spanish Dub) -> should show error banner and retain English Dub without mutating preference
            composeTestRule.onNodeWithTag("player_audio_variant_button").performClick()
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("player_audio_option_${unavailableSpanishDub.id}").performClick()
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("player_dub_switch_error").assertIsDisplayed()
            // Active Dub remains English Dub and global preference was NOT changed to Spanish Dub
            assertEquals(englishDub.id, repo.getSelectedAudioVariantId(animeId))
            composeTestRule.onNodeWithTag("player_active_dub_badge")
                .assertTextContains("English", substring = true)

            // 5. Switch back to Dub A (Sub (Original)) without leaving the player
            composeTestRule.onNodeWithTag("player_audio_variant_button").performClick()
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("player_audio_option_${subVariant.id}").performClick()
            composeTestRule.mainClock.advanceTimeBy(100)
            composeTestRule.waitForIdle()

            assertEquals(subVariant.id, lastSelectedVariantCallback?.id)
            assertEquals(subVariant.id, repo.getSelectedAudioVariantId(animeId))
            composeTestRule.onNodeWithTag("player_active_dub_badge")
                .assertTextContains("Sub (Original)", substring = true)
        } finally {
            composeTestRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun `Download Popup Dub Selector - selects independent Dub for download without mutating global playback preference and isolates Dub files`() = runBlocking {
        val downloadManager = DownloadManager.getInstance(context)

        val animeId = "anicli_multidub-download-test"
        val animeTitle = "Overgeared MultiDub"
        val episode = EpisodeItem(
            id = "149892",
            number = "1",
            title = "Episode 1",
            source = com.example.data.models.AnimeSource.ANI_CLI,
            animeId = animeId,
            animeTitle = animeTitle
        )

        // Clean any prior test downloads for this episode
        downloadManager.deleteEpisodeDownloads(animeId, animeTitle, episode.number)

        val subVariant = AudioVariantOption.SUB_ORIGINAL
        val englishDub = AudioVariantOption.ENGLISH_DUB
        val hindiDub = AudioVariantOption(
            id = "dub:hin:hindi",
            label = "Hindi Dub",
            languageCode = "hin",
            serverMode = "dub",
            audioTrackName = "Hindi",
            audioGroupId = "aud",
            audioUri = "https://cdn.example.com/hls/149892/aud/hin.m3u8",
            isSub = false
        )
        val variants = listOf(subVariant, englishDub, hindiDub)

        val repo = object : AnimeRepository(context = context) {
            override suspend fun resolveStream(
                episode: EpisodeItem,
                animeTitle: String,
                animeAliases: List<String>,
                requestedAudioVariantId: String?,
                persistSelection: Boolean,
                allowFallback: Boolean
            ): PlaybackStream? {
                val effectiveId = requestedAudioVariantId ?: getSelectedAudioVariantId(episode.animeId)
                val chosen = variants.firstOrNull { it.id == effectiveId } ?: subVariant
                if (persistSelection && !requestedAudioVariantId.isNullOrBlank() && episode.animeId.isNotBlank()) {
                    setSelectedAudioVariantId(episode.animeId, chosen.id)
                }
                return PlaybackStream(
                    url = "https://cdn.example.com/hls/149892/${chosen.serverMode}/master.m3u8",
                    quality = "Auto (HLS)",
                    subtitles = listOf(SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/subs/en.vtt")),
                    availableAudioVariants = variants,
                    selectedAudioVariant = chosen,
                    hasSeparateAudioTracks = true
                )
            }

            override suspend fun inspectStreamQualities(stream: PlaybackStream): List<QualityOption> {
                return listOf(
                    QualityOption(label = "1080p", height = 1080, streamUrl = "${stream.url.substringBeforeLast("/")}/1080p.m3u8"),
                    QualityOption(label = "720p", height = 720, streamUrl = "${stream.url.substringBeforeLast("/")}/720p.m3u8")
                )
            }
        }
        repo.initPersistence(context)

        // User's global playback preference is Sub (Original)
        repo.setSelectedAudioVariantId(animeId, subVariant.id)
        assertEquals(subVariant.id, repo.getSelectedAudioVariantId(animeId))

        var capturedStreamForDownload: PlaybackStream? = null
        var capturedQualityOption: QualityOption? = null

        composeTestRule.setContent {
            AnimekoTheme {
                DownloadConfigDialog(
                    animeId = animeId,
                    animeTitle = animeTitle,
                    episode = episode,
                    animeAliases = emptyList(),
                    repository = repo,
                    onDismiss = {},
                    onConfirmDownloadWithQualities = { resolvedStream, qualityOption, _, _ ->
                        capturedStreamForDownload = resolvedStream
                        capturedQualityOption = qualityOption
                    }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Verify Audio / Dub selector is displayed with all 3 available variants
        composeTestRule.onNodeWithTag("download_audio_variant_selector").assertIsDisplayed()
        composeTestRule.onNodeWithTag("download_audio_chip_${subVariant.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("download_audio_chip_${englishDub.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("download_audio_chip_${hindiDub.id}").assertIsDisplayed()

        // Select English Dub inside the Download Popup
        composeTestRule.onNodeWithTag("download_audio_chip_${englishDub.id}").performClick()
        composeTestRule.waitForIdle()

        // Scroll to and confirm download
        composeTestRule.onNodeWithTag("confirm_download_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        // Global playback preference MUST remain Sub (Original) (not mutated by Download Popup)
        assertEquals(subVariant.id, repo.getSelectedAudioVariantId(animeId))
        assertNotNull(capturedStreamForDownload)
        assertEquals(englishDub.id, capturedStreamForDownload?.selectedAudioVariant?.id)
        assertNotNull(capturedQualityOption)

        // Now verify downloading two different Dub variants of the same episode never overwrites each other
        val engQualifiedQuality = EpisodeLocalInventory.qualifyWithAudioVariant("720p", englishDub)
        val hinQualifiedQuality = EpisodeLocalInventory.qualifyWithAudioVariant("720p", hindiDub)
        assertEquals("720p (English Dub)", engQualifiedQuality)
        assertEquals("720p (Hindi Dub)", hinQualifiedQuality)

        val engFile = DownloadStorage.getDestinationFile(context, animeTitle, episode.number, "ts", engQualifiedQuality)
        val hinFile = DownloadStorage.getDestinationFile(context, animeTitle, episode.number, "ts", hinQualifiedQuality)
        val videosDir = engFile.parentFile!!
        assertEquals("720p_English_Dub.ts", engFile.name)
        assertEquals("720p_Hindi_Dub.ts", hinFile.name)

        // Write distinct payloads for English Dub and Hindi Dub
        engFile.writeBytes("ENGLISH_DUB_TS_DATA_".repeat(120).toByteArray())
        hinFile.writeBytes("HINDI_DUB_TS_DATA_".repeat(120).toByteArray())

        // Verify both files exist simultaneously and have distinct contents
        assertTrue(engFile.exists())
        assertTrue(hinFile.exists())
        assertTrue(engFile.readText().startsWith("ENGLISH_DUB_TS_DATA_"))
        assertTrue(hinFile.readText().startsWith("HINDI_DUB_TS_DATA_"))

        // Verify EpisodeLocalInventory distinguishes downloaded status per Dub variant
        val inventory = downloadManager.getEpisodeLocalInventory(animeId, episode.number, animeTitle)
        val opt720 = QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/720p.m3u8")
        assertTrue(inventory.isQualityDownloaded(opt720, englishDub))
        assertTrue(inventory.isQualityDownloaded(opt720, hindiDub))
        assertFalse(inventory.isQualityDownloaded(opt720, subVariant))

        // Verify validateDownloadSelection treats Sub (Original) 720p as NOT yet downloaded while English Dub 720p IS downloaded
        val optNoneSub = com.example.download.model.DownloadSubtitleOption(
            language = "none",
            label = "None (No subtitle)",
            url = "",
            isNone = true
        )
        val validationForEng = downloadManager.validateDownloadSelection(
            animeId = animeId,
            animeTitle = animeTitle,
            episodeNumber = episode.number,
            qualityOption = opt720,
            subtitleOption = optNoneSub,
            audioVariant = englishDub
        )
        assertTrue(validationForEng is com.example.download.model.DownloadSelectionValidation.AlreadyDownloaded)

        val validationForSub = downloadManager.validateDownloadSelection(
            animeId = animeId,
            animeTitle = animeTitle,
            episodeNumber = episode.number,
            qualityOption = opt720,
            subtitleOption = optNoneSub,
            audioVariant = subVariant
        )
        assertTrue(
            validationForSub is com.example.download.model.DownloadSelectionValidation.Valid &&
                (validationForSub as com.example.download.model.DownloadSelectionValidation.Valid).downloadVideo
        )

        // Verify safe episode deletion removes all Dub variants and their files
        val deleteSuccess = downloadManager.deleteEpisodeDownloads(animeId, animeTitle, episode.number)
        assertTrue(deleteSuccess)
        assertFalse(engFile.exists())
        assertFalse(hinFile.exists())
        assertFalse(videosDir.exists())
    }
}

