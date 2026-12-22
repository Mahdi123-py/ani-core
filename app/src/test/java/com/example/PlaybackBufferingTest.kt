package com.example

import androidx.media3.exoplayer.DefaultLoadControl
import com.example.network.TrafficPurpose
import com.example.ui.components.PlaybackBufferConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackBufferingTest {

    @Test
    fun `test LoadControl configuration constants match 2 to 5 minutes target`() {
        // Minimum buffer target is 2 minutes (120,000 ms)
        assertEquals(120_000, PlaybackBufferConfig.MIN_BUFFER_MS)
        // Maximum buffer target is 5 minutes (300,000 ms)
        assertEquals(300_000, PlaybackBufferConfig.MAX_BUFFER_MS)
        // Fast initial startup: 2.5 seconds
        assertEquals(2_500, PlaybackBufferConfig.BUFFER_FOR_PLAYBACK_MS)
        // Rebuffer recovery: 5.0 seconds
        assertEquals(5_000, PlaybackBufferConfig.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        // Memory guard ceiling: 160 MB
        assertEquals(160 * 1024 * 1024, PlaybackBufferConfig.TARGET_BUFFER_BYTES)
        // Back-buffer: 30 seconds
        assertEquals(30_000, PlaybackBufferConfig.BACK_BUFFER_DURATION_MS)
    }

    @Test
    fun `test createLoadControl builds valid DefaultLoadControl instance`() {
        val loadControl = PlaybackBufferConfig.createLoadControl()
        assertNotNull(loadControl)
        assertTrue(loadControl is DefaultLoadControl)
    }

    @Test
    fun `test calculateBufferedIndicator with normal VOD stream`() {
        // Duration: 100 minutes (6,000,000 ms)
        // Playback: 20 minutes (1,200,000 ms)
        // Buffered: 35 minutes (2,100,000 ms)
        val durationMs = 6_000_000L
        val playbackMs = 1_200_000L
        val bufferedMs = 2_100_000L

        val indicator = PlaybackBufferConfig.calculateBufferedIndicator(
            currentPositionMs = playbackMs,
            bufferedPositionMs = bufferedMs,
            durationMs = durationMs,
            isLive = false
        )

        assertNotNull(indicator)
        assertEquals(0.35f, indicator!!, 0.001f)
    }

    @Test
    fun `test calculateBufferedIndicator edge cases`() {
        val durationMs = 1_440_000L // 24 minutes

        // Case 1: Buffered position equal to playback position -> null (do not draw)
        assertNull(
            PlaybackBufferConfig.calculateBufferedIndicator(
                currentPositionMs = 300_000L,
                bufferedPositionMs = 300_000L,
                durationMs = durationMs,
                isLive = false
            )
        )

        // Case 2: Buffered position behind playback position -> null
        assertNull(
            PlaybackBufferConfig.calculateBufferedIndicator(
                currentPositionMs = 400_000L,
                bufferedPositionMs = 300_000L,
                durationMs = durationMs,
                isLive = false
            )
        )

        // Case 3: Live stream -> null (no forward buffer beyond live window)
        assertNull(
            PlaybackBufferConfig.calculateBufferedIndicator(
                currentPositionMs = 100_000L,
                bufferedPositionMs = 200_000L,
                durationMs = durationMs,
                isLive = true
            )
        )

        // Case 4: Duration 0 or unset -> null
        assertNull(
            PlaybackBufferConfig.calculateBufferedIndicator(
                currentPositionMs = 10_000L,
                bufferedPositionMs = 50_000L,
                durationMs = 0L,
                isLive = false
            )
        )
        assertNull(
            PlaybackBufferConfig.calculateBufferedIndicator(
                currentPositionMs = 10_000L,
                bufferedPositionMs = 50_000L,
                durationMs = -1L,
                isLive = false
            )
        )

        // Case 5: Buffered position beyond duration is clamped to 1.0f
        val clampedIndicator = PlaybackBufferConfig.calculateBufferedIndicator(
            currentPositionMs = 500_000L,
            bufferedPositionMs = 2_000_000L, // greater than 1,440,000L
            durationMs = durationMs,
            isLive = false
        )
        assertNotNull(clampedIndicator)
        assertEquals(1.0f, clampedIndicator!!, 0.001f)
    }

    @Test
    fun `test BufferDiagnostic calculation and summary formatting`() {
        // Playback: 12:31 (751,000 ms)
        // Buffered: 15:47 (947,000 ms)
        // Ahead: 3:16 (196,000 ms)
        // Duration: 24:00 (1,440,000 ms)
        val playbackMs = (12 * 60 + 31) * 1000L
        val bufferedMs = (15 * 60 + 47) * 1000L
        val durationMs = 24 * 60 * 1000L

        val diagnostic = PlaybackBufferConfig.getDiagnostic(
            currentPositionMs = playbackMs,
            bufferedPositionMs = bufferedMs,
            durationMs = durationMs,
            isLoading = true,
            isLive = false
        )

        assertEquals(196_000L, diagnostic.bufferedAheadMs)
        assertEquals(751_000L, diagnostic.currentPositionMs)
        assertEquals(947_000L, diagnostic.bufferedPositionMs)
        assertEquals(1_440_000L, diagnostic.durationMs)
        assertTrue(diagnostic.isLoading)

        val summary = diagnostic.formatSummary()
        assertTrue(summary.contains("Playback: 12:31"))
        assertTrue(summary.contains("Buffered: 15:47"))
        assertTrue(summary.contains("Ahead: 03:16 (3m 16s)"))
        assertTrue(summary.contains("Duration: 24:00"))
        assertTrue(summary.contains("Loading: true"))
    }

    @Test
    fun `test network architecture remains intact`() {
        // STREAM purpose dedicated to media & video segments
        assertEquals("STREAM", TrafficPurpose.STREAM.name)
        assertEquals("PROVIDER", TrafficPurpose.PROVIDER.name)
        assertEquals("AI_API", TrafficPurpose.AI_API.name)
    }
}
