package com.example.ui.screens.settings

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SettingsInputComponent
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.translation.TranslationProviderManager
import com.example.translation.cache.TranslatedSubtitleCache
import com.example.translation.model.TranslationApiType
import com.example.translation.model.TranslationProviderConfig
import com.example.translation.model.validateCustomProviderFields
import com.example.translation.providers.GoogleAIStudioProvider
import androidx.compose.foundation.layout.navigationBarsPadding
import com.example.translation.security.SecureKeyStorage
import com.example.ui.components.design.GlassPanel
import com.example.ui.components.design.GlassTopBar
import com.example.ui.components.design.SectionHeader
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiTranslationSettingsPage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val providerManager = remember { TranslationProviderManager(context) }
    val repository = providerManager.repository
    val cache = remember { TranslatedSubtitleCache(context) }

    val allProviders by repository.providersFlow.collectAsStateWithLifecycle()
    val customProviders = remember(allProviders) {
        allProviders.filterNot { it.id == TranslationProviderConfig.GOOGLE_AI_STUDIO_ID }
    }

    // Google AI State
    var googleApiKey by remember { mutableStateOf(SecureKeyStorage.getGoogleApiKey(context)) }
    var showGoogleKey by remember { mutableStateOf(false) }
    var selectedGoogleModel by remember { mutableStateOf(providerManager.googleProvider.getSelectedModel()) }
    var discoveredGoogleModels by remember { mutableStateOf(GoogleAIStudioProvider.CURATED_MODELS) }
    var isDiscoveringGoogleModels by remember { mutableStateOf(false) }
    var customGoogleModelInput by remember {
        mutableStateOf(
            if (selectedGoogleModel !in GoogleAIStudioProvider.CURATED_MODELS) selectedGoogleModel else ""
        )
    }
    var showGoogleModelDropdown by remember { mutableStateOf(false) }
    var isTestingGoogle by remember { mutableStateOf(false) }
    var googleTestStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    // Custom providers testing & editor state
    val testingProviderIds = remember { mutableStateMapOf<String, Boolean>() }
    val providerTestResults = remember { mutableStateMapOf<String, Pair<Boolean, String>>() }

    var showProviderEditor by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<TranslationProviderConfig?>(null) }
    var providerPendingDelete by remember { mutableStateOf<TranslationProviderConfig?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            GlassTopBar(
                title = stringResource(R.string.settings_ai_title),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("ai_settings_back_button")) {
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                SectionHeader(title = "AI Translation Providers")
                Text(
                    text = "Configure Google AI Studio or add custom NVIDIA NIM and OpenAI-compatible providers. When starting a subtitle translation, you will explicitly pick which configured provider to run.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 1. Google AI Studio Card (Primary Built-in Provider)
                GlassPanel(
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("card_google_ai")
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.settings_google_ai),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (googleApiKey.isNotBlank()) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surface
                                }
                            ) {
                                Text(
                                    text = if (googleApiKey.isNotBlank()) "Configured" else "Not Configured",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (googleApiKey.isNotBlank()) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.settings_google_ai_desc),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(Modifier.height(12.dp))

                        OutlinedTextField(
                            value = googleApiKey,
                            onValueChange = {
                                googleApiKey = it
                                SecureKeyStorage.saveGoogleApiKey(context, it)
                                repository.refresh()
                            },
                            label = { Text(stringResource(R.string.settings_api_key)) },
                            singleLine = true,
                            visualTransformation = if (showGoogleKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    onClick = { showGoogleKey = !showGoogleKey },
                                    modifier = Modifier.testTag("google_key_visibility_toggle")
                                ) {
                                    Icon(
                                        imageVector = if (showGoogleKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (showGoogleKey) "Hide key" else "Show key"
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("google_api_key_input")
                        )

                        Spacer(Modifier.height(10.dp))

                        Text(
                            text = stringResource(R.string.settings_model),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))

                        Box(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = selectedGoogleModel,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Select Model") },
                                trailingIcon = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isDiscoveringGoogleModels) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp
                                            )
                                            Spacer(Modifier.width(4.dp))
                                        } else if (googleApiKey.isNotBlank()) {
                                            IconButton(
                                                onClick = {
                                                    isDiscoveringGoogleModels = true
                                                    scope.launch {
                                                        val models = providerManager.googleProvider.discoverAvailableModels()
                                                        discoveredGoogleModels = models
                                                        isDiscoveringGoogleModels = false
                                                    }
                                                }
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Refresh,
                                                    contentDescription = "Discover Models",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        IconButton(onClick = { showGoogleModelDropdown = true }) {
                                            Icon(
                                                imageVector = Icons.Default.ArrowDropDown,
                                                contentDescription = "Show models"
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showGoogleModelDropdown = true }
                                    .testTag("google_model_selector")
                            )

                            DropdownMenu(
                                expanded = showGoogleModelDropdown,
                                onDismissRequest = { showGoogleModelDropdown = false }
                            ) {
                                discoveredGoogleModels.forEach { modelName ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    text = modelName,
                                                    fontWeight = if (modelName == selectedGoogleModel) FontWeight.Bold else FontWeight.Normal
                                                )
                                                if (modelName == GoogleAIStudioProvider.DEFAULT_MODEL) {
                                                    Text(
                                                        text = "Default / Recommended",
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.primary
                                                    )
                                                }
                                            }
                                        },
                                        onClick = {
                                            selectedGoogleModel = modelName
                                            providerManager.googleProvider.setSelectedModel(modelName)
                                            repository.refresh()
                                            customGoogleModelInput = ""
                                            showGoogleModelDropdown = false
                                        }
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))

                        OutlinedTextField(
                            value = customGoogleModelInput,
                            onValueChange = {
                                customGoogleModelInput = it
                                if (it.isNotBlank()) {
                                    selectedGoogleModel = it.trim()
                                    providerManager.googleProvider.setSelectedModel(it.trim())
                                    repository.refresh()
                                }
                            },
                            label = { Text("Or enter custom model ID") },
                            placeholder = { Text("e.g. gemini-2.5-flash") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(Modifier.height(14.dp))

                        OutlinedButton(
                            onClick = {
                                isTestingGoogle = true
                                googleTestStatus = null
                                scope.launch {
                                    val result = providerManager.googleProvider.testConnection()
                                    googleTestStatus = Pair(result.isSuccess, result.message)
                                    isTestingGoogle = false
                                }
                            },
                            enabled = !isTestingGoogle && googleApiKey.isNotBlank(),
                            modifier = Modifier.testTag("google_test_button")
                        ) {
                            if (isTestingGoogle) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(stringResource(R.string.settings_test_connection))
                        }

                        AnimatedVisibility(visible = googleTestStatus != null) {
                            val (success, msg) = googleTestStatus ?: Pair(false, "")
                            ConnectionStatusBanner(isSuccess = success, message = msg)
                        }
                    }
                }

                // 2. Custom Providers Section + Add New Provider
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_providers_section"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_custom_providers),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.settings_custom_providers_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            editingProvider = null
                            showProviderEditor = true
                        },
                        modifier = Modifier.testTag("add_provider_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_add_provider))
                    }
                }

                if (customProviders.isEmpty()) {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("empty_custom_providers_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "No custom providers added yet",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Tap \"Add New Provider\" to configure NVIDIA NIM or any OpenAI-compatible Chat Completions endpoint.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    customProviders.forEach { provider ->
                        val isTesting = testingProviderIds[provider.id] == true
                        val testResult = providerTestResults[provider.id]
                        CustomProviderCard(
                            provider = provider,
                            isTesting = isTesting,
                            testResult = testResult,
                            onTest = {
                                testingProviderIds[provider.id] = true
                                providerTestResults.remove(provider.id)
                                scope.launch {
                                    val result = providerManager.testConnectionById(provider.id)
                                    providerTestResults[provider.id] = Pair(result.isSuccess, result.message)
                                    testingProviderIds[provider.id] = false
                                }
                            },
                            onEdit = {
                                editingProvider = provider
                                showProviderEditor = true
                            },
                            onRemove = {
                                providerPendingDelete = provider
                            }
                        )
                    }
                }

                // 3. Translation Cache Management Card
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Translation Storage & Cache",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Translated subtitle files are cached locally so they can be reloaded instantly offline without consuming API quota.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(Modifier.height(14.dp))

                        FilledTonalButton(
                            onClick = {
                                cache.clearCache()
                                Toast.makeText(context, context.getString(R.string.cache_cleared), Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            ),
                            modifier = Modifier.testTag("clear_cache_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.clear_cache))
                        }
                    }
                }
            }
        }
    }

    if (showProviderEditor) {
        ProviderEditorDialog(
            existingProvider = editingProvider,
            existingApiKey = editingProvider?.let { SecureKeyStorage.getProviderApiKey(context, it.id) }.orEmpty(),
            onTestConnection = { previewConfig, rawKey ->
                providerManager.testConnection(previewConfig, rawKey)
            },
            onSave = { apiType, displayName, apiKey, modelId, baseUrl ->
                val result = if (editingProvider == null) {
                    repository.addCustomProvider(apiType, displayName, apiKey, modelId, baseUrl)
                } else {
                    repository.updateCustomProvider(editingProvider!!.id, apiType, displayName, apiKey, modelId, baseUrl)
                }
                if (result.isSuccess) {
                    editingProvider?.id?.let { providerTestResults.remove(it) }
                    showProviderEditor = false
                    editingProvider = null
                }
                result
            },
            onDismiss = {
                showProviderEditor = false
                editingProvider = null
            }
        )
    }

    providerPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { providerPendingDelete = null },
            title = { Text("Remove Provider?") },
            text = {
                Text("Remove \"${target.displayName}\" (${target.modelId.ifBlank { target.apiType.label }}) and delete its stored API key? Other configured providers will remain untouched.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        repository.removeCustomProvider(target.id)
                        providerTestResults.remove(target.id)
                        providerPendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_remove_provider_button")
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { providerPendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun CustomProviderCard(
    provider: TranslationProviderConfig,
    isTesting: Boolean,
    testResult: Pair<Boolean, String>?,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("provider_card_${provider.id}")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.SettingsInputComponent,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = provider.displayName,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = provider.apiType.label,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (provider.isCompleteAndValid) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    }
                ) {
                    Text(
                        text = if (provider.isCompleteAndValid) "Configured" else "Needs Attention",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (provider.isCompleteAndValid) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onErrorContainer
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = "Model: ${provider.modelId.ifBlank { "Not configured" }}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Endpoint: ${provider.baseUrl.ifBlank { "Not configured" }}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (provider.hasApiKey) "API Key: Configured (encrypted)" else "API Key: Missing",
                fontSize = 12.sp,
                color = if (provider.hasApiKey) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
            )

            if (!provider.needsAttentionReason.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = provider.needsAttentionReason,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onTest,
                    enabled = !isTesting && provider.isCompleteAndValid,
                    modifier = Modifier.testTag("test_provider_button_${provider.id}")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.settings_test_connection))
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("edit_provider_button_${provider.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Edit ${provider.displayName}"
                        )
                    }
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.testTag("remove_provider_button_${provider.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Remove ${provider.displayName}",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            AnimatedVisibility(visible = testResult != null) {
                val (success, msg) = testResult ?: Pair(false, "")
                ConnectionStatusBanner(
                    isSuccess = success,
                    message = msg,
                    modifier = Modifier.testTag("provider_test_result_${provider.id}")
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderEditorDialog(
    existingProvider: TranslationProviderConfig?,
    existingApiKey: String,
    onTestConnection: suspend (TranslationProviderConfig, String) -> com.example.translation.model.ProviderTestResult,
    onSave: (TranslationApiType, String, String, String, String) -> Result<TranslationProviderConfig>,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val initialType = existingProvider?.apiType?.takeIf {
        it == TranslationApiType.NVIDIA_NIM || it == TranslationApiType.OPENAI_COMPATIBLE
    } ?: TranslationApiType.NVIDIA_NIM

    var selectedType by remember { mutableStateOf(initialType) }
    var displayName by remember {
        mutableStateOf(
            existingProvider?.displayName ?: initialType.label
        )
    }
    var apiKey by remember { mutableStateOf(existingApiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var modelId by remember { mutableStateOf(existingProvider?.modelId.orEmpty()) }
    var baseUrl by remember {
        mutableStateOf(
            existingProvider?.baseUrl?.takeIf { it.isNotBlank() } ?: initialType.defaultBaseUrl
        )
    }

    var validationError by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (existingProvider == null) {
                    stringResource(R.string.settings_add_provider)
                } else {
                    stringResource(R.string.settings_edit_provider)
                },
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Provider / API Type",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(TranslationApiType.NVIDIA_NIM, TranslationApiType.OPENAI_COMPATIBLE).forEach { type ->
                        val isSelected = selectedType == type
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                val previousType = selectedType
                                selectedType = type
                                if (type == TranslationApiType.NVIDIA_NIM) {
                                    if (baseUrl.isBlank()) {
                                        baseUrl = TranslationApiType.NVIDIA_NIM.defaultBaseUrl
                                    }
                                    if (displayName.isBlank() || displayName == previousType.label) {
                                        displayName = TranslationApiType.NVIDIA_NIM.label
                                    }
                                } else {
                                    if (baseUrl.trim() == TranslationApiType.NVIDIA_NIM.defaultBaseUrl) {
                                        baseUrl = ""
                                    }
                                    if (displayName.isBlank() || displayName == previousType.label) {
                                        displayName = ""
                                    }
                                }
                                validationError = null
                                testResult = null
                            },
                            label = { Text(type.label) },
                            modifier = Modifier.testTag(
                                if (type == TranslationApiType.NVIDIA_NIM) "provider_type_nvidia" else "provider_type_openai"
                            )
                        )
                    }
                }

                OutlinedTextField(
                    value = displayName,
                    onValueChange = {
                        displayName = it
                        validationError = null
                    },
                    label = { Text("Display Name") },
                    placeholder = {
                        Text(
                            if (selectedType == TranslationApiType.NVIDIA_NIM) {
                                "e.g. NVIDIA NIM"
                            } else {
                                "e.g. OpenAI / DeepSeek / Local LLM"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_form_name_input")
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = {
                        apiKey = it
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.settings_api_key)) },
                    placeholder = {
                        Text(
                            if (selectedType == TranslationApiType.NVIDIA_NIM) "nvapi-..." else "sk-..."
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = { showApiKey = !showApiKey },
                            modifier = Modifier.testTag("provider_form_key_visibility")
                        ) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showApiKey) "Hide key" else "Show key"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_form_key_input")
                )

                OutlinedTextField(
                    value = modelId,
                    onValueChange = {
                        modelId = it
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.settings_model)) },
                    placeholder = {
                        Text(
                            if (selectedType == TranslationApiType.NVIDIA_NIM) {
                                "e.g. meta/llama-3.1-70b-instruct"
                            } else {
                                "e.g. gpt-4o-mini"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_form_model_input")
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.settings_endpoint)) },
                    placeholder = {
                        Text(
                            if (selectedType == TranslationApiType.NVIDIA_NIM) {
                                TranslationApiType.NVIDIA_NIM.defaultBaseUrl
                            } else {
                                "https://api.example.com/v1"
                            }
                        )
                    },
                    supportingText = {
                        Text(
                            text = if (selectedType == TranslationApiType.NVIDIA_NIM) {
                                "Default NVIDIA NIM base URL: https://integrate.api.nvidia.com/v1"
                            } else {
                                "Base URL for your OpenAI-compatible Chat Completions endpoint"
                            },
                            fontSize = 11.sp
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_form_url_input")
                )

                if (!validationError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_form_error")
                    ) {
                        Text(
                            text = validationError.orEmpty(),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        val check = validateCustomProviderFields(
                            apiType = selectedType,
                            displayName = displayName,
                            apiKey = apiKey,
                            modelId = modelId,
                            baseUrl = baseUrl
                        )
                        if (!check.isValid) {
                            validationError = check.errorMessage
                            return@OutlinedButton
                        }
                        validationError = null
                        isTesting = true
                        testResult = null
                        scope.launch {
                            val previewConfig = TranslationProviderConfig(
                                id = existingProvider?.id ?: "preview",
                                apiType = selectedType,
                                displayName = displayName.trim(),
                                modelId = modelId.trim(),
                                baseUrl = baseUrl.trim(),
                                isBuiltIn = false,
                                hasApiKey = apiKey.isNotBlank()
                            )
                            val res = onTestConnection(previewConfig, apiKey.trim())
                            testResult = Pair(res.isSuccess, res.message)
                            isTesting = false
                        }
                    },
                    enabled = !isTesting,
                    modifier = Modifier.testTag("provider_form_test_button")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.settings_test_connection))
                }

                AnimatedVisibility(visible = testResult != null) {
                    val (success, msg) = testResult ?: Pair(false, "")
                    ConnectionStatusBanner(isSuccess = success, message = msg)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val result = onSave(selectedType, displayName, apiKey, modelId, baseUrl)
                    if (result.isFailure) {
                        validationError = result.exceptionOrNull()?.message ?: "Invalid configuration."
                    }
                },
                modifier = Modifier.testTag("provider_form_save_button")
            ) {
                Text(stringResource(R.string.settings_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("provider_form_cancel_button")
            ) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun ConnectionStatusBanner(
    isSuccess: Boolean,
    message: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isSuccess) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = if (isSuccess) Icons.Default.CheckCircle else Icons.Default.Error,
                contentDescription = null,
                tint = if (isSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                fontSize = 12.sp,
                color = if (isSuccess) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}
