package com.example.download

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.MainActivity
import com.example.data.anicli.AniCliService
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.data.models.PlaybackStream
import com.example.data.models.SubtitleTrack
import com.example.download.database.DownloadRepository
import com.example.download.model.DownloadRecord
import com.example.download.model.DownloadSelectionValidation
import com.example.download.model.DownloadState
import com.example.download.model.DownloadSubtitleOption
import com.example.download.model.QualityOption
import com.example.download.service.DownloadForegroundService
import com.example.download.service.DownloadNotificationManager
import com.example.download.storage.DownloadStorage
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadManagerTest {

    private lateinit var context: Context
    private lateinit var repository: DownloadRepository
    private lateinit var downloadManager: DownloadManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        repository = DownloadRepository.getInstance(context)
        repository.deleteAllDownloads(deleteFiles = true)
        downloadManager = DownloadManager.getInstance(context)
    }

    @Test
    fun `test filename sanitization prevents path traversal and invalid characters`() {
        val unsafeName = "../../Dangerous Anime : Season <1>? *\"|/\\"
        val safeName = DownloadStorage.sanitizeFileName(unsafeName)

        assertFalse(safeName.contains(".."))
        assertFalse(safeName.contains("/"))
        assertFalse(safeName.contains("\\"))
        assertFalse(safeName.contains(":"))
        assertFalse(safeName.contains("*"))
        assertFalse(safeName.contains("?"))
        assertFalse(safeName.contains("<"))
        assertFalse(safeName.contains(">"))
        assertTrue(safeName.isNotBlank())
    }

    @Test
    fun `test Scenario 1 and 2 - episode folder structure with separate Videos and Subtitles directories and no collisions across episodes or qualities`() {
        val ep1Video720 = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = "Frieren Beyond Journey's End",
            episodeNumber = "01",
            extension = "ts",
            quality = "720p"
        )
        val ep1Video1080 = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = "Frieren Beyond Journey's End",
            episodeNumber = "1",
            extension = "ts",
            quality = "1080p"
        )
        val ep2Video720 = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = "Frieren Beyond Journey's End",
            episodeNumber = "2",
            extension = "ts",
            quality = "720p"
        )

        val ep1SubPersian = DownloadStorage.getSubtitleDestinationFile(
            context = context,
            animeTitle = "Frieren Beyond Journey's End",
            episodeNumber = "1",
            languageCode = "fa",
            subtitleLabel = "Persian",
            extension = "vtt"
        )
        val ep1SubEnglish = DownloadStorage.getSubtitleDestinationFile(
            context = context,
            animeTitle = "Frieren Beyond Journey's End",
            episodeNumber = "1",
            languageCode = "en",
            subtitleLabel = "English",
            extension = "vtt"
        )

        // Verify exact folder hierarchy: Downloads/AniCore/<Anime>/E1/Videos/<Quality>.ts
        assertEquals("720p.ts", ep1Video720.name)
        assertEquals("Videos", ep1Video720.parentFile?.name)
        assertEquals("E1", ep1Video720.parentFile?.parentFile?.name)
        assertTrue(ep1Video720.absolutePath.contains("AniCore"))
        assertFalse(ep1Video720.absolutePath.contains("../"))

        // Episode "01" and "1" normalize to the same "E1" folder, while 720p and 1080p are distinct files
        assertEquals(ep1Video720.parentFile, ep1Video1080.parentFile)
        assertEquals("1080p.ts", ep1Video1080.name)
        assertFalse(ep1Video720.absolutePath == ep1Video1080.absolutePath)

        // Episode 2 has its own E2/Videos/720p.ts path
        assertEquals("720p.ts", ep2Video720.name)
        assertEquals("Videos", ep2Video720.parentFile?.name)
        assertEquals("E2", ep2Video720.parentFile?.parentFile?.name)
        assertFalse(ep1Video720.absolutePath == ep2Video720.absolutePath)

        // Subtitles live in E1/Subtitles/Persian.vtt and E1/Subtitles/English.vtt
        assertEquals("Persian.vtt", ep1SubPersian.name)
        assertEquals("Subtitles", ep1SubPersian.parentFile?.name)
        assertEquals("E1", ep1SubPersian.parentFile?.parentFile?.name)

        assertEquals("English.vtt", ep1SubEnglish.name)
        assertEquals("Subtitles", ep1SubEnglish.parentFile?.name)
        assertEquals("E1", ep1SubEnglish.parentFile?.parentFile?.name)
        assertFalse(ep1SubPersian.absolutePath == ep1SubEnglish.absolutePath)
    }

    @Test
    fun `test Scenario 3 - legacy flat downloads and metadata migrate safely and idempotently to episode Videos and Subtitles folders`() {
        val animeDir = DownloadStorage.getAnimeDirectory(context, "Bleach TYBW")
        val legacyVideoFile = File(animeDir, "Bleach TYBW - S01E01.ts")
        val legacySubFile = File(animeDir, "Bleach TYBW - S01E01.fa.vtt")
        val videoBytes = ByteArray(4096) { 0x47 }
        val subText = "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nسلام"
        legacyVideoFile.writeBytes(videoBytes)
        legacySubFile.writeText(subText)

        val legacyRecord = DownloadRecord(
            downloadId = "dl_bleach_1",
            animeId = "bleach-tybw",
            animeTitle = "Bleach TYBW",
            episodeId = "ep-1",
            episodeNumber = "1",
            episodeTitle = "Episode 1",
            provider = "ani-cli",
            quality = "720p",
            sourceUrl = "https://cdn.example.com/bleach/ep1.m3u8",
            filePath = legacyVideoFile.absolutePath,
            subtitleFilePath = legacySubFile.absolutePath,
            selectedSubtitleLang = "fa",
            selectedSubtitleLabel = "Persian",
            subtitlesJson = """[{"language":"fa","label":"Persian","url":"${legacySubFile.toURI()}","isDefault":true}]""",
            status = DownloadState.COMPLETED,
            downloadedBytes = videoBytes.size.toLong(),
            totalBytes = videoBytes.size.toLong()
        )
        repository.saveOrUpdate(legacyRecord)

        // Trigger reconciliation + migration
        repository.loadAndReconcile()

        val migratedRecord = repository.getRecord("dl_bleach_1")
        assertNotNull(migratedRecord)
        assertEquals(DownloadState.COMPLETED, migratedRecord?.status)

        val migratedVideoFile = File(migratedRecord!!.filePath)
        val migratedSubFile = File(migratedRecord.subtitleFilePath)

        assertTrue(migratedVideoFile.exists())
        assertEquals("720p.ts", migratedVideoFile.name)
        assertEquals("Videos", migratedVideoFile.parentFile?.name)
        assertEquals("E1", migratedVideoFile.parentFile?.parentFile?.name)
        assertArrayEquals(videoBytes, migratedVideoFile.readBytes())
        assertFalse("Legacy video file should be removed after verified migration", legacyVideoFile.exists())

        assertTrue(migratedSubFile.exists())
        assertEquals("Persian.vtt", migratedSubFile.name)
        assertEquals("Subtitles", migratedSubFile.parentFile?.name)
        assertEquals("E1", migratedSubFile.parentFile?.parentFile?.name)
        assertEquals(subText, migratedSubFile.readText())
        assertFalse("Legacy subtitle file should be removed after verified migration", legacySubFile.exists())

        // Verify idempotency: running loadAndReconcile again preserves everything intact
        repository.loadAndReconcile()
        val afterSecondRun = repository.getRecord("dl_bleach_1")
        assertEquals(migratedVideoFile.absolutePath, afterSecondRun?.filePath)
        assertEquals(migratedSubFile.absolutePath, afterSecondRun?.subtitleFilePath)
        assertTrue(migratedVideoFile.exists())
        assertTrue(migratedSubFile.exists())

        // Verify local playback resolves the migrated video and subtitle
        val session = downloadManager.resolvePlaybackSession(
            animeId = "bleach-tybw",
            episodeNumber = "1"
        )
        assertTrue(session.isPlayingLocalVideo)
        assertEquals(migratedVideoFile.toURI().toString(), session.activeVideoUrl)
        assertEquals("Persian", session.selectedSubtitleLabel)
        assertTrue(session.availableSubtitles.first { it.label == "Persian" }.isDownloaded)

        migratedVideoFile.delete()
        migratedSubFile.delete()
    }

    @Test
    fun `test Scenario 4 and 5 - direct HTTP download pause and true resume continues from saved byte offset using HTTP 206 Range`(): Unit = runBlocking {
        // Prepare 160 KB deterministic binary payload (starts with 0x47 sync byte)
        val fullPayload = ByteArray(160 * 1024) { idx -> if (idx == 0) 0x47 else ((idx * 31) and 0xFF).toByte() }
        val splitOffset = 64 * 1024 // Pause after first 64 KB
        val pauseFlag = AtomicBoolean(false)
        val recordedRangeHeaders = mutableListOf<String?>()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val rangeHeader = req.header("Range")
                recordedRangeHeaders.add(rangeHeader)

                if (rangeHeader == null) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", fullPayload.size.toString())
                        .header("ETag", "\"etag-ep1-mp4\"")
                        .body(fullPayload.toResponseBody("video/mp4".toMediaType()))
                        .build()
                } else {
                    // Resumed request with Range: bytes=65536-
                    val startByte = rangeHeader.removePrefix("bytes=").removeSuffix("-").toInt()
                    val remainingSlice = fullPayload.copyOfRange(startByte, fullPayload.size)
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $startByte-${fullPayload.size - 1}/${fullPayload.size}")
                        .header("Content-Length", remainingSlice.size.toString())
                        .header("ETag", "\"etag-ep1-mp4\"")
                        .body(remainingSlice.toResponseBody("video/mp4".toMediaType()))
                        .build()
                }
            }
            .build()

        val aniCli = AniCliService(client = mockClient)
        val destFile = DownloadStorage.getDestinationFile(context, "One Piece", "1", "mp4", "1080p")
        val tempFile = DownloadStorage.getTempFile(context, "dl_op_1", destFile)
        val metaFile = DownloadStorage.getMetaFile(tempFile)
        val stream = PlaybackStream(url = "https://cdn.example.com/op/ep1.mp4", quality = "1080p")

        // 1. Start download and pause right after first 64 KB chunk is written
        val firstRun = aniCli.download(
            stream = stream,
            selectedQuality = "1080p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = mockClient,
            isPaused = { pauseFlag.get() },
            isCancelled = { false },
            onProgress = { downloadedBytes, _, _, _, _, _ ->
                if (downloadedBytes >= splitOffset.toLong()) {
                    pauseFlag.set(true)
                }
            }
        )
        assertTrue("First run should pause with DownloadPausedException", firstRun.isFailure)
        assertTrue(firstRun.exceptionOrNull() is AniCliService.DownloadPausedException)

        // Verify partial file and metadata are preserved on pause
        assertTrue("Partial .part file must exist after pause", tempFile.exists())
        val pausedLength = tempFile.length()
        assertTrue("Partial file length ($pausedLength) must be >= $splitOffset and < ${fullPayload.size}", pausedLength in splitOffset.toLong() until fullPayload.size.toLong())
        assertTrue("Resume .meta file must exist after pause", metaFile.exists())
        assertFalse("Final destination file must NOT exist while paused", destFile.exists())

        // 2. Resume download from saved partial file
        pauseFlag.set(false)
        val progressOffsets = mutableListOf<Long>()
        val secondRun = aniCli.download(
            stream = stream,
            selectedQuality = "1080p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = mockClient,
            isPaused = { false },
            isCancelled = { false },
            onProgress = { downloadedBytes, _, _, _, _, _ ->
                progressOffsets.add(downloadedBytes)
            }
        )

        assertTrue("Second run should succeed on resume", secondRun.isSuccess)
        assertEquals(listOf(null, "bytes=$pausedLength-"), recordedRangeHeaders)
        assertTrue("Resumed progress must start at >= pausedLength without resetting to 0", progressOffsets.all { it >= pausedLength })

        // Verify final file integrity and cleanup of temp/meta files
        assertTrue(destFile.exists())
        assertFalse(tempFile.exists())
        assertFalse(metaFile.exists())
        assertEquals(fullPayload.size.toLong(), destFile.length())
        assertArrayEquals(fullPayload, destFile.readBytes())

        destFile.delete()
        Unit
    }

    @Test
    fun `test Scenario 4 HLS - segmented HLS download pause and true resume continues from next segment without re-fetching completed segments`(): Unit = runBlocking {
        val seg0 = ByteArray(40 * 1024) { 0x47 }
        val seg1 = ByteArray(40 * 1024) { 0x48 }
        val seg2 = ByteArray(40 * 1024) { 0x49 }
        val seg3 = ByteArray(40 * 1024) { 0x4A }
        val pauseFlag = AtomicBoolean(false)
        val requestedUrls = mutableListOf<String>()

        val playlistBody = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:4.0,
            https://cdn.example.com/hls/seg0.ts
            #EXTINF:4.0,
            https://cdn.example.com/hls/seg1.ts
            #EXTINF:4.0,
            https://cdn.example.com/hls/seg2.ts
            #EXTINF:4.0,
            https://cdn.example.com/hls/seg3.ts
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                requestedUrls.add(url)

                val bodyBytes = when {
                    url.endsWith(".m3u8") -> playlistBody.toByteArray()
                    url.endsWith("seg0.ts") -> seg0
                    url.endsWith("seg1.ts") -> seg1
                    url.endsWith("seg2.ts") -> seg2
                    url.endsWith("seg3.ts") -> seg3
                    else -> ByteArray(0)
                }

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyBytes.toResponseBody("video/mp2t".toMediaType()))
                    .build()
            }
            .build()

        val aniCli = AniCliService(client = mockClient)
        val destFile = DownloadStorage.getDestinationFile(context, "DanDaDan", "1", "ts", "720p")
        val tempFile = DownloadStorage.getTempFile(context, "dl_ddd_1", destFile)
        val stream = PlaybackStream(url = "https://cdn.example.com/hls/index.m3u8", quality = "720p")

        // 1. Run until paused after segment 1 (2 segments completed = 80 KB)
        val firstRun = aniCli.download(
            stream = stream,
            selectedQuality = "720p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = mockClient,
            isPaused = { pauseFlag.get() },
            isCancelled = { false },
            onProgress = { _, _, doneSegs, _, _, _ ->
                if (doneSegs >= 2) {
                    pauseFlag.set(true)
                }
            }
        )
        assertTrue(firstRun.isFailure)
        assertTrue(firstRun.exceptionOrNull() is AniCliService.DownloadPausedException)
        assertTrue(tempFile.exists())
        assertEquals((seg0.size + seg1.size).toLong(), tempFile.length())

        requestedUrls.clear()
        pauseFlag.set(false)

        // 2. Resume: should ONLY fetch playlist, seg2.ts, and seg3.ts (NOT seg0.ts or seg1.ts)
        val secondRun = aniCli.download(
            stream = stream,
            selectedQuality = "720p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = mockClient,
            isPaused = { false },
            isCancelled = { false },
            onProgress = { _, _, _, _, _, _ -> }
        )
        assertTrue(secondRun.isSuccess)
        assertFalse("seg0.ts must not be re-downloaded on resume", requestedUrls.any { it.endsWith("seg0.ts") })
        assertFalse("seg1.ts must not be re-downloaded on resume", requestedUrls.any { it.endsWith("seg1.ts") })
        assertTrue("seg2.ts must be downloaded on resume", requestedUrls.any { it.endsWith("seg2.ts") })
        assertTrue("seg3.ts must be downloaded on resume", requestedUrls.any { it.endsWith("seg3.ts") })

        val expectedCombined = seg0 + seg1 + seg2 + seg3
        assertTrue(destFile.exists())
        assertArrayEquals(expectedCombined, destFile.readBytes())

        destFile.delete()
        Unit
    }

    @Test
    fun `test Scenario 6 - server ignoring Range request and returning 200 OK restarts cleanly without corrupting partial file`(): Unit = runBlocking {
        val fullPayload = ByteArray(140 * 1024) { idx -> if (idx == 0) 0x47 else (idx % 251).toByte() }
        val destFile = DownloadStorage.getDestinationFile(context, "Naruto", "1", "mp4", "720p")
        val tempFile = DownloadStorage.getTempFile(context, "dl_naruto_1", destFile)
        tempFile.parentFile?.mkdirs()
        // Pre-populate 50 KB partial file on disk
        tempFile.writeBytes(fullPayload.copyOfRange(0, 50 * 1024))

        var sawRangeHeader = false
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                sawRangeHeader = req.header("Range") != null
                // Server ignores Range and returns 200 OK with the entire payload from byte 0
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", fullPayload.size.toString())
                    .body(fullPayload.toResponseBody("video/mp4".toMediaType()))
                    .build()
            }
            .build()

        val aniCli = AniCliService(client = mockClient)
        val result = aniCli.download(
            stream = PlaybackStream(url = "https://cdn.example.com/naruto/ep1.mp4", quality = "720p"),
            selectedQuality = "720p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = mockClient,
            isPaused = { false },
            isCancelled = { false },
            onProgress = { _, _, _, _, _, _ -> }
        )

        assertTrue(sawRangeHeader)
        assertTrue(result.isSuccess)
        // Must NOT be 50KB + 140KB = 190KB; must be truncated and written cleanly as 140KB
        assertEquals(fullPayload.size.toLong(), destFile.length())
        assertArrayEquals(fullPayload, destFile.readBytes())

        destFile.delete()
        Unit
    }

    @Test
    fun `test Scenario 7 - HTTP 416 Range Not Satisfiable finalizes already-complete partial file or recovers cleanly when stale`(): Unit = runBlocking {
        val fullPayload = ByteArray(128 * 1024) { idx -> if (idx == 0) 0x47 else (idx % 199).toByte() }
        val destFile = DownloadStorage.getDestinationFile(context, "Gintama", "1", "mp4", "720p")
        val tempFile = DownloadStorage.getTempFile(context, "dl_gintama_1", destFile)
        tempFile.parentFile?.mkdirs()
        // Case A: tempFile already has the full 128 KB payload
        tempFile.writeBytes(fullPayload)

        val callCount = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val count = callCount.incrementAndGet()
                val req = chain.request()
                if (count == 1 && req.header("Range") != null) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(416)
                        .message("Range Not Satisfiable")
                        .header("Content-Range", "bytes */${fullPayload.size}")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", fullPayload.size.toString())
                        .body(fullPayload.toResponseBody("video/mp4".toMediaType()))
                        .build()
                }
            }
            .build()

        val aniCli = AniCliService(client = mockClient)
        val resA = aniCli.download(
            stream = PlaybackStream(url = "https://cdn.example.com/gintama/ep1.mp4", quality = "720p"),
            selectedQuality = "720p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = mockClient,
            isPaused = { false },
            isCancelled = { false },
            onProgress = { _, _, _, _, _, _ -> }
        )

        assertTrue("416 with complete valid .part file should finalize immediately", resA.isSuccess)
        assertEquals(1, callCount.get())
        assertArrayEquals(fullPayload, destFile.readBytes())
        destFile.delete()

        // Case B: tempFile has stale oversized bytes -> 416 triggers clean recovery from byte 0
        callCount.set(0)
        tempFile.writeBytes(ByteArray(200 * 1024) { 0x47 })
        val resB = aniCli.download(
            stream = PlaybackStream(url = "https://cdn.example.com/gintama/ep1.mp4", quality = "720p"),
            selectedQuality = "720p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = mockClient,
            isPaused = { false },
            isCancelled = { false },
            onProgress = { _, _, _, _, _, _ -> }
        )
        assertTrue("416 with stale oversized .part file should recover by restarting from 0", resB.isSuccess)
        assertEquals(2, callCount.get())
        assertArrayEquals(fullPayload, destFile.readBytes())
        destFile.delete()
        Unit
    }

    @Test
    fun `test Scenario 8 and 10 - interrupted transfer preserves partial file and never marks incomplete download as COMPLETED`(): Unit = runBlocking {
        val fullPayload = ByteArray(150 * 1024) { idx -> if (idx == 0) 0x47 else (idx % 253).toByte() }
        val destFile = DownloadStorage.getDestinationFile(context, "Monster", "1", "mp4", "1080p")
        val tempFile = DownloadStorage.getTempFile(context, "dl_monster_1", destFile)

        // Server claims Content-Length is 150 KB, but drops connection after 60 KB
        val mockFailingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val truncatedSlice = fullPayload.copyOfRange(0, 60 * 1024)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", fullPayload.size.toString())
                    .body(truncatedSlice.toResponseBody("video/mp4".toMediaType()))
                    .build()
            }
            .build()

        val aniCli = AniCliService(client = mockFailingClient)
        val failedResult = aniCli.download(
            stream = PlaybackStream(url = "https://cdn.example.com/monster/ep1.mp4", quality = "1080p"),
            selectedQuality = "1080p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = mockFailingClient,
            isPaused = { false },
            isCancelled = { false },
            onProgress = { _, _, _, _, _, _ -> }
        )

        assertTrue("Truncated transfer must fail validation", failedResult.isFailure)
        assertFalse("Incomplete file must NOT be finalized to destinationFile", destFile.exists())
        assertTrue("Partial .part file must remain on disk for resumption", tempFile.exists())
        assertEquals((60 * 1024).toLong(), tempFile.length())

        tempFile.delete()
        DownloadStorage.getMetaFile(tempFile).delete()
        Unit
    }

    @Test
    fun `test enqueue download creates persistent record with QUEUED state`() {
        val episode = EpisodeItem(
            id = "ep-1",
            number = "1",
            title = "Episode 1",
            source = AnimeSource.ANIMEKO,
            animeId = "frieren-1",
            animeTitle = "Frieren"
        )

        val stream = PlaybackStream(
            url = "https://cdn.example.com/video/ep1.mp4",
            quality = "1080p",
            headers = mapOf("Referer" to "https://animeko.video"),
            subtitles = listOf(SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/sub.vtt", isDefault = true))
        )

        val downloadId = downloadManager.enqueueDownload(
            animeId = "frieren-1",
            animeTitle = "Frieren",
            animeCoverUrl = "https://cdn.example.com/cover.jpg",
            episode = episode,
            stream = stream,
            quality = "1080p"
        )

        assertTrue(downloadId.isNotBlank())
        val record = repository.getRecord(downloadId)
        assertNotNull(record)
        assertEquals("frieren-1", record?.animeId)
        assertEquals("1", record?.episodeNumber)
        assertEquals("1080p", record?.quality)
        assertEquals("https://animeko.video", record?.headers?.get("Referer"))
        assertTrue(record?.subtitlesJson?.contains("English") == true)
        assertTrue(
            "Expected descriptive filename, got: ${record?.filePath}",
            record?.filePath?.endsWith("E1/Videos/Frieren_Animeko_Episode_1_1080p_Sub.mp4") == true
        )
        assertTrue(record?.subtitleFilePath?.endsWith("E1/Subtitles/English.vtt") == true)
    }

    @Test
    fun `test enqueueDownloadWithOption with None subtitle saves no subtitle association`() {
        val episode = EpisodeItem(
            id = "ep-3",
            number = "3",
            title = "Episode 3",
            source = AnimeSource.ANI_CLI,
            animeId = "frieren-1",
            animeTitle = "Frieren"
        )

        val stream = PlaybackStream(
            url = "https://cdn.example.com/video/ep3.m3u8",
            quality = "1080p",
            subtitles = listOf(SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/sub.vtt", isDefault = true))
        )

        val downloadId = downloadManager.enqueueDownloadWithOption(
            animeId = "frieren-1",
            animeTitle = "Frieren",
            animeCoverUrl = "",
            episode = episode,
            stream = stream,
            qualityOption = QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/video/720p.m3u8"),
            subtitleOption = DownloadSubtitleOption(
                language = "none",
                label = "None (No subtitle)",
                url = "",
                isNone = true
            )
        )

        val record = repository.getRecord(downloadId)
        assertNotNull(record)
        assertEquals("720p", record?.quality)
        assertEquals("none", record?.selectedSubtitleLang)
        assertEquals("None", record?.selectedSubtitleLabel)
        assertEquals("[]", record?.subtitlesJson)
        assertEquals("", record?.subtitleFilePath)
        assertTrue(
            "Expected descriptive filename, got: ${record?.filePath}",
            record?.filePath?.endsWith("E3/Videos/Frieren_HiAnime_Episode_3_720p_Sub.ts") == true
        )
    }

    @Test
    fun `test Scenario 9 - pause resume and cancel distinct semantics and cancel prevents accidental resume`() {
        val episode = EpisodeItem(
            id = "ep-2",
            number = "2",
            title = "Episode 2",
            source = AnimeSource.ANI_CLI,
            animeId = "bleach-1",
            animeTitle = "Bleach"
        )

        val stream = PlaybackStream(
            url = "https://cdn.example.com/video/ep2.mp4",
            quality = "720p"
        )

        val downloadId = downloadManager.enqueueDownload(
            animeId = "bleach-1",
            animeTitle = "Bleach",
            animeCoverUrl = "",
            episode = episode,
            stream = stream
        )

        val initialRecord = repository.getRecord(downloadId)!!
        val tempFile = File(initialRecord.tempFilePath)
        tempFile.parentFile?.mkdirs()
        tempFile.writeBytes(ByteArray(8192) { 0x47 })

        // Pause preserves partial file and byte progress
        downloadManager.pauseDownload(downloadId)
        val pausedRecord = repository.getRecord(downloadId)
        assertEquals(DownloadState.PAUSED, pausedRecord?.status)
        assertTrue("Partial file must still exist on Pause", tempFile.exists())
        assertEquals(8192L, pausedRecord?.downloadedBytes)

        // Resume transitions PAUSED -> QUEUED (or DOWNLOADING) while keeping partial file and bytes
        repository.setWifiOnly(true) // Keep in QUEUED state deterministically
        downloadManager.resumeDownload(downloadId)
        val resumedRecord = repository.getRecord(downloadId)
        assertEquals(DownloadState.QUEUED, resumedRecord?.status)
        assertEquals(8192L, resumedRecord?.downloadedBytes)
        assertTrue(tempFile.exists())

        // Cancel deletes partial file and prevents accidental resumeDownload
        downloadManager.cancelDownload(downloadId)
        val canceledRecord = repository.getRecord(downloadId)
        assertEquals(DownloadState.CANCELED, canceledRecord?.status)
        assertFalse("Partial file must be deleted on Cancel", tempFile.exists())

        // Calling resumeDownload on a CANCELED task must NOT re-queue it
        downloadManager.resumeDownload(downloadId)
        assertEquals(DownloadState.CANCELED, repository.getRecord(downloadId)?.status)
        repository.setWifiOnly(false)
    }

    @Test
    fun `test local playback stream resolution when episode is completed`() {
        val destFile = DownloadStorage.getDestinationFile(context, "Dandadan", "1", "mp4", "1080p")
        destFile.parentFile?.mkdirs()
        destFile.writeBytes(ByteArray(1024) { 1 })

        val record = DownloadRecord(
            downloadId = "dl_dandadan_1",
            animeId = "dandadan",
            animeTitle = "Dandadan",
            episodeId = "ep-1",
            episodeNumber = "1",
            episodeTitle = "Episode 1",
            provider = "ani-cli",
            quality = "1080p",
            sourceUrl = "https://cdn.example.com/ep1.mp4",
            filePath = destFile.absolutePath,
            status = DownloadState.COMPLETED,
            downloadedBytes = 1024L,
            totalBytes = 1024L,
            subtitlesJson = """[{"language":"en","label":"English","url":"https://cdn.example.com/dan.vtt","isDefault":true}]"""
        )

        repository.saveOrUpdate(record)

        val localStream = downloadManager.getLocalPlaybackStream("dandadan", "1")
        assertNotNull(localStream)
        assertTrue(localStream?.url?.startsWith("file:/") == true)
        assertEquals(1, localStream?.subtitles?.size)
        assertEquals("English", localStream?.subtitles?.first()?.label)

        destFile.delete()
    }

    @Test
    fun `test missing file reconciliation marks completed download as MISSING`() {
        val nonExistentPath = "/data/data/com.example/files/anime_downloads/Fake/Fake_EP99.mp4"
        val record = DownloadRecord(
            downloadId = "dl_missing_99",
            animeId = "fake-anime",
            animeTitle = "Fake",
            episodeId = "ep-99",
            episodeNumber = "99",
            episodeTitle = "Episode 99",
            provider = "Animeko",
            sourceUrl = "https://cdn.example.com/ep99.mp4",
            filePath = nonExistentPath,
            status = DownloadState.COMPLETED
        )

        repository.saveOrUpdate(record)
        repository.loadAndReconcile()

        val reconciled = repository.getRecord("dl_missing_99")
        assertEquals(DownloadState.MISSING, reconciled?.status)

        val stream = downloadManager.getLocalPlaybackStream("fake-anime", "99")
        assertNull(stream)
    }

    @Test
    fun `test Wi-Fi only and concurrency preferences`() {
        repository.setWifiOnly(false)
        assertFalse(repository.isWifiOnly())

        repository.setWifiOnly(true)
        assertTrue(repository.isWifiOnly())

        repository.setMaxConcurrent(3)
        assertEquals(3, repository.getMaxConcurrent())
        repository.setWifiOnly(false)
    }

    @Test
    fun `test playback Scenario 1 - no downloads exist shows all qualities and subtitles with no downloaded indicators and plays online`() {
        val onlineSubs = listOf(
            SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/en.vtt", isDefault = true),
            SubtitleTrack(language = "es", label = "Spanish", url = "https://cdn.example.com/es.vtt", isDefault = false)
        )
        val onlineQualities = listOf(
            QualityOption(label = "1080p", height = 1080, streamUrl = "https://cdn.example.com/1080p.m3u8"),
            QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/720p.m3u8"),
            QualityOption(label = "480p", height = 480, streamUrl = "https://cdn.example.com/480p.m3u8"),
            QualityOption(label = "360p", height = 360, streamUrl = "https://cdn.example.com/360p.m3u8")
        )

        val session = downloadManager.resolvePlaybackSession(
            animeId = "solo-leveling",
            episodeNumber = "1",
            onlineStreamUrl = "https://cdn.example.com/master.m3u8",
            onlineHeaders = mapOf("Referer" to "https://allanime.day"),
            onlineSubtitles = onlineSubs,
            onlineQualities = onlineQualities
        )

        assertFalse(session.isPlayingLocalVideo)
        assertEquals("Auto", session.selectedQualityLabel)
        assertEquals("https://cdn.example.com/master.m3u8", session.activeVideoUrl)
        assertEquals(listOf("Auto", "1080p", "720p", "480p", "360p"), session.availableQualities.map { it.label })
        assertTrue(session.availableQualities.none { it.isDownloaded })

        assertEquals(2, session.availableSubtitles.size)
        assertEquals(listOf("English", "Spanish"), session.availableSubtitles.map { it.label })
        assertTrue(session.availableSubtitles.none { it.isDownloaded })
        assertEquals("English", session.selectedSubtitleLabel)
    }

    @Test
    fun `test playback Scenarios 2 3 and 4 - episode downloaded in 720p only defaults to local 720p preserves all qualities and switches to online 1080p and back to local 720p`() {
        val video720p = DownloadStorage.getDestinationFile(context, "Solo Leveling", "2", "ts", "720p")
        video720p.parentFile?.mkdirs()
        val payload = ByteArray(2048) { 0x47 }
        video720p.writeBytes(payload)

        val onlineSubs = listOf(
            SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/ep2_en.vtt", isDefault = true),
            SubtitleTrack(language = "ja", label = "Japanese", url = "https://cdn.example.com/ep2_ja.vtt", isDefault = false)
        )
        val onlineQualities = listOf(
            QualityOption(label = "1080p", height = 1080, streamUrl = "https://cdn.example.com/ep2/1080p.m3u8"),
            QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/ep2/720p.m3u8"),
            QualityOption(label = "480p", height = 480, streamUrl = "https://cdn.example.com/ep2/480p.m3u8"),
            QualityOption(label = "360p", height = 360, streamUrl = "https://cdn.example.com/ep2/360p.m3u8")
        )

        val record = DownloadRecord(
            downloadId = "dl_solo_2",
            animeId = "solo-leveling",
            animeTitle = "Solo Leveling",
            episodeId = "ep-2",
            episodeNumber = "2",
            episodeTitle = "Episode 2",
            provider = "ani-cli",
            quality = "720p",
            sourceUrl = "https://cdn.example.com/ep2/master.m3u8",
            filePath = video720p.absolutePath,
            status = DownloadState.COMPLETED,
            downloadedBytes = 2048L,
            totalBytes = 2048L,
            availableSubtitlesJson = DownloadRecord.encodeSubtitles(onlineSubs),
            availableQualitiesJson = DownloadRecord.encodeQualities(onlineQualities)
        )
        repository.saveOrUpdate(record)

        val initialSession = downloadManager.resolvePlaybackSession(
            animeId = "solo-leveling",
            episodeNumber = "2"
        )
        assertTrue(initialSession.isPlayingLocalVideo)
        assertEquals("720p", initialSession.selectedQualityLabel)
        assertTrue(initialSession.activeVideoUrl.startsWith("file:"))
        assertEquals(listOf("Auto", "1080p", "720p", "480p", "360p"), initialSession.availableQualities.map { it.label })

        val downloadedQualities = initialSession.availableQualities.filter { it.isDownloaded }.map { it.label }
        assertEquals(listOf("720p"), downloadedQualities)
        assertFalse(initialSession.availableQualities.first { it.label == "Auto" }.isDownloaded)
        assertFalse(initialSession.availableQualities.first { it.label == "1080p" }.isDownloaded)
        assertFalse(initialSession.availableQualities.first { it.label == "480p" }.isDownloaded)

        val switchedTo1080p = downloadManager.resolvePlaybackSession(
            animeId = "solo-leveling",
            episodeNumber = "2",
            requestedQuality = "1080p"
        )
        assertFalse(switchedTo1080p.isPlayingLocalVideo)
        assertEquals("1080p", switchedTo1080p.selectedQualityLabel)
        assertEquals("https://cdn.example.com/ep2/1080p.m3u8", switchedTo1080p.activeVideoUrl)
        assertTrue(switchedTo1080p.availableQualities.first { it.label == "720p" }.isDownloaded)
        assertFalse(switchedTo1080p.availableQualities.first { it.label == "1080p" }.isDownloaded)

        val switchedTo480p = downloadManager.resolvePlaybackSession(
            animeId = "solo-leveling",
            episodeNumber = "2",
            requestedQuality = "480p"
        )
        assertFalse(switchedTo480p.isPlayingLocalVideo)
        assertEquals("480p", switchedTo480p.selectedQualityLabel)
        assertEquals("https://cdn.example.com/ep2/480p.m3u8", switchedTo480p.activeVideoUrl)

        val switchedBackTo720p = downloadManager.resolvePlaybackSession(
            animeId = "solo-leveling",
            episodeNumber = "2",
            requestedQuality = "720p"
        )
        assertTrue(switchedBackTo720p.isPlayingLocalVideo)
        assertEquals("720p", switchedBackTo720p.selectedQualityLabel)
        assertEquals(video720p.toURI().toString(), switchedBackTo720p.activeVideoUrl)

        video720p.delete()
    }

    @Test
    fun `test playback Scenarios 5 6 7 and 11 - subtitle menu discovers multiple local subtitles in Subtitles folder and tracks downloaded status independently`() {
        val video720p = DownloadStorage.getDestinationFile(context, "Jujutsu Kaisen", "5", "ts", "720p")
        video720p.parentFile?.mkdirs()
        video720p.writeBytes(ByteArray(2048) { 0x47 })

        val localEnSubFile = DownloadStorage.getSubtitleDestinationFile(
            context = context,
            animeTitle = "Jujutsu Kaisen",
            episodeNumber = "5",
            languageCode = "en",
            subtitleLabel = "English"
        )
        localEnSubFile.writeText("WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nHello world")

        val onlineSubs = listOf(
            SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/jjk_en.vtt", isDefault = true),
            SubtitleTrack(language = "es", label = "Spanish", url = "https://cdn.example.com/jjk_es.vtt", isDefault = false),
            SubtitleTrack(language = "fr", label = "French", url = "https://cdn.example.com/jjk_fr.vtt", isDefault = false)
        )
        val cachedAiSub = SubtitleTrack(
            language = "fa",
            label = "✨ Persian (AI)",
            url = "https://cdn.example.com/jjk_fa_remote.vtt",
            isDefault = false
        )

        val recordWithOneSub = DownloadRecord(
            downloadId = "dl_jjk_5",
            animeId = "jjk",
            animeTitle = "Jujutsu Kaisen",
            episodeId = "ep-5",
            episodeNumber = "5",
            episodeTitle = "Episode 5",
            provider = "ani-cli",
            quality = "720p",
            sourceUrl = "https://cdn.example.com/jjk/master.m3u8",
            filePath = video720p.absolutePath,
            status = DownloadState.COMPLETED,
            downloadedBytes = 2048L,
            totalBytes = 2048L,
            selectedSubtitleLang = "en",
            selectedSubtitleLabel = "English",
            subtitleFilePath = localEnSubFile.absolutePath,
            subtitlesJson = DownloadRecord.encodeSubtitles(listOf(onlineSubs[0])),
            availableSubtitlesJson = DownloadRecord.encodeSubtitles(onlineSubs)
        )
        repository.saveOrUpdate(recordWithOneSub)

        val sessionWithOneSub = downloadManager.resolvePlaybackSession(
            animeId = "jjk",
            episodeNumber = "5",
            cachedAiSubtitles = listOf(cachedAiSub)
        )

        assertEquals(listOf("✨ Persian (AI)", "English", "Spanish", "French"), sessionWithOneSub.availableSubtitles.map { it.label })
        val enSub = sessionWithOneSub.availableSubtitles.first { it.label == "English" }
        val esSub = sessionWithOneSub.availableSubtitles.first { it.label == "Spanish" }
        val frSub = sessionWithOneSub.availableSubtitles.first { it.label == "French" }
        assertTrue(enSub.isDownloaded)
        assertTrue(enSub.resolvedUrl.startsWith("file:"))
        assertFalse(esSub.isDownloaded)
        assertEquals("https://cdn.example.com/jjk_es.vtt", esSub.resolvedUrl)
        assertFalse(frSub.isDownloaded)
        assertEquals("https://cdn.example.com/jjk_fr.vtt", frSub.resolvedUrl)

        val switchedToSpanishSub = downloadManager.resolvePlaybackSession(
            animeId = "jjk",
            episodeNumber = "5",
            cachedAiSubtitles = listOf(cachedAiSub),
            requestedSubtitleLabel = "Spanish"
        )
        assertTrue(switchedToSpanishSub.isPlayingLocalVideo)
        assertEquals("Spanish", switchedToSpanishSub.selectedSubtitleLabel)

        // Scenario 6: Episode downloaded with None subtitle
        localEnSubFile.delete()
        val recordWithNoneSub = recordWithOneSub.copy(
            selectedSubtitleLang = "none",
            selectedSubtitleLabel = "None",
            subtitleFilePath = "",
            subtitlesJson = "[]"
        )
        repository.saveOrUpdate(recordWithNoneSub)

        val sessionWithNoneSub = downloadManager.resolvePlaybackSession(
            animeId = "jjk",
            episodeNumber = "5"
        )
        assertTrue(sessionWithNoneSub.isPlayingLocalVideo)
        assertEquals("Off", sessionWithNoneSub.selectedSubtitleLabel)
        assertEquals(listOf("English", "Spanish", "French"), sessionWithNoneSub.availableSubtitles.map { it.label })
        assertTrue(sessionWithNoneSub.availableSubtitles.none { it.isDownloaded })

        // Scenario 7: Local cached AI subtitle file exists on disk without corresponding video download
        video720p.delete()
        val localAiFile = File(context.cacheDir, "ai_sub_fa.vtt")
        localAiFile.writeText("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nسلام")
        val localAiTrack = SubtitleTrack(
            language = "fa",
            label = "✨ Persian (AI)",
            url = localAiFile.toURI().toString(),
            isDefault = false
        )
        val sessionSubOnly = downloadManager.resolvePlaybackSession(
            animeId = "jjk",
            episodeNumber = "5",
            onlineStreamUrl = "https://cdn.example.com/jjk/master.m3u8",
            onlineSubtitles = onlineSubs,
            cachedAiSubtitles = listOf(localAiTrack)
        )
        assertFalse(sessionSubOnly.isPlayingLocalVideo)
        assertTrue(sessionSubOnly.availableQualities.none { it.isDownloaded })
        assertTrue(sessionSubOnly.availableSubtitles.first { it.label == "✨ Persian (AI)" }.isDownloaded)
        assertFalse(sessionSubOnly.availableSubtitles.first { it.label == "English" }.isDownloaded)

        localAiFile.delete()
    }

    @Test
    fun `test playback Scenario 8 - incomplete part tmp empty or deleted local files do not show downloaded indicator and fall back cleanly to online`() {
        val partFile = File(context.cacheDir, "incomplete_video.ts.part")
        partFile.writeBytes(ByteArray(4096) { 0x47 })

        val recordPart = DownloadRecord(
            downloadId = "dl_part_1",
            animeId = "chainsaw-man",
            animeTitle = "Chainsaw Man",
            episodeId = "ep-1",
            episodeNumber = "1",
            episodeTitle = "Episode 1",
            provider = "ani-cli",
            quality = "1080p",
            sourceUrl = "https://cdn.example.com/csm/master.m3u8",
            filePath = partFile.absolutePath,
            status = DownloadState.COMPLETED
        )
        repository.saveOrUpdate(recordPart)

        val session = downloadManager.resolvePlaybackSession(
            animeId = "chainsaw-man",
            episodeNumber = "1",
            onlineStreamUrl = "https://cdn.example.com/csm/master.m3u8"
        )

        assertFalse(session.isPlayingLocalVideo)
        assertEquals("https://cdn.example.com/csm/master.m3u8", session.activeVideoUrl)
        assertTrue(session.availableQualities.none { it.isDownloaded })

        partFile.delete()
    }

    @Test
    fun `test QualityOption NONE representation and selection validation when both video quality and subtitle are None`() {
        assertTrue(QualityOption.NONE.isNone)
        assertEquals("None", QualityOption.NONE.label)
        assertTrue(QualityOption.isNoneQuality("None"))
        assertTrue(QualityOption.isNoneQuality("None (No video)"))
        assertFalse(QualityOption.isNoneQuality("720p"))

        val episode = EpisodeItem(
            id = "ep-1",
            number = "1",
            title = "Episode 1",
            source = AnimeSource.ANI_CLI,
            animeId = "steins-gate",
            animeTitle = "Steins Gate"
        )
        val stream = PlaybackStream(
            url = "https://cdn.example.com/sg/master.m3u8",
            quality = "1080p"
        )

        // Selecting Video = None and Subtitle = None must return BothNone validation error
        val validation = downloadManager.validateDownloadSelection(
            animeId = "steins-gate",
            animeTitle = "Steins Gate",
            episodeNumber = "1",
            qualityOption = QualityOption.NONE,
            subtitleOption = DownloadSubtitleOption.NONE
        )
        assertTrue(validation is DownloadSelectionValidation.BothNone)
        val msg = (validation as DownloadSelectionValidation.BothNone).message
        assertTrue(msg.contains("video quality or a subtitle", ignoreCase = true))

        // Attempting enqueueDownloadWithOption with both None must not create any download record or folder
        val id = downloadManager.enqueueDownloadWithOption(
            animeId = "steins-gate",
            animeTitle = "Steins Gate",
            animeCoverUrl = "",
            episode = episode,
            stream = stream,
            qualityOption = QualityOption.NONE,
            subtitleOption = DownloadSubtitleOption.NONE
        )
        assertEquals("", id)
        assertTrue(repository.getRecordsForEpisode("steins-gate", "1").isEmpty())
    }

    @Test
    fun `test independent subtitle-only download saves subtitle to Subtitles directory without creating video task or Videos directory and updates inventory`(): Unit = runBlocking {
        val episode = EpisodeItem(
            id = "ep-1",
            number = "1",
            title = "Episode 1",
            source = AnimeSource.ANI_CLI,
            animeId = "apothecary-diaries",
            animeTitle = "The Apothecary Diaries"
        )
        val onlineSubs = listOf(
            SubtitleTrack(language = "en", label = "English", url = "https://cdn.example.com/ad/ep1_en.vtt", isDefault = true),
            SubtitleTrack(language = "fa", label = "Persian", url = "https://cdn.example.com/ad/ep1_fa.vtt", isDefault = false)
        )
        val onlineQualities = listOf(
            QualityOption(label = "1080p", height = 1080, streamUrl = "https://cdn.example.com/ad/1080p.m3u8"),
            QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/ad/720p.m3u8"),
            QualityOption(label = "360p", height = 360, streamUrl = "https://cdn.example.com/ad/360p.m3u8")
        )
        val stream = PlaybackStream(
            url = "https://cdn.example.com/ad/master.m3u8",
            quality = "1080p",
            subtitles = onlineSubs
        )

        val persianVttPayload = "WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nسلام دنیا"
        val videoRequested = AtomicBoolean(false)
        val subRequestCount = AtomicInteger(0)

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.endsWith("ep1_fa.vtt")) {
                    subRequestCount.incrementAndGet()
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(persianVttPayload.toResponseBody("text/vtt".toMediaType()))
                        .build()
                } else {
                    videoRequested.set(true)
                    throw IOException("Unexpected video request during subtitle-only download: $url")
                }
            }
            .build()

        val persianSubOption = DownloadSubtitleOption(
            language = "fa",
            label = "Persian",
            url = "https://cdn.example.com/ad/ep1_fa.vtt",
            isNone = false
        )
        val englishSubOption = DownloadSubtitleOption(
            language = "en",
            label = "English",
            url = "https://cdn.example.com/ad/ep1_en.vtt",
            isNone = false
        )

        // Execute subtitle-only download (Video quality = None, Subtitle = Persian)
        val result = downloadManager.executeDownloadRequest(
            animeId = "apothecary-diaries",
            animeTitle = "The Apothecary Diaries",
            animeCoverUrl = "",
            episode = episode,
            stream = stream,
            qualityOption = QualityOption.NONE,
            subtitleOption = persianSubOption,
            availableQualities = onlineQualities,
            streamClient = mockClient
        )

        assertTrue(result is DownloadSelectionValidation.Valid)
        val valid = result as DownloadSelectionValidation.Valid
        assertFalse(valid.downloadVideo)
        assertTrue(valid.downloadSubtitle)
        assertFalse("No video network request should be made", videoRequested.get())
        assertEquals(1, subRequestCount.get())

        // Verify no video DownloadRecord was created and no file exists in E1/Videos/
        assertTrue("No video download task should be created for subtitle-only download", repository.getRecordsForEpisode("apothecary-diaries", "1").isEmpty())
        val videosDir = DownloadStorage.getEpisodeVideosDirectory(context, "The Apothecary Diaries", "1", createIfMissing = false)
        assertTrue("E1/Videos/ should not exist or be empty", !videosDir.exists() || videosDir.listFiles().isNullOrEmpty())

        // Verify subtitle file exists in <Anime Name>/E1/Subtitles/Persian.vtt
        val expectedSubFile = DownloadStorage.getSubtitleDestinationFile(
            context = context,
            animeTitle = "The Apothecary Diaries",
            episodeNumber = "1",
            languageCode = "fa",
            subtitleLabel = "Persian"
        )
        assertTrue("Persian.vtt must exist in E1/Subtitles/", expectedSubFile.exists())
        assertEquals(persianVttPayload, expectedSubFile.readText(Charsets.UTF_8))

        // Verify EpisodeLocalInventory (simulating reopening the Download Popup)
        val inventory = downloadManager.getEpisodeLocalInventory("apothecary-diaries", "1")
        assertTrue("Persian subtitle must be marked as downloaded", inventory.isSubtitleDownloaded(persianSubOption))
        assertFalse("English subtitle must NOT be marked as downloaded", inventory.isSubtitleDownloaded(englishSubOption))
        assertFalse("None subtitle must NOT be marked as downloaded", inventory.isSubtitleDownloaded(DownloadSubtitleOption.NONE))
        assertFalse("None quality must NOT be marked as downloaded", inventory.isQualityDownloaded(QualityOption.NONE))
        for (q in onlineQualities) {
            assertFalse("${q.label} must NOT be marked as downloaded", inventory.isQualityDownloaded(q))
        }

        // Verify playback session can use the independently downloaded subtitle while streaming video online
        val playbackSession = downloadManager.resolvePlaybackSession(
            animeId = "apothecary-diaries",
            episodeNumber = "1",
            onlineStream = stream,
            availableOnlineQualities = onlineQualities
        )
        assertFalse("Video must play online when no local video is downloaded", playbackSession.isPlayingLocalVideo)
        assertEquals("https://cdn.example.com/ad/master.m3u8", playbackSession.activeVideoUrl)
        assertTrue(playbackSession.availableQualities.none { it.isDownloaded })

        val resolvedPersian = playbackSession.availableSubtitles.first { it.label == "Persian" }
        val resolvedEnglish = playbackSession.availableSubtitles.first { it.label == "English" }
        assertTrue("Persian subtitle in player must be marked downloaded", resolvedPersian.isDownloaded)
        assertEquals(expectedSubFile.toURI().toString(), resolvedPersian.resolvedUrl)
        assertFalse("English subtitle in player must not be marked downloaded", resolvedEnglish.isDownloaded)
        assertEquals("https://cdn.example.com/ad/ep1_en.vtt", resolvedEnglish.resolvedUrl)
        assertEquals("Persian", playbackSession.selectedSubtitleLabel)

        expectedSubFile.delete()
        DownloadStorage.cleanupEmptyDirectories(expectedSubFile.parentFile)
        Unit
    }

    @Test
    fun `test video-only download and multi-quality multi-subtitle independence`(): Unit = runBlocking {
        val episode = EpisodeItem(
            id = "ep-4",
            number = "4",
            title = "Episode 4",
            source = AnimeSource.ANI_CLI,
            animeId = "vinland-saga",
            animeTitle = "Vinland Saga"
        )
        val q360 = QualityOption(label = "360p", height = 360, streamUrl = "https://cdn.example.com/vs/360p.m3u8")
        val q720 = QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/vs/720p.m3u8")
        val q1080 = QualityOption(label = "1080p", height = 1080, streamUrl = "https://cdn.example.com/vs/1080p.m3u8")
        val subEn = DownloadSubtitleOption(language = "en", label = "English", url = "https://cdn.example.com/vs/en.vtt", isNone = false)
        val subFa = DownloadSubtitleOption(language = "fa", label = "Persian", url = "https://cdn.example.com/vs/fa.vtt", isNone = false)

        // 1. Complete a 720p video-only download (Subtitle = None)
        val video720pFile = DownloadStorage.getDestinationFile(context, "Vinland Saga", "4", "ts", "720p")
        video720pFile.parentFile?.mkdirs()
        video720pFile.writeBytes(ByteArray(4096) { 0x47 })

        val record720 = DownloadRecord(
            downloadId = "dl_vs_4_720p",
            animeId = "vinland-saga",
            animeTitle = "Vinland Saga",
            episodeId = "ep-4",
            episodeNumber = "4",
            episodeTitle = "Episode 4",
            provider = "ani-cli",
            quality = "720p",
            sourceUrl = "https://cdn.example.com/vs/master.m3u8",
            filePath = video720pFile.absolutePath,
            selectedSubtitleLang = "none",
            selectedSubtitleLabel = "None",
            subtitleFilePath = "",
            status = DownloadState.COMPLETED,
            downloadedBytes = 4096L,
            totalBytes = 4096L
        )
        repository.saveOrUpdate(record720)

        // Verify inventory after 720p video-only download:
        // Only 720p is downloaded; 360p, 1080p, None, and all subtitles are NOT downloaded
        val invAfter720 = downloadManager.getEpisodeLocalInventory("vinland-saga", "4", "Vinland Saga")
        assertTrue(invAfter720.isQualityDownloaded(q720))
        assertFalse(invAfter720.isQualityDownloaded(q360))
        assertFalse(invAfter720.isQualityDownloaded(q1080))
        assertFalse(invAfter720.isQualityDownloaded(QualityOption.NONE))
        assertFalse(invAfter720.isSubtitleDownloaded(subEn))
        assertFalse(invAfter720.isSubtitleDownloaded(subFa))

        // 2. Download a second quality (1080p) later -> both 720p and 1080p coexist and are marked downloaded, 360p is not
        val video1080pFile = DownloadStorage.getDestinationFile(context, "Vinland Saga", "4", "ts", "1080p")
        video1080pFile.parentFile?.mkdirs()
        video1080pFile.writeBytes(ByteArray(8192) { 0x47 })

        val record1080 = record720.copy(
            downloadId = "dl_vs_4_1080p",
            quality = "1080p",
            filePath = video1080pFile.absolutePath,
            downloadedBytes = 8192L,
            totalBytes = 8192L
        )
        repository.saveOrUpdate(record1080)

        val invAfter1080 = downloadManager.getEpisodeLocalInventory("vinland-saga", "4", "Vinland Saga")
        assertTrue(video720pFile.exists())
        assertTrue(video1080pFile.exists())
        assertTrue(invAfter1080.isQualityDownloaded(q720))
        assertTrue(invAfter1080.isQualityDownloaded(q1080))
        assertFalse(invAfter1080.isQualityDownloaded(q360))
        assertFalse(invAfter1080.isSubtitleDownloaded(subEn))
        assertFalse(invAfter1080.isSubtitleDownloaded(subFa))

        // 3. Download English subtitle, then later download Persian subtitle -> both subtitles and both videos remain intact
        val mockSubClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val bodyText = if (req.url.toString().endsWith("en.vtt")) {
                    "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nEnglish line"
                } else {
                    "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nPersian line"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyText.toResponseBody("text/vtt".toMediaType()))
                    .build()
            }
            .build()

        val stream = PlaybackStream(url = "https://cdn.example.com/vs/master.m3u8", quality = "1080p")
        downloadManager.executeDownloadRequest(
            animeId = "vinland-saga",
            animeTitle = "Vinland Saga",
            animeCoverUrl = "",
            episode = episode,
            stream = stream,
            qualityOption = QualityOption.NONE,
            subtitleOption = subEn,
            streamClient = mockSubClient
        )

        val invAfterEn = downloadManager.getEpisodeLocalInventory("vinland-saga", "4", "Vinland Saga")
        assertTrue(invAfterEn.isQualityDownloaded(q720))
        assertTrue(invAfterEn.isQualityDownloaded(q1080))
        assertTrue(invAfterEn.isSubtitleDownloaded(subEn))
        assertFalse(invAfterEn.isSubtitleDownloaded(subFa))

        downloadManager.executeDownloadRequest(
            animeId = "vinland-saga",
            animeTitle = "Vinland Saga",
            animeCoverUrl = "",
            episode = episode,
            stream = stream,
            qualityOption = QualityOption.NONE,
            subtitleOption = subFa,
            streamClient = mockSubClient
        )

        val invAfterFa = downloadManager.getEpisodeLocalInventory("vinland-saga", "4", "Vinland Saga")
        assertTrue(invAfterFa.isQualityDownloaded(q720))
        assertTrue(invAfterFa.isQualityDownloaded(q1080))
        assertFalse(invAfterFa.isQualityDownloaded(q360))
        assertTrue(invAfterFa.isSubtitleDownloaded(subEn))
        assertTrue(invAfterFa.isSubtitleDownloaded(subFa))

        video720pFile.delete()
        video1080pFile.delete()
        DownloadStorage.getSubtitleDestinationFile(context, "Vinland Saga", "4", "en", "English").delete()
        DownloadStorage.getSubtitleDestinationFile(context, "Vinland Saga", "4", "fa", "Persian").delete()
        DownloadStorage.cleanupEmptyDirectories(video720pFile.parentFile)
        Unit
    }

    @Test
    fun `test duplicate prevention - selecting already-downloaded video with un-downloaded subtitle downloads only missing subtitle without overwriting video`(): Unit = runBlocking {
        val episode = EpisodeItem(
            id = "ep-7",
            number = "7",
            title = "Episode 7",
            source = AnimeSource.ANI_CLI,
            animeId = "mob-psycho",
            animeTitle = "Mob Psycho 100"
        )
        val q720 = QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/mob/720p.mp4")
        val subPersian = DownloadSubtitleOption(language = "fa", label = "Persian", url = "https://cdn.example.com/mob/fa.vtt", isNone = false)
        val stream = PlaybackStream(url = "https://cdn.example.com/mob/720p.mp4", quality = "720p")

        // Create existing completed 720p video on disk with known bytes
        val video720File = DownloadStorage.getDestinationFile(context, "Mob Psycho 100", "7", "mp4", "720p")
        video720File.parentFile?.mkdirs()
        val originalVideoBytes = "ORIGINAL_720P_VIDEO_CONTENT_DO_NOT_OVERWRITE".toByteArray(Charsets.UTF_8)
        video720File.writeBytes(originalVideoBytes)

        val record720 = DownloadRecord(
            downloadId = "dl_mob_7",
            animeId = "mob-psycho",
            animeTitle = "Mob Psycho 100",
            episodeId = "ep-7",
            episodeNumber = "7",
            episodeTitle = "Episode 7",
            provider = "ani-cli",
            quality = "720p",
            sourceUrl = stream.url,
            filePath = video720File.absolutePath,
            status = DownloadState.COMPLETED,
            downloadedBytes = originalVideoBytes.size.toLong(),
            totalBytes = originalVideoBytes.size.toLong()
        )
        repository.saveOrUpdate(record720)

        // 1. Selecting 720p + None when 720p is already downloaded must return AlreadyDownloaded
        val valVideoOnly = downloadManager.validateDownloadSelection(
            animeId = "mob-psycho",
            animeTitle = "Mob Psycho 100",
            episodeNumber = "7",
            qualityOption = q720,
            subtitleOption = DownloadSubtitleOption.NONE
        )
        assertTrue(valVideoOnly is DownloadSelectionValidation.AlreadyDownloaded)
        assertTrue((valVideoOnly as DownloadSelectionValidation.AlreadyDownloaded).message.contains("720p"))

        // 2. Selecting 720p + Persian (where Persian is NOT downloaded) must skip existing 720p video and download ONLY Persian subtitle
        val subDownloadCalls = AtomicInteger(0)
        val videoDownloadCalls = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (req.url.toString().endsWith("fa.vtt")) {
                    subDownloadCalls.incrementAndGet()
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nMob Persian Sub".toResponseBody("text/vtt".toMediaType()))
                        .build()
                } else {
                    videoDownloadCalls.incrementAndGet()
                    throw IOException("Should not re-download 720p video")
                }
            }
            .build()

        val combinedResult = downloadManager.executeDownloadRequest(
            animeId = "mob-psycho",
            animeTitle = "Mob Psycho 100",
            animeCoverUrl = "",
            episode = episode,
            stream = stream,
            qualityOption = q720,
            subtitleOption = subPersian,
            streamClient = mockClient
        )
        assertTrue(combinedResult is DownloadSelectionValidation.Valid)
        val validCombined = combinedResult as DownloadSelectionValidation.Valid
        assertFalse("Should not re-download existing 720p video", validCombined.downloadVideo)
        assertTrue("Should flag skippedExistingVideo = true", validCombined.skippedExistingVideo)
        assertTrue("Should download the missing Persian subtitle", validCombined.downloadSubtitle)
        assertEquals(0, videoDownloadCalls.get())
        assertEquals(1, subDownloadCalls.get())

        // Verify original 720p video bytes were untouched and Persian subtitle was saved
        assertArrayEquals(originalVideoBytes, video720File.readBytes())
        val persianFile = DownloadStorage.getSubtitleDestinationFile(context, "Mob Psycho 100", "7", "fa", "Persian")
        assertTrue(persianFile.exists())
        assertEquals("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nMob Persian Sub", persianFile.readText(Charsets.UTF_8))

        // 3. Now selecting None + Persian or 720p + Persian must report AlreadyDownloaded and not overwrite Persian.vtt
        val valSubOnly = downloadManager.validateDownloadSelection(
            animeId = "mob-psycho",
            animeTitle = "Mob Psycho 100",
            episodeNumber = "7",
            qualityOption = QualityOption.NONE,
            subtitleOption = subPersian
        )
        assertTrue(valSubOnly is DownloadSelectionValidation.AlreadyDownloaded)
        assertTrue((valSubOnly as DownloadSelectionValidation.AlreadyDownloaded).message.contains("Persian"))

        val valBothAgain = downloadManager.validateDownloadSelection(
            animeId = "mob-psycho",
            animeTitle = "Mob Psycho 100",
            episodeNumber = "7",
            qualityOption = q720,
            subtitleOption = subPersian
        )
        assertTrue(valBothAgain is DownloadSelectionValidation.AlreadyDownloaded)
        assertEquals(1, subDownloadCalls.get())

        video720File.delete()
        persianFile.delete()
        DownloadStorage.cleanupEmptyDirectories(video720File.parentFile)
        Unit
    }

    @Test
    fun `test incomplete paused failed cancelled or deleted files are not shown as downloaded in inventory`() {
        val q720 = QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/opm/720p.mp4")
        val q1080 = QualityOption(label = "1080p", height = 1080, streamUrl = "https://cdn.example.com/opm/1080p.mp4")
        val subEn = DownloadSubtitleOption(language = "en", label = "English", url = "https://cdn.example.com/opm/en.vtt", isNone = false)

        val video720File = DownloadStorage.getDestinationFile(context, "One Punch Man", "1", "mp4", "720p")
        val temp720Part = DownloadStorage.getTempFile(context, "dl_opm_1_720p", video720File)
        temp720Part.parentFile?.mkdirs()
        temp720Part.writeBytes(ByteArray(2048) { 0x47 })

        // Paused download with a .part file must NOT be marked as downloaded
        val pausedRec = DownloadRecord(
            downloadId = "dl_opm_1_720p",
            animeId = "opm",
            animeTitle = "One Punch Man",
            episodeId = "ep-1",
            episodeNumber = "1",
            episodeTitle = "Episode 1",
            provider = "ani-cli",
            quality = "720p",
            sourceUrl = "https://cdn.example.com/opm/720p.mp4",
            filePath = video720File.absolutePath,
            tempFilePath = temp720Part.absolutePath,
            status = DownloadState.PAUSED,
            downloadedBytes = 2048L,
            totalBytes = 8192L
        )
        repository.saveOrUpdate(pausedRec)

        val invPaused = downloadManager.getEpisodeLocalInventory("opm", "1", "One Punch Man")
        assertFalse("Paused download must not show as downloaded", invPaused.isQualityDownloaded(q720))

        // Failed and Canceled states must NOT be marked as downloaded
        repository.saveOrUpdate(pausedRec.copy(status = DownloadState.FAILED))
        assertFalse(downloadManager.getEpisodeLocalInventory("opm", "1", "One Punch Man").isQualityDownloaded(q720))

        repository.saveOrUpdate(pausedRec.copy(status = DownloadState.CANCELED))
        assertFalse(downloadManager.getEpisodeLocalInventory("opm", "1", "One Punch Man").isQualityDownloaded(q720))

        // Completed video and subtitle exist on disk -> both show as downloaded
        val video1080File = DownloadStorage.getDestinationFile(context, "One Punch Man", "1", "mp4", "1080p")
        video1080File.parentFile?.mkdirs()
        video1080File.writeBytes(ByteArray(4096) { 0x47 })

        val subEnFile = DownloadStorage.getSubtitleDestinationFile(context, "One Punch Man", "1", "en", "English")
        subEnFile.parentFile?.mkdirs()
        subEnFile.writeText("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nOPM Sub")

        val completedRec = pausedRec.copy(
            downloadId = "dl_opm_1_1080p",
            quality = "1080p",
            filePath = video1080File.absolutePath,
            subtitleFilePath = subEnFile.absolutePath,
            selectedSubtitleLang = "en",
            selectedSubtitleLabel = "English",
            status = DownloadState.COMPLETED
        )
        repository.saveOrUpdate(completedRec)

        val invCompleted = downloadManager.getEpisodeLocalInventory("opm", "1", "One Punch Man")
        assertTrue(invCompleted.isQualityDownloaded(q1080))
        assertTrue(invCompleted.isSubtitleDownloaded(subEn))

        // Deleting files from disk must immediately remove their downloaded status
        video1080File.delete()
        subEnFile.delete()

        val invAfterDelete = downloadManager.getEpisodeLocalInventory("opm", "1", "One Punch Man")
        assertFalse("Deleted video file must not show as downloaded", invAfterDelete.isQualityDownloaded(q1080))
        assertFalse("Deleted subtitle file must not show as downloaded", invAfterDelete.isSubtitleDownloaded(subEn))

        temp720Part.delete()
        DownloadStorage.cleanupEmptyDirectories(video1080File.parentFile)
    }

    @Test
    fun `test interactive notification content actions percentage unknown size and multiple simultaneous notifications`() {
        val notifManager = DownloadNotificationManager(context)
        val sysNotifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotifMgr = Shadows.shadowOf(sysNotifMgr)
        sysNotifMgr.cancelAll()

        // 1. Video + Subtitle download with known total size (450 MB / 670 MB -> 67%)
        val mb = 1024L * 1024L
        val recKnown = DownloadRecord(
            downloadId = "dl_notif_known_1080p",
            animeId = "frieren",
            animeTitle = "Sousou no Frieren",
            episodeId = "ep-1",
            episodeNumber = "1",
            episodeTitle = "The Journey's End",
            provider = "ani-cli",
            sourceUrl = "https://cdn.example.com/frieren/1080p.mp4",
            quality = "1080p",
            selectedSubtitleLang = "fa",
            selectedSubtitleLabel = "Persian",
            downloadedBytes = 450L * mb,
            totalBytes = 670L * mb,
            speedBytesPerSec = 5L * mb,
            status = DownloadState.DOWNLOADING
        )
        notifManager.showProgress(
            record = recKnown,
            force = true,
            activePhase = DownloadNotificationManager.PHASE_VIDEO
        )

        val notifIdKnown = notifManager.getNotificationId(recKnown.downloadId)
        val postedKnown = shadowNotifMgr.getNotification(notifIdKnown)
        assertNotNull("Progress notification must be posted", postedKnown)

        val extrasKnown = postedKnown.extras
        assertEquals("AniCore · Downloading", extrasKnown.getString(Notification.EXTRA_SUB_TEXT))
        assertEquals("Sousou no Frieren · Episode 1", extrasKnown.getString(Notification.EXTRA_TITLE))
        val textKnown = extrasKnown.getString(Notification.EXTRA_TEXT).orEmpty()
        assertTrue("Text must include 1080p and Persian Subtitle: $textKnown", textKnown.contains("1080p") && textKnown.contains("Persian Subtitle"))
        assertTrue("Text must include 67%: $textKnown", textKnown.contains("67%"))
        assertTrue("Text must include byte counts: $textKnown", textKnown.contains("450.0 MB / 670.0 MB"))
        assertFalse(extrasKnown.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals(67, extrasKnown.getInt(Notification.EXTRA_PROGRESS))

        // Verify Downloading actions: Pause and Cancel
        val downloadingActions = postedKnown.actions.map { it.title.toString() }
        assertEquals(listOf("Pause", "Cancel"), downloadingActions)

        // 2. Transition to Paused -> replaces Pause with Resume while keeping Cancel
        val recPaused = recKnown.copy(status = DownloadState.PAUSED)
        notifManager.showPaused(recPaused)
        val postedPaused = shadowNotifMgr.getNotification(notifIdKnown)
        assertNotNull(postedPaused)
        assertEquals("AniCore · Paused", postedPaused.extras.getString(Notification.EXTRA_SUB_TEXT))
        val pausedText = postedPaused.extras.getString(Notification.EXTRA_TEXT).orEmpty()
        assertTrue("Paused notification must show Paused and 67%: $pausedText", pausedText.contains("Paused") && pausedText.contains("67%"))
        val pausedActions = postedPaused.actions.map { it.title.toString() }
        assertEquals(listOf("Resume", "Cancel"), pausedActions)

        // 3. Unknown total size -> indeterminate progress bar and NO invented percentage
        val recUnknownSize = recKnown.copy(
            downloadId = "dl_notif_unknown_720p",
            quality = "720p",
            selectedSubtitleLang = "none",
            selectedSubtitleLabel = "None",
            downloadedBytes = 120L * mb,
            totalBytes = 0L,
            totalSegments = 0
        )
        notifManager.showProgress(recUnknownSize, force = true)
        val notifIdUnknown = notifManager.getNotificationId(recUnknownSize.downloadId)
        assertNotEquals("Different download tasks must have distinct notification IDs", notifIdKnown, notifIdUnknown)

        val postedUnknown = shadowNotifMgr.getNotification(notifIdUnknown)
        assertNotNull(postedUnknown)
        assertTrue(postedUnknown.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        val textUnknown = postedUnknown.extras.getString(Notification.EXTRA_TEXT).orEmpty()
        assertFalse("Must not invent a percentage when total size is unknown: $textUnknown", textUnknown.contains("%"))
        assertTrue("Must still show downloaded byte count: $textUnknown", textUnknown.contains("120.0 MB downloaded"))

        // Both notifications coexist simultaneously in NotificationManager
        assertNotNull(shadowNotifMgr.getNotification(notifIdKnown))
        assertNotNull(shadowNotifMgr.getNotification(notifIdUnknown))

        // 4. Subtitle-only notification formatting
        val recSubOnly = DownloadRecord(
            downloadId = "dl_sub_only_fa",
            animeId = "frieren",
            animeTitle = "Sousou no Frieren",
            episodeId = "ep-2",
            episodeNumber = "2",
            episodeTitle = "Episode 2",
            provider = "ani-cli",
            sourceUrl = "https://cdn.example.com/frieren/ep2_fa.vtt",
            quality = "None",
            selectedSubtitleLang = "fa",
            selectedSubtitleLabel = "Persian",
            downloadedBytes = 32 * 1024L,
            totalBytes = 64 * 1024L,
            status = DownloadState.DOWNLOADING
        )
        assertEquals("Persian Subtitle", DownloadNotificationManager.formatComponentSummary(recSubOnly))

        // 5. Finalizing phase omits destructive Pause/Cancel actions
        notifManager.showProgress(
            record = recKnown,
            activePhase = DownloadNotificationManager.PHASE_FINALIZING,
            isFinalizing = true,
            force = true
        )
        val postedFinalizing = shadowNotifMgr.getNotification(notifIdKnown)
        assertEquals("AniCore · Finalizing", postedFinalizing.extras.getString(Notification.EXTRA_SUB_TEXT))
        assertTrue("Finalizing notification must omit destructive actions", postedFinalizing.actions.isNullOrEmpty())

        // 6. Cancel removes only the cancelled task's notification
        notifManager.cancel(recKnown.downloadId)
        assertNull(shadowNotifMgr.getNotification(notifIdKnown))
        assertNotNull("Other task's notification must remain untouched", shadowNotifMgr.getNotification(notifIdUnknown))
    }

    @Test
    fun `test notification tap intent and ForegroundService Pause Resume Cancel actions`() {
        val sysNotifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotifMgr = Shadows.shadowOf(sysNotifMgr)
        sysNotifMgr.cancelAll()

        // Verify MainActivity open downloads intent creation and parsing
        val tapIntent = MainActivity.createOpenDownloadsIntent(context, "dl_tap_test_1")
        assertTrue(MainActivity.shouldOpenDownloads(tapIntent))
        assertEquals("dl_tap_test_1", tapIntent.getStringExtra(MainActivity.EXTRA_DOWNLOAD_ID))

        // Create a downloading record with a .part and .part.meta file
        val destFile = DownloadStorage.getDestinationFile(context, "Dandadan", "1", "mp4", "1080p")
        val tempPart = DownloadStorage.getTempFile(context, "dl_dandadan_1", destFile)
        val metaFile = DownloadStorage.getMetaFile(tempPart)
        tempPart.parentFile?.mkdirs()
        tempPart.writeBytes(ByteArray(4096) { 0x42 })
        metaFile.writeText("{\"downloadId\":\"dl_dandadan_1\",\"totalBytes\":8192}")

        val record = DownloadRecord(
            downloadId = "dl_dandadan_1",
            animeId = "dandadan",
            animeTitle = "Dandadan",
            episodeId = "ep-1",
            episodeNumber = "1",
            episodeTitle = "Episode 1",
            provider = "ani-cli",
            quality = "1080p",
            sourceUrl = "https://cdn.example.com/dandadan/1080p.mp4",
            filePath = destFile.absolutePath,
            tempFilePath = tempPart.absolutePath,
            downloadedBytes = 4096L,
            totalBytes = 8192L,
            status = DownloadState.DOWNLOADING
        )
        repository.saveOrUpdate(record)

        val serviceController = Robolectric.buildService(DownloadForegroundService::class.java).create()
        val service = serviceController.get()

        // 1. Send ACTION_PAUSE_TASK via service intent (simulating notification Pause action)
        val pauseIntent = Intent(context, DownloadForegroundService::class.java).apply {
            action = DownloadForegroundService.ACTION_PAUSE_TASK
            putExtra(DownloadForegroundService.EXTRA_DOWNLOAD_ID, "dl_dandadan_1")
        }
        service.onStartCommand(pauseIntent, 0, 1)

        val afterPause = repository.getRecord("dl_dandadan_1")
        assertEquals(DownloadState.PAUSED, afterPause?.status)
        assertTrue(".part file must be preserved when paused from notification", tempPart.exists())
        assertTrue(".part.meta file must be preserved when paused from notification", metaFile.exists())

        val notifId = DownloadNotificationManager(context).getNotificationId("dl_dandadan_1")
        val pausedNotif = shadowNotifMgr.getNotification(notifId)
        assertNotNull("Paused notification must remain visible with Resume action", pausedNotif)
        assertEquals(listOf("Resume", "Cancel"), pausedNotif.actions.map { it.title.toString() })

        // Verify contentIntent targets MainActivity with EXTRA_OPEN_DOWNLOADS
        val contentPendingIntent = pausedNotif.contentIntent
        assertNotNull(contentPendingIntent)
        val shadowPendingIntent = Shadows.shadowOf(contentPendingIntent)
        val launchedIntent = shadowPendingIntent.savedIntent
        assertTrue(MainActivity.shouldOpenDownloads(launchedIntent))
        assertEquals("dl_dandadan_1", launchedIntent.getStringExtra(MainActivity.EXTRA_DOWNLOAD_ID))

        // 2. Send ACTION_CANCEL_TASK via service intent (simulating notification Cancel action)
        val cancelIntent = Intent(context, DownloadForegroundService::class.java).apply {
            action = DownloadForegroundService.ACTION_CANCEL_TASK
            putExtra(DownloadForegroundService.EXTRA_DOWNLOAD_ID, "dl_dandadan_1")
        }
        service.onStartCommand(cancelIntent, 0, 2)

        val afterCancel = repository.getRecord("dl_dandadan_1")
        assertEquals(DownloadState.CANCELED, afterCancel?.status)
        assertFalse(".part file must be deleted on cancel", tempPart.exists())
        assertFalse(".part.meta file must be deleted on cancel", metaFile.exists())
        assertNull("Notification must be dismissed on cancel", shadowNotifMgr.getNotification(notifId))

        serviceController.destroy()
        DownloadStorage.deleteEpisodeDirectory(context, "Dandadan", "1")
    }

    @Test
    fun `test deleteEpisodeDownloads deletes all videos subtitles part and meta files for target episode while preserving parent anime folder and other episodes`(): Unit = runBlocking {
        val animeId = "bleach-tybw"
        val animeTitle = "Bleach Thousand Year Blood War"

        // Set up Episode 1 with:
        // - Completed 720p video & 1080p video in E1/Videos/
        // - Active/paused 480p download with .part and .part.meta in E1/Videos/
        // - Completed Persian.vtt and English.vtt in E1/Subtitles/ + partial .part subtitle
        val e1Video720 = DownloadStorage.getDestinationFile(context, animeTitle, "1", "mp4", "720p")
        val e1Video1080 = DownloadStorage.getDestinationFile(context, animeTitle, "1", "mp4", "1080p")
        val e1Video480Dest = DownloadStorage.getDestinationFile(context, animeTitle, "1", "mp4", "480p")
        val e1Video480Part = DownloadStorage.getTempFile(context, "dl_bleach_e1_480p", e1Video480Dest)
        val e1Video480Meta = DownloadStorage.getMetaFile(e1Video480Part)

        e1Video720.parentFile?.mkdirs()
        e1Video720.writeBytes(ByteArray(4096) { 0x11 })
        e1Video1080.writeBytes(ByteArray(8192) { 0x22 })
        e1Video480Part.writeBytes(ByteArray(2048) { 0x33 })
        e1Video480Meta.writeText("{\"downloadId\":\"dl_bleach_e1_480p\",\"totalBytes\":4096}")

        val e1SubPersian = DownloadStorage.getSubtitleDestinationFile(context, animeTitle, "1", "fa", "Persian")
        val e1SubEnglish = DownloadStorage.getSubtitleDestinationFile(context, animeTitle, "1", "en", "English")
        val e1SubPart = File(e1SubPersian.parentFile, "Spanish.vtt.part")
        e1SubPersian.parentFile?.mkdirs()
        e1SubPersian.writeText("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nE1 Persian")
        e1SubEnglish.writeText("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nE1 English")
        e1SubPart.writeText("WEBVTT\n\nPartial")

        // Set up Episode 2 for the SAME anime with completed 720p video and Persian subtitle
        val e2Video720 = DownloadStorage.getDestinationFile(context, animeTitle, "2", "mp4", "720p")
        val e2SubPersian = DownloadStorage.getSubtitleDestinationFile(context, animeTitle, "2", "fa", "Persian")
        e2Video720.parentFile?.mkdirs()
        e2Video720.writeBytes(ByteArray(4096) { 0x55 })
        e2SubPersian.parentFile?.mkdirs()
        e2SubPersian.writeText("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nE2 Persian")

        // Save records in repository for E1 and E2
        val recE1_720 = DownloadRecord(
            downloadId = "dl_bleach_e1_720p",
            animeId = animeId,
            animeTitle = animeTitle,
            episodeId = "ep-1",
            episodeNumber = "1",
            episodeTitle = "Episode 1",
            provider = "ani-cli",
            quality = "720p",
            sourceUrl = "https://cdn.example.com/bleach/e1_720p.mp4",
            filePath = e1Video720.absolutePath,
            subtitleFilePath = e1SubPersian.absolutePath,
            selectedSubtitleLang = "fa",
            selectedSubtitleLabel = "Persian",
            status = DownloadState.COMPLETED
        )
        val recE1_1080 = recE1_720.copy(
            downloadId = "dl_bleach_e1_1080p",
            quality = "1080p",
            filePath = e1Video1080.absolutePath,
            subtitleFilePath = e1SubEnglish.absolutePath,
            selectedSubtitleLang = "en",
            selectedSubtitleLabel = "English"
        )
        val recE1_480Paused = recE1_720.copy(
            downloadId = "dl_bleach_e1_480p",
            quality = "480p",
            filePath = e1Video480Dest.absolutePath,
            tempFilePath = e1Video480Part.absolutePath,
            status = DownloadState.PAUSED
        )
        val recE2_720 = recE1_720.copy(
            downloadId = "dl_bleach_e2_720p",
            episodeId = "ep-2",
            episodeNumber = "2",
            episodeTitle = "Episode 2",
            filePath = e2Video720.absolutePath,
            subtitleFilePath = e2SubPersian.absolutePath
        )

        repository.saveOrUpdate(recE1_720)
        repository.saveOrUpdate(recE1_1080)
        repository.saveOrUpdate(recE1_480Paused)
        repository.saveOrUpdate(recE2_720)
        repository.recordDownloadedSubtitle(
            animeId = animeId,
            animeTitle = animeTitle,
            episodeNumber = "1",
            subtitleOption = DownloadSubtitleOption(language = "fa", label = "Persian", url = "https://cdn.example.com/fa.vtt", isNone = false),
            subtitleFile = e1SubPersian,
            availableSubtitles = listOf(SubtitleTrack(language = "fa", label = "Persian", url = "https://cdn.example.com/fa.vtt")),
            availableQualities = listOf(QualityOption(label = "720p", height = 720, streamUrl = "https://cdn.example.com/720p.mp4"))
        )

        // Post a notification for E1's paused task and E2's task
        val notifMgr = DownloadNotificationManager(context)
        notifMgr.showPaused(recE1_480Paused)
        notifMgr.showCompleted(recE2_720)

        val e1Dir = DownloadStorage.getEpisodeDirectory(context, animeTitle, "1", createIfMissing = false)
        val e2Dir = DownloadStorage.getEpisodeDirectory(context, animeTitle, "2", createIfMissing = false)
        val animeDir = DownloadStorage.getAnimeDirectory(context, animeTitle)
        assertTrue(e1Dir.exists())
        assertTrue(e2Dir.exists())

        // Execute episode-level deletion for Episode 1
        val deleted = downloadManager.deleteEpisodeDownloads(
            animeId = animeId,
            animeTitle = animeTitle,
            episodeNumber = "1"
        )
        assertTrue("deleteEpisodeDownloads must return true", deleted)

        // Verify E1 directory and ALL its contents (Videos, Subtitles, .part, .part.meta) are completely gone
        assertFalse("E1 directory must be completely deleted", e1Dir.exists())
        assertFalse(e1Video720.exists())
        assertFalse(e1Video1080.exists())
        assertFalse(e1Video480Part.exists())
        assertFalse(e1Video480Meta.exists())
        assertFalse(e1SubPersian.exists())
        assertFalse(e1SubEnglish.exists())
        assertFalse(e1SubPart.exists())

        // Verify E1 records and metadata are removed from repository, and inventory shows nothing downloaded for E1
        assertTrue(repository.getRecordsForEpisode(animeId, "1").isEmpty())
        assertNull(repository.getEpisodeMetadata(animeId, "1"))
        val e1Inventory = downloadManager.getEpisodeLocalInventory(animeId, "1", animeTitle)
        assertFalse(e1Inventory.hasAnyLocalVideo)
        assertFalse(e1Inventory.hasAnyLocalSubtitle)

        // Verify E1 notification was cancelled
        val shadowNotifMgr = Shadows.shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        assertNull(shadowNotifMgr.getNotification(notifMgr.getNotificationId("dl_bleach_e1_480p")))

        // Verify parent <Anime Name>/ directory and Episode 2's directory and files are completely preserved!
        assertTrue("Parent <Anime Name>/ folder must NOT be deleted", animeDir.exists())
        assertTrue("Sibling E2/ folder must remain intact", e2Dir.exists())
        assertTrue("Sibling E2 720p video must remain intact", e2Video720.exists())
        assertTrue("Sibling E2 Persian subtitle must remain intact", e2SubPersian.exists())
        assertEquals(1, repository.getRecordsForEpisode(animeId, "2").size)

        // Clean up E2
        downloadManager.deleteEpisodeDownloads(animeId, animeTitle, "2")
        assertFalse(e2Dir.exists())
        assertTrue("Parent <Anime Name>/ folder is still preserved even when all episodes are deleted", animeDir.exists())
        animeDir.deleteRecursively()
        Unit
    }
}

