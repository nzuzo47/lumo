package com.lumo.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var files: Engines
    private val prefs by lazy { getSharedPreferences("lumo", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private var pageLoaded = false
    private var permsDone = false
    private var began = false
    private val pickLlama = 11
    private val pickWhisper = 12
    private val pickSwap = 13

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        files = Engines(this) { s -> Hud.js("lumo.log(${q(s.take(140))})") }

        val perms = ArrayList<String>()
        perms.add(Manifest.permission.RECORD_AUDIO)
        perms.add(Manifest.permission.CAMERA)
        perms.add(Manifest.permission.READ_CALENDAR)
        if (Build.VERSION.SDK_INT >= 33) perms.add("android.permission.POST_NOTIFICATIONS")
        requestPermissions(perms.toTypedArray(), 1)

        val base = Hud.client(this)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.setBackgroundColor(0xFF020A14.toInt())
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                base.shouldInterceptRequest(view, request)

            override fun onPageFinished(view: WebView?, url: String?) {
                base.onPageFinished(view, url)
                pageLoaded = true
                tryBegin()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { request.grant(request.resources) }
            }
        }
        web.addJavascriptInterface(Bridge(), "Android")
        setContentView(web)
        Hud.attach(web)
        web.loadUrl("https://appassets.androidplatform.net/assets/hud.html")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permsDone = true
        tryBegin()
    }

    override fun onResume() {
        super.onResume()
        LumoAccess.inst?.setOrb(false)
    }

    override fun onPause() {
        LumoAccess.inst?.setOrb(true)
        super.onPause()
    }

    private fun q(s: String): String =
        "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ") + "'"

    private fun tryBegin() {
        if (!pageLoaded || !permsDone || began) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Hud.js("lumo.caption('Lumo needs the microphone. Allow it in the app settings.')")
            return
        }
        began = true
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) Hud.js("lumo.cam(true)")
        step()
    }

    private fun nameOf(uri: Uri): String {
        var n = "Brain"
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) n = c.getString(i)
                }
            }
        } catch (e: Exception) {
        }
        return n.removeSuffix(".gguf").replace(Regex("-?Q[0-9]_[A-Z0-9_]+$", RegexOption.IGNORE_CASE), "").take(24)
    }

    /* ---------- first run: pick the two model files, then start Lumo ---------- */
    private fun step() {
        if (files.llamaModel.exists() && !files.valid(files.llamaModel, true)) files.llamaModel.delete()
        if (files.whisperModel.exists() && !files.valid(files.whisperModel, false)) files.whisperModel.delete()
        when {
            !files.llamaModel.exists() -> pick(pickLlama, "Choose your Llama model file, the one ending in .gguf")
            !files.whisperModel.exists() -> pick(pickWhisper, "Now choose your Whisper file, ggml-base.en.bin")
            else -> startLumo()
        }
    }

    private fun startLumo() {
        val i = Intent(this, LumoService::class.java).setAction("boot")
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    private fun pick(code: Int, msg: String) {
        Hud.js("lumo.caption(${q(msg)})")
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, code)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == pickSwap) {
            if (resultCode != RESULT_OK || uri == null) return
            Hud.js("lumo.caption('Copying the new model...')")
            worker.execute {
                val tmp = File(filesDir, "swap.tmp")
                try {
                    files.copy(uri, tmp)
                } catch (e: Exception) {
                    tmp.delete()
                    Hud.js("lumo.log('copy failed')")
                    return@execute
                }
                val head = ByteArray(4)
                try { tmp.inputStream().use { it.read(head) } } catch (e: Exception) { }
                val svc = LumoService.inst
                if (String(head) == "GGUF") {
                    val fresh = File(filesDir, "llama.new")
                    fresh.delete()
                    tmp.renameTo(fresh)
                    if (!files.valid(fresh, true)) {
                        fresh.delete()
                        Hud.js("lumo.caption('That brain file looks too small or broken.')")
                        return@execute
                    }
                    val name = nameOf(uri)
                    if (svc != null) {
                        svc.swapBrain(name)
                    } else {
                        files.llamaModel.delete()
                        fresh.renameTo(files.llamaModel)
                        prefs.edit().putString("brain", name).apply()
                        runOnUiThread { step() }
                    }
                } else {
                    val fresh = File(filesDir, "whisper.new")
                    fresh.delete()
                    tmp.renameTo(fresh)
                    if (!files.valid(fresh, false)) {
                        fresh.delete()
                        Hud.js("lumo.caption('That is not a brain (.gguf) or a listening file (.bin).')")
                        return@execute
                    }
                    if (svc != null) {
                        svc.swapEars()
                    } else {
                        files.whisperModel.delete()
                        fresh.renameTo(files.whisperModel)
                        runOnUiThread { step() }
                    }
                }
            }
            return
        }
        if (requestCode != pickLlama && requestCode != pickWhisper) return
        if (resultCode != RESULT_OK || uri == null) {
            Hud.js("lumo.caption('No file chosen. Close and reopen Lumo to try again.')")
            return
        }
        Hud.js("lumo.caption('Copying the file into Lumo. This takes a few minutes.')")
        worker.execute {
            val dest = if (requestCode == pickLlama) files.llamaModel else files.whisperModel
            try {
                files.copy(uri, dest)
            } catch (e: Exception) {
                Hud.js("lumo.log('copy failed')")
                return@execute
            }
            if (!files.valid(dest, requestCode == pickLlama)) {
                dest.delete()
                Hud.js("lumo.log('wrong file, pick again')")
            } else if (requestCode == pickLlama) {
                prefs.edit().putString("brain", nameOf(uri)).apply()
            }
            runOnUiThread { step() }
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun listen() { LumoService.inst?.wake() }

        @JavascriptInterface
        fun changeBrain() {
            runOnUiThread {
                if (LumoService.inst == null) Hud.js("lumo.log('wait until Lumo is online')")
                else pick(pickSwap, "Choose a model file: a .gguf brain or a .bin listening file")
            }
        }
    }

    override fun onDestroy() {
        Hud.detach(web)
        super.onDestroy()
    }
}
