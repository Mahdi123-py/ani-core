package com.example.download.storage

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.StatFs
import com.example.download.model.EpisodeLocalInventory
import java.io.File

/**
 * Storage helper for AniCore episode downloads.
 *
 * Organizes downloads into episode-specific folders with separate Videos and Subtitles directories:
 * ```
 * Downloads/
 * └── AniCore/
 *     └── <Anime Name>/
 *         ├── E1/
 *         │   ├── Videos/
 *         │   │   ├── Anime_Name_Miruro_Episode_1_720p_Sub.ts
 *         │   │   └── Anime_Name_Miruro_Episode_1_1080p_English_Dub.ts
 *         │   └── Subtitles/
 *         │       ├── Persian.vtt
 *         │       └── English.vtt
 *         └── E2/
 *             ├── Videos/
 *             └── Subtitles/
 * ```
 *
 * Legacy filenames such as `720p.ts`, `1080p.ts`, and `720p_English_Dub.ts` remain fully
 * supported for lookup and playback without moving or renaming existing files.
 */
object DownloadStorage {

    private const val DOWNLOADS_DIR = "AniCore"
    const val VIDEOS_FOLDER_NAME = "Videos"
    const val SUBTITLES_FOLDER_NAME = "Subtitles"
    private const val MIN_FREE_SPACE_BYTES = 50L * 1024L * 1024L // 50 MB buffer

    private val LANGUAGE_CODE_TO_NAME = mapOf(
        "fa" to "Persian",
        "per" to "Persian",
        "fas" to "Persian",
        "en" to "English",
        "eng" to "English",
        "es" to "Spanish",
        "spa" to "Spanish",
        "fr" to "French",
        "fre" to "French",
        "fra" to "French",
        "de" to "German",
        "ger" to "German",
        "deu" to "German",
        "ar" to "Arabic",
        "ara" to "Arabic",
        "ja" to "Japanese",
        "jpn" to "Japanese",
        "pt" to "Portuguese",
        "por" to "Portuguese",
        "ru" to "Russian",
        "rus" to "Russian",
        "it" to "Italian",
        "ita" to "Italian",
        "tr" to "Turkish",
        "tur" to "Turkish",
        "id" to "Indonesian",
        "ind" to "Indonesian",
        "ko" to "Korean",
        "kor" to "Korean",
        "zh" to "Chinese",
        "chi" to "Chinese",
        "zho" to "Chinese"
    )

    private val LANGUAGE_NAME_TO_CODE = mapOf(
        "persian" to "fa",
        "farsi" to "fa",
        "english" to "en",
        "spanish" to "es",
        "french" to "fr",
        "german" to "de",
        "arabic" to "ar",
        "japanese" to "ja",
        "portuguese" to "pt",
        "russian" to "ru",
        "italian" to "it",
        "turkish" to "tr",
        "indonesian" to "id",
        "korean" to "ko",
        "chinese" to "zh"
    )

    /**
     * Sanitizes a string to be safely used in file and directory names.
     * Prevents path traversal (e.g. "../", "/", "\0") and characters disallowed on Android / FAT32.
     */
    fun sanitizeFileName(input: String): String {
        if (input.isBlank()) return "unknown"
        val cleaned = input.replace(Regex("""[/\\?%*:|"<>'\x00-\x1F]"""), "_").trim()
        val noDots = cleaned.replace(Regex("""\.{2,}"""), "_").trim('.', ' ', '_')
        return if (noDots.isBlank()) "anime" else noDots.take(80)
    }

