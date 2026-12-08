package com.lumo.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import java.util.concurrent.CopyOnWriteArrayList

/** Sends screen updates to every open Lumo view: the full screen and the floating orb. */
object Hud {
    private val views = CopyOnWriteArrayList<WebView>()
    private val ui = Handler(Looper.getMainLooper())
    @Volatile var state = "idle"
    @Volatile var brain = "loading"
    private var loader: WebViewAssetLoader? = null

    fun attach(w: WebView) {
        if (!views.contains(w)) views.add(w)
        replay(w)
    }

    fun detach(w: WebView) { views.remove(w) }

    fun js(code: String) {
        val m = Regex("setState\\('(\\w+)'\\)").find(code)
        if (m != null) state = m.groupValues[1]
        ui.post {
            for (v in views) {
                try { v.evaluateJavascript(code, null) } catch (e: Exception) { }
            }
        }
    }

    fun replay(w: WebView) {
        ui.post {
            try {
                w.evaluateJavascript(
                    "if(window.lumo){lumo.setState('" + state + "');lumo.brain('" + brain.replace("'", "") + "')}", null
                )
            } catch (e: Exception) { }
        }
    }

    fun client(ctx: Context): WebViewClient {
        if (loader == null) {
            loader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx.applicationContext))
                .build()
        }
        val l = loader!!
        return object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                l.shouldInterceptRequest(request.url)

            override fun onPageFinished(view: WebView?, url: String?) {
                if (view != null) replay(view)
            }
        }
    }
}
