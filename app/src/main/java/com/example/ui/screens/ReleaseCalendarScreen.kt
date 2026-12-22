package com.example.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.example.R
import com.example.data.models.AiringStatus
import com.example.data.models.AnimeItem
import com.example.data.models.CalendarBucket
import com.example.data.models.CalendarFilter
import com.example.data.models.SchedulePrecision
import com.example.data.models.ScheduledEpisodeEntry
import com.example.data.models.TrackedCalendarEntry
import com.example.data.repository.AnimeRepository
import com.example.data.schedule.DayTimelineSlot
import com.example.data.schedule.ReleaseScheduleRepository
import com.example.data.schedule.ReleaseTimeCalculator
import androidx.compose.foundation.layout.navigationBarsPadding
import com.example.ui.components.design.EditorialEmptyState
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassTopBar
import com.example.ui.theme.AniCliGreen
import com.example.ui.theme.LocalGlassPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.TimeZone

private data class ResolvedCalendarRow(
    val entry: TrackedCalendarEntry,
    val displayEpisode: ScheduledEpisodeEntry?,
    val bucket: CalendarBucket,
    val dateIso: String?,
    val sortKey: Long
)

@Composable
fun ReleaseCalendarScreen(
    onAnimeClick: (AnimeItem) -> Unit,
    animeRepository: AnimeRepository? = null,
    modifier: Modifier = Modifier,
    scheduleRepository: ReleaseScheduleRepository? = null,
    initialTimeZone: TimeZone? = null,
    clockProvider: () -> Long = { System.currentTimeMillis() }
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val repository = remember(context, scheduleRepository) {
        scheduleRepository ?: ReleaseScheduleRepository.getInstance(context)
    }
    val resolvedAnimeRepository = remember(context, animeRepository) {
        animeRepository ?: AnimeRepository(context)
    }

    val trackedEntries by repository.trackedEntriesFlow.collectAsState(initial = emptyList())
    val refreshSummary by repository.refreshSummaryFlow.collectAsState()
    val trackedAnimeIds = remember(trackedEntries) {
        trackedEntries.mapTo(hashSetOf()) { it.anime.id }
    }

    var nowUtcMillis by remember { mutableLongStateOf(clockProvider()) }
    var activeTimeZone by remember(initialTimeZone) {
        mutableStateOf(initialTimeZone ?: TimeZone.getDefault())
    }
    var isScreenResumed by remember { mutableStateOf(true) }

    var activeFilter by remember { mutableStateOf(CalendarFilter.ALL) }
    var selectedDayIso by remember { mutableStateOf<String?>(null) }
    var showAddAnimeDialog by remember { mutableStateOf(false) }

    // Listen to system clock / timezone changes while screen is active
    DisposableEffect(context, initialTimeZone) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                nowUtcMillis = clockProvider()
                if (initialTimeZone == null) {
                    activeTimeZone = TimeZone.getDefault()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    // Pause ticker when screen leaves foreground; refresh clock & timezone immediately on resume
    DisposableEffect(lifecycleOwner, initialTimeZone) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isScreenResumed = true
                    nowUtcMillis = clockProvider()
                    if (initialTimeZone == null) {
                        activeTimeZone = TimeZone.getDefault()
                    }
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    isScreenResumed = false
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Fetch missing / stale schedules automatically when tracked anime list changes
    LaunchedEffect(trackedEntries.map { it.anime.id }) {
        if (trackedEntries.isNotEmpty()) {
            repository.refreshTrackedSchedules(forceRefresh = false)
        }
    }

    // Smart adaptive countdown ticker (runs only while visible and exact countdowns exist)
    val visibleSchedules = remember(trackedEntries) {
        trackedEntries.mapNotNull { it.schedule }
    }
    val hasExactSchedules = remember(visibleSchedules) {
        visibleSchedules.any { it.precision == SchedulePrecision.EXACT_UTC_INSTANT }
    }

    val postReleaseRefreshedKeys = remember { mutableSetOf<String>() }

    LaunchedEffect(isScreenResumed, hasExactSchedules, visibleSchedules) {
        if (!isScreenResumed || !hasExactSchedules) return@LaunchedEffect
        while (isActive) {
            val currentNow = clockProvider()
            nowUtcMillis = currentNow

            visibleSchedules.forEach { sched ->
                val target = sched.nextAiringAtUtcMillis
                val nextEp = sched.nextEpisodeNumber
                if (sched.precision == SchedulePrecision.EXACT_UTC_INSTANT &&
                    target != null && nextEp != null &&
                    currentNow >= target && (currentNow - target) < 120_000L
                ) {
                    val key = "${sched.animeId}_$nextEp"
                    if (postReleaseRefreshedKeys.add(key)) {
                        trackedEntries.firstOrNull { it.anime.id == sched.animeId }?.anime?.let { animeItem ->
                            launch { repository.refreshSingleAnimeSchedule(animeItem, forceRefresh = true) }
                        }
                    }
                }
            }

            val nextDelay = ReleaseTimeCalculator.computeNextTickerDelayMs(visibleSchedules, currentNow)
            delay(nextDelay)
        }
    }

    // Resolve buckets & ordering cleanly from UTC instants into activeTimeZone
    val resolvedRows = remember(trackedEntries, nowUtcMillis, activeTimeZone) {
        trackedEntries.map { entry ->
            val schedule = entry.schedule
            if (schedule == null) {
                ResolvedCalendarRow(
                    entry = entry,
                    displayEpisode = null,
                    bucket = CalendarBucket.UNAVAILABLE,
                    dateIso = null,
                    sortKey = Long.MAX_VALUE
                )
            } else {
                val ep = ReleaseTimeCalculator.resolveDisplayEpisode(schedule, nowUtcMillis, activeTimeZone)
                val bucket = ReleaseTimeCalculator.classifyBucket(schedule, nowUtcMillis, activeTimeZone)
                val dateIso = when (ep?.precision) {
                    SchedulePrecision.EXACT_UTC_INSTANT -> ep.airingAtUtcMillis?.let {
                        ReleaseTimeCalculator.toLocalDateIso(it, activeTimeZone)
                    }
                    SchedulePrecision.DATE_ONLY_NO_TIME -> ep.localDateIso
                    else -> null
                }
                val sortKey = ep?.airingAtUtcMillis ?: when {
                    dateIso != null -> {
                        val delta = ReleaseTimeCalculator.calendarDaysFromToday(dateIso, nowUtcMillis, activeTimeZone) ?: 9999
                        nowUtcMillis + delta * 86_400_000L + 43_200_000L
                    }
                    else -> Long.MAX_VALUE
                }
                ResolvedCalendarRow(
                    entry = entry,
                    displayEpisode = ep,
                    bucket = bucket,
                    dateIso = dateIso,
                    sortKey = sortKey
                )
            }
        }
    }

    val filteredRows = remember(resolvedRows, activeFilter, selectedDayIso) {
        resolvedRows.filter { row ->
            val passesFilter = when (activeFilter) {
                CalendarFilter.ALL -> true
                CalendarFilter.TODAY -> row.bucket == CalendarBucket.TODAY
                CalendarFilter.UPCOMING -> row.bucket == CalendarBucket.UPCOMING
                CalendarFilter.COUNTDOWN_ONLY ->
                    row.entry.schedule?.precision == SchedulePrecision.EXACT_UTC_INSTANT &&
                        (row.displayEpisode?.airingAtUtcMillis ?: 0L) > nowUtcMillis
            }
            val passesDay = if (selectedDayIso == null) {
                true
            } else {
                row.dateIso == selectedDayIso
            }
            passesFilter && passesDay
        }
    }

    val todayRows = remember(filteredRows) {
        filteredRows.filter { it.bucket == CalendarBucket.TODAY }.sortedBy { it.sortKey }
    }
    val upcomingGrouped = remember(filteredRows) {
        filteredRows
            .filter { it.bucket == CalendarBucket.UPCOMING }
            .sortedBy { it.sortKey }
            .groupBy { it.dateIso ?: "Upcoming" }
    }
    val unavailableRows = remember(filteredRows) {
        filteredRows
            .filter { it.bucket == CalendarBucket.UNAVAILABLE }
            .sortedBy { it.entry.anime.title.lowercase() }
    }

    val weeklyTimeline = remember(visibleSchedules, nowUtcMillis, activeTimeZone) {
        ReleaseTimeCalculator.buildWeeklyTimeline(visibleSchedules, nowUtcMillis, activeTimeZone)
    }

    fun removeEntryFromCalendar(anime: AnimeItem) {
        scope.launch {
            repository.removeFromCalendar(anime.id)
            val res = snackbarHostState.showSnackbar(
                message = "Removed \"${anime.title}\" from Release Calendar",
                actionLabel = "Undo",
                duration = SnackbarDuration.Short
            )
            if (res == SnackbarResult.ActionPerformed) {
                val restored = repository.addToCalendar(anime)
                if (restored) {
                    repository.refreshSingleAnimeSchedule(anime, forceRefresh = false)
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("release_calendar_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .align(Alignment.TopCenter)
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .testTag("release_calendar_list"),
                contentPadding = PaddingValues(top = 12.dp, bottom = 116.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header with Title, Add Anime button, Timezone info, and Refresh
                item {
                    CalendarHeaderSection(
                        trackedCount = trackedEntries.size,
                        timeZone = activeTimeZone,
                        nowUtcMillis = nowUtcMillis,
                        lastUpdatedUtcMillis = refreshSummary.lastSuccessUtcMillis,
                        isRefreshing = refreshSummary.isRefreshing,
                        onAddAnime = { showAddAnimeDialog = true },
                        onRefresh = {
                            scope.launch { repository.refreshTrackedSchedules(forceRefresh = true) }
                        }
                    )
                }

                // Offline / Cached / Error status banner
                if (refreshSummary.hasNetworkError && trackedEntries.isNotEmpty()) {
                    item {
                        CalendarStatusBanner(
                            isCachedFallback = refreshSummary.hasCachedFallback,
                            errorMessage = refreshSummary.errorMessage ?: "Schedule source unavailable",
                            lastUpdatedUtcMillis = refreshSummary.lastSuccessUtcMillis,
                            timeZone = activeTimeZone,
                            onRetry = {
                                scope.launch { repository.refreshTrackedSchedules(forceRefresh = true) }
                            }
                        )
                    }
                }

                // Weekly Day-of-Week Overview + Filter Chips (when tracked anime exist)
                if (trackedEntries.isNotEmpty()) {
                    item {
                        WeeklyTimelineStrip(
                            slots = weeklyTimeline,
                            selectedDateIso = selectedDayIso,
                            onSelectDate = { dateIso ->
                                selectedDayIso = if (selectedDayIso == dateIso) null else dateIso
                            }
                        )
                    }

                    item {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("calendar_filter_chips")
                        ) {
                            items(CalendarFilter.entries) { filter ->
                                val selected = activeFilter == filter
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        activeFilter = filter
                                        if (filter == CalendarFilter.TODAY) {
                                            selectedDayIso = null
                                        }
                                    },
                                    label = { Text(filter.label, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    ),
                                    modifier = Modifier.testTag("calendar_filter_${filter.name.lowercase()}")
                                )
                            }
                        }
                    }
                }

                // Initial loading indicator when tracked entries exist but nothing cached yet
                if (refreshSummary.isRefreshing && trackedEntries.isNotEmpty() && trackedEntries.all { it.schedule == null }) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 40.dp)
                                .testTag("calendar_loading_indicator"),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "Checking verified episode schedules...",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else if (trackedEntries.isEmpty()) {
                    // Explicit user-controlled Empty State
                    item {
                        EmptyCalendarState(
                            onAddAnime = { showAddAnimeDialog = true }
                        )
                    }
                } else if (todayRows.isEmpty() && upcomingGrouped.isEmpty() && unavailableRows.isEmpty()) {
                    item {
                        FilteredEmptyState(
                            onResetFilter = {
                                activeFilter = CalendarFilter.ALL
                                selectedDayIso = null
                            }
                        )
                    }
                } else {
                    // Section 1: TODAY (only rendered when non-empty)
                    if (todayRows.isNotEmpty()) {
                        item {
                            SectionHeader(
                                title = "Today",
                                count = todayRows.size,
                                accentColor = MaterialTheme.colorScheme.primary,
                                testTag = "calendar_section_today"
                            )
                        }
                        items(todayRows, key = { "today_${it.entry.anime.id}" }) { row ->
                            ReleaseScheduleCard(
                                row = row,
                                nowUtcMillis = nowUtcMillis,
                                timeZone = activeTimeZone,
                                onClick = { onAnimeClick(row.entry.anime) },
                                onRemoveFromCalendar = { removeEntryFromCalendar(row.entry.anime) }
                            )
                        }
                    }

                    // Section 2: UPCOMING grouped by day (only rendered when non-empty)
                    if (upcomingGrouped.isNotEmpty()) {
                        item {
                            SectionHeader(
                                title = "Upcoming",
                                count = upcomingGrouped.values.sumOf { it.size },
                                accentColor = MaterialTheme.colorScheme.secondary,
                                testTag = "calendar_section_upcoming"
                            )
                        }
                        upcomingGrouped.forEach { (dateIso, dayRows) ->
                            item(key = "header_$dateIso") {
                                Text(
                                    text = ReleaseTimeCalculator.formatLocalDateLabel(
                                        dateIso = dateIso,
                                        nowUtcMillis = nowUtcMillis,
                                        timeZone = activeTimeZone
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(top = 4.dp, bottom = 2.dp)
                                        .testTag("calendar_day_header_$dateIso")
                                )
                            }
                            items(dayRows, key = { "upcoming_${dateIso}_${it.entry.anime.id}" }) { row ->
                                ReleaseScheduleCard(
                                    row = row,
                                    nowUtcMillis = nowUtcMillis,
                                    timeZone = activeTimeZone,
                                    onClick = { onAnimeClick(row.entry.anime) },
                                    onRemoveFromCalendar = { removeEntryFromCalendar(row.entry.anime) }
                                )
                            }
                        }
                    }

                    // Section 3: SCHEDULE UNAVAILABLE (only rendered when non-empty)
                    if (unavailableRows.isNotEmpty()) {
                        item {
                            SectionHeader(
                                title = "Schedule Unavailable",
                                count = unavailableRows.size,
                                accentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                testTag = "calendar_section_unavailable"
                            )
                        }
                        items(unavailableRows, key = { "unavail_${it.entry.anime.id}" }) { row ->
                            ReleaseScheduleCard(
                                row = row,
                                nowUtcMillis = nowUtcMillis,
                                timeZone = activeTimeZone,
                                onClick = { onAnimeClick(row.entry.anime) },
                                onRemoveFromCalendar = { removeEntryFromCalendar(row.entry.anime) }
                            )
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 104.dp, start = 16.dp, end = 16.dp)
        )
    }

    if (showAddAnimeDialog) {
        AddAnimeToCalendarDialog(
            animeRepository = resolvedAnimeRepository,
            trackedAnimeIds = trackedAnimeIds,
            onDismiss = { showAddAnimeDialog = false },
            onSelectAnime = { picked ->
                scope.launch {
                    val added = repository.addToCalendar(picked)
                    if (added) {
                        showAddAnimeDialog = false
                        launch {
                            repository.refreshSingleAnimeSchedule(picked, forceRefresh = false)
                        }
                        snackbarHostState.showSnackbar(
                            message = "Added \"${picked.title}\" to Release Calendar",
                            duration = SnackbarDuration.Short
                        )
                        Unit
                    } else {
                        showAddAnimeDialog = false
                        snackbarHostState.showSnackbar(
                            message = "\"${picked.title}\" is already in Release Calendar",
                            duration = SnackbarDuration.Short
                        )
                        Unit
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddAnimeToCalendarDialog(
    animeRepository: AnimeRepository,
    trackedAnimeIds: Set<String>,
    onDismiss: () -> Unit,
    onSelectAnime: (AnimeItem) -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .testTag("calendar_add_anime_dialog"),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                GlassTopBar(
                    title = stringResource(R.string.add_to_release_calendar),
                    navigationIcon = {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("calendar_add_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close"
                            )
                        }
                    }
                )
            }
        ) { innerPadding ->
            SearchScreen(
                repository = animeRepository,
                onAnimeClick = onSelectAnime,
                trackedAnimeIds = trackedAnimeIds,
                emptyHintText = "Search for any anime and tap it to add it to Release Calendar.",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
    }
}

@Composable
private fun CalendarHeaderSection(
    trackedCount: Int,
    timeZone: TimeZone,
    nowUtcMillis: Long,
    lastUpdatedUtcMillis: Long,
    isRefreshing: Boolean,
    onAddAnime: () -> Unit,
    onRefresh: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.release_calendar_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                val subtitlePrefix = when {
                    lastUpdatedUtcMillis > 0L && trackedCount > 0 ->
                        "Updated ${ReleaseTimeCalculator.formatLastUpdated(lastUpdatedUtcMillis, timeZone)}"
                    trackedCount > 0 -> "$trackedCount tracked anime"
                    else -> "Manual tracking"
                }
                Text(
                    text = "$subtitlePrefix • ${ReleaseTimeCalculator.formatTimezoneShortName(timeZone, nowUtcMillis)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilledTonalButton(
                    onClick = onAddAnime,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("calendar_add_anime_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.add_anime),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (trackedCount > 0) {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !isRefreshing,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("calendar_refresh_button")
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh Schedules",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarStatusBanner(
    isCachedFallback: Boolean,
    errorMessage: String,
    lastUpdatedUtcMillis: Long,
    timeZone: TimeZone,
    onRetry: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isCachedFallback) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isCachedFallback) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (isCachedFallback) "calendar_cached_banner" else "calendar_error_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.CloudOff,
                    contentDescription = null,
                    tint = if (isCachedFallback) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = if (isCachedFallback) "Showing cached schedule" else "Unable to refresh schedule",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = if (isCachedFallback) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onErrorContainer
                    )
                    val subtitle = if (isCachedFallback && lastUpdatedUtcMillis > 0L) {
                        "Last updated ${ReleaseTimeCalculator.formatLastUpdated(lastUpdatedUtcMillis, timeZone)} • $errorMessage"
                    } else {
                        errorMessage
                    }
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        color = if (isCachedFallback) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onErrorContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            TextButton(
                onClick = onRetry,
                modifier = Modifier.testTag("calendar_retry_button")
            ) {
                Text(stringResource(R.string.retry), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun WeeklyTimelineStrip(
    slots: List<DayTimelineSlot>,
    selectedDateIso: String?,
    onSelectDate: (String) -> Unit
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("calendar_week_strip")
    ) {
        items(slots, key = { it.dateIso }) { slot ->
            val isSelected = selectedDateIso == slot.dateIso
            val hasReleases = slot.releaseCount > 0
            val glass = LocalGlassPalette.current
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = when {
                    isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                    slot.isToday -> MaterialTheme.colorScheme.surfaceContainerHigh
                    else -> glass.panelFallback
                },
                border = BorderStroke(
                    width = if (isSelected || slot.isToday) 1.dp else 0.75.dp,
                    color = when {
                        isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                        slot.isToday -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                        else -> glass.borderSubtle
                    }
                ),
                modifier = Modifier
                    .width(64.dp)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onSelectDate(slot.dateIso) }
                    .testTag("calendar_day_slot_${slot.dateIso}")
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = slot.shortDayName,
                        fontSize = 11.sp,
                        fontWeight = if (slot.isToday || isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = slot.dayOfMonth,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(4.dp))
                    if (hasReleases) {
                        Box(
                            modifier = Modifier
                                .background(
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                    shape = CircleShape
                                )
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = "${slot.releaseCount}",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                            )
                        }
                    } else {
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    count: Int,
    accentColor: Color,
    testTag: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(width = 4.dp, height = 18.dp)
                .background(accentColor, RoundedCornerShape(2.dp))
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "($count)",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ReleaseScheduleCard(
    row: ResolvedCalendarRow,
    nowUtcMillis: Long,
    timeZone: TimeZone,
    onClick: () -> Unit,
    onRemoveFromCalendar: () -> Unit
) {
    val anime = row.entry.anime
    val schedule = row.entry.schedule
    val displayEp = row.displayEpisode

    GlassPanel(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("calendar_item_card_${anime.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Poster Thumbnail
            Box(
                modifier = Modifier
                    .width(64.dp)
                    .aspectRatio(0.72f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                AsyncImage(
                    model = anime.coverUrl,
                    contentDescription = anime.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(Modifier.width(12.dp))

            // Details & Schedule Precision Info
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = anime.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (schedule != null && schedule.airingStatus != AiringStatus.UNKNOWN) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = when (schedule.airingStatus) {
                            AiringStatus.RELEASING -> AniCliGreen.copy(alpha = 0.16f)
                            AiringStatus.NOT_YET_RELEASED -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f)
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        }
                    ) {
                        Text(
                            text = schedule.airingStatus.displayLabel,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = when (schedule.airingStatus) {
                                AiringStatus.RELEASING -> AniCliGreen
                                AiringStatus.NOT_YET_RELEASED -> MaterialTheme.colorScheme.onTertiaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                when {
                    schedule == null -> {
                        UnavailableBadgeRow(
                            label = "Checking schedule...",
                            isCompleted = false
                        )
                    }
                    displayEp != null && displayEp.precision == SchedulePrecision.EXACT_UTC_INSTANT && displayEp.airingAtUtcMillis != null -> {
                        val countdown = ReleaseTimeCalculator.calculateCountdown(
                            targetUtcMillis = displayEp.airingAtUtcMillis,
                            nowUtcMillis = nowUtcMillis
                        )
                        val localDateTimeStr = ReleaseTimeCalculator.formatLocalDateAndTime(
                            utcMillis = displayEp.airingAtUtcMillis,
                            timeZone = timeZone
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = "EP ${displayEp.episodeNumber}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }

                            if (countdown.isReleased) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = AniCliGreen.copy(alpha = 0.2f),
                                    modifier = Modifier
                                        .semantics(mergeDescendants = true) {}
                                        .testTag("countdown_badge_${anime.id}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            tint = AniCliGreen,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "Released",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = AniCliGreen
                                        )
                                    }
                                }
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier
                                        .semantics(mergeDescendants = true) {}
                                        .testTag("countdown_badge_${anime.id}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Schedule,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "in ${countdown.compactText}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(4.dp))

                        val cacheSuffix = if (schedule.isFromCache) " • Cached" else ""
                        Text(
                            text = "$localDateTimeStr$cacheSuffix",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    displayEp != null && displayEp.precision == SchedulePrecision.DATE_ONLY_NO_TIME && !displayEp.localDateIso.isNullOrBlank() -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = "EP ${displayEp.episodeNumber}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .semantics(mergeDescendants = true) {}
                                    .testTag("date_only_badge_${anime.id}")
                            ) {
                                Text(
                                    text = "Exact time unavailable",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        val dateLabel = ReleaseTimeCalculator.formatLocalDateLabel(
                            dateIso = displayEp.localDateIso,
                            nowUtcMillis = nowUtcMillis,
                            timeZone = timeZone
                        )
                        val cacheSuffix = if (schedule.isFromCache) " • Cached" else ""
                        Text(
                            text = "$dateLabel$cacheSuffix",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    else -> {
                        val isCompleted = schedule.airingStatus == AiringStatus.FINISHED
                        val note = schedule.statusNote.ifBlank {
                            if (isCompleted) "No upcoming episode information" else "Release schedule unavailable"
                        }
                        UnavailableBadgeRow(
                            label = if (schedule.isFromCache) "$note • Cached" else note,
                            isCompleted = isCompleted
                        )
                    }
                }
            }

            // Explicit Remove from Release Calendar action (keeps Favorites, Watchlists & History intact)
            IconButton(
                onClick = onRemoveFromCalendar,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("calendar_remove_button_${anime.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Remove ${anime.title} from Release Calendar",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun UnavailableBadgeRow(
    label: String,
    isCompleted: Boolean
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isCompleted) Icons.Default.CheckCircle else Icons.Default.EventBusy,
                contentDescription = null,
                tint = if (isCompleted) AniCliGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(13.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptyCalendarState(
    onAddAnime: () -> Unit
) {
    GlassPanel(
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp)
            .testTag("calendar_empty_state")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            EditorialEmptyState(
                lottieRes = R.raw.lottie_empty_calendar,
                title = stringResource(R.string.release_calendar_empty_title),
                message = stringResource(R.string.release_calendar_empty_desc)
            )
            Button(
                onClick = onAddAnime,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("calendar_empty_add_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.add_anime),
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun FilteredEmptyState(
    onResetFilter: () -> Unit
) {
    GlassPanel(
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .testTag("calendar_filtered_empty_state")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "No tracked releases match this filter",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onResetFilter) {
                Text("Show All Tracked Anime")
            }
        }
    }
}
