package com.github.andreyasadchy.xtra.util

import com.github.andreyasadchy.xtra.model.VideoQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * On-demand unlisted VOD recovery helper powered by the public vodvod.top stream index
 * and Twitch's public VOD CDN URL format (SHA-1 prefix of `<login>_<streamId>_<epochSec>`).
 * Runs strictly on user demand from a channel's Videos tab and cancels all in-flight probes
 * immediately upon first hit or dialog dismissal.
 */
object VodRecoveryHelper {

    private const val VODVOD_API_BASE = "https://api.vodvod.top/channels/@"
    private const val MAX_RECENT_STREAMS = 25
    private const val DEFAULT_MAX_OFFSET_SEC = 30
    private const val PROBE_CONCURRENCY = 16

    val CDN_DOMAINS: List<String> = listOf(
        "https://d2nvs31859zcd8.cloudfront.net/",
        "https://d1m7jfoe9zdc1j.cloudfront.net/",
        "https://d3vd9lfkzbru3h.cloudfront.net/",
        "https://d2aba1wr3818hz.cloudfront.net/",
        "https://d3c27h4odz752x.cloudfront.net/",
        "https://dgeft87wbj63p.cloudfront.net/",
        "https://ds0h3roq6wcgc.cloudfront.net/",
        "https://ddacn6pr5v0tl.cloudfront.net/",
        "https://d3aqoihi2n8ty8.cloudfront.net/",
        "https://d3fi1amfgojobc.cloudfront.net/",
        "https://d3stzm2eumvgb4.cloudfront.net/",
        "https://d2vi6trrdongqn.cloudfront.net/",
        "https://d1ndex63qxojbr.cloudfront.net/",
        "https://vod-secure.twitch.tv/",
        "https://vod-metro.twitch.tv/",
        "https://vod-pop-secure.twitch.tv/",
    )

