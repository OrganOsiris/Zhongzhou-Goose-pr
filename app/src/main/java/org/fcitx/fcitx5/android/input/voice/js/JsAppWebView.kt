/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import android.content.Context

import android.net.http.SslError

import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.ArrayDeque

/** Inline plugin page with JS and origin storage, but no bridge, file access, or network access. */
internal class JsAppWebView(context: Context, val storageOrigin: String) : WebView(context) {
    internal val restrictedClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
        override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse = blocked()
        override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse = blocked()

        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            handler?.cancel()
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            if (view !== this@JsAppWebView || url?.startsWith(storageOrigin) != true) return
            pageLoaded = true
            val queued = pendingScripts.toList()
            pendingScripts.clear()
            pendingScriptChars = 0
            queued.forEach { evaluateJavascript(it, null) }
        }

        override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean = true
    }

    private var disposed = false
    private var pageLoaded = false
    private val pendingScripts = ArrayDeque<String>()
    private var pendingScriptChars = 0

    init {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            blockNetworkLoads = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            if (android.os.Build.VERSION.SDK_INT >= 21) mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        webViewClient = restrictedClient
        webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean = false
        }
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            CookieManagerCompat.disableThirdPartyCookies(this)
        }
    }

    fun evaluatePluginScript(script: String) {
        check(!disposed) { "WebView is disposed" }
        require(script.length <= MAX_SCRIPT_UTF16) { "WebView script exceeds its limit" }
        if (pageLoaded) {
            evaluateJavascript(script, null)
            return
        }
        require(pendingScripts.size < MAX_PENDING_SCRIPTS &&
            pendingScriptChars + script.length <= MAX_PENDING_SCRIPT_UTF16) { "WebView script queue is full" }
        pendingScripts.addLast(script)
        pendingScriptChars += script.length
    }

    fun loadPluginHtml(html: String) {
        check(!disposed) { "WebView is disposed" }
        require(html.length <= MAX_HTML_UTF16) { "WebView HTML exceeds its limit" }
        pageLoaded = false
        pendingScripts.clear()
        pendingScriptChars = 0
        loadDataWithBaseURL(storageOrigin, html, "text/html", "UTF-8", null)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        stopLoading()
        onPause()
        clearHistory()
        pendingScripts.clear()
        pendingScriptChars = 0
        removeAllViews()
        destroy()
    }

    companion object {
        const val MAX_HTML_UTF16 = 1024 * 1024
        const val MIN_HEIGHT_DP = 48
        const val MAX_HEIGHT_DP = 420
        const val DEFAULT_HEIGHT_DP = 240
        const val MAX_SCRIPT_UTF16 = 256 * 1024
        private const val MAX_PENDING_SCRIPTS = 8
        private const val MAX_PENDING_SCRIPT_UTF16 = 1024 * 1024

        fun originFor(pluginId: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(pluginId.toByteArray(Charsets.UTF_8))
            val host = digest.take(16).joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            return "https://$host.plugin.invalid/"
        }

        private fun blocked() = WebResourceResponse(
            "text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0))
        )
    }
}

/** Avoid process-global cookie settings; only this WebView rejects third-party cookies. */
private object CookieManagerCompat {
    fun disableThirdPartyCookies(view: WebView) {
        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
    }
}
