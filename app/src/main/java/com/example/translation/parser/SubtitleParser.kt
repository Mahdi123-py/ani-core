package com.example.translation.parser

import com.example.translation.model.SubtitleCue
import java.util.regex.Pattern

class SubtitleParseException(
    message: String,
    cause: Throwable? = null,
    val format: String? = null,
    val cueCount: Int = 0
) : Exception(message, cause)

object SubtitleParser {

    private val VTT_TIME_PATTERN = Pattern.compile(
        """(?:(\d{1,4}):)?(\d{1,2}):(\d{2})(?:[.,](\d{1,3}))?"""
    )

    private val ASS_TIME_PATTERN = Pattern.compile(
        """(\d+):(\d{2}):(\d{2})(?:[.,](\d{1,3}))?"""
    )

    private val HTML_TAG_PATTERN = Pattern.compile("""<[^>]+>""")

    private val ASS_TAG_PATTERN = Pattern.compile("""\{[^}]*\}""")

    fun detectFormat(rawContent: String, url: String? = null): String {
        val lowerUrl = url?.lowercase() ?: ""
        val trimmed = rawContent.removePrefix("\uFEFF").trim()

        return when {
            lowerUrl.endsWith(".ass") || lowerUrl.endsWith(".ssa") -> "ASS/SSA"
            trimmed.contains("[Events]", ignoreCase = true) || trimmed.contains("[Script Info]", ignoreCase = true) -> "ASS/SSA"
            lowerUrl.endsWith(".vtt") || trimmed.startsWith("WEBVTT", ignoreCase = true) -> "WebVTT"
            lowerUrl.endsWith(".srt") -> "SRT"
            trimmed.contains("-->") -> "SRT/VTT"
            else -> "Unknown"
        }
    }

    @Throws(SubtitleParseException::class)
    fun parse(rawContent: String, formatHint: String? = null): List<SubtitleCue> {
        val normalized = rawContent.removePrefix("\uFEFF").replace("\r\n", "\n").replace("\r", "\n").trim()
        if (normalized.isBlank()) {
            throw SubtitleParseException("Subtitle input is empty or blank.", format = formatHint ?: "Empty")
        }

        val detectedFormat = if (!formatHint.isNullOrBlank() && formatHint != "Unknown") {
            formatHint
        } else {
            detectFormat(normalized)
        }

        try {
            val cues = when {
                detectedFormat.contains("ASS", ignoreCase = true) || normalized.contains("[Events]", ignoreCase = true) -> {
                    val assCues = parseAss(normalized)
                    if (assCues.isEmpty() && normalized.contains("-->")) {
                        parseVttOrSrt(normalized)
                    } else {
                        assCues
                    }
                }
                else -> {
                    val vttCues = parseVttOrSrt(normalized)
                    if (vttCues.isEmpty() && normalized.contains("[Events]", ignoreCase = true)) {
                        parseAss(normalized)
                    } else {
                        vttCues
                    }
                }
            }

            if (cues.isEmpty()) {
                throw SubtitleParseException(
                    message = "No subtitle cues could be parsed from input (detected format: $detectedFormat, input size: ${rawContent.length} chars). Ensure the file contains valid timestamps and cue text.",
                    format = detectedFormat,
                    cueCount = 0
                )
            }

            return cues
        } catch (e: SubtitleParseException) {
            throw e
        } catch (t: Throwable) {
            throw SubtitleParseException(
                message = "Failed to parse subtitle in $detectedFormat format: ${t.localizedMessage ?: t.javaClass.simpleName}",
                cause = t,
                format = detectedFormat
            )
        }
    }

    private fun parseVttOrSrt(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val usedIds = mutableSetOf<Int>()
        val lines = content.lines()
        var index = 0
        var cueIdCounter = 1

        while (index < lines.size) {
            val line = lines[index].trim()

            if (line.isEmpty() || line.startsWith("WEBVTT") || line.startsWith("NOTE") || line.startsWith("STYLE")) {
                index++
                continue
            }

            // Check if current line or next line is a timestamp line (contains "-->")
            var timestampLine = ""
            var explicitId = -1

            if (line.contains("-->")) {
                timestampLine = line
            } else if (index + 1 < lines.size && lines[index + 1].contains("-->")) {
                explicitId = line.toIntOrNull() ?: -1
                timestampLine = lines[index + 1].trim()
                index++
            }

            if (timestampLine.contains("-->")) {
                val parts = timestampLine.split("-->")
                if (parts.size >= 2) {
                    val startStr = parts[0].trim()
                    // End str may contain cue settings: e.g. "00:00:05.000 align:start"
                    val endStr = parts[1].trim().split("\\s+".toRegex())[0]

                    val startMs = parseTimestampToMs(startStr)
                    val endMs = parseTimestampToMs(endStr)

                    index++
                    val textBuilder = StringBuilder()
                    while (index < lines.size && lines[index].trim().isNotEmpty()) {
                        val textLine = lines[index].trim()
                        if (textLine.contains("-->")) {
                            // Hit next cue without blank line
                            index--
                            break
                        }
                        if (textBuilder.isNotEmpty()) {
                            textBuilder.append("\n")
                        }
                        textBuilder.append(cleanFormattingTags(textLine))
                        index++
                    }

                    var text = textBuilder.toString().trim()
                    // Strip accidental numeric index from text if cue ID preceded timestamp without blank line
                    if (index + 1 < lines.size && lines[index].trim().toIntOrNull() != null && lines[index + 1].contains("-->")) {
                        // Handled on next iteration
                    }

                    if (text.isNotEmpty() && startMs >= 0 && endMs >= startMs) {
                        while (usedIds.contains(cueIdCounter)) {
                            cueIdCounter++
                        }
                        val cueId = if (explicitId > 0 && !usedIds.contains(explicitId)) {
                            explicitId
                        } else {
                            cueIdCounter++
                        }
                        usedIds.add(cueId)
                        cues.add(
                            SubtitleCue(
                                id = cueId,
                                startTimeMs = startMs,
                                endTimeMs = endMs,
                                text = text
                            )
                        )
                        cueIdCounter = maxOf(cueIdCounter, cueId + 1)
                    }
                }
            }
            index++
        }

        return cues
    }

