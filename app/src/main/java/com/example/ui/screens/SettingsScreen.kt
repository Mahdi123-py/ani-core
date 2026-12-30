package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.CoreVersionInfo
import com.example.data.models.PlaybackStream
import com.example.ui.components.design.GlassTopBar
import com.example.ui.screens.settings.AboutSettingsPage
import com.example.ui.screens.settings.AiTranslationSettingsPage
import com.example.ui.screens.settings.BackupRestoreSettingsPage
import com.example.ui.screens.settings.ContentProvidersSettingsPage
import com.example.ui.screens.settings.DonationsSettingsPage
import com.example.ui.screens.settings.DownloadsSettingsPage
import com.example.ui.screens.settings.HelpSettingsPage
import com.example.ui.screens.settings.PlayerSettingsPage
import com.example.ui.screens.settings.VpnNetworkSettingsPage
import com.example.ui.theme.AniCoreMotion

enum class SettingsCategory {
    MAIN,
    PROVIDERS,
    PLAYER,
    AI_TRANSLATION,
    VPN_NETWORK,
    DOWNLOADS,
    BACKUP_RESTORE,
    DONATIONS,
    HELP,
    ABOUT
}

@Composable
fun SettingsScreen(
    initialCategory: SettingsCategory = SettingsCategory.MAIN,
    highlightedDownloadId: String = "",
    onBackToApp: (() -> Unit)? = null,
    onOpenAppTour: (() -> Unit)? = null,
    onPlayStream: ((PlaybackStream, String, String) -> Unit)? = null,
    onPlayDownloadedRecord: ((com.example.download.model.DownloadRecord, PlaybackStream) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var activeCategory by remember(initialCategory) { mutableStateOf(initialCategory) }

    BackHandler(enabled = activeCategory != SettingsCategory.MAIN) {
        activeCategory = SettingsCategory.MAIN
    }

    AnimatedContent(
        targetState = activeCategory,
        transitionSpec = {
            if (targetState == SettingsCategory.MAIN) {
                fadeIn(AniCoreMotion.fastTween()) togetherWith
                    (slideOutHorizontally(AniCoreMotion.slideOffsetSpring()) { it / 5 } +
                        fadeOut(AniCoreMotion.fastTween()))
            } else {
                (slideInHorizontally(AniCoreMotion.slideOffsetSpring()) { it / 5 } +
                    fadeIn(AniCoreMotion.fastTween())) togetherWith
                    fadeOut(AniCoreMotion.fastTween())
            }
        },
        label = "settings_navigation"
    ) { category ->
        when (category) {
            SettingsCategory.MAIN -> {
                SettingsOverview(
                    onBackToApp = onBackToApp,
                    onNavigateTo = { activeCategory = it },
                    modifier = modifier
                )
            }
            SettingsCategory.PROVIDERS -> {
                ContentProvidersSettingsPage(onBack = { activeCategory = SettingsCategory.MAIN })
            }
            SettingsCategory.PLAYER -> {
                PlayerSettingsPage(onBack = { activeCategory = SettingsCategory.MAIN })
            }
            SettingsCategory.AI_TRANSLATION -> {
                AiTranslationSettingsPage(onBack = { activeCategory = SettingsCategory.MAIN })
            }
            SettingsCategory.VPN_NETWORK -> {
                VpnNetworkSettingsPage(onBack = { activeCategory = SettingsCategory.MAIN })
            }
            SettingsCategory.DOWNLOADS -> {
                DownloadsSettingsPage(
                    onBack = { activeCategory = SettingsCategory.MAIN },
                    highlightedDownloadId = highlightedDownloadId,
                    onPlayStream = onPlayStream,
                    onPlayDownloadedRecord = onPlayDownloadedRecord
                )
            }
            SettingsCategory.BACKUP_RESTORE -> {
                BackupRestoreSettingsPage(onBack = { activeCategory = SettingsCategory.MAIN })
            }
            SettingsCategory.DONATIONS -> {
                DonationsSettingsPage(onBack = { activeCategory = SettingsCategory.MAIN })
            }
            SettingsCategory.HELP -> {
                HelpSettingsPage(
                    onBack = { activeCategory = SettingsCategory.MAIN },
                    onOpenAppTour = onOpenAppTour
                )
            }
            SettingsCategory.ABOUT -> {
                AboutSettingsPage(
                    onBack = { activeCategory = SettingsCategory.MAIN },
                    onOpenAppTour = onOpenAppTour
                )
            }
        }
    }
}

@Composable
private fun SettingsOverview(
    onBackToApp: (() -> Unit)?,
    onNavigateTo: (SettingsCategory) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        GlassTopBar(
            title = "Settings",
            navigationIcon = if (onBackToApp != null) {
                {
                    IconButton(
                        onClick = onBackToApp,
                        modifier = Modifier.testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            } else {
                null
            }
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            // Compact editorial identity row (no giant halo banner)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_anicore_logo),
                        contentDescription = "AniCore Logo",
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_app_name),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = CoreVersionInfo.appVersionWithCoreSummary(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Playback & AI
            SettingsGroup(title = "Playback & AI") {
                SettingsRow(
                    icon = Icons.Rounded.Public,
                    title = "Sources & Providers",
                    subtitle = "Miruro default & optional legacy HiAnime",
                    onClick = { onNavigateTo(SettingsCategory.PROVIDERS) },
                    testTag = "settings_cat_providers"
                )
                SettingsDivider()
                SettingsRow(
                    icon = Icons.Rounded.PlayCircleOutline,
                    title = "Player",
                    subtitle = "Subtitles, keep-awake & auto-next",
                    onClick = { onNavigateTo(SettingsCategory.PLAYER) },
                    testTag = "settings_cat_player"
                )
                SettingsDivider()
                SettingsRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "AI & Translation",
                    subtitle = "Providers, models & subtitle cache",
                    onClick = { onNavigateTo(SettingsCategory.AI_TRANSLATION) },
                    testTag = "settings_cat_ai"
                )
            }

            // Network & Offline
            SettingsGroup(title = "Network & Offline") {
                SettingsRow(
                    icon = Icons.Rounded.Shield,
                    title = "VPN & Network",
                    subtitle = "Internal Aether tunnel & diagnostics",
                    onClick = { onNavigateTo(SettingsCategory.VPN_NETWORK) },
                    testTag = "settings_cat_vpn"
                )
                SettingsDivider()
                SettingsRow(
                    icon = Icons.Rounded.FileDownload,
                    title = "Downloads",
                    subtitle = "Offline episodes & storage manager",
                    onClick = { onNavigateTo(SettingsCategory.DOWNLOADS) },
                    testTag = "settings_cat_downloads"
                )
                SettingsDivider()
                SettingsRow(
                    icon = Icons.Rounded.Backup,
                    title = "Backup & Restore",
                    subtitle = "AES-256 encrypted export & restore (.acbackup)",
                    onClick = { onNavigateTo(SettingsCategory.BACKUP_RESTORE) },
                    testTag = "settings_cat_backup_restore"
                )
            }

            // Support & Information
            SettingsGroup(title = "Support & Info") {
                SettingsRow(
                    icon = Icons.Rounded.FavoriteBorder,
                    title = "Donations",
                    subtitle = "Support Aether & AniCore development",
                    onClick = { onNavigateTo(SettingsCategory.DONATIONS) },
                    testTag = "settings_cat_donations"
                )
                SettingsDivider()
                SettingsRow(
                    icon = Icons.AutoMirrored.Rounded.HelpOutline,
                    title = "Help & User Guide",
                    subtitle = "Searchable guides, verification, Aether & fixes",
                    onClick = { onNavigateTo(SettingsCategory.HELP) },
                    testTag = "settings_cat_help"
                )
                SettingsDivider()
                SettingsRow(
                    icon = Icons.Rounded.Info,
                    title = "About & Attribution",
                    subtitle = "App Tour, core versions & open-source licenses",
                    onClick = { onNavigateTo(SettingsCategory.ABOUT) },
                    testTag = "settings_cat_about"
                )
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        modifier = Modifier.padding(start = 60.dp, end = 16.dp)
    )
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp)
            )
        }

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.5.sp
            )
        }

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = "Open",
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.size(20.dp)
        )
    }
}