    /**
     * Formats an episode identifier into a canonical episode folder name such as `E1`, `E2`, `E12`, `E1.5`.
     * Normalizes leading zeros ("01" -> "E1", "1" -> "E1") so the same episode always maps to one folder.
     */
    fun formatEpisodeFolder(episodeNumber: String): String {
        val raw = episodeNumber.trim()
        if (raw.isBlank()) return "E1"

        val strippedPrefix = raw
            .replace(Regex("""^(?:episode|ep|s\d+e|e)\s*[-_:]?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { raw }

        val normalized = when {
            strippedPrefix.matches(Regex("""^\d+$""")) -> {
                strippedPrefix.trimStart('0').ifEmpty { "0" }
            }
            strippedPrefix.matches(Regex("""^\d+\.\d+$""")) -> {
                val parts = strippedPrefix.split('.', limit = 2)
                val intPart = parts[0].trimStart('0').ifEmpty { "0" }
                "$intPart.${parts[1]}"
            }
            else -> sanitizeFileName(strippedPrefix)
        }

        val safeEp = sanitizeFileName(normalized).ifBlank { "1" }
        return if (safeEp.startsWith("E", ignoreCase = true) && safeEp.drop(1).firstOrNull()?.isDigit() == true) {
            "E${safeEp.drop(1)}"
        } else {
            "E$safeEp"
        }
    }

    /**
     * Formats a video filename for the episode's `Videos/` folder, e.g. `720p.ts`, `1080p.ts`, `720p.mp4`.
     * When a dub variant qualifier is present (e.g. `720p (English Dub)`), produces `720p_English_Dub.ts`
     * so different dubbed versions never overwrite or get mistaken for one another or the subbed version.
     */
    fun formatVideoFileName(quality: String, extension: String = "mp4"): String {
        val height = EpisodeLocalInventory.extractHeight(quality)
        val dubQualifier = EpisodeLocalInventory.extractDubQualifier(quality)
        val dubSuffix = if (!dubQualifier.isNullOrBlank()) {
            "_${sanitizeFileName(dubQualifier.replace(Regex("""\s+"""), "_"))}"
        } else {
            ""
        }
        val rawQualityStem = when {
            height > 0 -> "${height}p$dubSuffix"
            else -> {
                val cleaned = quality
                    .replace("(Offline)", "", ignoreCase = true)
                    .replace("(HLS)", "", ignoreCase = true)
                    .replace("(Direct MP4)", "", ignoreCase = true)
                    .replace(Regex("""\([^()]*\bDub\)""", RegexOption.IGNORE_CASE), "")
                    .replace("best", "Auto", ignoreCase = true)
                    .trim()
                if (cleaned.isBlank() || cleaned.equals("Auto", ignoreCase = true)) {
                    "Auto$dubSuffix"
                } else {
                    "${sanitizeFileName(cleaned)}$dubSuffix"
                }
            }
        }
        val safeQuality = sanitizeFileName(rawQualityStem).ifBlank { "Auto" }
        val safeExt = sanitizeFileName(extension.trim().trimStart('.').lowercase()).ifBlank { "mp4" }
        return "$safeQuality.$safeExt"
    }

    /**
     * Converts free-form text into a clean underscore-separated filename token safe across
     * Android / FAT32 / ext4 filesystems without invalid characters or consecutive underscores.
     */
    private fun toSafeToken(raw: String, maxLen: Int = 80): String {
        val cleaned = raw
            .replace(Regex("""[/\\?%*:|"<>'\x00-\x1F—–-]+"""), "_")
            .replace(Regex("""[()\[\]{},;!@#$^&+=~`]+"""), "_")
            .replace(Regex("""\s+"""), "_")
            .replace(Regex("""\.{2,}"""), "_")
            .replace(Regex("""_+"""), "_")
            .trim('.', ' ', '_')
        return cleaned.take(maxLen).trim('_')
    }

    /**
     * Normalizes a provider label (e.g. "Miruro", "HiAnime (ani-cli)", "ani-cli") into a
     * concise, filesystem-safe provider token for filenames.
     */
    fun normalizeProviderToken(provider: String): String {
        val p = provider.trim().lowercase()
        return when {
            p.contains("miruro") -> "Miruro"
            p.contains("hianime") || p.contains("ani-cli") || p.contains("ani_cli") || p.contains("anicli") -> "HiAnime"
            p.contains("animeko") || p.contains("bangumi") -> "Animeko"
            p.isBlank() -> "Unknown"
            else -> toSafeToken(provider, maxLen = 24).ifBlank { "Unknown" }
        }
    }

    /**
     * Normalizes episode number text (e.g. "01", "Ep 12", "12.5") into a filename-safe number token.
     */
    private fun normalizeEpisodeNumberToken(episodeNumber: String): String {
        val folder = formatEpisodeFolder(episodeNumber)
        return if (folder.startsWith("E", ignoreCase = true) && folder.length > 1) {
            folder.drop(1)
        } else {
            folder
        }.ifBlank { "1" }
    }

    /**
     * Resolves a concise, filesystem-safe audio language / dub token for filenames
     * (e.g. "English_Dub", "Spanish_Latin_America_Dub", "Sub").
     */
    fun normalizeAudioFileToken(quality: String, audioLabel: String = ""): String {
        val dubFromQuality = EpisodeLocalInventory.extractDubQualifier(quality)
        val rawAudio = dubFromQuality?.takeIf { it.isNotBlank() }
            ?: audioLabel.trim()

        if (rawAudio.isBlank()) return "Sub"
        val lower = rawAudio.lowercase()
        if (lower == "sub" ||
            lower == "sub (original)" ||
            lower == "subbed" ||
            lower == "original" ||
            lower.contains("original") && lower.contains("sub")
        ) {
            return "Sub"
        }

        val cleaned = toSafeToken(rawAudio, maxLen = 40)
            .replace(Regex("""_?original_?""", RegexOption.IGNORE_CASE), "_")
            .replace(Regex("""_+"""), "_")
            .trim('_')
        if (cleaned.isBlank()) return "Sub"
        return if (cleaned.endsWith("_Dub", ignoreCase = true) ||
            cleaned.equals("Dub", ignoreCase = true) ||
            cleaned.endsWith("_Sub", ignoreCase = true) ||
            cleaned.equals("Sub", ignoreCase = true)
        ) {
            cleaned
        } else {
            "${cleaned}_Dub"
        }
    }

    /**
     * Formats a descriptive video filename containing anime title, provider, episode number,
     * video quality, and audio language / dub info:
     * `Anime_Name_Miruro_Episode_12_1080p_English_Dub.ts`
     *
     * Truncates only the anime title portion when needed so provider, episode number,
     * quality, and audio tokens are always preserved and collisions across variants cannot occur.
     */
    fun formatDescriptiveVideoFileName(
        animeTitle: String,
        provider: String,
        episodeNumber: String,
        quality: String,
        audioLabel: String = "",
        extension: String = "mp4"
    ): String {
        val height = EpisodeLocalInventory.extractHeight(quality)
        val qualityToken = when {
            height > 0 -> "${height}p"
            else -> {
                val cleaned = quality
                    .replace("(Offline)", "", ignoreCase = true)
                    .replace("(HLS)", "", ignoreCase = true)
                    .replace("(Direct MP4)", "", ignoreCase = true)
                    .replace(Regex("""\([^()]*\bDub\)""", RegexOption.IGNORE_CASE), "")
                    .replace("best", "Auto", ignoreCase = true)
                    .trim()
                if (cleaned.isBlank() || cleaned.equals("Auto", ignoreCase = true)) {
                    "Auto"
                } else {
                    toSafeToken(cleaned, maxLen = 20).ifBlank { "Auto" }
                }
            }
        }
        val providerToken = normalizeProviderToken(provider)
        val epToken = "Episode_${normalizeEpisodeNumberToken(episodeNumber)}"
        val audioToken = normalizeAudioFileToken(quality, audioLabel)
        val safeExt = sanitizeFileName(extension.trim().trimStart('.').lowercase()).ifBlank { "mp4" }

        val suffix = "_${providerToken}_${epToken}_${qualityToken}_${audioToken}"
        // Keep total filename comfortably below the 255-byte filesystem limit (reserve space for .part.meta too)
        val maxTitleLen = (180 - suffix.length - safeExt.length - 1).coerceIn(16, 80)
        val titleToken = toSafeToken(animeTitle.ifBlank { "Anime" }, maxLen = maxTitleLen).ifBlank { "Anime" }
        return "${titleToken}${suffix}.$safeExt"
    }

    /**
     * Parsed metadata extracted from either a descriptive filename
     * (`Anime_Name_Miruro_Episode_12_1080p_English_Dub`) or a legacy filename
     * (`720p`, `720p_English_Dub`, `Auto_Hindi_Dub`).
     */
    data class ParsedVideoFileMetadata(
        val qualityLabel: String,
        val height: Int,
        val dubQualifier: String? = null,
        val providerToken: String? = null,
        val episodeNumber: String? = null,
        val isLegacyName: Boolean = false
    )

    private val DESCRIPTIVE_VIDEO_REGEX = Regex(
        """^.+?_([A-Za-z0-9]+)_Episode_(\d+(?:\.\d+)?)_(\d{3,4}p|Auto|[A-Za-z0-9]+)_(.+)$""",
        RegexOption.IGNORE_CASE
    )

    fun parseVideoFileMetadata(fileNameWithoutExt: String): ParsedVideoFileMetadata? {
        val raw = fileNameWithoutExt.trim()
        if (raw.isBlank()) return null

        val descMatch = DESCRIPTIVE_VIDEO_REGEX.matchEntire(raw)
        if (descMatch != null) {
            val prov = descMatch.groupValues[1].trim()
            val ep = descMatch.groupValues[2].trim()
            val qToken = descMatch.groupValues[3].trim()
            val audioToken = descMatch.groupValues[4].trim()
            val height = Regex("""^(\d{3,4})p$""", RegexOption.IGNORE_CASE)
                .matchEntire(qToken)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val baseQuality = if (height > 0) "${height}p" else if (qToken.equals("Auto", ignoreCase = true)) "Auto" else qToken
            val lowerAudio = audioToken.lowercase()
            val dubQualifier = when {
                lowerAudio == "sub" || lowerAudio == "original" || lowerAudio.endsWith("_sub") -> null
                lowerAudio.endsWith("_dub") || lowerAudio == "dub" -> audioToken.replace('_', ' ').trim()
                else -> null
            }
            val fullQuality = if (!dubQualifier.isNullOrBlank()) "$baseQuality ($dubQualifier)" else baseQuality
            return ParsedVideoFileMetadata(
                qualityLabel = fullQuality,
                height = height,
                dubQualifier = dubQualifier,
                providerToken = prov,
                episodeNumber = ep,
                isLegacyName = false
            )
        }

        // Legacy fallback (`720p`, `1080p`, `720p_English_Dub`, `Auto_Hindi_Dub`)
        val legacyDub = Regex("""^(\d{3,4}p|Auto)_(.+_Dub)$""", RegexOption.IGNORE_CASE).matchEntire(raw)
        if (legacyDub != null) {
            val qToken = legacyDub.groupValues[1]
            val dub = legacyDub.groupValues[2].replace('_', ' ').trim()
            val h = Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE).find(qToken)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val baseQ = if (h > 0) "${h}p" else "Auto"
            return ParsedVideoFileMetadata(
                qualityLabel = "$baseQ ($dub)",
                height = h,
                dubQualifier = dub,
                isLegacyName = true
            )
        }

        val h = Regex("""^(\d{3,4})p$""", RegexOption.IGNORE_CASE).matchEntire(raw)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        if (h > 0) {
            return ParsedVideoFileMetadata(qualityLabel = "${h}p", height = h, isLegacyName = true)
        }
        if (raw.equals("Auto", ignoreCase = true)) {
            return ParsedVideoFileMetadata(qualityLabel = "Auto", height = 0, isLegacyName = true)
        }
        return null
    }

