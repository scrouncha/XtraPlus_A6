package com.github.andreyasadchy.xtra.ui.mobile

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.Outline
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import coil3.compose.AsyncImage
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.chat.Poll
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.model.ui.CustomProxy
import com.github.andreyasadchy.xtra.model.ui.StreamProxy
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.ui.tv.TvAbout
import com.github.andreyasadchy.xtra.ui.tv.TvBlacklist
import com.github.andreyasadchy.xtra.ui.tv.TvChangelog
import com.github.andreyasadchy.xtra.ui.tv.TvExperimentalAdblock
import com.github.andreyasadchy.xtra.ui.tv.TvFavorites
import com.github.andreyasadchy.xtra.ui.tv.TvStats
import com.github.andreyasadchy.xtra.ui.tv.TvToast
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

internal object MobileLibrarySheets {
    // -------------------------------------------------------------------------
    // 6. My Statistics Sheet (reusing TvStats)
    // -------------------------------------------------------------------------

    private fun formatDuration(context: Context, ms: Long): String {
        val totalMinutes = (ms / 60_000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return if (hours > 0L) {
            context.getString(R.string.tv_stats_hours, hours.toInt(), mins.toInt())
        } else {
            "$mins min"
        }
    }

    fun showStats(context: Context) {
        MobileBottomSheets.showSheet(context) { dismiss ->
            var periodDays by remember { mutableStateOf<Int?>(30) }
            var tick by remember { mutableIntStateOf(0) }
            var confirmReset by remember { mutableStateOf(false) }
            val detail = remember(periodDays, tick) { TvStats.detail(context, periodDays) }
            val nf = remember { NumberFormat.getInstance() }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.tv_ic_bar_chart),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = context.getString(R.string.mobile_stats_title),
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = periodDays == 7,
                        onClick = { periodDays = 7 },
                        label = { Text(context.getString(R.string.tv_stats_period_7)) },
                    )
                    FilterChip(
                        selected = periodDays == 30,
                        onClick = { periodDays = 30 },
                        label = { Text(context.getString(R.string.tv_stats_period_30)) },
                    )
                    FilterChip(
                        selected = periodDays == null,
                        onClick = { periodDays = null },
                        label = { Text(context.getString(R.string.tv_stats_period_all)) },
                    )
                }

                Spacer(Modifier.height(12.dp))

                // 2x2 KPI Grid
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatKpiCard(
                        label = context.getString(R.string.tv_stats_watched),
                        value = formatDuration(context, detail.watchMs),
                        modifier = Modifier.weight(1f),
                    )
                    StatKpiCard(
                        label = context.getString(R.string.tv_stats_ads),
                        value = nf.format(detail.ads),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatKpiCard(
                        label = context.getString(R.string.tv_stats_streams),
                        value = nf.format(detail.streams),
                        modifier = Modifier.weight(1f),
                    )
                    StatKpiCard(
                        label = context.getString(R.string.tv_stats_streak),
                        value = context.getString(R.string.tv_stats_days, max(detail.currentStreak, detail.bestStreak)),
                        modifier = Modifier.weight(1f),
                    )
                }

