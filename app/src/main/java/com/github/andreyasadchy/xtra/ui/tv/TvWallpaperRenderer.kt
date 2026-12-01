package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * TV Home & screens wallpaper engine + visual gallery side panel:
 * - 6 ACES-tonemapped Studio & OLED procedural shaders (Velvet Drape, Dichroic Glass, Glass Rings,
 *   Starry Night OLED, Twilight Dunes with 4x sub-pixel RGSS, Northern Lights) + 4 geometric vector styles,
 *   all dynamically adopting the active ambient color (including Dynamic ambiance crossfades).
 * - Unlimited custom images stored in `filesDir/tv_wallpapers/`, uploaded in batches or sequentially via a
 *   persistent local Wi-Fi QR phone portal (gallery multi-select + image URLs).
 * - Automatic wallpaper rotation / playlist mode (Every launch, 5 min, 10 min, 30 min, 1 h, 3 h + Shuffle)
 *   across any checked combination of built-in styles and custom photos.
 * - Live-adjustable Visibility (10..100%) and Blur (0..100%).
 */

// Procedural studio shaders & vector wallpaper renderers (split from TvWallpaper.kt)

private val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
private val shaderPool = Executors.newFixedThreadPool(workerCount) { r ->
    Thread(r, "TvWallpaperShader").apply {
        isDaemon = true
        priority = Thread.NORM_PRIORITY
    }
}

private const val EXP_LUT_SIZE = 4096
private const val EXP_LUT_MAX = 16f
private const val EXP_LUT_SCALE = (EXP_LUT_SIZE - 1) / EXP_LUT_MAX
private val EXP_NEG_LUT = FloatArray(EXP_LUT_SIZE) { i ->
    exp(-(i.toFloat() / EXP_LUT_SCALE).toDouble()).toFloat()
}

private const val ACES_LUT_SIZE = 4096
private const val ACES_LUT_MAX = 3.5f
private const val ACES_LUT_SCALE = (ACES_LUT_SIZE - 1) / ACES_LUT_MAX
private val ACES_SRGB_LUT = FloatArray(ACES_LUT_SIZE) { i ->
    val x = i.toFloat() / ACES_LUT_SCALE
    val num = x * (2.51f * x + 0.03f)
    val den = x * (2.43f * x + 0.59f) + 0.14f
    val mapped = (num / den).coerceIn(0f, 1f)
    mapped.toDouble().pow(1.0 / 2.2).toFloat()
}


private fun fastExpNeg(x: Float): Float {
    if (x <= 0f) return 1f
    if (x >= EXP_LUT_MAX) return 0f
    return EXP_NEG_LUT[(x * EXP_LUT_SCALE).toInt()]
}

private fun acesGamma(x: Float): Float {
    if (x <= 0f) return 0f
    if (x >= ACES_LUT_MAX) return ACES_SRGB_LUT[ACES_LUT_SIZE - 1]
    return ACES_SRGB_LUT[(x * ACES_LUT_SCALE).toInt()]
}


// =========================================================================
// STUDIO & OLED PROCEDURAL SHADERS (Multi-threaded ACES filmic HDR engine)
// =========================================================================

internal fun TvWallpaper.buildStudioShaderBitmap(
    styleKey: String,
    w: Int,
    h: Int,
    accentColor: Int,
    visibilityPct: Int,
    blurPct: Int,
): Bitmap {
    val acc = floatArrayOf(
        Color.red(accentColor) / 255f,
        Color.green(accentColor) / 255f,
        Color.blue(accentColor) / 255f,
    )
    val light = Color.luminance(accentColor) > 0.52f
    val visNorm = (visibilityPct / 100f).coerceIn(0.10f, 1f)
    val inten = (0.24f + 0.96f * visNorm) * (if (light) 0.80f else 1.0f)

    val pixels = IntArray(w * h)
    when (styleKey) {
        STYLE_VELVET_DRAPE -> renderVelvetDrape(pixels, w, h, acc, inten)
        STYLE_DICHROIC_GLASS -> renderDichroicGlass(pixels, w, h, acc, inten)
        STYLE_GLASS_RINGS -> renderGlassRings(pixels, w, h, acc, inten)
        STYLE_STARRY_OLED -> renderStarryOled(pixels, w, h, acc, inten)
        STYLE_TWILIGHT_DUNES -> renderTwilightDunes(pixels, w, h, acc, inten)
        STYLE_ARCTIC_AURORA -> renderArcticAurora(pixels, w, h, acc, inten)
    }

    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(pixels, 0, w, 0, 0, w, h)
    if (blurPct > 0) {
        val radius = ((blurPct / 100f) * 30f).roundToInt().coerceIn(1, 32)
        stackBlurInPlace(out, radius)
    }
    drawReadabilityScrims(Canvas(out), w, h, visibilityPct, includeLeft = true)
    return out
}

private fun runParallelRows(h: Int, block: (yStart: Int, yEnd: Int) -> Unit) {
    if (h < 220 || workerCount <= 1) {
        block(0, h)
        return
    }
    val tasks = ArrayList<Callable<Unit>>(workerCount)
    val chunk = (h + workerCount - 1) / workerCount
    var start = 0
    while (start < h) {
        val s = start
        val e = min(h, start + chunk)
        tasks.add(Callable { block(s, e) })
        start = e
    }
    shaderPool.invokeAll(tasks)
}

private fun shaderSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun shaderShiftHue(col: FloatArray, deg: Float, satMul: Float, valMul: Float): FloatArray {
    val r = col[0]
    val g = col[1]
    val b = col[2]
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val d = maxC - minC
    val sat = if (maxC > 1e-6f) d / maxC else 0f
    if (sat < 0.12f) {
        return floatArrayOf(
            (r * valMul).coerceIn(0f, 1.3f),
            (g * valMul).coerceIn(0f, 1.3f),
            (b * valMul).coerceIn(0f, 1.3f),
        )
    }
    var hue = when (maxC) {
        r -> ((g - b) / d) % 6f
        g -> ((b - r) / d) + 2f
        else -> ((r - g) / d) + 4f
    } / 6f
    if (hue < 0f) hue += 1f
    hue = (hue + deg / 360f) % 1f
    if (hue < 0f) hue += 1f

    val newS = (sat * satMul).coerceIn(0f, 1f)
    val newV = (maxC * valMul).coerceIn(0f, 1.3f)

    val h6 = hue * 6f
    val sector = floor(h6).toInt()
    val f = h6 - sector
    val p = newV * (1f - newS)
    val q = newV * (1f - newS * f)
    val t = newV * (1f - newS * (1f - f))
    return when (sector % 6) {
        0 -> floatArrayOf(newV, t, p)
        1 -> floatArrayOf(q, newV, p)
        2 -> floatArrayOf(p, newV, t)
        3 -> floatArrayOf(p, q, newV)
        4 -> floatArrayOf(t, p, newV)
        else -> floatArrayOf(newV, p, q)
    }
}

