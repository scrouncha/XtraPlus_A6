package com.github.andreyasadchy.xtra.ui.player

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.audiofx.DynamicsProcessing
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.http.HttpEngine
import android.net.http.ProxyOptions
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import android.view.KeyEvent
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LivePlaybackSpeedControl
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.ParsingLoadable
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.CustomProxy
import com.github.andreyasadchy.xtra.model.ui.StreamProxy
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.model.ui.VideoSwap
import com.github.andreyasadchy.xtra.ui.tv.TvExperimentalAdblock
import com.github.andreyasadchy.xtra.ui.tv.TvProxyStatus
import com.github.andreyasadchy.xtra.player.lowlatency.CronetDataSource
import com.github.andreyasadchy.xtra.player.lowlatency.HlsPlaylistParser
import com.github.andreyasadchy.xtra.player.lowlatency.HttpEngineDataSource
import com.github.andreyasadchy.xtra.player.lowlatency.OkHttpDataSource
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.MediaButtonReceiver
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.TwitchClock
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.Request
import org.chromium.net.CronetEngine
import org.chromium.net.CronetProvider
import org.chromium.net.QuicOptions
import java.io.FileInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Timer
import java.util.concurrent.TimeUnit
import kotlin.concurrent.schedule
import kotlin.concurrent.scheduleAtFixedRate
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(UnstableApi::class)
class ExoPlayerService : BasePlaybackService() {

    var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private var notificationManager: NotificationManager? = null
    private var artworkUri: String? = null
    private var loadingArtworkUri: String? = null
    private var cachedBitmap: Bitmap? = null
    private var bitmapLoadJob: Job? = null
    private var showStreamNotificationSeekbar = true

    private var dynamicsProcessing: DynamicsProcessing? = null
    private var secondaryDynamicsProcessing: DynamicsProcessing? = null
    private var sleepTimer: Timer? = null
    private var sleepTimerEndTime = 0L
    private var lastSavedPosition: Long? = null
    private var savePositionTimer: Timer? = null
    private var stopServiceTimer: Timer? = null
    private val vodSeekSaveHandler by lazy { Handler(Looper.getMainLooper()) }
    private val vodSeekSaveRunnable = Runnable { updateSavedPosition(forceSync = true) }

    private var customProxyList: List<CustomProxy>? = null
    private var streamProxyList: List<StreamProxy>? = null
    private var savedVideoSwaps: List<VideoSwap> = emptyList()
    private var userAdsOnlyProxyCandidates: List<com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.BackupCandidate> = emptyList()
    private var cachedConfiguredProxies: List<CustomProxy> = emptyList()
    private var activeBackupCandidate: com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.BackupCandidate? = null
    private val failedCandidatesThisBreak = java.util.Collections.synchronizedSet(HashSet<String>())
    var secondaryPlayer: ExoPlayer? = null
    private var secondaryPlayerTimerJob: Job? = null
    private var videoSwapRetryJob: Job? = null
    private var adDelayJob: Job? = null
    private var playingAds = false
    private var proxyMediaPlaylist = false
    private var mainPlayerProxiesMediaPlaylist = false
    /** Proxy of the stream being loaded, counted in the statistics of the home when the stream plays. */
    private var pendingProxyStat: String? = null
    private var stopProxy = false
    private var useVideoSwap = false
    private var videoSwapActive = false
    private var stopVideoSwap = false
    private var hidden = false

    private var backupQualities: List<String>? = null
    private var updateQualities = false
    private var ignorePlaylistUpdate = false
    private var fallbackH264ForStream = false
    @Volatile
    private var swapPlusForceH264ForStream = false
    private var swapPlusEmbedFallbackToSite = false
    private var created = false
    private var intentionalStopOrPause = false
    private var streamEnded = false
    private var liveRecoveryJob: Job? = null
    private var liveRecoveryAttempt = 0
    private var livePausedAtElapsedMs = 0L
    var livePausedUptimeMs: Long? = null
        private set
    private var livePausedPictureEpochMs: Long? = null
    private var liveBehindAtPauseMs = 0L
    @Volatile
    private var liveTimeShiftedBehindMs = 0L
    @Volatile
    private var liveCatchUpSpeed = 1.0f
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var liveBufferExpiredWhilePaused = false
    private var activeDvrResume: PendingDvrResume? = null
    private var dvrInitialSeekPending = false
    private var lastUserSeekAt = 0L

    val isDvrInitialSeekPending: Boolean
        get() = dvrInitialSeekPending

    val isLivePaused: Boolean
        get() = type == STREAM && (livePausedAtElapsedMs > 0L || (visiblePlayer?.playWhenReady == false && intentionalStopOrPause))

    fun isIndirectStreamPlayback(): Boolean =
        experimentalVodActive || useCustomProxy || useStreamProxy || proxyMediaPlaylist

    private fun clearLivePauseState() {
        livePausedAtElapsedMs = 0L
        livePausedUptimeMs = null
        livePausedPictureEpochMs = null
        liveBehindAtPauseMs = 0L
        liveTimeShiftedBehindMs = 0L
        liveCatchUpSpeed = 1.0f
        liveBufferExpiredWhilePaused = false
    }

    fun updateStreamPlaybackSpeed(speed: Float) {
        if (type == STREAM) {
            liveCatchUpSpeed = if (speed > 1.02f) speed else 1.0f
        } else {
            liveCatchUpSpeed = 1.0f
        }
        player?.setPlaybackSpeed(speed)
    }

    private fun createLoadControl(): DefaultLoadControl {
        // 1500 ms of video to start instead of 2000 ms when the setting was not changed (after a stall it
        // still waits for its own setting, 2000 ms) — avoids ultra-low 0.6s startup buffers while keeping zapping snappy
        val playbackMs = resolveStartupPlaybackBufferMs(
            prefs().getString(C.PLAYER_BUFFER_PLAYBACK, "2000")?.toIntOrNull()
        )
        val rebufferMs = (prefs().getString(C.PLAYER_BUFFER_REBUFFER, "2000")?.toIntOrNull() ?: 2000)
            .coerceAtLeast(0)
        val minBufferMs = (prefs().getString(C.PLAYER_BUFFER_MIN, "15000")?.toIntOrNull() ?: 15000)
            .coerceAtLeast(maxOf(playbackMs, rebufferMs))
        val maxBufferMs = (prefs().getString(C.PLAYER_BUFFER_MAX, "50000")?.toIntOrNull() ?: 50000)
            .coerceAtLeast(minBufferMs)
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(minBufferMs, maxBufferMs, playbackMs, rebufferMs)
            .build()
    }

    private fun createLiveConfiguration(isSecondary: Boolean = false): MediaItem.LiveConfiguration {
        refreshCachedPlaybackBufferFloor()
        return buildLiveConfiguration(
            this,
            swapPlusActiveOverride = if (isSecondary) false else swapPlusActiveForStream,
            allowCustomLiveSpeed = !isSecondary,
        )
    }

    @Volatile
    var liveAdjustedSpeed: Float = 1.0f
        private set

    @Volatile
    var liveSpeedClampedByBuffer: Boolean = false
        private set

    @Volatile
    var activeVideoDecoderName: String? = null
        private set

    @Volatile
    var measuredMediaBitrateBps: Long = 0L
        private set

    @Volatile
    var sessionRebufferCount: Int = 0
        private set

    @Volatile
    private var hasReachedReadyForCurrentMedia: Boolean = false

    @Volatile
    private var cachedPlaybackBufferFloorMs: Long? = null

    @Volatile
    private var suppressRebufferUntilElapsedMs: Long = 0L

    private fun refreshCachedPlaybackBufferFloor() {
        cachedPlaybackBufferFloorMs = prefs().getString(C.PLAYER_BUFFER_PLAYBACK, "2000")?.trim()?.toLongOrNull()
    }

    private fun markSuppressRebufferWindow(durationMs: Long = 3_500L) {
        val until = android.os.SystemClock.elapsedRealtime() + durationMs
        if (until > suppressRebufferUntilElapsedMs) {
            suppressRebufferUntilElapsedMs = until
        }
    }

