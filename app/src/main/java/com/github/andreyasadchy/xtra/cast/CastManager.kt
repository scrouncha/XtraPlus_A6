package com.github.andreyasadchy.xtra.cast

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.mediarouter.media.MediaRouter
import com.github.andreyasadchy.xtra.ui.view.TvUi
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.CastState
import com.google.android.gms.cast.framework.CastStateListener
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * The only place that talks to the Cast SDK. Cast exists only in the mobile UI, with Play services, on the ExoPlayer engine
 * and with the "player_cast" switch on; otherwise the CastContext is never created (no device discovery, no Play services calls).
 * All calls on the main thread.
 */
object CastManager {

    private const val TAG = "CastManager"
    private const val PROGRESS_INTERVAL_MS = 1000L

    sealed interface ConnectionState {
        /** Cast is not supported here, switched off, or not initialized yet. */
        data object Unavailable : ConnectionState
        data object NoDevices : ConnectionState
        data object NotConnected : ConnectionState
        data object Connecting : ConnectionState
        data class Connected(val deviceName: String?) : ConnectionState
    }

    data class RemotePlayback(
        /** One of MediaStatus.PLAYER_STATE_*. */
        val playerState: Int,
        /** One of MediaStatus.IDLE_REASON_*, meaningful when the player is idle. */
        val idleReason: Int,
        val positionMs: Long,
        /** 0 for a live stream or when unknown. */
        val durationMs: Long,
        val contentKind: CastMediaSpec.Kind?,
        val contentId: String?,
        val title: String? = null,
        val subtitle: String? = null,
        val imageUrl: String? = null,
    ) {
        val isPlaying get() = playerState == MediaStatus.PLAYER_STATE_PLAYING
        val isBuffering get() = playerState == MediaStatus.PLAYER_STATE_BUFFERING || playerState == MediaStatus.PLAYER_STATE_LOADING
        val hasError get() = playerState == MediaStatus.PLAYER_STATE_IDLE && idleReason == MediaStatus.IDLE_REASON_ERROR
        val hasFinished get() = playerState == MediaStatus.PLAYER_STATE_IDLE && idleReason == MediaStatus.IDLE_REASON_FINISHED
        /** Something of this app is on the receiver, to show in the mini controller. */
        val isOwnMedia get() = contentKind != null && contentId != null && playerState != MediaStatus.PLAYER_STATE_IDLE
    }

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Unavailable)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _remotePlayback = MutableStateFlow<RemotePlayback?>(null)
    val remotePlayback: StateFlow<RemotePlayback?> = _remotePlayback.asStateFlow()

    var castContext: CastContext? = null
        private set
    private var initializing = false
    private var playServicesAvailable: Boolean? = null
    private var attachedClient: RemoteMediaClient? = null

    /** This app loaded something in the current session: a player opened during it sends its content there too. */
    var appOwnsSession = false

    /** Device side: mobile UI and Play services. Decides whether the switch is shown in the settings. */
    fun isDeviceSupported(context: Context): Boolean {
        if (TvUi.isTv(context)) return false
        return playServicesAvailable ?: try {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        } catch (e: Exception) {
            false
        }.also { playServicesAvailable = it }
    }

    /** Device supported, ExoPlayer engine, "player_cast" switch on (disabled by default). */
    fun isEnabled(context: Context): Boolean {
        val prefs = context.prefs()
        return prefs.getBoolean(C.PLAYER_CAST, false) &&
                prefs.getString(C.PLAYER, C.EXOPLAYER) != C.MEDIA_PLAYER &&
                isDeviceSupported(context)
    }

    /** Android 17+ finds Cast devices only with "devices on local network" (checked on a Pixel, Android 17). */
    fun needsLocalNetworkPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED

    /** Creates the CastContext once, in the background. Pass an activity: the TV check reads its configuration. */
    fun init(context: Context) {
        if (castContext != null || initializing || !isEnabled(context)) return
        initializing = true
        try {
            CastContext.getSharedInstance(context.applicationContext, ContextCompat.getMainExecutor(context))
                .addOnSuccessListener {
                    initializing = false
                    attach(it)
                }
                .addOnFailureListener {
                    initializing = false
                    Log.w(TAG, "Cast unavailable", it)
                }
        } catch (e: Exception) {
            initializing = false
            Log.w(TAG, "Cast unavailable", e)
        }
    }

    private fun attach(context: CastContext) {
        Log.d(TAG, "CastContext ready, state ${CastState.toString(context.castState)}")
        castContext = context
        context.addCastStateListener(castStateListener)
        context.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
        context.sessionManager.currentCastSession?.let { attachSession(it) }
        updateConnectionState(context.castState)
    }

    private val castStateListener = CastStateListener {
        Log.d(TAG, "Cast state ${CastState.toString(it)}")
        updateConnectionState(it)
    }

    private fun updateConnectionState(state: Int) {
        _connectionState.value = when (state) {
            CastState.NO_DEVICES_AVAILABLE -> if (routesAvailable) ConnectionState.NotConnected else ConnectionState.NoDevices
            CastState.NOT_CONNECTED -> ConnectionState.NotConnected
            CastState.CONNECTING -> ConnectionState.Connecting
            CastState.CONNECTED -> ConnectionState.Connected(currentSession()?.castDevice?.friendlyName)
            else -> ConnectionState.Unavailable
        }
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionStarted(session: CastSession, sessionId: String) = attachSession(session)
        override fun onSessionStartFailed(session: CastSession, error: Int) = detachSession()
        override fun onSessionEnding(session: CastSession) {}
        override fun onSessionEnded(session: CastSession, error: Int) = detachSession()
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = attachSession(session)
        override fun onSessionResumeFailed(session: CastSession, error: Int) = detachSession()
        override fun onSessionSuspended(session: CastSession, reason: Int) {}
    }

    private val clientCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = publishPlayback()
        override fun onMetadataUpdated() = publishPlayback()
    }

    private val progressListener = RemoteMediaClient.ProgressListener { _, _ -> publishPlayback() }

    private fun attachSession(session: CastSession) {
        val client = session.remoteMediaClient
        if (client !== attachedClient) {
            detachClient()
            client?.registerCallback(clientCallback)
            client?.addProgressListener(progressListener, PROGRESS_INTERVAL_MS)
            attachedClient = client
        }
        castContext?.let { updateConnectionState(it.castState) }
        publishPlayback()
    }

    private fun detachSession() {
        appOwnsSession = false
        detachClient()
        _remotePlayback.value = null
        castContext?.let { updateConnectionState(it.castState) }
    }

    private fun detachClient() {
        attachedClient?.let {
            it.unregisterCallback(clientCallback)
            it.removeProgressListener(progressListener)
        }
        attachedClient = null
    }

    private fun publishPlayback() {
        val client = attachedClient
        val status = client?.mediaStatus
        if (client == null || status == null) {
            _remotePlayback.value = null
            return
        }
        val customData = client.mediaInfo?.customData
        val previous = _remotePlayback.value
        if (previous?.playerState != status.playerState || previous.idleReason != status.idleReason) {
            Log.d(TAG, "Receiver state ${status.playerState}, idle reason ${status.idleReason}")
        }
        _remotePlayback.value = RemotePlayback(
            playerState = status.playerState,
            idleReason = status.idleReason,
            positionMs = client.approximateStreamPosition,
            durationMs = client.streamDuration.coerceAtLeast(0),
            contentKind = CastMediaSpec.Kind.fromKey(customData?.optString(CastMediaSpec.CUSTOM_DATA_KIND)),
            contentId = customData?.optString(CastMediaSpec.CUSTOM_DATA_ID)?.takeIf { it.isNotEmpty() },
            title = client.mediaInfo?.metadata?.getString(MediaMetadata.KEY_TITLE),
            subtitle = client.mediaInfo?.metadata?.getString(MediaMetadata.KEY_SUBTITLE),
            imageUrl = client.mediaInfo?.metadata?.images?.firstOrNull()?.url?.toString(),
        )
    }

    private var discoveryRouter: MediaRouter? = null
    /** A Cast device is on the network, according to the routes published to this app. */
    private var routesAvailable = false

    private val discoveryCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = updateRoutesAvailable()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = updateRoutesAvailable()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = updateRoutesAvailable()
        override fun onProviderChanged(router: MediaRouter, provider: MediaRouter.ProviderInfo) = updateRoutesAvailable()
    }

    private fun updateRoutesAvailable() {
        val selector = castContext?.mergedSelector ?: return
        val available = discoveryRouter?.isRouteAvailable(selector, 0) == true
        if (available != routesAvailable) {
            routesAvailable = available
            Log.d(TAG, "Cast devices available: $available")
            castContext?.let { updateConnectionState(it.castState) }
        }
    }

    /**
     * Looks for Cast devices while the player is on screen. Neither a hidden MediaRouteButton nor the CastContext asks for a
     * scan, and the routes then published to the app do not move CastState away from NO_DEVICES_AVAILABLE (Pixel, Android 17):
     * the device availability is read from the routes instead.
     */
    fun startDiscovery(context: Context) {
        val selector = castContext?.mergedSelector ?: return
        if (discoveryRouter != null) return
        try {
            discoveryRouter = MediaRouter.getInstance(context.applicationContext).also {
                // passive discovery only listens for mDNS announcements, which a device sends rarely: an active scan
                // queries the network (androidx.mediarouter stops it by itself after 30 s, passive discovery goes on)
                it.addCallback(
                    selector,
                    discoveryCallback,
                    MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
                )
            }
            updateRoutesAvailable()
        } catch (e: Exception) {
            Log.w(TAG, "Cast discovery failed", e)
        }
    }

    fun stopDiscovery() {
        discoveryRouter?.removeCallback(discoveryCallback)
        discoveryRouter = null
    }

    private fun currentSession(): CastSession? = castContext?.sessionManager?.currentCastSession

    private fun client(): RemoteMediaClient? = currentSession()?.remoteMediaClient

    val isConnected get() = connectionState.value is ConnectionState.Connected

    /** Sends [spec] to the connected receiver. Returns false when there is no session or the receiver refuses it. */
    suspend fun load(spec: CastMediaSpec): Boolean {
        val client = client() ?: return false
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(spec.toMediaInfo())
            .setAutoplay(true)
            .setCurrentTime(if (spec.live) 0 else spec.startPositionMs)
            .build()
        return suspendCancellableCoroutine { continuation ->
            try {
                client.load(request).setResultCallback { result ->
                    Log.d(TAG, "Load ${spec.contentKind.key}: ${result.status}")
                    if (continuation.isActive) continuation.resume(result.status.isSuccess)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cast load failed", e)
                if (continuation.isActive) continuation.resume(false)
            }
        }
    }

    fun play() {
        client()?.play()
    }

    fun pause() {
        client()?.pause()
    }

    fun seek(positionMs: Long) {
        client()?.seek(MediaSeekOptions.Builder().setPosition(positionMs).build())
    }

    fun setPlaybackRate(rate: Float) {
        client()?.setPlaybackRate(rate.toDouble())
    }

    /** Receiver volume, 0..1, or null without a session. */
    fun getVolume(): Double? = currentSession()?.volume

    fun setVolume(volume: Double) {
        try {
            currentSession()?.volume = volume.coerceIn(0.0, 1.0)
        } catch (e: Exception) {
            Log.w(TAG, "Cast volume failed", e)
        }
    }

    /** Stops the media on the receiver, the session stays connected. */
    fun stop() {
        client()?.stop()
    }

    /** Disconnects from the device; [stopCasting] also closes the receiver app. */
    fun endSession(stopCasting: Boolean) {
        castContext?.sessionManager?.endCurrentSession(stopCasting)
    }

    private fun CastMediaSpec.toMediaInfo(): MediaInfo {
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            title?.let { putString(MediaMetadata.KEY_TITLE, it) }
            subtitle?.let { putString(MediaMetadata.KEY_SUBTITLE, it) }
            imageUrl?.let { addImage(WebImage(it.toUri())) }
        }
        val customData = JSONObject().apply {
            put(CastMediaSpec.CUSTOM_DATA_KIND, contentKind.key)
            put(CastMediaSpec.CUSTOM_DATA_ID, contentId)
        }
        // contentId is shown in some receivers' debug info, keep the (possibly huge) data: URL out of it
        return MediaInfo.Builder("${contentKind.key}:$contentId")
            .setContentUrl(url)
            .setContentType(mimeType)
            .setStreamType(if (live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setMetadata(metadata)
            .setCustomData(customData)
            .build()
    }
}
