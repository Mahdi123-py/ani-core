package com.example.data.lists

import android.content.Context
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class UserAnimeList(
    val id: String,
    val name: String,
    val isDefault: Boolean = false
)

class AnimeListManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("anicore_user_lists", Context.MODE_PRIVATE)

    companion object {
        const val DEFAULT_FAVORITES_ID = "favorites"
        @Volatile
        private var INSTANCE: AnimeListManager? = null

        fun getInstance(context: Context): AnimeListManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AnimeListManager(context).also { INSTANCE = it }
            }
        }

        fun resetForTesting() {
            synchronized(this) {
                INSTANCE = null
            }
        }
    }

    private val _listsFlow = MutableStateFlow<List<UserAnimeList>>(emptyList())
    val listsFlow: StateFlow<List<UserAnimeList>> = _listsFlow.asStateFlow()

    private val _itemsFlow = MutableStateFlow<Map<String, List<AnimeItem>>>(emptyMap())
    val itemsFlow: StateFlow<Map<String, List<AnimeItem>>> = _itemsFlow.asStateFlow()

    init {
        loadFromPrefs()
    }

    fun reloadFromPreferences() {
        loadFromPrefs()
    }

    private fun loadFromPrefs() {
        val listsJson = prefs.getString("lists_meta", null)
        val lists = mutableListOf<UserAnimeList>()
        if (listsJson != null) {
            try {
                val arr = JSONArray(listsJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    lists.add(
                        UserAnimeList(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            isDefault = obj.optBoolean("isDefault", false)
                        )
                    )
                }
            } catch (_: Exception) {}
        }

        if (lists.isEmpty()) {
            lists.add(UserAnimeList(DEFAULT_FAVORITES_ID, "Favorites", isDefault = true))
        }
        _listsFlow.value = lists

        val itemsMap = mutableMapOf<String, List<AnimeItem>>()
        lists.forEach { list ->
            val itemsJson = prefs.getString("list_items_${list.id}", null)
            val items = mutableListOf<AnimeItem>()
            if (itemsJson != null) {
                try {
                    val arr = JSONArray(itemsJson)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val aliasesJson = obj.optJSONArray("aliases")
                        val aliasesList = if (aliasesJson != null) {
                            (0 until aliasesJson.length()).mapNotNull { idx ->
                                aliasesJson.optString(idx).takeIf { it.isNotBlank() }
                            }
                        } else {
                            emptyList()
                        }
                        val restoredRatingInfo = if (obj.has("ratingValue") && obj.has("ratingScale")) {
                            com.example.data.models.AnimeRating.fromScore(
                                rawValue = obj.optDouble("ratingValue", 0.0),
                                scale = obj.optInt("ratingScale", 10),
                                source = obj.optString("ratingSource", ""),
                                voteCount = if (obj.has("ratingVotes")) obj.optInt("ratingVotes", 0).takeIf { it > 0 } else null,
                                lastUpdated = obj.optLong("ratingUpdatedAt", 0L),
                                isExternal = obj.optBoolean("ratingExternal", false)
                            )
                        } else {
                            null
                        }
                        items.add(
                            AnimeItem(
                                id = obj.getString("id"),
                                title = obj.getString("title"),
                                nativeTitle = obj.optString("nativeTitle", ""),
                                englishTitle = obj.optString("englishTitle", ""),
                                aliases = aliasesList,
                                coverUrl = obj.getString("coverUrl"),
                                rating = obj.optDouble("rating", 0.0),
                                episodesCount = obj.optInt("episodesCount", 0),
                                source = AnimeSource.fromStoredName(obj.optString("source", AnimeSource.ANIMEKO.name)),
                                year = obj.optString("year", ""),
                                description = obj.optString("description", ""),
                                numericId = obj.optString("numericId", ""),
                                ratingInfo = restoredRatingInfo
                            )
                        )
                    }
                } catch (_: Exception) {}
            }
            itemsMap[list.id] = items
        }
        _itemsFlow.value = itemsMap
    }

    private fun saveToPrefs() {
        try {
            val listsArr = JSONArray()
            _listsFlow.value.forEach { list ->
                val obj = JSONObject().apply {
                    put("id", list.id)
                    put("name", list.name)
                    put("isDefault", list.isDefault)
                }
                listsArr.put(obj)
            }
            val editor = prefs.edit()
            editor.putString("lists_meta", listsArr.toString())

            _itemsFlow.value.forEach { (listId, items) ->
                val itemsArr = JSONArray()
                items.forEach { anime ->
                    val obj = JSONObject().apply {
                        put("id", anime.id)
                        put("title", anime.title)
                        put("nativeTitle", anime.nativeTitle)
                        put("englishTitle", anime.englishTitle)
                        put("aliases", JSONArray(anime.aliases))
                        put("coverUrl", anime.coverUrl)
                        put("rating", anime.rating)
                        put("episodesCount", anime.episodesCount)
                        put("source", anime.source.name)
                        put("year", anime.year)
                        put("description", anime.description)
                        put("numericId", anime.numericId)
                        anime.ratingInfo?.takeIf { it.isValid }?.let { info ->
                            put("ratingValue", info.value)
                            put("ratingScale", info.scale)
                            put("ratingSource", info.source)
                            if (info.voteCount != null && info.voteCount > 0) put("ratingVotes", info.voteCount)
                            put("ratingUpdatedAt", info.lastUpdated)
                            put("ratingExternal", info.isExternal)
                        }
                    }
                    itemsArr.put(obj)
                }
                editor.putString("list_items_$listId", itemsArr.toString())
            }
            editor.apply()
        } catch (_: Exception) {}
    }

    fun getAnimeInList(listId: String): List<AnimeItem> {
        return _itemsFlow.value[listId] ?: emptyList()
    }

    fun getListsContainingAnime(animeId: String): List<UserAnimeList> {
        return _listsFlow.value.filter { list ->
            _itemsFlow.value[list.id]?.any { it.id == animeId } == true
        }
    }

    fun addAnimeToList(listId: String, anime: AnimeItem) {
        val current = _itemsFlow.value.toMutableMap()
        val list = (current[listId] ?: emptyList()).toMutableList()
        if (list.none { it.id == anime.id }) {
            list.add(0, anime)
            current[listId] = list
            _itemsFlow.value = current
            saveToPrefs()
        }
    }

    fun removeAnimeFromList(listId: String, animeId: String) {
        val current = _itemsFlow.value.toMutableMap()
        val list = (current[listId] ?: emptyList()).toMutableList()
        val changed = list.removeAll { it.id == animeId }
        if (changed) {
            current[listId] = list
            _itemsFlow.value = current
            saveToPrefs()
        }
    }

    fun toggleAnimeInList(listId: String, anime: AnimeItem) {
        val contains = _itemsFlow.value[listId]?.any { it.id == anime.id } == true
        if (contains) {
            removeAnimeFromList(listId, anime.id)
        } else {
            addAnimeToList(listId, anime)
        }
    }

    fun createList(name: String): UserAnimeList {
        val id = "list_${System.currentTimeMillis()}"
        val newList = UserAnimeList(id = id, name = name, isDefault = false)
        _listsFlow.value = _listsFlow.value + newList
        val current = _itemsFlow.value.toMutableMap()
        current[id] = emptyList()
        _itemsFlow.value = current
        saveToPrefs()
        return newList
    }

    fun renameList(listId: String, newName: String) {
        _listsFlow.value = _listsFlow.value.map {
            if (it.id == listId && !it.isDefault) it.copy(name = newName) else it
        }
        saveToPrefs()
    }

    fun deleteList(listId: String) {
        if (listId == DEFAULT_FAVORITES_ID) return
        _listsFlow.value = _listsFlow.value.filter { it.id != listId }
        val current = _itemsFlow.value.toMutableMap()
        current.remove(listId)
        _itemsFlow.value = current
        prefs.edit().remove("list_items_$listId").apply()
        saveToPrefs()
    }
}