    private val TRANSCODED_QUALITIES: List<String> = listOf(
        "1080p60",
        "1080p30",
        "720p60",
        "720p30",
        "480p30",
        "360p30",
        "160p30",
        "audio_only",
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class RecoveredStreamEntry(
        val streamId: String,
        val startTimeIso: String,
        val startEpochSec: Long,
        val title: String?,
        val durationSeconds: Int?,
    )

    data class RecoveredVodResult(
        val entry: RecoveredStreamEntry,
        val baseDirectoryUrl: String,
        val qualities: List<VideoQuality>,
    )

    data class PublishedVodRef(
        val videoId: String?,
        val createdAtIso: String?,
        val animatedPreviewUrl: String?,
        val thumbnailUrl: String?,
    )

    /**
     * Returns true when [entry] matches a VOD that is already publicly listed on the channel's Videos tab:
     * first by exact `streamId` embedded inside Twitch's `animatedPreviewUrl` / `thumbnailUrl` (`_<streamId>_`),
     * then by matching broadcast start timestamp within [timestampToleranceSec] seconds.
     */
    fun isPublishedVod(
        entry: RecoveredStreamEntry,
        publishedVods: Collection<PublishedVodRef>,
        timestampToleranceSec: Long = 120L,
    ): Boolean {
        if (publishedVods.isEmpty()) return false
        val idToken = "_${entry.streamId}_"
        for (ref in publishedVods) {
            if (!ref.videoId.isNullOrBlank() && ref.videoId.trim() == entry.streamId) {
                return true
            }
            if (ref.animatedPreviewUrl?.contains(idToken) == true || ref.thumbnailUrl?.contains(idToken) == true) {
                return true
            }
            val publishedEpoch = ref.createdAtIso?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { Instant.parseOrNull(it)?.epochSeconds }
            if (publishedEpoch != null && kotlin.math.abs(publishedEpoch - entry.startEpochSec) <= timestampToleranceSec) {
                return true
            }
        }
        return false
    }

    /** Filters out streams that are already published on the channel's Videos tab, keeping only unlisted/hidden VODs. */
    fun filterUnlistedStreams(
        entries: List<RecoveredStreamEntry>,
        publishedVods: Collection<PublishedVodRef>,
        timestampToleranceSec: Long = 120L,
    ): List<RecoveredStreamEntry> {
        if (publishedVods.isEmpty()) return entries
        return entries.filterNot { isPublishedVod(it, publishedVods, timestampToleranceSec) }
    }

    /**
     * Computes the 20-character lowercase hex SHA-1 prefix used by Twitch VOD CDN paths:
     * `sha1("<channel_login>_<stream_id>_<unix_epoch_seconds>")[0..19]`.
     */
    fun computeVodSha1Prefix(channelLogin: String, streamId: String, epochSec: Long): String {
        val normalizedLogin = channelLogin.trim().lowercase(Locale.US)
        val normalizedStreamId = streamId.trim()
        val base = "${normalizedLogin}_${normalizedStreamId}_$epochSec"
        val digest = MessageDigest.getInstance("SHA-1").digest(base.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(40)
        for (b in digest) {
            hex.append(String.format(Locale.US, "%02x", b))
        }
        return hex.substring(0, 20)
    }

    /** Builds the base CDN directory URL for a candidate stream timestamp on a given CDN domain. */
    fun buildVodDirectoryUrl(domain: String, channelLogin: String, streamId: String, epochSec: Long): String {
        val normalizedDomain = if (domain.endsWith("/")) domain else "$domain/"
        val normalizedLogin = channelLogin.trim().lowercase(Locale.US)
        val normalizedStreamId = streamId.trim()
        val hash = computeVodSha1Prefix(normalizedLogin, normalizedStreamId, epochSec)
        return "${normalizedDomain}${hash}_${normalizedLogin}_${normalizedStreamId}_${epochSec}/"
    }

    /** Builds the HLS media playlist URL (`index-dvr.m3u8`) for a quality folder inside a VOD CDN directory. */
    fun buildVodPlaylistUrl(baseDirectoryUrl: String, qualityFolder: String = "chunked"): String {
        val base = if (baseDirectoryUrl.endsWith("/")) baseDirectoryUrl else "$baseDirectoryUrl/"
        return "${base}${qualityFolder}/index-dvr.m3u8"
    }

    /**
     * Builds search timestamp offsets radiating outward from 0 (`[0, 1, -1, 2, -2, ...]`) so exact
     * timestamps and small 1-5s Twitch start drifts are discovered first.
     */
    fun buildTimestampOffsets(maxOffsetSec: Int = DEFAULT_MAX_OFFSET_SEC): List<Long> {
        val clamped = maxOffsetSec.coerceAtLeast(0)
        val offsets = ArrayList<Long>(clamped * 2 + 1)
        offsets.add(0L)
        for (delta in 1..clamped) {
            offsets.add(delta.toLong())
            offsets.add(-delta.toLong())
        }
        return offsets
    }

    /** Parses the JSON array returned by `https://api.vodvod.top/channels/@<login>`. */
    fun parseVodVodResponse(jsonText: String, maxItems: Int = MAX_RECENT_STREAMS): List<RecoveredStreamEntry> {
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull() as? JsonArray ?: return emptyList()
        val seenIds = HashSet<String>()
        val parsed = ArrayList<RecoveredStreamEntry>()
        for (element in root) {
            val obj = element as? JsonObject ?: continue
            val metadata = obj["Metadata"] as? JsonObject ?: obj
            val streamId = metadata["StreamID"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val startTimeIso = metadata["StartTime"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (streamId.isEmpty() || startTimeIso.isEmpty() || !seenIds.add(streamId)) continue
            val epochSec = Instant.parseOrNull(startTimeIso)?.epochSeconds ?: continue
            if (epochSec <= 0L) continue
            val title = metadata["TitleAtStart"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val durationSeconds = extractDurationSeconds(metadata)
            parsed.add(
                RecoveredStreamEntry(
                    streamId = streamId,
                    startTimeIso = startTimeIso,
                    startEpochSec = epochSec,
                    title = title,
                    durationSeconds = durationSeconds,
                )
            )
        }
        return parsed
            .sortedByDescending { it.startEpochSec }
            .take(maxItems.coerceAtLeast(1))
    }

    private fun extractDurationSeconds(metadata: JsonObject): Int? {
        val raw = metadata["HlsDurationSeconds"] ?: return null
        return when (raw) {
            is JsonObject -> {
                val valid = raw["Valid"]?.jsonPrimitive?.booleanOrNull ?: true
                if (!valid) return null
                raw["Float64"]?.jsonPrimitive?.doubleOrNull?.roundToInt()?.takeIf { it > 0 }
            }
            is JsonPrimitive -> raw.doubleOrNull?.roundToInt()?.takeIf { it > 0 }
            else -> null
        }
    }

    /** Formats a VOD duration in seconds as `Xh Ym` or `Ym` for compact list subtitles. */
    fun formatDuration(seconds: Int?): String? {
        val total = seconds?.takeIf { it > 0 } ?: return null
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        return when {
            hours > 0 && minutes > 0 -> "${hours}h ${minutes}m"
            hours > 0 -> "${hours}h"
            minutes > 0 -> "${minutes}m"
            else -> "${total}s"
        }
    }

    /** Builds ordered [VideoQuality] entries from a confirmed base VOD CDN directory and available transcoded folders. */
    fun buildQualityList(baseDirectoryUrl: String, availableFolders: Collection<String>): List<VideoQuality> {
        val result = mutableListOf(
            VideoQuality(
                name = VideoQuality.SOURCE_QUALITY,
                url = buildVodPlaylistUrl(baseDirectoryUrl, "chunked"),
            )
        )
        val transcoded = availableFolders
            .filter { !it.equals("chunked", ignoreCase = true) && !it.startsWith("audio", ignoreCase = true) }
            .map { folder ->
                val parts = folder.split("p")
                val resolution = parts.getOrNull(0)?.takeWhile { it.isDigit() }?.toIntOrNull()
                val frameRate = parts.getOrNull(1)?.takeWhile { it.isDigit() }?.toIntOrNull()?.toFloat() ?: 30f
                VideoQuality(
                    name = folder,
                    resolution = resolution,
                    frameRate = frameRate,
                    url = buildVodPlaylistUrl(baseDirectoryUrl, folder),
                )
            }
            .sortedWith(compareByDescending<VideoQuality> { it.resolution ?: 0 }.thenByDescending { it.frameRate ?: 0f })
        result.addAll(transcoded)

        if (availableFolders.any { it.equals("audio_only", ignoreCase = true) }) {
            result.add(
                VideoQuality(
                    name = VideoQuality.AUDIO_ONLY_QUALITY,
                    url = buildVodPlaylistUrl(baseDirectoryUrl, "audio_only"),
                )
            )
        }
        return result
    }

    /** Fetches recent stream records for [channelLogin] from `api.vodvod.top`. */
    suspend fun fetchRecentStreams(
        client: OkHttpClient,
        channelLogin: String,
    ): Result<List<RecoveredStreamEntry>> = withContext(Dispatchers.IO) {
        val login = channelLogin.trim().lowercase(Locale.US)
        if (login.isEmpty()) return@withContext Result.success(emptyList())
        val apiClient = client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url("$VODVOD_API_BASE$login")
            .header("Accept", "application/json")
            .get()
            .build()
        try {
            val (code, body) = executeCallForBody(apiClient, request)
            when {
                code == 404 -> Result.success(emptyList())
                code in 200..299 && body != null -> Result.success(parseVodVodResponse(body))
                else -> Result.failure(IOException("HTTP $code"))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Searches Twitch's public VOD CDN domains for a recoverable HLS playlist matching [entry].
     * Checks offset `0` first across all known domains, then radiates outward across `±1..±maxOffsetSec`
     * with bounded concurrency, cancelling all remaining probes immediately on the first HTTP 200 hit.
     */
    suspend fun resolveRecoverableVod(
        client: OkHttpClient,
        channelLogin: String,
        entry: RecoveredStreamEntry,
        maxOffsetSec: Int = DEFAULT_MAX_OFFSET_SEC,
    ): RecoveredVodResult? = withContext(Dispatchers.IO) {
        val login = channelLogin.trim().lowercase(Locale.US)
        if (login.isEmpty() || entry.streamId.isBlank() || entry.startEpochSec <= 0L) return@withContext null

        val probeClient = client.newBuilder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3500, TimeUnit.MILLISECONDS)
            .build()

        val offsets = buildTimestampOffsets(maxOffsetSec)
        val baseDir = findReachableBaseDirectory(probeClient, login, entry.streamId, entry.startEpochSec, offsets)
            ?: return@withContext null

        val availableTranscodes = probeAvailableTranscodes(probeClient, baseDir)
        val qualities = buildQualityList(baseDir, availableTranscodes)
        RecoveredVodResult(
            entry = entry,
            baseDirectoryUrl = baseDir,
            qualities = qualities,
        )
    }

    private suspend fun findReachableBaseDirectory(
        probeClient: OkHttpClient,
        channelLogin: String,
        streamId: String,
        startEpochSec: Long,
        offsets: List<Long>,
    ): String? {
        // Wave 1: exact start timestamp (offset = 0) across all CDN domains
        probeBatchForHit(probeClient, channelLogin, streamId, startEpochSec, listOf(0L))?.let { return it }

        // Wave 2+: radiate outward in small offset pairs (+1/-1, +2/-2, ...) to stay light on TV hardware
        val remaining = offsets.drop(1)
        var index = 0
        while (index < remaining.size) {
            val wave = remaining.subList(index, (index + 2).coerceAtMost(remaining.size))
            probeBatchForHit(probeClient, channelLogin, streamId, startEpochSec, wave)?.let { return it }
            index += 2
        }
        return null
    }

    private suspend fun probeBatchForHit(
        probeClient: OkHttpClient,
        channelLogin: String,
        streamId: String,
        startEpochSec: Long,
        offsets: List<Long>,
    ): String? = coroutineScope {
        val winner = CompletableDeferred<String?>()
        val semaphore = Semaphore(PROBE_CONCURRENCY)
        val jobs = ArrayList<kotlinx.coroutines.Job>(offsets.size * CDN_DOMAINS.size)

        for (offset in offsets) {
            val epoch = startEpochSec + offset
            if (epoch <= 0L) continue
            for (domain in CDN_DOMAINS) {
                val baseDir = buildVodDirectoryUrl(domain, channelLogin, streamId, epoch)
                val playlistUrl = buildVodPlaylistUrl(baseDir, "chunked")
                jobs += launch {
                    if (winner.isCompleted) return@launch
                    val ok = semaphore.withPermit {
                        if (winner.isCompleted) false else headReturns200(probeClient, playlistUrl)
                    }
                    if (ok && winner.complete(baseDir)) {
                        // Cancel sibling probes immediately on first hit
                        jobs.forEach { if (it !== coroutineContext[kotlinx.coroutines.Job]) it.cancel() }
                    }
                }
            }
        }

        launch {
            jobs.forEach { it.join() }
            if (!winner.isCompleted) {
                winner.complete(null)
            }
        }

        winner.await().also {
            jobs.forEach { it.cancel() }
        }
    }

    private suspend fun probeAvailableTranscodes(
        probeClient: OkHttpClient,
        baseDirectoryUrl: String,
    ): List<String> = coroutineScope {
        val fastClient = probeClient.newBuilder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(1500, TimeUnit.MILLISECONDS)
            .callTimeout(2000, TimeUnit.MILLISECONDS)
            .build()
        TRANSCODED_QUALITIES.map { folder ->
            async {
                val ok = headReturns200(fastClient, buildVodPlaylistUrl(baseDirectoryUrl, folder))
                if (ok) folder else null
            }
        }.awaitAll().filterNotNull()
    }

    private suspend fun headReturns200(client: OkHttpClient, url: String): Boolean {
        val request = Request.Builder()
            .url(url)
            .head()
            .build()
        return try {
            executeCallForCode(client, request) in 200..299
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun executeCallForCode(client: OkHttpClient, request: Request): Int =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val code = response.code
                    response.close()
                    if (cont.isActive) cont.resume(code)
                }
            })
        }

    private suspend fun executeCallForBody(client: OkHttpClient, request: Request): Pair<Int, String?> =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val code = res.code
                        val body = if (code in 200..299) res.body.string() else null
                        if (cont.isActive) cont.resume(code to body)
                    }
                }
            })
        }
}
