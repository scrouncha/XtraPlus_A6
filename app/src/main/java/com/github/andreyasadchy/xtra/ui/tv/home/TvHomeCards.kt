package com.github.andreyasadchy.xtra.ui.tv.home

import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import android.view.TextureView
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import coil3.request.ImageRequest
import coil3.request.transformations
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.github.andreyasadchy.xtra.ui.tv.tvHorizontalFade
import com.github.andreyasadchy.xtra.ui.tv.tvTopFade
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.tv.TvColors

// TV Home reusable card & media row composables (split from TvHomeScreen.kt)

/** Focused card: the frame, and a real growth while its preview plays (the other cards move to make room). */
@Composable
internal fun FocusCard(
    width: Dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onFocus: (Boolean) -> Unit = {},
    /** The preview of the card plays: it grows, its row gets taller and the next cards slide away. */
    grown: () -> Boolean = { false },
    /** Growth of a card with its preview: less with few big cards a row. */
    growth: Float = 1f,
    content: @Composable (focused: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val signals = LocalHomeCardSignals.current
    // the growth of the card can be turned off in the Xtra TV settings
    val zoom = signals.cardZoom()
    val canZoom = zoom && growth > 1f
    val sizeModifier = if (canZoom) {
        val big = focused && grown()
        val animatedWidth by androidx.compose.animation.core.animateDpAsState(
            if (big) width * growth else width,
            animationSpec = androidx.compose.animation.core.tween(320, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            label = "width"
        )
        // once grown, the whole card is brought on screen (it may go past the right edge)
        val bringIntoView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
        LaunchedEffect(big) {
            if (big) {
                kotlinx.coroutines.delay(340)
                bringIntoView.bringIntoView()
            }
        }
        Modifier
            .width(animatedWidth)
            .bringIntoViewRequester(bringIntoView)
    } else {
        Modifier.width(width)
    }
    var longPressed by remember { mutableStateOf(false) }
    val focusToken = remember { Any() }
    val miniPlayerListening = com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.isListening
    val coordsRef = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    if (focused && miniPlayerListening) {
        val verticalScrolling = signals.isVerticalScrolling()
        LaunchedEffect(verticalScrolling) {
            if (!verticalScrolling) {
                coordsRef[0]?.let { coords ->
                    com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.reportCoordinates(focusToken, coords)
                }
            }
        }
    }
    var wasFocused by remember { mutableStateOf(false) }
    val currentOnFocus by androidx.compose.runtime.rememberUpdatedState(onFocus)
    LaunchedEffect(focused) {
        if (focused) {
            wasFocused = true
            currentOnFocus(true)
        } else {
            coordsRef[0] = null
            com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.clearCard(focusToken)
            if (wasFocused) {
                wasFocused = false
                currentOnFocus(false)
            }
        }
    }
    DisposableEffect(focusToken) {
        onDispose {
            com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.clearCard(focusToken)
            if (wasFocused) {
                wasFocused = false
                currentOnFocus(false)
            }
        }
    }
    Column(
        modifier
            .then(sizeModifier)
            .then(
                if (focused && miniPlayerListening) {
                    Modifier.onGloballyPositioned { coords ->
                        coordsRef[0] = coords
                        if (!signals.isVerticalScrolling()) {
                            com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.reportCoordinates(focusToken, coords)
                        }
                    }
                } else {
                    Modifier
                }
            )
            .onPreviewKeyEvent { event ->
                // OK held down: actions of the card
                val isSelect = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                if (!isSelect || onLongClick == null) return@onPreviewKeyEvent false
                when {
                    event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 1 -> {
                        longPressed = true
                        onLongClick()
                        true
                    }
                    event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount > 1 -> true
                    event.type == KeyEventType.KeyUp && longPressed -> {
                        longPressed = false
                        true
                    }
                    else -> false
                }
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    ) {
        content(focused)
    }
}

/**
 * Lightweight, zero-blur smoked-glass dark capsule enclosing both the media thumbnail and its text metadata below,
 * ensuring crisp legibility over bright wallpapers with zero extra GPU offscreen layers.
 */
private val CardCapsuleShape12 = RoundedCornerShape(12.dp)
private val CardTopCornersShape12 = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
private val CardBadgeShape5 = RoundedCornerShape(5.dp)
private val CardBadgeShape2 = RoundedCornerShape(2.dp)
private val SeeAllShape14 = RoundedCornerShape(14.dp)
private val StreamBottomScrimBrush = androidx.compose.ui.graphics.Brush.verticalGradient(
    listOf(Color.Transparent, Color(0x80000000))
)
private val SeeAllFocusedBrush = androidx.compose.ui.graphics.Brush.verticalGradient(
    listOf(TvColors.focused, Color(0xFFE6E5EE))
)

@Composable
internal fun HomeCardCapsule(
    focused: Boolean,
    cornerRadius: Dp = 12.dp,
    activeVideoPreview: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val context = LocalContext.current
    val hasWallpaper = com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.isActiveReactive(context)
    val surfaceColor = com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.cardSurfaceColor(
        context = context,
        focused = focused,
        defaultColor = Color(0xE013121C),
        defaultFocusedColor = Color(0xEB1A1927),
    )
    val shape = if (cornerRadius == 12.dp) CardCapsuleShape12 else remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val borderMod = when {
        focused -> Modifier.border(width = 2.6.dp, color = Color.White, shape = shape)
        hasWallpaper -> Modifier.border(
            width = 1.dp,
            brush = com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.cardGlassRimBrush,
            shape = shape,
        )
        else -> Modifier.border(width = 1.dp, color = Color(0x26FFFFFF), shape = shape)
    }
    // Avoid wrapping an active AndroidView(TextureView) inside Compose's .clip(shape), which forces
    // an offscreen GPU render pass on every video frame on Mali-450 / Android 8-9 TV boxes (e.g. Mi Box 3).
    // Instead, paint the rounded background directly and clip the TextureView natively via ViewOutlineProvider.
    val baseModifier = if (activeVideoPreview) {
        Modifier
            .fillMaxWidth()
            .tvCardFocusGlow(focused, MaterialTheme.colorScheme.primary, cornerRadius = cornerRadius)
            .background(surfaceColor, shape)
            .then(borderMod)
    } else {
        Modifier
            .fillMaxWidth()
            .tvCardFocusGlow(focused, MaterialTheme.colorScheme.primary, cornerRadius = cornerRadius)
            .clip(shape)
            .background(surfaceColor)
            .then(
                if (hasWallpaper && !focused) {
                    Modifier.background(com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.cardGlassSheenBrush)
                } else {
                    Modifier
                }
            )
            .then(borderMod)
    }
    Column(
        modifier = baseModifier,
        content = content,
    )
}

/** The title of the focused card scrolls slowly when it is too long, after a second (not while going through a row). */
@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.titleMarquee(): Modifier = this
    .graphicsLayer()
    .basicMarquee(
        iterations = Int.MAX_VALUE,
        initialDelayMillis = 1000,
        repeatDelayMillis = 1500,
        velocity = 40.dp,
    )

@Composable
internal fun StreamCard(
    width: Dp,
    stream: Stream,
    previewLogin: () -> String?,
    previewPlayer: () -> ExoPlayer?,
    actions: TvHomeActions,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit = { actions.showActions(stream) },
) {
    // many cards a row: smaller texts, the count alone in the badge
    val small = width < 230.dp
    val signals = LocalHomeCardSignals.current
    val cardOwner = remember { Any() }
    val previewTextureRef = remember { arrayOfNulls<TextureView>(1) }
    // only the card that shows the preview recomposes when the preview changes
    val previewing by remember(stream.channelLogin) { derivedStateOf { stream.channelLogin != null && previewLogin() == stream.channelLogin } }
    FocusCard(
        width = width,
        modifier = modifier,
        onClick = {
            // Capture the live preview frame only when actually opening the stream (never on every D-pad focus change)
            previewTextureRef[0]?.let { tv ->
                com.github.andreyasadchy.xtra.ui.tv.TvPreviewFrames.capture(stream.channelLogin, tv)
            }
            onClick()
        },
        onLongClick = onLongClick,
        onFocus = { isFocused ->
            actions.onStreamCardFocus?.invoke(cardOwner, stream, isFocused)
                ?: if (isFocused) actions.onStreamFocused(stream) else actions.onStreamUnfocused(stream)
        },
        grown = { previewing && previewPlayer() != null },
        // 2 cards a row: already big, they do not grow; 3: half bigger, 4 and more: twice as big
        growth = when (actions.cardsPerRow.coerceIn(2, 6)) {
            2 -> 1f
            3 -> 1.5f
            else -> 2f
        },
    ) { focused ->
        val resumeTick = actions.resumeTick()
        LaunchedEffect(focused, stream.channelLogin, resumeTick) {
            if (focused && previewLogin() != stream.channelLogin) {
                actions.onStreamCardFocus?.invoke(cardOwner, stream, true) ?: actions.onStreamFocused(stream)
            }
        }
        val player = previewPlayer()
        val activePreview = previewing && player != null && focused
        HomeCardCapsule(focused = focused, activeVideoPreview = activePreview) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF222129), if (activePreview) CardTopCornersShape12 else androidx.compose.ui.graphics.RectangleShape)
            ) {
                AsyncImage(
                    // smaller thumbnails than the 1280x720 of the lists, the cards are small
                    // the minute is in the address (TvThumbnails): the newest thumbnail of Twitch, loaded again each minute
                    model = rememberSizedImageRequest(
                        com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.picture(stream, stream.thumbnail?.replace("1280x720", "640x360")),
                        480,
                        270,
                    ),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = if (activePreview) Modifier.fillMaxSize().clip(CardTopCornersShape12) else Modifier.fillMaxSize()
                )
                if (activePreview) {
                    val cornerRadiusPx = with(LocalDensity.current) { 12.dp.roundToPx() }
                    AndroidView(
                        factory = { context ->
                            TextureView(context).apply {
                                isFocusable = false
                                isFocusableInTouchMode = false
                                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                outlineProvider = object : android.view.ViewOutlineProvider() {
                                    override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                                        // Extend bottom by cornerRadiusPx so only the top two corners are rounded natively
                                        outline.setRoundRect(0, 0, view.width, view.height + cornerRadiusPx, cornerRadiusPx.toFloat())
                                    }
                                }
                                clipToOutline = true
                                previewTextureRef[0] = this
                            }
                        },
                        update = {
                            previewTextureRef[0] = it
                            if (it.tag !== player) {
                                it.tag = player
                                player.setVideoTextureView(it)
                            }
                        },
                        onRelease = {
                            if (previewTextureRef[0] === it) {
                                previewTextureRef[0] = null
                            }
                            it.tag = null
                            runCatching { player.clearVideoTextureView(it) }
                        },
                        modifier = Modifier
                            .focusProperties { canFocus = false }
                            .fillMaxSize()
                    )
                }
                val playbackContext = LocalContext.current
                // top-left: red "LIVE" (+ optional Playing / PiP pill right next to it)
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier
                            .clip(CardBadgeShape5)
                            .background(Color(0xFFE91916))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(6.dp).background(Color.White, CircleShape))
                        Spacer(Modifier.width(4.dp))
                        Text("LIVE", fontSize = if (small) 10.sp else 11.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                    }
                    signals.playbackBadge(playbackContext, stream.channelLogin)?.let { badge ->
                        Spacer(Modifier.width(5.dp))
                        PlaybackBadgePill(
                            badge = badge,
                            small = small,
                        )
                    }
                }
                // dark gradient at the bottom of the picture
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(36.dp)
                        .background(StreamBottomScrimBrush)
                )
                // viewer count with eye icon at the bottom left (matching mobile cards)
                stream.viewerCount?.let { count ->
                    Row(
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp)
                            .clip(CardBadgeShape5)
                            .background(Color(0xB3000000))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(painterResource(R.drawable.tv_ic_eye), contentDescription = null, tint = Color.White, modifier = Modifier.size(if (small) 11.dp else 12.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(actions.formatCount(count), fontSize = if (small) 10.sp else 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
                    }
                }
                // how long the stream is live, at the bottom right
                actions.uptime(stream)?.let { uptime ->
                    Text(
                        uptime,
                        fontSize = if (small) 10.sp else 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .clip(CardBadgeShape5)
                            .background(Color(0xB3000000))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                // optional stream language badge at the top right (disabled by default)
                if (LocalHomeCardSignals.current.showStreamLanguage) {
                    stream.displayLanguageCode?.let { langCode ->
                        val flagSpec = com.github.andreyasadchy.xtra.ui.common.StreamLanguageBadge.flagSpec(langCode)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                                .clip(CardBadgeShape5)
                                .background(Color(0xBC000000))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            if (flagSpec != null) {
                                val flagW = if (small) 12.dp else 14.dp
                                val flagH = if (small) 8.5.dp else 10.dp
                                Box(
                                    modifier = Modifier
                                        .size(width = flagW, height = flagH)
                                        .clip(CardBadgeShape2)
                                        .border(0.5.dp, Color(0x38FFFFFF), CardBadgeShape2),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    when (flagSpec) {
                                        is com.github.andreyasadchy.xtra.ui.common.StreamLanguageBadge.FlagSpec.Vertical -> {
                                            Row(Modifier.fillMaxSize()) {
                                                flagSpec.colors.forEach { argb ->
                                                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(argb)))
                                                }
                                            }
                                        }
                                        is com.github.andreyasadchy.xtra.ui.common.StreamLanguageBadge.FlagSpec.Horizontal -> {
                                            Column(Modifier.fillMaxSize()) {
                                                flagSpec.colors.forEach { argb ->
                                                    Box(Modifier.weight(1f).fillMaxWidth().background(Color(argb)))
                                                }
                                            }
                                        }
                                        is com.github.andreyasadchy.xtra.ui.common.StreamLanguageBadge.FlagSpec.Dot -> {
                                            Box(
                                                modifier = Modifier.fillMaxSize().background(Color(flagSpec.bgColor)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(if (small) 4.5.dp else 5.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(flagSpec.dotColor)),
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                langCode,
                                fontSize = if (small) 10.sp else 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (small) 9.dp else 11.dp, vertical = if (small) 8.dp else 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = rememberSizedImageRequest(stream.channelImage, 96, 96),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(if (small) 26.dp else 32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF26252C))
                )
                Spacer(Modifier.width(if (small) 8.dp else 10.dp))
                Column(Modifier.weight(1f)) {
                    // a star before the name of a favorite channel
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (signals.isFavorite(stream.channelLogin)) {
                            Icon(
                                painterResource(R.drawable.tv_ic_star),
                                contentDescription = null,
                                tint = Color(0xFFFACC15),
                                modifier = Modifier.size(if (small) 13.dp else 16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            stream.channelName ?: stream.channelLogin ?: "",
                            fontSize = if (small) 13.sp else 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        CoStreamCountPill(stream = stream, small = small)
                    }
                    // the whole title scrolls on the focused card when it is longer than the card
                    Text(
                        stream.title?.trim() ?: "",
                        fontSize = if (small) 11.sp else 13.sp,
                        color = TvColors.secondaryText,
                        maxLines = 1,
                        overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                        modifier = if (focused) Modifier.titleMarquee() else Modifier,
                    )
                    if (!stream.gameName.isNullOrBlank()) {
                        Text(
                            stream.gameName ?: "",
                            fontSize = if (small) 11.sp else 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                            modifier = if (focused) Modifier.titleMarquee() else Modifier,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CoStreamCountPill(
    stream: Stream,
    hero: Boolean = false,
    small: Boolean = false,
) {
    val context = LocalContext.current
    val signals = LocalHomeCardSignals.current
    LaunchedEffect(stream.channelId, stream.channelLogin) {
        if (signals.isVerticalScrolling()) {
            kotlinx.coroutines.delay(180L)
        }
        com.github.andreyasadchy.xtra.ui.tv.TvCoStreamCache.enqueue(context, stream)
    }
    val count = signals.coStreamCount(stream.channelId, stream.channelLogin)
    if (count > 0) {
        Spacer(Modifier.width(if (hero) 10.dp else 5.dp))
        val corner = RoundedCornerShape(if (hero) 7.dp else 5.dp)
        Text(
            text = "+$count",
            fontSize = when {
                hero -> 14.sp
                small -> 10.sp
                else -> 11.sp
            },
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier
                .clip(corner)
                .background(Color(0x33FFFFFF))
                .border(1.dp, Color(0x55FFFFFF), corner)
                .padding(
                    horizontal = if (hero) 8.dp else 5.dp,
                    vertical = if (hero) 3.dp else 1.dp,
                ),
        )
    }
}

/** One statistic of the card: icon, value, label. */
class TvHomeStat(val icon: Int, val value: String, val label: String)

class TvHomeStats(val title: String, val subtitle: String?, val items: List<TvHomeStat>)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ResumeRow(
    row: TvHomeRow<com.github.andreyasadchy.xtra.ui.tv.TvResumeHistory.Item>,
    actions: TvHomeActions,
    firstRequester: FocusRequester?,
    startInset: Dp = 0.dp,
    endInset: Dp = 0.dp,
    state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    cardModifier: (Int, String) -> Modifier = { _, _ -> Modifier },
    onCardSelected: (Int, String) -> Unit = { _, _ -> },
) {
    Column {
        RowTitle(row.title, row.icon, startPadding = startInset + 12.dp)
        val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
        val count = actions.cardsPerRow.coerceIn(2, 6)
        val cardWidth = (screenWidth - 24.dp - 16.dp * count) / (count + 0.25f)
        CompositionLocalProvider(LocalBringIntoViewSpec provides PivotSpec) {
            LazyRow(
                state = state,
                modifier = Modifier
                    .fillMaxWidth()
                    .tvHorizontalFade(
                        startWidth = 56.dp,
                        endWidth = 56.dp,
                        scrolledStart = { state.canScrollBackward },
                        scrolledEnd = { state.canScrollForward },
                    )
                    .focusRestorer(),
                contentPadding = PaddingValues(start = startInset + 12.dp, end = endInset + 12.dp, top = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(row.items, key = { _, item -> item.id }, contentType = { _, _ -> "resume" }) { index, item ->
                    ResumeCard(
                        width = cardWidth,
                        item = item,
                        actions = actions,
                        modifier = Modifier.leftEdge(index, actions.openMenu).then(if (index == 0 && firstRequester != null) Modifier.focusRequester(firstRequester) else Modifier).then(cardModifier(index, item.id))
                            .onFocusChanged { if (it.hasFocus) actions.onPictureFocused(item) },
                        onSelected = { onCardSelected(index, item.id) },
                    )
                }
            }
        }
    }
}

/** Latest videos of the followed channels. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VideoRow(
    row: TvHomeRow<com.github.andreyasadchy.xtra.model.ui.Video>,
    actions: TvHomeActions,
    firstRequester: FocusRequester?,
    startInset: Dp = 0.dp,
    endInset: Dp = 0.dp,
    state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    cardModifier: (Int, String) -> Modifier = { _, _ -> Modifier },
    onCardSelected: (Int, String) -> Unit = { _, _ -> },
) {
    Column {
        RowTitle(row.title, row.icon, startPadding = startInset + 12.dp)
        val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
        val count = actions.cardsPerRow.coerceIn(2, 6)
        val cardWidth = (screenWidth - 24.dp - 16.dp * count) / (count + 0.25f)
        CompositionLocalProvider(LocalBringIntoViewSpec provides PivotSpec) {
            LazyRow(
                state = state,
                modifier = Modifier
                    .fillMaxWidth()
                    .tvHorizontalFade(
                        startWidth = 56.dp,
                        endWidth = 56.dp,
                        scrolledStart = { state.canScrollBackward },
                        scrolledEnd = { state.canScrollForward },
                    )
                    .focusRestorer(),
                contentPadding = PaddingValues(start = startInset + 12.dp, end = endInset + 12.dp, top = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(row.items, key = { index, item -> item.id ?: "video$index" }, contentType = { _, _ -> "video" }) { index, item ->
                    val itemKey = item.id ?: "video$index"
                    FollowedVideoCard(
                        width = cardWidth,
                        video = item,
                        actions = actions,
                        modifier = Modifier.leftEdge(index, actions.openMenu).then(if (index == 0 && firstRequester != null) Modifier.focusRequester(firstRequester) else Modifier).then(cardModifier(index, itemKey))
                            .onFocusChanged { if (it.hasFocus) actions.onPictureFocused(item) },
                        onSelected = { onCardSelected(index, itemKey) },
                    )
                }
                if (row.seeAllId != 0 || row.onSeeAll != null) {
                    item(key = "seeAll", contentType = "see_all") {
                        val seeAllIndex = row.items.size
                        val metaExtra = if (cardWidth < 230.dp) 58.dp else 66.dp
                        SeeAllCard(width = 124.dp, height = cardWidth * (9f / 16f) + metaExtra, modifier = cardModifier(seeAllIndex, "seeAll")) {
                            onCardSelected(seeAllIndex, "seeAll")
                            row.onSeeAll?.invoke() ?: actions.seeAll(row.seeAllId)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberSizedImageRequest(data: Any?, width: Int, height: Int): Any? {
    if (data == null) return null
    val ctx = LocalContext.current
    return remember(ctx, data, width, height) {
        ImageRequest.Builder(ctx)
            .data(data)
            .size(width, height)
            .build()
    }
}

@Composable
internal fun rememberBlurredImageRequest(url: String): ImageRequest {
    val ctx = LocalContext.current
    return remember(ctx, url) {
        ImageRequest.Builder(ctx)
            .data(url)
            .transformations(com.github.andreyasadchy.xtra.ui.view.TvCards.BlurTransformation)
            .build()
    }
}

/**
 * The picture of a video; a video without one yet (Twitch gives a "?" while it records or is processed): the avatar of
 * the streamer in the middle, over a blurred copy of it.
 */
@Composable
internal fun androidx.compose.foundation.layout.BoxScope.VideoThumbnail(thumbnail: String?, channelImage: String?) {
    if (!com.github.andreyasadchy.xtra.ui.tv.TvVideoThumbnail.isMissing(thumbnail)) {
        AsyncImage(
            model = rememberSizedImageRequest(thumbnail, 480, 270),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        return
    }
    if (channelImage != null) {
        AsyncImage(
            model = rememberBlurredImageRequest(channelImage),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.55f }
        )
    }
    Box(Modifier.fillMaxSize().background(Color(0x59000000)))
    if (channelImage != null) {
        AsyncImage(
            model = rememberSizedImageRequest(channelImage, 128, 128),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.align(Alignment.Center).fillMaxHeight(0.5f).aspectRatio(1f).clip(CircleShape)
        )
    } else {
        Icon(
            painterResource(R.drawable.tv_ic_video_library),
            contentDescription = null,
            tint = Color(0x99FFFFFF),
            modifier = Modifier.align(Alignment.Center).size(40.dp)
        )
    }
}

/** Watch progress bar inset from the bottom edge with rounded corners so it stays visible inside the focus border. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.VideoProgressBar(progress: Float) {
    Box(
        Modifier
            .align(Alignment.BottomStart)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color(0x66FFFFFF))
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary)
        )
    }
}

@Composable
private fun FollowedVideoCard(
    width: Dp,
    video: com.github.andreyasadchy.xtra.model.ui.Video,
    actions: TvHomeActions,
    modifier: Modifier,
    onSelected: () -> Unit = {},
) {
    val small = width < 230.dp
    val positionMs = actions.videoPosition(video)
    val context = LocalContext.current
    val subOnlyRev by com.github.andreyasadchy.xtra.ui.tv.TvSubOnlyVodCache.revision.collectAsState()
    LaunchedEffect(video.id) {
        if (!video.subOnly && !com.github.andreyasadchy.xtra.ui.tv.TvSubOnlyVodCache.isKnown(video.id)) {
            com.github.andreyasadchy.xtra.ui.tv.TvSubOnlyVodCache.enqueue(context, video.id)
        }
    }
    val isSubOnly = remember(video.id, video.subOnly, subOnlyRev) {
        video.subOnly || com.github.andreyasadchy.xtra.ui.tv.TvSubOnlyVodCache.isSubOnly(video.id)
    }
    FocusCard(
        width = width,
        modifier = modifier,
        onClick = {
            onSelected()
            actions.openFollowedVideo(video)
        },
        onLongClick = {
            onSelected()
            actions.showFollowedVideoActions(video)
        },
    ) { focused ->
        HomeCardCapsule(focused = focused) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF222129))
            ) {
                VideoThumbnail(video.thumbnail, video.channelImage)
                if (isSubOnly) {
                    Text(
                        "★ SUB",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFE9DCFF),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xD9241838))
                            .border(1.dp, Color(0x88A970FF), RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                val seconds = video.durationSeconds ?: 0
                if (seconds > 0) {
                    Text(
                        actions.formatVideoDuration(seconds),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xCC000000))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    val durationMs = seconds * 1000L
                    if (positionMs != null && positionMs > 0L) {
                        VideoProgressBar(positionMs.toFloat() / durationMs)
                    }
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (small) 9.dp else 11.dp, vertical = if (small) 8.dp else 9.dp)
            ) {
                Text(
                    video.title.orEmpty(),
                    fontSize = if (small) 13.sp else 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = if (focused) Modifier.titleMarquee() else Modifier,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(video.channelName, video.gameName?.takeIf { it.isNotBlank() }).joinToString(" · "),
                    fontSize = if (small) 11.5.sp else 13.sp,
                    color = Color.White.copy(alpha = 0.74f),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ResumeCard(
    width: Dp,
    item: com.github.andreyasadchy.xtra.ui.tv.TvResumeHistory.Item,
    actions: TvHomeActions,
    modifier: Modifier,
    onSelected: () -> Unit = {},
) {
    val small = width < 230.dp
    val context = LocalContext.current
    val subOnlyRev by com.github.andreyasadchy.xtra.ui.tv.TvSubOnlyVodCache.revision.collectAsState()
    LaunchedEffect(item.id) {
        if (!item.subOnly && !com.github.andreyasadchy.xtra.ui.tv.TvSubOnlyVodCache.isKnown(item.id)) {
            com.github.andreyasadchy.xtra.ui.tv.TvSubOnlyVodCache.enqueue(context, item.id)
        }
    }
    val isSubOnly = remember(item.id, item.subOnly, subOnlyRev) {
        item.subOnly || com.github.andreyasadchy.xtra.ui.tv.TvSubOnlyVodCache.isSubOnly(item.id)
    }
    FocusCard(
        width = width,
        modifier = modifier,
        onClick = {
            onSelected()
            actions.openVideo(item)
        },
        onLongClick = {
            onSelected()
            actions.showVideoActions(item)
        },
    ) { focused ->
        HomeCardCapsule(focused = focused) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF222129))
            ) {
                VideoThumbnail(item.thumbnail, item.channelImage)
                if (isSubOnly) {
                    Text(
                        "★ SUB",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFE9DCFF),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xD9241838))
                            .border(1.dp, Color(0x88A970FF), RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                // time left, like the cards of Google TV
                val durationMs = (item.durationSeconds ?: 0) * 1000L
                if (durationMs > 0) {
                    Text(
                        actions.formatDuration((durationMs - item.positionMs).coerceAtLeast(0)),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xB3000000))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    VideoProgressBar(item.positionMs.toFloat() / durationMs)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (small) 9.dp else 11.dp, vertical = if (small) 8.dp else 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = rememberSizedImageRequest(item.channelImage, 96, 96),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(if (small) 26.dp else 32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF26252C))
                )
                Spacer(Modifier.width(if (small) 8.dp else 10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.title?.trim() ?: "",
                        fontSize = if (small) 13.sp else 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                        modifier = if (focused) Modifier.titleMarquee() else Modifier,
                    )
                    Text(item.channelName ?: item.channelLogin ?: "", fontSize = if (small) 11.sp else 13.sp, color = TvColors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!item.gameName.isNullOrBlank()) {
                        Text(
                            item.gameName,
                            fontSize = if (small) 11.sp else 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                            modifier = if (focused) Modifier.titleMarquee() else Modifier,
                        )
                    }
                }
            }
        }
    }
}

/** Card of statistics: the D-pad stops on it as a whole, it has no action. */
@Composable
internal fun StatsCard(
    stats: TvHomeStats,
    actions: TvHomeActions,
    startInset: Dp = 0.dp,
    endInset: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusToken = remember { Any() }
    val signals = LocalHomeCardSignals.current
    val miniPlayerListening = com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.isListening
    val coordsRef = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    if (focused && miniPlayerListening) {
        val verticalScrolling = signals.isVerticalScrolling()
        LaunchedEffect(verticalScrolling) {
            if (!verticalScrolling) {
                coordsRef[0]?.let { coords ->
                    com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.reportCoordinates(focusToken, coords)
                }
            }
        }
    }
    LaunchedEffect(focused) {
        if (!focused) {
            coordsRef[0] = null
            com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.clearCard(focusToken)
        }
    }
    DisposableEffect(focusToken) {
        onDispose { com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.clearCard(focusToken) }
    }
    val context = LocalContext.current
    val hasWallpaper = com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.isActiveReactive(context)
    val cardShape = RoundedCornerShape(16.dp)
    val accent = MaterialTheme.colorScheme.primary
    val statsBgBrush = if (hasWallpaper) {
        val baseSurface = com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.cardSurfaceColor(
            context = context,
            focused = focused,
            defaultColor = Color(0xE313121C),
            defaultFocusedColor = Color(0xE613121C),
        )
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(
                androidx.compose.ui.graphics.lerp(baseSurface, accent.copy(alpha = baseSurface.alpha), if (focused) 0.30f else 0.18f),
                baseSurface,
            )
        )
    } else {
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(
                androidx.compose.ui.graphics.lerp(Color(0xE613121C), accent, if (focused) 0.30f else 0.18f),
                Color(0xE313121C),
            )
        )
    }
    Column(Modifier.padding(start = startInset + 12.dp, end = endInset + 12.dp, top = 8.dp, bottom = 8.dp)) {
        RowTitle(stats.title, R.drawable.tv_ic_bar_chart)
        Spacer(Modifier.height(4.dp))
        Column(
            modifier
                .fillMaxWidth()
                .then(
                    if (focused && miniPlayerListening) {
                        Modifier.onGloballyPositioned { coords ->
                            coordsRef[0] = coords
                            if (!signals.isVerticalScrolling()) {
                                com.github.andreyasadchy.xtra.ui.tv.TvMiniPlayerFocus.reportCoordinates(focusToken, coords)
                            }
                        }
                    } else {
                        Modifier
                    }
                )
                .leftEdge(0, actions.openMenu)
                .tvCardFocusGlow(focused, accent, cornerRadius = 16.dp)
                .clip(cardShape)
                .background(statsBgBrush)
                .then(
                    when {
                        focused -> Modifier.border(2.4.dp, Color.White, cardShape)
                        hasWallpaper -> Modifier.border(1.dp, com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.cardGlassRimBrush, cardShape)
                        else -> Modifier.border(1.dp, Color(0x26FFFFFF), cardShape)
                    }
                )
                // OK: the page of the statistics in detail
                .clickable(interactionSource = interaction, indication = null) { actions.openStats() }
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                stats.items.forEach { stat ->
                    val tileShape = RoundedCornerShape(12.dp)
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(tileShape)
                            .background(Color(0x47000000))
                            .border(1.dp, Color(0x1CFFFFFF), tileShape)
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Icon(painterResource(stat.icon), contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.height(8.dp))
                        Text(stat.value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stat.label, fontSize = 12.sp, color = TvColors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stats.subtitle ?: "", fontSize = 12.sp, color = TvColors.secondaryText, modifier = Modifier.weight(1f))
                Text(
                    androidx.compose.ui.platform.LocalContext.current.getString(R.string.tv_stats_open),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (focused) Color.White else TvColors.secondaryText,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ClipRow(
    row: TvHomeRow<com.github.andreyasadchy.xtra.model.ui.Clip>,
    actions: TvHomeActions,
    firstRequester: FocusRequester?,
    startInset: Dp = 0.dp,
    endInset: Dp = 0.dp,
    state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    cardModifier: (Int, String) -> Modifier = { _, _ -> Modifier },
    onCardSelected: (Int, String) -> Unit = { _, _ -> },
) {
    Column {
        RowTitle(row.title, row.icon, startPadding = startInset + 12.dp)
        val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
        val count = actions.cardsPerRow.coerceIn(2, 6)
        val cardWidth = (screenWidth - 24.dp - 16.dp * count) / (count + 0.25f)
        CompositionLocalProvider(LocalBringIntoViewSpec provides PivotSpec) {
            LazyRow(
                state = state,
                modifier = Modifier
                    .fillMaxWidth()
                    .tvHorizontalFade(
                        startWidth = 56.dp,
                        endWidth = 56.dp,
                        scrolledStart = { state.canScrollBackward },
                        scrolledEnd = { state.canScrollForward },
                    )
                    .focusRestorer(),
                contentPadding = PaddingValues(start = startInset + 12.dp, end = endInset + 12.dp, top = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(row.items, key = { index, item -> item.id ?: "clip$index" }, contentType = { _, _ -> "clip" }) { index, clip ->
                    val itemKey = clip.id ?: "clip$index"
                    ClipCard(
                        width = cardWidth,
                        clip = clip,
                        queue = row.items,
                        actions = actions,
                        modifier = Modifier
                            .leftEdge(index, actions.openMenu)
                            .then(if (index == 0 && firstRequester != null) Modifier.focusRequester(firstRequester) else Modifier)
                            .then(cardModifier(index, itemKey))
                            .onFocusChanged { if (it.hasFocus) actions.onPictureFocused(clip) },
                        onSelected = { onCardSelected(index, itemKey) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ClipCard(
    width: Dp,
    clip: com.github.andreyasadchy.xtra.model.ui.Clip,
    queue: List<com.github.andreyasadchy.xtra.model.ui.Clip>,
    actions: TvHomeActions,
    modifier: Modifier,
    onSelected: () -> Unit = {},
) {
    val small = width < 230.dp
    FocusCard(
        width = width,
        modifier = modifier,
        onClick = {
            onSelected()
            actions.openClip(clip, queue)
        },
        onLongClick = {
            onSelected()
            actions.showClipActions(clip, queue)
        },
    ) { focused ->
        HomeCardCapsule(focused = focused) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF222129))
            ) {
                VideoThumbnail(clip.thumbnail, clip.channelImage)
                clip.viewCount?.takeIf { it > 0 }?.let { count ->
                    Row(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0xB3000000))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.tv_ic_eye),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(if (small) 11.dp else 12.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            actions.formatCount(count),
                            fontSize = if (small) 10.sp else 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                        )
                    }
                }
                val seconds = clip.durationSeconds ?: 0
                if (seconds > 0) {
                    Text(
                        actions.formatVideoDuration(seconds),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xCC000000))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (small) 9.dp else 11.dp, vertical = if (small) 8.dp else 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = rememberSizedImageRequest(clip.channelImage, 96, 96),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(if (small) 26.dp else 32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF26252C)),
                )
                Spacer(Modifier.width(if (small) 8.dp else 10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        clip.title?.trim() ?: "",
                        fontSize = if (small) 13.sp else 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                        modifier = if (focused) Modifier.titleMarquee() else Modifier,
                    )
                    Text(
                        clip.channelName ?: clip.channelLogin ?: "",
                        fontSize = if (small) 11.sp else 13.sp,
                        color = TvColors.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!clip.gameName.isNullOrBlank()) {
                        Text(
                            clip.gameName ?: "",
                            fontSize = if (small) 11.sp else 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                            modifier = if (focused) Modifier.titleMarquee() else Modifier,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun GameCard(
    game: Game,
    actions: TvHomeActions,
    modifier: Modifier,
    onClick: () -> Unit = { actions.openGame(game) },
    onLongClick: () -> Unit = { actions.showGameActions(game) },
) {
    FocusCard(width = 128.dp, modifier = modifier, onClick = onClick, onLongClick = onLongClick) { focused ->
        HomeCardCapsule(focused = focused, cornerRadius = 12.dp) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
                    .background(Color(0xFF222129))
            ) {
                AsyncImage(
                    model = rememberSizedImageRequest(game.boxArt, 270, 360),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp)
            ) {
                // the whole category name scrolls on the focused card when it is longer than the card
                Text(
                    game.name ?: "",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = if (focused) Modifier.titleMarquee() else Modifier,
                )
                game.viewerCount?.let {
                    Text(actions.formatViewers(it), fontSize = 11.5.sp, color = TvColors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun SeeAllCard(width: Dp, height: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val hasWallpaper = com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.isActiveReactive(context)
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = MaterialTheme.colorScheme.onPrimary
    val shape = SeeAllShape14
    val baseSurface = if (hasWallpaper) {
        com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.cardSurfaceColor(
            context = context,
            focused = false,
            defaultColor = Color(0xE613121B),
        )
    } else {
        Color(0xE613121B)
    }
    val unfocusedBrush = remember(hasWallpaper, accent, baseSurface) {
        if (hasWallpaper) {
            androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(
                    androidx.compose.ui.graphics.lerp(baseSurface, accent.copy(alpha = baseSurface.alpha), 0.16f),
                    baseSurface,
                ),
            )
        } else {
            androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(
                    androidx.compose.ui.graphics.lerp(Color(0xEB1B1A26), accent, 0.16f),
                    Color(0xE613121B),
                ),
            )
        }
    }
    FocusCard(width = width, modifier = modifier, onClick = onClick) { focused ->
        val cardBrush = if (focused) SeeAllFocusedBrush else unfocusedBrush
        val borderColor = if (focused) Color.White else androidx.compose.ui.graphics.lerp(Color(0x2BFFFFFF), accent, 0.30f)
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .clip(shape)
                .background(cardBrush)
                .border(if (focused) 2.dp else 1.dp, borderColor, shape)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(
                            if (focused) {
                                accent
                            } else if (hasWallpaper) {
                                androidx.compose.ui.graphics.lerp(
                                    com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.pillSurfaceColor(context, Color(0xE6262536)),
                                    accent.copy(alpha = 0.55f),
                                    0.32f,
                                )
                            } else {
                                androidx.compose.ui.graphics.lerp(Color(0xE6262536), accent, 0.28f)
                            },
                        )
                        .border(
                            1.dp,
                            if (focused) Color.Transparent else accent.copy(alpha = 0.55f),
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.tv_arrow_forward),
                        contentDescription = null,
                        tint = if (focused) onAccent else Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.height(9.dp))
                Text(
                    LocalContext.current.getString(R.string.tv_see_all),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (focused) TvColors.onFocused else Color(0xF0FFFFFF),
                    maxLines = 2,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}
