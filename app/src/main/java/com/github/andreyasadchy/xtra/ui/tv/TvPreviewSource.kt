package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.player.lowlatency.OkHttpDataSource
import com.github.andreyasadchy.xtra.ui.player.ExoPlayerService
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Playlist resolver and lightweight player for TV live previews (Home, Following, PiP) and MultiStream backups:
 * - Tries connected `web/popout` over OkHttp first (matching XtraPlus Desktop & main stream startup: ~300 ms,
 *   zero double `usher.ttvnw.net` fetch, and avoids anonymous-only IP ad bursts).
 * - Verifies the exact target video variant (`360p`/`160p`/`480p`) directly and passes that verified media URL to
 *   ExoPlayer instead of re-querying a multivariant playlist.
 * - Falls back to fast anonymous probing (1st alone, then pairs of 2, short timeout) over stateless OkHttp without
 *   touching public HLS proxies during browsing.
 */
object TvPreviewSource {

    private const val PREVIEW_PROBE_TIMEOUT_MS = 2_200L
    private const val BACKUP_PROBE_TIMEOUT_MS = 2_600L

    /** Top fast direct anonymous candidates for live previews (never touches public HLS proxies while browsing). */
    internal val PREVIEW_ANONYMOUS_CANDIDATES: List<TvAdblockBackupPolicy.BackupCandidate> = listOf(
        TvAdblockBackupPolicy.BackupCandidate(
            platform = "android",
            playerType = "autoplay",
            clientIdOverride = TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID,
        ),
        TvAdblockBackupPolicy.BackupCandidate("web", "frontpage"),
        TvAdblockBackupPolicy.BackupCandidate("web", "site"),
        TvAdblockBackupPolicy.BackupCandidate("ios", "site"),
        TvAdblockBackupPolicy.BackupCandidate("ps5", "site"),
    )

    data class BackupPlaylist(
        val url: String,
        val adFree: Boolean,
    )

    private data class ProbedVariant(
        val variantUrl: String,
        val adFree: Boolean,
    )

    /** A list that plays previews: they are all released when a player opens or another screen previews. */
    interface Previewer {
        fun stopPreview()
        fun releasePreview() = stopPreview()
    }

