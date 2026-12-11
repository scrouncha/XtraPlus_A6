package com.github.andreyasadchy.xtra.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvThumbnailsTest {

    @Test
    fun extractsLoginFromLivePreviewUrlsOnly() {
        assertEquals(
            "etoiles",
            TvThumbnails.loginOf("https://static-cdn.jtvnw.net/previews-ttv/live_user_Etoiles-1280x720.jpg?t=123")
        )
        assertNull(TvThumbnails.loginOf("https://static-cdn.jtvnw.net/jtv_user_pictures/avatar.png"))
    }

    @Test
    fun detects404PreviewRedirectRegardlessOfUptime() {
        val req = "https://static-cdn.jtvnw.net/previews-ttv/live_user_etoiles-1280x720.jpg?t=99"
        val greyCamera = "https://static-cdn.jtvnw.net/ttv-static/404_preview-1280x720.jpg"
        assertTrue(TvThumbnails.isPlaceholderRedirectUrl(req, greyCamera))
        assertFalse(TvThumbnails.isPlaceholderRedirectUrl(req, req))
        assertFalse(TvThumbnails.isPlaceholderRedirectUrl("https://static-cdn.jtvnw.net/jtv_user_pictures/a.png", greyCamera))
    }

    @Test
    fun marksPlaceholderAndExpiresAfterTtl() {
        val url = "https://static-cdn.jtvnw.net/previews-ttv/live_user_test_placeholder_ttl-1280x720.jpg?t=1"
        val t0 = 1_000_000L
        assertFalse(TvThumbnails.isKnownPlaceholder(url, t0))

        TvThumbnails.markPlaceholder(url, t0)
        assertTrue(TvThumbnails.isKnownPlaceholder(url, t0 + 30_000L))
        assertTrue(TvThumbnails.isKnownPlaceholder(url.replace("?t=1", "?t=2"), t0 + 60_000L))
        assertFalse(TvThumbnails.isKnownPlaceholder(url, t0 + 125_000L))
    }
}
