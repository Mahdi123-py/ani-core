package com.example.data.anicli

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.bangumi.BangumiService
import com.example.data.lists.AnimeListManager
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.data.models.HistoryItem
import com.example.data.models.PlaybackStream
import com.example.data.repository.AnimeRepository
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SearchTab
import com.example.ui.screens.SearchViewModel
import com.example.ui.screens.settings.ContentProvidersSettingsPage
import com.example.ui.theme.AnimekoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class DualProviderArchitectureTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(AnimeProviderManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("anicore_user_lists", Context.MODE_PRIVATE)
            .edit().clear().commit()
        AnimeProviderManager.resetForTesting()
        AnimeListManager.resetForTesting()
    }

    private class FakeProvider(
        override val source: AnimeSource,
        override val displayName: String,
        override val engineVersion: String,
        private val searchResults: List<AnimeItem> = emptyList(),
        private val episodesList: List<EpisodeItem> = emptyList(),
        private val streamResult: PlaybackStream? = null
    ) : AnimeProvider {
        val searchCalls = AtomicInteger(0)
        val episodeCalls = AtomicInteger(0)
        val detailsCalls = AtomicInteger(0)
        val streamCalls = AtomicInteger(0)
        val lastEpisodeId = mutableListOf<String>()

        override suspend fun search(query: String): List<AnimeItem> {
            searchCalls.incrementAndGet()
            return searchResults
        }

        override suspend fun getEpisodes(animeId: String): List<EpisodeItem> {
            episodeCalls.incrementAndGet()
            return episodesList.ifEmpty {
                listOf(
                    EpisodeItem(
                        id = if (source == AnimeSource.MIRURO) "miruro:$animeId:ep:1" else "hi_ep_101",
                        number = "1",
                        title = "Episode 1",
                        source = source,
                        animeId = animeId
                    )
                )
            }
        }

        override suspend fun getSubjectDetails(animeId: String): AnimeItem? {
            detailsCalls.incrementAndGet()
            return AnimeItem(
                id = animeId,
                title = "$displayName Title ($animeId)",
                coverUrl = "",
                source = source
            )
        }

        override suspend fun resolveStream(
            episodeId: String,
            mode: String,
            requestedAudioVariantId: String?,
            streamClient: OkHttpClient?
        ): PlaybackStream? {
            streamCalls.incrementAndGet()
            lastEpisodeId.add(episodeId)
            return streamResult
        }
    }

    private fun fakeClient(handler: (String) -> Pair<Int, String>): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                val (code, body) = handler(url)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "ERR")
                    .body(body.toResponseBody("text/html; charset=utf-8".toMediaType()))
                    .build()
            })
            .build()
    }

    @Test
    fun `fresh install and upgrade migration default to Miruro enabled and HiAnime disabled`() {
        val manager = AnimeProviderManager.getInstance(context)
        assertTrue(manager.isMiruroEnabled)
        assertTrue(manager.isProviderEnabled(AnimeSource.MIRURO))
        assertTrue(manager.isProviderEnabled(AnimeSource.ANIMEKO))
        assertFalse(manager.isHiAnimeEnabled.value)
        assertFalse(manager.isProviderEnabled(AnimeSource.HIANIME))
        assertFalse(manager.isProviderEnabled(AnimeSource.ANI_CLI))

        // Simulate restart with missing HiAnime preference key (upgrade scenario)
        AnimeProviderManager.resetForTesting()
        val afterRestart = AnimeProviderManager.getInstance(context)
        assertFalse(afterRestart.isHiAnimeEnabled.value)
    }

    @Test
    fun `when HiAnime is disabled, lazy legacy provider is never initialized or queried by search or ANIMEKO fallback`() = runBlocking {
        val manager = AnimeProviderManager.createInMemory(hiAnimeEnabled = false)
        val hiAnimeInitCount = AtomicInteger(0)
        val miruroFake = FakeProvider(
            source = AnimeSource.MIRURO,
            displayName = "Miruro",
            engineVersion = AnimeProviderManager.MIRURO_ENGINE_VERSION,
            searchResults = emptyList()
        )
        val hiAnimeFake = FakeProvider(
            source = AnimeSource.HIANIME,
            displayName = "HiAnime",
            engineVersion = AnimeProviderManager.HIANIME_ENGINE_VERSION,
            searchResults = listOf(AnimeItem("one-piece-100", "One Piece", coverUrl = "", source = AnimeSource.HIANIME)),
            streamResult = PlaybackStream("https://example.com/hi.m3u8")
        )
        val repo = AnimeRepository(
            context = null,
            bangumiService = BangumiService(clientProvider = { fakeClient { 200 to "{}" } }),
            miruroProvider = miruroFake,
            hiAnimeProviderFactory = {
                hiAnimeInitCount.incrementAndGet()
                hiAnimeFake
            },
            initialProviderManager = manager
        )

        val hiResults = repo.searchHiAnime("One Piece")
        assertTrue(hiResults.isEmpty())
        assertEquals(0, hiAnimeInitCount.get())
        assertEquals(0, hiAnimeFake.searchCalls.get())

        val miruroResults = repo.searchAniCli("One Piece")
        assertTrue(miruroResults.isEmpty())
        assertEquals(1, miruroFake.searchCalls.get())
        assertEquals(0, hiAnimeInitCount.get())

        // ANIMEKO stream resolution tries Miruro ONLY when HiAnime disabled
        val animekoEp = EpisodeItem(
            id = "bgm_ep_1",
            number = "1",
            title = "Ep 1",
            source = AnimeSource.ANIMEKO,
            animeId = "bgm_1",
            animeTitle = "One Piece"
        )
        val resolved = repo.resolveStream(animekoEp, animeTitle = "One Piece", allowFallback = false)
        assertNull(resolved)
        assertEquals(2, miruroFake.searchCalls.get())
        assertEquals(0, hiAnimeInitCount.get())
        assertEquals(0, hiAnimeFake.searchCalls.get())
    }

    @Test
    fun `when HiAnime is enabled, combined search preserves distinct same-title entries and routes each by provider`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val manager = AnimeProviderManager.createInMemory(hiAnimeEnabled = true)
            val miruroItem = AnimeItem(
                id = "21:one-piece:21",
                title = "One Piece",
                coverUrl = "https://cdn.example/miruro.jpg",
                rating = 8.9,
                source = AnimeSource.MIRURO
            )
            val hiAnimeItem = AnimeItem(
                id = "one-piece-100",
                title = "One Piece",
                coverUrl = "https://cdn.example/hianime.jpg",
                rating = 8.2,
                source = AnimeSource.HIANIME
            )
            val miruroStream = PlaybackStream("https://miruro.stream/ep1.m3u8")
            val hiAnimeStream = PlaybackStream("https://hianime.stream/ep1.m3u8")

            val miruroFake = FakeProvider(
                source = AnimeSource.MIRURO,
                displayName = "Miruro",
                engineVersion = AnimeProviderManager.MIRURO_ENGINE_VERSION,
                searchResults = listOf(miruroItem),
                streamResult = miruroStream
            )
            val hiAnimeFake = FakeProvider(
                source = AnimeSource.HIANIME,
                displayName = "HiAnime",
                engineVersion = AnimeProviderManager.HIANIME_ENGINE_VERSION,
                searchResults = listOf(hiAnimeItem),
                streamResult = hiAnimeStream
            )

            val repo = object : AnimeRepository(
                context = null,
                bangumiService = BangumiService(clientProvider = { fakeClient { 200 to "{}" } }),
                miruroProvider = miruroFake,
                hiAnimeProviderFactory = { hiAnimeFake },
                initialProviderManager = manager
            ) {
                override suspend fun searchAnimeko(query: String): List<AnimeItem> = emptyList()
            }

            val vm = SearchViewModel(repo, SavedStateHandle())
            vm.performSearch("One Piece")
            advanceUntilIdle()

            val results = vm.uiState.value.results
            assertEquals(2, results.size)
            val foundMiruro = results.first { it.source == AnimeSource.MIRURO }
            val foundHiAnime = results.first { it.source == AnimeSource.HIANIME }
            // Verify distinct IDs & metadata are preserved without merging or overwriting
            assertEquals("21:one-piece:21", foundMiruro.id)
            assertEquals("https://cdn.example/miruro.jpg", foundMiruro.coverUrl)
            assertEquals(8.9, foundMiruro.rating, 0.001)
            assertEquals("one-piece-100", foundHiAnime.id)
            assertEquals("https://cdn.example/hianime.jpg", foundHiAnime.coverUrl)
            assertEquals(8.2, foundHiAnime.rating, 0.001)

            // Verify stream resolution routes Miruro -> MiruroProvider, HiAnime -> HiAnimeProvider
            val mStream = repo.resolveStream(
                EpisodeItem("miruro:one-piece:ep:1", "1", "Ep 1", AnimeSource.MIRURO, animeId = miruroItem.id),
                allowFallback = false
            )
            val hStream = repo.resolveStream(
                EpisodeItem("9911", "1", "Ep 1", AnimeSource.HIANIME, animeId = hiAnimeItem.id),
                allowFallback = false
            )
            assertEquals(miruroStream.url, mStream?.url)
            assertEquals(hiAnimeStream.url, hStream?.url)
            assertEquals(listOf("miruro:one-piece:ep:1"), miruroFake.lastEpisodeId)
            assertEquals(listOf("9911"), hiAnimeFake.lastEpisodeId)

            // Disabling HiAnime mid-session resets tab & filters results, WITHOUT blocking active HiAnime playback resolution!
            vm.onTabSelected(SearchTab.HIANIME)
            advanceUntilIdle()
            manager.setHiAnimeEnabled(false)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isHiAnimeEnabled)
            assertEquals(SearchTab.BOTH, vm.uiState.value.selectedTab)
            assertTrue(vm.uiState.value.results.none { it.source.isHiAnimeFamily })

            // Active HiAnime playback session switching audio/episode STILL resolves via HiAnimeProvider
            val stillPlays = repo.resolveStream(
                EpisodeItem("9912", "2", "Ep 2", AnimeSource.HIANIME, animeId = hiAnimeItem.id),
                allowFallback = false
            )
            assertEquals(hiAnimeStream.url, stillPlays?.url)
            assertEquals(listOf("9911", "9912"), hiAnimeFake.lastEpisodeId)

            // Miruro search remains completely unaffected
            vm.onTabSelected(SearchTab.MIRURO)
            vm.performSearch("One Piece")
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.results.size)
            assertEquals(AnimeSource.MIRURO, vm.uiState.value.results.first().source)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `legacy saved ANI_CLI favorites, history, and Continue Watching deserialize safely and route to HiAnime`() = runBlocking {
        // Seed legacy ANI_CLI favorite directly in SharedPreferences
        val listPrefs = context.getSharedPreferences("anicore_user_lists", Context.MODE_PRIVATE)
        listPrefs.edit()
            .putString("lists_meta", """[{"id":"favorites","name":"Favorites","isDefault":true}]""")
            .putString(
                "list_items_favorites",
                """[{"id":"naruto-677","title":"Naruto","coverUrl":"https://c/n.jpg","rating":8.5,"episodesCount":220,"source":"ANI_CLI","numericId":"677"}]"""
            )
            .commit()

        val listManager = AnimeListManager.getInstance(context)
        val favs = listManager.getAnimeInList(AnimeListManager.DEFAULT_FAVORITES_ID)
        assertEquals(1, favs.size)
        assertEquals("naruto-677", favs.first().id)
        assertEquals(AnimeSource.ANI_CLI, favs.first().source)

        val miruroFake = FakeProvider(AnimeSource.MIRURO, "Miruro", AnimeProviderManager.MIRURO_ENGINE_VERSION)
        val hiAnimeFake = FakeProvider(
            AnimeSource.HIANIME,
            "HiAnime",
            AnimeProviderManager.HIANIME_ENGINE_VERSION,
            streamResult = PlaybackStream("https://hi.example/naruto1.m3u8")
        )
        val repo = AnimeRepository(
            context = context,
            bangumiService = BangumiService(clientProvider = { fakeClient { 200 to "{}" } }),
            miruroProvider = miruroFake,
            hiAnimeProviderFactory = { hiAnimeFake },
            initialProviderManager = AnimeProviderManager.createInMemory(hiAnimeEnabled = false)
        )
        repo.addToHistory(
            HistoryItem(
                animeId = "naruto-677",
                title = "Naruto",
                coverUrl = "https://c/n.jpg",
                episodeNumber = "5",
                source = AnimeSource.ANI_CLI,
                positionMs = 120_000L,
                durationMs = 1_400_000L,
                episodeId = "5555"
            )
        )
        assertEquals(AnimeSource.ANI_CLI, repo.historyFlow.value.first().source)
        assertEquals(AnimeSource.ANI_CLI, repo.continueWatchingFlow.value.first().source)

        // Opening the legacy ANI_CLI entry routes to HiAnimeProvider, NEVER MiruroProvider
        val eps = repo.getEpisodes("naruto-677", AnimeSource.ANI_CLI, "Naruto")
        assertTrue(eps.all { it.source == AnimeSource.ANI_CLI })
        val stream = repo.resolveStream(eps.first(), allowFallback = false)
        assertEquals("https://hi.example/naruto1.m3u8", stream?.url)
        assertEquals(0, miruroFake.episodeCalls.get())
        assertEquals(0, miruroFake.streamCalls.get())
        assertEquals(1, hiAnimeFake.episodeCalls.get())
        assertEquals(1, hiAnimeFake.streamCalls.get())
    }

    @Test
    fun `MiruroProvider parses upstream ani-cli v5_2 search, episodes, hoisted subtitles, HLS stream, and detects Cloudflare`() = runBlocking {
        val searchHtml = """
            <script>
            items:[{id:"one-piece",external_ids:{anilist:["21"],mal:["21"]},title:{english:"One Piece",romaji:"ONE PIECE"},format:"TV",seasonYear:1999,episodes:1100,averageScore:88},{id:"dandadan",external_ids:{anilist:["171018"]},title:{romaji:"Dandadan"},format:"TV"}],entityItems:[]
            </script>
        """.trimIndent()

        val episodesHtml = """
            <script>
            const list=[{number:10,title:"Ten"},{number:2.5,title:"Recap"},{number:1,title:"First"}];x.number=2;
            </script>
        """.trimIndent()

        val mediaHtml = """
            <script>
            a[0]={language:"en",label:"English",default:true,file:"https://subs.example/en.vtt"};
            a[1]={language:"es",label:"Spanish",default:false,file:"https://subs.example/es.vtt"};
            tracks:[{track:"ssub",providers:[{provider:"kiwi",subtitles:a,servers:[{server:"VidPlay",Referer:"https://embed.example/watch",streams:[{url:"https://cdn.example/master.m3u8",format:"hls"}]}]}]}],config:{}
            </script>
        """.trimIndent()

        val masterM3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Japanese",LANGUAGE="ja",DEFAULT=YES,URI="audio_ja.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080,AUDIO="aud"
            1080/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO="aud"
            720/index.m3u8
        """.trimIndent()

        val client = fakeClient { url ->
            when {
                url.contains("/search?q=") -> 200 to searchHtml
                url.contains("/watch/one-piece/x?ep=1") -> 200 to episodesHtml
                url.contains("/watch/one-piece/x?ep=2.5") -> 200 to mediaHtml
                url == "https://cdn.example/master.m3u8" -> 200 to masterM3u8
                else -> 404 to "not found"
            }
        }
        val miruro = MiruroProvider(clientProvider = { client }, baseUrl = "https://miruro.test")

        val searchItems = miruro.search("one piece")
        assertEquals(2, searchItems.size)
        assertEquals("21:one-piece:21", searchItems[0].id)
        assertEquals("One Piece", searchItems[0].title)
        assertEquals(AnimeSource.MIRURO, searchItems[0].source)
        assertEquals(8.8, searchItems[0].rating, 0.001)
        assertEquals("1999", searchItems[0].year)
        assertEquals("171018:dandadan", searchItems[1].id)
        assertEquals("Dandadan", searchItems[1].title)

        val eps = miruro.getEpisodes("21:one-piece:21")
        assertEquals(listOf("1", "2", "2.5", "10"), eps.map { it.number })
        assertEquals("miruro:one-piece:ep:2.5", eps[2].id)
        assertTrue(eps.all { it.source == AnimeSource.MIRURO })

        val stream = miruro.resolveStream("miruro:one-piece:ep:2.5", mode = "sub")
        assertNotNull(stream)
        assertEquals("https://cdn.example/1080/index.m3u8", stream!!.url)
        assertEquals("1080p", stream.quality)
        assertEquals("https://embed.example/watch", stream.headers["Referer"])
        assertEquals("https://embed.example", stream.headers["Origin"])
        assertEquals("https://subs.example/en.vtt", stream.subtitles.first().url)
        assertTrue(stream.hasSeparateAudioTracks)

        // Cloudflare challenge handling
        val cfClient = fakeClient { 403 to "<html><head><title>Just a moment...</title></head></html>" }
        val cfMiruro = MiruroProvider(clientProvider = { cfClient }, baseUrl = "https://miruro.test")
        val cfError = try {
            cfMiruro.search("naruto")
            null
        } catch (e: MiruroSearchException) {
            e
        }
        assertNotNull(cfError)
        assertEquals(MiruroFailureKind.CLOUDFLARE_CHALLENGE, cfError!!.kind)
        assertTrue(cfMiruro.lastCloudflareBlocked)
    }

    @Test
    fun `Settings toggle and SearchScreen reactively show and hide HiAnime without restart`() {
        val manager = AnimeProviderManager.getInstance(context)
        val repo = AnimeRepository(context = context, initialProviderManager = manager)

        composeTestRule.setContent {
            AnimekoTheme {
                ContentProvidersSettingsPage(onBack = {}, providerManager = manager)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("toggle_hianime_provider").assertIsDisplayed().assertIsOff()

        // Toggle ON -> persists to SharedPreferences immediately
        composeTestRule.onNodeWithTag("toggle_hianime_provider").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("toggle_hianime_provider").assertIsOn()
        assertTrue(manager.isHiAnimeEnabled.value)
        assertTrue(
            context.getSharedPreferences(AnimeProviderManager.PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(AnimeProviderManager.KEY_HIANIME_ENABLED, false)
        )

        // Reset SearchScreen check with HiAnime disabled vs enabled
        manager.setHiAnimeEnabled(false)
        assertFalse(repo.isHiAnimeEnabled())
    }

    @Test
    fun `SearchScreen hides HiAnime tab when disabled and shows it immediately when enabled`() {
        val manager = AnimeProviderManager.createInMemory(hiAnimeEnabled = false)
        val repo = AnimeRepository(
            context = null,
            bangumiService = BangumiService(clientProvider = { fakeClient { 200 to "{}" } }),
            miruroProvider = FakeProvider(AnimeSource.MIRURO, "Miruro", AnimeProviderManager.MIRURO_ENGINE_VERSION),
            hiAnimeProviderFactory = { FakeProvider(AnimeSource.HIANIME, "HiAnime", AnimeProviderManager.HIANIME_ENGINE_VERSION) },
            initialProviderManager = manager
        )
        val vm = SearchViewModel(repo, SavedStateHandle())

        composeTestRule.setContent {
            AnimekoTheme {
                SearchScreen(repository = repo, viewModel = vm, onAnimeClick = {})
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("search_tab_miruro").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_tab_animeko").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_tab_both").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_tab_hianime").assertDoesNotExist()

        composeTestRule.runOnUiThread {
            manager.setHiAnimeEnabled(true)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("search_tab_hianime").assertIsDisplayed()

        composeTestRule.runOnUiThread {
            manager.setHiAnimeEnabled(false)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("search_tab_hianime").assertDoesNotExist()
    }
}
