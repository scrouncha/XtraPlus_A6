package com.github.andreyasadchy.xtra.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.github.andreyasadchy.xtra.model.VideoQuality
import org.junit.Test
import kotlin.io.encoding.Base64

class CastUrlsTest {

    private val variant = "#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,CODECS=\"avc1.64002A,mp4a.40.2\"\n" +
            "https://euc13.playlist.ttvnw.net/v1/playlist/abc.m3u8"

    private fun decode(dataUrl: String) =
        Base64.decode(dataUrl.removePrefix("data:application/x-mpegURL;base64,")).decodeToString()

    @Test
    fun smallPlaylistIsEncodedAsIs() {
        val playlist = "#EXTM3U\n#EXT-X-SESSION-DATA:DATA-ID=\"x\",VALUE=\"y\"\n$variant"
        val url = CastUrls.hlsDataUrl(playlist)!!
        assertTrue(url.startsWith("data:application/x-mpegURL;base64,"))
        assertEquals(playlist, decode(url))
    }

    @Test
    fun sessionDataIsDroppedWhenTooBig() {
        val sessionData = "#EXT-X-SESSION-DATA:DATA-ID=\"big\",VALUE=\"${"a".repeat(40_000)}\""
        val playlist = "#EXTM3U\n$sessionData\n$variant"
        val url = CastUrls.hlsDataUrl(playlist)
        assertNotNull(url)
        val decoded = decode(url!!)
        assertFalse(decoded.contains("SESSION-DATA"))
        assertTrue(decoded.contains("playlist.ttvnw.net"))
        assertTrue(url.length <= CastUrls.MAX_DATA_URL_LENGTH)
    }

    @Test
    fun hugePlaylistIsRefused() {
        val playlist = "#EXTM3U\n" + (1..2000).joinToString("\n") { variant }
        assertNull(CastUrls.hlsDataUrl(playlist))
    }

    @Test
    fun firstVideoVariantIsPicked() {
        val playlist = "#EXTM3U\n" +
                "#EXT-X-MEDIA:TYPE=VIDEO,GROUP-ID=\"chunked\",NAME=\"1080p60\"\n" +
                "$variant\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,CODECS=\"avc1.4D401F,mp4a.40.2\"\n" +
                "https://euc13.playlist.ttvnw.net/v1/playlist/720.m3u8"
        assertEquals("https://euc13.playlist.ttvnw.net/v1/playlist/abc.m3u8", CastUrls.firstVariantUrl(playlist))
    }

    @Test
    fun audioOnlyVariantIsSkipped() {
        val playlist = "#EXTM3U\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=160000,CODECS=\"mp4a.40.2\"\nhttps://x.playlist.ttvnw.net/audio.m3u8\n" +
                variant
        assertEquals("https://euc13.playlist.ttvnw.net/v1/playlist/abc.m3u8", CastUrls.firstVariantUrl(playlist))
        assertNull(CastUrls.firstVariantUrl("#EXTM3U\n"))
    }

    @Test
    fun clipPrefersH264UpTo1080p() {
        val qualities = listOf(
            VideoQuality("1440p60", 1440, 60f, codecs = "avc1.640033", url = "https://clip/1440.mp4"),
            VideoQuality("1080p60", 1080, 60f, codecs = "hev1.1.6.L120", url = "https://clip/1080-hevc.mp4"),
            VideoQuality("1080p60", 1080, 60f, codecs = "avc1.64002A", url = "https://clip/1080.mp4"),
            VideoQuality("720p60", 720, 60f, codecs = "avc1.4D401F", url = "https://clip/720.mp4"),
            VideoQuality(VideoQuality.AUDIO_ONLY_QUALITY),
        )
        assertEquals("https://clip/1080.mp4", CastUrls.pickClipQuality(qualities)?.url)
        assertEquals("https://clip/1440.mp4", CastUrls.pickClipQuality(qualities.take(2))?.url)
        assertEquals("https://clip/1080-hevc.mp4", CastUrls.pickClipQuality(listOf(qualities[1]))?.url)
        assertNull(CastUrls.pickClipQuality(listOf(VideoQuality(VideoQuality.AUDIO_ONLY_QUALITY))))
    }

    @Test
    fun syntheticAndLocalUrlsAreNotCastable() {
        assertTrue(CastUrls.isCastable("https://usher.ttvnw.net/api/channel/hls/x.m3u8"))
        assertTrue(CastUrls.isCastable(CastUrls.hlsDataUrl("#EXTM3U\n$variant")))
        assertFalse(CastUrls.isCastable("http://127.0.0.1:1234/tv_exp_vod/x/index.m3u8"))
        assertFalse(CastUrls.isCastable("file:///sdcard/video.mp4"))
        assertFalse(CastUrls.isCastable(null))
    }
}
