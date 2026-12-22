package com.example.download.database

import android.content.Context
import com.example.data.models.SubtitleTrack
import com.example.download.model.DownloadRecord
import com.example.download.model.DownloadState
import com.example.download.model.DownloadSubtitleOption
import com.example.download.model.DownloadedSubtitleEntry
import com.example.download.model.EpisodeDownloadMetadata
import com.example.download.model.MediaSourceType
import com.example.download.model.QualityOption
import com.example.download.storage.DownloadStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class DownloadRepository private constructor(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "anicore_downloads_store"
        private const val SETTINGS_PREFS_NAME = "animeko_settings"
        private const val KEY_RECORDS = "download_records_v1"
        private const val KEY_EPISODE_METADATA = "episode_metadata_v1"
        private const val KEY_WIFI_ONLY = "download_wifi_only"
        private const val KEY_MAX_CONCURRENT = "download_max_concurrent"

        @Volatile
        private var INSTANCE: DownloadRepository? = null

        fun getInstance(context: Context): DownloadRepository {
            val appCtx = context.applicationContext ?: context
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DownloadRepository(appCtx).also { INSTANCE = it }
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val settingsPrefs = context.getSharedPreferences(SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)

    private val _recordsFlow = MutableStateFlow<List<DownloadRecord>>(emptyList())
    val recordsFlow: StateFlow<List<DownloadRecord>> = _recordsFlow.asStateFlow()
    val downloadsFlow: StateFlow<List<DownloadRecord>> get() = recordsFlow

    private val _episodeMetadataFlow = MutableStateFlow<Map<String, EpisodeDownloadMetadata>>(emptyMap())
    val episodeMetadataFlow: StateFlow<Map<String, EpisodeDownloadMetadata>> = _episodeMetadataFlow.asStateFlow()

    init {
        loadAndReconcile(recoverInterruptedToQueued = true)
    }

    @Synchronized
    fun loadAndReconcile(recoverInterruptedToQueued: Boolean = false) {
        val rawJson = prefs.getString(KEY_RECORDS, null)
        loadEpisodeMetadataInternal()
        if (rawJson.isNullOrBlank()) {
            DownloadStorage.migrateStandaloneLegacyFiles(context)
            _recordsFlow.value = emptyList()
            return
        }

        val loaded = mutableListOf<DownloadRecord>()
        var modified = false

        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                var record = parseRecordJson(obj) ?: continue

                val (migratedRecord, wasMigrated) = migrateRecordIfNeeded(record)
                if (wasMigrated) {
                    record = migratedRecord
                    modified = true
                }

                if (record.status == DownloadState.COMPLETED) {
                    val file = if (record.filePath.isNotBlank()) File(record.filePath) else null
                    val isValid = file != null &&
                        file.exists() &&
                        file.isFile &&
                        file.length() > 0L &&
                        !file.name.endsWith(".part", ignoreCase = true) &&
                        !file.name.endsWith(".tmp", ignoreCase = true)
                    if (!isValid) {
                        record = record.copy(
                            status = DownloadState.MISSING,
                            errorMessage = "Downloaded media file was moved or deleted from storage.",
                            updatedAt = System.currentTimeMillis()
                        )
                        modified = true
                    }
                } else if (recoverInterruptedToQueued && record.status == DownloadState.DOWNLOADING) {
                    record = record.copy(
                        status = DownloadState.QUEUED,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAt = System.currentTimeMillis()
                    )
                    modified = true
                }

                loaded.add(record)
            }
        } catch (_: Exception) {
        }

        DownloadStorage.migrateStandaloneLegacyFiles(context)

        _recordsFlow.value = loaded.sortedByDescending { it.createdAt }
        if (modified) {
            persistInternal(_recordsFlow.value)
        }
    }

    /**
     * Safely and idempotently migrates a single [DownloadRecord]'s video, subtitle, and partial
     * files from the legacy flat anime folder (`Downloads/AniCore/<Anime>/...` or `.temp/...`)
     * into the episode-specific `Videos/` and `Subtitles/` folders.
     */
    @Synchronized
    fun migrateRecordIfNeeded(record: DownloadRecord): Pair<DownloadRecord, Boolean> {
        if (record.animeTitle.isBlank() || record.episodeNumber.isBlank()) {
            return record to false
        }

        val downloadsRootPath = runCatching {
            DownloadStorage.getDownloadsDirectory(context).canonicalPath
        }.getOrDefault(DownloadStorage.getDownloadsDirectory(context).absolutePath)

        var updated = record
        var changed = false

        // Determine canonical target video file in <Anime>/<Episode>/Videos/<Quality>.<ext>
        val currentVideoFile = if (updated.filePath.isNotBlank()) File(updated.filePath) else null
        val isPartTarget = currentVideoFile?.name?.let {
            it.endsWith(".part", ignoreCase = true) || it.endsWith(".tmp", ignoreCase = true)
        } == true

        val videoExt = when {
            currentVideoFile != null && !isPartTarget && currentVideoFile.extension.isNotBlank() -> currentVideoFile.extension
            updated.mediaType == MediaSourceType.HLS_SEGMENTED ||
                updated.resolvedMediaUrl.contains(".m3u8", ignoreCase = true) ||
                updated.sourceUrl.contains(".m3u8", ignoreCase = true) -> "ts"
            else -> "mp4"
        }

        val targetVideoFile = DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = updated.animeTitle,
            episodeNumber = updated.episodeNumber,
            extension = videoExt,
            quality = updated.quality
        )
        val targetTempFile = DownloadStorage.getTempFile(context, updated.downloadId, targetVideoFile)

        // 1. Migrate completed or existing video file if it resides in the legacy flat anime folder
        if (currentVideoFile != null && !isPartTarget && !DownloadStorage.isInEpisodeVideosDirectory(currentVideoFile)) {
            val currentCanonical = runCatching { currentVideoFile.canonicalPath }.getOrDefault(currentVideoFile.absolutePath)
            val isInsideAniCoreDownloads = currentCanonical.startsWith(downloadsRootPath)
            if (currentVideoFile.exists() && isInsideAniCoreDownloads) {
                val migratedFile = DownloadStorage.migrateFileSafely(currentVideoFile, targetVideoFile)
                if (migratedFile != null && migratedFile.exists() && migratedFile.length() > 0L) {
                    updated = updated.copy(filePath = migratedFile.absolutePath)
                    changed = true
                }
            } else if (!currentVideoFile.exists() && targetVideoFile.exists() && targetVideoFile.length() > 0L) {
                // File was already moved to the target episode Videos/ directory
                updated = updated.copy(filePath = targetVideoFile.absolutePath)
                changed = true
            } else if (updated.status != DownloadState.COMPLETED && !currentVideoFile.exists() && isInsideAniCoreDownloads) {
                // Non-completed task pointing to legacy destination path
                updated = updated.copy(filePath = targetVideoFile.absolutePath)
                changed = true
            }
        }

        // 2. Migrate partial (.part) and resume metadata (.part.meta) files for paused/queued/active tasks
        val currentTempFile = if (updated.tempFilePath.isNotBlank()) {
            File(updated.tempFilePath)
        } else {
            DownloadStorage.getTempFile(context, updated.downloadId)
        }
        val currentTempCanonical = runCatching { currentTempFile.canonicalPath }.getOrDefault(currentTempFile.absolutePath)
        val targetTempCanonical = runCatching { targetTempFile.canonicalPath }.getOrDefault(targetTempFile.absolutePath)

        if (currentTempCanonical != targetTempCanonical) {
            if (currentTempFile.exists() && currentTempFile.length() > 0L) {
                val migratedTemp = DownloadStorage.migrateFileSafely(currentTempFile, targetTempFile)
                if (migratedTemp != null && migratedTemp.exists()) {
                    val oldMeta = DownloadStorage.getMetaFile(currentTempFile)
                    val newMeta = DownloadStorage.getMetaFile(migratedTemp)
                    if (oldMeta.exists()) {
                        DownloadStorage.migrateFileSafely(oldMeta, newMeta)
                    }
                    updated = updated.copy(
                        tempFilePath = migratedTemp.absolutePath,
                        filePath = if (updated.status != DownloadState.COMPLETED) targetVideoFile.absolutePath else updated.filePath
                    )
                    changed = true
                }
            } else if (!currentTempFile.exists() && updated.tempFilePath != targetTempFile.absolutePath) {
                updated = updated.copy(tempFilePath = targetTempFile.absolutePath)
                changed = true
            }
        }

        // 3. Migrate subtitle file if it resides in the legacy flat anime folder
        if (updated.subtitleFilePath.isNotBlank() && !updated.selectedSubtitleLang.equals("none", ignoreCase = true)) {
            val currentSubFile = File(updated.subtitleFilePath)
            if (!DownloadStorage.isInEpisodeSubtitlesDirectory(currentSubFile)) {
                val currentSubCanonical = runCatching { currentSubFile.canonicalPath }.getOrDefault(currentSubFile.absolutePath)
                val isInsideAniCoreDownloads = currentSubCanonical.startsWith(downloadsRootPath)
                val subExt = currentSubFile.extension.ifBlank { "vtt" }
                val targetSubFile = DownloadStorage.getSubtitleDestinationFile(
                    context = context,
                    animeTitle = updated.animeTitle,
                    episodeNumber = updated.episodeNumber,
                    languageCode = updated.selectedSubtitleLang,
                    subtitleLabel = updated.selectedSubtitleLabel,
                    extension = subExt
                )

                if (currentSubFile.exists() && isInsideAniCoreDownloads) {
                    val migratedSub = DownloadStorage.migrateFileSafely(currentSubFile, targetSubFile)
                    if (migratedSub != null && migratedSub.exists() && migratedSub.length() > 0L) {
                        val updatedSubsJson = updateSubtitleJsonFileUrl(
                            rawJson = updated.subtitlesJson,
                            oldFile = currentSubFile,
                            newFile = migratedSub,
                            lang = updated.selectedSubtitleLang,
                            label = updated.selectedSubtitleLabel
                        )
                        updated = updated.copy(
                            subtitleFilePath = migratedSub.absolutePath,
                            subtitlesJson = updatedSubsJson
                        )
                        changed = true
                    }
                } else if (!currentSubFile.exists() && targetSubFile.exists() && targetSubFile.length() > 0L) {
                    val updatedSubsJson = updateSubtitleJsonFileUrl(
                        rawJson = updated.subtitlesJson,
                        oldFile = currentSubFile,
                        newFile = targetSubFile,
                        lang = updated.selectedSubtitleLang,
                        label = updated.selectedSubtitleLabel
                    )
                    updated = updated.copy(
                        subtitleFilePath = targetSubFile.absolutePath,
                        subtitlesJson = updatedSubsJson
                    )
                    changed = true
                } else if (updated.status != DownloadState.COMPLETED && !currentSubFile.exists() && isInsideAniCoreDownloads) {
                    updated = updated.copy(subtitleFilePath = targetSubFile.absolutePath)
                    changed = true
                }
            }
        }

        return updated to changed
    }

    private fun updateSubtitleJsonFileUrl(
        rawJson: String,
        oldFile: File,
        newFile: File,
        lang: String,
        label: String
    ): String {
        return try {
            val arr = JSONArray(rawJson)
            val oldUri = oldFile.toURI().toString()
            val newUri = newFile.toURI().toString()
            val outArr = JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url")
                if (url == oldUri || url.endsWith(oldFile.name) || (url.startsWith("file:") && obj.optString("language") == lang)) {
                    obj.put("url", newUri)
                }
                outArr.put(obj)
            }
            if (outArr.length() == 0) {
                outArr.put(
                    JSONObject().apply {
                        put("language", lang)
                        put("label", label)
                        put("url", newUri)
                        put("isDefault", true)
                    }
                )
            }
            outArr.toString()
        } catch (_: Exception) {
            rawJson
        }
    }

    @Synchronized
    fun saveOrUpdate(record: DownloadRecord, persistToDisk: Boolean = true) {
        val current = _recordsFlow.value.toMutableList()
        val index = current.indexOfFirst { it.downloadId == record.downloadId }
        val updated = record.copy(updatedAt = System.currentTimeMillis())
        if (index >= 0) {
            current[index] = updated
        } else {
            current.add(0, updated)
        }
        val sorted = current.sortedByDescending { it.createdAt }
        _recordsFlow.value = sorted
        if (persistToDisk) {
            persistInternal(sorted)
        }
    }

    @Synchronized
    fun getRecord(downloadId: String): DownloadRecord? {
        return _recordsFlow.value.firstOrNull { it.downloadId == downloadId }
    }

    /**
     * Lock-free snapshot read from [recordsFlow] for hot loop pause/cancel polling
     * without contending on [saveOrUpdate]'s SharedPreferences commit lock.
     */
    fun getRecordFast(downloadId: String): DownloadRecord? {
        return _recordsFlow.value.firstOrNull { it.downloadId == downloadId }
    }

    @Synchronized
    fun findByEpisode(animeId: String, episodeNumber: String): DownloadRecord? {
        return getRecordForEpisode(animeId, episodeNumber)
    }

    @Synchronized
    fun getRecordForEpisode(animeId: String, episodeNumber: String): DownloadRecord? {
        return getRecordsForEpisode(animeId, episodeNumber).firstOrNull()
    }

    @Synchronized
    fun getRecordsForEpisode(animeId: String, episodeNumber: String): List<DownloadRecord> {
        val normEp = episodeNumber.trim().trimStart('0').ifEmpty { "0" }
        return _recordsFlow.value.filter {
            it.animeId == animeId &&
                (it.episodeNumber == episodeNumber ||
                    it.episodeNumber.trim().trimStart('0').ifEmpty { "0" } == normEp)
        }
    }

    @Synchronized
    fun deleteDownload(downloadId: String, deleteFiles: Boolean = true) {
        val existing = getRecord(downloadId)
        val filtered = _recordsFlow.value.filterNot { it.downloadId == downloadId }
        if (deleteFiles && existing != null) {
            val siblingRecords = filtered.filter {
                it.animeId == existing.animeId &&
                    it.episodeNumber.trim().trimStart('0').ifEmpty { "0" } ==
                    existing.episodeNumber.trim().trimStart('0').ifEmpty { "0" }
            }
            val epMeta = getEpisodeMetadata(existing.animeId, existing.episodeNumber)
            runCatching {
                if (existing.filePath.isNotBlank()) {
                    DownloadStorage.deleteDownloadedFile(existing.filePath)
                }
                if (existing.tempFilePath.isNotBlank()) {
                    val tf = File(existing.tempFilePath)
                    val mf = DownloadStorage.getMetaFile(tf)
                    if (mf.exists()) mf.delete()
                    DownloadStorage.deleteDownloadedFile(tf.absolutePath)
                }
                if (existing.subtitleFilePath.isNotBlank() && siblingRecords.isEmpty()) {
                    val usedInIndependentMeta = epMeta?.downloadedSubtitles?.any {
                        it.filePath == existing.subtitleFilePath
                    } == true
                    if (!usedInIndependentMeta) {
                        DownloadStorage.deleteDownloadedFile(existing.subtitleFilePath)
                    }
                }
            }
        }
        _recordsFlow.value = filtered
        persistInternal(filtered)
    }

    /**
     * Removes all [DownloadRecord] entries and [EpisodeDownloadMetadata] belonging to
     * [animeId] and [episodeNumber].
     */
    @Synchronized
    fun deleteEpisodeRecordsAndMetadata(animeId: String, episodeNumber: String) {
        val normEp = episodeNumber.trim().trimStart('0').ifEmpty { "0" }
        val filteredRecords = _recordsFlow.value.filterNot {
            it.animeId == animeId &&
                (it.episodeNumber == episodeNumber ||
                    it.episodeNumber.trim().trimStart('0').ifEmpty { "0" } == normEp)
        }
        _recordsFlow.value = filteredRecords
        persistInternal(filteredRecords)

        val key = episodeKey(animeId, episodeNumber)
        val currentMeta = _episodeMetadataFlow.value.toMutableMap()
        if (currentMeta.remove(key) != null) {
            _episodeMetadataFlow.value = currentMeta.toMap()
            persistEpisodeMetadataInternal(currentMeta)
        }
    }

    @Synchronized
    fun deleteAllDownloads(deleteFiles: Boolean = false) {
        if (deleteFiles) {
            _recordsFlow.value.forEach { rec ->
                runCatching {
                    if (rec.filePath.isNotBlank()) DownloadStorage.deleteDownloadedFile(rec.filePath)
                    if (rec.tempFilePath.isNotBlank()) {
                        val tf = File(rec.tempFilePath)
                        DownloadStorage.getMetaFile(tf).delete()
                        DownloadStorage.deleteDownloadedFile(tf.absolutePath)
                    }
                    if (rec.subtitleFilePath.isNotBlank()) DownloadStorage.deleteDownloadedFile(rec.subtitleFilePath)
                }
            }
        }
        _recordsFlow.value = emptyList()
        _episodeMetadataFlow.value = emptyMap()
        prefs.edit().remove(KEY_RECORDS).remove(KEY_EPISODE_METADATA).commit()
    }

    private fun episodeKey(animeId: String, episodeNumber: String): String {
        val normEp = episodeNumber.trim().trimStart('0').ifEmpty { "0" }
        return "${animeId.trim()}_$normEp"
    }

    @Synchronized
    fun getEpisodeMetadata(animeId: String, episodeNumber: String): EpisodeDownloadMetadata? {
        val key = episodeKey(animeId, episodeNumber)
        return _episodeMetadataFlow.value[key]
    }

    @Synchronized
    fun findAnimeTitleForId(animeId: String): String? {
        _recordsFlow.value.firstOrNull { it.animeId == animeId && it.animeTitle.isNotBlank() }?.let {
            return it.animeTitle
        }
        return _episodeMetadataFlow.value.values.firstOrNull { it.animeId == animeId && it.animeTitle.isNotBlank() }?.animeTitle
    }

    @Synchronized
    fun recordDownloadedSubtitle(
        animeId: String,
        animeTitle: String,
        episodeNumber: String,
        subtitleOption: DownloadSubtitleOption,
        subtitleFile: File,
        sourceUrl: String = "",
        headers: Map<String, String> = emptyMap(),
        availableSubtitles: List<SubtitleTrack> = emptyList(),
        availableQualities: List<QualityOption> = emptyList()
    ) {
        val key = episodeKey(animeId, episodeNumber)
        val currentMap = _episodeMetadataFlow.value.toMutableMap()
        val existing = currentMap[key]

        val currentSubs = existing?.downloadedSubtitles.orEmpty().toMutableList()
        val newEntry = DownloadedSubtitleEntry(
            label = subtitleOption.label,
            language = subtitleOption.language,
            filePath = subtitleFile.absolutePath,
            sourceUrl = subtitleOption.url,
            isAiTranslated = subtitleOption.isAiTranslated
        )
        val idx = currentSubs.indexOfFirst {
            it.label.equals(newEntry.label, ignoreCase = true) ||
                it.filePath == newEntry.filePath
        }
        if (idx >= 0) {
            currentSubs[idx] = newEntry
        } else {
            currentSubs.add(newEntry)
        }

        val encodedAvailSubs = if (availableSubtitles.isNotEmpty()) {
            DownloadRecord.encodeSubtitles(availableSubtitles)
        } else {
            existing?.availableSubtitlesJson ?: "[]"
        }
        val encodedAvailQualities = if (availableQualities.isNotEmpty()) {
            DownloadRecord.encodeQualities(availableQualities.filter { !it.isNone && !QualityOption.isNoneQuality(it.label) })
        } else {
            existing?.availableQualitiesJson ?: "[]"
        }

        val updatedMeta = EpisodeDownloadMetadata(
            animeId = animeId,
            animeTitle = animeTitle.ifBlank { existing?.animeTitle.orEmpty() },
            episodeNumber = episodeNumber,
            sourceUrl = sourceUrl.ifBlank { existing?.sourceUrl.orEmpty() },
            headers = if (headers.isNotEmpty()) headers else existing?.headers.orEmpty(),
            availableSubtitlesJson = encodedAvailSubs,
            availableQualitiesJson = encodedAvailQualities,
            downloadedSubtitles = currentSubs,
            updatedAt = System.currentTimeMillis()
        )
        currentMap[key] = updatedMeta
        _episodeMetadataFlow.value = currentMap.toMap()
        persistEpisodeMetadataInternal(currentMap)
    }

    private fun loadEpisodeMetadataInternal() {
        val raw = prefs.getString(KEY_EPISODE_METADATA, null)
        if (raw.isNullOrBlank()) {
            _episodeMetadataFlow.value = emptyMap()
            return
        }
        val loaded = LinkedHashMap<String, EpisodeDownloadMetadata>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val animeId = obj.optString("animeId")
                val episodeNumber = obj.optString("episodeNumber")
                if (animeId.isBlank() || episodeNumber.isBlank()) continue
                val headersMap = mutableMapOf<String, String>()
                val hObj = obj.optJSONObject("headers")
                if (hObj != null) {
                    val keys = hObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        headersMap[k] = hObj.optString(k)
                    }
                }
                val subsList = mutableListOf<DownloadedSubtitleEntry>()
                val subsArr = obj.optJSONArray("downloadedSubtitles")
                if (subsArr != null) {
                    for (j in 0 until subsArr.length()) {
                        val sObj = subsArr.optJSONObject(j) ?: continue
                        val fp = sObj.optString("filePath")
                        if (fp.isNotBlank()) {
                            subsList.add(
                                DownloadedSubtitleEntry(
                                    label = sObj.optString("label"),
                                    language = sObj.optString("language"),
                                    filePath = fp,
                                    sourceUrl = sObj.optString("sourceUrl"),
                                    isAiTranslated = sObj.optBoolean("isAiTranslated", false)
                                )
                            )
                        }
                    }
                }
                val meta = EpisodeDownloadMetadata(
                    animeId = animeId,
                    animeTitle = obj.optString("animeTitle"),
                    episodeNumber = episodeNumber,
                    sourceUrl = obj.optString("sourceUrl"),
                    headers = headersMap,
                    availableSubtitlesJson = obj.optString("availableSubtitlesJson", "[]"),
                    availableQualitiesJson = obj.optString("availableQualitiesJson", "[]"),
                    downloadedSubtitles = subsList,
                    updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                )
                loaded[episodeKey(animeId, episodeNumber)] = meta
            }
        } catch (_: Exception) {
        }
        _episodeMetadataFlow.value = loaded
    }

    private fun persistEpisodeMetadataInternal(map: Map<String, EpisodeDownloadMetadata>) {
        try {
            val arr = JSONArray()
            for ((_, meta) in map) {
                val hObj = JSONObject()
                meta.headers.forEach { (k, v) -> hObj.put(k, v) }
                val subsArr = JSONArray()
                meta.downloadedSubtitles.forEach { s ->
                    subsArr.put(
                        JSONObject().apply {
                            put("label", s.label)
                            put("language", s.language)
                            put("filePath", s.filePath)
                            put("sourceUrl", s.sourceUrl)
                            put("isAiTranslated", s.isAiTranslated)
                        }
                    )
                }
                arr.put(
                    JSONObject().apply {
                        put("animeId", meta.animeId)
                        put("animeTitle", meta.animeTitle)
                        put("episodeNumber", meta.episodeNumber)
                        put("sourceUrl", meta.sourceUrl)
                        put("headers", hObj)
                        put("availableSubtitlesJson", meta.availableSubtitlesJson)
                        put("availableQualitiesJson", meta.availableQualitiesJson)
                        put("downloadedSubtitles", subsArr)
                        put("updatedAt", meta.updatedAt)
                    }
                )
            }
            prefs.edit().putString(KEY_EPISODE_METADATA, arr.toString()).commit()
        } catch (_: Exception) {
        }
    }

    fun isWifiOnly(): Boolean {
        return settingsPrefs.getBoolean(KEY_WIFI_ONLY, false)
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        settingsPrefs.edit().putBoolean(KEY_WIFI_ONLY, wifiOnly).commit()
    }

    fun getMaxConcurrent(): Int {
        return settingsPrefs.getInt(KEY_MAX_CONCURRENT, 2).coerceIn(1, 4)
    }

    fun setMaxConcurrent(maxConcurrent: Int) {
        settingsPrefs.edit().putInt(KEY_MAX_CONCURRENT, maxConcurrent.coerceIn(1, 4)).commit()
    }

    private fun persistInternal(records: List<DownloadRecord>) {
        try {
            val arr = JSONArray()
            records.forEach { r ->
                arr.put(serializeRecordJson(r))
            }
            prefs.edit().putString(KEY_RECORDS, arr.toString()).commit()
        } catch (_: Exception) {
        }
    }

    private fun serializeRecordJson(r: DownloadRecord): JSONObject {
        val headersObj = JSONObject()
        r.headers.forEach { (k, v) -> headersObj.put(k, v) }

        return JSONObject().apply {
            put("downloadId", r.downloadId)
            put("animeId", r.animeId)
            put("animeTitle", r.animeTitle)
            put("animeCoverUrl", r.animeCoverUrl)
            put("episodeId", r.episodeId)
            put("episodeNumber", r.episodeNumber)
            put("episodeTitle", r.episodeTitle)
            put("provider", r.provider)
            put("sourceUrl", r.sourceUrl)
            put("resolvedMediaUrl", r.resolvedMediaUrl)
            put("quality", r.quality)
            put("filePath", r.filePath)
            put("tempFilePath", r.tempFilePath)
            put("subtitleFilePath", r.subtitleFilePath)
            put("selectedSubtitleLabel", r.selectedSubtitleLabel)
            put("selectedSubtitleLang", r.selectedSubtitleLang)
            put("selectedSubtitleUrl", r.selectedSubtitleUrl)
            put("status", r.status.name)
            put("downloadedBytes", r.downloadedBytes)
            put("totalBytes", r.totalBytes)
            put("totalSegments", r.totalSegments)
            put("downloadedSegments", r.downloadedSegments)
            put("speedBytesPerSec", r.speedBytesPerSec)
            put("etaSeconds", r.etaSeconds)
            put("mediaType", r.mediaType.name)
            put("headers", headersObj)
            put("subtitlesJson", r.subtitlesJson)
            put("availableSubtitlesJson", r.availableSubtitlesJson)
            put("availableQualitiesJson", r.availableQualitiesJson)
            put("selectedAudioVariantId", r.selectedAudioVariantId)
            put("selectedAudioVariantLabel", r.selectedAudioVariantLabel)
            put("selectedAudioUri", r.selectedAudioUri)
            put("etag", r.etag)
            put("lastModified", r.lastModified)
            put("errorMessage", r.errorMessage ?: "")
            put("createdAt", r.createdAt)
            put("updatedAt", r.updatedAt)
        }
    }

    private fun parseRecordJson(obj: JSONObject): DownloadRecord? {
        val id = obj.optString("downloadId")
        if (id.isBlank()) return null

        val status = try {
            DownloadState.valueOf(obj.optString("status", DownloadState.QUEUED.name))
        } catch (_: Exception) {
            DownloadState.QUEUED
        }

        val mediaType = try {
            MediaSourceType.valueOf(obj.optString("mediaType", MediaSourceType.HLS_SEGMENTED.name))
        } catch (_: Exception) {
            MediaSourceType.HLS_SEGMENTED
        }

        val headersMap = mutableMapOf<String, String>()
        val headersObj = obj.optJSONObject("headers")
        if (headersObj != null) {
            val keys = headersObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headersMap[k] = headersObj.optString(k)
            }
        }

        val err = obj.optString("errorMessage", "").takeIf { it.isNotBlank() }

        return DownloadRecord(
            downloadId = id,
            animeId = obj.optString("animeId"),
            animeTitle = obj.optString("animeTitle"),
            animeCoverUrl = obj.optString("animeCoverUrl"),
            episodeId = obj.optString("episodeId"),
            episodeNumber = obj.optString("episodeNumber"),
            episodeTitle = obj.optString("episodeTitle"),
            provider = obj.optString("provider", "ani-cli"),
            sourceUrl = obj.optString("sourceUrl"),
            resolvedMediaUrl = obj.optString("resolvedMediaUrl", obj.optString("sourceUrl")),
            quality = obj.optString("quality", "Auto"),
            filePath = obj.optString("filePath"),
            tempFilePath = obj.optString("tempFilePath"),
            subtitleFilePath = obj.optString("subtitleFilePath"),
            selectedSubtitleLabel = obj.optString("selectedSubtitleLabel", "None"),
            selectedSubtitleLang = obj.optString("selectedSubtitleLang", "none"),
            selectedSubtitleUrl = obj.optString("selectedSubtitleUrl", ""),
            status = status,
            downloadedBytes = obj.optLong("downloadedBytes", 0L),
            totalBytes = obj.optLong("totalBytes", 0L),
            totalSegments = obj.optInt("totalSegments", 0),
            downloadedSegments = obj.optInt("downloadedSegments", 0),
            speedBytesPerSec = obj.optLong("speedBytesPerSec", 0L),
            etaSeconds = obj.optLong("etaSeconds", -1L),
            mediaType = mediaType,
            headers = headersMap,
            subtitlesJson = obj.optString("subtitlesJson", "[]"),
            availableSubtitlesJson = obj.optString("availableSubtitlesJson", "[]"),
            availableQualitiesJson = obj.optString("availableQualitiesJson", "[]"),
            selectedAudioVariantId = obj.optString("selectedAudioVariantId", "sub"),
            selectedAudioVariantLabel = obj.optString("selectedAudioVariantLabel", "Sub (Original)"),
            selectedAudioUri = obj.optString("selectedAudioUri", ""),
            etag = obj.optString("etag", ""),
            lastModified = obj.optString("lastModified", ""),
            errorMessage = err,
            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
        )
    }
}
