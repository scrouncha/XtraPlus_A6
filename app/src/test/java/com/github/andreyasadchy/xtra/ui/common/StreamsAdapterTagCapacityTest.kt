package com.github.andreyasadchy.xtra.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamsAdapterTagCapacityTest {

    @Test
    fun tabletLandscape3ColumnsStillShowsTags() {
        // 10.1" 1920x1200 @ 240dpi -> 1280dp landscape / 3 cols = 426dp per card
        assertEquals(4, StreamsAdapter.maxMobileTagsForCardWidthDp(1280 / 3))
        // 10.1" 1920x1200 @ 240dpi -> 800dp portrait / 2 cols = 400dp per card
        assertEquals(4, StreamsAdapter.maxMobileTagsForCardWidthDp(800 / 2))
        // Compact 7" tablet 960dp landscape / 3 cols = 320dp per card
        assertEquals(4, StreamsAdapter.maxMobileTagsForCardWidthDp(960 / 3))
    }

    @Test
    fun phoneCardWidthsKeepCompactTagLimits() {
        // Phone portrait 360dp: 1 col -> 4 tags, 2 cols -> 2 tags, 3 cols -> 0 tags (too narrow)
        assertEquals(4, StreamsAdapter.maxMobileTagsForCardWidthDp(360))
        assertEquals(2, StreamsAdapter.maxMobileTagsForCardWidthDp(180))
        assertEquals(0, StreamsAdapter.maxMobileTagsForCardWidthDp(120))
    }
}
