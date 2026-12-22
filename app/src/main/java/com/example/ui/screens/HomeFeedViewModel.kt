package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.anicli.GlobalVerificationManager
import com.example.data.anicli.MiruroFailureKind
import com.example.data.anicli.MiruroOperationType
import com.example.data.anicli.MiruroProvider
import com.example.data.anicli.MiruroSearchException
import com.example.data.anicli.PendingMiruroOperation
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.FeaturedCarouselBuilder
import com.example.data.models.HomeCategory
import com.example.data.models.MiruroCategoryLink
import com.example.data.models.MiruroHomeCategoryOrdering
import com.example.data.models.ProviderHomeState
import com.example.data.models.ProviderLoadStatus
import com.example.data.repository.AnimeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeFeedUiState(
    val miruro: ProviderHomeState = ProviderHomeState(AnimeSource.MIRURO, ProviderLoadStatus.IDLE),
    val hiAnime: ProviderHomeState = ProviderHomeState(AnimeSource.HIANIME, ProviderLoadStatus.DISABLED),
    val isLoadingSupplementalMiruro: Boolean = false,
    val miruroSupplementalErrors: Map<String, String> = emptyMap(),
    val isLoadingSupplementalHiAnime: Boolean = false,
    val featuredItems: List<AnimeItem> = emptyList(),
    val visibleSectionLimit: Int = DEFAULT_VISIBLE_SECTIONS,
    val isRefreshing: Boolean = false
) {
    /**
     * All loaded Home categories ordered with Miruro strictly prioritized first,
     * followed by HiAnime (when enabled). Animeko is intentionally excluded from Home.
     */
    val orderedCategories: List<HomeCategory>
        get() = buildList {
            addAll(miruro.categories)
            if (hiAnime.status == ProviderLoadStatus.SUCCESS) {
                addAll(hiAnime.categories)
            }
        }

    val visibleCategories: List<HomeCategory>
        get() = orderedCategories.take(visibleSectionLimit.coerceAtLeast(DEFAULT_VISIBLE_SECTIONS))

    val hiddenCategoryCount: Int
        get() = (orderedCategories.size - visibleCategories.size).coerceAtLeast(0)

    val isInitialLoading: Boolean
        get() = featuredItems.isEmpty() &&
            orderedCategories.isEmpty() &&
            (miruro.status == ProviderLoadStatus.LOADING ||
                hiAnime.status == ProviderLoadStatus.LOADING)

    companion object {
        const val DEFAULT_VISIBLE_SECTIONS = 8
        const val SECTION_PAGE_SIZE = 6
    }
}

/**
 * Coordinates independent concurrent Home feed loading across Miruro (primary) and
 * HiAnime (optional secondary). Animeko is excluded from Home and remains available
 * in Search, Details, and the Release Calendar.
 */
