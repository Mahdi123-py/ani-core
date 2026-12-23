package com.example.ui.screens

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.anicli.GlobalVerificationManager
import com.example.data.anicli.MiruroFailureKind
import com.example.data.anicli.MiruroOperationType
import com.example.data.anicli.MiruroSearchException
import com.example.data.anicli.MiruroVerificationState
import com.example.data.anicli.PendingMiruroOperation
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.repository.AnimeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val inputQuery: String = "",
    val executedQuery: String = "",
    val selectedTab: SearchTab = SearchTab.BOTH,
    val executedTab: SearchTab? = null,
    val results: List<AnimeItem> = emptyList(),
    val isSearching: Boolean = false,
    val hasSearched: Boolean = false,
    val errorMessage: String? = null,
    val providerWarning: String? = null,
    val verificationState: MiruroVerificationState = MiruroVerificationState.NOT_REQUIRED,
    val showVerificationDialog: Boolean = false,
    val pendingVerificationQuery: String? = null,
    val scrollFirstVisibleItemIndex: Int = 0,
    val scrollFirstVisibleItemOffset: Int = 0,
    val searchSessionId: Long = 0L,
    val isHiAnimeEnabled: Boolean = false
)

/**
 * Navigation- and configuration-surviving ViewModel for [SearchScreen].
 *
 * Full [SearchUiState.results] are kept in ViewModel memory (never stuffed into SavedStateHandle),
 * while compact navigation metadata (query, active provider tab, executed query/tab,
 * scroll index/offset, search flag, and session ID) are saved in [SavedStateHandle].
 *
 * Provider policy:
 * - Miruro ([SearchTab.MIRURO]) is always enabled as the default ani-cli provider.
 * - HiAnime ([SearchTab.HIANIME]) is optional and strictly disabled by default.
 *   When disabled, it is hidden from tabs, excluded from combined search, and never queried.
 */
