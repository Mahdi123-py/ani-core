package com.example.data.anicli

import java.net.URI
import java.util.regex.Pattern

/**
 * Pure-Kotlin sanitizer for provider-supplied anime descriptions/synopses.
 *
 * - Strips HTML tags (and drops `<script>` / `<style>` bodies completely).
 * - Preserves paragraph and line break structure cleanly.
 * - Decodes named, decimal numeric, and hexadecimal HTML entities.
 * - Rejects legacy placeholder strings (e.g. `"Source: Miruro (ani-cli v5.2)"`,
 *   `"Streamed via modern Miruro engine..."`) so the UI never displays boilerplate
 *   as if it were a real anime synopsis.
 */
object AnimeDescriptionSanitizer {

    private val SCRIPT_STYLE_PATTERN = Pattern.compile(
        "<(script|style)\\b[^>]*>[\\s\\S]*?</\\1>",
        Pattern.CASE_INSENSITIVE
    )
    private val COMMENT_PATTERN = Pattern.compile("<!--[\\s\\S]*?-->")
    private val BR_PATTERN = Pattern.compile("<br\\s*/?>", Pattern.CASE_INSENSITIVE)
    private val BLOCK_END_PATTERN = Pattern.compile("</(p|div|li|blockquote|h[1-6])\\s*>", Pattern.CASE_INSENSITIVE)
    private val LIST_ITEM_START_PATTERN = Pattern.compile("<li\\b[^>]*>", Pattern.CASE_INSENSITIVE)
    private val ANY_TAG_PATTERN = Pattern.compile("<[^>]+>")
    private val NUMERIC_ENTITY_PATTERN = Pattern.compile("&#(\\d+);")
    private val HEX_ENTITY_PATTERN = Pattern.compile("&#[xX]([0-9a-fA-F]+);")
    private val MULTI_SPACE_PATTERN = Pattern.compile("[ \\t\\f\\r]+")
    private val EXCESS_NEWLINES_PATTERN = Pattern.compile("\\n{3,}")
    private val META_OG_DESC_PATTERN = Pattern.compile(
        """<meta[^>]+property=["']og:description["'][^>]+content=["']([^"']*)["'][^>]*>|<meta[^>]+content=["']([^"']*)["'][^>]+property=["']og:description["'][^>]*>""",
        Pattern.CASE_INSENSITIVE
    )
    private val META_NAME_DESC_PATTERN = Pattern.compile(
        """<meta[^>]+name=["']description["'][^>]+content=["']([^"']*)["'][^>]*>|<meta[^>]+content=["']([^"']*)["'][^>]+name=["']description["'][^>]*>""",
        Pattern.CASE_INSENSITIVE
    )
    private val HIANIME_FILM_DESC_PATTERN = Pattern.compile(
        """<div[^>]*class=["'][^"']*film-description[^"']*["'][^>]*>[\s\S]*?<div[^>]*class=["'][^"']*text[^"']*["'][^>]*>([\s\S]*?)</div>""",
        Pattern.CASE_INSENSITIVE
    )

    fun isPlaceholderDescription(raw: String?): Boolean {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return true
        val lower = text.lowercase()
        return lower.startsWith("source: miruro") ||
            lower.startsWith("source: hianime") ||
            lower.startsWith("source: ani-cli") ||
            lower.startsWith("streamed via modern miruro engine") ||
            lower.startsWith("streamed via optional legacy hianime engine") ||
            lower == "n/a" ||
            lower == "none" ||
            lower == "no description available." ||
            lower == "no synopsis available."
    }

    fun clean(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        if (isPlaceholderDescription(raw)) return ""

        var text = raw.replace("\r\n", "\n").replace('\r', '\n')
        // Unescape common JSON/JS-escaped sequences when HTML snippets come from inline scripts
        if (text.contains("\\n") || text.contains("\\\"")) {
            text = text
                .replace("\\r\\n", "\n")
                .replace("\\n", "\n")
                .replace("\\r", "\n")
                .replace("\\t", " ")
                .replace("\\\"", "\"")
                .replace("\\/", "/")
        }

        text = SCRIPT_STYLE_PATTERN.matcher(text).replaceAll("")
        text = COMMENT_PATTERN.matcher(text).replaceAll("")
        text = BR_PATTERN.matcher(text).replaceAll("\n")
        text = LIST_ITEM_START_PATTERN.matcher(text).replaceAll("\n• ")
        text = BLOCK_END_PATTERN.matcher(text).replaceAll("\n\n")
        text = ANY_TAG_PATTERN.matcher(text).replaceAll("")
        text = decodeHtmlEntities(text)

        val cleanedLines = text.split('\n').map { line ->
            MULTI_SPACE_PATTERN.matcher(line).replaceAll(" ").trim()
        }
        val rejoined = cleanedLines.joinToString("\n")
        val normalized = EXCESS_NEWLINES_PATTERN.matcher(rejoined).replaceAll("\n\n").trim()

        return if (isPlaceholderDescription(normalized)) "" else normalized
    }