    private fun parseAss(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        var inEvents = false
        var formatIndices: Map<String, Int> = emptyMap()
        var cueIdCounter = 1

        for (rawLine in content.lines()) {
            val line = rawLine.trim()
            if (line.equals("[Events]", ignoreCase = true)) {
                inEvents = true
                continue
            }
            if (inEvents && line.startsWith("[")) {
                // Moved to next section
                break
            }

            if (inEvents) {
                if (line.startsWith("Format:", ignoreCase = true)) {
                    val headers = line.substringAfter("Format:").split(",").map { it.trim().lowercase() }
                    formatIndices = headers.mapIndexed { idx, name -> name to idx }.toMap()
                } else if (line.startsWith("Dialogue:", ignoreCase = true)) {
                    val body = line.substringAfter("Dialogue:").trim()
                    val expectedFields = formatIndices.size.coerceAtLeast(10)
                    val fields = body.split(",", limit = expectedFields)

                    val startIdx = formatIndices["start"] ?: 1
                    val endIdx = formatIndices["end"] ?: 2
                    val textIdx = formatIndices["text"] ?: (fields.size - 1)

                    if (fields.size > maxOf(startIdx, endIdx, textIdx)) {
                        val startMs = parseAssTimestampToMs(fields[startIdx].trim())
                        val endMs = parseAssTimestampToMs(fields[endIdx].trim())
                        var text = fields[textIdx].trim()

                        // Remove ASS style tags like {\k...}, {\b1}, \N -> newline
                        text = ASS_TAG_PATTERN.matcher(text).replaceAll("")
                        text = text.replace("\\N", "\n").replace("\\n", "\n").trim()

                        if (text.isNotEmpty() && startMs >= 0 && endMs >= startMs) {
                            cues.add(
                                SubtitleCue(
                                    id = cueIdCounter++,
                                    startTimeMs = startMs,
                                    endTimeMs = endMs,
                                    text = text
                                )
                            )
                        }
                    }
                }
            }
        }

        return cues
    }

    private fun parseTimestampToMs(timeStr: String): Long {
        val matcher = VTT_TIME_PATTERN.matcher(timeStr)
        if (matcher.find()) {
            val hours = matcher.group(1)?.toLongOrNull() ?: 0L
            val minutes = matcher.group(2)?.toLongOrNull() ?: 0L
            val seconds = matcher.group(3)?.toLongOrNull() ?: 0L
            val rawMillis = matcher.group(4) ?: "0"
            val millis = rawMillis.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            return (hours * 3600000L) + (minutes * 60000L) + (seconds * 1000L) + millis
        }
        return -1L
    }

    private fun parseAssTimestampToMs(timeStr: String): Long {
        val matcher = ASS_TIME_PATTERN.matcher(timeStr)
        if (matcher.find()) {
            val hours = matcher.group(1)?.toLongOrNull() ?: 0L
            val minutes = matcher.group(2)?.toLongOrNull() ?: 0L
            val seconds = matcher.group(3)?.toLongOrNull() ?: 0L
            val rawCentis = matcher.group(4) ?: "0"
            val millis = rawCentis.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            return (hours * 3600000L) + (minutes * 60000L) + (seconds * 1000L) + millis
        }
        return -1L
    }

    private fun cleanFormattingTags(text: String): String {
        val withoutHtml = HTML_TAG_PATTERN.matcher(text).replaceAll("")
        return ASS_TAG_PATTERN.matcher(withoutHtml).replaceAll("").trim()
    }

    fun reconstructVtt(cues: List<SubtitleCue>, translations: Map<Int, String>): String {
        return try {
            val sb = StringBuilder()
            sb.append("WEBVTT\n\n")

            for (cue in cues) {
                val translatedText = translations[cue.id]?.takeIf { it.isNotBlank() } ?: cue.text
                val safeStart = cue.startTimeMs.coerceAtLeast(0L)
                val safeEnd = maxOf(cue.endTimeMs, safeStart + 100L)
                sb.append(cue.id).append("\n")
                sb.append(formatVttTimestamp(safeStart))
                    .append(" --> ")
                    .append(formatVttTimestamp(safeEnd))
                    .append("\n")
                sb.append(translatedText).append("\n\n")
            }

            sb.toString()
        } catch (_: Exception) {
            // Fallback to minimal valid WebVTT
            "WEBVTT\n\n"
        }
    }

    private fun formatVttTimestamp(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val totalSec = safeMs / 1000L
        val millis = safeMs % 1000L
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L

        return String.format(
            java.util.Locale.US,
            "%02d:%02d:%02d.%03d",
            hours,
            minutes,
            seconds,
            millis
        )
    }
}
