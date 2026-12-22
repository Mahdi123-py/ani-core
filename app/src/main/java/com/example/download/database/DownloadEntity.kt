package com.example.download.database

import com.example.download.model.DownloadRecord
import com.example.download.model.DownloadState
import com.example.download.model.MediaSourceType
import org.json.JSONObject

data class DownloadEntity(
    val downloadId: String,
    val animeId: String,
    val animeTitle: String,
    val animeCoverUrl: String = "",
    val episodeId: String,
    val episodeNumber: String,
    val episodeTitle: String,
    val provider: String = "ani-cli",
    val sourceUrl: String = "",
    val resolvedMediaUrl: String = "",
    val quality: String = "Auto",
    val filePath: String = "",
    val tempFilePath: String = "",
    val subtitleFilePath: String = "",
    val selectedSubtitleLabel: String = "None",
    val selectedSubtitleLang: String = "none",
    val selectedSubtitleUrl: String = "",
    val status: String = DownloadState.QUEUED.name,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val totalSegments: Int = 0,
    val downloadedSegments: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val mediaType: String = MediaSourceType.HLS_SEGMENTED.name,
    val headersJson: String = "{}",
    val subtitlesJson: String = "[]",
    val etag: String = "",
    val lastModified: String = "",
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun toModel(): DownloadRecord {
        val parsedStatus = try {
            DownloadState.valueOf(status)
        } catch (_: Exception) {
            DownloadState.QUEUED
        }

        val parsedMediaType = try {
            MediaSourceType.valueOf(mediaType)
        } catch (_: Exception) {
            MediaSourceType.HLS_SEGMENTED
        }

        val headersMap = mutableMapOf<String, String>()
        try {
            val json = JSONObject(headersJson)
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headersMap[k] = json.optString(k)
            }
        } catch (_: Exception) {
        }

        return DownloadRecord(
            downloadId = downloadId,
            animeId = animeId,
            animeTitle = animeTitle,
            animeCoverUrl = animeCoverUrl,
            episodeId = episodeId,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            provider = provider,
            sourceUrl = sourceUrl,
            resolvedMediaUrl = resolvedMediaUrl,
            quality = quality,
            filePath = filePath,
            tempFilePath = tempFilePath,
            subtitleFilePath = subtitleFilePath,
            selectedSubtitleLabel = selectedSubtitleLabel,
            selectedSubtitleLang = selectedSubtitleLang,
            selectedSubtitleUrl = selectedSubtitleUrl,
            status = parsedStatus,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            totalSegments = totalSegments,
            downloadedSegments = downloadedSegments,
            speedBytesPerSec = speedBytesPerSec,
            etaSeconds = etaSeconds,
            mediaType = parsedMediaType,
            headers = headersMap,
            subtitlesJson = subtitlesJson,
            etag = etag,
            lastModified = lastModified,
            errorMessage = errorMessage,
            createdAt = createdAt,
            updatedAt = updatedAt
        )
    }

    companion object {
        fun fromModel(record: DownloadRecord): DownloadEntity {
            val headersObj = JSONObject()
            record.headers.forEach { (k, v) ->
                headersObj.put(k, v)
            }

            return DownloadEntity(
                downloadId = record.downloadId,
                animeId = record.animeId,
                animeTitle = record.animeTitle,
                animeCoverUrl = record.animeCoverUrl,
                episodeId = record.episodeId,
                episodeNumber = record.episodeNumber,
                episodeTitle = record.episodeTitle,
                provider = record.provider,
                sourceUrl = record.sourceUrl,
                resolvedMediaUrl = record.resolvedMediaUrl,
                quality = record.quality,
                filePath = record.filePath,
                tempFilePath = record.tempFilePath,
                subtitleFilePath = record.subtitleFilePath,
                selectedSubtitleLabel = record.selectedSubtitleLabel,
                selectedSubtitleLang = record.selectedSubtitleLang,
                selectedSubtitleUrl = record.selectedSubtitleUrl,
                status = record.status.name,
                downloadedBytes = record.downloadedBytes,
                totalBytes = record.totalBytes,
                totalSegments = record.totalSegments,
                downloadedSegments = record.downloadedSegments,
                speedBytesPerSec = record.speedBytesPerSec,
                etaSeconds = record.etaSeconds,
                mediaType = record.mediaType.name,
                headersJson = headersObj.toString(),
                subtitlesJson = record.subtitlesJson,
                etag = record.etag,
                lastModified = record.lastModified,
                errorMessage = record.errorMessage,
                createdAt = record.createdAt,
                updatedAt = record.updatedAt
            )
        }
    }
}
