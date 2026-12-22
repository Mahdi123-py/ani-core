package com.example.translation

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.SubtitleTrack
import com.example.translation.cache.PartialTranslationStore
import com.example.translation.cache.TranslatedSubtitleCache
import com.example.translation.model.TargetLanguage
import com.example.translation.model.TranslationApiType
import com.example.translation.model.TranslationEntry
import com.example.translation.model.TranslationProviderConfig
import com.example.translation.model.TranslationRequest
import com.example.translation.model.TranslationResult
import com.example.translation.model.sanitizeDiagnosticText
import com.example.translation.providers.GoogleAIStudioProvider
import com.example.translation.providers.OpenAiCompatibleProvider
import com.example.translation.security.SecureKeyStorage
import com.example.ui.components.SubtitleLanguageSelectDialog
import com.example.ui.screens.settings.AiTranslationSettingsPage
import com.example.ui.theme.AnimekoTheme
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MultiProviderTranslationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    data class CapturedRequest(
        val url: String,
        val method: String,
        val authorization: String?,
        val body: String
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("anicore_settings", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("anicore_secure_keys", Context.MODE_PRIVATE).edit().clear().commit()
        TranslatedSubtitleCache(context).clearCache()
    }

    private fun buildTestClient(
        handler: (CapturedRequest) -> Response
    ): Pair<OkHttpClient, MutableList<CapturedRequest>> {
        val captured = mutableListOf<CapturedRequest>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val bodyBuffer = Buffer()
                req.body?.writeTo(bodyBuffer)
                val info = CapturedRequest(
                    url = req.url.toString(),
                    method = req.method,
                    authorization = req.header("Authorization"),
                    body = bodyBuffer.readUtf8()
                )
                captured.add(info)
                handler(info)
            })
            .build()
        return client to captured
    }

    private fun openAiChatSuccessResponse(request: okhttp3.Request, translatedText: String): Response {
        val payload = JSONObject().apply {
            put("id", "chatcmpl-test")
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("index", 0)
                    put("message", JSONObject().apply {
                        put("role", "assistant")
                        put("content", """[{"id":1,"translation":"$translatedText"}]""")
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

    private fun geminiSuccessResponse(request: okhttp3.Request, translatedText: String): Response {
        val payload = JSONObject().apply {
            put("candidates", JSONArray().apply {
                put(JSONObject().apply {
                    put("content", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().apply {
                                put("text", """[{"id":1,"translation":"$translatedText"}]""")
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

    private fun dummyRequest(text: String = "Hello world"): TranslationRequest = TranslationRequest(
        entries = listOf(TranslationEntry(id = 1, text = text)),
        sourceLanguage = "en",
        targetLanguage = "fa",
        targetLanguageName = "Persian"
    )

    @Test
    fun `1_google_selected_executes_against_google_endpoint_and_key`() = runBlocking {
        SecureKeyStorage.saveGoogleApiKey(context, "AIzaSyTestGoogleKey123456789012345678901")
        val repo = TranslationProviderRepository(context)

        val (client, captured) = buildTestClient { info ->
            val req = okhttp3.Request.Builder().url(info.url).build()
            geminiSuccessResponse(req, "سلام گوگل")
        }
        val manager = TranslationProviderManager(context, client)
        manager.googleProvider.setSelectedModel("gemini-2.5-flash")
        repo.refresh()

        val result = manager.translate(dummyRequest(), TranslationProviderConfig.GOOGLE_AI_STUDIO_ID)
        assertTrue(result is TranslationResult.Success)
        assertEquals(1, captured.size)
        assertTrue(captured[0].url.contains("generativelanguage.googleapis.com"))
        assertTrue(captured[0].url.contains("gemini-2.5-flash:generateContent"))
        assertTrue(captured[0].url.contains("AIzaSyTestGoogleKey"))
        assertEquals("سلام گوگل", (result as TranslationResult.Success).translations[0].translation)
    }

    @Test
    fun `2_both_google_and_nvidia_nim_configured_selecting_nvidia_calls_only_nvidia`() = runBlocking {
        SecureKeyStorage.saveGoogleApiKey(context, "AIzaSyTestGoogleKey123456789012345678901")
        val repo = TranslationProviderRepository(context)
        val nim = repo.addCustomProvider(
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = "My NVIDIA NIM",
            apiKey = "nvapi-secret-nvidia-12345",
            modelId = "meta/llama-3.1-70b-instruct",
            baseUrl = TranslationApiType.NVIDIA_NIM.defaultBaseUrl
        ).getOrThrow()

        val (client, captured) = buildTestClient { info ->
            val req = okhttp3.Request.Builder().url(info.url).build()
            openAiChatSuccessResponse(req, "سلام انویدیا")
        }
        val manager = TranslationProviderManager(context, client)

        val result = manager.translate(dummyRequest(), nim.id)
        assertTrue("Expected success, got $result", result is TranslationResult.Success)
        assertEquals(1, captured.size)
        assertEquals("https://integrate.api.nvidia.com/v1/chat/completions", captured[0].url)
        assertEquals("Bearer nvapi-secret-nvidia-12345", captured[0].authorization)
        val bodyJson = JSONObject(captured[0].body)
        assertEquals("meta/llama-3.1-70b-instruct", bodyJson.getString("model"))
        assertFalse(bodyJson.getBoolean("stream"))
        assertFalse(captured.any { it.url.contains("googleapis.com") })
        assertFalse(captured.any { it.url.contains("opencode") })
    }

    @Test
    fun `3_both_google_and_nvidia_configured_selecting_google_calls_only_google`() = runBlocking {
        SecureKeyStorage.saveGoogleApiKey(context, "AIzaSyTestGoogleKey123456789012345678901")
        val repo = TranslationProviderRepository(context)
        repo.addCustomProvider(
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = "NVIDIA NIM",
            apiKey = "nvapi-secret-nvidia-12345",
            modelId = "meta/llama-3.1-70b-instruct",
            baseUrl = TranslationApiType.NVIDIA_NIM.defaultBaseUrl
        ).getOrThrow()

        val (client, captured) = buildTestClient { info ->
            val req = okhttp3.Request.Builder().url(info.url).build()
            geminiSuccessResponse(req, "ترجمه جمینای")
        }
        val manager = TranslationProviderManager(context, client)

        val result = manager.translate(dummyRequest(), TranslationProviderConfig.GOOGLE_AI_STUDIO_ID)
        assertTrue(result is TranslationResult.Success)
        assertEquals(1, captured.size)
        assertTrue(captured[0].url.contains("generativelanguage.googleapis.com"))
        assertFalse(captured.any { it.url.contains("nvidia.com") })
    }

    @Test
    fun `4_multiple_custom_providers_use_their_distinct_keys_models_and_endpoints`() = runBlocking {
        val repo = TranslationProviderRepository(context)
        val nim = repo.addCustomProvider(
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = "NVIDIA NIM",
            apiKey = "nvapi-key-one",
            modelId = "nvidia/nemotron-4-340b-instruct",
            baseUrl = "https://integrate.api.nvidia.com/v1"
        ).getOrThrow()

        val openaiA = repo.addCustomProvider(
            apiType = TranslationApiType.OPENAI_COMPATIBLE,
            displayName = "DeepSeek Endpoint",
            apiKey = "sk-deepseek-key-two",
            modelId = "deepseek-chat",
            baseUrl = "https://api.deepseek.com/v1"
        ).getOrThrow()

        val openaiB = repo.addCustomProvider(
            apiType = TranslationApiType.OPENAI_COMPATIBLE,
            displayName = "Local Ollama",
            apiKey = "sk-local-key-three",
            modelId = "qwen2.5:14b",
            baseUrl = "http://localhost:11434/v1/chat/completions"
        ).getOrThrow()

        val (client, captured) = buildTestClient { info ->
            val req = okhttp3.Request.Builder().url(info.url).build()
            openAiChatSuccessResponse(req, "ترجمه موفق")
        }
        val manager = TranslationProviderManager(context, client)

        manager.translate(dummyRequest(), nim.id)
        manager.translate(dummyRequest(), openaiA.id)
        manager.translate(dummyRequest(), openaiB.id)

        assertEquals(3, captured.size)
        assertEquals("https://integrate.api.nvidia.com/v1/chat/completions", captured[0].url)
        assertEquals("Bearer nvapi-key-one", captured[0].authorization)
        assertEquals("nvidia/nemotron-4-340b-instruct", JSONObject(captured[0].body).getString("model"))

        assertEquals("https://api.deepseek.com/v1/chat/completions", captured[1].url)
        assertEquals("Bearer sk-deepseek-key-two", captured[1].authorization)
        assertEquals("deepseek-chat", JSONObject(captured[1].body).getString("model"))

        assertEquals("http://localhost:11434/v1/chat/completions", captured[2].url)
        assertEquals("Bearer sk-local-key-three", captured[2].authorization)
        assertEquals("qwen2.5:14b", JSONObject(captured[2].body).getString("model"))
    }

    @Test
    fun `5_google_removed_and_custom_selected_uses_custom_with_zero_opencode_routing`() = runBlocking {
        // Initially configure Google, then remove it
        SecureKeyStorage.saveGoogleApiKey(context, "AIzaSyTempKey")
        SecureKeyStorage.saveGoogleApiKey(context, "")

        val repo = TranslationProviderRepository(context)
        val custom = repo.addCustomProvider(
            apiType = TranslationApiType.OPENAI_COMPATIBLE,
            displayName = "My OpenAI Server",
            apiKey = "sk-custom-only-999",
            modelId = "gpt-4o-mini",
            baseUrl = "https://custom.llm.example.com/v1"
        ).getOrThrow()

        val validIds = repo.getValidProviders().map { it.id }
        assertFalse(validIds.contains(TranslationProviderConfig.GOOGLE_AI_STUDIO_ID))
        assertEquals(listOf(custom.id), validIds)

        val (client, captured) = buildTestClient { info ->
            val req = okhttp3.Request.Builder().url(info.url).build()
            openAiChatSuccessResponse(req, "بدون گوگل و اوپن‌کد")
        }
        val manager = TranslationProviderManager(context, client)

        val res = manager.translate(dummyRequest(), custom.id)
        assertTrue(res is TranslationResult.Success)
        assertEquals(1, captured.size)
        assertEquals("https://custom.llm.example.com/v1/chat/completions", captured[0].url)
        assertFalse(captured.any { it.url.contains("opencode", ignoreCase = true) })
    }

    @Test
    fun `6_selected_provider_auth_failure_returns_error_without_fallback_or_key_leak`() = runBlocking {
        // Configure valid Google key to prove NO fallback occurs even when Google is available
        SecureKeyStorage.saveGoogleApiKey(context, "AIzaSyValidGoogleFallbackKey1234567890123")
        val repo = TranslationProviderRepository(context)
        val failingNim = repo.addCustomProvider(
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = "Bad Key NIM",
            apiKey = "nvapi-invalid-secret-token-xyz",
            modelId = "meta/llama-3.1-70b-instruct",
            baseUrl = TranslationApiType.NVIDIA_NIM.defaultBaseUrl
        ).getOrThrow()

        val (client, captured) = buildTestClient { info ->
            val req = okhttp3.Request.Builder().url(info.url).build()
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(401)
                .message("Unauthorized")
                .body("""{"error":{"message":"Invalid token nvapi-invalid-secret-token-xyz"}}""".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val manager = TranslationProviderManager(context, client)

        val result = manager.translate(dummyRequest(), failingNim.id)
        assertTrue(result is TranslationResult.Error)
        val err = result as TranslationResult.Error
        assertTrue(err.isAuthError)
        assertFalse(err.isRetryable)
        assertEquals(401, err.httpStatusCode)
        assertEquals("Bad Key NIM", err.providerName)
        assertFalse("Must NOT expose secret API key", err.message.contains("nvapi-invalid-secret-token-xyz"))
        assertEquals(1, captured.size)
        assertFalse("Must NOT fall back to Google AI Studio", captured.any { it.url.contains("googleapis") })
    }

    @Test
    fun `7_mid_job_edit_or_removal_does_not_affect_active_translation_job_snapshot`() = runBlocking {
        val repo = TranslationProviderRepository(context)
        val nim = repo.addCustomProvider(
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = "Original NIM",
            apiKey = "nvapi-original-job-key-1111",
            modelId = "meta/llama-3.1-8b-instruct",
            baseUrl = "https://integrate.api.nvidia.com/v1"
        ).getOrThrow()

        // Create local VTT file with 45 cues (chunkSize=30 => 2 chunks)
        val vttFile = File(context.cacheDir, "snapshot_test.vtt")
        val vttContent = buildString {
            appendLine("WEBVTT")
            appendLine()
            for (i in 1..45) {
                appendLine(i.toString())
                appendLine(String.format("00:00:%02d.000 --> 00:00:%02d.500", i % 60, i % 60))
                appendLine("Line number $i")
                appendLine()
            }
        }
        vttFile.writeText(vttContent)

        var chunkCallCount = 0
        val (client, captured) = buildTestClient { info ->
            chunkCallCount++
            // Simulate user editing AND then deleting the provider right after chunk 1 fires!
            if (chunkCallCount == 1) {
                repo.updateCustomProvider(
                    providerId = nim.id,
                    apiType = TranslationApiType.OPENAI_COMPATIBLE,
                    displayName = "Mutated Provider",
                    apiKey = "sk-mutated-key-9999",
                    modelId = "mutated-model",
                    baseUrl = "https://mutated.example.com/v1"
                )
                repo.removeCustomProvider(nim.id)
            }
            val bodyJson = JSONObject(info.body)
            val userMsg = bodyJson.getJSONArray("messages").getJSONObject(1).getString("content")
            val arrayJson = userMsg.substringAfter("Subtitles to translate (translate these into the requested JSON array):").trim()
            val targets = JSONArray(arrayJson)
            val arr = JSONArray()
            for (idx in 0 until targets.length()) {
                val id = targets.getJSONObject(idx).getInt("id")
                arr.put(JSONObject().apply {
                    put("id", id)
                    put("translation", "ترجمه خط $id")
                })
            }
            val respJson = JSONObject().apply {
                put("choices", JSONArray().apply {
                    put(JSONObject().apply {
                        put("message", JSONObject().apply {
                            put("content", arr.toString())
                        })
                    })
                })
            }.toString()

            val req = okhttp3.Request.Builder().url(info.url).build()
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(respJson.toResponseBody("application/json".toMediaType()))
                .build()
        }

        val manager = TranslationProviderManager(
            context = context,
            repository = repo,
            googleProvider = GoogleAIStudioProvider(context, client),
            openAiCompatibleProvider = OpenAiCompatibleProvider(context, client)
        )
        val engine = TranslationEngine(
            context = context,
            providerManager = manager,
            cache = TranslatedSubtitleCache(context),
            partialStore = PartialTranslationStore(context),
            httpClient = client
        )

        val result = engine.translateSubtitleTrack(
            animeId = "anime_snapshot",
            episodeNumber = "1",
            sourceTrack = SubtitleTrack(url = "file://${vttFile.absolutePath}", language = "en", label = "English"),
            targetLanguageCode = "fa",
            targetLanguageDisplayName = "Persian",
            providerId = nim.id,
            onProgress = { _, _, _, _ -> }
        )

        assertTrue("Expected snapshot-isolated job to succeed even after mid-job removal: $result", result.isSuccess)
        assertEquals(2, captured.size)
        // Both chunk 1 and chunk 2 MUST use the original immutable snapshot!
        captured.forEach { req ->
            assertEquals("https://integrate.api.nvidia.com/v1/chat/completions", req.url)
            assertEquals("Bearer nvapi-original-job-key-1111", req.authorization)
            assertEquals("meta/llama-3.1-8b-instruct", JSONObject(req.body).getString("model"))
        }
        vttFile.delete()
        Unit
    }

    @Test
    fun `8_and_9_persistence_across_restart_and_isolated_removal`() {
        val repo1 = TranslationProviderRepository(context)
        val p1 = repo1.addCustomProvider(
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = "NIM Primary",
            apiKey = "nvapi-keep-me",
            modelId = "meta/llama-3.1-70b-instruct",
            baseUrl = "https://integrate.api.nvidia.com/v1"
        ).getOrThrow()
        val p2 = repo1.addCustomProvider(
            apiType = TranslationApiType.OPENAI_COMPATIBLE,
            displayName = "OpenAI Secondary",
            apiKey = "sk-delete-me",
            modelId = "gpt-4o-mini",
            baseUrl = "https://api.openai.com/v1"
        ).getOrThrow()

        // Simulate restart with fresh repository instance
        val repoRestarted = TranslationProviderRepository(context)
        val customAfterRestart = repoRestarted.getCustomProviders()
        assertEquals(2, customAfterRestart.size)
        assertEquals("NIM Primary", repoRestarted.getProviderConfig(p1.id)?.displayName)
        assertEquals("nvapi-keep-me", repoRestarted.getExecutionSnapshot(p1.id)?.apiKey)
        assertEquals("sk-delete-me", repoRestarted.getExecutionSnapshot(p2.id)?.apiKey)

        // Remove only p2
        repoRestarted.removeCustomProvider(p2.id)
        val repoAfterDelete = TranslationProviderRepository(context)
        assertNull(repoAfterDelete.getProviderConfig(p2.id))
        assertEquals("", SecureKeyStorage.getProviderApiKey(context, p2.id))

        val surviving = repoAfterDelete.getExecutionSnapshot(p1.id)
        assertNotNull(surviving)
        assertEquals("NIM Primary", surviving?.config?.displayName)
        assertEquals("nvapi-keep-me", surviving?.apiKey)
    }

    @Test
    fun `10_legacy_migration_preserves_google_and_custom_and_flags_incomplete_config`() {
        // Seed legacy state before repository initialization
        SecureKeyStorage.saveGoogleApiKey(context, "AIzaSyExistingGoogleKey123456789012345678")
        val prefs = context.getSharedPreferences("anicore_settings", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("google_ai_model", "gemini-2.5-pro")
            .putBoolean("custom_provider_enabled", true)
            .putString("custom_provider_name", "Legacy NIM")
            .putString("custom_provider_url", "https://integrate.api.nvidia.com/v1")
            .putString("custom_provider_model", "meta/llama-3.1-70b-instruct")
            .remove("translation_providers_migrated_v1")
            .commit()
        // Intentionally leave legacy custom API key empty to test incomplete migration flagging
        SecureKeyStorage.saveCustomApiKey(context, "")

        val repo = TranslationProviderRepository(context)
        val google = repo.getGoogleProviderConfig()
        assertTrue(google.isCompleteAndValid)
        assertEquals("gemini-2.5-pro", google.modelId)

        val migrated = repo.getCustomProviders().firstOrNull()
        assertNotNull(migrated)
        assertEquals(TranslationApiType.NVIDIA_NIM, migrated?.apiType)
        assertEquals("Legacy NIM", migrated?.displayName)
        assertNotNull("Incomplete migrated config must be explicitly flagged", migrated?.needsAttentionReason)

        // Incomplete migrated provider must NOT appear in valid selectable providers, only Google
        val valid = repo.getValidProviders()
        assertEquals(listOf(TranslationProviderConfig.GOOGLE_AI_STUDIO_ID), valid.map { it.id })

        // Updating the migrated provider repairs it while preserving its ID
        val repaired = repo.updateCustomProvider(
            providerId = migrated!!.id,
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = "Legacy NIM",
            apiKey = "nvapi-completed-key",
            modelId = "meta/llama-3.1-70b-instruct",
            baseUrl = "https://integrate.api.nvidia.com/v1"
        ).getOrThrow()
        assertEquals(migrated.id, repaired.id)
        assertNull(repaired.needsAttentionReason)
        assertTrue(repaired.isCompleteAndValid)
        assertEquals(2, repo.getValidProviders().size)
    }

    @Test
    fun `sanitizeDiagnosticText_redacts_nvidia_and_openai_and_google_keys`() {
        val raw = "Failed for Bearer nvapi-abc1234567890 and sk-proj1234567890 and key=AIzaSyTestGoogleKey123456789012345678901"
        val clean = sanitizeDiagnosticText(raw)
        assertFalse(clean.contains("nvapi-abc1234567890"))
        assertFalse(clean.contains("sk-proj1234567890"))
        assertFalse(clean.contains("AIzaSyTestGoogleKey"))
    }

    @Test
    fun `ui_provider_selector_shows_only_valid_providers_and_passes_explicit_choice`() {
        val validGoogle = TranslationProviderConfig(
            id = TranslationProviderConfig.GOOGLE_AI_STUDIO_ID,
            apiType = TranslationApiType.GOOGLE_AI_STUDIO,
            displayName = "Google AI Studio",
            modelId = "gemini-2.5-flash",
            hasApiKey = true
        )
        val validNim = TranslationProviderConfig(
            id = "nim_1",
            apiType = TranslationApiType.NVIDIA_NIM,
            displayName = "NVIDIA NIM",
            modelId = "meta/llama-3.1-70b-instruct",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            hasApiKey = true
        )

        var chosenLang: TargetLanguage? = null
        var chosenProvider: TranslationProviderConfig? = null

        composeRule.setContent {
            AnimekoTheme {
                SubtitleLanguageSelectDialog(
                    validProviders = listOf(validGoogle, validNim),
                    initialSelectedProviderId = validGoogle.id,
                    onDismiss = {},
                    onTranslationStart = { lang, prov ->
                        chosenLang = lang
                        chosenProvider = prov
                    }
                )
            }
        }

        composeRule.onNodeWithTag("provider_option_${validGoogle.id}").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("provider_option_${validNim.id}").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("provider_option_${validNim.id}").performClick()
        composeRule.onNodeWithTag("btn_confirm_translate").assertIsEnabled().performClick()

        assertNotNull(chosenLang)
        assertEquals(validNim.id, chosenProvider?.id)
        assertEquals("meta/llama-3.1-70b-instruct", chosenProvider?.modelId)
    }

    @Test
    fun `ui_provider_selector_disables_start_when_no_valid_providers_exist`() {
        composeRule.setContent {
            AnimekoTheme {
                SubtitleLanguageSelectDialog(
                    validProviders = emptyList(),
                    onDismiss = {},
                    onTranslationStart = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithTag("no_valid_provider_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_confirm_translate").assertIsNotEnabled()
    }

    @Test
    fun `ui_ai_settings_page_validates_and_adds_nvidia_and_generic_openai_without_hardcoding_nvidia_url`() {
        composeRule.setContent {
            AnimekoTheme {
                AiTranslationSettingsPage(onBack = {})
            }
        }

        composeRule.onNodeWithTag("card_google_ai").assertIsDisplayed()
        composeRule.onNodeWithTag("add_provider_button").performScrollTo().performClick()

        // By default NVIDIA NIM is selected with NVIDIA base URL
        composeRule.onNodeWithText("https://integrate.api.nvidia.com/v1").performScrollTo().assertIsDisplayed()

        // Trying to save empty fields shows validation error
        composeRule.onNodeWithTag("provider_form_save_button").performClick()
        composeRule.onNodeWithTag("provider_form_error").performScrollTo().assertIsDisplayed()

        // Switch to OpenAI-Compatible: NVIDIA base URL must be cleared (not hardcoded!)
        composeRule.onNodeWithTag("provider_type_openai").performScrollTo().performClick()
        composeRule.onNodeWithTag("provider_form_name_input").performScrollTo().performTextInput("Custom Endpoint")
        composeRule.onNodeWithTag("provider_form_key_input").performScrollTo().performTextInput("sk-ui-test-key")
        composeRule.onNodeWithTag("provider_form_model_input").performScrollTo().performTextInput("gpt-4o-mini")
        composeRule.onNodeWithTag("provider_form_url_input").performScrollTo().performTextInput("https://my.openai.proxy/v1")
        composeRule.onNodeWithTag("provider_form_save_button").performClick()

        composeRule.onNodeWithText("Custom Endpoint").performScrollTo().assertIsDisplayed()
        val saved = TranslationProviderRepository(context).getCustomProviders()
        assertEquals(1, saved.size)
        assertEquals(TranslationApiType.OPENAI_COMPATIBLE, saved[0].apiType)
        assertEquals("https://my.openai.proxy/v1", saved[0].baseUrl)
    }
}
