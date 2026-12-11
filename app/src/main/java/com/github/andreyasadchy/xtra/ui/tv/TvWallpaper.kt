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
object TvWallpaper {

    const val STYLE_DEFAULT = "default"

    // Studio & OLED shader collection
    const val STYLE_VELVET_DRAPE = "velvet_drape"
    const val STYLE_DICHROIC_GLASS = "dichroic_glass"
    const val STYLE_GLASS_RINGS = "glass_rings"
    const val STYLE_STARRY_OLED = "starry_oled"
    const val STYLE_TWILIGHT_DUNES = "twilight_dunes"
    const val STYLE_ARCTIC_AURORA = "arctic_aurora"

    // Classic geometric vector collection
    const val STYLE_TOPOGRAPHIC = "topographic"
    const val STYLE_PRISMS = "prisms"
    const val STYLE_RIBBONS = "ribbons"
    const val STYLE_AURORA = "aurora"

    // Legacy / prefix key for custom images ("custom:<fileName>")
    const val STYLE_CUSTOM = "custom"
    internal const val CUSTOM_PREFIX = "custom:"

    const val DEFAULT_VISIBILITY = 55
    const val DEFAULT_BLUR = 0
    const val DEFAULT_CARD_OPACITY = 65
    const val MIN_CARD_OPACITY = 30
    const val MAX_CARD_OPACITY = 95

    const val TINT_OFF = 0
    const val TINT_SUBTLE = 1
    const val TINT_FULL = 2

    const val CUSTOM_FILE_NAME = "tv_wallpaper_custom.jpg"
    private const val WALLPAPERS_DIR_NAME = "tv_wallpapers"
    internal const val THUMB_PREFIX = "thumb_"
    internal const val PREF_ROTATION_LAST_MS = "tv_wallpaper_rotation_last_ms"

    private const val VECTOR_RENDER_W = 1280
    private const val VECTOR_RENDER_H = 720
    internal const val THUMB_W = 320
    internal const val THUMB_H = 180
    internal const val MAX_CUSTOM_W = 1920
    internal const val MAX_CUSTOM_H = 1080
    internal const val MAX_UPLOAD_BYTES = 25 * 1024 * 1024

    val BUILTIN_STYLES = listOf(
        STYLE_DEFAULT,
        STYLE_VELVET_DRAPE,
        STYLE_DICHROIC_GLASS,
        STYLE_GLASS_RINGS,
        STYLE_STARRY_OLED,
        STYLE_TWILIGHT_DUNES,
        STYLE_ARCTIC_AURORA,
        STYLE_TOPOGRAPHIC,
        STYLE_PRISMS,
        STYLE_RIBBONS,
        STYLE_AURORA,
    )

    private val STUDIO_STYLES = setOf(
        STYLE_VELVET_DRAPE,
        STYLE_DICHROIC_GLASS,
        STYLE_GLASS_RINGS,
        STYLE_STARRY_OLED,
        STYLE_TWILIGHT_DUNES,
        STYLE_ARCTIC_AURORA,
    )

    val ROTATION_INTERVAL_VALUES = listOf(0, -1, 5, 10, 30, 60, 180)

    data class CustomWallpaperItem(
        val fileName: String,
        val file: File,
        val thumbFile: File,
        val displayIndex: Int,
    ) {
        val styleKey: String get() = "$CUSTOM_PREFIX$fileName"
    }

    @Volatile
    private var legacyMigrated: Boolean = false
    internal val uploadSeq = AtomicInteger(1)

    @Volatile
    private var cacheGeneration: Long = 1L

    internal val rawCustomCache = object : LruCache<String, Bitmap>(2) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    private val renderedCache = object : LruCache<String, Bitmap>(2) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    private val previewThumbCache = object : LruCache<String, Bitmap>(28) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    /** Releases wallpaper picker preview thumbnails once the side panel closes (never recycles active bitmaps). */
    fun clearPreviewThumbCache() {
        previewThumbCache.evictAll()
    }

    /** Evicts cached wallpaper bitmaps on Android memory pressure (GC-safe: never calls Bitmap.recycle()). */
    fun trimMemory(aggressive: Boolean = false) {
        previewThumbCache.evictAll()
        rawCustomCache.evictAll()
        if (aggressive) {
            renderedCache.evictAll()
        }
    }

    fun wallpapersDir(context: Context): File =
        File(context.applicationContext.filesDir, WALLPAPERS_DIR_NAME).apply { mkdirs() }

    fun legacyCustomFile(context: Context): File =
        File(context.applicationContext.filesDir, CUSTOM_FILE_NAME)

    fun isCustomStyleKey(key: String?): Boolean =
        key == STYLE_CUSTOM || (key != null && key.startsWith(CUSTOM_PREFIX))

