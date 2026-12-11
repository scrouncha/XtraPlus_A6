package com.github.andreyasadchy.xtra.ui.tv

import com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.CustomWallpaperItem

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

// TV wallpaper customization panel Compose UI (split from TvWallpaper.kt)

// =========================================================================
// VISUAL GALLERY & CUSTOMIZATION SIDE PANEL (Compose)
// =========================================================================

internal fun TvWallpaper.showPanelImpl(
    context: Context,
    onLiveRefresh: () -> Unit,
    onPreviewOpen: (() -> Unit)? = null,
    onPreviewClose: (() -> Unit)? = null,
    onChanged: () -> Unit = {},
) {
    val prefs = context.prefs()
    fun notifyAndRefresh() {
        notifySurfaceChanged()
        onLiveRefresh()
        onChanged()
    }

    onPreviewOpen?.invoke()

    val dialog = object : ComponentDialog(context, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen) {
        private var dropHeldSelect = true

        override fun onStart() {
            super.onStart()
            TvToast.onDialogShown(this)
        }

        override fun onStop() {
            TvToast.onDialogDismissed(this)
            super.onStop()
        }

        override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
            val isSelect = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
            if (dropHeldSelect && isSelect) {
                if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    dropHeldSelect = false
                } else {
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }
    }

    val accent = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Color.rgb(145, 71, 255))
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // Keep 0f dim so the user previews the true brightness and colors of the wallpaper live behind the panel
        clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0f)
    }

    dialog.setOnDismissListener {
        clearPreviewThumbCache()
        onPreviewClose?.invoke()
    }

    dialog.setContentView(
        androidx.compose.ui.platform.ComposeView(context).apply {
            setContent {
                androidx.compose.runtime.CompositionLocalProvider(LocalTvDialogWindow provides dialog.window) {
                    TvTheme(accent) {
                        WallpaperPanelContent(
                            context = context,
                            prefs = prefs,
                            onNotifyAndRefresh = ::notifyAndRefresh,
                        )
                    }
                }
            }
        },
        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
    )
    dialog.show()
}

private sealed interface GalleryGridEntry {
    val id: String
    data class StyleCard(val styleKey: String, val customItem: CustomWallpaperItem? = null) : GalleryGridEntry {
        override val id: String get() = styleKey
    }
    data object AddQrCard : GalleryGridEntry {
        override val id: String get() = "__add_qr__"
    }
}

private sealed interface GalleryListRow {
    data class Section(val title: String) : GalleryListRow
    data class PairRow(val rowIndex: Int, val left: GalleryGridEntry, val right: GalleryGridEntry?) : GalleryListRow
}

