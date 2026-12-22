package com.example.ui.components

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * Configuration and diagnostic helpers for AniCore's media streaming buffer.
 *
 * Configures Media3/ExoPlayer forward buffering for 2–5 minutes ahead of playback position
 * when network bandwidth and stream availability allow, while guaranteeing fast startup,
 * reliable rebuffer recovery, and device memory safety.
 */
@UnstableApi
object PlaybackBufferConfig {

    // Forward buffering thresholds: 2 to 5 minutes
    const val MIN_BUFFER_MS = 120_000 // 2 minutes (120,000 ms) minimum forward buffer target
    const val MAX_BUFFER_MS = 300_000 // 5 minutes (300,000 ms) maximum forward buffer target

    // Startup & Rebuffer thresholds
    const val BUFFER_FOR_PLAYBACK_MS = 2_500 // 2.5s fast initial playback start
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 5_000 // 5.0s smooth recovery after network stall

    // Memory safety ceiling: 160 MB allocation guard (prevents unbounded memory usage on high-bitrate streams)
    const val TARGET_BUFFER_BYTES = 160 * 1024 * 1024

    // Back-buffer: 30 seconds retained for instant small rewinds without network re-fetch
    const val BACK_BUFFER_DURATION_MS = 30_000

    /**
     * Builds an optimized [DefaultLoadControl] that allows ExoPlayer to buffer 2–5 minutes ahead
     * for VOD media without delaying initial startup or exhausting RAM.
     */
    fun createLoadControl(): LoadControl {
        val allocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        return DefaultLoadControl.Builder()
            .setAllocator(allocator)
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .setTargetBufferBytes(TARGET_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(BACK_BUFFER_DURATION_MS, true)
            .build()
    }

    /**
     * Diagnostic snapshot representing the player's buffer ahead status.
     */
    data class BufferDiagnostic(
        val currentPositionMs: Long,
        val bufferedPositionMs: Long,
        val durationMs: Long,
        val bufferedAheadMs: Long,
        val playbackFraction: Float,
        val bufferedFraction: Float,
        val isLoading: Boolean,
        val isLive: Boolean
    ) {
        fun formatSummary(): String {
            val aheadSec = bufferedAheadMs / 1000
            val aheadMin = aheadSec / 60
            val aheadRemSec = aheadSec % 60
            return "Playback: ${formatMs(currentPositionMs)} | Buffered: ${formatMs(bufferedPositionMs)} | " +
                    "Ahead: ${formatMs(bufferedAheadMs)} (${aheadMin}m ${aheadRemSec}s) | " +
                    "Duration: ${formatMs(durationMs)} | Loading: $isLoading | Live: $isLive"
        }

        private fun formatMs(ms: Long): String {
            if (ms <= 0) return "00:00"
            val totalSec = ms / 1000
            val m = totalSec / 60
            val s = totalSec % 60
            val h = m / 60
            val remM = m % 60
            return if (h > 0) String.format("%02d:%02d:%02d", h, remM, s) else String.format("%02d:%02d", m, s)
        }
    }

    /**
     * Computes the visual buffered fraction for the progress bar.
     * Returns null if no forward buffer indicator should be displayed (e.g. live stream,
     * unknown duration, or buffer not ahead of current playback).
     */
    fun calculateBufferedIndicator(
        currentPositionMs: Long,
        bufferedPositionMs: Long,
        durationMs: Long,
        isLive: Boolean
    ): Float? {
        if (isLive || durationMs <= 0L) return null
        val safeCurrent = currentPositionMs.coerceIn(0L, durationMs)
        val safeBuffered = bufferedPositionMs.coerceIn(0L, durationMs)

        // Only draw if buffered position is ahead of playback position
        if (safeBuffered <= safeCurrent) return null

        return (safeBuffered.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Builds a [BufferDiagnostic] snapshot for development logging and verification.
     */
    fun getDiagnostic(
        currentPositionMs: Long,
        bufferedPositionMs: Long,
        durationMs: Long,
        isLoading: Boolean,
        isLive: Boolean
    ): BufferDiagnostic {
        val safeCurrent = currentPositionMs.coerceAtLeast(0L)
        val safeDuration = durationMs.coerceAtLeast(0L)
        val safeBuffered = bufferedPositionMs.coerceAtLeast(0L)
        val aheadMs = (safeBuffered - safeCurrent).coerceAtLeast(0L)

        val playFrac = if (safeDuration > 0L) (safeCurrent.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) else 0f
        val buffFrac = if (safeDuration > 0L) (safeBuffered.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) else 0f

        return BufferDiagnostic(
            currentPositionMs = safeCurrent,
            bufferedPositionMs = safeBuffered,
            durationMs = safeDuration,
            bufferedAheadMs = aheadMs,
            playbackFraction = playFrac,
            bufferedFraction = buffFrac,
            isLoading = isLoading,
            isLive = isLive
        )
    }
}
