package com.github.andreyasadchy.xtra.ui.player

/**
 * Pure zoom & pan transform math for the mobile player's free pinch-to-zoom gesture.
 * Zooms smoothly around the two-finger pinch focal point and clamps panning so zoomed video
 * edges never pull away from the viewport bounds.
 */
object VideoZoomMath {

    const val MIN_SCALE = 1.0f
    const val MAX_SCALE = 4.0f
    const val SNAP_RESET_THRESHOLD = 1.03f

    data class Transform(
        val scale: Float = MIN_SCALE,
        val panX: Float = 0f,
        val panY: Float = 0f,
    ) {
        val isZoomed: Boolean get() = scale > 1.01f
    }

    fun clamp(
        scale: Float,
        panX: Float,
        panY: Float,
        containerWidth: Float,
        containerHeight: Float,
        contentWidth: Float = containerWidth,
        contentHeight: Float = containerHeight,
    ): Transform {
        val safeScale = scale.coerceIn(MIN_SCALE, MAX_SCALE)
        if (safeScale <= 1.001f || containerWidth <= 0f || containerHeight <= 0f) {
            return Transform(MIN_SCALE, 0f, 0f)
        }
        val effectiveW = if (contentWidth > 0f) contentWidth else containerWidth
        val effectiveH = if (contentHeight > 0f) contentHeight else containerHeight
        val maxPanX = ((effectiveW * safeScale - containerWidth) / 2f).coerceAtLeast(0f)
        val maxPanY = ((effectiveH * safeScale - containerHeight) / 2f).coerceAtLeast(0f)
        return Transform(
            scale = safeScale,
            panX = panX.coerceIn(-maxPanX, maxPanX),
            panY = panY.coerceIn(-maxPanY, maxPanY),
        )
    }

    fun zoomAt(
        current: Transform,
        scaleFactor: Float,
        focusX: Float,
        focusY: Float,
        containerWidth: Float,
        containerHeight: Float,
        contentWidth: Float = containerWidth,
        contentHeight: Float = containerHeight,
    ): Transform {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return current
        val nextScale = (current.scale * scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
        val ratio = nextScale / current.scale.coerceAtLeast(MIN_SCALE)
        val fx = focusX - containerWidth / 2f
        val fy = focusY - containerHeight / 2f
        val nextPanX = fx - (fx - current.panX) * ratio
        val nextPanY = fy - (fy - current.panY) * ratio
        return clamp(nextScale, nextPanX, nextPanY, containerWidth, containerHeight, contentWidth, contentHeight)
    }

    fun panBy(
        current: Transform,
        dx: Float,
        dy: Float,
        containerWidth: Float,
        containerHeight: Float,
        contentWidth: Float = containerWidth,
        contentHeight: Float = containerHeight,
    ): Transform {
        if (!current.isZoomed) return Transform()
        return clamp(current.scale, current.panX + dx, current.panY + dy, containerWidth, containerHeight, contentWidth, contentHeight)
    }
}