private fun packHdrPixel(hr: Float, hg: Float, hb: Float, x: Int, y: Int): Int {
    var h = (x * 374761393) xor (y * 668265263)
    h = (h xor (h ushr 13)) * 1274126177
    val grain = (((h ushr 16) and 0xFF) / 255f - 0.5f) * 0.011f
    val r = ((acesGamma(hr) + grain).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    val g = ((acesGamma(hg) + grain).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    val b = ((acesGamma(hb) + grain).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

private fun fract(v: Float): Float = v - floor(v)

private fun hash12(px: Float, py: Float): Float {
    var p3x = fract(px * 0.1031f)
    var p3y = fract(py * 0.1031f)
    var p3z = p3x
    val dot = p3x * (p3y + 33.33f) + p3y * (p3z + 33.33f) + p3z * (p3x + 33.33f)
    p3x += dot
    p3y += dot
    p3z += dot
    return fract((p3x + p3y) * p3z)
}

private fun hash22x(px: Float, py: Float): Float {
    var p3x = fract(px * 0.1031f)
    var p3y = fract(py * 0.1030f)
    var p3z = fract(px * 0.0973f)
    val dot = p3x * (p3y + 33.33f) + p3y * (p3z + 33.33f) + p3z * (p3x + 33.33f)
    p3x += dot
    p3y += dot
    p3z += dot
    return fract((p3x + p3y) * p3z)
}

private fun hash22y(px: Float, py: Float): Float {
    var p3x = fract(px * 0.1031f)
    var p3y = fract(py * 0.1030f)
    var p3z = fract(px * 0.0973f)
    val dot = p3x * (p3y + 33.33f) + p3y * (p3z + 33.33f) + p3z * (p3x + 33.33f)
    p3x += dot
    p3y += dot
    p3z += dot
    return fract((p3x + p3z) * p3y)
}

private fun vnoise(px: Float, py: Float): Float {
    val ix = floor(px)
    val iy = floor(py)
    val fx = px - ix
    val fy = py - iy
    val ux = fx * fx * fx * (fx * (fx * 6f - 15f) + 10f)
    val uy = fy * fy * fy * (fy * (fy * 6f - 15f) + 10f)
    val a = hash12(ix, iy)
    val b = hash12(ix + 1f, iy)
    val c = hash12(ix, iy + 1f)
    val d = hash12(ix + 1f, iy + 1f)
    val ab = a + (b - a) * ux
    val cd = c + (d - c) * ux
    return ab + (cd - ab) * uy
}

private fun smoothFbm(startX: Float, startY: Float): Float {
    var px = startX
    var py = startY
    var v = 0f
    var amp = 0.55f
    repeat(4) {
        v += amp * vnoise(px, py)
        val nx = (0.80f * px - 0.60f * py) * 1.95f + 13.7f
        val ny = (0.60f * px + 0.80f * py) * 1.95f + 27.3f
        px = nx
        py = ny
        amp *= 0.48f
    }
    return v
}

/**
 * Splat-based exact equivalent of GLSL `starLayer`: iterates only over existing stars (`h >= density`)
 * and accumulates sub-pixel Gaussian core + halo into the linear HDR RGB buffer.
 */
private fun splatStarLayer(
    hdrR: FloatArray,
    hdrG: FloatArray,
    hdrB: FloatArray,
    w: Int,
    h: Int,
    uvOffsetX: Float,
    uvOffsetY: Float,
    scale: Float,
    density: Float,
    brightness: Float,
    tintA: FloatArray,
    tintB: FloatArray,
    minUvY: Float = 0f,
    fadeUvY0: Float = 0f,
    fadeUvY1: Float = 0f,
) {
    val cellsX = 16f * scale
    val cellsY = 9f * scale
    val minIdX = floor(uvOffsetX * cellsX).toInt() - 1
    val maxIdX = floor((1f + uvOffsetX) * cellsX).toInt() + 1
    val minIdY = floor((minUvY + uvOffsetY) * cellsY).toInt() - 1
    val maxIdY = floor((1f + uvOffsetY) * cellsY).toInt() + 1

    val pxPerCellX = w.toFloat() / cellsX
    val pxPerCellY = h.toFloat() / cellsY
    val radiusCells = 0.72f

    for (idy in minIdY..maxIdY) {
        val fIdy = idy.toFloat()
        for (idx in minIdX..maxIdX) {
            val fIdx = idx.toFloat()
            val hv = hash12(fIdx, fIdy)
            if (hv < density) continue

            val jx = (hash22x(fIdx + 17.3f, fIdy + 17.3f) - 0.5f) * 0.66f
            val jy = (hash22y(fIdx + 17.3f, fIdy + 17.3f) - 0.5f) * 0.66f
            val starCellX = fIdx + 0.5f + jx
            val starCellY = fIdy + 0.5f + jy

            val starUvX = starCellX / cellsX - uvOffsetX
            val starUvY = starCellY / cellsY - uvOffsetY
            if (starUvX < -0.02f || starUvX > 1.02f || starUvY < minUvY - 0.02f || starUvY > 1.02f) continue

            val yFade = if (fadeUvY1 > fadeUvY0) shaderSmoothstep(fadeUvY0, fadeUvY1, starUvY) else 1f
            if (yFade <= 0.001f) continue

            val strength = (hv - density) / (1f - density)
            val coreSharpness = 95f + (42f - 95f) * strength
            val haloFactor = 0.22f * strength * strength
            val amp = (0.28f + 0.72f * strength * strength) * brightness * yFade

            val mixAB = hash12(fIdx + 91.1f, fIdy + 91.1f)
            val tintMix = 0.45f * hash12(fIdx + 43.7f, fIdy + 43.7f)
            val tr = tintA[0] + (tintB[0] - tintA[0]) * mixAB
            val tg = tintA[1] + (tintB[1] - tintA[1]) * mixAB
            val tb = tintA[2] + (tintB[2] - tintA[2]) * mixAB
            val sr = (0.92f + (tr - 0.92f) * tintMix) * amp
            val sg = (0.95f + (tg - 0.95f) * tintMix) * amp
            val sb = (1.00f + (tb - 1.00f) * tintMix) * amp

            val centerPxX = starUvX * w
            val centerPxY = (1f - starUvY) * h
            val rx = max(2, (radiusCells * pxPerCellX + 1f).toInt())
            val ry = max(2, (radiusCells * pxPerCellY + 1f).toInt())
            val x0 = (centerPxX.toInt() - rx).coerceAtLeast(0)
            val x1 = (centerPxX.toInt() + rx).coerceAtMost(w - 1)
            val y0 = (centerPxY.toInt() - ry).coerceAtLeast(0)
            val y1 = (centerPxY.toInt() + ry).coerceAtMost(h - 1)

            for (py in y0..y1) {
                val uvY = 1f - (py + 0.5f) / h.toFloat()
                if (uvY < minUvY) continue
                val dyCell = (uvY + uvOffsetY) * cellsY - starCellY
                val rowOff = py * w
                for (px in x0..x1) {
                    val uvX = (px + 0.5f) / w.toFloat()
                    val dxCell = (uvX + uvOffsetX) * cellsX - starCellX
                    val d2 = dxCell * dxCell + dyCell * dyCell
                    if (d2 > 0.55f) continue
                    val d = sqrt(d2)
                    val intensity = fastExpNeg(d2 * coreSharpness) + fastExpNeg(d * 9.5f) * haloFactor
                    if (intensity > 1e-4f) {
                        val idxPx = rowOff + px
                        hdrR[idxPx] += sr * intensity
                        hdrG[idxPx] += sg * intensity
                        hdrB[idxPx] += sb * intensity
                    }
                }
            }
        }
    }
}

/** 1. Drapé de Velours — sweeping bicolored matte-velvet folds over deep OLED black. */
private fun renderVelvetDrape(pixels: IntArray, w: Int, h: Int, acc: FloatArray, inten: Float) {
    val cWarm = shaderShiftHue(acc, 32f, 0.95f, 1.08f)
    val cCool = shaderShiftHue(acc, -34f, 1.0f, 0.98f)

    val pxArr = FloatArray(w) { x -> ((x + 0.5f) / w.toFloat() - 0.5f) * 2.6f }
    // Precompute per-fold X terms
    val foldBaseX = Array(5) { fi ->
        val f = fi.toFloat()
        val phase = f * 0.78f - 1.1f
        FloatArray(w) { x ->
            val px = pxArr[x]
            px * 0.68f + 0.18f * cos(px * 2.9f + f * 1.1f) - phase * 0.42f
        }
    }
    val foldSinArgX = Array(5) { fi ->
        val f = fi.toFloat()
        FloatArray(w) { x -> pxArr[x] * 1.65f - f * 0.55f }
    }
    val foldBodyScaleR = Array(5) { FloatArray(w) }
    val foldBodyScaleG = Array(5) { FloatArray(w) }
    val foldBodyScaleB = Array(5) { FloatArray(w) }
    val foldCrestScaleR = Array(5) { FloatArray(w) }
    val foldCrestScaleG = Array(5) { FloatArray(w) }
    val foldCrestScaleB = Array(5) { FloatArray(w) }

    for (fi in 0 until 5) {
        val f = fi.toFloat()
        val midR = acc[0] + (cWarm[0] - acc[0]) * (f / 4f)
        val midG = acc[1] + (cWarm[1] - acc[1]) * (f / 4f)
        val midB = acc[2] + (cWarm[2] - acc[2]) * (f / 4f)
        val bodyFactor = (0.28f + 0.16f * (1f - f / 4f)) * inten
        val crestFactor = (0.26f - f * 0.032f) * inten
        for (x in 0 until w) {
            val px = pxArr[x]
            val tMix = shaderSmoothstep(-1.2f, 1.2f, px)
            val tr = cCool[0] + (midR - cCool[0]) * tMix
            val tg = cCool[1] + (midG - cCool[1]) * tMix
            val tb = cCool[2] + (midB - cCool[2]) * tMix
            val xMask = shaderSmoothstep(-1.45f, -0.1f, px + f * 0.12f) *
                shaderSmoothstep(1.55f, 0.15f, px - f * 0.08f)
            val bm = bodyFactor * (0.35f + 0.65f * xMask)
            val cm = crestFactor * (0.30f + 0.70f * xMask)
            foldBodyScaleR[fi][x] = tr * bm
            foldBodyScaleG[fi][x] = tg * bm
            foldBodyScaleB[fi][x] = tb * bm
            foldCrestScaleR[fi][x] = (tr + (1f - tr) * 0.42f) * cm
            foldCrestScaleG[fi][x] = (tg + (1f - tg) * 0.42f) * cm
            foldCrestScaleB[fi][x] = (tb + (1f - tb) * 0.42f) * cm
        }
    }

    runParallelRows(h) { yStart, yEnd ->
        for (y in yStart until yEnd) {
            val uvY = 1f - (y + 0.5f) / h.toFloat()
            val py = (uvY - 0.5f) * 1.55f
            val pyLinear = py * 1.35f
            val cosPy = 0.5f * cos(py * 1.8f)
            val rowOff = y * w
            for (x in 0 until w) {
                var cr = 0.0004f
                var cg = 0.0004f
                var cb = 0.0010f
                for (fi in 0 until 5) {
                    val wave = pyLinear + foldBaseX[fi][x] + 0.36f * sin(foldSinArgX[fi][x] + cosPy)
                    if (wave > -0.38f) {
                        val fb = shaderSmoothstep(-0.38f, 0f, wave) * fastExpNeg(max(0f, wave) * 5.6f)
                        val fbPow = fb * sqrt(fb) // ~pow(fb, 1.35..1.5)
                        cr += foldBodyScaleR[fi][x] * fbPow
                        cg += foldBodyScaleG[fi][x] * fbPow
                        cb += foldBodyScaleB[fi][x] * fbPow
                    }
                    val absW = abs(wave)
                    if (absW < 0.55f) {
                        val crest = fastExpNeg(absW * 26f)
                        cr += foldCrestScaleR[fi][x] * crest
                        cg += foldCrestScaleG[fi][x] * crest
                        cb += foldCrestScaleB[fi][x] * crest
                    }
                }
                pixels[rowOff + x] = packHdrPixel(cr, cg, cb, x, y)
            }
        }
    }
}

/** 2. Verre Dichroïque — refractive curved glass sheets with RGB chromatic rim dispersion. */
private fun renderDichroicGlass(pixels: IntArray, w: Int, h: Int, acc: FloatArray, inten: Float) {
    val cWarm = shaderShiftHue(acc, 38f, 0.95f, 1.1f)
    val cCool = shaderShiftHue(acc, -38f, 1.0f, 1.0f)

    val c1Arr = FloatArray(w)
    val c2Arr = FloatArray(w)
    val c3Arr = FloatArray(w)
    val t1R = FloatArray(w); val t1G = FloatArray(w); val t1B = FloatArray(w)
    val t2R = FloatArray(w); val t2G = FloatArray(w); val t2B = FloatArray(w)
    val t3R = FloatArray(w); val t3G = FloatArray(w); val t3B = FloatArray(w)
    val uxSqArr = FloatArray(w)

    for (x in 0 until w) {
        val ux = (x + 0.5f) / w.toFloat()
        c1Arr[x] = 0.14f + 0.58f * shaderSmoothstep(-0.08f, 1.08f, ux) + 0.13f * sin(ux * 3.5f + 0.4f)
        c2Arr[x] = 0.84f - 0.50f * ux + 0.15f * sin(ux * 3.9f + 2.1f)
        c3Arr[x] = 0.34f + 0.22f * sin(ux * 3.0f - 0.7f) + 0.18f * ux
        val m = shaderSmoothstep(0.08f, 0.92f, ux)
        t1R[x] = acc[0] + (cWarm[0] - acc[0]) * m
        t1G[x] = acc[1] + (cWarm[1] - acc[1]) * m
        t1B[x] = acc[2] + (cWarm[2] - acc[2]) * m
        t2R[x] = cCool[0] + (acc[0] - cCool[0]) * m
        t2G[x] = cCool[1] + (acc[1] - cCool[1]) * m
        t2B[x] = cCool[2] + (acc[2] - cCool[2]) * m
        t3R[x] = cWarm[0] + (cCool[0] - cWarm[0]) * m
        t3G[x] = cWarm[1] + (cCool[1] - cWarm[1]) * m
        t3B[x] = cWarm[2] + (cCool[2] - cWarm[2]) * m
        val dx = (ux - 0.5f) * 1.12f
        uxSqArr[x] = dx * dx
    }

    runParallelRows(h) { yStart, yEnd ->
        for (y in yStart until yEnd) {
            val uvY = 1f - (y + 0.5f) / h.toFloat()
            val dyVig = (uvY - 0.5f) * 1.22f
            val dySq = dyVig * dyVig
            val rowOff = y * w

            for (x in 0 until w) {
                var cr = 0.0005f
                var cg = 0.0005f
                var cb = 0.0012f

                // Sheet 1
                run {
                    val d = uvY - c1Arr[x]
                    if (d > -0.04f) {
                        val body = shaderSmoothstep(-0.003f, 0.005f, d) * fastExpNeg(max(0f, d) * 7.5f)
                        val bPow = body * sqrt(body) * 0.52f * inten
                        cr += t1R[x] * bPow
                        cg += t1G[x] * bPow
                        cb += t1B[x] * bPow
                    }
                    val rr = 0.0024f / (abs(d - 0.0018f) + 0.0032f)
                    val rg = 0.0024f / (abs(d) + 0.0032f)
                    val rb = 0.0024f / (abs(d + 0.0020f) + 0.0032f)
                    val s = 0.46f * inten
                    cr += (t1R[x] * 0.45f + 0.55f) * (rr * sqrt(rr)) * s
                    cg += (t1G[x] * 0.45f + 0.55f) * (rg * sqrt(rg)) * s
                    cb += (t1B[x] * 0.45f + 0.55f) * (rb * sqrt(rb)) * s
                }
                // Sheet 2
                run {
                    val d = c2Arr[x] - uvY
                    if (d > -0.04f) {
                        val body = shaderSmoothstep(-0.003f, 0.005f, d) * fastExpNeg(max(0f, d) * 6.8f)
                        val bPow = body * sqrt(body) * 0.52f * inten
                        cr += t2R[x] * bPow
                        cg += t2G[x] * bPow
                        cb += t2B[x] * bPow
                    }
                    val rr = 0.0024f / (abs(d - 0.0018f) + 0.0032f)
                    val rg = 0.0024f / (abs(d) + 0.0032f)
                    val rb = 0.0024f / (abs(d + 0.0020f) + 0.0032f)
                    val s = 0.46f * inten
                    cr += (t2R[x] * 0.45f + 0.55f) * (rr * sqrt(rr)) * s
                    cg += (t2G[x] * 0.45f + 0.55f) * (rg * sqrt(rg)) * s
                    cb += (t2B[x] * 0.45f + 0.55f) * (rb * sqrt(rb)) * s
                }
                // Sheet 3
                run {
                    val d = c3Arr[x] - uvY
                    val inten3 = inten * 0.82f
                    if (d > -0.04f) {
                        val body = shaderSmoothstep(-0.003f, 0.005f, d) * fastExpNeg(max(0f, d) * 8.8f)
                        val bPow = body * sqrt(body) * 0.52f * inten3
                        cr += t3R[x] * bPow
                        cg += t3G[x] * bPow
                        cb += t3B[x] * bPow
                    }
                    val rr = 0.0024f / (abs(d - 0.0018f) + 0.0032f)
                    val rg = 0.0024f / (abs(d) + 0.0032f)
                    val rb = 0.0024f / (abs(d + 0.0020f) + 0.0032f)
                    val s = 0.46f * inten3
                    cr += (t3R[x] * 0.45f + 0.55f) * (rr * sqrt(rr)) * s
                    cg += (t3G[x] * 0.45f + 0.55f) * (rg * sqrt(rg)) * s
                    cb += (t3B[x] * 0.45f + 0.55f) * (rb * sqrt(rb)) * s
                }

                val vig = 0.28f + 0.72f * shaderSmoothstep(1.38f, 0.32f, sqrt(uxSqArr[x] + dySq))
                pixels[rowOff + x] = packHdrPixel(cr * vig, cg * vig, cb * vig, x, y)
            }
        }
    }
}

/** 3. Ondes de Verre — off-center frosted glass concentric ripples lit from upper-left. */
private fun renderGlassRings(pixels: IntArray, w: Int, h: Int, acc: FloatArray, inten: Float) {
    val cSec = shaderShiftHue(acc, -36f, 1.0f, 1.0f)
    val cWarm = shaderShiftHue(acc, 32f, 0.92f, 1.1f)
    val aspect = w.toFloat() / h.toFloat()

    val cosRef = cos(2.55f)
    val sinRef = sin(2.55f)
    val cosFi = FloatArray(6) { cos(it.toFloat()) }
    val sinFi = FloatArray(6) { sin(it.toFloat()) }
    val ringR = FloatArray(6)
    val ringG = FloatArray(6)
    val ringB = FloatArray(6)
    val rimColR = FloatArray(6)
    val rimColG = FloatArray(6)
    val rimColB = FloatArray(6)
    for (i in 0 until 6) {
        val t = i / 5f
        val mr = cSec[0] + (cWarm[0] - cSec[0]) * t
        val mg = cSec[1] + (cWarm[1] - cSec[1]) * t
        val mb = cSec[2] + (cWarm[2] - cSec[2]) * t
        val rr = acc[0] + (mr - acc[0]) * 0.55f
        val rg = acc[1] + (mg - acc[1]) * 0.55f
        val rb = acc[2] + (mb - acc[2]) * 0.55f
        ringR[i] = rr; ringG[i] = rg; ringB[i] = rb
        rimColR[i] = rr + (1f - rr) * 0.52f
        rimColG[i] = rg + (1f - rg) * 0.52f
        rimColB[i] = rb + (1f - rb) * 0.52f
    }

    val dxArr = FloatArray(w) { x -> ((x + 0.5f) / w.toFloat() - 0.76f) * aspect }

    runParallelRows(h) { yStart, yEnd ->
        for (y in yStart until yEnd) {
            val uvY = 1f - (y + 0.5f) / h.toFloat()
            val dy = uvY - 0.26f
            val dySq = dy * dy
            val rowOff = y * w

            for (x in 0 until w) {
                val dx = dxArr[x]
                val rSq = dx * dx + dySq
                val r = sqrt(rSq).coerceAtLeast(1e-5f)
                val invR = 1f / r
                val cosDiff = (dx * cosRef + dy * sinRef) * invR
                val baseArc = (0.5f + 0.5f * cosDiff).coerceIn(0f, 1f)
                val lightArc = baseArc * sqrt(baseArc) // ~pow(baseArc, 1.5..1.6)

                // Exact double-angle identities: sin(2*ang) = 2*dx*dy/r^2, cos(2*ang) = (dx^2 - dy^2)/r^2
                val invRSq = invR * invR
                val sin2A = 2f * dx * dy * invRSq
                val cos2A = (dx * dx - dySq) * invRSq

                var cr = 0.0003f
                var cg = 0.0004f
                var cb = 0.0009f

                for (i in 0 until 6) {
                    val rad = 0.18f + i * 0.195f + 0.018f * (sin2A * cosFi[i] + cos2A * sinFi[i])
                    val dr = r - rad
                    val atten = (1f - i * 0.11f) * (0.22f + 0.78f * lightArc) * inten
                    val negDr = -dr
                    if (negDr > -0.01f) {
                        val body = shaderSmoothstep(-0.004f, 0.006f, negDr) * fastExpNeg(max(0f, negDr) * 14f)
                        val bTerm = (body * sqrt(sqrt(body))) * 0.44f * atten
                        cr += ringR[i] * bTerm
                        cg += ringG[i] * bTerm
                        cb += ringB[i] * bTerm
                    }
                    val rim = 0.0018f / (abs(dr) + 0.0028f)
                    val rTerm = (rim * sqrt(rim)) * 0.34f * atten
                    cr += rimColR[i] * rTerm
                    cg += rimColG[i] * rTerm
                    cb += rimColB[i] * rTerm
                }
                pixels[rowOff + x] = packHdrPixel(cr, cg, cb, x, y)
            }
        }
    }
}

/** 4. Nuit Étoilée OLED — pure `#000000` OLED starfield + understated diagonal Milky-Way veil (no black hole). */
private fun renderStarryOled(pixels: IntArray, w: Int, h: Int, acc: FloatArray, inten: Float) {
    val cSec = shaderShiftHue(acc, -36f, 1.0f, 1.0f)
    val cWarm = shaderShiftHue(acc, 28f, 0.85f, 1.1f)

    // Evaluate smooth low-frequency Milky-Way dust veil on a coarse 160x90 grid and bilinearly interpolate
    val gw = 160
    val gh = 90
    val gridR = FloatArray((gw + 1) * (gh + 1))
    val gridG = FloatArray((gw + 1) * (gh + 1))
    val gridB = FloatArray((gw + 1) * (gh + 1))

    for (gy in 0..gh) {
        val uvY = 1f - gy.toFloat() / gh.toFloat()
        val mwY = uvY - 0.52f
        for (gx in 0..gw) {
            val uvX = gx.toFloat() / gw.toFloat()
            val mwX = uvX - 0.54f
            val diag = mwX * 0.58f - mwY * 0.81f
            val along = mwX * 0.81f + mwY * 0.58f
            val band = fastExpNeg(diag * diag * 9.5f) * shaderSmoothstep(0.95f, 0f, abs(along))
            if (band > 0.001f) {
                val cloud = smoothFbm(uvX * 4.2f + 1.8f, uvY * 2.6f + 3.1f)
                val sCloud = shaderSmoothstep(0.28f, 0.88f, cloud)
                val nebula = band * (sCloud * sqrt(sCloud))
                val dustLane = smoothFbm(uvX * 6.5f + 5.2f, uvY * 3.8f + 1.4f)
                val dustAtten = 1f - 0.45f * band * shaderSmoothstep(0.52f, 0.82f, dustLane)
                val tMix = shaderSmoothstep(-0.4f, 0.4f, along)
                val scale = nebula * 0.16f * inten * dustAtten
                val gi = gy * (gw + 1) + gx
                gridR[gi] = (cSec[0] + (acc[0] - cSec[0]) * tMix) * scale
                gridG[gi] = (cSec[1] + (acc[1] - cSec[1]) * tMix) * scale
                gridB[gi] = (cSec[2] + (acc[2] - cSec[2]) * tMix) * scale
            }
        }
    }

    val hdrR = FloatArray(w * h)
    val hdrG = FloatArray(w * h)
    val hdrB = FloatArray(w * h)

    runParallelRows(h) { yStart, yEnd ->
        for (y in yStart until yEnd) {
            val fy = (y + 0.5f) / h.toFloat() * gh
            val iy = fy.toInt().coerceIn(0, gh - 1)
            val ty = fy - iy
            val r0 = iy * (gw + 1)
            val r1 = (iy + 1) * (gw + 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val fx = (x + 0.5f) / w.toFloat() * gw
                val ix = fx.toInt().coerceIn(0, gw - 1)
                val tx = fx - ix
                val w00 = (1f - tx) * (1f - ty)
                val w10 = tx * (1f - ty)
                val w01 = (1f - tx) * ty
                val w11 = tx * ty
                val p = rowOff + x
                hdrR[p] = gridR[r0 + ix] * w00 + gridR[r0 + ix + 1] * w10 + gridR[r1 + ix] * w01 + gridR[r1 + ix + 1] * w11
                hdrG[p] = gridG[r0 + ix] * w00 + gridG[r0 + ix + 1] * w10 + gridG[r1 + ix] * w01 + gridG[r1 + ix + 1] * w11
                hdrB[p] = gridB[r0 + ix] * w00 + gridB[r0 + ix + 1] * w10 + gridB[r1 + ix] * w01 + gridB[r1 + ix + 1] * w11
            }
        }
    }

    // 3 multi-scale crisp sub-pixel star layers
    splatStarLayer(
        hdrR, hdrG, hdrB, w, h, 0f, 0f, 13.5f, 0.90f, 0.55f * inten,
        floatArrayOf(acc[0] * 0.45f + 0.55f, acc[1] * 0.45f + 0.55f, acc[2] * 0.45f + 0.55f),
        floatArrayOf(cSec[0] * 0.40f + 0.60f, cSec[1] * 0.40f + 0.60f, cSec[2] * 0.40f + 0.60f),
    )
    splatStarLayer(
        hdrR, hdrG, hdrB, w, h, 0.37f, 0.19f, 7.5f, 0.945f, 1.05f * inten,
        floatArrayOf(acc[0] * 0.55f + 0.45f, acc[1] * 0.55f + 0.45f, acc[2] * 0.55f + 0.45f),
        floatArrayOf(cWarm[0] * 0.45f + 0.55f, cWarm[1] * 0.45f + 0.55f, cWarm[2] * 0.45f + 0.55f),
    )
    splatStarLayer(
        hdrR, hdrG, hdrB, w, h, 0.71f, 0.63f, 3.8f, 0.972f, 1.65f * inten,
        floatArrayOf(acc[0] * 0.50f + 0.50f, acc[1] * 0.50f + 0.50f, acc[2] * 0.50f + 0.50f),
        floatArrayOf(0.92f, 0.96f, 1.0f),
    )

    runParallelRows(h) { yStart, yEnd ->
        for (y in yStart until yEnd) {
            val rowOff = y * w
            for (x in 0 until w) {
                val p = rowOff + x
                pixels[p] = packHdrPixel(hdrR[p], hdrG[p], hdrB[p], x, y)
            }
        }
    }
}

/** 5. Dunes Crépusculaires — 4x RGSS + exact slope-corrected Euclidean crest anti-aliasing (zero stair-stepping). */
private fun renderTwilightDunes(pixels: IntArray, w: Int, h: Int, acc: FloatArray, inten: Float) {
    val cWarm = shaderShiftHue(acc, 28f, 0.92f, 1.08f)
    val skyTintR = acc[0] + (cWarm[0] - acc[0]) * 0.45f
    val skyTintG = acc[1] + (cWarm[1] - acc[1]) * 0.45f
    val skyTintB = acc[2] + (cWarm[2] - acc[2]) * 0.45f
    val orbTintR = cWarm[0] + (1f - cWarm[0]) * 0.42f
    val orbTintG = cWarm[1] + (1f - cWarm[1]) * 0.42f
    val orbTintB = cWarm[2] + (1f - cWarm[2]) * 0.42f
    val litTintR = acc[0] + (cWarm[0] - acc[0]) * 0.52f
    val litTintG = acc[1] + (cWarm[1] - acc[1]) * 0.52f
    val litTintB = acc[2] + (cWarm[2] - acc[2]) * 0.52f
    val mistTintR = acc[0] + (cWarm[0] - acc[0]) * 0.35f
    val mistTintG = acc[1] + (cWarm[1] - acc[1]) * 0.35f
    val mistTintB = acc[2] + (cWarm[2] - acc[2]) * 0.35f
    val rimTintR = cWarm[0] + (1f - cWarm[0]) * 0.52f
    val rimTintG = cWarm[1] + (1f - cWarm[1]) * 0.52f
    val rimTintB = cWarm[2] + (1f - cWarm[2]) * 0.52f

    // Splat stars into sky HDR buffer first so dunes cleanly occlude them
    val starR = FloatArray(w * h)
    val starG = FloatArray(w * h)
    val starB = FloatArray(w * h)
    splatStarLayer(
        starR, starG, starB, w, h, 0f, 0f, 9.5f, 0.955f, 0.68f * inten,
        floatArrayOf(acc[0] * 0.40f + 0.60f, acc[1] * 0.40f + 0.60f, acc[2] * 0.40f + 0.60f),
        floatArrayOf(1f, 1f, 1f),
        minUvY = 0.46f,
        fadeUvY0 = 0.46f,
        fadeUvY1 = 0.88f,
    )

    val pxUv = 1f / max(h.toFloat(), 360f)
    val aaWidth = 1.35f * pxUv
    val aspectSq = (h.toFloat() * h.toFloat()) / max(w.toFloat() * w.toFloat(), 1f)

    // 4x RGSS sub-pixel offsets (matching WebGL reference 1:1)
    val rgssDx = floatArrayOf(0.125f / w, -0.375f / w, 0.375f / w, -0.125f / w)
    val rgssDy = floatArrayOf(0.375f / h, 0.125f / h, -0.125f / h, -0.375f / h)

    // Precompute dune crestY, invGradNorm, and dWave*5.8 for all 4 dunes x 4 RGSS samples across X
    val crestPre = Array(16) { FloatArray(w) }
    val invGradPre = Array(16) { FloatArray(w) }
    val dWavePre = Array(16) { FloatArray(w) }
    val orbDxSq = FloatArray(w) { x ->
        val dx = ((x + 0.5f) / w.toFloat() - 0.64f) * 1.1f
        dx * dx
    }

    for (i in 0 until 4) {
        val fi = i.toFloat()
        val baseY = 0.44f - fi * 0.085f
        val freq = 2.1f + fi * 0.35f
        for (s in 0 until 4) {
            val slot = i * 4 + s
            val dxSub = rgssDx[s]
            for (x in 0 until w) {
                val uvX = (x + 0.5f) / w.toFloat() + dxSub
                val xShift = uvX * freq + fi * 2.35f
                val wave = sin(xShift) * 0.055f + cos(xShift * 0.55f - 0.8f) * 0.042f
                val dWave = cos(xShift) * 0.055f - sin(xShift * 0.55f - 0.8f) * 0.0231f
                val dWaveDx = dWave * freq
                crestPre[slot][x] = baseY + wave
                invGradPre[slot][x] = 1f / sqrt(1f + dWaveDx * dWaveDx * aspectSq)
                dWavePre[slot][x] = dWave * 5.8f
            }
        }
    }

    runParallelRows(h) { yStart, yEnd ->
        for (y in yStart until yEnd) {
            val baseUvY = 1f - (y + 0.5f) / h.toFloat()
            val skyGlow = fastExpNeg(max(0f, baseUvY - 0.36f) * 4.6f)
            val skyGlowPow = skyGlow * sqrt(skyGlow) * 0.42f * inten
            val baseSkyR = 0.0008f + skyTintR * skyGlowPow
            val baseSkyG = 0.0008f + skyTintG * skyGlowPow
            val baseSkyB = 0.0022f + skyTintB * skyGlowPow
            val orbDy = (baseUvY - 0.50f) * 1.9f
            val orbDySq = orbDy * orbDy
            val rowOff = y * w

            for (x in 0 until w) {
                val pIdx = rowOff + x
                val orb = fastExpNeg(sqrt(orbDxSq[x] + orbDySq) * 3.4f) * 0.38f * inten
                val initR = baseSkyR + orbTintR * orb + starR[pIdx]
                val initG = baseSkyG + orbTintG * orb + starG[pIdx]
                val initB = baseSkyB + orbTintB * orb + starB[pIdx]

                var sumR = 0f
                var sumG = 0f
                var sumB = 0f

                for (s in 0 until 4) {
                    val uvY = baseUvY + rgssDy[s]
                    var cr = initR
                    var cg = initG
                    var cb = initB

                    for (i in 0 until 4) {
                        val slot = i * 4 + s
                        val crestY = crestPre[slot][x]
                        val orthoDist = (crestY - uvY) * invGradPre[slot][x]
                        if (orthoDist > -aaWidth) {
                            val coverage = shaderSmoothstep(-aaWidth, aaWidth, orthoDist)
                            if (coverage > 0.0005f) {
                                val depth = i / 3f
                                val distDown = max(0f, crestY - uvY)
                                val spineSlope = if ((i and 1) == 0) 0.8f else -0.8f
                                val spineOffset = dWavePre[slot][x] - distDown * spineSlope
                                val sunSide = shaderSmoothstep(-0.18f, 0.22f, spineOffset)

                                val darkFactor = 0.014f * (1f - depth) * inten
                                val dR = 0.0007f + acc[0] * darkFactor
                                val dG = 0.0007f + acc[1] * darkFactor
                                val dB = 0.0018f + acc[2] * darkFactor

                                val litScale = (0.28f - 0.13f * depth) * fastExpNeg(distDown * 3.8f) * inten
                                val lR = litTintR * litScale
                                val lG = litTintG * litScale
                                val lB = litTintB * litScale

                                var duneR = dR + (lR - dR) * sunSide
                                var duneG = dG + (lG - dG) * sunSide
                                var duneB = dB + (lB - dB) * sunSide

                                val mist = fastExpNeg(distDown * 14f) * (1f - depth * 0.78f) * 0.11f * inten
                                duneR += mistTintR * mist
                                duneG += mistTintG * mist
                                duneB += mistTintB * mist

                                val rim = fastExpNeg(max(0f, orthoDist) * 95f) * (0.25f + 0.75f * sunSide) * (0.48f - 0.20f * depth) * inten
                                duneR += rimTintR * rim
                                duneG += rimTintG * rim
                                duneB += rimTintB * rim

                                cr += (duneR - cr) * coverage
                                cg += (duneG - cg) * coverage
                                cb += (duneB - cb) * coverage
                            }
                        }
                    }
                    sumR += cr
                    sumG += cg
                    sumB += cb
                }

                pixels[pIdx] = packHdrPixel(sumR * 0.25f, sumG * 0.25f, sumB * 0.25f, x, y)
            }
        }
    }
}

/** 6. Aurore Boréale — starry night sky + sweeping northern-lights curtains fading seamlessly into `#000000` black. */
private fun renderArcticAurora(pixels: IntArray, w: Int, h: Int, acc: FloatArray, inten: Float) {
    val cUpper = shaderShiftHue(acc, -44f, 1.0f, 1.05f)
    val cSec = shaderShiftHue(acc, 26f, 0.95f, 1.0f)

    val starR = FloatArray(w * h)
    val starG = FloatArray(w * h)
    val starB = FloatArray(w * h)
    splatStarLayer(
        starR, starG, starB, w, h, 0f, 0f, 11.5f, 0.935f, 0.75f * inten,
        floatArrayOf(acc[0] * 0.40f + 0.60f, acc[1] * 0.40f + 0.60f, acc[2] * 0.40f + 0.60f),
        floatArrayOf(0.94f, 0.97f, 1.0f),
        minUvY = 0.08f,
        fadeUvY0 = 0.08f,
        fadeUvY1 = 0.55f,
    )
    splatStarLayer(
        starR, starG, starB, w, h, 0.41f, 0.23f, 5.8f, 0.968f, 1.15f * inten,
        floatArrayOf(cSec[0] * 0.45f + 0.55f, cSec[1] * 0.45f + 0.55f, cSec[2] * 0.45f + 0.55f),
        floatArrayOf(1f, 1f, 1f),
        minUvY = 0.08f,
        fadeUvY0 = 0.08f,
        fadeUvY1 = 0.55f,
    )

    // Precompute X terms for both aurora ribbons
    val arc1Y = FloatArray(w); val hFade1 = FloatArray(w); val foldPhase1 = FloatArray(w); val shimPhase1 = FloatArray(w)
    val arc2Y = FloatArray(w); val hFade2 = FloatArray(w); val foldPhase2 = FloatArray(w); val shimPhase2 = FloatArray(w)
    val bloomDxSq = FloatArray(w)

    for (x in 0 until w) {
        val uvX = (x + 0.5f) / w.toFloat()
        val bdx = (uvX - 0.52f) * 1.1f
        bloomDxSq[x] = bdx * bdx

        val rx1 = uvX - 0.5f
        arc1Y[x] = 0.44f + 0.15f * sin(rx1 * 2.5f - 0.35f) + 0.11f * rx1
        hFade1[x] = 0.38f + 0.62f * shaderSmoothstep(-0.62f, -0.14f, rx1) * shaderSmoothstep(0.64f, 0.16f, rx1)
        foldPhase1[x] = rx1 * 15f + sin(rx1 * 5.2f) * 2.5f
        shimPhase1[x] = rx1 * 36f

        val rx2 = (uvX + 0.14f) - 0.5f
        arc2Y[x] = 0.40f + 0.15f * sin(rx2 * 2.5f * 1.15f - 0.35f) + 0.11f * rx2
        hFade2[x] = 0.38f + 0.62f * shaderSmoothstep(-0.62f, -0.14f, rx2) * shaderSmoothstep(0.64f, 0.16f, rx2)
        foldPhase2[x] = rx2 * 15f * 1.15f + sin(rx2 * 5.2f) * 2.5f
        shimPhase2[x] = rx2 * 36f * 1.15f
    }

    val cBase1R = acc[0] * 0.84f + 0.16f; val cBase1G = acc[1] * 0.84f + 0.16f; val cBase1B = acc[2] * 0.84f + 0.16f
    val cBase2R = cSec[0] * 0.84f + 0.16f; val cBase2G = cSec[1] * 0.84f + 0.16f; val cBase2B = cSec[2] * 0.84f + 0.16f

    runParallelRows(h) { yStart, yEnd ->
        for (y in yStart until yEnd) {
            val uvY = 1f - (y + 0.5f) / h.toFloat()
            val skyFade = shaderSmoothstep(0f, 0.55f, uvY)
            val bottomCalm = shaderSmoothstep(0.02f, 0.34f, uvY)
            val bdy = (uvY - 0.56f) * 1.9f
            val bdySq = bdy * bdy
            val rowOff = y * w

            for (x in 0 until w) {
                val pIdx = rowOff + x
                val bloom = fastExpNeg(sqrt(bloomDxSq[x] + bdySq) * 2.6f) * 0.09f * inten
                var cr = 0.0003f * skyFade + acc[0] * bloom + starR[pIdx]
                var cg = 0.0005f * skyFade + acc[1] * bloom + starG[pIdx]
                var cb = 0.0014f * skyFade + acc[2] * bloom + starB[pIdx]

                if (bottomCalm > 0.001f) {
                    // Primary aurora ribbon
                    val dy1 = uvY - arc1Y[x]
                    if (dy1 > -0.16f) {
                        val env1 = shaderSmoothstep(-0.16f, 0.05f, dy1) * fastExpNeg(max(0f, dy1 - 0.02f) * 4.2f)
                        if (env1 > 0.001f) {
                            val folds1 = (0.54f + 0.46f * sin(foldPhase1[x] + dy1 * 3.2f)).coerceAtLeast(0f)
                            val shim1 = 0.76f + 0.24f * sin(shimPhase1[x] - dy1 * 6.5f)
                            val tCol1 = ((dy1 + 0.04f) * 2.8f).coerceIn(0f, 1f)
                            val w1 = env1 * (folds1 * sqrt(folds1)) * shim1 * hFade1[x] * inten * 1.32f * bottomCalm
                            cr += (cBase1R + (cUpper[0] - cBase1R) * tCol1) * w1
                            cg += (cBase1G + (cUpper[1] - cBase1G) * tCol1) * w1
                            cb += (cBase1B + (cUpper[2] - cBase1B) * tCol1) * w1
                        }
                    }

                    // Secondary aurora ribbon
                    val dy2 = (uvY - 0.07f) - arc2Y[x]
                    if (dy2 > -0.16f) {
                        val env2 = shaderSmoothstep(-0.16f, 0.05f, dy2) * fastExpNeg(max(0f, dy2 - 0.02f) * 4.2f)
                        if (env2 > 0.001f) {
                            val folds2 = (0.54f + 0.46f * sin(foldPhase2[x] + dy2 * 3.2f)).coerceAtLeast(0f)
                            val shim2 = 0.76f + 0.24f * sin(shimPhase2[x] - dy2 * 6.5f)
                            val tCol2 = ((dy2 + 0.04f) * 2.8f).coerceIn(0f, 1f)
                            val w2 = env2 * (folds2 * sqrt(folds2)) * shim2 * hFade2[x] * inten * 0.68f * bottomCalm
                            cr += (cBase2R + (cUpper[0] - cBase2R) * tCol2) * w2
                            cg += (cBase2G + (cUpper[1] - cBase2G) * tCol2) * w2
                            cb += (cBase2B + (cUpper[2] - cBase2B) * tCol2) * w2
                        }
                    }
                }

                pixels[pIdx] = packHdrPixel(cr, cg, cb, x, y)
            }
        }
    }
}

// =========================================================================
// CLASSIC GEOMETRIC VECTOR WALLPAPERS (Canvas 2D)
// =========================================================================

internal fun TvWallpaper.buildVectorWallpaperBitmap(
    styleKey: String,
    w: Int,
    h: Int,
    baseColor: Int,
    accentColor: Int,
    hasAmbientGlow: Boolean,
    visibilityPct: Int,
    blurPct: Int,
): Bitmap {
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)

    val visFrac = (visibilityPct / 100f).coerceIn(0.10f, 1f)
    val light = Color.luminance(accentColor) > 0.48f
    val intensity = visFrac * (if (light) 0.76f else 1.0f)

    when (styleKey) {
        STYLE_TOPOGRAPHIC -> drawTopographic(canvas, w, h, accentColor, hasAmbientGlow, intensity)
        STYLE_PRISMS -> drawGamingPrisms(canvas, w, h, baseColor, accentColor, hasAmbientGlow, intensity)
        STYLE_RIBBONS -> drawRibbons(canvas, w, h, baseColor, accentColor, hasAmbientGlow, intensity)
        STYLE_AURORA -> drawAurora(canvas, w, h, baseColor, accentColor, intensity)
        else -> canvas.drawColor(baseColor)
    }

    if (blurPct > 0) {
        val radius = ((blurPct / 100f) * 30f).roundToInt().coerceIn(1, 32)
        stackBlurInPlace(out, radius)
    }
    drawReadabilityScrims(canvas, w, h, visibilityPct, includeLeft = true)
    return out
}

private fun drawTopographic(
    canvas: Canvas,
    w: Int,
    h: Int,
    accent: Int,
    hasAmbientGlow: Boolean,
    intensity: Float,
) {
    canvas.drawColor(Color.BLACK)

    if (hasAmbientGlow) {
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        glowPaint.shader = RadialGradient(
            w * 0.08f,
            h * 0.04f,
            w * 0.78f,
            intArrayOf(
                withAlpha(accent, (0x36 * intensity).roundToInt().coerceIn(0, 90)),
                withAlpha(accent, (0x10 * intensity).roundToInt().coerceIn(0, 40)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), glowPaint)

        val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.96f,
                h * 0.94f,
                w * 0.56f,
                withAlpha(accent, (0x24 * intensity).roundToInt().coerceIn(0, 64)),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), cornerPaint)
    }

    val cols = if (w <= 400) 48 else 96
    val rows = if (w <= 400) 27 else 54
    val field = Array(rows + 1) { FloatArray(cols + 1) }
    for (r in 0..rows) {
        val ny = r.toFloat() / rows.toFloat()
        for (c in 0..cols) {
            val nx = c.toFloat() / cols.toFloat()
            val v1 = sin(nx * 4.4f + ny * 2.6f + 0.5f) * 0.42f
            val v2 = cos(nx * 2.7f - ny * 4.9f + 1.3f) * 0.34f
            val v3 = sin((nx * nx + ny * ny) * 5.8f - 0.8f) * 0.24f
            val v4 = sin(nx * 8.2f + cos(ny * 6.4f) * 1.4f) * 0.14f
            val ridge1 = expFalloff(nx - 0.80f, ny - 0.22f, 0.16f) * 0.52f
            val ridge2 = expFalloff(nx - 0.24f, ny - 0.82f, 0.20f) * 0.44f
            field[r][c] = v1 + v2 + v3 + v4 + ridge1 - ridge2
        }
    }

    val cellW = w.toFloat() / cols.toFloat()
    val cellH = h.toFloat() / rows.toFloat()
    val levels = 13
    val minVal = -1.15f
    val maxVal = 1.25f

    val minorPath = Path()
    val majorPath = Path()

    for (lvlIdx in 0 until levels) {
        val iso = minVal + (maxVal - minVal) * (lvlIdx + 0.5f) / levels.toFloat()
        val targetPath = if (lvlIdx % 3 == 1) majorPath else minorPath
        for (r in 0 until rows) {
            val y0 = r * cellH
            val y1 = y0 + cellH
            for (c in 0 until cols) {
                val x0 = c * cellW
                val x1 = x0 + cellW
                val tl = field[r][c]
                val tr = field[r][c + 1]
                val br = field[r + 1][c + 1]
                val bl = field[r + 1][c]

                var mask = 0
                if (tl >= iso) mask = mask or 8
                if (tr >= iso) mask = mask or 4
                if (br >= iso) mask = mask or 2
                if (bl >= iso) mask = mask or 1
                if (mask == 0 || mask == 15) continue

                fun interp(a: Float, b: Float): Float {
                    val d = b - a
                    return if (abs(d) < 1e-5f) 0.5f else ((iso - a) / d).coerceIn(0f, 1f)
                }

                val topX = x0 + interp(tl, tr) * cellW
                val rightY = y0 + interp(tr, br) * cellH
                val botX = x0 + interp(bl, br) * cellW
                val leftY = y0 + interp(tl, bl) * cellH

                fun seg(ax: Float, ay: Float, bx: Float, by: Float) {
                    targetPath.moveTo(ax, ay)
                    targetPath.lineTo(bx, by)
                }

                when (mask) {
                    1, 14 -> seg(x0, leftY, botX, y1)
                    2, 13 -> seg(botX, y1, x1, rightY)
                    3, 12 -> seg(x0, leftY, x1, rightY)
                    4, 11 -> seg(topX, y0, x1, rightY)
                    5 -> {
                        seg(x0, leftY, topX, y0)
                        seg(botX, y1, x1, rightY)
                    }
                    6, 9 -> seg(topX, y0, botX, y1)
                    7, 8 -> seg(x0, leftY, topX, y0)
                    10 -> {
                        seg(topX, y0, x1, rightY)
                        seg(x0, leftY, botX, y1)
                    }
                }
            }
        }
    }

    val scaleStroke = (w / 1280f).coerceAtLeast(0.55f)
    val minorAlpha = (0x46 * intensity).roundToInt().coerceIn(10, 120)
    val majorAlpha = (0x9E * intensity).roundToInt().coerceIn(22, 215)
    val glowAlpha = (0x3A * intensity).roundToInt().coerceIn(0, 95)

    val minorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.05f * scaleStroke
        strokeCap = Paint.Cap.ROUND
        color = withAlpha(accent, minorAlpha)
    }
    canvas.drawPath(minorPath, minorPaint)

    if (glowAlpha > 4) {
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4.2f * scaleStroke
            strokeCap = Paint.Cap.ROUND
            color = withAlpha(accent, glowAlpha)
            maskFilter = BlurMaskFilter(4.5f * scaleStroke, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawPath(majorPath, haloPaint)
    }

    val majorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.75f * scaleStroke
        strokeCap = Paint.Cap.ROUND
        color = withAlpha(lightenColor(accent, 0.22f), majorAlpha)
    }
    canvas.drawPath(majorPath, majorPaint)

    val centerFade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            w * 0.45f,
            h * 0.55f,
            w * 0.55f,
            Color.argb(96, 0, 0, 0),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), centerFade)
}