    /**
     * Formats a subtitle filename for the episode's `Subtitles/` folder, e.g. `Persian.vtt`, `English.vtt`.
     */
    fun formatSubtitleFileName(
        languageCode: String,
        subtitleLabel: String = "",
        extension: String = "vtt"
    ): String {
        val cleanedLabel = subtitleLabel
            .replace("✨", "")
            .trim()

        val baseName = when {
            cleanedLabel.isNotBlank() &&
                !cleanedLabel.equals("None", ignoreCase = true) &&
                !cleanedLabel.equals("Off", ignoreCase = true) &&
                !cleanedLabel.equals("Subtitle", ignoreCase = true) &&
                !cleanedLabel.equals("Downloaded Subtitle", ignoreCase = true) -> {
                sanitizeFileName(cleanedLabel)
            }
            else -> {
                val normCode = languageCode.trim().lowercase()
                LANGUAGE_CODE_TO_NAME[normCode]
                    ?: LANGUAGE_CODE_TO_NAME[normCode.substringBefore("-").substringBefore("_")]
                    ?: sanitizeFileName(languageCode).takeIf {
                        it.isNotBlank() && !it.equals("unknown", ignoreCase = true) && !it.equals("none", ignoreCase = true)
                    }
                    ?: "Subtitle"
            }
        }

        val rawExt = extension.trim().trimStart('.').lowercase()
        val safeExt = if (rawExt in setOf("vtt", "srt", "ass", "ssa", "ttml")) rawExt else "vtt"
        return "${sanitizeFileName(baseName).ifBlank { "Subtitle" }}.$safeExt"
    }