class HomeFeedViewModel(
    private val repository: AnimeRepository,
    private val verificationManager: GlobalVerificationManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeFeedUiState())
    val uiState: StateFlow<HomeFeedUiState> = _uiState.asStateFlow()

    private var miruroJob: Job? = null
    private var miruroSupplementalJob: Job? = null
    private val categoryPageJobs = mutableMapOf<String, Job>()
    private var hiAnimeJob: Job? = null
    private var hiAnimeSupplementalJob: Job? = null
    private var hasStartedInitialLoad = false
    private var lastHandledEpoch = 0L

    fun loadIfNeeded() {
        if (hasStartedInitialLoad) {
            syncHiAnimeEnabledState()
            return
        }
        hasStartedInitialLoad = true
        lastHandledEpoch = verificationManager?.verificationEpoch?.value ?: 0L
        loadMiruro(forceRefresh = false)
        loadHiAnime(forceRefresh = false)
    }

    fun syncHiAnimeEnabledState() {
        val enabled = repository.isHiAnimeEnabled()
        val current = _uiState.value.hiAnime
        if (!enabled && current.status != ProviderLoadStatus.DISABLED) {
            hiAnimeJob?.cancel()
            hiAnimeSupplementalJob?.cancel()
            updateState {
                it.copy(
                    hiAnime = ProviderHomeState(AnimeSource.HIANIME, ProviderLoadStatus.DISABLED),
                    isLoadingSupplementalHiAnime = false
                )
            }
        } else if (enabled && current.status == ProviderLoadStatus.DISABLED) {
            loadHiAnime(forceRefresh = false)
        }
    }

    fun retryProvider(source: AnimeSource, forceRefresh: Boolean = true) {
        when (source) {
            AnimeSource.MIRURO -> loadMiruro(forceRefresh = forceRefresh)
            AnimeSource.HIANIME, AnimeSource.ANI_CLI -> loadHiAnime(forceRefresh = forceRefresh)
            AnimeSource.ANIMEKO -> Unit // Animeko is excluded from Home
        }
    }

    fun showMoreSections() {
        _uiState.update { state ->
            state.copy(
                visibleSectionLimit = (state.visibleSectionLimit + HomeFeedUiState.SECTION_PAGE_SIZE)
                    .coerceAtMost(maxOf(state.orderedCategories.size, HomeFeedUiState.DEFAULT_VISIBLE_SECTIONS))
            )
        }
    }

    fun showFewerSections() {
        _uiState.update { state ->
            state.copy(visibleSectionLimit = HomeFeedUiState.DEFAULT_VISIBLE_SECTIONS)
        }
    }

    fun onVerificationEpochChanged(epoch: Long) {
        if (epoch <= lastHandledEpoch) return
        lastHandledEpoch = epoch
        val status = _uiState.value.miruro.status
        if (status == ProviderLoadStatus.NEEDS_VERIFICATION ||
            status == ProviderLoadStatus.ERROR ||
            status == ProviderLoadStatus.EMPTY ||
            status == ProviderLoadStatus.IDLE
        ) {
            loadMiruro(forceRefresh = true)
        }
    }

    private fun loadMiruro(forceRefresh: Boolean) {
        miruroJob?.cancel()
        miruroSupplementalJob?.cancel()
        categoryPageJobs.values.forEach { it.cancel() }
        categoryPageJobs.clear()
        updateState {
            it.copy(
                miruro = it.miruro.copy(
                    status = ProviderLoadStatus.LOADING,
                    errorMessage = null
                ),
                isLoadingSupplementalMiruro = false,
                miruroSupplementalErrors = emptyMap()
            )
        }
        miruroJob = viewModelScope.launch {
            try {
                val categories = MiruroHomeCategoryOrdering.sortAndDeduplicate(
                    FeaturedCarouselBuilder.deduplicateCategories(
                        repository.getHomeCategoriesMiruro(forceRefresh = forceRefresh)
                    )
                )
                val discoveredLinks = repository.getDiscoveredMiruroCategoryLinks()
                if (categories.isNotEmpty()) {
                    verificationManager?.onHealthyMiruroResponse()
                    verificationManager?.clearPendingOperationsOfType(MiruroOperationType.HOME)
                    updateState {
                        it.copy(
                            miruro = ProviderHomeState(
                                source = AnimeSource.MIRURO,
                                status = ProviderLoadStatus.SUCCESS,
                                categories = categories
                            )
                        )
                    }
                } else {
                    updateState {
                        it.copy(
                            miruro = ProviderHomeState(
                                source = AnimeSource.MIRURO,
                                status = ProviderLoadStatus.EMPTY,
                                categories = emptyList()
                            )
                        )
                    }
                }
                launchSupplementalMiruro(
                    existing = categories,
                    discoveredLinks = discoveredLinks,
                    forceRefresh = forceRefresh
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (me: MiruroSearchException) {
                if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                    updateState {
                        it.copy(
                            miruro = it.miruro.copy(
                                status = ProviderLoadStatus.NEEDS_VERIFICATION,
                                errorMessage = "Miruro requires browser verification to load home categories."
                            )
                        )
                    }
                    verificationManager?.notifyChallengeDetected(
                        operation = PendingMiruroOperation(
                            id = "home:miruro",
                            type = MiruroOperationType.HOME,
                            label = "Miruro home categories"
                        )
                    )
                } else {
                    updateState {
                        it.copy(
                            miruro = it.miruro.copy(
                                status = ProviderLoadStatus.ERROR,
                                errorMessage = me.message ?: "Could not load Miruro home feed."
                            )
                        )
                    }
                }
            } catch (t: Throwable) {
                updateState {
                    it.copy(
                        miruro = it.miruro.copy(
                            status = ProviderLoadStatus.ERROR,
                            errorMessage = t.message ?: "Could not load Miruro home feed."
                        )
                    )
                }
            }
        }
    }

    private fun launchSupplementalMiruro(
        existing: List<HomeCategory>,
        discoveredLinks: List<MiruroCategoryLink>,
        forceRefresh: Boolean
    ) {
        if (discoveredLinks.isEmpty()) {
            _uiState.update { it.copy(isLoadingSupplementalMiruro = false) }
            return
        }
        val existingIds = existing.map { it.id }.toSet()
        val existingTitleKeys = existing.map { normalizeTitleKey(it.title) }.toSet()
        val candidates = discoveredLinks
            .filter { link ->
                link.id !in existingIds && normalizeTitleKey(link.title) !in existingTitleKeys
            }
            .distinctBy { it.id }
            .take(MiruroProvider.MAX_SUPPLEMENTAL_CATEGORIES)
        if (candidates.isEmpty()) {
            _uiState.update { it.copy(isLoadingSupplementalMiruro = false) }
            return
        }

        miruroSupplementalJob?.cancel()
        _uiState.update { it.copy(isLoadingSupplementalMiruro = true) }
        miruroSupplementalJob = viewModelScope.launch {
            try {
                for (link in candidates) {
                    val fetched = try {
                        repository.fetchMiruroCategoryLink(link, forceRefresh = forceRefresh)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (me: MiruroSearchException) {
                        if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                            verificationManager?.notifyChallengeDetected(
                                operation = PendingMiruroOperation(
                                    id = "home:miruro:${link.id}",
                                    type = MiruroOperationType.HOME,
                                    label = "Miruro ${link.title}"
                                )
                            )
                            if (_uiState.value.miruro.categories.isEmpty()) {
                                updateState {
                                    it.copy(
                                        miruro = it.miruro.copy(
                                            status = ProviderLoadStatus.NEEDS_VERIFICATION,
                                            errorMessage = "Miruro requires browser verification to load home categories."
                                        )
                                    )
                                }
                            }
                            break
                        } else {
                            _uiState.update { state ->
                                state.copy(
                                    miruroSupplementalErrors = state.miruroSupplementalErrors +
                                        (link.id to (me.message ?: "Could not load ${link.title}."))
                                )
                            }
                            null
                        }
                    } catch (t: Throwable) {
                        _uiState.update { state ->
                            state.copy(
                                miruroSupplementalErrors = state.miruroSupplementalErrors +
                                    (link.id to (t.message ?: "Could not load ${link.title}."))
                            )
                        }
                        null
                    }
                    if (fetched != null && fetched.items.isNotEmpty()) {
                        verificationManager?.onHealthyMiruroResponse()
                        verificationManager?.clearPendingOperationsOfType(MiruroOperationType.HOME)
                        updateState { state ->
                            val merged = MiruroHomeCategoryOrdering.sortAndDeduplicate(
                                FeaturedCarouselBuilder.deduplicateCategories(
                                    state.miruro.categories + fetched
                                )
                            )
                            state.copy(
                                miruro = ProviderHomeState(
                                    source = AnimeSource.MIRURO,
                                    status = ProviderLoadStatus.SUCCESS,
                                    categories = merged
                                )
                            )
                        }
                    }
                }
            } finally {
                _uiState.update { it.copy(isLoadingSupplementalMiruro = false) }
            }
        }
    }

    fun loadMoreForCategory(categoryId: String) {
        val target = _uiState.value.miruro.categories.firstOrNull { it.id == categoryId } ?: return
        if (!target.hasNextPage || target.isLoadingMore) return

        categoryPageJobs.remove(categoryId)?.cancel()
        updateMiruroCategory(categoryId) { it.copy(isLoadingMore = true, loadMoreError = null) }

        categoryPageJobs[categoryId] = viewModelScope.launch {
            try {
                val updated = repository.loadMiruroCategoryNextPage(target)
                if (updated != null) {
                    updateMiruroCategory(categoryId) { updated }
                } else {
                    updateMiruroCategory(categoryId) {
                        it.copy(isLoadingMore = false, hasNextPage = false, nextPageUrl = null)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (me: MiruroSearchException) {
                if (me.kind == MiruroFailureKind.CLOUDFLARE_CHALLENGE) {
                    verificationManager?.notifyChallengeDetected(
                        operation = PendingMiruroOperation(
                            id = "home:miruro:page:$categoryId",
                            type = MiruroOperationType.HOME,
                            label = "Miruro ${target.title}"
                        )
                    )
                    updateMiruroCategory(categoryId) {
                        it.copy(
                            isLoadingMore = false,
                            loadMoreError = "Browser verification required to load more."
                        )
                    }
                } else {
                    updateMiruroCategory(categoryId) {
                        it.copy(
                            isLoadingMore = false,
                            loadMoreError = me.message ?: "Could not load more items."
                        )
                    }
                }
            } catch (t: Throwable) {
                updateMiruroCategory(categoryId) {
                    it.copy(
                        isLoadingMore = false,
                        loadMoreError = t.message ?: "Could not load more items."
                    )
                }
            } finally {
                categoryPageJobs.remove(categoryId)
            }
        }
    }

    private fun updateMiruroCategory(categoryId: String, transform: (HomeCategory) -> HomeCategory) {
        updateState { state ->
            state.copy(
                miruro = state.miruro.copy(
                    categories = state.miruro.categories.map { cat ->
                        if (cat.id == categoryId) transform(cat) else cat
                    }
                )
            )
        }
    }

    private fun normalizeTitleKey(title: String): String {
        return title.trim().lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    private fun loadHiAnime(forceRefresh: Boolean) {
        if (!repository.isHiAnimeEnabled()) {
            hiAnimeJob?.cancel()
            hiAnimeSupplementalJob?.cancel()
            updateState {
                it.copy(
                    hiAnime = ProviderHomeState(AnimeSource.HIANIME, ProviderLoadStatus.DISABLED),
                    isLoadingSupplementalHiAnime = false
                )
            }
            return
        }
        hiAnimeJob?.cancel()
        hiAnimeSupplementalJob?.cancel()
        updateState {
            it.copy(
                hiAnime = it.hiAnime.copy(
                    status = ProviderLoadStatus.LOADING,
                    errorMessage = null
                ),
                isLoadingSupplementalHiAnime = false
            )
        }
        hiAnimeJob = viewModelScope.launch {
            val baseCategories: List<HomeCategory> = try {
                FeaturedCarouselBuilder.deduplicateCategories(
                    repository.getHomeCategoriesHiAnime(forceRefresh = forceRefresh)
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                updateState {
                    it.copy(
                        hiAnime = it.hiAnime.copy(
                            status = ProviderLoadStatus.ERROR,
                            errorMessage = t.message ?: "Could not load HiAnime home feed."
                        ),
                        isLoadingSupplementalHiAnime = false
                    )
                }
                // Still attempt independent supplemental listing endpoints in case /home failed alone.
                launchSupplementalHiAnime(emptyList(), forceRefresh = forceRefresh)
                return@launch
            }

            updateState {
                it.copy(
                    hiAnime = ProviderHomeState(
                        source = AnimeSource.HIANIME,
                        status = if (baseCategories.isNotEmpty()) ProviderLoadStatus.SUCCESS else ProviderLoadStatus.EMPTY,
                        categories = baseCategories
                    )
                )
            }

            launchSupplementalHiAnime(baseCategories, forceRefresh = forceRefresh)
        }
    }

    private fun launchSupplementalHiAnime(
        existing: List<HomeCategory>,
        forceRefresh: Boolean
    ) {
        if (!repository.isHiAnimeEnabled()) return
        hiAnimeSupplementalJob?.cancel()
        _uiState.update { it.copy(isLoadingSupplementalHiAnime = true) }
        hiAnimeSupplementalJob = viewModelScope.launch {
            try {
                val extra = repository.getSupplementalHomeCategoriesHiAnime(
                    existingIds = existing.map { it.id }.toSet(),
                    existingTitles = existing.map { it.title }.toSet(),
                    forceRefresh = forceRefresh
                )
                if (extra.isNotEmpty() && repository.isHiAnimeEnabled()) {
                    val merged = FeaturedCarouselBuilder.deduplicateCategories(existing + extra)
                    updateState {
                        it.copy(
                            hiAnime = ProviderHomeState(
                                source = AnimeSource.HIANIME,
                                status = ProviderLoadStatus.SUCCESS,
                                categories = merged
                            ),
                            isLoadingSupplementalHiAnime = false
                        )
                    }
                } else {
                    _uiState.update { it.copy(isLoadingSupplementalHiAnime = false) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Supplemental section failures never wipe already-loaded /home sections.
                _uiState.update { it.copy(isLoadingSupplementalHiAnime = false) }
            }
        }
    }

    private fun updateState(transform: (HomeFeedUiState) -> HomeFeedUiState) {
        _uiState.update { current ->
            val next = transform(current)
            val featured = FeaturedCarouselBuilder.buildFeaturedItems(
                miruroCategories = next.miruro.categories,
                hiAnimeCategories = next.hiAnime.categories
            )
            next.copy(featuredItems = featured)
        }
    }

    companion object {
        fun provideFactory(
            repository: AnimeRepository,
            verificationManager: GlobalVerificationManager?
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return HomeFeedViewModel(repository, verificationManager) as T
            }
        }
    }
}
