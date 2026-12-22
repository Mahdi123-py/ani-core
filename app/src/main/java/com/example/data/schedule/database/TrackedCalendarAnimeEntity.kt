package com.example.data.schedule.database

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import org.json.JSONArray

@Entity(tableName = "release_calendar_tracked")
data class TrackedCalendarAnimeEntity(
    @PrimaryKey
    val animeId: String,
    val title: String,
    val nativeTitle: String = "",
    val englishTitle: String = "",
    val aliasesJson: String = "[]",
    val coverUrl: String = "",
    val source: String = AnimeSource.ANIMEKO.name,
    val year: String = "",
    val numericId: String = "",
    val addedAtUtcMillis: Long = System.currentTimeMillis()
) {
    fun toAnimeItem(): AnimeItem {
        val parsedSource = try {
            AnimeSource.valueOf(source)
        } catch (_: Exception) {
            AnimeSource.ANIMEKO
        }
        val aliases = parseAliasesJson(aliasesJson)
        return AnimeItem(
            id = animeId,
            title = title,
            nativeTitle = nativeTitle,
            englishTitle = englishTitle,
            aliases = aliases,
            coverUrl = coverUrl,
            source = parsedSource,
            year = year,
            numericId = numericId
        )
    }

    fun mergeMissingMetadataFrom(candidate: AnimeItem): TrackedCalendarAnimeEntity {
        val mergedTitle = if (title.isBlank() && candidate.title.isNotBlank()) candidate.title else title
        val mergedNative = if (nativeTitle.isBlank() && candidate.nativeTitle.isNotBlank()) candidate.nativeTitle else nativeTitle
        val mergedEnglish = if (englishTitle.isBlank() && candidate.englishTitle.isNotBlank()) candidate.englishTitle else englishTitle
        val existingAliases = parseAliasesJson(aliasesJson)
        val mergedAliases = (existingAliases + candidate.aliases).map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val mergedCover = if (coverUrl.isBlank() && candidate.coverUrl.isNotBlank()) candidate.coverUrl else coverUrl
        val mergedYear = if (year.isBlank() && candidate.year.isNotBlank()) candidate.year else year
        val mergedNumeric = if (numericId.isBlank() && candidate.numericId.isNotBlank()) candidate.numericId else numericId

        return copy(
            title = mergedTitle,
            nativeTitle = mergedNative,
            englishTitle = mergedEnglish,
            aliasesJson = JSONArray(mergedAliases).toString(),
            coverUrl = mergedCover,
            year = mergedYear,
            numericId = mergedNumeric
        )
    }

    companion object {
        fun fromAnimeItem(
            anime: AnimeItem,
            addedAtUtcMillis: Long = System.currentTimeMillis()
        ): TrackedCalendarAnimeEntity {
            val cleanAliases = anime.aliases.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            return TrackedCalendarAnimeEntity(
                animeId = anime.id.trim(),
                title = anime.title.trim(),
                nativeTitle = anime.nativeTitle.trim(),
                englishTitle = anime.englishTitle.trim(),
                aliasesJson = JSONArray(cleanAliases).toString(),
                coverUrl = anime.coverUrl.trim(),
                source = anime.source.name,
                year = anime.year.trim(),
                numericId = anime.numericId.trim(),
                addedAtUtcMillis = addedAtUtcMillis
            )
        }

        private fun parseAliasesJson(raw: String): List<String> {
            if (raw.isBlank()) return emptyList()
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { idx ->
                    arr.optString(idx).trim().takeIf { it.isNotBlank() }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}