class SearchViewModel(
    initialRepository: AnimeRepository,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    companion object {
        internal const val KEY_INPUT_QUERY = "search_input_query"
        internal const val KEY_EXECUTED_QUERY = "search_executed_query"
        internal const val KEY_SELECTED_TAB = "search_selected_tab"
        internal const val KEY_EXECUTED_TAB = "search_executed_tab"
        internal const val KEY_HAS_SEARCHED = "search_has_searched"
        internal const val KEY_SCROLL_INDEX = "search_scroll_index"
        internal const val KEY_SCROLL_OFFSET = "search_scroll_offset"
        internal const val KEY_SESSION_ID = "search_session_id"

        fun provideFactory(repository: AnimeRepository): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val handle = createSavedStateHandle()
                    SearchViewModel(repository, handle)
                }
            }
    }

    @Volatile
    private var repository: AnimeRepository = initialRepository

    private var activeSearchJob: Job? = null
    private var providerObserverJob: Job? = null
    private var verificationObserverJob: Job? = null
    private var latestRequestId: Long = 0L
    private var hasLoadedSessionInMemory: Boolean = false
    private var autoOpenedDialogForQuery: String? = null
    private var retriedAfterVerificationForQuery: String? = null

    private val _uiState: MutableStateFlow<SearchUiState>
    val uiState: StateFlow<SearchUiState>

    init {
        val hiAnimeEnabledNow = initialRepository.isHiAnimeEnabled()
        val initialInputQuery = savedStateHandle.get<String>(KEY_INPUT_QUERY).orEmpty()
        val initialExecutedQuery = savedStateHandle.get<String>(KEY_EXECUTED_QUERY).orEmpty()
        val rawSelectedTab = parseTab(savedStateHandle.get<String>(KEY_SELECTED_TAB), hiAnimeEnabledNow)
        val initialSelectedTab = sanitizeTabForState(rawSelectedTab ?: SearchTab.BOTH, hiAnimeEnabledNow)
        val rawExecutedTab = parseTab(savedStateHandle.get<String>(KEY_EXECUTED_TAB), hiAnimeEnabledNow)
        val initialExecutedTab = rawExecutedTab?.let { sanitizeTabForState(it, hiAnimeEnabledNow) }
        val initialHasSearched = savedStateHandle.get<Boolean>(KEY_HAS_SEARCHED) ?: false
        val initialScrollIndex = (savedStateHandle.get<Int>(KEY_SCROLL_INDEX) ?: 0).coerceAtLeast(0)
        val initialScrollOffset = (savedStateHandle.get<Int>(KEY_SCROLL_OFFSET) ?: 0).coerceAtLeast(0)
        val initialSessionId = savedStateHandle.get<Long>(KEY_SESSION_ID) ?: 0L

        _uiState = MutableStateFlow(
            SearchUiState(
                inputQuery = initialInputQuery,
                executedQuery = initialExecutedQuery,
                selectedTab = initialSelectedTab,
                executedTab = initialExecutedTab,
                results = emptyList(),
                isSearching = false,
                hasSearched = initialHasSearched,
                errorMessage = null,
                scrollFirstVisibleItemIndex = initialScrollIndex,
                scrollFirstVisibleItemOffset = initialScrollOffset,
                searchSessionId = initialSessionId,
                isHiAnimeEnabled = hiAnimeEnabledNow,
                verificationState = initialRepository.miruroVerificationState.value
            )
        )
        uiState = _uiState.asStateFlow()

        observeProviderSettings(initialRepository)
        observeVerificationState(initialRepository)

        if (initialHasSearched && initialExecutedQuery.isNotBlank()) {
            executeSearch(
                queryText = initialExecutedQuery,
                tab = initialExecutedTab ?: initialSelectedTab,
                preserveScrollPosition = true,
                updateInputQuery = false
            )
        }
    }

    private fun observeProviderSettings(targetRepo: AnimeRepository) {
        providerObserverJob?.cancel()
        providerObserverJob = viewModelScope.launch {
            targetRepo.isHiAnimeEnabledFlow.collectLatest { enabled ->
                onHiAnimeEnabledChanged(enabled)
            }
        }
    }

    private fun observeVerificationState(targetRepo: AnimeRepository) {
        verificationObserverJob?.cancel()
        verificationObserverJob = viewModelScope.launch {
            targetRepo.miruroVerificationState.collectLatest { state ->
                _uiState.update { current ->
                    if (current.verificationState == state) current
                    else current.copy(verificationState = state)
                }
            }
        }
    }

    internal fun onHiAnimeEnabledChanged(enabled: Boolean) {
        val current = _uiState.value
        if (current.isHiAnimeEnabled == enabled && (enabled || current.selectedTab != SearchTab.HIANIME)) {
            return
        }

        if (!enabled) {
            val safeSelected = if (current.selectedTab == SearchTab.HIANIME) SearchTab.BOTH else current.selectedTab
            val safeExecuted = if (current.executedTab == SearchTab.HIANIME) SearchTab.BOTH else current.executedTab
            val filteredResults = current.results.filterNot { it.source.isHiAnimeFamily }
            val hadHiAnimeResults = filteredResults.size != current.results.size

            if (current.selectedTab == SearchTab.HIANIME) {
                savedStateHandle[KEY_SELECTED_TAB] = safeSelected.name
                activeSearchJob?.cancel()
            }
            if (current.executedTab == SearchTab.HIANIME) {
                savedStateHandle[KEY_EXECUTED_TAB] = safeExecuted?.name
            }

            _uiState.update { state ->
                state.copy(
                    isHiAnimeEnabled = false,
                    selectedTab = safeSelected,
                    executedTab = safeExecuted,
                    results = if (hadHiAnimeResults) filteredResults else state.results,
                    isSearching = if (current.selectedTab == SearchTab.HIANIME) false else state.isSearching
                )
            }
        } else {
            _uiState.update { state ->
                state.copy(isHiAnimeEnabled = true)
            }
        }
    }

    fun attachRepository(latestRepository: AnimeRepository) {
        if (repository !== latestRepository) {
            repository = latestRepository
            observeProviderSettings(latestRepository)
            observeVerificationState(latestRepository)
        } else {
            // Re-sync in case ProviderManager was bound lazily after ViewModel creation
            val enabledNow = latestRepository.isHiAnimeEnabled()
            if (enabledNow != _uiState.value.isHiAnimeEnabled) {
                onHiAnimeEnabledChanged(enabledNow)
            }
            val verifyNow = latestRepository.miruroVerificationState.value
            if (verifyNow != _uiState.value.verificationState) {
                _uiState.update { it.copy(verificationState = verifyNow) }
            }
        }
    }

    fun refreshProviderState() {
        observeProviderSettings(repository)
        observeVerificationState(repository)
        onHiAnimeEnabledChanged(repository.isHiAnimeEnabled())
    }

    fun requestManualVerification(openGlobalDialog: ((String) -> Unit)? = null) {
        val current = _uiState.value
        val targetQuery = current.executedQuery.ifBlank { current.inputQuery.trim() }.takeIf { it.isNotBlank() }
        repository.getMiruroVerificationController()?.resetSuppressionForManualAction()
        retriedAfterVerificationForQuery = null
        _uiState.update { state ->
            state.copy(
                pendingVerificationQuery = targetQuery,
                showVerificationDialog = openGlobalDialog == null
            )
        }
        openGlobalDialog?.invoke(
            com.example.data.anicli.MiruroProvider.DEFAULT_BASE_URL
        )
    }

    fun onVerificationSucceeded() {
        val pending = _uiState.value.pendingVerificationQuery
            ?: _uiState.value.executedQuery.ifBlank { _uiState.value.inputQuery.trim() }.takeIf { it.isNotBlank() }
        val currentTab = _uiState.value.executedTab ?: _uiState.value.selectedTab
        val shouldRetry = !pending.isNullOrBlank() && retriedAfterVerificationForQuery != pending
        if (shouldRetry) {
            retriedAfterVerificationForQuery = pending
        }
        repository.getMiruroVerificationController()?.resetSuppressionForManualAction()
        _uiState.update { state ->
            state.copy(
                showVerificationDialog = false,
                pendingVerificationQuery = null,
                verificationState = MiruroVerificationState.VERIFIED
            )
        }
        if (shouldRetry && pending != null) {
            executeSearch(
                queryText = pending,
                tab = currentTab,
                preserveScrollPosition = false,
                updateInputQuery = false,
                isVerificationRetry = true
            )
        }
    }

    fun onVerificationCancelled() {
        repository.getMiruroVerificationController()?.onUserCancelled()
        _uiState.update { state ->
            state.copy(
                showVerificationDialog = false,
                pendingVerificationQuery = null
            )
        }
    }

    /**
     * Clears the local dialog flag when handing off to the global verification host
     * without marking the user as having cancelled or suppressing future prompts.
     */
    fun dismissLocalVerificationPromptForGlobalHost() {
        _uiState.update { state ->
            state.copy(
                showVerificationDialog = false,
                pendingVerificationQuery = null
            )
        }
    }

    fun onQueryChanged(newQuery: String) {
        savedStateHandle[KEY_INPUT_QUERY] = newQuery
        _uiState.update { it.copy(inputQuery = newQuery) }
    }

    fun clearQuery() {
        savedStateHandle[KEY_INPUT_QUERY] = ""
        _uiState.update { it.copy(inputQuery = "") }
    }

    fun onTabSelected(tab: SearchTab) {
        val current = _uiState.value
        val safeTab = sanitizeTabForState(tab, repository.isHiAnimeEnabled() || current.isHiAnimeEnabled)
        savedStateHandle[KEY_SELECTED_TAB] = safeTab.name
        _uiState.update { it.copy(selectedTab = safeTab) }

        val trimmed = current.inputQuery.trim()
        if (trimmed.isNotBlank()) {
            val alreadyShowingSameSearch =
                hasLoadedSessionInMemory &&
                    !current.isSearching &&
                    current.hasSearched &&
                    current.errorMessage == null &&
                    current.providerWarning == null &&
                    current.executedQuery == trimmed &&
                    current.executedTab == safeTab

            if (!alreadyShowingSameSearch) {
                executeSearch(
                    queryText = trimmed,
                    tab = safeTab,
                    preserveScrollPosition = false,
                    updateInputQuery = false
                )
            }
        }
    }

    fun performSearch(queryText: String = _uiState.value.inputQuery) {
        val trimmed = queryText.trim()
        if (trimmed.isBlank()) return
        val safeTab = sanitizeTabForState(_uiState.value.selectedTab, repository.isHiAnimeEnabled())
        // Explicit new search action resets per-query retry guard so a manual retry can re-verify once.
        autoOpenedDialogForQuery = null
        retriedAfterVerificationForQuery = null
        executeSearch(
            queryText = trimmed,
            tab = safeTab,
            preserveScrollPosition = false,
            updateInputQuery = true
        )
    }

    fun onScrollPositionChanged(index: Int, offset: Int) {
        val safeIndex = index.coerceAtLeast(0)
        val safeOffset = offset.coerceAtLeast(0)
        val current = _uiState.value
        if (current.scrollFirstVisibleItemIndex == safeIndex &&
            current.scrollFirstVisibleItemOffset == safeOffset
        ) {
            return
        }
        savedStateHandle[KEY_SCROLL_INDEX] = safeIndex
        savedStateHandle[KEY_SCROLL_OFFSET] = safeOffset
        _uiState.update {
            it.copy(
                scrollFirstVisibleItemIndex = safeIndex,
                scrollFirstVisibleItemOffset = safeOffset
            )
        }
    }

    private fun executeSearch(
        queryText: String,
        tab: SearchTab,
        preserveScrollPosition: Boolean,
        updateInputQuery: Boolean,
        isVerificationRetry: Boolean = false
    ) {
        val trimmed = queryText.trim()
        if (trimmed.isBlank()) return

        val repoSnapshot = repository
        val hiAnimeAllowed = repoSnapshot.isHiAnimeEnabled()
        val effectiveTab = sanitizeTabForState(tab, hiAnimeAllowed)

        activeSearchJob?.cancel()
        val requestId = ++latestRequestId

        val current = _uiState.value
        val nextSessionId = if (preserveScrollPosition) current.searchSessionId else current.searchSessionId + 1L
        val nextScrollIndex = if (preserveScrollPosition) current.scrollFirstVisibleItemIndex else 0
        val nextScrollOffset = if (preserveScrollPosition) current.scrollFirstVisibleItemOffset else 0

        if (updateInputQuery) {
            savedStateHandle[KEY_INPUT_QUERY] = trimmed
        }
        savedStateHandle[KEY_EXECUTED_QUERY] = trimmed
        savedStateHandle[KEY_SELECTED_TAB] = effectiveTab.name
        savedStateHandle[KEY_EXECUTED_TAB] = effectiveTab.name
        savedStateHandle[KEY_HAS_SEARCHED] = true
        savedStateHandle[KEY_SESSION_ID] = nextSessionId
        if (!preserveScrollPosition) {
            savedStateHandle[KEY_SCROLL_INDEX] = 0
            savedStateHandle[KEY_SCROLL_OFFSET] = 0
        }

        _uiState.update { state ->
            state.copy(
                inputQuery = if (updateInputQuery) trimmed else state.inputQuery,
                executedQuery = trimmed,
                selectedTab = effectiveTab,
                executedTab = effectiveTab,
                isSearching = true,
                hasSearched = true,
                errorMessage = null,
                providerWarning = null,
                scrollFirstVisibleItemIndex = nextScrollIndex,
                scrollFirstVisibleItemOffset = nextScrollOffset,
                searchSessionId = nextSessionId,
                isHiAnimeEnabled = hiAnimeAllowed
            )
        }

        activeSearchJob = viewModelScope.launch {
            try {
                when (effectiveTab) {
                    SearchTab.ANIMEKO -> {
                        val list = repoSnapshot.searchAnimeko(trimmed)
                        coroutineContext.ensureActive()
                        if (requestId != latestRequestId) return@launch
                        hasLoadedSessionInMemory = true
                        _uiState.update { state ->
                            if (requestId != latestRequestId) state
                            else state.copy(
                                results = list,
                                executedQuery = trimmed,
                                executedTab = effectiveTab,
                                errorMessage = null,
                                providerWarning = null
                            )
                        }
                    }
                    SearchTab.MIRURO -> {
                        val list = repoSnapshot.searchMiruro(trimmed)
                        coroutineContext.ensureActive()
                        if (requestId != latestRequestId) return@launch
                        hasLoadedSessionInMemory = true
                        _uiState.update { state ->
                            if (requestId != latestRequestId) state
                            else state.copy(
                                results = list,
                                executedQuery = trimmed,
                                executedTab = effectiveTab,
                                errorMessage = null,
                                providerWarning = null
                            )
                        }
                    }
                    SearchTab.HIANIME -> {
                        val list = if (repoSnapshot.isHiAnimeEnabled()) {
                            repoSnapshot.searchHiAnime(trimmed)
                        } else {
                            emptyList()
                        }
                        coroutineContext.ensureActive()
                        if (requestId != latestRequestId) return@launch
                        hasLoadedSessionInMemory = true
                        _uiState.update { state ->
                            if (requestId != latestRequestId) state
                            else state.copy(
                                results = list,
                                executedQuery = trimmed,
                                executedTab = effectiveTab,
                                errorMessage = null,
                                providerWarning = null
                            )
                        }
                    }
                    SearchTab.BOTH -> {
                        var animekoError: Throwable? = null
                        var miruroError: Throwable? = null
                        var hiAnimeError: Throwable? = null

                        val animekoResults = try {
                            repoSnapshot.searchAnimeko(trimmed)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Throwable) {
                            animekoError = e
                            emptyList()
                        }
                        coroutineContext.ensureActive()

                        val miruroResults = try {
                            repoSnapshot.searchMiruro(trimmed)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Throwable) {
                            miruroError = e
                            emptyList()
                        }
                        coroutineContext.ensureActive()

                        val hiAnimeEnabled = repoSnapshot.isHiAnimeEnabled()
                        val hiAnimeResults = if (hiAnimeEnabled) {
                            try {
                                repoSnapshot.searchHiAnime(trimmed)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Throwable) {
                                hiAnimeError = e
                                emptyList()
                            }
                        } else {
                            emptyList()
                        }
                        coroutineContext.ensureActive()
                        if (requestId != latestRequestId) return@launch

                        val combined = interleaveDistinctByProviderAndId(
                            miruroResults,
                            animekoResults,
                            hiAnimeResults
                        )
                        val errors = buildList {
                            miruroError?.let { add("Miruro" to it) }
                            animekoError?.let { add("Animeko" to it) }
                            if (hiAnimeEnabled) hiAnimeError?.let { add("HiAnime" to it) }
                        }
                        val miruroChallenged = (miruroError as? MiruroSearchException)?.kind ==
                            MiruroFailureKind.CLOUDFLARE_CHALLENGE
                        val shouldAutoPrompt = miruroChallenged &&
                            !isVerificationRetry &&
                            autoOpenedDialogForQuery != trimmed &&
                            repoSnapshot.getMiruroVerificationController()?.autoPromptSuppressed?.value != true
                        if (shouldAutoPrompt) {
                            autoOpenedDialogForQuery = trimmed
                        }

                        val totalProviders = if (hiAnimeEnabled) 3 else 2
                        hasLoadedSessionInMemory = true
                        _uiState.update { state ->
                            if (requestId != latestRequestId) state
                            else if (combined.isEmpty() && errors.isNotEmpty()) {
                                state.copy(
                                    results = emptyList(),
                                    executedQuery = trimmed,
                                    executedTab = effectiveTab,
                                    errorMessage = if (errors.size == totalProviders) {
                                        errors.joinToString("\n") { (name, err) ->
                                            "$name: ${err.message ?: "Request failed"}"
                                        }
                                    } else {
                                        errors.first().let { (name, err) ->
                                            "$name: ${err.message ?: "Request failed"}"
                                        }
                                    },
                                    providerWarning = null,
                                    verificationState = if (miruroChallenged) {
                                        repoSnapshot.miruroVerificationState.value.takeUnless {
                                            it == MiruroVerificationState.NOT_REQUIRED
                                        } ?: MiruroVerificationState.CHALLENGE_DETECTED
                                    } else state.verificationState,
                                    pendingVerificationQuery = if (shouldAutoPrompt) trimmed else state.pendingVerificationQuery,
                                    showVerificationDialog = if (shouldAutoPrompt) true else state.showVerificationDialog
                                )
                            } else {
                                val warning = if (errors.isNotEmpty()) {
                                    errors.joinToString(" • ") { (name, err) ->
                                        "$name unavailable: ${err.message ?: "request failed"}"
                                    }
                                } else null
                                state.copy(
                                    results = combined,
                                    executedQuery = trimmed,
                                    executedTab = effectiveTab,
                                    errorMessage = null,
                                    providerWarning = warning,
                                    verificationState = if (miruroChallenged) {
                                        repoSnapshot.miruroVerificationState.value.takeUnless {
                                            it == MiruroVerificationState.NOT_REQUIRED
                                        } ?: MiruroVerificationState.CHALLENGE_DETECTED
                                    } else state.verificationState,
                                    pendingVerificationQuery = if (shouldAutoPrompt) trimmed else state.pendingVerificationQuery,
                                    showVerificationDialog = if (shouldAutoPrompt) true else state.showVerificationDialog
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestId != latestRequestId) return@launch
                val isChallenge = (e as? MiruroSearchException)?.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE
                val shouldAutoPrompt = isChallenge &&
                    !isVerificationRetry &&
                    autoOpenedDialogForQuery != trimmed &&
                    repoSnapshot.getMiruroVerificationController()?.autoPromptSuppressed?.value != true
                if (shouldAutoPrompt) {
                    autoOpenedDialogForQuery = trimmed
                }
                hasLoadedSessionInMemory = true
                _uiState.update { state ->
                    if (requestId != latestRequestId) state
                    else state.copy(
                        results = emptyList(),
                        executedQuery = trimmed,
                        executedTab = effectiveTab,
                        errorMessage = e.message ?: "Search failed safely.",
                        providerWarning = null,
                        verificationState = if (isChallenge) {
                            repoSnapshot.miruroVerificationState.value.takeUnless {
                                it == MiruroVerificationState.NOT_REQUIRED
                            } ?: MiruroVerificationState.CHALLENGE_DETECTED
                        } else state.verificationState,
                        pendingVerificationQuery = if (shouldAutoPrompt) trimmed else state.pendingVerificationQuery,
                        showVerificationDialog = if (shouldAutoPrompt) true else state.showVerificationDialog
                    )
                }
            } finally {
                if (requestId == latestRequestId) {
                    _uiState.update { state ->
                        if (requestId != latestRequestId) state
                        else state.copy(isSearching = false)
                    }
                }
            }
        }
    }

    /**
     * Interleaves results from multiple enabled providers while strictly deduplicating
     * by `(source, id)`. Distinct items with identical titles across providers are
     * ALWAYS preserved separately and never merged or overwritten.
     */
    private fun interleaveDistinctByProviderAndId(
        vararg lists: List<AnimeItem>
    ): List<AnimeItem> {
        val seen = HashSet<Pair<AnimeSource, String>>()
        val combined = mutableListOf<AnimeItem>()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) {
                    val item = list[i]
                    val key = item.source to item.id
                    if (seen.add(key)) {
                        combined.add(item)
                    }
                }
            }
        }
        return combined
    }

    internal fun cancelOngoingSearchForDisposable() {
        activeSearchJob?.cancel()
        activeSearchJob = null
    }

    private fun sanitizeTabForState(tab: SearchTab, hiAnimeEnabled: Boolean): SearchTab {
        return if (tab == SearchTab.HIANIME && !hiAnimeEnabled) SearchTab.BOTH else tab
    }

    private fun parseTab(raw: String?, hiAnimeEnabled: Boolean): SearchTab? {
        if (raw.isNullOrBlank()) return null
        if (raw == "ANI_CLI") {
            return if (hiAnimeEnabled) SearchTab.HIANIME else SearchTab.BOTH
        }
        return SearchTab.entries.firstOrNull { it.name == raw }
    }
}

