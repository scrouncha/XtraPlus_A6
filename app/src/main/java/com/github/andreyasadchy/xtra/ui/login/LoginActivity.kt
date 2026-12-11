package com.github.andreyasadchy.xtra.ui.login

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.content.res.use
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebResourceErrorCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.XtraModule
import com.github.andreyasadchy.xtra.databinding.ActivityLoginBinding
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.applyTheme
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.regex.Pattern
import kotlin.math.roundToInt

class LoginActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.github.andreyasadchy.xtra.ui.view.TvUi.wrapTvContext(newBase))
    }

    override fun applyOverrideConfiguration(overrideConfiguration: android.content.res.Configuration?) {
        com.github.andreyasadchy.xtra.ui.view.TvUi.enforceTvUiMode(overrideConfiguration)
        super.applyOverrideConfiguration(overrideConfiguration)
    }

    lateinit var xtraModule: XtraModule

    private val tokenPattern = Pattern.compile("token=(.+?)(?=&)")
    private var helixToken: String? = null
    private var gqlClientId: String? = null
    private var gqlToken: String? = null
    private var gqlWebClientId: String? = null
    private var gqlWebToken: String? = null
    private var userId: String? = null
    private var userLogin: String? = null
    private var readHeaders = false
    private var checkUrl = false

    private val isTv by lazy { resources.getBoolean(R.bool.isTv) }

    /** TV: the page of the account, shown over the login steps. */
    private var tvScreen: androidx.compose.ui.platform.ComposeView? = null
    private val tvStatus = androidx.compose.runtime.mutableStateOf(TvLoginStatus(code = false, page = false, username = null))

    /** TV: something was saved or removed, the app reloads when the page closes. */
    private var tvChanged = false

    /** TV: 0 the page of the account, 1 the code, 2 the Twitch page. */
    private var tvStep = 0
    private var codeJob: kotlinx.coroutines.Job? = null
    private var startPageLogin: (() -> Unit)? = null
    private var webViewRendererDead = false
    private var webViewSoftwareRetryUsed = false
    private var activeWebView: WebView? = null

    companion object {

        /**
         * TV: the remote on the page where Twitch asks to authorize the app. Up / down scroll the page like a finger
         * would, whatever part of it scrolls; a link or button that is on the screen is selected on the way (a frame
         * drawn over it), OK presses it. Nothing here depends on the names Twitch gives to its buttons, nor on what
         * the page does with the focus.
         */
        private val TV_AUTHORIZE_JS = """
            (function() {
                if (window.__xtraTv) return;
                var frame = document.createElement('div');
                frame.style.cssText = 'position:fixed;z-index:2147483647;pointer-events:none;display:none;border:4px solid #9147ff;' +
                    'border-radius:8px;box-shadow:0 0 0 5px rgba(145,71,255,.35);box-sizing:border-box';
                document.documentElement.appendChild(frame);
                var current = null;
                var lastFocused = null;
                function shown(e) {
                    var r = e.getBoundingClientRect();
                    var c = getComputedStyle(e);
                    return r.width > 0 && r.height > 0 && c.visibility !== 'hidden' && c.display !== 'none';
                }
                function onScreen(e) {
                    var r = e.getBoundingClientRect();
                    return r.top >= 0 && r.bottom <= window.innerHeight;
                }
                function items() {
                    var all = document.querySelectorAll('a[href],button,input:not([type=hidden]),select,textarea,[role=button]');
                    var list = [];
                    for (var i = 0; i < all.length; i++) {
                        var e = all[i];
                        if (!e.disabled && shown(e)) list.push(e);
                    }
                    return list;
                }
                function scrollers(step) {
                    var list = [];
                    var all = document.querySelectorAll('*');
                    for (var i = 0; i < all.length; i++) {
                        var e = all[i];
                        // the blocks of the page that scroll by themselves (the page as a whole is the window, below)
                        if (e !== document.documentElement && e !== document.body && e.scrollHeight > e.clientHeight + 8) {
                            var o = getComputedStyle(e).overflowY;
                            if (o === 'auto' || o === 'scroll') {
                                var room = step > 0 ? e.scrollTop + e.clientHeight < e.scrollHeight - 2 : e.scrollTop > 0;
                                if (room) list.push(e);
                            }
                        }
                    }
                    var height = Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0);
                    var y = window.pageYOffset || 0;
                    if (step > 0 ? y + window.innerHeight < height - 2 : y > 0) list.push(window);
                    return list;
                }
                function place() {
                    if (current && current.isConnected && shown(current)) {
                        var r = current.getBoundingClientRect();
                        frame.style.display = 'block';
                        frame.style.left = (r.left - 6) + 'px';
                        frame.style.top = (r.top - 6) + 'px';
                        frame.style.width = (r.width + 12) + 'px';
                        frame.style.height = (r.height + 12) + 'px';
                    } else {
                        frame.style.display = 'none';
                    }
                }
                setInterval(place, 60);
                function select(e, bring) {
                    current = e;
                    lastFocused = e;
                    try { e.focus({preventScroll: true}); } catch (x) {}
                    if (bring) e.scrollIntoView({block: 'center', inline: 'nearest'});
                    place();
                }
                window.__xtraTv = {
                    move: function(step) {
                        var list = items();
                        // the page (or left / right) moved the focus itself: from there
                        var active = document.activeElement;
                        if (active && active !== lastFocused && list.indexOf(active) >= 0) {
                            current = active;
                            lastFocused = active;
                        }
                        var index = current ? list.indexOf(current) : -1;
                        var next = null;
                        if (index >= 0) {
                            next = list[index + step] || null;
                        } else {
                            // nothing selected yet: the first one on the screen, in the direction asked
                            for (var i = step > 0 ? 0 : list.length - 1; i >= 0 && i < list.length; i += step) {
                                var r = list[i].getBoundingClientRect();
                                if (step > 0 ? r.top >= 0 : r.bottom <= window.innerHeight) { next = list[i]; break; }
                            }
                        }
                        if (next && onScreen(next)) {
                            select(next, false);
                            return;
                        }
                        var s = scrollers(step);
                        if (s.length) {
                            var dy = step * Math.round(window.innerHeight * 0.4);
                            for (var j = 0; j < s.length; j++) {
                                try { s[j].scrollBy({top: dy, behavior: 'smooth'}); } catch (x) {
                                    if (s[j] === window) window.scrollBy(0, dy); else s[j].scrollTop += dy;
                                }
                            }
                            return;
                        }
                        // the end of what scrolls: the next one all the same, brought on the screen
                        if (next) select(next, true);
                    },
                    /** The page has a field to type in: its keys are left to it. */
                    form: function() {
                        var all = document.querySelectorAll('input,textarea');
                        for (var i = 0; i < all.length; i++) {
                            var e = all[i];
                            var type = (e.type || 'text').toLowerCase();
                            if (['hidden', 'submit', 'button', 'checkbox', 'radio', 'image', 'reset'].indexOf(type) < 0 && !e.disabled && shown(e)) return true;
                        }
                        // a captcha (shown in a frame of its own, out of reach from here) too
                        var frames = document.querySelectorAll('iframe');
                        for (var j = 0; j < frames.length; j++) {
                            var r = frames[j].getBoundingClientRect();
                            if (r.width > 60 && r.height > 60 && shown(frames[j])) return true;
                        }
                        return false;
                    },
                    click: function() {
                        var e = current && current.isConnected ? current : document.activeElement;
                        if (!e || e === document.body) return;
                        var tag = (e.tagName || '').toLowerCase();
                        if (tag === 'input' && ['submit', 'button', 'checkbox', 'radio'].indexOf(e.type) < 0 || tag === 'textarea' || tag === 'select') {
                            e.focus();
                        } else {
                            e.click();
                        }
                    }
                };
            })();
        """.trimIndent()
        /** The tokens were refused by Twitch: all of them are removed before the page opens. */
        const val EXTRA_EXPIRED = "tv_login_expired"
        /** Mobile: launch the device-code flow directly without clearing existing web tokens. */
        const val EXTRA_CODE_ONLY = "mobile_code_only"
    }

    private lateinit var binding: ActivityLoginBinding
    private var codeOnlyMode = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        xtraModule = (application as XtraApp).xtraModule
        applyTheme()
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = insets.top
                leftMargin = insets.left
                rightMargin = insets.right
                bottomMargin = insets.bottom
            }
            windowInsets
        }
        with(binding) {
            val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
            val helixHeaders = TwitchApiHelper.getHelixHeaders(this@LoginActivity)
            val helixClientId = helixHeaders[C.HEADER_CLIENT_ID]
            val oldHelixToken = helixHeaders[C.HEADER_TOKEN]?.removePrefix("Bearer ")
            val gqlHeaders = TwitchApiHelper.getGQLHeaders(this@LoginActivity, true)
            val oldGQLToken = gqlHeaders[C.HEADER_TOKEN]?.removePrefix("OAuth ")
            val oldGQLWebToken = tokenPrefs().getString(C.GQL_TOKEN_WEB, null)
            codeOnlyMode = !isTv && intent.getBooleanExtra(EXTRA_CODE_ONLY, false)
            // TV and mobile code-only mode keep existing tokens from the other login method;
            // everything is removed only on full re-login or when Twitch refused the tokens.
            val clearOld = (!isTv && !codeOnlyMode) || intent.getBooleanExtra(EXTRA_EXPIRED, false)
            if (clearOld && (!oldGQLToken.isNullOrBlank() || !oldHelixToken.isNullOrBlank() || !oldGQLWebToken.isNullOrBlank())) {
                logoutAll(networkLibrary)
            }
            if (prefs().getString(C.GQL_CLIENT_ID2, "kd1unb4b3q4t58fwlpcbzcbnm76a8fp") == "kd1unb4b3q4t58fwlpcbzcbnm76a8fp") {
                prefs().edit {
                    putString(C.GQL_CLIENT_ID2, "ue6666qo983tsx6so1t0vnawi233wa")
                    putString(C.GQL_REDIRECT2, "https://www.twitch.tv/settings/connections")
                }
            }
            val apiSetting = prefs().getString(C.API_LOGIN, "0")?.toInt() ?: 0
            val helixRedirect = prefs().getString(C.HELIX_REDIRECT, null)?.takeIf { it.isNotBlank() } ?: "https://localhost"
            val helixScopes = listOf(
                "channel:edit:commercial", // channels/commercial
                "channel:manage:broadcast", // streams/markers
                "channel:manage:moderators", // moderation/moderators
                "channel:manage:raids", // raids
                "channel:manage:vips", // channels/vips
                "channel:moderate",
                "chat:edit", // irc
                "chat:read", // irc
                "moderator:manage:announcements", // chat/announcements
                "moderator:manage:banned_users", // moderation/bans
                "moderator:manage:chat_messages", // moderation/chat
                "moderator:manage:chat_settings", // chat/settings
                "moderator:read:chatters", // chat/chatters
                "moderator:read:followers", // channels/followers
                "user:manage:chat_color", // chat/color
                "user:manage:whispers", // whispers
                "user:read:chat",
                "user:read:emotes", // chat/emotes/user
                "user:read:follows", // streams/followed, channels/followed
                "user:write:chat", // chat/messages
            )
            val helixAuthUrl = "https://id.twitch.tv/oauth2/authorize".toUri().buildUpon().apply {
                appendQueryParameter("response_type", "token")
                appendQueryParameter("client_id", helixClientId)
                appendQueryParameter("redirect_uri", helixRedirect)
                appendQueryParameter("scope", helixScopes.joinToString(" "))
            }.build().toString()
            if (!isTv && !codeOnlyMode) {
                webView.visibility = View.VISIBLE
                textZoom.visibility = View.VISIBLE
                havingTrouble.visibility = View.VISIBLE
            }
            setupButtons(networkLibrary, helixClientId, helixAuthUrl)
            if (isTv) {
                setupTvScreen(networkLibrary, helixClientId, helixAuthUrl)
            }
            CookieManager.getInstance().removeAllCookies(null)
            activeWebView = webView
            val isLightTheme = obtainStyledAttributes(intArrayOf(androidx.appcompat.R.attr.isLightTheme)).use {
                it.getBoolean(0, false)
            }
            fun configureLoginWebView(target: WebView, softwareFallback: Boolean) {
                @Suppress("DEPRECATION")
                if (!isLightTheme && !softwareFallback && (!isTv || android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q)) {
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                        WebSettingsCompat.setForceDark(target.settings, WebSettingsCompat.FORCE_DARK_ON)
                    }
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                        WebSettingsCompat.setForceDarkStrategy(target.settings, WebSettingsCompat.DARK_STRATEGY_WEB_THEME_DARKENING_ONLY)
                    }
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    target.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                    if (isTv) {
                        target.defaultFocusHighlightEnabled = false
                    }
                }
                if (softwareFallback) {
                    target.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                }
                target.isFocusable = true
                target.isFocusableInTouchMode = true
                target.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    builtInZoomControls = true
                    displayZoomControls = false
                    if (isTv) {
                        cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
                    }
                    if (softwareFallback) {
                        // Lighter mobile Twitch login flow ONLY after a Chromium WebView renderer crash (e.g. Fire OS 7)
                        userAgentString = "Mozilla/5.0 (Linux; Android 9; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.210 Mobile Safari/537.36"
                    }
                }
                target.webChromeClient = WebChromeClient()
            }
            configureLoginWebView(webView, softwareFallback = false)
            val loginClient = object : WebViewClientCompat() {

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: android.webkit.RenderProcessGoneDetail,
                ): Boolean {
                    // Prevent Android/Fire OS from killing the whole app process when the WebView renderer OOMs or crashes
                    val parent = view.parent as? ViewGroup
                    val oldIndex = parent?.indexOfChild(view) ?: -1
                    val oldParams = view.layoutParams
                    val wasReadingHeaders = readHeaders
                    val wasCheckingUrl = checkUrl
                    parent?.removeView(view)
                    runCatching { view.destroy() }
                    if (activeWebView === view) {
                        activeWebView = null
                    }
                    if (tvRemotePageView === view) {
                        tvRemotePageView = null
                        tvRemotePage = false
                    }

                    // 1st crash only (never triggered on devices without WebView crashes):
                    // Recreate a fresh WebView in software rendering mode with lighter mobile Twitch login + full TV remote focus.
                    if (!webViewSoftwareRetryUsed && parent != null && !isFinishing && !isDestroyed) {
                        webViewSoftwareRetryUsed = true
                        runCatching { coil3.SingletonImageLoader.get(applicationContext).memoryCache?.clear() }
                        val freshView = runCatching { WebView(this@LoginActivity) }.getOrNull()
                        if (freshView != null) {
                            freshView.id = R.id.webView
                            freshView.visibility = View.VISIBLE
                            configureLoginWebView(freshView, softwareFallback = true)
                            freshView.webViewClient = this
                            if (oldIndex >= 0 && oldParams != null) {
                                parent.addView(freshView, oldIndex, oldParams)
                            } else if (oldParams != null) {
                                parent.addView(freshView, oldParams)
                            } else {
                                parent.addView(freshView)
                            }
                            activeWebView = freshView
                            readHeaders = wasReadingHeaders
                            checkUrl = wasCheckingUrl || (!wasReadingHeaders && apiSetting != 1)
                            Toast.makeText(
                                this@LoginActivity,
                                getString(R.string.login_webview_retrying_light),
                                Toast.LENGTH_LONG,
                            ).show()
                            freshView.requestFocus()
                            val retryUrl = if (readHeaders || apiSetting == 1) {
                                "https://m.twitch.tv/login"
                            } else {
                                helixAuthUrl
                            }
                            freshView.loadUrl(retryUrl)
                            return true
                        }
                    }

                    webViewRendererDead = true
                    readHeaders = false
                    checkUrl = false
                    Toast.makeText(
                        this@LoginActivity,
                        getString(R.string.login_webview_crashed),
                        Toast.LENGTH_LONG,
                    ).show()
                    if (isTv) {
                        tvStep = 1
                        tvScreen?.visibility = View.GONE
                        setupExternalCodeLogin(networkLibrary, helixClientId, helixAuthUrl)
                    } else {
                        setupExternalCodeLogin(networkLibrary, helixClientId, helixAuthUrl)
                    }
                    return true
                }

                override fun shouldInterceptRequest(view: WebView, webViewRequest: WebResourceRequest): WebResourceResponse? {
                    // only the GQL requests of the Twitch page carry its token, the other requests (captcha, third parties) are ignored
                    if (readHeaders && webViewRequest.url.host == "gql.twitch.tv") {
                        val token = webViewRequest.requestHeaders.entries.find {
                            it.key.equals(C.HEADER_TOKEN, true) && !it.value.equals("undefined", true)
                        }?.value?.removePrefix("OAuth ")
                        if (!token.isNullOrBlank()) {
                            val clientId = webViewRequest.requestHeaders.entries.find { it.key.equals(C.HEADER_CLIENT_ID, true) }?.value
                            readHeaders = false
                            lifecycleScope.launch {
                                val valid = validateGQLToken(networkLibrary, clientId, token)
                                if (prefs().getBoolean(C.ENABLE_INTEGRITY, false)) {
                                    if (valid) {
                                        TwitchApiHelper.checkedValidation = true
                                        tokenPrefs().edit {
                                            putLong(C.INTEGRITY_EXPIRATION, 0)
                                            putString(C.GQL_HEADERS, JSONObject(mapOf(
                                                C.HEADER_CLIENT_ID to clientId,
                                                C.HEADER_TOKEN to "OAuth $token"
                                            )).toString())
                                            if (!helixToken.isNullOrBlank()) {
                                                putString(C.TOKEN, helixToken)
                                            }
                                            putString(C.USER_ID, userId)
                                            putString(C.USERNAME, userLogin)
                                        }
                                        setResult(RESULT_OK)
                                        finish()
                                    } else {
                                        if (!helixToken.isNullOrBlank()) {
                                            done()
                                        } else {
                                            error()
                                            readHeaders = true
                                            view.loadUrl("https://www.twitch.tv/login")
                                        }
                                    }
                                } else {
                                    if (valid && isTv) {
                                        // TV: back to the page of the account, the code is its other choice
                                        gqlWebClientId = clientId
                                        gqlWebToken = token
                                        done()
                                    } else if (valid) {
                                        gqlWebClientId = clientId
                                        gqlWebToken = token
                                        var getTvToken = false
                                        this@LoginActivity.getAlertDialogBuilder()
                                            .setMessage(getString(R.string.external_tv_login_message))
                                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                                getTvToken = true
                                            }
                                            .setNegativeButton(getString(android.R.string.cancel), null)
                                            .setOnDismissListener {
                                                if (getTvToken) {
                                                    setupExternalCodeLogin(networkLibrary, helixClientId, helixAuthUrl)
                                                } else {
                                                    done()
                                                }
                                            }
                                            .show()
                                    } else {
                                        if (!helixToken.isNullOrBlank()) {
                                            done()
                                        } else {
                                            error()
                                            readHeaders = true
                                            view.loadUrl("https://www.twitch.tv/login")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    return super.shouldInterceptRequest(view, webViewRequest)
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (checkUrl && request.url.toString().startsWith(helixRedirect)) {
                        loginIfValidUrl(request.url.toString(), networkLibrary, helixClientId, helixAuthUrl, apiSetting)
                    }
                    return super.shouldOverrideUrlLoading(view, request)
                }

                @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.SHOULD_OVERRIDE_WITH_REDIRECTS)) {
                        if (checkUrl && url != null && url.startsWith(helixRedirect)) {
                            loginIfValidUrl(url, networkLibrary, helixClientId, helixAuthUrl, apiSetting)
                        }
                    }
                    return super.shouldOverrideUrlLoading(view, url)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceErrorCompat) {
                    super.onReceivedError(view, request, error)
                    if (request.isForMainFrame) {
                        val errorCode = if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_RESOURCE_ERROR_GET_CODE)) {
                            error.errorCode
                        } else null
                        val errorMessage = if (errorCode == ERROR_FAILED_SSL_HANDSHAKE) {
                            getString(R.string.browser_workaround)
                        } else {
                            getString(R.string.error, "${errorCode ?: ""} ${
                                if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_RESOURCE_ERROR_GET_DESCRIPTION)) {
                                    error.description
                                } else ""
                            }")
                        }
                        val html = "<html><body><div align=\"center\">$errorMessage</div></body>"
                        view.loadUrl("about:blank")
                        view.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                    }
                }

                @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                    super.onReceivedError(view, errorCode, description, failingUrl)
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.RECEIVE_WEB_RESOURCE_ERROR)) {
                        val errorMessage = if (errorCode == ERROR_FAILED_SSL_HANDSHAKE) {
                            getString(R.string.browser_workaround)
                        } else {
                            getString(R.string.error, "$errorCode $description")
                        }
                        val html = "<html><body><div align=\"center\">$errorMessage</div></body>"
                        view?.loadUrl("about:blank")
                        view?.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                    }
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (isTv && view != null && !webViewRendererDead) {
                        // the page is made after it is loaded: looked at a few times
                        checkTvRemotePage(view)
                        view.postDelayed({ if (!webViewRendererDead) checkTvRemotePage(view) }, 600L)
                        view.postDelayed({ if (!webViewRendererDead) checkTvRemotePage(view) }, 1800L)
                    }
                }
            }
            webView.webViewClient = loginClient
            startPageLogin = {
                val targetView = activeWebView
                if (targetView != null && !webViewRendererDead) {
                    val loginUrl = if (webViewSoftwareRetryUsed) "https://m.twitch.tv/login" else "https://www.twitch.tv/login"
                    if (apiSetting == 1) {
                        readHeaders = true
                        targetView.loadUrl(loginUrl)
                    } else {
                        checkUrl = true
                        targetView.loadUrl(helixAuthUrl)
                    }
                }
            }
            if (!isTv) {
                if (codeOnlyMode) {
                    setupExternalCodeLogin(networkLibrary, helixClientId, helixAuthUrl)
                } else {
                    startPageLogin?.invoke()
                }
            }
        }
    }

    private fun currentTvStatus(): TvLoginStatus {
        val tokens = tokenPrefs()
        return TvLoginStatus(
            code = !tokens.getString(C.GQL_TOKEN2, null).isNullOrBlank(),
            page = !tokens.getString(C.TOKEN, null).isNullOrBlank() || !tokens.getString(C.GQL_TOKEN_WEB, null).isNullOrBlank(),
            username = tokens.getString(C.USERNAME, null)?.takeIf { it.isNotBlank() },
            shown = tvStatus.value.shown + 1
        )
    }

    private fun setupTvScreen(networkLibrary: String?, helixClientId: String?, helixAuthUrl: String) {
        val view = com.github.andreyasadchy.xtra.ui.tv.TvDialogs.composeView(this) {
            TvLoginScreen(
                status = tvStatus.value,
                onCode = {
                    resetLogin()
                    tvStep = 1
                    tvScreen?.visibility = View.GONE
                    setupExternalCodeLogin(networkLibrary, helixClientId, helixAuthUrl)
                },
                onPage = {
                    resetLogin()
                    val currentWebView = activeWebView
                    if (webViewRendererDead || currentWebView == null) {
                        tvStep = 1
                        tvScreen?.visibility = View.GONE
                        setupExternalCodeLogin(networkLibrary, helixClientId, helixAuthUrl)
                        return@TvLoginScreen
                    }
                    // Free Home/thumbnail RAM before Chromium WebView loads Twitch login (crucial on 2GB Fire TV sticks)
                    runCatching { coil3.SingletonImageLoader.get(applicationContext).memoryCache?.clear() }
                    tvStep = 2
                    tvScreen?.visibility = View.GONE
                    CookieManager.getInstance().removeAllCookies(null)
                    with(binding) {
                        currentWebView.visibility = View.VISIBLE
                        textZoom.visibility = View.GONE
                        havingTrouble.visibility = View.GONE
                        havingTrouble.isClickable = false
                        havingTrouble.isFocusable = false
                        currentWebView.requestFocus()
                    }
                    startPageLogin?.invoke()
                },
                onLogout = {
                    val activeKey = com.github.andreyasadchy.xtra.ui.tv.TvAccounts.activeAccountKey(this)
                    if (activeKey != null) {
                        com.github.andreyasadchy.xtra.ui.tv.TvAccounts.removeAccount(this, activeKey)
                    } else {
                        logoutAll(networkLibrary)
                    }
                    tvChanged = true
                    com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this, R.string.tv_login_logged_out, Toast.LENGTH_SHORT).show()
                    tvStatus.value = currentTvStatus()
                },
                onDone = { finishTv() },
                onGuest = {
                    com.github.andreyasadchy.xtra.ui.tv.TvAccounts.switchToGuest(this)
                    tvChanged = true
                    com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this, R.string.tv_accounts_switched_guest, Toast.LENGTH_SHORT).show()
                    finishTv()
                },
            )
        }
        view.isFocusable = false
        binding.root.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        view.elevation = 100f
        tvScreen = view
        tvStatus.value = currentTvStatus()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (tvStep != 0) {
                    showTvScreen()
                } else {
                    finishTv()
                }
            }
        })
    }

    /** TV: stops the login under way and shows the page of the account again, with what is saved now. */
    private fun showTvScreen() {
        tvStep = 0
        codeJob?.cancel()
        codeJob = null
        readHeaders = false
        checkUrl = false
        with(binding) {
            if (!webViewRendererDead) {
                activeWebView?.stopLoading()
                activeWebView?.loadUrl("about:blank")
                activeWebView?.visibility = View.GONE
            }
            textZoom.visibility = View.GONE
            havingTrouble.visibility = View.GONE
            progressBar.visibility = View.GONE
            codeText.visibility = View.GONE
            codeText.text = getString(R.string.loading)
            copyCode.visibility = View.GONE
            openUrl.visibility = View.GONE
            next.visibility = View.GONE
        }
        tvScreen?.visibility = View.VISIBLE
        tvStatus.value = currentTvStatus()
    }

    private fun finishTv() {
        setResult(if (tvChanged) RESULT_OK else RESULT_CANCELED)
        finish()
    }

    private fun resetLogin() {
        helixToken = null
        gqlClientId = null
        gqlToken = null
        gqlWebClientId = null
        gqlWebToken = null
        userId = null
        userLogin = null
    }

    /** Removes every token of the account and revokes them at Twitch. */
    private fun logoutAll(networkLibrary: String?) {
        val helixHeaders = TwitchApiHelper.getHelixHeaders(this)
        val helixClientId = helixHeaders[C.HEADER_CLIENT_ID]
        val oldHelixToken = helixHeaders[C.HEADER_TOKEN]?.removePrefix("Bearer ")
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(this, true)
        val oldGQLToken = gqlHeaders[C.HEADER_TOKEN]?.removePrefix("OAuth ")
        val oldGQLWebToken = tokenPrefs().getString(C.GQL_TOKEN_WEB, null)
        TwitchApiHelper.checkedValidation = false
        tokenPrefs().edit {
            putString(C.TOKEN, null)
            putString(C.GQL_HEADERS, null)
            putLong(C.INTEGRITY_EXPIRATION, 0)
            putString(C.GQL_TOKEN2, null)
            putString(C.GQL_TOKEN_WEB, null)
            putString(C.USER_ID, null)
            putString(C.USERNAME, null)
        }
        CookieManager.getInstance().removeAllCookies(null)
        lifecycleScope.launch {
            if (!helixClientId.isNullOrBlank() && !oldHelixToken.isNullOrBlank()) {
                try {
                    xtraModule.authRepository.revoke(networkLibrary, "client_id=${helixClientId}&token=${oldHelixToken}")
                } catch (e: Exception) {

                }
            }
            val gqlClientId = gqlHeaders[C.HEADER_CLIENT_ID]
            if (!gqlClientId.isNullOrBlank() && !oldGQLToken.isNullOrBlank() && oldGQLToken != oldGQLWebToken) {
                try {
                    xtraModule.authRepository.revoke(networkLibrary, "client_id=${gqlClientId}&token=${oldGQLToken}")
                } catch (e: Exception) {

                }
            }
            val gqlWebClientId = prefs().getString(C.GQL_CLIENT_ID_WEB, "kimne78kx3ncx6brgo4mv6wki5h1ko")
            if (!gqlWebClientId.isNullOrBlank() && !oldGQLWebToken.isNullOrBlank()) {
                try {
                    xtraModule.authRepository.revoke(networkLibrary, "client_id=${gqlWebClientId}&token=${oldGQLWebToken}")
                } catch (e: Exception) {

                }
            }
        }
    }

    private fun setupButtons(networkLibrary: String?, helixClientId: String?, helixAuthUrl: String) {
        with(binding) {
            textZoom.setOnClickListener {
                val slider = Slider(this@LoginActivity).apply {
                    value = ((activeWebView?.settings?.textZoom ?: 100).toFloat() / 100)
                }
                this@LoginActivity.getAlertDialogBuilder()
                    .setTitle(getString(R.string.text_size))
                    .setView(LinearLayout(this@LoginActivity).apply {
                        addView(slider)
                        val padding = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 10f, resources.displayMetrics).toInt()
                        setPadding(padding, 0, padding, 0)
                    })
                    .setPositiveButton(getString(android.R.string.ok)) { _, _ ->
                        activeWebView?.settings?.textZoom = (slider.value * 100).roundToInt()
                    }
                    .setNegativeButton(getString(android.R.string.cancel), null)
                    .show()
            }
            havingTrouble.setOnClickListener {
                val textInput = TextInputLayout(this@LoginActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                textInput.addView(TextInputEditText(textInput.context).apply {
                    maxLines = 2
                })
                this@LoginActivity.getAlertDialogBuilder()
                    .setMessage(getString(R.string.external_login_message))
                    .setView(LinearLayout(this@LoginActivity).apply {
                        addView(textInput)
                        val padding = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20f, resources.displayMetrics).toInt()
                        setPadding(padding, padding, padding, 0)
                    })
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val text = textInput.editText?.text
                        if (!text.isNullOrBlank()) {
                            val matcher = tokenPattern.matcher(text)
                            if (matcher.find()) {
                                val token = matcher.group(1)
                                if (!token.isNullOrBlank()) {
                                    lifecycleScope.launch {
                                        val valid = validateHelixToken(networkLibrary, helixClientId, token)
                                        if (valid && isTv) {
                                            helixToken = token
                                            done()
                                        } else if (valid) {
                                            helixToken = token
                                            var getTvToken = false
                                            this@LoginActivity.getAlertDialogBuilder()
                                                .setMessage(getString(R.string.external_tv_login_message))
                                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                                    getTvToken = true
                                                }
                                                .setNegativeButton(getString(android.R.string.cancel), null)
                                                .setOnDismissListener {
                                                    if (getTvToken) {
                                                        setupExternalCodeLogin(networkLibrary, helixClientId, helixAuthUrl)
                                                    } else {
                                                        done()
                                                    }
                                                }
                                                .show()
                                        } else {
                                            com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.invalid_url, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                } else {
                                    com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.invalid_url, Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.invalid_url, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .setNeutralButton(R.string.open_url) { _, _ ->
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, helixAuthUrl.toUri()).apply {
                                addCategory(Intent.CATEGORY_BROWSABLE)
                            }
                            startActivity(intent)
                            activeWebView?.reload()
                        } catch (e: ActivityNotFoundException) {
                            com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.no_browser_found, Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun loginIfValidUrl(url: String, networkLibrary: String?, helixClientId: String?, helixAuthUrl: String, apiSetting: Int) {
        with(binding) {
            val matcher = tokenPattern.matcher(url)
            if (matcher.find()) {
                val token = matcher.group(1)
                if (!token.isNullOrBlank()) {
                    checkUrl = false
                    activeWebView?.visibility = View.GONE
                    textZoom.visibility = View.GONE
                    havingTrouble.visibility = View.GONE
                    progressBar.visibility = View.VISIBLE
                    lifecycleScope.launch {
                        val valid = validateHelixToken(networkLibrary, helixClientId, token)
                        if (apiSetting == 0) {
                            if (valid) {
                                helixToken = token
                            }
                            activeWebView?.visibility = View.VISIBLE
                            textZoom.visibility = if (isTv) View.GONE else View.VISIBLE
                            havingTrouble.visibility = if (isTv) View.GONE else View.VISIBLE
                            progressBar.visibility = View.GONE
                            readHeaders = true
                            val loginUrl = if (webViewSoftwareRetryUsed) "https://m.twitch.tv/login" else "https://www.twitch.tv/login"
                            activeWebView?.loadUrl(loginUrl)
                        } else {
                            if (valid) {
                                helixToken = token
                                done()
                            } else {
                                error()
                                checkUrl = true
                                activeWebView?.loadUrl(helixAuthUrl)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun setupExternalCodeLogin(networkLibrary: String?, helixClientId: String?, helixAuthUrl: String) {
        with(binding) {
            activeWebView?.visibility = View.INVISIBLE
            textZoom.visibility = View.GONE
            havingTrouble.visibility = View.INVISIBLE
            val gqlClientId = prefs().getString(C.GQL_CLIENT_ID2, "kd1unb4b3q4t58fwlpcbzcbnm76a8fp")
            var deviceCode: String? = null
            var userCode: String? = null
            lifecycleScope.launch {
                try {
                    val response = xtraModule.authRepository.getDeviceCode(networkLibrary, "client_id=${gqlClientId}&scopes=channel_read+chat%3Aread+user_blocks_edit+user_blocks_read+user_follows_edit+user_read")
                    if (isTv && tvStep != 1) {
                        return@launch
                    }
                    deviceCode = response.deviceCode
                    userCode = response.userCode
                    codeText.text = userCode
                } catch (e: Exception) {
                    com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.connection_error, Toast.LENGTH_LONG).show()
                }
            }
            val copyUserCode = {
                if (userCode != null) {
                    val clipboardManager = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clipboardManager.setPrimaryClip(ClipData.newPlainText("code", userCode))
                    com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.mobile_copied_clipboard, Toast.LENGTH_SHORT).show()
                }
            }
            codeText.visibility = View.VISIBLE
            copyCode.visibility = View.VISIBLE
            copyCode.setOnClickListener { copyUserCode() }
            openUrl.visibility = View.VISIBLE
            openUrl.setOnClickListener {
                copyUserCode()
                try {
                    val intent = Intent(Intent.ACTION_VIEW, "https://www.twitch.tv/activate".toUri()).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                    }
                    startActivity(intent)
                } catch (e: ActivityNotFoundException) {
                    com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.no_browser_found, Toast.LENGTH_LONG).show()
                }
            }
            next.visibility = View.VISIBLE
            var checking = false
            // manual: the "next" button, a message is shown; the automatic checks stay silent while the code waits
            val check = { manual: Boolean ->
                if (deviceCode != null && !checking) {
                    checking = true
                    lifecycleScope.launch {
                        try {
                            val response = xtraModule.authRepository.getToken(networkLibrary, "client_id=${gqlClientId}&device_code=${deviceCode}&grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code")
                            val token = response.token
                            if (!token.isNullOrBlank()) {
                                val valid = validateGQLToken(networkLibrary, gqlClientId, token)
                                if (valid) {
                                    this@LoginActivity.gqlClientId = gqlClientId
                                    gqlToken = token
                                    codeJob?.cancel()
                                    done()
                                } else {
                                    if (!helixToken.isNullOrBlank() || !gqlWebToken.isNullOrBlank()) {
                                        codeJob?.cancel()
                                        done()
                                    } else if (isTv) {
                                        com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.connection_error, Toast.LENGTH_LONG).show()
                                        showTvScreen()
                                    } else if (codeOnlyMode) {
                                        codeJob?.cancel()
                                        com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.connection_error, Toast.LENGTH_LONG).show()
                                        setResult(RESULT_CANCELED)
                                        finish()
                                    } else {
                                        deviceCode = null
                                        codeJob?.cancel()
                                        error()
                                        codeText.visibility = View.GONE
                                        codeText.text = getString(R.string.loading)
                                        copyCode.visibility = View.GONE
                                        openUrl.visibility = View.GONE
                                        next.visibility = View.GONE
                                        setupButtons(networkLibrary, helixClientId, helixAuthUrl)
                                        readHeaders = true
                                        val loginUrl = if (webViewSoftwareRetryUsed) "https://m.twitch.tv/login" else "https://www.twitch.tv/login"
                                        activeWebView?.loadUrl(loginUrl)
                                    }
                                }
                            } else if (manual) {
                                response.message?.let {
                                    com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, it, Toast.LENGTH_SHORT).show()
                                }
                            }
                        } catch (e: Exception) {

                        }
                        checking = false
                    }
                }
            }
            next.setOnClickListener { check(true) }
            if (resources.getBoolean(R.bool.isTv)) {
                // TV: the code is typed on twitch.tv/activate from a phone or a computer, the login goes on by itself
                codeText.textSize = 44f
                copyCode.visibility = View.GONE
                openUrl.visibility = View.GONE
                havingTrouble.visibility = View.VISIBLE
                havingTrouble.isClickable = false
                havingTrouble.isFocusable = false
                havingTrouble.text = getString(R.string.tv_login_code_help)
                next.requestFocus()
            } else {
                val d = resources.displayMetrics.density
                codeText.textSize = 34f
                codeText.setTypeface(null, android.graphics.Typeface.BOLD)
                codeText.letterSpacing = 0.14f
                havingTrouble.visibility = View.VISIBLE
                havingTrouble.isClickable = false
                havingTrouble.isFocusable = false
                havingTrouble.background = null
                havingTrouble.textSize = 14f
                havingTrouble.setPadding((24 * d).toInt(), (12 * d).toInt(), (24 * d).toInt(), (20 * d).toInt())
                havingTrouble.text = getString(R.string.external_tv_login_message)
            }
            codeJob?.cancel()
            codeJob = lifecycleScope.launch {
                while (true) {
                    kotlinx.coroutines.delay(5000L)
                    check(false)
                }
            }
        }
    }

    private suspend fun validateGQLToken(networkLibrary: String?, gqlClientId: String?, token: String): Boolean {
        return try {
            val response = xtraModule.authRepository.validate(networkLibrary, TwitchApiHelper.addTokenPrefixGQL(token))
            if (response.clientId.isNotBlank() && response.clientId == gqlClientId) {
                response.userId?.let { userId = it }
                response.login?.let { userLogin = it }
                true
            } else false
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun validateHelixToken(networkLibrary: String?, helixClientId: String?, token: String): Boolean {
        return try {
            val response = xtraModule.authRepository.validate(networkLibrary, TwitchApiHelper.addTokenPrefixHelix(token))
            if (response.clientId.isNotBlank() && response.clientId == helixClientId) {
                response.userId?.let { userId = it }
                response.login?.let { userLogin = it }
                true
            } else false
        } catch (e: Exception) {
            false
        }
    }

    private fun error() {
        with(binding) {
            com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.connection_error, Toast.LENGTH_LONG).show()
            CookieManager.getInstance().removeAllCookies(null)
            helixToken = null
            gqlClientId = null
            gqlToken = null
            gqlWebClientId = null
            gqlWebToken = null
            userId = null
            userLogin = null
            activeWebView?.visibility = View.VISIBLE
            textZoom.visibility = if (isTv) View.GONE else View.VISIBLE
            havingTrouble.visibility = if (isTv) View.GONE else View.VISIBLE
            progressBar.visibility = View.GONE
        }
    }

    private fun done() {
        codeJob?.cancel()
        codeJob = null
        if (isTv) {
            doneTv()
            return
        }
        if (!gqlToken.isNullOrBlank() || !helixToken.isNullOrBlank() || !gqlWebToken.isNullOrBlank()) {
            TwitchApiHelper.checkedValidation = true
            val tokens = tokenPrefs()
            val savedUserId = tokens.getString(C.USER_ID, null)?.takeIf { it.isNotBlank() }
            val otherAccount = codeOnlyMode && savedUserId != null && !userId.isNullOrBlank() && savedUserId != userId
            prefs().edit {
                if (!gqlClientId.isNullOrBlank()) {
                    putString(C.GQL_CLIENT_ID2, gqlClientId)
                }
                if (!gqlWebClientId.isNullOrBlank()) {
                    putString(C.GQL_CLIENT_ID_WEB, gqlWebClientId)
                }
            }
            tokens.edit {
                if (!helixToken.isNullOrBlank()) {
                    putString(C.TOKEN, helixToken)
                }
                if (!gqlToken.isNullOrBlank()) {
                    putString(C.GQL_TOKEN2, gqlToken)
                }
                if (!gqlWebToken.isNullOrBlank()) {
                    putString(C.GQL_TOKEN_WEB, gqlWebToken)
                }
                if (otherAccount) {
                    putString(C.TOKEN, null)
                    putString(C.GQL_TOKEN_WEB, null)
                }
                if (!userId.isNullOrBlank()) {
                    putString(C.USER_ID, userId)
                }
                if (!userLogin.isNullOrBlank()) {
                    putString(C.USERNAME, userLogin)
                }
            }
            com.github.andreyasadchy.xtra.ui.tv.TvAccounts.syncCurrentFromPrefs(this)
            if (codeOnlyMode && !gqlToken.isNullOrBlank()) {
                com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(
                    this,
                    if (otherAccount) R.string.tv_login_other_account else R.string.tv_login_code_ok,
                    if (otherAccount) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
                ).show()
            }
        }
        setResult(RESULT_OK)
        finish()
    }

    /** TV: saves the way of logging in just done, the other one is kept, then the page of the account comes back. */
    private fun doneTv() {
        val step = tvStep
        if (step == 0) {
            return
        }
        val code = step == 1 && !gqlToken.isNullOrBlank()
        val page = step == 2 && (!helixToken.isNullOrBlank() || !gqlWebToken.isNullOrBlank())
        if (code || page) {
            TwitchApiHelper.checkedValidation = true
            val tokens = tokenPrefs()
            val savedUserId = tokens.getString(C.USER_ID, null)?.takeIf { it.isNotBlank() }
            // the other way of logging in was done with another account: it is removed, the two would mix accounts
            val otherAccount = savedUserId != null && !userId.isNullOrBlank() && savedUserId != userId
            prefs().edit {
                if (code && !gqlClientId.isNullOrBlank()) {
                    putString(C.GQL_CLIENT_ID2, gqlClientId)
                }
                if (page && !gqlWebClientId.isNullOrBlank()) {
                    putString(C.GQL_CLIENT_ID_WEB, gqlWebClientId)
                }
            }
            tokens.edit {
                if (code) {
                    putString(C.GQL_TOKEN2, gqlToken)
                }
                if (page) {
                    putString(C.TOKEN, helixToken)
                    putString(C.GQL_TOKEN_WEB, gqlWebToken)
                }
                if (otherAccount) {
                    if (code) {
                        putString(C.TOKEN, null)
                        putString(C.GQL_TOKEN_WEB, null)
                    } else {
                        putString(C.GQL_TOKEN2, null)
                    }
                }
                if (!userId.isNullOrBlank()) {
                    putString(C.USER_ID, userId)
                }
                if (!userLogin.isNullOrBlank()) {
                    putString(C.USERNAME, userLogin)
                }
            }
            com.github.andreyasadchy.xtra.ui.tv.TvAccounts.syncCurrentFromPrefs(this)
            tvChanged = true
            com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(
                this,
                if (otherAccount) R.string.tv_login_other_account else if (code) R.string.tv_login_code_ok else R.string.tv_login_page_ok,
                Toast.LENGTH_LONG
            ).show()
        }
        showTvScreen()
    }

    /** TV: the web page shown has nothing to type in (the page that asks to authorize the app...): the remote scrolls it. */
    private var tvRemotePage = false
    private var tvRemotePageView: WebView? = null

    private fun checkTvRemotePage(view: WebView) {
        view.evaluateJavascript("$TV_AUTHORIZE_JS window.__xtraTv.form();") { result ->
            tvRemotePageView = view
            tvRemotePage = result == "false"
        }
    }

    /**
     * TV, a web page without anything to type in ("Xtra wants to access your account"): up / down scroll the page
     * (whatever part of it scrolls) and select the links and buttons that come on the screen, OK presses the one
     * selected. Done here and not with a key listener on the web view: the web view sends the keys of the remote
     * straight to the page, its listener never gets them (so the page showed a frame and only moved once left or
     * right had put the focus on a link). The pages with fields to type in (the login itself) keep their own keys.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val view = currentFocus as? WebView
        if (isTv && view != null && view.isShown) {
            val upDown = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP
            val ok = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                    event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
            if (upDown || ok) {
                if (tvRemotePage && tvRemotePageView === view) {
                    if (upDown && event.action == android.view.KeyEvent.ACTION_DOWN) {
                        val step = if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                        view.evaluateJavascript("$TV_AUTHORIZE_JS window.__xtraTv.move($step);", null)
                    } else if (ok && event.action == android.view.KeyEvent.ACTION_UP) {
                        view.evaluateJavascript("$TV_AUTHORIZE_JS window.__xtraTv.click();", null)
                        // the page may change after it (authorized, another page): looked at again
                        view.postDelayed({ checkTvRemotePage(view) }, 800L)
                    }
                    return true
                }
                // the page may have changed by itself since it was loaded
                if (event.action == android.view.KeyEvent.ACTION_UP) {
                    checkTvRemotePage(view)
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        codeJob?.cancel()
        codeJob = null
        if (!webViewRendererDead) {
            runCatching { activeWebView?.loadUrl("about:blank") }
        }
        activeWebView = null
        super.onDestroy()
    }
}