package com.example.translation.validation

import com.example.translation.model.TranslatedEntry
import org.json.JSONArray
import org.json.JSONObject

sealed class ValidationResult {
    data class Success(val entries: List<TranslatedEntry>) : ValidationResult()
    data class Failure(val reason: String) : ValidationResult()
}

object TranslationValidator {

    fun validate(rawResponse: String, expectedIds: Set<Int>): ValidationResult {
        val trimmed = cleanJsonString(rawResponse)
        if (trimmed.isEmpty()) {
            return ValidationResult.Failure("Empty response received from translation provider")
        }

        // 1. Direct standard parsing attempt
        val directArray = parseToJsonArray(trimmed)
        if (directArray != null) {
            val directResult = validateJsonArray(directArray, expectedIds)
            if (directResult is ValidationResult.Success) {
                return directResult
            }
            // If the failure was a semantic issue (e.g. unexpected ID, duplicate, empty string),
            // and the array contained all or more items, this might be a definitive result.
            // But if it was missing IDs, the JSON may have been truncated or malformed, so we continue to fallbacks.
            if (directResult is ValidationResult.Failure && directResult.reason.contains("Unexpected ID")) {
                return directResult
            }
        }

        // 2. Try parsing sanitized JSON (stripping trailing commas, comments, etc.)
        val sanitized = sanitizeJson(trimmed)
        if (sanitized != trimmed) {
            val sanitizedArray = parseToJsonArray(sanitized)
            if (sanitizedArray != null) {
                val sanitizedResult = validateJsonArray(sanitizedArray, expectedIds)
                if (sanitizedResult is ValidationResult.Success) {
                    return sanitizedResult
                }
                if (sanitizedResult is ValidationResult.Failure && sanitizedResult.reason.contains("Unexpected ID")) {
                    return sanitizedResult
                }
            }
        }

        // 3. Resilient pattern-based token extraction (recovers {id, text} pairs even from corrupt/unbraced JSON)
        val extractedEntries = extractEntriesResiliently(trimmed, expectedIds)
        if (extractedEntries != null) {
            val extractedResult = validateExtractedEntries(extractedEntries, expectedIds)
            if (extractedResult is ValidationResult.Success) {
                return extractedResult
            }
            // If resilient extraction found an unexpected ID, report that
            if (extractedResult is ValidationResult.Failure && extractedResult.reason.contains("Unexpected ID")) {
                return extractedResult
            }
        }

        // 4. If direct parsing parsed some array, return its specific validation failure
        if (directArray != null) {
            return validateJsonArray(directArray, expectedIds)
        }

        // 5. If resilient extraction found some entries, return its validation failure (e.g. missing IDs)
        if (extractedEntries != null) {
            return validateExtractedEntries(extractedEntries, expectedIds)
        }

        val preview = trimmed.take(200).replace("\n", " ")
        return ValidationResult.Failure("Response could not be parsed as a valid JSON array: $preview")
    }

    private fun cleanJsonString(raw: String): String {
        var text = raw.trim()
        // Extract content within markdown code block ```json ... ``` or ``` ... ```
        val fencePattern = Regex("""```(?:json)?\s*([\s\S]*?)\s*```""", RegexOption.IGNORE_CASE)
        val match = fencePattern.find(text)
        if (match != null) {
            val content = match.groupValues[1].trim()
            if (content.isNotEmpty()) {
                text = content
            }
        } else if (text.contains("```")) {
            val afterFence = text.substringAfter("```")
            val cleanAfter = if (afterFence.startsWith("json", ignoreCase = true)) {
                afterFence.substring(4)
            } else {
                afterFence
            }
            if (cleanAfter.contains("```")) {
                text = cleanAfter.substringBeforeLast("```")
            } else {
                text = cleanAfter
            }
        }
        return text.trim()
    }

    private fun sanitizeJson(text: String): String {
        var s = text.trim()
        // Remove single-line comments // ...
        s = s.replace(Regex("""(?m)^\s*//.*$"""), "")
        // Remove trailing commas before } or ]
        s = s.replace(Regex(""",\s*([}\]])"""), "$1")
        return s.trim()
    }

