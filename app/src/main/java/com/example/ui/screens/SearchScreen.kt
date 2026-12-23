package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.anicli.GlobalVerificationManager
import com.example.data.anicli.MiruroOperationType
import com.example.data.anicli.MiruroVerificationState
import com.example.data.anicli.PendingMiruroOperation
import com.example.data.models.AnimeItem
import com.example.data.repository.AnimeRepository
import com.example.ui.components.MiruroVerificationDialog
import com.example.ui.components.SubjectCoverCard
import com.example.ui.components.design.EditorialEmptyState
import com.example.ui.components.design.EditorialErrorState
import com.example.ui.components.design.PosterGridSkeleton
import com.example.ui.theme.AniCliGreen
import com.example.ui.theme.AniCoreMotion

enum class SearchTab(val label: String) {
    ANIMEKO("Animeko"),
    MIRURO("Miruro"),
    HIANIME("HiAnime"),
    BOTH("All Sources")
}

private enum class SearchResultSort(val label: String) {
    RELEVANCE("Relevance"),
    RATING("Highest Rated"),
    TITLE("Title A–Z")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    repository: AnimeRepository,
    onAnimeClick: (AnimeItem) -> Unit,
    modifier: Modifier = Modifier,
    trackedAnimeIds: Set<String> = emptySet(),
    emptyHintText: String? = null,
    viewModel: SearchViewModel? = null,
    onOpenDownloads: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    useGlobalVerificationHost: Boolean = false,
) {
    val context = LocalContext.current
    val activeViewModel = if (viewModel != null) {
        viewModel.attachRepository(repository)
        viewModel
    } else {
        val modalViewModel = remember(repository) {
            SearchViewModel(repository, SavedStateHandle())
        }
        DisposableEffect(modalViewModel) {
            onDispose {
                modalViewModel.cancelOngoingSearchForDisposable()
            }
        }
        modalViewModel
    }

    LaunchedEffect(repository) {
        activeViewModel.refreshProviderState()
    }

    val uiState by activeViewModel.uiState.collectAsStateWithLifecycle()
    val visibleTabs = remember(uiState.isHiAnimeEnabled) {
        if (uiState.isHiAnimeEnabled) {
            listOf(SearchTab.ANIMEKO, SearchTab.MIRURO, SearchTab.HIANIME, SearchTab.BOTH)
        } else {
            listOf(SearchTab.ANIMEKO, SearchTab.MIRURO, SearchTab.BOTH)
        }
    }
    val keyboardController = LocalSoftwareKeyboardController.current
    var sortOrder by remember { mutableStateOf(SearchResultSort.RELEVANCE) }
    var showSortMenu by remember { mutableStateOf(false) }

    val displayedResults = remember(uiState.results, sortOrder) {
        when (sortOrder) {
            SearchResultSort.RELEVANCE -> uiState.results
            SearchResultSort.RATING -> uiState.results.sortedByDescending { it.effectiveRating?.normalizedOutOfTen ?: it.rating }
            SearchResultSort.TITLE -> uiState.results.sortedBy { it.title.lowercase() }
        }
    }

    val popularQueries = remember {
        listOf("Naruto", "One Piece", "Bleach", "Dandadan", "Jujutsu Kaisen", "Attack on Titan")
    }

    val isStandaloneTab = viewModel != null

    Column(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isStandaloneTab) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier
            )
            .navigationBarsPadding()
            .padding(top = if (isStandaloneTab) 8.dp else 10.dp)
    ) {
        // Standalone Search Editorial Header (replaces redundant global TopAppBar)
        if (isStandaloneTab) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Search",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (onOpenDownloads != null) {
                    IconButton(
                        onClick = onOpenDownloads,
                        modifier = Modifier.testTag("top_downloads_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FileDownload,
                            contentDescription = "Downloads",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                if (onOpenSettings != null) {
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("top_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.nav_settings),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        // Minimal full-pill search input field (surface-driven, zero harsh border)
        OutlinedTextField(
            value = uiState.inputQuery,
            onValueChange = { activeViewModel.onQueryChanged(it) },
            placeholder = {
                Text(
                    text = stringResource(R.string.search_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingIcon = {
                if (uiState.inputQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { activeViewModel.clearQuery() },
                        modifier = Modifier.testTag("search_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(999.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    keyboardController?.hide()
                    activeViewModel.performSearch(uiState.inputQuery)
                }
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                unfocusedBorderColor = Color.Transparent,
                cursorColor = MaterialTheme.colorScheme.primary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .testTag("search_text_input")
        )

        Spacer(Modifier.height(10.dp))

        // Minimal underline source tabs + sort action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                visibleTabs.forEach { tab ->
                    val isSelected = uiState.selectedTab == tab
                    val activeAccent = when (tab) {
                        SearchTab.MIRURO -> AniCliGreen
                        SearchTab.HIANIME -> MaterialTheme.colorScheme.secondary
                        SearchTab.ANIMEKO, SearchTab.BOTH -> MaterialTheme.colorScheme.primary
                    }
                    val textColor by animateColorAsState(
                        targetValue = if (isSelected) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = AniCoreMotion.fastTween(),
                        label = "search_tab_fg"
                    )
                    val indicatorColor by animateColorAsState(
                        targetValue = if (isSelected) activeAccent else Color.Transparent,
                        animationSpec = AniCoreMotion.fastTween(),
                        label = "search_tab_ind"
                    )

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                keyboardController?.hide()
                                activeViewModel.onTabSelected(tab)
                            }
                            .padding(horizontal = if (visibleTabs.size > 3) 8.dp else 12.dp)
                            .testTag("search_tab_${tab.name.lowercase()}"),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = when (tab) {
                                SearchTab.ANIMEKO -> stringResource(R.string.search_tab_animeko)
                                SearchTab.MIRURO -> stringResource(R.string.search_tab_miruro)
                                SearchTab.HIANIME -> stringResource(R.string.search_tab_hianime)
                                SearchTab.BOTH -> "All"
                            },
                            color = textColor,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .width(24.dp)
                                .height(2.5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(indicatorColor)
                        )
                    }
                }
            }

            if (uiState.results.size > 1) {
                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(
                            imageVector = Icons.Rounded.SwapVert,
                            contentDescription = "Sort results",
                            tint = if (sortOrder == SearchResultSort.RELEVANCE) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        SearchResultSort.entries.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = option.label,
                                        fontWeight = if (sortOrder == option) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (sortOrder == option) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                },
                                onClick = {
                                    sortOrder = option
                                    showSortMenu = false
                                }
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.6.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        )

        Spacer(Modifier.height(10.dp))

        // Quick search suggestions when idle or empty query
        if (!uiState.hasSearched || uiState.results.isEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(popularQueries) { query ->
                    val selected = uiState.inputQuery.equals(query, ignoreCase = true)
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                keyboardController?.hide()
                                activeViewModel.performSearch(query)
                            }
                    ) {
                        Text(
                            text = query,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Results, Skeletons, Empty & Error states
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
        ) {
            when {
                uiState.isSearching -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("search_loading_indicator")
                    ) {
                        PosterGridSkeleton(rows = 3)
                    }
                }

                uiState.hasSearched && displayedResults.isEmpty() -> {
                    if (uiState.errorMessage != null) {
                        val needsVerification = uiState.verificationState == MiruroVerificationState.CHALLENGE_DETECTED ||
                            uiState.verificationState == MiruroVerificationState.SESSION_EXPIRED ||
                            uiState.verificationState == MiruroVerificationState.VERIFICATION_FAILED
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 24.dp)
                                .testTag("search_error_state")
                        ) {
                            EditorialErrorState(
                                message = uiState.errorMessage!!,
                                onRetry = { activeViewModel.performSearch(uiState.inputQuery) }
                            )
                            if (needsVerification) {
                                Spacer(Modifier.height(12.dp))
                                Button(
                                    onClick = { activeViewModel.requestManualVerification() },
                                    modifier = Modifier.testTag("search_verify_miruro_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Security,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Verify Miruro connection")
                                }
                            }
                        }
                    } else {
                        EditorialEmptyState(
                            icon = Icons.Rounded.SearchOff,
                            title = "No matching anime",
                            message = stringResource(R.string.search_empty),
                            footnote = "Miruro streaming engine allows watching any released anime episode.",
                            footnoteColor = AniCliGreen,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(bottom = 80.dp)
                                .testTag("search_empty_state")
                        )
                    }
                }

                !uiState.hasSearched -> {
                    EditorialEmptyState(
                        lottieRes = R.raw.lottie_empty_search,
                        title = "Discover Anime",
                        message = emptyHintText ?: stringResource(R.string.search_dual_source_hint),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(bottom = 80.dp)
                    )
                }

                else -> {
                    val gridState = remember(uiState.searchSessionId) {
                        LazyGridState(
                            firstVisibleItemIndex = uiState.scrollFirstVisibleItemIndex,
                            firstVisibleItemScrollOffset = uiState.scrollFirstVisibleItemOffset
                        )
                    }

                    LaunchedEffect(gridState) {
                        snapshotFlow {
                            gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
                        }.collect { (index, offset) ->
                            activeViewModel.onScrollPositionChanged(index, offset)
                        }
                    }

                    DisposableEffect(gridState) {
                        onDispose {
                            activeViewModel.onScrollPositionChanged(
                                gridState.firstVisibleItemIndex,
                                gridState.firstVisibleItemScrollOffset
                            )
                        }
                    }

                    val needsVerificationBanner = uiState.verificationState == MiruroVerificationState.CHALLENGE_DETECTED ||
                        uiState.verificationState == MiruroVerificationState.SESSION_EXPIRED ||
                        uiState.verificationState == MiruroVerificationState.VERIFICATION_FAILED

                    Column(modifier = Modifier.fillMaxSize()) {
                        if (!uiState.providerWarning.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp)
                                    .testTag("search_provider_warning")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = uiState.providerWarning!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (needsVerificationBanner) {
                                        TextButton(
                                            onClick = {
                                                if (useGlobalVerificationHost) {
                                                    val query = uiState.executedQuery.ifBlank { uiState.inputQuery.trim() }
                                                    activeViewModel.requestManualVerification { url ->
                                                        val mgr = GlobalVerificationManager.getInstance(context)
                                                        mgr.registerPendingOperation(
                                                            PendingMiruroOperation(
                                                                id = "search:${query.ifBlank { "default" }}",
                                                                type = MiruroOperationType.SEARCH,
                                                                label = if (query.isNotBlank()) "Search: $query" else "Miruro search"
                                                            )
                                                        )
                                                        mgr.requestManualVerification(url)
                                                    }
                                                } else {
                                                    activeViewModel.requestManualVerification()
                                                }
                                            },
                                            modifier = Modifier.testTag("search_verify_miruro_button")
                                        ) {
                                            Text("Verify")
                                        }
                                    }
                                }
                            }
                        }

                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 104.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("search_results_grid")
                        ) {
                            items(displayedResults, key = { "${it.source}_${it.id}" }) { anime ->
                                SubjectCoverCard(
                                    anime = anime,
                                    onClick = {
                                        activeViewModel.onScrollPositionChanged(
                                            gridState.firstVisibleItemIndex,
                                            gridState.firstVisibleItemScrollOffset
                                        )
                                        onAnimeClick(anime)
                                    },
                                    isTracked = anime.id in trackedAnimeIds
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Resume search automatically when the single global Miruro verification succeeds.
    val globalVerificationManager = remember(context) { GlobalVerificationManager.getInstance(context) }
    val globalEpoch by globalVerificationManager.verificationEpoch.collectAsStateWithLifecycle()
    val lastHandledEpoch = remember { mutableStateOf(globalEpoch) }
    if (useGlobalVerificationHost) {
        LaunchedEffect(uiState.showVerificationDialog, uiState.pendingVerificationQuery) {
            if (uiState.showVerificationDialog) {
                val query = uiState.pendingVerificationQuery ?: uiState.executedQuery
                activeViewModel.dismissLocalVerificationPromptForGlobalHost()
                globalVerificationManager.notifyChallengeDetected(
                    operation = PendingMiruroOperation(
                        id = "search:${query.ifBlank { "default" }}",
                        type = MiruroOperationType.SEARCH,
                        label = if (query.isNotBlank()) "Search: $query" else "Miruro search"
                    )
                )
            }
        }
        LaunchedEffect(globalEpoch) {
            if (globalEpoch > lastHandledEpoch.value) {
                lastHandledEpoch.value = globalEpoch
                val hasPendingChallenge = uiState.pendingVerificationQuery != null ||
                    uiState.providerWarning?.contains("verification", ignoreCase = true) == true ||
                    uiState.providerWarning?.contains("Cloudflare", ignoreCase = true) == true ||
                    uiState.verificationState == MiruroVerificationState.CHALLENGE_DETECTED ||
                    uiState.verificationState == MiruroVerificationState.SESSION_EXPIRED
                if (hasPendingChallenge) {
                    activeViewModel.onVerificationSucceeded()
                }
            }
        }
    } else if (uiState.showVerificationDialog) {
        MiruroVerificationDialog(
            geckoManager = repository.getMiruroGeckoManager(),
            onVerified = { activeViewModel.onVerificationSucceeded() },
            onCancel = { activeViewModel.onVerificationCancelled() }
        )
    }
}
