package com.example.download.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.download.model.DownloadRecord
import com.example.download.model.DownloadState
import com.example.download.model.QualityOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class DownloadNotificationManager(private val context: Context) {

    companion object {
        const val CHANNEL_ID = "anicore_downloads_channel"
        private const val CHANNEL_NAME = "AniCore Downloads"
        const val GROUP_KEY = "com.example.anicore.DOWNLOADS_GROUP"
        const val NOTIFICATION_ID_BASE = 5000

        const val PHASE_SUBTITLE = "subtitle"
        const val PHASE_VIDEO = "video"
        const val PHASE_FINALIZING = "finalizing"

        private const val ACTION_OFFSET_CONTENT = 1
        private const val ACTION_OFFSET_PAUSE = 2
        private const val ACTION_OFFSET_RESUME = 3
        private const val ACTION_OFFSET_CANCEL = 4

        private const val PROGRESS_THROTTLE_MS = 400L

        private val notificationIdsByDownloadId = ConcurrentHashMap<String, Int>()
        private val assignedIds = ConcurrentHashMap.newKeySet<Int>()
        private val fallbackCounter = AtomicInteger(NOTIFICATION_ID_BASE + 20000)

        private val activePhaseByDownloadId = ConcurrentHashMap<String, String>()
        private val finalizingDownloadIds = ConcurrentHashMap.newKeySet<String>()
        private val throttleMap = ConcurrentHashMap<String, ThrottleState>()

        fun getActivePhase(downloadId: String): String? = activePhaseByDownloadId[downloadId]

        fun isFinalizing(downloadId: String): Boolean = finalizingDownloadIds.contains(downloadId)

        fun clearTaskMetadata(downloadId: String) {
            activePhaseByDownloadId.remove(downloadId)
            finalizingDownloadIds.remove(downloadId)
        }

        /**
         * Returns a stable, strictly unique notification ID for [downloadId] that never collides
         * with [DownloadForegroundService.NOTIFICATION_ID] or any other task's notification ID.
         */
        fun resolveNotificationId(downloadId: String): Int {
            notificationIdsByDownloadId[downloadId]?.let { return it }
            synchronized(notificationIdsByDownloadId) {
                notificationIdsByDownloadId[downloadId]?.let { return it }
                var candidate = NOTIFICATION_ID_BASE + ((downloadId.hashCode() and 0x3FFF))
                while (!assignedIds.add(candidate)) {
                    candidate = fallbackCounter.incrementAndGet()
                }
                notificationIdsByDownloadId[downloadId] = candidate
                return candidate
            }
        }

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 B"
            return when {
                bytes < 1024L -> "$bytes B"
                bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
                bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
                else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            }
        }

        fun formatSubtitleDisplayLabel(rawLabel: String, rawLang: String): String {
            val clean = rawLabel.trim().ifBlank { rawLang.trim() }
            if (clean.isBlank() || clean.equals("none", ignoreCase = true)) return ""
            return if (clean.contains("subtitle", ignoreCase = true)) {
                clean
            } else {
                "$clean Subtitle"
            }
        }

        fun formatComponentSummary(record: DownloadRecord, activePhase: String? = null): String {
            val hasVideo = record.quality.isNotBlank() && !QualityOption.isNoneQuality(record.quality)
            val subDisplay = if (!record.selectedSubtitleLang.equals("none", ignoreCase = true) &&
                record.selectedSubtitleLabel.isNotBlank() &&
                !record.selectedSubtitleLabel.equals("None", ignoreCase = true)
            ) {
                formatSubtitleDisplayLabel(record.selectedSubtitleLabel, record.selectedSubtitleLang)
            } else {
                ""
            }
            val hasSubtitle = subDisplay.isNotBlank()

            return when {
                hasVideo && hasSubtitle -> {
                    when (activePhase) {
                        PHASE_SUBTITLE -> "$subDisplay · ${record.quality}"
                        else -> "${record.quality} · $subDisplay"
                    }
                }
                hasVideo -> record.quality
                hasSubtitle -> subDisplay
                else -> "Auto"
            }
        }
    }

    private data class ThrottleState(
        val lastTimestampMs: Long,
        val lastPercent: Int,
        val lastStatus: DownloadState,
        val lastPhase: String?
    )

    init {
        createChannel()
    }

    private fun getNotificationManager(): NotificationManager? {
        return context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress, controls, and completion for AniCore downloads"
                setShowBadge(false)
            }
            getNotificationManager()?.createNotificationChannel(channel)
        }
    }

    fun getNotificationId(downloadId: String): Int = resolveNotificationId(downloadId)

    private fun createContentPendingIntent(record: DownloadRecord, notifId: Int): PendingIntent {
        val intent = MainActivity.createOpenDownloadsIntent(
            context = context,
            downloadId = record.downloadId,
            animeId = record.animeId,
            episodeNumber = record.episodeNumber
        )
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getActivity(
            context,
            notifId * 10 + ACTION_OFFSET_CONTENT,
            intent,
            flags
        )
    }

    private fun createServiceActionPendingIntent(
        downloadId: String,
        action: String,
        notifId: Int,
        actionOffset: Int
    ): PendingIntent {
        val intent = Intent(context, DownloadForegroundService::class.java).apply {
            this.action = action
            putExtra(DownloadForegroundService.EXTRA_DOWNLOAD_ID, downloadId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getService(
            context,
            notifId * 10 + actionOffset,
            intent,
            flags
        )
    }

    fun buildProgressNotification(
        record: DownloadRecord,
        activePhase: String? = null,
        isFinalizing: Boolean = false,
        grouped: Boolean = false
    ): android.app.Notification {
        val notifId = getNotificationId(record.downloadId)
        val contentIntent = createContentPendingIntent(record, notifId)
        val componentSummary = formatComponentSummary(record, activePhase)
        val hasKnownTotal = record.totalBytes > 0L || record.totalSegments > 0
        val currentPct = if (hasKnownTotal) record.progressPercent.coerceIn(0, 100) else -1

        val progressSummary = when {
            isFinalizing -> {
                if (record.downloadedBytes > 0L) {
                    "100% · ${formatBytes(record.downloadedBytes)}"
                } else {
                    "Finalizing file..."
                }
            }
            record.totalBytes > 0L -> {
                val pct = ((record.downloadedBytes.toDouble() / record.totalBytes.toDouble()) * 100.0)
                    .toInt()
                    .coerceIn(0, 100)
                "$pct% · ${formatBytes(record.downloadedBytes)} / ${formatBytes(record.totalBytes)}"
            }
            record.totalSegments > 0 -> {
                val pct = ((record.downloadedSegments.toDouble() / record.totalSegments.toDouble()) * 100.0)
                    .toInt()
                    .coerceIn(0, 100)
                if (record.downloadedBytes > 0L) {
                    "$pct% · ${formatBytes(record.downloadedBytes)} (${record.downloadedSegments}/${record.totalSegments} segs)"
                } else {
                    "$pct% (${record.downloadedSegments}/${record.totalSegments} segs)"
                }
            }
            record.downloadedBytes > 0L -> {
                "${formatBytes(record.downloadedBytes)} downloaded"
            }
            record.status == DownloadState.QUEUED -> {
                "Queued"
            }
            else -> {
                "Starting download..."
            }
        }

        val contentTitle = "${record.animeTitle} · Episode ${record.episodeNumber}"
        val contentText = "$componentSummary · $progressSummary"
        val subText = if (isFinalizing) "AniCore · Finalizing" else "AniCore · Downloading"
        val isIndeterminate = !isFinalizing && !hasKnownTotal
        val barProgress = if (isFinalizing) 100 else if (hasKnownTotal) currentPct.coerceIn(0, 100) else 0

        val speedAndEta = buildList {
            record.formattedSpeed().takeIf { it.isNotBlank() }?.let { add(it) }
            record.formattedEta().takeIf { it.isNotBlank() }?.let { add(it) }
        }.joinToString(" · ")

        val expandedText = if (speedAndEta.isNotBlank() && !isFinalizing) {
            "$contentText\n$speedAndEta"
        } else {
            contentText
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setSubText(subText)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setProgress(100, barProgress, isIndeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)

        if (grouped) {
            builder.setGroup(GROUP_KEY)
        }

        // Expose Pause and Cancel while downloading/queued, but omit destructive actions while finalizing
        if (!isFinalizing) {
            val pausePendingIntent = createServiceActionPendingIntent(
                downloadId = record.downloadId,
                action = DownloadForegroundService.ACTION_PAUSE_TASK,
                notifId = notifId,
                actionOffset = ACTION_OFFSET_PAUSE
            )
            val cancelPendingIntent = createServiceActionPendingIntent(
                downloadId = record.downloadId,
                action = DownloadForegroundService.ACTION_CANCEL_TASK,
                notifId = notifId,
                actionOffset = ACTION_OFFSET_CANCEL
            )
            builder.addAction(
                android.R.drawable.ic_media_pause,
                "Pause",
                pausePendingIntent
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                cancelPendingIntent
            )
        }

        return builder.build()
    }

    fun buildForegroundSummaryNotification(
        title: String,
        body: String,
        primaryDownloadId: String,
        progress: Int,
        indeterminate: Boolean,
        asGroupSummary: Boolean,
        pauseAllPendingIntent: PendingIntent
    ): android.app.Notification {
        val openDownloadsIntent = MainActivity.createOpenDownloadsIntent(
            context = context,
            downloadId = primaryDownloadId
        )
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setSubText("AniCore · Active Downloads")
            .setContentTitle(title)
            .setContentText(body)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    DownloadForegroundService.NOTIFICATION_ID,
                    openDownloadsIntent,
                    pendingFlags
                )
            )
            .addAction(
                android.R.drawable.ic_media_pause,
                "Pause All",
                pauseAllPendingIntent
            )

        if (asGroupSummary) {
            builder.setGroup(GROUP_KEY).setGroupSummary(true)
        }

        return builder.build()
    }

    /**
     * Unified progress entry point used by [com.example.download.DownloadManager].
     *
     * When a single active/queued task is running, updates the single foreground service
     * notification ID ([DownloadForegroundService.NOTIFICATION_ID]) directly and cancels
     * any stale per-task ID so exactly one notification is shown.
     *
     * When multiple tasks run concurrently, posts each task as a grouped child under
     * [GROUP_KEY] while [DownloadForegroundService] displays the group summary.
     */
    fun showManagedProgress(
        record: DownloadRecord,
        activePhase: String? = null,
        isFinalizing: Boolean = false,
        force: Boolean = false,
        activeTaskCount: Int = 1
    ) {
        if (record.status == DownloadState.CANCELED) {
            cancel(record.downloadId)
            return
        }
        if (record.status == DownloadState.PAUSED) {
            showPaused(record)
            return
        }

        if (activePhase != null) {
            activePhaseByDownloadId[record.downloadId] = activePhase
        }
        if (isFinalizing) {
            finalizingDownloadIds.add(record.downloadId)
        } else {
            finalizingDownloadIds.remove(record.downloadId)
        }

        if (!shouldNotifyProgress(record, activePhase, isFinalizing, force)) {
            return
        }

        val nm = getNotificationManager() ?: return
        val perTaskId = getNotificationId(record.downloadId)
        if (activeTaskCount <= 1) {
            val notification = buildProgressNotification(
                record = record,
                activePhase = activePhase ?: activePhaseByDownloadId[record.downloadId],
                isFinalizing = isFinalizing,
                grouped = false
            )
            runCatching {
                nm.cancel(perTaskId)
                nm.notify(DownloadForegroundService.NOTIFICATION_ID, notification)
            }
        } else {
            val notification = buildProgressNotification(
                record = record,
                activePhase = activePhase ?: activePhaseByDownloadId[record.downloadId],
                isFinalizing = isFinalizing,
                grouped = true
            )
            runCatching {
                nm.notify(perTaskId, notification)
            }
        }
    }

    private fun shouldNotifyProgress(
        record: DownloadRecord,
        activePhase: String?,
        isFinalizing: Boolean,
        force: Boolean
    ): Boolean {
        val now = System.currentTimeMillis()
        val hasKnownTotal = record.totalBytes > 0L || record.totalSegments > 0
        val currentPct = if (hasKnownTotal) record.progressPercent.coerceIn(0, 100) else -1

        if (!force && !isFinalizing) {
            val prev = throttleMap[record.downloadId]
            if (prev != null &&
                prev.lastStatus == record.status &&
                prev.lastPhase == activePhase &&
                (now - prev.lastTimestampMs) < PROGRESS_THROTTLE_MS &&
                currentPct < 100
            ) {
                return false
            }
        }
        throttleMap[record.downloadId] = ThrottleState(
            lastTimestampMs = now,
            lastPercent = currentPct,
            lastStatus = record.status,
            lastPhase = activePhase
        )
        return true
    }

    fun showProgress(
        record: DownloadRecord,
        activePhase: String? = null,
        isFinalizing: Boolean = false,
        force: Boolean = false
    ) {
        if (record.status == DownloadState.CANCELED) {
            cancel(record.downloadId)
            return
        }
        if (record.status == DownloadState.PAUSED) {
            showPaused(record)
            return
        }

        if (activePhase != null) {
            activePhaseByDownloadId[record.downloadId] = activePhase
        }
        if (isFinalizing) {
            finalizingDownloadIds.add(record.downloadId)
        } else {
            finalizingDownloadIds.remove(record.downloadId)
        }

        if (!shouldNotifyProgress(record, activePhase, isFinalizing, force)) {
            return
        }

        val notifId = getNotificationId(record.downloadId)
        val notification = buildProgressNotification(
            record = record,
            activePhase = activePhase,
            isFinalizing = isFinalizing,
            grouped = false
        )

        runCatching {
            getNotificationManager()?.notify(notifId, notification)
        }
    }

    fun showPaused(record: DownloadRecord) {
        clearTaskMetadata(record.downloadId)
        val notifId = getNotificationId(record.downloadId)
        val contentIntent = createContentPendingIntent(record, notifId)
        val componentSummary = formatComponentSummary(record)

        val hasKnownTotal = record.totalBytes > 0L || record.totalSegments > 0
        val pct = if (hasKnownTotal) record.progressPercent.coerceIn(0, 100) else 0

        val progressSummary = when {
            record.totalBytes > 0L -> {
                "$pct% · ${formatBytes(record.downloadedBytes)} / ${formatBytes(record.totalBytes)}"
            }
            record.totalSegments > 0 -> {
                if (record.downloadedBytes > 0L) {
                    "$pct% · ${formatBytes(record.downloadedBytes)} (${record.downloadedSegments}/${record.totalSegments} segs)"
                } else {
                    "$pct% (${record.downloadedSegments}/${record.totalSegments} segs)"
                }
            }
            record.downloadedBytes > 0L -> {
                "${formatBytes(record.downloadedBytes)} downloaded"
            }
            else -> {
                "Paused"
            }
        }

        val contentTitle = "${record.animeTitle} · Episode ${record.episodeNumber}"
        val contentText = "Paused · $componentSummary · $progressSummary"

        throttleMap[record.downloadId] = ThrottleState(
            lastTimestampMs = System.currentTimeMillis(),
            lastPercent = if (hasKnownTotal) pct else -1,
            lastStatus = DownloadState.PAUSED,
            lastPhase = null
        )

        val resumePendingIntent = createServiceActionPendingIntent(
            downloadId = record.downloadId,
            action = DownloadForegroundService.ACTION_RESUME_TASK,
            notifId = notifId,
            actionOffset = ACTION_OFFSET_RESUME
        )
        val cancelPendingIntent = createServiceActionPendingIntent(
            downloadId = record.downloadId,
            action = DownloadForegroundService.ACTION_CANCEL_TASK,
            notifId = notifId,
            actionOffset = ACTION_OFFSET_CANCEL
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_pause)
            .setSubText("AniCore · Paused")
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setProgress(100, pct, false)
            .setOngoing(false)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .addAction(
                android.R.drawable.ic_media_play,
                "Resume",
                resumePendingIntent
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                cancelPendingIntent
            )
            .build()

        runCatching {
            getNotificationManager()?.notify(notifId, notification)
        }
    }

    fun showCompleted(record: DownloadRecord) {
        clearTaskMetadata(record.downloadId)
        throttleMap.remove(record.downloadId)
        val notifId = getNotificationId(record.downloadId)
        val contentIntent = createContentPendingIntent(record, notifId)
        val componentSummary = formatComponentSummary(record)
        val sizeSummary = if (record.downloadedBytes > 0L) {
            " · ${formatBytes(record.downloadedBytes)}"
        } else {
            ""
        }

        val contentTitle = "${record.animeTitle} · Episode ${record.episodeNumber}"
        val contentText = "Completed · $componentSummary · 100%$sizeSummary"

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setSubText("AniCore · Completed")
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setProgress(0, 0, false)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .build()

        runCatching {
            getNotificationManager()?.notify(notifId, notification)
        }
    }

    fun showFailed(record: DownloadRecord) {
        clearTaskMetadata(record.downloadId)
        throttleMap.remove(record.downloadId)
        val notifId = getNotificationId(record.downloadId)
        val contentIntent = createContentPendingIntent(record, notifId)
        val componentSummary = formatComponentSummary(record)
        val errorSummary = record.errorMessage?.takeIf { it.isNotBlank() } ?: "Download failed"

        val contentTitle = "${record.animeTitle} · Episode ${record.episodeNumber}"
        val contentText = "Failed · $componentSummary · $errorSummary"

        val resumePendingIntent = createServiceActionPendingIntent(
            downloadId = record.downloadId,
            action = DownloadForegroundService.ACTION_RESUME_TASK,
            notifId = notifId,
            actionOffset = ACTION_OFFSET_RESUME
        )
        val cancelPendingIntent = createServiceActionPendingIntent(
            downloadId = record.downloadId,
            action = DownloadForegroundService.ACTION_CANCEL_TASK,
            notifId = notifId,
            actionOffset = ACTION_OFFSET_CANCEL
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setSubText("AniCore · Failed")
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setProgress(0, 0, false)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .addAction(
                android.R.drawable.ic_media_play,
                "Resume",
                resumePendingIntent
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                cancelPendingIntent
            )
            .build()

        runCatching {
            getNotificationManager()?.notify(notifId, notification)
        }
    }

    fun cancel(downloadId: String) {
        clearTaskMetadata(downloadId)
        throttleMap.remove(downloadId)
        val notifId = getNotificationId(downloadId)
        runCatching {
            getNotificationManager()?.cancel(notifId)
        }
    }
}

