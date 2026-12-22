package com.example.translation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.translation.cache.TranslatedSubtitleCache
import com.example.translation.chunker.SubtitleChunker
import com.example.translation.model.SubtitleCue
import com.example.translation.parser.SubtitleParser
import com.example.translation.security.SecureKeyStorage
import com.example.translation.validation.TranslationValidator
import com.example.translation.validation.ValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubtitleTranslationTest {

    @Test
    fun `test WebVTT parsing and cue extraction`() {
        val vtt = """
            WEBVTT

            1
            00:00:01.000 --> 00:00:04.000
            Where are you going?

            2
            00:00:05.500 --> 00:00:08.200
            Wait for me!
        """.trimIndent()

        val cues = SubtitleParser.parse(vtt)
        assertEquals(2, cues.size)
        assertEquals(1, cues[0].id)
        assertEquals(1000L, cues[0].startTimeMs)
        assertEquals(4000L, cues[0].endTimeMs)
        assertEquals("Where are you going?", cues[0].text)

        assertEquals(2, cues[1].id)
        assertEquals(5500L, cues[1].startTimeMs)
        assertEquals(8200L, cues[1].endTimeMs)
        assertEquals("Wait for me!", cues[1].text)
    }

    @Test
    fun `test SRT parsing and cue extraction`() {
        val srt = """
            1
            00:01:20,000 --> 00:01:23,500
            Hello world!
            Second line.

            2
            00:01:24,000 --> 00:01:26,000
            Goodbye!
        """.trimIndent()

        val cues = SubtitleParser.parse(srt)
        assertEquals(2, cues.size)
        assertEquals(1, cues[0].id)
        assertEquals(80000L, cues[0].startTimeMs)
        assertEquals(83500L, cues[0].endTimeMs)
        assertEquals("Hello world!\nSecond line.", cues[0].text)
    }

    @Test
    fun `test ASS parsing and tag stripping`() {
        val ass = """
            [Script Info]
            Title: Test
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,{\k40}Kamehameha!
            Dialogue: 0,0:00:05.00,0:00:07.50,Default,,0,0,0,,Line 1\NLine 2
        """.trimIndent()

        val cues = SubtitleParser.parse(ass)
        assertEquals(2, cues.size)
        assertEquals(1000L, cues[0].startTimeMs)
        assertEquals(4000L, cues[0].endTimeMs)
        assertEquals("Kamehameha!", cues[0].text)

        assertEquals(5000L, cues[1].startTimeMs)
        assertEquals(7500L, cues[1].endTimeMs)
        assertEquals("Line 1\nLine 2", cues[1].text)
    }

    @Test
    fun `test SubtitleChunker creates chunks and context`() {
        val cues = (1..30).map { i ->
            SubtitleCue(
                id = i,
                startTimeMs = i * 1000L,
                endTimeMs = (i + 1) * 1000L,
                text = "Subtitle line number $i"
            )
        }

        val chunks = SubtitleChunker.createChunks(cues, maxChars = 200, maxCues = 10)
        assertTrue(chunks.size >= 3)
        assertEquals(1, chunks[0].entries.first().id)

        // Verify context is present for chunk 1+
        assertTrue(chunks[1].contextEntries.isNotEmpty())
    }

    @Test
    fun `test TranslationValidator with valid response`() {
        val json = """
            [
              {"id": 1, "translation": "کجا می‌روی؟"},
              {"id": 2, "translation": "صبر کن!"}
            ]
        """.trimIndent()

        val result = TranslationValidator.validate(json, setOf(1, 2))
        assertTrue(result is ValidationResult.Success)
        val success = result as ValidationResult.Success
        assertEquals(2, success.entries.size)
        assertEquals("کجا می‌روی؟", success.entries[0].translation)
        assertEquals("صبر کن!", success.entries[1].translation)
    }

    @Test
    fun `test TranslationValidator rejects missing ID`() {
        val json = """
            [
              {"id": 1, "translation": "Where are you going?"}
            ]
        """.trimIndent()

        val result = TranslationValidator.validate(json, setOf(1, 2))
        assertTrue(result is ValidationResult.Failure)
        val failure = result as ValidationResult.Failure
        assertTrue(failure.reason.contains("omitted"))
    }

    @Test
    fun `test TranslationValidator rejects unexpected ID`() {
        val json = """
            [
              {"id": 1, "translation": "Where?"},
              {"id": 999, "translation": "Who?"}
            ]
        """.trimIndent()

        val result = TranslationValidator.validate(json, setOf(1))
        assertTrue(result is ValidationResult.Failure)
        val failure = result as ValidationResult.Failure
        assertTrue(failure.reason.contains("Unexpected ID"))
    }

    @Test
    fun `test TranslationValidator handles markdown fenced JSON`() {
        val json = """
            ```json
            [
              {"id": 1, "translation": "Valid translation"}
            ]
            ```
        """.trimIndent()

        val result = TranslationValidator.validate(json, setOf(1))
        assertTrue(result is ValidationResult.Success)
    }

    @Test
    fun `test TranslationValidator handles malformed unbraced JSON like user error`() {
        val json = """
            [
              "id": 696,
              "text": "Translation of 696",
              {
                "id": 697,
                "text": "Translation of 697"
              },
              "id": 698,
              "text": "Translation of 698"
            ]
        """.trimIndent()

        val result = TranslationValidator.validate(json, setOf(696, 697, 698))
        assertTrue("Expected Success but got: $result", result is ValidationResult.Success)
        val entries = (result as ValidationResult.Success).entries
        assertEquals(3, entries.size)
        assertEquals(696, entries[0].id)
        assertEquals("Translation of 696", entries[0].translation)
        assertEquals(697, entries[1].id)
        assertEquals("Translation of 697", entries[1].translation)
        assertEquals(698, entries[2].id)
        assertEquals("Translation of 698", entries[2].translation)
    }

    @Test
    fun `test TranslationValidator handles trailing commas`() {
        val json = """
            [
              {"id": 1, "text": "First",},
              {"id": 2, "text": "Second",},
            ]
        """.trimIndent()

        val result = TranslationValidator.validate(json, setOf(1, 2))
        assertTrue(result is ValidationResult.Success)
        val entries = (result as ValidationResult.Success).entries
        assertEquals(2, entries.size)
        assertEquals("First", entries[0].translation)
        assertEquals("Second", entries[1].translation)
    }

    @Test
    fun `test TranslationValidator handles wrapped object and single item`() {
        val wrappedJson = """
            {
              "targetSubtitlesToTranslate": [
                {"id": 10, "text": "Hello"}
              ]
            }
        """.trimIndent()
        val result1 = TranslationValidator.validate(wrappedJson, setOf(10))
        assertTrue(result1 is ValidationResult.Success)

        val singleJson = """
            {"id": 10, "text": "Hello single"}
        """.trimIndent()
        val result2 = TranslationValidator.validate(singleJson, setOf(10))
        assertTrue(result2 is ValidationResult.Success)
    }

    @Test
    fun `test TranslationValidator handles NDJSON without array wrapper`() {
        val ndjson = """
            {"id": 1, "text": "Line one"}
            {"id": 2, "text": "Line two"}
        """.trimIndent()

        val result = TranslationValidator.validate(ndjson, setOf(1, 2))
        assertTrue(result is ValidationResult.Success)
        val entries = (result as ValidationResult.Success).entries
        assertEquals(2, entries.size)
    }

    @Test
    fun `test SubtitleParser reconstructVtt preserves exact timestamps`() {
        val cues = listOf(
            SubtitleCue(id = 1, startTimeMs = 1234L, endTimeMs = 5678L, text = "Original 1"),
            SubtitleCue(id = 2, startTimeMs = 6000L, endTimeMs = 9000L, text = "Original 2")
        )

        val translations = mapOf(
            1 to "Translated 1",
            2 to "Translated 2"
        )

        val vtt = SubtitleParser.reconstructVtt(cues, translations)
        assertTrue(vtt.contains("00:00:01.234 --> 00:00:05.678"))
        assertTrue(vtt.contains("Translated 1"))
        assertTrue(vtt.contains("00:00:06.000 --> 00:00:09.000"))
        assertTrue(vtt.contains("Translated 2"))
    }

    @Test
    fun `test TranslatedSubtitleCache saving and loading`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = TranslatedSubtitleCache(context)
        cache.clearCache()

        val vttContent = """
            WEBVTT

            1
            00:00:01.000 --> 00:00:04.000
            سلام دنیا
        """.trimIndent()

        val track = cache.saveTranslatedSubtitle(
            animeId = "test_anime_99",
            episodeNumber = "1",
            originalUrl = "https://example.com/subs.vtt",
            sourceLang = "en",
            targetLanguage = "fa",
            targetLanguageName = "Persian",
            vttContent = vttContent
        )

        assertEquals("fa", track.language)
        assertTrue(track.label.startsWith("✨"))
        assertTrue(track.label.contains("Persian (AI)"))

        // Load back
        val loaded = cache.getCachedTrack("test_anime_99", "1", "fa")
        assertNotNull(loaded)
        assertEquals("fa", loaded?.language)
        assertEquals(track.label, loaded?.label)

        val allTracks = cache.getCachedTracksForEpisode("test_anime_99", "1")
        assertEquals(1, allTracks.size)
        assertEquals("fa", allTracks[0].language)
    }

    @Test
    fun `test SecureKeyStorage save and retrieval`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testKey = "AIzaSyD-TEST-KEY-123456789"

        SecureKeyStorage.saveGoogleApiKey(context, testKey)
        val loaded = SecureKeyStorage.getGoogleApiKey(context)
        assertEquals(testKey, loaded)

        // Clear key
        SecureKeyStorage.saveGoogleApiKey(context, "")
        val empty = SecureKeyStorage.getGoogleApiKey(context)
        assertEquals("", empty)
    }

    @Test
    fun `test SupportedLanguages includes required languages`() {
        val requiredCodes = listOf("fa", "ar", "tr", "az", "ru", "de", "fr", "es", "it", "pt", "nl", "pl", "uk", "el", "he", "hi", "ur", "bn", "id", "ms", "vi", "th", "zh-Hans", "zh-Hant", "ja", "ko")
        val allCodes = com.example.translation.model.SupportedLanguages.list.map { it.code }.toSet()
        for (code in requiredCodes) {
            assertTrue("Expected language code '$code' in SupportedLanguages", allCodes.contains(code))
        }
        // Test normalized lookup
        assertNotNull(com.example.translation.model.SupportedLanguages.findByCode("zh"))
        assertNotNull(com.example.translation.model.SupportedLanguages.findByCode("zh-CN"))
        assertNotNull(com.example.translation.model.SupportedLanguages.findByCode("fa"))
    }

    @Test
    fun `test TranslationErrorInfo fields for diagnostic UI`() {
        val info = com.example.translation.model.TranslationErrorInfo(
            userSummary = "Google AI Studio could not translate the subtitle.",
            provider = "Google AI Studio",
            model = "gemini-2.5-flash",
            chunkInfo = "2 / 8",
            httpStatus = "200",
            stage = "JSON parsing",
            errorMessage = "Invalid JSON structure from model: Model omitted 1 requested IDs: [4]"
        )

        assertEquals("Google AI Studio could not translate the subtitle.", info.userSummary)
        assertEquals("Google AI Studio", info.provider)
        assertEquals("gemini-2.5-flash", info.model)
        assertEquals("2 / 8", info.chunkInfo)
        assertEquals("200", info.httpStatus)
        assertEquals("JSON parsing", info.stage)
        assertTrue(info.errorMessage.contains("omitted"))
    }

    @Test
    fun `test SubtitleParser guarantees strictly unique positive cue IDs`() {
        // VTT with duplicated ID lines
        val duplicateIdVtt = """
            WEBVTT

            1
            00:00:01.000 --> 00:00:03.000
            First line

            1
            00:00:04.000 --> 00:00:06.000
            Second line with duplicate ID

            00:00:07.000 --> 00:00:09.000
            Third line without explicit ID
        """.trimIndent()

        val cues = SubtitleParser.parse(duplicateIdVtt)
        assertEquals(3, cues.size)
        val ids = cues.map { it.id }
        assertEquals(ids.distinct().size, ids.size)
        assertTrue(ids.all { it > 0 })
    }

    @Test
    fun `test GoogleAIStudioProvider model selection and custom model support`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = com.example.translation.providers.GoogleAIStudioProvider(context)

        // Default model
        assertEquals("gemini-2.5-flash", provider.getSelectedModel())

        // Custom model setting
        provider.setSelectedModel("gemini-custom-fine-tuned-model")
        assertEquals("gemini-custom-fine-tuned-model", provider.getSelectedModel())

        // Strips models/ prefix properly
        provider.setSelectedModel("models/gemini-2.0-flash")
        assertEquals("gemini-2.0-flash", provider.getSelectedModel())

        // Reset to default
        provider.setSelectedModel("gemini-2.5-flash")
        assertEquals("gemini-2.5-flash", provider.getSelectedModel())
    }

    @Test
    fun `test SubtitleParser throws SubtitleParseException for empty or blank input`() {
        var threw = false
        try {
            SubtitleParser.parse("")
        } catch (e: com.example.translation.parser.SubtitleParseException) {
            threw = true
            assertTrue(e.message?.contains("empty or blank") == true)
        }
        assertTrue("Expected SubtitleParseException for empty string", threw)
    }

    @Test
    fun `test SubtitleParser throws SubtitleParseException for malformed input with no cues`() {
        val malformed = """
            This is just random text from an HTML error page.
            <div class="error">404 Not Found</div>
        """.trimIndent()

        var threw = false
        try {
            SubtitleParser.parse(malformed)
        } catch (e: com.example.translation.parser.SubtitleParseException) {
            threw = true
            assertTrue(e.message?.contains("No subtitle cues could be parsed") == true)
        }
        assertTrue("Expected SubtitleParseException for malformed HTML content", threw)
    }

    @Test
    fun `test SubtitleParser handles Persian and Unicode text`() {
        val persianSrt = """
            1
            00:00:01,000 --> 00:00:03,500
            سلام دنیا! این یک زیرنویس فارسی است.

            2
            00:00:04,000 --> 00:00:06,000
            «آیا همه‌چیز خوب پیش می‌رود؟» — بله، عالی است!
        """.trimIndent()

        val cues = SubtitleParser.parse(persianSrt)
        assertEquals(2, cues.size)
        assertEquals("سلام دنیا! این یک زیرنویس فارسی است.", cues[0].text)
        assertTrue(cues[1].text.contains("«آیا همه‌چیز خوب پیش می‌رود؟»"))
    }

    @Test
    fun `test SubtitleParser handles long cues and dialogue punctuation`() {
        val longCue = "A".repeat(500)
        val srt = """
            1
            00:00:01,000 --> 00:00:05,000
            $longCue

            2
            00:00:06,000 --> 00:00:08,000
            Wait, what did he say? "No way!" — he shouted. (Or did he?)
        """.trimIndent()

        val cues = SubtitleParser.parse(srt)
        assertEquals(2, cues.size)
        assertEquals(500, cues[0].text.length)
        assertTrue(cues[1].text.contains("\"No way!\""))
    }

    @Test
    fun `test SubtitleParser format detection`() {
        assertEquals("ASS/SSA", SubtitleParser.detectFormat("[Events]\nFormat: Layer, Start, End, Text"))
        assertEquals("ASS/SSA", SubtitleParser.detectFormat("some text", "https://example.com/subs.ass"))
        assertEquals("WebVTT", SubtitleParser.detectFormat("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi"))
        assertEquals("WebVTT", SubtitleParser.detectFormat("some text", "https://example.com/subs.vtt"))
        assertEquals("SRT", SubtitleParser.detectFormat("1\n00:00:01,000 --> 00:00:02,000\nHi", "https://example.com/subs.srt"))
    }

    @Test
    fun `test createTranslationErrorInfo builds root cause and cause chain`() {
        val root = java.io.IOException("Connection reset by peer")
        val intermediate = IllegalStateException("Stream broken", root)
        val top = RuntimeException("Pipeline failure", intermediate)

        val info = com.example.translation.model.createTranslationErrorInfo(
            userSummary = "Translation failed during network call.",
            provider = "Google AI Studio",
            model = "gemini-2.5-flash",
            stage = "Subtitle parsing",
            throwable = top
        )

        assertEquals("Google AI Studio", info.provider)
        assertEquals("gemini-2.5-flash", info.model)
        assertEquals("Subtitle parsing", info.stage)
        assertEquals("java.lang.RuntimeException", info.exceptionClass)
        assertTrue(info.causeChain.contains("IllegalStateException"))
        assertTrue(info.causeChain.contains("IOException"))
        assertTrue(info.rootCause.contains("java.io.IOException: Connection reset by peer"))
        assertTrue(info.stackTrace.contains("RuntimeException"))
    }

    @Test
    fun `test ASS tag regex stripping with empty braces and multiple blocks`() {
        val assContent = """
            [Script Info]
            Title: Tag Regression Test
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,{\pos(192,20)}{\fad(200,200)}Top banner text
            Dialogue: 0,0:00:03.50,0:00:05.50,Default,,0,0,0,,{}Empty brace test
            Dialogue: 0,0:00:06.00,0:00:08.00,Default,,0,0,0,,{\an8\c&H00FFFF&\b1}Multi-tag single block
            Dialogue: 0,0:00:08.50,0:00:10.50,Default,,0,0,0,,{\pos(0,0)}سلام دنیا!{\fad(100,100)} این یک متن فارسی است.
            Dialogue: 0,0:00:11.00,0:00:13.00,Default,,0,0,0,,Normal dialogue: "Are you ready?" (Yes, let's go!)
        """.trimIndent()

        val cues = SubtitleParser.parse(assContent)
        assertEquals(5, cues.size)
        assertEquals("Top banner text", cues[0].text)
        assertEquals("Empty brace test", cues[1].text)
        assertEquals("Multi-tag single block", cues[2].text)
        assertEquals("سلام دنیا! این یک متن فارسی است.", cues[3].text)
        assertEquals("Normal dialogue: \"Are you ready?\" (Yes, let's go!)", cues[4].text)
    }

    @Test
    fun `test SRT formatting tag stripping with mixed HTML and ASS curly braces`() {
        val srtContent = """
            1
            00:00:01,000 --> 00:00:03,000
            <i>{\an8}Italic text at top</i>

            2
            00:00:04,000 --> 00:00:06,000
            <b>{\c&H0000FF&}Red bold text{\r}</b>

            3
            00:00:07,000 --> 00:00:09,000
            {}Plain text with empty braces
        """.trimIndent()

        val cues = SubtitleParser.parse(srtContent)
        assertEquals(3, cues.size)
        assertEquals("Italic text at top", cues[0].text)
        assertEquals("Red bold text", cues[1].text)
        assertEquals("Plain text with empty braces", cues[2].text)
    }

    @Test
    fun `test end-to-end translation pipeline flow with Google Gemini response`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = TranslatedSubtitleCache(context)

        // 1. Original ASS subtitle content
        val rawAss = """
            [Script Info]
            Title: Pipeline Test
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.20,0:00:04.50,Default,,0,0,0,,{\k40}Hello world!
            Dialogue: 0,0:00:05.00,0:00:08.00,Default,,0,0,0,,{\pos(100,200)}Welcome to anime streaming.
        """.trimIndent()

        // 2. SubtitleParser parse
        val cues = SubtitleParser.parse(rawAss)
        assertEquals(2, cues.size)
        assertEquals("Hello world!", cues[0].text)
        assertEquals("Welcome to anime streaming.", cues[1].text)
        assertEquals(1200L, cues[0].startTimeMs)
        assertEquals(4500L, cues[0].endTimeMs)

        // 3. SubtitleChunker
        val chunks = SubtitleChunker.createChunks(cues)
        assertEquals(1, chunks.size)
        val chunk = chunks[0]
        assertEquals(2, chunk.entries.size)

        // 4. Prompt construction
        val request = com.example.translation.model.TranslationRequest(
            entries = chunk.entries,
            sourceLanguage = "en",
            targetLanguage = "fa",
            targetLanguageName = "Persian"
        )
        val prompt = com.example.translation.prompt.TranslationPromptBuilder.buildUserContent(request)
        assertTrue(prompt.contains("Hello world!"))
        assertTrue(prompt.contains("Persian"))

        // 5. Simulated Gemini API response
        val mockGeminiResponse = """
            [
              {"id": 1, "translation": "سلام دنیا!"},
              {"id": 2, "translation": "به پخش انیمه خوش آمدید."}
            ]
        """.trimIndent()

        // 6. Response validation
        val validation = TranslationValidator.validate(mockGeminiResponse, setOf(1, 2))
        assertTrue(validation is ValidationResult.Success)
        val success = validation as ValidationResult.Success
        val translations = success.entries.associate { it.id to it.translation }

        // 7. Subtitle reconstruction
        val reconstructedVtt = SubtitleParser.reconstructVtt(cues, translations)
        assertTrue(reconstructedVtt.startsWith("WEBVTT"))
        assertTrue(reconstructedVtt.contains("00:00:01.200 --> 00:00:04.500"))
        assertTrue(reconstructedVtt.contains("سلام دنیا!"))
        assertTrue(reconstructedVtt.contains("00:00:05.000 --> 00:00:08.000"))
        assertTrue(reconstructedVtt.contains("به پخش انیمه خوش آمدید."))

        // 8. Cache storage and retrieval
        val savedTrack = cache.saveTranslatedSubtitle(
            animeId = "cuj_anime_1",
            episodeNumber = "1",
            originalUrl = "https://example.com/subs.ass",
            sourceLang = "en",
            targetLanguage = "fa",
            targetLanguageName = "Persian",
            vttContent = reconstructedVtt
        )

        assertEquals("fa", savedTrack.language)
        val loadedTrack = cache.getCachedTrack("cuj_anime_1", "1", "fa")
        assertNotNull(loadedTrack)
        assertEquals(savedTrack.label, loadedTrack?.label)
    }

    @Test
    fun `test TranslationPromptBuilder buildSystemInstruction contains new prompt directives`() {
        val instruction = com.example.translation.prompt.TranslationPromptBuilder.buildSystemInstruction("en", "fa")
        assertTrue(instruction.contains("You are a professional audiovisual subtitle translator."))
        assertTrue(instruction.contains("Translate movie, TV series, anime, and other audiovisual dialogue naturally"))
        assertTrue(instruction.contains("Translation principles"))
        assertTrue(instruction.contains("Subtitle integrity"))
        assertTrue(instruction.contains("Quality priority"))
        assertTrue(instruction.contains("Return ONLY the output format requested by the application."))
    }

    @Test
    fun `test TranslationProviderManager performs NO automatic retry and ZERO provider fallback on error`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = TranslationProviderManager(context)

        // Mock request
        val request = com.example.translation.model.TranslationRequest(
            entries = listOf(com.example.translation.model.TranslationEntry(1, "Test line")),
            sourceLanguage = "en",
            targetLanguage = "fa",
            targetLanguageName = "Persian"
        )

        val result = manager.translate(
            request = request,
            providerId = com.example.translation.model.TranslationProviderConfig.GOOGLE_AI_STUDIO_ID
        )
        // If API key is not configured or network fails, it returns an Error without throwing or falling back
        assertTrue(result is com.example.translation.model.TranslationResult.Error)
        val err = result as com.example.translation.model.TranslationResult.Error
        assertEquals("Google AI Studio", err.providerName)
    }

    @Test
    fun `test PartialTranslationStore persists and resumes skipping completed cues`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val partialStore = com.example.translation.cache.PartialTranslationStore(context)

        val animeId = "test_anime_101"
        val episodeNumber = "1"
        val subtitleHash = "hash123456789abc"
        val sourceLang = "en"
        val targetLang = "fa"

        // Clear any old data
        partialStore.clearPartial(animeId, episodeNumber, subtitleHash, sourceLang, targetLang)

        // Step 1: Simulate attempt 1 translating cues 1 to 5 out of 10
        val allCues = (1..10).map { i ->
            SubtitleCue(
                id = i,
                startTimeMs = i * 1000L,
                endTimeMs = (i + 1) * 1000L,
                text = "Dialogue line $i"
            )
        }

        val completedAttempt1 = (1..5).associate { it to "ترجمه خط $it" }
        partialStore.savePartialTranslations(
            animeId = animeId,
            episodeNumber = episodeNumber,
            subtitleHash = subtitleHash,
            sourceLang = sourceLang,
            targetLanguage = targetLang,
            translations = completedAttempt1,
            totalCues = 10
        )

        // Step 2: Simulate retry - load partial translations
        val loadedPartial = partialStore.loadPartialTranslations(
            animeId = animeId,
            episodeNumber = episodeNumber,
            subtitleHash = subtitleHash,
            sourceLang = sourceLang,
            targetLanguage = targetLang
        )
        assertEquals(5, loadedPartial.size)
        assertEquals("ترجمه خط 1", loadedPartial[1])
        assertEquals("ترجمه خط 5", loadedPartial[5])

        // Step 3: Identify remaining untranslated cues (cues 1..5 skipped)
        val remainingCues = allCues.filter { it.id !in loadedPartial }
        assertEquals(5, remainingCues.size)
        assertEquals(6, remainingCues.first().id)
        assertEquals(10, remainingCues.last().id)

        // Step 4: Simulate translating remaining cues 6..10
        val finalTranslations = mutableMapOf<Int, String>()
        finalTranslations.putAll(loadedPartial)
        for (cue in remainingCues) {
            finalTranslations[cue.id] = "ترجمه خط ${cue.id}"
        }
        assertEquals(10, finalTranslations.size)

        // Step 5: Reconstruct WebVTT containing all 10 cues
        val vtt = SubtitleParser.reconstructVtt(allCues, finalTranslations)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("ترجمه خط 1"))
        assertTrue(vtt.contains("ترجمه خط 10"))

        // Cleanup
        partialStore.clearPartial(animeId, episodeNumber, subtitleHash, sourceLang, targetLang)
        val afterClear = partialStore.loadPartialTranslations(
            animeId = animeId,
            episodeNumber = episodeNumber,
            subtitleHash = subtitleHash,
            sourceLang = sourceLang,
            targetLanguage = targetLang
        )
        assertTrue(afterClear.isEmpty())
    }

    @Test
    fun `test TranslationErrorInfo stores retryAfterSeconds and TranslationState transitions`() {
        val errorInfo = com.example.translation.model.createTranslationErrorInfo(
            userSummary = "Google AI Studio returned HTTP 429.",
            provider = "Google AI Studio",
            model = "gemini-3.5-flash-lite",
            stage = "Rate limiting",
            throwable = null,
            chunkInfo = "17 / 67",
            httpStatus = "429",
            customErrorMessage = "Google AI Studio quota exceeded (rate limit 429). Please retry in 31.39s. Retry-After: 31s.",
            completedCues = "16 / 67",
            remainingCues = "51",
            retryAfterSeconds = 31L
        )

        assertEquals("429", errorInfo.httpStatus)
        assertEquals(31L, errorInfo.retryAfterSeconds)
        assertEquals("17 / 67", errorInfo.chunkInfo)
        assertEquals("16 / 67", errorInfo.completedCues)
        assertEquals("51", errorInfo.remainingCues)
        assertTrue(errorInfo.errorMessage.contains("Retry-After: 31s"))

        // Test TranslationState values
        val states = com.example.translation.model.TranslationState.values()
        assertTrue(states.contains(com.example.translation.model.TranslationState.IDLE))
        assertTrue(states.contains(com.example.translation.model.TranslationState.RUNNING))
        assertTrue(states.contains(com.example.translation.model.TranslationState.COMPLETED))
        assertTrue(states.contains(com.example.translation.model.TranslationState.FAILED_WAITING_FOR_USER))
    }
}
