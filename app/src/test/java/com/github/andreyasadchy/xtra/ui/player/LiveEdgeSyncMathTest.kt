package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveEdgeSyncMathTest {

    @Test
    fun normalLiveHlsJumpsStrictlyForwardWhenBehind() {
        // 20s window, 4s Twitch prefetch -> published tip at 16s, buffered up to 16.5s
        // Standard HLS keeps 1.5s buffered / 2.5s playlist safety margin -> target 15.0s
        val target = ExoPlayerService.computeForwardLiveHlsTargetMs(
            currentPosMs = 6_000L,
            bufferedPosMs = 16_500L,
            windowDurationMs = 20_000L,
            prefetchMs = 4_000L,
        )
        assertEquals(15_000L, target)
        assertTrue(target!! > 6_000L)
    }

    @Test
    fun normalLiveHlsNeverJumpsBackwardWhenAlreadyNearEdge() {
        // Already at 14.0s while tightest safe target is 15.0s (< 1.5s gain -> no seek)
        val target = ExoPlayerService.computeForwardLiveHlsTargetMs(
            currentPosMs = 14_000L,
            bufferedPosMs = 16_500L,
            windowDurationMs = 20_000L,
            prefetchMs = 4_000L,
        )
        assertNull(target)
    }

    @Test
    fun normalLiveHlsWithoutPrefetchUsesPublishedTailMargin() {
        val target = ExoPlayerService.computeForwardLiveHlsTargetMs(
            currentPosMs = 10_000L,
            bufferedPosMs = 14_000L,
            windowDurationMs = 24_000L,
            prefetchMs = 0L,
        )
        assertEquals(21_500L, target)
    }

    @Test
    fun swapPlusKeepsFourSecondHeadroomWhenCatchingUp() {
        // 20s window, 4s prefetch -> published tip at 16s, buffered up to 16.5s
        // Swap+ preserves 4s of playable buffer headroom -> target 12.5s
        val target = ExoPlayerService.computeForwardLiveHlsTargetMs(
            currentPosMs = 4_000L,
            bufferedPosMs = 16_500L,
            windowDurationMs = 20_000L,
            prefetchMs = 4_000L,
            swapPlusActive = true,
        )
        assertEquals(12_500L, target)
        assertTrue(target!! > 4_000L)
    }

    @Test
    fun swapPlusNeverJumpsBackwardWhenAlreadyWithinFourSecondMargin() {
        // Already at 11.5s while Swap+ safe target is 12.5s (< 1.5s gain -> no seek)
        val target = ExoPlayerService.computeForwardLiveHlsTargetMs(
            currentPosMs = 11_500L,
            bufferedPosMs = 16_500L,
            windowDurationMs = 20_000L,
            prefetchMs = 4_000L,
            swapPlusActive = true,
        )
        assertNull(target)
    }

    @Test
    fun vodAdblockJumpsForwardToEighteenSecondMargin() {
        // 5-minute ongoing VOD, currently 35s behind -> jumps forward to 18s behind (+17s gained)
        val target = ExoPlayerService.computeForwardVodAdblockTargetMs(
            currentPosMs = 265_000L,
            vodDurationMs = 300_000L,
        )
        assertEquals(282_000L, target)
    }

    @Test
    fun vodAdblockNeverJumpsBackwardWhenAlreadyAheadOfMargin() {
        // Already only 15s behind end of VOD -> must NOT jump backward to -18s
        val target = ExoPlayerService.computeForwardVodAdblockTargetMs(
            currentPosMs = 285_000L,
            vodDurationMs = 300_000L,
        )
        assertNull(target)
    }
}
