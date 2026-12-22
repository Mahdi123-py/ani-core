package com.example.translation.chunker

import com.example.translation.model.SubtitleCue
import com.example.translation.model.TranslationEntry
import com.example.translation.model.TranslationRequest

object SubtitleChunker {
    private const val DEFAULT_CHUNK_SIZE = 30

    fun createChunks(
        cues: List<SubtitleCue>,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        maxChars: Int = 2000,
        maxCues: Int = chunkSize
    ): List<TranslationRequest> {
        if (cues.isEmpty()) return emptyList()
        val effectiveSize = minOf(chunkSize, maxCues)
        val entries = cues.map { TranslationEntry(id = it.id, text = it.text) }
        val chunkedEntries = entries.chunked(effectiveSize)
        val total = chunkedEntries.size
        return chunkedEntries.mapIndexed { index, list ->
            val context = if (index > 0) chunkedEntries[index - 1].takeLast(2) else emptyList()
            TranslationRequest(
                entries = list,
                contextEntries = context,
                chunkIndex = index + 1,
                totalChunks = total,
                targetLanguage = ""
            )
        }
    }
}
