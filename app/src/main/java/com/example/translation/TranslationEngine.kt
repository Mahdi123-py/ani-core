package com.example.translation

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.models.SubtitleTrack
import com.example.translation.cache.PartialTranslationStore
import com.example.translation.cache.TranslatedSubtitleCache
import com.example.translation.chunker.SubtitleChunker
import com.example.translation.model.TranslationEntry
import com.example.translation.model.TranslationErrorInfo
import com.example.translation.model.TranslationRequest
import com.example.translation.model.TranslationResult
import com.example.translation.model.createTranslationErrorInfo
import com.example.translation.parser.SubtitleParseException
import com.example.translation.parser.SubtitleParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class TranslationPipelineException(
    val info: TranslationErrorInfo,
    cause: Throwable? = null
) : Exception(info.errorMessage, cause)

class TranslationEngine(
    private val context: Context,
    val providerManager: TranslationProviderManager = TranslationProviderManager(context),
    val cache: TranslatedSubtitleCache = TranslatedSubtitleCache(context),
    val partialStore: PartialTranslationStore = PartialTranslationStore(context),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
    private val retryDelayProvider: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }
) {

    companion object {
        private const val TAG = "Translation"
        const val MAX_TRANSIENT_RETRIES = 3
        const val BASE_RETRY_DELAY_MS = 1_500L
        const val MAX_RETRY_DELAY_MS = 30_000L

        internal fun isRetryableTranslationError(error: TranslationResult.Error): Boolean {
            if (error.isAuthError || error.isQuotaError) return false
            return when (val code = error.httpStatusCode) {
                400, 401, 403, 404, 422, 429 -> false
                408 -> error.isRetryable
                in 500..599 -> error.isRetryable
                null -> error.isRetryable
                else -> false
            }
        }

        internal fun computeRetryDelayMs(
            attemptIndex: Int,
            retryAfterSeconds: Long? = null,
            jitterMillis: Long = kotlin.random.Random.nextLong(0L, 400L)
        ): Long {
            if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
                return (retryAfterSeconds * 1_000L).coerceIn(250L, MAX_RETRY_DELAY_MS)
            }
            val exp = (BASE_RETRY_DELAY_MS * (1L shl attemptIndex.coerceIn(0, 4)))
                .coerceAtMost(MAX_RETRY_DELAY_MS)
            return (exp + jitterMillis.coerceAtLeast(0L)).coerceAtMost(MAX_RETRY_DELAY_MS)
        }
    }

    private val inFlightLock = Any()
    private val inFlightTranslations = ConcurrentHashMap<String, Job>()

    private fun buildConcurrencyKey(
        animeId: String,
        episodeNumber: String,
        sourceUrl: String,
        sourceLang: String,
        targetLanguageCode: String
    ): String {
        return "${animeId.trim()}|${episodeNumber.trim()}|${sourceUrl.trim()}|${sourceLang.ifBlank { "auto" }.lowercase()}|${targetLanguageCode.trim().lowercase()}"
    }

    suspend fun translateSubtitleTrack(
        animeId: String,
        episodeNumber: String,
        sourceTrack: SubtitleTrack,
        targetLanguageCode: String,
        targetLanguageDisplayName: String,
        providerId: String,
        headers: Map<String, String> = emptyMap(),
        onProgress: (current: Int, total: Int, provider: String, statusText: String) -> Unit
    ): Result<SubtitleTrack> = withContext(Dispatchers.IO) {
        val jobSnapshot = providerManager.resolveSnapshot(providerId)
        val fallbackConfig = if (jobSnapshot == null && providerId.isNotBlank()) {
            providerManager.repository.getProviderConfig(providerId)
        } else {
            null
        }
        val activeProviderName = jobSnapshot?.config?.displayName
            ?: fallbackConfig?.displayName
            ?: "Translation Provider"
        val activeModel = jobSnapshot?.config?.modelId
            ?: fallbackConfig?.modelId
            ?: ""

        if (jobSnapshot == null) {
            val missingReason = fallbackConfig?.needsAttentionReason
                ?: if (providerId.isBlank()) {
                    "No AI translation provider was selected."
                } else {
                    "Selected AI translation provider is no longer available or is missing required settings."
                }
            val info = createTranslationErrorInfo(
                userSummary = "$activeProviderName could not start translation.",
                provider = activeProviderName,
                model = activeModel,
                stage = "Provider selection",
                throwable = null,
                customErrorMessage = missingReason
            )
            return@withContext Result.failure(TranslationPipelineException(info))
        }

        val concurrencyKey = buildConcurrencyKey(
            animeId = animeId,
            episodeNumber = episodeNumber,
            sourceUrl = sourceTrack.url,
            sourceLang = sourceTrack.language,
            targetLanguageCode = targetLanguageCode
        )
        val activeJob = currentCoroutineContext()[Job] ?: Job()
        synchronized(inFlightLock) {
            val existingJob = inFlightTranslations[concurrencyKey]
            if (existingJob != null && existingJob.isActive && existingJob !== activeJob) {
                val info = createTranslationErrorInfo(
                    userSummary = "Translation is already in progress for this subtitle.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Duplicate translation",
                    throwable = null,
                    customErrorMessage = "A translation job for this subtitle track and target language is already running. Wait for it to finish or cancel it before retrying."
                )
                return@withContext Result.failure(TranslationPipelineException(info))
            }
            inFlightTranslations[concurrencyKey] = activeJob
        }

        try {
            Log.i(TAG, "[Translation] Started")
            Log.i(TAG, "[Translation] Source language: ${sourceTrack.language.ifBlank { "auto" }}")
            Log.i(TAG, "[Translation] Target language: $targetLanguageCode ($targetLanguageDisplayName)")
            Log.i(TAG, "[Translation] Subtitle source = ${sanitizeUrl(sourceTrack.url)}")
            Log.i(TAG, "[Translation] File extension = ${extractExtension(sourceTrack.url)}")
            Log.i(TAG, "[Translation] Provider = $activeProviderName")
            Log.i(TAG, "[Translation] Model = $activeModel")

            // 1. Check local cache first (TranslatedSubtitleCache validates cue integrity and prunes corrupt entries)
            val cached = cache.getCachedTrack(animeId, episodeNumber, targetLanguageCode)
            if (cached != null) {
                Log.i(TAG, "[Translation] Loaded from local cache")
                onProgress(1, 1, activeProviderName, "Loaded from local cache")
                return@withContext Result.success(cached)
            }

            if (cache.isCachedTranslatedFile(sourceTrack.url) &&
                sourceTrack.language.equals(targetLanguageCode, ignoreCase = true)
            ) {
                val info = createTranslationErrorInfo(
                    userSummary = "Selected track is already a translated subtitle for $targetLanguageDisplayName.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Track selection",
                    throwable = null,
                    customErrorMessage = "Cannot re-translate a cached AI subtitle into the same target language without an original source track."
                )
                return@withContext Result.failure(TranslationPipelineException(info))
            }

            // 2. Fetch raw subtitle text
            onProgress(0, 0, activeProviderName, "Downloading original subtitle track...")
            val rawSubtitle = try {
                fetchSubtitleContent(sourceTrack.url, headers)
            } catch (e: Exception) {
                Log.e(TAG, "[Translation] ERROR downloading original subtitle: ${e.message}", e)
                val info = createTranslationErrorInfo(
                    userSummary = "Could not download the original subtitle track.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Download",
                    throwable = e,
                    customErrorMessage = "Failed to fetch subtitle track from ${sanitizeUrl(sourceTrack.url)}"
                )
                return@withContext Result.failure(TranslationPipelineException(info, e))
            }

            if (rawSubtitle.isBlank()) {
                val info = createTranslationErrorInfo(
                    userSummary = "Downloaded subtitle file is empty.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Download",
                    throwable = null,
                    customErrorMessage = "Downloaded subtitle content is empty or unreadable."
                )
                return@withContext Result.failure(TranslationPipelineException(info))
            }

            currentCoroutineContext().ensureActive()

            // Diagnostics before parsing
            val mimeType = detectMimeType(sourceTrack.url, rawSubtitle)
            val detectedFormat = SubtitleParser.detectFormat(rawSubtitle, sourceTrack.url)
            val byteCount = rawSubtitle.toByteArray(Charsets.UTF_8).size
            Log.i(TAG, "[Translation] MIME type = $mimeType")
            Log.i(TAG, "[Translation] Input size = ${rawSubtitle.length} chars ($byteCount bytes)")
            Log.i(TAG, "[Translation] Parser detection = $detectedFormat")
            Log.i(TAG, "[Translation] Parser selected = SubtitleParser ($detectedFormat)")
            Log.i(TAG, "[Translation] Parser started")
            Log.i(TAG, "[Translation] Subtitle parsing started")

            // 3. Parse into structured cues
            onProgress(0, 0, activeProviderName, "Parsing subtitle cues...")
            val cues = try {
                SubtitleParser.parse(rawSubtitle)
            } catch (e: SubtitleParseException) {
                Log.e(TAG, "[Translation] Parser failed")
                Log.e(TAG, "[Translation] Exception = ${e.javaClass.name}")
                Log.e(TAG, "[Translation] Message = ${e.message}")
                Log.e(TAG, "[Translation] Cause = ${e.cause?.javaClass?.name ?: "None"}")
                Log.e(TAG, "[Translation] Root cause = ${getRootCauseDescription(e)}")

                val info = createTranslationErrorInfo(
                    userSummary = "The subtitle could not be parsed before translation started.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Subtitle parsing",
                    throwable = e,
                    customErrorMessage = e.message ?: "Failed to parse $detectedFormat subtitle"
                )
                return@withContext Result.failure(TranslationPipelineException(info, e))
            } catch (t: Throwable) {
                Log.e(TAG, "[Translation] Parser failed with unexpected throwable", t)
                Log.e(TAG, "[Translation] Exception = ${t.javaClass.name}")
                Log.e(TAG, "[Translation] Message = ${t.message}")
                Log.e(TAG, "[Translation] Cause = ${t.cause?.javaClass?.name ?: "None"}")
                Log.e(TAG, "[Translation] Root cause = ${getRootCauseDescription(t)}")

                val info = createTranslationErrorInfo(
                    userSummary = "The subtitle could not be parsed before translation started.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Subtitle parsing",
                    throwable = t,
                    customErrorMessage = "Subtitle parsing failed: ${t.localizedMessage ?: t.javaClass.simpleName}"
                )
                return@withContext Result.failure(TranslationPipelineException(info, t))
            }

            Log.i(TAG, "[Translation] Parser succeeded")
            Log.i(TAG, "[Translation] Cue count = ${cues.size}")
            Log.i(TAG, "[Translation] Subtitle parsing completed")

            val totalCues = cues.size
            val subtitleHash = computeSubtitleHash(rawSubtitle)

            // 4. Load any previously completed partial translations
            val partialMap = partialStore.loadPartialTranslations(
                animeId = animeId,
                episodeNumber = episodeNumber,
                subtitleHash = subtitleHash,
                sourceLang = sourceTrack.language,
                targetLanguage = targetLanguageCode,
                expectedTotalCues = totalCues
            )
            val validCueIds = cues.map { it.id }.toSet()
            val translationsMap = mutableMapOf<Int, String>()
            for ((cueId, translatedText) in partialMap) {
                if (cueId in validCueIds && translatedText.isNotBlank()) {
                    translationsMap[cueId] = translatedText
                }
            }

            val remainingCues = cues.filter { translationsMap[it.id].isNullOrBlank() }
            var translatedCount = totalCues - remainingCues.size
            Log.i(TAG, "[Translation] Partial progress: $translatedCount/$totalCues cues already translated. ${remainingCues.size} remaining.")

            if (remainingCues.isEmpty()) {
                Log.i(TAG, "[Translation] All $totalCues cues are already translated. Reconstructing subtitle.")
                onProgress(totalCues, totalCues, activeProviderName, "All cues already translated! Building subtitle...")
            } else {
                if (translatedCount > 0) {
                    onProgress(
                        translatedCount,
                        totalCues,
                        activeProviderName,
                        "Resuming: $translatedCount of $totalCues cues already translated..."
                    )
                }

                Log.i(TAG, "[Translation] Chunking started for remaining ${remainingCues.size} cues")
                val rawChunks = SubtitleChunker.createChunks(remainingCues)
                // Add context entries from preceding cues if available
                val chunks = if (rawChunks.isNotEmpty() && rawChunks[0].contextEntries.isEmpty()) {
                    val firstRemainingId = remainingCues.first().id
                    val firstRemainingIndex = cues.indexOfFirst { it.id == firstRemainingId }
                    if (firstRemainingIndex > 0) {
                        val prevCues = cues.subList(maxOf(0, firstRemainingIndex - 2), firstRemainingIndex)
                        val ctx = prevCues.map { TranslationEntry(id = it.id, text = it.text) }
                        rawChunks.mapIndexed { idx, ch ->
                            if (idx == 0) ch.copy(contextEntries = ctx) else ch
                        }
                    } else {
                        rawChunks
                    }
                } else {
                    rawChunks
                }
                val chunkCount = chunks.size
                Log.i(TAG, "[Translation] Remaining chunk count: $chunkCount")

                val translationStartTime = System.currentTimeMillis()

                // 5. Translate chunks with bounded retry for transient/incomplete failures, ZERO provider fallback
                for (chunk in chunks) {
                    currentCoroutineContext().ensureActive()

                    var pendingEntries = chunk.entries
                    var retryAttempt = 0

                    while (true) {
                        currentCoroutineContext().ensureActive()

                        translatedCount = cues.count { !translationsMap[it.id].isNullOrBlank() }
                        val elapsedMillis = System.currentTimeMillis() - translationStartTime
                        val currentChunkStart = (translatedCount + 1).coerceAtMost(totalCues)
                        val currentChunkEnd = minOf(translatedCount + pendingEntries.size, totalCues)
                        Log.i(TAG, "[Translation] Processing chunk ${chunk.chunkIndex}/$chunkCount ($currentChunkStart to $currentChunkEnd of $totalCues, attempt ${retryAttempt + 1}, elapsed: ${elapsedMillis / 1000}s)")
                        if (retryAttempt == 0) {
                            onProgress(
                                translatedCount,
                                totalCues,
                                activeProviderName,
                                "Translating entries $currentChunkStart to $currentChunkEnd of $totalCues..."
                            )
                        }

                        val request = TranslationRequest(
                            entries = pendingEntries,
                            sourceLanguage = sourceTrack.language.ifBlank { "auto" },
                            targetLanguage = targetLanguageCode,
                            targetLanguageName = targetLanguageDisplayName,
                            contextEntries = chunk.contextEntries,
                            chunkIndex = chunk.chunkIndex,
                            totalChunks = chunkCount,
                            elapsedMillis = elapsedMillis
                        )

                        Log.i(TAG, "[Translation] Provider invocation started (chunk ${chunk.chunkIndex}/$chunkCount, cues=${pendingEntries.size}, attempt=${retryAttempt + 1}) via ${jobSnapshot.config.apiType.label}")
                        val result = providerManager.translate(
                            request = request,
                            providerId = jobSnapshot.config.id,
                            snapshotOverride = jobSnapshot
                        ) { prov, status ->
                            onProgress(translatedCount, totalCues, prov, status)
                        }

                        // Ensure a cancelled coroutine exits immediately without touching maps or partial storage
                        currentCoroutineContext().ensureActive()

                        when (result) {
                            is TranslationResult.Success -> {
                                Log.i(TAG, "[Translation] Provider response received for chunk ${chunk.chunkIndex}")
                                val expectedPendingIds = pendingEntries.map { it.id }.toSet()
                                var gainedAny = false
                                for (entry in result.translations) {
                                    if (entry.id in expectedPendingIds && entry.translation.isNotBlank()) {
                                        translationsMap[entry.id] = entry.translation
                                        gainedAny = true
                                    }
                                }
                                if (gainedAny) {
                                    partialStore.savePartialTranslations(
                                        animeId = animeId,
                                        episodeNumber = episodeNumber,
                                        subtitleHash = subtitleHash,
                                        sourceLang = sourceTrack.language,
                                        targetLanguage = targetLanguageCode,
                                        translations = translationsMap,
                                        totalCues = totalCues
                                    )
                                }

                                val missingEntries = pendingEntries.filter { translationsMap[it.id].isNullOrBlank() }
                                if (missingEntries.isNotEmpty()) {
                                    val completedNow = cues.count { !translationsMap[it.id].isNullOrBlank() }
                                    if (retryAttempt < MAX_TRANSIENT_RETRIES) {
                                        val delayMs = computeRetryDelayMs(retryAttempt)
                                        retryAttempt++
                                        pendingEntries = missingEntries
                                        Log.w(TAG, "[Translation] Chunk ${chunk.chunkIndex} incomplete (${missingEntries.size} missing cues); retrying missing cues only ($retryAttempt/$MAX_TRANSIENT_RETRIES) after ${delayMs}ms")
                                        onProgress(
                                            completedNow,
                                            totalCues,
                                            result.providerName.ifBlank { activeProviderName },
                                            "Incomplete chunk — retrying ${missingEntries.size} missing cues ($retryAttempt/$MAX_TRANSIENT_RETRIES)..."
                                        )
                                        retryDelayProvider(delayMs)
                                        continue
                                    }

                                    val missingIds = missingEntries.map { it.id }
                                    val info = TranslationErrorInfo(
                                        userSummary = "$activeProviderName returned an incomplete chunk.",
                                        provider = result.providerName.ifBlank { activeProviderName },
                                        model = activeModel,
                                        chunkInfo = "${chunk.chunkIndex} / $chunkCount",
                                        httpStatus = "200",
                                        stage = "Chunk processing",
                                        errorMessage = "Missing or blank translations for cue IDs: ${missingIds.take(10)}",
                                        completedCues = "$completedNow / $totalCues",
                                        remainingCues = "${totalCues - completedNow}"
                                    )
                                    return@withContext Result.failure(TranslationPipelineException(info))
                                }

                                translatedCount = cues.count { !translationsMap[it.id].isNullOrBlank() }
                                Log.i(TAG, "[Translation] Chunk ${chunk.chunkIndex}/$chunkCount completed and saved ($translatedCount/$totalCues cues)")
                                break
                            }
                            is TranslationResult.Error -> {
                                Log.e(TAG, "[Translation] ERROR on chunk ${chunk.chunkIndex} (attempt ${retryAttempt + 1}): ${result.message}")
                                // Persist progress completed so far before retrying or stopping
                                if (translationsMap.isNotEmpty()) {
                                    partialStore.savePartialTranslations(
                                        animeId = animeId,
                                        episodeNumber = episodeNumber,
                                        subtitleHash = subtitleHash,
                                        sourceLang = sourceTrack.language,
                                        targetLanguage = targetLanguageCode,
                                        translations = translationsMap,
                                        totalCues = totalCues
                                    )
                                }

                                val completedNow = cues.count { !translationsMap[it.id].isNullOrBlank() }
                                val effectiveProvider = result.providerName.ifBlank { activeProviderName }
                                val effectiveModel = result.modelName.ifBlank { activeModel }

                                if (isRetryableTranslationError(result) && retryAttempt < MAX_TRANSIENT_RETRIES) {
                                    val delayMs = computeRetryDelayMs(retryAttempt, result.retryAfterSeconds)
                                    retryAttempt++
                                    val statusLabel = result.httpStatusCode?.let { "HTTP $it" } ?: "temporary error"
                                    val waitSec = ((delayMs + 999L) / 1000L).coerceAtLeast(1L)
                                    Log.w(TAG, "[Translation] Retrying chunk ${chunk.chunkIndex} ($statusLabel, cues=${pendingEntries.size}) in ${waitSec}s ($retryAttempt/$MAX_TRANSIENT_RETRIES)")
                                    onProgress(
                                        completedNow,
                                        totalCues,
                                        effectiveProvider,
                                        "Temporary error ($statusLabel). Retrying ${pendingEntries.size} cues in ${waitSec}s ($retryAttempt/$MAX_TRANSIENT_RETRIES)..."
                                    )
                                    retryDelayProvider(delayMs)
                                    continue
                                }

                                val isRateLimit = result.httpStatusCode == 429 || result.isQuotaError
                                val userSummary = if (isRateLimit) {
                                    "$effectiveProvider returned HTTP 429."
                                } else {
                                    "$effectiveProvider could not translate the subtitle."
                                }

                                val info = TranslationErrorInfo(
                                    userSummary = userSummary,
                                    provider = effectiveProvider,
                                    model = effectiveModel,
                                    chunkInfo = "${chunk.chunkIndex} / $chunkCount",
                                    httpStatus = result.httpStatusCode?.toString() ?: "N/A",
                                    stage = result.stage,
                                    errorMessage = result.message,
                                    exceptionClass = "TranslationResult.Error",
                                    exceptionMessage = result.message,
                                    completedCues = "$completedNow / $totalCues",
                                    remainingCues = "${totalCues - completedNow}",
                                    retryAfterSeconds = result.retryAfterSeconds
                                )
                                // Stop immediately for non-retryable or exhausted errors. ZERO provider fallback.
                                return@withContext Result.failure(TranslationPipelineException(info))
                            }
                        }
                    }
                }
            }

            currentCoroutineContext().ensureActive()

            // Verify completeness before building final output
            val missingBeforeFinalize = cues.filter { translationsMap[it.id].isNullOrBlank() }
            if (missingBeforeFinalize.isNotEmpty()) {
                val completedNow = totalCues - missingBeforeFinalize.size
                if (translationsMap.isNotEmpty()) {
                    partialStore.savePartialTranslations(
                        animeId = animeId,
                        episodeNumber = episodeNumber,
                        subtitleHash = subtitleHash,
                        sourceLang = sourceTrack.language,
                        targetLanguage = targetLanguageCode,
                        translations = translationsMap,
                        totalCues = totalCues
                    )
                }
                val info = TranslationErrorInfo(
                    userSummary = "Translation could not be finalized because some cues are incomplete.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Chunk processing",
                    errorMessage = "${missingBeforeFinalize.size} of $totalCues cues are missing translations.",
                    completedCues = "$completedNow / $totalCues",
                    remainingCues = "${missingBeforeFinalize.size}"
                )
                return@withContext Result.failure(TranslationPipelineException(info))
            }

            // 6. Reconstruct WebVTT with original timestamps preserved and verify output integrity
            Log.i(TAG, "[Translation] Subtitle reconstruction started")
            onProgress(totalCues, totalCues, activeProviderName, "Building translated subtitle file...")
            val reconstructedVtt = SubtitleParser.reconstructVtt(cues, translationsMap)
            val verifiedCues = runCatching {
                SubtitleParser.parse(reconstructedVtt, formatHint = "WebVTT")
            }.getOrNull()
            if (verifiedCues == null || verifiedCues.size != totalCues) {
                val parsedCount = verifiedCues?.size ?: 0
                val info = createTranslationErrorInfo(
                    userSummary = "Could not assemble the final translated subtitle file.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Persistence / finalization",
                    throwable = null,
                    customErrorMessage = "Final WebVTT verification failed (expected $totalCues cues, parsed $parsedCount).",
                    completedCues = "$totalCues / $totalCues",
                    remainingCues = "0"
                )
                return@withContext Result.failure(TranslationPipelineException(info))
            }
            Log.i(TAG, "[Translation] Subtitle reconstruction completed")

            // 7. Save atomically to cache and clear partial progress ONLY after save succeeds
            val newTrack = try {
                cache.saveTranslatedSubtitle(
                    animeId = animeId,
                    episodeNumber = episodeNumber,
                    originalUrl = sourceTrack.url,
                    sourceLang = sourceTrack.language,
                    targetLanguage = targetLanguageCode,
                    targetLanguageName = targetLanguageDisplayName,
                    vttContent = reconstructedVtt
                )
            } catch (e: Exception) {
                val info = createTranslationErrorInfo(
                    userSummary = "Could not save the translated subtitle file.",
                    provider = activeProviderName,
                    model = activeModel,
                    stage = "Persistence / finalization",
                    throwable = e,
                    customErrorMessage = e.localizedMessage ?: "Failed to persist translated subtitle cache",
                    completedCues = "$totalCues / $totalCues",
                    remainingCues = "0"
                )
                return@withContext Result.failure(TranslationPipelineException(info, e))
            }
            partialStore.clearPartial(
                animeId = animeId,
                episodeNumber = episodeNumber,
                subtitleHash = subtitleHash,
                sourceLang = sourceTrack.language,
                targetLanguage = targetLanguageCode
            )

            Log.i(TAG, "[Translation] Subtitle saved to cache: ${newTrack.label}")
            Log.i(TAG, "[Translation] Translation completed")
            onProgress(totalCues, totalCues, activeProviderName, "Translation ready!")
            Result.success(newTrack)
        } catch (e: CancellationException) {
            Log.i(TAG, "[Translation] Cancelled by user")
            throw e
        } catch (e: TranslationPipelineException) {
            Result.failure(e)
        } catch (t: Throwable) {
            Log.e(TAG, "[Translation] ERROR: Unexpected throwable in pipeline: ${t.message}", t)
            val info = createTranslationErrorInfo(
                userSummary = "Unexpected error during subtitle translation.",
                provider = activeProviderName,
                model = activeModel,
                stage = "Pipeline error",
                throwable = t,
                customErrorMessage = t.localizedMessage ?: t.javaClass.simpleName
            )
            Result.failure(TranslationPipelineException(info, t))
        } finally {
            synchronized(inFlightLock) {
                if (inFlightTranslations[concurrencyKey] === activeJob) {
                    inFlightTranslations.remove(concurrencyKey)
                }
            }
        }
    }

    private fun sanitizeUrl(url: String): String {
        return url.replace(Regex("([?&][a-zA-Z0-9_\\-]+)=([^&]+)")) { mr ->
            val key = mr.groupValues[1]
            if (key.contains("token", true) || key.contains("key", true) || key.contains("auth", true) || key.contains("sig", true)) {
                "$key=REDACTED"
            } else {
                mr.value
            }
        }
    }

    private fun extractExtension(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val ext = clean.substringAfterLast('.', "")
        return if (ext.isNotBlank() && ext.length <= 5) ext.lowercase() else "unknown"
    }

    private fun detectMimeType(url: String, content: String): String {
        val ext = extractExtension(url)
        return when {
            ext == "vtt" || content.startsWith("WEBVTT", ignoreCase = true) -> "text/vtt"
            ext == "ass" || ext == "ssa" || content.contains("[Events]", ignoreCase = true) -> "text/x-ssa"
            ext == "srt" || content.contains("-->") -> "application/x-subrip"
            else -> "text/plain"
        }
    }

    private fun getRootCauseDescription(t: Throwable): String {
        var curr = t
        while (curr.cause != null && curr.cause !== curr) {
            curr = curr.cause!!
        }
        return "${curr.javaClass.name}: ${curr.message ?: ""}".trim()
    }

    private suspend fun fetchSubtitleContent(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): String = withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isBlank()) {
            throw com.example.data.anicli.MiruroSubtitleException(
                kind = com.example.data.anicli.MiruroSubtitleFailureKind.MALFORMED_URL,
                message = "Subtitle URL is blank or empty."
            )
        }
        val normalizedUrl = if (trimmedUrl.startsWith("//")) {
            "https:$trimmedUrl"
        } else {
            trimmedUrl
        }
        val uri = runCatching { Uri.parse(normalizedUrl) }.getOrNull()
            ?: throw com.example.data.anicli.MiruroSubtitleException(
                kind = com.example.data.anicli.MiruroSubtitleFailureKind.MALFORMED_URL,
                message = "Subtitle URL is malformed."
            )

        if (uri.scheme == "file") {
            val file = File(uri.path ?: "")
            if (file.exists()) {
                return@withContext file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            }
        }

        if (uri.scheme == "content") {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                return@withContext stream.bufferedReader(Charsets.UTF_8).readText().removePrefix("\uFEFF")
            }
        }

        if (!normalizedUrl.startsWith("http://", ignoreCase = true) &&
            !normalizedUrl.startsWith("https://", ignoreCase = true)
        ) {
            throw com.example.data.anicli.MiruroSubtitleException(
                kind = com.example.data.anicli.MiruroSubtitleFailureKind.MALFORMED_URL,
                message = "Unsupported subtitle URL scheme."
            )
        }

        val isMiruroHost = com.example.data.anicli.MiruroHostPolicy.isMiruroHttpsUrl(normalizedUrl)
        val geckoManager = if (isMiruroHost) {
            runCatching { com.example.data.anicli.MiruroGeckoManager.getInstance(context) }.getOrNull()
        } else {
            null
        }
        val netManager = runCatching {
            com.example.network.AniCoreNetworkManager.getInstance(context)
        }.getOrNull()

        val outgoingHeaders = com.example.data.anicli.MiruroHeaderPolicy.sanitizeHeadersForDestination(
            targetUrl = normalizedUrl,
            headers = headers
        ).toMutableMap()
        if (com.example.data.anicli.MiruroHeaderPolicy.findHeaderIgnoreCase(outgoingHeaders, "User-Agent").isNullOrBlank()) {
            val preferredUa = geckoManager?.getResolvedUserAgent()?.takeIf { it.isNotBlank() }
                ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
            outgoingHeaders["User-Agent"] = preferredUa
        }
        if (isMiruroHost) {
            if (com.example.data.anicli.MiruroHeaderPolicy.findHeaderIgnoreCase(outgoingHeaders, "Referer").isNullOrBlank()) {
                val defaultRef = com.example.data.anicli.MiruroUrlResolver.defaultRefererFor(
                    com.example.data.anicli.MiruroProvider.DEFAULT_BASE_URL,
                    normalizedUrl
                )
                if (defaultRef.isNotBlank()) outgoingHeaders["Referer"] = defaultRef
            }
            if (com.example.data.anicli.MiruroHeaderPolicy.findHeaderIgnoreCase(outgoingHeaders, "Origin").isNullOrBlank()) {
                val origin = com.example.data.anicli.MiruroUrlResolver.extractOrigin(
                    com.example.data.anicli.MiruroHeaderPolicy.findHeaderIgnoreCase(outgoingHeaders, "Referer").orEmpty()
                )
                if (origin.isNotBlank()) outgoingHeaders["Origin"] = origin
            }
        }

        val sanitizedTarget = com.example.data.anicli.MiruroDiagnosticsSanitizer.sanitizeUrl(normalizedUrl)
        val useBrowserScoped = isMiruroHost &&
            geckoManager != null &&
            geckoManager.hasInitializedRuntime() &&
            netManager?.shouldBypassGeckoMediaForAether() != true

        if (useBrowserScoped && geckoManager != null) {
            val resp = geckoManager.fetch(normalizedUrl, outgoingHeaders)
            if (resp.httpCode !in 200..299) {
                throw com.example.data.anicli.MiruroSubtitleValidator.classifyHttpFailure(
                    httpCode = resp.httpCode,
                    headers = resp.headers,
                    bodySample = resp.body,
                    sanitizedTarget = sanitizedTarget
                )
            }
            return@withContext com.example.data.anicli.MiruroSubtitleValidator.validateSubtitleBody(
                rawBody = resp.body,
                headers = resp.headers,
                sanitizedTarget = sanitizedTarget
            )
        }

        val reqBuilder = Request.Builder().url(normalizedUrl)
        outgoingHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        val streamClient = netManager?.getOkHttpClient(com.example.network.TrafficPurpose.STREAM) ?: httpClient

        streamClient.newCall(reqBuilder.build()).execute().use { response ->
            val respHeaders = LinkedHashMap<String, String>()
            response.headers.forEach { pair -> respHeaders[pair.first] = pair.second }
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw com.example.data.anicli.MiruroSubtitleValidator.classifyHttpFailure(
                    httpCode = response.code,
                    headers = respHeaders,
                    bodySample = rawBody,
                    sanitizedTarget = sanitizedTarget
                )
            }
            com.example.data.anicli.MiruroSubtitleValidator.validateSubtitleBody(
                rawBody = rawBody,
                headers = respHeaders,
                sanitizedTarget = sanitizedTarget
            )
        }
    }

    private fun computeSubtitleHash(content: String): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(content.toByteArray(Charsets.UTF_8))
            digest.joinToString("") { "%02x".format(it) }.take(16)
        } catch (_: Exception) {
            content.hashCode().toString()
        }
    }
}
