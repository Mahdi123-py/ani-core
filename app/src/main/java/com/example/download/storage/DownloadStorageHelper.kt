package com.example.download.storage

import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.io.IOException

object DownloadStorageHelper {
    private const val ANICORE_DIR_NAME = "AniCore"

    fun sanitizeFilename(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)
    }

    fun getAnimeDownloadDirectory(context: Context, animeTitle: String): File {
        val safeAnimeDirName = sanitizeFilename(animeTitle).ifBlank { "Unknown Anime" }

        val baseDownloadsDir = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()

        val animeDir = if (baseDownloadsDir != null && (baseDownloadsDir.exists() || baseDownloadsDir.mkdirs()) && baseDownloadsDir.canWrite()) {
            File(File(baseDownloadsDir, ANICORE_DIR_NAME), safeAnimeDirName)
        } else {
            val fallbackBase = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            File(File(fallbackBase, ANICORE_DIR_NAME), safeAnimeDirName)
        }

        if (!animeDir.exists()) {
            animeDir.mkdirs()
        }
        return animeDir
    }

    fun generateVideoFile(
        context: Context,
        animeTitle: String,
        episodeNumber: String,
        extension: String,
        quality: String = "Auto",
        provider: String = "",
        audioLabel: String = ""
    ): File {
        return DownloadStorage.getDestinationFile(
            context = context,
            animeTitle = animeTitle,
            episodeNumber = episodeNumber,
            extension = extension,
            quality = quality,
            provider = provider,
            audioLabel = audioLabel
        )
    }

    fun generateSubtitleFile(
        context: Context,
        animeTitle: String,
        episodeNumber: String,
        langCode: String,
        extension: String = "vtt",
        subtitleLabel: String = ""
    ): File {
        return DownloadStorage.getSubtitleDestinationFile(context, animeTitle, episodeNumber, langCode, subtitleLabel, extension)
    }

    fun getTempFile(targetFile: File): File {
        return File(targetFile.parentFile, "${targetFile.name}.part")
    }

    fun hasAvailableBytes(targetDir: File, requiredBytes: Long): Boolean {
        return try {
            val stat = StatFs(targetDir.absolutePath)
            if (stat.blockCountLong <= 0L) return true
            val available = stat.availableBlocksLong * stat.blockSizeLong
            available > (requiredBytes + 50 * 1024 * 1024)
        } catch (_: Exception) {
            true
        }
    }

    fun isValidMediaFile(file: File, minBytes: Long = 100 * 1024): Boolean {
        if (!file.exists() || !file.isFile || file.length() < minBytes) return false
        return try {
            val headerBytes = ByteArray(minOf(file.length(), 256).toInt())
            file.inputStream().use { it.read(headerBytes) }
            val headerStr = String(headerBytes, Charsets.UTF_8).trimStart().lowercase()
            !headerStr.startsWith("<!doctype html") &&
                !headerStr.startsWith("<html") &&
                !headerStr.contains("<!doctype html") &&
                !headerStr.contains("<html") &&
                !headerStr.startsWith("{\"error\"")
        } catch (_: Exception) {
            file.length() >= minBytes
        }
    }

    /**
     * Safely finalizes a verified temporary file into [destinationFile].
     * Ensures parent directories exist, replaces any stale destination file cleanly,
     * verifies final byte length matches [tempFile], and removes [tempFile] only on success.
     */
    fun finalizeTempFile(tempFile: File, destinationFile: File): File {
        if (!tempFile.exists() || !tempFile.isFile || tempFile.length() <= 0L) {
            throw IOException("Temporary file is missing or empty: ${tempFile.absolutePath}")
        }
        val expectedLength = tempFile.length()
        destinationFile.parentFile?.mkdirs()

        val tempCanonical = runCatching { tempFile.canonicalPath }.getOrDefault(tempFile.absolutePath)
        val destCanonical = runCatching { destinationFile.canonicalPath }.getOrDefault(destinationFile.absolutePath)
        if (tempCanonical == destCanonical) {
            return destinationFile
        }

        if (destinationFile.exists()) {
            destinationFile.delete()
        }

        val moved = tempFile.renameTo(destinationFile)
        if (!moved || !destinationFile.exists() || destinationFile.length() != expectedLength) {
            tempFile.copyTo(destinationFile, overwrite = true)
            if (!destinationFile.exists() || destinationFile.length() != expectedLength) {
                throw IOException("Failed to finalize downloaded file to ${destinationFile.absolutePath}")
            }
            tempFile.delete()
        }

        return destinationFile
    }
}
