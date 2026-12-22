package com.example.data.anicli

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.HomeCategory
import com.example.data.models.MiruroCategoryLink
import com.example.data.models.MiruroHomeCategoryOrdering
import com.example.data.models.ProviderLoadStatus
import com.example.data.repository.AnimeRepository
import com.example.ui.screens.HomeFeedViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MiruroHomeCategoriesTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Dispatchers.setMain(testDispatcher)
        GlobalVerificationManager.resetForTesting()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun buildResponseFromExtraction_preservesHomeSectionsEvenWhenItemsMarkerPresent() {
        val rawHtml = "<html><body><script>window.__data={items:[{id:'x'}]};</script></body></html>"
        val extraction = MiruroPageExtraction(
            url = "https://miruro.cx/",
            title = "Miruro",
            readyState = "complete",
            isChallenge = false,
            hasItemsMarker = true,
            hasZeroResultsText = false,
            html = rawHtml,
            domItems = emptyList(),
            homeSections = listOf(
                MiruroDomHomeSection(
                    title = "Latest Episodes",
                    items = listOf(
                        MiruroDomSearchEntry("101", "Frieren", "https://cdn.example/f.jpg", rating = 9.1, episodes = 28, year = "2023"),
                        MiruroDomSearchEntry("102", "Dungeon Meshi", "https://cdn.example/d.jpg", rating = 8.6, episodes = 24, year = "2024")
                    ),
                    viewAllUrl = "https://miruro.cx/latest-episodes"
                ),
                MiruroDomHomeSection(
                    title = "Trending",
                    items = listOf(
                        MiruroDomSearchEntry("201", "Solo Leveling", "https://cdn.example/s.jpg"),
                        MiruroDomSearchEntry("202", "Kaiju No. 8", "https://cdn.example/k.jpg")
                    ),
                    viewAllUrl = "https://miruro.cx/trending"
                )
            ),
            categoryLinks = listOf(
                MiruroCategoryLinkEntry("Top Rated", "https://miruro.cx/top-rated"),
                MiruroCategoryLinkEntry("Blocked", "https://evil.example/top-rated")
            )
        )

        val response = MiruroGeckoManager.buildResponseFromExtraction(extraction, "https://miruro.cx/")
        assertEquals(200, response.httpCode)
        assertTrue(response.contentType.orEmpty().contains("application/json"))

        val json = JSONObject(response.body)
        assertTrue(json.getBoolean("isHomePage"))
        assertEquals(2, json.getJSONArray("homeSections").length())
        // Foreign link must be filtered out
        assertEquals(1, json.getJSONArray("categoryLinks").length())
        assertEquals("https://miruro.cx/top-rated", json.getJSONArray("categoryLinks").getJSONObject(0).getString("url"))
        assertTrue(json.getString("html").contains("items:["))
    }

    @Test
    fun isAllowedMiruroBridgeUrl_allowsKnownCategoryRoutesAndRejectsUnsafePaths() {
        val allowed = listOf(
            "https://miruro.cx/",
            "https://miruro.cx/trending",
            "https://miruro.cx/popular",
            "https://miruro.cx/top-rated",
            "https://miruro.cx/latest-episodes",
            "https://miruro.cx/upcoming",
            "https://miruro.cx/completed",
            "https://miruro.cx/movies",
            "https://miruro.cx/seasonal",
            "https://miruro.cx/ova",
            "https://miruro.cx/ona",
            "https://miruro.cx/specials",
            "https://miruro.cx/browse?sort=score&page=2",
            "https://miruro.cx/anime/154587",
            "https://miruro.cx/info/154587",
            "https://miruro.cx/title/frieren",
            "https://www.miruro.cx/watch/one-piece/x?ep=1"
        )
        allowed.forEach { url ->
            assertTrue("Expected allowed: $url", MiruroGeckoManager.isAllowedMiruroBridgeUrl(url))
        }

        val rejected = listOf(
            "http://miruro.cx/trending",
            "https://miruro.cx/other/path",
            "https://miruro.cx/cdn-cgi/l/email-protection",
            "https://miruro.cx.evil.com/trending",
            "https://evil.example/popular",
            "javascript:alert(1)",
            "file:///etc/passwd"
        )
        rejected.forEach { url ->
            assertFalse("Expected rejected: $url", MiruroGeckoManager.isAllowedMiruroBridgeUrl(url))
        }
    }

    @Test
    fun parseHomeFeedResponse_mergesStructuredArraysWithDomOrdersCanonicallyAndDeduplicates() {
        val ssrHtml = """
            <script>
            window.__DATA__ = {
              topRated: [
                { id: "tr1", external_ids: { anilist: [154587], mal: [52991] }, title: { english: "Frieren" }, coverImage: { large: "https://cdn.example/frieren.jpg" }, description: "<b>An elf mage</b> travels north.", averageScore: 93, episodes: 28, seasonYear: 2023 },
                { id: "tr2", external_ids: { anilist: [5114] }, title: { english: "FMAB" }, coverImage: { large: "https://cdn.example/fmab.jpg" }, description: "Two brothers seek the stone.", averageScore: 91, episodes: 64, seasonYear: 2009 }
              ],
              movies: [
                { id: "mv1", title: { english: "Your Name" }, poster: "https://cdn.example/yn.jpg", score: 8.8, episodes: 1, year: 2016 },
                { id: "mv2", title: { english: "Spirited Away" }, poster: "https://cdn.example/sa.jpg", score: 8.9, episodes: 1, year: 2001 }
              ],
              popular: [
                { id: "mv1", title: { english: "Your Name" }, poster: "https://cdn.example/yn.jpg" },
                { id: "mv2", title: { english: "Spirited Away" }, poster: "https://cdn.example/sa.jpg" }
              ]
            };
            </script>
        """.trimIndent()

        val payloadJson = JSONObject()
            .put("isHomePage", true)
            .put(
                "homeSections",
                org.json.JSONArray()
                    .put(
                        JSONObject()
                            .put("title", "Top Rated")
                            .put("viewAllUrl", "https://miruro.cx/top-rated")
                            .put(
                                "items",
                                org.json.JSONArray()
                                    .put(JSONObject().put("id", "tr1").put("title", "Frieren").put("poster", "https://cdn.example/frieren.jpg"))
                                    .put(JSONObject().put("id", "tr2").put("title", "FMAB").put("poster", "https://cdn.example/fmab.jpg"))
                            )
                    )
                    .put(
                        JSONObject()
                            .put("title", "Latest Episodes")
                            .put("viewAllUrl", "https://miruro.cx/latest-episodes")
                            .put(
                                "items",
                                org.json.JSONArray()
                                    .put(JSONObject().put("id", "le1").put("title", "One Piece").put("poster", "https://cdn.example/op.jpg"))
                                    .put(JSONObject().put("id", "le2").put("title", "Bleach").put("poster", "https://cdn.example/bl.jpg"))
                            )
                    )
            )
            .put(
                "categoryLinks",
                org.json.JSONArray()
                    .put(JSONObject().put("title", "Upcoming").put("url", "https://miruro.cx/upcoming"))
            )
            .put("html", ssrHtml)
            .toString()

        val provider = MiruroProvider(transportProvider = { FakeTransport(emptyMap()) })
        val feed = provider.parseHomeFeedResponse(payloadJson, "https://miruro.cx/", sortCanonically = true)

        // Popular and Movies share identical item IDs; deduplication keeps the higher-priority Most Popular
        assertEquals(listOf("Latest Episodes", "Most Popular", "Top Rated"), feed.categories.map { it.title })

        val topRated = feed.categories.first { it.title == "Top Rated" }
        assertEquals("https://miruro.cx/top-rated", topRated.sourceUrl)
        assertTrue(topRated.hasNextPage)
        // DOM item enriched with structured metadata!
        val frieren = topRated.items.first()
        assertEquals("154587:tr1:52991", frieren.id)
        assertEquals(AnimeSource.MIRURO, frieren.source)
        assertEquals(9.3, frieren.rating, 0.05)
        assertEquals("An elf mage travels north.", frieren.description)
        assertEquals("2023", frieren.year)
        assertEquals(28, frieren.episodesCount)

        // Discovered links merge nav links and viewAllUrls
        assertTrue(feed.discoveredLinks.any { it.url == "https://miruro.cx/upcoming" })
        assertTrue(feed.discoveredLinks.any { it.url == "https://miruro.cx/latest-episodes" })
    }

    @Test
    fun buildPaginatedUrl_and_fetchCategoryPage_preserveSourceAndPagination() = runTest {
        val page1Json = JSONObject()
            .put(
                "items",
                org.json.JSONArray()
                    .put(JSONObject().put("id", "t1").put("title", "Show One").put("poster", "https://cdn.example/1.jpg"))
                    .put(JSONObject().put("id", "t2").put("title", "Show Two").put("poster", "https://cdn.example/2.jpg"))
            )
            .put(
                "pagination",
                JSONObject()
                    .put("page", 1)
                    .put("hasNextPage", true)
                    .put("nextUrl", "https://miruro.cx/trending?page=2")
            )
            .toString()

        val page2Json = JSONObject()
            .put(
                "items",
                org.json.JSONArray()
                    .put(JSONObject().put("id", "t3").put("title", "Show Three").put("poster", "https://cdn.example/3.jpg"))
            )
            .put(
                "pagination",
                JSONObject()
                    .put("page", 2)
                    .put("hasNextPage", false)
                    .put("nextUrl", "")
            )
            .toString()

        val transport = FakeTransport(
            mapOf(
                "https://miruro.cx/trending" to page1Json,
                "https://miruro.cx/trending?page=2" to page2Json
            )
        )
        val provider = MiruroProvider(transportProvider = { transport })

        assertEquals("https://miruro.cx/trending?page=2", provider.buildPaginatedUrl("https://miruro.cx/trending", 2))
        assertEquals("https://miruro.cx/browse?sort=score&page=3", provider.buildPaginatedUrl("https://miruro.cx/browse?sort=score&page=1", 3))

        val page1 = provider.fetchCategoryPage("https://miruro.cx/trending", "miruro:trending", "Trending", page = 1)
        assertNotNull(page1)
        assertEquals(2, page1!!.items.size)
        assertTrue(page1.hasNextPage)
        assertEquals("https://miruro.cx/trending?page=2", page1.nextPageUrl)
        assertTrue(page1.items.all { it.source == AnimeSource.MIRURO })

        val page2 = provider.fetchCategoryPage("https://miruro.cx/trending?page=2", "miruro:trending", "Trending", page = 2)
        assertNotNull(page2)
        assertEquals(1, page2!!.items.size)
        assertFalse(page2.hasNextPage)
        assertEquals(AnimeSource.MIRURO, page2.items.first().source)
    }

    @Test
    fun homeFeedViewModel_loadsSupplementalIndependently_paginatesAndExcludesAnimeko() = runTest {
        val repo = object : AnimeRepository() {
            override fun isHiAnimeEnabled(): Boolean = false

            override suspend fun getHomeCategoriesMiruro(forceRefresh: Boolean): List<HomeCategory> {
                return listOf(
                    HomeCategory(
                        id = "miruro:latest_episodes",
                        title = "Latest Episodes",
                        source = AnimeSource.MIRURO,
                        items = listOf(
                            AnimeItem(id = "a1", title = "A1", coverUrl = "", source = AnimeSource.MIRURO),
                            AnimeItem(id = "a2", title = "A2", coverUrl = "", source = AnimeSource.MIRURO)
                        ),
                        sourceUrl = "https://miruro.cx/latest-episodes",
                        currentPage = 1,
                        hasNextPage = true,
                        nextPageUrl = "https://miruro.cx/latest-episodes?page=2"
                    )
                )
            }

            override fun getDiscoveredMiruroCategoryLinks(): List<MiruroCategoryLink> = listOf(
                MiruroCategoryLink("miruro:broken", "Broken Section", "https://miruro.cx/completed"),
                MiruroCategoryLink("miruro:trending", "Trending", "https://miruro.cx/trending")
            )

            override suspend fun fetchMiruroCategoryLink(
                link: MiruroCategoryLink,
                forceRefresh: Boolean
            ): HomeCategory? {
                if (link.id == "miruro:broken") throw IOException("Temporary failure")
                return HomeCategory(
                    id = link.id,
                    title = link.title,
                    source = AnimeSource.MIRURO,
                    items = listOf(
                        AnimeItem(id = "t1", title = "T1", coverUrl = "", source = AnimeSource.MIRURO),
                        AnimeItem(id = "t2", title = "T2", coverUrl = "", source = AnimeSource.MIRURO)
                    ),
                    sourceUrl = link.url
                )
            }

            override suspend fun loadMiruroCategoryNextPage(category: HomeCategory): HomeCategory {
                return category.copy(
                    items = category.items + AnimeItem(id = "a3", title = "A3", coverUrl = "", source = AnimeSource.MIRURO),
                    currentPage = 2,
                    hasNextPage = false,
                    nextPageUrl = null
                )
            }

            override suspend fun getHomeCategoriesAnimeko(forceRefresh: Boolean): List<HomeCategory> {
                throw AssertionError("Animeko must never be loaded on Home")
            }
        }

        val vm = HomeFeedViewModel(repo, GlobalVerificationManager.getInstance(context))
        vm.loadIfNeeded()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(ProviderLoadStatus.SUCCESS, state.miruro.status)
        assertEquals(ProviderLoadStatus.DISABLED, state.hiAnime.status)
        assertFalse(state.isLoadingSupplementalMiruro)
        assertTrue(state.miruroSupplementalErrors.containsKey("miruro:broken"))
        // Failure in Broken Section must NOT block Trending!
        assertEquals(listOf("Latest Episodes", "Trending"), state.orderedCategories.map { it.title })
        assertTrue(state.orderedCategories.all { it.source == AnimeSource.MIRURO })

        // Paginate Latest Episodes
        vm.loadMoreForCategory("miruro:latest_episodes")
        advanceUntilIdle()
        val updated = vm.uiState.value.orderedCategories.first { it.id == "miruro:latest_episodes" }
        assertEquals(listOf("a1", "a2", "a3"), updated.items.map { it.id })
        assertEquals(2, updated.currentPage)
        assertFalse(updated.hasNextPage)
        assertTrue(updated.items.all { it.source == AnimeSource.MIRURO })
    }

    @Test
    fun homeFeedViewModel_stopsSupplementalProbingOnCloudflareChallenge() = runTest {
        val fetchedIds = mutableListOf<String>()
        val repo = object : AnimeRepository() {
            override fun isHiAnimeEnabled(): Boolean = false

            override suspend fun getHomeCategoriesMiruro(forceRefresh: Boolean): List<HomeCategory> = listOf(
                HomeCategory(
                    id = "miruro:latest_episodes",
                    title = "Latest Episodes",
                    source = AnimeSource.MIRURO,
                    items = listOf(AnimeItem(id = "a1", title = "A1", coverUrl = "", source = AnimeSource.MIRURO))
                )
            )

            override fun getDiscoveredMiruroCategoryLinks(): List<MiruroCategoryLink> = listOf(
                MiruroCategoryLink("miruro:trending", "Trending", "https://miruro.cx/trending"),
                MiruroCategoryLink("miruro:movies", "Movies", "https://miruro.cx/movies")
            )

            override suspend fun fetchMiruroCategoryLink(
                link: MiruroCategoryLink,
                forceRefresh: Boolean
            ): HomeCategory? {
                fetchedIds.add(link.id)
                throw MiruroSearchException(
                    kind = MiruroFailureKind.CLOUDFLARE_CHALLENGE,
                    message = "Cloudflare challenge",
                    httpCode = 403
                )
            }
        }

        val vm = HomeFeedViewModel(repo, GlobalVerificationManager.getInstance(context))
        vm.loadIfNeeded()
        advanceUntilIdle()

        assertEquals(listOf("miruro:trending"), fetchedIds)
        assertEquals(1, vm.uiState.value.miruro.categories.size)
        assertFalse(vm.uiState.value.isLoadingSupplementalMiruro)
    }

    @Test
    fun contentScript_remainsStrictlyReadOnly() {
        val candidates = listOf(
            File("src/main/assets/miruro_bridge/content.js"),
            File("app/src/main/assets/miruro_bridge/content.js")
        )
        val script = candidates.firstOrNull { it.exists() }
        assertNotNull("content.js must exist", script)
        val text = script!!.readText()
        assertFalse("content.js must not read cookies", text.contains("document.cookie"))
        assertFalse("content.js must not read localStorage", text.contains("localStorage"))
        assertFalse("content.js must not call eval(", text.contains("eval("))
        assertFalse("content.js must not call window.fetch(", text.contains("window.fetch("))
    }

    @Test
    fun categoryOrdering_prioritizesFreshnessAndKeepsUnknownDiscoveredSections() {
        val input = listOf(
            HomeCategory("miruro:movies", "Movies", AnimeSource.MIRURO, listOf(AnimeItem(id = "m1", title = "M1", coverUrl = ""))),
            HomeCategory("miruro:staff_picks", "Staff Picks", AnimeSource.MIRURO, listOf(AnimeItem(id = "sp1", title = "SP1", coverUrl = ""))),
            HomeCategory("miruro:trending", "Trending", AnimeSource.MIRURO, listOf(AnimeItem(id = "t1", title = "T1", coverUrl = ""))),
            HomeCategory("miruro:latest_episodes", "Latest Episodes", AnimeSource.MIRURO, listOf(AnimeItem(id = "l1", title = "L1", coverUrl = "")))
        )
        val ordered = MiruroHomeCategoryOrdering.sortAndDeduplicate(input)
        assertEquals(
            listOf("Latest Episodes", "Trending", "Movies", "Staff Picks"),
            ordered.map { it.title }
        )
    }

    private class FakeTransport(
        private val responses: Map<String, String>
    ) : MiruroHttpTransport {
        override val transportName: String = "fake_transport"
        override val verificationState: StateFlow<MiruroVerificationState> =
            MutableStateFlow(MiruroVerificationState.VERIFIED)

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Long
        ): MiruroHttpResponse {
            val body = responses[url]
            return if (body != null) {
                MiruroHttpResponse(
                    httpCode = 200,
                    finalUrl = url,
                    contentType = "application/json",
                    headers = emptyMap(),
                    body = body
                )
            } else {
                MiruroHttpResponse(
                    httpCode = 404,
                    finalUrl = url,
                    contentType = "text/plain",
                    headers = emptyMap(),
                    body = ""
                )
            }
        }
    }
}
