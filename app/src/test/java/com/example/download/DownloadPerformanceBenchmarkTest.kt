package com.example.download

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.anicli.AniCliService
import com.example.data.models.AnimeSource
import com.example.data.models.EpisodeItem
import com.example.data.models.PlaybackStream
import com.example.download.database.DownloadRepository
import com.example.download.model.DownloadState
import com.example.download.service.DownloadForegroundService
import com.example.download.storage.DownloadStorage
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.lang.management.ManagementFactory
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reproducible local-HTTP benchmark comparing BEFORE and AFTER download throughput,
 * persistence/notification overhead, CPU time, and heap memory usage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadPerformanceBenchmarkTest {

    private lateinit var context: Context
    private lateinit var repository: DownloadRepository
    private lateinit var downloadManager: DownloadManager
    private lateinit var server: HttpServer
    private var baseUrl: String = ""

    private val directPayloadSize = 12 * 1024 * 1024 // 12 MB
    private val directPayload = ByteArray(directPayloadSize) { i -> if (i == 0) 0x47 else ((i * 17) and 0xFF).toByte() }

    private val hlsSegmentCount = 30
    private val hlsSegmentSize = 256 * 1024 // 256 KB per segment (~7.5 MB total)
    private val hlsSegmentLatencyMs = 35L // Realistic per-segment server/network RTT
    private val hlsSegmentPayload = ByteArray(hlsSegmentSize) { i -> if (i == 0) 0x47 else ((i * 29) and 0xFF).toByte() }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        repository = DownloadRepository.getInstance(context)
        repository.deleteAllDownloads(deleteFiles = true)
        repository.setWifiOnly(false)
        repository.setMaxConcurrent(2)
        downloadManager = DownloadManager.getInstance(context)

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 64)
        server.executor = Executors.newFixedThreadPool(8)

        server.createContext("/direct/ep1.mp4") { ex ->
            val rangeHeader = ex.requestHeaders.getFirst("Range")
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val start = rangeHeader.removePrefix("bytes=").substringBefore("-").toIntOrNull() ?: 0
                val len = (directPayloadSize - start).coerceAtLeast(0)
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.responseHeaders.add("Content-Range", "bytes $start-${directPayloadSize - 1}/$directPayloadSize")
                ex.sendResponseHeaders(206, len.toLong())
                ex.responseBody.use { os -> os.write(directPayload, start, len) }
            } else {
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.sendResponseHeaders(200, directPayloadSize.toLong())
                ex.responseBody.use { os -> os.write(directPayload) }
            }
        }

        server.createContext("/hls/index.m3u8") { ex ->
            val manifest = buildString {
                appendLine("#EXTM3U")
                appendLine("#EXT-X-VERSION:3")
                appendLine("#EXT-X-TARGETDURATION:4")
                for (i in 0 until hlsSegmentCount) {
                    appendLine("#EXTINF:4.0,")
                    appendLine("$baseUrl/hls/seg_$i.ts")
                }
                appendLine("#EXT-X-ENDLIST")
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
            ex.sendResponseHeaders(200, manifest.size.toLong())
            ex.responseBody.use { os -> os.write(manifest) }
        }

        server.createContext("/hls/seg_") { ex ->
            Thread.sleep(hlsSegmentLatencyMs)
            ex.responseHeaders.add("Content-Type", "video/mp2t")
            ex.sendResponseHeaders(200, hlsSegmentSize.toLong())
            ex.responseBody.use { os -> os.write(hlsSegmentPayload) }
        }

        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        repository.deleteAllDownloads(deleteFiles = true)
        server.stop(0)
    }

    private fun usedHeapMb(): Double {
        System.gc()
        Thread.sleep(30)
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
    }

    @Test
    fun `benchmark direct stream download through full DownloadManager pipeline`() = runBlocking {
        val sysNotifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotifMgr = Shadows.shadowOf(sysNotifMgr)
        sysNotifMgr.cancelAll()

        val serviceController = Robolectric.buildService(DownloadForegroundService::class.java).create()
        val progressEvents = AtomicInteger(0)
        val flowEmissions = AtomicInteger(0)

        val job = launch {
            downloadManager.downloadsFlow.collect { list ->
                val rec = list.firstOrNull { it.animeId == "bench-direct" }
                if (rec != null) {
                    flowEmissions.incrementAndGet()
                    if (rec.status == DownloadState.DOWNLOADING) {
                        progressEvents.incrementAndGet()
                    }
                }
            }
        }

        val cpuBean = ManagementFactory.getThreadMXBean()
        val heapBefore = usedHeapMb()
        val startNs = System.nanoTime()
        val startCpuNs = cpuBean.currentThreadCpuTime

        val episode = EpisodeItem(
            id = "ep-1",
            number = "1",
            title = "Episode 1",
            source = AnimeSource.ANI_CLI,
            animeId = "bench-direct",
            animeTitle = "Benchmark Direct"
        )
        val stream = PlaybackStream(url = "$baseUrl/direct/ep1.mp4", quality = "1080p")
        val downloadId = downloadManager.enqueueDownload(
            animeId = "bench-direct",
            animeTitle = "Benchmark Direct",
            animeCoverUrl = "",
            episode = episode,
            stream = stream,
            quality = "1080p"
        )

        // Wait up to 30s for completion
        val deadline = System.currentTimeMillis() + 30_000L
        while (System.currentTimeMillis() < deadline) {
            val rec = repository.getRecord(downloadId)
            if (rec?.status == DownloadState.COMPLETED || rec?.status == DownloadState.FAILED) {
                break
            }
            kotlinx.coroutines.delay(15)
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val cpuMs = (cpuBean.currentThreadCpuTime - startCpuNs) / 1_000_000.0
        val heapAfter = usedHeapMb()
        val finalRec = repository.getRecord(downloadId)
        job.cancel()
        serviceController.destroy()

        assertEquals(DownloadState.COMPLETED, finalRec?.status)
        assertEquals(directPayloadSize.toLong(), File(finalRec!!.filePath).length())

        val throughputMbps = (directPayloadSize / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
        println(
            "BENCHMARK_DIRECT | sizeMB=${"%.2f".format(directPayloadSize / (1024.0 * 1024.0))} " +
                "| elapsedMs=${"%.1f".format(elapsedMs)} " +
                "| throughputMBps=${"%.2f".format(throughputMbps)} " +
                "| progressUpdates=${progressEvents.get()} " +
                "| flowEmissions=${flowEmissions.get()} " +
                "| notifCount=${shadowNotifMgr.size()} " +
                "| heapDeltaMB=${"%.2f".format(heapAfter - heapBefore)} " +
                "| testThreadCpuMs=${"%.1f".format(cpuMs)}"
        )
        assertTrue(throughputMbps > 0.0)
    }

    @Test
    fun `benchmark HLS segmented stream download through AniCliService and DownloadManager`() = runBlocking {
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        val aniCli = AniCliService(client = client)
        val destFile = DownloadStorage.getDestinationFile(context, "Benchmark HLS", "1", "ts", "1080p")
        val tempFile = DownloadStorage.getTempFile(context, "dl_bench_hls", destFile)
        val progressCount = AtomicInteger(0)

        val heapBefore = usedHeapMb()
        val startNs = System.nanoTime()

        val result = aniCli.download(
            stream = PlaybackStream(url = "$baseUrl/hls/index.m3u8", quality = "1080p"),
            selectedQuality = "1080p",
            destinationFile = destFile,
            tempFile = tempFile,
            streamClient = client,
            onProgress = { _, _, _, _, _, _ ->
                progressCount.incrementAndGet()
            }
        )

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val heapAfter = usedHeapMb()
        val file = result.getOrThrow()
        val totalBytes = hlsSegmentCount.toLong() * hlsSegmentSize.toLong()
        assertEquals(totalBytes, file.length())
        file.delete()

        val throughputMbps = (totalBytes / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
        println(
            "BENCHMARK_HLS | segments=$hlsSegmentCount | rttMs=$hlsSegmentLatencyMs " +
                "| sizeMB=${"%.2f".format(totalBytes / (1024.0 * 1024.0))} " +
                "| elapsedMs=${"%.1f".format(elapsedMs)} " +
                "| throughputMBps=${"%.2f".format(throughputMbps)} " +
                "| progressCallbacks=${progressCount.get()} " +
                "| heapDeltaMB=${"%.2f".format(heapAfter - heapBefore)}"
        )
        assertTrue(throughputMbps > 0.0)
    }

    @Test
    fun `benchmark two concurrent direct downloads`() = runBlocking {
        val startNs = System.nanoTime()
        val id1 = downloadManager.enqueueDownload(
            animeId = "bench-conc-1",
            animeTitle = "Benchmark Conc 1",
            animeCoverUrl = "",
            episode = EpisodeItem(
                id = "e1",
                number = "1",
                title = "Ep 1",
                source = AnimeSource.ANI_CLI,
                animeId = "bench-conc-1",
                animeTitle = "Benchmark Conc 1"
            ),
            stream = PlaybackStream(url = "$baseUrl/direct/ep1.mp4", quality = "1080p"),
            quality = "1080p"
        )
        val id2 = downloadManager.enqueueDownload(
            animeId = "bench-conc-2",
            animeTitle = "Benchmark Conc 2",
            animeCoverUrl = "",
            episode = EpisodeItem(
                id = "e1",
                number = "1",
                title = "Ep 1",
                source = AnimeSource.ANI_CLI,
                animeId = "bench-conc-2",
                animeTitle = "Benchmark Conc 2"
            ),
            stream = PlaybackStream(url = "$baseUrl/direct/ep1.mp4", quality = "1080p"),
            quality = "1080p"
        )

        val deadline = System.currentTimeMillis() + 30_000L
        while (System.currentTimeMillis() < deadline) {
            val r1 = repository.getRecord(id1)?.status
            val r2 = repository.getRecord(id2)?.status
            if (r1 == DownloadState.COMPLETED && r2 == DownloadState.COMPLETED) break
            kotlinx.coroutines.delay(15)
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertEquals(DownloadState.COMPLETED, repository.getRecord(id1)?.status)
        assertEquals(DownloadState.COMPLETED, repository.getRecord(id2)?.status)

        val totalMb = (2.0 * directPayloadSize) / (1024.0 * 1024.0)
        val combinedThroughput = totalMb / (elapsedMs / 1000.0)
        println(
            "BENCHMARK_CONCURRENT | tasks=2 | totalSizeMB=${"%.2f".format(totalMb)} " +
                "| elapsedMs=${"%.1f".format(elapsedMs)} " +
                "| combinedThroughputMBps=${"%.2f".format(combinedThroughput)}"
        )
    }
}
