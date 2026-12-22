package com.example.ui.screens.settings

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Api
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.CoreVersionInfo
import com.example.network.AetherScanMode
import com.example.network.AniCoreNetworkManager
import com.example.network.RouteState
import com.example.network.TunnelStatus
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import com.example.network.VpnState
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassTopBar
import com.example.ui.components.design.SectionHeader

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VpnNetworkSettingsPage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val networkManager = remember { AniCoreNetworkManager.getInstance(context) }

    val isVpnEnabled by networkManager.isInternalVpnEnabled.collectAsState()
    val isApiTunnelEnabled by networkManager.isApiTunnelEnabled.collectAsState()
    val showVpnQuickAccess by networkManager.showVpnQuickAccess.collectAsState()
    val vpnState by networkManager.vpnState.collectAsState()
    val providerStatus by networkManager.providerTunnelStatus.collectAsState()
    val apiStatus by networkManager.apiTunnelStatus.collectAsState()
    val providerRouteState by networkManager.providerRouteState.collectAsState()
    val apiRouteState by networkManager.apiRouteState.collectAsState()
    val mediaStreamRouteState by networkManager.mediaStreamRouteState.collectAsState()
    val diagnostics by networkManager.diagnosticInfo.collectAsState()
    val logs by networkManager.logs.collectAsState()
    val coreLogs by networkManager.aetherCoreLogs.collectAsState()
    val scanMode by networkManager.scanMode.collectAsState()
    val advConfig by networkManager.aetherAdvancedConfig.collectAsState()

    val providerTransportLabel = if (advConfig.isAdvancedModeEnabled) {
        advConfig.protocol.displayName
    } else {
        "WireGuard"
    }
    val effectiveScanMode = if (advConfig.isAdvancedModeEnabled) advConfig.scanMode else scanMode

    var selectedLogTab by remember { mutableStateOf(1) } // 0: All, 1: Aether Core, 2: AniCore Manager
    var showAdvancedSettings by remember { mutableStateOf(false) }

    if (showAdvancedSettings) {
        AdvancedAetherSettingsPage(
            onBack = { showAdvancedSettings = false }
        )
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            GlassTopBar(
                title = "VPN & Diagnostics",
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("vpn_network_back_button")) {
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Section 1: Tunnel Configuration (Parts 8, 9, 13)
            SectionHeader(title = "Tunnel Configuration")

            GlassPanel(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    // Provider Tunnel Switch
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Tv,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Provider Tunnel ($providerTransportLabel)",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = when {
                                        !isVpnEnabled -> "Direct (VPN Disabled)"
                                        vpnState == VpnState.CONNECTED && providerStatus == TunnelStatus.CONNECTED ->
                                            "Active on 127.0.0.1:${diagnostics.providerPort}"
                                        vpnState == VpnState.ERROR || providerStatus == TunnelStatus.ERROR ->
                                            "Connection failed — tap Retry"
                                        else ->
                                            "Connecting on 127.0.0.1:${diagnostics.providerPort}..."
                                    },
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Switch(
                            checked = isVpnEnabled,
                            onCheckedChange = { networkManager.setInternalVpnEnabled(it) },
                            modifier = Modifier.testTag("internal_vpn_toggle")
                        )
                    }

                    if (providerStatus == TunnelStatus.ERROR || providerRouteState == RouteState.ROUTE_ERROR) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Provider tunnel or route failed",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                            FilledTonalButton(
                                onClick = { networkManager.retryProviderTunnel() },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_retry_provider")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(12.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Retry", fontSize = 11.sp)
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(Modifier.height(12.dp))

                    // API Tunnel Switch
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Api,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "API Tunnel (Psiphon-over-WARP)",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = when {
                                        !isApiTunnelEnabled -> "Direct (Disabled)"
                                        apiStatus == TunnelStatus.CONNECTED ->
                                            "Active on 127.0.0.1:${diagnostics.apiPort}"
                                        apiStatus == TunnelStatus.ERROR ->
                                            "Failed (Fallback to Provider Tunnel)"
                                        else ->
                                            "Connecting on 127.0.0.1:${diagnostics.apiPort}..."
                                    },
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Switch(
                            checked = isApiTunnelEnabled,
                            onCheckedChange = { networkManager.setApiTunnelEnabled(it) },
                            modifier = Modifier.testTag("api_tunnel_toggle")
                        )
                    }

                    if (apiStatus == TunnelStatus.ERROR || apiRouteState == RouteState.ROUTE_ERROR) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "API tunnel or route failed",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                            FilledTonalButton(
                                onClick = { networkManager.retryApiTunnel() },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_retry_api")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(12.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Retry", fontSize = 11.sp)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(Modifier.height(12.dp))

                    // VPN Quick Access Floating Control Switch (UI visibility only)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Show VPN Quick Access",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Show or hide the floating VPN indicator across Ani-Core. Hiding never disconnects an active VPN tunnel.",
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Switch(
                            checked = showVpnQuickAccess,
                            onCheckedChange = { networkManager.setShowVpnQuickAccess(it) },
                            modifier = Modifier.testTag("vpn_quick_access_toggle")
                        )
                    }
                }
            }

            // Scan Mode Selection Card
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Edge Scan Mode",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (advConfig.isAdvancedModeEnabled) {
                                    "Overridden by Advanced Mode (${advConfig.scanMode.displayName}). Disable Advanced Mode or change Scan Mode inside Advanced Aether Settings."
                                } else {
                                    "Controls how Aether probes and selects Cloudflare edges"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AetherScanMode.entries.forEach { mode ->
                            val isSelected = scanMode == mode
                            Surface(
                                onClick = { networkManager.setScanMode(mode) },
                                enabled = !advConfig.isAdvancedModeEnabled,
                                shape = RoundedCornerShape(10.dp),
                                color = when {
                                    isSelected && !advConfig.isAdvancedModeEnabled -> MaterialTheme.colorScheme.primary
                                    advConfig.isAdvancedModeEnabled && advConfig.scanMode == mode -> MaterialTheme.colorScheme.secondaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                contentColor = when {
                                    isSelected && !advConfig.isAdvancedModeEnabled -> MaterialTheme.colorScheme.onPrimary
                                    advConfig.isAdvancedModeEnabled && advConfig.scanMode == mode -> MaterialTheme.colorScheme.onSecondaryContainer
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.testTag("scan_mode_${mode.name.lowercase()}")
                            ) {
                                Text(
                                    text = mode.displayName,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = effectiveScanMode.description,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            // Advanced Aether Settings Card Entry
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (advConfig.isAdvancedModeEnabled) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    onClick = { showAdvancedSettings = true },
                    color = androidx.compose.ui.graphics.Color.Transparent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_advanced_aether_settings_button")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Tune,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "Advanced Aether Settings",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (advConfig.isAdvancedModeEnabled) {
                                        Spacer(Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = MaterialTheme.colorScheme.primary
                                        ) {
                                            Text(
                                                text = "ACTIVE",
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = if (advConfig.isAdvancedModeEnabled)
                                        "${advConfig.protocol.displayName} • ${advConfig.ipMode.displayName} • ${advConfig.preset.displayName}"
                                    else
                                        "Aether v${CoreVersionInfo.AETHER_VERSION}: WireGuard, MASQUE, gool/NAT64, MIM, Noize & buffers",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = "Open Advanced Settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Section 2: Connection Diagnostics (Parts 6, 7, 12)
            Text(
                text = "Connection Diagnostics & Native Core",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Diagnostic Item 1: Aether Core & Engine
                    DiagnosticStatusBullet(
                        label = "Aether Core Engine",
                        statusText = if (diagnostics.isCoreRunning) "Active (v${diagnostics.aetherVersion} • ${diagnostics.perfProfile})" else "Stopped",
                        isPositive = diagnostics.isCoreRunning,
                        isError = vpnState == VpnState.ERROR
                    )

                    // Diagnostic Item 2: Provider Tunnel & Active Edge
                    DiagnosticStatusBullet(
                        label = "Provider Tunnel ($providerTransportLabel)",
                        statusText = when (providerStatus) {
                            TunnelStatus.CONNECTED -> "Connected${diagnostics.connectedEdgeEndpoint?.let { " • $it" } ?: ""}${diagnostics.wireguardRtt?.let { " ($it)" } ?: ""}"
                            TunnelStatus.CONNECTING -> "Connecting (${effectiveScanMode.displayName} scan)..."
                            TunnelStatus.ERROR -> "Failed"
                            TunnelStatus.DISABLED -> "Disabled"
                        },
                        isPositive = providerStatus == TunnelStatus.CONNECTED,
                        isError = providerStatus == TunnelStatus.ERROR
                    )

                    // Diagnostic Item 3: Provider Route
                    DiagnosticStatusBullet(
                        label = "Provider Route",
                        statusText = when (providerRouteState) {
                            RouteState.ROUTE_ACTIVE -> "Active (Verified SOCKS5 on 1819)"
                            RouteState.ROUTE_READY -> "Configured (Attaching)"
                            RouteState.ROUTE_ERROR -> "Route Error"
                            RouteState.NOT_CONFIGURED -> if (isVpnEnabled) "Inactive" else "Direct Network"
                        },
                        isPositive = providerRouteState == RouteState.ROUTE_ACTIVE,
                        isError = providerRouteState == RouteState.ROUTE_ERROR
                    )

                    // Diagnostic Item 4: API Tunnel
                    DiagnosticStatusBullet(
                        label = "API Tunnel (Psiphon over WARP)",
                        statusText = when (apiStatus) {
                            TunnelStatus.CONNECTED -> "Connected • ${diagnostics.psiphonDetail ?: "Active on 1821"}"
                            TunnelStatus.CONNECTING -> "Negotiating chain (WARP -> Psiphon)..."
                            TunnelStatus.ERROR -> "Failed (Fallback to Provider Tunnel active)"
                            TunnelStatus.DISABLED -> "Disabled"
                        },
                        isPositive = apiStatus == TunnelStatus.CONNECTED,
                        isError = apiStatus == TunnelStatus.ERROR
                    )

                    // Diagnostic Item 5: API Route
                    DiagnosticStatusBullet(
                        label = "API Route",
                        statusText = when (apiRouteState) {
                            RouteState.ROUTE_ACTIVE -> "Active (SOCKS5 on 1821)"
                            RouteState.ROUTE_READY -> "Configured"
                            RouteState.ROUTE_ERROR -> "Route Error"
                            RouteState.NOT_CONFIGURED -> if (isApiTunnelEnabled) "Inactive" else "Direct Network"
                        },
                        isPositive = apiRouteState == RouteState.ROUTE_ACTIVE,
                        isError = apiRouteState == RouteState.ROUTE_ERROR
                    )

                    // Diagnostic Item 6: Media Stream Route (Part 4)
                    DiagnosticStatusBullet(
                        label = "Media Stream Route",
                        statusText = when {
                            mediaStreamRouteState == RouteState.ROUTE_ACTIVE -> "Active (OkHttpDataSource → SOCKS5)"
                            mediaStreamRouteState == RouteState.ROUTE_ERROR -> "Route Error"
                            isVpnEnabled -> "Configured"
                            else -> "Direct Network"
                        },
                        isPositive = mediaStreamRouteState == RouteState.ROUTE_ACTIVE,
                        isError = mediaStreamRouteState == RouteState.ROUTE_ERROR
                    )

                    // Last Error
                    val displayError = diagnostics.lastRouteError ?: diagnostics.lastError
                    if (displayError != null) {
                        Spacer(Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Error,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text("Last Error:", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                                    Text(displayError, fontSize = 11.sp, color = MaterialTheme.colorScheme.onErrorContainer, lineHeight = 14.sp)
                                }
                            }
                        }
                    }
                }
            }

            // Section 3: Diagnostic Logs (Separate Aether-core log stream)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Connection & Core Logs",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            when (selectedLogTab) {
                                1 -> networkManager.clearCoreLogs()
                                2 -> networkManager.clearManagerLogs()
                                else -> networkManager.clearLogs()
                            }
                        },
                        modifier = Modifier.testTag("clear_vpn_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear Logs",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Log stream selection tabs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val tabs = listOf(
                    "Aether Core (${coreLogs.size})",
                    "AniCore Manager (${logs.size})",
                    "All (${coreLogs.size + logs.size})"
                )
                tabs.forEachIndexed { index, tabTitle ->
                    val tabId = when (index) {
                        0 -> 1 // Aether Core
                        1 -> 2 // AniCore Manager
                        else -> 0 // All
                    }
                    val isTabSelected = selectedLogTab == tabId
                    Surface(
                        onClick = { selectedLogTab = tabId },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isTabSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = if (isTabSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("log_tab_$tabId")
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tabTitle,
                                fontSize = 11.sp,
                                fontWeight = if (isTabSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            val displayedLogs = when (selectedLogTab) {
                1 -> coreLogs
                2 -> logs
                else -> (coreLogs + logs).sortedBy { it.timestamp }
            }

            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (selectedLogTab == 1) Color(0xFF121417) else MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                ) {
                    if (displayedLogs.isEmpty()) {
                        Text(
                            text = if (selectedLogTab == 1) "No Aether native core output yet. Start VPN to view libaether.so stream." else "No log entries yet. Toggle VPN to view lifecycle events.",
                            fontSize = 12.sp,
                            color = if (selectedLogTab == 1) Color(0xFF88929A) else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            displayedLogs.takeLast(40).forEach { entry ->
                                val textColor = when {
                                    entry.isError || entry.level == "ERROR" -> Color(0xFFFF5252)
                                    entry.level == "WARN" -> Color(0xFFFFD740)
                                    selectedLogTab == 1 && entry.message.contains("[+]") -> Color(0xFF69F0AE)
                                    selectedLogTab == 1 && entry.message.contains("[*]") -> Color(0xFF40C4FF)
                                    selectedLogTab == 1 -> Color(0xFFE0E0E0)
                                    else -> MaterialTheme.colorScheme.onSurface
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = "[${entry.timestamp}] ",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (selectedLogTab == 1) Color(0xFF757575) else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = entry.message,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (entry.isError) FontWeight.Bold else FontWeight.Normal,
                                        color = textColor
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun DiagnosticStatusBullet(
    label: String,
    statusText: String,
    isPositive: Boolean,
    isError: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )

        val bulletColor = when {
            isError -> Color(0xFFE53935)
            isPositive -> Color(0xFF4CAF50)
            else -> Color.Gray
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(bulletColor, CircleShape)
            )
            Text(
                text = statusText,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = bulletColor
            )
        }
    }
}
