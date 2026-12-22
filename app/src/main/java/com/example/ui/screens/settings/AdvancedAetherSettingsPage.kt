package com.example.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.network.AetherAdvancedConfig
import com.example.network.AetherConfigMapper
import com.example.network.AetherIpMode
import com.example.network.AetherLogLevel
import com.example.network.AetherNoizeProfile
import com.example.network.AetherOpener
import com.example.network.AetherPerfProfile
import com.example.network.AetherPreset
import com.example.network.AetherProtocol
import com.example.network.AetherScanMode
import com.example.network.AniCoreNetworkManager
import com.example.network.SUPPORTED_NAT64_COUNTRIES
import androidx.compose.foundation.layout.navigationBarsPadding
import com.example.network.VpnState
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassTopBar
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdvancedAetherSettingsPage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val networkManager = remember { AniCoreNetworkManager.getInstance(context) }
    val persistedConfig by networkManager.aetherAdvancedConfig.collectAsState()
    val diagnosticInfo by networkManager.diagnosticInfo.collectAsState()
    val isVpnEnabled by networkManager.isInternalVpnEnabled.collectAsState()
    val isApiTunnelEnabled by networkManager.isApiTunnelEnabled.collectAsState()
    val basicScanMode by networkManager.scanMode.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Local working copy edited before saving/applying
    var workingConfig by remember(persistedConfig) { mutableStateOf(persistedConfig) }
    val hasUnsavedChanges = workingConfig != persistedConfig
    var validationError by remember { mutableStateOf<String?>(null) }
    var showResetDialog by remember { mutableStateOf(false) }

    // Clean expandable hierarchy: General + currently relevant protocol expanded; Expert & Diagnostics collapsed
    var expandGeneral by remember { mutableStateOf(true) }
    var expandWireGuard by remember(workingConfig.protocol) {
        mutableStateOf(workingConfig.protocol == AetherProtocol.WIREGUARD || workingConfig.protocol == AetherProtocol.GOOL)
    }
    var expandMasque by remember(workingConfig.protocol) {
        mutableStateOf(workingConfig.protocol == AetherProtocol.MASQUE || (workingConfig.protocol == AetherProtocol.GOOL && !workingConfig.gool.classicMode) || workingConfig.protocol == AetherProtocol.MIM)
    }
    var expandGool by remember(workingConfig.protocol) {
        mutableStateOf(workingConfig.protocol == AetherProtocol.GOOL)
    }
    var expandMim by remember(workingConfig.protocol) {
        mutableStateOf(workingConfig.protocol == AetherProtocol.MIM)
    }
    var expandPsiphon by remember { mutableStateOf(false) }
    var expandNetwork by remember { mutableStateOf(false) }
    var expandPerformance by remember { mutableStateOf(false) }
    var expandDiagnostics by remember { mutableStateOf(false) }

    val tunnelCurrentlyActive = isVpnEnabled &&
        (diagnosticInfo.vpnState == VpnState.CONNECTED || diagnosticInfo.vpnState == VpnState.STARTING || diagnosticInfo.vpnState == VpnState.CONNECTING)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            GlassTopBar(
                title = "Advanced Aether Settings",
                subtitle = "Aether v${diagnosticInfo.aetherVersion} • Native Core Configuration",
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("adv_settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showResetDialog = true },
                        modifier = Modifier.testTag("adv_settings_reset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.RestartAlt,
                            contentDescription = "Reset to Defaults"
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            GlassPanel(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (validationError != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("adv_settings_validation_error")
                        ) {
                            Text(
                                text = validationError ?: "",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                workingConfig = persistedConfig
                                validationError = null
                            },
                            enabled = hasUnsavedChanges,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("adv_settings_revert_button")
                        ) {
                            Text("Discard")
                        }

                        Button(
                            onClick = {
                                val err = workingConfig.validate()
                                if (err != null) {
                                    validationError = err
                                } else {
                                    validationError = null
                                    val savedErr = networkManager.updateAetherAdvancedConfig(workingConfig)
                                    if (savedErr != null) {
                                        validationError = savedErr
                                    } else {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                if (tunnelCurrentlyActive) {
                                                    "Settings saved — restarting tunnel to apply"
                                                } else {
                                                    "Settings saved for next tunnel start"
                                                }
                                            )
                                        }
                                    }
                                }
                            },
                            enabled = hasUnsavedChanges,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("adv_settings_apply_button")
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (tunnelCurrentlyActive) "Apply & Restart" else "Save Settings")
                        }
                    }

                    if (hasUnsavedChanges) {
                        Text(
                            text = if (tunnelCurrentlyActive) {
                                "Active tunnel detected: applying changes will briefly disconnect and restart Aether."
                            } else {
                                "Tunnel is currently stopped: saved settings will apply on the next connection."
                            },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .testTag("adv_apply_behavior_hint")
                        )
                    }
                }
            }
        },
        modifier = modifier
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Honest Tunnel Lifecycle & Behavior Notice
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (tunnelCurrentlyActive) {
                        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = if (tunnelCurrentlyActive) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = if (tunnelCurrentlyActive) {
                            "Aether tunnel is active (${diagnosticInfo.activeProtocol}). Pressing Apply & Restart saves changes and restarts the native core to reconnect."
                        } else {
                            "Changes here only take effect when Enable Advanced Mode is turned on. If you only need standard streaming, leave Advanced Mode off."
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = 16.sp
                    )
                }
            }

            // Master Switch
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (workingConfig.isAdvancedModeEnabled) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ),
                modifier = Modifier.fillMaxWidth()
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
                                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(22.dp))
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Enable Advanced Mode",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (workingConfig.isAdvancedModeEnabled) {
                                    "Custom protocol, obfuscation & netstack tuning active"
                                } else {
                                    "Basic mode active (WireGuard • IPv4 • 2MB RX window)"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Switch(
                        checked = workingConfig.isAdvancedModeEnabled,
                        onCheckedChange = { isEnabled ->
                            workingConfig = workingConfig.copy(isAdvancedModeEnabled = isEnabled)
                        },
                        modifier = Modifier.testTag("adv_mode_master_switch")
                    )
                }
            }

            // Presets Card
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Configuration Presets",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Populate tested parameter profiles for Aether v${diagnosticInfo.aetherVersion}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(Modifier.height(10.dp))

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AetherPreset.entries.forEach { preset ->
                            val isSelected = workingConfig.preset == preset
                            Surface(
                                onClick = {
                                    validationError = null
                                    workingConfig = when (preset) {
                                        AetherPreset.DEFAULT -> AetherAdvancedConfig.defaultPreset()
                                        AetherPreset.PERFORMANCE -> AetherAdvancedConfig.performancePreset()
                                        AetherPreset.COMPATIBILITY -> AetherAdvancedConfig.compatibilityPreset()
                                        AetherPreset.CUSTOM -> workingConfig.copy(
                                            isAdvancedModeEnabled = true,
                                            preset = AetherPreset.CUSTOM
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("adv_preset_${preset.name.lowercase()}")
                            ) {
                                Text(
                                    text = preset.displayName,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = workingConfig.preset.description,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            // GROUP 1: GENERAL TRANSPORT & SCANNING
            SectionGroupHeader(
                title = "General Transport",
                subtitle = "Primary tunnel mode, IP family, scanning & obfuscation"
            )

            ExpandableSettingsCard(
                title = "A. Core Protocol & Scan",
                subtitle = "${workingConfig.protocol.displayName} • ${workingConfig.ipMode.displayName} • ${workingConfig.scanMode.displayName}",
                isExpanded = expandGeneral,
                onToggle = { expandGeneral = !expandGeneral },
                testTag = "section_general"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DropdownSetting(
                        label = "Transport Protocol",
                        description = "Primary tunnel encapsulation used for Provider & Stream traffic",
                        items = AetherProtocol.entries,
                        selectedItem = workingConfig.protocol,
                        itemLabel = { "${it.displayName} — ${it.description}" },
                        onItemSelected = { proto ->
                            workingConfig = workingConfig.copy(
                                protocol = proto,
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        testTag = "adv_protocol_dropdown"
                    )

                    DropdownSetting(
                        label = "IP Version",
                        description = "IPv4 vs IPv6 endpoint discovery and socket binding",
                        items = AetherIpMode.entries,
                        selectedItem = workingConfig.ipMode,
                        itemLabel = { it.displayName },
                        onItemSelected = { mode ->
                            workingConfig = workingConfig.copy(
                                ipMode = mode,
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DropdownSetting(
                        label = "Scan Mode",
                        description = "Probing strategy across Cloudflare edge ranges (includes Verified & Ironclad)",
                        items = AetherScanMode.entries,
                        selectedItem = workingConfig.scanMode,
                        itemLabel = { "${it.displayName} — ${it.description}" },
                        onItemSelected = { scan ->
                            workingConfig = workingConfig.copy(
                                scanMode = scan,
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        testTag = "adv_scan_mode_dropdown"
                    )

                    DropdownSetting(
                        label = "Obfuscation / Noize Profile",
                        description = "Synthetic packet padding & jitter (Off explicitly passes --noize off)",
                        items = AetherNoizeProfile.entries,
                        selectedItem = workingConfig.noizeProfile,
                        itemLabel = { "${it.displayName} — ${it.description}" },
                        onItemSelected = { noize ->
                            workingConfig = workingConfig.copy(
                                noizeProfile = noize,
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        testTag = "adv_noize_dropdown"
                    )

                    SwitchSetting(
                        label = "Quick Reconnect",
                        description = "Reuse the last validated endpoint cache instead of rescanning from scratch",
                        checked = workingConfig.quickReconnect,
                        onCheckedChange = { enabled ->
                            workingConfig = workingConfig.copy(
                                quickReconnect = enabled,
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DropdownSetting(
                        label = "Aether Native Log Level",
                        description = "Verbosity of libaether.so logs shown in VPN & Diagnostics",
                        items = AetherLogLevel.entries,
                        selectedItem = workingConfig.logLevel,
                        itemLabel = { it.displayName },
                        onItemSelected = { level ->
                            workingConfig = workingConfig.copy(
                                logLevel = level,
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )
                }
            }

            // GROUP 2: PROTOCOL-SPECIFIC OPTIONS
            SectionGroupHeader(
                title = "Protocol-Specific Options",
                subtitle = "Sections marked Active apply to ${workingConfig.protocol.displayName}"
            )

            // SECTION B: WireGuard Settings
            val isWgActive = workingConfig.protocol == AetherProtocol.WIREGUARD || workingConfig.protocol == AetherProtocol.GOOL
            ExpandableSettingsCard(
                title = "B. WireGuard Options",
                subtitle = if (workingConfig.protocol == AetherProtocol.GOOL) {
                    "Keepalive applies to nested WireGuard; timeouts apply in Classic mode"
                } else {
                    "Keepalive, validation timeouts, cooldown & peer override"
                },
                isExpanded = expandWireGuard,
                onToggle = { expandWireGuard = !expandWireGuard },
                isActive = isWgActive,
                testTag = "section_wireguard"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DiscreteIntSliderSetting(
                        label = "Persistent Keepalive",
                        unit = "s",
                        value = workingConfig.wireGuard.keepaliveSecs,
                        min = 1,
                        max = 60,
                        stepSize = 1,
                        description = "Interval between WireGuard keepalive packets (--keepalive)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                wireGuard = workingConfig.wireGuard.copy(keepaliveSecs = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    if (workingConfig.protocol == AetherProtocol.WIREGUARD || workingConfig.gool.classicMode) {
                        SwitchSetting(
                            label = "Data-Plane Validation",
                            description = "Verify end-to-end HTTP connectivity before marking tunnel ready",
                            checked = workingConfig.wireGuard.dataCheck,
                            onCheckedChange = { checked ->
                                workingConfig = workingConfig.copy(
                                    wireGuard = workingConfig.wireGuard.copy(dataCheck = checked),
                                    preset = AetherPreset.CUSTOM
                                )
                            }
                        )

                        DiscreteIntSliderSetting(
                            label = "Validation Timeout",
                            unit = "s",
                            value = workingConfig.wireGuard.validateSecs,
                            min = 2,
                            max = 30,
                            stepSize = 1,
                            description = "Maximum time to wait for end-to-end tunnel verification (--validate-secs)",
                            onValueChange = { newVal ->
                                workingConfig = workingConfig.copy(
                                    wireGuard = workingConfig.wireGuard.copy(validateSecs = newVal),
                                    preset = AetherPreset.CUSTOM
                                )
                            }
                        )

                        DiscreteIntSliderSetting(
                            label = "Reconnect Delay",
                            unit = "s",
                            value = workingConfig.wireGuard.reconnectSecs,
                            min = 1,
                            max = 15,
                            stepSize = 1,
                            description = "Delay before re-probing after a dropped tunnel (--reconnect-secs)",
                            onValueChange = { newVal ->
                                workingConfig = workingConfig.copy(
                                    wireGuard = workingConfig.wireGuard.copy(reconnectSecs = newVal),
                                    preset = AetherPreset.CUSTOM
                                )
                            }
                        )
                    }

                    if (workingConfig.protocol == AetherProtocol.WIREGUARD) {
                        DiscreteIntSliderSetting(
                            label = "Endpoint Cooldown",
                            unit = "s",
                            value = workingConfig.wireGuard.endpointCooldownSecs.coerceIn(10, 600),
                            min = 10,
                            max = 600,
                            stepSize = 10,
                            description = "Cooldown before retrying a failing edge (AETHER_WG_ENDPOINT_COOLDOWN_SECS)",
                            onValueChange = { newVal ->
                                workingConfig = workingConfig.copy(
                                    wireGuard = workingConfig.wireGuard.copy(endpointCooldownSecs = newVal),
                                    preset = AetherPreset.CUSTOM
                                )
                            }
                        )

                        SwitchSetting(
                            label = "Disable Profile Retry",
                            description = "Stop after the selected Noize profile instead of rotating profiles (--no-profile-retry)",
                            checked = workingConfig.wireGuard.noProfileRetry,
                            onCheckedChange = { checked ->
                                workingConfig = workingConfig.copy(
                                    wireGuard = workingConfig.wireGuard.copy(noProfileRetry = checked),
                                    preset = AetherPreset.CUSTOM
                                )
                            }
                        )

                        OutlinedTextField(
                            value = workingConfig.wireGuard.peerOverride,
                            onValueChange = { newPeer ->
                                workingConfig = workingConfig.copy(
                                    wireGuard = workingConfig.wireGuard.copy(peerOverride = newPeer),
                                    preset = AetherPreset.CUSTOM
                                )
                            },
                            label = { Text("Manual Peer Endpoint (Optional)") },
                            placeholder = { Text("162.159.192.1:2408 or [2606:...]:2408") },
                            supportingText = { Text("Bypasses endpoint scanning and pins WireGuard (--peer)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // SECTION C: MASQUE Settings
            val isMasqueActive = workingConfig.protocol == AetherProtocol.MASQUE ||
                (workingConfig.protocol == AetherProtocol.GOOL && !workingConfig.gool.classicMode) ||
                workingConfig.protocol == AetherProtocol.MIM
            ExpandableSettingsCard(
                title = "C. MASQUE Carrier Options",
                subtitle = if (workingConfig.masque.useHttp2) {
                    "HTTP/2 over TLS (${if (workingConfig.masque.h2Fragmentation) "ClientHello fragment on" else "fragment off"})"
                } else {
                    "QUIC / HTTP-3 • Opener: ${workingConfig.masque.opener.id}${if (workingConfig.masque.handshakeVia.isNotBlank()) " • Via: ${workingConfig.masque.handshakeVia}" else ""}"
                },
                isExpanded = expandMasque,
                onToggle = { expandMasque = !expandMasque },
                isActive = isMasqueActive,
                testTag = "section_masque"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    SwitchSetting(
                        label = "Use HTTP/2 (TCP) instead of HTTP/3 (QUIC)",
                        description = "Encapsulates MASQUE inside TLS/TCP when UDP/QUIC is throttled (--http2)",
                        checked = workingConfig.masque.useHttp2,
                        onCheckedChange = { checked ->
                            workingConfig = workingConfig.copy(
                                masque = workingConfig.masque.copy(
                                    useHttp2 = checked,
                                    handshakeVia = if (checked) "" else workingConfig.masque.handshakeVia
                                ),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    if (!workingConfig.masque.useHttp2) {
                        DropdownSetting(
                            label = "HTTP/3 UDP Opener",
                            description = "Packets sent ahead of HTTP/3 handshake to keep UDP flows open (--opener, HTTP/3 only)",
                            items = AetherOpener.entries,
                            selectedItem = workingConfig.masque.opener,
                            itemLabel = { "${it.displayName} — ${it.description}" },
                            onItemSelected = { opener ->
                                workingConfig = workingConfig.copy(
                                    masque = workingConfig.masque.copy(opener = opener),
                                    preset = AetherPreset.CUSTOM
                                )
                            },
                            testTag = "masque_opener_dropdown"
                        )

                        val canUseHandshakeVia = workingConfig.ipMode != AetherIpMode.V6 &&
                            (workingConfig.protocol == AetherProtocol.MASQUE ||
                                workingConfig.protocol == AetherProtocol.MIM ||
                                (workingConfig.protocol == AetherProtocol.GOOL && !workingConfig.gool.classicMode))
                        OutlinedTextField(
                            value = workingConfig.masque.handshakeVia,
                            onValueChange = { via ->
                                workingConfig = workingConfig.copy(
                                    masque = workingConfig.masque.copy(handshakeVia = via),
                                    preset = AetherPreset.CUSTOM
                                )
                            },
                            enabled = canUseHandshakeVia,
                            label = { Text("Handshake Via (Optional, HTTP/3 + IPv4)") },
                            placeholder = { Text("DE or socks5://127.0.0.1:1080") },
                            supportingText = {
                                Text(
                                    if (canUseHandshakeVia) {
                                        "Routes only the HTTP/3 handshake via a 2-letter region (uses bundled libpsiphon.so) or proxy URL (--handshake-via)"
                                    } else {
                                        "Unavailable for IPv6 Only, WireGuard, or classic gool (requires MASQUE HTTP/3 + IPv4)"
                                    }
                                )
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("masque_handshake_via_input")
                        )

                        if (workingConfig.protocol == AetherProtocol.MASQUE) {
                            OutlinedTextField(
                                value = workingConfig.masque.peerOverride,
                                onValueChange = { p ->
                                    workingConfig = workingConfig.copy(
                                        masque = workingConfig.masque.copy(peerOverride = p),
                                        preset = AetherPreset.CUSTOM
                                    )
                                },
                                label = { Text("QUIC Peer Override (Optional)") },
                                placeholder = { Text("162.159.198.1:443") },
                                supportingText = { Text("Pins HTTP/3 QUIC MASQUE endpoint (--peer)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("masque_quic_peer_input")
                            )
                        }
                    } else {
                        SwitchSetting(
                            label = "TLS ClientHello Fragmentation",
                            description = "Splits ClientHello records to evade SNI reset firewalls (--fragment)",
                            checked = workingConfig.masque.h2Fragmentation,
                            onCheckedChange = { checked ->
                                workingConfig = workingConfig.copy(
                                    masque = workingConfig.masque.copy(h2Fragmentation = checked),
                                    preset = AetherPreset.CUSTOM
                                )
                            }
                        )

                        if (workingConfig.masque.h2Fragmentation) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = workingConfig.masque.h2FragmentSize,
                                    onValueChange = { sz ->
                                        workingConfig = workingConfig.copy(
                                            masque = workingConfig.masque.copy(h2FragmentSize = sz),
                                            preset = AetherPreset.CUSTOM
                                        )
                                    },
                                    label = { Text("Fragment Size (bytes)") },
                                    placeholder = { Text("16-32") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )

                                OutlinedTextField(
                                    value = workingConfig.masque.h2FragmentDelayMs,
                                    onValueChange = { dl ->
                                        workingConfig = workingConfig.copy(
                                            masque = workingConfig.masque.copy(h2FragmentDelayMs = dl),
                                            preset = AetherPreset.CUSTOM
                                        )
                                    },
                                    label = { Text("Delay (ms)") },
                                    placeholder = { Text("2-10") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        if (workingConfig.protocol == AetherProtocol.MASQUE) {
                            OutlinedTextField(
                                value = workingConfig.masque.h2PeerOverride,
                                onValueChange = { p ->
                                    workingConfig = workingConfig.copy(
                                        masque = workingConfig.masque.copy(h2PeerOverride = p),
                                        preset = AetherPreset.CUSTOM
                                    )
                                },
                                label = { Text("HTTP/2 Peer Override (Optional)") },
                                placeholder = { Text("162.159.198.1:443") },
                                supportingText = { Text("Pins TLS/TCP endpoint for MASQUE H2 (--h2-peer)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    OutlinedTextField(
                        value = workingConfig.masque.masqueSni,
                        onValueChange = { sni ->
                            workingConfig = workingConfig.copy(
                                masque = workingConfig.masque.copy(masqueSni = sni),
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        label = { Text("Custom MASQUE SNI (Optional)") },
                        placeholder = { Text("auto, or host1.com,host2.com") },
                        supportingText = { Text("Single hostname, comma-separated list, or 'auto' (default pool starts with www.cloudflare.com) (--masque-sni)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("masque_sni_input")
                    )

                    SwitchSetting(
                        label = "Data-Plane Validation",
                        description = "Confirm real tunnel traffic passes before exposing SOCKS5",
                        checked = workingConfig.masque.dataCheck,
                        onCheckedChange = { checked ->
                            workingConfig = workingConfig.copy(
                                masque = workingConfig.masque.copy(dataCheck = checked),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "Startup Timeout",
                        unit = "s",
                        value = workingConfig.masque.startupSecs,
                        min = 5,
                        max = 120,
                        stepSize = 5,
                        description = "Total handshake + verification budget (--startup-secs)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                masque = workingConfig.masque.copy(startupSecs = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "Validation Timeout",
                        unit = "s",
                        value = workingConfig.masque.validateSecs,
                        min = 2,
                        max = 30,
                        stepSize = 1,
                        description = "Time allowed for MASQUE data-plane validation (--validate-secs)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                masque = workingConfig.masque.copy(validateSecs = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "Reconnect Delay",
                        unit = "s",
                        value = workingConfig.masque.reconnectSecs,
                        min = 1,
                        max = 15,
                        stepSize = 1,
                        description = "Pause before reconnecting after MASQUE drop (--reconnect-secs)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                masque = workingConfig.masque.copy(reconnectSecs = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    OutlinedTextField(
                        value = workingConfig.masque.customDns,
                        onValueChange = { dns ->
                            workingConfig = workingConfig.copy(
                                masque = workingConfig.masque.copy(customDns = dns),
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        label = { Text("Custom In-Tunnel Resolvers (Optional)") },
                        placeholder = { Text("1.1.1.1,1.0.0.1") },
                        supportingText = { Text("Comma-separated DNS servers dialed inside MASQUE (--dns)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // SECTION D: gool / Nested Transport
            val isGoolActive = workingConfig.protocol == AetherProtocol.GOOL
            ExpandableSettingsCard(
                title = "D. gool / Nested Transport",
                subtitle = if (workingConfig.gool.classicMode) {
                    "Classic WireGuard-in-WireGuard"
                } else {
                    "WireGuard in MASQUE • NAT64: ${workingConfig.gool.nat64.ifBlank { "auto" }}"
                },
                isExpanded = expandGool,
                onToggle = { expandGool = !expandGool },
                isActive = isGoolActive,
                testTag = "section_gool"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    SwitchSetting(
                        label = "Classic Mode (WireGuard in WireGuard)",
                        description = "Off = WireGuard inside MASQUE carrier (supports NAT64). On = legacy WARP-in-WARP (--gool-classic)",
                        checked = workingConfig.gool.classicMode,
                        onCheckedChange = { checked ->
                            workingConfig = workingConfig.copy(
                                gool = workingConfig.gool.copy(classicMode = checked),
                                masque = if (checked && workingConfig.protocol == AetherProtocol.GOOL) {
                                    workingConfig.masque.copy(handshakeVia = "")
                                } else {
                                    workingConfig.masque
                                },
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    if (!workingConfig.gool.classicMode) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "NAT64 Exit Selection (--nat64)",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                            Text(
                                text = "Select Auto, Off, built-in countries (NL, GB, FI, US — use GB for UK), or enter custom IPv6 /96 prefixes below.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val quickOptions = listOf("auto" to "Auto", "off" to "Off") +
                                    SUPPORTED_NAT64_COUNTRIES.map { code ->
                                        val label = if (code == "GB") "GB (UK)" else code
                                        code to label
                                    }
                                quickOptions.forEach { (value, label) ->
                                    val isSelected = workingConfig.gool.nat64.trim().equals(value, ignoreCase = true)
                                    Surface(
                                        onClick = {
                                            workingConfig = workingConfig.copy(
                                                gool = workingConfig.gool.copy(nat64 = value),
                                                preset = AetherPreset.CUSTOM
                                            )
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                                        contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("gool_nat64_chip_${value.lowercase()}")
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 12.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = workingConfig.gool.nat64,
                                onValueChange = { spec ->
                                    workingConfig = workingConfig.copy(
                                        gool = workingConfig.gool.copy(nat64 = spec),
                                        preset = AetherPreset.CUSTOM
                                    )
                                },
                                label = { Text("NAT64 Value / Custom IPv6 /96 Prefix") },
                                placeholder = { Text("auto, off, NL,GB, or 2a00:1098:2b::1:0:0/96") },
                                supportingText = { Text("Applies to gool (WireGuard-in-MASQUE) only (--nat64)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("gool_nat64_input")
                            )
                        }
                    }

                    OutlinedTextField(
                        value = workingConfig.gool.outerPeer,
                        onValueChange = { op ->
                            workingConfig = workingConfig.copy(
                                gool = workingConfig.gool.copy(outerPeer = op),
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        label = { Text("Outer Hop Endpoint (Optional)") },
                        placeholder = {
                            Text(if (workingConfig.gool.classicMode) "162.159.192.1:2408" else "162.159.198.1:443")
                        },
                        supportingText = {
                            Text(
                                if (workingConfig.gool.classicMode) {
                                    "First WARP UDP endpoint visible to ISP (--wiw-outer)"
                                } else {
                                    "Outer MASQUE carrier endpoint (--peer / --h2-peer)"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = workingConfig.gool.innerPeer,
                        onValueChange = { ip ->
                            workingConfig = workingConfig.copy(
                                gool = workingConfig.gool.copy(innerPeer = ip),
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        label = { Text("Inner Hop Endpoint (Optional)") },
                        placeholder = { Text("188.114.96.1:2408") },
                        supportingText = {
                            Text(
                                if (workingConfig.gool.classicMode) {
                                    "Second WireGuard hop inside outer tunnel (--wiw-inner)"
                                } else {
                                    "WireGuard hop dialed inside outer MASQUE (--gool-peer)"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // SECTION E: MASQUE-in-MASQUE (MIM)
            val isMimActive = workingConfig.protocol == AetherProtocol.MIM
            ExpandableSettingsCard(
                title = "E. MASQUE-in-MASQUE (MIM)",
                subtitle = "Dual MASQUE nested hops (--mim-outer / --mim-inner)",
                isExpanded = expandMim,
                onToggle = { expandMim = !expandMim },
                isActive = isMimActive,
                testTag = "section_mim"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        text = "Routes an inner MASQUE tunnel inside an outer MASQUE tunnel using Section C carrier settings (QUIC or HTTP/2, SNI, timeouts).",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = workingConfig.mim.outerPeer,
                        onValueChange = { op ->
                            workingConfig = workingConfig.copy(
                                mim = workingConfig.mim.copy(outerPeer = op),
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        label = { Text("MIM Outer Hop Endpoint (Optional)") },
                        placeholder = { Text("162.159.198.1:443") },
                        supportingText = { Text("First MASQUE hop visible to ISP (--mim-outer)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mim_outer_peer_input")
                    )

                    OutlinedTextField(
                        value = workingConfig.mim.innerPeer,
                        onValueChange = { ip ->
                            workingConfig = workingConfig.copy(
                                mim = workingConfig.mim.copy(innerPeer = ip),
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        label = { Text("MIM Inner Hop Endpoint (Optional)") },
                        placeholder = { Text("162.159.197.2:443") },
                        supportingText = { Text("Second MASQUE hop reached through outer hop (--mim-inner)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mim_inner_peer_input")
                    )
                }
            }

            // GROUP 3: EXPERT SYSTEM & NETSTACK OPTIONS
            SectionGroupHeader(
                title = "Expert Options",
                subtitle = "API tunnel chaining, route sniffing, half-close & netstack buffers"
            )

            // SECTION F: API Tunnel (Psiphon-over-WARP) Overrides
            ExpandableSettingsCard(
                title = "F. API Tunnel (Psiphon Overrides)",
                subtitle = "Mode: ${workingConfig.psiphonMode} • Region: ${workingConfig.psiphonRegion.ifBlank { "Auto" }}",
                isExpanded = expandPsiphon,
                onToggle = { expandPsiphon = !expandPsiphon },
                isActive = isApiTunnelEnabled,
                testTag = "section_psiphon"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DropdownSetting(
                        label = "Psiphon Connection Mode",
                        description = "Applies when API Tunnel is enabled on port 1821 (--psiphon-mode)",
                        items = listOf("auto", "cdn", "direct"),
                        selectedItem = workingConfig.psiphonMode.lowercase().ifBlank { "auto" },
                        itemLabel = {
                            when (it) {
                                "cdn" -> "CDN (Tunnel through front CDNs)"
                                "direct" -> "Direct (Direct edge dial inside WARP)"
                                else -> "Auto (Recommended)"
                            }
                        },
                        onItemSelected = { mode ->
                            workingConfig = workingConfig.copy(
                                psiphonMode = mode,
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    OutlinedTextField(
                        value = workingConfig.psiphonRegion,
                        onValueChange = { reg ->
                            workingConfig = workingConfig.copy(
                                psiphonRegion = reg.uppercase(),
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        label = { Text("Preferred Egress Region (Optional)") },
                        placeholder = { Text("US, DE, JP or blank for Auto") },
                        supportingText = { Text("2-letter ISO country code for AI API routing (--psiphon-region)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = workingConfig.psiphonCdnSets,
                        onValueChange = { cdns ->
                            workingConfig = workingConfig.copy(
                                psiphonCdnSets = cdns,
                                preset = AetherPreset.CUSTOM
                            )
                        },
                        label = { Text("Psiphon CDN Sets (Optional)") },
                        placeholder = { Text("cloudflare,fastly") },
                        supportingText = { Text("Comma-separated CDN transport sets (--psiphon-cdn-sets)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // SECTION G: Network & Proxy Environment
            ExpandableSettingsCard(
                title = "G. Network & Proxy Environment",
                subtitle = "Route sniffing, connect timeout & TCP half-close grace",
                isExpanded = expandNetwork,
                onToggle = { expandNetwork = !expandNetwork },
                testTag = "section_network"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    SwitchSetting(
                        label = "SNI Route Sniffing",
                        description = "Inspect initial TLS bytes for hostname routing (AETHER_ROUTE_SNIFF)",
                        checked = workingConfig.networkProxy.routeSniffing,
                        onCheckedChange = { checked ->
                            workingConfig = workingConfig.copy(
                                networkProxy = workingConfig.networkProxy.copy(routeSniffing = checked),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "Route Sniff Timeout",
                        unit = "ms",
                        value = workingConfig.networkProxy.sniffTimeoutMs,
                        min = 100,
                        max = 2000,
                        stepSize = 100,
                        description = "Initial byte inspection window (AETHER_ROUTE_SNIFF_MS)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                networkProxy = workingConfig.networkProxy.copy(sniffTimeoutMs = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "TCP Connect Timeout",
                        unit = "s",
                        value = workingConfig.networkProxy.tcpConnectTimeoutSecs,
                        min = 5,
                        max = 60,
                        stepSize = 1,
                        description = "Dial timeout for TCP sockets through the proxy (AETHER_TCP_CONNECT_SECS)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                networkProxy = workingConfig.networkProxy.copy(tcpConnectTimeoutSecs = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "TCP Half-Close Grace",
                        unit = "s",
                        value = workingConfig.networkProxy.halfCloseSecs,
                        min = 5,
                        max = 300,
                        stepSize = 5,
                        description = "Grace period for half-closed streams before cleanup (AETHER_HALF_CLOSE_SECS)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                networkProxy = workingConfig.networkProxy.copy(halfCloseSecs = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )
                }
            }

            // SECTION H: Performance & Netstack
            ExpandableSettingsCard(
                title = "H. Performance & Netstack",
                subtitle = "Resource profile, TCP windows, client slots & keepalive",
                isExpanded = expandPerformance,
                onToggle = { expandPerformance = !expandPerformance },
                testTag = "section_performance"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DropdownSetting(
                        label = "Aether Resource Profile",
                        description = "Controls concurrency & memory footprint (--perf)",
                        items = AetherPerfProfile.entries,
                        selectedItem = workingConfig.performance.perfProfile,
                        itemLabel = { it.displayName },
                        onItemSelected = { prof ->
                            workingConfig = workingConfig.copy(
                                performance = workingConfig.performance.copy(perfProfile = prof),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "TCP RX Window Buffer",
                        unit = "KB",
                        value = workingConfig.performance.tcpRxBuffer / 1024,
                        min = 256,
                        max = 8192,
                        stepSize = 256,
                        description = "Downstream smoltcp window for HD video segments (AETHER_NETSTACK_TCP_RX)",
                        onValueChange = { newKb ->
                            workingConfig = workingConfig.copy(
                                performance = workingConfig.performance.copy(tcpRxBuffer = newKb * 1024),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "TCP TX Window Buffer",
                        unit = "KB",
                        value = workingConfig.performance.tcpTxBuffer / 1024,
                        min = 128,
                        max = 4096,
                        stepSize = 128,
                        description = "Upstream smoltcp socket window (AETHER_NETSTACK_TCP_TX)",
                        onValueChange = { newKb ->
                            workingConfig = workingConfig.copy(
                                performance = workingConfig.performance.copy(tcpTxBuffer = newKb * 1024),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "Maximum Proxy Clients",
                        unit = "slots",
                        value = workingConfig.performance.maxClients,
                        min = 256,
                        max = 4096,
                        stepSize = 256,
                        description = "Concurrent sockets accepted on local SOCKS5 ports (AETHER_MAX_CLIENTS)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                performance = workingConfig.performance.copy(maxClients = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )

                    DiscreteIntSliderSetting(
                        label = "TCP Keepalive Interval",
                        unit = "s",
                        value = workingConfig.performance.tcpKeepaliveSecs,
                        min = 10,
                        max = 300,
                        stepSize = 10,
                        description = "Idle netstack TCP keepalive probe cadence (AETHER_TCP_KEEPALIVE_SECS)",
                        onValueChange = { newVal ->
                            workingConfig = workingConfig.copy(
                                performance = workingConfig.performance.copy(tcpKeepaliveSecs = newVal),
                                preset = AetherPreset.CUSTOM
                            )
                        }
                    )
                }
            }

            // GROUP 4: DIAGNOSTICS & EFFECTIVE CLI PREVIEW
            SectionGroupHeader(
                title = "Diagnostics",
                subtitle = "Live runtime metadata & generated CLI arguments"
            )

            ExpandableSettingsCard(
                title = "I. Native Core & CLI Preview",
                subtitle = "Binary version, ports, edge telemetry & mapped CLI flags",
                isExpanded = expandDiagnostics,
                onToggle = { expandDiagnostics = !expandDiagnostics },
                testTag = "section_diagnostics"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReadOnlyInfoRow("Native Aether Version", "v${diagnosticInfo.aetherVersion}")
                    ReadOnlyInfoRow("Release Commit", diagnosticInfo.aetherCommit)
                    ReadOnlyInfoRow("Binary Path", diagnosticInfo.nativeBinaryPath ?: "Bundled JNI lib")
                    ReadOnlyInfoRow("Provider SOCKS5 Port", "${diagnosticInfo.providerPort}")
                    ReadOnlyInfoRow("API SOCKS5 Port", "${diagnosticInfo.apiPort}")
                    ReadOnlyInfoRow("Effective Transport", diagnosticInfo.activeProtocol)
                    ReadOnlyInfoRow("Scan Mode", diagnosticInfo.activeScanMode)
                    ReadOnlyInfoRow("Connected Edge", diagnosticInfo.connectedEdgeEndpoint ?: "None / Scanning")
                    ReadOnlyInfoRow("Tunnel Latency", diagnosticInfo.wireguardRtt ?: "N/A")
                    ReadOnlyInfoRow("Psiphon Status", diagnosticInfo.psiphonDetail ?: "Inactive")

                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                    val cliPreview = remember(workingConfig, basicScanMode, isApiTunnelEnabled) {
                        AetherConfigMapper.formatCommandPreview(
                            config = workingConfig,
                            basicScanMode = basicScanMode,
                            enableApiTunnel = isApiTunnelEnabled
                        )
                    }
                    Text(
                        text = "Effective CLI Arguments (Draft Preview)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = cliPreview,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 15.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(40.dp))
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("Reset Advanced Settings?") },
            text = {
                Text("Restores AniCore's verified defaults (Advanced Mode off, WireGuard IPv4 Balanced, 2MB RX / 512KB TX). Your Aether device identity key is preserved.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetDialog = false
                        validationError = null
                        networkManager.resetAdvancedConfigToDefaults()
                        workingConfig = AetherAdvancedConfig.defaultPreset()
                    },
                    modifier = Modifier.testTag("confirm_reset_adv_settings")
                ) {
                    Text("Reset Defaults", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SectionGroupHeader(title: String, subtitle: String) {
    Column(modifier = Modifier.padding(top = 4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = subtitle,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ExpandableSettingsCard(
    title: String,
    subtitle: String,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    isActive: Boolean = true,
    testTag: String = "",
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) {
                MaterialTheme.colorScheme.surfaceVariant
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Surface(
                onClick = onToggle,
                color = androidx.compose.ui.graphics.Color.Transparent,
                modifier = if (testTag.isNotEmpty()) Modifier.fillMaxWidth().testTag(testTag) else Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = if (isActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!isActive) {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Text(
                                        text = "Inactive",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = subtitle,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Icon(
                        imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (isExpanded) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(modifier = Modifier.padding(top = 14.dp)) {
                    HorizontalDivider(modifier = Modifier.padding(bottom = 14.dp))
                    content()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> DropdownSetting(
    label: String,
    description: String,
    items: List<T>,
    selectedItem: T,
    itemLabel: (T) -> String,
    onItemSelected: (T) -> Unit,
    testTag: String = ""
) {
    var expanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Text(text = description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Spacer(Modifier.height(6.dp))

        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = !expanded },
            modifier = Modifier.fillMaxWidth()
        ) {
            val fieldMod = Modifier
                .fillMaxWidth()
                .menuAnchor()
                .let { if (testTag.isNotEmpty()) it.testTag(testTag) else it }

            OutlinedTextField(
                value = itemLabel(selectedItem),
                onValueChange = {},
                readOnly = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                modifier = fieldMod
            )

            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                items.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(itemLabel(item), fontSize = 13.sp) },
                        onClick = {
                            onItemSelected(item)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchSetting(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(text = description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun DiscreteIntSliderSetting(
    label: String,
    unit: String,
    value: Int,
    min: Int,
    max: Int,
    stepSize: Int,
    description: String,
    onValueChange: (Int) -> Unit
) {
    val clamped = value.coerceIn(min, max)
    val totalIntervals = ((max - min) / stepSize).coerceAtLeast(1)
    val steps = (totalIntervals - 1).coerceAtLeast(0)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(
                text = "$clamped $unit",
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Text(text = description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = clamped.toFloat(),
            onValueChange = { raw ->
                val snapped = (min + ((raw - min) / stepSize).roundToInt() * stepSize).coerceIn(min, max)
                onValueChange(snapped)
            },
            valueRange = min.toFloat()..max.toFloat(),
            steps = steps,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ReadOnlyInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
