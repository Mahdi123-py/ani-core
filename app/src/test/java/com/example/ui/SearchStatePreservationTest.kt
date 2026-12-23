package com.example.ui

import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.AnimekoApp
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.data.repository.AnimeRepository
import com.example.ui.onboarding.OnboardingPreferences
import com.example.ui.screens.SearchTab
import com.example.ui.screens.SearchViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SearchStatePreservationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        OnboardingPreferences.markCompleted(context)
        OnboardingPreferences.markHiAnimePromptHandled(context)
    }

    private class FakeSearchRepository(
        private val resultsByQuery: Map<String, List<AnimeItem>> = defaultResults(),
        private val throwOnQuery: String? = null,
        private val queryDelays: Map<String, CompletableDeferred<Unit>> = emptyMap()
    ) : AnimeRepository(context = null) {

        val animekoCalls = AtomicInteger(0)
        val aniCliCalls = AtomicInteger(0)
        val recordedQueries = mutableListOf<String>()

        override suspend fun getTrendingAnimeko(): List<AnimeItem> = emptyList()

        override suspend fun getSubjectDetails(id: String, source: AnimeSource): AnimeItem? {
            return resultsByQuery.values.flatten().firstOrNull { it.id == id && it.source == source }
        }

        override suspend fun getEpisodes(
            animeId: String,
            source: AnimeSource,
            animeTitle: String,
            animeAliases: List<String>
        ): List<EpisodeItem> {
            return listOf(
                EpisodeItem(
                    id = "${animeId}_ep1",
                    number = "1",
                    title = "Episode 1",
                    source = source,
                    animeId = animeId,
                    animeTitle = animeTitle
                )
            )
        }

        override suspend fun searchAnimeko(query: String): List<AnimeItem> {
            animekoCalls.incrementAndGet()
            recordedQueries.add("animeko:$query")
            queryDelays[query]?.await()
            if (throwOnQuery != null && query.equals(throwOnQuery, ignoreCase = true)) {
                throw IllegalStateException("Network error for $query")
            }
            return resultsByQuery[query].orEmpty().filter { it.source == AnimeSource.ANIMEKO }
        }

        override suspend fun searchMiruro(query: String): List<AnimeItem> {
            aniCliCalls.incrementAndGet()
            recordedQueries.add("miruro:$query")
            queryDelays[query]?.await()
            if (throwOnQuery != null && query.equals(throwOnQuery, ignoreCase = true)) {
                throw IllegalStateException("Network error for $query")
            }
            return resultsByQuery[query].orEmpty().filter { it.source == AnimeSource.MIRURO }
        }

        override suspend fun searchAniCli(query: String): List<AnimeItem> {
            return searchMiruro(query)
        }

        companion object {
            fun defaultResults(): Map<String, List<AnimeItem>> {
                val reZeroList = (1..20).map { idx ->
                    AnimeItem(
                        id = "rezero_$idx",
                        title = "Re:Zero Season $idx",
                        coverUrl = "",
                        rating = 8.9,
                        source = if (idx % 2 == 1) AnimeSource.MIRURO else AnimeSource.ANIMEKO,
                        year = "2024"
                    )
                }
                val dandadanList = (1..6).map { idx ->
                    AnimeItem(
                        id = "dandadan_$idx",
                        title = "Dandadan Entry $idx",
                        coverUrl = "",
                        rating = 8.7,
                        source = if (idx % 2 == 1) AnimeSource.MIRURO else AnimeSource.ANIMEKO,
                        year = "2024"
                    )
                }
                return mapOf(
                    "Re:Zero" to reZeroList,
                    "Dandadan" to dandadanList
                )
            }
        }
    }

    @Test
    fun `navigating Search to DetailScreen and pressing Back multiple times preserves query, results, scroll position, and avoids duplicate requests`() {
        val fakeRepo = FakeSearchRepository()
        var backDispatcher: OnBackPressedDispatcher? = null

        composeTestRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            AnimekoApp(repository = fakeRepo)
        }
        composeTestRule.waitForIdle()

        // 1. Navigate to Search tab and search for Re:Zero
        composeTestRule.onNodeWithTag("nav_tab_search").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("search_text_input").performTextInput("Re:Zero")
        composeTestRule.onNodeWithTag("search_text_input").performImeAction()
        composeTestRule.waitForIdle()

        assertEquals(1, fakeRepo.animekoCalls.get())
        assertEquals(1, fakeRepo.aniCliCalls.get())

        // 2. Scroll grid down to item #14 (index 13, sharing row 6 with item #13) and open DetailScreen
        composeTestRule.onNodeWithTag("search_results_grid").performScrollToIndex(13)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("anime_card_rezero_14").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        // Verify DetailScreen appeared
        composeTestRule.onNodeWithTag("detail_back_button").assertIsDisplayed()

        // 3. Return from DetailScreen using TopAppBar Back button
        composeTestRule.onNodeWithTag("detail_back_button").performClick()
        composeTestRule.waitForIdle()

        // Must restore Search screen (not Home), keep exact query, keep scrolled results, and trigger NO new search
        composeTestRule.onNodeWithTag("search_text_input").assertTextContains("Re:Zero")
        composeTestRule.onNodeWithTag("anime_card_rezero_14").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_card_rezero_1").assertDoesNotExist()
        assertEquals(1, fakeRepo.animekoCalls.get())
        assertEquals(1, fakeRepo.aniCliCalls.get())

        // 4. Open a second anime result in succession (item #13 on same scrolled row) and press system Back
        composeTestRule.onNodeWithTag("anime_card_rezero_13").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("detail_back_button").assertIsDisplayed()
        composeTestRule.runOnUiThread {
            backDispatcher?.onBackPressed()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("search_text_input").assertTextContains("Re:Zero")
        composeTestRule.onNodeWithTag("anime_card_rezero_13").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_card_rezero_14").assertIsDisplayed()
        assertEquals(1, fakeRepo.animekoCalls.get())
        assertEquals(1, fakeRepo.aniCliCalls.get())

        // 5. Switch to Home tab and back to Search tab -> still preserved with zero extra calls
        composeTestRule.onNodeWithTag("nav_tab_home").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("nav_tab_search").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("search_text_input").assertTextContains("Re:Zero")
        composeTestRule.onNodeWithTag("anime_card_rezero_14").assertIsDisplayed()
        assertEquals(1, fakeRepo.animekoCalls.get())
        assertEquals(1, fakeRepo.aniCliCalls.get())

        // 6. Start a genuinely new search after returning -> updates query & results and resets scroll to top
        composeTestRule.onNodeWithTag("search_text_input").performTextReplacement("Dandadan")
        composeTestRule.onNodeWithTag("search_text_input").performImeAction()
        composeTestRule.waitForIdle()

        assertEquals(2, fakeRepo.animekoCalls.get())
        assertEquals(2, fakeRepo.aniCliCalls.get())
        composeTestRule.onNodeWithTag("anime_card_dandadan_1").assertIsDisplayed()

        // 7. Clear button clears the query as expected
        composeTestRule.onNodeWithTag("search_clear_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("search_text_input").assertTextContains("")
    }

    @Test
    fun `switching provider tab preserves selected tab across Detail navigation and avoids redundant re-fetch`() {
        val fakeRepo = FakeSearchRepository()

        composeTestRule.setContent {
            AnimekoApp(repository = fakeRepo)
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("nav_tab_search").performClick()
        composeTestRule.waitForIdle()

        // Select Miruro tab first, then search
        composeTestRule.onNodeWithTag("search_tab_miruro").performClick()
        composeTestRule.onNodeWithTag("search_text_input").performTextInput("Re:Zero")
        composeTestRule.onNodeWithTag("search_text_input").performImeAction()
        composeTestRule.waitForIdle()

        assertEquals(0, fakeRepo.animekoCalls.get())
        assertEquals(1, fakeRepo.aniCliCalls.get())
        composeTestRule.onNodeWithTag("anime_card_rezero_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_card_rezero_2").assertDoesNotExist()

        // Tapping the already-active Miruro tab should NOT fire a duplicate search
        composeTestRule.onNodeWithTag("search_tab_miruro").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, fakeRepo.aniCliCalls.get())

        // Open details and come back -> tab selection & Miruro results still intact, zero new requests
        composeTestRule.onNodeWithTag("anime_card_rezero_1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("detail_back_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("anime_card_rezero_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("anime_card_rezero_2").assertDoesNotExist()
        assertEquals(0, fakeRepo.animekoCalls.get())
        assertEquals(1, fakeRepo.aniCliCalls.get())
    }

    @Test
    fun `ViewModel survives configuration change store retention and restores compact metadata across process recreation`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val fakeRepo = FakeSearchRepository()
            val savedStateHandle = SavedStateHandle()
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activityBeforeConfigChange = controller.get()

            // 1. Create via Activity ViewModelProvider (real SavedStateRegistryOwner + ViewModelStore)
            val vm1 = ViewModelProvider(
                activityBeforeConfigChange,
                SearchViewModel.provideFactory(fakeRepo)
            )["main_search", SearchViewModel::class.java]
            vm1.onTabSelected(SearchTab.MIRURO)
            vm1.performSearch("Re:Zero")
            advanceUntilIdle()
            vm1.onScrollPositionChanged(index = 6, offset = 45)

            assertEquals("Re:Zero", vm1.uiState.value.inputQuery)
            assertEquals(10, vm1.uiState.value.results.size)
            assertEquals(6, vm1.uiState.value.scrollFirstVisibleItemIndex)
            assertEquals(45, vm1.uiState.value.scrollFirstVisibleItemOffset)

            // Recreate Activity to simulate configuration change -> ViewModel instance survives with 0 extra searches
            controller.recreate()
            val activityAfterConfigChange = controller.get()
            assertTrue(activityBeforeConfigChange !== activityAfterConfigChange)
            val vmAfterConfigChange = ViewModelProvider(
                activityAfterConfigChange,
                SearchViewModel.provideFactory(fakeRepo)
            )["main_search", SearchViewModel::class.java]
            assertTrue(vm1 === vmAfterConfigChange)
            assertEquals(1, fakeRepo.aniCliCalls.get())
            assertEquals(10, vmAfterConfigChange.uiState.value.results.size)

            // 2. Verify compact SavedStateHandle storage & process-death recovery cleanly
            val vmPreProcessDeath = SearchViewModel(fakeRepo, savedStateHandle)
            vmPreProcessDeath.onTabSelected(SearchTab.ANIMEKO)
            vmPreProcessDeath.performSearch("Re:Zero")
            advanceUntilIdle()
            vmPreProcessDeath.onScrollPositionChanged(index = 8, offset = 30)

            // Ensure SavedStateHandle stores compact metadata ONLY (no large results list)
            assertFalse(savedStateHandle.contains("results"))
            assertEquals("Re:Zero", savedStateHandle.get<String>(SearchViewModel.KEY_INPUT_QUERY))
            assertEquals("Re:Zero", savedStateHandle.get<String>(SearchViewModel.KEY_EXECUTED_QUERY))
            assertEquals("ANIMEKO", savedStateHandle.get<String>(SearchViewModel.KEY_SELECTED_TAB))
            assertEquals(8, savedStateHandle.get<Int>(SearchViewModel.KEY_SCROLL_INDEX))
            assertEquals(30, savedStateHandle.get<Int>(SearchViewModel.KEY_SCROLL_OFFSET))

            // Simulate process death: brand new ViewModel initialized from the restored SavedStateHandle
            val repoAfterProcessDeath = FakeSearchRepository()
            val vmRecreated = SearchViewModel(repoAfterProcessDeath, savedStateHandle)
            advanceUntilIdle()

            assertEquals("Re:Zero", vmRecreated.uiState.value.inputQuery)
            assertEquals(SearchTab.ANIMEKO, vmRecreated.uiState.value.selectedTab)
            assertEquals(10, vmRecreated.uiState.value.results.size)
            assertEquals(8, vmRecreated.uiState.value.scrollFirstVisibleItemIndex)
            assertEquals(30, vmRecreated.uiState.value.scrollFirstVisibleItemOffset)
            assertEquals(1, repoAfterProcessDeath.animekoCalls.get())
            controller.pause().stop().destroy()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `stale slow search query cannot overwrite results from a newer search query and error state behaves cleanly`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val slowNarutoGate = CompletableDeferred<Unit>()
            val customResults = mapOf(
                "Naruto" to listOf(
                    AnimeItem(id = "naruto_old", title = "Naruto Old", coverUrl = "", source = AnimeSource.MIRURO)
                ),
                "Re:Zero" to listOf(
                    AnimeItem(id = "rezero_new", title = "Re:Zero Fresh", coverUrl = "", source = AnimeSource.MIRURO)
                )
            )
            val fakeRepo = FakeSearchRepository(
                resultsByQuery = customResults,
                throwOnQuery = "BrokenAnime",
                queryDelays = mapOf("Naruto" to slowNarutoGate)
            )
            val viewModel = SearchViewModel(fakeRepo, SavedStateHandle())
            viewModel.onTabSelected(SearchTab.MIRURO)

            // Start slow query A ("Naruto")
            viewModel.performSearch("Naruto")
            assertTrue(viewModel.uiState.value.isSearching)

            // Immediately start faster query B ("Re:Zero")
            viewModel.performSearch("Re:Zero")
            advanceUntilIdle()

            // Even if Naruto's deferred completes afterward, Re:Zero results must remain untouched
            slowNarutoGate.complete(Unit)
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isSearching)
            assertEquals("Re:Zero", viewModel.uiState.value.executedQuery)
            assertEquals(listOf("rezero_new"), viewModel.uiState.value.results.map { it.id })
            assertNull(viewModel.uiState.value.errorMessage)

            // Verify error state is recorded cleanly when a search throws
            viewModel.performSearch("BrokenAnime")
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isSearching)
            assertTrue(viewModel.uiState.value.hasSearched)
            assertTrue(viewModel.uiState.value.results.isEmpty())
            assertNotNull(viewModel.uiState.value.errorMessage)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
