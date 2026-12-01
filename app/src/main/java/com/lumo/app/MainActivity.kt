package com.lumo.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var web: WebView
    private lateinit var eng: Engines
    private lateinit var hands: Hands
    private lateinit var mem: Memory
    private lateinit var brain: Brain
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = AtomicInteger(0)
    @Volatile private var brainBusy = false
    @Volatile private var awakeUntil = 0L
    @Volatile private var chatUntil = 0L
    @Volatile private var openAccessAfter = false
    @Volatile private var accessNoted = false
    @Volatile private var ears: Ears? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var pageLoaded = false
    private var permsDone = false
    private var began = false
    private val pickLlama = 11
    private val pickWhisper = 12

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        eng = Engines(this) { s -> log(s) }
        hands = Hands(this)
        mem = Memory(this)
        brain = Brain(mem)
        tts = TextToSpeech(this, this)

        val perms = ArrayList<String>()
        perms.add(Manifest.permission.RECORD_AUDIO)
        perms.add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) perms.add("android.permission.POST_NOTIFICATIONS")
        requestPermissions(perms.toTypedArray(), 1)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.setBackgroundColor(0xFF020A14.toInt())
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun onPageFinished(view: WebView?, url: String?) {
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
        web.loadUrl("https://appassets.androidplatform.net/assets/hud.html")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permsDone = true
        tryBegin()
    }

    override fun onResume() {
        super.onResume()
        if (ears != null && !accessNoted && LumoAccess.inst != null) {
            accessNoted = true
            say("Phone control is on, ${mem.title}. Try saying, Lumo, go home.")
        }
    }

    private fun tryBegin() {
        if (!pageLoaded || !permsDone || began) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            js("lumo.caption('Lumo needs the microphone. Allow it in the app settings.')")
            return
        }
        began = true
        val svc = Intent(this, KeepAlive::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
        step()
    }

    private fun js(code: String) { runOnUiThread { web.evaluateJavascript(code, null) } }

    private fun q(s: String): String =
        "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ") + "'"

    private fun log(s: String) {
        for (part in s.chunked(34).take(4)) js("lumo.log(${q(part)})")
    }

    /* ---------- first run: pick the two model files ---------- */
    private fun step() {
        if (eng.llamaModel.exists() && !eng.valid(eng.llamaModel, true)) eng.llamaModel.delete()
        if (eng.whisperModel.exists() && !eng.valid(eng.whisperModel, false)) eng.whisperModel.delete()
        when {
            !eng.llamaModel.exists() -> pick(pickLlama, "Choose your Llama model file, the one ending in .gguf")
            !eng.whisperModel.exists() -> pick(pickWhisper, "Now choose your Whisper file, ggml-base.en.bin")
            else -> worker.execute { boot() }
        }
    }

    private fun pick(code: Int, msg: String) {
        js("lumo.caption(${q(msg)})")
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, code)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickLlama && requestCode != pickWhisper) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            js("lumo.caption('No file chosen. Close and reopen Lumo to try again.')")
            return
        }
        js("lumo.caption('Copying the file into Lumo. This takes a few minutes.')")
        worker.execute {
            val dest = if (requestCode == pickLlama) eng.llamaModel else eng.whisperModel
            try {
                eng.copy(uri, dest)
            } catch (e: Exception) {
                log("copy failed: ${e.message}")
                return@execute
            }
            if (!eng.valid(dest, requestCode == pickLlama)) {
                dest.delete()
                log("wrong file, pick again")
            }
            runOnUiThread { step() }
        }
    }

    /* ---------- start brain and ears ---------- */
    private fun boot() {
        try {
            js("lumo.setState('thinking');lumo.caption('Starting Lumo...')")
            if (!eng.up("http://127.0.0.1:8081/")) {
                log("starting ears")
                eng.start("whisper", "libwhisper_server.so", "-m", eng.whisperModel.path,
                    "--host", "127.0.0.1", "--port", "8081", "-t", "4")
            }
            if (!eng.up("http://127.0.0.1:8080/health")) {
                log("starting brain")
                eng.start("llama", "libllama_server.so", "-m", eng.llamaModel.path,
                    "--host", "127.0.0.1", "--port", "8080", "-c", "1024", "-t", "4")
            }
            if (!eng.waitReady("http://127.0.0.1:8081/", 90000)) {
                log("ears failed: " + eng.tail("whisper")); return
            }
            log("ears ready")
            if (!eng.waitReady("http://127.0.0.1:8080/health", 300000)) {
                log("brain failed: " + eng.tail("llama")); return
            }
            log("brain ready")
            val e = Ears(
                { on -> if (on) js("lumo.setState('listening')") else js("lumo.clear();lumo.setState('thinking')") },
                { v -> js("lumo.level($v)") },
                { pcm -> ears?.paused = true; worker.execute { process(pcm) } }
            )
            ears = e
            e.start()
            js("lumo.clear();lumo.setState('idle')")
            greet()
        } catch (ex: Exception) {
            log("start failed: ${ex.message}")
        }
    }

    private fun greet() {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = if (h < 12) "morning" else if (h < 18) "afternoon" else "evening"
        val time = SimpleDateFormat("h:mm a", Locale.US).format(Date())
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        val bat = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val tips = listOf(
            "You can ask me to open an app, or say, let's chat, and I will keep talking with you.",
            "Try telling me something about yourself, and I will remember it.",
            "Ask me what I remember about you, or ask me for suggestions.",
            "Say things like, open settings, scroll down, or flashlight on, to control your phone."
        )
        var tip = tips[((System.currentTimeMillis() / 86400000L) % tips.size).toInt()]
        if (mem.factsText().isEmpty()) tip = "I do not know you yet. Tell me your name, or say, call me, and then a name."
        val noAccess = LumoAccess.inst == null
        openAccessAfter = noAccess
        accessNoted = !noAccess
        var text = "Good $part, ${mem.title}. Lumo is online. It is $time and your battery is at $bat percent. $tip"
        if (noAccess) text += " Phone control is off, so I will open the settings. Find Lumo in the list and switch it on."
        awakeUntil = System.currentTimeMillis() + 60000
        say(text)
    }

    private fun helpText(): String =
        "I can open apps, go home or back, scroll, change the volume, switch the flashlight, " +
            "tell the time, date and battery, remember things about you, and chat. " +
            "Try saying, open YouTube, or, let's chat."

    /* ---------- one conversation turn ---------- */
    private fun clean(t: String): String {
        val s = t.replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\*[^*]*\\*"), " ").replace(Regex("\\s+"), " ").trim()
        val low = s.lowercase(Locale.US).trim('.', '!', '?', ' ')
        val junk = setOf("you", "thank you", "thanks for watching", "bye", "okay", "ok", "uh", "um", "hmm", "the end")
        return if (s.length < 3 || low in junk) "" else s
    }

    private fun process(pcm: ByteArray) {
        val raw = try {
            Ears.transcribe(pcm)
        } catch (ex: Exception) {
            log("ears error: ${ex.message}"); resume(); return
        }
        val text = clean(raw)
        if (text.isEmpty()) { resume(); return }
        val now = System.currentTimeMillis()
        val wake = Regex("\\b(lumo|lumu|luma|limo|loomo|lemo|lumos)\\b", RegexOption.IGNORE_CASE)
        if (!wake.containsMatchIn(text) && now > awakeUntil && now > chatUntil) {
            log("(ignored) $text"); resume(); return
        }
        val cmd = wake.replace(text, " ").replace(Regex("\\s+"), " ").trim(',', '.', '!', '?', ' ')
        awakeUntil = now + 60000
        if (chatUntil > now) chatUntil = now + 10 * 60000L
        if (cmd.isEmpty()) { say("Yes, ${mem.title}?"); return }
        log("you: $cmd")
        val low = cmd.lowercase(Locale.US).replace('\u2019', '\'').trim('.', '!', '?', ' ')

        when {
            low in setOf("stop", "be quiet", "quiet", "cancel", "shut up") -> {
                tts?.stop(); pending.set(0); finishTurn(); return
            }
            low.contains("let's chat") || low.contains("lets chat") || low.contains("chat mode") || low.contains("talk to me") -> {
                chatUntil = now + 10 * 60000L
                say("Happy to chat, ${mem.title}. What is on your mind?"); return
            }
            low.contains("stop chatting") || low == "goodbye" || low == "good night" || low.contains("that's all") -> {
                chatUntil = 0L; awakeUntil = 0L
                say("Alright, ${mem.title}. Say my name whenever you need me."); return
            }
            low.contains("what do you remember") || low.contains("know about me") -> {
                say(mem.recall()); return
            }
            low.contains("forget everything") -> {
                mem.clear(); say("Done. My memory is clear."); return
            }
            low.contains("forget that") -> {
                mem.forgetLast(); say("Okay, I have forgotten the last thing."); return
            }
            low.contains("what can you do") || low == "help" || low.contains("suggest") -> {
                say(helpText()); return
            }
        }

        val learned = mem.learn(cmd)
        if (learned != null) { say(learned); return }
        val local = hands.handle(cmd)
        if (local != null) { say(local); return }

        brainBusy = true
        js("lumo.setState('thinking')")
        var started = false
        try {
            brain.ask(cmd,
                { s ->
                    if (!started) { started = true; js("lumo.setState('speaking')") }
                    speak(s)
                },
                { t -> js("lumo.caption(${q(t)})") })
        } catch (ex: Exception) {
            brainBusy = false
            say("My brain is not responding.")
            return
        }
        brainBusy = false
        if (pending.get() <= 0) finishTurn()
    }

    /* ---------- voice out ---------- */
    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) { log("no voice engine"); return }
        tts?.language = Locale.US
        tts?.setPitch(0.9f)
        tts?.setSpeechRate(0.95f)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { chunkDone() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { chunkDone() }
        })
        ttsReady = true
    }

    private fun chunkDone() {
        if (pending.decrementAndGet() <= 0 && !brainBusy) finishTurn()
    }

    private fun speak(text: String) {
        if (ttsReady) {
            pending.incrementAndGet()
            tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "u" + System.nanoTime())
        } else {
            main.postDelayed({ finishTurn() }, 2500)
        }
    }

    private fun say(text: String) {
        js("lumo.setState('speaking');lumo.caption(${q(text)})")
        speak(text)
    }

    private fun finishTurn() {
        pending.set(0)
        js("lumo.clear();lumo.setState('idle')")
        main.postDelayed({ ears?.paused = false }, 500)
        if (openAccessAfter) {
            openAccessAfter = false
            runOnUiThread {
                try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) { }
            }
        }
    }

    private fun resume() {
        js("lumo.clear();lumo.setState('idle')")
        main.postDelayed({ ears?.paused = false }, 300)
    }

    inner class Bridge {
        @JavascriptInterface
        fun listen() {
            awakeUntil = System.currentTimeMillis() + 60000
            js("lumo.setState('listening');lumo.caption('Listening...')")
        }
    }

    override fun onDestroy() {
        ears?.stop()
        eng.stopAll()
        tts?.shutdown()
        super.onDestroy()
    }
}
