package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * TV Home & screens wallpaper engine + visual gallery side panel:
 * - 6 ACES-tonemapped Studio & OLED procedural shaders (Velvet Drape, Dichroic Glass, Glass Rings,
 *   Starry Night OLED, Twilight Dunes with 4x sub-pixel RGSS, Northern Lights) + 4 geometric vector styles,
 *   all dynamically adopting the active ambient color (including Dynamic ambiance crossfades).
 * - Unlimited custom images stored in `filesDir/tv_wallpapers/`, uploaded in batches or sequentially via a
 *   persistent local Wi-Fi QR phone portal (gallery multi-select + image URLs).
 * - Automatic wallpaper rotation / playlist mode (Every launch, 5 min, 10 min, 30 min, 1 h, 3 h + Shuffle)
 *   across any checked combination of built-in styles and custom photos.
 * - Live-adjustable Visibility (10..100%) and Blur (0..100%).
 */

// TV wallpaper QR upload modal & local HTTP portal (split from TvWallpaper.kt)

private val httpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
}


// =========================================================================
// PERSISTENT MULTI-IMAGE PHONE QR UPLOAD SERVER & MODAL (STUDIO GLASS)
// =========================================================================

private sealed interface WebAction {
    data class Added(val styleKey: String) : WebAction
    data class Applied(val styleKey: String) : WebAction
    data object Deleted : WebAction
}

internal fun TvWallpaper.showQrUploadModalImpl(
    context: Context,
    scope: CoroutineScope,
    onImageAdded: (newStyleKey: String) -> Unit,
    onGalleryChanged: () -> Unit = {},
) {
    val appContext = context.applicationContext
    scope.launch {
        val ip = withContext(Dispatchers.IO) { findLocalIpAddress() }
        if (ip == null) {
            TvToast.makeText(appContext, R.string.tv_backup_no_network, Toast.LENGTH_LONG).show()
            return@launch
        }
        val server = withContext(Dispatchers.IO) { runCatching { ServerSocket(0) }.getOrNull() } ?: return@launch
        val url = "http://$ip:${server.localPort}/"
        val qrBitmap = withContext(Dispatchers.Default) { QrCode.encode(url, 520) }

        val sessionAddedCount = mutableIntStateOf(0)

        val dialog = TvDialogs.show(context) { dismiss ->
            val closeRequester = remember { FocusRequester() }
            val added = sessionAddedCount.intValue
            SidePanel(
                title = context.getString(R.string.tv_wallpaper_qr_title),
                scrollable = true,
                compactHeader = true,
                footer = {
                    ButtonRow(
                        label = context.getString(R.string.close_player),
                        modifier = Modifier.focusRequester(closeRequester),
                        compact = true,
                        onClick = dismiss,
                    )
                },
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    Text(
                        context.getString(R.string.tv_wallpaper_qr_help),
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        color = TvColors.secondaryText,
                    )
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier
                            .size(184.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(ComposeColor.White)
                            .padding(9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = url,
                            modifier = Modifier.size(166.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(url, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = ComposeColor.White)
                    if (added > 0) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.24f))
                                .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(999.dp))
                                .padding(horizontal = 14.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.tv_ic_check),
                                contentDescription = null,
                                tint = ComposeColor.White,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                context.getString(R.string.tv_wallpaper_qr_added_count, added),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ComposeColor.White,
                            )
                        }
                    }
                }
                LaunchedEffect(Unit) {
                    runCatching { closeRequester.requestFocus() }
                }
            }
        }
        // Keep 0f dim behind the QR modal too so every uploaded photo previews live behind it!
        dialog.window?.apply {
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0f)
        }

        val serverJob = scope.launch(Dispatchers.IO) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) {
                    when (val action = handleWallpaperClient(client, appContext)) {
                        is WebAction.Added -> {
                            appContext.prefs().edit {
                                putString(C.TV_WALLPAPER, action.styleKey)
                                putLong(PREF_ROTATION_LAST_MS, System.currentTimeMillis())
                            }
                            withContext(Dispatchers.Main) {
                                sessionAddedCount.intValue++
                                onImageAdded(action.styleKey)
                                TvToast.makeText(appContext, R.string.tv_wallpaper_applied, Toast.LENGTH_SHORT).show()
                            }
                        }
                        is WebAction.Applied -> {
                            appContext.prefs().edit {
                                putString(C.TV_WALLPAPER, action.styleKey)
                                putLong(PREF_ROTATION_LAST_MS, System.currentTimeMillis())
                            }
                            withContext(Dispatchers.Main) {
                                onGalleryChanged()
                                TvToast.makeText(appContext, R.string.tv_wallpaper_applied, Toast.LENGTH_SHORT).show()
                            }
                        }
                        WebAction.Deleted -> {
                            withContext(Dispatchers.Main) {
                                onGalleryChanged()
                                TvToast.makeText(appContext, R.string.tv_wallpaper_web_deleted, Toast.LENGTH_SHORT).show()
                            }
                        }
                        null -> Unit
                    }
                }
            }
        }
        dialog.setOnDismissListener {
            serverJob.cancel()
            runCatching { server.close() }
        }
    }
}