    internal fun ensureMigrated(context: Context) {
        if (legacyMigrated) return
        synchronized(this) {
            if (legacyMigrated) return
            val appCtx = context.applicationContext
            val legacy = legacyCustomFile(appCtx)
            if (legacy.isFile && legacy.length() > 128L) {
                val dir = wallpapersDir(appCtx)
                val migratedName = "wp_0000000000001_legacy.jpg"
                val dest = File(dir, migratedName)
                runCatching {
                    if (!dest.exists()) {
                        legacy.copyTo(dest, overwrite = true)
                    }
                    legacy.delete()
                    ensureThumbForFile(dest, File(dir, "$THUMB_PREFIX$migratedName"))
                }
                val prefs = appCtx.prefs()
                val cur = prefs.getString(C.TV_WALLPAPER, STYLE_DEFAULT)
                val migratedKey = "$CUSTOM_PREFIX$migratedName"
                if (cur == STYLE_CUSTOM) {
                    prefs.edit { putString(C.TV_WALLPAPER, migratedKey) }
                }
                val pool = prefs.getStringSet(C.TV_WALLPAPER_ROTATION_POOL, null)
                if (pool != null && STYLE_CUSTOM in pool) {
                    val updated = LinkedHashSet(pool).apply {
                        remove(STYLE_CUSTOM)
                        add(migratedKey)
                    }
                    prefs.edit { putStringSet(C.TV_WALLPAPER_ROTATION_POOL, updated) }
                }
            }
            legacyMigrated = true
        }
    }

    fun listCustomImages(context: Context): List<CustomWallpaperItem> {
        ensureMigrated(context)
        val dir = wallpapersDir(context)
        val files = dir.listFiles { f ->
            f.isFile && f.name.startsWith("wp_") && f.name.endsWith(".jpg") && f.length() > 128L
        }?.sortedBy { it.name }.orEmpty()
        return files.mapIndexed { idx, f ->
            CustomWallpaperItem(
                fileName = f.name,
                file = f,
                thumbFile = File(dir, "$THUMB_PREFIX${f.name}"),
                displayIndex = idx + 1,
            )
        }
    }

    fun hasCustomImage(context: Context): Boolean = listCustomImages(context).isNotEmpty()

    fun style(context: Context): String {
        ensureMigrated(context)
        val raw = context.prefs().getString(C.TV_WALLPAPER, STYLE_DEFAULT) ?: STYLE_DEFAULT
        if (raw in BUILTIN_STYLES) return raw
        if (isCustomStyleKey(raw)) {
            val customs = listCustomImages(context)
            if (customs.isEmpty()) return STYLE_DEFAULT
            if (raw == STYLE_CUSTOM) return customs.last().styleKey
            val match = customs.firstOrNull { it.styleKey == raw }
            return match?.styleKey ?: customs.last().styleKey
        }
        return STYLE_DEFAULT
    }

    val surfaceRevision = mutableIntStateOf(0)

    fun notifySurfaceChanged() {
        surfaceRevision.intValue++
    }

    fun isActive(context: Context): Boolean = style(context) != STYLE_DEFAULT

    /** Reactive Compose check: recomposes automatically when wallpaper style or card opacity changes. */
    fun isActiveReactive(context: Context): Boolean {
        surfaceRevision.intValue
        return isActive(context)
    }

    fun visibility(context: Context): Int =
        context.prefs().getInt(C.TV_WALLPAPER_VISIBILITY, DEFAULT_VISIBILITY).coerceIn(10, 100)

    fun blur(context: Context): Int =
        context.prefs().getInt(C.TV_WALLPAPER_BLUR, DEFAULT_BLUR).coerceIn(0, 100)

    fun cardOpacity(context: Context): Int =
        context.prefs().getInt(C.TV_WALLPAPER_CARD_OPACITY, DEFAULT_CARD_OPACITY).coerceIn(MIN_CARD_OPACITY, MAX_CARD_OPACITY)

    fun customTint(context: Context): Int =
        context.prefs().getInt(C.TV_WALLPAPER_CUSTOM_TINT, TINT_OFF).coerceIn(TINT_OFF, TINT_FULL)

    fun customTintLabel(context: Context, mode: Int): String = when (mode) {
        TINT_SUBTLE -> context.getString(R.string.tv_wallpaper_tint_subtle)
        TINT_FULL -> context.getString(R.string.tv_wallpaper_tint_full)
        else -> context.getString(R.string.tv_wallpaper_tint_off)
    }

