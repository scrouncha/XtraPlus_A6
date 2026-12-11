package com.github.andreyasadchy.xtra.cast

import android.content.Context
import android.util.Log
import com.github.andreyasadchy.xtra.XtraModule
import com.github.andreyasadchy.xtra.ui.player.BasePlaybackService
import com.github.andreyasadchy.xtra.ui.player.ExoPlayerService
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync

/**
 * What to send to the Cast device for what the player plays. Never the playlistUrl of the
 * service: it can be a synthetic address of the VOD ad blocker or of a proxy, and asks for the codecs of the phone.
 */
object CastMediaResolver {

    private const val TAG = "CastMediaResolver"

    /** Null when the content cannot be cast (VOD, downloaded video) or its address could not be loaded. */
    suspend fun resolve(context: Context, xtraModule: XtraModule, service: BasePlaybackService, positionMs: Long): CastMediaSpec? {
        return try {
            when (service.type) {
                BasePlaybackService.STREAM -> resolveStream(context, xtraModule, service)
                BasePlaybackService.CLIP -> resolveClip(service, positionMs)
                else -> null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cast address failed", e)
            null
        }
    }

    private suspend fun resolveStream(context: Context, xtraModule: XtraModule, service: BasePlaybackService): CastMediaSpec? {
        val login = service.channelLogin?.takeIf { it.isNotBlank() } ?: return null
        // a fresh master playlist, H.264 only (every Cast device plays it), without the ad blocker of the phone
        val masterUrl = ExoPlayerService.loadStreamPlaylistUrl(
            context = context,
            xtraModule = xtraModule,
            channelLogin = login,
            streamProxy = null,
            supportedCodecsOverride = "h264",
            allowSwapPlus = false,
        )
        val playlist = withContext(Dispatchers.IO) {
            xtraModule.okHttpClient.value.newCall(Request.Builder().url(masterUrl).build()).executeAsync().use { response ->
                if (!response.isSuccessful) null else response.body.string()
            }
        } ?: return null
        if (!playlist.startsWith("#EXTM3U")) return null
        // usher allows only twitch.tv origins: the master playlist goes inside the message, the variants are open to all
        val url = CastUrls.hlsDataUrl(playlist) ?: CastUrls.firstVariantUrl(playlist)
        if (!CastUrls.isCastable(url)) return null
        return CastMediaSpec(
            url = url!!,
            mimeType = CastMediaSpec.MIME_HLS,
            live = true,
            contentKind = CastMediaSpec.Kind.STREAM,
            contentId = login,
            title = service.channelName ?: login,
            subtitle = service.title,
            imageUrl = TwitchApiHelper.getStreamThumbnail(service.thumbnail),
        )
    }

    private fun resolveClip(service: BasePlaybackService, positionMs: Long): CastMediaSpec? {
        val clipId = service.clipId ?: return null
        val url = CastUrls.pickClipQuality(service.qualities)?.url
        if (!CastUrls.isCastable(url)) return null
        return CastMediaSpec(
            url = url!!,
            mimeType = CastMediaSpec.MIME_MP4,
            live = false,
            contentKind = CastMediaSpec.Kind.CLIP,
            contentId = clipId,
            title = service.title,
            subtitle = service.channelName,
            imageUrl = service.thumbnail,
            startPositionMs = positionMs.coerceAtLeast(0L),
        )
    }

    /** The id the receiver content is recognized by (customData), for what the player plays now. */
    fun contentOf(service: BasePlaybackService?): Pair<CastMediaSpec.Kind, String>? = when (service?.type) {
        BasePlaybackService.STREAM -> service.channelLogin?.takeIf { it.isNotBlank() }?.let { CastMediaSpec.Kind.STREAM to it }
        BasePlaybackService.CLIP -> service.clipId?.let { CastMediaSpec.Kind.CLIP to it }
        else -> null
    }
}
