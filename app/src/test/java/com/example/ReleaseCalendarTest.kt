package com.example

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.data.anicli.AniCliService
import com.example.data.bangumi.BangumiService
import com.example.data.lists.AnimeListManager
import com.example.data.models.AiringStatus
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.CalendarBucket
import com.example.data.models.HistoryItem
import com.example.data.models.SchedulePrecision
import com.example.data.repository.AnimeRepository
import com.example.data.schedule.AniListScheduleService
import com.example.data.schedule.ReleaseScheduleRepository
import com.example.data.schedule.ReleaseTimeCalculator
import com.example.data.schedule.ScheduleFetchResult
import com.example.ui.screens.DetailScreen
import com.example.ui.screens.ReleaseCalendarScreen
import com.example.ui.theme.AnimekoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ReleaseCalendarTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = composeTestRule.activity.applicationContext
        AnimeListManager.resetForTesting()
        ReleaseScheduleRepository.resetForTesting()
        context.deleteDatabase("anicore_app.db")
        context.getSharedPreferences("anicore_user_lists", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences(ReleaseScheduleRepository.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        AnimeListManager.resetForTesting()
        ReleaseScheduleRepository.resetForTesting()
        context.deleteDatabase("anicore_app.db")
    }

    private fun fakeOkHttpClient(handler: (okhttp3.Request) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
    }

    private fun jsonResponse(request: okhttp3.Request, code: Int, body: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()
    }

    private fun createScheduleRepo(
        client: OkHttpClient = fakeOkHttpClient { throw IOException("offline test mode") },
        clockUtcMillis: () -> Long = { System.currentTimeMillis() }
    ): ReleaseScheduleRepository {
        return ReleaseScheduleRepository(
            context = context,
            aniListService = AniListScheduleService(clientProvider = { client }),
            bangumiService = BangumiService(clientProvider = { client }),
            clockUtcMillis = clockUtcMillis
        )
    }

    @Test
    fun `countdown calculation formats days hours minutes and clamps negative values to Released`() {
        val now = 1_700_000_000_000L

        val futureTarget = now + (2 * 86_400_000L) + (5 * 3_600_000L) + (15 * 60_000L)
        val futureDisplay = ReleaseTimeCalculator.calculateCountdown(futureTarget, now)
        assertFalse(futureDisplay.isReleased)
        assertEquals(2L, futureDisplay.days)
        assertEquals(5L, futureDisplay.hours)
        assertEquals(15L, futureDisplay.minutes)
        assertEquals("2d 05h 15m", futureDisplay.compactText)

        val shortTarget = now + (14 * 60_000L) + 30_000L
        val shortDisplay = ReleaseTimeCalculator.calculateCountdown(shortTarget, now)
        assertFalse(shortDisplay.isReleased)
        assertEquals("14m 30s", shortDisplay.compactText)

        val pastDisplay = ReleaseTimeCalculator.calculateCountdown(now - 90_000L, now)
        assertTrue(pastDisplay.isReleased)
        assertEquals(0L, pastDisplay.remainingMillis)
        assertEquals("Released", pastDisplay.compactText)
    }

    @Test
    fun `UTC instant converts accurately across timezones and DST boundaries`() {
        val estNowUtc = 1741500000_000L
        val airingUtc = 1741590000_000L

        val nyTz = TimeZone.getTimeZone("America/New_York")
        val tokyoTz = TimeZone.getTimeZone("Asia/Tokyo")

        assertEquals("2025-03-09", ReleaseTimeCalculator.toLocalDateIso(estNowUtc, nyTz))
        assertEquals("2025-03-10", ReleaseTimeCalculator.toLocalDateIso(airingUtc, nyTz))
        assertEquals(1, ReleaseTimeCalculator.calendarDaysFromToday("2025-03-10", estNowUtc, nyTz))

        val countdown = ReleaseTimeCalculator.calculateCountdown(airingUtc, estNowUtc)
        assertEquals(1L, countdown.days)
        assertEquals(1L, countdown.hours)

        assertEquals("2025-03-10", ReleaseTimeCalculator.toLocalDateIso(airingUtc, tokyoTz))
        assertEquals("16:00", ReleaseTimeCalculator.formatLocalTime(airingUtc, tokyoTz))
        assertEquals("03:00", ReleaseTimeCalculator.formatLocalTime(airingUtc, nyTz))
    }

    @Test
    fun `AniListScheduleService validates matching titles and rejects unrelated candidates`() = runTest {
        val now = 1_760_000_000_000L
        val nextAirSec = (now / 1000L) + 7200L

        val matchedJson = """
            {
              "data": {
                "Page": {
                  "media": [
                    {
                      "id": 999,
                      "status": "RELEASING",
                      "episodes": 24,
                      "title": { "romaji": "Totally Wrong Show", "english": "Unrelated Anime", "native": "別のアニメ" },
                      "synonyms": [],
                      "startDate": { "year": 2024, "month": 10, "day": 1 },
                      "nextAiringEpisode": { "episode": 2, "airingAt": ${nextAirSec + 5000} },
                      "airingSchedule": { "nodes": [] }
                    },
                    {
                      "id": 171018,
                      "status": "RELEASING",
                      "episodes": 12,
                      "title": { "romaji": "Dandadan", "english": "DAN DA DAN", "native": "ダンダダン" },
                      "synonyms": ["Dandadan"],
                      "startDate": { "year": 2024, "month": 10, "day": 4 },
                      "nextAiringEpisode": { "episode": 7, "airingAt": $nextAirSec },
                      "airingSchedule": {
                        "nodes": [
                          { "episode": 6, "airingAt": ${nextAirSec - 604800} },
                          { "episode": 7, "airingAt": $nextAirSec }
                        ]
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val service = AniListScheduleService(
            clientProvider = {
                fakeOkHttpClient { req -> jsonResponse(req, 200, matchedJson) }
            }
        )

        val anime = AnimeItem(
            id = "467461",
            title = "Dandadan (胆大党)",
            nativeTitle = "ダンダダン",
            coverUrl = "https://example.com/dandadan.jpg",
            source = AnimeSource.ANIMEKO,
            year = "2024"
        )

        val result = service.fetchScheduleForAnime(anime, nowUtcMillis = now)
        assertTrue(result is ScheduleFetchResult.Success)
        val sched = (result as ScheduleFetchResult.Success).schedule
        assertEquals(SchedulePrecision.EXACT_UTC_INSTANT, sched.precision)
        assertEquals(7, sched.nextEpisodeNumber)
        assertEquals(nextAirSec * 1000L, sched.nextAiringAtUtcMillis)
        assertEquals(AiringStatus.RELEASING, sched.airingStatus)

        val wrongAnime = AnimeItem(
            id = "888",
            title = "Attack on Titan Final Season Part 3",
            coverUrl = "",
            source = AnimeSource.ANIMEKO
        )
        val mismatch = service.fetchScheduleForAnime(wrongAnime, nowUtcMillis = now)
        assertTrue(mismatch is ScheduleFetchResult.NotMatched)
    }

    @Test
    fun `Bangumi fallback returns DATE_ONLY_NO_TIME without synthesizing fake countdown timestamps`() = runTest {
        val now = 1_760_000_000_000L
        val futureIso = ReleaseTimeCalculator.toLocalDateIso(now + 2 * 86_400_000L)

        val bgmEpisodesJson = """
            {
              "data": [
                { "id": 1, "sort": 1, "airdate": "2020-01-01" },
                { "id": 2, "sort": 2, "airdate": "$futureIso" }
              ]
            }
        """.trimIndent()

        val service = BangumiService(
            clientProvider = {
                fakeOkHttpClient { req -> jsonResponse(req, 200, bgmEpisodesJson) }
            }
        )

        val res = service.getSubjectScheduleDateOnly("467461", "Sample Anime", nowUtcMillis = now)
        assertTrue(res is ScheduleFetchResult.Success)
        val schedule = (res as ScheduleFetchResult.Success).schedule
        assertEquals(SchedulePrecision.DATE_ONLY_NO_TIME, schedule.precision)
        assertEquals(null, schedule.nextAiringAtUtcMillis)
        assertEquals(futureIso, schedule.nextLocalDateIso)
        assertEquals(2, schedule.nextEpisodeNumber)
        assertEquals(CalendarBucket.UPCOMING, ReleaseTimeCalculator.classifyBucket(schedule, now))
    }

    @Test
    fun `ReleaseScheduleRepository tracks independently from Favorites Watchlists and History and persists across restart`() = runBlocking(Dispatchers.IO) {
        val now = 1_760_000_000_000L
        val nextAirSec = (now / 1000L) + 3600L

        val listManager = AnimeListManager.getInstance(context)
        val customWatchlist = listManager.createList("Weekly Watchlist")
        val favoriteOnlyAnime = AnimeItem(
            id = "fav_only_1",
            title = "Favorite Only Show",
            coverUrl = "https://example.com/fav.jpg",
            source = AnimeSource.ANIMEKO
        )
        val watchlistOnlyAnime = AnimeItem(
            id = "watch_only_2",
            title = "Watchlist Only Show",
            coverUrl = "https://example.com/watch.jpg",
            source = AnimeSource.ANIMEKO
        )
        val trackedAnime = AnimeItem(
            id = "467461",
            title = "Dandadan",
            nativeTitle = "ダンダダン",
            coverUrl = "https://example.com/dandadan.jpg",
            source = AnimeSource.ANIMEKO
        )

        // Populate Favorites & Watchlist & History BEFORE tracking anything
        listManager.addAnimeToList(AnimeListManager.DEFAULT_FAVORITES_ID, favoriteOnlyAnime)
        listManager.addAnimeToList(AnimeListManager.DEFAULT_FAVORITES_ID, trackedAnime)
        listManager.addAnimeToList(customWatchlist.id, watchlistOnlyAnime)
        listManager.addAnimeToList(customWatchlist.id, trackedAnime)

        val animeRepo = AnimeRepository(context)
        animeRepo.addToHistory(
            HistoryItem(
                animeId = trackedAnime.id,
                title = trackedAnime.title,
                coverUrl = trackedAnime.coverUrl,
                episodeNumber = "5",
                source = AnimeSource.ANIMEKO,
                positionMs = 45_000L
            )
        )

        var failNetwork = false
        val aniListSuccessJson = """
            {
              "data": {
                "Page": {
                  "media": [
                    {
                      "id": 171018,
                      "status": "RELEASING",
                      "episodes": 12,
                      "title": { "romaji": "Dandadan", "english": "Dandadan", "native": "ダンダダン" },
                      "synonyms": [],
                      "nextAiringEpisode": { "episode": 6, "airingAt": $nextAirSec },
                      "airingSchedule": { "nodes": [{ "episode": 6, "airingAt": $nextAirSec }] }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val client = fakeOkHttpClient { req ->
            if (failNetwork) throw IOException("No internet connection")
            jsonResponse(req, 200, aniListSuccessJson)
        }

        val scheduleRepo = createScheduleRepo(client = client, clockUtcMillis = { now })

        // Even though Favorites and Watchlist have entries, Release Calendar starts empty!
        assertTrue(scheduleRepo.getTrackedAnimeOnce().isEmpty())

        // Explicitly add trackedAnime (already in Favorites) -> works cleanly, prevents duplicates
        assertTrue(scheduleRepo.addToCalendar(trackedAnime))
        assertFalse(scheduleRepo.addToCalendar(trackedAnime))
        assertEquals(1, scheduleRepo.getTrackedAnimeOnce().size)
        assertEquals(trackedAnime.id, scheduleRepo.getTrackedAnimeOnce().first().anime.id)

        // Add non-favorite anime without adding it to Favorites or Watchlists
        val nonFavAnime = AnimeItem(
            id = "non_fav_99",
            title = "Non Favorite Show",
            coverUrl = "https://example.com/nonfav.jpg",
            source = AnimeSource.ANI_CLI
        )
        assertTrue(scheduleRepo.addToCalendar(nonFavAnime))
        assertEquals(2, scheduleRepo.getTrackedAnimeOnce().size)
        assertFalse(listManager.getAnimeInList(AnimeListManager.DEFAULT_FAVORITES_ID).any { it.id == nonFavAnime.id })
        assertFalse(listManager.getAnimeInList(customWatchlist.id).any { it.id == nonFavAnime.id })

        // Online fetch succeeds & offline cache preserved
        val onlineSummary = scheduleRepo.refreshTrackedSchedules(forceRefresh = true)
        assertFalse(onlineSummary.hasNetworkError)
        val cachedSchedule = scheduleRepo.schedulesFlow.value[trackedAnime.id]
        assertNotNull(cachedSchedule)
        assertEquals(6, cachedSchedule!!.nextEpisodeNumber)

        failNetwork = true
        val offlineSummary = scheduleRepo.refreshTrackedSchedules(forceRefresh = true)
        assertTrue(offlineSummary.hasNetworkError)
        assertTrue(offlineSummary.hasCachedFallback)
        assertTrue(scheduleRepo.schedulesFlow.value[trackedAnime.id]!!.isFromCache)

        // Simulate app restart WITHOUT deleting SQLite database file -> tracking persists
        ReleaseScheduleRepository.resetForTesting()
        val restartedRepo = ReleaseScheduleRepository.getInstance(context)
        val restoredEntries = restartedRepo.getTrackedAnimeOnce()
        assertEquals(2, restoredEntries.size)
        assertTrue(restoredEntries.any { it.anime.id == trackedAnime.id })
        assertTrue(restoredEntries.any { it.anime.id == nonFavAnime.id })

        // Removing from Release Calendar deletes only from calendar tracking, NOT Favorites, Watchlist, or History
        assertTrue(restartedRepo.removeFromCalendar(trackedAnime.id))
        assertEquals(1, restartedRepo.getTrackedAnimeOnce().size)
        assertEquals(2, listManager.getAnimeInList(AnimeListManager.DEFAULT_FAVORITES_ID).size)
        assertEquals(2, listManager.getAnimeInList(customWatchlist.id).size)
        assertEquals(1, animeRepo.historyFlow.value.size)
    }

    @Test
    fun `Empty ReleaseCalendarScreen shows No anime tracked yet even when Favorites and Watchlist contain anime`() {
        val listManager = AnimeListManager.getInstance(context)
        val watchlist = listManager.createList("Weekend Plan")
        val animeA = AnimeItem(id = "fav_1", title = "Favorite Anime", coverUrl = "", source = AnimeSource.ANIMEKO)
        val animeB = AnimeItem(id = "watch_1", title = "Watchlist Anime", coverUrl = "", source = AnimeSource.ANIMEKO)
        listManager.addAnimeToList(AnimeListManager.DEFAULT_FAVORITES_ID, animeA)
        listManager.addAnimeToList(watchlist.id, animeB)

        val repo = createScheduleRepo()

        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                ReleaseCalendarScreen(
                    onAnimeClick = {},
                    scheduleRepository = repo
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("calendar_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("No anime tracked yet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("calendar_empty_add_button").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithTag("calendar_section_today").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("calendar_section_upcoming").fetchSemanticsNodes().size)
    }

    @Test
    fun `DetailScreen Add to Release Calendar toggles tracking independently of Favorites and Watchlist`() {
        val listManager = AnimeListManager.getInstance(context)
        val offlineClient = fakeOkHttpClient { throw IOException("offline") }
        val scheduleRepo = createScheduleRepo(client = offlineClient)
        val animeRepo = AnimeRepository(
            context = context,
            bangumiService = BangumiService(clientProvider = { offlineClient }),
            aniCliService = AniCliService(clientProvider = { offlineClient })
        )

        val nonFavoriteAnime = AnimeItem(
            id = "detail_untracked_1",
            title = "Chainsaw Man Movie",
            coverUrl = "https://example.com/csm.jpg",
            source = AnimeSource.ANI_CLI
        )

        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                DetailScreen(
                    anime = nonFavoriteAnime,
                    repository = animeRepo,
                    scheduleRepositoryOverride = scheduleRepo,
                    onBack = {},
                    onPlayStream = { _, _, _, _ -> }
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("detail_calendar_track_button")
            .assertIsDisplayed()
            .assertTextContains("Add to Release Calendar", substring = true)

        // Add via DetailScreen
        composeTestRule.onNodeWithTag("detail_calendar_track_button").performClick()
        composeTestRule.waitUntil(5_000L) {
            composeTestRule.onAllNodes(
                hasTestTag("detail_calendar_track_button") and
                    androidx.compose.ui.test.hasText("In Release Calendar", substring = true)
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("detail_calendar_track_button")
            .assertTextContains("In Release Calendar", substring = true)
        assertTrue(runBlocking(Dispatchers.IO) { scheduleRepo.getTrackedAnimeOnce().any { it.anime.id == nonFavoriteAnime.id } })
        // Must NOT add to Favorites or any watchlist
        assertTrue(listManager.getListsContainingAnime(nonFavoriteAnime.id).isEmpty())

        // Remove via DetailScreen toggle
        composeTestRule.onNodeWithTag("detail_calendar_track_button").performClick()
        composeTestRule.waitUntil(5_000L) {
            composeTestRule.onAllNodes(
                hasTestTag("detail_calendar_track_button") and
                    androidx.compose.ui.test.hasText("Add to Release Calendar", substring = true)
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("detail_calendar_track_button")
            .assertTextContains("Add to Release Calendar", substring = true)
        assertTrue(runBlocking(Dispatchers.IO) { scheduleRepo.getTrackedAnimeOnce().none { it.anime.id == nonFavoriteAnime.id } })
    }

    @Test
    fun `ReleaseCalendarScreen Add Anime search flow adds selected anime cleanly and prevents duplicates`() {
        val searchClient = fakeOkHttpClient { req ->
            val url = req.url.toString()
            when {
                url.contains("api.bgm.tv/search/subject") -> {
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "list": [
                            {
                              "id": 467461,
                              "name": "ダンダダン",
                              "name_cn": "Dandadan",
                              "images": { "large": "https://example.com/dandadan.jpg" },
                              "rating": { "score": 8.6 },
                              "summary": "Occult action comedy",
                              "air_date": "2024-10-04"
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                }
                else -> jsonResponse(req, 404, "{}")
            }
        }

        val animeRepo = AnimeRepository(
            context = context,
            bangumiService = BangumiService(clientProvider = { searchClient }),
            aniCliService = AniCliService(clientProvider = { fakeOkHttpClient { r -> jsonResponse(r, 404, "{}") } })
        )
        val scheduleRepo = createScheduleRepo(client = fakeOkHttpClient { throw IOException("offline") })

        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                ReleaseCalendarScreen(
                    onAnimeClick = {},
                    animeRepository = animeRepo,
                    scheduleRepository = scheduleRepo
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("calendar_empty_add_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("calendar_add_anime_dialog").assertIsDisplayed()

        // Search inside the Add Anime search dialog
        composeTestRule.onNodeWithTag("search_text_input").performTextInput("Dandadan")
        composeTestRule.onNodeWithTag("search_text_input").performImeAction()

        composeTestRule.waitUntil(5_000L) {
            composeTestRule.onAllNodesWithTag("anime_card_467461").fetchSemanticsNodes().isNotEmpty()
        }

        // Tap search result to add to Release Calendar
        composeTestRule.onNodeWithTag("anime_card_467461").performClick()

        composeTestRule.waitUntil(5_000L) {
            composeTestRule.onAllNodesWithTag("calendar_item_card_467461").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithTag("calendar_item_card_467461").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithTag("calendar_add_anime_dialog").fetchSemanticsNodes().size)

        // Searching and tapping the same anime again must NOT duplicate the entry
        composeTestRule.onNodeWithTag("calendar_add_anime_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("search_text_input").performTextInput("Dandadan")
        composeTestRule.onNodeWithTag("search_text_input").performImeAction()
        composeTestRule.waitUntil(5_000L) {
            composeTestRule.onAllNodesWithTag("anime_card_467461").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("anime_card_467461").performClick()
        composeTestRule.waitForIdle()

        val dbEntries = runBlocking(Dispatchers.IO) { scheduleRepo.getTrackedAnimeOnce() }
        assertEquals(1, dbEntries.size)
        assertEquals(1, composeTestRule.onAllNodesWithTag("calendar_item_card_467461").fetchSemanticsNodes().size)
    }

    @Test
    fun `ReleaseCalendarScreen displays ONLY manually tracked anime and independent schedules without affecting Favorites or Watchlist`() {
        val utcTz = TimeZone.getTimeZone("UTC")
        val nowUtc = 1_763_114_400_000L
        val todayAiringUtc = nowUtc + 2 * 3_600_000L
        val upcomingAiringUtc = nowUtc + 2 * 86_400_000L + 3 * 3_600_000L

        val listManager = AnimeListManager.getInstance(context)
        val watchlist = listManager.createList("Seasonal")

        val untrackedFavorite = AnimeItem(
            id = "untracked_fav",
            title = "Should Never Auto Appear Fav",
            coverUrl = "https://example.com/u1.jpg",
            source = AnimeSource.ANIMEKO
        )
        val untrackedWatchlist = AnimeItem(
            id = "untracked_watch",
            title = "Should Never Auto Appear Watchlist",
            coverUrl = "https://example.com/u2.jpg",
            source = AnimeSource.ANIMEKO
        )
        listManager.addAnimeToList(AnimeListManager.DEFAULT_FAVORITES_ID, untrackedFavorite)
        listManager.addAnimeToList(watchlist.id, untrackedWatchlist)

        val todayAnime = AnimeItem(
            id = "anime_today",
            title = "Frieren: Beyond Journey's End",
            coverUrl = "https://example.com/frieren.jpg",
            source = AnimeSource.ANIMEKO
        )
        val upcomingAnime = AnimeItem(
            id = "anime_upcoming",
            title = "Solo Leveling",
            coverUrl = "https://example.com/solo.jpg",
            source = AnimeSource.ANIMEKO
        )
        val completedAnime = AnimeItem(
            id = "anime_finished",
            title = "Steins;Gate",
            coverUrl = "https://example.com/sg.jpg",
            source = AnimeSource.ANIMEKO
        )
        val dateOnlyAnime = AnimeItem(
            id = "anime_date_only",
            title = "Orb: On the Movements of the Earth",
            coverUrl = "https://example.com/orb.jpg",
            source = AnimeSource.ANIMEKO
        )

        // Also keep todayAnime in Favorites to verify removing it from calendar leaves Favorites intact
        listManager.addAnimeToList(AnimeListManager.DEFAULT_FAVORITES_ID, todayAnime)

        val seedPrefs = context.getSharedPreferences(ReleaseScheduleRepository.PREFS_NAME, Context.MODE_PRIVATE)
        val dateOnlyFutureIso = ReleaseTimeCalculator.toLocalDateIso(nowUtc + 4 * 86_400_000L, utcTz)
        val seedJson = """
            [
              {
                "animeId": "anime_today",
                "matchedTitle": "Frieren: Beyond Journey's End",
                "airingStatus": "RELEASING",
                "nextEpisodeNumber": 14,
                "nextAiringAtUtcMillis": $todayAiringUtc,
                "nextLocalDateIso": "${ReleaseTimeCalculator.toLocalDateIso(todayAiringUtc, utcTz)}",
                "precision": "EXACT_UTC_INSTANT",
                "scheduleNodes": [{"episodeNumber": 14, "airingAtUtcMillis": $todayAiringUtc, "localDateIso": "${ReleaseTimeCalculator.toLocalDateIso(todayAiringUtc, utcTz)}", "precision": "EXACT_UTC_INSTANT"}],
                "sourceName": "AniList",
                "fetchedAtUtcMillis": $nowUtc
              },
              {
                "animeId": "anime_upcoming",
                "matchedTitle": "Solo Leveling",
                "airingStatus": "RELEASING",
                "nextEpisodeNumber": 9,
                "nextAiringAtUtcMillis": $upcomingAiringUtc,
                "nextLocalDateIso": "${ReleaseTimeCalculator.toLocalDateIso(upcomingAiringUtc, utcTz)}",
                "precision": "EXACT_UTC_INSTANT",
                "scheduleNodes": [{"episodeNumber": 9, "airingAtUtcMillis": $upcomingAiringUtc, "localDateIso": "${ReleaseTimeCalculator.toLocalDateIso(upcomingAiringUtc, utcTz)}", "precision": "EXACT_UTC_INSTANT"}],
                "sourceName": "AniList",
                "fetchedAtUtcMillis": $nowUtc
              },
              {
                "animeId": "anime_finished",
                "matchedTitle": "Steins;Gate",
                "airingStatus": "FINISHED",
                "precision": "UNAVAILABLE",
                "scheduleNodes": [],
                "sourceName": "AniList",
                "fetchedAtUtcMillis": $nowUtc,
                "statusNote": "No upcoming episode information"
              },
              {
                "animeId": "anime_date_only",
                "matchedTitle": "Orb: On the Movements of the Earth",
                "airingStatus": "RELEASING",
                "nextEpisodeNumber": 8,
                "nextLocalDateIso": "$dateOnlyFutureIso",
                "precision": "DATE_ONLY_NO_TIME",
                "scheduleNodes": [{"episodeNumber": 8, "localDateIso": "$dateOnlyFutureIso", "precision": "DATE_ONLY_NO_TIME"}],
                "sourceName": "Bangumi",
                "fetchedAtUtcMillis": $nowUtc,
                "statusNote": "Exact release time unavailable"
              }
            ]
        """.trimIndent()
        seedPrefs.edit().putString("cached_release_schedules", seedJson).commit()

        val seededRepo = createScheduleRepo(clockUtcMillis = { nowUtc })
        runBlocking(Dispatchers.IO) {
            seededRepo.addToCalendar(todayAnime)
            seededRepo.addToCalendar(upcomingAnime)
            seededRepo.addToCalendar(completedAnime)
            seededRepo.addToCalendar(dateOnlyAnime)
        }

        var clickedAnime: AnimeItem? = null
        composeTestRule.setContent {
            AnimekoTheme(darkTheme = true, dynamicColor = false) {
                ReleaseCalendarScreen(
                    onAnimeClick = { clickedAnime = it },
                    scheduleRepository = seededRepo,
                    initialTimeZone = utcTz,
                    clockProvider = { nowUtc }
                )
            }
        }

        composeTestRule.waitUntil(5_000L) {
            composeTestRule.onAllNodesWithTag("calendar_section_today").fetchSemanticsNodes().isNotEmpty()
        }

        // Untracked Favorites & Watchlist entries must NOT appear
        assertEquals(0, composeTestRule.onAllNodesWithTag("calendar_item_card_untracked_fav").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("calendar_item_card_untracked_watch").fetchSemanticsNodes().size)

        // Independent schedules per tracked anime
        composeTestRule.onNodeWithTag("release_calendar_list")
            .performScrollToNode(hasTestTag("calendar_item_card_anime_today"))
        composeTestRule.onNodeWithTag("countdown_badge_anime_today")
            .assertIsDisplayed()
            .assertTextContains("in 2h 00m", substring = true)

        composeTestRule.onNodeWithTag("release_calendar_list")
            .performScrollToNode(hasTestTag("calendar_item_card_anime_upcoming"))
        composeTestRule.onNodeWithTag("countdown_badge_anime_upcoming")
            .assertIsDisplayed()
            .assertTextContains("in 2d 03h 00m", substring = true)

        composeTestRule.onNodeWithTag("release_calendar_list")
            .performScrollToNode(hasTestTag("date_only_badge_anime_date_only"))
        composeTestRule.onNodeWithTag("date_only_badge_anime_date_only")
            .assertIsDisplayed()
            .assertTextContains("Exact time unavailable", substring = true)

        composeTestRule.onNodeWithTag("release_calendar_list")
            .performScrollToNode(hasTestTag("calendar_section_unavailable"))
        composeTestRule.onNodeWithTag("calendar_section_unavailable").assertIsDisplayed()

        // Tap card -> opens anime details
        composeTestRule.onNodeWithTag("release_calendar_list")
            .performScrollToNode(hasTestTag("calendar_item_card_anime_today"))
        composeTestRule.onNodeWithTag("calendar_item_card_anime_today").performClick()
        assertEquals("anime_today", clickedAnime?.id)

        // Remove from calendar -> removed only from Release Calendar, keeping Favorites & Watchlist intact
        composeTestRule.onNodeWithTag("calendar_remove_button_anime_today").performClick()
        composeTestRule.waitUntil(5_000L) {
            composeTestRule.onAllNodesWithTag("calendar_item_card_anime_today").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(2, listManager.getAnimeInList(AnimeListManager.DEFAULT_FAVORITES_ID).size)
        assertEquals(1, listManager.getAnimeInList(watchlist.id).size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("calendar_section_today").fetchSemanticsNodes().size)
    }
}
