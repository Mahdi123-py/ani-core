package com.example.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.anicli.AnimeProviderManager
import androidx.compose.material3.Button
import androidx.compose.material.icons.rounded.VerifiedUser
import com.example.data.anicli.GlobalVerificationManager
import com.example.data.anicli.GlobalVerificationState
import com.example.data.anicli.MiruroGeckoManager
import com.example.data.anicli.MiruroVerificationState
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassTopBar
import com.example.ui.components.design.SectionHeader
import com.example.ui.theme.AniCliGreen
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentProvidersSettingsPage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    providerManager: AnimeProviderManager? = null
) {
    val context = LocalContext.current
    val activeManager = remember(context, providerManager) {
        providerManager ?: AnimeProviderManager.getInstance(context)
    }
    val geckoManager = remember(context) { MiruroGeckoManager.getInstance(context) }
    val globalVerificationManager = remember(context) { GlobalVerificationManager.getInstance(context) }
    val hiAnimeEnabled by activeManager.isHiAnimeEnabled.collectAsStateWithLifecycle()
    val verificationState by geckoManager.verificationState.collectAsStateWithLifecycle()
    val globalState by globalVerificationManager.state.collectAsStateWithLifecycle()
    val isClearingData by geckoManager.isClearingData.collectAsStateWithLifecycle()
    val statusMessage by geckoManager.statusMessage.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            GlassTopBar(
                title = "Sources & Providers",
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("providers_settings_back_button")
                    ) {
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            SectionHeader(title = "Primary Sources")

            GlassPanel(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    // Miruro (Default Primary Ani-CLI v5.2 source)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_row_miruro"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VideoLibrary,
                                contentDescription = null,
                                tint = AniCliGreen,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Miruro",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Modern ${AnimeProviderManager.MIRURO_ENGINE_VERSION} engine. Default source for search, streaming, and downloads.",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = AniCliGreen.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "Default",
                                color = AniCliGreen,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    // Animeko (Metadata & Schedule)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_row_animeko"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Animeko",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Bangumi metadata, synopsis, and release schedule catalog.",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                        ) {
                            Text(
                                text = "Enabled",
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            SectionHeader(title = "Miruro Browser Session")

            GlassPanel(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val statusLabel = when (globalState) {
                        GlobalVerificationState.SESSION_READY,
                        GlobalVerificationState.VERIFICATION_COMPLETED -> "Verified"
                        GlobalVerificationState.CHECKING_SESSION -> "Checking"
                        GlobalVerificationState.MANUAL_VERIFICATION_IN_PROGRESS -> "In progress"
                        GlobalVerificationState.SESSION_EXPIRED -> "Session expired"
                        GlobalVerificationState.VERIFICATION_REQUIRED,
                        GlobalVerificationState.MANUAL_VERIFICATION_REQUIRED -> "Verification needed"
                        GlobalVerificationState.VERIFICATION_FAILED -> "Not verified"
                        GlobalVerificationState.UNKNOWN -> when (verificationState) {
                            MiruroVerificationState.VERIFIED -> "Verified"
                            MiruroVerificationState.CHALLENGE_DETECTED -> "Verification needed"
                            MiruroVerificationState.SESSION_EXPIRED -> "Session expired"
                            MiruroVerificationState.WAITING_FOR_USER -> "Waiting"
                            MiruroVerificationState.VERIFYING -> "Checking"
                            MiruroVerificationState.VERIFICATION_FAILED -> "Not verified"
                            MiruroVerificationState.NOT_REQUIRED -> "Not checked"
                        }
                    }
                    val badgeColor = when {
                        statusLabel == "Verified" -> AniCliGreen.copy(alpha = 0.16f)
                        statusLabel in listOf("Verification needed", "Session expired", "Not verified") ->
                            MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                    val badgeTextColor = when {
                        statusLabel == "Verified" -> AniCliGreen
                        statusLabel in listOf("Verification needed", "Session expired", "Not verified") ->
                            MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "GeckoView Browser Profile",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Stores Miruro verification cookies and site data privately inside Ani-Core (GeckoView ${MiruroGeckoManager.GECKOVIEW_VERSION.substringBefore('.')}).",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = badgeColor
                        ) {
                            Text(
                                text = statusLabel,
                                color = badgeTextColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Text(
                        text = "Miruro verification may be required again later when Cloudflare expires the session or after clearing browser data.",
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Button(
                        onClick = { globalVerificationManager.requestManualVerification() },
                        enabled = !isClearingData &&
                            globalState != GlobalVerificationState.CHECKING_SESSION,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("miruro_verify_now_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Verify Now")
                    }

                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                geckoManager.clearMiruroBrowserData()
                                globalVerificationManager.onBrowserDataCleared()
                            }
                        },
                        enabled = !isClearingData,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("clear_miruro_browser_data_button")
                    ) {
                        if (isClearingData) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Clearing browser data...")
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Clear Miruro Browser Data")
                        }
                    }

                    if (!statusMessage.isNullOrBlank()) {
                        Text(
                            text = statusMessage!!,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("miruro_browser_data_status")
                        )
                    }
                }
            }

            SectionHeader(title = "Additional Sources")

            GlassPanel(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_row_hianime"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "HiAnime",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "Optional additional provider (Recommended) • ${AnimeProviderManager.HIANIME_ENGINE_VERSION}. Miruro stays your primary Home provider either way.",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = hiAnimeEnabled,
                            onCheckedChange = { enabled ->
                                activeManager.setHiAnimeEnabled(enabled)
                            },
                            modifier = Modifier.testTag("toggle_hianime_provider")
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (hiAnimeEnabled) {
                                "HiAnime is active. It appears alongside Miruro in supported Home sections, Search, and provider filters without merging entries across providers. Turning this off will not interrupt an active playback session."
                            } else {
                                "HiAnime is off. No HiAnime Home sections, searches, background requests, or provider filters are active. Saved HiAnime items in your library remain accessible."
                            },
                            fontSize = 11.5.sp,
                            lineHeight = 15.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }
    }
}
