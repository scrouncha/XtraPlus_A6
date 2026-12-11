package com.github.andreyasadchy.xtra.ui.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPreviewSourceTest {

    @Test
    fun detectsAdTagsInMediaPlaylist() {
        assertTrue(
            TvPreviewSource.mediaPlaylistHasAds(
                tags = listOf("#EXT-X-DATERANGE:ID=\"stitched-ad-123\""),
                segmentUrls = listOf("https://video-edge.example/seg1.ts"),
            )
        )
        assertTrue(
            TvPreviewSource.mediaPlaylistHasAds(
                tags = listOf("#EXT-X-TWITCH-COMMERCIAL-BREAK:DURATION=30"),
                segmentUrls = emptyList(),
            )
        )
    }

    @Test
    fun detectsStitchedAdSegmentsEvenWithoutExplicitAdTag() {
        assertTrue(
            TvPreviewSource.mediaPlaylistHasAds(
                tags = listOf("#EXT-X-TARGETDURATION:2"),
                segmentUrls = listOf(
                    "https://video-edge.example/normal.ts",
                    "https://d2e2de1etea730.cloudfront.net/v1/segment/stitched/ad1.ts",
                ),
            )
        )
    }

    @Test
    fun allowsCleanLiveMediaPlaylist() {
        assertFalse(
            TvPreviewSource.mediaPlaylistHasAds(
                tags = listOf("#EXT-X-TARGETDURATION:2", "#EXT-X-MEDIA-SEQUENCE:42"),
                segmentUrls = listOf(
                    "https://video-edge.example/seg42.ts",
                    "https://video-edge.example/seg43.ts",
                ),
            )
        )
    }
}
