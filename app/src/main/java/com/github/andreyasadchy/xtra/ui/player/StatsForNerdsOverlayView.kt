package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.github.andreyasadchy.xtra.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Compact, native-view Stats for Nerds overlay with structured metrics, HW/SW decoder badge,
 * real live catch-up speed (`1.03x` / `0.97x`), rebuffer counter, and a lightweight 30-second
 * Canvas sparkline for Buffer vs Latency (with dashed playback-buffer reference line).
 */
class StatsForNerdsOverlayView(context: Context) : LinearLayout(context) {

    data class Snapshot(
        val width: Int = 0,
        val height: Int = 0,
        val frameRate: Float = 0f,
        val videoCodec: String? = null,
        val videoMimeType: String? = null,
        val decoderName: String? = null,
        val bitrateBps: Long = 0L,
        val audioCodec: String? = null,
        val audioMimeType: String? = null,
        val audioSampleRateHz: Int = 0,
        val volumePercent: Int = 100,
        val isLive: Boolean = false,
        val bufferMs: Long = 0L,
        val latencyMs: Long? = null,
        val playbackFloorMs: Long = 2000L,
        val swapPlusFloorBoosted: Boolean = false,
        val userSpeed: Float = 1f,
        val liveAdjustedSpeed: Float = 1f,
        val liveSpeedClamped: Boolean = false,
        val droppedFrames: Int = 0,
        val renderedFrames: Int = 0,
        val rebufferCount: Int = 0,
        val playerSource: String? = null,
        val networkLibrary: String? = null,
        val activeProxy: String? = null,
    )

    private val density = resources.displayMetrics.density
    private val isTv = resources.getBoolean(R.bool.isTv)
    private val bgDrawable = GradientDrawable().apply {
        setColor(0xD412121A.toInt())
        cornerRadius = 10f * density
        setStroke((1f * density).roundToInt().coerceAtLeast(1), 0x33FFFFFF)
    }

    private val textView = TextView(context).apply {
        typeface = Typeface.MONOSPACE
        setTextColor(COLOR_VALUE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 11f else 10.5f)
        setLineSpacing(0f, 1.12f)
        includeFontPadding = false
    }

    private val sparklineView = BufferLatencySparklineView(context)
    private var prevRenderedFrames = -1
    private var prevSampleElapsedMs = 0L
    private var lastMeasuredFps: Float? = null

