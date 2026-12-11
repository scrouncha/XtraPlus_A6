package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoZoomMathTest {

    @Test
    fun `default transform is not zoomed`() {
        val t = VideoZoomMath.Transform()
        assertEquals(1.0f, t.scale, 1e-4f)
        assertEquals(0f, t.panX, 1e-4f)
        assertEquals(0f, t.panY, 1e-4f)
        assertFalse(t.isZoomed)
    }

    @Test
    fun `clamp enforces min and max scale bounds and resets pan at 1x`() {
        val belowMin = VideoZoomMath.clamp(0.5f, 120f, -80f, 1080f, 608f)
        assertEquals(VideoZoomMath.MIN_SCALE, belowMin.scale, 1e-4f)
        assertEquals(0f, belowMin.panX, 1e-4f)
        assertEquals(0f, belowMin.panY, 1e-4f)
        assertFalse(belowMin.isZoomed)

        val aboveMax = VideoZoomMath.clamp(9.0f, 0f, 0f, 1080f, 608f)
        assertEquals(VideoZoomMath.MAX_SCALE, aboveMax.scale, 1e-4f)
        assertTrue(aboveMax.isZoomed)
    }

    @Test
    fun `zoomAt center keeps pan at zero`() {
        val zoomed = VideoZoomMath.zoomAt(
            current = VideoZoomMath.Transform(),
            scaleFactor = 2.0f,
            focusX = 540f,
            focusY = 304f,
            containerWidth = 1080f,
            containerHeight = 608f,
        )
        assertEquals(2.0f, zoomed.scale, 1e-4f)
        assertEquals(0f, zoomed.panX, 1e-4f)
        assertEquals(0f, zoomed.panY, 1e-4f)
        assertTrue(zoomed.isZoomed)
    }

    @Test
    fun `zoomAt corner pans toward focal point and stays within bounds`() {
        val zoomed = VideoZoomMath.zoomAt(
            current = VideoZoomMath.Transform(),
            scaleFactor = 2.0f,
            focusX = 1080f,
            focusY = 608f,
            containerWidth = 1080f,
            containerHeight = 608f,
        )
        assertEquals(2.0f, zoomed.scale, 1e-4f)
        // Focusing bottom-right shifts content left/up (negative pan), clamped to -maxPan
        assertEquals(-540f, zoomed.panX, 1e-3f)
        assertEquals(-304f, zoomed.panY, 1e-3f)
    }

    @Test
    fun `panBy clamps to zoomed video edges and ignores unzoomed video`() {
        val unzoomed = VideoZoomMath.panBy(VideoZoomMath.Transform(), 100f, 100f, 1080f, 608f)
        assertEquals(0f, unzoomed.panX, 1e-4f)
        assertEquals(0f, unzoomed.panY, 1e-4f)

        val zoomed = VideoZoomMath.Transform(scale = 2.0f, panX = 0f, panY = 0f)
        val pannedTooFar = VideoZoomMath.panBy(zoomed, 9999f, -9999f, 1080f, 608f)
        assertEquals(540f, pannedTooFar.panX, 1e-3f)
        assertEquals(-304f, pannedTooFar.panY, 1e-3f)
    }

    @Test
    fun `panBy respects letterboxed content dimensions smaller than container`() {
        // 16:9 content (960x540) inside a wider 1200x540 container at 1.5x:
        // scaled content width = 1440 -> maxPanX = (1440 - 1200) / 2 = 120
        // scaled content height = 810 -> maxPanY = (810 - 540) / 2 = 135
        val zoomed = VideoZoomMath.Transform(scale = 1.5f, panX = 0f, panY = 0f)
        val panned = VideoZoomMath.panBy(
            current = zoomed,
            dx = 500f,
            dy = -500f,
            containerWidth = 1200f,
            containerHeight = 540f,
            contentWidth = 960f,
            contentHeight = 540f,
        )
        assertEquals(120f, panned.panX, 1e-3f)
        assertEquals(-135f, panned.panY, 1e-3f)
    }

    @Test
    fun `zoomAt ignores invalid scale factors`() {
        val start = VideoZoomMath.Transform(scale = 2.0f, panX = 40f, panY = -20f)
        assertEquals(start, VideoZoomMath.zoomAt(start, Float.NaN, 500f, 300f, 1080f, 608f))
        assertEquals(start, VideoZoomMath.zoomAt(start, 0f, 500f, 300f, 1080f, 608f))
        assertEquals(start, VideoZoomMath.zoomAt(start, -1f, 500f, 300f, 1080f, 608f))
    }
}