    /**
     * Smoked-glass surface color for TV cards when a wallpaper is active.
     * Leaves the default dark appearance strictly untouched when [STYLE_DEFAULT] is selected.
     */
    fun cardSurfaceColor(
        context: Context,
        focused: Boolean = false,
        defaultColor: ComposeColor = ComposeColor(0xE013121C),
        defaultFocusedColor: ComposeColor = ComposeColor(0xEB1A1927),
        opacityOffset: Int = 0,
    ): ComposeColor {
        surfaceRevision.intValue
        if (!isActive(context)) {
            return if (focused) defaultFocusedColor else defaultColor
        }
        val basePct = (cardOpacity(context) + opacityOffset).coerceIn(22, 95)
        val pct = if (focused) (basePct + 14).coerceAtMost(94) else basePct
        val base = if (focused) ComposeColor(0xFF14161F) else ComposeColor(0xFF0B0C10)
        return base.copy(alpha = pct / 100f)
    }

    /** Light translucent glass pill surface for top header/hero buttons when a wallpaper is active. */
    fun pillSurfaceColor(
        context: Context,
        defaultColor: ComposeColor = ComposeColor(0xD913121C),
    ): ComposeColor {
        surfaceRevision.intValue
        if (!isActive(context)) return defaultColor
        val pct = (cardOpacity(context) * 0.56f).roundToInt().coerceIn(24, 54)
        return ComposeColor(0xFF0B0C10).copy(alpha = pct / 100f)
    }

    /** Settings column surface when a wallpaper is active (slightly higher floor for dense text legibility). */
    fun settingsPanelColor(
        context: Context,
        defaultColor: ComposeColor,
    ): ComposeColor {
        surfaceRevision.intValue
        if (!isActive(context)) return defaultColor
        val pct = (cardOpacity(context) + 10).coerceIn(48, 92)
        return ComposeColor(0xFF0B0C10).copy(alpha = pct / 100f)
    }

    /** Zero-blur specular rim brush for unfocused cards over a wallpaper (subtle highlight on top edge). */
    val cardGlassRimBrush: Brush = Brush.verticalGradient(
        listOf(ComposeColor(0x3DFFFFFF), ComposeColor(0x12FFFFFF)),
    )

    /** Zero-blur subtle top sheen inside cards over a wallpaper. */
    val cardGlassSheenBrush: Brush = Brush.verticalGradient(
        0.0f to ComposeColor(0x12FFFFFF),
        0.38f to ComposeColor.Transparent,
    )