private fun drawGamingPrisms(
    canvas: Canvas,
    w: Int,
    h: Int,
    baseColor: Int,
    accent: Int,
    hasAmbientGlow: Boolean,
    intensity: Float,
) {
    val deepBase = blendColor(Color.BLACK, baseColor, 0.55f)
    canvas.drawColor(deepBase)

    val cols = 10
    val rows = 6
    val vx = Array(rows + 1) { FloatArray(cols + 1) }
    val vy = Array(rows + 1) { FloatArray(cols + 1) }
    val vz = Array(rows + 1) { FloatArray(cols + 1) }

    val cellW = w.toFloat() / cols.toFloat()
    val cellH = h.toFloat() / rows.toFloat()
    val zScale = w / 1280f

    for (r in 0..rows) {
        for (c in 0..cols) {
            val seed = (r * 73 + c * 137 + 19)
            val jx = if (c == 0 || c == cols) 0f else (hashUnit(seed) - 0.5f) * cellW * 0.68f
            val jy = if (r == 0 || r == rows) 0f else (hashUnit(seed * 31 + 7) - 0.5f) * cellH * 0.68f
            vx[r][c] = c * cellW + jx
            vy[r][c] = r * cellH + jy
            vz[r][c] = ((sin(c * 0.85f + r * 0.65f) * 42f) + (hashUnit(seed * 53 + 11) - 0.5f) * 58f) * zScale
        }
    }

    val lx = -0.52f
    val ly = -0.46f
    val lz = 0.72f

    val triPath = Path()
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * (w / 1280f).coerceAtLeast(0.6f)
        strokeJoin = Paint.Join.BEVEL
        color = withAlpha(lightenColor(accent, 0.25f), (0x2E * intensity).roundToInt().coerceIn(8, 72))
    }

    fun drawFacet(
        x1: Float, y1: Float, z1: Float,
        x2: Float, y2: Float, z2: Float,
        x3: Float, y3: Float, z3: Float,
        facetSeed: Int,
    ) {
        val ux = x2 - x1; val uy = y2 - y1; val uz = z2 - z1
        val wx = x3 - x1; val wy = y3 - y1; val wz = z3 - z1
        var nx = uy * wz - uz * wy
        var ny = uz * wx - ux * wz
        var nz = abs(ux * wy - uy * wx) * 0.012f + 1f
        val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)
        nx /= len; ny /= len; nz /= len

        val ndotl = (nx * lx + ny * ly + nz * lz).coerceIn(0f, 1f)
        val cx = (x1 + x2 + x3) / (3f * w)
        val cy = (y1 + y2 + y3) / (3f * h)
        val cornerBoost = (1f - min(1f, hypotNorm(cx - 0.12f, cy - 0.14f) * 1.15f)) * 0.55f +
            (1f - min(1f, hypotNorm(cx - 0.90f, cy - 0.86f) * 1.35f)) * 0.35f

        val sparkle = if (hashUnit(facetSeed * 97 + 3) > 0.86f) 0.18f else 0f
        val tintStrength = ((0.05f + ndotl * 0.28f + cornerBoost * 0.26f + sparkle) * intensity).coerceIn(0.02f, 0.68f)

        fillPaint.color = blendColor(deepBase, accent, tintStrength)
        triPath.reset()
        triPath.moveTo(x1, y1)
        triPath.lineTo(x2, y2)
        triPath.lineTo(x3, y3)
        triPath.close()
        canvas.drawPath(triPath, fillPaint)
        canvas.drawPath(triPath, edgePaint)
    }

    for (r in 0 until rows) {
        for (c in 0 until cols) {
            val flip = ((r + c) and 1) == 0
            val seedBase = r * 31 + c * 17
            if (flip) {
                drawFacet(vx[r][c], vy[r][c], vz[r][c], vx[r][c + 1], vy[r][c + 1], vz[r][c + 1], vx[r + 1][c + 1], vy[r + 1][c + 1], vz[r + 1][c + 1], seedBase)
                drawFacet(vx[r][c], vy[r][c], vz[r][c], vx[r + 1][c + 1], vy[r + 1][c + 1], vz[r + 1][c + 1], vx[r + 1][c], vy[r + 1][c], vz[r + 1][c], seedBase + 101)
            } else {
                drawFacet(vx[r][c], vy[r][c], vz[r][c], vx[r][c + 1], vy[r][c + 1], vz[r][c + 1], vx[r + 1][c], vy[r + 1][c], vz[r + 1][c], seedBase)
                drawFacet(vx[r][c + 1], vy[r][c + 1], vz[r][c + 1], vx[r + 1][c + 1], vy[r + 1][c + 1], vz[r + 1][c + 1], vx[r + 1][c], vy[r + 1][c], vz[r + 1][c], seedBase + 101)
            }
        }
    }

    if (hasAmbientGlow) {
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.06f, 0f, w * 0.72f,
                withAlpha(accent, (0x38 * intensity).roundToInt().coerceIn(0, 90)),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), glow)
    }
}

