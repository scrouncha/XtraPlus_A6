package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.C as Media3C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicSwapAdDetectionTest {

    @Test
    fun isAdSegmentMetaDetectsStitchedUrlsAndDiverseAdBrands() {
        assertTrue(
            ExoPlayerService.isAdSegmentMeta(
                segmentTitle = "live",
                segmentUrl = "https://video-edge.example/stitched/ad_seg_001.ts",
                segmentStartTimeUs = 1_000_000L,
                adRanges = emptyList(),
            )
        )
        assertTrue(
            ExoPlayerService.isAdSegmentMeta(
                segmentTitle = "Amazon|12345",
                segmentUrl = "https://video-edge.example/seg_001.ts",
                segmentStartTimeUs = 1_000_000L,
                adRanges = emptyList(),
            )
        )
        assertTrue(
            ExoPlayerService.isAdSegmentMeta(
                segmentTitle = "DoubleClick|99887",
                segmentUrl = "https://video-edge.example/seg_002.ts",
                segmentStartTimeUs = 1_000_000L,
                adRanges = emptyList(),
            )
        )
        assertTrue(
            ExoPlayerService.isAdSegmentMeta(
                segmentTitle = "CustomAgency|ad_pod_3",
                segmentUrl = "https://video-edge.example/seg_003.ts",
                segmentStartTimeUs = 1_000_000L,
                adRanges = emptyList(),
            )
        )
    }

    @Test
    fun isAdSegmentMetaHandlesOpenAndBoundedDateRangesWithoutFalsePositivesOnLive() {
        val openRange = listOf(ExoPlayerService.Companion.AdDateRangeWindow(startUs = 10_000_000L, endUs = null))
        // Empty title inside open ad range -> treated as ad
        assertTrue(
            ExoPlayerService.isAdSegmentMeta(
                segmentTitle = "",
                segmentUrl = "https://video-edge.example/seg_010.ts",
                segmentStartTimeUs = 12_000_000L,
                adRanges = openRange,
            )
        )
        // Explicit "live" title once live resumes -> NOT falsely flagged by an open range
        assertFalse(
            ExoPlayerService.isAdSegmentMeta(
                segmentTitle = "live",
                segmentUrl = "https://video-edge.example/seg_012.ts",
                segmentStartTimeUs = 14_000_000L,
                adRanges = openRange,
            )
        )
        // Bounded ad range still catches segments strictly inside [start, end)
        val boundedRange = listOf(ExoPlayerService.Companion.AdDateRangeWindow(startUs = 10_000_000L, endUs = 20_000_000L))
        assertTrue(
            ExoPlayerService.isAdSegmentMeta(
                segmentTitle = "live",
                segmentUrl = "https://video-edge.example/seg_011.ts",
                segmentStartTimeUs = 15_000_000L,
                adRanges = boundedRange,
            )
        )
        assertFalse(
            ExoPlayerService.isAdSegmentMeta(
                segmentTitle = "live",
                segmentUrl = "https://video-edge.example/seg_020.ts",
                segmentStartTimeUs = 20_000_000L,
                adRanges = boundedRange,
            )
        )
    }

    @Test
    fun resolveCurrentSegmentIndexReturnsMinusOneWhenBufferedAdIsBehindPlaylistStart() {
        // Playlist currently spans epoch 100s..110s (6 segments of 2s each)
        val relStarts = listOf(0L, 2_000_000L, 4_000_000L, 6_000_000L, 8_000_000L, 10_000_000L)
        val playlistStartUs = 100_000_000L
        // Timeline window started at epoch 80s; player is at pos 13s (= epoch 93s, 7s BEFORE playlist start!)
        // Previously comparing posMs (13s) vs relStarts (0..10s) falsely returned index 5 (segments.lastIndex)!
        val idx = ExoPlayerService.resolveCurrentSegmentIndex(
            segmentRelativeStartUs = relStarts,
            playlistStartTimeUs = playlistStartUs,
            hasProgramDateTime = true,
            windowStartTimeMs = 80_000L,
            currentPositionMs = 13_000L,
        )
        assertEquals(-1, idx)

        // Once player drains past epoch 106s (windowStart 80s + pos 26.5s = 106.5s), it resolves segment index 3
        val liveIdx = ExoPlayerService.resolveCurrentSegmentIndex(
            segmentRelativeStartUs = relStarts,
            playlistStartTimeUs = playlistStartUs,
            hasProgramDateTime = true,
            windowStartTimeMs = 80_000L,
            currentPositionMs = 26_500L,
        )
        assertEquals(3, liveIdx)
    }

    @Test
    fun resolveCurrentSegmentIndexFallsBackToRelativeTimeWhenNoProgramDateTime() {
        val relStarts = listOf(0L, 2_000_000L, 4_000_000L, 6_000_000L)
        val idx = ExoPlayerService.resolveCurrentSegmentIndex(
            segmentRelativeStartUs = relStarts,
            playlistStartTimeUs = 0L,
            hasProgramDateTime = false,
            windowStartTimeMs = Media3C.TIME_UNSET,
            currentPositionMs = 4_500L,
        )
        assertEquals(2, idx)
    }
}