    /**
     * Resolves an ISO language code from a subtitle filename stem or label (e.g. "Persian" -> "fa", "English" -> "en").
     */
    fun inferLanguageCodeFromSubtitleName(nameOrLabel: String): String {
        val cleaned = nameOrLabel
            .replace("✨", "")
            .replace("(AI)", "", ignoreCase = true)
            .trim()
            .lowercase()
        LANGUAGE_NAME_TO_CODE[cleaned]?.let { return it }
        for ((langName, code) in LANGUAGE_NAME_TO_CODE) {
            if (cleaned.startsWith(langName)) return code
        }
        if (LANGUAGE_CODE_TO_NAME.containsKey(cleaned)) return cleaned
        return cleaned.takeIf { it.length in 2..3 } ?: "und"
    }

    /**
     * Resolves the user-accessible Downloads/AniCore root directory.
     */
    fun getDownloadsDirectory(context: Context): File {
        val publicDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()

        val publicAniCore = if (publicDownloads != null) File(publicDownloads, DOWNLOADS_DIR) else null
        if (publicAniCore != null && (publicAniCore.exists() || publicAniCore.mkdirs()) && publicAniCore.canWrite()) {
            return publicAniCore
        }

        val fallbackBase = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val fallbackDir = File(fallbackBase, DOWNLOADS_DIR)
        if (!fallbackDir.exists()) {
            fallbackDir.mkdirs()
        }
        return fallbackDir
    }