    private fun parseToJsonArray(text: String): JSONArray? {
        val trimmed = text.trim()

        // 1. Direct array attempt
        if (trimmed.startsWith("[")) {
            try {
                return JSONArray(trimmed)
            } catch (_: Exception) {}
        }

        // 2. Direct object attempt
        if (trimmed.startsWith("{")) {
            try {
                val obj = JSONObject(trimmed)
                // If it's a single translation entry
                if (obj.has("id")) {
                    return JSONArray().apply { put(obj) }
                }
                val directArr = extractArrayFromObject(obj)
                if (directArr != null) return directArr
            } catch (_: Exception) {}
        }

        // 3. Substring between outermost square brackets
        val startArr = trimmed.indexOf('[')
        val endArr = trimmed.lastIndexOf(']')
        if (startArr != -1 && endArr > startArr) {
            try {
                return JSONArray(trimmed.substring(startArr, endArr + 1))
            } catch (_: Exception) {}
        }

        // 4. Substring between outermost curly braces
        val startObj = trimmed.indexOf('{')
        val endObj = trimmed.lastIndexOf('}')
        if (startObj != -1 && endObj > startObj) {
            try {
                val obj = JSONObject(trimmed.substring(startObj, endObj + 1))
                if (obj.has("id")) {
                    return JSONArray().apply { put(obj) }
                }
                val nestedArr = extractArrayFromObject(obj)
                if (nestedArr != null) return nestedArr
            } catch (_: Exception) {}
        }

        // 5. NDJSON or concatenated objects: {"id": 1, ...}\n{"id": 2, ...}
        if (trimmed.contains("{") && trimmed.contains("}")) {
            try {
                val candidateWrapped = "[" + trimmed.replace(Regex("""\}\s*\{"""), "},{") + "]"
                return JSONArray(candidateWrapped)
            } catch (_: Exception) {}
        }

        return null
    }

