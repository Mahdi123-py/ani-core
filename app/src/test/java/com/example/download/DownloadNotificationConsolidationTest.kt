package com.example.download

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.download.database.DownloadRepository
import com.example.download.model.DownloadRecord
import com.example.download.model.DownloadState
import com.example.download.service.DownloadForegroundService
import com.example.download.service.DownloadNotificationManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadNotificationConsolidationTest {

    private lateinit var context: Context
    private lateinit var sysNotifMgr: NotificationManager
    private lateinit var repository: DownloadRepository
    private lateinit var notifManager: DownloadNotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        sysNotifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        sysNotifMgr.cancelAll()
        repository = DownloadRepository.getInstance(context)
        repository.deleteAllDownloads(deleteFiles = false)
        notifManager = DownloadNotificationManager(context)
    }

    @After
    fun tearDown() {
        repository.deleteAllDownloads(deleteFiles = false)
        sysNotifMgr.cancelAll()
    }

    @Test
    fun `single active download posts exactly one notification on foreground service ID`() {
        val shadow = Shadows.shadowOf(sysNotifMgr)
        val record = sampleRecord(id = "dl_single_1", ep = "1", downloaded = 50L, total = 100L)
        repository.saveOrUpdate(record)

        // Start foreground service + emit progress through DownloadManager's unified API
        val controller = Robolectric.buildService(DownloadForegroundService::class.java).create()
        notifManager.showManagedProgress(
            record = record,
            activePhase = DownloadNotificationManager.PHASE_VIDEO,
            force = true,
            activeTaskCount = 1
        )

        val allActive = shadow.allNotifications
        assertEquals(
            "Single active download must produce exactly ONE notification, found ${allActive.size}",
            1,
            allActive.size
        )

        val fgNotif = shadow.getNotification(DownloadForegroundService.NOTIFICATION_ID)
        assertNotNull("Foreground service notification ID must be used", fgNotif)
        assertNull(
            "Separate per-task notification ID must NOT duplicate single active download",
            shadow.getNotification(notifManager.getNotificationId(record.downloadId))
        )
        assertEquals("Frieren · Episode 1", fgNotif.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(fgNotif.extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("50%"))
        assertEquals(listOf("Pause", "Cancel"), fgNotif.actions.map { it.title.toString() })

        // Progress updates keep replacing the same single notification
        val updated = record.copy(downloadedBytes = 80L)
        repository.saveOrUpdate(updated)
        notifManager.showManagedProgress(
            record = updated,
            activePhase = DownloadNotificationManager.PHASE_VIDEO,
            force = true,
            activeTaskCount = 1
        )
        assertEquals(1, shadow.allNotifications.size)
        assertTrue(
            shadow.getNotification(DownloadForegroundService.NOTIFICATION_ID)
                .extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("80%")
        )

        // Finalizing removes destructive actions on the single notification
        notifManager.showManagedProgress(
            record = updated.copy(downloadedBytes = 100L),
            activePhase = DownloadNotificationManager.PHASE_FINALIZING,
            isFinalizing = true,
            force = true,
            activeTaskCount = 1
        )
        assertEquals(1, shadow.allNotifications.size)
        val finalizingNotif = shadow.getNotification(DownloadForegroundService.NOTIFICATION_ID)
        assertEquals("AniCore · Finalizing", finalizingNotif.extras.getString(Notification.EXTRA_SUB_TEXT))
        assertTrue(finalizingNotif.actions.isNullOrEmpty())

        controller.destroy()
    }

    @Test
    fun `multiple concurrent downloads use a single group summary and grouped children`() {
        val shadow = Shadows.shadowOf(sysNotifMgr)
        val rec1 = sampleRecord(id = "dl_multi_1", ep = "1", downloaded = 30L, total = 100L)
        val rec2 = sampleRecord(id = "dl_multi_2", ep = "2", downloaded = 60L, total = 100L)
        repository.saveOrUpdate(rec1)
        repository.saveOrUpdate(rec2)

        val controller = Robolectric.buildService(DownloadForegroundService::class.java).create()
        notifManager.showManagedProgress(rec1, activePhase = DownloadNotificationManager.PHASE_VIDEO, force = true, activeTaskCount = 2)
        notifManager.showManagedProgress(rec2, activePhase = DownloadNotificationManager.PHASE_VIDEO, force = true, activeTaskCount = 2)

        val summary = shadow.getNotification(DownloadForegroundService.NOTIFICATION_ID)
        assertNotNull(summary)
        assertEquals(DownloadNotificationManager.GROUP_KEY, summary.group)
        assertTrue((summary.flags and Notification.FLAG_GROUP_SUMMARY) != 0)

        val child1 = shadow.getNotification(notifManager.getNotificationId(rec1.downloadId))
        val child2 = shadow.getNotification(notifManager.getNotificationId(rec2.downloadId))
        assertNotNull(child1)
        assertNotNull(child2)
        assertEquals(DownloadNotificationManager.GROUP_KEY, child1.group)
        assertEquals(DownloadNotificationManager.GROUP_KEY, child2.group)
        assertFalse((child1.flags and Notification.FLAG_GROUP_SUMMARY) != 0)
        assertFalse((child2.flags and Notification.FLAG_GROUP_SUMMARY) != 0)

        // Exactly 1 summary + 2 grouped children = 3 notification objects (no duplicate for same task)
        assertEquals(3, shadow.allNotifications.size)
        controller.destroy()
    }

    @Test
    fun `completion and pause post cleanly on task ID without clobbering`() {
        val shadow = Shadows.shadowOf(sysNotifMgr)
        val record = sampleRecord(id = "dl_done_1", ep = "3", downloaded = 100L, total = 100L)
            .copy(status = DownloadState.COMPLETED)

        notifManager.showCompleted(record)
        val doneNotif = shadow.getNotification(notifManager.getNotificationId(record.downloadId))
        assertNotNull(doneNotif)
        assertEquals("AniCore · Completed", doneNotif.extras.getString(Notification.EXTRA_SUB_TEXT))
        assertEquals(1, shadow.allNotifications.size)

        val paused = record.copy(status = DownloadState.PAUSED, downloadedBytes = 40L)
        notifManager.showPaused(paused)
        val pausedNotif = shadow.getNotification(notifManager.getNotificationId(paused.downloadId))
        assertNotNull(pausedNotif)
        assertEquals(listOf("Resume", "Cancel"), pausedNotif.actions.map { it.title.toString() })
        assertEquals(1, shadow.allNotifications.size)
    }

    private fun sampleRecord(
        id: String,
        ep: String,
        downloaded: Long,
        total: Long
    ): DownloadRecord {
        return DownloadRecord(
            downloadId = id,
            animeId = "frieren",
            animeTitle = "Frieren",
            episodeId = "ep-$ep",
            episodeNumber = ep,
            episodeTitle = "Episode $ep",
            provider = "Miruro",
            sourceUrl = "https://cdn.example.com/ep$ep.mp4",
            quality = "1080p",
            downloadedBytes = downloaded,
            totalBytes = total,
            status = DownloadState.DOWNLOADING
        )
    }
}