@Composable
private fun TvWallpaper.WallpaperPanelContent(
    context: Context,
    prefs: SharedPreferences,
    onNotifyAndRefresh: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }
    var refreshCounter by remember { mutableIntStateOf(0) }

    var currentStyle by remember(refreshCounter) { mutableStateOf(style(context)) }
    var customItems by remember(refreshCounter) { mutableStateOf(listCustomImages(context)) }
    var currentVis by remember(refreshCounter) { mutableIntStateOf(visibility(context)) }
    var currentBlur by remember(refreshCounter) { mutableIntStateOf(blur(context)) }
    var currentCardOpacity by remember(refreshCounter) { mutableIntStateOf(cardOpacity(context)) }
    var currentTint by remember(refreshCounter) { mutableIntStateOf(customTint(context)) }
    var rotInterval by remember(refreshCounter) { mutableIntStateOf(rotationInterval(context)) }
    var rotShuffle by remember(refreshCounter) { mutableStateOf(rotationShuffle(context)) }
    var rotPool by remember(refreshCounter) {
        mutableStateOf(prefs.getStringSet(C.TV_WALLPAPER_ROTATION_POOL, null)?.toSet().orEmpty())
    }

    val tabRequesters = remember { List(3) { FocusRequester() } }
    val firstContentRequester = remember { FocusRequester() }
    val footerQrRequester = remember { FocusRequester() }
    val footerResetRequester = remember { FocusRequester() }
    var lastBodyRequester by remember { mutableStateOf(firstContentRequester) }

    val ambientInt = TvAmbient.color(context) ?: TvAccent.onDark

    fun syncState() {
        refreshCounter++
        currentStyle = style(context)
        customItems = listCustomImages(context)
        currentVis = visibility(context)
        currentBlur = blur(context)
        currentCardOpacity = cardOpacity(context)
        currentTint = customTint(context)
        rotInterval = rotationInterval(context)
        rotShuffle = rotationShuffle(context)
        rotPool = prefs.getStringSet(C.TV_WALLPAPER_ROTATION_POOL, null)?.toSet().orEmpty()
    }

    fun applyStyleKey(styleKey: String) {
        currentStyle = styleKey
        prefs.edit {
            putString(C.TV_WALLPAPER, styleKey)
            putLong(PREF_ROTATION_LAST_MS, System.currentTimeMillis())
        }
        onNotifyAndRefresh()
    }

    fun togglePoolMembership(styleKey: String) {
        if (styleKey == STYLE_DEFAULT) return
        val next = LinkedHashSet(rotPool)
        if (!next.add(styleKey)) {
            next.remove(styleKey)
        }
        rotPool = next
        prefs.edit { putStringSet(C.TV_WALLPAPER_ROTATION_POOL, next) }
        onNotifyAndRefresh()
    }

    fun openQrUploader() {
        showQrUploadModal(
            context = context,
            scope = scope,
            onImageAdded = { newStyleKey ->
                if (rotInterval != 0) {
                    val nextPool = LinkedHashSet(prefs.getStringSet(C.TV_WALLPAPER_ROTATION_POOL, null).orEmpty())
                    nextPool.add(newStyleKey)
                    prefs.edit { putStringSet(C.TV_WALLPAPER_ROTATION_POOL, nextPool) }
                }
                syncState()
                onNotifyAndRefresh()
            },
            onGalleryChanged = {
                syncState()
                onNotifyAndRefresh()
            },
        )
    }

    fun openCardOptions(styleKey: String, customItem: CustomWallpaperItem?) {
        val label = styleLabel(context, styleKey)
        val inPool = styleKey in rotPool
        val options = buildList {
            add(context.getString(R.string.tv_wallpaper_web_send))
            if (styleKey != STYLE_DEFAULT) {
                val rotLabel = context.getString(R.string.tv_wallpaper_rotation_toggle) +
                    if (inPool) "  ✓" else ""
                add(rotLabel)
            }
            if (customItem != null) {
                add(context.getString(R.string.tv_wallpaper_delete_image))
            }
        }
        val icons = buildList<Int?> {
            add(R.drawable.tv_ic_check)
            if (styleKey != STYLE_DEFAULT) add(R.drawable.tv_ic_refresh)
            if (customItem != null) add(R.drawable.tv_ic_delete)
        }
        TvDialogs.showChoices(
            context = context,
            title = label,
            options = options,
            selected = 0,
            icons = icons,
        ) { idx ->
            when {
                idx == 0 -> applyStyleKey(styleKey)
                styleKey != STYLE_DEFAULT && idx == 1 -> togglePoolMembership(styleKey)
                customItem != null -> {
                    deleteCustomImage(context, customItem.fileName)
                    syncState()
                    onNotifyAndRefresh()
                }
            }
        }
    }

    val tabs = remember(context) {
        listOf(
            R.drawable.tv_ic_image to context.getString(R.string.tv_wallpaper_tab_gallery),
            R.drawable.tv_ic_refresh to context.getString(R.string.tv_wallpaper_tab_rotation),
            R.drawable.tv_ic_tune to context.getString(R.string.tv_wallpaper_tab_adjust),
        )
    }

    SidePanel(
        title = context.getString(R.string.tv_wallpaper),
        subtitle = context.getString(R.string.tv_wallpaper_long_press_hint),
        width = 564.dp,
        scrollable = false,
        compactHeader = true,
        headerExtra = {
            PanelTabs(
                tabs = tabs,
                selectedTab = selectedTab,
                tabRequesters = tabRequesters,
                downTarget = firstContentRequester,
                onSelect = { idx -> selectedTab = idx },
            )
        },
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FooterActionChip(
                    label = context.getString(R.string.tv_wallpaper_add_qr_card),
                    icon = R.drawable.tv_ic_wifi,
                    requester = footerQrRequester,
                    rightTarget = footerResetRequester,
                    upTarget = lastBodyRequester,
                    onClick = { openQrUploader() },
                )
                FooterActionChip(
                    label = context.getString(R.string.tv_reset),
                    icon = R.drawable.tv_ic_replay,
                    requester = footerResetRequester,
                    leftTarget = footerQrRequester,
                    upTarget = lastBodyRequester,
                    onClick = {
                        prefs.edit {
                            putString(C.TV_WALLPAPER, STYLE_DEFAULT)
                            putInt(C.TV_WALLPAPER_VISIBILITY, DEFAULT_VISIBILITY)
                            putInt(C.TV_WALLPAPER_BLUR, DEFAULT_BLUR)
                            putInt(C.TV_WALLPAPER_CARD_OPACITY, DEFAULT_CARD_OPACITY)
                            putInt(C.TV_WALLPAPER_CUSTOM_TINT, TINT_OFF)
                            putInt(C.TV_WALLPAPER_ROTATION_INTERVAL, 0)
                        }
                        syncState()
                        onNotifyAndRefresh()
                    },
                )
            }
        },
    ) {
        when (selectedTab) {
            0 -> GalleryTabBody(
                context = context,
                currentStyle = currentStyle,
                customItems = customItems,
                ambientInt = ambientInt,
                rotInterval = rotInterval,
                rotPool = rotPool,
                refreshCounter = refreshCounter,
                tabRequester = tabRequesters[0],
                firstContentRequester = firstContentRequester,
                footerRequester = footerQrRequester,
                onTrackBodyRequester = { lastBodyRequester = it },
                onSelectStyle = ::applyStyleKey,
                onLongPressCard = ::openCardOptions,
                onOpenQr = ::openQrUploader,
            )
            1 -> RotationTabBody(
                context = context,
                prefs = prefs,
                currentStyle = currentStyle,
                customItems = customItems,
                ambientInt = ambientInt,
                rotInterval = rotInterval,
                rotShuffle = rotShuffle,
                rotPool = rotPool,
                refreshCounter = refreshCounter,
                tabRequester = tabRequesters[1],
                firstContentRequester = firstContentRequester,
                footerRequester = footerQrRequester,
                onTrackBodyRequester = { lastBodyRequester = it },
                onIntervalChanged = { newInt ->
                    if (newInt != 0 && rotPool.isEmpty()) {
                        val seeded = defaultSeedPool(context)
                        rotPool = seeded
                        prefs.edit { putStringSet(C.TV_WALLPAPER_ROTATION_POOL, seeded) }
                    }
                    rotInterval = newInt
                    prefs.edit {
                        putInt(C.TV_WALLPAPER_ROTATION_INTERVAL, newInt)
                        putLong(PREF_ROTATION_LAST_MS, System.currentTimeMillis())
                    }
                    onNotifyAndRefresh()
                },
                onShuffleChanged = { shuf ->
                    rotShuffle = shuf
                    prefs.edit { putBoolean(C.TV_WALLPAPER_ROTATION_SHUFFLE, shuf) }
                },
                onStepNextNow = {
                    val applied = advanceRotationNow(context)
                    if (applied != null) {
                        currentStyle = applied
                        onNotifyAndRefresh()
                    }
                },
                onTogglePool = ::togglePoolMembership,
                onSetFullPool = { newSet ->
                    rotPool = newSet
                    prefs.edit { putStringSet(C.TV_WALLPAPER_ROTATION_POOL, newSet) }
                    onNotifyAndRefresh()
                },
            )
            2 -> AdjustmentsTabBody(
                context = context,
                currentStyle = currentStyle,
                ambientInt = ambientInt,
                currentVis = currentVis,
                currentBlur = currentBlur,
                currentCardOpacity = currentCardOpacity,
                currentTint = currentTint,
                customCount = customItems.size,
                tabRequester = tabRequesters[2],
                firstContentRequester = firstContentRequester,
                footerRequester = footerQrRequester,
                onTrackBodyRequester = { lastBodyRequester = it },
                onVisChanged = { v ->
                    currentVis = v
                    prefs.edit { putInt(C.TV_WALLPAPER_VISIBILITY, v) }
                    onNotifyAndRefresh()
                },
                onBlurChanged = { b ->
                    currentBlur = b
                    prefs.edit { putInt(C.TV_WALLPAPER_BLUR, b) }
                    onNotifyAndRefresh()
                },
                onCardOpacityChanged = { o ->
                    currentCardOpacity = o
                    prefs.edit { putInt(C.TV_WALLPAPER_CARD_OPACITY, o) }
                    onNotifyAndRefresh()
                },
                onTintChanged = { t ->
                    currentTint = t
                    prefs.edit { putInt(C.TV_WALLPAPER_CUSTOM_TINT, t) }
                    onNotifyAndRefresh()
                },
                onDeleteAllCustom = {
                    deleteAllCustomImages(context)
                    syncState()
                    onNotifyAndRefresh()
                },
            )
        }
    }

    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos {}
        runCatching { tabRequesters.getOrNull(selectedTab)?.requestFocus() }
    }
}

