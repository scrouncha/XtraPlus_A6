package com.github.andreyasadchy.xtra.ui.tv

import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageResult
import com.github.andreyasadchy.xtra.model.ui.Stream
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Twitch makes the thumbnail of a stream a few minutes after it starts (sometimes 15+ minutes): until then it redirects
 * to a grey camera image ("404_preview"). We intercept that redirect on the fly during the normal image fetch (zero
 * extra HEAD requests, works regardless of stream uptime) and let [PreviewInterceptor] substitute the channel avatar.
 */
object TvThumbnails {

    private const val PLACEHOLDER_KEEP_MS = 120_000L
    /** Thumbnail URL cache bucket (3 minutes) so returning to lists hits Coil cache cleanly. */
    private const val STAMP_BUCKET_MS = 3 * 60_000L

    /** Maximum cached channel/check entries kept in memory across long sessions. */
    private const val MAX_CACHE_ENTRIES = 600

    private class Channel(val image: String?)
    private class Check(val at: Long)

    private val channels = HashMap<String, Channel>()
    private val placeholders = HashMap<String, Check>()

    /** The picture of the channel, used when its live thumbnail does not exist yet. */
    fun remember(stream: Stream) {
        val login = stream.channelLogin?.lowercase() ?: return
        val image = stream.channelImage?.takeIf { it.isNotBlank() } ?: return
        synchronized(channels) {
            if (channels.size >= MAX_CACHE_ENTRIES && !channels.containsKey(login)) {
                channels.clear()
            }
            channels[login] = Channel(image)
        }
    }

    /**
     * Picture of the card: the thumbnail. Twitch keeps the same address for a new thumbnail: a 3-minute stamp
     * refreshes previews periodically while preserving instant Coil memory/disk cache hits between screens.
     */
    fun picture(stream: Stream, thumbnail: String?): String? {
        remember(stream)
        return withStamp(thumbnail, minute())
    }

    /** Login of a stream thumbnail address of Twitch ("…/previews-ttv/live_user_<login>-1280x720.jpg"), else null. */
    internal fun loginOf(url: String): String? {
        if (!url.contains("/previews-ttv/live_user_")) return null
        return url.substringAfter("live_user_").substringBefore('?').substringBeforeLast('-').lowercase().takeIf { it.isNotBlank() }
    }

    internal fun isPlaceholderRedirectUrl(requestedUrl: String, targetUrl: String?): Boolean {
        if (loginOf(requestedUrl) == null) return false
        return targetUrl?.contains("404_preview", ignoreCase = true) == true
    }

    fun hasFallbackImage(url: String): Boolean {
        val login = loginOf(url) ?: return false
        return synchronized(channels) { !channels[login]?.image.isNullOrBlank() }
    }

    fun markPlaceholder(url: String, nowMs: Long = System.currentTimeMillis()) {
        val key = url.substringBefore('?')
        synchronized(placeholders) {
            if (placeholders.size >= MAX_CACHE_ENTRIES && !placeholders.containsKey(key)) {
                placeholders.entries.removeAll { (_, c) -> nowMs - c.at >= PLACEHOLDER_KEEP_MS }
                if (placeholders.size >= MAX_CACHE_ENTRIES) {
                    placeholders.clear()
                }
            }
            placeholders[key] = Check(nowMs)
        }
    }

    fun isKnownPlaceholder(url: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val key = url.substringBefore('?')
        return synchronized(placeholders) {
            val entry = placeholders[key] ?: return false
            if (nowMs - entry.at < PLACEHOLDER_KEEP_MS) {
                true
            } else {
                placeholders.remove(key)
                false
            }
        }
    }

    @Volatile
    private var imageClientPair: Pair<OkHttpClient, OkHttpClient>? = null

    /**
     * Returns an OkHttpClient sharing [base]'s connection pool and dispatcher, with a zero-overhead interceptor
     * that catches Twitch's `302 -> 404_preview` grey camera redirect on the fly (even before downloading the
     * placeholder JPEG) when a channel avatar fallback is available.
     */
    fun wrapOkHttpClientForImages(base: OkHttpClient): OkHttpClient {
        imageClientPair?.let { (cachedBase, derived) ->
            if (cachedBase === base) return derived
        }
        val derived = base.newBuilder()
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                val reqUrl = req.url.toString()
                val response = chain.proceed(req)
                val location = if (response.isRedirect) response.header("Location") else null
                if (location != null && isPlaceholderRedirectUrl(reqUrl, location) && hasFallbackImage(reqUrl)) {
                    markPlaceholder(reqUrl)
                    response.close()
                    return@addNetworkInterceptor Response.Builder()
                        .request(req)
                        .protocol(response.protocol)
                        .code(404)
                        .message("Twitch preview placeholder")
                        .body("".toResponseBody(null))
                        .build()
                }
                response
            }
            .addInterceptor { chain ->
                val req = chain.request()
                val reqUrl = req.url.toString()
                val response = chain.proceed(req)
                val finalUrl = response.request.url.toString()
                if (isPlaceholderRedirectUrl(reqUrl, finalUrl) && hasFallbackImage(reqUrl)) {
                    markPlaceholder(reqUrl)
                    response.close()
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(response.protocol)
                        .code(404)
                        .message("Twitch preview placeholder")
                        .body("".toResponseBody(null))
                        .build()
                }
                response
            }
            .build()
        imageClientPair = base to derived
        return derived
    }

    /** In the image loader of the app: a stream thumbnail Twitch has not made yet is replaced by the picture of the channel. */
    class PreviewInterceptor : Interceptor {
        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val request = chain.request
            val url = request.data as? String ?: return chain.proceed()
            val login = loginOf(url) ?: return chain.proceed()
            val image = synchronized(channels) { channels[login]?.image } ?: return chain.proceed()
            if (request.networkCachePolicy != CachePolicy.DISABLED && isKnownPlaceholder(url)) {
                return chain.withRequest(request.newBuilder().data(image).build()).proceed()
            }
            val result = chain.proceed()
            if (result is ErrorResult && isKnownPlaceholder(url)) {
                return chain.withRequest(request.newBuilder().data(image).build()).proceed()
            }
            return result
        }
    }

    fun minute() = System.currentTimeMillis() / STAMP_BUCKET_MS

    fun withStamp(url: String?, stamp: Long): String? {
        if (url.isNullOrBlank() || url.contains("404_preview")) return url
        return url + (if (url.contains('?')) "&" else "?") + "t=" + stamp
    }

    /** Addresses the cards may have loaded for this thumbnail, the newest first (the last 8 buckets, both sizes). */
    fun cachedCandidates(thumbnail: String): List<String> {
        val variants = listOf(thumbnail, thumbnail.replace("1280x720", "640x360")).distinct()
        val now = minute()
        return (0L..8L).flatMap { back -> variants.mapNotNull { withStamp(it, now - back) } } + variants
    }
}