    /** Focus-aware ColorStateList for XML MaterialCardView cards when a wallpaper is active. */
    fun xmlCardColorStateList(context: Context, offlineChannel: Boolean = false): android.content.res.ColorStateList {
        val basePct = if (offlineChannel) (cardOpacity(context) - 8).coerceAtLeast(24) else cardOpacity(context)
        val focusedPct = (basePct + 14).coerceAtMost(94)
        val normalColor = Color.argb((basePct * 255f / 100f).roundToInt().coerceIn(0, 255), 0x0B, 0x0C, 0x10)
        val focusedColor = Color.argb((focusedPct * 255f / 100f).roundToInt().coerceIn(0, 255), 0x14, 0x16, 0x1F)
        return android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(focusedColor, normalColor),
        )
    }

    /** Fractional alpha multiplier (0.28..1.0) for the category card shade overlay when a wallpaper is active. */
    fun categoryShadeAlpha(context: Context): Float {
        if (!isActive(context)) return 1f
        return (cardOpacity(context) / 100f * 0.72f).coerceIn(0.24f, 0.78f)
    }

    fun rotationInterval(context: Context): Int {
        val v = context.prefs().getInt(C.TV_WALLPAPER_ROTATION_INTERVAL, 0)
        return if (v in ROTATION_INTERVAL_VALUES) v else 0
    }

    fun rotationShuffle(context: Context): Boolean =
        context.prefs().getBoolean(C.TV_WALLPAPER_ROTATION_SHUFFLE, false)

    fun allSelectablePoolKeys(context: Context): List<String> {
        val builtins = BUILTIN_STYLES.filter { it != STYLE_DEFAULT }
        val customs = listCustomImages(context).map { it.styleKey }
        return builtins + customs
    }

    fun effectiveRotationPool(context: Context): List<String> {
        val validOrder = allSelectablePoolKeys(context)
        val saved = context.prefs().getStringSet(C.TV_WALLPAPER_ROTATION_POOL, null).orEmpty()
        return validOrder.filter { it in saved }
    }

    fun defaultSeedPool(context: Context): Set<String> {
        val customs = listCustomImages(context).map { it.styleKey }
        val active = style(context)
        val seed = LinkedHashSet<String>()
        if (active != STYLE_DEFAULT) seed.add(active)
        if (customs.size >= 2) {
            seed.addAll(customs)
        } else {
            seed.addAll(customs)
            seed.add(STYLE_VELVET_DRAPE)
            seed.add(STYLE_DICHROIC_GLASS)
            seed.add(STYLE_STARRY_OLED)
            seed.add(STYLE_TWILIGHT_DUNES)
            seed.add(STYLE_ARCTIC_AURORA)
        }
        return seed
    }

    /**
     * Advances wallpaper auto-rotation if configured and due.
     * Returns `true` when [C.TV_WALLPAPER] changed so the caller can crossfade the screen background.
     */
    fun advanceRotationIfDue(context: Context, onLaunch: Boolean): Boolean {
        val interval = rotationInterval(context)
        if (interval == 0) return false
        val pool = effectiveRotationPool(context)
        if (pool.size < 2) return false

        val prefs = context.prefs()
        val now = System.currentTimeMillis()
        if (interval == -1) {
            if (!onLaunch) return false
            return stepRotationToNext(context, pool, now) != null
        }

        val intervalMs = interval * 60_000L
        val last = prefs.getLong(PREF_ROTATION_LAST_MS, 0L)
        if (last <= 0L) {
            prefs.edit { putLong(PREF_ROTATION_LAST_MS, now) }
            return false
        }
        if (now - last < intervalMs) return false
        return stepRotationToNext(context, pool, now) != null
    }

    fun advanceRotationNow(context: Context): String? {
        val pool = effectiveRotationPool(context)
        if (pool.isEmpty()) return null
        if (pool.size == 1) {
            val only = pool.first()
            context.prefs().edit {
                putString(C.TV_WALLPAPER, only)
                putLong(PREF_ROTATION_LAST_MS, System.currentTimeMillis())
            }
            return only
        }
        return stepRotationToNext(context, pool, System.currentTimeMillis())
    }

    private fun stepRotationToNext(context: Context, pool: List<String>, nowMs: Long): String? {
        if (pool.isEmpty()) return null
        val prefs = context.prefs()
        val cur = style(context)
        val shuffle = rotationShuffle(context)
        val next = if (shuffle && pool.size > 1) {
            val candidates = pool.filter { it != cur }
            candidates[Random.nextInt(candidates.size)]
        } else {
            val idx = pool.indexOf(cur)
            if (idx < 0) pool.first() else pool[(idx + 1) % pool.size]
        }
        if (next == cur) {
            prefs.edit { putLong(PREF_ROTATION_LAST_MS, nowMs) }
            return null
        }
        prefs.edit {
            putString(C.TV_WALLPAPER, next)
            putLong(PREF_ROTATION_LAST_MS, nowMs)
        }
        notifySurfaceChanged()
        return next
    }

    fun rotationIntervalLabel(context: Context, value: Int): String = when (value) {
        -1 -> context.getString(R.string.tv_wallpaper_rotation_launch)
        5 -> "5 min"
        10 -> "10 min"
        30 -> "30 min"
        60 -> "1 h"
        180 -> "3 h"
        else -> context.getString(R.string.tv_chat_delay_off)
    }

    fun styleLabel(context: Context, styleKey: String): String = when {
        styleKey == STYLE_VELVET_DRAPE -> context.getString(R.string.tv_wallpaper_velvet_drape)
        styleKey == STYLE_DICHROIC_GLASS -> context.getString(R.string.tv_wallpaper_dichroic_glass)
        styleKey == STYLE_GLASS_RINGS -> context.getString(R.string.tv_wallpaper_glass_rings)
        styleKey == STYLE_STARRY_OLED -> context.getString(R.string.tv_wallpaper_starry_oled)
        styleKey == STYLE_TWILIGHT_DUNES -> context.getString(R.string.tv_wallpaper_twilight_dunes)
        styleKey == STYLE_ARCTIC_AURORA -> context.getString(R.string.tv_wallpaper_arctic_aurora)
        styleKey == STYLE_TOPOGRAPHIC -> context.getString(R.string.tv_wallpaper_topographic)
        styleKey == STYLE_PRISMS -> context.getString(R.string.tv_wallpaper_prisms)
        styleKey == STYLE_RIBBONS -> context.getString(R.string.tv_wallpaper_ribbons)
        styleKey == STYLE_AURORA -> context.getString(R.string.tv_wallpaper_aurora)
        isCustomStyleKey(styleKey) -> {
            val customs = listCustomImages(context)
            val match = customs.firstOrNull { it.styleKey == styleKey }
            val base = context.getString(R.string.tv_wallpaper_custom)
            if (customs.size > 1 && match != null) "$base #${match.displayIndex}" else base
        }
        else -> context.getString(R.string.tv_wallpaper_default)
    }

    fun summary(context: Context): String {
        val activeLabel = styleLabel(context, style(context))
        val interval = rotationInterval(context)
        val pool = effectiveRotationPool(context)
        return if (interval != 0 && pool.size >= 2) {
            "${context.getString(R.string.tv_wallpaper_rotation_badge, pool.size)} · $activeLabel"
        } else {
            activeLabel
        }
    }

    fun invalidateCaches() {
        cacheGeneration++
        rawCustomCache.evictAll()
        renderedCache.evictAll()
        previewThumbCache.evictAll()
    }

    /** Exports all custom wallpaper images (`wp_*.jpg`) for `TvBackup`. */
    fun exportCustomWallpapersForBackup(context: Context): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        for (item in listCustomImages(context)) {
            val bytes = runCatching { item.file.readBytes() }.getOrNull()
            if (bytes != null && bytes.size > 128) {
                out[item.fileName] = bytes
            }
        }
        return out
    }

    /** Restores multi-image `tv_wallpapers/` (and/or legacy single `tv_wallpaper_custom.jpg`) from `TvBackup`. */
    fun restoreWallpapersFromBackup(
        context: Context,
        multiFiles: Map<String, ByteArray>,
        legacySingleBytes: ByteArray?,
    ) {
        val appCtx = context.applicationContext
        val dir = wallpapersDir(appCtx)
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        runCatching { legacyCustomFile(appCtx).delete() }
        legacyMigrated = true

        if (multiFiles.isNotEmpty()) {
            for ((rawName, bytes) in multiFiles) {
                if (bytes.size <= 128) continue
                val cleanName = rawName.substringAfterLast('/').takeIf {
                    it.startsWith("wp_") && it.endsWith(".jpg") && !it.contains("..")
                } ?: continue
                val dest = File(dir, cleanName)
                runCatching {
                    FileOutputStream(dest).use { it.write(bytes) }
                    ensureThumbForFile(dest, File(dir, "$THUMB_PREFIX$cleanName"))
                }
            }
        } else if (legacySingleBytes != null && legacySingleBytes.size > 128) {
            val migratedName = "wp_0000000000001_legacy.jpg"
            val dest = File(dir, migratedName)
            runCatching {
                FileOutputStream(dest).use { it.write(legacySingleBytes) }
                ensureThumbForFile(dest, File(dir, "$THUMB_PREFIX$migratedName"))
            }
            val prefs = appCtx.prefs()
            if (prefs.getString(C.TV_WALLPAPER, STYLE_DEFAULT) == STYLE_CUSTOM) {
                prefs.edit { putString(C.TV_WALLPAPER, "$CUSTOM_PREFIX$migratedName") }
            }
        }
        invalidateCaches()
    }

    fun deleteCustomImage(context: Context, fileName: String) {
        val dir = wallpapersDir(context)
        runCatching { File(dir, fileName).delete() }
        runCatching { File(dir, "$THUMB_PREFIX$fileName").delete() }
        val removedKey = "$CUSTOM_PREFIX$fileName"
        val prefs = context.prefs()
        val pool = prefs.getStringSet(C.TV_WALLPAPER_ROTATION_POOL, null)
        if (pool != null && removedKey in pool) {
            val nextPool = LinkedHashSet(pool).apply { remove(removedKey) }
            prefs.edit { putStringSet(C.TV_WALLPAPER_ROTATION_POOL, nextPool) }
        }
        val cur = prefs.getString(C.TV_WALLPAPER, STYLE_DEFAULT)
        if (cur == removedKey || cur == STYLE_CUSTOM) {
            val remaining = listCustomImages(context)
            val fallback = remaining.lastOrNull()?.styleKey ?: STYLE_DEFAULT
            prefs.edit { putString(C.TV_WALLPAPER, fallback) }
        }
        invalidateCaches()
    }

    fun deleteAllCustomImages(context: Context) {
        val dir = wallpapersDir(context)
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        runCatching { legacyCustomFile(context).delete() }
        val prefs = context.prefs()
        val pool = prefs.getStringSet(C.TV_WALLPAPER_ROTATION_POOL, null)
        if (pool != null) {
            val filtered = pool.filterNot { isCustomStyleKey(it) }.toSet()
            prefs.edit { putStringSet(C.TV_WALLPAPER_ROTATION_POOL, filtered) }
        }
        if (isCustomStyleKey(prefs.getString(C.TV_WALLPAPER, STYLE_DEFAULT))) {
            prefs.edit { putString(C.TV_WALLPAPER, STYLE_DEFAULT) }
        }
        invalidateCaches()
    }

    /**
     * Builds the full-screen background [Drawable] when a non-default wallpaper style is active,
     * or returns `null` when [STYLE_DEFAULT] is active so [TvAmbient] uses its classic corner glow.
     */
    fun createBackground(context: Context, baseColor: Int, ambientColor: Int?): Drawable? {
        val activeStyle = style(context)
        if (activeStyle == STYLE_DEFAULT) return null

        val vis = visibility(context)
        val blurPct = blur(context)
        val isCustom = isCustomStyleKey(activeStyle)
        val tintMode = if (isCustom) customTint(context) else TINT_OFF
        val effectiveAccent = ambientColor ?: 0xFFCBD5E1.toInt()
        val cacheKey = "$activeStyle|$baseColor|$effectiveAccent|${ambientColor != null}|$vis|$blurPct|$tintMode|$cacheGeneration"

        val bitmap = renderedCache.get(cacheKey) ?: run {
            val built = when {
                isCustom -> buildCustomWallpaperBitmap(
                    context = context,
                    styleKey = activeStyle,
                    ambientColor = ambientColor,
                    visibilityPct = vis,
                    blurPct = blurPct,
                    tintMode = tintMode,
                )
                activeStyle in STUDIO_STYLES -> buildStudioShaderBitmap(
                    styleKey = activeStyle,
                    w = VECTOR_RENDER_W,
                    h = VECTOR_RENDER_H,
                    accentColor = effectiveAccent,
                    visibilityPct = vis,
                    blurPct = blurPct,
                )
                else -> buildVectorWallpaperBitmap(
                    styleKey = activeStyle,
                    w = VECTOR_RENDER_W,
                    h = VECTOR_RENDER_H,
                    baseColor = baseColor,
                    accentColor = effectiveAccent,
                    hasAmbientGlow = ambientColor != null,
                    visibilityPct = vis,
                    blurPct = blurPct,
                )
            } ?: return null
            renderedCache.put(cacheKey, built)
            built
        }
        return CenterCropBitmapDrawable(bitmap, if (isCustom) Color.BLACK else baseColor)
    }

    /** Returns a crisp `320x180` (`16:9`) preview thumbnail bitmap for the visual gallery cards. */
    internal fun getGalleryPreviewBitmap(
        context: Context,
        styleKey: String,
        accentColor: Int,
        tintMode: Int = TINT_OFF,
        visibilityPct: Int = 100,
    ): Bitmap? {
        val key = "thumb|$styleKey|$accentColor|$tintMode|$visibilityPct|$cacheGeneration"
        previewThumbCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        val baseColor = 0xFF0E0E14.toInt()
        val built: Bitmap? = when {
            isCustomStyleKey(styleKey) -> {
                val item = listCustomImages(context).firstOrNull { it.styleKey == styleKey } ?: return null
                ensureThumbForFile(item.file, item.thumbFile)
                val decoded = runCatching {
                    BitmapFactory.decodeFile(
                        if (item.thumbFile.isFile) item.thumbFile.absolutePath else item.file.absolutePath,
                        BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
                    )
                }.getOrNull() ?: return null
                if (tintMode == TINT_OFF && visibilityPct >= 100) {
                    decoded
                } else {
                    val out = Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    c.drawColor(Color.BLACK)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(buildCustomColorMatrix(visibilityPct, accentColor, tintMode))
                    }
                    c.drawBitmap(decoded, 0f, 0f, p)
                    decoded.recycle()
                    out
                }
            }
            styleKey == STYLE_DEFAULT -> {
                val bmp = Bitmap.createBitmap(THUMB_W, THUMB_H, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(baseColor)
                val p1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        THUMB_W * 0.06f, 0f, THUMB_W * 0.85f,
                        intArrayOf(withAlpha(accentColor, 0x8A), withAlpha(accentColor, 0x26), Color.TRANSPARENT),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                c.drawRect(0f, 0f, THUMB_W.toFloat(), THUMB_H.toFloat(), p1)
                val p2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        THUMB_W.toFloat(), THUMB_H.toFloat(), THUMB_W * 0.60f,
                        withAlpha(accentColor, 0x48), Color.TRANSPARENT, Shader.TileMode.CLAMP,
                    )
                }
                c.drawRect(0f, 0f, THUMB_W.toFloat(), THUMB_H.toFloat(), p2)
                bmp
            }
            styleKey in STUDIO_STYLES -> {
                buildStudioShaderBitmap(
                    styleKey = styleKey,
                    w = THUMB_W,
                    h = THUMB_H,
                    accentColor = accentColor,
                    visibilityPct = 78,
                    blurPct = 0,
                )
            }
            else -> {
                buildVectorWallpaperBitmap(
                    styleKey = styleKey,
                    w = THUMB_W,
                    h = THUMB_H,
                    baseColor = baseColor,
                    accentColor = accentColor,
                    hasAmbientGlow = true,
                    visibilityPct = 82,
                    blurPct = 0,
                )
            }
        }
        if (built != null) {
            previewThumbCache.put(key, built)
        }
        return built
    }

    private fun loadCustomRawBitmap(context: Context, styleKey: String): Bitmap? {
        val item = listCustomImages(context).firstOrNull { it.styleKey == styleKey } ?: return null
        val cacheKey = "${item.fileName}|${item.file.lastModified()}"
        rawCustomCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
        val decoded = runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(item.file.absolutePath, opts)
        }.getOrNull() ?: return null
        rawCustomCache.put(cacheKey, decoded)
        return decoded
    }

    /**
     * Single-pass RGB ColorMatrix combining true-black luminance darkening (zero gray wash)
     * with optional 3-level ambient color recoloring (supports fixed and live Dynamic colors).
     */
    private fun buildCustomColorMatrix(
        visibilityPct: Int,
        ambientColor: Int?,
        tintMode: Int,
    ): ColorMatrix {
        val visFrac = (visibilityPct / 100f).coerceIn(0.10f, 1f)
        if (tintMode == TINT_OFF || ambientColor == null) {
            return ColorMatrix(
                floatArrayOf(
                    visFrac, 0f, 0f, 0f, 0f,
                    0f, visFrac, 0f, 0f, 0f,
                    0f, 0f, visFrac, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        }
        val hsv = FloatArray(3)
        Color.colorToHSV(ambientColor, hsv)
        val normColor = if (hsv[1] > 0.08f) {
            hsv[2] = 1f
            hsv[1] = hsv[1].coerceIn(0.35f, 1f)
            Color.HSVToColor(hsv)
        } else {
            Color.WHITE
        }
        val r0 = Color.red(normColor) / 255f
        val g0 = Color.green(normColor) / 255f
        val b0 = Color.blue(normColor) / 255f
        val tintLum = (0.2126f * r0 + 0.7152f * g0 + 0.0722f * b0).coerceAtLeast(0.32f)
        val gain = (0.72f / tintLum).coerceIn(0.95f, 1.32f)
        val tr = r0 * gain
        val tg = g0 * gain
        val tb = b0 * gain

        val mix = if (tintMode == TINT_FULL) 0.92f else 0.45f
        val keep = 1f - mix
        val lr = 0.2126f
        val lg = 0.7152f
        val lb = 0.0722f

        return ColorMatrix(
            floatArrayOf(
                visFrac * (keep + mix * tr * lr), visFrac * (mix * tr * lg), visFrac * (mix * tr * lb), 0f, 0f,
                visFrac * (mix * tg * lr), visFrac * (keep + mix * tg * lg), visFrac * (mix * tg * lb), 0f, 0f,
                visFrac * (mix * tb * lr), visFrac * (mix * tb * lg), visFrac * (keep + mix * tb * lb), 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )
        )
    }

    private fun buildCustomWallpaperBitmap(
        context: Context,
        styleKey: String,
        ambientColor: Int?,
        visibilityPct: Int,
        blurPct: Int,
        tintMode: Int,
    ): Bitmap? {
        val raw = loadCustomRawBitmap(context, styleKey) ?: return null
        val outW = if (blurPct > 0) VECTOR_RENDER_W else min(raw.width.coerceAtLeast(640), MAX_CUSTOM_W)
        val outH = if (blurPct > 0) VECTOR_RENDER_H else min(raw.height.coerceAtLeast(360), MAX_CUSTOM_H)

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)

        val scale = max(outW.toFloat() / raw.width.toFloat(), outH.toFloat() / raw.height.toFloat())
        val dx = (outW - raw.width * scale) * 0.5f
        val dy = (outH - raw.height * scale) * 0.5f
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postTranslate(dx, dy)
        }
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(buildCustomColorMatrix(visibilityPct, ambientColor, tintMode))
        }
        canvas.drawBitmap(raw, matrix, imgPaint)

        if (blurPct > 0) {
            val radius = ((blurPct / 100f) * 34f).roundToInt().coerceIn(1, 36)
            stackBlurInPlace(out, radius)
        }

        val visFrac = (visibilityPct / 100f).coerceIn(0.10f, 1f)
        val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, outW * 0.36f, 0f,
                Color.argb((84 * (1.10f - visFrac * 0.65f)).roundToInt().coerceIn(24, 96), 0, 0, 0),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), vignettePaint)

        if (ambientColor != null) {
            val light = Color.luminance(ambientColor) > 0.45f
            val tintFactor = if (tintMode == TINT_FULL) 0.45f else 1f
            val glowAlpha = ((if (light) 0x22 else 0x34) * (0.45f + 0.55f * visFrac) * tintFactor).roundToInt().coerceIn(0, 96)
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    outW * 0.05f,
                    0f,
                    max(outW, outH) * 0.72f,
                    withAlpha(ambientColor, glowAlpha),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), glowPaint)
        }

        drawReadabilityScrims(canvas, outW, outH, visibilityPct, includeLeft = false)
        return out
    }

    /**
     * Pre-bakes subtle top (header/clock/pills) and left (icon rail) dark gradients directly into the cached
     * full-screen wallpaper bitmap — 0% per-frame GPU/CPU cost on Android TV boxes.
     */
    internal fun drawReadabilityScrims(
        canvas: Canvas,
        w: Int,
        h: Int,
        visibilityPct: Int,
        includeLeft: Boolean,
    ) {
        if (w < 640) return
        val visFrac = (visibilityPct / 100f).coerceIn(0.10f, 1f)
        val topAlpha = (78 * (0.72f + 0.35f * visFrac)).roundToInt().coerceIn(48, 92)
        val topPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h * 0.21f,
                intArrayOf(Color.argb(topAlpha, 0, 0, 0), Color.argb(topAlpha / 3, 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h * 0.21f, topPaint)
        if (includeLeft) {
            val leftAlpha = (74 * (0.72f + 0.35f * visFrac)).roundToInt().coerceIn(44, 88)
            val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w * 0.16f, 0f,
                    intArrayOf(Color.argb(leftAlpha, 0, 0, 0), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w * 0.16f, h.toFloat(), leftPaint)
        }
    }


    fun showPanel(
        context: Context,
        onLiveRefresh: () -> Unit,
        onPreviewOpen: (() -> Unit)? = null,
        onPreviewClose: (() -> Unit)? = null,
        onChanged: () -> Unit = {},
    ) = showPanelImpl(context, onLiveRefresh, onPreviewOpen, onPreviewClose, onChanged)

    fun showQrUploadModal(
        context: Context,
        scope: CoroutineScope,
        onImageAdded: (newStyleKey: String) -> Unit,
        onGalleryChanged: () -> Unit = {},
    ) = showQrUploadModalImpl(context, scope, onImageAdded, onGalleryChanged)

    internal fun stackBlurInPlace(bitmap: Bitmap, radius: Int) {
        if (radius < 1) return
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 1 || h <= 1) return
        val pixels = IntArray(w * h)
        val temp = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val r = radius.coerceIn(1, min(w - 1, h - 1))
        repeat(2) {
            val div = 2 * r + 1
            for (y in 0 until h) {
                val rowOffset = y * w
                var sumR = 0; var sumG = 0; var sumB = 0
                for (i in -r..r) {
                    val p = pixels[rowOffset + i.coerceIn(0, w - 1)]
                    sumR += (p ushr 16) and 0xFF
                    sumG += (p ushr 8) and 0xFF
                    sumB += p and 0xFF
                }
                for (x in 0 until w) {
                    temp[rowOffset + x] = (0xFF shl 24) or ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                    val outIdx = (x - r).coerceIn(0, w - 1)
                    val inIdx = (x + r + 1).coerceIn(0, w - 1)
                    val pOut = pixels[rowOffset + outIdx]
                    val pIn = pixels[rowOffset + inIdx]
                    sumR += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    sumG += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    sumB += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
            for (x in 0 until w) {
                var sumR = 0; var sumG = 0; var sumB = 0
                for (i in -r..r) {
                    val p = temp[i.coerceIn(0, h - 1) * w + x]
                    sumR += (p ushr 16) and 0xFF
                    sumG += (p ushr 8) and 0xFF
                    sumB += p and 0xFF
                }
                for (y in 0 until h) {
                    pixels[y * w + x] = (0xFF shl 24) or ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                    val outIdx = (y - r).coerceIn(0, h - 1)
                    val inIdx = (y + r + 1).coerceIn(0, h - 1)
                    val pOut = temp[outIdx * w + x]
                    val pIn = temp[inIdx * w + x]
                    sumR += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    sumG += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    sumB += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private class CenterCropBitmapDrawable(
        private val bitmap: Bitmap,
        private val fallbackColor: Int,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val srcRect = Rect()
        private val dstRect = Rect()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            if (bitmap.isRecycled) {
                canvas.drawColor(fallbackColor)
                return
            }
            val bw = bitmap.width
            val bh = bitmap.height
            val dw = b.width()
            val dh = b.height()
            if (bw * dh > dw * bh) {
                val cropW = (dw.toLong() * bh / dh).toInt().coerceIn(1, bw)
                val left = (bw - cropW) / 2
                srcRect.set(left, 0, left + cropW, bh)
            } else {
                val cropH = (dh.toLong() * bw / dw).toInt().coerceIn(1, bh)
                val top = (bh - cropH) / 2
                srcRect.set(0, top, bw, top + cropH)
            }
            dstRect.set(b)
            canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
    }
}