                if (detail.streamers.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = context.getString(R.string.tv_stats_top_streamers),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                    detail.streamers.take(5).forEachIndexed { idx, s ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp),
                        ) {
                            Text(
                                text = "${idx + 1}.",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(24.dp),
                            )
                            Text(
                                text = s.name,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatDuration(context, s.ms),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (detail.games.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = context.getString(R.string.tv_stats_top_games),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                    detail.games.take(5).forEachIndexed { idx, g ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp),
                        ) {
                            Text(
                                text = "${idx + 1}.",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(24.dp),
                            )
                            Text(
                                text = g.name,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatDuration(context, g.ms),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                if (confirmReset) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = context.getString(R.string.tv_stats_reset_message),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { confirmReset = false },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(context.getString(R.string.no))
                                }
                                Button(
                                    onClick = {
                                        TvStats.reset(context)
                                        confirmReset = false
                                        tick++
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(context.getString(R.string.yes), color = Color.White)
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { confirmReset = true },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(context.getString(R.string.tv_stats_reset))
                        }
                        Button(
                            onClick = dismiss,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(context.getString(R.string.close_player))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    @Composable
    private fun StatKpiCard(label: String, value: String, modifier: Modifier = Modifier) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = modifier,
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = value,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = label,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // 7. Favorites Manager Sheet (reusing TvFavorites)
    // -------------------------------------------------------------------------

    fun showFavoritesManager(context: Context, onChanged: (() -> Unit)? = null) {
        TvFavorites.load(context)
        MobileBottomSheets.showSheet(context, onDismiss = onChanged) { dismiss ->
            val current by TvFavorites.items.collectAsState()
            val working = remember(current) { mutableStateListOf<TvFavorites.Favorite>().apply { addAll(current) } }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Text(
                    text = context.getString(R.string.tv_favorites),
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = context.getString(R.string.mobile_favorites_how),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))

                if (working.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = context.getString(R.string.mobile_favorites_empty),
                            fontSize = 13.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(working, key = { _, fav -> fav.login }) { index, fav ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.tv_ic_star),
                                        contentDescription = null,
                                        tint = Color(0xFFFACC15),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = fav.name?.takeIf { it.isNotBlank() } ?: fav.login,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = {
                                            if (index > 0) {
                                                val moved = working.removeAt(index)
                                                working.add(index - 1, moved)
                                                TvFavorites.reorder(context, working.toList())
                                            }
                                        },
                                        enabled = index > 0,
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Text("▲", fontSize = 12.sp)
                                    }
                                    IconButton(
                                        onClick = {
                                            if (index < working.lastIndex) {
                                                val moved = working.removeAt(index)
                                                working.add(index + 1, moved)
                                                TvFavorites.reorder(context, working.toList())
                                            }
                                        },
                                        enabled = index < working.lastIndex,
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Text("▼", fontSize = 12.sp)
                                    }
                                    IconButton(
                                        onClick = {
                                            TvFavorites.remove(context, fav.login)
                                        },
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.tv_ic_delete),
                                            contentDescription = context.getString(R.string.delete),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = dismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(context.getString(R.string.close_player))
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    // -------------------------------------------------------------------------
    // 8. Hidden Content / Blacklist Manager Sheet (reusing TvBlacklist)
    // -------------------------------------------------------------------------

    fun showBlacklistManager(
        context: Context,
        initialTab: Int = 0,
        onChanged: (() -> Unit)? = null,
    ) {
        TvBlacklist.load(context)
        MobileBottomSheets.showSheet(context, onDismiss = onChanged) { dismiss ->
            val channelList by TvBlacklist.channels.collectAsState()
            val categoryList by TvBlacklist.categories.collectAsState()
            val keywordList by TvBlacklist.keywords.collectAsState()
            var selectedTab by remember { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
            var keywordDraft by remember { mutableStateOf("") }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Text(
                    text = context.getString(R.string.tv_blacklist_title),
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = context.getString(R.string.tv_blacklist_subtitle),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        label = { Text("${context.getString(R.string.channels)} (${channelList.size})", maxLines = 1) },
                    )
                    FilterChip(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        label = { Text("${context.getString(R.string.games)} (${categoryList.size})", maxLines = 1) },
                    )
                    FilterChip(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        label = { Text("${context.getString(R.string.tv_blacklist_tab_keywords)} (${keywordList.size})", maxLines = 1) },
                    )
                }

                Spacer(Modifier.height(10.dp))

                when (selectedTab) {
                    0 -> {
                        if (channelList.isEmpty()) {
                            BlacklistEmptyMessage(
                                context.getString(R.string.tv_blacklist_empty_channels),
                                context.getString(R.string.mobile_blacklist_hint_cards),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 340.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(channelList, key = { _, ch -> ch.id ?: ch.login ?: ch.displayLabel }) { _, ch ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        ) {
                                            val avatar = ch.avatarUrl?.let { TwitchApiHelper.getProfileImage(it) ?: it }
                                            if (!avatar.isNullOrBlank()) {
                                                AsyncImage(
                                                    model = avatar,
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier
                                                        .size(34.dp)
                                                        .clip(CircleShape),
                                                )
                                                Spacer(Modifier.width(12.dp))
                                            }
                                            Text(
                                                text = ch.displayLabel,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            IconButton(
                                                onClick = {
                                                    TvBlacklist.unblockChannel(context, ch.id, ch.login)
                                                    TvToast.makeText(
                                                        context,
                                                        context.getString(R.string.tv_blacklist_channel_unhidden, ch.displayLabel),
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                },
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.tv_ic_delete),
                                                    contentDescription = context.getString(R.string.delete),
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        if (categoryList.isEmpty()) {
                            BlacklistEmptyMessage(
                                context.getString(R.string.tv_blacklist_empty_categories),
                                context.getString(R.string.mobile_blacklist_hint_cards),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 340.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(categoryList, key = { _, cat -> cat.id ?: cat.slug ?: cat.displayLabel }) { _, cat ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        ) {
                                            val art = cat.boxArtUrl?.let { TwitchApiHelper.getGameBoxArt(it) ?: it }
                                            if (!art.isNullOrBlank()) {
                                                AsyncImage(
                                                    model = art,
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier
                                                        .width(28.dp)
                                                        .height(38.dp)
                                                        .clip(RoundedCornerShape(6.dp)),
                                                )
                                                Spacer(Modifier.width(12.dp))
                                            }
                                            Text(
                                                text = cat.displayLabel,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            IconButton(
                                                onClick = {
                                                    TvBlacklist.unblockCategory(context, cat.id, cat.slug, cat.name)
                                                    TvToast.makeText(
                                                        context,
                                                        context.getString(R.string.tv_blacklist_category_unhidden, cat.displayLabel),
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                },
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.tv_ic_delete),
                                                    contentDescription = context.getString(R.string.delete),
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        val submitKeyword = {
                            val trimmed = keywordDraft.trim()
                            if (trimmed.isNotEmpty()) {
                                val added = TvBlacklist.addKeyword(context, trimmed)
                                keywordDraft = ""
                                if (added > 0) {
                                    TvToast.makeText(
                                        context,
                                        context.getString(R.string.tv_blacklist_keyword_added, trimmed.removePrefix("#").trim()),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedTextField(
                                value = keywordDraft,
                                onValueChange = { keywordDraft = it },
                                placeholder = { Text(context.getString(R.string.tv_blacklist_keyword_hint), maxLines = 1) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { submitKeyword() }),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = submitKeyword,
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.tv_ic_add),
                                    contentDescription = context.getString(R.string.tv_blacklist_keyword_add),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        if (keywordList.isEmpty()) {
                            BlacklistEmptyMessage(
                                context.getString(R.string.tv_blacklist_empty_keywords),
                                context.getString(R.string.tv_blacklist_hint_keywords),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(keywordList, key = { _, kw -> kw.lowercase(Locale.ROOT) }) { _, kw ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        ) {
                                            Text(
                                                text = kw,
                                                fontSize = 15.sp,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f),
                                            )
                                            IconButton(
                                                onClick = {
                                                    TvBlacklist.removeKeyword(context, kw)
                                                    TvToast.makeText(
                                                        context,
                                                        context.getString(R.string.tv_blacklist_keyword_removed, kw),
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                },
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.tv_ic_delete),
                                                    contentDescription = context.getString(R.string.delete),
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                val activeCount = when (selectedTab) {
                    0 -> channelList.size
                    1 -> categoryList.size
                    else -> keywordList.size
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (activeCount >= 2) {
                        OutlinedButton(
                            onClick = { TvBlacklist.clearTab(context, selectedTab) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(
                                text = context.getString(R.string.tv_blacklist_clear_tab),
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Button(
                        onClick = dismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(context.getString(R.string.close_player))
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    @Composable
    private fun BlacklistEmptyMessage(title: String, hint: String) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = hint,
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

}
