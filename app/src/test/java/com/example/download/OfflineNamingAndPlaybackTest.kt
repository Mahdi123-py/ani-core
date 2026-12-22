package com.example.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.AnimeSource
import com.example.data.models.AudioVariantOption
import com.example.data.models.PlaybackStream
import com.example.download.database.DownloadRepository
import com.example.download.model.DownloadRecord
import com.example.download.model.DownloadState
import com.example.download.model.EpisodeLocalInventory
import com.example.download.model.QualityOption
import com.example.download.storage.DownloadStorage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineNamingAndPlaybackTest {

    private lateinit var context: Context
    private lateinit var downloadManager: DownloadManager
    private lateinit var repository: DownloadRepository
    private val createdRoots = mutableListOf<File>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        repository = DownloadRepository.getInstance(context)
        repository.deleteAllDownloads(deleteFiles = true)
        downloadManager = DownloadManager.getInstance(context)
    }

    @After
    fun tearDown() {
        createdRoots.forEach { it.deleteRecursively() }
        createdRoots.clear()
        repository.deleteAllDownloads(deleteFiles = true)
    }

    @Test
    fun formatDescriptiveVideoFileName_includesAllFieldsAndSanitizesSpecialChars() {
        val dubName = DownloadStorage.formatDescriptiveVideoFileName(
            animeTitle = "Solo Leveling: Arise / S2?*",
            provider = "Miruro",
            episodeNumber = "12",
            quality = "1080p",
            audioLabel = "English (Dub)",
            extension = "ts"
        )
        assertEquals("Solo_Leveling_Arise_S2_Miruro_Episode_12_1080p_English_Dub.ts", dubName)

        val subName = DownloadStorage.formatDescriptiveVideoFileName(
            animeTitle = "Frieren: Beyond Journey's End",
            provider = "HiAnime",
            episodeNumber = "12.5",
            quality = "720p",
            audioLabel = "Sub (Original)",
            extension = "ts"
        )
        assertEquals("Frieren_Beyond_Journey_s_End_HiAnime_Episode_12.5_720p_Sub.ts", subName)
    }

    @Test
    fun formatDescriptiveVideoFileName_truncatesOnlyTitleSoMetadataSuffixIsPreserved() {
        val veryLongTitle = "A".repeat(160)
        val name = DownloadStorage.formatDescriptiveVideoFileName(
            animeTitle = veryLongTitle,
            provider = "Miruro",
            episodeNumber = "7",
            quality = "1080p",
            audioLabel = "Hindi Dub",
            extension = "ts"
        )
        assertTrue("Expected suffix preserved in $name", name.endsWith("_Miruro_Episode_7_1080p_Hindi_Dub.ts"))
        assertTrue("Expected bounded filename length, got ${name.length}", name.length <= 130)
    }

    @Test
    fun formatDescriptiveVideoFileName_avoidsCollisionsAcrossProvidersQualitiesAndAudio() {
        val names = listOf(
            DownloadStorage.formatDescriptiveVideoFileName("One Piece", "Miruro", "1", "1080p", "Sub"),
            DownloadStorage.formatDescriptiveVideoFileName("One Piece", "HiAnime", "1", "1080p", "Sub"),
            DownloadStorage.formatDescriptiveVideoFileName("One Piece", "Miruro", "1", "720p", "Sub"),
            DownloadStorage.formatDescriptiveVideoFileName("One Piece", "Miruro", "1", "1080p", "English Dub")
        )
        assertEquals(4, names.toSet().size)
    }

    @Test
    fun parseVideoFileMetadata_supportsBothDescriptiveAndLegacyFilenames() {
        val descriptiveDub = DownloadStorage.parseVideoFileMetadata(
            "Anime_Name_Miruro_Episode_12_1080p_English_Dub"
        )
        assertNotNull(descriptiveDub)
        assertEquals("1080p (English Dub)", descriptiveDub?.qualityLabel)
        assertEquals(1080, descriptiveDub?.height)
        assertEquals("English Dub", descriptiveDub?.dubQualifier)
        assertEquals("Miruro", descriptiveDub?.providerToken)
        assertEquals("12", descriptiveDub?.episodeNumber)

        val descriptiveSub = DownloadStorage.parseVideoFileMetadata(
            "Frieren_HiAnime_Episode_3_720p_Sub"
        )
        assertNotNull(descriptiveSub)
        assertEquals("720p", descriptiveSub?.qualityLabel)
        assertEquals(720, descriptiveSub?.height)
        assertNull(descriptiveSub?.dubQualifier)

        val legacyPlain = DownloadStorage.parseVideoFileMetadata("720p")
        assertEquals("720p", legacyPlain?.qualityLabel)
        assertNull(legacyPlain?.dubQualifier)

        val legacyDub = DownloadStorage.parseVideoFileMetadata("1080p_English_Dub")
        assertEquals("1080p (English Dub)", legacyDub?.qualityLabel)
        assertEquals("English Dub", legacyDub?.dubQualifier)

        assertEquals(
            "1080p (English Dub)",
            EpisodeLocalInventory.normalizeQualityLabel("Anime_Name_Miruro_Episode_12_1080p_English_Dub")
        )
        assertEquals(
            "720p",
            EpisodeLocalInventory.normalizeQualityLabel("Frieren_HiAnime_Episode_3_720p_Sub")
        )
        assertEquals(
            "720p",
            EpisodeLocalInventory.normalizeQualityLabel("720p")
        )
    }

    @Test
    fun legacyFileInEpisodeVideosDir_isPreservedWithoutRenamingAndRemainsPlayable() {
        val legacyFile = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = "Legacy Show",
            episodeNumber = "1",
            quality = "720p",
            extension = "ts"
        )
        createdRoots.add(DownloadStorage.getAnimeDirectory(context, "Legacy Show"))
        legacyFile.parentFile?.mkdirs()
        legacyFile.writeBytes(ByteArray(4096) { 0x47 })

        val record = DownloadRecord(
            downloadId = "legacy-ep1-720p",
            animeId = "legacy-1",
            animeTitle = "Legacy Show",
            episodeId = "ep-1",
            episodeNumber = "1",
            episodeTitle = "Episode 1",
            provider = AnimeSource.HIANIME.displayName,
            quality = "720p",
            sourceUrl = "https://cdn.example.com/legacy/720p.m3u8",
            filePath = legacyFile.absolutePath,
            status = DownloadState.COMPLETED,
            totalBytes = 4096L,
            downloadedBytes = 4096L
        )
        repository.saveOrUpdate(record)
        repository.loadAndReconcile()

        val afterReconcile = repository.getRecord("legacy-ep1-720p")
        assertEquals(DownloadState.COMPLETED, afterReconcile?.status)
        assertEquals(legacyFile.absolutePath, afterReconcile?.filePath)
        assertTrue(legacyFile.name == "720p.ts" && legacyFile.exists())

        val launch = downloadManager.resolveOfflinePlaybackForRecord("legacy-ep1-720p")
        assertTrue(launch is DownloadManager.OfflinePlaybackLaunchResult.Ready)
        val ready = launch as DownloadManager.OfflinePlaybackLaunchResult.Ready
        assertEquals(legacyFile.toURI().toString(), ready.stream.url)
    }

    @Test
    fun resolveOfflinePlaybackForRecord_selectsExactVariantAndMatchesDetailLocalStream() {
        val subFile = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = "Dual Show",
            episodeNumber = "12",
            quality = "720p",
            provider = "Miruro",
            audioLabel = "Sub"
        )
        val dubFile = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = "Dual Show",
            episodeNumber = "12",
            quality = "1080p",
            provider = "Miruro",
            audioLabel = "English Dub"
        )
        createdRoots.add(DownloadStorage.getAnimeDirectory(context, "Dual Show"))
        subFile.parentFile?.mkdirs()
        subFile.writeBytes(ByteArray(4096) { 0x47 })
        dubFile.writeBytes(ByteArray(8192) { 0x47 })

        val subRecord = DownloadRecord(
            downloadId = "dual-sub-720p",
            animeId = "miruro:dual",
            animeTitle = "Dual Show",
            episodeId = "ep-12",
            episodeNumber = "12",
            episodeTitle = "Final Battle",
            provider = AnimeSource.MIRURO.displayName,
            quality = "720p",
            selectedAudioVariantId = "sub",
            selectedAudioVariantLabel = "Sub (Original)",
            selectedSubtitleLang = "en",
            selectedSubtitleLabel = "English",
            sourceUrl = "https://cdn.example.com/sub.m3u8",
            filePath = subFile.absolutePath,
            status = DownloadState.COMPLETED,
            totalBytes = 4096L,
            downloadedBytes = 4096L
        )
        val dubVariant = AudioVariantOption(
            id = "dub:english",
            label = "English (Dub)",
            shortLabel = "English Dub",
            isSub = false,
            serverMode = "dub"
        )
        val dubRecord = DownloadRecord(
            downloadId = "dual-dub-1080p",
            animeId = "miruro:dual",
            animeTitle = "Dual Show",
            episodeId = "ep-12",
            episodeNumber = "12",
            episodeTitle = "Final Battle",
            provider = AnimeSource.MIRURO.displayName,
            quality = "1080p (English Dub)",
            selectedAudioVariantId = dubVariant.id,
            selectedAudioVariantLabel = dubVariant.label,
            selectedSubtitleLang = "none",
            selectedSubtitleLabel = "None",
            sourceUrl = "https://cdn.example.com/dub.m3u8",
            filePath = dubFile.absolutePath,
            status = DownloadState.COMPLETED,
            totalBytes = 8192L,
            downloadedBytes = 8192L
        )
        repository.saveOrUpdate(subRecord)
        repository.saveOrUpdate(dubRecord)

        // Download Manager exact launch for the 1080p English Dub record
        val launch = downloadManager.resolveOfflinePlaybackForRecord("dual-dub-1080p")
        assertTrue(launch is DownloadManager.OfflinePlaybackLaunchResult.Ready)
        val ready = launch as DownloadManager.OfflinePlaybackLaunchResult.Ready
        assertEquals(dubFile.toURI().toString(), ready.stream.url)
        assertEquals("1080p", ready.baseQualityLabel)
        assertEquals("Off", ready.preferredSubtitleLabel)
        assertEquals(dubVariant.id, ready.stream.selectedAudioVariant?.id)
        assertEquals(2, ready.availableOfflineAudioVariants.size)

        // Parity with DetailScreen's getLocalPlaybackStream
        val detailStream = downloadManager.getLocalPlaybackStream(
            animeId = "miruro:dual",
            episodeNumber = "12",
            requestedAudioVariant = dubVariant
        )
        assertNotNull(detailStream)
        assertEquals(ready.stream.url, detailStream?.url)
        assertEquals(ready.stream.selectedAudioVariant?.id, detailStream?.selectedAudioVariant?.id)

        // Player session resolution with explicit offline launch must auto-select 1080p local file and never stream
        val session = downloadManager.resolvePlaybackSession(
            animeId = "miruro:dual",
            episodeNumber = "12",
            onlineStreamUrl = "https://cdn.example.com/online-master.m3u8",
            onlineQualities = listOf(
                QualityOption("1080p", height = 1080, streamUrl = "https://cdn.example.com/online-1080.m3u8"),
                QualityOption("720p", height = 720, streamUrl = "https://cdn.example.com/online-720.m3u8")
            ),
            requestedQuality = ready.baseQualityLabel,
            requestedSubtitleLabel = ready.preferredSubtitleLabel,
            selectedAudioVariant = ready.stream.selectedAudioVariant,
            animeTitle = "Dual Show",
            preferredLocalFilePath = ready.record.filePath,
            forceOfflineOnly = true
        )
        assertTrue(session.isPlayingLocalVideo)
        assertEquals("1080p", session.selectedQualityLabel)
        assertEquals(dubFile.toURI().toString(), session.activeVideoUrl)
        assertFalse(session.activeVideoUrl.startsWith("http"))
        val q1080 = session.availableQualities.firstOrNull { it.label == "1080p" }
        assertNotNull(q1080)
        assertTrue(q1080!!.isDownloaded)
        assertEquals("", q1080.onlineStreamUrl)
    }

    @Test
    fun resolveOfflinePlaybackForRecord_returnsUnavailableAndMarksMissingWhenFileDeletedOrIncomplete() {
        val missingFile = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = "Missing Show",
            episodeNumber = "5",
            quality = "1080p",
            provider = "HiAnime",
            audioLabel = "Sub"
        )
        createdRoots.add(DownloadStorage.getAnimeDirectory(context, "Missing Show"))

        repository.saveOrUpdate(
            DownloadRecord(
                downloadId = "missing-ep5",
                animeId = "hi-missing",
                animeTitle = "Missing Show",
                episodeId = "ep-5",
                episodeNumber = "5",
                episodeTitle = "Episode 5",
                provider = AnimeSource.HIANIME.displayName,
                quality = "1080p",
                sourceUrl = "https://cdn.example.com/online.m3u8",
                filePath = missingFile.absolutePath,
                status = DownloadState.COMPLETED,
                totalBytes = 10000L,
                downloadedBytes = 10000L
            )
        )

        val result = downloadManager.resolveOfflinePlaybackForRecord("missing-ep5")
        assertTrue(result is DownloadManager.OfflinePlaybackLaunchResult.Unavailable)
        assertEquals(DownloadState.MISSING, repository.getRecord("missing-ep5")?.status)

        // Force-offline session must also refuse to fall back to the online URL
        val session = downloadManager.resolvePlaybackSession(
            animeId = "hi-missing",
            episodeNumber = "5",
            onlineStream = PlaybackStream(url = "https://cdn.example.com/online.m3u8", quality = "1080p"),
            requestedQuality = "1080p",
            animeTitle = "Missing Show",
            preferredLocalFilePath = missingFile.absolutePath,
            forceOfflineOnly = true
        )
        assertEquals("", session.activeVideoUrl)
        assertFalse(session.isPlayingLocalVideo)
    }
}
