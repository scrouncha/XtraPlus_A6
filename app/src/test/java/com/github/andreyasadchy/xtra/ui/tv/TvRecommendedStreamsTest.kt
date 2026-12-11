package com.github.andreyasadchy.xtra.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class TvRecommendedStreamsTest {

    @Test
    fun selectNextSeedsSkipsUsedDuplicatesAndBlockedThenFallsBack() {
        val next = TvRecommendedStreams.selectNextSeeds(
            primaryCandidates = listOf("Alpha", "beta", "GAMMA", "delta", "blocked_chan"),
            fallbackCandidates = listOf("gamma", "echo", "foxtrot"),
            usedSeeds = setOf("alpha", "beta"),
            maxSeeds = 4,
            isBlocked = { it == "blocked_chan" },
        )

        assertEquals(listOf("gamma", "delta", "echo", "foxtrot"), next)
    }

    @Test
    fun selectNextSeedsStopsCleanlyWhenExhausted() {
        val next = TvRecommendedStreams.selectNextSeeds(
            primaryCandidates = listOf("alpha", "beta"),
            fallbackCandidates = listOf("alpha"),
            usedSeeds = setOf("alpha", "beta"),
            maxSeeds = 6,
            isBlocked = { false },
        )

        assertEquals(emptyList<String>(), next)
    }
}