    init {
        orientation = VERTICAL
        background = bgDrawable
        val padH = (9f * density).roundToInt()
        val padV = (7f * density).roundToInt()
        setPadding(padH, padV, padH, padV)
        elevation = 20f * density
        isFocusable = false

        addView(
            textView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
        addView(
            sparklineView,
            LayoutParams(LayoutParams.MATCH_PARENT, (30f * density).roundToInt()).apply {
                topMargin = (5f * density).roundToInt()
            }
        )
        minimumWidth = (if (isTv) 232f else 212f).let { (it * density).roundToInt() }
    }

    fun setFreeMoveHighlighted(highlighted: Boolean, accentColor: Int) {
        val strokePx = ((if (highlighted) 2.5f else 1f) * density).roundToInt().coerceAtLeast(1)
        val strokeColor = if (highlighted) accentColor else 0x33FFFFFF
        bgDrawable.setStroke(strokePx, strokeColor)
        invalidate()
    }

    fun resetHistory() {
        prevRenderedFrames = -1
        prevSampleElapsedMs = 0L
        lastMeasuredFps = null
        sparklineView.reset()
    }

    fun update(snapshot: Snapshot) {
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val computedFps = computeMeasuredFps(
            prevRendered = prevRenderedFrames,
            currentRendered = snapshot.renderedFrames,
            prevElapsedMs = prevSampleElapsedMs,
            currentElapsedMs = nowMs,
        )
        if (computedFps != null) {
            lastMeasuredFps = computedFps
        } else if (snapshot.renderedFrames < prevRenderedFrames) {
            lastMeasuredFps = null
        }
        prevRenderedFrames = snapshot.renderedFrames
        prevSampleElapsedMs = nowMs

        val ssb = SpannableStringBuilder()

        fun appendLabel(label: String) {
            val start = ssb.length
            ssb.append(label.padEnd(7, ' '))
            ssb.setSpan(ForegroundColorSpan(COLOR_LABEL), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        fun appendColored(text: String, color: Int, bold: Boolean = false) {
            val start = ssb.length
            ssb.append(text)
            ssb.setSpan(ForegroundColorSpan(color), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) {
                ssb.setSpan(StyleSpan(Typeface.BOLD), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        // Line 1: Video resolution + codec + HW/SW + bitrate
        if (snapshot.width > 0 && snapshot.height > 0) {
            appendLabel("Video")
            appendColored(formatResolutionCompact(snapshot.width, snapshot.height, snapshot.frameRate), COLOR_VALUE, bold = true)
            val codec = formatCodecShort(snapshot.videoCodec, snapshot.videoMimeType)
            if (codec != "-") {
                appendColored(" · $codec", COLOR_VALUE)
            }
            if (!snapshot.decoderName.isNullOrBlank()) {
                val isSw = isSoftwareDecoderName(snapshot.decoderName)
                appendColored(" · ", COLOR_MUTED)
                appendColored(if (isSw) "SW" else "HW", if (isSw) COLOR_WARN else COLOR_OK, bold = true)
            }
            formatBitrateMbps(snapshot.bitrateBps)?.let { mbps ->
                appendColored(" · $mbps", COLOR_MUTED)
            }
            ssb.append('\n')
        }

        // Line 2: Audio + volume
        if (!snapshot.audioCodec.isNullOrBlank() || !snapshot.audioMimeType.isNullOrBlank()) {
            appendLabel("Audio")
            val audioCodec = formatCodecShort(snapshot.audioCodec, snapshot.audioMimeType)
            val khz = snapshot.audioSampleRateHz.takeIf { it > 0 }?.let { " ${it / 1000}kHz" } ?: ""
            appendColored("$audioCodec$khz", COLOR_VALUE)
            appendColored(" · ${snapshot.volumePercent}%", COLOR_MUTED)
            ssb.append('\n')
        }

        // Line 3: Live latency + Buffer health (or Buffer-only for VOD/Clip)
        val bufSec = snapshot.bufferMs.coerceAtLeast(0L) / 1000f
        val bufColor = when {
            snapshot.bufferMs < 1000L -> COLOR_ERR
            snapshot.bufferMs < snapshot.playbackFloorMs -> COLOR_WARN
            else -> COLOR_OK
        }
        if (snapshot.isLive) {
            appendLabel("Live")
            val latMs = snapshot.latencyMs
            if (latMs != null) {
                val latSec = latMs.coerceAtLeast(0L) / 1000f
                val latColor = when {
                    latMs <= 3500L -> COLOR_OK
                    latMs <= 6500L -> COLOR_WARN
                    else -> COLOR_ERR
                }
                appendColored("Lat ", COLOR_MUTED)
                appendColored(String.format(Locale.US, "%.1fs", latSec), latColor, bold = true)
                appendColored(" · ", COLOR_MUTED)
            }
            appendColored("Buf ", COLOR_MUTED)
            appendColored(String.format(Locale.US, "%.1fs", bufSec), bufColor, bold = true)
            ssb.append('\n')
        } else {
            appendLabel("Buffer")
            appendColored(String.format(Locale.US, "%.1fs", bufSec), bufColor, bold = true)
            ssb.append('\n')
        }

        // Line 4: Real playback speed + rebuffer count
        appendLabel("Speed")
        val effectiveSpeed = if (snapshot.isLive && abs(snapshot.userSpeed - 1f) < 0.005f) {
            snapshot.liveAdjustedSpeed
        } else {
            snapshot.userSpeed
        }
        val isAutoAdjusted = snapshot.isLive && abs(snapshot.userSpeed - 1f) < 0.005f && abs(snapshot.liveAdjustedSpeed - 1f) >= 0.005f
        val speedText = if (isAutoAdjusted) {
            String.format(Locale.US, "%.2fx auto", effectiveSpeed)
        } else {
            String.format(Locale.US, "%.2fx", effectiveSpeed).replace(".00x", ".0x")
        }
        val speedColor = when {
            isAutoAdjusted && effectiveSpeed > 1f -> COLOR_ACCENT_SPEED
            isAutoAdjusted && effectiveSpeed < 1f -> COLOR_WARN
            abs(effectiveSpeed - 1f) >= 0.005f -> COLOR_ACCENT_SPEED
            else -> COLOR_VALUE
        }
        appendColored(speedText, speedColor, bold = isAutoAdjusted || snapshot.liveSpeedClamped)
        if (snapshot.liveSpeedClamped) {
            val guardTag = if (snapshot.swapPlusFloorBoosted) " [guard Swap+]" else " [guard]"
            appendColored(guardTag, COLOR_OK, bold = true)
        }
        appendColored(" · ", COLOR_MUTED)
        val rebufColor = if (snapshot.rebufferCount > 0) COLOR_ERR else COLOR_MUTED
        appendColored("${snapshot.rebufferCount} rebuf", rebufColor, bold = snapshot.rebufferCount > 0)
        ssb.append('\n')

        // Line 5: Real measured FPS + dropped / rendered frames
        appendLabel("Frames")
        val fps = lastMeasuredFps
        if (fps != null) {
            val targetFps = snapshot.frameRate.takeIf { it >= 10f } ?: 30f
            val fpsColor = when {
                fps >= targetFps * 0.92f -> COLOR_OK
                fps >= targetFps * 0.75f -> COLOR_WARN
                else -> COLOR_ERR
            }
            appendColored(String.format(Locale.US, "%.1f fps", fps), fpsColor, bold = true)
            appendColored(" · ", COLOR_MUTED)
        }
        val dropColor = if (snapshot.droppedFrames > 0) COLOR_ERR else COLOR_VALUE
        appendColored("${snapshot.droppedFrames}", dropColor, bold = snapshot.droppedFrames > 0)
        appendColored(" / ${snapshot.renderedFrames} drop", COLOR_MUTED)

        // Line 6: Source + Network library (+ Proxy only when actually active)
        val sourceParts = buildList {
            snapshot.playerSource?.takeIf { it.isNotBlank() }?.let { add(it) }
            snapshot.networkLibrary?.takeIf { it.isNotBlank() }?.let { add(it) }
            snapshot.activeProxy?.takeIf { it.isNotBlank() && !it.startsWith("None", ignoreCase = true) }?.let { add(it) }
        }
        if (sourceParts.isNotEmpty()) {
            ssb.append('\n')
            appendLabel("Source")
            appendColored(sourceParts.joinToString(" · "), COLOR_VALUE)
        }

        textView.text = ssb

        // Update 30s sparkline
        sparklineView.visibility = VISIBLE
        sparklineView.pushSample(
            bufferSec = bufSec,
            latencySec = if (snapshot.isLive) snapshot.latencyMs?.coerceAtLeast(0L)?.div(1000f) else null,
            floorSec = if (snapshot.isLive) snapshot.playbackFloorMs / 1000f else null,
            swapPlusFloorBoosted = snapshot.isLive && snapshot.swapPlusFloorBoosted,
        )
    }

    /** Ultra-lightweight native Canvas sparkline updated once per second (zero allocations during onDraw). */
    private class BufferLatencySparklineView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val maxSamples = 30
        private val bufferSamples = FloatArray(maxSamples)
        private val latencySamples = FloatArray(maxSamples) { -1f }
        private var sampleCount = 0
        private var writeIndex = 0
        private var floorSec: Float? = null
        private var swapPlusFloorBoosted = false

        private val bgRect = RectF()
        private val bufPath = Path()
        private val bufFillPath = Path()
        private val latPath = Path()

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x40000000
            style = Paint.Style.FILL
        }
        private val floorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            pathEffect = DashPathEffect(floatArrayOf(3f * density, 3f * density), 0f)
        }
        private val bufStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SPARK_BUF
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val bufFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x2634D399
            style = Paint.Style.FILL
        }
        private val latStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SPARK_LAT
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val legendBufPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SPARK_BUF
            textSize = 8f * density
            typeface = Typeface.MONOSPACE
        }
        private val legendLatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SPARK_LAT
            textSize = 8f * density
            typeface = Typeface.MONOSPACE
        }
        private val legendSwapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB394A3B8.toInt()
            textSize = 7.5f * density
            typeface = Typeface.MONOSPACE
        }
        private val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99E2E8F0.toInt()
            textSize = 8f * density
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.RIGHT
        }

        fun reset() {
            sampleCount = 0
            writeIndex = 0
            floorSec = null
            swapPlusFloorBoosted = false
            for (i in 0 until maxSamples) {
                bufferSamples[i] = 0f
                latencySamples[i] = -1f
            }
            invalidate()
        }

        fun pushSample(
            bufferSec: Float,
            latencySec: Float?,
            floorSec: Float?,
            swapPlusFloorBoosted: Boolean = false,
        ) {
            bufferSamples[writeIndex] = bufferSec.coerceAtLeast(0f)
            latencySamples[writeIndex] = latencySec?.coerceAtLeast(0f) ?: -1f
            writeIndex = (writeIndex + 1) % maxSamples
            if (sampleCount < maxSamples) sampleCount++
            this.floorSec = floorSec
            this.swapPlusFloorBoosted = swapPlusFloorBoosted
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return

            bgRect.set(0f, 0f, w, h)
            canvas.drawRoundRect(bgRect, 5f * density, 5f * density, bgPaint)

            val padH = 4f * density
            val padTop = 9f * density
            val padBottom = 3f * density
            val plotW = (w - padH * 2f).coerceAtLeast(1f)
            val plotH = (h - padTop - padBottom).coerceAtLeast(1f)
            val bottomY = h - padBottom

            var peak = max(4f, (floorSec ?: 0f) * 1.4f)
            var hasLatency = false
            for (i in 0 until sampleCount) {
                val idx = (writeIndex - sampleCount + i + maxSamples) % maxSamples
                if (bufferSamples[idx] > peak) peak = bufferSamples[idx]
                val lat = latencySamples[idx]
                if (lat >= 0f) {
                    hasLatency = true
                    if (lat > peak) peak = lat
                }
            }
            val yMax = (peak * 1.15f).coerceAtLeast(4f)

            // Dashed reference floor line (Buffer for playback)
            floorSec?.takeIf { it > 0f && it <= yMax }?.let { fl ->
                val y = bottomY - (fl / yMax) * plotH
                canvas.drawLine(padH, y, w - padH, y, floorPaint)
            }

            if (sampleCount >= 2) {
                bufPath.reset()
                bufFillPath.reset()
                latPath.reset()
                var latStarted = false
                val stepX = plotW / (maxSamples - 1).toFloat()
                val startOffset = maxSamples - sampleCount

                for (i in 0 until sampleCount) {
                    val idx = (writeIndex - sampleCount + i + maxSamples) % maxSamples
                    val x = padH + (startOffset + i) * stepX
                    val yBuf = bottomY - (bufferSamples[idx] / yMax).coerceIn(0f, 1f) * plotH
                    if (i == 0) {
                        bufPath.moveTo(x, yBuf)
                        bufFillPath.moveTo(x, bottomY)
                        bufFillPath.lineTo(x, yBuf)
                    } else {
                        bufPath.lineTo(x, yBuf)
                        bufFillPath.lineTo(x, yBuf)
                    }
                    if (i == sampleCount - 1) {
                        bufFillPath.lineTo(x, bottomY)
                        bufFillPath.close()
                    }
                    val lat = latencySamples[idx]
                    if (lat >= 0f) {
                        val yLat = bottomY - (lat / yMax).coerceIn(0f, 1f) * plotH
                        if (!latStarted) {
                            latPath.moveTo(x, yLat)
                            latStarted = true
                        } else {
                            latPath.lineTo(x, yLat)
                        }
                    }
                }
                canvas.drawPath(bufFillPath, bufFillPaint)
                canvas.drawPath(bufPath, bufStrokePaint)
                if (latStarted) {
                    canvas.drawPath(latPath, latStrokePaint)
                }
            }

            val textY = 8f * density
            canvas.drawText("Buf", padH, textY, legendBufPaint)
            if (hasLatency) {
                canvas.drawText("Lat", padH + 22f * density, textY, legendLatPaint)
                val fl = floorSec
                if (swapPlusFloorBoosted && fl != null && fl > 0f) {
                    canvas.drawText("Swap+ ≥${fl.roundToInt()}s", padH + 44f * density, textY, legendSwapPaint)
                }
            }
            canvas.drawText("${yMax.roundToInt()}s", w - padH, textY, scalePaint)
        }
    }

    companion object {
        private val COLOR_LABEL = Color.parseColor("#94A3B8")
        private val COLOR_VALUE = Color.parseColor("#F8FAFC")
        private val COLOR_MUTED = Color.parseColor("#CBD5E1")
        private val COLOR_OK = Color.parseColor("#4ADE80")
        private val COLOR_WARN = Color.parseColor("#FBBF24")
        private val COLOR_ERR = Color.parseColor("#F87171")
        private val COLOR_ACCENT_SPEED = Color.parseColor("#38BDF8")
        private val COLOR_SPARK_BUF = Color.parseColor("#34D399")
        private val COLOR_SPARK_LAT = Color.parseColor("#C084FC")

        /** Returns true if a MediaCodec video decoder name is a software decoder (e.g. `c2.android.*`, `OMX.google.*`). */
        fun isSoftwareDecoderName(decoderName: String?): Boolean {
            val n = decoderName?.trim()?.lowercase(Locale.US) ?: return false
            if (n.isEmpty()) return false
            return n.startsWith("c2.android.") ||
                n.startsWith("omx.google.") ||
                n.contains(".sw.") ||
                n.contains("ffmpeg") ||
                n.contains("dav1d") ||
                n.contains("libvpx") ||
                n.contains("gav1") ||
                n.contains("software")
        }

        /** Shortens verbose RFC codec strings (`avc1.64002A` -> `avc1`, `hvc1.1.6...` -> `hevc`, `mp4a.40.2` -> `mp4a`). */
        fun formatCodecShort(codecs: String?, mimeType: String?): String {
            val raw = codecs?.trim()?.takeIf { it.isNotEmpty() }
            if (raw != null) {
                val base = raw.substringBefore('.').lowercase(Locale.US)
                return when {
                    base.startsWith("hvc") || base.startsWith("hev") -> "hevc"
                    base.startsWith("av01") -> "av1"
                    else -> base
                }
            }
            val mime = mimeType?.trim()?.lowercase(Locale.US) ?: return "-"
            return when {
                mime.contains("hevc") -> "hevc"
                mime.contains("av01") -> "av1"
                mime.contains("avc") -> "avc1"
                mime.contains("mp4a") -> "mp4a"
                mime.contains("opus") -> "opus"
                else -> mime.substringAfter('/')
            }
        }

        /** Formats video dimensions compactly (`1920x1080 @ 60` -> `1080p60`, `1080x1920 @ 60` -> `1080x1920@60`). */
        fun formatResolutionCompact(width: Int, height: Int, frameRate: Float): String {
            if (width <= 0 || height <= 0) return "-"
            val fps = frameRate.takeIf { it >= 1f }?.roundToInt()
            val landscape16x9 = width > height && height in listOf(160, 360, 480, 720, 900, 936, 1080, 1440, 2160)
            return if (landscape16x9) {
                if (fps != null) "${height}p$fps" else "${height}p"
            } else {
                if (fps != null) "${width}x${height}@$fps" else "${width}x${height}"
            }
        }

        /** Formats bitrate in bits/second as compact Mbps (`6420000` -> `6.4M`). */
        fun formatBitrateMbps(bps: Long): String? {
            if (bps <= 0L) return null
            val mbps = bps / 1_000_000f
            return if (mbps >= 10f) {
                String.format(Locale.US, "%.0fM", mbps)
            } else {
                String.format(Locale.US, "%.1fM", mbps)
            }
        }

        /** Normalizes decimal number input (trimming whitespace and converting French comma `,` to `.`). */
        fun normalizeDecimalInput(raw: String): String {
            return raw.trim().replace(',', '.')
        }

        /** Clamps normalized overlay free-move fractions within `[0f, 1f]`. */
        fun clampFreePosition(xFrac: Float, yFrac: Float): Pair<Float, Float> {
            return xFrac.coerceIn(0f, 1f) to yFrac.coerceIn(0f, 1f)
        }

        /** Steps normalized overlay free-move fractions cleanly within `[0f, 1f]`. */
        fun stepFreePosition(xFrac: Float, yFrac: Float, dx: Float, dy: Float): Pair<Float, Float> {
            return clampFreePosition(xFrac + dx, yFrac + dy)
        }

        /**
         * Computes real measured rendered FPS from two consecutive decoder counter samples.
         * Returns null on first sample, counter resets, or invalid elapsed intervals (< 250ms).
         */
        fun computeMeasuredFps(
            prevRendered: Int,
            currentRendered: Int,
            prevElapsedMs: Long,
            currentElapsedMs: Long,
        ): Float? {
            if (prevRendered < 0 || currentRendered < prevRendered) return null
            val dtMs = currentElapsedMs - prevElapsedMs
            if (dtMs < 250L) return null
            val deltaFrames = currentRendered - prevRendered
            return ((deltaFrames.toFloat() * 1000f) / dtMs.toFloat()).coerceIn(0f, 240f)
        }
    }
}
