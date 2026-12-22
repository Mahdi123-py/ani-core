package com.example.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.anicli.MiruroBrowserPageState
import com.example.data.anicli.MiruroChallengeDetector
import com.example.data.anicli.MiruroGeckoManager
import com.example.data.anicli.MiruroProvider
import com.example.data.anicli.MiruroVerificationState
import com.example.ui.theme.AniCliGreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * Compact, responsive Material 3 modal dialog hosting the real Mozilla GeckoView browser session
 * for manual Cloudflare verification.
 *
 * UX behavior:
 * - No address bar or unnecessary browser chrome.
 * - Starts compact (~90% width, ~60% height) with a quick expand/shrink toggle (~88% height)
 *   for interactive challenges that need extra room.
 * - Automatically detects genuine completion when control returns from Cloudflare to Miruro
 *   (without waiting for the full homepage DOM to finish rendering), closes automatically,
 *   retains the exact verified [GeckoSession], and resumes the original search.
 */
@Composable
fun MiruroVerificationDialog(
    geckoManager: MiruroGeckoManager?,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
    initialUrl: String = MiruroProvider.DEFAULT_BASE_URL,
    modifier: Modifier = Modifier
) {
    val verificationState by (geckoManager?.verificationState
        ?: remember { MutableStateFlow(MiruroVerificationState.VERIFICATION_FAILED) })
        .collectAsStateWithLifecycle()
    val verificationError by (geckoManager?.verificationError
        ?: remember { MutableStateFlow<String?>("Mozilla GeckoView runtime is unavailable on this device.") })
        .collectAsStateWithLifecycle()

    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf<GeckoSession?>(null) }
    var initError by remember { mutableStateOf<String?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isLoadingPage by remember { mutableStateOf(true) }
    var lastLoadSucceeded by remember { mutableStateOf(true) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var pageTitle by remember { mutableStateOf<String?>(null) }
    var browserPageState by remember { mutableStateOf(MiruroBrowserPageState.LOADING) }
    var sawChallengeSignal by remember { mutableStateOf(false) }
    var isExpanded by remember { mutableStateOf(false) }
    var isAutoVerifying by remember { mutableStateOf(false) }
    var verifiedCallbackSent by remember { mutableStateOf(false) }

    fun syncPageState(
        url: String = currentUrl,
        title: String? = pageTitle,
        loading: Boolean = isLoadingPage,
        succeeded: Boolean = lastLoadSucceeded
    ) {
        browserPageState = geckoManager?.updateBrowserPageState(
            url = url,
            title = title,
            isLoading = loading,
            lastLoadSucceeded = succeeded
        ) ?: MiruroChallengeDetector.classifyBrowserPageState(
            url = url,
            title = title,
            isLoading = loading,
            lastLoadSucceeded = succeeded
        )
    }

    fun maybeAutoComplete(
        url: String = currentUrl,
        title: String? = pageTitle,
        loading: Boolean = isLoadingPage,
        succeeded: Boolean = lastLoadSucceeded
    ) {
        val manager = geckoManager ?: return
        if (isAutoVerifying || verifiedCallbackSent) return
        val ready = MiruroChallengeDetector.shouldAutoCompleteVerification(
            url = url,
            title = title,
            isLoading = loading,
            lastLoadSucceeded = succeeded,
            sawChallengeSignal = sawChallengeSignal
        )
        if (!ready) return

        isAutoVerifying = true
        scope.launch {
            try {
                val ok = manager.autoVerifyCurrentSession(
                    fallbackUrl = url.ifBlank { initialUrl },
                    sawChallengeSignal = sawChallengeSignal
                )
                if (ok && !verifiedCallbackSent) {
                    verifiedCallbackSent = true
                    onVerified()
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                isAutoVerifying = false
            }
        }
    }

    fun triggerManualRetry(targetUrl: String) {
        val manager = geckoManager ?: return
        if (isAutoVerifying || verifiedCallbackSent) return
        val probeTarget = targetUrl.takeIf { MiruroChallengeDetector.isMiruroHost(it) } ?: initialUrl
        isAutoVerifying = true
        scope.launch {
            try {
                val ok = manager.verifyActiveBrowserSession(probeTarget)
                if (ok && !verifiedCallbackSent) {
                    verifiedCallbackSent = true
                    onVerified()
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                isAutoVerifying = false
            }
        }
    }

    LaunchedEffect(geckoManager, initialUrl) {
        if (geckoManager == null) {
            initError = "Mozilla GeckoView runtime is not available in this environment."
            isLoadingPage = false
            syncPageState(loading = false, succeeded = false)
            return@LaunchedEffect
        }
        try {
            val created = geckoManager.createAndOpenVerificationSession(
                callbacks = object : MiruroGeckoManager.BrowserDialogCallbacks {
                    override fun onLocationChanged(url: String) {
                        currentUrl = url
                        if (MiruroChallengeDetector.isChallengeUrl(url)) {
                            sawChallengeSignal = true
                        }
                        syncPageState(url = url)
                        maybeAutoComplete(url = url)
                    }

                    override fun onPageStart(url: String) {
                        currentUrl = url
                        isLoadingPage = true
                        loadProgress = 12
                        if (MiruroChallengeDetector.isChallengeUrl(url)) {
                            sawChallengeSignal = true
                        }
                        syncPageState(url = url, loading = true, succeeded = true)
                    }

                    override fun onProgressChange(progress: Int) {
                        loadProgress = progress.coerceIn(0, 100)
                    }

                    override fun onPageStop(success: Boolean) {
                        isLoadingPage = false
                        lastLoadSucceeded = success
                        loadProgress = 100
                        syncPageState(loading = false, succeeded = success)
                        if (success) {
                            maybeAutoComplete(loading = false, succeeded = true)
                        }
                    }

                    override fun onTitleChange(title: String?) {
                        pageTitle = title
                        if (MiruroChallengeDetector.isChallengePageTitle(title)) {
                            sawChallengeSignal = true
                        }
                        syncPageState(title = title)
                        maybeAutoComplete(title = title)
                    }

                    override fun onChallengeObserved() {
                        sawChallengeSignal = true
                    }
                }
            )
            session = created
            created.loadUri(initialUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            initError = t.message ?: "Failed to start Mozilla GeckoView."
            isLoadingPage = false
            syncPageState(loading = false, succeeded = false)
        }
    }

    DisposableEffect(geckoManager) {
        onDispose {
            geckoManager?.clearDialogCallbacks()
            val activeSession = session
            session = null
            // Retains the exact GeckoSession when VERIFIED; never destroys it on popup dismissal.
            geckoManager?.releaseVerificationSession(activeSession)
        }
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            dismissOnBackPress = true
        )
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier
                .fillMaxWidth(0.90f)
                .widthIn(max = 560.dp)
                .fillMaxHeight(if (isExpanded) 0.88f else 0.60f)
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
                .testTag("miruro_verification_dialog")
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Minimalist header — no address bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Security check",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { session?.reload() },
                        enabled = session != null && !isAutoVerifying,
                        modifier = Modifier.testTag("miruro_verify_reload_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Reload check",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { isExpanded = !isExpanded },
                        modifier = Modifier.testTag("miruro_verify_expand_button")
                    ) {
                        Icon(
                            imageVector = if (isExpanded) {
                                Icons.Rounded.CloseFullscreen
                            } else {
                                Icons.Rounded.OpenInFull
                            },
                            contentDescription = if (isExpanded) "Shrink window" else "Expand window",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Thin loading / verifying progress bar
                if (isLoadingPage || isAutoVerifying || verificationState == MiruroVerificationState.VERIFYING) {
                    if (isAutoVerifying || verificationState == MiruroVerificationState.VERIFYING) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("miruro_verify_progress")
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { (loadProgress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("miruro_verify_progress")
                        )
                    }
                } else {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }

                // Only show a compact status strip when finalizing, verified, or errored
                when {
                    verificationState == MiruroVerificationState.VERIFIED -> {
                        VerificationCompactStrip(
                            color = AniCliGreen.copy(alpha = 0.14f),
                            contentColor = AniCliGreen,
                            text = "Verified — continuing search...",
                            icon = Icons.Rounded.CheckCircle
                        )
                    }
                    verificationState == MiruroVerificationState.VERIFICATION_FAILED -> {
                        VerificationCompactStrip(
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            text = verificationError ?: "Could not verify yet. Please complete the check and retry.",
                            icon = Icons.Rounded.ErrorOutline
                        )
                    }
                    browserPageState == MiruroBrowserPageState.NAVIGATION_FAILED -> {
                        VerificationCompactStrip(
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            text = "Failed to load verification page. Tap Reload.",
                            icon = Icons.Rounded.ErrorOutline
                        )
                    }
                }

                // Full interactive GeckoView surface
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    when {
                        initError != null -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = initError!!,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        session != null -> {
                            AndroidView(
                                factory = { ctx ->
                                    GeckoView(ctx).apply {
                                        setSession(requireNotNull(session))
                                    }
                                },
                                update = { view ->
                                    val activeSession = session
                                    if (activeSession != null && view.session !== activeSession) {
                                        view.setSession(activeSession)
                                    }
                                },
                                onRelease = { view ->
                                    runCatching { view.releaseSession() }
                                },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("miruro_geckoview")
                            )
                        }
                        else -> {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                CircularProgressIndicator(strokeWidth = 2.5.dp)
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "Loading security check...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                // Compact footer — Cancel always visible; Retry shown only if auto-check failed
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isAutoVerifying) "Finalizing..." else "Closes automatically",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = onCancel,
                            modifier = Modifier.testTag("miruro_verify_cancel_button")
                        ) {
                            Text("Cancel")
                        }
                        if (verificationState == MiruroVerificationState.VERIFICATION_FAILED &&
                            session != null &&
                            geckoManager != null
                        ) {
                            Button(
                                onClick = { triggerManualRetry(currentUrl.ifBlank { initialUrl }) },
                                enabled = !isAutoVerifying,
                                modifier = Modifier.testTag("miruro_verify_check_button")
                            ) {
                                Text("Retry")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VerificationCompactStrip(
    color: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    Surface(
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("miruro_verify_status_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