    private fun extractArrayFromObject(obj: JSONObject): JSONArray? {
        val prioritizedKeys = listOf(
            "targetSubtitlesToTranslate",
            "translations",
            "subtitles",
            "items",
            "cues",
            "data",
            "result",
            "results"
        )
        for (key in prioritizedKeys) {
            val arr = obj.optJSONArray(key)
            if (arr != null) return arr
        }
        val iterator = obj.keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            val arr = obj.optJSONArray(key)
            if (arr != null) return arr
        }
        return null
    }

    private fun extractIdFromObj(obj: JSONObject): Int? {
        if (obj.has("id")) {
            val optInt = obj.optInt("id", -1)
            if (optInt != -1) return optInt
            val str = obj.optString("id", "")
            return str.toIntOrNull()
        }
        return null
    }

    private fun extractTextFromObj(obj: JSONObject): String? {
        val keys = listOf("translation", "text", "translated", "translatedText")
        for (k in keys) {
            val str = obj.optString(k, "")
            if (str.isNotEmpty()) return str
        }
        return null
    }

    private fun validateJsonArray(jsonArray: JSONArray, expectedIds: Set<Int>): ValidationResult {
        val foundIds = mutableSetOf<Int>()
        val resultEntries = mutableListOf<TranslatedEntry>()

        for (i in 0 until jsonArray.length()) {
            val item = jsonArray.optJSONObject(i)
                ?: return ValidationResult.Failure("Array element at index $i is not a valid JSON object")

            val id = extractIdFromObj(item)
                ?: return ValidationResult.Failure("JSON element at index $i is missing required 'id' field")

            if (!expectedIds.contains(id)) {
                return ValidationResult.Failure("Unexpected ID $id returned by model (not in requested chunk)")
            }

            if (!foundIds.add(id)) {
                return ValidationResult.Failure("Duplicate ID $id returned in translation response")
            }

            val translation = extractTextFromObj(item)?.trim() ?: ""
            if (translation.isEmpty()) {
                return ValidationResult.Failure("Empty translation string for subtitle ID $id")
            }

            resultEntries.add(TranslatedEntry(id = id, translation = translation))
        }

        val missingIds = expectedIds - foundIds
        if (missingIds.isNotEmpty()) {
            return ValidationResult.Failure("Model omitted ${missingIds.size} requested IDs: $missingIds")
        }

        return ValidationResult.Success(resultEntries.sortedBy { it.id })
    }

    private fun extractEntriesResiliently(
        text: String,
        expectedIds: Set<Int>
    ): List<TranslatedEntry>? {
        val resultMap = mutableMapOf<Int, String>()
        val foundUnexpected = mutableListOf<Int>()

        // Pass 1: Extract all self-contained { ... } JSON objects
        val objectRegex = Regex("""\{[^{}]*\}""", RegexOption.DOT_MATCHES_ALL)
        for (m in objectRegex.findAll(text)) {
            val chunk = m.value.trim()
            try {
                val obj = JSONObject(chunk)
                val id = extractIdFromObj(obj)
                val translation = extractTextFromObj(obj)
                if (id != null && !translation.isNullOrBlank()) {
                    if (expectedIds.contains(id)) {
                        resultMap.putIfAbsent(id, translation.trim())
                    } else {
                        foundUnexpected.add(id)
                    }
                }
            } catch (_: Exception) {}
        }

        // Pass 2: For any missing expected IDs or unbraced items (e.g. "id": 696, "text": "..."), scan with flexible regex
        val remainingIds = expectedIds - resultMap.keys
        if (remainingIds.isNotEmpty() || resultMap.isEmpty()) {
            // Pattern 1: "id": 123 ... "text": "hello"
            val pattern1 = Regex(
                """(?:"id"|id)\s*:\s*"?(\d+)"?[\s\S]*?(?:"(?:text|translation|translated|translatedText)"|(?:text|translation|translated|translatedText))\s*:\s*"((?:\\.|[^"\\])*)"""",
                RegexOption.IGNORE_CASE
            )
            for (m in pattern1.findAll(text)) {
                val id = m.groupValues[1].toIntOrNull()
                val rawText = m.groupValues[2]
                val textUnescaped = unescapeJson(rawText).trim()
                if (id != null && textUnescaped.isNotEmpty()) {
                    if (expectedIds.contains(id)) {
                        resultMap.putIfAbsent(id, textUnescaped)
                    } else {
                        foundUnexpected.add(id)
                    }
                }
            }

            // Pattern 2: "text": "hello" ... "id": 123
            val pattern2 = Regex(
                """(?:"(?:text|translation|translated|translatedText)"|(?:text|translation|translated|translatedText))\s*:\s*"((?:\\.|[^"\\])*)"[\s\S]*?(?:"id"|id)\s*:\s*"?(\d+)"?""",
                RegexOption.IGNORE_CASE
            )
            for (m in pattern2.findAll(text)) {
                val rawText = m.groupValues[1]
                val id = m.groupValues[2].toIntOrNull()
                val textUnescaped = unescapeJson(rawText).trim()
                if (id != null && textUnescaped.isNotEmpty()) {
                    if (expectedIds.contains(id)) {
                        resultMap.putIfAbsent(id, textUnescaped)
                    } else {
                        foundUnexpected.add(id)
                    }
                }
            }
        }

        if (resultMap.isEmpty() && foundUnexpected.isEmpty()) {
            return null
        }

        val allEntries = resultMap.map { TranslatedEntry(it.key, it.value) }.toMutableList()
        foundUnexpected.distinct().forEach { id ->
            if (allEntries.none { it.id == id }) {
                allEntries.add(TranslatedEntry(id, "unexpected"))
            }
        }
        return allEntries
    }

    private fun validateExtractedEntries(
        rawEntries: List<TranslatedEntry>,
        expectedIds: Set<Int>
    ): ValidationResult {
        val foundIds = mutableSetOf<Int>()
        val resultEntries = mutableListOf<TranslatedEntry>()

        for (entry in rawEntries) {
            val id = entry.id
            if (!expectedIds.contains(id)) {
                return ValidationResult.Failure("Unexpected ID $id returned by model (not in requested chunk)")
            }
            if (!foundIds.add(id)) {
                return ValidationResult.Failure("Duplicate ID $id returned in translation response")
            }
            if (entry.translation.isBlank()) {
                return ValidationResult.Failure("Empty translation string for subtitle ID $id")
            }
            resultEntries.add(entry.copy(translation = entry.translation.trim()))
        }

        val missingIds = expectedIds - foundIds
        if (missingIds.isNotEmpty()) {
            return ValidationResult.Failure("Model omitted ${missingIds.size} requested IDs: $missingIds")
        }

        return ValidationResult.Success(resultEntries.sortedBy { it.id })
    }

    private fun unescapeJson(input: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '\\' && i + 1 < input.length) {
                when (val next = input[i + 1]) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append('\u000c'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 < input.length) {
                            val hex = input.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                sb.append("\\u")
                                i += 2
                            }
                        } else {
                            sb.append("\\u")
                            i += 2
                        }
                    }
                    else -> {
                        sb.append(c)
                        i++
                    }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
