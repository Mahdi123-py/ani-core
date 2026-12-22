package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.example.R
import com.example.data.anicli.GlobalVerificationManager
import com.example.data.lists.AnimeListManager
import com.example.data.lists.UserAnimeList
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.data.models.ContinueWatchingEntry
import com.example.data.models.HomeCategory
import com.example.data.models.ProviderLoadStatus
import com.example.data.repository.AnimeRepository
import com.example.ui.components.SubjectCoverCard
import com.example.ui.components.design.HomeScreenSkeleton
import com.example.ui.components.design.SectionHeader
import com.example.ui.components.design.pressScale
import com.example.ui.onboarding.rememberReducedMotionEnabled
import com.example.ui.theme.AniCliGreen
import com.example.ui.theme.AniCoreAmber
import com.example.ui.theme.AniCoreMotion
import com.example.ui.theme.LocalGlassPalette
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    repository: AnimeRepository,
    onAnimeClick: (AnimeItem) -> Unit,
    onContinueWatchingClick: (ContinueWatchingEntry) -> Unit = { entry ->
        onAnimeClick(
            AnimeItem(
                id = entry.animeId,
                title = entry.title,
                coverUrl = entry.coverUrl,
                source = entry.source
            )
        )
    },
    modifier: Modifier = Modifier,
    viewModelOverride: HomeFeedViewModel? = null
) {
    val context = LocalContext.current
    val glass = LocalGlassPalette.current
    val reducedMotion = rememberReducedMotionEnabled()
    val verificationManager = remember(context) { GlobalVerificationManager.getInstance(context) }
    val feedViewModel: HomeFeedViewModel = viewModelOverride ?: viewModel(
        key = "home_feed",
        factory = HomeFeedViewModel.provideFactory(repository, verificationManager)
    )
    val feedState by feedViewModel.uiState.collectAsState()
    val verificationEpoch by verificationManager.verificationEpoch.collectAsState()
    val isHiAnimeEnabled by repository.isHiAnimeEnabledFlow.collectAsState()
    val continueWatching by repository.continueWatchingFlow.collectAsState()

    val listManager = remember { AnimeListManager.getInstance(context) }
    val userLists by listManager.listsFlow.collectAsState()
    val listItems by listManager.itemsFlow.collectAsState()

    var selectedListId by remember(userLists) {
        mutableStateOf(userLists.firstOrNull()?.id ?: AnimeListManager.DEFAULT_FAVORITES_ID)
    }

    var seeAllCategory by remember { mutableStateOf<HomeCategory?>(null) }
    var showCreateListDialog by remember { mutableStateOf(false) }
    var listToRename by remember { mutableStateOf<UserAnimeList?>(null) }
    var listToDelete by remember { mutableStateOf<UserAnimeList?>(null) }
    var newListNameInput by remember { mutableStateOf("") }
    var renameNameInput by remember { mutableStateOf("") }
    var showListOptionsMenu by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        feedViewModel.loadIfNeeded()
    }

    LaunchedEffect(isHiAnimeEnabled) {
        feedViewModel.syncHiAnimeEnabledState()
    }

    LaunchedEffect(verificationEpoch) {
        if (verificationEpoch > 0L) {
            feedViewModel.onVerificationEpochChanged(verificationEpoch)
        }
    }

    if (feedState.isInitialLoading) {
        HomeScreenSkeleton(modifier = modifier.fillMaxSize())
    } else {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .testTag("home_screen_list"),
            contentPadding = PaddingValues(top = 12.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            // 1. Compact Featured Anime Carousel (~1/4 of screen height)
            if (feedState.featuredItems.isNotEmpty()) {
                item(key = "featured_carousel") {
                    FeaturedAnimeCarousel(
                        items = feedState.featuredItems,
                        reducedMotion = reducedMotion,
                        onAnimeClick = onAnimeClick,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
            }

            // 2. Continue Watching
            if (continueWatching.isNotEmpty()) {
                item(key = "continue_watching") {
                    Column(modifier = Modifier.testTag("home_continue_watching_section")) {
                        SectionHeader(
                            title = stringResource(R.string.home_continue_watching),
                            modifier = Modifier.padding(horizontal = 20.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(continueWatching, key = { it.animeId }) { entry ->
                                ContinueWatchingCard(
                                    entry = entry,
                                    onClick = { onContinueWatchingClick(entry) }
                                )
                            }
                        }
                    }
                }
            }

            // 3. Independent Miruro status card (never blocks HiAnime)
            if (feedState.miruro.status == ProviderLoadStatus.NEEDS_VERIFICATION) {
                item(key = "miruro_verification_card") {
                    val verifyMessage = if (isHiAnimeEnabled) {
                        "Complete browser verification to load Miruro categories. HiAnime remains available."
                    } else {
                        "Complete browser verification to load Miruro categories."
                    }
                    ProviderStatusCard(
                        title = "Miruro verification needed",
                        message = verifyMessage,
                        isVerification = true,
                        actionLabel = "Verify",
                        onAction = { verificationManager.requestManualVerification() },
                        cardTestTag = "home_miruro_verify_card",
                        buttonTestTag = "home_miruro_verify_button",
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
            } else if (feedState.miruro.status == ProviderLoadStatus.ERROR) {
                item(key = "miruro_error_card") {
                    ProviderStatusCard(
                        title = "Miruro unavailable",
                        message = feedState.miruro.errorMessage ?: "Could not load Miruro home categories.",
                        isVerification = false,
                        actionLabel = "Retry",
                        onAction = { feedViewModel.retryProvider(AnimeSource.MIRURO) },
                        cardTestTag = "home_miruro_error_card",
                        buttonTestTag = "home_miruro_retry_button",
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
            }

            // 4. Real categories prioritized: Miruro first, then HiAnime (when enabled)
            items(
                items = feedState.visibleCategories,
                key = { it.id }
            ) { category ->
                HomeCategoryRow(
                    category = category,
                    onAnimeClick = onAnimeClick,
                    onSeeAllClick = if (category.items.size > 2 || category.hasNextPage) {
                        { seeAllCategory = category }
                    } else null
                )
            }

            // Lazy expand/collapse controls to keep the Home screen organized
            if (feedState.hiddenCategoryCount > 0) {
                item(key = "home_show_more_sections") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        OutlinedButton(
                            onClick = { feedViewModel.showMoreSections() },
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("home_show_more_sections_button")
                        ) {
                            Text(
                                text = "Show ${feedState.hiddenCategoryCount} more categories",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            } else if (feedState.orderedCategories.size > HomeFeedUiState.DEFAULT_VISIBLE_SECTIONS) {
                item(key = "home_show_fewer_sections") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        TextButton(
                            onClick = { feedViewModel.showFewerSections() },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("home_show_fewer_sections_button")
                        ) {
                            Text(
                                text = "Show fewer categories",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // Non-blocking error card for HiAnime (if enabled)
            if (feedState.hiAnime.status == ProviderLoadStatus.ERROR) {
                item(key = "hianime_error_card") {
                    ProviderStatusCard(
                        title = "HiAnime unavailable",
                        message = feedState.hiAnime.errorMessage ?: "Could not load HiAnime home categories.",
                        isVerification = false,
                        actionLabel = "Retry",
                        onAction = { feedViewModel.retryProvider(AnimeSource.HIANIME) },
                        cardTestTag = "home_hianime_error_card",
                        buttonTestTag = "home_hianime_retry_button",
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
            }

            // 5. Your Lists (preserved)
            item(key = "your_lists") {
                val activeList = userLists.firstOrNull { it.id == selectedListId } ?: userLists.firstOrNull()
                val animeInActiveList = remember(listItems, activeList) {
                    if (activeList != null) listManager.getAnimeInList(activeList.id) else emptyList()
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(AniCoreMotion.standardSpring())
                ) {
                    SectionHeader(
                        title = "Your Lists",
                        modifier = Modifier.padding(horizontal = 20.dp),
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { showCreateListDialog = true },
                                    modifier = Modifier.testTag("create_list_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = "New List",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }

                                if (activeList != null && !activeList.isDefault) {
                                    Box {
                                        IconButton(onClick = { showListOptionsMenu = true }) {
                                            Icon(
                                                imageVector = Icons.Rounded.MoreHoriz,
                                                contentDescription = "List Options",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }

                                        DropdownMenu(
                                            expanded = showListOptionsMenu,
                                            onDismissRequest = { showListOptionsMenu = false },
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("Rename List") },
                                                leadingIcon = {
                                                    Icon(Icons.Rounded.Edit, contentDescription = null)
                                                },
                                                onClick = {
                                                    showListOptionsMenu = false
                                                    renameNameInput = activeList.name
                                                    listToRename = activeList
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Delete List", color = MaterialTheme.colorScheme.error) },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Rounded.DeleteOutline,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.error
                                                    )
                                                },
                                                onClick = {
                                                    showListOptionsMenu = false
                                                    listToDelete = activeList
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    )

                    Spacer(Modifier.height(6.dp))

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(userLists, key = { it.id }) { list ->
                            val count = listItems[list.id]?.size ?: 0
                            val isSelected = list.id == selectedListId
                            val container by animateColorAsState(
                                targetValue = if (isSelected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    Color.Transparent
                                },
                                animationSpec = AniCoreMotion.fastTween(),
                                label = "list_tab_bg"
                            )
                            val labelColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                animationSpec = AniCoreMotion.fastTween(),
                                label = "list_tab_fg"
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = container,
                                border = if (isSelected) null else BorderStroke(0.75.dp, glass.borderSubtle),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { selectedListId = list.id }
                            ) {
                                Text(
                                    text = "${list.name}  $count",
                                    color = labelColor,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    if (animeInActiveList.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(animeInActiveList, key = { "${it.source}_${it.id}" }) { anime ->
                                SubjectCoverCard(
                                    anime = anime,
                                    onClick = { onAnimeClick(anime) },
                                    modifier = Modifier.width(124.dp)
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(horizontal = 20.dp, vertical = 18.dp)
                        ) {
                            Text(
                                text = "Bookmark any anime to save it to ${activeList?.name ?: "this list"}.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Loading footer while additional providers are still streaming in
            if (feedState.miruro.status == ProviderLoadStatus.LOADING ||
                feedState.isLoadingSupplementalMiruro ||
                feedState.hiAnime.status == ProviderLoadStatus.LOADING ||
                feedState.isLoadingSupplementalHiAnime
            ) {
                item(key = "provider_loading_row") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Loading more provider categories...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    // See All modal sheet showing full category grid with live pagination
    seeAllCategory?.let { selected ->
        val category = feedState.orderedCategories.firstOrNull { it.id == selected.id } ?: selected
        ModalBottomSheet(
            onDismissRequest = { seeAllCategory = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = category.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    ProviderSourceBadge(source = category.source)
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .testTag("home_see_all_grid")
                ) {
                    items(category.items, key = { "${it.source}_${it.id}" }) { anime ->
                        SubjectCoverCard(
                            anime = anime,
                            onClick = {
                                seeAllCategory = null
                                onAnimeClick(anime)
                            }
                        )
                    }
                    if (category.loadMoreError != null) {
                        item(
                            key = "see_all_load_more_error_${category.id}",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = category.loadMoreError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                OutlinedButton(
                                    onClick = { feedViewModel.loadMoreForCategory(category.id) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("home_see_all_retry_more_button")
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    } else if (category.isLoadingMore || category.hasNextPage) {
                        item(
                            key = "see_all_load_more_${category.id}",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                OutlinedButton(
                                    onClick = { feedViewModel.loadMoreForCategory(category.id) },
                                    enabled = !category.isLoadingMore,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("home_see_all_load_more_button")
                                ) {
                                    if (category.isLoadingMore) {
                                        CircularProgressIndicator(
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Loading...")
                                    } else {
                                        Text("Load more")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialog: Create New List
    if (showCreateListDialog) {
        AlertDialog(
            onDismissRequest = {
                showCreateListDialog = false
                newListNameInput = ""
            },
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Create List", fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(
                        text = "Name your collection (e.g. Rewatch, Movies):",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = newListNameInput,
                        onValueChange = { newListNameInput = it },
                        label = { Text("List name") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newListNameInput.isNotBlank()) {
                            val created = listManager.createList(newListNameInput.trim())
                            selectedListId = created.id
                            showCreateListDialog = false
                            newListNameInput = ""
                        }
                    },
                    enabled = newListNameInput.isNotBlank(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showCreateListDialog = false
                    newListNameInput = ""
                }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Rename List
    if (listToRename != null) {
        val target = listToRename!!
        AlertDialog(
            onDismissRequest = { listToRename = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Rename List", fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = renameNameInput,
                    onValueChange = { renameNameInput = it },
                    label = { Text("List name") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameNameInput.isNotBlank()) {
                            listManager.renameList(target.id, renameNameInput.trim())
                            listToRename = null
                        }
                    },
                    enabled = renameNameInput.isNotBlank(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { listToRename = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Delete List
    if (listToDelete != null) {
        val target = listToDelete!!
        AlertDialog(
            onDismissRequest = { listToDelete = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Delete List?", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    text = "Delete \"${target.name}\"? Anime inside will stay in your other lists.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        listManager.deleteList(target.id)
                        selectedListId = AnimeListManager.DEFAULT_FAVORITES_ID
                        listToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { listToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FeaturedAnimeCarousel(
    items: List<AnimeItem>,
    reducedMotion: Boolean,
    onAnimeClick: (AnimeItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { items.size })
    val isDragged by pagerState.interactionSource.collectIsDraggedAsState()

    LaunchedEffect(items.size, isDragged, reducedMotion) {
        if (items.size <= 1 || isDragged || reducedMotion) return@LaunchedEffect
        while (true) {
            delay(5_500L)
            val nextPage = (pagerState.currentPage + 1) % items.size
            pagerState.animateScrollToPage(nextPage, animationSpec = tween(420))
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        HorizontalPager(
            state = pagerState,
            pageSpacing = 12.dp,
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .testTag("featured_carousel_pager")
        ) { page ->
            val anime = items[page]
            FeaturedHeroCard(
                anime = anime,
                onClick = { onAnimeClick(anime) },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(if (page == 0) "featured_hero_card" else "featured_hero_card_$page")
            )
        }

        if (items.size > 1) {
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .semantics {
                        contentDescription = "Featured anime ${pagerState.currentPage + 1} of ${items.size}"
                    }
                    .testTag("featured_carousel_indicators")
            ) {
                repeat(items.size) { idx ->
                    val selected = pagerState.currentPage == idx
                    Box(
                        modifier = Modifier
                            .height(6.dp)
                            .width(if (selected) 20.dp else 6.dp)
                            .clip(CircleShape)
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant
                            )
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeCategoryRow(
    category: HomeCategory,
    onAnimeClick: (AnimeItem) -> Unit,
    onSeeAllClick: (() -> Unit)?
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.testTag("home_category_${category.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = category.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                ProviderSourceBadge(source = category.source)
            }
            if (onSeeAllClick != null) {
                TextButton(
                    onClick = onSeeAllClick,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("see_all_${category.id}")
                ) {
                    Text("See All", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(category.items.take(15), key = { "${it.source}_${it.id}" }) { anime ->
                SubjectCoverCard(
                    anime = anime,
                    onClick = { onAnimeClick(anime) },
                    modifier = Modifier.width(124.dp)
                )
            }
        }
    }
}

@Composable
private fun ProviderSourceBadge(source: AnimeSource) {
    val accent = when (source) {
        AnimeSource.MIRURO -> AniCliGreen
        AnimeSource.HIANIME, AnimeSource.ANI_CLI -> MaterialTheme.colorScheme.secondary
        AnimeSource.ANIMEKO -> MaterialTheme.colorScheme.primary
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = accent.copy(alpha = 0.14f)
    ) {
        Text(
            text = source.badgeText,
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ProviderStatusCard(
    title: String,
    message: String,
    isVerification: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    cardTestTag: String,
    buttonTestTag: String,
    modifier: Modifier = Modifier
) {
    val accent = if (isVerification) AniCoreAmber else MaterialTheme.colorScheme.error
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.42f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag(cardTestTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (isVerification) Icons.Rounded.Security else Icons.Rounded.Refresh,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onAction,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(buttonTestTag)
            ) {
                Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
fun FeaturedHeroCard(
    anime: AnimeItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(18.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(210.dp)
            .pressScale(0.985f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = anime.coverUrl,
            contentDescription = anime.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.40f to Color(0x32000000),
                        0.76f to Color(0xBF090B0E),
                        1.0f to Color(0xEC090B0E)
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomStart)
                .padding(16.dp)
        ) {
            val meta = buildList {
                add(anime.source.badgeText)
                if (anime.year.isNotBlank()) add(anime.year)
                anime.effectiveRating?.let { add(it.formatCompact()) }
            }.joinToString("  •  ")

            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(4.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = anime.title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                )

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "Watch",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ContinueWatchingCard(
    entry: ContinueWatchingEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clampedProgress = entry.progressFraction.coerceIn(0f, 1f)
    val accent = if (entry.isAllCompleted) AniCliGreen else MaterialTheme.colorScheme.primary

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .width(236.dp)
            .pressScale(0.97f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("continue_watching_card_${entry.animeId}")
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(56.dp)
                    .height(74.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                AsyncImage(
                    model = entry.coverUrl,
                    contentDescription = entry.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                val subtitleLabel = when {
                    entry.isAllCompleted -> "Done • Ep ${entry.displayEpisodeNumber}"
                    entry.isNextEpisodeAfterCompletion -> "Next • Ep ${entry.displayEpisodeNumber}"
                    else -> "Episode ${entry.displayEpisodeNumber}"
                }
                Text(
                    text = subtitleLabel,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { clampedProgress },
                    color = accent,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .semantics {
                            progressBarRangeInfo = ProgressBarRangeInfo(clampedProgress, 0f..1f)
                        }
                )
            }
        }
    }
}