private fun drawRibbons(
    canvas: Canvas,
    w: Int,
    h: Int,
    baseColor: Int,
    accent: Int,
    hasAmbientGlow: Boolean,
    intensity: Float,
) {
    val deepBase = blendColor(Color.BLACK, baseColor, 0.75f)
    canvas.drawColor(deepBase)

    if (hasAmbientGlow) {
        val bgGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.14f, h * 0.12f, w * 0.85f,
                withAlpha(accent, (0x34 * intensity).roundToInt().coerceIn(0, 88)),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgGlow)
    }

    val secondaryAccent = shiftHue(accent, 24f)
    val steps = 64
    val scaleStroke = (w / 1280f).coerceAtLeast(0.6f)

    for (idx in 0 until 5) {
        val baseYFrac = 0.24f + idx * 0.145f
        val amp1 = h * (0.085f + (idx % 2) * 0.03f)
        val amp2 = h * 0.045f
        val phase = idx * 0.92f + 0.35f
        val thickness = h * (0.19f - idx * 0.015f)
        val ribbonColor = if (idx % 2 == 0) accent else secondaryAccent

        val ribbonPath = Path()
        val crestPath = Path()

        for (s in 0..steps) {
            val t = s.toFloat() / steps.toFloat()
            val x = -w * 0.05f + t * w * 1.10f
            val slope = (0.5f - t) * h * 0.22f
            val y = h * baseYFrac + slope +
                sin(t * PI.toFloat() * 2.15f + phase) * amp1 +
                cos(t * PI.toFloat() * 3.4f - phase * 0.7f) * amp2
            if (s == 0) {
                ribbonPath.moveTo(x, y)
                crestPath.moveTo(x, y)
            } else {
                ribbonPath.lineTo(x, y)
                crestPath.lineTo(x, y)
            }
        }
        for (s in steps downTo 0) {
            val t = s.toFloat() / steps.toFloat()
            val x = -w * 0.05f + t * w * 1.10f
            val slope = (0.5f - t) * h * 0.22f
            val twist = 0.55f + 0.45f * sin(t * PI.toFloat() * 1.6f + idx)
            val y = h * baseYFrac + slope +
                sin(t * PI.toFloat() * 2.15f + phase) * amp1 +
                cos(t * PI.toFloat() * 3.4f - phase * 0.7f) * amp2 +
                thickness * twist
            ribbonPath.lineTo(x, y)
        }
        ribbonPath.close()

        val topAlpha = ((0x48 - idx * 5) * intensity).roundToInt().coerceIn(8, 128)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f, h * (baseYFrac - 0.15f),
                w * 0.65f, h * (baseYFrac + 0.30f),
                intArrayOf(
                    withAlpha(lightenColor(ribbonColor, 0.16f), topAlpha),
                    withAlpha(ribbonColor, (topAlpha * 0.38f).roundToInt()),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(ribbonPath, fillPaint)

        val crestAlpha = ((0x96 - idx * 10) * intensity).roundToInt().coerceIn(16, 195)
        val crestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (if (idx == 1) 2.0f else 1.35f) * scaleStroke
            strokeCap = Paint.Cap.ROUND
            shader = LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                intArrayOf(
                    Color.TRANSPARENT,
                    withAlpha(lightenColor(ribbonColor, 0.30f), crestAlpha),
                    withAlpha(lightenColor(ribbonColor, 0.18f), (crestAlpha * 0.7f).roundToInt()),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.28f, 0.76f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(crestPath, crestPaint)
    }
}

private fun drawAurora(
    canvas: Canvas,
    w: Int,
    h: Int,
    baseColor: Int,
    accent: Int,
    intensity: Float,
) {
    val skyTop = blendColor(Color.BLACK, accent, (0.14f * intensity).coerceIn(0.02f, 0.22f))
    val skyBottom = blendColor(Color.BLACK, baseColor, 0.72f)
    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 0f, h.toFloat(), skyTop, skyBottom, Shader.TileMode.CLAMP)
    }
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

    val secondary = shiftHue(accent, 38f)
    val tertiary = shiftHue(accent, -28f)

    val cloud1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            w * 0.28f, h * 0.18f, w * 0.62f,
            withAlpha(accent, (0x52 * intensity).roundToInt().coerceIn(0, 130)),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), cloud1)

    val cloud2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            w * 0.76f, h * 0.26f, w * 0.56f,
            withAlpha(secondary, (0x46 * intensity).roundToInt().coerceIn(0, 115)),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), cloud2)

    val rayCount = 34
    val blurScale = (w / 1280f).coerceAtLeast(0.35f)
    val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(18f * blurScale, BlurMaskFilter.Blur.NORMAL)
    }
    val rayRect = RectF()

    for (i in 0 until rayCount) {
        val t = i.toFloat() / (rayCount - 1).toFloat()
        val cx = w * (-0.04f + t * 1.08f)
        val rayW = w * (0.024f + hashUnit(i * 41 + 9) * 0.036f)
        val baseY = h * (0.34f + sin(t * PI.toFloat() * 2.3f + 0.6f) * 0.12f + cos(t * PI.toFloat() * 4.1f) * 0.04f)
        val topY = (baseY - h * (0.24f + hashUnit(i * 67 + 5) * 0.22f)).coerceAtLeast(-h * 0.08f)
        val botY = baseY + h * 0.11f

        val rayHueColor = when {
            t < 0.45f -> blendColor(accent, secondary, t / 0.45f)
            else -> blendColor(secondary, tertiary, (t - 0.45f) / 0.55f)
        }
        val shimmer = 0.50f + 0.50f * sin(i * 1.7f + 0.4f)
        val peakAlpha = ((0x4A * shimmer + 0x1A) * intensity).roundToInt().coerceIn(8, 138)

        rayPaint.shader = LinearGradient(
            cx, topY, cx, botY,
            intArrayOf(
                Color.TRANSPARENT,
                withAlpha(rayHueColor, (peakAlpha * 0.55f).roundToInt()),
                withAlpha(lightenColor(rayHueColor, 0.25f), peakAlpha),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.42f, 0.78f, 1f),
            Shader.TileMode.CLAMP,
        )
        rayRect.set(cx - rayW * 0.5f, topY, cx + rayW * 0.5f, botY)
        canvas.drawOval(rayRect, rayPaint)
    }
}