private fun TvWallpaper.handleWallpaperClient(socket: Socket, context: Context): WebAction? {
    socket.use { s ->
        s.soTimeout = 30_000
        val input = s.getInputStream()
        val requestLine = readHttpLine(input) ?: return null
        var contentLength = 0
        while (true) {
            val line = readHttpLine(input) ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }
        val out = s.getOutputStream()
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0).orEmpty()
        val rawPath = parts.getOrNull(1).orEmpty().substringBefore('?')

        if (method == "GET" && rawPath == "/list") {
            val items = listCustomImages(context)
            val activeKey = style(context)
            val activeFile = if (activeKey.startsWith(CUSTOM_PREFIX)) activeKey.removePrefix(CUSTOM_PREFIX) else ""
            val json = buildString {
                append("{\"active\":\"")
                append(activeFile.replace("\"", ""))
                append("\",\"items\":[")
                items.forEachIndexed { idx, item ->
                    if (idx > 0) append(',')
                    append("{\"file\":\"")
                    append(item.fileName.replace("\"", ""))
                    append("\",\"index\":")
                    append(item.displayIndex)
                    append('}')
                }
                append("]}")
            }
            writeJsonResponse(out, 200, json)
            return null
        }

        if (method == "GET" && rawPath.startsWith("/thumb/")) {
            val fileName = rawPath.removePrefix("/thumb/")
            val valid = fileName.startsWith("wp_") &&
                fileName.endsWith(".jpg") &&
                !fileName.contains('/') &&
                !fileName.contains('\\') &&
                !fileName.contains("..")
            val item = if (valid) listCustomImages(context).firstOrNull { it.fileName == fileName } else null
            if (item == null) {
                writePlainResponse(out, 404, "Not Found")
                return null
            }
            ensureThumbForFile(item.file, item.thumbFile)
            val bytes = runCatching {
                val src = if (item.thumbFile.isFile && item.thumbFile.length() > 128L) item.thumbFile else item.file
                src.readBytes()
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                writeBytesResponse(out, 200, "image/jpeg", bytes, cacheHeader = "public, max-age=3600")
            } else {
                writePlainResponse(out, 404, "Not Found")
            }
            return null
        }

        if (method == "POST" && rawPath == "/apply" && contentLength in 1..512) {
            val rawBytes = readExactBytes(input, contentLength) ?: run {
                writePlainResponse(out, 400, context.getString(R.string.tv_wallpaper_invalid_image))
                return null
            }
            val fileName = String(rawBytes, Charsets.UTF_8).trim()
            val item = listCustomImages(context).firstOrNull { it.fileName == fileName }
            if (item != null) {
                writePlainResponse(out, 200, context.getString(R.string.tv_wallpaper_applied))
                return WebAction.Applied(item.styleKey)
            }
            writePlainResponse(out, 404, "Not Found")
            return null
        }

        if (method == "POST" && rawPath == "/delete" && contentLength in 1..512) {
            val rawBytes = readExactBytes(input, contentLength) ?: run {
                writePlainResponse(out, 400, context.getString(R.string.tv_wallpaper_invalid_image))
                return null
            }
            val fileName = String(rawBytes, Charsets.UTF_8).trim()
            val item = listCustomImages(context).firstOrNull { it.fileName == fileName }
            if (item != null) {
                deleteCustomImage(context, item.fileName)
                writePlainResponse(out, 200, context.getString(R.string.tv_wallpaper_web_deleted))
                return WebAction.Deleted
            }
            writePlainResponse(out, 404, "Not Found")
            return null
        }

        if (method == "POST" && rawPath == "/upload" && contentLength in 1..MAX_UPLOAD_BYTES) {
            val body = readExactBytes(input, contentLength) ?: run {
                writePlainResponse(out, 400, context.getString(R.string.tv_wallpaper_invalid_image))
                return null
            }
            val savedKey = decodeAndSaveNewCustomImage(context, body)
            if (savedKey != null) {
                writePlainResponse(out, 200, context.getString(R.string.tv_wallpaper_applied))
                return WebAction.Added(savedKey)
            }
            writePlainResponse(out, 400, context.getString(R.string.tv_wallpaper_invalid_image))
            return null
        }

        if (method == "POST" && rawPath == "/url" && contentLength in 1..8192) {
            val rawBytes = readExactBytes(input, contentLength) ?: run {
                writePlainResponse(out, 400, context.getString(R.string.tv_wallpaper_invalid_image))
                return null
            }
            val targetUrl = String(rawBytes, Charsets.UTF_8).trim()
            if (!targetUrl.startsWith("http://", ignoreCase = true) && !targetUrl.startsWith("https://", ignoreCase = true)) {
                writePlainResponse(out, 400, context.getString(R.string.tv_wallpaper_invalid_image))
                return null
            }
            val fetched = runCatching {
                val req = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Safari/537.36")
                    .header("Accept", "image/*,*/*;q=0.8")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val stream = resp.body.byteStream()
                    readBoundedStream(stream, MAX_UPLOAD_BYTES)
                }
            }.getOrNull()

            val savedKey = if (fetched != null) decodeAndSaveNewCustomImage(context, fetched) else null
            if (savedKey != null) {
                writePlainResponse(out, 200, context.getString(R.string.tv_wallpaper_applied))
                return WebAction.Added(savedKey)
            }
            writePlainResponse(out, 400, context.getString(R.string.tv_wallpaper_invalid_image))
            return null
        }

        val accentInt = TvAmbient.color(context) ?: TvAccent.onDark
        val accentHex = String.format(java.util.Locale.US, "#%06X", accentInt and 0xFFFFFF)
        val accentR = Color.red(accentInt)
        val accentG = Color.green(accentInt)
        val accentB = Color.blue(accentInt)

        val pageTitle = escapeHtml(context.getString(R.string.tv_wallpaper_qr_title))
        val connectedLabel = escapeHtml(context.getString(R.string.tv_wallpaper_web_connected))
        val tabPhotos = escapeHtml(context.getString(R.string.tv_wallpaper_web_tab_photos))
        val tabUrl = escapeHtml(context.getString(R.string.tv_wallpaper_web_tab_url))
        val tabTv = escapeHtml(context.getString(R.string.tv_wallpaper_web_tab_tv))
        val pickLabel = escapeHtml(context.getString(R.string.tv_wallpaper_web_pick_file))
        val pickHint = escapeHtml(context.getString(R.string.tv_wallpaper_web_pick_hint))
        val readyLabel = escapeJs(context.getString(R.string.tv_wallpaper_web_ready))
        val clearLabel = escapeHtml(context.getString(R.string.tv_wallpaper_web_clear))
        val urlLabel = escapeHtml(context.getString(R.string.tv_wallpaper_web_paste_url))
        val urlPreviewLabel = escapeHtml(context.getString(R.string.tv_wallpaper_web_url_preview))
        val sendLabel = escapeHtml(context.getString(R.string.tv_wallpaper_web_send))
        val activeLabel = escapeJs(context.getString(R.string.tv_wallpaper_web_active))
        val emptyTvLabel = escapeJs(context.getString(R.string.tv_wallpaper_web_empty_tv))
        val customLabel = escapeJs(context.getString(R.string.tv_wallpaper_custom))
        val doneMsg = escapeJs(context.getString(R.string.tv_wallpaper_applied))
        val deletedMsg = escapeJs(context.getString(R.string.tv_wallpaper_web_deleted))
        val errMsg = escapeJs(context.getString(R.string.tv_wallpaper_invalid_image))

        val html = """
            <!DOCTYPE html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
            <meta name="theme-color" content="#0b0b12">
            <title>XtraPlus</title>
            <style>
            :root{--ac:$accentHex;--ar:$accentR;--ag:$accentG;--ab:$accentB;--bg:#0b0b12;--card:rgba(22,22,33,.78);--bd:rgba(255,255,255,.10);--t1:#f5f6fa;--t2:#9ea3b8}
            *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
            body{margin:0;min-height:100vh;background:radial-gradient(ellipse 95% 42% at 12% 0%,rgba(var(--ar),var(--ag),var(--ab),.26),transparent 72%),radial-gradient(ellipse 75% 40% at 92% 100%,rgba(var(--ar),var(--ag),var(--ab),.12),transparent 70%),var(--bg);color:var(--t1);font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:max(20px,env(safe-area-inset-top)) 16px max(28px,env(safe-area-inset-bottom))}
            .wrap{max-width:460px;margin:0 auto}
            .hdr{display:flex;align-items:center;justify-content:space-between;margin-bottom:16px;padding:0 2px}
            .brand{display:flex;align-items:center;gap:11px}
            .logo{width:38px;height:38px;border-radius:12px;background:linear-gradient(135deg,rgba(var(--ar),var(--ag),var(--ab),.95),rgba(var(--ar),var(--ag),var(--ab),.55));display:flex;align-items:center;justify-content:center;font-weight:800;font-size:17px;color:#fff;box-shadow:0 6px 20px rgba(var(--ar),var(--ag),var(--ab),.35)}
            .title{font-size:18px;font-weight:700;letter-spacing:-.2px;line-height:1.15}
            .sub{font-size:12.5px;color:var(--t2);margin-top:2px}
            .wifi{display:inline-flex;align-items:center;gap:6px;padding:6px 11px;border-radius:999px;background:rgba(16,185,129,.12);border:1px solid rgba(16,185,129,.28);color:#6ee7b7;font-size:11.5px;font-weight:600;white-space:nowrap}
            .dot{width:7px;height:7px;border-radius:50%;background:#34d399;box-shadow:0 0 8px #34d399}
            .tabs{display:grid;grid-template-columns:1fr 1fr 1fr;gap:4px;padding:4px;border-radius:14px;background:rgba(255,255,255,.05);border:1px solid var(--bd);margin-bottom:14px}
            .tab{border:0;background:transparent;color:var(--t2);padding:10px 6px;border-radius:10px;font-size:13.5px;font-weight:600;cursor:pointer;display:flex;align-items:center;justify-content:center;gap:6px;transition:all .18s ease}
            .tab.on{background:rgba(var(--ar),var(--ag),var(--ab),.24);color:#fff;box-shadow:inset 0 0 0 1px rgba(var(--ar),var(--ag),var(--ab),.55)}
            .cnt-pill{padding:1px 6px;border-radius:999px;background:rgba(255,255,255,.14);font-size:11px;font-weight:700;color:#fff}
            .card{background:var(--card);border:1px solid var(--bd);border-radius:20px;padding:18px;backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);box-shadow:0 16px 40px rgba(0,0,0,.35)}
            .pane{display:none}.pane.on{display:block}
            .drop{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:8px;padding:28px 16px;border-radius:16px;border:1.5px dashed rgba(var(--ar),var(--ag),var(--ab),.50);background:linear-gradient(180deg,rgba(var(--ar),var(--ag),var(--ab),.12),rgba(255,255,255,.02));cursor:pointer;text-align:center;transition:transform .15s,border-color .15s}
            .drop:active{transform:scale(.985)}
            .drop-ic{width:46px;height:46px;border-radius:14px;background:rgba(var(--ar),var(--ag),var(--ab),.22);border:1px solid rgba(var(--ar),var(--ag),var(--ab),.45);display:flex;align-items:center;justify-content:center;color:#fff}
            .drop-t{font-size:15px;font-weight:700;color:#fff}
            .drop-h{font-size:12px;color:var(--t2)}
            #f{display:none}
            .qhdr{display:none;align-items:center;justify-content:space-between;margin:14px 0 8px}
            .qhdr.on{display:flex}
            .qcnt{font-size:12.5px;font-weight:600;color:#d6d9e8}
            .qclr{border:0;background:rgba(255,255,255,.08);color:var(--t2);font-size:12px;font-weight:600;padding:5px 10px;border-radius:8px;cursor:pointer}
            .qgrid{display:flex;gap:8px;overflow-x:auto;padding-bottom:4px;scrollbar-width:none}
            .qgrid::-webkit-scrollbar{display:none}
            .qitem{position:relative;flex:0 0 116px;aspect-ratio:16/9;border-radius:11px;overflow:hidden;border:1px solid rgba(255,255,255,.16);background:#000}
            .qitem img{width:100%;height:100%;object-fit:cover;display:block}
            .qrm{position:absolute;top:4px;right:4px;width:22px;height:22px;border-radius:50%;border:0;background:rgba(0,0,0,.72);color:#fff;font-size:14px;line-height:22px;padding:0;cursor:pointer}
            .prog{display:none;height:5px;border-radius:999px;background:rgba(255,255,255,.10);overflow:hidden;margin:12px 0 2px}
            .prog.on{display:block}
            .pbar{height:100%;width:0;background:linear-gradient(90deg,var(--ac),#fff);border-radius:999px;transition:width .22s ease}
            .btn{width:100%;margin-top:14px;padding:14px 18px;border:0;border-radius:13px;background:linear-gradient(135deg,var(--ac),rgba(var(--ar),var(--ag),var(--ab),.78));color:#fff;font-size:15.5px;font-weight:700;cursor:pointer;box-shadow:0 8px 24px rgba(var(--ar),var(--ag),var(--ab),.30);transition:opacity .15s,transform .15s}
            .btn:active{transform:scale(.985)}
            .btn:disabled{opacity:.42;box-shadow:none;cursor:not-allowed}
            .lbl{display:block;font-size:13.5px;font-weight:600;color:#d6d9e8;margin-bottom:8px}
            .uwrap{position:relative;margin-bottom:12px}
            .uin{width:100%;padding:13px 38px 13px 14px;border-radius:12px;border:1px solid rgba(255,255,255,.15);background:rgba(8,9,14,.85);color:#fff;font-size:14.5px;outline:none}
            .uin:focus{border-color:var(--ac);box-shadow:0 0 0 3px rgba(var(--ar),var(--ag),var(--ab),.22)}
            .uclr{position:absolute;right:8px;top:50%;transform:translateY(-50%);width:26px;height:26px;border-radius:50%;border:0;background:rgba(255,255,255,.12);color:#fff;font-size:15px;display:none;align-items:center;justify-content:center;cursor:pointer}
            .uclr.on{display:flex}
            .uprev{position:relative;width:100%;aspect-ratio:16/9;border-radius:14px;overflow:hidden;border:1px solid var(--bd);background:rgba(0,0,0,.45);display:flex;align-items:center;justify-content:center;color:var(--t2);font-size:13px}
            .uprev img{position:absolute;inset:0;width:100%;height:100%;object-fit:cover;display:none}
            .uprev.ok img{display:block}
            .uprev.ok span{display:none}
            .tvgrid{display:grid;grid-template-columns:1fr 1fr;gap:10px}
            .tvitem{position:relative;aspect-ratio:16/9;border-radius:13px;overflow:hidden;border:1.5px solid rgba(255,255,255,.12);background:#000;cursor:pointer;transition:transform .14s,border-color .14s}
            .tvitem:active{transform:scale(.97)}
            .tvitem.act{border-color:var(--ac);box-shadow:0 0 0 1px var(--ac),0 8px 20px rgba(var(--ar),var(--ag),var(--ab),.25)}
            .tvitem img{width:100%;height:100%;object-fit:cover;display:block}
            .tvgrad{position:absolute;inset:auto 0 0 0;height:46%;background:linear-gradient(transparent,rgba(0,0,0,.85));display:flex;align-items:flex-end;justify-content:space-between;padding:7px 9px}
            .tvnm{font-size:12px;font-weight:600;color:#fff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
            .tvbadge{position:absolute;top:6px;left:6px;padding:3px 8px;border-radius:999px;background:var(--ac);color:#fff;font-size:10.5px;font-weight:700;letter-spacing:.2px;box-shadow:0 2px 8px rgba(0,0,0,.4)}
            .tvdel{position:absolute;top:6px;right:6px;width:26px;height:26px;border-radius:50%;border:1px solid rgba(255,255,255,.18);background:rgba(12,12,18,.78);color:#fda4af;display:flex;align-items:center;justify-content:center;cursor:pointer;padding:0}
            .tvdel:active{background:rgba(244,63,94,.85);color:#fff}
            .empty{padding:34px 14px;text-align:center;color:var(--t2);font-size:13.5px}
            .toast{position:fixed;left:50%;bottom:max(20px,env(safe-area-inset-bottom));transform:translate(-50%,16px);opacity:0;pointer-events:none;background:rgba(18,19,28,.95);border:1px solid rgba(255,255,255,.16);color:#fff;padding:11px 18px;border-radius:999px;font-size:13.5px;font-weight:600;box-shadow:0 12px 30px rgba(0,0,0,.5);transition:all .22s ease;z-index:50;max-width:90vw;text-align:center}
            .toast.on{opacity:1;transform:translate(-50%,0)}
            .toast.ok{border-color:rgba(52,211,153,.5);color:#a7f3d0}
            .toast.err{border-color:rgba(251,113,133,.5);color:#fecdd3}
            </style></head><body>
            <div class="wrap">
              <div class="hdr">
                <div class="brand">
                  <div class="logo">X+</div>
                  <div><div class="title">XtraPlus</div><div class="sub">$pageTitle</div></div>
                </div>
                <div class="wifi"><span class="dot"></span>$connectedLabel</div>
              </div>
              <div class="tabs">
                <button class="tab on" id="t0" onclick="goTab(0)">$tabPhotos</button>
                <button class="tab" id="t1" onclick="goTab(1)">$tabUrl</button>
                <button class="tab" id="t2" onclick="goTab(2)">$tabTv <span class="cnt-pill" id="tvcnt">0</span></button>
              </div>
              <div class="card">
                <div class="pane on" id="p0">
                  <label class="drop" for="f">
                    <div class="drop-ic"><svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="3" width="18" height="18" rx="3"/><circle cx="8.5" cy="8.5" r="1.5"/><path d="M21 15l-5-5L5 21"/></svg></div>
                    <div class="drop-t">$pickLabel</div>
                    <div class="drop-h">$pickHint</div>
                  </label>
                  <input type="file" id="f" accept="image/*" multiple onchange="onPick(this)">
                  <div class="qhdr" id="qhdr"><span class="qcnt" id="qcnt"></span><button class="qclr" onclick="clearQ()">$clearLabel</button></div>
                  <div class="qgrid" id="qgrid"></div>
                  <div class="prog" id="prog"><div class="pbar" id="pbar"></div></div>
                  <button class="btn" id="bf" onclick="sendFiles()" disabled>$sendLabel</button>
                </div>
                <div class="pane" id="p1">
                  <label class="lbl" for="u">$urlLabel</label>
                  <div class="uwrap">
                    <input class="uin" type="url" id="u" placeholder="https://..." oninput="onUrlInput()">
                    <button class="uclr" id="uclr" onclick="clearUrl()">&times;</button>
                  </div>
                  <div class="uprev" id="uprev"><span>$urlPreviewLabel</span><img id="uimg" alt=""></div>
                  <button class="btn" id="bu" onclick="sendUrl()" disabled>$sendLabel</button>
                </div>
                <div class="pane" id="p2">
                  <div id="tvbox"></div>
                </div>
              </div>
            </div>
            <div class="toast" id="toast"></div>
            <script>
            var MSG_DONE='$doneMsg',MSG_DEL='$deletedMsg',MSG_ERR='$errMsg',LBL_READY='$readyLabel',LBL_ACT='$activeLabel',LBL_EMPTY='$emptyTvLabel',LBL_CUSTOM='$customLabel';
            var queue=[],toastT=null,busy=false;
            function goTab(i){
              for(var k=0;k<3;k++){
                document.getElementById('t'+k).className='tab'+(k===i?' on':'');
                document.getElementById('p'+k).className='pane'+(k===i?' on':'');
              }
              if(i===2)loadTv();
            }
            function showToast(m,ok){
              var e=document.getElementById('toast');
              e.innerText=m;
              e.className='toast on '+(ok?'ok':'err');
              clearTimeout(toastT);
              toastT=setTimeout(function(){e.className='toast';},2600);
            }
            function onPick(inp){
              var list=Array.prototype.slice.call(inp.files||[]);
              for(var i=0;i<list.length;i++){
                queue.push({file:list[i],url:URL.createObjectURL(list[i])});
              }
              inp.value='';
              renderQ();
            }
            function removeQ(idx){
              var it=queue.splice(idx,1)[0];
              if(it&&it.url)URL.revokeObjectURL(it.url);
              renderQ();
            }
            function clearQ(){
              for(var i=0;i<queue.length;i++){if(queue[i].url)URL.revokeObjectURL(queue[i].url);}
              queue=[];
              renderQ();
            }
            function renderQ(){
              var g=document.getElementById('qgrid'),h=document.getElementById('qhdr'),c=document.getElementById('qcnt'),b=document.getElementById('bf');
              g.innerHTML='';
              if(!queue.length){h.className='qhdr';b.disabled=true;return;}
              h.className='qhdr on';
              c.innerText=queue.length+' '+LBL_READY;
              b.disabled=busy;
              for(var i=0;i<queue.length;i++){
                var d=document.createElement('div');d.className='qitem';
                var im=document.createElement('img');im.src=queue[i].url;d.appendChild(im);
                var rm=document.createElement('button');rm.className='qrm';rm.innerHTML='&times;';
                rm.setAttribute('data-i',i);
                rm.onclick=function(){removeQ(parseInt(this.getAttribute('data-i'),10));};
                d.appendChild(rm);
                g.appendChild(d);
              }
            }
            function resizeOne(file){
              return new Promise(function(resolve){
                if(typeof createImageBitmap!=='function'){resolve(file);return;}
                createImageBitmap(file).then(function(bmp){
                  var mw=1920,mh=1080,w=bmp.width,h=bmp.height,s=1;
                  if(w>mw||h>mh){s=Math.max(mw/w,mh/h);if(s>1)s=1;}
                  var cw=Math.round(w*s),ch=Math.round(h*s);
                  var c=document.createElement('canvas');c.width=cw;c.height=ch;
                  c.getContext('2d').drawImage(bmp,0,0,cw,ch);
                  c.toBlob(function(b){resolve(b||file);},'image/jpeg',0.92);
                }).catch(function(){resolve(file);});
              });
            }
            async function sendFiles(){
              if(!queue.length||busy)return;
              busy=true;
              document.getElementById('bf').disabled=true;
              var pr=document.getElementById('prog'),pb=document.getElementById('pbar');
              pr.className='prog on';pb.style.width='6%';
              var items=queue.slice(),ok=0;
              for(var i=0;i<items.length;i++){
                try{
                  var blob=await resizeOne(items[i].file);
                  var r=await fetch('/upload',{method:'POST',body:blob});
                  if(r.ok)ok++;
                }catch(e){}
                pb.style.width=Math.round(((i+1)/items.length)*100)+'%';
              }
              busy=false;
              setTimeout(function(){pr.className='prog';pb.style.width='0%';},450);
              clearQ();
              if(ok>0){
                showToast(MSG_DONE+(items.length>1?' ('+ok+'/'+items.length+')':''),true);
                loadTv();
              }else{
                showToast(MSG_ERR,false);
              }
            }
            function onUrlInput(){
              var u=document.getElementById('u').value.trim();
              document.getElementById('uclr').className='uclr'+(u?' on':'');
              var valid=/^https?:\/\/.+/i.test(u);
              document.getElementById('bu').disabled=!valid||busy;
              var box=document.getElementById('uprev'),im=document.getElementById('uimg');
              if(!valid){box.className='uprev';im.removeAttribute('src');return;}
              im.onload=function(){box.className='uprev ok';};
              im.onerror=function(){box.className='uprev';};
              im.src=u;
            }
            function clearUrl(){
              document.getElementById('u').value='';
              onUrlInput();
            }
            function sendUrl(){
              var u=document.getElementById('u').value.trim();
              if(!u||busy)return;
              busy=true;document.getElementById('bu').disabled=true;
              fetch('/url',{method:'POST',body:u}).then(function(r){
                busy=false;
                return r.text().then(function(t){
                  if(r.ok){clearUrl();loadTv();showToast(t||MSG_DONE,true);}
                  else{onUrlInput();showToast(t||MSG_ERR,false);}
                });
              }).catch(function(){busy=false;onUrlInput();showToast(MSG_ERR,false);});
            }
            function applyTv(fn){
              fetch('/apply',{method:'POST',body:fn}).then(function(r){
                if(r.ok){showToast(MSG_DONE,true);loadTv();}else{showToast(MSG_ERR,false);}
              }).catch(function(){showToast(MSG_ERR,false);});
            }
            function delTv(ev,fn){
              ev.stopPropagation();
              fetch('/delete',{method:'POST',body:fn}).then(function(r){
                if(r.ok){showToast(MSG_DEL,true);loadTv();}else{showToast(MSG_ERR,false);}
              }).catch(function(){showToast(MSG_ERR,false);});
            }
            function loadTv(){
              fetch('/list').then(function(r){return r.json();}).then(function(d){
                var items=(d&&d.items)||[],act=(d&&d.active)||'';
                document.getElementById('tvcnt').innerText=items.length;
                var box=document.getElementById('tvbox');
                if(!items.length){box.innerHTML='<div class="empty">'+LBL_EMPTY+'</div>';return;}
                var g=document.createElement('div');g.className='tvgrid';
                for(var i=items.length-1;i>=0;i--){
                  (function(it){
                    var isA=it.file===act;
                    var el=document.createElement('div');
                    el.className='tvitem'+(isA?' act':'');
                    el.onclick=function(){applyTv(it.file);};
                    var im=document.createElement('img');
                    im.src='/thumb/'+encodeURIComponent(it.file);
                    im.loading='lazy';
                    el.appendChild(im);
                    if(isA){
                      var bd=document.createElement('div');bd.className='tvbadge';bd.innerText=LBL_ACT;el.appendChild(bd);
                    }
                    var dl=document.createElement('button');dl.className='tvdel';
                    dl.innerHTML='<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><path d="M3 6h18"/><path d="M8 6V4h8v2"/><path d="M19 6l-1 14H6L5 6"/></svg>';
                    dl.onclick=function(ev){delTv(ev,it.file);};
                    el.appendChild(dl);
                    var gr=document.createElement('div');gr.className='tvgrad';
                    var nm=document.createElement('span');nm.className='tvnm';
                    nm.innerText=LBL_CUSTOM+' #'+it.index;
                    gr.appendChild(nm);
                    el.appendChild(gr);
                    g.appendChild(el);
                  })(items[i]);
                }
                box.innerHTML='';box.appendChild(g);
              }).catch(function(){});
            }
            loadTv();
            </script></body></html>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(html)
        out.flush()
        return null
    }
}

private fun TvWallpaper.decodeAndSaveNewCustomImage(context: Context, bytes: ByteArray): String? {
    if (bytes.size < 32) return null
    ensureMigrated(context)
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_CUSTOM_W && bounds.outHeight / (sample * 2) >= MAX_CUSTOM_H) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null

        val exifDegrees = readJpegOrientationDegrees(bytes)
        val scale = min(
            1f,
            max(
                MAX_CUSTOM_W.toFloat() / (if (exifDegrees == 90 || exifDegrees == 270) decoded.height else decoded.width),
                MAX_CUSTOM_H.toFloat() / (if (exifDegrees == 90 || exifDegrees == 270) decoded.width else decoded.height),
            ),
        )
        if (exifDegrees != 0 || scale < 0.999f) {
            val m = Matrix()
            if (exifDegrees != 0) m.postRotate(exifDegrees.toFloat())
            if (scale < 0.999f) m.postScale(scale, scale)
            val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
            if (transformed !== decoded) {
                decoded.recycle()
                decoded = transformed
            }
        }

        val dir = wallpapersDir(context)
        val seq = uploadSeq.getAndIncrement()
        val fileName = String.format(java.util.Locale.US, "wp_%013d_%03d.jpg", System.currentTimeMillis(), seq)
        val dest = File(dir, fileName)
        val tmp = File(dir, "$fileName.tmp")
        FileOutputStream(tmp).use { fos ->
            if (!decoded.compress(Bitmap.CompressFormat.JPEG, 92, fos)) return null
        }
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        writeBitmapThumb(decoded, File(dir, "$THUMB_PREFIX$fileName"))
        invalidateCaches()
        rawCustomCache.put("$fileName|${dest.lastModified()}", decoded)
        "$CUSTOM_PREFIX$fileName"
    }.getOrNull()
}

internal fun TvWallpaper.ensureThumbForFile(sourceFile: File, thumbFile: File) {
    if (thumbFile.isFile && thumbFile.length() > 128L) return
    if (!sourceFile.isFile) return
    runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= THUMB_W && bounds.outHeight / (sample * 2) >= THUMB_H) {
            sample *= 2
        }
        val bmp = BitmapFactory.decodeFile(
            sourceFile.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: return
        writeBitmapThumb(bmp, thumbFile)
        bmp.recycle()
    }
}

private fun TvWallpaper.writeBitmapThumb(src: Bitmap, thumbFile: File) {
    runCatching {
        val thumb = Bitmap.createBitmap(THUMB_W, THUMB_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(thumb)
        val scale = max(THUMB_W.toFloat() / src.width.toFloat(), THUMB_H.toFloat() / src.height.toFloat())
        val dx = (THUMB_W - src.width * scale) * 0.5f
        val dy = (THUMB_H - src.height * scale) * 0.5f
        val m = Matrix().apply {
            postScale(scale, scale)
            postTranslate(dx, dy)
        }
        c.drawBitmap(src, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        FileOutputStream(thumbFile).use { fos ->
            thumb.compress(Bitmap.CompressFormat.JPEG, 85, fos)
        }
        thumb.recycle()
    }
}

/** Minimal pure-Kotlin JPEG EXIF orientation reader (tag 0x0112) so phone photos never appear rotated. */
private fun readJpegOrientationDegrees(data: ByteArray): Int {
    if (data.size < 14 || (data[0].toInt() and 0xFF) != 0xFF || (data[1].toInt() and 0xFF) != 0xD8) return 0
    var offset = 2
    while (offset + 4 < data.size && (data[offset].toInt() and 0xFF) == 0xFF) {
        val marker = data[offset + 1].toInt() and 0xFF
        if (marker == 0xDA || marker == 0xD9) break
        val segLen = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
        if (segLen < 2 || offset + 2 + segLen > data.size) break
        if (marker == 0xE1 && segLen >= 14) {
            val exifStart = offset + 4
            if (data[exifStart] == 'E'.code.toByte() &&
                data[exifStart + 1] == 'x'.code.toByte() &&
                data[exifStart + 2] == 'i'.code.toByte() &&
                data[exifStart + 3] == 'f'.code.toByte()
            ) {
                val tiff = exifStart + 6
                val little = data[tiff] == 'I'.code.toByte() && data[tiff + 1] == 'I'.code.toByte()
                fun u16(p: Int): Int {
                    if (p + 2 > data.size) return 0
                    val b0 = data[p].toInt() and 0xFF
                    val b1 = data[p + 1].toInt() and 0xFF
                    return if (little) (b1 shl 8) or b0 else (b0 shl 8) or b1
                }
                fun u32(p: Int): Int {
                    if (p + 4 > data.size) return 0
                    return if (little) {
                        (data[p].toInt() and 0xFF) or
                            ((data[p + 1].toInt() and 0xFF) shl 8) or
                            ((data[p + 2].toInt() and 0xFF) shl 16) or
                            ((data[p + 3].toInt() and 0xFF) shl 24)
                    } else {
                        ((data[p].toInt() and 0xFF) shl 24) or
                            ((data[p + 1].toInt() and 0xFF) shl 16) or
                            ((data[p + 2].toInt() and 0xFF) shl 8) or
                            (data[p + 3].toInt() and 0xFF)
                    }
                }
                val ifdOffset = tiff + u32(tiff + 4)
                val count = u16(ifdOffset)
                for (i in 0 until count.coerceAtMost(64)) {
                    val entry = ifdOffset + 2 + i * 12
                    if (entry + 12 > data.size) break
                    if (u16(entry) == 0x0112) {
                        return when (u16(entry + 8)) {
                            3 -> 180
                            6 -> 90
                            8 -> 270
                            else -> 0
                        }
                    }
                }
            }
        }
        offset += 2 + segLen
    }
    return 0
}

private fun httpStatusText(status: Int): String = when (status) {
    200 -> "200 OK"
    404 -> "404 Not Found"
    else -> "400 Bad Request"
}

private fun writePlainResponse(out: java.io.OutputStream, status: Int, text: String) {
    writeBytesResponse(out, status, "text/plain; charset=utf-8", text.toByteArray(Charsets.UTF_8))
}

private fun writeJsonResponse(out: java.io.OutputStream, status: Int, json: String) {
    writeBytesResponse(out, status, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8), cacheHeader = "no-store")
}

private fun writeBytesResponse(
    out: java.io.OutputStream,
    status: Int,
    contentType: String,
    bytes: ByteArray,
    cacheHeader: String? = null,
) {
    val sb = StringBuilder()
    sb.append("HTTP/1.1 ").append(httpStatusText(status)).append("\r\n")
    sb.append("Content-Type: ").append(contentType).append("\r\n")
    if (cacheHeader != null) {
        sb.append("Cache-Control: ").append(cacheHeader).append("\r\n")
    }
    sb.append("Content-Length: ").append(bytes.size).append("\r\n")
    sb.append("Connection: close\r\n\r\n")
    out.write(sb.toString().toByteArray(Charsets.UTF_8))
    out.write(bytes)
    out.flush()
}

private fun readExactBytes(input: InputStream, length: Int): ByteArray? {
    val buf = ByteArray(length)
    var read = 0
    while (read < length) {
        val n = input.read(buf, read, length - read)
        if (n <= 0) return null
        read += n
    }
    return buf
}

private fun readBoundedStream(input: InputStream, maxBytes: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray().takeIf { it.isNotEmpty() }
}

private fun readHttpLine(input: InputStream): String? {
    val sb = StringBuilder()
    while (true) {
        val b = input.read()
        if (b == -1) return if (sb.isEmpty()) null else sb.toString()
        if (b == '\n'.code) {
            if (sb.isNotEmpty() && sb.last() == '\r') sb.setLength(sb.length - 1)
            return sb.toString()
        }
        sb.append(b.toChar())
    }
}

private fun findLocalIpAddress(): String? {
    return runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()
}

private fun escapeHtml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun escapeJs(s: String): String =
    s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ")

