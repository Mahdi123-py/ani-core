package com.example.data.models

enum class ProviderLoadStatus {
    IDLE,
    LOADING,
    SUCCESS,
    NEEDS_VERIFICATION,
    EMPTY,
    ERROR,
    DISABLED
}

data class HomeCategory(
    val id: String,
    val title: String,
    val source: AnimeSource,
    val items: List<AnimeItem>,
    val sourceUrl: String? = null,
    val currentPage: Int = 1,
    val hasNextPage: Boolean = false,
    val nextPageUrl: String? = null,
    val isLoadingMore: Boolean = false,
    val loadMoreError: String? = null
)

data class MiruroCategoryLink(
    val id: String,
    val title: String,
    val url: String
)

data class MiruroHomeFeedPayload(
    val categories: List<HomeCategory>,
    val discoveredLinks: List<MiruroCategoryLink> = emptyList()
)

data class ProviderHomeState(
    val source: AnimeSource,
    val status: ProviderLoadStatus = ProviderLoadStatus.IDLE,
    val categories: List<HomeCategory> = emptyList(),
    val errorMessage: String? = null
)

/**
 * Orders Miruro Home categories from most frequently updated / highest discovery value
 * downward while preserving any additional genuinely discovered Miruro categories afterward.
 */
object MiruroHomeCategoryOrdering {
    fun categoryIdForTitle(title: String): String {
        val slug = title.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "section" }
        return "miruro:$slug"
    }

    fun canonicalRank(category: HomeCategory): Int {
        val key = "${category.id} ${category.title}".lowercase()
        return when {
            key.contains("latest episode") || key.contains("recent episode") ||
                key.contains("recently updated") || key.contains("new episode") ||
                key.contains("latest_updates") || key.contains("latest release") -> 0
            key.contains("trending") -> 1
            key.contains("top airing") || key.contains("currently airing") ||
                key.contains("airing now") || key.contains("on air") ||
                Regex("""\bairing\b""").containsMatchIn(key) -> 2
            key.contains("recently added") || key.contains("new releases") ||
                key.contains("newest") || key.contains("just added") -> 3
            key.contains("most popular") || key.contains("popular") -> 4
            key.contains("top rated") || key.contains("highest rated") ||
                key.contains("top anime") || key.contains("best rated") -> 5
            key.contains("most watched") || key.contains("most viewed") ||
                key.contains("most favorit") || key.contains("top favorit") -> 6
            key.contains("seasonal") || key.contains("this season") ||
                key.contains("current season") -> 7
            key.contains("upcoming") || key.contains("coming soon") ||
                key.contains("next season") -> 8
            key.contains("completed") || key.contains("just finished") ||
                key.contains("recently finished") || key.contains("finished airing") -> 9
            key.contains("movie") -> 10
            key.contains("ova") || key.contains("ona") || key.contains("special") -> 11
            else -> 50
        }
    }

    fun sortAndDeduplicate(categories: List<HomeCategory>): List<HomeCategory> {
        val deduped = FeaturedCarouselBuilder.deduplicateCategories(categories)
        return deduped
            .withIndex()
            .sortedWith(compareBy<IndexedValue<HomeCategory>> { canonicalRank(it.value) }.thenBy { it.index })
            .map { it.value }
    }
}

object FeaturedCarouselBuilder {
    const val MAX_FEATURED_ITEMS = 8

    /**
     * Selects featured items for the compact Home carousel using only real entries with
     * real cover artwork from Miruro (primary) and HiAnime (secondary, when enabled).
     * Animeko is intentionally excluded from the Home screen.
     */
    fun buildFeaturedItems(
        miruroCategories: List<HomeCategory>,
        hiAnimeCategories: List<HomeCategory>,
        maxItems: Int = MAX_FEATURED_ITEMS
    ): List<AnimeItem> {
        val miruroItems = flattenWithRealArtwork(miruroCategories)
        val hiAnimeItems = flattenWithRealArtwork(hiAnimeCategories)

        // Prioritize Miruro entries first, interleaving HiAnime so Miruro leads the carousel.
        return interleaveDistinct(miruroItems, hiAnimeItems, maxItems)
    }

    /**
     * Removes empty categories, duplicate titles, and categories that carry the exact
     * same set of anime IDs under a different label (preserving the first occurrence).
     */
    fun deduplicateCategories(categories: List<HomeCategory>): List<HomeCategory> {
        val result = mutableListOf<HomeCategory>()
        val seenIds = HashSet<String>()
        val seenTitles = HashSet<String>()
        val seenContentSignatures = HashSet<String>()

        for (category in categories) {
            val validItems = category.items
                .filter { it.id.isNotBlank() && it.title.isNotBlank() }
                .distinctBy { "${it.source.name}:${it.id}" }
            if (validItems.isEmpty()) continue

            val normTitle = "${category.source.name}:${category.title.trim().lowercase().replace(Regex("\\s+"), " ")}"
            val contentSig = "${category.source.name}:" +
                validItems.map { it.id }.sorted().joinToString("|")

            if (!seenIds.add(category.id)) continue
            if (!seenTitles.add(normTitle)) continue
            if (!seenContentSignatures.add(contentSig)) continue

            result.add(category.copy(items = validItems))
        }
        return result
    }

    private fun flattenWithRealArtwork(categories: List<HomeCategory>): List<AnimeItem> {
        return categories
            .flatMap { it.items }
            .filter { it.id.isNotBlank() && it.title.isNotBlank() && it.coverUrl.startsWith("http", ignoreCase = true) }
    }

    private fun interleaveDistinct(
        first: List<AnimeItem>,
        second: List<AnimeItem>,
        limit: Int
    ): List<AnimeItem> {
        val result = mutableListOf<AnimeItem>()
        val seen = HashSet<String>()
        val maxLen = maxOf(first.size, second.size)
        for (i in 0 until maxLen) {
            if (i < first.size) {
                val item = first[i]
                if (seen.add("${item.source.name}:${item.id}")) {
                    result.add(item)
                    if (result.size >= limit) return result
                }
            }
            if (i < second.size) {
                val item = second[i]
                if (seen.add("${item.source.name}:${item.id}")) {
                    result.add(item)
                    if (result.size >= limit) return result
                }
            }
        }
        return result
    }
}
