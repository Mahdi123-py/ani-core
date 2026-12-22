package com.example.translation.cache

import android.content.Context
import android.net.Uri
import com.example.data.models.SubtitleTrack
import com.example.translation.parser.SubtitleParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class TranslatedSubtitleCache(private val context: Context) {

    private val cacheDir = File(context.filesDir, "subtitles_cache").apply {
        if (!exists()) mkdirs()
    }

    private val prefs = context.getSharedPreferences("anicore_translated_subs", Context.MODE_PRIVATE)

    companion object {
        const val AI_SUBTITLE_PREFIX = "✨"
    }

    fun generateCacheKey(
        animeId: String,
        episodeNumber: String,
        originalUrl: String,
        sourceLang: String,
        targetLanguage: String
    ): String {
        val raw = "$animeId:$episodeNumber:$originalUrl:$sourceLang:$targetLanguage:v1"
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(raw.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "sub_${hex.take(16)}"
    }

    fun isCachedTranslatedFile(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("file:", ignoreCase = true)) return false
        return try {
            val path = Uri.parse(trimmed).path ?: return false
            val targetCanonical = File(path).canonicalPath
            val dirCanonical = cacheDir.canonicalPath
            targetCanonical.startsWith(dirCanonical)
        } catch (_: Exception) {
            false
        }
    }

    private fun isValidVttContent(vttContent: String): Boolean {
        if (vttContent.isBlank()) return false
        return try {
            SubtitleParser.parse(vttContent, formatHint = "WebVTT").isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    private fun isValidCachedVttFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return false
        return try {
            isValidVttContent(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            false
        }
    }

    fun getCachedTrack(
        animeId: String,
        episodeNumber: String,
        targetLanguage: String
    ): SubtitleTrack? {
        val tracks = getCachedTracksForEpisode(animeId, episodeNumber)
        return tracks.firstOrNull { it.language.equals(targetLanguage, ignoreCase = true) }
    }

    fun getCachedTracksForEpisode(animeId: String, episodeNumber: String): List<SubtitleTrack> {
        val key = "meta_${animeId}_$episodeNumber"
        val jsonStr = prefs.getString(key, null) ?: return emptyList()

        val results = mutableListOf<SubtitleTrack>()
        val validArr = JSONArray()
        var modified = false
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                if (obj == null) {
                    modified = true
                    continue
                }
                val filePath = obj.optString("filePath", "")
                val file = File(filePath)
                if (isValidCachedVttFile(file)) {
                    results.add(
                        SubtitleTrack(
                            language = obj.getString("language"),
                            label = obj.getString("label"),
                            url = Uri.fromFile(file).toString(),
                            isDefault = obj.optBoolean("isDefault", false)
                        )
                    )
                    validArr.put(obj)
                } else {
                    modified = true
                    runCatching {
                        if (file.exists()) file.delete()
                    }
                }
            }
            if (modified) {
                if (validArr.length() == 0) {
                    prefs.edit().remove(key).apply()
                } else {
                    prefs.edit().putString(key, validArr.toString()).apply()
                }
            }
        } catch (_: Exception) {
            // Corrupted metadata; clear so it cannot lock retries
            prefs.edit().remove(key).apply()
        }
        return results
    }

    fun saveTranslatedSubtitle(
        animeId: String,
        episodeNumber: String,
        originalUrl: String,
        sourceLang: String,
        targetLanguage: String,
        targetLanguageName: String,
        vttContent: String
    ): SubtitleTrack {
        if (!isValidVttContent(vttContent)) {
            throw IllegalStateException("Cannot save empty or invalid translated WebVTT subtitle.")
        }

        val key = generateCacheKey(animeId, episodeNumber, originalUrl, sourceLang, targetLanguage)
        val file = File(cacheDir, "$key.vtt")
        val tmpFile = File(cacheDir, "$key.vtt.tmp")

        try {
            tmpFile.writeText(vttContent, Charsets.UTF_8)
            if (!tmpFile.renameTo(file)) {
                if (file.exists()) file.delete()
                if (!tmpFile.renameTo(file)) {
                    file.writeText(vttContent, Charsets.UTF_8)
                    tmpFile.delete()
                }
            }
            if (!isValidCachedVttFile(file)) {
                runCatching { file.delete() }
                throw IllegalStateException("Saved translated subtitle file failed verification.")
            }
        } catch (e: Exception) {
            runCatching { tmpFile.delete() }
            throw e
        }

        val label = "$AI_SUBTITLE_PREFIX $targetLanguageName (AI)"
        val track = SubtitleTrack(
            language = targetLanguage,
            label = label,
            url = Uri.fromFile(file).toString(),
            isDefault = true
        )

        // Update metadata for this episode
        val metaKey = "meta_${animeId}_$episodeNumber"
        val existingJson = prefs.getString(metaKey, null)
        val arr = try {
            if (existingJson != null) JSONArray(existingJson) else JSONArray()
        } catch (_: Exception) {
            JSONArray()
        }

        // Remove existing item with same target language if any
        val updatedArr = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optString("language", "").equals(targetLanguage, ignoreCase = true)) {
                updatedArr.put(obj)
            }
        }

        val newObj = JSONObject().apply {
            put("language", targetLanguage)
            put("label", label)
            put("filePath", file.absolutePath)
            put("isDefault", true)
            put("timestamp", System.currentTimeMillis())
        }
        updatedArr.put(newObj)

        prefs.edit().putString(metaKey, updatedArr.toString()).apply()

        return track
    }

    fun clearCache() {
        try {
            cacheDir.listFiles()?.forEach { it.delete() }
            prefs.edit().clear().apply()
        } catch (_: Exception) {}
    }
}