    /**
     * Resolves `Downloads/AniCore/<Anime Name>/`.
     */
    fun getAnimeDirectory(
        context: Context,
        animeTitle: String,
        createIfMissing: Boolean = true
    ): File {
        val baseDir = getDownloadsDirectory(context)
        val safeAnimeDirName = sanitizeFileName(animeTitle)
        val animeDir = File(baseDir, safeAnimeDirName)
        if (createIfMissing && !animeDir.exists()) {
            animeDir.mkdirs()
        }
        return animeDir
    }

    /**
     * Resolves `Downloads/AniCore/<Anime Name>/<EpisodeFolder>/` (e.g. `.../E1/`).
     */
    fun getEpisodeDirectory(
        context: Context,
        animeTitle: String,
        episodeNumber: String,
        createIfMissing: Boolean = true
    ): File {
        val animeDir = getAnimeDirectory(context, animeTitle, createIfMissing)
        val epFolder = formatEpisodeFolder(episodeNumber)
        val epDir = File(animeDir, epFolder)
        if (createIfMissing && !epDir.exists()) {
            epDir.mkdirs()
        }
        return epDir
    }

    /**
     * Resolves `Downloads/AniCore/<Anime Name>/<EpisodeFolder>/Videos/`.
     */
    fun getEpisodeVideosDirectory(
        context: Context,
        animeTitle: String,
        episodeNumber: String,
        createIfMissing: Boolean = true
    ): File {
        val epDir = getEpisodeDirectory(context, animeTitle, episodeNumber, createIfMissing)
        val videosDir = File(epDir, VIDEOS_FOLDER_NAME)
        if (createIfMissing && !videosDir.exists()) {
            videosDir.mkdirs()
        }
        return videosDir
    }

    /**
     * Resolves `Downloads/AniCore/<Anime Name>/<EpisodeFolder>/Subtitles/`.
     */
    fun getEpisodeSubtitlesDirectory(
        context: Context,
        animeTitle: String,
        episodeNumber: String,
        createIfMissing: Boolean = true
    ): File {
        val epDir = getEpisodeDirectory(context, animeTitle, episodeNumber, createIfMissing)
        val subtitlesDir = File(epDir, SUBTITLES_FOLDER_NAME)
        if (createIfMissing && !subtitlesDir.exists()) {
            subtitlesDir.mkdirs()
        }
        return subtitlesDir
    }

