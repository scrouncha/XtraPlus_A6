package com.github.andreyasadchy.xtra.ui.view

import android.content.Context
import android.util.AttributeSet
import android.widget.RelativeLayout

class ChatLayout : RelativeLayout {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

    var isPortrait = false
    /** Mobile fullscreen portrait mode: fraction of parent height occupied by the bottom chat overlay (0f = off). */
    var portraitOverlayFraction = 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (portraitOverlayFraction > 0f) {
            val density = resources.displayMetrics.density
            val totalHeight = computePortraitOverlayHeight(
                parentHeightPx = measuredHeight,
                bottomPaddingPx = paddingBottom,
                overlayFraction = portraitOverlayFraction,
                minContentHeightPx = (180f * density).toInt(),
                minVideoPeekPx = minOf((140f * density).toInt(), (measuredHeight * 0.24f).toInt()),
            )
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(totalHeight, MeasureSpec.EXACTLY)
            )
        } else if (isPortrait) {
            val playerHeight = (measuredWidth / (16f / 9f)).toInt()
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(measuredHeight - playerHeight, MeasureSpec.EXACTLY)
            )
        }
    }

    companion object {
        /**
         * Computes total height of the portrait fullscreen chat overlay so the chat messages and input bar
         * always sit cleanly ABOVE [bottomPaddingPx] (navigation bar or open soft keyboard) while leaving
         * at least [minVideoPeekPx] of video visible at the top when space permits.
         */
        fun computePortraitOverlayHeight(
            parentHeightPx: Int,
            bottomPaddingPx: Int,
            overlayFraction: Float,
            minContentHeightPx: Int,
            minVideoPeekPx: Int,
        ): Int {
            if (parentHeightPx <= 0) return 0
            val safeBottom = bottomPaddingPx.coerceIn(0, parentHeightPx)
            val availableAboveBottom = (parentHeightPx - safeBottom).coerceAtLeast(0)
            if (availableAboveBottom == 0) return parentHeightPx
            val desiredContent = kotlin.math.round(parentHeightPx * overlayFraction).toInt().coerceAtLeast(minContentHeightPx)
            val maxContentWithVideoPeek = (availableAboveBottom - minVideoPeekPx.coerceAtLeast(0))
                .coerceAtLeast(minContentHeightPx)
                .coerceAtMost(availableAboveBottom)
            val contentHeight = desiredContent.coerceAtMost(maxContentWithVideoPeek)
            return (contentHeight + safeBottom).coerceAtMost(parentHeightPx)
        }
    }
}