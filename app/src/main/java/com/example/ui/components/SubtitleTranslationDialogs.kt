package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.RadioButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import com.example.R
import com.example.translation.TranslationProviderRepository
import com.example.translation.model.SupportedLanguages
import com.example.translation.model.TargetLanguage
import com.example.translation.model.TranslationErrorInfo
import com.example.translation.model.TranslationProviderConfig

@Composable
fun SubtitleLanguageSelectDialog(
    onDismiss: () -> Unit,
    onTranslationStart: (TargetLanguage, TranslationProviderConfig) -> Unit,
    validProviders: List<TranslationProviderConfig>? = null,
    initialSelectedProviderId: String? = null
) {
    val context = LocalContext.current
    val repository = remember { TranslationProviderRepository(context) }
    val resolvedProviders = remember(validProviders) {
        validProviders ?: repository.getValidProviders()
    }
    val preferredProviderId = remember(initialSelectedProviderId, resolvedProviders) {
        initialSelectedProviderId ?: repository.getLastSelectedProviderId()
    }

    var searchQuery by remember { mutableStateOf("") }
    var selectedLanguage by remember { mutableStateOf(SupportedLanguages.list.first()) }
    var selectedProvider by remember(resolvedProviders, preferredProviderId) {
        mutableStateOf(
            resolvedProviders.firstOrNull { it.id == preferredProviderId }
                ?: resolvedProviders.firstOrNull()
        )
    }

    val filteredLanguages = remember(searchQuery) {
        if (searchQuery.isBlank()) {
            SupportedLanguages.list
        } else {
            val q = searchQuery.trim().lowercase()
            SupportedLanguages.list.filter {
                it.displayName.lowercase().contains(q) ||
                    it.nativeName.lowercase().contains(q) ||
                    it.code.lowercase().contains(q)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.select_target_language),
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "1. Target Language",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(6.dp))

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search language...", fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search",
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Clear",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp, max = 120.dp)
                ) {
                    if (filteredLanguages.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No languages found",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    } else {
                        items(filteredLanguages) { lang ->
                            val isSelected = selectedLanguage.code == lang.code
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { selectedLanguage = lang }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = lang.fullLabel,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    fontSize = 14.sp
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    text = "2. AI Translation Provider",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(6.dp))

                if (resolvedProviders.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("no_valid_provider_banner")
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "No configured providers available",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Configure Google AI Studio or add a custom NVIDIA NIM / OpenAI-compatible provider in Settings > AI & Translation.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_selection_section"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        resolvedProviders.forEach { provider ->
                            val isChosen = selectedProvider?.id == provider.id
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isChosen) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                },
                                border = if (isChosen) {
                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { selectedProvider = provider }
                                    .testTag("provider_option_${provider.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = isChosen,
                                        onClick = { selectedProvider = provider }
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = provider.displayName,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = MaterialTheme.colorScheme.secondaryContainer
                                            ) {
                                                Text(
                                                    text = provider.apiType.label,
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = "Model: ${provider.modelId}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val activeProvider = selectedProvider
            Button(
                onClick = {
                    if (activeProvider != null) {
                        repository.setLastSelectedProviderId(activeProvider.id)
                        onTranslationStart(selectedLanguage, activeProvider)
                    }
                },
                enabled = activeProvider != null,
                modifier = Modifier.testTag("btn_confirm_translate")
            ) {
                Text("Start Translation")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun SubtitleTranslationProgressDialog(
    currentProgress: Int,
    totalProgress: Int,
    providerName: String,
    statusText: String,
    errorMessage: String?,
    errorInfo: TranslationErrorInfo? = null,
    onRetry: (() -> Unit)? = null,
    onCancel: () -> Unit,
    onDismissError: () -> Unit
) {
    val isError = errorMessage != null || errorInfo != null
    var showTechnicalDetails by remember { mutableStateOf(false) }
    val is429 = errorInfo?.httpStatus == "429" || errorInfo?.retryAfterSeconds != null || errorInfo?.stage == "Rate limiting"

    AlertDialog(
        onDismissRequest = {
            if (isError) {
                onDismissError()
            }
        },
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (isError) Icons.Default.Error else Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isError) {
                            if (is429) "Translation Paused" else "Translation Failed"
                        } else {
                            stringResource(R.string.translating_subtitle)
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }

                val badgeText = errorInfo?.provider ?: providerName
                if (badgeText.isNotBlank() && !isError) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = badgeText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (isError) {
                    val summary = errorInfo?.userSummary ?: errorMessage ?: "Translation could not be completed."
                    val activeProv = errorInfo?.provider?.ifBlank { providerName } ?: providerName.ifBlank { "AI Provider" }
                    val activeMod = errorInfo?.model ?: ""
                    val chunkStr = errorInfo?.chunkInfo ?: ""
                    val httpCode = errorInfo?.httpStatus ?: ""
                    val stageStr = errorInfo?.stage ?: ""
                    val detailedErr = errorInfo?.errorMessage ?: errorMessage ?: "Unknown error"

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Error,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = summary,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            if (is429 && errorInfo?.retryAfterSeconds != null && errorInfo.retryAfterSeconds > 0) {
                                Spacer(Modifier.height(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Timer,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "The provider recommends retrying after about ${errorInfo.retryAfterSeconds} seconds.",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (!errorInfo?.completedCues.isNullOrBlank()) {
                                        "Progress preserved (${errorInfo?.completedCues} cues). Already translated subtitles will not be requested again."
                                    } else {
                                        "Progress preserved. Already translated subtitles will not be requested again."
                                    },
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f)
                                )
                            }

                            Spacer(Modifier.height(10.dp))

                            // Expandable technical details header
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showTechnicalDetails = !showTechnicalDetails }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (showTechnicalDetails) "▲ Technical details" else "▼ Technical details",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (showTechnicalDetails) "Hide" else "Show",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            AnimatedVisibility(visible = showTechnicalDetails) {
                                val clipboardManager = LocalClipboardManager.current
                                var copied by remember { mutableStateOf(false) }

                                val fullDiagnosticText = buildString {
                                    appendLine("Provider: $activeProv")
                                    if (activeMod.isNotBlank()) appendLine("Model: $activeMod")
                                    if (stageStr.isNotBlank()) appendLine("Stage: $stageStr")
                                    if (chunkStr.isNotBlank() && chunkStr != "0 / 0" && chunkStr != "N/A") appendLine("Chunk: $chunkStr")
                                    if (httpCode.isNotBlank() && httpCode != "N/A") appendLine("HTTP status: $httpCode")
                                    if (errorInfo?.retryAfterSeconds != null) appendLine("Retry-After: ${errorInfo.retryAfterSeconds}s")
                                    if (!errorInfo?.completedCues.isNullOrBlank()) appendLine("Progress preserved: ${errorInfo?.completedCues} cues")
                                    if (!errorInfo?.exceptionClass.isNullOrBlank()) appendLine("Exception: ${errorInfo?.exceptionClass}")
                                    appendLine("Message: ${errorInfo?.exceptionMessage?.ifBlank { detailedErr } ?: detailedErr}")
                                    if (!errorInfo?.location.isNullOrBlank()) appendLine("Location: ${errorInfo?.location}")
                                    if (!errorInfo?.causeChain.isNullOrBlank()) appendLine("Cause: ${errorInfo?.causeChain}")
                                    if (!errorInfo?.rootCause.isNullOrBlank()) appendLine("Root cause: ${errorInfo?.rootCause}")
                                    if (!errorInfo?.stackTrace.isNullOrBlank()) {
                                        appendLine("Stack trace:\n${errorInfo?.stackTrace}")
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 8.dp, start = 4.dp, end = 4.dp)
                                ) {
                                    if (activeProv.isNotBlank()) {
                                        Text(
                                            text = "Provider: $activeProv",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (activeMod.isNotBlank()) {
                                        Text(
                                            text = "Model: $activeMod",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (stageStr.isNotBlank()) {
                                        Text(
                                            text = "Stage: $stageStr",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (chunkStr.isNotBlank() && chunkStr != "0 / 0" && chunkStr != "N/A") {
                                        Text(
                                            text = "Chunk: $chunkStr",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (httpCode.isNotBlank() && httpCode != "N/A") {
                                        Text(
                                            text = "HTTP status: $httpCode",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (errorInfo?.retryAfterSeconds != null) {
                                        Text(
                                            text = "Retry-After: ${errorInfo.retryAfterSeconds}s",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (!errorInfo?.completedCues.isNullOrBlank()) {
                                        Text(
                                            text = "Preserved: ${errorInfo?.completedCues} cues",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (!errorInfo?.exceptionClass.isNullOrBlank()) {
                                        Text(
                                            text = "Exception: ${errorInfo?.exceptionClass}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    val dispMsg = errorInfo?.exceptionMessage?.ifBlank { detailedErr } ?: detailedErr
                                    Text(
                                        text = "Message: $dispMsg",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.95f)
                                    )
                                    if (!errorInfo?.location.isNullOrBlank()) {
                                        Text(
                                            text = "Location: ${errorInfo?.location}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (!errorInfo?.causeChain.isNullOrBlank()) {
                                        Text(
                                            text = "Cause: ${errorInfo?.causeChain}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (!errorInfo?.rootCause.isNullOrBlank()) {
                                        Text(
                                            text = "Root cause: ${errorInfo?.rootCause}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (!errorInfo?.stackTrace.isNullOrBlank()) {
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = "Stack trace:",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(max = 140.dp)
                                                .verticalScroll(rememberScrollState())
                                                .padding(top = 2.dp)
                                        ) {
                                            Text(
                                                text = errorInfo?.stackTrace.orEmpty(),
                                                fontSize = 9.sp,
                                                fontFamily = FontFamily.Monospace,
                                                lineHeight = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.padding(6.dp)
                                            )
                                        }
                                    }

                                    Spacer(Modifier.height(6.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        TextButton(
                                            onClick = {
                                                clipboardManager.setText(AnnotatedString(fullDiagnosticText))
                                                copied = true
                                            }
                                        ) {
                                            Icon(
                                                imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                                                contentDescription = "Copy diagnostic info",
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = if (copied) "Copied!" else "Copy details",
                                                fontSize = 11.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val progressFraction = if (totalProgress > 0) {
                        (currentProgress.toFloat() / totalProgress.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }

                    if (totalProgress > 0) {
                        LinearProgressIndicator(
                            progress = { progressFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "$currentProgress / $totalProgress cues",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${(progressFraction * 100).toInt()}%",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = statusText.ifBlank { "Processing subtitles..." },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            if (isError) {
                Button(
                    onClick = { onRetry?.invoke() }
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Retry")
                }
            }
        },
        dismissButton = {
            if (isError) {
                OutlinedButton(onClick = onDismissError) {
                    Text("Dismiss")
                }
            } else {
                OutlinedButton(
                    onClick = onCancel,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    )
}