    /**
     * Generates a safe canonical destination file for an episode video inside the episode's `Videos` folder:
     * `Downloads/AniCore/<Anime Name>/E<ep>/Videos/<Anime>_<Provider>_Episode_<ep>_<quality>_<audio>.<ext>`
     * when [provider] or [audioLabel] is supplied (all new downloads), or `<quality>.<ext>` for legacy callers.
     */
    fun getDestinationFile(
        context: Context,
        animeTitle: String,
        episodeNumber: String,
        extension: String = "mp4",
        quality: String = "Auto",
        provider: String = "",
        audioLabel: String = ""
    ): File {
        val videosDir = getEpisodeVideosDirectory(context, animeTitle, episodeNumber, createIfMissing = true)
        val filename = if (provider.isNotBlank() || audioLabel.isNotBlank()) {
            formatDescriptiveVideoFileName(
                animeTitle = animeTitle,
                provider = provider,
                episodeNumber = episodeNumber,
                quality = quality,
                audioLabel = audioLabel,
                extension = extension
            )
        } else {
            formatVideoFileName(quality, extension)
        }
        return File(videosDir, filename)
    }

    /**
     * Generates a safe canonical destination file for a subtitle track inside the episode's `Subtitles` folder:
     * `Downloads/AniCore/<Anime Name>/E<ep>/Subtitles/<LanguageOrLabel>.<ext>`
     */
    fun getSubtitleDestinationFile(
        context: Context,
        animeTitle: String,
        episodeNumber: String,
        languageCode: String,
        subtitleLabel: String = "",
        extension: String = "vtt"
    ): File {
        val subtitlesDir = getEpisodeSubtitlesDirectory(context, animeTitle, episodeNumber, createIfMissing = true)
        val filename = formatSubtitleFileName(languageCode, subtitleLabel, extension)
        return File(subtitlesDir, filename)
    }

    /**
     * Generates a temporary `.part` file for in-progress downloads.
     * When [destinationFile] is provided, places `<destinationFile.name>.part` directly inside
     * the episode's `Videos/` folder so finalization is an atomic same-directory rename.
     */
    fun getTempFile(
        context: Context,
        downloadId: String,
        destinationFile: File? = null
    ): File {
        if (destinationFile != null) {
            val parent = destinationFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            return File(parent ?: getDownloadsDirectory(context), "${destinationFile.name}.part")
        }
        val baseDir = getDownloadsDirectory(context)
        val tempDir = File(baseDir, ".temp")
        if (!tempDir.exists()) {
            tempDir.mkdirs()
        }
        return File(tempDir, "${sanitizeFileName(downloadId)}.part")
    }

    /**
     * Returns the resume metadata sidecar file (`<tempFile.name>.meta`) associated with [tempFile].
     */
    fun getMetaFile(tempFile: File): File {
        return File(tempFile.parentFile, "${tempFile.name}.meta")
    }

    /**
     * Checks whether a file path is already inside an episode-specific `Videos` folder.
     */
    fun isInEpisodeVideosDirectory(file: File): Boolean {
        val parent = file.parentFile ?: return false
        val grandParent = parent.parentFile ?: return false
        return parent.name.equals(VIDEOS_FOLDER_NAME, ignoreCase = true) &&
            grandParent.name.startsWith("E", ignoreCase = true)
    }

    /**
     * Checks whether a file path is already inside an episode-specific `Subtitles` folder.
     */
    fun isInEpisodeSubtitlesDirectory(file: File): Boolean {
        val parent = file.parentFile ?: return false
        val grandParent = parent.parentFile ?: return false
        return parent.name.equals(SUBTITLES_FOLDER_NAME, ignoreCase = true) &&
            grandParent.name.startsWith("E", ignoreCase = true)
    }

    /**
     * Safely migrates a single file from [sourceFile] to [targetFile] without losing data.
     * - Does not overwrite a valid existing [targetFile] unless [targetFile] is empty.
     * - Copies/moves to [targetFile], verifies byte length matches, and only deletes [sourceFile]
     *   after [targetFile] is confirmed intact.
     */
    fun migrateFileSafely(sourceFile: File, targetFile: File): File? {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return if (targetFile.exists() && targetFile.isFile && targetFile.length() > 0L) targetFile else null
        }
        val sourceCanonical = runCatching { sourceFile.canonicalPath }.getOrDefault(sourceFile.absolutePath)
        val targetCanonical = runCatching { targetFile.canonicalPath }.getOrDefault(targetFile.absolutePath)
        if (sourceCanonical == targetCanonical) {
            return targetFile
        }

