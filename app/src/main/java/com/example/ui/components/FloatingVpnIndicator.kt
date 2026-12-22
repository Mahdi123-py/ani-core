package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.network.AniCoreNetworkManager
import com.example.network.RouteState
import com.example.network.TunnelStatus
import com.example.network.VpnState
import com.example.ui.components.design.GlassContainer
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.aniCoreGlass
import com.example.ui.theme.AniCliGreen
import com.example.ui.theme.AniCoreAmber
import com.example.ui.theme.AniCoreCrimson
import com.example.ui.theme.LocalGlassPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FloatingVpnIndicator(
    modifier: Modifier = Modifier,
    onOpenVpnSettings: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val networkManager = remember { AniCoreNetworkManager.getInstance(context) }

    val isVpnEnabled by networkManager.isInternalVpnEnabled.collectAsState()
    val isApiTunnelEnabled by networkManager.isApiTunnelEnabled.collectAsState()
    val vpnState by networkManager.vpnState.collectAsState()
    val providerStatus by networkManager.providerTunnelStatus.collectAsState()
    val apiStatus by networkManager.apiTunnelStatus.collectAsState()
    val providerRouteState by networkManager.providerRouteState.collectAsState()
    val apiRouteState by networkManager.apiRouteState.collectAsState()
    val diagnostics by networkManager.diagnosticInfo.collectAsState()

    var showControlPopup by remember { mutableStateOf(false) }

    // Floating button reflects the highest-level state truthfully (Part 14)
    val (indicatorColor, indicatorText) = when {
        !isVpnEnabled || vpnState == VpnState.DISABLED -> {
            Pair(AniCoreCrimson, "VPN OFF")
        }
        vpnState == VpnState.STARTING || vpnState == VpnState.CONNECTING ||
        providerRouteState == RouteState.ROUTE_READY || (isApiTunnelEnabled && apiRouteState == RouteState.ROUTE_READY) -> {
            Pair(AniCoreAmber, "Connecting...")
        }
        vpnState == VpnState.ERROR || providerStatus == TunnelStatus.ERROR ||
        providerRouteState == RouteState.ROUTE_ERROR || (isApiTunnelEnabled && apiRouteState == RouteState.ROUTE_ERROR) -> {
            Pair(AniCoreCrimson, "VPN Error")
        }
        vpnState == VpnState.CONNECTED && providerRouteState == RouteState.ROUTE_ACTIVE &&
        (!isApiTunnelEnabled || apiRouteState == RouteState.ROUTE_ACTIVE) -> {
            Pair(AniCliGreen, "VPN ON")
        }
        else -> {
            Pair(AniCoreAmber, "Degraded")
        }
    }

    val glass = LocalGlassPalette.current

    AnimatedVisibility(
        visible = true,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .aniCoreGlass(
                    shape = RoundedCornerShape(999.dp),
                    blurRadius = 20.dp,
                    tintColor = glass.barTint,
                    fallbackColor = glass.barFallback,
                    borderColor = indicatorColor.copy(alpha = 0.45f),
                    borderWidth = 0.9.dp
                )
                .clip(RoundedCornerShape(999.dp))
                .heightIn(min = 48.dp)
                .clickable { showControlPopup = true }
                .testTag("floating_vpn_indicator"),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = "VPN Status",
                    tint = indicatorColor,
                    modifier = Modifier.size(16.dp)
                )

                // Status LED Dot
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(indicatorColor, CircleShape)
                )

                Text(
                    text = indicatorText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }

    // Interactive Control Panel Popup (Parts 8-11)
    if (showControlPopup) {
        BasicAlertDialog(
            onDismissRequest = { showControlPopup = false },
            modifier = Modifier.testTag("vpn_control_popup")
        ) {
            GlassContainer(
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Shield,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "VPN Control",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Aether v${diagnostics.aetherVersion} • WireGuard Core",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        IconButton(
                            onClick = { showControlPopup = false },
                            modifier = Modifier.testTag("vpn_popup_dismiss")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    HorizontalDivider(color = glass.borderSubtle)

                    // 1. Provider Tunnel Control (WireGuard)
                    TunnelControlItem(
                        title = "Provider Tunnel",
                        subtitle = "WireGuard • Port ${diagnostics.providerPort}",
                        isEnabled = isVpnEnabled,
                        tunnelStatus = providerStatus,
                        routeState = providerRouteState,
                        onToggle = { enabled -> networkManager.setInternalVpnEnabled(enabled) },
                        onRetry = { networkManager.retryProviderTunnel() },
                        switchTag = "provider_tunnel_switch",
                        retryTag = "retry_provider_button"
                    )

                    // 2. API Tunnel Control (Psiphon over WARP)
                    TunnelControlItem(
                        title = "API Tunnel",
                        subtitle = "Psiphon-over-WARP • Port ${diagnostics.apiPort}",
                        isEnabled = isApiTunnelEnabled,
                        tunnelStatus = apiStatus,
                        routeState = apiRouteState,
                        onToggle = { enabled -> networkManager.setApiTunnelEnabled(enabled) },
                        onRetry = { networkManager.retryApiTunnel() },
                        switchTag = "api_tunnel_switch",
                        retryTag = "retry_api_button"
                    )

                    // Short error summary if applicable (Part 11)
                    val activeError = diagnostics.lastRouteError ?: diagnostics.lastError
                    if (activeError != null && (providerStatus == TunnelStatus.ERROR || apiStatus == TunnelStatus.ERROR || providerRouteState == RouteState.ROUTE_ERROR)) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f),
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
                                Text(
                                    text = activeError,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }

                    // Bottom actions: Diagnostics Link + Dismiss
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onOpenVpnSettings != null) {
                            TextButton(
                                onClick = {
                                    showControlPopup = false
                                    onOpenVpnSettings()
                                },
                                modifier = Modifier.testTag("open_vpn_diagnostics_button")
                            ) {
                                Text("Diagnostics & Logs")
                            }
                        } else {
                            Spacer(Modifier.width(1.dp))
                        }

                        TextButton(
                            onClick = { showControlPopup = false },
                            modifier = Modifier.testTag("vpn_popup_done_button")
                        ) {
                            Text("Done", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TunnelControlItem(
    title: String,
    subtitle: String,
    isEnabled: Boolean,
    tunnelStatus: TunnelStatus,
    routeState: RouteState,
    onToggle: (Boolean) -> Unit,
    onRetry: () -> Unit,
    switchTag: String,
    retryTag: String
) {
    GlassPanel(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(
                    checked = isEnabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag(switchTag)
                )
            }

            Spacer(Modifier.height(6.dp))

            // Status and independent Retry row (Part 10)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Status badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    when {
                        !isEnabled || tunnelStatus == TunnelStatus.DISABLED -> {
                            Icon(
                                imageVector = Icons.Default.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Text("OFF", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        tunnelStatus == TunnelStatus.CONNECTING || routeState == RouteState.ROUTE_READY -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = AniCoreAmber
                            )
                            Text("Connecting...", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = AniCoreAmber)
                        }
                        tunnelStatus == TunnelStatus.ERROR || routeState == RouteState.ROUTE_ERROR -> {
                            Icon(
                                imageVector = Icons.Default.Error,
                                contentDescription = null,
                                tint = AniCoreCrimson,
                                modifier = Modifier.size(14.dp)
                            )
                            Text("FAILED", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = AniCoreCrimson)
                        }
                        tunnelStatus == TunnelStatus.CONNECTED && routeState == RouteState.ROUTE_ACTIVE -> {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = AniCliGreen,
                                modifier = Modifier.size(14.dp)
                            )
                            Text("Connected • Route Active", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = AniCliGreen)
                        }
                        else -> {
                            Icon(
                                imageVector = Icons.Default.HourglassEmpty,
                                contentDescription = null,
                                tint = AniCoreAmber,
                                modifier = Modifier.size(14.dp)
                            )
                            Text("Negotiating Route...", fontSize = 11.sp, color = AniCoreAmber)
                        }
                    }
                }

                // Independent Retry button if failed
                if (tunnelStatus == TunnelStatus.ERROR || routeState == RouteState.ROUTE_ERROR) {
                    FilledTonalButton(
                        onClick = onRetry,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag(retryTag)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Retry",
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Retry", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
