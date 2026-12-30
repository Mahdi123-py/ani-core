package com.example.ui.screens.settings

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.backup.BackupCrypto
import com.example.backup.BackupException
import com.example.backup.BackupFileEntry
import com.example.backup.BackupPayload
import com.example.backup.BackupRepository
import com.example.backup.BackupStorageManager
import com.example.backup.BackupStorageStatus
import com.example.backup.BackupSummary
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassTopBar
import com.example.ui.components.design.SectionHeader
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed class RestoreTarget {
    data class LocalFile(val entry: BackupFileEntry) : RestoreTarget()
    data class DocumentUri(val uri: Uri, val displayName: String) : RestoreTarget()
}

@Composable
fun BackupRestoreSettingsPage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember(context) { BackupRepository(context) }

    var directoryInfo by remember { mutableStateOf(BackupStorageManager.inspectPreferredDirectory()) }
    var discoveredBackups by remember { mutableStateOf(BackupStorageManager.listBackups()) }

    // Create backup form state
    var backupPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showBackupPassword by remember { mutableStateOf(false) }
    var showConfirmPassword by remember { mutableStateOf(false) }
    var isCreatingBackup by remember { mutableStateOf(false) }
    var pendingSafBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingSafSummary by remember { mutableStateOf<BackupSummary?>(null) }
    var pendingSafFileName by remember { mutableStateOf("") }

    // Restore backup state
    var selectedRestoreTarget by remember { mutableStateOf<RestoreTarget?>(null) }
    var restorePassword by remember { mutableStateOf("") }
    var showRestorePassword by remember { mutableStateOf(false) }
    var isDecrypting by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var pendingRestorePayload by remember { mutableStateOf<BackupPayload?>(null) }

    // Feedback banners
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun refreshBackupList() {
        directoryInfo = BackupStorageManager.inspectPreferredDirectory()
        discoveredBackups = BackupStorageManager.listBackups()
    }

    fun clearFeedback() {
        statusMessage = null
        errorMessage = null
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BackupStorageManager.BACKUP_MIME_TYPE)
    ) { uri: Uri? ->
        val bytes = pendingSafBytes
        val summary = pendingSafSummary
        val fileName = pendingSafFileName.ifBlank { BackupStorageManager.generateBackupFileName() }
        pendingSafBytes = null
        pendingSafSummary = null

        if (uri == null || bytes == null || summary == null) {
            isCreatingBackup = false
            return@rememberLauncherForActivityResult
        }

        scope.launch {
            try {
                val result = repository.saveEncryptedBytesToUri(uri, fileName, bytes, summary)
                backupPassword = ""
                confirmPassword = ""
                statusMessage = "Encrypted backup saved (${result.fileName}, ${formatFileSize(result.sizeBytes)})."
                errorMessage = null
                refreshBackupList()
            } catch (e: BackupException) {
                errorMessage = e.message
            } catch (_: Exception) {
                errorMessage = "Could not save the encrypted backup to the selected location."
            } finally {
                isCreatingBackup = false
            }
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val displayName = resolveDocumentDisplayName(context.contentResolver, uri)
            ?: "Selected backup${BackupStorageManager.BACKUP_EXTENSION}"
        selectedRestoreTarget = RestoreTarget.DocumentUri(uri, displayName)
        restorePassword = ""
        clearFeedback()
    }

    fun launchSafExport(useExistingBytes: Boolean = false) {
        if (useExistingBytes && pendingSafBytes != null && pendingSafSummary != null) {
            val fileName = pendingSafFileName.ifBlank { BackupStorageManager.generateBackupFileName() }
            createDocumentLauncher.launch(fileName)
            return
        }
        val pwChars = backupPassword.toCharArray()
        val confirmChars = confirmPassword.toCharArray()
        clearFeedback()
        isCreatingBackup = true
        scope.launch {
            try {
                val (encryptedBytes, summary) = repository.createEncryptedBackupBytes(pwChars, confirmChars)
                val fileName = BackupStorageManager.generateBackupFileName()
                pendingSafBytes = encryptedBytes
                pendingSafSummary = summary
                pendingSafFileName = fileName
                createDocumentLauncher.launch(fileName)
            } catch (e: BackupException) {
                isCreatingBackup = false
                errorMessage = e.message
            } catch (_: Exception) {
                isCreatingBackup = false
                errorMessage = "Failed to encrypt backup data."
            } finally {
                pwChars.fill('\u0000')
                confirmChars.fill('\u0000')
            }
        }
    }

    fun startCreateBackup() {
        val pwChars = backupPassword.toCharArray()
        val confirmChars = confirmPassword.toCharArray()
        clearFeedback()
        isCreatingBackup = true
        scope.launch {
            try {
                val (encryptedBytes, summary) = repository.createEncryptedBackupBytes(pwChars, confirmChars)
                val info = BackupStorageManager.inspectPreferredDirectory()
                if (info.status == BackupStorageStatus.DIRECT_AVAILABLE) {
                    try {
                        val savedFile = BackupStorageManager.writeEncryptedBackupAtomic(
                            encryptedBytes = encryptedBytes,
                            timestampMs = summary.createdAtEpochMs
                        )
                        backupPassword = ""
                        confirmPassword = ""
                        statusMessage = "Encrypted backup saved to ${savedFile.absolutePath} (${formatFileSize(savedFile.length())})."
                        refreshBackupList()
                        isCreatingBackup = false
                        return@launch
                    } catch (_: BackupException.StorageAccessException) {
                        // Fall through to SAF picker with the already-encrypted bytes
                    }
                }
                val fileName = BackupStorageManager.generateBackupFileName(summary.createdAtEpochMs)
                pendingSafBytes = encryptedBytes
                pendingSafSummary = summary
                pendingSafFileName = fileName
                statusMessage = "Direct access to ${BackupStorageManager.PREFERRED_ABSOLUTE_PATH} is restricted on this Android version. Choose a folder to save $fileName."
                createDocumentLauncher.launch(fileName)
            } catch (e: BackupException) {
                errorMessage = e.message
                isCreatingBackup = false
            } catch (_: Exception) {
                errorMessage = "Failed to create encrypted backup."
                isCreatingBackup = false
            } finally {
                pwChars.fill('\u0000')
                confirmChars.fill('\u0000')
            }
        }
    }

    fun startDecryptForPreview() {
        val target = selectedRestoreTarget ?: return
        val pwChars = restorePassword.toCharArray()
        clearFeedback()
        isDecrypting = true
        scope.launch {
            try {
                val payload = when (target) {
                    is RestoreTarget.LocalFile -> repository.decryptAndValidateFile(target.entry.file, pwChars)
                    is RestoreTarget.DocumentUri -> repository.decryptAndValidateUri(target.uri, pwChars)
                }
                pendingRestorePayload = payload
            } catch (e: BackupException) {
                errorMessage = e.message
            } catch (_: Exception) {
                errorMessage = "Unable to decrypt or validate the selected backup."
            } finally {
                pwChars.fill('\u0000')
                isDecrypting = false
            }
        }
    }

    fun confirmAndRestore(payload: BackupPayload) {
        pendingRestorePayload = null
        clearFeedback()
        isRestoring = true
        scope.launch {
            try {
                repository.restoreValidatedPayload(payload)
                restorePassword = ""
                selectedRestoreTarget = null
                refreshBackupList()
                statusMessage = buildString {
                    append("Backup restored successfully (")
                    append("${payload.summary.listsCount} lists, ")
                    append("${payload.summary.continueWatchingCount} continue watching, ")
                    append("${payload.summary.trackedCalendarCount} calendar entries, ")
                    append("${payload.summary.apiKeysCount} API keys).")
                }
            } catch (e: BackupException) {
                errorMessage = e.message
            } catch (_: Exception) {
                errorMessage = "Restore failed. Your previous data was kept intact."
            } finally {
                isRestoring = false
            }
        }
    }

    pendingRestorePayload?.let { payload ->
        AlertDialog(
            onDismissRequest = { pendingRestorePayload = null },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Restore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text("Restore Backup?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "This backup passed password and integrity verification. Restoring will replace your current settings, lists, watch history, Release Calendar, and AI keys (with automatic rollback if anything fails).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SummaryRow("App Version", "v${payload.summary.appVersion}")
                            SummaryRow("Created", formatTimestamp(payload.summary.createdAtEpochMs))
                            SummaryRow("Lists / Items", "${payload.summary.listsCount} / ${payload.summary.listItemsCount}")
                            SummaryRow("Continue Watching", payload.summary.continueWatchingCount.toString())
                            SummaryRow("Episode Progress", payload.summary.watchProgressCount.toString())
                            SummaryRow("Calendar Tracked", payload.summary.trackedCalendarCount.toString())
                            SummaryRow("AI Providers", payload.summary.aiProvidersCount.toString())
                            SummaryRow("Encrypted API Keys", payload.summary.apiKeysCount.toString())
                        }
                    }
                    Text(
                        text = "Downloaded video files on your device are not affected.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { confirmAndRestore(payload) },
                    modifier = Modifier.testTag("backup_confirm_restore_button")
                ) {
                    Text("Restore Now")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRestorePayload = null },
                    modifier = Modifier.testTag("backup_cancel_restore_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            GlassTopBar(
                title = "Backup & Restore",
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("backup_settings_back_button")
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
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Feedback banners
            statusMessage?.let { message ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("backup_status_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            errorMessage?.let { message ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("backup_error_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            // Security & Scope Info
            GlassPanel(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "AES-256-GCM + Argon2id Encrypted",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "Includes My Lists, Continue Watching, watch progress, Release Calendar, AI provider configs & API keys, Aether/VPN config, player & download settings, and onboarding state.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Excludes downloaded anime video files, partial transfers, and caches. Your password is never stored and cannot be recovered if lost.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Text(
                        text = if (directoryInfo.status == BackupStorageStatus.DIRECT_AVAILABLE) {
                            "Folder: ${directoryInfo.preferredPath}"
                        } else {
                            directoryInfo.detail
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (directoryInfo.status == BackupStorageStatus.DIRECT_AVAILABLE) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            // Create Backup Section
            SectionHeader(title = "Create Backup")
            GlassPanel(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = backupPassword,
                        onValueChange = { backupPassword = it },
                        label = { Text("Backup Password") },
                        supportingText = { Text("At least ${BackupCrypto.MIN_PASSWORD_LENGTH} characters") },
                        singleLine = true,
                        enabled = !isCreatingBackup && !isRestoring,
                        visualTransformation = if (showBackupPassword) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(
                                onClick = { showBackupPassword = !showBackupPassword },
                                modifier = Modifier.testTag("backup_toggle_password_visibility")
                            ) {
                                Icon(
                                    imageVector = if (showBackupPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showBackupPassword) "Hide password" else "Show password"
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_password_input")
                    )

                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        label = { Text("Confirm Password") },
                        singleLine = true,
                        enabled = !isCreatingBackup && !isRestoring,
                        visualTransformation = if (showConfirmPassword) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(
                                onClick = { showConfirmPassword = !showConfirmPassword },
                                modifier = Modifier.testTag("backup_toggle_confirm_visibility")
                            ) {
                                Icon(
                                    imageVector = if (showConfirmPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showConfirmPassword) "Hide password" else "Show password"
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_confirm_password_input")
                    )

                    Button(
                        onClick = { startCreateBackup() },
                        enabled = !isCreatingBackup && !isRestoring,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_create_button")
                    ) {
                        if (isCreatingBackup) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("Encrypting Backup...")
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Backup,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Create Backup")
                        }
                    }

                    OutlinedButton(
                        onClick = { launchSafExport() },
                        enabled = !isCreatingBackup && !isRestoring,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_save_saf_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Save with System File Picker")
                    }
                }
            }

            // Restore Backup Section
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader(title = "Restore Backup")
                IconButton(
                    onClick = { refreshBackupList() },
                    modifier = Modifier.testTag("backup_refresh_list_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh backup list",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            GlassPanel(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { openDocumentLauncher.launch(arrayOf("*/*")) },
                        enabled = !isDecrypting && !isRestoring,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_pick_file_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Choose Backup File (.acbackup)")
                    }

                    if (discoveredBackups.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        Text(
                            text = "Found in ${BackupStorageManager.PREFERRED_FOLDER_NAME}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        discoveredBackups.forEach { entry ->
                            val isSelected = (selectedRestoreTarget as? RestoreTarget.LocalFile)?.entry?.file == entry.file
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clickable {
                                        selectedRestoreTarget = RestoreTarget.LocalFile(entry)
                                        restorePassword = ""
                                        clearFeedback()
                                    }
                                    .testTag("backup_local_item_${entry.name}")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${formatFileSize(entry.sizeBytes)} • ${formatTimestamp(entry.lastModifiedMs)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    selectedRestoreTarget?.let { target ->
                        val targetName = when (target) {
                            is RestoreTarget.LocalFile -> target.entry.name
                            is RestoreTarget.DocumentUri -> target.displayName
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        Text(
                            text = "Selected: $targetName",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        OutlinedTextField(
                            value = restorePassword,
                            onValueChange = { restorePassword = it },
                            label = { Text("Backup Password") },
                            singleLine = true,
                            enabled = !isDecrypting && !isRestoring,
                            visualTransformation = if (showRestorePassword) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            trailingIcon = {
                                IconButton(
                                    onClick = { showRestorePassword = !showRestorePassword },
                                    modifier = Modifier.testTag("restore_toggle_password_visibility")
                                ) {
                                    Icon(
                                        imageVector = if (showRestorePassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = if (showRestorePassword) "Hide password" else "Show password"
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("restore_password_input")
                        )

                        Button(
                            onClick = { startDecryptForPreview() },
                            enabled = !isDecrypting && !isRestoring && restorePassword.isNotEmpty(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("backup_decrypt_preview_button")
                        ) {
                            if (isDecrypting || isRestoring) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(if (isRestoring) "Restoring..." else "Decrypting & Verifying...")
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Restore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Decrypt & Restore Backup")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}

private fun formatTimestamp(epochMs: Long): String {
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))
}

private fun resolveDocumentDisplayName(resolver: android.content.ContentResolver, uri: Uri): String? {
    return try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        } ?: uri.lastPathSegment?.substringAfterLast(File.separatorChar)
    } catch (_: Exception) {
        uri.lastPathSegment?.substringAfterLast(File.separatorChar)
    }
}
