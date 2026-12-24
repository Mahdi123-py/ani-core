package com.example.translation

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.SubtitleTrack
import com.example.translation.cache.PartialTranslationStore
import com.example.translation.cache.TranslatedSubtitleCache
import com.example.translation.model.TranslationApiType
import com.example.translation.parser.SubtitleParser
import com.example.translation.providers.GoogleAIStudioProvider
import com.example.translation.providers.OpenAiCompatibleProvider
import com.example.translation.security.SecureKeyStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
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
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TranslationRetryAndStateTest {

    private lateinit var context: Context
    private val tempFiles = mutableListOf<File>()

    data class RecordedHttpCall(
        val url: String,
        val authorization: String?,
        val body: String,
        val requestedIds: List<Int>
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("anicore_settings", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("anicore_secure_keys", Context.MODE_PRIVATE).edit().clear().commit()
        TranslatedSubtitleCache(context).clearCache()
        PartialTranslationStore(context).clearAll()
    }

    @After
    fun tearDown() {
        tempFiles.forEach { runCatching { it.delete() } }
        tempFiles.clear()
        TranslatedSubtitleCache(context).clearCache()
        PartialTranslationStore(context).clearAll()
    }

    private fun createVttFile(cueCount: Int, name: String = "sub_${System.nanoTime()}.vtt"): File {
        val file = File(context.cacheDir, name)
        val content = buildString {
            appendLine("WEBVTT")
            appendLine()
            for (i in 1..cueCount) {
                val startSec = i
                val endSec = i + 1
                appendLine(i.toString())
                appendLine(
                    String.format(
                        java.util.Locale.US,
                        "%02d:%02d:%02d.000 --> %02d:%02d:%02d.000",
                        startSec / 3600,
                        (startSec % 3600) / 60,
                        startSec % 60,
                        endSec / 3600,
                        (endSec % 3600) / 60,
                        endSec % 60
                    )
                )
                appendLine("Original line $i")
                appendLine()
            }
        }
        file.writeText(content, Charsets.UTF_8)
        tempFiles.add(file)
        return file
    }

    private fun buildClient(
        handler: (okhttp3.Request, RecordedHttpCall) -> Response
    ): Pair<OkHttpClient, MutableList<RecordedHttpCall>> {
        val calls = mutableListOf<RecordedHttpCall>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val bodyStr = buf.readUtf8()
                val ids = extractRequestedIds(bodyStr)
                val call = RecordedHttpCall(
                    url = req.url.toString(),
                    authorization = req.header("Authorization"),
                    body = bodyStr,
                    requestedIds = ids
                )
                synchronized(calls) {
                    calls.add(call)
                }
                handler(req, call)
            })
            .build()
        return client to calls
    }

    private fun extractRequestedIds(bodyStr: String): List<Int> {
        return try {
            val root = JSONObject(bodyStr)
            val userText = if (root.has("messages")) {
                root.getJSONArray("messages").getJSONObject(1).getString("content")
            } else {
                root.getJSONArray("contents").getJSONObject(0)
                    .getJSONArray("parts").getJSONObject(0).getString("text")
            }
            val marker = "Subtitles to translate (translate these into the requested JSON array):"
            val arrJson = userText.substringAfter(marker).trim()
            val arr = JSONArray(arrJson)
            (0 until arr.length()).map { arr.getJSONObject(it).getInt("id") }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun openAiSuccess(request: okhttp3.Request, ids: List<Int>, prefix: String = "ترجمه"): Response {
        val arr = JSONArray()
        for (id in ids) {
            arr.put(JSONObject().apply {
                put("id", id)
                put("translation", "$prefix $id")
            })
        }
        val payload = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply {
                        put("content", arr.toString())
                    })
                })
            })
        }.toString()
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(payload.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun geminiSuccess(request: okhttp3.Request, ids: List<Int>, prefix: String = "ترجمه جمینای"): Response {
        val arr = JSONArray()
        for (id in ids) {
            arr.put(JSONObject().apply {
                put("id", id)
                put("translation", "$prefix $id")
            })
        }
        val payload = JSONObject().apply {
            put("candidates", JSONArray().apply {
                put(JSONObject().apply {
                    put("content", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().apply {
                                put("text", arr.toString())
                            })
                        })
                    })
                })
            })
        }.toString()
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(payload.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun errorResponse(request: okhttp3.Request, code: Int, message: String): Response {
        val body = JSONObject().apply {
            put("error", JSONObject().apply { put("message", message) })
        }.toString()
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun createEngine(client: OkHttpClient): TranslationEngine {
        val repo = TranslationProviderRepository(context)
        val manager = TranslationProviderManager(
            context = context,
            repository = repo,
            googleProvider = GoogleAIStudioProvider(context, client),
            openAiCompatibleProvider = OpenAiCompatibleProvider(context, client)
        )
        return TranslationEngine(
            context = context,
            providerManager = manager,
            cache = TranslatedSubtitleCache(context),
            partialStore = PartialTranslationStore(context),
            httpClient = client,
            retryDelayProvider = {}
        )
    }

    private fun setupCustomProvider(
        name: String = "Test NIM",
        key: String = "nvapi-test-secret-0001",
        model: String = "meta/llama-3.1-70b-instruct"
    ): String {
        val repo = TranslationProviderRepository(context)
        return repo.addCustomProvider(
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = name,
            apiKey = key,
            modelId = model,
            baseUrl = "https://integrate.api.nvidia.com/v1"
        ).getOrThrow().id
    }

    private fun computeHash(content: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(content.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(16)
    }

    @Test
    fun `1_failure_before_first_chunk_does_not_lock_retry`() = runBlocking {
        val providerId = setupCustomProvider()
        val vtt = createVttFile(10)
        var attempt = 0
        val failAttempts = 1 + TranslationEngine.MAX_TRANSIENT_RETRIES
        val (client, calls) = buildClient { req, call ->
            attempt++
            if (attempt <= failAttempts) {
                throw IOException("Simulated network timeout")
            }
            openAiSuccess(req, call.requestedIds)
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        val first = engine.translateSubtitleTrack(
            animeId = "a1",
            episodeNumber = "1",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(first.isFailure)
        val ex = first.exceptionOrNull() as TranslationPipelineException
        assertEquals("Network connection", ex.info.stage)
        assertEquals("0 / 10", ex.info.completedCues)
        assertNull(engine.cache.getCachedTrack("a1", "1", "fa"))

        val retry = engine.translateSubtitleTrack(
            animeId = "a1",
            episodeNumber = "1",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue("Expected retry to succeed without already-translated lock: $retry", retry.isSuccess)
        assertEquals(failAttempts + 1, calls.size)
        val parsed = SubtitleParser.parse(File(Uri.parse(retry.getOrThrow().url).path!!).readText())
        assertEquals(10, parsed.size)
    }

    @Test
    fun `2_partial_chunk_failure_resumes_only_remaining_chunks_on_retry`() = runBlocking {
        val providerId = setupCustomProvider()
        val vtt = createVttFile(45) // Chunk 1 = 1..30, Chunk 2 = 31..45
        var callCount = 0
        val (client, calls) = buildClient { req, call ->
            callCount++
            if (callCount == 2) {
                errorResponse(req, 429, "Rate limit exceeded")
            } else {
                openAiSuccess(req, call.requestedIds)
            }
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        val firstAttempt = engine.translateSubtitleTrack(
            animeId = "a2",
            episodeNumber = "2",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(firstAttempt.isFailure)
        val err = (firstAttempt.exceptionOrNull() as TranslationPipelineException).info
        assertEquals("429", err.httpStatus)
        assertEquals("Rate limiting", err.stage)
        assertEquals("30 / 45", err.completedCues)
        assertEquals("15", err.remainingCues)
        assertNull("Partial failure must NOT create final cache entry", engine.cache.getCachedTrack("a2", "2", "fa"))

        val retryAttempt = engine.translateSubtitleTrack(
            animeId = "a2",
            episodeNumber = "2",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue("Retry must resume and succeed: $retryAttempt", retryAttempt.isSuccess)
        // Call 1: 1..30, Call 2: 31..45 (429), Call 3 (retry): ONLY 31..45!
        assertEquals(3, calls.size)
        assertEquals((31..45).toList(), calls[2].requestedIds)

        val cachedTrack = engine.cache.getCachedTrack("a2", "2", "fa")
        assertNotNull(cachedTrack)
        val outCues = SubtitleParser.parse(File(Uri.parse(cachedTrack!!.url).path!!).readText())
        assertEquals(45, outCues.size)
        assertTrue(outCues[0].text.contains("ترجمه 1"))
        assertTrue(outCues[44].text.contains("ترجمه 45"))

        val hash = computeHash(vtt.readText(Charsets.UTF_8))
        assertTrue(
            "Partial store must be cleared only after verified completion",
            engine.partialStore.loadPartialTranslations("a2", "2", hash, "en", "fa").isEmpty()
        )
    }

    @Test
    fun `3_retry_with_different_provider_resumes_saved_chunks_and_uses_new_provider`() = runBlocking {
        val nimId = setupCustomProvider("NIM One", "nvapi-first-1111")
        SecureKeyStorage.saveGoogleApiKey(context, "AIzaSySecondGoogleKey1234567890123456789")
        val vtt = createVttFile(40) // Chunk 1 = 1..30, Chunk 2 = 31..40

        var callCount = 0
        val failAttempts = 1 + TranslationEngine.MAX_TRANSIENT_RETRIES
        val (client, calls) = buildClient { req, call ->
            callCount++
            if (callCount == 1) {
                openAiSuccess(req, call.requestedIds, "انویدیا")
            } else if (callCount <= 1 + failAttempts) {
                errorResponse(req, 500, "Upstream crash")
            } else {
                geminiSuccess(req, call.requestedIds, "جمینای")
            }
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        val failed = engine.translateSubtitleTrack(
            animeId = "a3",
            episodeNumber = "3",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = nimId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(failed.isFailure)
        assertTrue("Must never fall back to Google automatically", calls.none { it.url.contains("generativelanguage.googleapis.com") })

        val resumedWithGoogle = engine.translateSubtitleTrack(
            animeId = "a3",
            episodeNumber = "3",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = "google_ai_studio",
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(resumedWithGoogle.isSuccess)
        assertEquals(1 + failAttempts + 1, calls.size)
        assertTrue(calls.last().url.contains("generativelanguage.googleapis.com"))
        assertEquals((31..40).toList(), calls.last().requestedIds)
    }

    @Test
    fun `4_cancelled_translation_preserves_completed_chunks_releases_lock_and_allows_retry`() = runBlocking {
        val providerId = setupCustomProvider()
        val vtt = createVttFile(45)
        val chunk2Started = CountDownLatch(1)
        val releaseChunk2 = CountDownLatch(1)
        var callNum = 0

        val (client, calls) = buildClient { req, call ->
            val currentCall = synchronized(this) { ++callNum }
            when (currentCall) {
                1 -> openAiSuccess(req, call.requestedIds)
                2 -> {
                    chunk2Started.countDown()
                    releaseChunk2.await(3, TimeUnit.SECONDS)
                    openAiSuccess(req, call.requestedIds)
                }
                else -> openAiSuccess(req, call.requestedIds)
            }
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        var caughtCancellation = false
        val job = launch(Dispatchers.Default) {
            try {
                engine.translateSubtitleTrack(
                    animeId = "a4",
                    episodeNumber = "4",
                    sourceTrack = track,
                    targetLanguageCode = "fa",
                    targetLanguageDisplayName = "Persian",
                    providerId = providerId,
                    onProgress = { _, _, _, _ -> }
                )
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }

        assertTrue(chunk2Started.await(5, TimeUnit.SECONDS))
        job.cancel()
        releaseChunk2.countDown()
        job.join()

        assertTrue("Expected coroutine cancellation to propagate cleanly", caughtCancellation)
        assertNull("Cancelled job must NOT finalize cache", engine.cache.getCachedTrack("a4", "4", "fa"))

        // Retry immediately after cancellation: must resume from chunk 2 and NOT hit duplicate lock!
        val retry = engine.translateSubtitleTrack(
            animeId = "a4",
            episodeNumber = "4",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue("Retry after cancellation must succeed cleanly: $retry", retry.isSuccess)
        assertEquals((31..45).toList(), calls.last().requestedIds)
    }

    @Test
    fun `5_corrupted_empty_vtt_cache_file_is_pruned_and_retry_succeeds`() = runBlocking {
        val providerId = setupCustomProvider()
        val vtt = createVttFile(8)
        val (client, calls) = buildClient { req, call ->
            openAiSuccess(req, call.requestedIds)
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        // Simulate a corrupted / header-only cached file (like old reconstructVtt fallback "WEBVTT\n\n")
        val cacheDir = File(context.filesDir, "subtitles_cache").apply { mkdirs() }
        val corruptFile = File(cacheDir, "corrupt_header_only.vtt")
        corruptFile.writeText("WEBVTT\n\n", Charsets.UTF_8)
        val prefs = context.getSharedPreferences("anicore_translated_subs", Context.MODE_PRIVATE)
        val badMeta = JSONArray().apply {
            put(JSONObject().apply {
                put("language", "fa")
                put("label", "✨ Persian (AI)")
                put("filePath", corruptFile.absolutePath)
                put("isDefault", true)
            })
        }.toString()
        prefs.edit().putString("meta_a5_5", badMeta).commit()

        assertNull("Corrupted 0-cue VTT must NOT be returned as completed cache", engine.cache.getCachedTrack("a5", "5", "fa"))
        assertFalse("Corrupted cache file must be pruned", corruptFile.exists())

        val result = engine.translateSubtitleTrack(
            animeId = "a5",
            episodeNumber = "5",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(result.isSuccess)
        assertEquals(1, calls.size)
        val validCues = SubtitleParser.parse(File(Uri.parse(result.getOrThrow().url).path!!).readText())
        assertEquals(8, validCues.size)
    }

    @Test
    fun `6_corrupted_or_mismatched_partial_state_recovers_safely`() = runBlocking {
        val providerId = setupCustomProvider()
        val vtt = createVttFile(12)
        val (client, calls) = buildClient { req, call ->
            openAiSuccess(req, call.requestedIds)
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        val rawHash = computeHash(vtt.readText(Charsets.UTF_8))
        val sessionFile = engine.partialStore.getSessionFile("a6", "6", rawHash, "en", "fa")
        sessionFile.writeText("{ invalid corrupted partial json !!!", Charsets.UTF_8)

        val resultAfterCorruptJson = engine.translateSubtitleTrack(
            animeId = "a6",
            episodeNumber = "6",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(resultAfterCorruptJson.isSuccess)
        assertEquals((1..12).toList(), calls[0].requestedIds)

        // Now test cue-count mismatch recovery
        engine.cache.clearCache()
        engine.partialStore.savePartialTranslations(
            animeId = "a6",
            episodeNumber = "6",
            subtitleHash = rawHash,
            sourceLang = "en",
            targetLanguage = "fa",
            translations = (1..99).associateWith { "stale $it" },
            totalCues = 99
        )
        val resultAfterMismatch = engine.translateSubtitleTrack(
            animeId = "a6",
            episodeNumber = "6",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(resultAfterMismatch.isSuccess)
        assertEquals((1..12).toList(), calls[1].requestedIds)
    }

    @Test
    fun `7_incomplete_chunk_response_fails_safely_without_caching_broken_subtitle`() = runBlocking {
        val providerId = setupCustomProvider()
        val vtt = createVttFile(5)
        var attempt = 0
        val (client, _) = buildClient { req, call ->
            attempt++
            if (attempt == 1) {
                // Omit cue 5 -> validator/engine rejects incomplete chunk
                openAiSuccess(req, listOf(1, 2, 3, 4))
            } else {
                openAiSuccess(req, call.requestedIds)
            }
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        val failed = engine.translateSubtitleTrack(
            animeId = "a7",
            episodeNumber = "7",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(failed.isFailure)
        assertNull(engine.cache.getCachedTrack("a7", "7", "fa"))

        val retry = engine.translateSubtitleTrack(
            animeId = "a7",
            episodeNumber = "7",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(retry.isSuccess)
        assertNotNull(engine.cache.getCachedTrack("a7", "7", "fa"))
    }

    @Test
    fun `8_valid_completed_cache_returns_cached_and_rejects_self_ai_retranslation`() = runBlocking {
        val providerId = setupCustomProvider()
        val vtt = createVttFile(6)
        val (client, calls) = buildClient { req, call ->
            openAiSuccess(req, call.requestedIds)
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        val completed = engine.translateSubtitleTrack(
            animeId = "a8",
            episodeNumber = "8",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(completed.isSuccess)
        assertEquals(1, calls.size)

        // Second call hits valid local cache directly (0 extra API calls)
        val fromCache = engine.translateSubtitleTrack(
            animeId = "a8",
            episodeNumber = "8",
            sourceTrack = track,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(fromCache.isSuccess)
        assertEquals(1, calls.size)

        // Passing cached AI track directly when no valid cache entry matches fails cleanly at Track selection
        val cachedAiFileTrack = completed.getOrThrow()
        val sameLangReattemptOnAnotherEp = engine.translateSubtitleTrack(
            animeId = "a8",
            episodeNumber = "8b",
            sourceTrack = cachedAiFileTrack,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(sameLangReattemptOnAnotherEp.isFailure)
        val ex = sameLangReattemptOnAnotherEp.exceptionOrNull() as TranslationPipelineException
        assertEquals("Track selection", ex.info.stage)
    }

    @Test
    fun `9_concurrent_duplicate_for_same_subtitle_rejected_while_different_subtitles_run_independently`() = runBlocking {
        val providerId = setupCustomProvider()
        val vtt1 = createVttFile(5, "ep1.vtt")
        val vtt2 = createVttFile(5, "ep2.vtt")
        val ep1InFlight = CountDownLatch(1)
        val releaseEp1 = CountDownLatch(1)

        val (client, calls) = buildClient { req, call ->
            if (call.requestedIds == listOf(1, 2, 3, 4, 5) && ep1InFlight.count > 0) {
                ep1InFlight.countDown()
                releaseEp1.await(3, TimeUnit.SECONDS)
            }
            openAiSuccess(req, call.requestedIds)
        }
        val engine = createEngine(client)
        val track1 = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt1).toString())
        val track2 = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt2).toString())

        val job1 = async(Dispatchers.Default) {
            engine.translateSubtitleTrack(
                animeId = "a9",
                episodeNumber = "1",
                sourceTrack = track1,
                targetLanguageCode = "fa",
                targetLanguageDisplayName = "Persian",
                providerId = providerId,
                onProgress = { _, _, _, _ -> }
            )
        }
        assertTrue(ep1InFlight.await(5, TimeUnit.SECONDS))

        // Overlapping duplicate for exact same anime/episode/track/language must be rejected
        val duplicate = engine.translateSubtitleTrack(
            animeId = "a9",
            episodeNumber = "1",
            sourceTrack = track1,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue(duplicate.isFailure)
        val dupEx = duplicate.exceptionOrNull() as TranslationPipelineException
        assertEquals("Duplicate translation", dupEx.info.stage)

        // Different episode runs concurrently and succeeds independently
        val diffEpisode = engine.translateSubtitleTrack(
            animeId = "a9",
            episodeNumber = "2",
            sourceTrack = track2,
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue("Different episode should not be blocked by ep 1 lock", diffEpisode.isSuccess)

        // Same episode with a different target language runs concurrently and succeeds
        val diffLang = engine.translateSubtitleTrack(
            animeId = "a9",
            episodeNumber = "1",
            sourceTrack = track1,
            targetLanguageCode = "ar",
            targetLanguageDisplayName = "Arabic",
            providerId = providerId,
            onProgress = { _, _, _, _ -> }
        )
        assertTrue("Different target language should not be blocked", diffLang.isSuccess)

        releaseEp1.countDown()
        assertTrue(job1.await().isSuccess)
        assertEquals(3, calls.size)
    }

    @Test
    fun `10_error_categories_preserve_stages_and_redact_secrets`() = runBlocking {
        val secretKey = "nvapi-very-secret-token-xyz123"
        val providerId = setupCustomProvider(key = secretKey)
        val vtt = createVttFile(4)

        var scenario = 0
        val (client, _) = buildClient { req, _ ->
            when (++scenario) {
                1 -> errorResponse(req, 401, "Invalid key $secretKey")
                2 -> errorResponse(req, 429, "Quota hit for $secretKey")
                3 -> Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"choices":[{"message":{"content":"not-json-garbage"}}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
                else -> throw IOException("Reset by peer $secretKey")
            }
        }
        val engine = createEngine(client)
        val track = SubtitleTrack(language = "en", label = "English", url = Uri.fromFile(vtt).toString())

        val authErr = (engine.translateSubtitleTrack("a10", "1", track, "fa", "Persian", providerId) { _, _, _, _ -> }
            .exceptionOrNull() as TranslationPipelineException).info
        assertEquals("Authentication", authErr.stage)
        assertEquals("401", authErr.httpStatus)
        assertFalse(authErr.errorMessage.contains(secretKey))

        val rateErr = (engine.translateSubtitleTrack("a10", "2", track, "fa", "Persian", providerId) { _, _, _, _ -> }
            .exceptionOrNull() as TranslationPipelineException).info
        assertEquals("Rate limiting", rateErr.stage)
        assertEquals("429", rateErr.httpStatus)
        assertFalse(rateErr.errorMessage.contains(secretKey))

        val parseErr = (engine.translateSubtitleTrack("a10", "3", track, "fa", "Persian", providerId) { _, _, _, _ -> }
            .exceptionOrNull() as TranslationPipelineException).info
        assertEquals("JSON parsing", parseErr.stage)

        val netErr = (engine.translateSubtitleTrack("a10", "4", track, "fa", "Persian", providerId) { _, _, _, _ -> }
            .exceptionOrNull() as TranslationPipelineException).info
        assertEquals("Network connection", netErr.stage)
        assertFalse(netErr.errorMessage.contains(secretKey))
    }
}
