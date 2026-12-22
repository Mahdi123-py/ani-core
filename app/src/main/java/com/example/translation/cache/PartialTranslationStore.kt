package com.example.translation.cache

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

class PartialTranslationStore(private val context: Context) {

    private val partialDir = File(context.filesDir, "subtitles_partial").apply {
        if (!exists()) mkdirs()
    }

    companion object {
        private const val TAG = "PartialTranslationStore"
        const val CURRENT_VERSION = "v1"
    }

    fun getSessionFile(
        animeId: String,
        episodeNumber: String,
        subtitleHash: String,
        sourceLang: String,
        targetLanguage: String,
        version: String = CURRENT_VERSION
    ): File {
        val safeAnime = animeId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(32)
        val safeEp = episodeNumber.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(16)
        val safeHash = subtitleHash.take(16)
        val safeSource = sourceLang.ifBlank { "auto" }.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        val safeTarget = targetLanguage.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        val fileName = "part_${safeAnime}_${safeEp}_${safeHash}_${safeSource}_${safeTarget}_$version.json"
        return File(partialDir, fileName)
    }

    @Synchronized
    fun loadPartialTranslations(
        animeId: String,
        episodeNumber: String,
        subtitleHash: String,
        sourceLang: String,
        targetLanguage: String,
        version: String = CURRENT_VERSION,
        expectedTotalCues: Int? = null
    ): Map<Int, String> {
        val file = getSessionFile(animeId, episodeNumber, subtitleHash, sourceLang, targetLanguage, version)
        if (!file.exists() || file.length() == 0L) {
            return emptyMap()
        }

        return try {
            val text = file.readText(Charsets.UTF_8)
            val json = JSONObject(text)

            val savedHash = json.optString("subtitleHash", "")
            val savedSource = json.optString("sourceLanguage", "")
            val savedTarget = json.optString("targetLanguage", "")
            val savedVersion = json.optString("translationVersion", "")
            val savedTotalCues = json.optInt("totalCues", -1)

            // Validate that translation metadata strictly matches
            val expectedSource = sourceLang.ifBlank { "auto" }
            val cueCountMismatch = expectedTotalCues != null && savedTotalCues > 0 && savedTotalCues != expectedTotalCues
            if (savedHash != subtitleHash ||
                !savedSource.equals(expectedSource, ignoreCase = true) ||
                !savedTarget.equals(targetLanguage, ignoreCase = true) ||
                savedVersion != version ||
                cueCountMismatch
            ) {
                Log.w(TAG, "Partial translation metadata mismatch for $animeId ep $episodeNumber. Discarding stale data.")
                file.delete()
                return emptyMap()
            }

            val entriesObj = json.optJSONObject("completedTranslations")
            if (entriesObj == null) {
                file.delete()
                return emptyMap()
            }
            val result = mutableMapOf<Int, String>()
            val keys = entriesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = key.toIntOrNull()
                if (id != null && id > 0) {
                    val translation = entriesObj.optString(key, "")
                    if (translation.isNotBlank()) {
                        result[id] = translation
                    }
                }
            }
            Log.i(TAG, "Loaded ${result.size} completed cues from partial store for $animeId ep $episodeNumber ($targetLanguage)")
            result
        } catch (e: Exception) {
            Log.e(TAG, "Error reading partial translation file: ${e.message}", e)
            file.delete()
            emptyMap()
        }
    }

    @Synchronized
    fun savePartialTranslations(
        animeId: String,
        episodeNumber: String,
        subtitleHash: String,
        sourceLang: String,
        targetLanguage: String,
        translations: Map<Int, String>,
        totalCues: Int,
        version: String = CURRENT_VERSION
    ) {
        if (translations.isEmpty()) return
        val file = getSessionFile(animeId, episodeNumber, subtitleHash, sourceLang, targetLanguage, version)
        val tmpFile = File(partialDir, "${file.name}.tmp")

        try {
            val json = JSONObject().apply {
                put("animeId", animeId)
                put("episodeNumber", episodeNumber)
                put("subtitleHash", subtitleHash)
                put("sourceLanguage", sourceLang.ifBlank { "auto" })
                put("targetLanguage", targetLanguage)
                put("translationVersion", version)
                put("totalCues", totalCues)
                put("completedCount", translations.size)
                put("updatedAt", System.currentTimeMillis())

                val entriesObj = JSONObject()
                for ((id, text) in translations) {
                    entriesObj.put(id.toString(), text)
                }
                put("completedTranslations", entriesObj)
            }

            tmpFile.writeText(json.toString(), Charsets.UTF_8)
            if (!tmpFile.renameTo(file)) {
                file.delete()
                if (!tmpFile.renameTo(file)) {
                    file.writeText(json.toString(), Charsets.UTF_8)
                    tmpFile.delete()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving partial translation file: ${e.message}", e)
            try { tmpFile.delete() } catch (_: Exception) {}
        }
    }

    @Synchronized
    fun clearPartial(
        animeId: String,
        episodeNumber: String,
        subtitleHash: String,
        sourceLang: String,
        targetLanguage: String,
        version: String = CURRENT_VERSION
    ) {
        try {
            val file = getSessionFile(animeId, episodeNumber, subtitleHash, sourceLang, targetLanguage, version)
            if (file.exists()) {
                file.delete()
                Log.i(TAG, "Cleared partial translation store for $animeId ep $episodeNumber ($targetLanguage)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear partial translation file: ${e.message}")
        }
    }

    @Synchronized
    fun clearAll() {
        try {
            partialDir.listFiles()?.forEach { it.delete() }
        } catch (_: Exception) {}
    }
}