    private fun shouldIgnoreRebufferEvent(): Boolean {
        if (isAdBreakActive()) return true
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastUserSeekAt <= 1_500L) return true
        if (now < suppressRebufferUntilElapsedMs) return true
        return false
    }

    fun getConfiguredPlaybackBufferMs(): Long {
        if (type == STREAM && experimentalVodActive) {
            return VOD_ADBLOCK_BUFFER_FLOOR_MS
        }
        val raw = prefs().getString(C.PLAYER_BUFFER_PLAYBACK, "2000")?.trim()?.toLongOrNull()
        val swapPlusOn = type == STREAM && swapPlusActiveForStream && !isSwapping
        return resolveLiveAutoSpeedMinBufferUs(raw, swapPlusActive = swapPlusOn) / 1_000L
    }

    fun isSwapPlusBufferFloorBoosted(): Boolean {
        if (type != STREAM || experimentalVodActive || !swapPlusActiveForStream || isSwapping) return false
        val raw = prefs().getString(C.PLAYER_BUFFER_PLAYBACK, "2000")?.trim()?.toLongOrNull()
        return isSwapPlusBufferFloorApplied(raw, swapPlusActive = true)
    }

    fun getNetworkLibraryLabel(): String = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP) ?: C.OKHTTP

    @Volatile
    private var liveBufferTrackerResetGen: Int = 0

    private fun resetSessionTelemetry() {
        refreshCachedPlaybackBufferFloor()
        liveBufferTrackerResetGen++
        liveAdjustedSpeed = 1.0f
        liveSpeedClampedByBuffer = false
        activeVideoDecoderName = null
        measuredMediaBitrateBps = 0L
        sessionRebufferCount = 0
        hasReachedReadyForCurrentMedia = false
        suppressRebufferUntilElapsedMs = 0L
    }

    private fun createLivePlaybackSpeedControl(isSecondary: Boolean = false): LivePlaybackSpeedControl {
        val delegate = DefaultLivePlaybackSpeedControl.Builder().build()
        refreshCachedPlaybackBufferFloor()
        var configuredCustomMinSpeed = 1.0f
        var configuredCustomMaxSpeed = 1.0f
        var configuredMaxTargetOffsetUs = androidx.media3.common.C.TIME_UNSET
        var bufferCatchUpActive = false
        var bufferRebuildActive = false
        val troughTracker = LiveBufferTroughTracker()
        val vodTroughTracker = LiveBufferTroughTracker(
            windowMs = VOD_ADBLOCK_TROUGH_WINDOW_MS,
            warmupMs = VOD_ADBLOCK_TROUGH_WARMUP_MS,
            bucketMs = VOD_ADBLOCK_TROUGH_BUCKET_MS,
        )
        var observedResetGen = liveBufferTrackerResetGen
        var observedUserSeekAt = lastUserSeekAt
        return object : LivePlaybackSpeedControl {
            override fun setLiveConfiguration(liveConfiguration: MediaItem.LiveConfiguration) {
                val rawMin = liveConfiguration.minPlaybackSpeed
                configuredCustomMinSpeed = if (rawMin != androidx.media3.common.C.RATE_UNSET && rawMin > 0f && rawMin < 1.0f) {
                    rawMin
                } else {
                    1.0f
                }
                val rawMax = liveConfiguration.maxPlaybackSpeed
                configuredCustomMaxSpeed = if (rawMax != androidx.media3.common.C.RATE_UNSET && rawMax > 1.0f) {
                    rawMax
                } else {
                    1.0f
                }
                configuredMaxTargetOffsetUs = if (configuredCustomMaxSpeed > 1.0f && liveConfiguration.maxOffsetMs != androidx.media3.common.C.TIME_UNSET) {
                    liveConfiguration.maxOffsetMs * 1_000L
                } else {
                    androidx.media3.common.C.TIME_UNSET
                }
                if (configuredCustomMaxSpeed <= 1.0f) {
                    bufferCatchUpActive = false
                }
                if (configuredCustomMinSpeed >= 1.0f) {
                    bufferRebuildActive = false
                }
                if (configuredCustomMaxSpeed <= 1.0f && configuredCustomMinSpeed >= 1.0f) {
                    troughTracker.reset()
                    vodTroughTracker.reset()
                }
                delegate.setLiveConfiguration(liveConfiguration)
            }

            override fun setTargetLiveOffsetOverrideUs(liveOffsetUs: Long) {
                if (isSecondary) {
                    delegate.setTargetLiveOffsetOverrideUs(liveOffsetUs)
                    return
                }
                val sanitized = sanitizeLiveOffsetOverrideUs(
                    liveOffsetUs = liveOffsetUs,
                    maxTargetOffsetUs = configuredMaxTargetOffsetUs,
                    isTimeShifted = liveTimeShiftedBehindMs > 0L,
                    isExperimentalVod = experimentalVodActive,
                )
                delegate.setTargetLiveOffsetOverrideUs(sanitized)
            }

            override fun notifyRebuffer() {
                if (!isSecondary && shouldIgnoreRebufferEvent()) return
                delegate.notifyRebuffer()
            }

            override fun getAdjustedPlaybackSpeed(liveOffsetUs: Long, bufferedDurationUs: Long): Float {
                val isVisibleOwner = if (isSecondary) isSwapping else !isSwapping
                val currentResetGen = liveBufferTrackerResetGen
                val currentUserSeekAt = lastUserSeekAt
                if (currentResetGen != observedResetGen || currentUserSeekAt != observedUserSeekAt) {
                    observedResetGen = currentResetGen
                    observedUserSeekAt = currentUserSeekAt
                    troughTracker.reset()
                    vodTroughTracker.reset()
                    bufferCatchUpActive = false
                    bufferRebuildActive = false
                }
                if (shouldForceNormalLiveSpeed(isSecondary = isSecondary, isAdBreakActive = false)) {
                    bufferCatchUpActive = false
                    bufferRebuildActive = false
                    troughTracker.reset()
                    vodTroughTracker.reset()
                    if (isVisibleOwner) {
                        liveAdjustedSpeed = 1.0f
                        liveSpeedClampedByBuffer = false
                    }
                    return 1.0f
                }
                val catchUp = liveCatchUpSpeed
                if (catchUp > 1.02f) {
                    bufferCatchUpActive = false
                    bufferRebuildActive = false
                    troughTracker.reset()
                    vodTroughTracker.reset()
                    if (liveOffsetUs != androidx.media3.common.C.TIME_UNSET && liveOffsetUs <= 3_500_000L) {
                        liveTimeShiftedBehindMs = 0L
                        liveCatchUpSpeed = 1.0f
                        mainHandler.post {
                            if (liveCatchUpSpeed <= 1.02f && player?.playbackParameters?.speed != 1.0f) {
                                player?.setPlaybackSpeed(1.0f)
                            }
                        }
                        if (isVisibleOwner) {
                            liveAdjustedSpeed = 1.0f
                            liveSpeedClampedByBuffer = false
                        }
                        return 1.0f
                    }
                    if (bufferedDurationUs != androidx.media3.common.C.TIME_UNSET && bufferedDurationUs < 1_500_000L) {
                        if (isVisibleOwner) {
                            liveAdjustedSpeed = 1.0f
                            liveSpeedClampedByBuffer = true
                        }
                        return 1.0f
                    }
                    if (isVisibleOwner) {
                        liveAdjustedSpeed = catchUp
                        liveSpeedClampedByBuffer = false
                    }
                    return catchUp
                }
                if (liveTimeShiftedBehindMs > 0L) {
                    bufferCatchUpActive = false
                    bufferRebuildActive = false
                    troughTracker.reset()
                    vodTroughTracker.reset()
                    if (isVisibleOwner) {
                        liveAdjustedSpeed = 1.0f
                        liveSpeedClampedByBuffer = false
                    }
                    return 1.0f
                }
                if (!isSecondary && (configuredCustomMaxSpeed > 1.0f || configuredCustomMinSpeed < 1.0f)) {
                    if (experimentalVodActive) {
                        troughTracker.reset()
                        if (experimentalVodUserRewound) {
                            bufferCatchUpActive = false
                            bufferRebuildActive = false
                            vodTroughTracker.reset()
                            if (isVisibleOwner) {
                                liveAdjustedSpeed = 1.0f
                                liveSpeedClampedByBuffer = false
                            }
                            return 1.0f
                        }
                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        vodTroughTracker.record(nowMs, bufferedDurationUs)
                        val result = computeBufferDrivenLiveSpeed(
                            bufferedDurationUs = vodTroughTracker.currentTroughUs,
                            floorUs = VOD_ADBLOCK_BUFFER_FLOOR_MS * 1_000L,
                            maxSpeed = configuredCustomMaxSpeed,
                            wasCatchingUp = bufferCatchUpActive,
                            minSpeed = configuredCustomMinSpeed,
                            wasRebuilding = bufferRebuildActive,
                            allowCatchUp = vodTroughTracker.isWarmedUp,
                            catchUpHysteresisUs = VOD_ADBLOCK_CATCHUP_HYSTERESIS_US,
                            rebuildHysteresisUs = VOD_ADBLOCK_REBUILD_HYSTERESIS_US,
                        )
                        bufferCatchUpActive = result.catchingUp
                        bufferRebuildActive = result.rebuilding
                        if (isVisibleOwner) {
                            liveAdjustedSpeed = result.speed
                            liveSpeedClampedByBuffer = result.guarded
                        }
                        return result.speed
                    }
                    vodTroughTracker.reset()
                    if (shouldForceNormalLiveSpeed(isSecondary = false, isAdBreakActive = isAdBreakActive())) {
                        bufferCatchUpActive = false
                        bufferRebuildActive = false
                        troughTracker.reset()
                        if (isVisibleOwner) {
                            liveAdjustedSpeed = 1.0f
                            liveSpeedClampedByBuffer = false
                        }
                        return 1.0f
                    }
                    val minSafeBufferUs = resolveLiveAutoSpeedMinBufferUs(
                        playbackMs = cachedPlaybackBufferFloorMs,
                        swapPlusActive = swapPlusActiveForStream,
                    )
                    val targetFloorUs = if (configuredMaxTargetOffsetUs != androidx.media3.common.C.TIME_UNSET) {
                        maxOf(minSafeBufferUs, configuredMaxTargetOffsetUs)
                    } else {
                        minSafeBufferUs
                    }
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    troughTracker.record(nowMs, bufferedDurationUs)
                    val result = computeBufferDrivenLiveSpeed(
                        bufferedDurationUs = troughTracker.currentTroughUs,
                        floorUs = targetFloorUs,
                        maxSpeed = configuredCustomMaxSpeed,
                        wasCatchingUp = bufferCatchUpActive,
                        minSpeed = configuredCustomMinSpeed,
                        wasRebuilding = bufferRebuildActive,
                        allowCatchUp = troughTracker.isWarmedUp,
                    )
                    bufferCatchUpActive = result.catchingUp
                    bufferRebuildActive = result.rebuilding
                    if (isVisibleOwner) {
                        liveAdjustedSpeed = result.speed
                        liveSpeedClampedByBuffer = result.guarded
                    }
                    return result.speed
                }
                troughTracker.reset()
                vodTroughTracker.reset()
                val delegateSpeed = delegate.getAdjustedPlaybackSpeed(liveOffsetUs, bufferedDurationUs)
                val minSafeBufferUs = resolveLiveAutoSpeedMinBufferUs(
                    playbackMs = cachedPlaybackBufferFloorMs,
                    swapPlusActive = !isSecondary && swapPlusActiveForStream,
                )
                val finalSpeed = clampLiveAutoPlaybackSpeed(
                    delegateSpeed = delegateSpeed,
                    bufferedDurationUs = bufferedDurationUs,
                    minSafeBufferUs = minSafeBufferUs,
                )
                if (isVisibleOwner) {
                    liveAdjustedSpeed = finalSpeed
                    liveSpeedClampedByBuffer = delegateSpeed > 1.0f && finalSpeed <= 1.0f && finalSpeed < delegateSpeed
                }
                return finalSpeed
            }

            override fun getTargetLiveOffsetUs(): Long = delegate.getTargetLiveOffsetUs()
        }
    }

    /**
     * How far behind the live edge (ms) a standard live stream currently is due to user pause / RAM time-shift,
     * or 0L when playing normally at the live edge.
     */
    fun getLiveTimeShiftBehindMs(): Long {
        if (type != STREAM || experimentalVodActive) return 0L
        val pausedAt = livePausedAtElapsedMs
        if (pausedAt > 0L) {
            val pausedDur = (android.os.SystemClock.elapsedRealtime() - pausedAt).coerceAtLeast(0L)
            return liveBehindAtPauseMs + pausedDur
        }
        val shifted = liveTimeShiftedBehindMs
        if (shifted <= 0L) return 0L
        val measured = getLiveLatencyMs()
        if (measured != null) {
            if (measured <= 3_500L) {
                liveTimeShiftedBehindMs = 0L
                if (liveCatchUpSpeed > 1.02f) {
                    liveCatchUpSpeed = 1.0f
                    player?.setPlaybackSpeed(1.0f)
                }
                return 0L
            }
            return measured
        }
        return shifted
    }

    val isIntentionallyPausedOrStopped: Boolean
        get() = intentionalStopOrPause || streamEnded

    /** No local video: chat only, or the video plays on a Cast device (the player is its remote). */
    private val localVideoOff: Boolean
        get() = castActive || quality?.name == VideoQuality.CHAT_ONLY_QUALITY

    interface Listener {
        fun started()
        fun loaded()
        fun changePlayerMode()
        fun toast(resId: Int, duration: Int)
        fun toast(text: CharSequence, duration: Int)
        fun updateVideoInfo()
        fun setPlayerSurface(secondaryPlayer: Boolean)
        /** TV: a picture of the stream itself (not of an ad) is on the screen, the loading picture can go. */
        fun streamPictureShown()
        /** TV: live stream resumed after being paused past the HLS live window; returns true if DVR playback took over. */
        fun onLivePauseResumeToDvr(targetOffsetMs: Long): Boolean = false
    }

    var serviceListener: Listener? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        xtraModule = (application as XtraApp).xtraModule
        // statistics of the home: time watched, by streamer
        lifecycleScope.launch {
            while (true) {
                delay(30_000L)
                if (visiblePlayer?.isPlaying == true && (type == STREAM || type == VIDEO)) {
                    com.github.andreyasadchy.xtra.ui.tv.TvStats.addWatchTime(this@ExoPlayerService, channelLogin, channelName, 30_000L, gameId, gameName, channelImage)
                }
                // the system (and the screensavers of the launchers that look at it) sees a playback going on: its state
                // is given again now and then, whichever player plays (the backup player of the ad blocker too)
                updatePlaybackState()
            }
        }
        // TV "Recently watched channels": record a live channel only after 30s of actual playback on that stream
        lifecycleScope.launch {
            var trackedGen = -1
            var trackedLogin: String? = null
            var accumulatedPlayMs = 0L
            var recorded = false
            while (true) {
                delay(5_000L)
                val login = channelLogin?.takeIf { it.isNotBlank() }
                if (isTvDevice && type == STREAM && login != null && visiblePlayer?.isPlaying == true) {
                    if (streamGeneration != trackedGen || !login.equals(trackedLogin, ignoreCase = true)) {
                        trackedGen = streamGeneration
                        trackedLogin = login
                        accumulatedPlayMs = 5_000L
                        recorded = false
                        com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.recordLiveStreamSession(
                            context = this@ExoPlayerService,
                            channelId = channelId,
                            channelLogin = login,
                            streamId = streamId,
                            streamCreatedAt = createdAt,
                        )
                    } else {
                        accumulatedPlayMs += 5_000L
                        com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.recordLiveStreamSession(
                            context = this@ExoPlayerService,
                            channelId = channelId,
                            channelLogin = login,
                            streamId = streamId,
                            streamCreatedAt = createdAt,
                            forcePersist = false,
                        )
                    }
                    if (!recorded && accumulatedPlayMs >= 30_000L) {
                        recorded = true
                        com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.recordWatched(
                            this@ExoPlayerService,
                            channelId = channelId,
                            login = login,
                            displayName = channelName,
                            avatarUrl = channelImage,
                        )
                    }
                } else if (type != STREAM || login == null) {
                    trackedLogin = null
                    accumulatedPlayMs = 0L
                    recorded = false
                }
            }
        }
        startLiveWatchdog()
    }

    private enum class ExperimentalFallback { NONE, NEW_STREAM, UNSUPPORTED }

    /** True while a live broadcast (`type == STREAM`) plays via Twitch's ongoing CDN VOD (`index-dvr.m3u8`) at `-32s`. */
    var experimentalVodActive = false
        private set(value) {
            if (field != value) {
                field = value
                expLastRawEdgeMs = 0L
                expLastRawEdgeElapsedMs = 0L
                expDisplayEdgeHighWaterMs = 0L
                expWasRewoundBeforePause = false
            }
        }
    /** True when the viewer explicitly rewound, paused, or seeked back behind the ad-free live edge. */
    var experimentalVodUserRewound = false
        private set
    private var expWasRewoundBeforePause = false
    private var expLastRawEdgeMs = 0L
    private var expLastRawEdgeElapsedMs = 0L
    private var expDisplayEdgeHighWaterMs = 0L
    private var experimentalVodCreatedAtMs: Long? = null
    private var experimentalVodBaseDir: String? = null
    private var experimentalVodUpgradeJob: Job? = null

    fun getExperimentalSeekPreviewUrl(): String? {
        if (!experimentalVodActive) return null
        return TvExperimentalAdblock.getSeekPreviewUrl(channelLogin, streamId, experimentalVodBaseDir)
    }
    private var experimentalFallback = ExperimentalFallback.NONE
    private var experimentalNoticeTitleRes = 0
    private var experimentalNoticeSubtitleRes = 0
    private var experimentalNoticeStartedAtMs = 0L

    private fun showExperimentalBadgeNotice(titleRes: Int, subtitleRes: Int = 0) {
        experimentalNoticeTitleRes = titleRes
        experimentalNoticeSubtitleRes = subtitleRes
        experimentalNoticeStartedAtMs = 0L
    }

    private fun clearExperimentalBadgeNotice() {
        experimentalNoticeTitleRes = 0
        experimentalNoticeSubtitleRes = 0
        experimentalNoticeStartedAtMs = 0L
    }

    /** Ad-free live edge inside the ongoing VOD (`max(0, vodDuration - 32s)`). */
    fun getExperimentalLiveEdgeMs(): Long {
        val p = player ?: return 0L
        val dur = p.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0L } ?: return 0L
        return (dur - TvExperimentalAdblock.TARGET_OFFSET_MS).coerceAtLeast(0L)
    }

    /**
     * Smooth 1s-ticking live edge for the TV timeline UI so the right-hand total duration advances
     * second-by-second (including while paused) instead of jumping in 10s segment steps.
     */
    fun getExperimentalDisplayEdgeMs(): Long {
        val rawEdge = getExperimentalLiveEdgeMs()
        if (rawEdge <= 0L) return 0L
        val hasEndTag = (player?.currentManifest as? HlsManifest)?.mediaPlaylist?.hasEndTag == true
        if (streamEnded || hasEndTag) {
            expLastRawEdgeMs = rawEdge
            expLastRawEdgeElapsedMs = android.os.SystemClock.elapsedRealtime()
            expDisplayEdgeHighWaterMs = rawEdge
            return rawEdge
        }
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (rawEdge != expLastRawEdgeMs) {
            if (rawEdge < expLastRawEdgeMs - 5_000L) {
                expDisplayEdgeHighWaterMs = 0L
            }
            expLastRawEdgeMs = rawEdge
            expLastRawEdgeElapsedMs = nowElapsed
        }
        val extraMs = if (isLivePaused) {
            (nowElapsed - expLastRawEdgeElapsedMs).coerceAtLeast(0L)
        } else {
            (nowElapsed - expLastRawEdgeElapsedMs).coerceIn(0L, 12_000L)
        }
        val candidate = rawEdge + extraMs
        if (candidate > expDisplayEdgeHighWaterMs) {
            expDisplayEdgeHighWaterMs = candidate
        }
        return expDisplayEdgeHighWaterMs
    }

    fun clearExperimentalRewoundIfAtEdge() {
        if (!isLivePaused) {
            val p = player ?: return
            val pos = p.currentPosition
            val rawBehind = getExperimentalLiveEdgeMs() - pos
            val displayBehind = getExperimentalDisplayEdgeMs() - pos
            if (rawBehind <= 4_500L && displayBehind <= 4_500L) {
                experimentalVodUserRewound = false
                if (liveCatchUpSpeed > 1.02f || p.playbackParameters.speed != 1f) {
                    liveCatchUpSpeed = 1.0f
                    p.setPlaybackSpeed(1f)
                }
            }
        }
    }

    private fun prefetchDurationMs(p: ExoPlayer): Long =
        (p.currentManifest as? HlsManifest)?.mediaPlaylist?.tags
            ?.count { it.startsWith("#EXT-X-TWITCH-PREFETCH") }
            ?.times(2_000L) ?: 0L

    /** Epoch timestamp (ms) of the video frame currently rendered on screen, for both standard live and Experimental VOD. */
    fun getStreamPictureEpochMs(): Long? {
        val active = if (videoSwapActive || proxyMediaPlaylist) secondaryPlayer else player
        active ?: return null
        val timeline = active.currentTimeline
        if (timeline.isEmpty || active.currentMediaItemIndex !in 0 until timeline.windowCount) return null
        val window = Timeline.Window()
        timeline.getWindow(active.currentMediaItemIndex, window)
        if (window.windowStartTimeMs != androidx.media3.common.C.TIME_UNSET) {
            // Do not clamp currentPosition to >= 0 here: if the live playlist slides past a paused frame,
            // windowStartTimeMs + currentPosition cancels windowPositionInPeriod and keeps the exact frame epoch.
            return window.windowStartTimeMs + active.currentPosition
        }
        val pos = active.currentPosition.coerceAtLeast(0L)
        if (experimentalVodActive && active === player) {
            val baseMs = experimentalVodCreatedAtMs
                ?: TvExperimentalAdblock.parseEpochMs(createdAt)?.also { experimentalVodCreatedAtMs = it }
            if (baseMs != null) {
                return baseMs + pos
            }
        }
        // Fallback for proxy streams whose playlists omit #EXT-X-PROGRAM-DATE-TIME: derive picture epoch
        // from Twitch's calibrated server clock minus the playlist/buffer horizon (excluding prefetch tags).
        if (type == STREAM && window.isDynamic) {
            val bufferedMs = (active.bufferedPosition - active.currentPosition).coerceAtLeast(0L)
            val prefetchMs = prefetchDurationMs(active)
            val playlistHorizonMs = if (window.durationMs != androidx.media3.common.C.TIME_UNSET && window.durationMs > 0L) {
                (window.durationMs - prefetchMs - active.currentPosition).coerceAtLeast(0L)
            } else {
                0L
            }
            val estimatedDelayMs = maxOf(playlistHorizonMs, bufferedMs, liveTimeShiftedBehindMs).coerceAtLeast(0L)
            if (TwitchClock.isCalibrated() || estimatedDelayMs > 0L) {
                return TwitchClock.nowMs() - estimatedDelayMs
            }
        }
        return null
    }

    /**
     * Calibrated end-to-end live latency (ms) between Twitch's server clock and the currently rendered video frame,
     * immune to local Android TV clock skew and physically lower-bounded by already-buffered media (>= 0 ms).
     */
    fun getLiveLatencyMs(): Long? {
        if (type != STREAM || localVideoOff) return null
        val active = visiblePlayer ?: return null
        val timeline = active.currentTimeline
        if (timeline.isEmpty || active.currentMediaItemIndex !in 0 until timeline.windowCount) return null
        val bufferedMs = (active.bufferedPosition - active.currentPosition).coerceAtLeast(0L)
        if (experimentalVodActive && active === player) {
            val picEpoch = getStreamPictureEpochMs()
            if (picEpoch != null) {
                val serverDiffMs = (TwitchClock.nowMs() - picEpoch).coerceAtLeast(0L)
                return maxOf(serverDiffMs, bufferedMs).coerceAtLeast(0L)
            }
            val vodDurationMs = (player?.currentManifest as? HlsManifest)?.mediaPlaylist?.durationUs?.div(1000L)?.takeIf { it > 0L }
                ?: active.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0L }
            val vodRemainMs = vodDurationMs?.let { (it - active.currentPosition).coerceAtLeast(0L) } ?: 0L
            return maxOf(vodRemainMs, bufferedMs).coerceAtLeast(0L)
        }
        val window = Timeline.Window()
        timeline.getWindow(active.currentMediaItemIndex, window)
        if (!window.isDynamic && !active.isCurrentMediaItemLive) return null
        if (window.windowStartTimeMs != androidx.media3.common.C.TIME_UNSET) {
            val pictureEpochMs = window.windowStartTimeMs + active.currentPosition
            val serverDiffMs = TwitchClock.nowMs() - pictureEpochMs
            return maxOf(serverDiffMs, bufferedMs).coerceAtLeast(0L)
        }
        val prefetchMs = prefetchDurationMs(active)
        val playlistHorizonMs = if (window.durationMs != androidx.media3.common.C.TIME_UNSET && window.durationMs > 0L) {
            (window.durationMs - prefetchMs - active.currentPosition).coerceAtLeast(0L)
        } else {
            0L
        }
        return maxOf(playlistHorizonMs, bufferedMs, liveTimeShiftedBehindMs).coerceAtLeast(0L)
    }

    private fun create(restorePauseState: Boolean) {
        if (!created) {
            created = true
            showStreamNotificationSeekbar = prefs().getBoolean(C.PLAYER_SHOW_STREAM_NOTIFICATION_SEEKBAR, true)
            val playerListener = object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    dynamicsProcessing?.let {
                        runCatching { it.release() }
                        dynamicsProcessing = null
                    }
                    if (prefs().getBoolean(C.PLAYER_AUDIO_COMPRESSOR, false)) {
                        reinitializeDynamicsProcessing(audioSessionId)
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    updatePlaybackState()
                    updateMetadata()
                }

                override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
                    updateMetadata()
                    updateNotification()
                }

                override fun onTracksChanged(tracks: Tracks) {
                    if (!tracks.isEmpty) {
                        if (!loaded) {
                            loaded = true
                            serviceListener?.loaded()
                            toggleSubtitles(prefs().getBoolean(C.PLAYER_SUBTITLES_ENABLED, false))
                        }
                        if (qualities?.find { it.name == VideoQuality.AUTO_QUALITY } != null &&
                            quality?.name != VideoQuality.AUDIO_ONLY_QUALITY &&
                            !playingAds && !isSwapping && !hidden && adDelayJob?.isActive != true
                        ) {
                            changeQuality(quality)
                        }
                    }
                }

                override fun onRenderedFirstFrame() {
                    TvLoadTimer.finish(isSwapping)?.let { serviceListener?.toast(it, Toast.LENGTH_LONG) }
                    mainFrameRendered = true
                    pendingSeekPosition?.let { pending ->
                        val ageMs = android.os.SystemClock.elapsedRealtime() - pendingSeekAtElapsedMs
                        val cur = player?.currentPosition ?: 0L
                        if (ageMs >= 60L && (pending <= 1_000L || cur > 500L)) {
                            pendingSeekPosition = null
                        }
                    }
                    checkStreamPictureShown()
                }

                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    updatePlaybackState()
                    updateMetadata()
                    updateNotification()
                    if (dvrInitialSeekPending && type == VIDEO && videoId == null) {
                        val mediaPlaylist = (player?.currentManifest as? HlsManifest)?.mediaPlaylist
                        val vodDurationMs = mediaPlaylist?.durationUs?.div(1000L)?.takeIf { it > 0L }
                        if (vodDurationMs != null) {
                            dvrInitialSeekPending = false
                            val resume = activeDvrResume
                            activeDvrResume = null
                            val maxSafePosMs = (vodDurationMs - 5_000L).coerceAtLeast(0L)
                            val resolvedTargetMs = if (resume != null) {
                                val window = Timeline.Window()
                                val p = player
                                val windowStartMs = if (p != null && !timeline.isEmpty && p.currentMediaItemIndex in 0 until timeline.windowCount) {
                                    timeline.getWindow(p.currentMediaItemIndex, window).windowStartTimeMs
                                } else {
                                    androidx.media3.common.C.TIME_UNSET
                                }
                                if (resume.pausedPictureEpochMs != null && windowStartMs != androidx.media3.common.C.TIME_UNSET) {
                                    (resume.pausedPictureEpochMs - windowStartMs).coerceIn(0L, maxSafePosMs)
                                } else {
                                    val nowElapsed = android.os.SystemClock.elapsedRealtime()
                                    val nowEpoch = TwitchClock.nowMs()
                                    val totalBehindNowMs = resume.behindLiveAtPauseMs +
                                        (nowElapsed - resume.pausedAtElapsedMs).coerceAtLeast(0L)
                                    val uptimeNowMs = TvExperimentalAdblock.parseEpochMs(createdAt)
                                        ?.let { (nowEpoch - it).coerceAtLeast(0L) }
                                    val vodPublishLagMs = if (uptimeNowMs != null && uptimeNowMs >= vodDurationMs) {
                                        (uptimeNowMs - vodDurationMs).coerceIn(8_000L, 45_000L)
                                    } else {
                                        18_000L
                                    }
                                    (vodDurationMs - (totalBehindNowMs - vodPublishLagMs)).coerceIn(0L, maxSafePosMs)
                                }
                            } else {
                                (videoStartPosition ?: savedPosition ?: 0L).coerceIn(0L, maxSafePosMs)
                            }
                            videoStartPosition = resolvedTargetMs
                            val currentPos = player?.currentPosition ?: 0L
                            if (kotlin.math.abs(currentPos - resolvedTargetMs) > 1_500L) {
                                player?.seekTo(resolvedTargetMs)
                            } else if (player?.playbackState == Player.STATE_READY) {
                                videoStartPosition = null
                            }
                        }
                    }
                    if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && !timeline.isEmpty && qualities?.find { it.name == VideoQuality.AUTO_QUALITY } != null) {
                        if (ignorePlaylistUpdate) {
                            ignorePlaylistUpdate = false
                        } else {
                            if (type == STREAM) {
                                updateQualities = quality?.name != VideoQuality.AUDIO_ONLY_QUALITY
                            }
                        }
                    }
                    if (qualities.isNullOrEmpty() || updateQualities) {
                        val playlist = (player?.currentManifest as? HlsManifest)?.multivariantPlaylist
                        val list = playlist?.variants?.mapNotNull { variant ->
                            val name = variant.stableVariantId?.takeIf { it.isNotBlank() }
                                ?: playlist.videos.find { it.groupId == variant.videoGroupId }?.name?.takeIf { it.isNotBlank() }
                            if (name != null) {
                                VideoQuality(name, variant.format.height, variant.format.frameRate, variant.format.bitrate, variant.format.codecs, variant.url.toString())
                            } else null
                        }
                        if (!list.isNullOrEmpty()) {
                            qualities = list
                                .sortedByDescending { it.bitrate }
                                .sortedByDescending { it.frameRate }
                                .sortedByDescending { it.resolution }
                                .toMutableList().apply {
                                    add(0, VideoQuality(VideoQuality.AUTO_QUALITY))
                                    find { it.name.equals("source", true) }?.let { source ->
                                        remove(source)
                                        add(1, VideoQuality(VideoQuality.SOURCE_QUALITY, source.resolution, source.frameRate, source.bitrate, source.codecs, source.url))
                                    }
                                    val audio = find { it.name?.startsWith("audio", true) == true }
                                    audio?.let { remove(it) }
                                    add(VideoQuality(VideoQuality.AUDIO_ONLY_QUALITY, audio?.resolution, audio?.frameRate, audio?.bitrate, audio?.codecs, audio?.url))
                                    if (type == STREAM) {
                                        add(VideoQuality(VideoQuality.CHAT_ONLY_QUALITY))
                                    }
                                }
                            setDefaultQuality()
                            serviceListener?.changePlayerMode()
                            if (quality?.name == VideoQuality.AUDIO_ONLY_QUALITY) {
                                changeQuality(quality)
                            }
                        }
                        if (reason == Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) {
                            updateQualities = false
                        }
                    }
                    if (type == STREAM && experimentalVodActive) {
                        if ((player?.currentManifest as? HlsManifest)?.mediaPlaylist != null) {
                            checkFirstPlaylist = false
                            checkStreamPictureShown()
                        }
                    } else if (type == STREAM) {
                        val nextStreamProxyIndex = if (mainPlayerProxiesMediaPlaylist) currentStreamProxy + 1 else currentStreamProxy
                        val useProxy = useStreamProxy && !stopProxy && streamProxyList?.getOrNull(nextStreamProxyIndex)?.proxyMediaPlaylist == true
                        val useVideoSwap = useVideoSwap && !stopVideoSwap
                        val hideAds = prefs().getBoolean(C.PLAYER_HIDE_ADS, false) || TvExperimentalAdblock.isSwapAdblockEnabled(this@ExoPlayerService)
                        if (!(useProxy || useVideoSwap || hideAds) && (player?.currentManifest as? HlsManifest)?.mediaPlaylist != null) {
                            // nothing looks for ads: the first playlist has nothing to wait for
                            checkFirstPlaylist = false
                            checkStreamPictureShown()
                        }
                        if (useProxy || useVideoSwap || hideAds) {
                            val playlist = (player?.currentManifest as? HlsManifest)?.mediaPlaylist
                            val ads = if (shadowAdActive && !videoSwapActive && !proxyMediaPlaylist) {
                                if (playlist != null) {
                                    checkFirstPlaylist = false
                                }
                                false
                            } else {
                                checkPlaylist(playlist, mainPlayer = true)
                            }
                            val oldValue = playingAds
                            playingAds = ads
                            // the ad being blocked from the marks of Twitch ("2/3", its end), for the badge
                            if (ads) {
                                adDelayJob?.cancel()
                                adDelayJob = null
                                backLiveFrom = 0L
                                backLiveProgress = 0f
                                player?.setPlaybackSpeed(1f)
                                if (!oldValue) {
                                    resetAdPod()
                                }
                                updateAdPod(playlist)
                            }
                            checkStreamPictureShown()
                            if (ads) {
                                if (!oldValue) {
                                    // pre-roll (start of the stream) or mid-roll, shown in the badge of the ad blocker
                                    adRollType = rollTypeOf(playlist) ?: if (firstPlaylistAd) "preroll" else "midroll"
                                    firstPlaylistAd = false
                                    // statistics of the home: an ad break handled by the ad blocker (or a proxy)
                                    com.github.andreyasadchy.xtra.ui.tv.TvStats.addAdBlocked(this@ExoPlayerService)
                                    when {
                                        useProxy -> {
                                            if (!proxyMediaPlaylist) {
                                                if (mainPlayerProxiesMediaPlaylist) {
                                                    currentStreamProxy = nextStreamProxyIndex
                                                }
                                                liveTimeShiftedBehindMs = 0L
                                                proxyMediaPlaylist = true
                                                serviceListener?.toast(R.string.starting_proxy, Toast.LENGTH_SHORT)
                                                player?.let { player ->
                                                    if (quality?.name != VideoQuality.AUDIO_ONLY_QUALITY) {
                                                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                                            setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                                                        }.build()
                                                    }
                                                    player.volume = 0f
                                                }
                                                scheduleSecondaryPlayerSafetyTimeout(isProxy = true)
                                                startSecondaryPlayer(true)
                                            }
                                        }
                                        useVideoSwap -> {
                                            if (!videoSwapActive) {
                                                liveTimeShiftedBehindMs = 0L
                                                startVideoSwap()
                                            }
                                        }
                                        else -> hideAdFallback()
                                    }
                                }
                            } else if (proxyMediaPlaylist || videoSwapActive || hidden) {
                                startReturnToLiveIfNeeded()
                            }
                        }
                    }
                }

                override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                    updatePlaybackState()
                }

                override fun onPlayerError(error: PlaybackException) {
                    updatePlaybackState()
                    when (type) {
                        STREAM -> {
                            val generation = streamGeneration
                            val login = channelLogin
                            val responseCode = (player?.playerError?.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
                            val timeout = (player?.playerError?.cause as? DataSourceException)?.reason?.let {
                                it == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                                        || it == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                            } == true
                            val isNetworkAvailable = isNetworkValidated()
                            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                                if (intentionalStopOrPause) {
                                    liveBufferExpiredWhilePaused = true
                                    return
                                }
                                val behindShift = liveTimeShiftedBehindMs
                                if (isTvDevice && !experimentalVodActive && behindShift >= 4_000L) {
                                    val nowElapsed = android.os.SystemClock.elapsedRealtime()
                                    val frameEpoch = getStreamPictureEpochMs() ?: (TwitchClock.nowMs() - behindShift)
                                    val uptimeAtFrame = TvExperimentalAdblock.parseEpochMs(createdAt)
                                        ?.let { (frameEpoch - it).coerceAtLeast(0L) }
                                    if (uptimeAtFrame != null) {
                                        clearLivePauseState()
                                        pendingDvrResume = PendingDvrResume(
                                            channelLogin = channelLogin,
                                            pausedAtElapsedMs = nowElapsed,
                                            pausedPictureEpochMs = frameEpoch,
                                            behindLiveAtPauseMs = behindShift,
                                        )
                                        if (serviceListener?.onLivePauseResumeToDvr(uptimeAtFrame) == true) {
                                            return
                                        }
                                        pendingDvrResume = null
                                    }
                                }
                                clearLivePauseState()
                                player?.seekToDefaultPosition()
                                player?.prepare()
                                player?.play()
                            } else if (isNetworkAvailable) {
                                when {
                                    responseCode == 404 -> {
                                        streamEnded = true
                                        liveRecoveryJob?.cancel()
                                        liveRecoveryJob = null
                                        serviceListener?.toast(R.string.stream_ended, Toast.LENGTH_LONG)
                                    }
                                    useCustomProxy && (responseCode >= 400 || timeout) -> {
                                        val host = customProxyList?.getOrNull(currentCustomProxy)?.url?.let {
                                            it.toUri().host ?: "https://$it".toUri().host
                                        }
                                        val proxyHost = customProxyList?.getOrNull(currentCustomProxy)?.let { customProxyHost(it) }
                                        currentCustomProxy += 1
                                        if (responseCode == 403) {
                                            // 403 = geo-blocked / forbidden on this channel: skip for this channel only and retry immediately
                                            proxyHost?.let { geoBlockedProxiesForChannel.add(it) }
                                            liveRecoveryJob?.cancel()
                                            liveRecoveryJob = lifecycleScope.launch {
                                                if (generation == streamGeneration && !intentionalStopOrPause && !streamEnded) {
                                                    liveRecoveryJob = null
                                                    restartPlayer(fromAutoRecovery = true)
                                                }
                                            }
                                        } else {
                                            // not tried again for a while, on this stream or the next ones
                                            proxyHost?.let { TvProxyStatus.markFailed(it) }
                                            if (host != null) {
                                                serviceListener?.toast(getString(R.string.proxy_error, host), Toast.LENGTH_LONG)
                                            }
                                            scheduleLiveRecovery(generation, login, initialDelayMs = 1500L)
                                        }
                                    }
                                    useStreamProxy && (responseCode >= 400 || timeout) -> {
                                        val host = streamProxyList?.getOrNull(currentStreamProxy)?.host
                                        currentStreamProxy += 1
                                        if (responseCode == 403) {
                                            liveRecoveryJob?.cancel()
                                            liveRecoveryJob = lifecycleScope.launch {
                                                if (generation == streamGeneration && !intentionalStopOrPause && !streamEnded) {
                                                    liveRecoveryJob = null
                                                    restartPlayer(fromAutoRecovery = true)
                                                }
                                            }
                                        } else {
                                            if (host != null) {
                                                serviceListener?.toast(getString(R.string.proxy_error, host), Toast.LENGTH_LONG)
                                            }
                                            scheduleLiveRecovery(generation, login, initialDelayMs = 1500L)
                                        }
                                    }
                                    isSwapping || hidden -> {
                                        // Background main player errored while ads are blocked: reconnect it silently at live edge
                                        lifecycleScope.launch {
                                            delay(1000.milliseconds)
                                            if ((isSwapping || hidden) && generation == streamGeneration) {
                                                player?.seekToDefaultPosition()
                                                player?.prepare()
                                                player?.play()
                                            }
                                        }
                                    }
                                    responseCode == 403 && !useCustomProxy && !useStreamProxy && !swapPlusEmbedFallbackToSite &&
                                        TvExperimentalAdblock.isSwapPlusEnabled(this@ExoPlayerService) -> {
                                        // Swap+ primary playerType="embed" rejected with 403 -> fall back cleanly to "site"
                                        swapPlusEmbedFallbackToSite = true
                                        android.util.Log.i("TvShadowAdblock", "Primary playerType=embed returned HTTP 403 on $login -> falling back to site")
                                        liveRecoveryJob?.cancel()
                                        liveRecoveryJob = lifecycleScope.launch {
                                            if (generation == streamGeneration && !intentionalStopOrPause && !streamEnded) {
                                                liveRecoveryJob = null
                                                restartPlayer(fromAutoRecovery = true)
                                            }
                                        }
                                    }
                                    else -> {
                                        val isCodecError = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                                                error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                                                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                                                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                                                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
                                                error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
                                        if (!fallbackH264ForStream && !useCustomProxy) {
                                            fallbackH264ForStream = true
                                            if (isCodecError) {
                                                // Hardware AV1/HEVC/1440p decoder failed: switch immediately to H.264 1080p without error toast
                                                liveRecoveryJob?.cancel()
                                                liveRecoveryJob = lifecycleScope.launch {
                                                    if (generation == streamGeneration && !intentionalStopOrPause && !streamEnded) {
                                                        liveRecoveryJob = null
                                                        restartPlayer(fromAutoRecovery = true)
                                                    }
                                                }
                                            } else {
                                                serviceListener?.toast(R.string.player_error, Toast.LENGTH_SHORT)
                                                scheduleLiveRecovery(generation, login, initialDelayMs = 1500L)
                                            }
                                        } else {
                                            serviceListener?.toast(R.string.player_error, Toast.LENGTH_SHORT)
                                            scheduleLiveRecovery(generation, login, initialDelayMs = 1500L)
                                        }
                                    }
                                }
                            } else if (!(isSwapping || hidden) && !intentionalStopOrPause && !streamEnded) {
                                // Brief Wi-Fi band-steer / network drop: wait quietly for connectivity and auto-recover
                                scheduleLiveRecovery(generation, login, initialDelayMs = 2000L)
                            }
                        }
                        VIDEO -> {
                            val responseCode = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
                            val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
                            val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                            val isNetworkAvailable = networkCapabilities != null
                                    && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            if (isNetworkAvailable) {
                                when {
                                    !skipAccessToken && responseCode != 0 && videoAnimatedPreviewURL != null -> {
                                        skipAccessToken = true
                                        videoAnimatedPreviewURL?.let { preview ->
                                            val backupQualities = backupQualities
                                            qualities = buildVodCdnQualities(preview, backupQualities)
                                            if (backupQualities != null) {
                                                setDefaultQuality()
                                            } else {
                                                quality = qualities?.firstOrNull()
                                            }
                                            serviceListener?.changePlayerMode()
                                            val url = quality?.url
                                            if (url != null) {
                                                player?.let { player ->
                                                    val playbackPosition = (videoStartPosition ?: player.currentPosition).coerceAtLeast(0L)
                                                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                                        setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, false)
                                                    }.build()
                                                    player.setMediaSource(
                                                        buildVodHlsMediaSource(url),
                                                        playbackPosition
                                                    )
                                                    player.volume = userVolume()
                                                    player.setPlaybackSpeed(if (videoId.isNullOrBlank()) 1f else prefs().getFloat(C.PLAYER_SPEED, 1f))
                                                    player.prepare()
                                                    player.playWhenReady = true
                                                }
                                            }
                                        }
                                    }
                                    !skipAccessToken && responseCode != 0 && videoAnimatedPreviewURL == null && !videoId.isNullOrBlank() && !videoPreviewLookupDone -> {
                                        // sub-only VODs play from the CDN through the preview URL: fetch it when the video was opened without it
                                        videoPreviewLookupDone = true
                                        val listener = this
                                        lifecycleScope.launch {
                                            val preview = try {
                                                xtraModule.graphQLRepository.loadQueryVideo(
                                                    networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                                                    headers = TwitchApiHelper.getGQLHeaders(this@ExoPlayerService),
                                                    id = videoId
                                                ).data?.video?.animatedPreviewURL
                                            } catch (e: Exception) {
                                                null
                                            }
                                            if (preview != null) {
                                                videoAnimatedPreviewURL = preview
                                                listener.onPlayerError(error)
                                            } else {
                                                serviceListener?.toast(R.string.video_subscribers_only, Toast.LENGTH_LONG)
                                            }
                                        }
                                    }
                                    responseCode == 403 -> {
                                        serviceListener?.toast(R.string.video_subscribers_only, Toast.LENGTH_LONG)
                                    }
                                    else -> {
                                        serviceListener?.toast(R.string.player_error, Toast.LENGTH_SHORT)
                                        lifecycleScope.launch {
                                            delay(1500.milliseconds)
                                            player?.prepare()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    updatePlaybackState()
                    updateNotification()
                }

                override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                    updatePlaybackState()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        hasReachedReadyForCurrentMedia = true
                        if (!dvrInitialSeekPending) {
                            videoStartPosition = null
                        }
                        streamEnded = false
                    } else if (playbackState == Player.STATE_BUFFERING &&
                        hasReachedReadyForCurrentMedia &&
                        player?.playWhenReady == true &&
                        !shouldIgnoreRebufferEvent()
                    ) {
                        sessionRebufferCount++
                    } else if (playbackState == Player.STATE_ENDED && type == STREAM) {
                        streamEnded = true
                        liveRecoveryJob?.cancel()
                        liveRecoveryJob = null
                    }
                    updatePlaybackState()
                    updateNotification()
                    onBufferingForAuto(playbackState)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updatePlaybackState()
                    if (isPlaying) {
                        pendingProxyStat?.let {
                            pendingProxyStat = null
                            com.github.andreyasadchy.xtra.ui.tv.TvStats.addProxy(this@ExoPlayerService, it)
                        }
                        if (savePositionTimer == null && type != STREAM) {
                            savePositionTimer = Timer().apply {
                                scheduleAtFixedRate(30000, 30000) {
                                    Handler(Looper.getMainLooper()).post {
                                        updateSavedPosition()
                                    }
                                }
                            }
                        }
                        stopServiceTimer?.cancel()
                        stopServiceTimer = null
                    } else {
                        savePositionTimer?.cancel()
                        savePositionTimer = null
                        updateSavedPosition(forceSync = true)
                        if (stopServiceTimer == null && serviceListener == null) {
                            stopServiceTimer = Timer().apply {
                                schedule(600000) {
                                    Handler(Looper.getMainLooper()).post {
                                        stopSelf()
                                    }
                                }
                            }
                        }
                    }
                }

                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                        lastUserSeekAt = android.os.SystemClock.elapsedRealtime()
                        if (!dvrInitialSeekPending && player?.playbackState == Player.STATE_READY) {
                            videoStartPosition = null
                        }
                        if (type == VIDEO && videoId?.toLongOrNull() != null) {
                            vodSeekSaveHandler.removeCallbacks(vodSeekSaveRunnable)
                            vodSeekSaveHandler.postDelayed(vodSeekSaveRunnable, 1_500L)
                        }
                    }
                    updatePlaybackState()
                }

                override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                    updatePlaybackState()
                }
            }
            val sessionCallback = object : MediaSession.Callback() {
                override fun onPrepare() {
                    player?.prepare()
                }

                override fun onPlay() {
                    play()
                }

                override fun onPause() {
                    pause()
                }

                override fun onSkipToNext() {
                    if (canMediaSessionFastForward(KeyEvent.KEYCODE_MEDIA_NEXT)) {
                        seekForward()
                    }
                }

                override fun onSkipToPrevious() {
                    if (canMediaSessionRewind(KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
                        seekBack()
                    }
                }

                override fun onFastForward() {
                    if (canMediaSessionFastForward(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
                        seekForward()
                    }
                }

                override fun onRewind() {
                    if (canMediaSessionRewind(KeyEvent.KEYCODE_MEDIA_REWIND)) {
                        seekBack()
                    }
                }

                override fun onStop() {
                    stop()
                }

                override fun onSeekTo(pos: Long) {
                    seekTo(pos)
                }

                override fun onSetPlaybackSpeed(speed: Float) {
                    player?.setPlaybackSpeed(speed)
                }

                override fun onCustomAction(action: String, extras: Bundle?) {
                    when (action) {
                        INTENT_REWIND -> seekBack()
                        INTENT_FAST_FORWARD -> if (!(isTvDevice && type == STREAM)) seekForward()
                    }
                }

                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val eventHandled = super.onMediaButtonEvent(mediaButtonIntent)
                    return if (eventHandled) {
                        true
                    } else {
                        if (mediaButtonIntent.action == Intent.ACTION_MEDIA_BUTTON) {
                            val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                            } else {
                                @Suppress("DEPRECATION")
                                mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                            }
                            if (keyEvent != null && keyEvent.action == KeyEvent.ACTION_DOWN) {
                                when (keyEvent.keyCode) {
                                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                                        if (canMediaSessionRewind(KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
                                            seekBack()
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    KeyEvent.KEYCODE_MEDIA_NEXT -> {
                                        if (canMediaSessionFastForward(KeyEvent.KEYCODE_MEDIA_NEXT)) {
                                            seekForward()
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    else -> false
                                }
                            } else false
                        } else false
                    }
                }
            }
            val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(this).setEnableDecoderFallback(true)
            val player = ExoPlayer.Builder(this, renderersFactory).apply {
                setLoadControl(createLoadControl())
                if (resources.getBoolean(R.bool.isTv)) {
                    // TV: the sound of a film, the audio focus is held by the app for every player (TvPlaybackSignals),
                    // and Bluetooth keyboards / remotes / HDMI audio sinks going idle must never pause the stream
                    setAudioAttributes(com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.playerAttributes, false)
                    setHandleAudioBecomingNoisy(false)
                } else {
                    setAudioAttributes(AudioAttributes.DEFAULT, prefs().getBoolean(C.PLAYER_AUDIO_FOCUS, false))
                    setHandleAudioBecomingNoisy(prefs().getBoolean(C.PLAYER_HANDLE_AUDIO_BECOMING_NOISY, true))
                }
                setSeekBackIncrementMs((prefs().getString(C.PLAYER_REWIND, "10")?.toLongOrNull() ?: 10L).coerceIn(1L, 3600L) * 1000L)
                setSeekForwardIncrementMs((prefs().getString(C.PLAYER_FORWARD, "10")?.toLongOrNull() ?: 10L).coerceIn(1L, 3600L) * 1000L)
                setBandwidthMeter(getBandwidthMeter(this@ExoPlayerService))
                setTrackSelector(createTrackSelector())
                setLivePlaybackSpeedControl(createLivePlaybackSpeedControl())
            }.build()
            this.player = player
            player.addListener(playerListener)
            player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    if (visiblePlayer === player) {
                        activeVideoDecoderName = decoderName
                    }
                }

                override fun onLoadCompleted(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                    mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                ) {
                    if (BuildConfig.DEBUG) {
                        when (mediaLoadData.dataType) {
                            androidx.media3.common.C.DATA_TYPE_MANIFEST -> TvLoadTimer.markPlaylist()
                            androidx.media3.common.C.DATA_TYPE_MEDIA -> TvLoadTimer.mark("Premier morceau de vidéo")
                        }
                    }
                    if (mediaLoadData.dataType == androidx.media3.common.C.DATA_TYPE_MEDIA &&
                        visiblePlayer === player &&
                        loadEventInfo.bytesLoaded > 0L
                    ) {
                        val segDurMs = mediaLoadData.mediaEndTimeMs - mediaLoadData.mediaStartTimeMs
                        if (mediaLoadData.mediaStartTimeMs != androidx.media3.common.C.TIME_UNSET &&
                            mediaLoadData.mediaEndTimeMs != androidx.media3.common.C.TIME_UNSET &&
                            segDurMs in 200L..15_000L
                        ) {
                            measuredMediaBitrateBps = (loadEventInfo.bytesLoaded * 8L * 1000L) / segDurMs
                        }
                    }
                }
            })
            val session = MediaSession(this, "ExoPlayerService")
            this.session = session
            session.setCallback(sessionCallback)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    session.setMediaButtonBroadcastReceiver(ComponentName(this, MediaButtonReceiver::class.java))
                } catch (e: IllegalArgumentException) {
                    // https://github.com/androidx/media/issues/1730
                }
            } else {
                @Suppress("DEPRECATION")
                session.setMediaButtonReceiver(
                    PendingIntent.getBroadcast(this, 0, Intent(Intent.ACTION_MEDIA_BUTTON).setClass(this, MediaButtonReceiver::class.java), PendingIntent.FLAG_MUTABLE)
                )
            }
            if (resources.getBoolean(R.bool.isTv)) {
                // TV: shown to the system as the sessions of the usual players (media buttons, transport controls, a queue
                // of one item), with the sound of a film: the launchers looking at it see a playback going on
                @Suppress("DEPRECATION")
                session.setFlags(7)
                session.setPlaybackToLocal(com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.systemAttributes)
            }
            session.isActive = true
            notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val channelId = getString(R.string.notification_playback_channel_id)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && notificationManager?.getNotificationChannel(channelId) == null) {
                notificationManager?.createNotificationChannel(
                    NotificationChannel(
                        channelId,
                        ContextCompat.getString(this, R.string.notification_playback_channel_title),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                            setShowBadge(false)
                        }
                    }
                )
            }
            start(restorePauseState)
        }
    }

    private fun start(restorePauseState: Boolean) {
        lifecycleScope.launch {
            resetSessionTelemetry()
            restorePlaybackState()
            experimentalFallback = ExperimentalFallback.NONE
            clearExperimentalBadgeNotice()
            when (type) {
                STREAM -> {
                    TvExperimentalAdblock.normalizePrefs(this@ExoPlayerService)
                    val expEnabled = TvExperimentalAdblock.isExperimentalEnabled(this@ExoPlayerService)
                    val wasExpUrl = playlistUrl?.contains("/tv_exp_vod/") == true
                    if (expEnabled || wasExpUrl) {
                        qualities = null
                        playlistUrl = null
                        restorePlaylist = false
                    }
                    experimentalVodActive = false
                    experimentalVodUserRewound = false
                    experimentalVodCreatedAtMs = null
                    experimentalVodBaseDir = null
                    experimentalVodUpgradeJob?.cancel()
                    experimentalVodUpgradeJob = null
                    clearLivePauseState()
                    activeDvrResume = null
                    dvrInitialSeekPending = false
                    intentionalStopOrPause = (restorePauseState && paused) || quality?.name == VideoQuality.CHAT_ONLY_QUALITY
                    streamEnded = false
                    liveRecoveryAttempt = 0
                    liveRecoveryJob?.cancel()
                    liveRecoveryJob = null
                    started = true
                    serviceListener?.started()
                    if (!qualities.isNullOrEmpty()) {
                        if (quality?.name == VideoQuality.AUDIO_ONLY_QUALITY) {
                            serviceListener?.changePlayerMode()
                            player?.let { player ->
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                    setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                                }.build()
                            }
                        }
                    } else if (expEnabled) {
                        useCustomProxy = false
                        useStreamProxy = false
                    } else {
                        useCustomProxy = prefs().getBoolean(C.PLAYER_USE_CUSTOM_PROXY, false)
                        if (!useCustomProxy) {
                            useStreamProxy = prefs().getBoolean(C.PLAYER_USE_STREAM_PROXY, false)
                        }
                    }
                    val allConfiguredProxies = runCatching { xtraModule.playerRepository.getCustomProxies() }.getOrDefault(emptyList())
                    cachedConfiguredProxies = allConfiguredProxies
                    if (useCustomProxy) {
                        customProxyList = allConfiguredProxies.filter {
                            it.enabled && !it.url.isNullOrBlank()
                        }.sortedBy { it.position }
                    }
                    // the custom proxies are the first backups of the ad blocker while an ad plays (in the mode "always", the
                    // other proxies than the one of the stream when an ad comes through it), back to the stream once it is over
                    val adsOnlyProxies = if (useCustomProxy) {
                        channelLogin?.let { login ->
                            customProxyList.orEmpty().mapIndexedNotNull { index, proxy ->
                                customProxyUrl(proxy, login)?.let { url -> VideoSwap(AD_PROXY_PLATFORM, url, index) }
                            }
                        }.orEmpty()
                    } else emptyList()
                    userAdsOnlyProxyCandidates = adsOnlyProxies.mapNotNull { swap ->
                        val url = swap.playerType ?: return@mapNotNull null
                        com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.BackupCandidate(
                            platform = AD_PROXY_PLATFORM,
                            playerType = url,
                            isProxy = true,
                            isUserConfiguredProxy = true,
                            proxyHost = com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.extractHost(url),
                            sourcePosition = swap.position,
                        )
                    }
                    // option: the custom proxies only while an ad plays, the stream itself straight from Twitch (low latency, 1440p)
                    if (useCustomProxy && prefs().getString(C.PLAYER_CUSTOM_PROXY_MODE, "0") == "1") {
                        useCustomProxy = false
                    }
                    if (useStreamProxy) {
                        streamProxyList = xtraModule.playerRepository.getStreamProxies().filter {
                            it.enabled && !it.host.isNullOrBlank() && it.port != null
                                    && (it.proxyPlaybackAccessToken || it.proxyMultivariantPlaylist || it.proxyMediaPlaylist)
                        }.sortedBy { it.position }
                    }
                    val adblock = TvExperimentalAdblock.isSwapAdblockEnabled(this@ExoPlayerService)
                    // the ad blocker also backs up the proxies: if an ad still comes through them, the playlist of another player type is used
                    useVideoSwap = (!useCustomProxy && !useStreamProxy && prefs().getBoolean(C.PLAYER_USE_VIDEO_SWAP, true)) || adblock || adsOnlyProxies.isNotEmpty()
                    if (useVideoSwap) {
                        savedVideoSwaps = xtraModule.playerRepository.getVideoSwapItems(this@ExoPlayerService).filter {
                            it.enabled && !it.platform.isNullOrBlank() && !it.playerType.isNullOrBlank()
                        }.sortedBy { it.position }
                    } else {
                        savedVideoSwaps = emptyList()
                    }
                    // the custom proxies are checked meanwhile: the offline ones are not tried (from the next stream for the one
                    // of the stream in the mode "always", the stream does not wait for it)
                    adsOnlyProxies.mapNotNull { swap -> swap.playerType?.let { url -> adProxyHost(swap)?.let { it to url } } }.forEach { (host, url) ->
                        lifecycleScope.launch {
                            if (!TvProxyStatus.reachable(this@ExoPlayerService, url)) {
                                TvProxyStatus.markFailed(host)
                            }
                        }
                    }
                    loadStream(restorePauseState)
                }
                VIDEO -> {
                    started = true
                    serviceListener?.started()
                    if (videoId != null) {
                        if (!qualities.isNullOrEmpty() && quality?.name == VideoQuality.AUDIO_ONLY_QUALITY) {
                            serviceListener?.changePlayerMode()
                            player?.let { player ->
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                    setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                                }.build()
                            }
                        }
                        loadVideo(restorePauseState)
                        if (title == null) {
                            updateVideoInfo()
                        }
                    } else {
                        val resume = pendingDvrResume?.takeIf {
                            it.channelLogin == null || it.channelLogin.equals(channelLogin, ignoreCase = true)
                        }
                        pendingDvrResume = null
                        activeDvrResume = resume
                        val initialPos = (savedPosition ?: 0L).coerceAtLeast(0L)
                        videoStartPosition = initialPos
                        dvrInitialSeekPending = resume != null || initialPos > 0L
                        qualities?.let { list ->
                            qualities = list
                                .sortedByDescending { it.bitrate }
                                .sortedByDescending { it.frameRate }
                                .sortedByDescending { it.resolution }
                                .toMutableList().apply {
                                    find { it.name.equals("source", true) }?.let { source ->
                                        remove(source)
                                        add(0, VideoQuality(VideoQuality.SOURCE_QUALITY, source.resolution, source.frameRate, source.bitrate, source.codecs, source.url))
                                    }
                                    val audio = find { it.name?.startsWith("audio", true) == true }
                                    audio?.let { remove(it) }
                                    add(VideoQuality(VideoQuality.AUDIO_ONLY_QUALITY, audio?.resolution, audio?.frameRate, audio?.bitrate, audio?.codecs, audio?.url))
                                }
                            setDefaultQuality()
                            serviceListener?.changePlayerMode()
                            val url = quality?.url
                            if (url != null) {
                                player?.let { player ->
                                    if (quality?.name == VideoQuality.AUDIO_ONLY_QUALITY) {
                                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                            setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                                        }.build()
                                    }
                                    player.setMediaSource(
                                        buildVodHlsMediaSource(url),
                                        initialPos
                                    )
                                    player.volume = userVolume()
                                    player.setPlaybackSpeed(if (videoId.isNullOrBlank()) 1f else prefs().getFloat(C.PLAYER_SPEED, 1f))
                                    player.prepare()
                                    player.playWhenReady = !restorePauseState || !paused
                                }
                            } else {
                                activeDvrResume = null
                                dvrInitialSeekPending = false
                                videoStartPosition = null
                            }
                        } ?: run {
                            activeDvrResume = null
                            dvrInitialSeekPending = false
                            videoStartPosition = null
                        }
                    }
                }
                CLIP -> {
                    started = true
                    serviceListener?.started()
                    loadClip(restorePauseState)
                }
                OFFLINE_VIDEO -> {
                    offlineVideoId?.let { id ->
                        val video = xtraModule.offlineVideosRepository.getById(id)
                        if (video != null) {
                            val playbackPosition = if (prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                                video.lastWatchPosition
                            } else {
                                null
                            } ?: savedPosition ?: 0
                            chatUrl = video.chatUrl
                            started = true
                            serviceListener?.started()
                            if (qualities.isNullOrEmpty()) {
                                qualities = listOf(
                                    VideoQuality(VideoQuality.SOURCE_QUALITY, url = video.url),
                                    VideoQuality(VideoQuality.AUDIO_ONLY_QUALITY),
                                )
                                setDefaultQuality()
                            }
                            serviceListener?.changePlayerMode()
                            val url = quality?.url ?: qualities?.firstOrNull()?.url
                            if (url != null) {
                                player?.let { player ->
                                    if (quality?.name == VideoQuality.AUDIO_ONLY_QUALITY) {
                                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                            setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                                        }.build()
                                    }
                                    player.setMediaItem(MediaItem.fromUri(url))
                                    player.volume = userVolume()
                                    player.setPlaybackSpeed(prefs().getFloat(C.PLAYER_SPEED, 1f))
                                    player.prepare()
                                    player.playWhenReady = true
                                    player.seekTo(playbackPosition)
                                }
                            }
                        }
                    }
                }
                else -> stopSelf()
            }
        }
    }

    private var loadingStreamCount = 0

    private fun scheduleExperimentalVodUpgrade(generation: Int, login: String) {
        experimentalVodUpgradeJob?.cancel()
        experimentalVodUpgradeJob = lifecycleScope.launch {
            repeat(TvExperimentalAdblock.UPGRADE_MAX_ATTEMPTS) {
                delay(TvExperimentalAdblock.UPGRADE_POLL_INTERVAL_MS)
                if (generation != streamGeneration || !created || !started || type != STREAM ||
                    intentionalStopOrPause || streamEnded || experimentalVodActive ||
                    !TvExperimentalAdblock.isExperimentalEnabled(this@ExoPlayerService) ||
                    channelLogin != login || localVideoOff
                ) {
                    return@launch
                }
                val outcome = TvExperimentalAdblock.resolveLiveVod(
                    context = this@ExoPlayerService,
                    xtraModule = xtraModule,
                    channelLogin = login,
                    streamIdHint = streamId,
                    createdAtHint = createdAt,
                    fallbackH264 = fallbackH264ForStream,
                )
                if (!outcome.channelIsLive) {
                    return@launch
                }
                val vod = outcome.vod
                if (vod != null && vod.vodDurationMs >= TvExperimentalAdblock.UPGRADE_MIN_VOD_DURATION_MS) {
                    if (generation != streamGeneration || !created || !started || type != STREAM ||
                        intentionalStopOrPause || streamEnded || experimentalVodActive ||
                        !TvExperimentalAdblock.isExperimentalEnabled(this@ExoPlayerService)
                    ) {
                        return@launch
                    }
                    // Completely tear down any live VAFT secondary player and ad state before switching onto VOD
                    freezeWatchJob?.cancel()
                    freezeWatchJob = null
                    adMainWatchJob?.cancel()
                    adMainWatchJob = null
                    secondaryLoadJob?.cancel()
                    secondaryLoadJob = null
                    videoSwapRetryJob?.cancel()
                    videoSwapRetryJob = null
                    adDelayJob?.cancel()
                    adDelayJob = null
                    if (secondaryPlayer != null || videoSwapActive || proxyMediaPlaylist) {
                        stopSecondaryPlayer()
                    }
                    playingAds = false
                    backLiveFrom = 0L
                    backLiveProgress = 0f
                    resetAdPod()
                    if (hidden) {
                        hidden = false
                        serviceListener?.setPlayerSurface(false)
                    }
                    if (streamId.isNullOrBlank()) streamId = outcome.streamId
                    if (createdAt.isNullOrBlank()) createdAt = outcome.createdAtIso
                    experimentalVodCreatedAtMs = outcome.createdAtMs
                    experimentalVodBaseDir = vod.baseDir
                    experimentalVodActive = true
                    experimentalVodUserRewound = false
                    liveBufferTrackerResetGen++
                    experimentalFallback = ExperimentalFallback.NONE
                    qualities = null
                    restorePlaylist = false
                    playlistUrl = vod.masterUri.toString()
                    checkFirstPlaylist = false
                    player?.let { p ->
                        val isAudioOnly = quality?.name == VideoQuality.AUDIO_ONLY_QUALITY || videoHidden
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().apply {
                            setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, isAudioOnly)
                        }.build()
                        p.setMediaSource(
                            TvExperimentalAdblock.buildMediaSource(
                                this@ExoPlayerService,
                                xtraModule,
                                vod.masterUri,
                                allowCustomLiveSpeed = true,
                            )
                        )
                        p.volume = userVolume()
                        p.setPlaybackSpeed(1f)
                        p.prepare()
                        p.playWhenReady = !paused
                    }
                    showExperimentalBadgeNotice(R.string.tv_adblock_exp_switched)
                    return@launch
                } else if (vod == null && outcome.streamUptimeMs != null && outcome.streamUptimeMs >= TvExperimentalAdblock.NEW_STREAM_MAX_UPTIME_MS) {
                    // Streamer does not support ongoing recording: keep Swap Adblock active without further polling
                    if (experimentalFallback != ExperimentalFallback.UNSUPPORTED) {
                        experimentalFallback = ExperimentalFallback.UNSUPPORTED
                        showExperimentalBadgeNotice(R.string.tv_adblock_exp_unsupported_title, R.string.tv_adblock_exp_fallback_swap)
                    }
                    return@launch
                }
            }
            if (generation == streamGeneration && created && started && type == STREAM &&
                !experimentalVodActive && experimentalFallback == ExperimentalFallback.NEW_STREAM &&
                TvExperimentalAdblock.isExperimentalEnabled(this@ExoPlayerService)
            ) {
                experimentalFallback = ExperimentalFallback.UNSUPPORTED
                showExperimentalBadgeNotice(R.string.tv_adblock_exp_unsupported_title, R.string.tv_adblock_exp_fallback_swap)
            }
        }
    }

    private suspend fun loadStream(restorePauseState: Boolean = false, restart: Boolean = false) {
        loadingStreamCount++
        try {
        experimentalVodUpgradeJob?.cancel()
        experimentalVodUpgradeJob = null
        // the stream loads (again): its first seconds are not counted as stops for the quality of Auto
        playingSince = 0L
        if (!restart) {
            experimentalVodUserRewound = false
            experimentalFallback = ExperimentalFallback.NONE
            clearExperimentalBadgeNotice()
            // an ad at the start of the stream is looked for in its whole first playlist
            checkFirstPlaylist = true
            firstPlaylistAd = false
            adRollType = null
            // the loading picture stays until a picture of the stream itself is shown
            mainFrameRendered = false
            streamPictureShown = false
            TvLoadTimer.mark("Ouverture du lecteur")
        } else {
            // a restart (ad blocker, error): the player asks the access itself
            channelLogin?.let { TvStreamPrefetch.forget(it) }
        }
        channelLogin?.let { channelLogin ->
            if (TvExperimentalAdblock.isExperimentalEnabled(this@ExoPlayerService) && quality?.name != VideoQuality.CHAT_ONLY_QUALITY) {
                val outcome = TvExperimentalAdblock.resolveLiveVod(
                    context = this@ExoPlayerService,
                    xtraModule = xtraModule,
                    channelLogin = channelLogin,
                    streamIdHint = streamId,
                    createdAtHint = createdAt,
                    fallbackH264 = fallbackH264ForStream,
                )
                if (streamId.isNullOrBlank() && !outcome.streamId.isNullOrBlank()) {
                    streamId = outcome.streamId
                }
                if (createdAt.isNullOrBlank() && !outcome.createdAtIso.isNullOrBlank()) {
                    createdAt = outcome.createdAtIso
                }
                experimentalVodCreatedAtMs = outcome.createdAtMs
                val vod = outcome.vod
                if (vod != null && vod.vodDurationMs >= TvExperimentalAdblock.MIN_INITIAL_VOD_DURATION_MS) {
                    experimentalVodBaseDir = vod.baseDir
                    experimentalVodActive = true
                    experimentalVodUserRewound = false
                    experimentalFallback = ExperimentalFallback.NONE
                    clearExperimentalBadgeNotice()
                    qualities = null
                    restorePlaylist = false
                    playlistUrl = vod.masterUri.toString()
                    pendingProxyStat = null
                    checkFirstPlaylist = false
                    if (!videoHidden && quality?.name != VideoQuality.AUDIO_ONLY_QUALITY && serviceListener == null) {
                        kotlinx.coroutines.withTimeoutOrNull(400L) {
                            while (serviceListener == null) delay(10L)
                        }
                    }
                    player?.let { player ->
                        player.setMediaSource(
                            TvExperimentalAdblock.buildMediaSource(
                                this@ExoPlayerService,
                                xtraModule,
                                vod.masterUri,
                                allowCustomLiveSpeed = true,
                            )
                        )
                        if (fallbackH264ForStream) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setMaxVideoSize(1920, 1080)
                                .setForceHighestSupportedBitrate(false)
                                .build()
                        }
                        player.volume = userVolume()
                        player.setPlaybackSpeed(1f)
                        player.prepare()
                        player.playWhenReady = !restorePauseState || !paused
                    }
                    return
                } else {
                    experimentalVodActive = false
                    experimentalVodBaseDir = null
                    experimentalVodUserRewound = false
                    if (playlistUrl?.contains("/tv_exp_vod/") == true) {
                        playlistUrl = null
                        qualities = null
                    }
                    val isKnownUnsupported = outcome.channelIsLive &&
                        outcome.streamUptimeMs != null &&
                        outcome.streamUptimeMs >= TvExperimentalAdblock.NEW_STREAM_MAX_UPTIME_MS &&
                        vod == null
                    if (isKnownUnsupported) {
                        experimentalFallback = ExperimentalFallback.UNSUPPORTED
                        if (!restart) {
                            showExperimentalBadgeNotice(R.string.tv_adblock_exp_unsupported_title, R.string.tv_adblock_exp_fallback_swap)
                        }
                    } else {
                        experimentalFallback = ExperimentalFallback.NEW_STREAM
                        if (!restart) {
                            showExperimentalBadgeNotice(R.string.tv_adblock_exp_new_stream_title, R.string.tv_adblock_exp_temp_swap)
                        }
                        scheduleExperimentalVodUpgrade(streamGeneration, channelLogin)
                    }
                }
            } else {
                experimentalVodActive = false
                experimentalVodUserRewound = false
                experimentalFallback = ExperimentalFallback.NONE
                clearExperimentalBadgeNotice()
                experimentalVodCreatedAtMs = null
                experimentalVodBaseDir = null
                if (playlistUrl?.contains("/tv_exp_vod/") == true) {
                    playlistUrl = null
                    qualities = null
                }
            }
            var streamProxy = if (useStreamProxy) {
                streamProxyList?.getOrNull(currentStreamProxy).also {
                    if (it == null) {
                        useStreamProxy = false
                    }
                }
            } else null
            val needsFreshUrl = restart || qualities.isNullOrEmpty()
            var fetchedUrl: String? = null
            waitingIntegrity = false
            if (needsFreshUrl) {
                val proxyUrl = if (useCustomProxy) {
                    // the custom proxies known offline or geo-blocked (403) on this channel are not tried
                    while (customProxyList?.getOrNull(currentCustomProxy)?.let { customProxyHost(it) }?.let {
                        TvProxyStatus.isFailed(it) || geoBlockedProxiesForChannel.contains(it)
                    } == true) {
                        currentCustomProxy += 1
                    }
                    customProxyList?.getOrNull(currentCustomProxy)?.let { proxy -> customProxyUrl(proxy, channelLogin) }
                } else null
                if (proxyUrl != null) {
                    fetchedUrl = proxyUrl
                    playlistUrl = proxyUrl
                } else {
                    useCustomProxy = false
                    val codecOverride = when {
                        fallbackH264ForStream -> "h264"
                        swapPlusForceH264ForStream -> "avc1"
                        else -> null
                    }
                    val playerTypeOverride = if (swapPlusEmbedFallbackToSite) "site" else null
                    val url = if (streamProxy?.proxyPlaybackAccessToken == true) {
                        var url: String?
                        while (true) {
                            val result = getStreamPlaylistUrl(channelLogin, streamProxy, codecOverride, playerTypeOverride)
                            if (result != null) {
                                url = result
                                break
                            } else {
                                val host = streamProxy?.host
                                currentStreamProxy += 1
                                if (host != null) {
                                    serviceListener?.toast(getString(R.string.proxy_error, host), Toast.LENGTH_LONG)
                                }
                                streamProxy = streamProxyList?.getOrNull(currentStreamProxy)
                                if (streamProxy == null) {
                                    useStreamProxy = false
                                    url = getStreamPlaylistUrl(channelLogin, supportedCodecsOverride = codecOverride, playerTypeOverride = playerTypeOverride)
                                    break
                                } else {
                                    if (!streamProxy.proxyPlaybackAccessToken) {
                                        url = getStreamPlaylistUrl(
                                            channelLogin,
                                            supportedCodecsOverride = codecOverride,
                                            playerTypeOverride = playerTypeOverride,
                                            allowSwapPlus = false,
                                        )
                                        break
                                    }
                                }
                            }
                        }
                        url
                    } else {
                        // asked as soon as OK was pressed (same request, no proxy): not asked a second time unless falling back to H.264 / site
                        (if (!restart && !fallbackH264ForStream && !swapPlusForceH264ForStream && !swapPlusEmbedFallbackToSite && !useStreamProxy) TvStreamPrefetch.take(channelLogin) else null)
                            ?: getStreamPlaylistUrl(
                                channelLogin,
                                supportedCodecsOverride = codecOverride,
                                playerTypeOverride = playerTypeOverride,
                                allowSwapPlus = !useStreamProxy,
                            )
                    }
                    fetchedUrl = url
                    if (url != null || !restart) {
                        playlistUrl = url
                    }
                }
            }
            val url = if (needsFreshUrl) fetchedUrl else playlistUrl
            TvLoadTimer.mark("Accès Twitch (jeton)")
            if (url != null) {
                // statistics of the home: the proxy the stream goes through (the list of the app or added ones),
                // counted once the stream plays so a proxy that fails is not counted
                pendingProxyStat = when {
                    useCustomProxy -> url.toUri().host?.removePrefix("www.")
                    else -> streamProxy?.takeIf { it.proxyPlaybackAccessToken || it.proxyMultivariantPlaylist }?.host
                }
                if (!videoHidden && quality?.name != VideoQuality.AUDIO_ONLY_QUALITY && serviceListener == null) {
                    // Wait for the new player fragment to bind its SurfaceView so MediaCodec configures directly on the real surface
                    kotlinx.coroutines.withTimeoutOrNull(400L) {
                        while (serviceListener == null) delay(10L)
                    }
                }
                player?.let { player ->
                    val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                    val customProxyUrl = if (useCustomProxy) {
                        url
                    } else null
                    val proxyTimeout = prefs().getString(C.PROXY_TIMEOUT, "3000")?.toIntOrNull() ?: 3000
                    val proxyHost = streamProxy?.host
                    val proxyPort = streamProxy?.port
                    val proxyUser = streamProxy?.username
                    val proxyPassword = streamProxy?.password
                    val proxyMultivariantPlaylist = streamProxy?.proxyMultivariantPlaylist == true && !proxyHost.isNullOrBlank()
                    val proxyMainMediaPlaylist = streamProxy?.proxyMediaPlaylist == true && !proxyHost.isNullOrBlank()
                    mainPlayerProxiesMediaPlaylist = proxyMainMediaPlaylist
                    com.github.andreyasadchy.xtra.ui.tv.TvVodAudioRecovery.clearActiveState()
                    val useShadowAdblock = TvExperimentalAdblock.isSwapPlusEnabled(this@ExoPlayerService) &&
                        !useCustomProxy &&
                        !useStreamProxy &&
                        !proxyMultivariantPlaylist &&
                        !proxyMainMediaPlaylist
                    swapPlusActiveForStream = useShadowAdblock
                    if (useShadowAdblock) {
                        com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.onChannelNavigated(
                            this@ExoPlayerService,
                            channelLogin,
                            multiStreamTile = false,
                            forceH264 = true,
                        )
                    }
                    player.setMediaSource(
                        HlsMediaSource.Factory(
                            DefaultDataSource.Factory(
                                this@ExoPlayerService,
                                when {
                                    networkLibrary == C.HTTP_ENGINE && xtraModule.httpEngine.value != null -> @SuppressLint("NewApi") {
                                        val proxyClient = if ((proxyMultivariantPlaylist || proxyMainMediaPlaylist) && !proxyHost.isNullOrBlank() && proxyPort != null) {
                                            xtraModule.getOrCreateProxyHttpEngine(application, proxyHost, proxyPort, proxyUser, proxyPassword)
                                        } else null
                                        val multivariantPlaylistProxyOkHttpClient = if (proxyMultivariantPlaylist && proxyClient == null) {
                                            xtraModule.okHttpClient.value.newBuilder().apply {
                                                val proxyTimeout = proxyTimeout.toLong()
                                                connectTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                writeTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                readTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                                    this,
                                                    proxyHost,
                                                    proxyPort,
                                                    proxyUser,
                                                    proxyPassword,
                                                    hostFilterRegex = Regex(MULTIVARIANT_PLAYLIST_REGEX),
                                                )
                                            }.build()
                                        } else null
                                        val mediaPlaylistProxyOkHttpClient = if (proxyMainMediaPlaylist && proxyClient == null) {
                                            xtraModule.okHttpClient.value.newBuilder().apply {
                                                val proxyTimeout = proxyTimeout.toLong()
                                                connectTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                writeTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                readTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                                    this,
                                                    proxyHost,
                                                    proxyPort,
                                                    proxyUser,
                                                    proxyPassword,
                                                    hostFilterRegex = Regex(MEDIA_PLAYLIST_REGEX),
                                                )
                                            }.build()
                                        } else null
                                        HttpEngineDataSource.Factory(
                                            xtraModule.httpEngine.value,
                                            xtraModule.cronetExecutor.value,
                                            customProxyUrl,
                                            proxyTimeout,
                                            proxyMultivariantPlaylist,
                                            proxyMainMediaPlaylist,
                                            proxyClient,
                                            multivariantPlaylistProxyOkHttpClient,
                                            mediaPlaylistProxyOkHttpClient
                                        ) { proxyMainMediaPlaylist }
                                    }
                                    networkLibrary == C.CRONET && xtraModule.cronetEngine.value != null -> {
                                        val proxyClient = if ((proxyMultivariantPlaylist || proxyMainMediaPlaylist) && !proxyHost.isNullOrBlank() && proxyPort != null) {
                                            xtraModule.getOrCreateProxyCronetEngine(application, proxyHost, proxyPort, proxyUser, proxyPassword)
                                        } else null
                                        val multivariantPlaylistProxyOkHttpClient = if (proxyMultivariantPlaylist && proxyClient == null) {
                                            xtraModule.okHttpClient.value.newBuilder().apply {
                                                val proxyTimeout = proxyTimeout.toLong()
                                                connectTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                writeTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                readTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                                    this,
                                                    proxyHost,
                                                    proxyPort,
                                                    proxyUser,
                                                    proxyPassword,
                                                    hostFilterRegex = Regex(MULTIVARIANT_PLAYLIST_REGEX),
                                                )
                                            }.build()
                                        } else null
                                        val mediaPlaylistProxyOkHttpClient = if (proxyMainMediaPlaylist && proxyClient == null) {
                                            xtraModule.okHttpClient.value.newBuilder().apply {
                                                val proxyTimeout = proxyTimeout.toLong()
                                                connectTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                writeTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                readTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                                    this,
                                                    proxyHost,
                                                    proxyPort,
                                                    proxyUser,
                                                    proxyPassword,
                                                    hostFilterRegex = Regex(MEDIA_PLAYLIST_REGEX),
                                                )
                                            }.build()
                                        } else null
                                        CronetDataSource.Factory(
                                            xtraModule.cronetEngine.value,
                                            xtraModule.cronetExecutor.value,
                                            customProxyUrl,
                                            proxyTimeout,
                                            proxyMultivariantPlaylist,
                                            proxyMainMediaPlaylist,
                                            proxyClient,
                                            multivariantPlaylistProxyOkHttpClient,
                                            mediaPlaylistProxyOkHttpClient
                                        ) { proxyMainMediaPlaylist }
                                    }
                                    else -> {
                                        val customProxyClient = if (customProxyUrl != null) {
                                            xtraModule.okHttpClient.value.newBuilder().apply {
                                                val proxyTimeout = proxyTimeout.toLong()
                                                connectTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                writeTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                readTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                            }.build()
                                        } else null
                                        val multivariantPlaylistProxyClient = if (proxyMultivariantPlaylist) {
                                            xtraModule.okHttpClient.value.newBuilder().apply {
                                                val proxyTimeout = proxyTimeout.toLong()
                                                connectTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                writeTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                readTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                                    this,
                                                    proxyHost,
                                                    proxyPort,
                                                    proxyUser,
                                                    proxyPassword,
                                                    hostFilterRegex = Regex(MULTIVARIANT_PLAYLIST_REGEX),
                                                )
                                            }.build()
                                        } else null
                                        val mediaPlaylistProxyClient = if (proxyMainMediaPlaylist) {
                                            xtraModule.okHttpClient.value.newBuilder().apply {
                                                val proxyTimeout = proxyTimeout.toLong()
                                                connectTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                writeTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                readTimeout(proxyTimeout, TimeUnit.MILLISECONDS)
                                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                                    this,
                                                    proxyHost,
                                                    proxyPort,
                                                    proxyUser,
                                                    proxyPassword,
                                                    hostFilterRegex = Regex(MEDIA_PLAYLIST_REGEX),
                                                )
                                            }.build()
                                        } else null
                                        OkHttpDataSource.Factory(
                                            xtraModule.okHttpClient.value,
                                            customProxyClient,
                                            customProxyUrl,
                                            multivariantPlaylistProxyClient,
                                            mediaPlaylistProxyClient
                                        ) { proxyMainMediaPlaylist }
                                    }
                                }
                            )
                        ).apply {
                            val baseParserFactory = CustomHlsPlaylistParserFactory()
                            shadowAdActive = false
                            setPlaylistParserFactory(
                                if (useShadowAdblock) {
                                    com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.ShadowPlaylistParserFactory(
                                        context = this@ExoPlayerService,
                                        delegate = baseParserFactory,
                                        channelLoginHint = channelLogin,
                                        onAdHandled = { active -> shadowAdActive = active },
                                        shouldBypass = { videoSwapActive || proxyMediaPlaylist },
                                        onCodecMismatchForceH264 = {
                                            if (!swapPlusForceH264ForStream && !fallbackH264ForStream && !useCustomProxy && !useStreamProxy) {
                                                swapPlusForceH264ForStream = true
                                                lifecycleScope.launch {
                                                    if (type == STREAM && !intentionalStopOrPause && !streamEnded) {
                                                        restartPlayer(fromAutoRecovery = true)
                                                    }
                                                }
                                            }
                                        },
                                    )
                                } else {
                                    baseParserFactory
                                }
                            )
                            setLoadErrorHandlingPolicy(
                                if (useShadowAdblock) {
                                    object : DefaultLoadErrorHandlingPolicy(6) {
                                        override fun getRetryDelayMsFor(
                                            loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo,
                                        ): Long {
                                            val httpErr = loadErrorInfo.exception as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
                                            if (httpErr?.responseCode == 403) {
                                                return androidx.media3.common.C.TIME_UNSET
                                            }
                                            return super.getRetryDelayMsFor(loadErrorInfo)
                                        }
                                    }
                                } else {
                                    DefaultLoadErrorHandlingPolicy(
                                        if (useCustomProxy || proxyMultivariantPlaylist || proxyMainMediaPlaylist) {
                                            1
                                        } else {
                                            6
                                        }
                                    )
                                }
                            )
                        }.createMediaSource(
                            MediaItem.Builder().apply {
                                setUri(url.toUri())
                                setMimeType(MimeTypes.APPLICATION_M3U8)
                                setLiveConfiguration(createLiveConfiguration())
                            }.build()
                        )
                    )
                    if (fallbackH264ForStream) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setMaxVideoSize(1920, 1080)
                            .setForceHighestSupportedBitrate(false)
                            .build()
                    }
                    player.volume = userVolume()
                    player.setPlaybackSpeed(1f)
                    player.prepare()
                    player.playWhenReady = !restorePauseState || !paused
                }
            } else if (type == STREAM && !waitingIntegrity && !intentionalStopOrPause && !streamEnded && !localVideoOff) {
                scheduleLiveRecovery(streamGeneration, channelLogin)
            }
        }
        } finally {
            loadingStreamCount = (loadingStreamCount - 1).coerceAtLeast(0)
        }
    }

    private var waitingIntegrity = false

    private suspend fun getStreamPlaylistUrl(
        channelLogin: String,
        streamProxy: StreamProxy? = null,
        supportedCodecsOverride: String? = null,
        playerTypeOverride: String? = null,
        allowSwapPlus: Boolean = true,
    ): String? {
        return try {
            loadStreamPlaylistUrl(
                this,
                xtraModule,
                channelLogin,
                streamProxy,
                supportedCodecsOverride,
                playerTypeOverride,
                allowSwapPlus,
            )
        } catch (e: Exception) {
            if (e.message == C.FAILED_INTEGRITY_CHECK) {
                waitingIntegrity = true
                integrity.emit("refreshStream")
            }
            null
        }
    }

    private var videoPreviewLookupDone = false

    /** Position the video starts at while its playlist is still loaded: the timeline shows it instead of 00:00. */
    var videoStartPosition: Long? = null
        private set

    /** Target position of an in-flight user seek so the progress bar never flashes back to 00:00 while buffering. */
    var pendingSeekPosition: Long? = null
        private set
    private var pendingSeekAtElapsedMs: Long = 0L

    private fun markPendingSeek(targetMs: Long) {
        pendingSeekPosition = targetMs.coerceAtLeast(0L)
        pendingSeekAtElapsedMs = android.os.SystemClock.elapsedRealtime()
    }

    fun getDisplayPositionMs(): Long? {
        videoStartPosition?.let { return it }
        val pending = pendingSeekPosition
        if (pending != null) {
            val p = player
            val ageMs = android.os.SystemClock.elapsedRealtime() - pendingSeekAtElapsedMs
            val current = p?.currentPosition ?: 0L
            val settled = p != null &&
                p.playbackState == Player.STATE_READY &&
                ageMs >= 150L &&
                (pending <= 1_000L || current > 500L)
            if (settled || ageMs > 6_000L) {
                pendingSeekPosition = null
            } else {
                return pending
            }
        }
        if (type == VIDEO && player?.currentMediaItem == null) {
            return savedPosition
        }
        return player?.currentPosition
    }

    private fun buildVodCdnQualities(preview: String, qualityNames: List<String>?): MutableList<VideoQuality> {
        val list = (qualityNames?.takeIf { it.isNotEmpty() } ?: TwitchApiHelper.defaultQualityList).map { qName ->
            val split = qName.split("p")
            val resolution = split.getOrNull(0)?.takeWhile { it.isDigit() }?.toIntOrNull()
            val frameRate = split.getOrNull(1)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 30
            val url = preview
                .replace("storyboards", qName)
                .replaceAfterLast(
                    "/",
                    if (videoType?.lowercase() == "highlight") {
                        "highlight-${preview.substringAfterLast("/").substringBefore("-")}.m3u8"
                    } else {
                        "index-dvr.m3u8"
                    }
                )
            val name = if (qName == "chunked") "source" else qName
            VideoQuality(name, resolution, frameRate.toFloat(), url = url)
        }
        return list
            .sortedByDescending { it.bitrate }
            .sortedByDescending { it.frameRate }
            .sortedByDescending { it.resolution }
            .toMutableList().apply {
                find { it.name.equals("source", true) }?.let { source ->
                    remove(source)
                    add(0, VideoQuality(VideoQuality.SOURCE_QUALITY, source.resolution, source.frameRate, source.bitrate, source.codecs, source.url))
                }
                val audio = find { it.name?.startsWith("audio", true) == true }
                audio?.let { remove(it) }
                add(VideoQuality(VideoQuality.AUDIO_ONLY_QUALITY, audio?.resolution, audio?.frameRate, audio?.bitrate, audio?.codecs, audio?.url))
            }
    }

    private suspend fun loadVideo(restorePauseState: Boolean = false) {
        videoId?.let { videoId ->
            val playbackPosition = (if (prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                val localPos = videoId.toLongOrNull()?.let { xtraModule.playerRepository.getVideoPosition(it)?.position }
                if (savedPosition == null) {
                    com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.resolvePositionOnOpen(
                        context = this@ExoPlayerService,
                        xtraModule = xtraModule,
                        videoId = videoId,
                        localDbPositionMs = localPos,
                    )
                } else {
                    localPos
                }
            } else {
                null
            } ?: savedPosition ?: 0L).coerceAtLeast(0L)
            videoStartPosition = playbackPosition
            if (qualities.isNullOrEmpty()) {
                val result = try {
                    xtraModule.playerRepository.loadVideoPlaylistUrl(
                        networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                        gqlHeaders = TwitchApiHelper.getGQLHeaders(this@ExoPlayerService, prefs().getBoolean(C.TOKEN_INCLUDE_TOKEN_VIDEO, true)),
                        videoId = videoId,
                        supportedCodecs = prefs().getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264"),
                        enableIntegrity = prefs().getBoolean(C.ENABLE_INTEGRITY, false),
                    )
                } catch (e: Exception) {
                    if (e.message == C.FAILED_INTEGRITY_CHECK) {
                        integrity.emit("refreshVideo")
                    }
                    null
                }
                if (result != null) {
                    playlistUrl = result.first
                    backupQualities = result.second
                }
                val restricted = backupQualities
                val isSubRestrictedVod = !skipAccessToken &&
                    !restricted.isNullOrEmpty() &&
                    restricted.any { it.equals("chunked", true) } &&
                    restricted.any { it.startsWith("160p", true) || it.startsWith("360p", true) || it.startsWith("audio", true) }
                if (isSubRestrictedVod) {
                    if (videoAnimatedPreviewURL == null && !videoPreviewLookupDone) {
                        videoPreviewLookupDone = true
                        videoAnimatedPreviewURL = runCatching {
                            xtraModule.graphQLRepository.loadQueryVideo(
                                networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                                headers = TwitchApiHelper.getGQLHeaders(this@ExoPlayerService),
                                id = videoId,
                            ).data?.video?.animatedPreviewURL
                        }.getOrNull()
                    }
                    videoAnimatedPreviewURL?.let { preview ->
                        skipAccessToken = true
                        qualities = buildVodCdnQualities(preview, restricted)
                        setDefaultQuality()
                        serviceListener?.changePlayerMode()
                    }
                }
            }
            if (skipAccessToken && quality == null && !qualities.isNullOrEmpty()) {
                setDefaultQuality()
                serviceListener?.changePlayerMode()
            }
            val url = if (skipAccessToken) {
                quality?.url
            } else {
                playlistUrl
            }
            if (url != null) {
                player?.let { player ->
                    if (!skipAccessToken) {
                        val savedQual = prefs().getString(C.PLAYER_QUALITY, VideoQuality.SOURCE_QUALITY)
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                            if (savedQual == VideoQuality.AUDIO_ONLY_QUALITY) {
                                setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                            } else {
                                setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, false)
                                val targetHeight = if (savedQual != null && savedQual != VideoQuality.AUTO_QUALITY && savedQual != VideoQuality.SOURCE_QUALITY) {
                                    savedQual.substringBefore("p").takeWhile { it.isDigit() }.toIntOrNull()
                                } else null
                                if (targetHeight != null && targetHeight > 0) {
                                    setMaxVideoSize(Int.MAX_VALUE, targetHeight)
                                } else {
                                    clearVideoSizeConstraints()
                                }
                            }
                        }.build()
                    }
                    player.setMediaSource(
                        buildVodHlsMediaSource(url),
                        playbackPosition
                    )
                    player.volume = userVolume()
                    player.setPlaybackSpeed(if (videoId.isNullOrBlank()) 1f else prefs().getFloat(C.PLAYER_SPEED, 1f))
                    player.prepare()
                    player.playWhenReady = !restorePauseState || !paused
                }
            } else {
                videoStartPosition = null
            }
        }
    }

    private fun buildVodHlsMediaSource(url: String): HlsMediaSource {
        val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val vodBaseDsFactory = DefaultDataSource.Factory(
            this@ExoPlayerService,
            when {
                networkLibrary == C.HTTP_ENGINE && xtraModule.httpEngine.value != null -> @SuppressLint("NewApi") {
                    HttpEngineDataSource.Factory(xtraModule.httpEngine.value, xtraModule.cronetExecutor.value, null, 0, false, false, null, null, null) { false }
                }
                networkLibrary == C.CRONET && xtraModule.cronetEngine.value != null -> {
                    CronetDataSource.Factory(xtraModule.cronetEngine.value, xtraModule.cronetExecutor.value, null, 0, false, false, null, null, null) { false }
                }
                else -> {
                    OkHttpDataSource.Factory(xtraModule.okHttpClient.value, null, null, null, null) { false }
                }
            }
        )
        val audioSession = com.github.andreyasadchy.xtra.ui.tv.TvVodAudioRecovery.createSession(
            this@ExoPlayerService,
            publishToUi = true,
        )
        val audioProber = com.github.andreyasadchy.xtra.ui.tv.TvVodAudioRecovery.createOkHttpProber(xtraModule.okHttpClient.value)
        return HlsMediaSource.Factory(
            com.github.andreyasadchy.xtra.ui.tv.TvVodAudioRecovery.FallbackDataSourceFactory(vodBaseDsFactory, audioSession)
        ).apply {
            setAllowChunklessPreparation(true)
            setPlaylistParserFactory(
                com.github.andreyasadchy.xtra.ui.tv.TvVodAudioRecovery.PlaylistParserFactory(
                    CustomHlsPlaylistParserFactory(preserveUnmutedSegments = true),
                    audioSession,
                    audioProber,
                )
            )
        }.createMediaSource(
            MediaItem.fromUri(url)
        )
    }

    private suspend fun updateVideoInfo() {
        val video = try {
            val response = xtraModule.graphQLRepository.loadQueryVideo(
                networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                headers = TwitchApiHelper.getGQLHeaders(this),
                id = videoId
            )
            if (prefs().getBoolean(C.ENABLE_INTEGRITY, false)) {
                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                    integrity.emit("refresh")
                    return
                }
            }
            response.data!!.let { item ->
                item.video?.let {
                    Video(
                        id = videoId,
                        channelId = it.owner?.id,
                        channelLogin = it.owner?.login,
                        channelName = it.owner?.displayName,
                        channelImageURL = it.owner?.profileImageURL,
                        gameId = it.game?.id,
                        gameSlug = it.game?.slug,
                        gameName = it.game?.displayName,
                        title = it.title,
                        thumbnailURL = it.previewThumbnailURL,
                        createdAt = it.createdAt?.toString(),
                        durationSeconds = it.lengthSeconds,
                        type = it.broadcastType?.toString(),
                        animatedPreviewURL = it.animatedPreviewURL,
                    )
                }
            }
        } catch (e: Exception) {
            val helixHeaders = TwitchApiHelper.getHelixHeaders(this)
            if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                try {
                    xtraModule.helixRepository.getVideos(
                        networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                        headers = helixHeaders,
                        ids = videoId?.let { listOf(it) }
                    ).data.firstOrNull()?.let {
                        Video(
                            id = it.id,
                            channelId = it.channelId,
                            channelLogin = it.channelLogin,
                            channelName = it.channelName,
                            title = it.title,
                            thumbnailURL = it.thumbnailURL,
                            createdAt = it.createdAt,
                            viewCount = it.viewCount,
                            durationSeconds = it.duration?.let { duration -> TwitchApiHelper.getDuration(duration) },
                        )
                    }
                } catch (e: Exception) {
                    null
                }
            } else null
        }
        if (video != null) {
            channelId = video.channelId
            channelLogin = video.channelLogin
            channelName = video.channelName
            channelImage = video.channelImage
            gameId = video.gameId
            gameSlug = video.gameSlug
            gameName = video.gameName
            title = video.title
            thumbnail = video.thumbnail
            createdAt = video.createdAt
            durationSeconds = video.durationSeconds
            videoType = video.type
            videoAnimatedPreviewURL = video.animatedPreviewURL
            updateMetadata()
            updateNotification()
            serviceListener?.updateVideoInfo()
        }
    }

    private suspend fun loadClip(restorePauseState: Boolean = false) {
        clipId?.let { clipId ->
            val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
            if (qualities.isNullOrEmpty()) {
                val list = try {
                    xtraModule.playerRepository.loadClipQualities(
                        networkLibrary = networkLibrary,
                        gqlHeaders = TwitchApiHelper.getGQLHeaders(this@ExoPlayerService),
                        clipId = clipId,
                        supportedCodecs = prefs().getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264"),
                        enableIntegrity = prefs().getBoolean(C.ENABLE_INTEGRITY, false)
                    )
                } catch (e: Exception) {
                    if (e.message == C.FAILED_INTEGRITY_CHECK) {
                        integrity.emit("refreshClip")
                    }
                    null
                }
                if (list != null) {
                    val supportedCodecs = prefs().getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264")?.split(',') ?: emptyList()
                    val filtered = list.filterNot {
                        it.codecs?.substringBefore('.').let { codec ->
                            (codec == "av01" && !supportedCodecs.contains("av1")) || ((codec == "hev1" || codec == "hvc1") && !supportedCodecs.contains("h265"))
                        }
                    }
                    qualities = filtered
                        .sortedByDescending { it.bitrate }
                        .sortedByDescending { it.frameRate }
                        .sortedByDescending { it.resolution }
                        .toMutableList().apply {
                            add(VideoQuality(VideoQuality.AUDIO_ONLY_QUALITY))
                        }
                    setDefaultQuality()
                }
            }
            serviceListener?.changePlayerMode()
            val url = quality?.url ?: qualities?.firstOrNull()?.url
            if (url != null) {
                player?.let { player ->
                    if (quality?.name == VideoQuality.AUDIO_ONLY_QUALITY) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                            setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                        }.build()
                    }
                    player.setMediaSource(
                        ProgressiveMediaSource.Factory(
                            DefaultDataSource.Factory(
                                this@ExoPlayerService,
                                when {
                                    networkLibrary == C.HTTP_ENGINE && xtraModule.httpEngine.value != null -> @SuppressLint("NewApi") {
                                        HttpEngineDataSource.Factory(xtraModule.httpEngine.value, xtraModule.cronetExecutor.value, null, 0, false, false, null, null, null) { false }
                                    }
                                    networkLibrary == C.CRONET && xtraModule.cronetEngine.value != null -> {
                                        CronetDataSource.Factory(xtraModule.cronetEngine.value, xtraModule.cronetExecutor.value, null, 0, false, false, null, null, null) { false }
                                    }
                                    else -> {
                                        OkHttpDataSource.Factory(xtraModule.okHttpClient.value, null, null, null, null) { false }
                                    }
                                }
                            )
                        ).createMediaSource(
                            MediaItem.fromUri(url)
                        )
                    )
                    player.volume = userVolume()
                    player.setPlaybackSpeed(prefs().getFloat(C.PLAYER_SPEED, 1f))
                    player.prepare()
                    player.playWhenReady = !restorePauseState || !paused
                    player.seekTo(savedPosition ?: 0)
                }
            }
        }
    }

    fun retry(item: String) {
        when (item) {
            "refreshStream" -> {
                streamEnded = false
                liveRecoveryJob?.cancel()
                liveRecoveryJob = null
                lifecycleScope.launch {
                    loadStream()
                }
            }
            "refreshVideo" -> {
                lifecycleScope.launch {
                    loadVideo()
                }
            }
            "refreshClip" -> {
                lifecycleScope.launch {
                    loadClip()
                }
            }
        }
    }

    private fun setStreamMediaUri(player: ExoPlayer, mediaItem: MediaItem, uriString: String, seekPositionMs: Long) {
        if (experimentalVodActive) {
            player.setMediaSource(
                TvExperimentalAdblock.buildMediaSource(
                    this,
                    xtraModule,
                    uriString.toUri(),
                    allowCustomLiveSpeed = true,
                ),
                seekPositionMs,
            )
            player.prepare()
        } else if (type == VIDEO) {
            player.setMediaSource(buildVodHlsMediaSource(uriString), seekPositionMs)
            player.prepare()
        } else {
            player.setMediaItem(mediaItem.buildUpon().setUri(uriString).build())
            player.prepare()
            player.seekTo(seekPositionMs)
        }
    }

    fun changeQuality(selectedQuality: VideoQuality?) {
        markSuppressRebufferWindow()
        val wasChatOnly = quality?.name == VideoQuality.CHAT_ONLY_QUALITY
        previousQuality = quality
        quality = selectedQuality
        quality?.let { quality ->
            if (wasChatOnly && quality.name != VideoQuality.CHAT_ONLY_QUALITY) {
                intentionalStopOrPause = false
                if (player?.currentMediaItem == null && type == STREAM) {
                    restartPlayer()
                    return
                }
            }
            player?.let { player ->
                player.currentMediaItem?.let { mediaItem ->
                    when (quality.name) {
                        VideoQuality.AUTO_QUALITY -> {
                            if (restorePlaylist) {
                                restorePlaylist = false
                                playlistUrl?.let { uri ->
                                    if (mediaItem.localConfiguration?.uri != uri.toUri()) {
                                        ignorePlaylistUpdate = true
                                        val position = player.currentPosition
                                        setStreamMediaUri(player, mediaItem, uri, position)
                                    }
                                }
                            } else if (player.playbackState == Player.STATE_IDLE) {
                                player.prepare()
                            }
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, false)
                                clearVideoSizeConstraints()
                                clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_VIDEO)
                            }.build()
                        }
                        VideoQuality.AUDIO_ONLY_QUALITY -> {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                            }.build()
                            quality.url?.let {
                                val position = player.currentPosition
                                if (qualities?.find { it.name == VideoQuality.AUTO_QUALITY } != null) {
                                    restorePlaylist = true
                                    ignorePlaylistUpdate = true
                                }
                                setStreamMediaUri(player, mediaItem, it, position)
                            }
                        }
                        VideoQuality.CHAT_ONLY_QUALITY -> {
                            intentionalStopOrPause = true
                            liveRecoveryJob?.cancel()
                            liveRecoveryJob = null
                            experimentalVodUpgradeJob?.cancel()
                            experimentalVodUpgradeJob = null
                            player.stop()
                        }
                        else -> {
                            if (qualities?.find { it.name == VideoQuality.AUTO_QUALITY } != null) {
                                if (restorePlaylist) {
                                    restorePlaylist = false
                                    playlistUrl?.let { uri ->
                                        ignorePlaylistUpdate = true
                                        val position = player.currentPosition
                                        setStreamMediaUri(player, mediaItem, uri, position)
                                    }
                                } else if (player.playbackState == Player.STATE_IDLE) {
                                    player.prepare()
                                }
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                    setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, false)
                                    clearVideoSizeConstraints()
                                    if (!player.currentTracks.isEmpty) {
                                        player.currentTracks.groups.find { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }?.let { trackGroup ->
                                            if (trackGroup.mediaTrackGroup.length > 0) {
                                                val formats = mutableListOf<Pair<Int, Format>>()
                                                for (i in 0 until trackGroup.mediaTrackGroup.length) {
                                                    formats.add(i to trackGroup.mediaTrackGroup.getFormat(i))
                                                }
                                                val list = formats
                                                    .sortedByDescending { it.second.bitrate }
                                                    .sortedByDescending { it.second.frameRate }
                                                    .sortedByDescending { it.second.height }
                                                val chosen = if (quality.name == VideoQuality.SOURCE_QUALITY) {
                                                    list.firstOrNull()
                                                } else if (quality.resolution != null) {
                                                    list.find {
                                                        (quality.resolution == it.second.height
                                                                && (quality.frameRate?.let { fps -> floor(fps) } ?: 30f) >= floor(it.second.frameRate)
                                                                && (quality.bitrate == null || quality.bitrate >= it.second.bitrate))
                                                                || quality.resolution > it.second.height
                                                                || it == list.last()
                                                    }
                                                } else null
                                                if (chosen != null) {
                                                    setOverrideForType(TrackSelectionOverride(trackGroup.mediaTrackGroup, chosen.first))
                                                } else {
                                                    setOverrideForType(TrackSelectionOverride(trackGroup.mediaTrackGroup, 0))
                                                }
                                            }
                                        }
                                    }
                                }.build()
                            } else {
                                player.currentMediaItem?.let {
                                    val targetUrl = quality.url
                                    if (targetUrl != null && it.localConfiguration?.uri?.toString() != targetUrl) {
                                        val position = player.currentPosition
                                        setStreamMediaUri(player, it, targetUrl, position)
                                    }
                                }
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                    setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, false)
                                }.build()
                            }
                        }
                    }
                    persistSelectedQuality(quality.name)
                }
            }
        }
    }

    fun toggleSubtitles(enabled: Boolean) {
        player?.let { player ->
            if (enabled) {
                player.currentTracks.groups.find { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT }?.let {
                    player.trackSelectionParameters = player.trackSelectionParameters
                        .buildUpon()
                        .setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0))
                        .build()
                }
            } else {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_TEXT)
                    .build()
            }
        }
    }

    /**
     * Ad in the playlist: its last segment, or any of its segments for the first playlist of a stream (an ad at the
     * start, "pre-roll", is then caught before its end).
     */
    private fun checkPlaylist(playlist: HlsMediaPlaylist?, mainPlayer: Boolean = false): Boolean {
        if (playlist != null && mainPlayer && checkFirstPlaylist) {
            checkFirstPlaylist = false
            if (playlist.segments.any { isAdSegment(playlist, it) }) {
                firstPlaylistAd = true
                return true
            }
        }
        return playlist?.segments?.lastOrNull()?.let { isAdSegment(playlist, it) } == true
    }

    /** True for the first media playlist after a stream started to load. */
    private var checkFirstPlaylist = false

    /** The first playlist of the stream had an ad: a pre-roll. */
    private var firstPlaylistAd = false

    /** Start and end of one ad, in the time of the device. */
    private class AdTimes(val start: Long, val end: Long)

    /** Times of the ads of the break, by their id: each one is computed once, when its mark first shows. */
    private val adTimes = HashMap<String, AdTimes>()
    /** The ad playing now: its place in the break (1 based, 0: not known), the number of ads (0: not known) and its times. */
    private var adPodPosition = 0
    private var adPodLength = 0
    private var adPodTimes: AdTimes? = null
    /** End of the last ad once the badge shows "Back to live" (0: not shown), it stays until the badge goes away. */
    private var backLiveFrom = 0L
    private var backLiveProgress = 0f

    private fun resetAdPod() {
        adTimes.clear()
        adPodPosition = 0
        adPodLength = 0
        adPodTimes = null
    }

    /**
     * The ad playing now, like the proxyivshook userscript: each ad of Twitch has its mark (EXT-X-DATERANGE of a stitched
     * ad: id, start, duration, place and number of ads) at its own start, so the newest one is the ad playing. Its end is
     * set once, from the live edge of the playlist (the date of its last segment), so the clock of the device does not matter.
     */
    private fun updateAdPod(playlist: HlsMediaPlaylist?) {
        playlist ?: return
        val last = playlist.segments.lastOrNull()
        val liveEdge = if (playlist.hasProgramDateTime && last != null) (playlist.startTimeUs + last.relativeStartTimeUs + last.durationUs) / 1000 else null
        var currentId: String? = null
        var currentStart: Long? = null
        var currentDuration: Double? = null
        var currentPosition: Int? = null
        var currentLength: Int? = null
        playlist.tags.forEach { tag ->
            if (tag.startsWith("#EXT-X-DATERANGE") && tag.contains("stitched", true)) {
                val start = Regex("START-DATE=\"([^\"]+)\"").find(tag)?.groupValues?.get(1)?.let { kotlin.time.Instant.parseOrNull(it)?.toEpochMilliseconds() }
                if (currentId == null || (start != null && (currentStart == null || start > currentStart))) {
                    currentId = Regex("(?<![A-Z-])ID=\"([^\"]+)\"").find(tag)?.groupValues?.get(1) ?: tag
                    currentStart = start
                    currentDuration = Regex("(?<![A-Z-])DURATION=([\\d.]+)").find(tag)?.groupValues?.get(1)?.toDoubleOrNull()
                        ?: Regex("PLANNED-DURATION=([\\d.]+)").find(tag)?.groupValues?.get(1)?.toDoubleOrNull()
                        ?: currentDuration
                    currentPosition = Regex("X-TV-TWITCH-AD-POD-POSITION=\"?(\\d+)").find(tag)?.groupValues?.get(1)?.toIntOrNull()
                        ?: currentPosition
                    currentLength = Regex("X-TV-TWITCH-AD-POD-LENGTH=\"?(\\d+)").find(tag)?.groupValues?.get(1)?.toIntOrNull()
                        ?: currentLength
                }
            }
        }
        val id = currentId ?: return
        adPodPosition = currentPosition?.let { it + 1 } ?: 0
        adPodLength = currentLength?.takeIf { it > 0 } ?: 0
        val start = currentStart
        val duration = currentDuration
        adPodTimes = if (start != null && duration != null && duration > 0) {
            adTimes.getOrPut(id) {
                val elapsed = liveEdge?.let { ((it - start) / 1000.0).coerceIn(0.0, duration) } ?: 0.0
                val end = System.currentTimeMillis() + ((duration - elapsed) * 1000).toLong()
                AdTimes(end - (duration * 1000).toLong(), end)
            }
        } else null
    }

    /**
     * The break is over (the stream is back): how long it took after the end of its last ad is kept, the bar of
     * "Back to live" fills in that time the next time.
     */
    private fun adBreakOver() {
        val start = backLiveFrom.takeIf { it > 0L } ?: adPodTimes?.end
        if (start != null) {
            val measured = System.currentTimeMillis() - start
            if (measured in 400..20_000) {
                val previous = prefs().getLong(AD_RETURN_DELAY, DEFAULT_AD_RETURN_DELAY).coerceIn(1000L, 10_000L)
                prefs().edit().putLong(AD_RETURN_DELAY, (previous + measured) / 2).apply()
            }
        }
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = null
        backLiveFrom = 0L
        backLiveProgress = 0f
        stopVideoSwap = false
        activeBackupCandidate = null
        failedCandidatesThisBreak.clear()
        resetAdPod()
    }

    /** What the badge of the ad blocker shows: label, source, progress (0..1), countdown, and ad pod segment indices. */
    class AdblockInfo(
        val title: String,
        val source: String?,
        val progress: Float?,
        val remainingSeconds: Long? = null,
        val adPosition: Int = 0,
        val adCount: Int = 0,
    )

    /** Kind of the ad being blocked, "preroll" or "midroll", for the badge of the ad blocker. */
    private var adRollType: String? = null

    /** The kind of ad Twitch writes in its marks (X-TV-TWITCH-AD-ROLL-TYPE), null when it is not there. */
    private fun rollTypeOf(playlist: HlsMediaPlaylist?): String? {
        playlist ?: return null
        val value = playlist.interstitials.firstNotNullOfOrNull { dateRange ->
            dateRange.clientDefinedAttributes.find { it.name == "X-TV-TWITCH-AD-ROLL-TYPE" }?.textValue
        } ?: playlist.tags.firstNotNullOfOrNull { tag ->
            Regex("X-TV-TWITCH-AD-ROLL-TYPE=\"?([A-Za-z]+)").find(tag)?.groupValues?.get(1)
        }
        return when {
            value == null -> null
            value.contains("pre", true) -> "preroll"
            value.contains("mid", true) -> "midroll"
            else -> null
        }
    }

    /** The main player showed a picture since the stream started to load. */
    private var mainFrameRendered = false

    /**
     * TV: a picture of the stream itself is on the screen since it started to load: of the main player once its first
     * playlist was checked without an ad, else of the backup player of the ad blocker. Until then the player screen keeps
     * the loading picture over the video, an ad at the start (also after a switch of stream) is never seen.
     */
    var streamPictureShown = false
        private set

    private fun checkStreamPictureShown() {
        if (!streamPictureShown && type == STREAM && mainFrameRendered && !checkFirstPlaylist && !playingAds && !isSwapping) {
            streamPictureShown = true
            serviceListener?.streamPictureShown()
        }
    }

    private fun isAdSegment(playlist: HlsMediaPlaylist, segment: HlsMediaPlaylist.Segment): Boolean {
        val segmentStartTime = playlist.startTimeUs + segment.relativeStartTimeUs
        val adRanges = playlist.interstitials.mapNotNull { dateRange ->
            val isAdRange = dateRange.id.startsWith("stitched-ad-", ignoreCase = true)
                || dateRange.id.startsWith("ad-", ignoreCase = true)
                || dateRange.id.startsWith("preroll-", ignoreCase = true)
                || dateRange.id.startsWith("midroll-", ignoreCase = true)
                || dateRange.clientDefinedAttributes.any {
                    (it.name.equals("CLASS", ignoreCase = true) && it.textValue.equals("twitch-stitched-ad", ignoreCase = true))
                        || it.name.startsWith("X-TV-TWITCH-AD-", ignoreCase = true)
                }
            if (!isAdRange) return@mapNotNull null
            val startTime = dateRange.startDateUnixUs
            if (startTime == androidx.media3.common.C.TIME_UNSET) return@mapNotNull null
            val endTime = dateRange.endDateUnixUs.takeIf { it != androidx.media3.common.C.TIME_UNSET }
                ?: dateRange.durationUs.takeIf { it != androidx.media3.common.C.TIME_UNSET }?.let { startTime + it }
                ?: dateRange.plannedDurationUs.takeIf { it != androidx.media3.common.C.TIME_UNSET }?.let { startTime + it }
            AdDateRangeWindow(startUs = startTime, endUs = endTime)
        }
        return isAdSegmentMeta(
            segmentTitle = segment.title,
            segmentUrl = segment.url,
            segmentStartTimeUs = segmentStartTime,
            adRanges = adRanges,
        )
    }

    /** Changes with each stream played in this service: what the ad blocker started for a previous stream stops. */
    private var streamGeneration = 0
    private var secondaryLoadJob: Job? = null
    /** Proxies that returned HTTP 403 (geo-blocked / forbidden) on the current channel, skipped for this channel only. */
    private val geoBlockedProxiesForChannel = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun buildStatelessSwapHttpClient(timeoutMs: Long = 3_500L): okhttp3.OkHttpClient =
        xtraModule.okHttpClient.value.newBuilder()
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

    private suspend fun fetchSwapPlaylistText(
        client: okhttp3.OkHttpClient,
        url: String,
    ): Pair<Int, String?> = try {
        withContext(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).get().build()).executeAsync().use { response ->
                response.code to if (response.isSuccessful) response.body.string() else null
            }
        }
    } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
    } catch (_: Exception) {
        0 to null
    }

    private fun buildCurrentClassicSwapCandidates(login: String): List<com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.BackupCandidate> {
        val configuredCodecs = prefs().getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264")
        val adblock = TvExperimentalAdblock.isSwapAdblockEnabled(this)
        val activeAlwaysProxyHost = if (useCustomProxy) {
            customProxyList?.getOrNull(currentCustomProxy)?.let { customProxyHost(it) }
        } else null

        val activeUserProxies = userAdsOnlyProxyCandidates.filter { cand ->
            val host = cand.proxyHost
            if (host != null && (TvProxyStatus.isFailed(host) || geoBlockedProxiesForChannel.contains(host))) {
                false
            } else if (useCustomProxy && cand.sourcePosition == currentCustomProxy) {
                false
            } else {
                true
            }
        }

        val excludedLastResortHosts = HashSet<String>(geoBlockedProxiesForChannel).apply {
            activeUserProxies.mapNotNullTo(this) { it.proxyHost }
            activeAlwaysProxyHost?.let { add(it) }
        }
        val lastResortProxies = if (adblock) {
            com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.buildLastResortProxyCandidates(
                channelLogin = login,
                supportedCodecs = configuredCodecs,
                configuredProxies = cachedConfiguredProxies,
                excludedHosts = excludedLastResortHosts,
            )
        } else {
            emptyList()
        }

        val winner = com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.currentWinner(
            com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.Engine.CLASSIC_SWAP
        )
        return com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.buildClassicSwapCandidates(
            savedSwaps = savedVideoSwaps,
            adblockEnabled = adblock,
            userAdsOnlyProxies = activeUserProxies,
            lastResortProxies = lastResortProxies,
            winnerKey = winner?.first,
            winnerIsProxy = winner?.second == true,
        ).filterNot { it.key in failedCandidatesThisBreak }
    }

    private data class ProbedSwapBackup(
        val candidate: com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.BackupCandidate,
        val variantUrl: String,
    )

    private fun startSecondaryPlayer(proxy: Boolean, silentRetry: Boolean = false) {
        val generation = streamGeneration
        val login = channelLogin
        secondaryLoadJob?.cancel()
        secondaryLoadJob = lifecycleScope.launch {
            val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
            val streamProxy = if (proxy) {
                streamProxyList?.getOrNull(currentStreamProxy)
            } else null

            startAdMainWatch()

            var resolvedCandidate: com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.BackupCandidate? = null
            var resolvedUrl: String? = null
            val probedCount = java.util.concurrent.atomic.AtomicInteger(0)

            if (streamProxy != null) {
                resolvedUrl = quality?.url
                    ?: (this@ExoPlayerService.player?.currentManifest as? HlsManifest)?.mediaPlaylist?.baseUri
                    ?: qualities?.firstOrNull { !it.url.isNullOrBlank() && it.name != VideoQuality.AUDIO_ONLY_QUALITY }?.url
            } else if (!proxy && login != null) {
                val proxyTimeoutMs = (prefs().getString(C.PROXY_TIMEOUT, "3000")?.toLongOrNull() ?: 3_000L).coerceIn(1_000L, 15_000L)
                val statelessDirectClient = buildStatelessSwapHttpClient(timeoutMs = 3_500L)
                val userProxyClient = buildStatelessSwapHttpClient(timeoutMs = proxyTimeoutMs)
                val lastResortProxyClient = buildStatelessSwapHttpClient(timeoutMs = 2_800L)
                val configuredCodecs = prefs().getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264")
                val anonDeviceId = TwitchApiHelper.getAnonymousBackupDeviceId()
                val candidates = buildCurrentClassicSwapCandidates(login)

                val matched = com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.probeCandidates(
                    candidates = candidates,
                    usePairsAfterFirst = true,
                ) { cand ->
                    if (generation != streamGeneration || channelLogin != login || !videoSwapActive || !playingAds) {
                        return@probeCandidates null
                    }
                    probedCount.incrementAndGet()
                    val label = cand.logLabel
                    val modeTag = if (cand.isProxy) {
                        if (cand.isUserConfiguredProxy) "proxy/user" else "proxy/fallback"
                    } else {
                        "okhttp/anon"
                    }
                    val probeClient = when {
                        !cand.isProxy -> statelessDirectClient
                        cand.isUserConfiguredProxy -> userProxyClient
                        else -> lastResortProxyClient
                    }

                    val masterUrl = if (cand.isProxy) {
                        cand.playerType
                    } else {
                        try {
                            xtraModule.playerRepository.loadStreamPlaylistUrl(
                                context = this@ExoPlayerService,
                                networkLibrary = C.OKHTTP,
                                gqlHeaders = TwitchApiHelper.getAnonymousBackupGQLHeaders(
                                    context = this@ExoPlayerService,
                                    platform = cand.platform,
                                    clientIdOverride = cand.clientIdOverride,
                                ),
                                channelLogin = login,
                                platform = cand.platform,
                                playerType = cand.playerType,
                                supportedCodecs = configuredCodecs,
                                proxyPlaybackAccessToken = false,
                                proxyHost = null,
                                proxyPort = null,
                                proxyUser = null,
                                proxyPassword = null,
                                proxyTimeout = null,
                                enableIntegrity = false,
                                deviceIdOverride = anonDeviceId,
                            )
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            null
                        }
                    }

                    if (masterUrl.isNullOrBlank()) {
                        android.util.Log.i("ClassicSwap", "Skip $login [$label, $modeTag]: token/url unavailable")
                        if (cand.isProxy) {
                            cand.proxyHost?.let { TvProxyStatus.markFailed(it) }
                        }
                        return@probeCandidates null
                    }

                    val (masterStatus, masterText) = fetchSwapPlaylistText(probeClient, masterUrl)
                    if (generation != streamGeneration || channelLogin != login || !videoSwapActive) {
                        return@probeCandidates null
                    }
                    if (masterText.isNullOrBlank()) {
                        android.util.Log.i("ClassicSwap", "Skip $login [$label, $modeTag]: master failed (http=$masterStatus)")
                        if (cand.isProxy) {
                            cand.proxyHost?.let { host ->
                                if (masterStatus == 403) geoBlockedProxiesForChannel.add(host) else TvProxyStatus.markFailed(host)
                            }
                        }
                        return@probeCandidates null
                    }

                    val maxHeight = quality?.takeIf { it.name != VideoQuality.AUTO_QUALITY }?.resolution
                    val variantUrl = pickClassicSwapVariantUrl(masterUrl, masterText, maxHeight = maxHeight)
                    if (variantUrl.isNullOrBlank()) {
                        android.util.Log.i("ClassicSwap", "Skip $login [$label, $modeTag]: no playable variant")
                        if (cand.isProxy) {
                            cand.proxyHost?.let { TvProxyStatus.markFailed(it) }
                        }
                        return@probeCandidates null
                    }

                    val isDirectMediaPlaylist = variantUrl == masterUrl && !masterText.contains("#EXT-X-STREAM-INF:")
                    val (mediaStatus, mediaText) = if (isDirectMediaPlaylist) {
                        masterStatus to masterText
                    } else {
                        fetchSwapPlaylistText(probeClient, variantUrl)
                    }
                    if (generation != streamGeneration || channelLogin != login || !videoSwapActive || !playingAds) {
                        return@probeCandidates null
                    }
                    if (mediaText.isNullOrBlank()) {
                        android.util.Log.i("ClassicSwap", "Skip $login [$label, $modeTag]: media failed (http=$mediaStatus)")
                        if (cand.isProxy) {
                            cand.proxyHost?.let { host ->
                                if (mediaStatus == 403) geoBlockedProxiesForChannel.add(host) else TvProxyStatus.markFailed(host)
                            }
                        }
                        return@probeCandidates null
                    }

                    if (!isBackupMediaPlaylistClean(variantUrl, mediaText)) {
                        android.util.Log.i("ClassicSwap", "Skip $login [$label, $modeTag]: ad detected in pre-check")
                        return@probeCandidates null
                    }

                    android.util.Log.i("ClassicSwap", "Selected $login [$label, $modeTag]: clean backup ready")
                    ProbedSwapBackup(candidate = cand, variantUrl = variantUrl)
                }

                if (matched != null) {
                    val (cand, probed) = matched
                    com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.recordWinner(
                        com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.Engine.CLASSIC_SWAP,
                        cand,
                    )
                    resolvedCandidate = cand
                    resolvedUrl = probed.variantUrl
                }
            }

            // Stream switched or ad break ended while probing in the background: exit without creating ExoPlayer
            if (generation != streamGeneration || channelLogin != login || !playingAds || !(videoSwapActive || this@ExoPlayerService.proxyMediaPlaylist)) {
                return@launch
            }

            val url = resolvedUrl
            if (url == null) {
                val hideAds = prefs().getBoolean(C.PLAYER_HIDE_ADS, false) || TvExperimentalAdblock.isSwapAdblockEnabled(this@ExoPlayerService)
                if (!proxy && videoSwapActive) {
                    android.util.Log.i("ClassicSwap", "No clean backup on $login (probed=${probedCount.get()}) -> waiting overlay")
                    stopVideoSwap = true
                    if (!silentRetry && !hidden) {
                        serviceListener?.toast(R.string.stopping_video_swap, Toast.LENGTH_SHORT)
                    }
                    stopSecondaryPlayer(restoreMainPlayer = !(playingAds && hideAds))
                    hideAdFallback()
                    scheduleVideoSwapRetry()
                } else {
                    stopSecondaryPlayer(restoreMainPlayer = !(playingAds && hideAds))
                }
                return@launch
            }

            activeBackupCandidate = resolvedCandidate

            // statistics of the home: proxy or backup player type used once it actually plays without ads
            var pendingSecondaryProxyStat: String? = streamProxy?.host ?: resolvedCandidate?.let {
                if (it.isProxy) it.proxyHost else it.playerType
            }
            var checkFirstSecondaryPlaylist = true
            var swapHandedOff = false
            lateinit var player: ExoPlayer
            val playerListener = object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    if (generation != streamGeneration || channelLogin != login) {
                        return
                    }
                    secondaryDynamicsProcessing?.let {
                        runCatching { it.release() }
                        secondaryDynamicsProcessing = null
                    }
                    if (prefs().getBoolean(C.PLAYER_AUDIO_COMPRESSOR, false)) {
                        secondaryDynamicsProcessing = createDynamicsProcessing(audioSessionId)
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying && !hidden) {
                        pendingSecondaryProxyStat?.let {
                            pendingSecondaryProxyStat = null
                            com.github.andreyasadchy.xtra.ui.tv.TvStats.addProxy(this@ExoPlayerService, it)
                        }
                    }
                    // the backup player plays: the system sees the playback going on
                    updatePlaybackState()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    updatePlaybackState()
                }

                override fun onRenderedFirstFrame() {
                    // the stream without the ad is on the screen: the loading picture can go
                    if (generation == streamGeneration && !hidden && !streamPictureShown) {
                        streamPictureShown = true
                        serviceListener?.streamPictureShown()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    // the backup (a custom proxy that stopped answering in the middle of the ad...) fails: the next one
                    if (!swapHandedOff && secondaryPlayer === player && resolvedCandidate != null && videoSwapActive &&
                        generation == streamGeneration && channelLogin == login
                    ) {
                        swapHandedOff = true
                        failedCandidatesThisBreak.add(resolvedCandidate.key)
                        val code = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
                        if (resolvedCandidate.isProxy) {
                            resolvedCandidate.proxyHost?.let { host ->
                                if (code == 403) geoBlockedProxiesForChannel.add(host) else TvProxyStatus.markFailed(host)
                            }
                        }
                        nextVideoSwap(silentRetry = silentRetry)
                    }
                }

                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (swapHandedOff || generation != streamGeneration || channelLogin != login || secondaryPlayer !== player) {
                        return
                    }
                    val playlist = (player.currentManifest as? HlsManifest)?.mediaPlaylist ?: return
                    val ads = if (checkFirstSecondaryPlaylist) {
                        checkFirstSecondaryPlaylist = false
                        playlist.segments.any { isAdSegment(playlist, it) }
                    } else {
                        checkPlaylist(playlist)
                    }
                    if (ads) {
                        swapHandedOff = true
                        when {
                            proxyMediaPlaylist -> {
                                currentStreamProxy += 1
                                if (streamProxyList?.getOrNull(currentStreamProxy) != null) {
                                    scheduleSecondaryPlayerSafetyTimeout(isProxy = true)
                                    startSecondaryPlayer(true)
                                } else {
                                    stopProxy = true
                                    val hideAds = prefs().getBoolean(C.PLAYER_HIDE_ADS, false) || TvExperimentalAdblock.isSwapAdblockEnabled(this@ExoPlayerService)
                                    val nextSwap = useVideoSwap && !stopVideoSwap
                                    serviceListener?.toast(R.string.stopping_proxy, Toast.LENGTH_SHORT)
                                    stopSecondaryPlayer(restoreMainPlayer = !(playingAds && (nextSwap || hideAds)))
                                    if (nextSwap) {
                                        startVideoSwap()
                                    } else {
                                        hideAdFallback()
                                    }
                                }
                            }
                            videoSwapActive -> {
                                resolvedCandidate?.let { failedCandidatesThisBreak.add(it.key) }
                                nextVideoSwap(silentRetry = silentRetry)
                            }
                        }
                    } else {
                        videoSwapRetryJob?.cancel()
                        videoSwapRetryJob = null
                        if (hidden) {
                            hidden = false
                            secondaryPlayer?.volume = userVolume()
                            serviceListener?.setPlayerSurface(true)
                        }
                    }
                }
            }
            val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(this@ExoPlayerService).setEnableDecoderFallback(true)
            player = ExoPlayer.Builder(this@ExoPlayerService, renderersFactory).apply {
                setLoadControl(createLoadControl())
                if (resources.getBoolean(R.bool.isTv)) {
                    // TV: the sound of a film, the audio focus is held by the app for every player (TvPlaybackSignals)
                    setAudioAttributes(com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.playerAttributes, false)
                    setHandleAudioBecomingNoisy(false)
                } else {
                    setAudioAttributes(AudioAttributes.DEFAULT, prefs().getBoolean(C.PLAYER_AUDIO_FOCUS, false))
                    setHandleAudioBecomingNoisy(prefs().getBoolean(C.PLAYER_HANDLE_AUDIO_BECOMING_NOISY, true))
                }
                setSeekBackIncrementMs((prefs().getString(C.PLAYER_REWIND, "10")?.toLongOrNull() ?: 10L).coerceIn(1L, 3600L) * 1000L)
                setSeekForwardIncrementMs((prefs().getString(C.PLAYER_FORWARD, "10")?.toLongOrNull() ?: 10L).coerceIn(1L, 3600L) * 1000L)
                setBandwidthMeter(createSecondaryBandwidthMeter(this@ExoPlayerService))
                setTrackSelector(createTrackSelector())
                setLivePlaybackSpeedControl(createLivePlaybackSpeedControl(isSecondary = true))
            }.build()
            player.addListener(playerListener)
            player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    if (visiblePlayer === player) {
                        activeVideoDecoderName = decoderName
                    }
                }

                override fun onLoadCompleted(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                    mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                ) {
                    if (mediaLoadData.dataType == androidx.media3.common.C.DATA_TYPE_MEDIA &&
                        visiblePlayer === player &&
                        loadEventInfo.bytesLoaded > 0L
                    ) {
                        val segDurMs = mediaLoadData.mediaEndTimeMs - mediaLoadData.mediaStartTimeMs
                        if (mediaLoadData.mediaStartTimeMs != androidx.media3.common.C.TIME_UNSET &&
                            mediaLoadData.mediaEndTimeMs != androidx.media3.common.C.TIME_UNSET &&
                            segDurMs in 200L..15_000L
                        ) {
                            measuredMediaBitrateBps = (loadEventInfo.bytesLoaded * 8L * 1000L) / segDurMs
                        }
                    }
                }
            })
            matchSecondaryQuality(player)

            val proxyTimeout = prefs().getString(C.PROXY_TIMEOUT, "3000")?.toIntOrNull() ?: 3000
            val proxyHost = streamProxy?.host
            val proxyPort = streamProxy?.port
            val proxyUser = streamProxy?.username
            val proxyPassword = streamProxy?.password
            val proxyMediaPlaylist = streamProxy?.proxyMediaPlaylist == true && !proxyHost.isNullOrBlank()
            val secondaryDataSourceFactory = if (!proxy) {
                // Keep anonymous Classic Swap & HLS proxy backup playlist/segment fetches on stateless OkHttp
                // so Cronet cookies/sessions are never shared with the backup stream.
                OkHttpDataSource.Factory(
                    buildStatelessSwapHttpClient(timeoutMs = 10_000L),
                    null,
                    null,
                    null,
                    null,
                ) { false }
            } else {
                when {
                    networkLibrary == C.HTTP_ENGINE && xtraModule.httpEngine.value != null -> @SuppressLint("NewApi") {
                        val proxyClient = if (proxyMediaPlaylist && !proxyHost.isNullOrBlank() && proxyPort != null) {
                            xtraModule.getOrCreateProxyHttpEngine(application, proxyHost, proxyPort, proxyUser, proxyPassword)
                        } else null
                        val mediaPlaylistProxyOkHttpClient = if (proxyMediaPlaylist && proxyClient == null) {
                            xtraModule.okHttpClient.value.newBuilder().apply {
                                val proxyTimeoutL = proxyTimeout.toLong()
                                connectTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                writeTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                readTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                    this,
                                    proxyHost,
                                    proxyPort,
                                    proxyUser,
                                    proxyPassword,
                                    hostFilterRegex = Regex(MEDIA_PLAYLIST_REGEX),
                                )
                            }.build()
                        } else null
                        HttpEngineDataSource.Factory(
                            xtraModule.httpEngine.value,
                            xtraModule.cronetExecutor.value,
                            null,
                            proxyTimeout,
                            false,
                            proxyMediaPlaylist,
                            proxyClient,
                            null,
                            mediaPlaylistProxyOkHttpClient
                        ) { this@ExoPlayerService.proxyMediaPlaylist }
                    }
                    networkLibrary == C.CRONET && xtraModule.cronetEngine.value != null -> {
                        val proxyClient = if (proxyMediaPlaylist && !proxyHost.isNullOrBlank() && proxyPort != null) {
                            xtraModule.getOrCreateProxyCronetEngine(application, proxyHost, proxyPort, proxyUser, proxyPassword)
                        } else null
                        val mediaPlaylistProxyOkHttpClient = if (proxyMediaPlaylist && proxyClient == null) {
                            xtraModule.okHttpClient.value.newBuilder().apply {
                                val proxyTimeoutL = proxyTimeout.toLong()
                                connectTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                writeTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                readTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                    this,
                                    proxyHost,
                                    proxyPort,
                                    proxyUser,
                                    proxyPassword,
                                    hostFilterRegex = Regex(MEDIA_PLAYLIST_REGEX),
                                )
                            }.build()
                        } else null
                        CronetDataSource.Factory(
                            xtraModule.cronetEngine.value,
                            xtraModule.cronetExecutor.value,
                            null,
                            proxyTimeout,
                            false,
                            proxyMediaPlaylist,
                            proxyClient,
                            null,
                            mediaPlaylistProxyOkHttpClient
                        ) { this@ExoPlayerService.proxyMediaPlaylist }
                    }
                    else -> {
                        val mediaPlaylistProxyClient = if (proxyMediaPlaylist) {
                            xtraModule.okHttpClient.value.newBuilder().apply {
                                val proxyTimeoutL = proxyTimeout.toLong()
                                connectTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                writeTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                readTimeout(proxyTimeoutL, TimeUnit.MILLISECONDS)
                                com.github.andreyasadchy.xtra.util.StreamProxyHelper.applyToOkHttpBuilder(
                                    this,
                                    proxyHost,
                                    proxyPort,
                                    proxyUser,
                                    proxyPassword,
                                    hostFilterRegex = Regex(MEDIA_PLAYLIST_REGEX),
                                )
                            }.build()
                        } else null
                        OkHttpDataSource.Factory(
                            xtraModule.okHttpClient.value,
                            null,
                            null,
                            null,
                            mediaPlaylistProxyClient
                        ) { this@ExoPlayerService.proxyMediaPlaylist }
                    }
                }
            }
            player.setMediaSource(
                HlsMediaSource.Factory(
                    DefaultDataSource.Factory(
                        this@ExoPlayerService,
                        secondaryDataSourceFactory,
                    )
                ).apply {
                    setPlaylistParserFactory(CustomHlsPlaylistParserFactory())
                    setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(
                        if (proxy) 1 else 6
                    ))
                }.createMediaSource(
                    MediaItem.Builder().apply {
                        setUri(url.toUri())
                        setMimeType(MimeTypes.APPLICATION_M3U8)
                        setLiveConfiguration(createLiveConfiguration(isSecondary = true))
                    }.build()
                )
            )
            // another stream meanwhile (left / right): this backup player was for the previous one
            if (generation != streamGeneration || channelLogin != login || !(videoSwapActive || this@ExoPlayerService.proxyMediaPlaylist)) {
                player.release()
                return@launch
            }
            val previous = secondaryPlayer
            if (previous != null && previous !== player) {
                previous.setVideoSurfaceView(null)
                secondaryDynamicsProcessing?.let {
                    runCatching { it.release() }
                    secondaryDynamicsProcessing = null
                }
            }
            player.volume = if (hidden) 0f else userVolume()
            player.setPlaybackSpeed(1f)
            player.prepare()
            player.playWhenReady = true
            secondaryPlayer = player
            if (prefs().getBoolean(C.PLAYER_AUDIO_COMPRESSOR, false) && secondaryDynamicsProcessing == null) {
                secondaryDynamicsProcessing = createDynamicsProcessing(player.audioSessionId)
            }
            if (!hidden) {
                serviceListener?.setPlayerSurface(true)
            }
            // the backup player it replaces (next player type) no longer plays behind it
            if (previous != null && previous !== player) {
                previous.release()
            }
        }
    }

    /** The playlist address of a custom proxy for [channelLogin], with the parameters of Twitch added when asked. */
    private fun customProxyUrl(proxy: CustomProxy, channelLogin: String): String? =
        buildCustomProxyUrl(this, proxy, channelLogin)

    /**
     * Safety upper bound for the ad-blocker secondary player: checks after 3 minutes and extends in 30s
     * increments up to 7 minutes whenever Twitch is still serving an active multi-minute ad break.
     */
    private fun scheduleSecondaryPlayerSafetyTimeout(isProxy: Boolean) {
        val generation = streamGeneration
        val login = channelLogin
        secondaryPlayerTimerJob?.cancel()
        secondaryPlayerTimerJob = lifecycleScope.launch {
            delay(3.minutes)
            var waitedSec = 180
            while (waitedSec < 420 && playingAds && generation == streamGeneration && channelLogin == login) {
                delay(30_000L)
                waitedSec += 30
            }
            if (generation != streamGeneration || channelLogin != login) {
                secondaryPlayerTimerJob = null
                return@launch
            }
            if (isProxy) {
                proxyMediaPlaylist = false
                serviceListener?.toast(R.string.stopping_proxy, Toast.LENGTH_SHORT)
            } else {
                videoSwapActive = false
                serviceListener?.toast(R.string.stopping_video_swap, Toast.LENGTH_SHORT)
            }
            stopSecondaryPlayer2()
            secondaryPlayerTimerJob = null
        }
    }

    private fun startVideoSwap(silentRetry: Boolean = false) {
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = null
        if (!silentRetry) {
            failedCandidatesThisBreak.clear()
        }
        val login = channelLogin
        val candidates = if (login != null) buildCurrentClassicSwapCandidates(login) else emptyList()
        if (candidates.isEmpty()) {
            // every backup tried (custom proxies offline...): hide and mute the ad, then retry periodically during the break
            stopVideoSwap = true
            hideAdFallback()
            scheduleVideoSwapRetry()
            return
        }
        videoSwapActive = true
        if (!silentRetry && !hidden) {
            val adProxy = candidates.firstOrNull()?.isUserConfiguredProxy == true
            val swapPlusFallback = !adProxy && TvExperimentalAdblock.isSwapPlusEnabled(this) && !experimentalVodActive
            if (swapPlusFallback) {
                runCatching {
                    val pl = (player?.currentManifest as? HlsManifest)?.mediaPlaylist
                    val lastTitle = pl?.segments?.lastOrNull()?.title.orEmpty()
                    val dateRanges = pl?.interstitials?.joinToString(",") { it.id }.orEmpty()
                    android.util.Log.i(
                        "TvShadowAdblock",
                        "Classic Swap fallback on $channelLogin: lastTitle='$lastTitle' dateRanges=[$dateRanges] shadowAdActive=$shadowAdActive"
                    )
                }
            }
            val toastRes = when {
                adProxy -> R.string.starting_proxy
                swapPlusFallback -> R.string.tv_adblock_swap_plus_fallback_toast
                else -> R.string.starting_video_swap
            }
            serviceListener?.toast(toastRes, Toast.LENGTH_SHORT)
        }
        player?.let { player ->
            if (quality?.name != VideoQuality.AUDIO_ONLY_QUALITY) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                    setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                }.build()
            }
            player.volume = 0f
        }
        scheduleSecondaryPlayerSafetyTimeout(isProxy = false)
        startSecondaryPlayer(false, silentRetry = silentRetry)
    }

    /** The active backup failed or let an ad through mid-break: probe remaining candidates, else fallback + periodic retry. */
    private fun nextVideoSwap(silentRetry: Boolean = false) {
        val login = channelLogin
        val remaining = if (login != null) buildCurrentClassicSwapCandidates(login) else emptyList()
        if (remaining.isNotEmpty()) {
            scheduleSecondaryPlayerSafetyTimeout(isProxy = false)
            startSecondaryPlayer(false, silentRetry = silentRetry)
        } else {
            stopVideoSwap = true
            val hideAds = prefs().getBoolean(C.PLAYER_HIDE_ADS, false) || TvExperimentalAdblock.isSwapAdblockEnabled(this)
            if (!silentRetry && !hidden) {
                serviceListener?.toast(R.string.stopping_video_swap, Toast.LENGTH_SHORT)
            }
            stopSecondaryPlayer(restoreMainPlayer = !(playingAds && hideAds))
            hideAdFallback()
            scheduleVideoSwapRetry()
        }
    }

    /** Periodically re-probes anonymous Video Swap backups every ~4 s while an ad pod is still playing on hold. */
    private fun scheduleVideoSwapRetry() {
        if (!playingAds || !useVideoSwap || type != STREAM || intentionalStopOrPause || streamEnded) {
            return
        }
        val generation = streamGeneration
        val login = channelLogin
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = lifecycleScope.launch {
            delay(4_000L)
            if (playingAds && useVideoSwap && !videoSwapActive && !proxyMediaPlaylist &&
                generation == streamGeneration && channelLogin == login &&
                !intentionalStopOrPause && !streamEnded
            ) {
                stopVideoSwap = false
                failedCandidatesThisBreak.clear()
                startVideoSwap(silentRetry = true)
            }
        }
    }

    /** Hides and silences the main player when no ad-free backup stream is available while an ad break plays. */
    private fun hideAdFallback() {
        val hideAds = prefs().getBoolean(C.PLAYER_HIDE_ADS, false) || TvExperimentalAdblock.isSwapAdblockEnabled(this)
        if (playingAds && hideAds) {
            val firstHide = !hidden
            hidden = true
            if (firstHide) {
                serviceListener?.toast(R.string.waiting_ads, Toast.LENGTH_LONG)
            }
            player?.let { player ->
                if (quality?.name != VideoQuality.AUDIO_ONLY_QUALITY) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                        setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                    }.build()
                }
                player.volume = 0f
            }
            serviceListener?.setPlayerSurface(false)
            startAdMainWatch()
        }
    }

    /** Host of a custom proxy used while the ad plays, null for a player type of Twitch. */
    private fun adProxyHost(videoSwap: VideoSwap): String? {
        return if (videoSwap.platform == AD_PROXY_PLATFORM) videoSwap.playerType?.toUri()?.host?.removePrefix("www.") else null
    }

    /** Host of a custom proxy, as [adProxyHost] gives it. */
    private fun customProxyHost(proxy: CustomProxy): String? {
        val url = proxy.url ?: return null
        return (url.toUri().takeIf { it.host != null } ?: "https://$url".toUri()).host?.removePrefix("www.")
    }

    /** True while the backup player of the ad blocker shows the picture. */
    val isSwapping: Boolean
        get() = secondaryPlayer != null && !hidden && (videoSwapActive || proxyMediaPlaylist)

    /** True while ads are hidden with a black veil without any backup player. */
    val isHidingAds: Boolean
        get() = hidden && !isSwapping

    /** True while a live ad break or an adblock swap/return transition is active (live-edge sync is unsafe). */
    fun isAdBreakActive(): Boolean =
        type == STREAM && (
            playingAds ||
                videoSwapActive ||
                proxyMediaPlaylist ||
                shadowAdActive ||
                hidden ||
                adDelayJob?.isActive == true
            )

    /** True only when the main video surface itself should be torn down (audio-only / chat-only / background video hidden). */
    fun shouldHidePlayerSurface(): Boolean {
        return videoHidden ||
            quality?.name == VideoQuality.AUDIO_ONLY_QUALITY ||
            localVideoOff
    }

    /**
     * After the display switched its refresh rate: the HDMI resync paused the players, both have to play again
     * and the picture has to go back on the surface of the player that shows it.
     */
    fun resumeAfterDisplayChange() {
        if (intentionalStopOrPause || streamEnded) {
            return
        }
        player?.let { if (!it.playWhenReady) it.play() }
        secondaryPlayer?.let { if (!it.playWhenReady) it.play() }
        serviceListener?.setPlayerSurface(isSwapping)
    }

    private var videoHidden = false

    /** TV audio only: the picture of the stream is not decoded while the player is hidden. */
    fun setVideoHidden(hidden: Boolean) {
        videoHidden = hidden
        if (quality?.name == VideoQuality.AUDIO_ONLY_QUALITY) {
            return
        }
        // the main player keeps its picture off while the backup player of the ad blocker shows it
        val target = if (isSwapping) secondaryPlayer else player
        target?.let {
            it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, hidden).build()
        }
        serviceListener?.setPlayerSurface(isSwapping)
    }

    private var duckedVolume: Float? = null

    /** Silences the stream while a preview with sound plays over it (stream switcher of the player). */
    fun setDucked(ducked: Boolean) {
        val target = visiblePlayer ?: return
        if (ducked) {
            if (duckedVolume == null) {
                duckedVolume = target.volume
                target.volume = 0f
            }
        } else {
            duckedVolume?.let { target.volume = it }
            duckedVolume = null
        }
    }

    /** Player whose picture is on screen: the backup player while ads are blocked, else the main one. */
    val visiblePlayer: ExoPlayer?
        get() = secondaryPlayer?.takeIf { !hidden && (videoSwapActive || proxyMediaPlaylist) } ?: player

    /**
     * Badge of the ad blocker, like the proxyivshook userscript: "Mid-roll ad 2/3 · 12 s" over the source of the stream
     * without the ad, a bar for the ad playing that starts again with the next one, then "Back to live…" until the stream
     * is back. Without the marks of Twitch: the kind of ad and the source only.
     */
    @Volatile
    private var shadowAdActive: Boolean = false
    @Volatile
    private var swapPlusActiveForStream: Boolean = false

    fun getAdblockInfo(): AdblockInfo? {
        if (type != STREAM) return null
        val source = when {
            videoSwapActive && !hidden -> activeBackupCandidate?.let { cand ->
                val height = secondaryPlayer?.videoFormat?.height?.takeIf { it > 0 }
                    ?: if (!cand.isProxy && cand.playerType == "autoplay" && quality?.name != VideoQuality.AUDIO_ONLY_QUALITY) 360 else null
                if (cand.isProxy) {
                    cand.badgeLabel(height)
                } else {
                    val base = when {
                        cand.platform.equals("ios", ignoreCase = true) && cand.playerType.equals("site", ignoreCase = true) -> "ios"
                        cand.platform.equals("ps5", ignoreCase = true) && cand.playerType.equals("site", ignoreCase = true) -> "ps5"
                        else -> cand.playerType
                    }
                    if (height != null) "$base · ${height}p" else base
                }
            } ?: "backup"
            proxyMediaPlaylist -> "proxy"
            else -> null
        }
        val now = System.currentTimeMillis()
        if (source == null && !hidden) {
            backLiveFrom = 0L
            backLiveProgress = 0f
            if (shadowAdActive && !experimentalVodActive) {
                val shadowInfo = com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.activeAdInfo(channelLogin)
                val rollType = shadowInfo?.rollType ?: com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.activeRollType(channelLogin)
                val rollTitle = when (rollType) {
                    "preroll" -> R.string.tv_adblock_ad_preroll
                    "midroll" -> R.string.tv_adblock_ad_midroll
                    else -> R.string.tv_adblock_ad
                }
                val startMs = shadowInfo?.startWallMs
                val endMs = shadowInfo?.endWallMs
                val position = shadowInfo?.position ?: 0
                val length = shadowInfo?.length ?: 0
                val ended = endMs != null && now >= endMs
                val effectivePosition = if (position > 0 && length > 0) {
                    if (ended) minOf(position + 1, length) else position
                } else 0
                val remainingSec = if (startMs != null && endMs != null && !ended) {
                    maxOf(1L, (endMs - now + 999) / 1000)
                } else null
                val progress = when {
                    startMs != null && endMs != null && endMs > startMs && !ended ->
                        ((now - startMs).toFloat() / (endMs - startMs)).coerceIn(0f, 1f)
                    ended && position > 0 && length > 0 -> if (position >= length) 1f else 0f
                    else -> null
                }
                val shadowSource = shadowInfo?.sourceLabel ?: player?.videoFormat?.height?.takeIf { it > 0 }?.let { "Swap+ · ${it}p" }
                return AdblockInfo(
                    title = getString(rollTitle),
                    source = shadowSource,
                    progress = progress,
                    remainingSeconds = remainingSec,
                    adPosition = effectivePosition,
                    adCount = length,
                )
            }
            if (experimentalNoticeTitleRes != 0) {
                if (!streamPictureShown && player?.playbackState != Player.STATE_READY) {
                    return null
                }
                if (experimentalNoticeStartedAtMs == 0L) {
                    experimentalNoticeStartedAtMs = now
                }
                if (now - experimentalNoticeStartedAtMs < 4_500L) {
                    val title = getString(experimentalNoticeTitleRes)
                    val subtitle = experimentalNoticeSubtitleRes.takeIf { it != 0 }?.let { getString(it) }
                    return AdblockInfo(title, subtitle, null)
                }
                clearExperimentalBadgeNotice()
            }
            return null
        }
        // A pre-roll / Swap badge is already explaining the fallback state; don't queue a duplicate notice after it
        if (experimentalNoticeStartedAtMs == 0L && experimentalFallback != ExperimentalFallback.NONE) {
            clearExperimentalBadgeNotice()
        }
        val fallbackLabel = when (experimentalFallback) {
            ExperimentalFallback.UNSUPPORTED -> getString(R.string.tv_adblock_exp_unsupported_title)
            ExperimentalFallback.NEW_STREAM -> getString(R.string.tv_adblock_exp_new_stream_title)
            ExperimentalFallback.NONE -> null
        }
        val displaySource = when {
            source != null && fallbackLabel != null -> "$fallbackLabel · $source"
            source != null -> source
            else -> fallbackLabel
        }
        val times = adPodTimes
        val position = adPodPosition
        val length = adPodLength
        val ended = times != null && now >= times.end
        if (!playingAds) {
            if (backLiveFrom == 0L) {
                backLiveFrom = now
            }
            if (adDelayJob?.isActive != true) {
                startReturnToLiveIfNeeded()
            }
            val delay = prefs().getLong(AD_RETURN_DELAY, DEFAULT_AD_RETURN_DELAY).coerceIn(1500L, 6000L)
            val timeProgress = ((now - backLiveFrom).toFloat() / delay).coerceIn(0f, 0.92f)
            val progress = maxOf(timeProgress, backLiveProgress).coerceIn(0.05f, 0.95f)
            backLiveProgress = progress
            return AdblockInfo(getString(R.string.tv_adblock_back_live), displaySource, progress)
        }
        val ad = getString(
            when (adRollType) {
                "preroll" -> R.string.tv_adblock_ad_preroll
                "midroll" -> R.string.tv_adblock_ad_midroll
                else -> R.string.tv_adblock_ad
            }
        )
        if (source == null) {
            // no stream without the ad: the picture waits for the end of the ad
            return AdblockInfo(ad + " · " + getString(R.string.tv_adblock_on_hold), fallbackLabel, null)
        }
        val effectivePosition = if (position > 0 && length > 0) {
            if (ended) minOf(position + 1, length) else position
        } else 0
        val remainingSec = if (times != null && !ended) {
            maxOf(1L, (times.end - now + 999) / 1000)
        } else null
        val progress = when {
            times != null && !ended -> ((now - times.start).toFloat() / (times.end - times.start)).coerceIn(0f, 1f)
            ended && position > 0 && length > 0 -> if (position >= length) 1f else 0f
            else -> null
        }
        return AdblockInfo(
            title = ad,
            source = displaySource,
            progress = progress,
            remainingSeconds = remainingSec,
            adPosition = effectivePosition,
            adCount = length,
        )
    }

    /** Returns `(player/source, proxy)` summary lines for Stats for Nerds (TV & Mobile). */
    fun getSourceAndProxyStats(): Pair<String, String> {
        return when (type) {
            VIDEO -> "VOD" to "None (direct)"
            CLIP -> "Clip" to "None (direct)"
            STREAM -> {
                val prefs = prefs()
                val configured = prefs.getString(C.TOKEN_PLAYER_TYPE, "site")
                val swapPlusOn = TvExperimentalAdblock.isSwapPlusEnabled(this) && !useCustomProxy && !useStreamProxy
                val mainType = when {
                    swapPlusEmbedFallbackToSite -> "site"
                    swapPlusOn && (configured.isNullOrBlank() || configured == "site") -> "embed"
                    !swapPlusOn && TvExperimentalAdblock.isSwapAdblockEnabled(this) && !useCustomProxy && !useStreamProxy &&
                        (configured.isNullOrBlank() || configured == "site") -> "popout"
                    else -> configured?.takeIf { it.isNotBlank() } ?: "site"
                }
                val activeCand = if (videoSwapActive && !hidden) activeBackupCandidate else null
                val playerLabel = when {
                    experimentalVodActive -> "DVR (live)"
                    activeCand != null -> if (activeCand.isProxy) {
                        "Swap (${activeCand.badgeLabel(null)})"
                    } else {
                        "Swap (${activeCand.logLabel})"
                    }
                    proxyMediaPlaylist -> "Proxy (secondary)"
                    shadowAdActive -> {
                        val shadowSrc = com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock
                            .activeAdInfo(channelLogin)?.sourceLabel?.substringBefore(" · ")?.trim()
                            ?.takeIf { it.isNotEmpty() } ?: "shadow"
                        "Swap+ ($shadowSrc)"
                    }
                    useCustomProxy -> "Custom proxy"
                    else -> "Main ($mainType)"
                }
                val activeStreamProxy = if (useStreamProxy || proxyMediaPlaylist) {
                    streamProxyList?.getOrNull(currentStreamProxy)
                } else null
                val activeCandProxyHost = activeCand?.takeIf { it.isProxy }?.proxyHost
                val proxyLabel = when {
                    useCustomProxy -> {
                        val host = customProxyList?.getOrNull(currentCustomProxy)?.let { customProxyHost(it) }
                            ?: playlistUrl?.toUri()?.host?.removePrefix("www.")
                        if (!host.isNullOrBlank()) "Custom (${TvProxyStatus.displayName(host)})" else "Custom proxy"
                    }
                    activeCandProxyHost != null -> {
                        val prefix = if (activeCand.isUserConfiguredProxy) "Ad-only" else "Fallback"
                        "$prefix (${TvProxyStatus.displayName(activeCandProxyHost)})"
                    }
                    proxyMediaPlaylist -> {
                        val host = activeStreamProxy?.host
                        if (!host.isNullOrBlank()) "$host (playlist)" else "Stream proxy (playlist)"
                    }
                    useStreamProxy && activeStreamProxy != null -> {
                        val scopes = buildList {
                            if (activeStreamProxy.proxyPlaybackAccessToken) add("token")
                            if (activeStreamProxy.proxyMultivariantPlaylist) add("m3u8")
                            if (activeStreamProxy.proxyMediaPlaylist && mainPlayerProxiesMediaPlaylist) add("playlist")
                        }
                        val host = activeStreamProxy.host?.takeIf { it.isNotBlank() } ?: "stream proxy"
                        if (scopes.isNotEmpty()) "$host (${scopes.joinToString(", ")})" else host
                    }
                    else -> "None (direct)"
                }
                playerLabel to proxyLabel
            }
            else -> "-" to "None (direct)"
        }
    }

    /** Keeps the quality of the backup player in line with the quality chosen for the main one. */
    private fun matchSecondaryQuality(secondaryPlayer: ExoPlayer) {
        val height = quality?.takeIf { it.name != VideoQuality.AUTO_QUALITY }?.resolution
            ?: player?.videoFormat?.height?.takeIf { it > 0 && quality?.name != VideoQuality.AUTO_QUALITY }
        if (height != null) {
            secondaryPlayer.trackSelectionParameters = secondaryPlayer.trackSelectionParameters.buildUpon().apply {
                setMaxVideoSize(Int.MAX_VALUE, height)
                setForceHighestSupportedBitrate(true)
            }.build()
        }
    }

    private var autoHighest = false
    private val rebufferTimes = ArrayDeque<Long>()
    /** Time the stream started to play (0: not yet): the stops of its first seconds (start, switch) are not counted. */
    private var playingSince = 0L
    /** Auto on Wi-Fi / Ethernet after real stops: the highest quality allowed, one step under the one that stopped. */
    private var autoCapHeight: Int? = null
    private var autoRaiseJob: Job? = null

    /**
     * Auto on Wi-Fi / Ethernet: the highest quality the device decodes. Twitch low latency sends the segments while they
     * are made, so the measured bandwidth is the bitrate of the quality being played: the adaptive choice of the player
     * only goes down and never comes back up, it is not used. When the stream stops to buffer twice in a minute (after
     * playing for 10 s, a start or a switch of stream does not count), the quality goes down one step, and back up one
     * step after 2 min 30 without a stop, up to the highest again.
     */
    private fun onBufferingForAuto(playbackState: Int) {
        val player = player ?: return
        if (playingAds || isSwapping || hidden || adDelayJob?.isActive == true) {
            playingSince = 0L
            rebufferTimes.clear()
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (playbackState == Player.STATE_READY) {
            if (playingSince == 0L) {
                playingSince = now
            }
        } else if (playbackState == Player.STATE_BUFFERING && autoHighest && player.playWhenReady && playingSince != 0L &&
            now - playingSince >= 10_000L && (lastUserSeekAt == 0L || now - lastUserSeekAt >= 10_000L) &&
            (quality == null || quality?.name == VideoQuality.AUTO_QUALITY)) {
            rebufferTimes.addLast(now)
            while (rebufferTimes.isNotEmpty() && now - rebufferTimes.first() > 60_000L) {
                rebufferTimes.removeFirst()
            }
            if (rebufferTimes.size >= 2) {
                rebufferTimes.clear()
                stepAutoQuality(down = true)
            }
        }
    }

    /** Heights of the qualities of the stream, highest first. */
    private fun autoHeights(player: ExoPlayer): List<Int> {
        val group = player.currentTracks.groups.find { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO } ?: return emptyList()
        return (0 until group.mediaTrackGroup.length).map { group.mediaTrackGroup.getFormat(it).height }.filter { it > 0 }.distinct().sortedDescending()
    }

    private fun stepAutoQuality(down: Boolean) {
        val player = player ?: return
        val heights = autoHeights(player)
        if (heights.isEmpty()) {
            return
        }
        val current = autoCapHeight ?: player.videoFormat?.height?.takeIf { it > 0 } ?: heights.first()
        val next = if (down) {
            heights.firstOrNull { it < current } ?: return
        } else {
            heights.lastOrNull { it > current }
        }
        // back to the highest: no limit
        autoCapHeight = next?.takeIf { it != heights.first() }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, autoCapHeight ?: Int.MAX_VALUE)
            .setForceHighestSupportedBitrate(true)
            .build()
        autoRaiseJob?.cancel()
        if (autoCapHeight != null) {
            autoRaiseJob = lifecycleScope.launch {
                delay(150_000L)
                // no step down since (a new one restarts this wait): one step up
                rebufferTimes.clear()
                stepAutoQuality(down = false)
            }
        }
    }

    /** A new stream in the same player: the quality of Auto starts again at the highest, nothing of the last one counts. */
    private fun resetAutoQuality() {
        autoRaiseJob?.cancel()
        autoRaiseJob = null
        autoCapHeight = null
        rebufferTimes.clear()
        playingSince = 0L
        lastUserSeekAt = 0L
        autoHighest = isUnmeteredNetwork()
        player?.let { player ->
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .setForceHighestSupportedBitrate(autoHighest)
                .build()
        }
    }

    private var adMainWatchJob: Job? = null

    /**
     * While an ad break is covered by a backup player or hidden, keeps the muted background main player alive if it
     * stalls on an ad discontinuity so it stays near live and restores clean quality immediately after the break.
     */
    private fun startAdMainWatch() {
        if (type != STREAM) {
            return
        }
        val generation = streamGeneration
        val login = channelLogin
        adMainWatchJob?.cancel()
        adMainWatchJob = lifecycleScope.launch {
            var lastPos = -1L
            var stuckSteps = 0
            while (playingAds && (videoSwapActive || proxyMediaPlaylist || hidden) && generation == streamGeneration && channelLogin == login) {
                delay(2000L)
                if (!playingAds || !(videoSwapActive || proxyMediaPlaylist || hidden) || generation != streamGeneration || channelLogin != login) {
                    break
                }
                val p = player ?: break
                val pos = p.currentPosition
                val stalled = when (p.playbackState) {
                    Player.STATE_IDLE, Player.STATE_ENDED -> true
                    Player.STATE_BUFFERING -> {
                        stuckSteps = if (pos == lastPos) stuckSteps + 1 else 1
                        stuckSteps >= 4
                    }
                    else -> {
                        stuckSteps = 0
                        false
                    }
                }
                lastPos = pos
                if (stalled) {
                    stuckSteps = 0
                    p.volume = 0f
                    if (quality?.name != VideoQuality.AUDIO_ONLY_QUALITY) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                            .build()
                    }
                    p.seekToDefaultPosition()
                    p.prepare()
                    p.play()
                }
            }
        }
    }

    /**
     * Restores the user's chosen quality (or full-bitrate Auto) on the main player when returning from an ad break,
     * clearing any bandwidth/cap degradation accumulated while muted behind an ad without re-preparing the stream.
     */
    private fun restoreMainPlayerQualityAfterAd(player: ExoPlayer) {
        markSuppressRebufferWindow()
        autoRaiseJob?.cancel()
        autoRaiseJob = null
        autoCapHeight = null
        rebufferTimes.clear()
        playingSince = 0L
        lastUserSeekAt = 0L
        autoHighest = isUnmeteredNetwork()
        val q = quality
        if (q?.name == VideoQuality.AUDIO_ONLY_QUALITY || q?.name == VideoQuality.CHAT_ONLY_QUALITY) {
            return
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
            setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, videoHidden)
            setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            if (q == null || q.name == VideoQuality.AUTO_QUALITY) {
                clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_VIDEO)
                setForceHighestSupportedBitrate(autoHighest)
            } else if (qualities?.find { it.name == VideoQuality.AUTO_QUALITY } != null && !player.currentTracks.isEmpty) {
                player.currentTracks.groups.find { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }?.let { trackGroup ->
                    if (trackGroup.mediaTrackGroup.length > 0) {
                        if (q.resolution != null) {
                            val formats = mutableListOf<Pair<Int, Format>>()
                            for (i in 0 until trackGroup.mediaTrackGroup.length) {
                                formats.add(i to trackGroup.mediaTrackGroup.getFormat(i))
                            }
                            val list = formats
                                .sortedByDescending { it.second.bitrate }
                                .sortedByDescending { it.second.frameRate }
                                .sortedByDescending { it.second.height }
                            list.find {
                                (q.resolution == it.second.height
                                        && (q.frameRate?.let { fps -> floor(fps) } ?: 30f) >= floor(it.second.frameRate)
                                        && (q.bitrate == null || q.bitrate >= it.second.bitrate))
                                        || q.resolution > it.second.height
                                        || it == list.last()
                            }?.first?.let { index ->
                                setOverrideForType(TrackSelectionOverride(trackGroup.mediaTrackGroup, index))
                            }
                        } else {
                            setOverrideForType(TrackSelectionOverride(trackGroup.mediaTrackGroup, 0))
                        }
                    }
                }
            }
        }.build()
    }

    /** The website client for the web platform (1440p), the client of the app for the others. */

    private fun isUnmeteredNetwork(): Boolean = isUnmetered(this)

    private fun createTrackSelector(): DefaultTrackSelector {
        // Twitch segments are short: with the default settings the estimate stays low and Auto keeps a lower quality than the connection allows
        return DefaultTrackSelector(this, AdaptiveTrackSelection.Factory(
            4000,
            AdaptiveTrackSelection.DEFAULT_MAX_DURATION_FOR_QUALITY_DECREASE_MS,
            AdaptiveTrackSelection.DEFAULT_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS,
            0.85f
        )).apply {
            // no limit to the size of the screen: a 1440p stream (enhanced broadcasting) also looks better than 1080p on a 1080p TV
            autoHighest = isUnmeteredNetwork()
            rebufferTimes.clear()
            playingSince = 0L
            parameters = buildUponParameters().clearViewportSizeConstraints().setForceHighestSupportedBitrate(autoHighest).build()
        }
    }

    /** TV: the next stream can play in this service (not with a proxy or the sound only mode). */
    fun canKeepForStreamSwitch(): Boolean {
        return created && type == STREAM && !useStreamProxy && customProxyList.isNullOrEmpty() && quality?.name != VideoQuality.AUDIO_ONLY_QUALITY
    }

    /**
     * TV, left / right or another stream from the player: the service and its player are kept for the next stream
     * (no new player to make). Called before the next stream is saved: what belongs to this stream stops here.
     */
    fun prepareStreamSwitch(): Boolean {
        if (!canKeepForStreamSwitch()) {
            return false
        }
        started = false
        loaded = false
        intentionalStopOrPause = true
        streamEnded = false
        liveRecoveryAttempt = 0
        waitingIntegrity = false
        liveRecoveryJob?.cancel()
        liveRecoveryJob = null
        experimentalVodUpgradeJob?.cancel()
        experimentalVodUpgradeJob = null
        experimentalVodActive = false
        experimentalVodUserRewound = false
        experimentalVodCreatedAtMs = null
        experimentalVodBaseDir = null
        shadowAdActive = false
        swapPlusActiveForStream = false
        com.github.andreyasadchy.xtra.ui.tv.TvVodAudioRecovery.clearActiveState()
        clearLivePauseState()
        // the main player stops first: while the ad blocker replaced an ad, it still played the ad behind (no picture,
        // no sound), it must not come back on the screen for a moment when the backup player goes
        player?.setPlaybackSpeed(1f)
        player?.volume = 0f
        player?.stop()
        // everything the ad blocker started for this stream stops, nothing of it may come over the next one
        streamGeneration++
        freezeWatchJob?.cancel()
        freezeWatchJob = null
        adMainWatchJob?.cancel()
        adMainWatchJob = null
        secondaryLoadJob?.cancel()
        secondaryLoadJob = null
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = null
        adDelayJob?.cancel()
        adDelayJob = null
        // nothing of the stream that ends counts for the next one: no picture of it shown yet, its first playlist not
        // checked yet (else the events of the player being emptied would take the loading picture away at once)
        streamPictureShown = false
        mainFrameRendered = false
        checkFirstPlaylist = true
        firstPlaylistAd = false
        adRollType = null
        playingAds = false
        backLiveFrom = 0L
        backLiveProgress = 0f
        geoBlockedProxiesForChannel.clear()
        resetAdPod()
        if (secondaryPlayer != null) {
            stopSecondaryPlayer()
        }
        secondaryDynamicsProcessing?.let {
            runCatching { it.release() }
            secondaryDynamicsProcessing = null
        }
        secondaryPlayerTimerJob?.cancel()
        secondaryPlayerTimerJob = null
        videoSwapActive = false
        this.proxyMediaPlaylist = false
        this.mainPlayerProxiesMediaPlaylist = false
        if (hidden) {
            hidden = false
            player?.volume = userVolume()
        }
        player?.stop()
        player?.clearMediaItems()
        // stopped: the sound of the next stream comes back
        player?.volume = userVolume()
        resetAutoQuality()
        return true
    }

    /** The next stream is saved: everything of the previous one is reset, as in a new service, and the stream loads. */
    fun startSwitchedStream() {
        if (!created) {
            return
        }
        intentionalStopOrPause = false
        streamEnded = false
        liveRecoveryAttempt = 0
        waitingIntegrity = false
        liveRecoveryJob?.cancel()
        liveRecoveryJob = null
        experimentalVodUpgradeJob?.cancel()
        experimentalVodUpgradeJob = null
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = null
        experimentalVodActive = false
        experimentalVodUserRewound = false
        experimentalVodCreatedAtMs = null
        experimentalVodBaseDir = null
        clearLivePauseState()
        playingAds = false
        backLiveFrom = 0L
        backLiveProgress = 0f
        geoBlockedProxiesForChannel.clear()
        resetAdPod()
        stopProxy = false
        stopVideoSwap = false
        videoSwapActive = false
        activeBackupCandidate = null
        failedCandidatesThisBreak.clear()
        pendingProxyStat = null
        backupQualities = null
        updateQualities = false
        ignorePlaylistUpdate = false
        fallbackH264ForStream = false
        swapPlusForceH264ForStream = false
        swapPlusEmbedFallbackToSite = false
        qualities = null
        quality = null
        previousQuality = null
        restoreQuality = false
        playlistUrl = null
        restorePlaylist = false
        currentCustomProxy = 0
        currentStreamProxy = 0
        skipAccessToken = false
        chatUrl = null
        savedPosition = null
        videoStartPosition = null
        pendingSeekPosition = null
        videoPreviewLookupDone = false
        paused = false
        player?.let { player ->
            autoHighest = isUnmeteredNetwork()
            player.setPlaybackSpeed(1f)
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                clearOverrides()
                clearVideoSizeConstraints()
                clearViewportSizeConstraints()
                setForceHighestSupportedBitrate(autoHighest)
                setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, videoHidden)
            }.build()
        }
        start(restorePauseState = false)
    }

    private fun stopSecondaryPlayer(restoreMainPlayer: Boolean = true) {
        markSuppressRebufferWindow()
        proxyMediaPlaylist = false
        videoSwapActive = false
        activeBackupCandidate = null
        secondaryLoadJob?.cancel()
        secondaryLoadJob = null
        secondaryPlayerTimerJob?.cancel()
        secondaryPlayerTimerJob = null
        stopSecondaryPlayer2(restoreMainPlayer = restoreMainPlayer)
    }

    private fun stopSecondaryPlayer2(restoreMainPlayer: Boolean = true) {
        adMainWatchJob?.cancel()
        adMainWatchJob = null
        secondaryDynamicsProcessing?.let {
            runCatching { it.release() }
            secondaryDynamicsProcessing = null
        }
        secondaryPlayer?.playWhenReady = false
        serviceListener?.setPlayerSurface(false)
        secondaryPlayer?.release()
        secondaryPlayer = null
        if (restoreMainPlayer) {
            player?.let { player ->
                player.setPlaybackSpeed(1f)
                restoreMainPlayerQualityAfterAd(player)
                player.volume = userVolume()
            }
            // the main player plays again: the state the system sees is its own
            updatePlaybackState()
            startFreezeWatch()
        } else {
            updatePlaybackState()
        }
    }

    private fun startReturnToLiveIfNeeded() {
        if (playingAds || !(proxyMediaPlaylist || videoSwapActive || hidden)) {
            return
        }
        adMainWatchJob?.cancel()
        adMainWatchJob = null
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = null
        if (backLiveFrom == 0L) {
            backLiveFrom = System.currentTimeMillis()
        }
        if (adDelayJob?.isActive == true) {
            return
        }
        val generation = streamGeneration
        val login = channelLogin
        adDelayJob = lifecycleScope.launch {
            try {
                val ready = returnToLiveAfterAd(generation, login)
                if (ready && !playingAds && generation == streamGeneration && channelLogin == login) {
                    adBreakOver()
                    when {
                        proxyMediaPlaylist -> {
                            serviceListener?.toast(R.string.stopping_proxy, Toast.LENGTH_SHORT)
                            stopSecondaryPlayer()
                            checkStreamPictureShown()
                        }
                        videoSwapActive -> {
                            serviceListener?.toast(R.string.stopping_video_swap, Toast.LENGTH_SHORT)
                            stopSecondaryPlayer()
                            checkStreamPictureShown()
                        }
                        hidden -> {
                            hidden = false
                            serviceListener?.setPlayerSurface(false)
                            player?.let { player ->
                                player.setPlaybackSpeed(1f)
                                restoreMainPlayerQualityAfterAd(player)
                                player.volume = userVolume()
                            }
                            checkStreamPictureShown()
                            startFreezeWatch()
                        }
                    }
                }
            } finally {
                player?.setPlaybackSpeed(1f)
                adDelayJob = null
            }
        }
    }

    /**
     * Drains the remaining buffered ad segments on the muted main player at 2x speed without calling seekTo(),
     * waiting until mainPlayer.currentPosition is strictly inside a "live" segment past all ad segments before
     * restoring 1x speed and switching back from the backup player (which releases its decoder first so the main
     * hardware MediaCodec configures directly on the real SurfaceView with its native color space).
     */
    private suspend fun returnToLiveAfterAd(generation: Int, login: String?): Boolean {
        if (backLiveFrom == 0L) {
            backLiveFrom = System.currentTimeMillis()
        }
        val initialPlayer = player ?: return false
        initialPlayer.volume = 0f
        if (initialPlayer.playbackState == Player.STATE_IDLE || initialPlayer.playbackState == Player.STATE_ENDED) {
            initialPlayer.prepare()
        }
        initialPlayer.play()
        var initialGapMs = 0L
        var liveReadySteps = 0
        try {
            initialPlayer.setPlaybackSpeed(2f)
            for (step in 0 until 150) {
                if (playingAds || generation != streamGeneration || channelLogin != login) {
                    return false
                }
                val p = player ?: return false
                val playlist = (p.currentManifest as? HlsManifest)?.mediaPlaylist ?: return true
                val segments = playlist.segments
                if (segments.isEmpty()) {
                    return true
                }
                val lastAdIdx = segments.indexOfLast { isAdSegment(playlist, it) }
                if (lastAdIdx == segments.lastIndex) {
                    // Fresh ad segment arrived at the live edge while draining — wait until live resumes.
                    liveReadySteps = 0
                    delay(100)
                    continue
                }
                val posMs = p.currentPosition
                val timeline = p.currentTimeline
                val windowStartMs = if (!timeline.isEmpty && p.currentMediaItemIndex in 0 until timeline.windowCount) {
                    val win = Timeline.Window()
                    timeline.getWindow(p.currentMediaItemIndex, win)
                    win.windowStartTimeMs
                } else {
                    androidx.media3.common.C.TIME_UNSET
                }
                val currentIdx = resolveCurrentSegmentIndex(
                    segmentRelativeStartUs = segments.map { it.relativeStartTimeUs },
                    playlistStartTimeUs = playlist.startTimeUs,
                    hasProgramDateTime = playlist.hasProgramDateTime,
                    windowStartTimeMs = windowStartMs,
                    currentPositionMs = posMs,
                )
                val onLiveSegment = currentIdx > lastAdIdx &&
                    currentIdx >= 0 &&
                    !isAdSegment(playlist, segments[currentIdx]) &&
                    (segments.none { it.title.isNotEmpty() } || segments[currentIdx].title.contains("live", true))
                if (onLiveSegment) {
                    p.setPlaybackSpeed(1f)
                    liveReadySteps++
                    backLiveProgress = maxOf(backLiveProgress, (0.80f + liveReadySteps * 0.05f).coerceAtMost(0.95f))
                    if (hidden || (p.playbackState == Player.STATE_READY && liveReadySteps >= 3) || liveReadySteps >= 8) {
                        return true
                    }
                } else {
                    liveReadySteps = 0
                    if (lastAdIdx + 1 < segments.size) {
                        val firstLiveSeg = segments[lastAdIdx + 1]
                        val remainingMs = if (playlist.hasProgramDateTime && windowStartMs != androidx.media3.common.C.TIME_UNSET && playlist.startTimeUs > 0L) {
                            val targetEpochMs = (playlist.startTimeUs + firstLiveSeg.relativeStartTimeUs) / 1000L
                            (targetEpochMs - (windowStartMs + posMs)).coerceAtLeast(0L)
                        } else {
                            (firstLiveSeg.relativeStartTimeUs / 1000L - posMs).coerceAtLeast(0L)
                        }
                        if (initialGapMs <= 0L && remainingMs > 0L) {
                            initialGapMs = remainingMs
                        }
                        if (initialGapMs > 0L) {
                            val drainRatio = (1f - remainingMs.toFloat() / initialGapMs.toFloat()).coerceIn(0f, 1f)
                            backLiveProgress = maxOf(backLiveProgress, 0.08f + drainRatio * 0.70f)
                        }
                    }
                }
                delay(100)
            }
            val p = player
            val playlist = (p?.currentManifest as? HlsManifest)?.mediaPlaylist
            if (p != null && playlist != null && playlist.segments.isNotEmpty() && !playingAds && generation == streamGeneration && channelLogin == login) {
                val lastAdIdx = playlist.segments.indexOfLast { isAdSegment(playlist, it) }
                if (lastAdIdx == playlist.segments.lastIndex) {
                    return false
                }
                // Still behind/inside buffered ad segments after drain timeout: jump cleanly to the live edge.
                p.setPlaybackSpeed(1f)
                p.seekToDefaultPosition()
            }
            return !playingAds && generation == streamGeneration && channelLogin == login
        } finally {
            player?.setPlaybackSpeed(1f)
        }
    }

    private var freezeWatchJob: Job? = null

    /**
     * Back to the stream after an ad: if its picture does not move (stuck on the last picture of the ad, or audio advances
     * while the re-enabled hardware video decoder renders no frames) or it keeps loading, the stream starts again at the live edge.
     */
    private fun startFreezeWatch() {
        if (type != STREAM) {
            return
        }
        freezeWatchJob?.cancel()
        freezeWatchJob = lifecycleScope.launch {
            var lastPosition = -1L
            var lastRenderedFrames = -1
            var frozen = 0
            var noVideoFrames = 0
            var loading = 0
            repeat(15) {
                delay(1000)
                val player = player ?: return@launch
                if (secondaryPlayer != null || hidden || !player.playWhenReady || player.playerError != null) {
                    return@launch
                }
                val position = player.currentPosition
                val renderedFrames = player.videoDecoderCounters?.renderedOutputBufferCount ?: 0
                when (player.playbackState) {
                    Player.STATE_READY -> {
                        loading = 0
                        frozen = if (position == lastPosition) frozen + 1 else 0
                        if (!shouldHidePlayerSurface()) {
                            if (lastRenderedFrames >= 0 && renderedFrames > lastRenderedFrames) {
                                noVideoFrames = 0
                                if (!mainFrameRendered) {
                                    mainFrameRendered = true
                                    checkStreamPictureShown()
                                }
                            } else if (lastRenderedFrames >= 0) {
                                noVideoFrames++
                            }
                        } else {
                            noVideoFrames = 0
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        frozen = 0
                        noVideoFrames = 0
                        loading++
                    }
                    else -> return@launch
                }
                lastPosition = position
                lastRenderedFrames = renderedFrames
                if (frozen >= 3 || noVideoFrames >= 3 || loading >= 8) {
                    player.seekToDefaultPosition()
                    player.prepare()
                    player.play()
                    return@launch
                }
            }
        }
    }

    /** Volume of the stream, without the share taken by the small window of the TV (the volume control shows this one). */
    fun getCurrentVolume(): Float? {
        val mix = TvPip.mainMix
        if (mix <= 0f) {
            return prefs().getInt(C.PLAYER_VOLUME, 100) / 100f
        }
        return (secondaryPlayer?.volume ?: player?.volume)?.let { (it / mix).coerceAtMost(1f) }
    }

    fun play() {
        val pausedAt = livePausedAtElapsedMs
        val pausedUptime = livePausedUptimeMs
        val pausedPicEpoch = livePausedPictureEpochMs
        val pausedBehind = liveBehindAtPauseMs
        val bufferExpired = liveBufferExpiredWhilePaused
        livePausedAtElapsedMs = 0L
        livePausedUptimeMs = null
        livePausedPictureEpochMs = null
        liveBehindAtPauseMs = 0L
        liveBufferExpiredWhilePaused = false
        val pausedDurationMs = if (pausedAt > 0L) {
            (android.os.SystemClock.elapsedRealtime() - pausedAt).coerceAtLeast(0L)
        } else {
            0L
        }
        if (type == STREAM && !localVideoOff &&
            !experimentalVodActive && pausedAt > 0L
        ) {
            val active = visiblePlayer
            val totalBehindMs = pausedBehind + pausedDurationMs
            val bufferedAheadMs = active?.let { (it.bufferedPosition - it.currentPosition).coerceAtLeast(0L) } ?: 0L
            val canResumeInRam = !bufferExpired &&
                active != null &&
                active.currentMediaItem != null &&
                active.playerError == null &&
                active.playbackState == Player.STATE_READY &&
                totalBehindMs <= 48_000L &&
                (bufferedAheadMs >= 1_500L || pausedDurationMs < 5_000L)
            if (canResumeInRam) {
                liveTimeShiftedBehindMs = if (totalBehindMs >= 3_500L) totalBehindMs else 0L
            } else if (isTvDevice && pausedDurationMs >= 8_000L && pausedUptime != null) {
                pendingDvrResume = PendingDvrResume(
                    channelLogin = channelLogin,
                    pausedAtElapsedMs = pausedAt,
                    pausedPictureEpochMs = pausedPicEpoch,
                    behindLiveAtPauseMs = pausedBehind,
                )
                if (serviceListener?.onLivePauseResumeToDvr(pausedUptime) == true) {
                    return
                }
                pendingDvrResume = null
                liveTimeShiftedBehindMs = 0L
            } else {
                liveTimeShiftedBehindMs = 0L
            }
        }
        intentionalStopOrPause = false
        streamEnded = false
        liveRecoveryAttempt = 0
        liveRecoveryJob?.cancel()
        liveRecoveryJob = null
        secondaryPlayer?.let { sp ->
            if (sp.playbackState == Player.STATE_IDLE || sp.playerError != null) {
                if (liveTimeShiftedBehindMs == 0L) {
                    sp.seekToDefaultPosition()
                }
                sp.prepare()
            } else if (sp.playbackState == Player.STATE_ENDED) {
                sp.seekToDefaultPosition()
            }
            sp.play()
        }
        val p = player ?: return
        if (type == STREAM && !localVideoOff) {
            if (p.currentMediaItem == null) {
                restartPlayer()
                return
            }
            if (experimentalVodActive) {
                val wasRewound = expWasRewoundBeforePause
                expWasRewoundBeforePause = false
                experimentalVodUserRewound = if (!wasRewound && pausedDurationMs < 1_500L) {
                    false
                } else {
                    true
                }
                val resumePos = p.currentPosition.takeIf { it > 0L }
                if (p.playbackState == Player.STATE_ENDED) {
                    p.seekTo(getExperimentalLiveEdgeMs())
                    p.prepare()
                } else if (p.playbackState == Player.STATE_IDLE) {
                    p.prepare()
                    if (resumePos != null) {
                        p.seekTo(resumePos)
                    }
                }
                p.play()
                return
            }
            if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED || p.playerError != null) {
                liveTimeShiftedBehindMs = 0L
                p.seekToDefaultPosition()
                p.prepare()
                p.play()
                return
            }
            p.play()
        } else {
            if (p.playbackState == Player.STATE_IDLE) {
                p.prepare()
            } else if (p.playbackState == Player.STATE_ENDED) {
                p.seekToDefaultPosition()
            }
            p.play()
        }
    }

    fun togglePause() {
        val active = visiblePlayer ?: return
        if (Util.shouldShowPlayButton(active)) {
            play()
        } else {
            pause()
        }
    }

    fun pause() {
        if (type == STREAM && visiblePlayer?.playWhenReady == true && livePausedAtElapsedMs == 0L) {
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            val picEpoch = getStreamPictureEpochMs()
            val currentBehind = (getLiveLatencyMs() ?: liveTimeShiftedBehindMs).coerceAtLeast(0L)
            livePausedAtElapsedMs = nowElapsed
            livePausedPictureEpochMs = picEpoch
            liveBehindAtPauseMs = currentBehind
            liveBufferExpiredWhilePaused = false
            livePausedUptimeMs = TvExperimentalAdblock.parseEpochMs(createdAt)?.let { createdMs ->
                val frameEpoch = picEpoch ?: (TwitchClock.nowMs() - currentBehind)
                (frameEpoch - createdMs).coerceAtLeast(0L)
            }
            if (experimentalVodActive) {
                expWasRewoundBeforePause = experimentalVodUserRewound
                experimentalVodUserRewound = true
            }
        }
        intentionalStopOrPause = true
        liveRecoveryJob?.cancel()
        liveRecoveryJob = null
        if (secondaryPlayer != null) {
            secondaryPlayer?.pause()
        }
        player?.pause()
    }

    fun stop() {
        clearLivePauseState()
        intentionalStopOrPause = true
        liveRecoveryJob?.cancel()
        liveRecoveryJob = null
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = null
        vodSeekSaveHandler.removeCallbacks(vodSeekSaveRunnable)
        if (type == VIDEO && prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
            player?.takeIf { !it.currentTracks.isEmpty }?.let { player ->
                val currentPosition = player.currentPosition
                lastSavedPosition = currentPosition
                videoId?.toLongOrNull()?.let { id ->
                    xtraModule.dbWriteScope.launch {
                        xtraModule.playerRepository.saveVideoPosition(VideoPosition(id, currentPosition))
                    }
                    saveTvResume(id, currentPosition)
                    com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.onExplicitVodOpened(this, id.toString())
                    com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.pushPositionAsync(
                        context = this,
                        xtraModule = xtraModule,
                        videoId = videoId,
                        positionMs = currentPosition,
                        force = true,
                    )
                }
            }
        }
        if (secondaryPlayer != null) {
            secondaryPlayer?.stop()
        }
        player?.stop()
    }

    fun seekBack() {
        lastUserSeekAt = android.os.SystemClock.elapsedRealtime()
        val p = player
        applySeekParametersForCurrentMode(p)
        if (type == STREAM && experimentalVodActive) {
            experimentalVodUserRewound = true
            if (p != null) {
                markPendingSeek((p.currentPosition - p.seekBackIncrement).coerceAtLeast(0L))
                p.seekBack()
            }
            return
        }
        if (p != null && type != STREAM) {
            markPendingSeek((p.currentPosition - p.seekBackIncrement).coerceAtLeast(0L))
        }
        if (secondaryPlayer != null) {
            applySeekParametersForCurrentMode(secondaryPlayer)
            secondaryPlayer?.seekBack()
        }
        p?.seekBack()
    }

    fun seekForward() {
        lastUserSeekAt = android.os.SystemClock.elapsedRealtime()
        applySeekParametersForCurrentMode(player)
        if (type == STREAM && experimentalVodActive) {
            val p = player ?: return
            val edge = getExperimentalLiveEdgeMs()
            val target = (p.currentPosition + p.seekForwardIncrement).coerceAtMost(edge)
            experimentalVodUserRewound = (edge - target) > 4_500L
            markPendingSeek(target)
            p.seekTo(target)
            return
        }
        val p = player
        if (p != null && type != STREAM) {
            val dur = p.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0L }
            val rawTarget = p.currentPosition + p.seekForwardIncrement
            markPendingSeek(if (dur != null) rawTarget.coerceAtMost(dur) else rawTarget)
        }
        if (secondaryPlayer != null) {
            applySeekParametersForCurrentMode(secondaryPlayer)
            secondaryPlayer?.seekForward()
        }
        p?.seekForward()
        if (type == STREAM && !experimentalVodActive && liveTimeShiftedBehindMs > 0L) {
            val behind = getLiveLatencyMs() ?: 0L
            liveTimeShiftedBehindMs = if (behind <= 4_000L) 0L else behind
        }
    }

    private fun applySeekParametersForCurrentMode(target: ExoPlayer?) {
        val p = target ?: return
        val params = if (type == VIDEO || experimentalVodActive) {
            VOD_SEEK_PARAMETERS
        } else {
            androidx.media3.exoplayer.SeekParameters.DEFAULT
        }
        p.setSeekParameters(params)
    }

    fun seekTo(position: Long) {
        lastUserSeekAt = android.os.SystemClock.elapsedRealtime()
        applySeekParametersForCurrentMode(player)
        if (type == STREAM && experimentalVodActive) {
            val edge = getExperimentalLiveEdgeMs()
            val clamped = position.coerceIn(0L, edge)
            experimentalVodUserRewound = (edge - clamped) > 4_500L
            markPendingSeek(clamped)
            player?.seekTo(clamped)
            return
        }
        if (type != STREAM) {
            markPendingSeek(position)
        }
        if (type == VIDEO && player?.playbackState != Player.STATE_READY) {
            videoStartPosition = position
        }
        if (secondaryPlayer != null) {
            applySeekParametersForCurrentMode(secondaryPlayer)
            secondaryPlayer?.seekTo(position)
        }
        player?.seekTo(position)
        if (type == STREAM && !experimentalVodActive && liveTimeShiftedBehindMs > 0L) {
            val behind = getLiveLatencyMs() ?: 0L
            liveTimeShiftedBehindMs = if (behind <= 4_000L) 0L else behind
        }
    }

    fun seekToDefaultPosition() {
        lastUserSeekAt = android.os.SystemClock.elapsedRealtime()
        pendingSeekPosition = null
        clearLivePauseState()
        if (type == STREAM && player?.playbackParameters?.speed != 1f) {
            player?.setPlaybackSpeed(1f)
        }
        if (type == STREAM && experimentalVodActive) {
            expWasRewoundBeforePause = false
            experimentalVodUserRewound = false
            player?.seekTo(getExperimentalLiveEdgeMs())
            if (visiblePlayer?.playWhenReady == false && !localVideoOff) {
                play()
            }
            return
        }
        if (secondaryPlayer != null) {
            secondaryPlayer?.seekToDefaultPosition()
        }
        player?.seekToDefaultPosition()
        if (type == STREAM && visiblePlayer?.playWhenReady == false && !localVideoOff) {
            play()
        }
    }

    enum class LiveSyncOutcome {
        SYNCED,
        ALREADY_AT_EDGE,
        BLOCKED_BY_AD,
    }

    /**
     * Forward-only catch-up to the tightest playable live edge:
     * - Blocked during active ad breaks / Swap / Swap+ transitions.
     * - VOD Adblock: seeks strictly forward to `vodDuration - 18s` (keeps ~2 ten-second VOD segments of
     *   CDN safety margin without ever exiting VOD mode or jumping backwards).
     * - Normal HLS live: seeks strictly forward to the true published playlist/buffer tip (~1.5s safety
     *   margin instead of ExoPlayer's default -6s HLS offset) only when at least 1.5s can be gained.
     */
    fun syncToClosestLiveEdge(): LiveSyncOutcome {
        if (type != STREAM) return LiveSyncOutcome.ALREADY_AT_EDGE
        if (isAdBreakActive()) return LiveSyncOutcome.BLOCKED_BY_AD
        val wasPaused = visiblePlayer?.playWhenReady == false && !localVideoOff
        val hadNonNormalSpeed = player?.playbackParameters?.speed != 1f
        val wasTimeShifted = liveTimeShiftedBehindMs > 0L || livePausedAtElapsedMs > 0L || experimentalVodUserRewound
        if (hadNonNormalSpeed) {
            player?.setPlaybackSpeed(1f)
        }
        if (experimentalVodActive) {
            val p = player ?: return LiveSyncOutcome.ALREADY_AT_EDGE
            val dur = (p.currentManifest as? HlsManifest)?.mediaPlaylist?.durationUs?.div(1000L)?.takeIf { it > 0L }
                ?: p.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0L }
                ?: return LiveSyncOutcome.ALREADY_AT_EDGE
            val currentPos = p.currentPosition.coerceAtLeast(0L)
            val targetPos = computeForwardVodAdblockTargetMs(currentPos, dur)
            if (targetPos != null) {
                lastUserSeekAt = android.os.SystemClock.elapsedRealtime()
                pendingSeekPosition = null
                clearLivePauseState()
                expWasRewoundBeforePause = false
                experimentalVodUserRewound = false
                p.seekTo(targetPos)
                if (wasPaused) {
                    play()
                }
                return LiveSyncOutcome.SYNCED
            }
            if (wasPaused || hadNonNormalSpeed || wasTimeShifted) {
                clearLivePauseState()
                expWasRewoundBeforePause = false
                experimentalVodUserRewound = false
                if (wasPaused) {
                    play()
                }
                return LiveSyncOutcome.SYNCED
            }
            return LiveSyncOutcome.ALREADY_AT_EDGE
        }
        val p = visiblePlayer ?: return LiveSyncOutcome.ALREADY_AT_EDGE
        val timeline = p.currentTimeline
        if (timeline.isEmpty || p.currentMediaItemIndex !in 0 until timeline.windowCount) {
            return LiveSyncOutcome.ALREADY_AT_EDGE
        }
        val window = Timeline.Window()
        timeline.getWindow(p.currentMediaItemIndex, window)
        if (!window.isDynamic && !p.isCurrentMediaItemLive) {
            return LiveSyncOutcome.ALREADY_AT_EDGE
        }
        val windowDur = window.durationMs.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0L }
            ?: return LiveSyncOutcome.ALREADY_AT_EDGE
        val currentPos = p.currentPosition.coerceAtLeast(0L)
        val targetPos = computeForwardLiveHlsTargetMs(
            currentPosMs = currentPos,
            bufferedPosMs = p.bufferedPosition.coerceAtLeast(0L),
            windowDurationMs = windowDur,
            prefetchMs = prefetchDurationMs(p),
            swapPlusActive = swapPlusActiveForStream,
        )
        if (targetPos != null) {
            lastUserSeekAt = android.os.SystemClock.elapsedRealtime()
            pendingSeekPosition = null
            clearLivePauseState()
            p.seekTo(targetPos)
            if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
                p.prepare()
            }
            if (wasPaused) {
                play()
            }
            return LiveSyncOutcome.SYNCED
        }
        if (wasPaused || hadNonNormalSpeed || wasTimeShifted) {
            clearLivePauseState()
            if (wasPaused) {
                play()
            }
            return LiveSyncOutcome.SYNCED
        }
        return LiveSyncOutcome.ALREADY_AT_EDGE
    }

    fun changeVolume(volume: Float) {
        val secondaryPlayer = secondaryPlayer
        if (secondaryPlayer != null) {
            secondaryPlayer.volume = volume * TvPip.mainMix
        } else {
            player?.volume = volume * TvPip.mainMix
        }
    }

    /** The volume of the settings, with the share the small window of the TV leaves to this stream. */
    private fun userVolume() = if (com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.leaveMuted) 0f else prefs().getInt(C.PLAYER_VOLUME, 100) / 100f * TvPip.mainMix

    /** TV: the sound of the small window changed (its panel, opened or closed): the stream that is heard follows. */
    fun refreshVolume() {
        if (hidden || duckedVolume != null) {
            return
        }
        if (isSwapping) {
            secondaryPlayer?.volume = userVolume()
        } else if (!playingAds) {
            // during an ad the main player stays silent, the ad blocker gives its sound back after it
            player?.volume = userVolume()
        }
    }

    fun getPlaylistTags(mediaPlaylist: Boolean): String? {
        return if (mediaPlaylist) {
            ((secondaryPlayer ?: player)?.currentManifest as? HlsManifest)?.mediaPlaylist?.tags?.toTypedArray()
        } else {
            val player = if (videoSwapActive && secondaryPlayer != null) {
                secondaryPlayer
            } else {
                player
            }
            (player?.currentManifest as? HlsManifest)?.multivariantPlaylist?.tags?.toTypedArray()
        }?.joinToString("\n")
    }

    /**
     * The video goes to a Cast device: the local players stop as in "chat only" (no recovery, no restart, no ad blocker
     * jobs), the media session and the notification give way to the ones of the Cast SDK. The chat goes on.
     */
    override fun enterCastMode() {
        if (castActive) return
        castActive = true
        savePosition()
        clearLivePauseState()
        intentionalStopOrPause = true
        streamGeneration++
        liveRecoveryJob?.cancel()
        liveRecoveryJob = null
        experimentalVodUpgradeJob?.cancel()
        experimentalVodUpgradeJob = null
        freezeWatchJob?.cancel()
        freezeWatchJob = null
        adDelayJob?.cancel()
        adDelayJob = null
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = null
        vodSeekSaveHandler.removeCallbacks(vodSeekSaveRunnable)
        if (secondaryPlayer != null) {
            stopSecondaryPlayer(restoreMainPlayer = false)
        }
        playingAds = false
        player?.playWhenReady = false
        player?.stop()
        session?.isActive = false
        pendingNotificationJob?.cancel()
        pendingNotificationJob = null
        lastNotificationKey = null
        lastPlaybackStateKey = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        notificationManager?.cancel(NOTIFICATION_ID)
    }

    /**
     * Back from the Cast device. [resumePositionMs] null: the player was closed, nothing plays locally.
     * Otherwise a stream starts again at the live edge, a clip or a VOD at [resumePositionMs].
     */
    override fun exitCastMode(resumePositionMs: Long?) {
        if (!castActive) return
        castActive = false
        session?.isActive = true
        if (resumePositionMs == null || quality?.name == VideoQuality.CHAT_ONLY_QUALITY) {
            return
        }
        intentionalStopOrPause = false
        if (type == STREAM) {
            restartPlayer()
        } else {
            player?.let { player ->
                if (player.currentMediaItem == null) return
                player.prepare()
                player.seekTo(resumePositionMs.coerceAtLeast(0L))
                player.playWhenReady = true
            }
        }
    }

    fun restartPlayer(fromAutoRecovery: Boolean = false) {
        if (!localVideoOff) {
            clearLivePauseState()
            intentionalStopOrPause = false
            streamEnded = false
            if (!fromAutoRecovery) {
                liveRecoveryAttempt = 0
                liveRecoveryJob?.cancel()
                liveRecoveryJob = null
            }
            streamGeneration++
            experimentalVodUpgradeJob?.cancel()
            experimentalVodUpgradeJob = null
            adMainWatchJob?.cancel()
            adMainWatchJob = null
            secondaryLoadJob?.cancel()
            secondaryLoadJob = null
            videoSwapRetryJob?.cancel()
            videoSwapRetryJob = null
            adDelayJob?.cancel()
            adDelayJob = null
            playingAds = false
            backLiveFrom = 0L
            backLiveProgress = 0f
            resetAdPod()
            if (hidden) {
                hidden = false
                player?.volume = userVolume()
            }
            lifecycleScope.launch {
                if (secondaryPlayer != null) {
                    stopSecondaryPlayer()
                }
                loadStream(restart = true)
            }
        }
    }

    private fun isNetworkValidated(): Boolean {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Resilient background live-stream recovery: retries fetching a fresh Twitch access token with exponential backoff
     * when a brief Wi-Fi/CDN blip interrupts playback, stopping cleanly if Twitch confirms the streamer went offline.
     */
    private fun scheduleLiveRecovery(
        generation: Int,
        login: String?,
        initialDelayMs: Long? = null,
        checkOfflineImmediately: Boolean = false,
    ) {
        if (login.isNullOrBlank() || type != STREAM || intentionalStopOrPause || streamEnded ||
            waitingIntegrity || localVideoOff
        ) {
            return
        }
        liveRecoveryJob?.cancel()
        liveRecoveryJob = lifecycleScope.launch {
            val attempt = liveRecoveryAttempt++
            val backoffMs = initialDelayMs ?: when (attempt) {
                0 -> 2000L
                1 -> 4000L
                2 -> 8000L
                3 -> 15_000L
                else -> 25_000L
            }
            delay(backoffMs)
            var waitedOffline = 0
            while (!isNetworkValidated() && waitedOffline < 20) {
                if (!created || !started || generation != streamGeneration || channelLogin != login ||
                    type != STREAM || intentionalStopOrPause || streamEnded || localVideoOff
                ) {
                    return@launch
                }
                delay(1000L)
                waitedOffline++
            }
            if (!created || !started || generation != streamGeneration || channelLogin != login ||
                type != STREAM || intentionalStopOrPause || streamEnded || localVideoOff
            ) {
                return@launch
            }
            if (visiblePlayer?.isPlaying == true) {
                return@launch
            }
            if ((attempt >= 1 || checkOfflineImmediately) && isNetworkValidated()) {
                val stillLive = runCatching {
                    val user = xtraModule.graphQLRepository.loadQueryUsersStream(
                        networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                        headers = TwitchApiHelper.getGQLHeaders(this@ExoPlayerService),
                        ids = null,
                        logins = listOf(login),
                    ).data?.users?.firstOrNull()
                    if (user != null) user.stream != null else true
                }.getOrDefault(true)
                if (!stillLive) {
                    if (generation == streamGeneration && channelLogin == login && !streamEnded) {
                        streamEnded = true
                        player?.stop()
                        serviceListener?.toast(R.string.stream_ended, Toast.LENGTH_LONG)
                    }
                    return@launch
                }
            }
            if (!created || !started || generation != streamGeneration || channelLogin != login ||
                type != STREAM || intentionalStopOrPause || streamEnded || localVideoOff
            ) {
                return@launch
            }
            liveRecoveryJob = null
            restartPlayer(fromAutoRecovery = true)
        }
    }

    /**
     * Lightweight defensive watchdog for long-running live streams: completely inert while playback advances normally,
     * during intentional pause/stop, ad blocking, or genuine stream end; after ~5s of silent STATE_IDLE / unintended
     * pause / frozen position (or 8s of initial zero-frame buffering / 15s of mid-stream zero-progress buffering),
     * checks offline status / recovers automatically.
     */
    private fun startLiveWatchdog() {
        lifecycleScope.launch {
            var watchedGeneration = -1
            var idleOrPausedSec = 0
            var frozenReadySec = 0
            var stuckBufferingSec = 0
            var initialBufferingSec = 0
            var healthyPlaySec = 0
            var lastPos = androidx.media3.common.C.TIME_UNSET
            var lastBuffered = androidx.media3.common.C.TIME_UNSET
            var softKickUsed = false

            fun resetCounters() {
                idleOrPausedSec = 0
                frozenReadySec = 0
                stuckBufferingSec = 0
                initialBufferingSec = 0
                healthyPlaySec = 0
                lastPos = androidx.media3.common.C.TIME_UNSET
                lastBuffered = androidx.media3.common.C.TIME_UNSET
            }

            while (true) {
                if (!created || !started || type != STREAM || intentionalStopOrPause || streamEnded ||
                    localVideoOff ||
                    com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.leaveMuted
                ) {
                    resetCounters()
                    softKickUsed = false
                    delay(3000L)
                    continue
                }
                delay(1000L)
                if (!created || !started || type != STREAM || intentionalStopOrPause || streamEnded ||
                    waitingIntegrity || loadingStreamCount > 0 ||
                    localVideoOff ||
                    com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.leaveMuted ||
                    playingAds || videoSwapActive || proxyMediaPlaylist || hidden ||
                    adDelayJob?.isActive == true || secondaryLoadJob?.isActive == true ||
                    freezeWatchJob?.isActive == true || liveRecoveryJob?.isActive == true
                ) {
                    resetCounters()
                    continue
                }
                if (watchedGeneration != streamGeneration) {
                    watchedGeneration = streamGeneration
                    resetCounters()
                    softKickUsed = false
                }
                val p = player ?: run {
                    resetCounters()
                    continue
                }
                if (p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
                    resetCounters()
                    continue
                }
                if (!p.playWhenReady) {
                    frozenReadySec = 0
                    stuckBufferingSec = 0
                    initialBufferingSec = 0
                    healthyPlaySec = 0
                    idleOrPausedSec++
                    if (idleOrPausedSec >= 5) {
                        idleOrPausedSec = 0
                        if (p.currentMediaItem == null) {
                            scheduleLiveRecovery(streamGeneration, channelLogin, initialDelayMs = 500L)
                        } else {
                            val preserveRewind = (experimentalVodActive &&
                                (experimentalVodUserRewound || (getExperimentalLiveEdgeMs() - p.currentPosition) > 45_000L)) ||
                                liveTimeShiftedBehindMs > 0L
                            if (!preserveRewind) {
                                p.seekToDefaultPosition()
                            }
                            if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
                                p.prepare()
                            }
                            p.play()
                        }
                    }
                    continue
                }
                fun softKick(p: ExoPlayer) {
                    val preserveRewind = (experimentalVodActive &&
                        (experimentalVodUserRewound || (getExperimentalLiveEdgeMs() - p.currentPosition) > 45_000L)) ||
                        liveTimeShiftedBehindMs > 0L
                    if (!preserveRewind) {
                        p.seekToDefaultPosition()
                    }
                    p.prepare()
                    p.play()
                }
                when (p.playbackState) {
                    Player.STATE_IDLE -> {
                        frozenReadySec = 0
                        stuckBufferingSec = 0
                        initialBufferingSec = 0
                        healthyPlaySec = 0
                        idleOrPausedSec++
                        if (idleOrPausedSec >= 5) {
                            idleOrPausedSec = 0
                            if (!softKickUsed && p.currentMediaItem != null) {
                                softKickUsed = true
                                softKick(p)
                            } else {
                                softKickUsed = false
                                scheduleLiveRecovery(streamGeneration, channelLogin, initialDelayMs = 500L)
                            }
                        }
                    }
                    Player.STATE_READY -> {
                        idleOrPausedSec = 0
                        stuckBufferingSec = 0
                        initialBufferingSec = 0
                        val pos = p.currentPosition
                        if (p.isPlaying && pos != lastPos) {
                            frozenReadySec = 0
                            healthyPlaySec++
                            if (healthyPlaySec >= 8) {
                                softKickUsed = false
                                liveRecoveryAttempt = 0
                            }
                        } else {
                            healthyPlaySec = 0
                            frozenReadySec++
                            if (frozenReadySec >= 6) {
                                frozenReadySec = 0
                                if (!softKickUsed) {
                                    softKickUsed = true
                                    softKick(p)
                                } else {
                                    softKickUsed = false
                                    scheduleLiveRecovery(streamGeneration, channelLogin, initialDelayMs = 500L)
                                }
                            }
                        }
                        lastPos = pos
                        lastBuffered = p.bufferedPosition
                    }
                    Player.STATE_BUFFERING -> {
                        idleOrPausedSec = 0
                        frozenReadySec = 0
                        healthyPlaySec = 0
                        val pos = p.currentPosition
                        val buf = p.bufferedPosition
                        val awaitingFirstOutput = !streamPictureShown &&
                            (quality?.name != VideoQuality.AUDIO_ONLY_QUALITY || pos <= 0L)
                        if (awaitingFirstOutput) {
                            initialBufferingSec++
                            if (initialBufferingSec >= INITIAL_BUFFERING_OFFLINE_CHECK_SEC) {
                                initialBufferingSec = 0
                                stuckBufferingSec = 0
                                softKickUsed = false
                                scheduleLiveRecovery(
                                    streamGeneration,
                                    channelLogin,
                                    initialDelayMs = 250L,
                                    checkOfflineImmediately = true,
                                )
                            }
                        } else {
                            initialBufferingSec = 0
                        }
                        if (pos == lastPos && buf == lastBuffered) {
                            stuckBufferingSec++
                            if (stuckBufferingSec >= 15) {
                                stuckBufferingSec = 0
                                if (!softKickUsed) {
                                    softKickUsed = true
                                    softKick(p)
                                } else {
                                    softKickUsed = false
                                    scheduleLiveRecovery(streamGeneration, channelLogin, initialDelayMs = 500L)
                                }
                            }
                        } else {
                            stuckBufferingSec = 0
                        }
                        lastPos = pos
                        lastBuffered = buf
                    }
                    else -> resetCounters()
                }
            }
        }
    }

    fun startAudioOnly() {
        player?.let { player ->
            if (quality?.name != VideoQuality.AUDIO_ONLY_QUALITY) {
                restoreQuality = true
                previousQuality = quality
                quality = qualities?.find { it.name == VideoQuality.AUDIO_ONLY_QUALITY }
                quality?.let { quality ->
                    player.currentMediaItem?.let { mediaItem ->
                        if (prefs().getBoolean(C.PLAYER_DISABLE_BACKGROUND_VIDEO, true)) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                            }.build()
                        }
                        if (prefs().getBoolean(C.PLAYER_USE_BACKGROUND_AUDIO_TRACK, false)) {
                            quality.url?.let { url ->
                                val position = player.currentPosition
                                if (qualities?.find { it.name == VideoQuality.AUTO_QUALITY } != null) {
                                    restorePlaylist = true
                                    ignorePlaylistUpdate = true
                                }
                                setStreamMediaUri(player, mediaItem, url, position)
                            }
                        }
                    }
                }
            }
        }
    }

    fun stop(isInPIPMode: Boolean) {
        player?.let { player ->
            val isInteractive = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
            if ((!isInPIPMode && isInteractive && prefs().getBoolean(C.PLAYER_BACKGROUND_AUDIO, true))
                || (!isInPIPMode && !isInteractive && prefs().getBoolean(C.PLAYER_BACKGROUND_AUDIO_LOCKED, true))
                || (isInPIPMode && isInteractive && prefs().getBoolean(C.PLAYER_BACKGROUND_AUDIO_PIP_CLOSED, false))
                || (isInPIPMode && !isInteractive && prefs().getBoolean(C.PLAYER_BACKGROUND_AUDIO_PIP_LOCKED, true))) {
                if (player.playWhenReady && quality?.name != VideoQuality.AUDIO_ONLY_QUALITY) {
                    restoreQuality = true
                    previousQuality = quality
                    quality = qualities?.find { it.name == VideoQuality.AUDIO_ONLY_QUALITY }
                    quality?.let { quality ->
                        player.currentMediaItem?.let { mediaItem ->
                            if (prefs().getBoolean(C.PLAYER_DISABLE_BACKGROUND_VIDEO, true)) {
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
                                    setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
                                }.build()
                            }
                            if (prefs().getBoolean(C.PLAYER_USE_BACKGROUND_AUDIO_TRACK, false)) {
                                quality.url?.let { url ->
                                    val position = player.currentPosition
                                    if (qualities?.find { it.name == VideoQuality.AUTO_QUALITY } != null) {
                                        restorePlaylist = true
                                        ignorePlaylistUpdate = true
                                    }
                                    setStreamMediaUri(player, mediaItem, url, position)
                                }
                            }
                        }
                    }
                }
            } else {
                pause()
            }
        }
    }

    private var lastPlaybackStateKey: String? = null
    private var lastMetadataKey: String? = null

    private fun updatePlaybackState() {
        val activeSession = session
        (secondaryPlayer ?: player)?.let { player ->
            val showSeekbar = (!isTvDevice && showStreamNotificationSeekbar) || !player.isCurrentMediaItemLive
            val stateCode = when (player.playbackState) {
                Player.STATE_IDLE -> PlaybackState.STATE_NONE
                Player.STATE_BUFFERING -> {
                    if (Util.shouldShowPlayButton(player)) {
                        PlaybackState.STATE_PAUSED
                    } else {
                        PlaybackState.STATE_BUFFERING
                    }
                }
                Player.STATE_READY -> {
                    if (Util.shouldShowPlayButton(player)) {
                        PlaybackState.STATE_PAUSED
                    } else {
                        PlaybackState.STATE_PLAYING
                    }
                }
                Player.STATE_ENDED -> PlaybackState.STATE_STOPPED
                else -> PlaybackState.STATE_NONE
            }
            if (activeSession != null) {
                if (!showSeekbar) {
                    val pbKey = "${System.identityHashCode(activeSession)}|$stateCode|${isTvDevice && type == STREAM}"
                    if (pbKey == lastPlaybackStateKey) {
                        updateAudioFocus()
                        return
                    }
                    lastPlaybackStateKey = pbKey
                } else {
                    lastPlaybackStateKey = null
                }
                activeSession.setPlaybackState(
                    PlaybackState.Builder().apply {
                        setState(
                            stateCode,
                            if (showSeekbar) {
                                player.currentPosition
                            } else {
                                -1
                            },
                            if (player.isPlaying && showSeekbar) {
                                player.playbackParameters.speed
                            } else {
                                0f
                            }
                        )
                        setBufferedPosition(
                            if (showSeekbar) {
                                player.bufferedPosition
                            } else {
                                -1
                            }
                        )
                        setActions(
                            (PlaybackState.ACTION_STOP
                                    or PlaybackState.ACTION_PAUSE
                                    or PlaybackState.ACTION_PLAY
                                    or PlaybackState.ACTION_SET_RATING
                                    or PlaybackState.ACTION_PLAY_PAUSE
                                    or PlaybackState.ACTION_PREPARE).let {
                                if (canMediaSessionRewind(KeyEvent.KEYCODE_MEDIA_REWIND)) {
                                    it or PlaybackState.ACTION_REWIND
                                } else {
                                    it
                                }
                            }.let {
                                if (canMediaSessionFastForward(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
                                    it or PlaybackState.ACTION_FAST_FORWARD
                                } else {
                                    it
                                }
                            }.let {
                                if (showSeekbar) {
                                    it or PlaybackState.ACTION_SEEK_TO
                                } else {
                                    it
                                }.let {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        it or PlaybackState.ACTION_SET_PLAYBACK_SPEED
                                    } else {
                                        it
                                    }
                                }
                            }
                        )
                        addCustomAction(INTENT_REWIND, ContextCompat.getString(this@ExoPlayerService, R.string.rewind), androidx.media3.session.R.drawable.media3_icon_rewind)
                        if (!(isTvDevice && type == STREAM)) {
                            addCustomAction(INTENT_FAST_FORWARD, ContextCompat.getString(this@ExoPlayerService, R.string.forward), androidx.media3.session.R.drawable.media3_icon_fast_forward)
                        }
                        if (isTvDevice) {
                            setActiveQueueItemId(0L)
                        }
                    }.build()
                )
            }
        }
        updateAudioFocus()
    }

    private val isTvDevice by lazy { resources.getBoolean(R.bool.isTv) }

    private fun isMediaKeyBoundOnTv(keyCode: Int): Boolean =
        isTvDevice && (
            com.github.andreyasadchy.xtra.ui.tv.TvRemoteKeys.customShortActionForKey(this, keyCode) != null ||
                com.github.andreyasadchy.xtra.ui.tv.TvRemoteKeys.customLongActionForKey(this, keyCode) != null
            )

    private fun canMediaSessionRewind(keyCode: Int): Boolean =
        !(isTvDevice && type == STREAM && !experimentalVodActive) && !isMediaKeyBoundOnTv(keyCode)

    private fun canMediaSessionFastForward(keyCode: Int): Boolean =
        !(isTvDevice && type == STREAM) && !isMediaKeyBoundOnTv(keyCode)

    /**
     * TV: the app holds the audio focus while the stream or the video plays (or loads to play), whichever player shows it,
     * and gives it back once paused or stopped.
     */
    private fun updateAudioFocus() {
        if (!isTvDevice) {
            return
        }
        val playing = player?.let { it.playWhenReady && it.playbackState != Player.STATE_IDLE && it.playbackState != Player.STATE_ENDED } == true ||
                secondaryPlayer?.let { it.playWhenReady && it.playbackState != Player.STATE_IDLE && it.playbackState != Player.STATE_ENDED } == true
        if (playing) {
            com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.hold(this, this) { pause() }
        } else {
            com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.release(this, this)
        }
    }

    private fun resolveArtworkBitmap(): Bitmap? {
        val url = channelImage
        if (url.isNullOrBlank()) {
            loadingArtworkUri = null
            bitmapLoadJob?.cancel()
            bitmapLoadJob = null
            return null
        }
        if (url == artworkUri && cachedBitmap != null) {
            return cachedBitmap
        }
        if (url == loadingArtworkUri && bitmapLoadJob?.isActive == true) {
            return null
        }
        val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        loadingArtworkUri = url
        bitmapLoadJob?.cancel()
        bitmapLoadJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val scheme = url.toUri().scheme
                val response = if (scheme == "https" || scheme == "http") {
                    when {
                        networkLibrary == C.HTTP_ENGINE && xtraModule.httpEngine.value != null -> @SuppressLint("NewApi") {
                            val response = suspendCancellableCoroutine { continuation ->
                                val timeout = NetworkUtils.HttpEngineTimeout()
                                val request = xtraModule.httpEngine.value!!.newUrlRequestBuilder(
                                    url,
                                    xtraModule.cronetExecutor.value,
                                    NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
                                ).build()
                                timeout.start(request, continuation)
                                request.start()
                                continuation.invokeOnCancellation {
                                    request.cancel()
                                    timeout.stop()
                                }
                            }
                            if (response.info.httpStatusCode in 200..299) {
                                response.body
                            } else null
                        }
                        networkLibrary == C.CRONET && xtraModule.cronetEngine.value != null -> {
                            val response = suspendCancellableCoroutine { continuation ->
                                val timeout = NetworkUtils.CronetTimeout()
                                val request = xtraModule.cronetEngine.value!!.newUrlRequestBuilder(
                                    url,
                                    NetworkUtils.ByteArrayCronetCallback(continuation, timeout),
                                    xtraModule.cronetExecutor.value
                                ).build()
                                timeout.start(request, continuation)
                                request.start()
                                continuation.invokeOnCancellation {
                                    request.cancel()
                                    timeout.stop()
                                }
                            }
                            if (response.info.httpStatusCode in 200..299) {
                                response.body
                            } else null
                        }
                        else -> {
                            xtraModule.okHttpClient.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
                                if (response.isSuccessful) {
                                    response.body.bytes()
                                } else null
                            }
                        }
                    }
                } else {
                    FileInputStream(url).use {
                        it.readBytes()
                    }
                }
                if (response != null) {
                    val decoded = BitmapFactory.decodeByteArray(response, 0, response.size)
                    if (decoded != null) {
                        withContext(Dispatchers.Main) {
                            if (channelImage == url) {
                                artworkUri = url
                                cachedBitmap = decoded
                                loadingArtworkUri = null
                                setMetadata(decoded)
                                sendNotification(decoded)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun updateMetadata() {
        setMetadata(resolveArtworkBitmap())
    }

    private fun setMetadata(bitmap: Bitmap?) {
        val activeSession = session ?: return
        (secondaryPlayer ?: player)?.let { player ->
            val durationToReport = when {
                !player.isCurrentMediaItemLive -> player.duration
                !isTvDevice && showStreamNotificationSeekbar -> {
                    val d = player.duration
                    if (d > 0L) ((d + 500L) / 1000L) * 1000L else -1L
                }
                else -> -1L
            }
            val key = "${System.identityHashCode(activeSession)}|$title|$channelName|${bitmap?.let { System.identityHashCode(it) }}|$durationToReport|$isTvDevice"
            if (key == lastMetadataKey) {
                return
            }
            lastMetadataKey = key
            val metadata = MediaMetadata.Builder().apply {
                    putText(MediaMetadata.METADATA_KEY_TITLE, title)
                    putText(MediaMetadata.METADATA_KEY_ARTIST, channelName)
                    if (bitmap != null) {
                        putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, bitmap)
                        putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bitmap)
                    }
                    putLong(MediaMetadata.METADATA_KEY_DURATION, durationToReport)
                }.build()
            activeSession.setMetadata(metadata)
            if (isTvDevice) {
                // the item playing, as a queue of one item (as the usual players show it)
                activeSession.setQueue(listOf(MediaSession.QueueItem(metadata.description, 0L)))
            }
        }
    }

    private fun updateNotification() {
        sendNotification(resolveArtworkBitmap())
    }

    /** What the notification sent last showed: it is only sent again when something of it changed (not at every playlist). */
    private var lastNotificationKey: String? = null
    private var lastNotificationSentAt = 0L
    private var pendingNotificationJob: Job? = null

    private fun sendNotification(bitmap: Bitmap?) {
        // casting: the Cast SDK shows its own notification
        if (castActive) return
        (secondaryPlayer ?: player)?.let { player ->
            val showChronometer = !isTvDevice && !player.isCurrentMediaItemLive && player.isPlaying && player.playbackParameters.speed == 1f
            val key = listOf(
                session?.let { System.identityHashCode(it) },
                title, channelName, bitmap?.let { System.identityHashCode(it) }, Util.shouldShowPlayButton(player), showChronometer,
                // start of the time shown, to 5 s (a seek or a stall moves it)
                if (showChronometer) (System.currentTimeMillis() - player.currentPosition) / 5000 else null
            ).joinToString("|")
            if (key == lastNotificationKey) {
                return
            }
            val now = android.os.SystemClock.elapsedRealtime()
            val elapsed = now - lastNotificationSentAt
            if (lastNotificationSentAt != 0L && elapsed < NOTIFICATION_MIN_INTERVAL_MS) {
                pendingNotificationJob?.cancel()
                pendingNotificationJob = lifecycleScope.launch {
                    delay(NOTIFICATION_MIN_INTERVAL_MS - elapsed)
                    pendingNotificationJob = null
                    if (created && started) {
                        sendNotification(resolveArtworkBitmap())
                    }
                }
                return
            }
            pendingNotificationJob?.cancel()
            pendingNotificationJob = null
            lastNotificationSentAt = now
            lastNotificationKey = key
            val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, getString(R.string.notification_playback_channel_id))
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }.apply {
                setContentTitle(title)
                setContentText(channelName)
                setSmallIcon(R.drawable.notification_icon)
                if (bitmap != null) {
                    setLargeIcon(bitmap)
                }
                setGroup(GROUP_KEY)
                setVisibility(Notification.VISIBILITY_PUBLIC)
                setOngoing(false)
                setOnlyAlertOnce(true)
                if (showChronometer) {
                    setWhen(System.currentTimeMillis() - player.currentPosition)
                    setShowWhen(true)
                    setUsesChronometer(true)
                }
                setStyle(
                    Notification.MediaStyle()
                        .setMediaSession(session?.sessionToken)
                        .setShowActionsInCompactView(0, 1, 2)
                )
                setContentIntent(
                    PendingIntent.getActivity(
                        this@ExoPlayerService,
                        REQUEST_CODE_RESUME,
                        Intent(this@ExoPlayerService, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
                            action = MainActivity.INTENT_OPEN_PLAYER
                        },
                        PendingIntent.FLAG_IMMUTABLE
                    )
                )
                addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this@ExoPlayerService, androidx.media3.session.R.drawable.media3_icon_rewind),
                        ContextCompat.getString(this@ExoPlayerService, R.string.rewind),
                        PendingIntent.getService(
                            this@ExoPlayerService,
                            REQUEST_CODE_REWIND,
                            Intent(this@ExoPlayerService, ExoPlayerService::class.java).apply {
                                action = INTENT_REWIND
                            },
                            PendingIntent.FLAG_IMMUTABLE
                        )
                    ).build()
                )
                if (Util.shouldShowPlayButton(player)) {
                    addAction(
                        Notification.Action.Builder(
                            Icon.createWithResource(this@ExoPlayerService, androidx.media3.session.R.drawable.media3_icon_play),
                            ContextCompat.getString(this@ExoPlayerService, R.string.resume),
                            PendingIntent.getService(
                                this@ExoPlayerService,
                                REQUEST_CODE_PLAY_PAUSE,
                                Intent(this@ExoPlayerService, ExoPlayerService::class.java).apply {
                                    action = INTENT_PLAY_PAUSE
                                },
                                PendingIntent.FLAG_IMMUTABLE
                            )
                        ).build()
                    )
                } else {
                    addAction(
                        Notification.Action.Builder(
                            Icon.createWithResource(this@ExoPlayerService, androidx.media3.session.R.drawable.media3_icon_pause),
                            ContextCompat.getString(this@ExoPlayerService, R.string.pause),
                            PendingIntent.getService(
                                this@ExoPlayerService,
                                REQUEST_CODE_PLAY_PAUSE,
                                Intent(this@ExoPlayerService, ExoPlayerService::class.java).apply {
                                    action = INTENT_PLAY_PAUSE
                                },
                                PendingIntent.FLAG_IMMUTABLE
                            )
                        ).build()
                    )
                }
                addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this@ExoPlayerService, androidx.media3.session.R.drawable.media3_icon_fast_forward),
                        ContextCompat.getString(this@ExoPlayerService, R.string.forward),
                        PendingIntent.getService(
                            this@ExoPlayerService,
                            REQUEST_CODE_FAST_FORWARD,
                            Intent(this@ExoPlayerService, ExoPlayerService::class.java).apply {
                                action = INTENT_FAST_FORWARD
                            },
                            PendingIntent.FLAG_IMMUTABLE
                        )
                    ).build()
                )
            }.build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    fun setSleepTimer(duration: Long): Long {
        val endTime = sleepTimerEndTime
        sleepTimer?.cancel()
        sleepTimerEndTime = 0L
        if (duration > 0L) {
            sleepTimer = Timer().apply {
                schedule(duration) {
                    Handler(Looper.getMainLooper()).post {
                        if (castActive) {
                            // the sleep timer stops what plays, on the Cast device too
                            com.github.andreyasadchy.xtra.cast.CastManager.endSession(stopCasting = true)
                        }
                        intentionalStopOrPause = true
                        liveRecoveryJob?.cancel()
                        liveRecoveryJob = null
                        savePosition()
                        player?.clearMediaItems()
                        player?.playWhenReady = false
                        stopSelf()
                    }
                }
            }
            sleepTimerEndTime = System.currentTimeMillis() + duration
        }
        return endTime
    }

    fun setStopServiceTimer(start: Boolean) {
        if (start) {
            // casting: the player screen comes back to the remote, the service keeps what plays
            if (stopServiceTimer == null && player?.isPlaying == false && !castActive) {
                stopServiceTimer = Timer().apply {
                    schedule(600000) {
                        Handler(Looper.getMainLooper()).post {
                            stopSelf()
                        }
                    }
                }
            }
        } else {
            stopServiceTimer?.cancel()
            stopServiceTimer = null
        }
    }

    fun toggleDynamicsProcessing(): Boolean {
        val enabled = !(dynamicsProcessing?.enabled == true)
        prefs().edit { putBoolean(C.PLAYER_AUDIO_COMPRESSOR, enabled) }
        if (enabled) {
            if (dynamicsProcessing == null) {
                player?.audioSessionId?.takeIf { it != androidx.media3.common.C.AUDIO_SESSION_ID_UNSET }?.let {
                    reinitializeDynamicsProcessing(it)
                }
            } else {
                dynamicsProcessing?.enabled = true
            }
            if (secondaryDynamicsProcessing == null) {
                secondaryPlayer?.audioSessionId?.takeIf { it != androidx.media3.common.C.AUDIO_SESSION_ID_UNSET }?.let {
                    secondaryDynamicsProcessing = createDynamicsProcessing(it)
                }
            } else {
                secondaryDynamicsProcessing?.enabled = true
            }
        } else {
            dynamicsProcessing?.enabled = false
            secondaryDynamicsProcessing?.enabled = false
        }
        return enabled
    }

    private fun reinitializeDynamicsProcessing(audioSessionId: Int) {
        dynamicsProcessing?.release()
        dynamicsProcessing = createDynamicsProcessing(audioSessionId)
    }

    private fun createDynamicsProcessing(audioSessionId: Int): DynamicsProcessing? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && audioSessionId != androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) {
            return try {
                DynamicsProcessing(0, audioSessionId, null).apply {
                    for (channelIdx in 0 until channelCount) {
                        for (bandIdx in 0 until getMbcByChannelIndex(channelIdx).bandCount) {
                            setMbcBandByChannelIndex(
                                channelIdx,
                                bandIdx,
                                getMbcBandByChannelIndex(channelIdx, bandIdx).apply {
                                    attackTime = 0f
                                    releaseTime = 0.25f
                                    ratio = 1.6f
                                    threshold = -50f
                                    kneeWidth = 40f
                                    preGain = 0f
                                    postGain = 10f
                                }
                            )
                        }
                    }
                    enabled = true
                }
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    private fun savePosition() {
        player?.let { player ->
            if (!player.currentTracks.isEmpty) {
                val currentPosition = player.currentPosition
                if (prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                    when (type) {
                        VIDEO -> {
                            videoId?.toLongOrNull()?.let { id ->
                                xtraModule.dbWriteScope.launch {
                                    xtraModule.playerRepository.saveVideoPosition(VideoPosition(id, currentPosition))
                                }
                                saveTvResume(id, currentPosition)
                                com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.pushPositionAsync(
                                    context = this,
                                    xtraModule = xtraModule,
                                    videoId = videoId,
                                    positionMs = currentPosition,
                                    force = true,
                                )
                            }
                        }
                        OFFLINE_VIDEO -> {
                            offlineVideoId?.let { id ->
                                xtraModule.dbWriteScope.launch {
                                    xtraModule.offlineVideosRepository.updatePosition(id, currentPosition)
                                }
                            }
                        }
                    }
                }
                cancelPendingStateSave()
                xtraModule.dbWriteScope.launch {
                    xtraModule.playerRepository.deletePlaybackStates()
                }
            }
        }
    }

    /** TV: the "Continue watching" row of the home, kept up to date while the video plays and when it stops. */
    private fun saveTvResume(id: Long, position: Long) {
        com.github.andreyasadchy.xtra.ui.tv.TvResumeHistory.save(
            this,
            com.github.andreyasadchy.xtra.ui.tv.TvResumeHistory.Item(
                id = id.toString(),
                title = title,
                channelId = channelId,
                channelLogin = channelLogin,
                channelName = channelName,
                channelImage = channelImage,
                gameId = gameId,
                gameName = gameName,
                thumbnail = thumbnail,
                createdAt = createdAt,
                durationSeconds = durationSeconds ?: player?.duration?.takeIf { duration -> duration > 0 }?.div(1000)?.toInt(),
                positionMs = position,
                type = videoType,
            )
        )
    }

    private fun updateSavedPosition(forceSync: Boolean = false) {
        player?.let { player ->
            if (!player.currentTracks.isEmpty) {
                val currentPosition = player.currentPosition
                val isPaused = !player.playWhenReady
                val savedPosition = lastSavedPosition
                if (forceSync || savedPosition == null || currentPosition - savedPosition !in 0..2000) {
                    lastSavedPosition = currentPosition
                    if (prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                        when (type) {
                            VIDEO -> {
                                videoId?.toLongOrNull()?.let { id ->
                                    xtraModule.dbWriteScope.launch {
                                        xtraModule.playerRepository.saveVideoPosition(VideoPosition(id, currentPosition))
                                    }
                                    saveTvResume(id, currentPosition)
                                    com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.onExplicitVodOpened(this, id.toString())
                                    com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.pushPositionAsync(
                                        context = this,
                                        xtraModule = xtraModule,
                                        videoId = videoId,
                                        positionMs = currentPosition,
                                        force = forceSync || isPaused,
                                    )
                                }
                            }
                            OFFLINE_VIDEO -> {
                                offlineVideoId?.let { id ->
                                    xtraModule.dbWriteScope.launch {
                                        xtraModule.offlineVideosRepository.updatePosition(id, currentPosition)
                                    }
                                }
                            }
                        }
                    }
                    if (!(isTvDevice && type == STREAM && prefs().getString(C.TV_KEEP_SOUND_ON_LEAVE, "never") == "never")) {
                        enqueuePlaybackStateSave(currentPosition, isPaused)
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            INTENT_REWIND -> seekBack()
            INTENT_PLAY_PAUSE -> togglePause()
            INTENT_FAST_FORWARD -> if (!(isTvDevice && type == STREAM)) seekForward()
            INTENT_START -> create(restorePauseState = true)
            Intent.ACTION_MEDIA_BUTTON -> create(restorePauseState = false)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return ServiceBinder()
    }

    inner class ServiceBinder : Binder() {
        fun getService() = this@ExoPlayerService
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        intentionalStopOrPause = true
        liveRecoveryJob?.cancel()
        liveRecoveryJob = null
        experimentalVodUpgradeJob?.cancel()
        experimentalVodUpgradeJob = null
        savePosition()
        player?.playWhenReady = false
        secondaryPlayer?.playWhenReady = false
        stopSelf()
    }

    /** Synchronously releases all hardware decoders and resets service state when closing before a new playback session. */
    fun releaseNow() {
        streamGeneration++
        cancelPendingStateSave()
        clearLivePauseState()
        activeDvrResume = null
        dvrInitialSeekPending = false
        lastUserSeekAt = 0L
        intentionalStopOrPause = true
        streamEnded = false
        liveRecoveryAttempt = 0
        waitingIntegrity = false
        liveRecoveryJob?.cancel()
        liveRecoveryJob = null
        experimentalVodUpgradeJob?.cancel()
        experimentalVodUpgradeJob = null
        experimentalVodActive = false
        experimentalVodUserRewound = false
        experimentalFallback = ExperimentalFallback.NONE
        clearExperimentalBadgeNotice()
        experimentalVodCreatedAtMs = null
        experimentalVodBaseDir = null
        freezeWatchJob?.cancel()
        freezeWatchJob = null
        adMainWatchJob?.cancel()
        adMainWatchJob = null
        secondaryLoadJob?.cancel()
        secondaryLoadJob = null
        videoSwapRetryJob?.cancel()
        videoSwapRetryJob = null
        adDelayJob?.cancel()
        adDelayJob = null
        secondaryPlayerTimerJob?.cancel()
        secondaryPlayerTimerJob = null
        bitmapLoadJob?.cancel()
        bitmapLoadJob = null
        loadingArtworkUri = null
        artworkUri = null
        cachedBitmap = null
        lastPlaybackStateKey = null
        lastMetadataKey = null
        lastNotificationKey = null
        lastNotificationSentAt = 0L
        pendingNotificationJob?.cancel()
        pendingNotificationJob = null
        savePositionTimer?.cancel()
        savePositionTimer = null
        vodSeekSaveHandler.removeCallbacks(vodSeekSaveRunnable)
        stopServiceTimer?.cancel()
        stopServiceTimer = null
        com.github.andreyasadchy.xtra.ui.tv.TvPlaybackSignals.release(this, this)
        runCatching { dynamicsProcessing?.release() }
        dynamicsProcessing = null
        runCatching { secondaryDynamicsProcessing?.release() }
        secondaryDynamicsProcessing = null
        player?.release()
        player = null
        secondaryPlayer?.release()
        secondaryPlayer = null
        session?.release()
        session = null
        notificationManager?.cancel(NOTIFICATION_ID)
        castActive = false
        created = false
        started = false
        loaded = false
        playingAds = false
        videoSwapActive = false
        proxyMediaPlaylist = false
        mainPlayerProxiesMediaPlaylist = false
        hidden = false
        fallbackH264ForStream = false
        swapPlusForceH264ForStream = false
        swapPlusEmbedFallbackToSite = false
        shadowAdActive = false
        swapPlusActiveForStream = false
        com.github.andreyasadchy.xtra.ui.tv.TvVodAudioRecovery.clearActiveState()
        com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.stopAll()
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
        releaseNow()
    }

    class CustomHlsPlaylistParserFactory(
        private val preserveUnmutedSegments: Boolean = false,
    ): HlsPlaylistParserFactory {
        override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> {
            return HlsPlaylistParser(preserveUnmutedSegments)
        }

        override fun createPlaylistParser(multivariantPlaylist: HlsMultivariantPlaylist, previousMediaPlaylist: HlsMediaPlaylist?): ParsingLoadable.Parser<HlsPlaylist> {
            return HlsPlaylistParser(multivariantPlaylist, previousMediaPlaylist, preserveUnmutedSegments)
        }
    }

    companion object {
        @Volatile
        internal var activeInstance: ExoPlayerService? = null

        /**
         * Synchronously releases and stops any running ExoPlayerService instance when the TV app leaves
         * the foreground with "Keep sound on leave = Never".
         */
        fun stopActivePlaybackFromAppLeave(context: android.content.Context) {
            val instance = activeInstance
            if (instance != null) {
                runCatching {
                    instance.savePosition()
                    instance.releaseNow()
                    instance.stopSelf()
                }
            }
            runCatching {
                context.stopService(Intent(context, ExoPlayerService::class.java))
            }
        }

        internal data class AdDateRangeWindow(val startUs: Long, val endUs: Long?)

        private val KNOWN_AD_BRANDS = setOf(
            "amazon", "adform", "dcm", "doubleclick", "freewheel", "innovid",
            "extremereach", "sizmek", "twitch", "google", "spotx", "magnite",
            "pubmatic", "xandr", "springserve", "flashtalking", "jivox", "celtra", "vast",
        )

        /**
         * Classifies an HLS segment as ad vs live content for classic Swap / Proxy ad blocking,
         * matching stitched segment URLs, open or bounded ad DATERANGEs, and Twitch ad #EXTINF titles.
         */
        internal fun isAdSegmentMeta(
            segmentTitle: String?,
            segmentUrl: String?,
            segmentStartTimeUs: Long,
            adRanges: List<AdDateRangeWindow>,
        ): Boolean {
            val url = segmentUrl?.lowercase().orEmpty()
            if (url.contains("/stitched/") || url.contains("stitched-ad") || url.contains("twitch-stitched-ad")) {
                return true
            }
            val rawTitle = segmentTitle?.trim().orEmpty()
            val isExplicitLiveTitle = rawTitle.equals("live", ignoreCase = true)
            if (rawTitle.isNotEmpty() && !isExplicitLiveTitle) {
                val prefix = rawTitle.substringBefore('|').trim().lowercase()
                if (prefix in KNOWN_AD_BRANDS ||
                    (rawTitle.contains('|') && !prefix.startsWith("live")) ||
                    rawTitle.contains("stitched", ignoreCase = true) ||
                    rawTitle.contains("commercial", ignoreCase = true) ||
                    rawTitle.contains("preroll", ignoreCase = true) ||
                    rawTitle.contains("midroll", ignoreCase = true)
                ) {
                    return true
                }
            }
            for (range in adRanges) {
                val endUs = range.endUs
                if (endUs != null) {
                    if (segmentStartTimeUs in range.startUs..<endUs) return true
                } else if (!isExplicitLiveTitle && segmentStartTimeUs >= range.startUs) {
                    return true
                }
            }
            return false
        }

        /**
         * Resolves which playlist segment [currentPositionMs] is playing in, using epoch timestamps when
         * `EXT-X-PROGRAM-DATE-TIME` and `windowStartTimeMs` are available so buffered ad segments that
         * have already slid off the playlist return `-1` instead of falsely matching `segments.lastIndex`.
         */
        internal fun resolveCurrentSegmentIndex(
            segmentRelativeStartUs: List<Long>,
            playlistStartTimeUs: Long,
            hasProgramDateTime: Boolean,
            windowStartTimeMs: Long,
            currentPositionMs: Long,
        ): Int {
            if (segmentRelativeStartUs.isEmpty()) return -1
            if (hasProgramDateTime &&
                windowStartTimeMs != androidx.media3.common.C.TIME_UNSET &&
                playlistStartTimeUs > 0L
            ) {
                val posEpochUs = (windowStartTimeMs + currentPositionMs) * 1000L
                return segmentRelativeStartUs.indexOfLast { relStartUs ->
                    playlistStartTimeUs + relStartUs <= posEpochUs
                }
            }
            val posUs = currentPositionMs * 1000L
            return segmentRelativeStartUs.indexOfLast { it <= posUs }
        }

        /** Parses user-configured custom live speed bounds (`min`, `max`), returning `null` for unset/empty values. */
        internal fun resolveConfiguredLiveSpeedBounds(
            context: android.content.Context,
            allowCustomLiveSpeed: Boolean = true,
        ): Pair<Float?, Float?> {
            if (!allowCustomLiveSpeed) return null to null
            val prefs = context.prefs()
            val rawMin = prefs.getString(C.PLAYER_LIVE_MIN_SPEED, "")?.trim()?.toFloatOrNull()
                ?.takeIf { it.isFinite() && it > 0f }
                ?.coerceIn(0.01f, 10f)
            val rawMax = prefs.getString(C.PLAYER_LIVE_MAX_SPEED, "")?.trim()?.toFloatOrNull()
                ?.takeIf { it.isFinite() && it > 0f }
                ?.coerceIn(0.01f, 10f)
            val safeMin = when {
                rawMin != null -> rawMin
                rawMax != null && rawMax < 0.97f -> rawMax
                else -> null
            }
            val safeMax = when {
                rawMax != null -> if (safeMin != null) rawMax.coerceAtLeast(safeMin) else rawMax
                safeMin != null && safeMin > 1.02f -> safeMin
                else -> null
            }
            return safeMin to safeMax
        }

        /** Builds the live playback configuration from the user's preferences (shared by main player and PiP). */
        fun buildLiveConfiguration(
            context: android.content.Context,
            swapPlusActiveOverride: Boolean? = null,
            allowCustomLiveSpeed: Boolean = true,
        ): MediaItem.LiveConfiguration =
            MediaItem.LiveConfiguration.Builder().apply {
                val prefs = context.prefs()
                val (safeMin, safeMax) = resolveConfiguredLiveSpeedBounds(context, allowCustomLiveSpeed)
                safeMin?.let { setMinPlaybackSpeed(it) }
                safeMax?.let { setMaxPlaybackSpeed(it) }
                val rawTargetOffset = prefs.getString(C.PLAYER_LIVE_TARGET_OFFSET, "2000")?.trim()?.toLongOrNull()
                val swapPlusActive = swapPlusActiveOverride
                    ?: com.github.andreyasadchy.xtra.ui.tv.TvExperimentalAdblock.isSwapPlusEnabled(context)
                val preset = com.github.andreyasadchy.xtra.util.BufferPresets.resolvePreset(prefs)
                val (targetOffsetMs, maxOffsetMs) = resolveLiveConfigOffsetsMs(
                    rawTargetOffsetMs = rawTargetOffset,
                    preset = preset,
                    swapPlusActive = swapPlusActive,
                    maxSpeed = safeMax,
                )
                targetOffsetMs?.let { setTargetOffsetMs(it) }
                maxOffsetMs?.let { setMaxOffsetMs(it) }
            }.build()

        /**
         * Returns true when live playback must stay at steady 1.0x without automatic catch-up or slowdown:
         * on the secondary Swap backup player (`isSecondary`) or during an active ad break (Swap / Swap+).
         */
        internal fun shouldForceNormalLiveSpeed(
            isSecondary: Boolean,
            isAdBreakActive: Boolean,
        ): Boolean = isSecondary || isAdBreakActive

        /**
         * Resolves `(targetOffsetMs, maxOffsetMs)` for Media3 `LiveConfiguration`.
         * Default and Stability presets (no custom catch-up speed > 1.0x) leave `maxOffsetMs = null` (unchanged).
         * When a user explicitly enables custom catch-up speed (> 1.0x), sets `maxOffsetMs = targetOffsetMs` so
         * Media3's smoothed min-offset heuristic cannot silently drift the internal target to 5-6s on Twitch's
         * 2-second HLS segments; when Swap+ is active, ensures at least 3000 ms for midroll splice headroom.
         */
        internal fun resolveLiveConfigOffsetsMs(
            rawTargetOffsetMs: Long?,
            preset: String,
            swapPlusActive: Boolean,
            maxSpeed: Float?,
        ): Pair<Long?, Long?> {
            val catchUpConfigured = maxSpeed != null && maxSpeed > 1.0f
            val baseOffset = rawTargetOffsetMs?.let {
                com.github.andreyasadchy.xtra.util.BufferPresets.effectiveLiveTargetOffsetMs(it, preset, swapPlusActive)
            } ?: if (swapPlusActive && preset == com.github.andreyasadchy.xtra.util.BufferPresets.PRESET_DEFAULT) {
                com.github.andreyasadchy.xtra.util.BufferPresets.SWAP_PLUS_DEFAULT_TARGET_OFFSET_MS
            } else {
                null
            }
            if (!catchUpConfigured) {
                return baseOffset to null
            }
            val targetForCatchUp = if (swapPlusActive) {
                (baseOffset ?: com.github.andreyasadchy.xtra.util.BufferPresets.SWAP_PLUS_DEFAULT_TARGET_OFFSET_MS)
                    .coerceAtLeast(com.github.andreyasadchy.xtra.util.BufferPresets.SWAP_PLUS_DEFAULT_TARGET_OFFSET_MS)
            } else {
                baseOffset
            }
            return targetForCatchUp to targetForCatchUp
        }

        /**
         * Prevents Media3's internal `setTargetLiveOffsetOverrideUs` (e.g. on playlist discontinuity or live-edge
         * resync seek) from bypassing `maxOffsetMs` when custom catch-up is active and the user is not paused/time-shifted.
         * Always a no-op when `maxTargetOffsetUs == TIME_UNSET` (Default/Stability presets) or VOD Adblock is active.
         */
        internal fun sanitizeLiveOffsetOverrideUs(
            liveOffsetUs: Long,
            maxTargetOffsetUs: Long,
            isTimeShifted: Boolean,
            isExperimentalVod: Boolean,
        ): Long {
            if (liveOffsetUs == androidx.media3.common.C.TIME_UNSET ||
                maxTargetOffsetUs == androidx.media3.common.C.TIME_UNSET ||
                isTimeShifted ||
                isExperimentalVod
            ) {
                return liveOffsetUs
            }
            return if (liveOffsetUs > maxTargetOffsetUs) {
                androidx.media3.common.C.TIME_UNSET
            } else {
                liveOffsetUs
            }
        }

        const val DEFAULT_STARTUP_PLAYBACK_BUFFER_MS = 1_500
        const val LIVE_AUTO_SPEED_MIN_FLOOR_MS = 1_000L
        const val LIVE_AUTO_SPEED_DEFAULT_FLOOR_MS = 2_000L
        const val LIVE_BUFFER_CATCHUP_HYSTERESIS_US = 400_000L
        const val LIVE_BUFFER_REBUILD_HYSTERESIS_US = 600_000L
        const val LIVE_BUFFER_TROUGH_WINDOW_MS = 3_000L
        const val LIVE_BUFFER_TROUGH_WARMUP_MS = 2_500L
        const val LIVE_BUFFER_TROUGH_BUCKET_MS = 200L
        const val LIVE_BUFFER_TROUGH_GAP_RESET_MS = 1_500L

        // VOD Adblock streams grow in discrete 10-second Twitch DVR chunks: keep an 18s safety floor,
        // track the lowest buffer over 12s (11s warm-up before accelerating), and hold a wide 14s..21s calm zone.
        const val VOD_ADBLOCK_BUFFER_FLOOR_MS = 18_000L
        const val VOD_ADBLOCK_CATCHUP_HYSTERESIS_US = 3_000_000L
        const val VOD_ADBLOCK_REBUILD_HYSTERESIS_US = 4_000_000L
        const val VOD_ADBLOCK_TROUGH_WINDOW_MS = 12_000L
        const val VOD_ADBLOCK_TROUGH_WARMUP_MS = 11_000L
        const val VOD_ADBLOCK_TROUGH_BUCKET_MS = 500L

        internal fun resolveStartupPlaybackBufferMs(rawPlaybackMs: Int?): Int =
            (rawPlaybackMs?.let { if (it == 2000) DEFAULT_STARTUP_PLAYBACK_BUFFER_MS else it }
                ?: DEFAULT_STARTUP_PLAYBACK_BUFFER_MS)
                .coerceAtLeast(0)

        /**
         * Zero-allocation rolling minimum buffer tracker over a sliding window (default 3.0s).
         *
         * Streams delivered in discrete 2s HLS chunks (such as Swap+ spliced playlists or non-low-latency streams)
         * naturally sawtooth by ~2s on every segment arrival. Evaluating live catch-up against the observed
         * 3-second trough instead of the instantaneous peak prevents acceleration (> 1.0x) from falsely firing
         * on +2s segment arrivals and draining the real trough down to 0s, while still reacting immediately to
         * sudden low-buffer drops.
         */
        internal class LiveBufferTroughTracker(
            private val windowMs: Long = LIVE_BUFFER_TROUGH_WINDOW_MS,
            private val warmupMs: Long = LIVE_BUFFER_TROUGH_WARMUP_MS,
            private val bucketMs: Long = LIVE_BUFFER_TROUGH_BUCKET_MS,
        ) {
            private val bucketSpan: Int = ((windowMs + bucketMs - 1L) / bucketMs).toInt().coerceAtLeast(1)
            private val ringSize: Int = bucketSpan + 1
            private val bucketIds = LongArray(ringSize) { Long.MIN_VALUE }
            private val bucketMins = LongArray(ringSize) { Long.MAX_VALUE }
            private var firstSampleAtMs: Long = Long.MIN_VALUE
            private var lastSampleAtMs: Long = Long.MIN_VALUE

            var currentTroughUs: Long = androidx.media3.common.C.TIME_UNSET
                private set

            var isWarmedUp: Boolean = false
                private set

            fun reset() {
                bucketIds.fill(Long.MIN_VALUE)
                bucketMins.fill(Long.MAX_VALUE)
                firstSampleAtMs = Long.MIN_VALUE
                lastSampleAtMs = Long.MIN_VALUE
                currentTroughUs = androidx.media3.common.C.TIME_UNSET
                isWarmedUp = false
            }

            fun record(nowMs: Long, bufferedDurationUs: Long) {
                if (bufferedDurationUs == androidx.media3.common.C.TIME_UNSET) {
                    currentTroughUs = androidx.media3.common.C.TIME_UNSET
                    isWarmedUp = false
                    return
                }
                val safeBufferedUs = bufferedDurationUs.coerceAtLeast(0L)
                val safeNowMs = nowMs.coerceAtLeast(0L)
                if (lastSampleAtMs != Long.MIN_VALUE &&
                    (safeNowMs < lastSampleAtMs || safeNowMs - lastSampleAtMs > LIVE_BUFFER_TROUGH_GAP_RESET_MS)
                ) {
                    reset()
                }
                if (firstSampleAtMs == Long.MIN_VALUE) {
                    firstSampleAtMs = safeNowMs
                }
                lastSampleAtMs = safeNowMs

                val currentBucketId = safeNowMs / bucketMs
                val slot = (currentBucketId % ringSize).toInt()
                if (bucketIds[slot] != currentBucketId) {
                    bucketIds[slot] = currentBucketId
                    bucketMins[slot] = safeBufferedUs
                } else if (safeBufferedUs < bucketMins[slot]) {
                    bucketMins[slot] = safeBufferedUs
                }

                val minValidBucketId = currentBucketId - bucketSpan
                var minUs = safeBufferedUs
                for (i in 0 until ringSize) {
                    val id = bucketIds[i]
                    if (id >= minValidBucketId && id <= currentBucketId) {
                        val value = bucketMins[i]
                        if (value < minUs) {
                            minUs = value
                        }
                    }
                }
                currentTroughUs = minUs
                isWarmedUp = (safeNowMs - firstSampleAtMs) >= warmupMs
            }
        }

        internal data class BufferDrivenLiveSpeedResult(
            val speed: Float,
            val catchingUp: Boolean,
            val guarded: Boolean,
            val rebuilding: Boolean = false,
        )

        /**
         * Computes deterministic live catch-up & low-buffer rebuild speed directly from real buffered duration
         * (tracked as a rolling trough), immune to Android TV box clock skew, Twitch HLS
         * `EXT-X-PROGRAM-DATE-TIME` drift, and discrete segment sawtooth spikes (2s live or 10s VOD Adblock).
         *
         * Only used when the user explicitly configured a custom live max speed (> 1.0x) and/or min speed (< 1.0x),
         * outside pause/time-shift, outside manual VOD Adblock rewind, and outside active Swap/Swap+ ad breaks.
         *
         * Keeps a calm zone (`[floor - rebuildHysteresis .. floor + catchUpHysteresis)`) at steady `1.0x` so
         * minSpeed rebuild and maxSpeed catch-up can never yo-yo into each other.
         */
        internal fun computeBufferDrivenLiveSpeed(
            bufferedDurationUs: Long,
            floorUs: Long,
            maxSpeed: Float,
            wasCatchingUp: Boolean,
            minSpeed: Float = 1.0f,
            wasRebuilding: Boolean = false,
            allowCatchUp: Boolean = true,
            catchUpHysteresisUs: Long = LIVE_BUFFER_CATCHUP_HYSTERESIS_US,
            rebuildHysteresisUs: Long = LIVE_BUFFER_REBUILD_HYSTERESIS_US,
        ): BufferDrivenLiveSpeedResult {
            val hasMax = maxSpeed > 1.0f
            val hasMin = minSpeed > 0f && minSpeed < 1.0f
            if ((!hasMax && !hasMin) || bufferedDurationUs == androidx.media3.common.C.TIME_UNSET) {
                return BufferDrivenLiveSpeedResult(speed = 1.0f, catchingUp = false, guarded = false, rebuilding = false)
            }
            val safeFloorUs = floorUs.coerceAtLeast(LIVE_AUTO_SPEED_MIN_FLOOR_MS * 1_000L)
            if (hasMin) {
                val rebuildTriggerUs = (safeFloorUs - rebuildHysteresisUs.coerceAtLeast(0L)).coerceAtLeast(400_000L)
                val shouldRebuild = if (wasRebuilding) {
                    bufferedDurationUs < safeFloorUs
                } else {
                    bufferedDurationUs < rebuildTriggerUs
                }
                if (shouldRebuild) {
                    return BufferDrivenLiveSpeedResult(
                        speed = minSpeed,
                        catchingUp = false,
                        guarded = false,
                        rebuilding = true,
                    )
                }
            }
            if (bufferedDurationUs < safeFloorUs) {
                return BufferDrivenLiveSpeedResult(
                    speed = 1.0f,
                    catchingUp = false,
                    guarded = hasMax,
                    rebuilding = false,
                )
            }
            if (!hasMax || !allowCatchUp) {
                return BufferDrivenLiveSpeedResult(speed = 1.0f, catchingUp = false, guarded = false, rebuilding = false)
            }
            val resumeThresholdUs = safeFloorUs + catchUpHysteresisUs.coerceAtLeast(0L)
            val shouldCatchUp = if (wasCatchingUp) {
                bufferedDurationUs > safeFloorUs
            } else {
                bufferedDurationUs >= resumeThresholdUs
            }
            return if (shouldCatchUp) {
                BufferDrivenLiveSpeedResult(speed = maxSpeed, catchingUp = true, guarded = false, rebuilding = false)
            } else {
                BufferDrivenLiveSpeedResult(speed = 1.0f, catchingUp = false, guarded = false, rebuilding = false)
            }
        }

        const val AUX_VOD_RAM_REBUILD_TRIGGER_US = 1_400_000L
        const val AUX_VOD_RAM_REBUILD_EXIT_US = 2_000_000L
        const val AUX_VOD_RAM_CATCHUP_MIN_US = 2_500_000L

        internal data class AuxiliaryVodLiveSpeedResult(
            val speed: Float,
            val catchingUp: Boolean,
            val vodRebuilding: Boolean,
            val ramRebuilding: Boolean,
        )

        /**
         * Computes live speed for PiP / MultiStream VOD Adblock streams whose RAM buffer is intentionally capped
         * around 14-15s (below the 18s VOD edge safety floor). Uses the 12s rolling trough of `liveOffsetUs`
         * (true distance to the VOD end) for the 18s floor / 14s..21s calm zone, while independently guarding
         * the capped RAM buffer against slow-network stalls.
         */
        internal fun computeAuxiliaryVodLiveSpeed(
            vodEdgeTroughUs: Long,
            ramBufferedDurationUs: Long,
            maxSpeed: Float,
            wasCatchingUp: Boolean,
            minSpeed: Float = 1.0f,
            wasVodRebuilding: Boolean = false,
            wasRamRebuilding: Boolean = false,
            allowCatchUp: Boolean = true,
        ): AuxiliaryVodLiveSpeedResult {
            val hasMax = maxSpeed > 1.0f
            val hasMin = minSpeed > 0f && minSpeed < 1.0f
            if (!hasMax && !hasMin) {
                return AuxiliaryVodLiveSpeedResult(
                    speed = 1.0f,
                    catchingUp = false,
                    vodRebuilding = false,
                    ramRebuilding = false,
                )
            }
            if (hasMin && ramBufferedDurationUs != androidx.media3.common.C.TIME_UNSET) {
                val shouldRebuildRam = if (wasRamRebuilding) {
                    ramBufferedDurationUs < AUX_VOD_RAM_REBUILD_EXIT_US
                } else {
                    ramBufferedDurationUs < AUX_VOD_RAM_REBUILD_TRIGGER_US
                }
                if (shouldRebuildRam) {
                    return AuxiliaryVodLiveSpeedResult(
                        speed = minSpeed,
                        catchingUp = false,
                        vodRebuilding = false,
                        ramRebuilding = true,
                    )
                }
            }
            val ramAllowsCatchUp = ramBufferedDurationUs == androidx.media3.common.C.TIME_UNSET ||
                ramBufferedDurationUs >= AUX_VOD_RAM_CATCHUP_MIN_US
            val vodResult = computeBufferDrivenLiveSpeed(
                bufferedDurationUs = vodEdgeTroughUs,
                floorUs = VOD_ADBLOCK_BUFFER_FLOOR_MS * 1_000L,
                maxSpeed = maxSpeed,
                wasCatchingUp = wasCatchingUp,
                minSpeed = minSpeed,
                wasRebuilding = wasVodRebuilding,
                allowCatchUp = allowCatchUp && ramAllowsCatchUp,
                catchUpHysteresisUs = VOD_ADBLOCK_CATCHUP_HYSTERESIS_US,
                rebuildHysteresisUs = VOD_ADBLOCK_REBUILD_HYSTERESIS_US,
            )
            return AuxiliaryVodLiveSpeedResult(
                speed = vodResult.speed,
                catchingUp = vodResult.catchingUp,
                vodRebuilding = vodResult.rebuilding,
                ramRebuilding = false,
            )
        }

        /**
         * Shared safe live speed controller for auxiliary TV players (PiP and MultiStream).
         *
         * Strictly returns steady `1.0x` on Default / Stability presets (no custom live speeds configured)
         * and during ad-backup playback, so default users experience zero behavior or performance change.
         */
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun createAuxiliaryLivePlaybackSpeedControl(
            context: android.content.Context,
            isExperimentalVod: () -> Boolean,
            isAdBreakActive: () -> Boolean = { false },
        ): LivePlaybackSpeedControl {
            val appCtx = context.applicationContext
            val delegate = DefaultLivePlaybackSpeedControl.Builder().build()
            var cachedPlaybackFloorMs: Long? = appCtx.prefs()
                .getString(C.PLAYER_BUFFER_PLAYBACK, "2000")?.trim()?.toLongOrNull()
            var configuredCustomMinSpeed = 1.0f
            var configuredCustomMaxSpeed = 1.0f
            var configuredMaxTargetOffsetUs = androidx.media3.common.C.TIME_UNSET
            var bufferCatchUpActive = false
            var bufferRebuildActive = false
            var ramRebuildActive = false
            val liveTroughTracker = LiveBufferTroughTracker()
            val vodTroughTracker = LiveBufferTroughTracker(
                windowMs = VOD_ADBLOCK_TROUGH_WINDOW_MS,
                warmupMs = VOD_ADBLOCK_TROUGH_WARMUP_MS,
                bucketMs = VOD_ADBLOCK_TROUGH_BUCKET_MS,
            )
            return object : LivePlaybackSpeedControl {
                override fun setLiveConfiguration(liveConfiguration: MediaItem.LiveConfiguration) {
                    cachedPlaybackFloorMs = appCtx.prefs()
                        .getString(C.PLAYER_BUFFER_PLAYBACK, "2000")?.trim()?.toLongOrNull()
                    val rawMin = liveConfiguration.minPlaybackSpeed
                    configuredCustomMinSpeed = if (rawMin != androidx.media3.common.C.RATE_UNSET && rawMin > 0f && rawMin < 1.0f) {
                        rawMin
                    } else {
                        1.0f
                    }
                    val rawMax = liveConfiguration.maxPlaybackSpeed
                    configuredCustomMaxSpeed = if (rawMax != androidx.media3.common.C.RATE_UNSET && rawMax > 1.0f) {
                        rawMax
                    } else {
                        1.0f
                    }
                    configuredMaxTargetOffsetUs = if (configuredCustomMaxSpeed > 1.0f && liveConfiguration.maxOffsetMs != androidx.media3.common.C.TIME_UNSET) {
                        liveConfiguration.maxOffsetMs * 1_000L
                    } else {
                        androidx.media3.common.C.TIME_UNSET
                    }
                    bufferCatchUpActive = false
                    bufferRebuildActive = false
                    ramRebuildActive = false
                    liveTroughTracker.reset()
                    vodTroughTracker.reset()
                    delegate.setLiveConfiguration(liveConfiguration)
                }

                override fun setTargetLiveOffsetOverrideUs(liveOffsetUs: Long) {
                    val sanitized = sanitizeLiveOffsetOverrideUs(
                        liveOffsetUs = liveOffsetUs,
                        maxTargetOffsetUs = configuredMaxTargetOffsetUs,
                        isTimeShifted = false,
                        isExperimentalVod = isExperimentalVod(),
                    )
                    delegate.setTargetLiveOffsetOverrideUs(sanitized)
                }

                override fun notifyRebuffer() {
                    delegate.notifyRebuffer()
                }

                override fun getAdjustedPlaybackSpeed(liveOffsetUs: Long, bufferedDurationUs: Long): Float {
                    if (configuredCustomMaxSpeed <= 1.0f && configuredCustomMinSpeed >= 1.0f) {
                        return 1.0f
                    }
                    if (isAdBreakActive()) {
                        bufferCatchUpActive = false
                        bufferRebuildActive = false
                        ramRebuildActive = false
                        liveTroughTracker.reset()
                        vodTroughTracker.reset()
                        return 1.0f
                    }
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    if (isExperimentalVod()) {
                        liveTroughTracker.reset()
                        vodTroughTracker.record(nowMs, liveOffsetUs)
                        val result = computeAuxiliaryVodLiveSpeed(
                            vodEdgeTroughUs = vodTroughTracker.currentTroughUs,
                            ramBufferedDurationUs = bufferedDurationUs,
                            maxSpeed = configuredCustomMaxSpeed,
                            wasCatchingUp = bufferCatchUpActive,
                            minSpeed = configuredCustomMinSpeed,
                            wasVodRebuilding = bufferRebuildActive,
                            wasRamRebuilding = ramRebuildActive,
                            allowCatchUp = vodTroughTracker.isWarmedUp,
                        )
                        bufferCatchUpActive = result.catchingUp
                        bufferRebuildActive = result.vodRebuilding
                        ramRebuildActive = result.ramRebuilding
                        return result.speed
                    }
                    vodTroughTracker.reset()
                    ramRebuildActive = false
                    val minSafeBufferUs = resolveLiveAutoSpeedMinBufferUs(
                        playbackMs = cachedPlaybackFloorMs,
                        swapPlusActive = false,
                    )
                    val targetFloorUs = if (configuredMaxTargetOffsetUs != androidx.media3.common.C.TIME_UNSET) {
                        maxOf(minSafeBufferUs, configuredMaxTargetOffsetUs)
                    } else {
                        minSafeBufferUs
                    }
                    liveTroughTracker.record(nowMs, bufferedDurationUs)
                    val result = computeBufferDrivenLiveSpeed(
                        bufferedDurationUs = liveTroughTracker.currentTroughUs,
                        floorUs = targetFloorUs,
                        maxSpeed = configuredCustomMaxSpeed,
                        wasCatchingUp = bufferCatchUpActive,
                        minSpeed = configuredCustomMinSpeed,
                        wasRebuilding = bufferRebuildActive,
                        allowCatchUp = liveTroughTracker.isWarmedUp,
                    )
                    bufferCatchUpActive = result.catchingUp
                    bufferRebuildActive = result.rebuilding
                    return result.speed
                }

                override fun getTargetLiveOffsetUs(): Long = delegate.getTargetLiveOffsetUs()
            }
        }

        /**
         * Resolves the minimum live buffer floor (µs) below which Media3 automatic catch-up acceleration (> 1.0x)
         * is clamped back to 1.0x. Uses the user's configured "Buffer for playback" (`player_buffer_playback`,
         * 2000 ms by default), floored at 1000 ms (or 3000 ms while Swap+ is active to protect midroll splices).
         */
        internal fun resolveLiveAutoSpeedMinBufferUs(
            playbackMs: Long?,
            swapPlusActive: Boolean = false,
        ): Long {
            val baseMs = (playbackMs ?: LIVE_AUTO_SPEED_DEFAULT_FLOOR_MS).coerceAtLeast(LIVE_AUTO_SPEED_MIN_FLOOR_MS)
            val effectiveMs = if (swapPlusActive) {
                maxOf(baseMs, com.github.andreyasadchy.xtra.util.BufferPresets.SWAP_PLUS_DEFAULT_TARGET_OFFSET_MS)
            } else {
                baseMs
            }
            return effectiveMs * 1_000L
        }

        /** True when Swap+ is actively lifting the live buffer floor above the user's configured playback buffer. */
        internal fun isSwapPlusBufferFloorApplied(
            playbackMs: Long?,
            swapPlusActive: Boolean,
        ): Boolean {
            if (!swapPlusActive) return false
            val baseMs = (playbackMs ?: LIVE_AUTO_SPEED_DEFAULT_FLOOR_MS).coerceAtLeast(LIVE_AUTO_SPEED_MIN_FLOOR_MS)
            return baseMs < com.github.andreyasadchy.xtra.util.BufferPresets.SWAP_PLUS_DEFAULT_TARGET_OFFSET_MS
        }

        /**
         * Prevents Media3's automatic live catch-up acceleration (> 1.0x) from draining the live buffer
         * down to 0 when actual buffered duration is already low (for users who configure custom live speeds).
         * Fixed 1.0x playback (default/stability presets) and slow-downs (< 1.0x) are never altered.
         */
        internal fun clampLiveAutoPlaybackSpeed(
            delegateSpeed: Float,
            bufferedDurationUs: Long,
            minSafeBufferUs: Long = LIVE_AUTO_SPEED_DEFAULT_FLOOR_MS * 1_000L,
        ): Float {
            if (delegateSpeed > 1.0f &&
                bufferedDurationUs != androidx.media3.common.C.TIME_UNSET &&
                bufferedDurationUs < minSafeBufferUs
            ) {
                return 1.0f
            }
            return delegateSpeed
        }

        /** Builds the playlist URL of a [CustomProxy] for [channelLogin], appending Twitch query params when requested. */
        fun buildCustomProxyUrl(
            context: android.content.Context,
            proxy: CustomProxy,
            channelLogin: String,
        ): String? {
            return proxy.url?.let { proxyUrl ->
                (proxyUrl.toUri().takeIf { it.host != null } ?: "https://$proxyUrl".toUri()).let { uri ->
                    if (proxy.addQueryParams) {
                        val source = uri.getQueryParameter("allow_source") == null
                        val audio = uri.getQueryParameter("allow_audio_only") == null
                        val lowLatency = uri.getQueryParameter("fast_bread") == null
                        val unavailable = uri.getQueryParameter("include_unavailable") == null
                        val supportedCodecs = context.prefs().getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264")
                        val codecs = !supportedCodecs.isNullOrBlank() && uri.getQueryParameter("supported_codecs") == null
                        if (source || audio || lowLatency || unavailable || codecs) {
                            uri.buildUpon().apply {
                                if (source) appendQueryParameter("allow_source", "true")
                                if (audio) appendQueryParameter("allow_audio_only", "true")
                                if (lowLatency) appendQueryParameter("fast_bread", "true")
                                if (unavailable) appendQueryParameter("include_unavailable", "true")
                                if (codecs) appendQueryParameter("supported_codecs", supportedCodecs)
                            }.build()
                        } else uri
                    } else uri
                }.toString().replace("\$channel", channelLogin)
            }
        }

        private fun getStreamTokenHeaders(
            context: android.content.Context,
            platform: String?,
            includeAccountToken: Boolean = true,
        ): Map<String, String> {
            val includeToken = includeAccountToken && context.prefs().getBoolean(C.TOKEN_INCLUDE_TOKEN_STREAM, true)
            if (!includeToken) {
                return TwitchApiHelper.getAnonymousBackupGQLHeaders(context, platform)
            }
            return if (TwitchApiHelper.usesWebClientIdForPlatform(platform)) {
                TwitchApiHelper.getGQLWebHeaders(context, true)
            } else {
                TwitchApiHelper.getGQLHeaders(context, true)
            }
        }

        /** Address of the playlist of a stream (access of Twitch included), with the settings of the player. Throws on failure. */
        internal fun resolveSupportedCodecs(
            supportedCodecsOverride: String?,
            configuredCodecs: String?,
            swapPlusActive: Boolean,
        ): String? = when {
            !supportedCodecsOverride.isNullOrBlank() -> supportedCodecsOverride
            swapPlusActive -> "avc1"
            else -> configuredCodecs
        }

        suspend fun loadStreamPlaylistUrl(
            context: android.content.Context,
            xtraModule: com.github.andreyasadchy.xtra.XtraModule,
            channelLogin: String,
            streamProxy: StreamProxy? = null,
            supportedCodecsOverride: String? = null,
            playerTypeOverride: String? = null,
            allowSwapPlus: Boolean = true,
        ): String {
            val prefs = context.prefs()
            val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP)
            val platform = prefs.getString(C.TOKEN_PLATFORM, "web")
            val gqlHeaders = getStreamTokenHeaders(context, platform)
            val configuredCodecs = prefs.getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264")
            val proxyTimeout = prefs.getString(C.PROXY_TIMEOUT, "3000")?.toIntOrNull() ?: 3000
            val enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false) && streamProxy == null
            val configuredPlayerType = prefs.getString(C.TOKEN_PLAYER_TYPE, "site")
            val swapPlusActive = allowSwapPlus && TvExperimentalAdblock.isSwapPlusEnabled(context) && streamProxy == null
            // Swap+ shadow streams are always H.264 (1080p max): request avc1 directly on 1st open so HEVC/1440p
            // channels never mismatch the shadow codec on pre-roll. Classic Swap, VOD, and Proxies remain untouched.
            val supportedCodecs = resolveSupportedCodecs(
                supportedCodecsOverride = supportedCodecsOverride,
                configuredCodecs = configuredCodecs,
                swapPlusActive = swapPlusActive,
            )
            val resolvedPlayerType = when {
                !playerTypeOverride.isNullOrBlank() -> playerTypeOverride
                swapPlusActive && (configuredPlayerType.isNullOrBlank() || configuredPlayerType == "site") -> "embed"
                // Classic Swap untouched: like VAFT, "popout" gets fewer ads than "site"
                !swapPlusActive && TvExperimentalAdblock.isSwapAdblockEnabled(context) && (configuredPlayerType.isNullOrBlank() || configuredPlayerType == "site") -> "popout"
                else -> configuredPlayerType
            }

            suspend fun fetchWith(pType: String?): String = xtraModule.playerRepository.loadStreamPlaylistUrl(
                context = context,
                networkLibrary = networkLibrary,
                gqlHeaders = gqlHeaders,
                channelLogin = channelLogin,
                platform = platform,
                playerType = pType,
                supportedCodecs = supportedCodecs,
                proxyPlaybackAccessToken = streamProxy != null,
                proxyHost = streamProxy?.host,
                proxyPort = streamProxy?.port,
                proxyUser = streamProxy?.username,
                proxyPassword = streamProxy?.password,
                proxyTimeout = proxyTimeout,
                enableIntegrity = enableIntegrity,
            )

            if (swapPlusActive && resolvedPlayerType == "embed") {
                val url = try {
                    fetchWith("embed")
                } catch (e: Exception) {
                    if (e.message == C.FAILED_INTEGRITY_CHECK) throw e
                    android.util.Log.i("TvShadowAdblock", "Primary playerType=embed failed on $channelLogin (${e.message}) -> falling back to site")
                    return fetchWith("site")
                }
                val tokenParam = runCatching { url.toUri().getQueryParameter("token") }.getOrNull()
                if (tokenParam?.contains("\"forbidden\":true") == true) {
                    android.util.Log.i("TvShadowAdblock", "Primary playerType=embed returned forbidden token on $channelLogin -> falling back to site")
                    return fetchWith("site")
                }
                return url
            }

            return fetchWith(resolvedPlayerType)
        }

        /** Player types whose playlists usually come without ads (same idea as the VAFT userscript). */
        private var bandwidthMeter: DefaultBandwidthMeter? = null

        private fun isUnmetered(context: android.content.Context): Boolean {
            val connectivityManager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork) ?: return false
            return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        }

        /** Shared by main players across stream switches. */
        fun getBandwidthMeter(context: android.content.Context): DefaultBandwidthMeter {
            return bandwidthMeter ?: DefaultBandwidthMeter.Builder(context.applicationContext).apply {
                if (isUnmetered(context)) {
                    setInitialBitrateEstimate(20_000_000L)
                }
            }.build().also { bandwidthMeter = it }
        }

        /**
         * Isolated bandwidth meter for the ad-blocker backup player so slow or throttled proxy segments never pollute
         * the main player's bandwidth estimate when returning to live after an ad break.
         */
        fun createSecondaryBandwidthMeter(context: android.content.Context): DefaultBandwidthMeter {
            return DefaultBandwidthMeter.Builder(context.applicationContext).apply {
                if (isUnmetered(context)) {
                    setInitialBitrateEstimate(20_000_000L)
                } else {
                    bandwidthMeter?.bitrateEstimate?.takeIf { it > 0L }?.let { setInitialBitrateEstimate(it) }
                }
            }.build()
        }

        // autoplay first, like the default video swap list
        /** A backup of the ad blocker that is a custom proxy (its playlist address in the player type). */
        private const val AD_PROXY_PLATFORM = "xtra_custom_proxy"
        /** Time between the end of the last ad and the stream back, measured on the previous breaks (ms). */
        private const val AD_RETURN_DELAY = "tv_ad_return_delay"
        private const val DEFAULT_AD_RETURN_DELAY = 2500L

        /**
         * Picks the best playable video variant URL from a Classic Swap master playlist (ignoring portrait
         * and audio-only renditions), respecting [maxHeight] when the user selected a manual quality cap.
         * Returns [masterUrl] directly if [masterText] is already a media playlist.
         */
        internal fun pickClassicSwapVariantUrl(
            masterUrl: String,
            masterText: String,
            maxHeight: Int? = null,
        ): String? {
            if (!masterText.contains("#EXT-X-STREAM-INF:")) {
                return if (masterText.contains("#EXTINF:")) masterUrl else null
            }
            val (_, variants) = com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock
                .filterMasterAndExtractVariants(masterUrl, masterText)
            val videoVariants = variants.filter { it.height > 0 }
                .ifEmpty { variants.filter { it.videoCodecFamily.isNotEmpty() } }
            if (videoVariants.isEmpty()) return null

            val capped = if (maxHeight != null && maxHeight > 0) {
                videoVariants.filter { it.height <= maxHeight }
            } else {
                emptyList()
            }
            val chosen = when {
                capped.isNotEmpty() -> capped.maxWithOrNull(
                    compareBy<com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.MasterVariant> { it.height }
                        .thenBy { it.frameRate }
                        .thenBy { it.bandwidth }
                )
                maxHeight != null && maxHeight > 0 -> videoVariants.minWithOrNull(
                    compareBy<com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.MasterVariant> { it.height }
                        .thenByDescending { it.frameRate }
                        .thenByDescending { it.bandwidth }
                )
                else -> videoVariants.maxWithOrNull(
                    compareBy<com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.MasterVariant> { it.height }
                        .thenBy { it.frameRate }
                        .thenBy { it.bandwidth }
                )
            }
            return chosen?.url
        }

        /**
         * Verifies in the background that a Classic Swap candidate media playlist contains playable live segments
         * and zero ad segments (including stitched ads, brand titles, ad date-range windows, and prefetch ads).
         */
        internal fun isBackupMediaPlaylistClean(mediaUrl: String, mediaText: String): Boolean {
            if (mediaText.isBlank()) return false
            val parsed = com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock
                .parseAndClassifyMediaPlaylist(mediaUrl, mediaText)
            if (parsed.verdict != com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock.PlaylistVerdict.CLEAN ||
                parsed.prefetchAdCount > 0 ||
                parsed.segments.isEmpty()
            ) {
                return false
            }
            // Reject playlists with an unbounded (still-open) ad DATERANGE tag lacking END-DATE / DURATION
            val hasUnboundedAdRange = mediaText.lineSequence().any { raw ->
                val t = raw.trim()
                if (!t.startsWith("#EXT-X-DATERANGE:")) return@any false
                val isAd = t.contains("stitched-ad", ignoreCase = true) ||
                    t.contains("twitch-stitched-ad", ignoreCase = true) ||
                    t.contains("X-TV-TWITCH-AD-", ignoreCase = true)
                val hasBound = t.contains("END-DATE=", ignoreCase = true) ||
                    t.contains("DURATION=", ignoreCase = true) ||
                    t.contains("PLANNED-DURATION=", ignoreCase = true)
                isAd && !hasBound
            }
            return !hasUnboundedAdRange
        }
        const val MULTIVARIANT_PLAYLIST_REGEX = "^usher\\.ttvnw\\.net$"
        const val MEDIA_PLAYLIST_REGEX = "^(?:[a-z0-9.-]+\\.playlist\\.(?:live-video|ttvnw)\\.net|video-weaver\\.[a-z0-9-]+\\.hls\\.(?:live-video|ttvnw)\\.net)$"

        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_MIN_INTERVAL_MS = 300L
        private const val INITIAL_BUFFERING_OFFLINE_CHECK_SEC = 8
        private const val GROUP_KEY = "com.github.andreyasadchy.xtra.PLAYBACK_NOTIFICATIONS"

        private const val REQUEST_CODE_RESUME = 0
        private const val REQUEST_CODE_REWIND = 1
        private const val REQUEST_CODE_PLAY_PAUSE = 2
        private const val REQUEST_CODE_FAST_FORWARD = 3

        private const val INTENT_REWIND = "com.github.andreyasadchy.xtra.REWIND"
        private const val INTENT_PLAY_PAUSE = "com.github.andreyasadchy.xtra.PLAY_PAUSE"
        private const val INTENT_FAST_FORWARD = "com.github.andreyasadchy.xtra.FAST_FORWARD"
        const val INTENT_START = "com.github.andreyasadchy.xtra.START_PLAYBACK_SERVICE"

        data class PendingDvrResume(
            val channelLogin: String?,
            val pausedAtElapsedMs: Long,
            val pausedPictureEpochMs: Long?,
            val behindLiveAtPauseMs: Long,
        )

        @Volatile
        var pendingDvrResume: PendingDvrResume? = null

        private const val LIVE_SYNC_MIN_GAIN_MS = 1_500L
        private const val VOD_ADBLOCK_SYNC_MARGIN_MS = 18_000L
        private const val LIVE_HLS_TAIL_SAFETY_MS = 2_500L
        private const val LIVE_HLS_BUFFERED_TAIL_MS = 1_500L
        private const val LIVE_HLS_MAX_TIP_MARGIN_MS = 2_000L
        private const val LIVE_HLS_SWAP_PLUS_SAFETY_MS = 4_000L
        /** Snap VOD/DVR seeks to the nearest 2s Twitch keyframe (bounded to +/-4s) to skip wasted frame decoding. */
        private val VOD_SEEK_PARAMETERS = androidx.media3.exoplayer.SeekParameters(4_000_000L, 4_000_000L)

        /**
         * Returns a strictly-forward seek target inside an ongoing VOD Adblock playlist
         * (`duration - 18s`), or `null` when playback is already at or ahead of the safe edge.
         */
        internal fun computeForwardVodAdblockTargetMs(
            currentPosMs: Long,
            vodDurationMs: Long,
        ): Long? {
            if (vodDurationMs <= 0L) return null
            val safeCurrent = currentPosMs.coerceAtLeast(0L)
            val target = (vodDurationMs - VOD_ADBLOCK_SYNC_MARGIN_MS).coerceAtLeast(0L)
            return target.takeIf { it > safeCurrent + LIVE_SYNC_MIN_GAIN_MS }
        }

        /**
         * Returns a strictly-forward seek target at the safest tight edge of a live HLS window
         * (accounting for Twitch prefetch tags, already-buffered RAM, and extra Swap+ headroom),
         * or `null` when playback is already within `1.5s` of the safe live edge.
         */
        internal fun computeForwardLiveHlsTargetMs(
            currentPosMs: Long,
            bufferedPosMs: Long,
            windowDurationMs: Long,
            prefetchMs: Long,
            swapPlusActive: Boolean = false,
        ): Long? {
            if (windowDurationMs <= 0L) return null
            val safeCurrent = currentPosMs.coerceAtLeast(0L)
            val tailSafety = if (swapPlusActive) LIVE_HLS_SWAP_PLUS_SAFETY_MS else LIVE_HLS_TAIL_SAFETY_MS
            val bufferedTail = if (swapPlusActive) LIVE_HLS_SWAP_PLUS_SAFETY_MS else LIVE_HLS_BUFFERED_TAIL_MS
            val maxTipMargin = if (swapPlusActive) LIVE_HLS_SWAP_PLUS_SAFETY_MS else LIVE_HLS_MAX_TIP_MARGIN_MS
            val maxAllowedTip = (windowDurationMs - maxTipMargin).coerceAtLeast(0L)
            val publishedTip = (windowDurationMs - prefetchMs.coerceAtLeast(0L)).coerceAtLeast(0L)
            val playlistEdge = (publishedTip - tailSafety).coerceAtLeast(0L)
            val bufferedEdge = (bufferedPosMs.coerceAtLeast(0L) - bufferedTail)
                .coerceAtLeast(0L)
                .coerceAtMost(maxAllowedTip)
            val target = maxOf(playlistEdge, bufferedEdge).coerceAtMost(maxAllowedTip)
            return target.takeIf { it > safeCurrent + LIVE_SYNC_MIN_GAIN_MS }
        }
    }
}