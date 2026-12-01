package com.github.andreyasadchy.xtra.ui.common

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.core.content.edit
import androidx.fragment.app.DialogFragment
import androidx.webkit.WebViewClientCompat
import com.github.andreyasadchy.xtra.databinding.DialogIntegrityBinding
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import org.json.JSONObject

class IntegrityDialog : DialogFragment() {

    interface Listener {
        fun onIntegrityTokenLoaded(callback: String?)
    }

    private var _binding: DialogIntegrityBinding? = null
    private val binding get() = _binding!!
    private var listener: Listener? = null

    override fun onAttach(context: Context) {
        super.onAttach(context)
        listener = parentFragment as? Listener
    }

    private var captured = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        _binding = DialogIntegrityBinding.inflate(layoutInflater)
        val context = requireContext()
        val builder = context.getAlertDialogBuilder()
            .setView(binding.root)
        val token = TwitchApiHelper.getGQLAccountHeaders(context)[C.HEADER_TOKEN]?.removePrefix("OAuth ")
        with(binding.webView) {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClientCompat() {

                override fun shouldInterceptRequest(view: WebView, webViewRequest: WebResourceRequest): WebResourceResponse? {
                    if (!captured && webViewRequest.url.host == "gql.twitch.tv") {
                        val integrityVal = webViewRequest.requestHeaders.entries.find {
                            it.key.equals("Client-Integrity", true) && !it.value.equals("undefined", true)
                        }?.value
                        val authVal = webViewRequest.requestHeaders.entries.find {
                            it.key.equals(C.HEADER_TOKEN, true) && !it.value.equals("undefined", true)
                        }?.value
                        if (!integrityVal.isNullOrBlank() && (token.isNullOrBlank() || !authVal.isNullOrBlank())) {
                            captured = true
                            context.tokenPrefs().edit {
                                putLong(C.INTEGRITY_EXPIRATION, System.currentTimeMillis() + 57600000)
                                putString(C.GQL_HEADERS, JSONObject(
                                    if (context.prefs().getBoolean(C.GET_ALL_GQL_HEADERS, false)) {
                                        webViewRequest.requestHeaders
                                    } else {
                                        webViewRequest.requestHeaders.filterKeys {
                                            it.equals(C.HEADER_TOKEN, true) ||
                                                    it.equals(C.HEADER_CLIENT_ID, true) ||
                                                    it.equals("Client-Integrity", true) ||
                                                    it.equals("X-Device-Id", true)
                                        }
                                    }
                                ).toString())
                            }
                            com.github.andreyasadchy.xtra.ui.tv.TvAccounts.syncCurrentFromPrefs(context)
                            view.post {
                                if (isAdded) {
                                    listener?.onIntegrityTokenLoaded(arguments?.getString(KEY_CALLBACK))
                                    dismissAllowingStateLoss()
                                }
                            }
                        }
                    }
                    return super.shouldInterceptRequest(view, webViewRequest)
                }
            }
            val cookieManager = CookieManager.getInstance()
            val targetUrl = if (!token.isNullOrBlank()) "https://www.twitch.tv/" else "https://www.twitch.tv/login"
            cookieManager.removeAllCookies {
                if (_binding != null) {
                    if (!token.isNullOrBlank()) {
                        cookieManager.setCookie("https://www.twitch.tv", "auth-token=$token; Domain=.twitch.tv; Path=/; Secure")
                    }
                    cookieManager.flush()
                    loadUrl(targetUrl)
                }
            }
        }
        return builder.create()
    }

    override fun onDismiss(dialog: DialogInterface) {
        (activity as? MainActivity)?.integrityTokenLoaded()
        binding.webView.loadUrl("about:blank")
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val KEY_CALLBACK = "callback"

        fun newInstance(callback: String?): IntegrityDialog {
            return IntegrityDialog().apply {
                arguments = Bundle().apply {
                    putString(KEY_CALLBACK, callback)
                }
            }
        }
    }
}