    fun extractFromHtml(html: String): String {
        if (html.isBlank()) return ""

        val hiMatcher = HIANIME_FILM_DESC_PATTERN.matcher(html)
        if (hiMatcher.find()) {
            val cleaned = clean(hiMatcher.group(1))
            if (cleaned.isNotBlank()) return cleaned
        }

        val ogMatcher = META_OG_DESC_PATTERN.matcher(html)
        if (ogMatcher.find()) {
            val candidate = ogMatcher.group(1) ?: ogMatcher.group(2)
            val cleaned = clean(candidate)
            if (cleaned.length >= 20 && !isGenericSiteTagline(cleaned)) return cleaned
        }

        val nameMatcher = META_NAME_DESC_PATTERN.matcher(html)
        if (nameMatcher.find()) {
            val candidate = nameMatcher.group(1) ?: nameMatcher.group(2)
            val cleaned = clean(candidate)
            if (cleaned.length >= 20 && !isGenericSiteTagline(cleaned)) return cleaned
        }

        return ""
    }

    private fun isGenericSiteTagline(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("watch anime online free") ||
            lower.contains("best site to watch anime") ||
            lower.contains("stream anime in hd")
    }

    private fun decodeHtmlEntities(input: String): String {
        if (!input.contains('&')) return input
        var out = input
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&#039;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&lsquo;", "‘")
            .replace("&rsquo;", "’")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")

        val numMatcher = NUMERIC_ENTITY_PATTERN.matcher(out)
        val numSb = StringBuffer()
        while (numMatcher.find()) {
            val code = numMatcher.group(1)?.toIntOrNull()
            val replacement = if (code != null && code in 1..0x10FFFF) {
                String(Character.toChars(code))
            } else {
                numMatcher.group(0)
            }
            numMatcher.appendReplacement(numSb, java.util.regex.Matcher.quoteReplacement(replacement))
        }
        numMatcher.appendTail(numSb)
        out = numSb.toString()

        val hexMatcher = HEX_ENTITY_PATTERN.matcher(out)
        val hexSb = StringBuffer()
        while (hexMatcher.find()) {
            val code = hexMatcher.group(1)?.toIntOrNull(16)
            val replacement = if (code != null && code in 1..0x10FFFF) {
                String(Character.toChars(code))
            } else {
                hexMatcher.group(0)
            }
            hexMatcher.appendReplacement(hexSb, java.util.regex.Matcher.quoteReplacement(replacement))
        }
        hexMatcher.appendTail(hexSb)
        out = hexSb.toString()

        // Decode &amp; last so double-encoded entities like &amp;lt; stay safe as < or &lt;
        return out.replace("&amp;", "&")
    }
}

/**
 * Resolves and validates Miruro poster URLs strictly against the page origin.
 * Never prepends Miruro's hostname blindly to already-absolute URLs, never copies
 * cookies, and rejects placeholder `data:`/`blob:`/`javascript:` URIs.
 */
object MiruroPosterUrlResolver {

    fun isPlaceholderPoster(rawUrl: String): Boolean {
        val lower = rawUrl.trim().lowercase()
        if (lower.isEmpty()) return true
        return lower.startsWith("data:") ||
            lower.startsWith("blob:") ||
            lower.startsWith("javascript:") ||
            lower.startsWith("about:") ||
            lower.contains("blank.gif") ||
            lower.contains("spacer.gif")
    }

    fun pickBestFromSrcset(srcset: String?): String {
        if (srcset.isNullOrBlank()) return ""
        val candidates = srcset.split(',').mapNotNull { part ->
            val trimmed = part.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            val tokens = trimmed.split(Regex("\\s+"))
            val url = tokens.firstOrNull().orEmpty()
            if (isPlaceholderPoster(url)) return@mapNotNull null
            val descriptor = tokens.getOrNull(1).orEmpty().lowercase()
            val weight = when {
                descriptor.endsWith("w") -> descriptor.removeSuffix("w").toDoubleOrNull() ?: 0.0
                descriptor.endsWith("x") -> (descriptor.removeSuffix("x").toDoubleOrNull() ?: 1.0) * 500.0
                else -> 1.0
            }
            url to weight
        }
        return candidates.maxByOrNull { it.second }?.first.orEmpty()
    }

    fun resolvePosterUrl(
        rawUrl: String?,
        baseUrl: String = MiruroProvider.DEFAULT_BASE_URL
    ): String {
        if (rawUrl.isNullOrBlank()) return ""
        var cleaned = rawUrl
            .trim()
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .trim('"', '\'')

        if (cleaned.contains(",") && Regex("""\s+\d+(?:\.\d+)?[wx](?:\s*,|$)""").containsMatchIn(cleaned)) {
            cleaned = pickBestFromSrcset(cleaned)
        }
        if (isPlaceholderPoster(cleaned)) return ""

        val resolved = try {
            when {
                cleaned.startsWith("//") -> "https:$cleaned"
                cleaned.startsWith("https://", ignoreCase = true) -> cleaned
                cleaned.startsWith("http://", ignoreCase = true) -> "https://" + cleaned.substring(7)
                else -> {
                    val base = URI(baseUrl.ifBlank { MiruroProvider.DEFAULT_BASE_URL })
                    base.resolve(cleaned).toString()
                }
            }
        } catch (_: Throwable) {
            return ""
        }

        val parsed = runCatching { URI(resolved) }.getOrNull() ?: return ""
        val scheme = parsed.scheme?.lowercase().orEmpty()
        val host = parsed.host?.lowercase().orEmpty()
        if ((scheme != "https" && scheme != "http") || host.isBlank()) return ""
        return if (scheme == "http") "https://" + resolved.substring(7) else resolved
    }
}
