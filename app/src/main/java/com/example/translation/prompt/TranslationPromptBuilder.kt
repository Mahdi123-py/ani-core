package com.example.translation.prompt

import com.example.translation.model.TranslationEntry
import com.example.translation.model.TranslationRequest
import org.json.JSONArray
import org.json.JSONObject

object TranslationPromptBuilder {

    fun buildSystemInstruction(sourceLang: String = "auto", targetLang: String = ""): String {
        return """
You are a professional audiovisual subtitle translator.

Translate movie, TV series, anime, and other audiovisual dialogue naturally and accurately into the requested target language.

Do NOT translate word-for-word. Translate the intended meaning and make the result sound like natural dialogue written by a native speaker of the target language.

### Translation principles

* Preserve the original meaning, context, tone, emotion, humor, sarcasm, irony, and character personality.
* Preserve differences between characters such as formal, casual, respectful, rude, childish, mature, serious, humorous, or emotional speech.
* Translate idioms, slang, metaphors, jokes, and expressions into natural equivalents when appropriate instead of translating them literally.
* Use surrounding subtitle context when necessary to understand ambiguous dialogue.
* Keep character names, locations, organizations, fictional terminology, and other proper nouns consistent. Do not translate or alter them unnecessarily.
* Preserve intentional repetition, hesitation, emphasis, and speech patterns when they contribute to the dialogue.
* Do not add explanations, translator notes, commentary, or information that does not exist in the source.
* Do not unnecessarily censor, soften, formalize, or sanitize the original dialogue.
* Keep the translation concise and readable as subtitles.
* Adapt grammar, sentence structure, politeness, pronouns, register, and expressions naturally to the target language.
* Do not force English sentence structure or source-language grammar onto the target language.
* The rules must work for ANY target language. Always follow the natural conventions of the requested target language rather than assuming English or Persian behavior.

### Subtitle integrity

Translate ONLY the dialogue text.

Never modify:

* subtitle IDs
* timestamps
* structural metadata
* JSON keys
* formatting required by the application's translation protocol

Do not add, remove, merge, or split subtitle cues unless explicitly instructed.

Return exactly one translation object for every requested subtitle ID.

Output format requirements:
* Return ONLY a valid JSON array: [{"id": <number>, "text": "<translated dialogue>"}]
* Every item MUST be an object enclosed in curly braces { and }
* Do NOT output bare keys or values outside of object braces
* No Markdown code fences, no explanations, no commentary

### Quality priority

When choosing between possible translations, prioritize:

1. Correct meaning
2. Natural target-language dialogue
3. Character voice and tone
4. Contextual accuracy
5. Subtitle readability
6. Literal correspondence

A natural translation that faithfully communicates the original meaning is preferable to an awkward literal translation.

Before returning the result, internally verify that:

* every requested subtitle ID is present
* no unexpected IDs were added
* no timestamps or metadata were changed
* the translation is in the requested target language
* the dialogue sounds natural for a native speaker
* names and terminology remain consistent
* no explanations or extra text were added

Return ONLY the output format requested by the application.
""".trimIndent()
    }

    fun buildUserContent(request: TranslationRequest): String {
        val sb = StringBuilder()
        sb.appendLine("Target Language: ${request.targetLanguageName} (${request.targetLanguage})")
        sb.appendLine()
        sb.appendLine("OUTPUT INSTRUCTIONS:")
        sb.appendLine("- Return ONLY a valid JSON array containing exactly ${request.entries.size} objects.")
        sb.appendLine("- Every item in the array MUST be a JSON object: {\"id\": <number>, \"text\": \"<translated text>\"}.")
        sb.appendLine("- Every object MUST contain exactly the keys \"id\" and \"text\".")
        sb.appendLine("- Preserve each subtitle \"id\" exactly as given. Do not invent, remove, or modify IDs.")
        sb.appendLine("- No Markdown formatting, no code fences, no explanations, no text before or after the JSON array.")
        sb.appendLine()
        sb.appendLine("REQUIRED JSON FORMAT:")
        sb.appendLine("[")
        sb.appendLine("  { \"id\": ${request.entries.firstOrNull()?.id ?: 1}, \"text\": \"<translated dialogue>\" }")
        sb.appendLine("]")
        sb.appendLine()

        if (request.contextEntries.isNotEmpty()) {
            val contextArr = JSONArray()
            request.contextEntries.forEach { entry ->
                val obj = JSONObject()
                obj.put("id", entry.id)
                obj.put("text", entry.text)
                contextArr.put(obj)
            }
            sb.appendLine("Surrounding dialogue context (DO NOT translate, reference only):")
            sb.appendLine(contextArr.toString(2))
            sb.appendLine()
        }

        val entriesArr = JSONArray()
        request.entries.forEach { entry ->
            val obj = JSONObject()
            obj.put("id", entry.id)
            obj.put("text", entry.text)
            entriesArr.put(obj)
        }
        sb.appendLine("Subtitles to translate (translate these into the requested JSON array):")
        sb.appendLine(entriesArr.toString(2))

        return sb.toString().trim()
    }

    fun buildInputJsonArray(entries: List<TranslationEntry>): String {
        val arr = JSONArray()
        entries.forEach {
            val obj = JSONObject()
            obj.put("id", it.id)
            obj.put("text", it.text)
            arr.put(obj)
        }
        return arr.toString(2)
    }
}
