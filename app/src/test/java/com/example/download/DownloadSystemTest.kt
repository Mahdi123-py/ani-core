package com.example.download

import com.example.data.anicli.AniCliService
import com.example.data.models.PlaybackStream
import com.example.download.model.DownloadSubtitleOption
import com.example.download.storage.DownloadStorageHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DownloadSystemTest {

    @Test
    fun `test sanitizeFilename strips illegal characters and whitespace`() {
        val raw = "Attack on Titan: The Final Season / Part 2? <Special>* | \"Edition\""
        val sanitized = DownloadStorageHelper.sanitizeFilename(raw)
        assertFalse(sanitized.contains(":"))
        assertFalse(sanitized.contains("/"))
        assertFalse(sanitized.contains("?"))
        assertFalse(sanitized.contains("<"))
        assertFalse(sanitized.contains(">"))
        assertFalse(sanitized.contains("*"))
        assertFalse(sanitized.contains("|"))
        assertFalse(sanitized.contains("\""))
        assertTrue(sanitized.contains("Attack on Titan_ The Final Season _ Part 2_ _Special__ _ _Edition_"))
    }

    @Test
    fun `test DownloadSubtitleOption equality and none flag`() {
        val noneOpt = DownloadSubtitleOption(
            language = "none",
            label = "None (No subtitle)",
            url = "",
            isNone = true
        )
        assertTrue(noneOpt.isNone)
        assertEquals("none", noneOpt.language)

        val aiOpt = DownloadSubtitleOption(
            language = "fa",
            label = "Persian (AI Translated)",
            url = "file:///data/cache/anime/ep1/sub_fa.vtt",
            isAiTranslated = true
        )
        assertFalse(aiOpt.isNone)
        assertTrue(aiOpt.isAiTranslated)
        assertEquals("fa", aiOpt.language)
    }

    @Test
    fun `test AniCliService parseMasterPlaylistVariants extracts sorted resolutions like ani-cli select_quality`() {
        val aniCli = AniCliService()
        val masterM3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=854x480
            480p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            1080p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720
            https://cdn.example.com/hls/720p/index.m3u8
        """.trimIndent()

        val variants = aniCli.parseMasterPlaylistVariants(
            masterUrl = "https://cdn.example.com/hls/master.m3u8",
            playlistContent = masterM3u8
        )

        assertEquals(3, variants.size)
        assertEquals("1080p", variants[0].label)
        assertEquals(1080, variants[0].height)
        assertEquals("https://cdn.example.com/hls/1080p/index.m3u8", variants[0].streamUrl)

        assertEquals("720p", variants[1].label)
        assertEquals(720, variants[1].height)
        assertEquals("https://cdn.example.com/hls/720p/index.m3u8", variants[1].streamUrl)

        assertEquals("480p", variants[2].label)
        assertEquals(480, variants[2].height)
        assertEquals("https://cdn.example.com/hls/480p/index.m3u8", variants[2].streamUrl)
    }

    @Test
    fun `test AniCliService parseMediaPlaylist parses segments, init map, and AES-128 key`() {
        val aniCli = AniCliService()
        val mediaM3u8 = """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="enc.key",IV=0x00000000000000000000000000000001
            #EXTINF:4.000,
            seg-001.ts
            #EXTINF:4.000,
            seg-002.ts
        """.trimIndent()

        val parsed = aniCli.parseMediaPlaylist(
            playlistUrl = "https://cdn.example.com/hls/1080p/index.m3u8",
            content = mediaM3u8
        )

        assertEquals("https://cdn.example.com/hls/1080p/init.mp4", parsed.initSegmentUrl)
        assertEquals("https://cdn.example.com/hls/1080p/enc.key", parsed.keyUrl)
        assertEquals("00000000000000000000000000000001", parsed.keyIvHex)
        assertEquals(2, parsed.segmentUrls.size)
        assertEquals("https://cdn.example.com/hls/1080p/seg-001.ts", parsed.segmentUrls[0])
        assertEquals("https://cdn.example.com/hls/1080p/seg-002.ts", parsed.segmentUrls[1])
    }

    @Test
    fun `test isValidMediaFile rejects html error pages and tiny files`() {
        val tempDir = File(System.getProperty("java.io.tmpdir") ?: ".", "test_downloads")
        tempDir.mkdirs()

        // 1. Tiny file (less than 100KB)
        val tinyFile = File(tempDir, "tiny.mp4")
        tinyFile.writeText("small mock content")
        assertFalse(DownloadStorageHelper.isValidMediaFile(tinyFile))

        // 2. HTML Error response file disguised as mp4
        val htmlFile = File(tempDir, "error.mp4")
        val fakeHtmlContent = "<!DOCTYPE html><html><body>403 Forbidden Access Denied</body></html>" + "A".repeat(120 * 1024)
        htmlFile.writeText(fakeHtmlContent)
        assertFalse(DownloadStorageHelper.isValidMediaFile(htmlFile))

        // 3. Valid large binary media payload
        val validMedia = File(tempDir, "valid_video.ts")
        val binaryPayload = ByteArray(150 * 1024) { (it % 255).toByte() }
        // Ensure standard MPEG-TS sync byte 0x47
        binaryPayload[0] = 0x47
        validMedia.writeBytes(binaryPayload)
        assertTrue(DownloadStorageHelper.isValidMediaFile(validMedia))

        // Clean up test temp files
        tinyFile.delete()
        htmlFile.delete()
        validMedia.delete()
        tempDir.delete()
    }
}
