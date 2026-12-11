package com.github.andreyasadchy.xtra.cast

import com.github.andreyasadchy.xtra.model.VideoQuality
import kotlin.io.encoding.Base64

object CastUrls {

    /** A Cast message is limited to 64 KB; leave room for the metadata and the rest of the LOAD request. */
    const val MAX_DATA_URL_LENGTH = 48 * 1024

    private const val HLS_DATA_PREFIX = "data:application/x-mpegURL;base64,"

    /**
     * The Default Media Receiver cannot fetch a Twitch master playlist (usher allows only twitch.tv origins), but it plays
     * one handed over as a data: URL: the variant playlists inside are absolute and served with CORS open to everyone.
     * Returns null when the playlist does not fit in a Cast message even without its session data.
     */
    fun hlsDataUrl(playlist: String): String? {
        val full = HLS_DATA_PREFIX + Base64.encode(playlist.encodeToByteArray())
        if (full.length <= MAX_DATA_URL_LENGTH) return full
        val trimmed = playlist.lineSequence()
            .filterNot { it.startsWith("#EXT-X-SESSION-DATA") }
            .joinToString("\n")
        return (HLS_DATA_PREFIX + Base64.encode(trimmed.encodeToByteArray()))
            .takeIf { it.length <= MAX_DATA_URL_LENGTH }
    }

    /**
     * The first video variant of a master playlist (Twitch lists the best first): the fallback when the master playlist
     * does not fit in a data: URL. A variant playlist is served with CORS open to everyone.
     */
    fun firstVariantUrl(masterPlaylist: String): String? {
        val lines = masterPlaylist.lines().map { it.trim() }
        lines.forEachIndexed { index, line ->
            if (line.startsWith("#EXT-X-STREAM-INF") && line.contains("RESOLUTION=")) {
                val uri = lines.drop(index + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                if (uri != null && uri.startsWith("http")) return uri
            }
        }
        return null
    }

    /** H.264 plays on every Cast device, 1080p at most; HEVC / AV1 only when nothing else is there. */
    fun pickClipQuality(qualities: List<VideoQuality>?): VideoQuality? {
        val playable = qualities.orEmpty().filter { !it.url.isNullOrBlank() && it.name != VideoQuality.AUDIO_ONLY_QUALITY }
        val h264 = playable.filter { it.codecs == null || it.codecs.startsWith("avc1") }
        return h264.filter { (it.resolution ?: 0) <= 1080 }.maxByOrNull { it.resolution ?: 0 }
            ?: h264.minByOrNull { it.resolution ?: Int.MAX_VALUE }
            ?: playable.firstOrNull()
    }

    /** What a Cast device can open itself: no synthetic address of the VOD ad blocker, no local file. */
    fun isCastable(url: String?): Boolean =
        url != null && !url.contains("/tv_exp_vod/") &&
                (url.startsWith("https://") || url.startsWith("http://") || url.startsWith(HLS_DATA_PREFIX))
}
