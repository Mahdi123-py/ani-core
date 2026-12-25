package com.example.ui.components

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import com.example.data.anicli.MiruroProvider
import com.example.data.anicli.MiruroUrlResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MiruroSubtitleLoadingTest {

    // ---- 1. Extraction & Relative URL Anchoring ----

    @Test
    fun parseMediaTracks_supportsSingleQuotesAndSrcLangNameFallbacks() {
        val html = """
            <script>
            var data = {
                tracks:[{
                    track:'sub',
                    providers:[{
                        provider:'alpha',
                        subtitles:[{src:'/subs/en_alt.vtt?sig=AbC%3D',lang:'en',name:'English Alt',default:true}],
                        servers:[{
                            server:'primary',
                            Referer:'https://thirdparty-embed.example/player',
                            Origin:'https://thirdparty-embed.example',
                            streams:[{url:'https://cdn.example/master.m3u8',format:'hls',quality:'1080p'}]
                        }]
                    }]
                }],
                config:{}
            };
            </script>
        """.trimIndent()

        val provider = MiruroProvider(baseUrl = "https://miruro.cx")
        val tracks = provider.parseMediaTracks(html, "https://miruro.cx/watch/test/x?ep=1")
        assertEquals(1, tracks.size)
        val srv = tracks.first().servers.first()
        assertEquals(1, srv.subtitles.size)
        val sub = srv.subtitles.first()
        // Anchored to Miruro pageUrl rather than third-party embed referer
        assertEquals("https://miruro.cx/subs/en_alt.vtt?sig=AbC%3D", sub.url)
        assertEquals("en", sub.language)
        assertEquals("English Alt", sub.label)
        assertTrue(sub.isDefault)
    }

    @Test
    fun parseMediaTracks_preservesExternalCdnSubtitlesUnchanged() {
        val html = """
            <script>
            var data = {
                tracks:[{
                    track:"sub",
                    providers:[{
                        provider:"hianime-mirror",
                        subtitles:[
                            {file:"https://cdn.hianime.example/subs/eng.vtt?token=123",language:"en",label:"English",default:true},
                            {file:"//cdn.hianime.example/subs/spa.srt?token=456",language:"es",label:"Spanish",default:false}
                        ],
                        servers:[{
                            server:"vid",
                            Referer:"https://cdn.hianime.example/",
                            streams:[{url:"https://cdn.hianime.example/ep1.m3u8",format:"hls",quality:"1080p"}]
                        }]
                    }]
                }],
                config:{}
            };
            </script>
        """.trimIndent()

        val provider = MiruroProvider(baseUrl = "https://miruro.cx")
        val subs = provider.parseMediaTracks(html, "https://miruro.cx/watch/demo/x?ep=1")
            .first().servers.first().subtitles
        assertEquals(2, subs.size)
        assertEquals("https://cdn.hianime.example/subs/eng.vtt?token=123", subs[0].url)
        assertEquals("https://cdn.hianime.example/subs/spa.srt?token=456", subs[1].url)
    }

    // ---- 2. MiruroRoutingHelpers: Content-Length / Content-Encoding & Header Parity ----

    @Test
    fun shouldUnsetContentLength_preventsTruncationOnCompressedAndTextResponses() {
        assertTrue(MiruroRoutingHelpers.shouldUnsetContentLength(mapOf("Content-Encoding" to "gzip")))
        assertTrue(MiruroRoutingHelpers.shouldUnsetContentLength(mapOf("content-encoding" to "br")))
        assertTrue(MiruroRoutingHelpers.shouldUnsetContentLength(mapOf("Content-Encoding" to "deflate")))
        assertTrue(MiruroRoutingHelpers.shouldUnsetContentLength(mapOf("Content-Type" to "text/vtt; charset=utf-8")))
        assertTrue(MiruroRoutingHelpers.shouldUnsetContentLength(mapOf("Content-Type" to "application/x-subrip")))
        assertTrue(MiruroRoutingHelpers.shouldUnsetContentLength(mapOf("Content-Type" to "text/x-ssa")))
        assertTrue(MiruroRoutingHelpers.shouldUnsetContentLength(mapOf("Content-Type" to "application/vnd.apple.mpegurl")))

        assertFalse(MiruroRoutingHelpers.shouldUnsetContentLength(mapOf("Content-Type" to "video/mp2t")))
        assertFalse(
            MiruroRoutingHelpers.shouldUnsetContentLength(
                mapOf("Content-Type" to "video/mp4", "Content-Encoding" to "identity")
            )
        )
    }

    @Test
    fun resolveBytesRemaining_unsetsLengthForGzipSubtitleButKeepsForBinaryVideo() {
        val gzipSubHeaders = mapOf(
            "Content-Type" to "text/vtt; charset=utf-8",
            "Content-Encoding" to "gzip",
            "Content-Length" to "1200"
        )
        assertEquals(
            C.LENGTH_UNSET.toLong(),
            MiruroRoutingHelpers.resolveBytesRemaining(
                dataSpecLength = C.LENGTH_UNSET.toLong(),
                dataSpecPosition = 0L,
                httpCode = 200,
                headers = gzipSubHeaders
            )
        )
        val sanitized = MiruroRoutingHelpers.sanitizeResponseHeadersForStream(gzipSubHeaders, unsetLength = true)
        assertFalse(sanitized.containsKey("Content-Encoding"))
        assertFalse(sanitized.containsKey("Content-Length"))
        assertEquals(listOf("text/vtt; charset=utf-8"), sanitized["Content-Type"])

        val videoHeaders = mapOf(
            "Content-Type" to "video/mp2t",
            "Content-Length" to "65536"
        )
        assertEquals(
            65536L,
            MiruroRoutingHelpers.resolveBytesRemaining(
                dataSpecLength = C.LENGTH_UNSET.toLong(),
                dataSpecPosition = 0L,
                httpCode = 200,
                headers = videoHeaders
            )
        )
        assertEquals(
            65000L,
            MiruroRoutingHelpers.resolveBytesRemaining(
                dataSpecLength = C.LENGTH_UNSET.toLong(),
                dataSpecPosition = 536L,
                httpCode = 200,
                headers = videoHeaders
            )
        )
    }

    @Test
    fun prepareMiruroRequestHeaders_fillsDefaultsDeduplicatesAndScopesCredentials() {
        val miruroHeaders = MiruroRoutingHelpers.prepareMiruroRequestHeaders(
            urlString = "https://www.miruro.cx/api/sub?id=42",
            defaultHeaders = mapOf("user-agent" to "OldUA/1.0"),
            requestHeaders = mapOf("User-Agent" to "Gecko/143.0"),
            dataSpecPosition = 0L,
            dataSpecLength = C.LENGTH_UNSET.toLong()
        )
        assertEquals("Gecko/143.0", miruroHeaders["User-Agent"])
        assertEquals(1, miruroHeaders.keys.count { it.equals("user-agent", ignoreCase = true) })
        assertEquals(
            MiruroUrlResolver.defaultRefererFor(MiruroProvider.DEFAULT_BASE_URL, "https://www.miruro.cx/api/sub?id=42"),
            miruroHeaders["Referer"]
        )
        assertEquals("https://miruro.cx", miruroHeaders["Origin"])

        val thirdPartyHeaders = MiruroRoutingHelpers.prepareMiruroRequestHeaders(
            urlString = "https://cdn.other.net/subs/en.vtt",
            defaultHeaders = mapOf(
                "Cookie" to "cf_clearance=secret",
                "Authorization" to "Bearer secret",
                "Referer" to "https://cdn.other.net/"
            ),
            requestHeaders = mapOf("referer" to "https://embed.other.net/"),
            dataSpecPosition = 100L,
            dataSpecLength = 500L
        )
        assertFalse(thirdPartyHeaders.keys.any { it.equals("cookie", ignoreCase = true) })
        assertFalse(thirdPartyHeaders.keys.any { it.equals("authorization", ignoreCase = true) })
        assertEquals(1, thirdPartyHeaders.keys.count { it.equals("referer", ignoreCase = true) })
        assertEquals("https://embed.other.net/", thirdPartyHeaders["referer"])
        assertEquals("bytes=100-599", thirdPartyHeaders["Range"])
    }

    // ---- 3. SubtitleLoadSupport: URL Normalization, MIME Sniffing & Media3 Normalization ----

    @Test
    fun normalizeSubtitleUrl_handlesProtocolRelativeAndRejectsInvalidSchemes() {
        assertEquals("https://cdn.example/sub.vtt", SubtitleLoadSupport.normalizeSubtitleUrl("  //cdn.example/sub.vtt  "))
        assertEquals("https://miruro.cx/subs/en.vtt", SubtitleLoadSupport.normalizeSubtitleUrl("https://miruro.cx/subs/en.vtt"))
        assertNull(SubtitleLoadSupport.normalizeSubtitleUrl(""))
        assertNull(SubtitleLoadSupport.normalizeSubtitleUrl("   "))
        assertNull(SubtitleLoadSupport.normalizeSubtitleUrl("javascript:alert(1)"))
        assertNull(SubtitleLoadSupport.normalizeSubtitleUrl("data:text/vtt,WEBVTT"))
        assertNull(SubtitleLoadSupport.normalizeSubtitleUrl("blob:https://miruro.cx/123"))
        assertNull(SubtitleLoadSupport.normalizeSubtitleUrl("about:blank"))
    }

    @Test
    fun hasExplicitSubtitleExtension_identifiesExtensionlessProxyUrls() {
        assertTrue(SubtitleLoadSupport.hasExplicitSubtitleExtension("https://miruro.cx/subs/en.vtt?sig=abc#t=1"))
        assertTrue(SubtitleLoadSupport.hasExplicitSubtitleExtension("https://cdn.example/subs/en.srt"))
        assertTrue(SubtitleLoadSupport.hasExplicitSubtitleExtension("https://cdn.example/subs/en.ass?v=2"))
        assertTrue(SubtitleLoadSupport.hasExplicitSubtitleExtension("https://cdn.example/subs/en.ssa"))
        assertTrue(SubtitleLoadSupport.hasExplicitSubtitleExtension("https://cdn.example/subs/en.ttml"))

        assertFalse(SubtitleLoadSupport.hasExplicitSubtitleExtension("https://miruro.cx/api/subtitle?id=9876"))
        assertFalse(SubtitleLoadSupport.hasExplicitSubtitleExtension("https://miruro.cx/proxy/sub/abc123"))
        assertFalse(SubtitleLoadSupport.hasExplicitSubtitleExtension("https://miruro.cx/api/sub?url=https://a/b.vtt"))
    }

    @Test
    fun detectSubtitleMimeType_prefersBodyContentAndContentTypeOverExtension() {
        // Extensionless URL returning SRT
        val srtBody = "1\n00:00:01,000 --> 00:00:03,000\nHello world"
        assertEquals(
            MimeTypes.APPLICATION_SUBRIP,
            SubtitleLoadSupport.detectSubtitleMimeType(
                url = "https://miruro.cx/api/sub?id=1",
                contentType = "text/plain",
                bodySample = srtBody
            )
        )
        // Misnamed .vtt URL actually returning ASS/SSA
        val assBody = "[Script Info]\nTitle: Ep1\n[Events]\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,Hi"
        assertEquals(
            MimeTypes.TEXT_SSA,
            SubtitleLoadSupport.detectSubtitleMimeType(
                url = "https://miruro.cx/subs/ep1.vtt",
                contentType = "text/vtt",
                bodySample = assBody
            )
        )
        // Extensionless URL with BOM + WebVTT
        assertEquals(
            MimeTypes.TEXT_VTT,
            SubtitleLoadSupport.detectSubtitleMimeType(
                url = "https://miruro.cx/api/sub?id=2",
                contentType = null,
                bodySample = "\uFEFF\n\nWEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHi"
            )
        )
        // Content-Type header fallback when bodySample is empty
        assertEquals(
            MimeTypes.APPLICATION_SUBRIP,
            SubtitleLoadSupport.detectSubtitleMimeType(
                url = "https://miruro.cx/api/sub?id=3",
                contentType = "application/x-subrip; charset=utf-8",
                bodySample = null
            )
        )
    }

    @Test
    fun normalizeSubtitleContentForMedia3_stripsBomAndLeadingBlankLines() {
        val rawVtt = "\uFEFF\r\n\r\nWEBVTT\r\n\r\n00:00:01.000 --> 00:00:03.000\r\nHello\r\n"
        val cleanedVtt = SubtitleLoadSupport.normalizeSubtitleContentForMedia3(rawVtt, MimeTypes.TEXT_VTT)
        assertTrue("Expected WEBVTT at index 0, got: $cleanedVtt", cleanedVtt.startsWith("WEBVTT\n\n"))
        assertFalse(cleanedVtt.contains('\r'))
        assertFalse(cleanedVtt.startsWith("\uFEFF"))

        val headerlessVtt = "00:00:01.000 --> 00:00:03.000\nHello"
        assertTrue(
            SubtitleLoadSupport.normalizeSubtitleContentForMedia3(headerlessVtt, MimeTypes.TEXT_VTT)
                .startsWith("WEBVTT\n\n")
        )

        val rawSrt = "\uFEFF1\r\n00:00:01,000 --> 00:00:03,000\r\nHello"
        val cleanedSrt = SubtitleLoadSupport.normalizeSubtitleContentForMedia3(rawSrt, MimeTypes.APPLICATION_SUBRIP)
        assertTrue(cleanedSrt.startsWith("1\n00:00:01,000 --> 00:00:03,000"))
    }

    // ---- 4. Media3 SubtitleConfiguration Selection, Switching, Disabling & Translation ----

    @Test
    fun buildMedia3SubtitleConfiguration_coversSelectionSwitchingDisablingAndAiTracks() {
        val enConfig = SubtitleLoadSupport.buildMedia3SubtitleConfiguration(
            rawUrl = "//miruro.cx/subs/en.vtt",
            language = "en",
            label = "English",
            isSelected = true
        )
        assertNotNull(enConfig)
        assertEquals("https://miruro.cx/subs/en.vtt", enConfig!!.uri.toString())
        assertEquals(MimeTypes.TEXT_VTT, enConfig.mimeType)
        assertEquals("en", enConfig.language)
        assertEquals("English", enConfig.label)
        assertEquals("english_en", enConfig.id)
        assertEquals(C.SELECTION_FLAG_DEFAULT, enConfig.selectionFlags)

        // Switching to Spanish (SRT override from cache): English deselected, Spanish default
        val enDeselected = SubtitleLoadSupport.buildMedia3SubtitleConfiguration(
            rawUrl = "https://miruro.cx/subs/en.vtt",
            language = "en",
            label = "English",
            isSelected = false
        )!!
        val esCached = SubtitleLoadSupport.buildMedia3SubtitleConfiguration(
            rawUrl = "file:///data/cache/playback_subtitles/abc.srt",
            language = "es",
            label = "Spanish",
            isSelected = true,
            mimeTypeOverride = MimeTypes.APPLICATION_SUBRIP
        )!!
        assertEquals(0, enDeselected.selectionFlags)
        assertEquals(C.SELECTION_FLAG_DEFAULT, esCached.selectionFlags)
        assertEquals(MimeTypes.APPLICATION_SUBRIP, esCached.mimeType)

        // Disabling subtitles ("Off"): neither track has default flag
        val disabled = SubtitleLoadSupport.buildMedia3SubtitleConfiguration(
            rawUrl = "https://miruro.cx/subs/en.vtt",
            language = "en",
            label = "English",
            isSelected = false
        )!!
        assertEquals(0, disabled.selectionFlags)

        // AI-translated local subtitle track works with stable ID and VTT MIME
        val aiTrack = SubtitleLoadSupport.buildMedia3SubtitleConfiguration(
            rawUrl = "file:///data/user/0/app/files/translated/ep1_ar.vtt",
            language = "ar",
            label = "✨ Arabic (AI)",
            isSelected = true
        )!!
        assertEquals(MimeTypes.TEXT_VTT, aiTrack.mimeType)
        assertEquals(C.SELECTION_FLAG_DEFAULT, aiTrack.selectionFlags)
        assertNotNull(aiTrack.id)

        // Blank / malformed URLs are safely skipped
        assertNull(
            SubtitleLoadSupport.buildMedia3SubtitleConfiguration(
                rawUrl = "   ",
                language = "en",
                label = "Broken",
                isSelected = false
            )
        )
    }

    @Test
    fun deduplicateHeadersCaseInsensitive_keepsLatestValueWithoutDuplicates() {
        val result = SubtitleLoadSupport.deduplicateHeadersCaseInsensitive(
            linkedMapOf(
                "referer" to "https://old.example/",
                "Origin" to "https://miruro.cx",
                "Referer" to "https://new.example/",
                "Empty" to "   "
            )
        )
        assertEquals(2, result.size)
        assertEquals("https://new.example/", result["Referer"])
        assertEquals("https://miruro.cx", result["Origin"])
    }
}
