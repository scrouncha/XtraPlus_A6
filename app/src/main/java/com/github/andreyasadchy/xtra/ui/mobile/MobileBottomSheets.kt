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

/**
 * Native Material 3 Compose Bottom Sheets for mobile phones & tablets.
 * Strictly mobile-only: never modifies or replaces Android TV side panels.
 */
object MobileBottomSheets {

    data class SheetAction(
        val label: String,
        val iconRes: Int,
        val subtitle: String? = null,
        val highlighted: Boolean = false,
        val destructive: Boolean = false,
        val onClick: () -> Unit,
    )

    private fun resolveColorScheme(context: Context): androidx.compose.material3.ColorScheme {
        val surfaceInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, 0xFF14131B.toInt())
        val surfaceContainerInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainer, surfaceInt)
        val surfaceContainerHighInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, surfaceContainerInt)
        val primaryInt = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF9147FF.toInt())
        val onSurfaceInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, AndroidColor.WHITE)
        val onSurfaceVariantInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB5B3C2.toInt())
        val outlineInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, 0x33FFFFFF)

        val surfaceColor = Color(surfaceInt)
        val isDark = surfaceColor.luminance() < 0.45f ||
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val customAccent = MobileAccent.color(context)
        val primary = when {
            customAccent != null -> Color(customAccent)
            isDark && Color(primaryInt).luminance() > 0.85f -> Color(0xFFA970FF)
            else -> Color(primaryInt)
        }
        val onPrimary = if (primary.luminance() > 0.5f) Color(0xFF12101A) else Color.White

        return if (isDark) {
            darkColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                surface = surfaceColor,
                onSurface = Color(onSurfaceInt),
                onSurfaceVariant = Color(onSurfaceVariantInt),
                surfaceVariant = Color(surfaceContainerHighInt),
                surfaceContainer = Color(surfaceContainerInt),
                surfaceContainerHigh = Color(surfaceContainerHighInt),
                outline = Color(outlineInt),
                outlineVariant = Color(outlineInt),
                error = Color(0xFFFF6B6B),
            )
        } else {
            lightColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                surface = surfaceColor,
                onSurface = Color(onSurfaceInt),
                onSurfaceVariant = Color(onSurfaceVariantInt),
                surfaceVariant = Color(surfaceContainerHighInt),
                surfaceContainer = Color(surfaceContainerInt),
                surfaceContainerHigh = Color(surfaceContainerHighInt),
                outline = Color(outlineInt),
                outlineVariant = Color(outlineInt),
                error = Color(0xFFD93025),
            )
        }
    }

    internal fun showSheet(
        context: Context,
        onDismiss: (() -> Unit)? = null,
        content: @Composable (dismiss: () -> Unit) -> Unit,
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val scheme = resolveColorScheme(context)
        val composeView = ComposeView(context).apply {
            setViewTreeLifecycleOwner(dialog)
            setViewTreeSavedStateRegistryOwner(dialog)
            setContent {
                MaterialTheme(colorScheme = scheme) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding(),
                        ) {
                            // Drag handle
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp, bottom = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(36.dp)
                                        .height(4.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)),
                                )
                            }
                            content { dialog.dismiss() }
                        }
                    }
                }
            }
        }
        dialog.setContentView(
            composeView,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            if (sheet != null) {
                sheet.setBackgroundColor(AndroidColor.TRANSPARENT)
                BottomSheetBehavior.from(sheet).apply {
                    state = BottomSheetBehavior.STATE_EXPANDED
                    skipCollapsed = true
                }
            }
        }
        if (onDismiss != null) {
            dialog.setOnDismissListener { onDismiss() }
        }
        dialog.show()
        return dialog
    }

    @Composable
    internal fun AppLogoIcon(sizeDp: Int = 44) {
        AndroidView(
            factory = { ctx ->
                val density = ctx.resources.displayMetrics.density
                val radius = (sizeDp * 0.24f) * density
                ImageView(ctx).apply {
                    setImageResource(R.mipmap.ic_launcher)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, radius)
                        }
                    }
                    clipToOutline = true
                }
            },
            modifier = Modifier.size(sizeDp.dp),
        )
    }

    @Composable
    internal fun FallbackPill(text: String) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                .padding(horizontal = 9.dp, vertical = 3.dp),
        )
    }

    // -------------------------------------------------------------------------
    // 1. Generic Long-Press Action Sheet
    // -------------------------------------------------------------------------

    fun showActionSheet(
        context: Context,
        title: String,
        subtitle: String?,
        actions: List<SheetAction>,
    ) {
        showSheet(context) { dismiss ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = title,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 6.dp),
                ) {
                    actions.forEach { action ->
                        val tint = when {
                            action.destructive -> MaterialTheme.colorScheme.error
                            action.highlighted -> Color(0xFFFACC15)
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        val labelColor = if (action.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    dismiss()
                                    action.onClick()
                                }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                        ) {
                            Icon(
                                painter = painterResource(action.iconRes),
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = action.label,
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = labelColor,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!action.subtitle.isNullOrBlank()) {
                                    Text(
                                        text = action.subtitle,
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2. About Sheet (official logo, direct links, copyable device info)
    // -------------------------------------------------------------------------

    fun showAbout(context: Context) {
        val versionTitle = "${context.getString(R.string.app_name)} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        val deviceInfo = TvAbout.deviceSummary()
        showSheet(context) { dismiss ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AppLogoIcon(sizeDp = 64)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = versionTitle,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = TvAbout.CREDIT_TEXT,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { MobileUi.openUrl(context, TvAbout.GITHUB_URL) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_globe),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("GitHub", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { MobileUi.openUrl(context, TvAbout.DISCORD_URL) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_discord),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Discord", maxLines = 1)
                    }
                }

                Spacer(Modifier.height(12.dp))

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            dismiss()
                            showChangelog(context)
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_list),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = context.getString(R.string.tv_about_changelog),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = context.getString(R.string.tv_about_changelog_summary),
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            dismiss()
                            showContributors(context)
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_person),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = context.getString(R.string.about_contributors),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = context.getString(R.string.about_contributors_summary),
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            MobileUi.copyToClipboard(context, "XtraPlus", "$versionTitle\n$deviceInfo")
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_info),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = context.getString(R.string.tv_about_device),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = deviceInfo,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    fun showContributors(context: Context) {
        showSheet(context) { dismiss ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Text(
                    text = context.getString(R.string.about_contributors),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = context.getString(R.string.about_contributors_summary),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                TvAbout.CONTRIBUTORS.forEach { contributor ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                dismiss()
                                MobileUi.openUrl(context, contributor.profileUrl)
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.tv_ic_person),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                                AsyncImage(
                                    model = contributor.avatarUrl,
                                    contentDescription = contributor.username,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape),
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "@${contributor.username}",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = context.getString(contributor.contributionRes),
                                    fontSize = 12.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Changelog Sheet (reusing TvChangelog cache & GitHub releases)
    // -------------------------------------------------------------------------

    fun showChangelog(context: Context) {
        showSheet(context) { dismiss ->
            var entries by remember { mutableStateOf(TvChangelog.initialEntries(context)) }
            var loading by remember { mutableStateOf(true) }
            var selectedIdx by remember { mutableIntStateOf(-1) }

            LaunchedEffect(Unit) {
                val fresh = TvChangelog.fetchFreshEntries(context)
                if (!fresh.isNullOrEmpty()) {
                    entries = fresh
                }
                loading = false
            }

            val activeEntry = entries.getOrNull(selectedIdx)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (activeEntry != null) {
                        TextButton(
                            onClick = { selectedIdx = -1 },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("← ${context.getString(R.string.tv_changelog_back)}")
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeEntry?.title ?: context.getString(R.string.tv_about_changelog),
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = if (activeEntry != null) {
                            val date = TvChangelog.formatDate(context, activeEntry.publishedAtMs)
                            val badge = when {
                                activeEntry.isInstalled -> context.getString(R.string.tv_changelog_installed)
                                activeEntry.isNewer -> context.getString(R.string.tv_changelog_new)
                                else -> null
                            }
                            listOfNotNull(badge, date).joinToString(" · ")
                        } else {
                            "${context.getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}"
                        }
                        if (sub.isNotBlank()) {
                            Text(
                                text = sub,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (loading && activeEntry == null) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                if (activeEntry != null) {
                    val accent = MaterialTheme.colorScheme.primary
                    val textColor = MaterialTheme.colorScheme.onSurface
                    val formatted = remember(activeEntry.notesMarkdown, accent, textColor) {
                        TvChangelog.formatMarkdown(activeEntry.notesMarkdown, accent, textColor)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                    ) {
                        Text(
                            text = formatted,
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                            color = textColor,
                        )
                    }
                } else if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = context.getString(if (loading) R.string.tv_changelog_loading else R.string.tv_changelog_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(entries, key = { idx, item -> "${item.key}_$idx" }) { idx, entry ->
                            val date = remember(entry.publishedAtMs) { TvChangelog.formatDate(context, entry.publishedAtMs) }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .then(
                                        if (entry.isInstalled) {
                                            Modifier.border(
                                                1.dp,
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                                                RoundedCornerShape(14.dp),
                                            )
                                        } else Modifier
                                    )
                                    .clickable { selectedIdx = idx },
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = entry.title,
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (entry.isInstalled || entry.isNewer) {
                                            FallbackPill(
                                                context.getString(
                                                    if (entry.isInstalled) R.string.tv_changelog_installed else R.string.tv_changelog_new,
                                                )
                                            )
                                        }
                                        if (!date.isNullOrBlank()) {
                                            Text(
                                                text = date,
                                                fontSize = 11.5.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (entry.preview.isNotBlank()) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = entry.preview,
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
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
    // 4. Update Available Sheet
    // -------------------------------------------------------------------------

    fun showUpdate(
        context: Context,
        version: String?,
        notes: String?,
        onUpdate: () -> Unit,
        onIgnore: () -> Unit,
    ) {
        showSheet(context) { dismiss ->
            val accent = MaterialTheme.colorScheme.primary
            val textColor = MaterialTheme.colorScheme.onSurface
            val title = if (!version.isNullOrBlank()) {
                context.getString(R.string.tv_update_title_version, version)
            } else {
                context.getString(R.string.update_available)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppLogoIcon(sizeDp = 42)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = textColor,
                        )
                        Text(
                            text = context.getString(R.string.update_message),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val cleanNotes = notes?.trim().orEmpty()
                if (cleanNotes.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    val formatted = remember(cleanNotes, accent, textColor) {
                        TvChangelog.formatMarkdown(cleanNotes, accent, textColor)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                    ) {
                        Text(
                            text = formatted,
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            color = textColor,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            dismiss()
                            onIgnore()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(context.getString(R.string.tv_update_ignore))
                    }
                    Button(
                        onClick = {
                            dismiss()
                            onUpdate()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(context.getString(R.string.tv_update_now))
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }


    // Delegated domain sheets (split for readability — public API unchanged)

    fun showAdblockAndProxies(
        context: Context,
        customProxies: List<CustomProxy>,
        streamProxies: List<StreamProxy>,
        openCustomSettings: () -> Unit,
        openStreamSettings: () -> Unit,
        onClosed: (changed: Boolean) -> Unit,
    ) = MobilePlayerSheets.showAdblockAndProxies(
        context,
        customProxies,
        streamProxies,
        openCustomSettings,
        openStreamSettings,
        onClosed,
    )

    fun showStats(context: Context) = MobileLibrarySheets.showStats(context)

    fun showFavoritesManager(context: Context, onChanged: (() -> Unit)? = null) =
        MobileLibrarySheets.showFavoritesManager(context, onChanged)

    fun showBlacklistManager(
        context: Context,
        initialTab: Int = 0,
        onChanged: (() -> Unit)? = null,
    ) = MobileLibrarySheets.showBlacklistManager(context, initialTab, onChanged)

    fun showCreateClip(
        context: Context,
        broadcasterId: String?,
        channelLogin: String?,
        broadcastId: String?,
        videoId: String?,
        offsetSeconds: Double?,
    ) = MobilePlayerSheets.showCreateClip(
        context,
        broadcasterId,
        channelLogin,
        broadcastId,
        videoId,
        offsetSeconds,
    )

    fun showRewards(
        context: Context,
        channelId: String?,
        channelLogin: String?,
        gameId: String? = null,
        gameName: String? = null,
    ) = MobilePlayerSheets.showRewards(context, channelId, channelLogin, gameId, gameName)

    fun showPollsAndPredictions(
        context: Context,
        channelLogin: String?,
        pollFlow: StateFlow<Poll?>,
        pollSecondsFlow: StateFlow<Int?>,
        predictionFlow: StateFlow<Prediction?>,
        predictionSecondsFlow: StateFlow<Int?>,
        selfBetOutcomeIdFlow: MutableStateFlow<String?>,
        selfBetPointsFlow: MutableStateFlow<Int>,
        selfVotedPollChoicesFlow: MutableStateFlow<Map<String, String>>,
        onOptimisticPollUpdate: (Poll) -> Unit,
        onOptimisticPredictionUpdate: (Prediction) -> Unit,
    ) = MobilePlayerSheets.showPollsAndPredictions(
        context,
        channelLogin,
        pollFlow,
        pollSecondsFlow,
        predictionFlow,
        predictionSecondsFlow,
        selfBetOutcomeIdFlow,
        selfBetPointsFlow,
        selfVotedPollChoicesFlow,
        onOptimisticPollUpdate,
        onOptimisticPredictionUpdate,
    )

    fun showAccountsSheet(
        activity: MainActivity,
        onOpenCurrentLoginMethods: () -> Unit,
        onAddAnotherAccount: () -> Unit,
        onCodeLoginForCurrentAccount: (() -> Unit)? = null,
    ) = MobileAccountSheet.showAccountsSheet(activity, onOpenCurrentLoginMethods, onAddAnotherAccount, onCodeLoginForCurrentAccount)
}