    private val previewers = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Previewer, Boolean>())

    fun register(previewer: Previewer) {
        previewers.add(previewer)
    }

    /** Releases preview ExoPlayers held by other browsing screens so at most one preview player stays in RAM. */
    fun releaseOthers(active: Previewer) {
        previewers.toList().forEach {
            if (it !== active) {
                it.releasePreview()
            }
        }
    }

    /** Stops active preview playback across browsing screens without releasing warm players. */
    fun stopAll() {
        previewers.toList().forEach { it.stopPreview() }
    }

    /** Releases all preview ExoPlayers immediately (e.g. when entering a real player or backgrounding the app). */
    fun releaseAll() {
        previewers.toList().forEach { it.releasePreview() }
    }

    /** True while a player or the multi-stream is on screen: the lists behind it play no preview. */
    var suspended = false
        set(value) {
            field = value
            if (value) {
                releaseAll()
            }
        }

    /** Told when a preview with sound starts and stops, the stream kept in the background is silenced meanwhile. */
    var onPreviewSound: ((Boolean) -> Unit)? = null

    fun notifyPreviewSound(context: Context, playing: Boolean) {
        if (hasSound(context)) {
            onPreviewSound?.invoke(playing)
        }
    }

    /** Default delay between the focus on a card and the start of its preview (and card expansion). */
    const val START_DELAY = 250L

    fun startDelayMs(context: Context): Long =
        (context.prefs().getString(C.TV_PREVIEW_DELAY, "250")?.toLongOrNull() ?: START_DELAY)
            .coerceIn(250L, 10_000L)

    fun previewMaxSize(context: Context): Pair<Int, Int> {
        return when (context.prefs().getString(C.TV_PREVIEW_QUALITY, "360")) {
            "160" -> 284 to 160
            else -> 640 to 360
        }
    }

    /**
     * Picks the best playable landscape video variant URL up to [maxHeight] (ignoring portrait and `audio_only`
     * renditions). Returns [masterUrl] directly if [masterText] is already a media playlist.
     */
    internal fun pickPreviewVariantUrl(
        masterUrl: String,
        masterText: String,
        maxHeight: Int? = 360,
    ): String? = ExoPlayerService.pickClassicSwapVariantUrl(
        masterUrl = masterUrl,
        masterText = masterText,
        maxHeight = maxHeight,
    )

    /**
     * Builds the compact direct-only anonymous candidate list for live previews (zero public HLS proxies).
     * Promotes a direct session winner if present, never a proxy winner.
     */
    internal fun buildPreviewAnonymousCandidates(
        winnerKey: String? = null,
        winnerIsProxy: Boolean = false,
    ): List<TvAdblockBackupPolicy.BackupCandidate> {
        if (winnerKey.isNullOrBlank() || winnerIsProxy) return PREVIEW_ANONYMOUS_CANDIDATES
        return TvAdblockBackupPolicy.applyWinnerPriority(
            candidates = PREVIEW_ANONYMOUS_CANDIDATES,
            winnerKey = winnerKey,
            winnerIsProxy = false,
        )
    }

    /**
     * Player of the previews: 360p (or 160p on low-end TV boxes) with a 250 ms startup buffer, chunkless HLS
     * preparation, and stateless OkHttp playback for fast first frame rendering.
     */
    @OptIn(UnstableApi::class)
    fun createPlayer(context: Context): ExoPlayer {
        val wantSound = hasSound(context)
        val (maxWidth, maxHeight) = previewMaxSize(context)
        val app = context.applicationContext as XtraApp
        val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 2_000,
                /* maxBufferMs = */ 6_000,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 600,
            )
            .build()
        val statelessClient = app.xtraModule.okHttpClient.value.newBuilder()
            .cookieJar(CookieJar.NO_COOKIES)
            .build()
        val dataSourceFactory = OkHttpDataSource.Factory(statelessClient, null, null, null, null) { false }
        val mediaSourceFactory = HlsMediaSource.Factory(dataSourceFactory)
            .setAllowChunklessPreparation(true)
        return ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setVideoChangeFrameRateStrategy(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .build().also {
                it.volume = if (wantSound) 1f else 0f
                it.repeatMode = Player.REPEAT_MODE_OFF
                it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(maxWidth, maxHeight)
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, !wantSound)
                    .build()
            }
    }

    fun hasSound(context: Context) = context.prefs().getBoolean(C.UI_TV_PREVIEW_SOUND, false)

    private fun buildProbeClient(base: OkHttpClient, timeoutMs: Long): OkHttpClient =
        base.newBuilder()
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

    private suspend fun fetchTextAsync(client: OkHttpClient, url: String): String? = try {
        withContext(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).get().build()).executeAsync().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    private suspend fun probeMasterForVariant(
        client: OkHttpClient,
        masterUrl: String,
        maxHeight: Int?,
    ): ProbedVariant? {
        val masterText = fetchTextAsync(client, masterUrl) ?: return null
        val variantUrl = pickPreviewVariantUrl(masterUrl, masterText, maxHeight) ?: return null
        val isDirectMedia = variantUrl == masterUrl && !masterText.contains("#EXT-X-STREAM-INF:")
        val mediaText = if (isDirectMedia) masterText else (fetchTextAsync(client, variantUrl) ?: return null)
        val clean = ExoPlayerService.isBackupMediaPlaylistClean(variantUrl, mediaText)
        return ProbedVariant(variantUrl = variantUrl, adFree = clean)
    }

    private suspend fun fetchStreamCandidateUrl(
        context: Context,
        channelLogin: String,
        platform: String,
        playerType: String,
        supportedCodecs: String?,
        includeAccountToken: Boolean,
        clientIdOverride: String? = null,
        deviceIdOverride: String? = null,
    ): String? {
        val xtraModule = (context.applicationContext as XtraApp).xtraModule
        return try {
            val useAnonBackup = !includeAccountToken
            xtraModule.playerRepository.loadStreamPlaylistUrl(
                context = context,
                networkLibrary = C.OKHTTP,
                gqlHeaders = if (useAnonBackup) {
                    TwitchApiHelper.getAnonymousBackupGQLHeaders(context, platform, clientIdOverride)
                } else if (TwitchApiHelper.usesWebClientIdForPlatform(platform)) {
                    TwitchApiHelper.getGQLWebHeaders(context, true)
                } else {
                    TwitchApiHelper.getGQLHeaders(context, true)
                },
                channelLogin = channelLogin,
                platform = platform,
                playerType = playerType,
                supportedCodecs = supportedCodecs,
                proxyPlaybackAccessToken = false,
                proxyHost = null,
                proxyPort = null,
                proxyUser = null,
                proxyPassword = null,
                proxyTimeout = null,
                enableIntegrity = false,
                deviceIdOverride = if (useAnonBackup) {
                    deviceIdOverride ?: TwitchApiHelper.getAnonymousBackupDeviceId()
                } else {
                    null
                },
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getPlaylistUrl(
        context: Context,
        channelLogin: String,
        maxHeight: Int = previewMaxSize(context).second,
    ): String? {
        val app = context.applicationContext as XtraApp
        val xtraModule = app.xtraModule
        val prefs = context.prefs()
        val probeClient = buildProbeClient(xtraModule.okHttpClient.value, PREVIEW_PROBE_TIMEOUT_MS)
        val useCustomProxy = prefs.getBoolean(C.PLAYER_USE_CUSTOM_PROXY, false)
        val customProxyAdsOnly = useCustomProxy && prefs.getString(C.PLAYER_CUSTOM_PROXY_MODE, "0") == "1"
        val useStreamProxy = prefs.getBoolean(C.PLAYER_USE_STREAM_PROXY, false)
        val adblock = TvExperimentalAdblock.isSwapAdblockEnabled(context)

        var fallback: String? = null

        if (useCustomProxy) {
            val customProxies = runCatching {
                xtraModule.playerRepository.getCustomProxies()
                    .filter { it.enabled && !it.url.isNullOrBlank() }
                    .sortedBy { it.position }
            }.getOrDefault(emptyList())
            for (proxy in customProxies) {
                val url = ExoPlayerService.buildCustomProxyUrl(context, proxy, channelLogin) ?: continue
                val host = TvAdblockBackupPolicy.extractHost(proxy.url)
                if (host != null && TvProxyStatus.isFailed(host)) continue
                val probed = probeMasterForVariant(probeClient, url, maxHeight)
                if (probed == null) {
                    if (host != null) TvProxyStatus.markFailed(host)
                    continue
                }
                if (probed.adFree) return probed.variantUrl
                if (fallback == null) fallback = probed.variantUrl
                if (!customProxyAdsOnly && !adblock) return probed.variantUrl
            }
        }

        if (useStreamProxy) {
            val streamProxies = runCatching {
                xtraModule.playerRepository.getStreamProxies()
                    .filter {
                        it.enabled && !it.host.isNullOrBlank() && it.port != null &&
                            (it.proxyPlaybackAccessToken || it.proxyMultivariantPlaylist || it.proxyMediaPlaylist)
                    }
                    .sortedBy { it.position }
            }.getOrDefault(emptyList())
            for (proxy in streamProxies) {
                val url = runCatching {
                    ExoPlayerService.loadStreamPlaylistUrl(
                        context = app,
                        xtraModule = xtraModule,
                        channelLogin = channelLogin,
                        streamProxy = proxy,
                        allowSwapPlus = false,
                    )
                }.getOrNull() ?: continue
                if (!adblock) return url
                val probed = probeMasterForVariant(probeClient, url, maxHeight)
                if (probed != null) {
                    if (probed.adFree) return probed.variantUrl
                    if (fallback == null) fallback = probed.variantUrl
                } else if (fallback == null) {
                    fallback = url
                }
            }
        }

        if (!adblock && !customProxyAdsOnly) {
            if (fallback != null) return fallback
            val platform = prefs.getString(C.TOKEN_PLATFORM, "web") ?: "web"
            val playerType = prefs.getString(C.TOKEN_PLAYER_TYPE, "site") ?: "site"
            val includeToken = prefs.getBoolean(C.TOKEN_INCLUDE_TOKEN_STREAM, true)
            val url = fetchStreamCandidateUrl(context, channelLogin, platform, playerType, "h264", includeToken)
                ?: return null
            return probeMasterForVariant(probeClient, url, maxHeight)?.variantUrl ?: url
        }

        val includeStreamToken = prefs.getBoolean(C.TOKEN_INCLUDE_TOKEN_STREAM, true)
        val hasWebToken = !context.tokenPrefs().getString(C.GQL_TOKEN_WEB, null).isNullOrBlank()

        // Step 1 (instant, 1 single OkHttp request): try connected web/popout first — matches main stream &
        // XtraPlus Desktop, returning the exact verified 360p/160p/480p media playlist with zero double usher fetch.
        if (includeStreamToken && hasWebToken) {
            val connectedMaster = fetchStreamCandidateUrl(
                context = context,
                channelLogin = channelLogin,
                platform = "web",
                playerType = "popout",
                supportedCodecs = "h264",
                includeAccountToken = true,
            )
            if (connectedMaster != null) {
                val probed = probeMasterForVariant(probeClient, connectedMaster, maxHeight)
                if (probed != null) {
                    if (probed.adFree) return probed.variantUrl
                    if (fallback == null) fallback = probed.variantUrl
                }
            }
        }

        // Step 2: fast anonymous direct probing (1st alone, then pairs of 2, short timeout — never touches public proxies)
        val winner = TvAdblockBackupPolicy.currentWinner(TvAdblockBackupPolicy.Engine.CLASSIC_SWAP)
        val anonCandidates = buildPreviewAnonymousCandidates(
            winnerKey = winner?.first,
            winnerIsProxy = winner?.second == true,
        )
        val anonDeviceId = TwitchApiHelper.getAnonymousBackupDeviceId()
        val firstReachable = AtomicReference<String?>(fallback)

        val matched = TvAdblockBackupPolicy.probeCandidates(
            candidates = anonCandidates,
            usePairsAfterFirst = true,
        ) { cand ->
            val masterUrl = fetchStreamCandidateUrl(
                context = context,
                channelLogin = channelLogin,
                platform = cand.platform,
                playerType = cand.playerType,
                supportedCodecs = "h264",
                includeAccountToken = false,
                clientIdOverride = cand.clientIdOverride,
                deviceIdOverride = anonDeviceId,
            ) ?: return@probeCandidates null
            val probed = probeMasterForVariant(probeClient, masterUrl, maxHeight) ?: return@probeCandidates null
            firstReachable.compareAndSet(null, probed.variantUrl)
            if (probed.adFree) probed.variantUrl else null
        }
        if (matched != null) {
            return matched.second
        }

        firstReachable.get()?.let { return it }

        // Step 3: subscriber-only / restricted channel fallback if anonymous & popout returned nothing
        if (includeStreamToken) {
            val siteMaster = fetchStreamCandidateUrl(
                context = context,
                channelLogin = channelLogin,
                platform = "web",
                playerType = "site",
                supportedCodecs = "h264",
                includeAccountToken = true,
            )
            if (siteMaster != null) {
                return probeMasterForVariant(probeClient, siteMaster, maxHeight)?.variantUrl ?: siteMaster
            }
        }
        return null
    }

    /**
     * Multi-stream & mid-preview ad-guard backup finder: probes direct VAFT 2026 + dual Android candidates
     * anonymously over stateless OkHttp (1st alone, then pairs of 2) and returns a verified video variant URL.
     */
    suspend fun findBackupPlaylist(
        context: Context,
        channelLogin: String,
        maxHeight: Int? = 720,
    ): BackupPlaylist? {
        val xtraModule = (context.applicationContext as XtraApp).xtraModule
        val prefs = context.prefs()
        val probeClient = buildProbeClient(xtraModule.okHttpClient.value, BACKUP_PROBE_TIMEOUT_MS)
        val codecs = if (maxHeight != null && maxHeight <= 480) {
            "h264"
        } else {
            prefs.getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264")
        }
        val savedSwaps = runCatching {
            xtraModule.playerRepository.getVideoSwapItems(context)
                .filter { it.enabled && !it.platform.isNullOrBlank() && !it.playerType.isNullOrBlank() }
                .sortedBy { it.position }
        }.getOrDefault(emptyList())
        val winner = TvAdblockBackupPolicy.currentWinner(TvAdblockBackupPolicy.Engine.CLASSIC_SWAP)
        val candidates = TvAdblockBackupPolicy.buildClassicSwapCandidates(
            savedSwaps = savedSwaps,
            adblockEnabled = true,
            winnerKey = winner?.first?.takeIf { winner.second == false },
            winnerIsProxy = false,
        ).filterNot { it.isProxy }

        val anonDeviceId = TwitchApiHelper.getAnonymousBackupDeviceId()
        val firstReachable = AtomicReference<String?>(null)

        val matched = TvAdblockBackupPolicy.probeCandidates(
            candidates = candidates,
            usePairsAfterFirst = true,
        ) { cand ->
            val masterUrl = fetchStreamCandidateUrl(
                context = context,
                channelLogin = channelLogin,
                platform = cand.platform,
                playerType = cand.playerType,
                supportedCodecs = codecs,
                includeAccountToken = false,
                clientIdOverride = cand.clientIdOverride,
                deviceIdOverride = anonDeviceId,
            ) ?: return@probeCandidates null
            val probed = probeMasterForVariant(probeClient, masterUrl, maxHeight) ?: return@probeCandidates null
            firstReachable.compareAndSet(null, probed.variantUrl)
            if (probed.adFree) probed.variantUrl else null
        }
        if (matched != null) {
            return BackupPlaylist(url = matched.second, adFree = true)
        }
        return firstReachable.get()?.let { BackupPlaylist(url = it, adFree = false) }
    }

    suspend fun getBackupPlaylistUrl(context: Context, channelLogin: String): String? {
        return findBackupPlaylist(context, channelLogin)?.url
    }

    /** True when a real playable video variant of [multivariantUrl] currently carries an ad. */
    suspend fun playlistHasAds(context: Context, multivariantUrl: String): Boolean {
        val baseClient = (context.applicationContext as XtraApp).xtraModule.okHttpClient.value
        val probeClient = buildProbeClient(baseClient, BACKUP_PROBE_TIMEOUT_MS)
        val probed = probeMasterForVariant(probeClient, multivariantUrl, maxHeight = 360) ?: return false
        return !probed.adFree
    }

    internal fun mediaPlaylistHasAds(tags: List<String>, segmentUrls: List<String>): Boolean {
        if (tags.any {
                it.contains("stitched-ad", true) ||
                    it.contains("X-TV-TWITCH-AD", true) ||
                    it.contains("twitch-stitched-ad", true) ||
                    it.contains("COMMERCIAL-BREAK", true) ||
                    it.contains("/stitched/", true)
            }
        ) {
            return true
        }
        return segmentUrls.any {
            it.contains("/stitched/", true) || it.contains("stitched-ad", true)
        }
    }

    /** Zero-network check of the currently loaded HLS manifest tags and segment URLs already in RAM inside ExoPlayer. */
    fun manifestHasAds(player: Player): Boolean {
        val playlist = (player.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist ?: return false
        return mediaPlaylistHasAds(
            tags = playlist.tags,
            segmentUrls = playlist.segments.map { it.url },
        )
    }

    /**
     * Lightweight mid-preview ad guard: inspects the already-parsed HLS manifest tags on [Player.Listener.onTimelineChanged]
     * (zero extra network polling) and hot-swaps the same preview [ExoPlayer] to an ad-free backup playlist if Twitch
     * injects an ad after ~15–30 s. Cooldown + cap prevent any loop or overhead.
     */
    fun createPreviewAdGuard(
        context: Context,
        scope: kotlinx.coroutines.CoroutineScope,
        player: ExoPlayer,
        channelLogin: String,
        wantSound: () -> Boolean,
        isStillActive: () -> Boolean,
    ): Pair<Player.Listener, () -> Unit>? {
        val appCtx = context.applicationContext
        if (!TvExperimentalAdblock.isSwapAdblockEnabled(appCtx) && !TvExperimentalAdblock.isAnyProxyEnabled(appCtx)) {
            return null
        }
        var swapJob: kotlinx.coroutines.Job? = null
        var lastSwapAttemptMs = 0L
        var swapAttempts = 0
        var adMuted = false

        val listener = object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (!isStillActive()) return
                val hasAdNow = manifestHasAds(player)
                if (!hasAdNow) {
                    if (adMuted) {
                        adMuted = false
                        player.volume = if (wantSound()) 1f else 0f
                    }
                    return
                }
                if (!adMuted) {
                    adMuted = true
                    player.volume = 0f
                }
                val now = android.os.SystemClock.elapsedRealtime()
                if (swapJob?.isActive == true || swapAttempts >= 3 || now - lastSwapAttemptMs < 18_000L) {
                    return
                }
                lastSwapAttemptMs = now
                swapAttempts++
                swapJob = scope.launch {
                    val backup = findBackupPlaylist(
                        context = appCtx,
                        channelLogin = channelLogin,
                        maxHeight = previewMaxSize(appCtx).second,
                    )
                    if (backup != null && backup.adFree) {
                        withContext(Dispatchers.Main) {
                            if (!isStillActive()) return@withContext
                            adMuted = false
                            player.volume = if (wantSound()) 1f else 0f
                            player.setMediaItem(
                                androidx.media3.common.MediaItem.Builder()
                                    .setUri(backup.url)
                                    .setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
                                    .build()
                            )
                            player.prepare()
                            player.playWhenReady = true
                        }
                    }
                }
            }
        }
        val cancel: () -> Unit = {
            swapJob?.cancel()
            swapJob = null
        }
        return listener to cancel
    }
}
