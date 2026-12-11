package com.github.andreyasadchy.xtra

import android.annotation.SuppressLint
import android.app.Application
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.util.DebugLogger
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.coil.CacheControlCacheStrategy
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.Buffer
import okio.buffer
import okio.source
import org.chromium.net.apihelpers.UploadDataProviders
import org.conscrypt.Conscrypt
import java.security.Security

class XtraApp : Application(), SingletonImageLoader.Factory {

    companion object {
        lateinit var INSTANCE: Application

        /** Debug builds: the error of the last crash, shown when the app starts again. */
        const val CRASH_FILE = "last_crash.txt"
    }

    lateinit var xtraModule: XtraModule

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(com.github.andreyasadchy.xtra.ui.view.TvUi.wrapTvContext(base))
    }

    override fun onCreate() {
        super.onCreate()
        // TV: the color of accent of the app, the ambiance color of the Xtra TV settings
        com.github.andreyasadchy.xtra.ui.tv.TvAccent.init(this)
        INSTANCE = this
        xtraModule = XtraModule(this)
        com.github.andreyasadchy.xtra.ui.tv.TvToast.init(this)
        com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.load(this)
        if (com.github.andreyasadchy.xtra.ui.view.TvUi.isTv(this)) {
            com.github.andreyasadchy.xtra.ui.tv.TvLauncherSyncWorker.schedule(this)
            registerTvAppLeaveGuard()
        }
        if (BuildConfig.DEBUG) {
            // debug builds: the error of a crash is kept, the app shows it when it starts again (no logcat needed)
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    java.io.File(filesDir, CRASH_FILE).writeText(
                        "${java.util.Date()}\n${BuildConfig.VERSION_NAME}\n\n${android.util.Log.getStackTraceString(error)}"
                    )
                } catch (e: Exception) {
                }
                previous?.uncaughtException(thread, error)
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val conscrypt = Conscrypt.newProvider()
            Security.insertProviderAt(conscrypt, 1)
        }
    }

    /**
     * Global TV background-audio guard (zero polling, event-driven):
     * Whenever the last started Activity of the app goes to background (not a config change) and the user
     * configured "Keep sound on leave = Never", ensure ExoPlayerService/MediaPlayerService and previews are
     * stopped even if the user pressed Home from Settings/Login or with "Don't keep activities" enabled.
     */
    private fun registerTvAppLeaveGuard() {
        var startedActivities = 0
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: android.app.Activity) {
                startedActivities++
            }

            override fun onActivityStopped(activity: android.app.Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0 && !activity.isChangingConfigurations) {
                    com.github.andreyasadchy.xtra.ui.tv.TvPreviewSource.releaseAll()
                    val keepSoundMode = prefs().getString(C.TV_KEEP_SOUND_ON_LEAVE, "never") ?: "never"
                    if (keepSoundMode == "never") {
                        com.github.andreyasadchy.xtra.ui.player.ExoPlayerService.stopActivePlaybackFromAppLeave(this@XtraApp)
                        if (prefs().getString(C.PLAYER, "0") == "1") {
                            runCatching {
                                stopService(android.content.Intent(this@XtraApp, com.github.andreyasadchy.xtra.ui.player.MediaPlayerService::class.java))
                            }
                        }
                        com.github.andreyasadchy.xtra.ui.tv.TvPlaybackState.update(null, emptyList())
                    }
                }
            }

            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
    }

    @OptIn(ExperimentalCoilApi::class)
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context).apply {
            if (BuildConfig.DEBUG) {
                logger(DebugLogger())
            }
            if (com.github.andreyasadchy.xtra.ui.view.TvUi.isTv(this@XtraApp)) {
                val cachePercent = if (com.github.andreyasadchy.xtra.ui.view.TvUi.isLowRamDevice(this@XtraApp)) 0.12 else 0.22
                memoryCache {
                    coil3.memory.MemoryCache.Builder()
                        .maxSizePercent(context, cachePercent)
                        .build()
                }
            }
            components {
                // a stream thumbnail Twitch has not made yet (grey picture): the picture of the channel instead
                add(com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.PreviewInterceptor())
                val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                when {
                    networkLibrary == C.HTTP_ENGINE && xtraModule.httpEngine.value != null -> @SuppressLint("NewApi") {
                        add(NetworkFetcher.Factory(
                            networkClient = {
                                object : NetworkClient {
                                    override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T {
                                        val requestBody = request.body?.let {
                                            val buffer = Buffer()
                                            it.writeTo(buffer)
                                            buffer.readByteArray()
                                        }
                                        val requestMillis = System.currentTimeMillis()
                                        val response = suspendCancellableCoroutine { continuation ->
                                            val timeout = NetworkUtils.HttpEngineTimeout()
                                            val request = xtraModule.httpEngine.value!!.newUrlRequestBuilder(
                                                request.url,
                                                xtraModule.cronetExecutor.value,
                                                NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
                                            ).apply {
                                                request.headers.asMap().forEach { entry ->
                                                    entry.value.forEach {
                                                        addHeader(entry.key, it)
                                                    }
                                                }
                                                requestBody?.let {
                                                    setUploadDataProvider(NetworkUtils.ByteArrayUploadProvider(requestBody), xtraModule.cronetExecutor.value)
                                                }
                                                setHttpMethod(request.method)
                                            }.build()
                                            timeout.start(request, continuation)
                                            request.start()
                                            continuation.invokeOnCancellation {
                                                request.cancel()
                                                timeout.stop()
                                            }
                                        }
                                        val responseMillis = System.currentTimeMillis()
                                        val isPlaceholder = com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.isPlaceholderRedirectUrl(request.url, response.info.url) &&
                                            com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.hasFallbackImage(request.url)
                                        if (isPlaceholder) {
                                            com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.markPlaceholder(request.url)
                                        }
                                        return block(
                                            NetworkResponse(
                                                code = if (isPlaceholder) 404 else response.info.httpStatusCode,
                                                requestMillis = requestMillis,
                                                responseMillis = responseMillis,
                                                headers = NetworkHeaders.Builder().apply {
                                                    if (!isPlaceholder) {
                                                        response.info.headers.asList.forEach {
                                                            add(it.key, it.value)
                                                        }
                                                    }
                                                }.build(),
                                                body = (if (isPlaceholder) ByteArray(0) else response.body).inputStream().source().buffer().let(::NetworkResponseBody),
                                            )
                                        )
                                    }
                                }
                            },
                            cacheStrategy = { CacheControlCacheStrategy() }
                        ))
                    }
                    networkLibrary == C.CRONET && xtraModule.cronetEngine.value != null -> {
                        add(NetworkFetcher.Factory(
                            networkClient = {
                                object : NetworkClient {
                                    override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T {
                                        val requestBody = request.body?.let {
                                            val buffer = Buffer()
                                            it.writeTo(buffer)
                                            buffer.readByteArray()
                                        }
                                        val requestMillis = System.currentTimeMillis()
                                        val response = suspendCancellableCoroutine { continuation ->
                                            val timeout = NetworkUtils.CronetTimeout()
                                            val request = xtraModule.cronetEngine.value!!.newUrlRequestBuilder(
                                                request.url,
                                                NetworkUtils.ByteArrayCronetCallback(continuation, timeout),
                                                xtraModule.cronetExecutor.value
                                            ).apply {
                                                request.headers.asMap().forEach { entry ->
                                                    entry.value.forEach {
                                                        addHeader(entry.key, it)
                                                    }
                                                }
                                                requestBody?.let {
                                                    setUploadDataProvider(UploadDataProviders.create(requestBody), xtraModule.cronetExecutor.value)
                                                }
                                                setHttpMethod(request.method)
                                            }.build()
                                            timeout.start(request, continuation)
                                            request.start()
                                            continuation.invokeOnCancellation {
                                                request.cancel()
                                                timeout.stop()
                                            }
                                        }
                                        val responseMillis = System.currentTimeMillis()
                                        val isPlaceholder = com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.isPlaceholderRedirectUrl(request.url, response.info.url) &&
                                            com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.hasFallbackImage(request.url)
                                        if (isPlaceholder) {
                                            com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.markPlaceholder(request.url)
                                        }
                                        return block(
                                            NetworkResponse(
                                                code = if (isPlaceholder) 404 else response.info.httpStatusCode,
                                                requestMillis = requestMillis,
                                                responseMillis = responseMillis,
                                                headers = NetworkHeaders.Builder().apply {
                                                    if (!isPlaceholder) {
                                                        response.info.allHeadersAsList.forEach {
                                                            add(it.key, it.value)
                                                        }
                                                    }
                                                }.build(),
                                                body = (if (isPlaceholder) ByteArray(0) else response.body).inputStream().source().buffer().let(::NetworkResponseBody),
                                            )
                                        )
                                    }
                                }
                            },
                            cacheStrategy = { CacheControlCacheStrategy() }
                        ))
                    }
                    else -> {
                        add(OkHttpNetworkFetcherFactory(
                            callFactory = { com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.wrapOkHttpClientForImages(xtraModule.okHttpClient.value) },
                            cacheStrategy = { CacheControlCacheStrategy() }
                        ))
                    }
                }
            }
        }.build()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            val aggressive = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.trimMemory(aggressive = aggressive)
            runCatching { com.bumptech.glide.Glide.get(this).trimMemory(level) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        @Suppress("DEPRECATION")
        super.onLowMemory()
        com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.trimMemory(aggressive = true)
        runCatching { com.bumptech.glide.Glide.get(this).clearMemory() }
    }
}
