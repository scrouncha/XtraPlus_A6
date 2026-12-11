package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R

/**
 * TV "About" side panel showing app version, fork credits, device info, contributors, and a QR code to GitHub / Discord.
 */
object TvAbout {

    data class Contributor(
        val username: String,
        val contributionRes: Int,
    ) {
        val profileUrl: String get() = "https://github.com/$username"
        val avatarUrl: String get() = "https://github.com/$username.png?size=128"
    }

    val CONTRIBUTORS: List<Contributor> = listOf(
        Contributor("foxwoosh", R.string.contributor_foxwoosh_desc),
        Contributor("servisco2-oss", R.string.contributor_servisco2_desc),
        Contributor("kvart714", R.string.contributor_kvart714_desc),
    )

    const val CREDIT_TEXT = "XtraPlus forked from https://github.com/crackededed/Xtra by razeN with AI"
    const val GITHUB_URL = "https://github.com/razeNFR/XtraPlus"
    const val DISCORD_URL = "https://discord.gg/SgKqrW73P4"

    fun deviceSummary(): String {
        val manufacturer = Build.MANUFACTURER.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        return "$manufacturer ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" +
            if (abi.isNotEmpty()) " · $abi" else ""
    }

    fun show(context: Context, discord: Boolean = false) {
        val targetUrl = if (discord) DISCORD_URL else GITHUB_URL
        val qrBitmap = QrCode.encode(targetUrl, 520)
        val versionTitle = "${context.getString(R.string.app_name)} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        val deviceInfo = deviceSummary()
        val panelTitle = context.getString(if (discord) R.string.tv_about_discord else R.string.tv_settings_section_about)
        TvDialogs.show(context) { dismiss ->
            SidePanel(title = panelTitle, scrollable = true) {
                val closeRequester = remember { FocusRequester() }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        versionTitle,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = ComposeColor.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        CREDIT_TEXT,
                        fontSize = 13.sp,
                        color = TvColors.secondaryText,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        deviceInfo,
                        fontSize = 12.sp,
                        color = TvColors.secondaryText,
                    )
                    Spacer(Modifier.height(12.dp))
                    Box(
                        Modifier
                            .size(168.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(ComposeColor.White)
                            .padding(9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = targetUrl,
                            modifier = Modifier.size(150.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(targetUrl, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ComposeColor.White)
                    Spacer(Modifier.height(12.dp))
                    if (!discord) {
                        ButtonRow(
                            label = context.getString(R.string.about_contributors),
                            icon = R.drawable.tv_ic_person,
                            alignStart = false,
                            onClick = {
                                dismiss()
                                showContributors(context)
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                        ButtonRow(
                            label = context.getString(R.string.tv_about_changelog),
                            icon = R.drawable.tv_ic_list,
                            alignStart = false,
                            onClick = {
                                dismiss()
                                TvChangelog.show(context)
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    ButtonRow(
                        label = context.getString(R.string.close_player),
                        modifier = Modifier.focusRequester(closeRequester),
                        onClick = dismiss,
                    )
                }
                LaunchedEffect(Unit) {
                    runCatching { closeRequester.requestFocus() }
                }
            }
        }
    }

    fun showContributors(context: Context) {
        val title = context.getString(R.string.about_contributors)
        TvDialogs.show(context) { dismiss ->
            SidePanel(title = title, width = 460.dp, scrollable = true) {
                val firstRequester = remember { FocusRequester() }
                val localCtx = LocalContext.current
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = context.getString(R.string.about_contributors_summary),
                        fontSize = 13.sp,
                        color = TvColors.secondaryText,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    CONTRIBUTORS.forEachIndexed { index, contributor ->
                        FocusRow(
                            modifier = if (index == 0) Modifier.focusRequester(firstRequester) else Modifier,
                            onClick = {
                                dismiss()
                                showContributorProfileQr(context, contributor)
                            },
                        ) { focused ->
                            val nameColor = if (focused) TvColors.onFocused else ComposeColor.White
                            val descColor = if (focused) TvColors.onFocused.copy(alpha = 0.78f) else TvColors.secondaryText
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(ComposeColor(0xFF282834)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.tv_ic_person),
                                        contentDescription = null,
                                        tint = ComposeColor(0x99FFFFFF),
                                        modifier = Modifier.size(22.dp),
                                    )
                                    AsyncImage(
                                        model = remember(contributor.avatarUrl) {
                                            ImageRequest.Builder(localCtx)
                                                .data(contributor.avatarUrl)
                                                .crossfade(true)
                                                .build()
                                        },
                                        contentDescription = contributor.username,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                                    )
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "@${contributor.username}",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = nameColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = localCtx.getString(contributor.contributionRes),
                                        fontSize = 13.sp,
                                        color = descColor,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    ButtonRow(
                        label = context.getString(R.string.close_player),
                        onClick = dismiss,
                    )
                }
                LaunchedEffect(Unit) {
                    runCatching { firstRequester.requestFocus() }
                }
            }
        }
    }

    private fun showContributorProfileQr(context: Context, contributor: Contributor) {
        val qrBitmap = QrCode.encode(contributor.profileUrl, 520)
        TvDialogs.show(context) { dismiss ->
            SidePanel(title = "@${contributor.username}", scrollable = true) {
                val closeRequester = remember { FocusRequester() }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = context.getString(contributor.contributionRes),
                        fontSize = 14.sp,
                        color = TvColors.secondaryText,
                    )
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier
                            .size(168.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(ComposeColor.White)
                            .padding(9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = contributor.profileUrl,
                            modifier = Modifier.size(150.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(contributor.profileUrl, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ComposeColor.White)
                    Spacer(Modifier.height(14.dp))
                    ButtonRow(
                        label = context.getString(R.string.close_player),
                        modifier = Modifier.focusRequester(closeRequester),
                        onClick = dismiss,
                    )
                }
                LaunchedEffect(Unit) {
                    runCatching { closeRequester.requestFocus() }
                }
            }
        }
    }
}

