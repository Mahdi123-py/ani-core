package com.example.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.models.PlaybackStream
import com.example.download.DownloadManager
import com.example.download.model.DownloadRecord
import com.example.download.model.DownloadState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import com.example.R
import com.example.download.storage.DownloadStorage
import com.example.ui.components.design.EditorialEmptyState
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassTopBar
import com.example.ui.components.design.LottieOneShotIcon
import com.example.ui.theme.AniCliGreen
import com.example.ui.theme.AniCoreTeal
import com.example.ui.theme.LocalGlassPalette

enum class DownloadFilterTab(val title: String) {
    ALL("All"),
    ACTIVE("Active"),
    QUEUED("Queued"),
    COMPLETED("Completed"),
    FAILED("Failed")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsSettingsPage(
    onBack: () -> Unit,
    onPlayStream: ((PlaybackStream, String, String) -> Unit)? = null,
    onPlayDownloadedRecord: ((DownloadRecord, PlaybackStream) -> Unit)? = null,
    highlightedDownloadId: String = "",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val downloadManager = remember { DownloadManager.getInstance(context) }
    val allDownloads by downloadManager.downloadsFlow.collectAsState()
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var wifiOnly by remember {
        mutableStateOf(downloadManager.repository.isWifiOnly())
    }
    var maxConcurrent by remember {
        mutableIntStateOf(downloadManager.repository.getMaxConcurrent())
    }

    var selectedTab by remember { mutableStateOf(DownloadFilterTab.ALL) }
    var itemToDelete by remember { mutableStateOf<DownloadRecord?>(null) }

    val activeCount = remember(allDownloads) {
        allDownloads.count { it.status == DownloadState.DOWNLOADING || it.status == DownloadState.PAUSED }
    }
    val queuedCount = remember(allDownloads) {
        allDownloads.count { it.status == DownloadState.QUEUED }
    }
    val completedCount = remember(allDownloads) {
        allDownloads.count { it.status == DownloadState.COMPLETED }
    }
    val failedCount = remember(allDownloads) {
        allDownloads.count { it.status == DownloadState.FAILED || it.status == DownloadState.MISSING }
    }

    val filteredList = remember(allDownloads, selectedTab) {
        when (selectedTab) {
            DownloadFilterTab.ALL -> allDownloads.filter { it.status != DownloadState.CANCELED }
            DownloadFilterTab.ACTIVE -> allDownloads.filter {
                it.status == DownloadState.DOWNLOADING || it.status == DownloadState.PAUSED
            }
            DownloadFilterTab.QUEUED -> allDownloads.filter {
                it.status == DownloadState.QUEUED
            }
            DownloadFilterTab.COMPLETED -> allDownloads.filter {
                it.status == DownloadState.COMPLETED
            }
            DownloadFilterTab.FAILED -> allDownloads.filter {
                it.status == DownloadState.FAILED || it.status == DownloadState.MISSING
            }
        }
    }

    LaunchedEffect(highlightedDownloadId, filteredList.size) {
        if (highlightedDownloadId.isNotBlank()) {
            val idx = filteredList.indexOfFirst { it.downloadId == highlightedDownloadId }
            if (idx >= 0) {
                listState.animateScrollToItem(idx)
            } else if (selectedTab != DownloadFilterTab.ALL && allDownloads.any { it.downloadId == highlightedDownloadId }) {
                selectedTab = DownloadFilterTab.ALL
            }
        }
    }

    val storageUsedMb = remember(allDownloads) {
        DownloadStorage.calculateTotalStorageUsed(context) / (1024f * 1024f)
    }

    val glass = LocalGlassPalette.current
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            GlassTopBar(
                title = "Downloads",
                subtitle = buildString {
                    append("$completedCount saved")
                    if (activeCount + queuedCount > 0) {
                        append(" • ${activeCount + queuedCount} active/queued")
                    }
                    if (storageUsedMb > 0.1f) {
                        append(" • ${String.format("%.1f MB", storageUsedMb)}")
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("downloads_settings_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        },
        modifier = modifier
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .navigationBarsPadding()
                .padding(bottom = 8.dp)
        ) {
            // Filter Tabs (All, Active, Queued, Completed, Failed)
            ScrollableTabRow(
                selectedTabIndex = selectedTab.ordinal,
                edgePadding = 12.dp,
                containerColor = glass.barFallback.copy(alpha = 0.65f),
                contentColor = MaterialTheme.colorScheme.primary,
                divider = { HorizontalDivider(color = glass.borderSubtle) }
            ) {
                DownloadFilterTab.entries.forEach { tab ->
                    val badgeCount = when (tab) {
                        DownloadFilterTab.ALL -> allDownloads.count { it.status != DownloadState.CANCELED }
                        DownloadFilterTab.ACTIVE -> activeCount
                        DownloadFilterTab.QUEUED -> queuedCount
                        DownloadFilterTab.COMPLETED -> completedCount
                        DownloadFilterTab.FAILED -> failedCount
                    }
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = tab.title,
                                    fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 13.sp
                                )
                                if (badgeCount > 0) {
                                    Spacer(Modifier.width(4.dp))
                                    Surface(
                                        shape = CircleShape,
                                        color = if (selectedTab == tab) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.padding(start = 2.dp)
                                    ) {
                                        Text(
                                            text = badgeCount.toString(),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (selectedTab == tab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("download_tab_${tab.name.lowercase()}")
                    )
                }
            }

            // Downloads List or Empty State
            if (filteredList.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    EditorialEmptyState(
                        icon = Icons.Default.Download,
                        title = when (selectedTab) {
                            DownloadFilterTab.ALL -> "No downloads yet"
                            DownloadFilterTab.ACTIVE -> "No active downloads"
                            DownloadFilterTab.QUEUED -> "No queued downloads"
                            DownloadFilterTab.COMPLETED -> "No completed downloads"
                            DownloadFilterTab.FAILED -> "No failed downloads"
                        },
                        message = "Tap the Download button on any episode card to configure quality, subtitles, and save it for offline playback."
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(filteredList, key = { it.downloadId }) { item ->
                        DownloadItemCard(
                            item = item,
                            isHighlighted = highlightedDownloadId.isNotBlank() && item.downloadId == highlightedDownloadId,
                            onPlay = {
                                when (val launchResult = downloadManager.resolveOfflinePlaybackForRecord(item.downloadId)) {
                                    is DownloadManager.OfflinePlaybackLaunchResult.Ready -> {
                                        if (onPlayDownloadedRecord != null) {
                                            onPlayDownloadedRecord(launchResult.record, launchResult.stream)
                                        } else {
                                            onPlayStream?.invoke(
                                                launchResult.stream,
                                                launchResult.record.episodeNumber,
                                                "${launchResult.record.animeTitle} - Ep ${launchResult.record.episodeNumber}"
                                            )
                                        }
                                    }
                                    is DownloadManager.OfflinePlaybackLaunchResult.Unavailable -> {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(launchResult.reason)
                                        }
                                    }
                                }
                            },
                            onPause = { downloadManager.pauseDownload(item.downloadId) },
                            onResume = { downloadManager.resumeDownload(item.downloadId) },
                            onCancel = { downloadManager.cancelDownload(item.downloadId) },
                            onRetry = { downloadManager.retryDownload(item.downloadId) },
                            onDelete = { itemToDelete = item }
                        )
                    }
                }
            }

            // Bottom Settings Section (Destination path, Wi-Fi Only, Max Concurrent)
            GlassPanel(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Folder: Downloads/AniCore/<Anime Name>/",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Wifi,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Wi-Fi Only",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Only download when connected to Wi-Fi",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = wifiOnly,
                            onCheckedChange = {
                                wifiOnly = it
                                downloadManager.repository.setWifiOnly(it)
                            },
                            modifier = Modifier.testTag("download_wifi_only_switch")
                        )
                    }

                    Spacer(Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Max Concurrent Downloads",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1, 2, 3).forEach { count ->
                                FilterChip(
                                    selected = maxConcurrent == count,
                                    onClick = {
                                        maxConcurrent = count
                                        downloadManager.repository.setMaxConcurrent(count)
                                    },
                                    label = { Text("$count", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Confirmation dialog for episode-level deletion
    if (itemToDelete != null) {
        val target = itemToDelete!!
        AlertDialog(
            onDismissRequest = { itemToDelete = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text("Delete Episode Downloads?")
            },
            text = {
                Text("Are you sure you want to delete all downloaded files for ${target.animeTitle} • Episode ${target.episodeNumber}? All downloaded video qualities, subtitles, and partial files in E${target.episodeNumber}/ will be permanently removed from your device.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        downloadManager.deleteEpisodeDownloadsAsync(
                            animeId = target.animeId,
                            animeTitle = target.animeTitle,
                            episodeNumber = target.episodeNumber
                        )
                        itemToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_delete_episode_downloads_button")
                ) {
                    Text("Delete Episode")
                }
            },
            dismissButton = {
                TextButton(onClick = { itemToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
fun DownloadItemCard(
    item: DownloadRecord,
    isHighlighted: Boolean = false,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit
) {
    val glass = LocalGlassPalette.current
    GlassPanel(
        shape = RoundedCornerShape(16.dp),
        tint = if (isHighlighted) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        } else {
            glass.panelFallback
        },
        borderColor = if (isHighlighted) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
        } else {
            glass.borderSubtle
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("download_card_${item.downloadId}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Cover Image
                Box(
                    modifier = Modifier
                        .size(54.dp, 72.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                ) {
                    if (item.animeCoverUrl.isNotBlank()) {
                        AsyncImage(
                            model = item.animeCoverUrl,
                            contentDescription = item.animeTitle,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                Spacer(Modifier.width(12.dp))

                // Episode and Status details
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.animeTitle,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        if (item.status == DownloadState.COMPLETED) {
                            LottieOneShotIcon(
                                resId = R.raw.lottie_download_complete,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(2.dp))
                        }
                        DownloadStatusBadge(item.status)
                    }

                    Spacer(Modifier.height(2.dp))

                    Text(
                        text = "Episode ${item.episodeNumber}${if (item.episodeTitle.isNotBlank() && item.episodeTitle != "Episode ${item.episodeNumber}") " • " + item.episodeTitle else ""}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(Modifier.height(4.dp))

                    // Meta: Quality & Subtitle
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.HighQuality,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = item.quality.ifBlank { "Auto" },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Spacer(Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Default.Subtitles,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (item.selectedSubtitleLang == "none") "Sub: None" else item.selectedSubtitleLabel.ifBlank { item.selectedSubtitleLang },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Progress bar and live metrics when downloading, queued, or paused
            if (item.status == DownloadState.DOWNLOADING || item.status == DownloadState.QUEUED || item.status == DownloadState.PAUSED) {
                Spacer(Modifier.height(10.dp))
                if (item.totalBytes > 0L || item.totalSegments > 0) {
                    LinearProgressIndicator(
                        progress = { item.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                }

                Spacer(Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val pct = item.progressPercent
                    val downloadedMb = item.downloadedBytes / (1024f * 1024f)
                    val totalMb = item.totalBytes / (1024f * 1024f)

                    val progressDesc = when {
                        item.totalBytes > 0L -> "$pct% (${String.format("%.1f", downloadedMb)} MB / ${String.format("%.1f", totalMb)} MB)"
                        item.totalSegments > 0 -> "$pct% (${item.downloadedSegments}/${item.totalSegments} segments • ${String.format("%.1f", downloadedMb)} MB)"
                        item.downloadedBytes > 0L -> "${String.format("%.1f", downloadedMb)} MB downloaded"
                        item.status == DownloadState.QUEUED -> "Waiting in queue..."
                        else -> "Starting download..."
                    }

                    Text(
                        text = progressDesc,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Transfer Speed and ETA
                    if (item.status == DownloadState.DOWNLOADING && item.speedBytesPerSec > 0L) {
                        val speedKb = item.speedBytesPerSec / 1024f
                        val speedText = if (speedKb >= 1024f) String.format("%.1f MB/s", speedKb / 1024f) else "${speedKb.toInt()} KB/s"
                        val etaText = if (item.etaSeconds > 0L) {
                            val mins = item.etaSeconds / 60
                            val secs = item.etaSeconds % 60
                            if (mins > 0) "${mins}m ${secs}s" else "${secs}s"
                        } else null

                        Text(
                            text = "$speedText${if (etaText != null) " • ETA $etaText" else ""}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Error info if failed or missing
            if ((item.status == DownloadState.FAILED || item.status == DownloadState.MISSING) && !item.errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = item.errorMessage,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
            )

            // Actions row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (item.status) {
                    DownloadState.DOWNLOADING -> {
                        OutlinedButton(
                            onClick = onPause,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pause", fontSize = 12.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cancel", fontSize = 12.sp)
                        }
                    }
                    DownloadState.PAUSED -> {
                        Button(
                            onClick = onResume,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Resume", fontSize = 12.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cancel", fontSize = 12.sp)
                        }
                    }
                    DownloadState.QUEUED -> {
                        OutlinedButton(
                            onClick = onPause,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pause", fontSize = 12.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cancel", fontSize = 12.sp)
                        }
                    }
                    DownloadState.COMPLETED -> {
                        OutlinedButton(
                            onClick = onDelete,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Delete", fontSize = 12.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onPlay,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("play_download_${item.downloadId}"),
                            contentPadding = PaddingValues(horizontal = 16.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play Offline", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    DownloadState.FAILED, DownloadState.MISSING, DownloadState.CANCELED -> {
                        OutlinedButton(
                            onClick = onDelete,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Delete", fontSize = 12.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onRetry,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Retry", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DownloadStatusBadge(status: DownloadState) {
    val (badgeBg, badgeFg, label) = when (status) {
        DownloadState.COMPLETED -> Triple(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary, "Completed")
        DownloadState.DOWNLOADING -> Triple(MaterialTheme.colorScheme.primary, Color.White, "Downloading")
        DownloadState.QUEUED -> Triple(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant, "Queued")
        DownloadState.PAUSED -> Triple(MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.tertiary, "Paused")
        DownloadState.FAILED -> Triple(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.error, "Failed")
        DownloadState.MISSING -> Triple(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.error, "File Missing")
        DownloadState.CANCELED -> Triple(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant, "Canceled")
    }

    if (label.isNotBlank()) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = badgeBg,
            modifier = Modifier.padding(start = 4.dp)
        ) {
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = badgeFg,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}
