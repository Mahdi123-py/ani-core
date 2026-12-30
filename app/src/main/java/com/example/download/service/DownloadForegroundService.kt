package com.example.download.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.example.download.DownloadManager
import com.example.download.model.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "anicore_downloads_channel"
        const val NOTIFICATION_ID = 4801

        const val ACTION_START_OR_UPDATE = "com.example.download.action.START_OR_UPDATE"
        const val ACTION_PAUSE_TASK = "com.example.download.action.PAUSE_TASK"
        const val ACTION_RESUME_TASK = "com.example.download.action.RESUME_TASK"
        const val ACTION_CANCEL_TASK = "com.example.download.action.CANCEL_TASK"
        const val ACTION_PAUSE_ALL = "com.example.download.action.PAUSE_ALL"
        const val ACTION_DELETE_EPISODE = "com.example.download.action.DELETE_EPISODE"

        const val EXTRA_DOWNLOAD_ID = "extra_download_id"
        const val EXTRA_ANIME_ID = "extra_anime_id"
        const val EXTRA_ANIME_TITLE = "extra_anime_title"
        const val EXTRA_EPISODE_NUMBER = "extra_episode_number"

        private const val WAKELOCK_TAG = "AniCore:DownloadForegroundWakeLock"
        private const val WAKELOCK_TIMEOUT_MS = 60L * 60L * 1000L // 60 minutes max per acquisition

        fun startServiceSafely(context: Context) {
            try {
                val appCtx = context.applicationContext ?: context
                val intent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                    action = ACTION_START_OR_UPDATE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (_: Exception) {
                // Ignore background restriction or unit test environment exceptions
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isForegroundStarted = false
    private val notifManager by lazy { DownloadNotificationManager(applicationContext) }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundWithInitialNotification()
        observeDownloads()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isForegroundStarted) {
            startForegroundWithInitialNotification()
        }

        val manager = DownloadManager.getInstance(applicationContext)
        when (intent?.action) {
            ACTION_PAUSE_TASK -> {
                val downloadId = intent.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty()
                if (downloadId.isNotBlank()) {
                    manager.pauseDownload(downloadId)
                }
            }
            ACTION_RESUME_TASK -> {
                val downloadId = intent.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty()
                if (downloadId.isNotBlank()) {
                    acquireWakeLockIfNeeded()
                    manager.resumeDownload(downloadId)
                }
            }
            ACTION_CANCEL_TASK -> {
                val downloadId = intent.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty()
                if (downloadId.isNotBlank()) {
                    manager.cancelDownload(downloadId)
                }
            }
            ACTION_PAUSE_ALL -> {
                manager.pauseAllActive()
            }
            ACTION_DELETE_EPISODE -> {
                val animeId = intent.getStringExtra(EXTRA_ANIME_ID).orEmpty()
                val animeTitle = intent.getStringExtra(EXTRA_ANIME_TITLE).orEmpty()
                val episodeNumber = intent.getStringExtra(EXTRA_EPISODE_NUMBER).orEmpty()
                if (animeId.isNotBlank() && episodeNumber.isNotBlank()) {
                    manager.deleteEpisodeDownloadsAsync(animeId, animeTitle, episodeNumber)
                }
            }
            ACTION_START_OR_UPDATE, null -> {
                if (manager.hasActiveOrQueuedDownloads()) {
                    acquireWakeLockIfNeeded()
                    manager.ensureQueueProcessing()
                }
            }
        }

        if (!manager.hasActiveOrQueuedDownloads()) {
            releaseWakeLock()
            stopForegroundSafely()
            stopSelf()
        }

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val manager = DownloadManager.getInstance(applicationContext)
        if (manager.hasActiveOrQueuedDownloads()) {
            // Keep service alive and continue active/queued transfers after the user closes the Activity window
            acquireWakeLockIfNeeded()
            manager.ensureQueueProcessing()
        } else {
            releaseWakeLock()
            stopForegroundSafely()
            stopSelf()
        }
    }

    private fun observeDownloads() {
        monitorJob?.cancel()
        val manager = DownloadManager.getInstance(applicationContext)
        monitorJob = serviceScope.launch {
            var lastNotifTimeMs = 0L
            var lastPrimaryId = ""
            var lastPrimaryStatus: DownloadState? = null
            var lastTaskSignature = ""

            combine(
                manager.downloadsFlow,
                manager.activeSubtitleTaskCountFlow
            ) { records, activeSubCount ->
                records to activeSubCount
            }.collectLatest { (records, activeSubCount) ->
                val active = records.filter { it.status == DownloadState.DOWNLOADING }
                val queued = records.filter { it.status == DownloadState.QUEUED }
                val videoTaskCount = active.size + queued.size

                if (videoTaskCount == 0 && activeSubCount <= 0) {
                    releaseWakeLock()
                    stopForegroundSafely()
                    stopSelf()
                    return@collectLatest
                }

                acquireWakeLockIfNeeded()

                val primary = active.firstOrNull() ?: queued.firstOrNull()
                val now = System.currentTimeMillis()
                val taskSignature = "${active.size}_${queued.size}_$activeSubCount"
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

                if (primary != null && videoTaskCount == 1) {
                    val hasKnownTotal = primary.totalBytes > 0L || primary.totalSegments > 0
                    val progressPct = if (hasKnownTotal) primary.progressPercent.coerceIn(0, 100) else 0
                    val stateChanged = primary.downloadId != lastPrimaryId ||
                        primary.status != lastPrimaryStatus ||
                        taskSignature != lastTaskSignature
                    if (!stateChanged && progressPct < 100 && (now - lastNotifTimeMs) < 500L) {
                        return@collectLatest
                    }
                    lastNotifTimeMs = now
                    lastPrimaryId = primary.downloadId
                    lastPrimaryStatus = primary.status
                    lastTaskSignature = taskSignature

                    val notification = notifManager.buildProgressNotification(
                        record = primary,
                        activePhase = DownloadNotificationManager.getActivePhase(primary.downloadId),
                        isFinalizing = DownloadNotificationManager.isFinalizing(primary.downloadId),
                        grouped = false
                    )
                    // Ensure no stale per-task notification coexists alongside NOTIFICATION_ID
                    nm?.cancel(notifManager.getNotificationId(primary.downloadId))
                    nm?.notify(NOTIFICATION_ID, notification)
                } else if (primary != null && videoTaskCount > 1) {
                    val hasKnownTotal = primary.totalBytes > 0L || primary.totalSegments > 0
                    val progressPct = if (hasKnownTotal) primary.progressPercent.coerceIn(0, 100) else 0
                    val stateChanged = primary.downloadId != lastPrimaryId ||
                        primary.status != lastPrimaryStatus ||
                        taskSignature != lastTaskSignature
                    if (!stateChanged && progressPct < 100 && (now - lastNotifTimeMs) < 500L) {
                        return@collectLatest
                    }
                    lastNotifTimeMs = now
                    lastPrimaryId = primary.downloadId
                    lastPrimaryStatus = primary.status
                    lastTaskSignature = taskSignature

                    val summaryTitle = "AniCore · $videoTaskCount Active Downloads"
                    val summaryBody = buildList {
                        if (active.isNotEmpty()) add("${active.size} downloading")
                        if (queued.isNotEmpty()) add("${queued.size} queued")
                        if (activeSubCount > 0) add("$activeSubCount subtitle")
                    }.joinToString(" · ")

                    val summaryNotification = notifManager.buildForegroundSummaryNotification(
                        title = summaryTitle,
                        body = summaryBody,
                        primaryDownloadId = primary.downloadId,
                        progress = progressPct,
                        indeterminate = !hasKnownTotal,
                        asGroupSummary = true,
                        pauseAllPendingIntent = createPauseAllPendingIntent()
                    )
                    nm?.notify(NOTIFICATION_ID, summaryNotification)

                    // Ensure active/queued children are published under the shared group
                    (active + queued).forEach { item ->
                        val childNotif = notifManager.buildProgressNotification(
                            record = item,
                            activePhase = DownloadNotificationManager.getActivePhase(item.downloadId),
                            isFinalizing = DownloadNotificationManager.isFinalizing(item.downloadId),
                            grouped = true
                        )
                        nm?.notify(notifManager.getNotificationId(item.downloadId), childNotif)
                    }
                } else {
                    val stateChanged = lastPrimaryId.isNotEmpty() || taskSignature != lastTaskSignature
                    if (!stateChanged && (now - lastNotifTimeMs) < 500L) {
                        return@collectLatest
                    }
                    lastNotifTimeMs = now
                    lastPrimaryId = ""
                    lastPrimaryStatus = null
                    lastTaskSignature = taskSignature

                    val subNotification = notifManager.buildForegroundSummaryNotification(
                        title = if (activeSubCount > 1) {
                            "AniCore · Downloading $activeSubCount Subtitles"
                        } else {
                            "AniCore · Downloading Subtitle"
                        },
                        body = "Saving subtitle track for offline playback...",
                        primaryDownloadId = "",
                        progress = 0,
                        indeterminate = true,
                        asGroupSummary = false,
                        pauseAllPendingIntent = createPauseAllPendingIntent()
                    )
                    nm?.notify(NOTIFICATION_ID, subNotification)
                }
            }
        }
    }

    private fun acquireWakeLockIfNeeded() {
        try {
            val currentLock = wakeLock
            if (currentLock != null && currentLock.isHeld) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
            wakeLock = lock
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            val currentLock = wakeLock
            if (currentLock != null && currentLock.isHeld) {
                currentLock.release()
            }
            wakeLock = null
        } catch (_: Exception) {
        }
    }

    private fun startForegroundWithInitialNotification() {
        val manager = DownloadManager.getInstance(applicationContext)
        val records = manager.downloadsFlow.value
        val active = records.filter { it.status == DownloadState.DOWNLOADING }
        val queued = records.filter { it.status == DownloadState.QUEUED }
        val videoTaskCount = active.size + queued.size
        val primary = active.firstOrNull() ?: queued.firstOrNull()

        val notification = if (primary != null && videoTaskCount == 1) {
            notifManager.buildProgressNotification(
                record = primary,
                activePhase = DownloadNotificationManager.getActivePhase(primary.downloadId),
                isFinalizing = DownloadNotificationManager.isFinalizing(primary.downloadId),
                grouped = false
            )
        } else {
            val body = if (videoTaskCount > 1) {
                "${active.size} downloading · ${queued.size} queued"
            } else {
                "Preparing episode download..."
            }
            notifManager.buildForegroundSummaryNotification(
                title = if (videoTaskCount > 1) {
                    "AniCore · $videoTaskCount Active Downloads"
                } else {
                    "AniCore · Background Downloader"
                },
                body = body,
                primaryDownloadId = primary?.downloadId.orEmpty(),
                progress = 0,
                indeterminate = true,
                asGroupSummary = videoTaskCount > 1,
                pauseAllPendingIntent = createPauseAllPendingIntent()
            )
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        } catch (_: Exception) {
        }
    }

    private fun stopForegroundSafely() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        } finally {
            isForegroundStarted = false
        }
    }

    private fun createPauseAllPendingIntent(): PendingIntent {
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pauseAllIntent = Intent(this, DownloadForegroundService::class.java).apply {
            action = ACTION_PAUSE_ALL
        }
        return PendingIntent.getService(
            this,
            NOTIFICATION_ID + 1,
            pauseAllIntent,
            pendingFlags
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AniCore Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background anime episode download progress"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