@Composable
private fun TvWallpaper.GalleryTabBody(
    context: Context,
    currentStyle: String,
    customItems: List<CustomWallpaperItem>,
    ambientInt: Int,
    rotInterval: Int,
    rotPool: Set<String>,
    refreshCounter: Int,
    tabRequester: FocusRequester,
    firstContentRequester: FocusRequester,
    footerRequester: FocusRequester,
    onTrackBodyRequester: (FocusRequester) -> Unit,
    onSelectStyle: (String) -> Unit,
    onLongPressCard: (String, CustomWallpaperItem?) -> Unit,
    onOpenQr: () -> Unit,
) {
    val rows = remember(customItems, context) {
        val out = mutableListOf<GalleryListRow>()
        var pairIdx = 0

        out.add(GalleryListRow.Section(context.getString(R.string.tv_wallpaper_section_studio)))
        val builtinEntries = BUILTIN_STYLES.map { GalleryGridEntry.StyleCard(it) }
        builtinEntries.chunked(2).forEach { chunk ->
            out.add(GalleryListRow.PairRow(pairIdx++, chunk[0], chunk.getOrNull(1)))
        }

        val customHeader = if (customItems.isEmpty()) {
            context.getString(R.string.tv_wallpaper_section_custom)
        } else {
            "${context.getString(R.string.tv_wallpaper_section_custom)} (${customItems.size})"
        }
        out.add(GalleryListRow.Section(customHeader))
        val customEntries = customItems.map { GalleryGridEntry.StyleCard(it.styleKey, it) } + GalleryGridEntry.AddQrCard
        customEntries.chunked(2).forEach { chunk ->
            out.add(GalleryListRow.PairRow(pairIdx++, chunk[0], chunk.getOrNull(1)))
        }
        out to pairIdx
    }

    val listRows = rows.first
    val totalPairRows = rows.second
    val cardRequesters = remember(totalPairRows) {
        Array(totalPairRows) { arrayOf(FocusRequester(), FocusRequester()) }
    }
    val listState = rememberLazyListState()

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .tvTopFade { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 },
        contentPadding = PaddingValues(start = 7.dp, end = 7.dp, top = 5.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(listRows.size) { idx ->
            when (val row = listRows[idx]) {
                is GalleryListRow.Section -> {
                    Text(
                        row.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TvColors.secondaryText,
                        modifier = Modifier.padding(top = if (idx == 0) 2.dp else 8.dp, bottom = 2.dp, start = 4.dp),
                    )
                }
                is GalleryListRow.PairRow -> {
                    val rIdx = row.rowIndex
                    val leftReq = if (rIdx == 0) firstContentRequester else cardRequesters[rIdx][0]
                    val rightReq = cardRequesters[rIdx][1]

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.weight(1f)) {
                            GalleryEntryTile(
                                context = context,
                                entry = row.left,
                                currentStyle = currentStyle,
                                ambientInt = ambientInt,
                                showRotationBadge = rotInterval != 0,
                                inRotationPool = (row.left as? GalleryGridEntry.StyleCard)?.styleKey in rotPool,
                                refreshCounter = refreshCounter,
                                requester = leftReq,
                                onFocused = { onTrackBodyRequester(leftReq) },
                                onMoveUp = if (rIdx == 0) {
                                    { runCatching { tabRequester.requestFocus() }; true }
                                } else {
                                    {
                                        val prevReq = if (rIdx - 1 == 0) firstContentRequester else cardRequesters[rIdx - 1][0]
                                        runCatching { prevReq.requestFocus() }
                                        true
                                    }
                                },
                                onMoveDown = if (rIdx == totalPairRows - 1) {
                                    { runCatching { footerRequester.requestFocus() }; true }
                                } else {
                                    {
                                        runCatching { cardRequesters[rIdx + 1][0].requestFocus() }
                                        true
                                    }
                                },
                                onMoveLeft = { true },
                                onMoveRight = {
                                    if (row.right != null) {
                                        runCatching { rightReq.requestFocus() }
                                    }
                                    true
                                },
                                onSelectStyle = onSelectStyle,
                                onLongPressCard = onLongPressCard,
                                onOpenQr = onOpenQr,
                            )
                        }
                        Box(Modifier.weight(1f)) {
                            if (row.right != null) {
                                GalleryEntryTile(
                                    context = context,
                                    entry = row.right,
                                    currentStyle = currentStyle,
                                    ambientInt = ambientInt,
                                    showRotationBadge = rotInterval != 0,
                                    inRotationPool = (row.right as? GalleryGridEntry.StyleCard)?.styleKey in rotPool,
                                    refreshCounter = refreshCounter,
                                    requester = rightReq,
                                    onFocused = { onTrackBodyRequester(rightReq) },
                                    onMoveUp = if (rIdx == 0) {
                                        { runCatching { tabRequester.requestFocus() }; true }
                                    } else {
                                        {
                                            runCatching { cardRequesters[rIdx - 1][1].requestFocus() }
                                            true
                                        }
                                    },
                                    onMoveDown = if (rIdx == totalPairRows - 1) {
                                        { runCatching { footerRequester.requestFocus() }; true }
                                    } else {
                                        {
                                            val nextHasRight = listRows
                                                .filterIsInstance<GalleryListRow.PairRow>()
                                                .getOrNull(rIdx + 1)?.right != null
                                            val target = if (nextHasRight) cardRequesters[rIdx + 1][1] else cardRequesters[rIdx + 1][0]
                                            runCatching { target.requestFocus() }
                                            true
                                        }
                                    },
                                    onMoveLeft = {
                                        runCatching { leftReq.requestFocus() }
                                        true
                                    },
                                    onMoveRight = { true },
                                    onSelectStyle = onSelectStyle,
                                    onLongPressCard = onLongPressCard,
                                    onOpenQr = onOpenQr,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvWallpaper.GalleryEntryTile(
    context: Context,
    entry: GalleryGridEntry,
    currentStyle: String,
    ambientInt: Int,
    showRotationBadge: Boolean,
    inRotationPool: Boolean,
    refreshCounter: Int,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onMoveUp: () -> Boolean,
    onMoveDown: () -> Boolean,
    onMoveLeft: () -> Boolean,
    onMoveRight: () -> Boolean,
    onSelectStyle: (String) -> Unit,
    onLongPressCard: (String, CustomWallpaperItem?) -> Unit,
    onOpenQr: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (focused) 1.035f else 1f, label = "cardScale")
    val shape = RoundedCornerShape(13.dp)
    val accentCompose = MaterialTheme.colorScheme.primary

    var holdJob by remember { mutableStateOf<Job?>(null) }
    var longTriggered by remember { mutableStateOf(false) }

    fun handleShortAction() {
        when (entry) {
            is GalleryGridEntry.AddQrCard -> onOpenQr()
            is GalleryGridEntry.StyleCard -> onSelectStyle(entry.styleKey)
        }
    }

    fun handleLongAction() {
        if (entry is GalleryGridEntry.StyleCard) {
            onLongPressCard(entry.styleKey, entry.customItem)
        } else {
            onOpenQr()
        }
    }

    val isSelected = entry is GalleryGridEntry.StyleCard && entry.styleKey == currentStyle
    val borderWidth = when {
        focused -> 2.4.dp
        isSelected -> 1.8.dp
        else -> 1.dp
    }
    val borderColor = when {
        focused -> ComposeColor.White
        isSelected -> accentCompose
        else -> ComposeColor(0x2EFFFFFF)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .focusRequester(requester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .onPreviewKeyEvent { ev ->
                val isSelect = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                if (isSelect) {
                    when (ev.type) {
                        KeyEventType.KeyDown -> {
                            if (holdJob == null && !longTriggered) {
                                val timeout = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(380L, 580L)
                                holdJob = scope.launch {
                                    delay(timeout)
                                    longTriggered = true
                                    handleLongAction()
                                }
                            }
                            true
                        }
                        KeyEventType.KeyUp -> {
                            val wasLong = longTriggered
                            holdJob?.cancel()
                            holdJob = null
                            longTriggered = false
                            if (!wasLong) handleShortAction()
                            true
                        }
                        else -> true
                    }
                } else if (ev.type == KeyEventType.KeyDown) {
                    when (ev.key) {
                        Key.DirectionUp -> onMoveUp()
                        Key.DirectionDown -> onMoveDown()
                        Key.DirectionLeft -> onMoveLeft()
                        Key.DirectionRight -> onMoveRight()
                        else -> false
                    }
                } else {
                    false
                }
            }
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(ComposeColor(0xFF101018))
            .border(borderWidth, borderColor, shape)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = { handleShortAction() },
                onLongClick = { handleLongAction() },
            ),
    ) {
        when (entry) {
            is GalleryGridEntry.AddQrCard -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    accentCompose.copy(alpha = if (focused) 0.34f else 0.18f),
                                    ComposeColor(0xFF161522),
                                )
                            )
                        )
                        .padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (focused) ComposeColor.White else accentCompose.copy(alpha = 0.25f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_wifi),
                            contentDescription = null,
                            tint = if (focused) TvColors.onFocused else ComposeColor.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(
                        context.getString(R.string.tv_wallpaper_add_qr_card),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ComposeColor.White,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            is GalleryGridEntry.StyleCard -> {
                val thumb = remember(entry.styleKey, ambientInt, refreshCounter) {
                    getGalleryPreviewBitmap(context, entry.styleKey, ambientInt)
                }
                if (thumb != null && !thumb.isRecycled) {
                    Image(
                        bitmap = thumb.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Bottom legibility gradient + title
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(ComposeColor.Transparent, ComposeColor(0xDC08080E))
                            )
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Text(
                        styleLabel(context, entry.styleKey),
                        fontSize = 13.sp,
                        fontWeight = if (isSelected || focused) FontWeight.SemiBold else FontWeight.Medium,
                        color = ComposeColor.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Top-right active badge
                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(7.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(accentCompose)
                            .border(1.dp, ComposeColor.White, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_check),
                            contentDescription = null,
                            tint = ComposeColor.White,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }

                // Top-left rotation playlist badge when rotation is enabled or item is in pool
                if (entry.styleKey != STYLE_DEFAULT && (showRotationBadge || inRotationPool)) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(7.dp)
                            .size(19.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (inRotationPool) ComposeColor(0xE614141E) else ComposeColor(0x880C0C12))
                            .border(
                                1.dp,
                                if (inRotationPool) accentCompose else ComposeColor(0x55FFFFFF),
                                RoundedCornerShape(5.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (inRotationPool) {
                            Icon(
                                painter = painterResource(R.drawable.tv_ic_check),
                                contentDescription = null,
                                tint = accentCompose,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvWallpaper.RotationTabBody(
    context: Context,
    prefs: SharedPreferences,
    currentStyle: String,
    customItems: List<CustomWallpaperItem>,
    ambientInt: Int,
    rotInterval: Int,
    rotShuffle: Boolean,
    rotPool: Set<String>,
    refreshCounter: Int,
    tabRequester: FocusRequester,
    firstContentRequester: FocusRequester,
    footerRequester: FocusRequester,
    onTrackBodyRequester: (FocusRequester) -> Unit,
    onIntervalChanged: (Int) -> Unit,
    onShuffleChanged: (Boolean) -> Unit,
    onStepNextNow: () -> Unit,
    onTogglePool: (String) -> Unit,
    onSetFullPool: (Set<String>) -> Unit,
) {
    val intervalOptions = remember(context) {
        ROTATION_INTERVAL_VALUES.map { rotationIntervalLabel(context, it) }
    }
    val selectedIdx = ROTATION_INTERVAL_VALUES.indexOf(rotInterval).coerceAtLeast(0)
    val selectableKeys = remember(customItems) {
        BUILTIN_STYLES.filter { it != STYLE_DEFAULT } + customItems.map { it.styleKey }
    }
    val customMap = remember(customItems) { customItems.associateBy { it.styleKey } }
    val listState = rememberLazyListState()
    val lastItemRequester = remember { FocusRequester() }
    val accentCompose = MaterialTheme.colorScheme.primary

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .tvTopFade { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 },
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
    ) {
        item {
            SelectorRow(
                label = context.getString(R.string.tv_wallpaper_rotation_timer),
                options = intervalOptions,
                selected = selectedIdx,
                icon = R.drawable.tv_ic_timer,
                compact = true,
                modifier = Modifier
                    .tvPanelFirstRow(firstContentRequester) { tabRequester }
                    .onFocusChanged { if (it.isFocused) onTrackBodyRequester(firstContentRequester) },
            ) { idx ->
                val chosen = ROTATION_INTERVAL_VALUES.getOrElse(idx) { 0 }
                onIntervalChanged(chosen)
            }
        }

        item {
            FocusRow(
                compact = true,
                onClick = { onShuffleChanged(!rotShuffle) },
            ) { focused ->
                val textColor = if (focused) TvColors.onFocused else ComposeColor.White
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(R.drawable.tv_ic_swap),
                        contentDescription = null,
                        tint = if (focused) TvColors.onFocused else ComposeColor(0xD8FFFFFF),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(
                        context.getString(R.string.tv_wallpaper_rotation_shuffle),
                        fontSize = 15.sp,
                        color = textColor,
                        modifier = Modifier.weight(1f),
                    )
                    RadioDot(checked = rotShuffle, focused = focused)
                }
            }
        }

        if (selectableKeys.count { it in rotPool } >= 2) {
            item {
                ButtonRow(
                    label = context.getString(R.string.tv_wallpaper_rotation_next),
                    icon = R.drawable.tv_ic_refresh,
                    compact = true,
                    onClick = onStepNextNow,
                )
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val allChecked = selectableKeys.all { it in rotPool }
                Box(Modifier.weight(1f)) {
                    ButtonRow(
                        label = context.getString(
                            if (allChecked) R.string.tv_wallpaper_rotation_clear_all else R.string.tv_wallpaper_rotation_select_all
                        ),
                        icon = R.drawable.tv_ic_check,
                        compact = true,
                        onClick = {
                            onSetFullPool(if (allChecked) emptySet() else selectableKeys.toSet())
                        },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        items(selectableKeys.size) { i ->
            val key = selectableKeys[i]
            val checked = key in rotPool
            val isActiveNow = key == currentStyle
            val isLast = i == selectableKeys.lastIndex
            val thumb = remember(key, ambientInt, refreshCounter) {
                getGalleryPreviewBitmap(context, key, ambientInt)
            }

            FocusRow(
                compact = true,
                modifier = if (isLast) {
                    Modifier
                        .tvPanelLastRow(lastItemRequester, footerRequester)
                        .onFocusChanged { if (it.isFocused) onTrackBodyRequester(lastItemRequester) }
                } else {
                    Modifier
                },
                onClick = { onTogglePool(key) },
            ) { focused ->
                val textColor = if (focused) TvColors.onFocused else ComposeColor.White
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(width = 48.dp, height = 28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(ComposeColor(0xFF0E0E14))
                            .border(
                                1.dp,
                                if (isActiveNow) accentCompose else ComposeColor(0x38FFFFFF),
                                RoundedCornerShape(6.dp),
                            ),
                    ) {
                        if (thumb != null && !thumb.isRecycled) {
                            Image(
                                bitmap = thumb.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Spacer(Modifier.width(11.dp))
                    Text(
                        styleLabel(context, key) + if (customMap.containsKey(key)) "" else "",
                        fontSize = 15.sp,
                        fontWeight = if (checked || focused) FontWeight.SemiBold else FontWeight.Normal,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(
                                when {
                                    checked && focused -> TvColors.onFocused
                                    checked -> accentCompose
                                    else -> ComposeColor.Transparent
                                }
                            )
                            .border(
                                1.8.dp,
                                when {
                                    focused -> TvColors.onFocused
                                    checked -> accentCompose
                                    else -> ComposeColor(0x70FFFFFF)
                                },
                                RoundedCornerShape(5.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (checked) {
                            Icon(
                                painter = painterResource(R.drawable.tv_ic_check),
                                contentDescription = null,
                                tint = ComposeColor.White,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvWallpaper.AdjustmentsTabBody(
    context: Context,
    currentStyle: String,
    ambientInt: Int,
    currentVis: Int,
    currentBlur: Int,
    currentCardOpacity: Int,
    currentTint: Int,
    customCount: Int,
    tabRequester: FocusRequester,
    firstContentRequester: FocusRequester,
    footerRequester: FocusRequester,
    onTrackBodyRequester: (FocusRequester) -> Unit,
    onVisChanged: (Int) -> Unit,
    onBlurChanged: (Int) -> Unit,
    onCardOpacityChanged: (Int) -> Unit,
    onTintChanged: (Int) -> Unit,
    onDeleteAllCustom: () -> Unit,
) {
    val listState = rememberLazyListState()
    val lastItemRequester = remember { FocusRequester() }
    val hasWallpaper = currentStyle != STYLE_DEFAULT
    val isCustom = isCustomStyleKey(currentStyle)
    val tintOptions = remember(context) {
        listOf(
            customTintLabel(context, TINT_OFF),
            customTintLabel(context, TINT_SUBTLE),
            customTintLabel(context, TINT_FULL),
        )
    }
    var previewBmp by remember(currentStyle, ambientInt, currentVis, currentTint) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(currentStyle, ambientInt, currentVis, currentTint) {
        previewBmp = if (hasWallpaper) {
            withContext(Dispatchers.Default) {
                getGalleryPreviewBitmap(
                    context = context,
                    styleKey = currentStyle,
                    accentColor = ambientInt,
                    tintMode = if (isCustom) currentTint else TINT_OFF,
                    visibilityPct = if (isCustom) currentVis else 100,
                )
            }
        } else {
            null
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .tvTopFade { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 },
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
    ) {
        item {
            SliderRow(
                label = context.getString(R.string.tv_wallpaper_visibility),
                value = currentVis,
                range = 10..100,
                step = 5,
                icon = R.drawable.tv_ic_oled,
                compact = true,
                valueText = { "$it%" },
                modifier = Modifier
                    .tvPanelFirstRow(firstContentRequester) { tabRequester }
                    .onFocusChanged { if (it.isFocused) onTrackBodyRequester(firstContentRequester) },
                onChange = onVisChanged,
            )
        }
        item {
            SliderRow(
                label = context.getString(R.string.tv_wallpaper_blur),
                value = currentBlur,
                range = 0..100,
                step = 5,
                icon = R.drawable.tv_ic_tune,
                compact = true,
                valueText = { "$it%" },
                modifier = if (!hasWallpaper && customCount == 0) {
                    Modifier
                        .tvPanelLastRow(lastItemRequester, footerRequester)
                        .onFocusChanged { if (it.isFocused) onTrackBodyRequester(lastItemRequester) }
                } else {
                    Modifier
                },
                onChange = onBlurChanged,
            )
        }
        if (isCustom) {
            item {
                SelectorRow(
                    label = context.getString(R.string.tv_wallpaper_custom_tint),
                    options = tintOptions,
                    selected = currentTint.coerceIn(TINT_OFF, TINT_FULL),
                    icon = R.drawable.tv_ic_palette,
                    compact = true,
                ) { idx ->
                    onTintChanged(idx.coerceIn(TINT_OFF, TINT_FULL))
                }
            }
        }
        if (hasWallpaper) {
            item {
                SliderRow(
                    label = context.getString(R.string.tv_wallpaper_card_opacity),
                    value = currentCardOpacity,
                    range = MIN_CARD_OPACITY..MAX_CARD_OPACITY,
                    step = 5,
                    icon = R.drawable.tv_ic_opacity,
                    compact = true,
                    valueText = { "$it%" },
                    modifier = if (customCount == 0) {
                        Modifier
                            .tvPanelLastRow(lastItemRequester, footerRequester)
                            .onFocusChanged { if (it.isFocused) onTrackBodyRequester(lastItemRequester) }
                    } else {
                        Modifier
                    },
                    onChange = onCardOpacityChanged,
                )
            }
            item {
                // Compact live preview of smoked-glass card & pill translucency over the active wallpaper
                val previewShape = RoundedCornerShape(12.dp)
                val cardAlpha = currentCardOpacity / 100f
                val pillAlpha = (currentCardOpacity * 0.56f).roundToInt().coerceIn(24, 54) / 100f
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 6.dp)
                        .height(66.dp)
                        .clip(previewShape)
                        .background(ComposeColor(0xFF000000))
                        .border(1.dp, ComposeColor(0x26FFFFFF), previewShape),
                ) {
                    previewBmp?.takeIf { !it.isRecycled }?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val miniCardShape = RoundedCornerShape(10.dp)
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(miniCardShape)
                                .background(ComposeColor(0xFF0B0C10).copy(alpha = cardAlpha))
                                .background(cardGlassSheenBrush)
                                .border(1.dp, cardGlassRimBrush, miniCardShape)
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(ComposeColor(ambientInt).copy(alpha = 0.85f)),
                            )
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = context.getString(R.string.tv_wallpaper_card_opacity),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ComposeColor.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "$currentCardOpacity%",
                                    fontSize = 10.sp,
                                    color = TvColors.secondaryText,
                                    maxLines = 1,
                                )
                            }
                        }
                        val miniPillShape = RoundedCornerShape(18.dp)
                        Box(
                            modifier = Modifier
                                .clip(miniPillShape)
                                .background(ComposeColor(0xFF0B0C10).copy(alpha = pillAlpha))
                                .border(1.dp, ComposeColor(0x33FFFFFF), miniPillShape)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = context.getString(R.string.refresh),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ComposeColor.White,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        if (customCount > 0) {
            item {
                ButtonRow(
                    label = context.getString(R.string.tv_wallpaper_delete_all_custom, customCount),
                    icon = R.drawable.tv_ic_delete,
                    compact = true,
                    modifier = Modifier
                        .tvPanelLastRow(lastItemRequester, footerRequester)
                        .onFocusChanged { if (it.isFocused) onTrackBodyRequester(lastItemRequester) },
                    onClick = onDeleteAllCustom,
                )
            }
        }
    }
}