internal fun withAlpha(color: Int, alpha: Int): Int =
    (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

private fun blendColor(c1: Int, c2: Int, t: Float): Int {
    val f = t.coerceIn(0f, 1f)
    val inv = 1f - f
    val r = (Color.red(c1) * inv + Color.red(c2) * f).roundToInt().coerceIn(0, 255)
    val g = (Color.green(c1) * inv + Color.green(c2) * f).roundToInt().coerceIn(0, 255)
    val b = (Color.blue(c1) * inv + Color.blue(c2) * f).roundToInt().coerceIn(0, 255)
    return Color.rgb(r, g, b)
}

private fun lightenColor(color: Int, amount: Float): Int = blendColor(color, Color.WHITE, amount)

private fun shiftHue(color: Int, degrees: Float): Int {
    val hsv = FloatArray(3)
    Color.colorToHSV(color, hsv)
    hsv[0] = (hsv[0] + degrees + 360f) % 360f
    hsv[1] = hsv[1].coerceAtLeast(0.45f)
    hsv[2] = hsv[2].coerceAtLeast(0.72f)
    return Color.HSVToColor(hsv)
}

private fun hashUnit(seed: Int): Float {
    var x = seed
    x = ((x ushr 16) xor x) * 0x45d9f3b
    x = ((x ushr 16) xor x) * 0x45d9f3b
    x = (x ushr 16) xor x
    return ((x and 0x7FFFFFFF).toFloat() / Int.MAX_VALUE.toFloat())
}

private fun expFalloff(dx: Float, dy: Float, sigma: Float): Float {
    val d2 = (dx * dx + dy * dy) / (2f * sigma * sigma)
    return fastExpNeg(d2)
}

private fun hypotNorm(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

/** Fast two-pass box/stack blur approximation in-place on ARGB_8888 [bitmap]. */
