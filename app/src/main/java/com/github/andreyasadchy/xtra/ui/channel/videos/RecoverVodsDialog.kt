package com.github.andreyasadchy.xtra.ui.channel.videos

import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.tv.SidePanel
import com.github.andreyasadchy.xtra.ui.tv.TvColors
import com.github.andreyasadchy.xtra.ui.tv.TvDialogs
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.VodRecoveryHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * On-demand dialog to browse recent tracked streams for a channel (via `api.vodvod.top`),
 * exclude broadcasts already published on the channel's Videos tab, and recover unlisted VODs
 * directly into XtraPlus's existing video player.
 * Uses a native Google TV [SidePanel] on Android TV and a Material [BottomSheetDialog] on Mobile.
 */
object RecoverVodsDialog {

    private sealed interface FetchState {
        data object Loading : FetchState
        data class Ready(val entries: List<VodRecoveryHelper.RecoveredStreamEntry>) : FetchState
        data object Error : FetchState
    }

    fun show(
        fragment: Fragment,
        channelId: String?,
        channelLogin: String,
        channelName: String?,
        channelImage: String?,
        knownPublishedVods: List<VodRecoveryHelper.PublishedVodRef> = emptyList(),
    ) {
        val context = fragment.context ?: return
        val activity = fragment.activity as? MainActivity ?: return
        val login = channelLogin.trim().lowercase(Locale.US)
        if (login.isEmpty()) return
        val displayName = channelName?.takeIf { it.isNotBlank() } ?: login
        val isTv = context.resources.getBoolean(R.bool.isTv)
        val appContext = context.applicationContext
        val xtraModule = (appContext as XtraApp).xtraModule
        val okHttpClient = xtraModule.okHttpClient.value

        val fetchPublishedArchives: suspend () -> List<VodRecoveryHelper.PublishedVodRef> = {
            runCatching {
                val response = xtraModule.graphQLRepository.loadChannelVideos(
                    networkLibrary = appContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers = TwitchApiHelper.getGQLHeaders(appContext),
                    channelLogin = login,
                    type = "ARCHIVE",
                    sort = "TIME",
                    limit = 50,
                    cursor = null,
                )
                response.data?.user?.videos?.edges.orEmpty().map { edge ->
                    val node = edge.node
                    VodRecoveryHelper.PublishedVodRef(
                        videoId = node.id,
                        createdAtIso = node.publishedAt,
                        animatedPreviewUrl = node.animatedPreviewURL,
                        thumbnailUrl = node.previewThumbnailURL,
                    )
                }
            }.getOrDefault(emptyList())
        }

        val launchRecoveredVod: (VodRecoveryHelper.RecoveredVodResult) -> Unit = { recovered ->
            val entry = recovered.entry
            val video = Video(
                id = entry.streamId,
                channelId = channelId,
                channelLogin = login,
                channelName = displayName,
                channelImageURL = channelImage,
                title = entry.title ?: "#${entry.streamId}",
                createdAt = entry.startTimeIso,
                durationSeconds = entry.durationSeconds,
                type = "archive",
            )
            val qualitiesJson = Json.encodeToString(recovered.qualities)
            activity.startVideo(
                video = video,
                offset = null,
                ignoreSavedPosition = false,
                qualities = qualitiesJson,
                skipAccessToken = true,
            )
        }

        if (isTv) {
            TvDialogs.show(context) { dismiss ->
                SidePanel(
                    title = context.getString(R.string.tv_recover_vods_title),
                    subtitle = displayName,
                    width = 540.dp,
                ) {
                    RecoverVodsContent(
                        isTv = true,
                        channelLogin = login,
                        okHttpClient = okHttpClient,
                        knownPublishedVods = knownPublishedVods,
                        fetchPublishedArchives = fetchPublishedArchives,
                        onRecovered = { result ->
                            dismiss()
                            launchRecoveredVod(result)
                        },
                        onClose = dismiss,
                    )
                }
            }
        } else {
            val sheet = BottomSheetDialog(context)
            val surfaceInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, AndroidColor.rgb(24, 24, 29))
            val onSurfaceInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, AndroidColor.WHITE)
            val primaryInt = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, AndroidColor.rgb(145, 71, 255))
            val cardInt = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceVariant, AndroidColor.rgb(38, 37, 46))

            val composeView = ComposeView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                setContent {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(surfaceInt))
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .heightIn(min = 240.dp, max = 560.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(36.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color(onSurfaceInt).copy(alpha = 0.28f))
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.tv_recover_vods_title),
                            color = Color(onSurfaceInt),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = displayName,
                            color = Color(onSurfaceInt).copy(alpha = 0.68f),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(12.dp))
                        RecoverVodsContent(
                            isTv = false,
                            channelLogin = login,
                            okHttpClient = okHttpClient,
                            knownPublishedVods = knownPublishedVods,
                            fetchPublishedArchives = fetchPublishedArchives,
                            mobileAccent = Color(primaryInt),
                            mobileOnSurface = Color(onSurfaceInt),
                            mobileCardColor = Color(cardInt),
                            onRecovered = { result ->
                                sheet.dismiss()
                                launchRecoveredVod(result)
                            },
                            onClose = { sheet.dismiss() },
                        )
                    }
                }
            }
            sheet.setContentView(composeView)
            sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            sheet.behavior.skipCollapsed = true
            sheet.show()
        }
    }

    @Composable
    private fun RecoverVodsContent(
        isTv: Boolean,
        channelLogin: String,
        okHttpClient: okhttp3.OkHttpClient,
        knownPublishedVods: List<VodRecoveryHelper.PublishedVodRef>,
        fetchPublishedArchives: suspend () -> List<VodRecoveryHelper.PublishedVodRef>,
        mobileAccent: Color = TvColors.accent,
        mobileOnSurface: Color = Color.White,
        mobileCardColor: Color = TvColors.item,
        onRecovered: (VodRecoveryHelper.RecoveredVodResult) -> Unit,
        onClose: () -> Unit,
    ) {
        val scope = rememberCoroutineScope()
        var fetchTrigger by remember { mutableIntStateOf(0) }
        var fetchState by remember { mutableStateOf<FetchState>(FetchState.Loading) }
        var probingEntry by remember { mutableStateOf<VodRecoveryHelper.RecoveredStreamEntry?>(null) }
        var probeJob by remember { mutableStateOf<Job?>(null) }
        var statusBanner by remember { mutableStateOf<String?>(null) }
        var unavailableIds by remember { mutableStateOf<Set<String>>(emptySet()) }

        val notFoundText = stringResource(R.string.tv_recover_vods_not_found)
        val primaryColor = if (isTv) TvColors.accent else mobileAccent
        val textColor = if (isTv) Color.White else mobileOnSurface
        val secondaryColor = if (isTv) TvColors.secondaryText else mobileOnSurface.copy(alpha = 0.70f)
        val itemColor = if (isTv) TvColors.item else mobileCardColor

        LaunchedEffect(channelLogin, fetchTrigger) {
            fetchState = FetchState.Loading
            statusBanner = null
            val (result, fetchedPublished) = coroutineScope {
                val streamsDeferred = async { VodRecoveryHelper.fetchRecentStreams(okHttpClient, channelLogin) }
                val publishedDeferred = async { fetchPublishedArchives() }
                streamsDeferred.await() to publishedDeferred.await()
            }
            val allPublished = if (fetchedPublished.isEmpty()) {
                knownPublishedVods
            } else {
                knownPublishedVods + fetchedPublished
            }
            fetchState = result.fold(
                onSuccess = { entries ->
                    FetchState.Ready(VodRecoveryHelper.filterUnlistedStreams(entries, allPublished))
                },
                onFailure = { FetchState.Error },
            )
        }

        val activeProbe = probingEntry
        if (activeProbe != null) {
            val cancelFocus = remember { FocusRequester() }
            LaunchedEffect(activeProbe.streamId) {
                if (isTv) runCatching { cancelFocus.requestFocus() }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(34.dp),
                    color = primaryColor,
                    strokeWidth = 3.dp,
                )
                Text(
                    text = stringResource(R.string.tv_recover_vods_searching),
                    color = textColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = activeProbe.title ?: "#${activeProbe.streamId}",
                    color = secondaryColor,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                ActionPill(
                    label = stringResource(android.R.string.cancel),
                    isTv = isTv,
                    primaryColor = primaryColor,
                    textColor = textColor,
                    itemColor = itemColor,
                    modifier = Modifier.focusRequester(cancelFocus),
                    onClick = {
                        probeJob?.cancel()
                        probeJob = null
                        probingEntry = null
                    },
                )
            }
            return
        }

        when (val state = fetchState) {
            FetchState.Loading -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        color = primaryColor,
                        strokeWidth = 3.dp,
                    )
                    Text(
                        text = stringResource(R.string.tv_recover_vods_loading),
                        color = secondaryColor,
                        fontSize = 14.sp,
                    )
                }
            }

            FetchState.Error -> {
                val retryFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    if (isTv) runCatching { retryFocus.requestFocus() }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = stringResource(R.string.tv_recover_vods_error),
                        color = secondaryColor,
                        fontSize = 14.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActionPill(
                            label = stringResource(R.string.tv_update_try_again),
                            isTv = isTv,
                            primaryColor = primaryColor,
                            textColor = textColor,
                            itemColor = itemColor,
                            modifier = Modifier.focusRequester(retryFocus),
                            onClick = { fetchTrigger++ },
                        )
                        ActionPill(
                            label = stringResource(R.string.close_player),
                            isTv = isTv,
                            primaryColor = primaryColor,
                            textColor = textColor,
                            itemColor = itemColor,
                            onClick = onClose,
                        )
                    }
                }
            }

            is FetchState.Ready -> {
                if (state.entries.isEmpty()) {
                    val closeFocus = remember { FocusRequester() }
                    LaunchedEffect(Unit) {
                        if (isTv) runCatching { closeFocus.requestFocus() }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.tv_recover_vods_empty),
                            color = secondaryColor,
                            fontSize = 14.sp,
                        )
                        ActionPill(
                            label = stringResource(R.string.close_player),
                            isTv = isTv,
                            primaryColor = primaryColor,
                            textColor = textColor,
                            itemColor = itemColor,
                            modifier = Modifier.focusRequester(closeFocus),
                            onClick = onClose,
                        )
                    }
                    return
                }

                val firstItemFocus = remember { FocusRequester() }
                val dateFormatter = remember {
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
                }
                LaunchedEffect(state.entries) {
                    if (isTv) runCatching { firstItemFocus.requestFocus() }
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    if (statusBanner != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0x33FF6B6B))
                                .border(1.dp, Color(0x66FF6B6B), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = statusBanner.orEmpty(),
                                color = if (isTv) Color.White else textColor,
                                fontSize = 13.sp,
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(state.entries, key = { _, item -> item.streamId }) { index, entry ->
                            val dateLabel = remember(entry.startEpochSec) {
                                dateFormatter.format(Date(entry.startEpochSec * 1000L))
                            }
                            val durationLabel = remember(entry.durationSeconds) {
                                VodRecoveryHelper.formatDuration(entry.durationSeconds)
                            }
                            val subtitle = remember(dateLabel, durationLabel) {
                                if (durationLabel != null) "$dateLabel · $durationLabel" else dateLabel
                            }
                            val isUnavailable = entry.streamId in unavailableIds
                            StreamEntryRow(
                                title = entry.title ?: "#${entry.streamId}",
                                subtitle = subtitle,
                                unavailable = isUnavailable,
                                isTv = isTv,
                                textColor = textColor,
                                secondaryColor = secondaryColor,
                                itemColor = itemColor,
                                modifier = if (index == 0) Modifier.focusRequester(firstItemFocus) else Modifier,
                                onClick = {
                                    statusBanner = null
                                    probingEntry = entry
                                    probeJob?.cancel()
                                    probeJob = scope.launch {
                                        try {
                                            val found = VodRecoveryHelper.resolveRecoverableVod(
                                                client = okHttpClient,
                                                channelLogin = channelLogin,
                                                entry = entry,
                                            )
                                            if (found != null) {
                                                probingEntry = null
                                                onRecovered(found)
                                            } else {
                                                unavailableIds = unavailableIds + entry.streamId
                                                statusBanner = notFoundText
                                                probingEntry = null
                                            }
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (_: Exception) {
                                            statusBanner = notFoundText
                                            probingEntry = null
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun StreamEntryRow(
        title: String,
        subtitle: String,
        unavailable: Boolean,
        isTv: Boolean,
        textColor: Color,
        secondaryColor: Color,
        itemColor: Color,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        val interaction = remember { MutableInteractionSource() }
        val focused by interaction.collectIsFocusedAsState()
        val shape = RoundedCornerShape(12.dp)
        val bgColor = when {
            isTv && focused -> TvColors.focused
            else -> itemColor.copy(alpha = if (unavailable) 0.55f else 1f)
        }
        val titleColor = when {
            isTv && focused -> TvColors.onFocused
            unavailable -> textColor.copy(alpha = 0.52f)
            else -> textColor
        }
        val subColor = when {
            isTv && focused -> TvColors.onFocused.copy(alpha = 0.78f)
            unavailable -> secondaryColor.copy(alpha = 0.52f)
            else -> secondaryColor
        }
        val clickMod = if (isTv) {
            Modifier
                .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                .focusable(interactionSource = interaction)
        } else {
            Modifier.clickable(onClick = onClick)
        }

        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bgColor)
                .then(clickMod)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = titleColor,
                fontSize = if (isTv) 15.sp else 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = subColor,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun ActionPill(
        label: String,
        isTv: Boolean,
        primaryColor: Color,
        textColor: Color,
        itemColor: Color,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        val interaction = remember { MutableInteractionSource() }
        val focused by interaction.collectIsFocusedAsState()
        val shape = RoundedCornerShape(999.dp)
        val bg = when {
            isTv && focused -> TvColors.focused
            isTv -> itemColor
            else -> primaryColor.copy(alpha = 0.16f)
        }
        val fg = when {
            isTv && focused -> TvColors.onFocused
            isTv -> textColor
            else -> primaryColor
        }
        val clickMod = if (isTv) {
            Modifier
                .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                .focusable(interactionSource = interaction)
        } else {
            Modifier.clickable(onClick = onClick)
        }
        Box(
            modifier = modifier
                .clip(shape)
                .background(bg)
                .then(clickMod)
                .padding(horizontal = 18.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