        val expectedLength = sourceFile.length()
        if (expectedLength <= 0L) return null

        return try {
            targetFile.parentFile?.mkdirs()

            // If targetFile already exists with a different non-empty file, avoid overwriting
            val finalTarget = if (targetFile.exists() && targetFile.length() > 0L) {
                if (targetFile.length() == expectedLength) {
                    // Exact match already migrated; remove legacy duplicate
                    sourceFile.delete()
                    cleanupEmptyDirectories(sourceFile.parentFile)
                    return targetFile
                } else {
                    // Collision with a different file at target path: disambiguate filename
                    val stem = targetFile.nameWithoutExtension
                    val ext = targetFile.extension
                    var idx = 2
                    var candidate = File(targetFile.parentFile, "${stem}_$idx.$ext")
                    while (candidate.exists() && candidate.length() != expectedLength) {
                        idx++
                        candidate = File(targetFile.parentFile, "${stem}_$idx.$ext")
                    }
                    candidate
                }
            } else {
                targetFile
            }

            if (sourceFile.renameTo(finalTarget) && finalTarget.exists() && finalTarget.length() == expectedLength) {
                cleanupEmptyDirectories(sourceFile.parentFile)
                finalTarget
            } else {
                val stagingFile = File(finalTarget.parentFile, "${finalTarget.name}.migrating.tmp")
                sourceFile.copyTo(stagingFile, overwrite = true)
                if (stagingFile.exists() && stagingFile.length() == expectedLength) {
                    if (finalTarget.exists()) finalTarget.delete()
                    if (!stagingFile.renameTo(finalTarget)) {
                        stagingFile.copyTo(finalTarget, overwrite = true)
                        stagingFile.delete()
                    }
                    if (finalTarget.exists() && finalTarget.length() == expectedLength) {
                        sourceFile.delete()
                        cleanupEmptyDirectories(sourceFile.parentFile)
                        finalTarget
                    } else {
                        null
                    }
                } else {
                    stagingFile.delete()
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Scans `Downloads/AniCore/<Anime Name>/` for any standalone legacy files matching
     * `<Anime> - S01E<ep>.<ext>` or `<Anime> - S01E<ep>.<lang>.<vtt|srt>` and migrates them
     * into `<Anime Name>/E<ep>/Videos/` and `<Anime Name>/E<ep>/Subtitles/`.
     */
    fun migrateStandaloneLegacyFiles(context: Context) {
        val root = getDownloadsDirectory(context)
        if (!root.exists() || !root.isDirectory) return

        val legacySubRegex = Regex("""^.+?\s*-\s*S\d+E([0-9]+(?:\.[0-9]+)?)\.([a-zA-Z0-9_-]+)\.(vtt|srt|ass|ssa)$""", RegexOption.IGNORE_CASE)
        val legacyVideoRegex = Regex("""^.+?\s*-\s*S\d+E([0-9]+(?:\.[0-9]+)?)\.(ts|mp4|mkv|webm)$""", RegexOption.IGNORE_CASE)

        val animeDirs = root.listFiles()?.filter { it.isDirectory && it.name != ".temp" }.orEmpty()
        for (animeDir in animeDirs) {
            val childFiles = animeDir.listFiles()?.filter { it.isFile }.orEmpty()
            for (file in childFiles) {
                val name = file.name
                val subMatch = legacySubRegex.matchEntire(name)
                if (subMatch != null) {
                    val epNum = subMatch.groupValues[1]
                    val lang = subMatch.groupValues[2]
                    val ext = subMatch.groupValues[3]
                    val targetSub = getSubtitleDestinationFile(
                        context = context,
                        animeTitle = animeDir.name,
                        episodeNumber = epNum,
                        languageCode = lang,
                        extension = ext
                    )
                    migrateFileSafely(file, targetSub)
                    continue
                }

                val vidMatch = legacyVideoRegex.matchEntire(name)
                if (vidMatch != null) {
                    val epNum = vidMatch.groupValues[1]
                    val ext = vidMatch.groupValues[2]
                    val targetVid = getDestinationFile(
                        context = context,
                        animeTitle = animeDir.name,
                        episodeNumber = epNum,
                        extension = ext,
                        quality = "Auto"
                    )
                    migrateFileSafely(file, targetVid)
                }
            }
        }
    }

    /**
     * Safely deletes the entire episode-specific directory (`Downloads/AniCore/<Anime Name>/E<ep>/`),
     * including `Videos/`, `Subtitles/`, completed files, `.part` files, `.part.meta` files, and any
     * auxiliary files inside that episode folder.
     *
     * Strictly preserves the parent `<Anime Name>/` directory and all sibling episode directories.
     */
    fun deleteEpisodeDirectory(
        context: Context,
        animeTitle: String,
        episodeNumber: String
    ): Boolean {
        if (animeTitle.isBlank() || episodeNumber.isBlank()) return false
        val downloadsRoot = getDownloadsDirectory(context)
        val animeDir = getAnimeDirectory(context, animeTitle, createIfMissing = false)
        val epDir = getEpisodeDirectory(context, animeTitle, episodeNumber, createIfMissing = false)
        if (!epDir.exists()) return true

        val rootCanonical = runCatching { downloadsRoot.canonicalPath }.getOrDefault(downloadsRoot.absolutePath)
        val animeCanonical = runCatching { animeDir.canonicalPath }.getOrDefault(animeDir.absolutePath)
        val epCanonical = runCatching { epDir.canonicalPath }.getOrDefault(epDir.absolutePath)

        // Verify epDir is strictly a direct child of animeDir inside Downloads/AniCore
        val expectedFolderName = formatEpisodeFolder(episodeNumber)
        if (!epCanonical.startsWith(rootCanonical) ||
            !epCanonical.startsWith(animeCanonical) ||
            epCanonical == animeCanonical ||
            epCanonical == rootCanonical ||
            !epDir.name.equals(expectedFolderName, ignoreCase = true)
        ) {
            return false
        }

        val deleted = epDir.deleteRecursively()
        return deleted || !epDir.exists()
    }

    /**
     * Safely deletes a file and cleans up empty child folders (`Videos/`, `Subtitles/`, `E1/`)
     * without deleting the parent `<Anime Name>/` directory.
     */
    fun deleteDownloadedFile(filePath: String): Boolean {
        if (filePath.isBlank()) return false
        val file = File(filePath)
        val parent = file.parentFile
        val deleted = if (file.exists()) file.delete() else false
        cleanupEmptyDirectories(parent)
        return deleted
    }

    fun cleanupEmptyDirectories(startDir: File?) {
        var current = startDir
        while (current != null &&
            current.isDirectory &&
            !current.name.equals(DOWNLOADS_DIR, ignoreCase = true) &&
            current.parentFile?.name?.equals(DOWNLOADS_DIR, ignoreCase = true) != true
        ) {
            val children = current.list()
            if (children != null && children.isEmpty()) {
                val nextParent = current.parentFile
                current.delete()
                current = nextParent
            } else {
                break
            }
        }
    }

    /**
     * Calculates total bytes used by downloaded anime episodes (excluding `.part`, `.tmp`, and `.meta` files).
     */
    fun calculateTotalStorageUsed(context: Context): Long {
        val root = getDownloadsDirectory(context)
        if (!root.exists()) return 0L
        return root.walkTopDown()
            .filter {
                it.isFile &&
                    !it.name.endsWith(".part", ignoreCase = true) &&
                    !it.name.endsWith(".tmp", ignoreCase = true) &&
                    !it.name.endsWith(".meta", ignoreCase = true)
            }
            .sumOf { it.length() }
    }

    /**
     * Gets available bytes on the download storage filesystem.
     */
    fun getAvailableStorageBytes(context: Context): Long {
        return try {
            val root = getDownloadsDirectory(context)
            val stat = StatFs(root.absolutePath)
            if (stat.blockCountLong <= 0L) {
                Long.MAX_VALUE
            } else {
                stat.availableBlocksLong * stat.blockSizeLong
            }
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
    }

    fun hasEnoughStorage(context: Context, requiredBytes: Long = 0L): Boolean {
        val available = getAvailableStorageBytes(context)
        return available > (requiredBytes + MIN_FREE_SPACE_BYTES)
    }

    fun scanFile(context: Context, file: File, mimeType: String = "video/mp4") {
        try {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(file.absolutePath),
                arrayOf(mimeType),
                null
            )
        } catch (_: Exception) {
        }
    }
}
