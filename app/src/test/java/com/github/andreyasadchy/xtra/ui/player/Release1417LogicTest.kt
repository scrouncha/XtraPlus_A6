package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.ui.tv.TvMultiStreamQuality
import com.github.andreyasadchy.xtra.util.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Release1417LogicTest {

    @Test
    fun `vod quality defaults to live setting when set to same`() {
        val resolution = BasePlaybackService.resolveDefaultQualitySetting(
            playbackType = BasePlaybackService.VIDEO,
            cellular = false,
            liveDefault = "Source",
            cellularDefault = "720",
            vodDefault = "same",
        )
        assertEquals("Source", resolution.effectiveSetting)
        assertFalse(resolution.useSeparateVodStorage)
        assertEquals(
            C.PLAYER_QUALITY,
            BasePlaybackService.resolveQualitySaveKey(
                playbackType = BasePlaybackService.VIDEO,
                cellular = false,
                liveDefault = "saved",
                cellularDefault = "saved",
                vodDefault = "same",
            ),
        )
    }

    @Test
    fun `vod explicit quality never overwrites live saved quality`() {
        val resolution = BasePlaybackService.resolveDefaultQualitySetting(
            playbackType = BasePlaybackService.VIDEO,
            cellular = false,
            liveDefault = "saved",
            cellularDefault = "saved",
            vodDefault = "720",
        )
        assertEquals("720", resolution.effectiveSetting)
        assertTrue(resolution.useSeparateVodStorage)
        assertNull(
            BasePlaybackService.resolveQualitySaveKey(
                playbackType = BasePlaybackService.VIDEO,
                cellular = false,
                liveDefault = "saved",
                cellularDefault = "saved",
                vodDefault = "720",
            ),
        )
    }

    @Test
    fun `vod saved quality persists to separate PLAYER_VOD_QUALITY key`() {
        assertEquals(
            C.PLAYER_VOD_QUALITY,
            BasePlaybackService.resolveQualitySaveKey(
                playbackType = BasePlaybackService.VIDEO,
                cellular = false,
                liveDefault = "saved",
                cellularDefault = "saved",
                vodDefault = "saved",
            ),
        )
        assertEquals(
            C.PLAYER_QUALITY,
            BasePlaybackService.resolveQualitySaveKey(
                playbackType = BasePlaybackService.STREAM,
                cellular = false,
                liveDefault = "saved",
                cellularDefault = "saved",
                vodDefault = "saved",
            ),
        )
    }

    @Test
    fun `multistream compat secondary cap steps down at four or more streams`() {
        assertEquals(TvMultiStreamQuality.CapSpec(480, 32), TvMultiStreamQuality.compatSecondaryCap(2))
        assertEquals(TvMultiStreamQuality.CapSpec(480, 32), TvMultiStreamQuality.compatSecondaryCap(3))
        assertEquals(TvMultiStreamQuality.CapSpec(360, 32), TvMultiStreamQuality.compatSecondaryCap(4))
        assertEquals(TvMultiStreamQuality.CapSpec(360, 32), TvMultiStreamQuality.compatSecondaryCap(6))
    }

    @Test
    fun `portrait fullscreen auto detection only triggers on mobile vertical streams`() {
        // Mobile vertical 9:16 stream in portrait -> auto ON
        assertTrue(
            PlayerFragment.shouldAutoEnablePortraitFullscreen(
                isTv = false,
                isPortrait = true,
                isMaximized = true,
                isCastActive = false,
                autoSettingEnabled = true,
                userOverride = null,
                videoWidth = 1080,
                videoHeight = 1920,
            ),
        )
        // Mobile standard 16:9 stream -> OFF unless manually toggled
        assertFalse(
            PlayerFragment.shouldAutoEnablePortraitFullscreen(
                isTv = false,
                isPortrait = true,
                isMaximized = true,
                isCastActive = false,
                autoSettingEnabled = true,
                userOverride = null,
                videoWidth = 1920,
                videoHeight = 1080,
            ),
        )
        // Manual override ON works even on 16:9 mobile stream
        assertTrue(
            PlayerFragment.shouldAutoEnablePortraitFullscreen(
                isTv = false,
                isPortrait = true,
                isMaximized = true,
                isCastActive = false,
                autoSettingEnabled = false,
                userOverride = true,
                videoWidth = 1920,
                videoHeight = 1080,
            ),
        )
        // Android TV always OFF
        assertFalse(
            PlayerFragment.shouldAutoEnablePortraitFullscreen(
                isTv = true,
                isPortrait = true,
                isMaximized = true,
                isCastActive = false,
                autoSettingEnabled = true,
                userOverride = true,
                videoWidth = 1080,
                videoHeight = 1920,
            ),
        )
        // Auto setting disabled -> OFF when no override
        assertFalse(
            PlayerFragment.shouldAutoEnablePortraitFullscreen(
                isTv = false,
                isPortrait = true,
                isMaximized = true,
                isCastActive = false,
                autoSettingEnabled = false,
                userOverride = null,
                videoWidth = 1080,
                videoHeight = 1920,
            ),
        )
    }

    @Test
    fun `portrait fullscreen controls sit above visible chat or system nav bar`() {
        // Chat visible (900px tall) -> controls pushed above chat
        assertEquals(
            900,
            PlayerFragment.computePortraitFullscreenControlsBottomPadding(
                isPortraitFullscreen = true,
                chatVisible = true,
                chatHeightPx = 900,
                fallbackOverlayHeightPx = 800,
                systemBottomInsetPx = 120,
            ),
        )
        // Chat hidden -> controls sit cleanly above Android nav bar inset
        assertEquals(
            120,
            PlayerFragment.computePortraitFullscreenControlsBottomPadding(
                isPortraitFullscreen = true,
                chatVisible = false,
                chatHeightPx = 900,
                fallbackOverlayHeightPx = 800,
                systemBottomInsetPx = 120,
            ),
        )
        // Standard portrait / landscape / TV -> zero extra padding
        assertEquals(
            0,
            PlayerFragment.computePortraitFullscreenControlsBottomPadding(
                isPortraitFullscreen = false,
                chatVisible = true,
                chatHeightPx = 900,
                fallbackOverlayHeightPx = 800,
                systemBottomInsetPx = 120,
            ),
        )
    }

    @Test
    fun `portrait overlay chat rises above soft keyboard while preserving video peek`() {
        // 2400px phone, keyboard open (950px) -> content stays visible above keyboard AND top video stays visible
        val totalWithKeyboard = com.github.andreyasadchy.xtra.ui.view.ChatLayout.computePortraitOverlayHeight(
            parentHeightPx = 2400,
            bottomPaddingPx = 950,
            overlayFraction = 0.42f,
            minContentHeightPx = 540,
            minVideoPeekPx = 420,
        )
        val visibleChatContent = totalWithKeyboard - 950
        assertTrue("Expected >= 540px chat content above keyboard, got $visibleChatContent", visibleChatContent >= 540)
        assertTrue("Expected top video peek >= 420px, got ${2400 - totalWithKeyboard}", 2400 - totalWithKeyboard >= 420)

        // Keyboard closed (100px nav bar) -> ~42% content + 100px nav bar
        val totalWithoutKeyboard = com.github.andreyasadchy.xtra.ui.view.ChatLayout.computePortraitOverlayHeight(
            parentHeightPx = 2400,
            bottomPaddingPx = 100,
            overlayFraction = 0.42f,
            minContentHeightPx = 540,
            minVideoPeekPx = 420,
        )
        assertEquals(1108, totalWithoutKeyboard)
    }
}
