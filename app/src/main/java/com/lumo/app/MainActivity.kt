package com.lumo.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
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
import java.io.File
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
    private lateinit var skills: Skills
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = AtomicInteger(0)
    @Volatile private var brainBusy = false
    @Volatile private var awakeUntil = 0L
    @Volatile private var chatUntil = 0L
    @Volatile private var openAccessAfter = false
    @Volatile private var accessNoted = false
    @Volatile private var lastSaid = ""
    @Volatile private var ears: Ears? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("lumo", MODE_PRIVATE) }
    private var pageLoaded = false
    private var permsDone = false
    private var began = false
    private val pickLlama = 11
    private val pickWhisper = 12
    private val pickSwap = 13

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        eng = Engines(this) { s -> log(s) }
        hands = Hands(this)
        mem = Memory(this)
        brain = Brain(mem)
        skills = Skills(this, mem)
        tts = TextToSpeech(this, this)

        val perms = ArrayList<String>()
        perms.add(Manifest.permission.RECORD_AUDIO)
        perms.add(Manifest.permission.CAMERA)
        perms.add(Manifest.permission.READ_CALENDAR)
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
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) js("lumo.cam(true)")
        val svc = Intent(this, KeepAlive::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
        step()
    }

    private fun js(code: String) { runOnUiThread { web.evaluateJavascript(code, null) } }

    private fun q(s: String): String =
        "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ") + "'"

    private fun log(s: String) {
        js("lumo.log(${q(s.take(140))})")
    }

    private fun secs(ms: Long): String = String.format(Locale.US, "%.1f", ms / 1000.0)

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

    private fun brainName(): String = prefs.getString("brain", null) ?: "Current brain"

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
        val uri = data?.data
        if (requestCode == pickSwap) {
            if (resultCode == RESULT_OK && uri != null) worker.execute { swapBrain(uri) } else resume()
            return
        }
        if (requestCode != pickLlama && requestCode != pickWhisper) return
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
            } else if (requestCode == pickLlama) {
                prefs.edit().putString("brain", nameOf(uri)).apply()
            }
            runOnUiThread { step() }
        }
    }

    /* ---------- start brain and ears ---------- */
    private fun startBrain(): Boolean {
        log("starting brain")
        eng.start("llama", "libllama_server.so", "-m", eng.llamaModel.path,
            "--host", "127.0.0.1", "--port", "8080", "-c", "1024", "-t", "4")
        if (!eng.waitReady("http://127.0.0.1:8080/health", 300000)) {
            log("brain failed: " + eng.tail("llama"))
            return false
        }
        log("brain ready")
        return true
    }

    private fun boot() {
        try {
            js("lumo.setState('thinking');lumo.caption('Starting Lumo...')")
            log("starting ears")
            eng.start("whisper", "libwhisper_server.so", "-m", eng.whisperModel.path,
                "--host", "127.0.0.1", "--port", "8081", "-t", "4")
            if (!eng.waitReady("http://127.0.0.1:8081/", 90000)) {
                log("ears failed: " + eng.tail("whisper")); return
            }
            log("ears ready")
            if (!startBrain()) return
            js("lumo.brain(${q(brainName())})")
            try { Asr.hint = hands.hintText() } catch (ex: Exception) { }
            if (Build.VERSION.SDK_INT >= 26) log("webview " + (WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"))
            main.postDelayed({ watchBattery() }, 60000)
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

    /* ---------- change brain: copy, verify, swap, and roll back if it fails ---------- */
    private fun swapBrain(uri: Uri) {
        ears?.paused = true
        js("lumo.setState('thinking');lumo.caption('Loading your new brain. Please wait...')")
        val fresh = File(filesDir, "llama.new")
        val old = File(filesDir, "llama.old")
        try {
            eng.copy(uri, fresh)
        } catch (e: Exception) {
            fresh.delete()
            log("copy failed: ${e.message}")
            resume(); return
        }
        if (!eng.valid(fresh, true)) {
            fresh.delete()
            js("lumo.caption('That is not a brain file. Pick a .gguf file.')")
            log("not a .gguf file")
            resume(); return
        }
        eng.stop("llama")
        old.delete()
        eng.llamaModel.renameTo(old)
        fresh.renameTo(eng.llamaModel)
        val newName = nameOf(uri)
        if (startBrain()) {
            old.delete()
            prefs.edit().putString("brain", newName).apply()
            js("lumo.brain(${q(newName)})")
            say("My new brain is ready, ${mem.title}.")
        } else {
            eng.stop("llama")
            eng.llamaModel.delete()
            old.renameTo(eng.llamaModel)
            if (startBrain()) say("The new brain would not load, so I went back to the old one.")
            else { log("old brain failed too"); resume() }
        }
    }

    private fun greet() {
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        val bat = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val noAccess = LumoAccess.inst == null
        openAccessAfter = noAccess
        accessNoted = !noAccess
        var text = Greeter.greeting(mem.title, bat, bm.isCharging, mem.noteCount(), mem.factCount() > 0)
        if (noAccess) text += " Phone control is off, so I will open the settings. Find Lumo in the list and switch it on."
        awakeUntil = System.currentTimeMillis() + 60000
        say(text)
    }

    private var warned20 = false
    private var warned10 = false

    private fun watchBattery() {
        try {
            val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
            val bat = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (bm.isCharging || bat > 25) {
                warned20 = false; warned10 = false
            } else if (bat <= 10 && !warned10) {
                warned10 = true; warned20 = true
                say("${mem.title}, your battery is critically low, at $bat percent. Please plug me in.")
            } else if (bat <= 20 && !warned20) {
                warned20 = true
                say("${mem.title}, your battery is at $bat percent. You may want to plug in soon.")
            }
        } catch (e: Exception) {
        }
        main.postDelayed({ watchBattery() }, 60000)
    }

    private fun helpText(): String =
        "I can open apps, go home or back, scroll, change the volume, switch the flashlight, " +
            "tell the time, date and battery, set timers and alarms, take notes, do maths, tell jokes, " +
            "remember things about you, and chat. Try saying, tell me a joke, or, let's chat."

    private fun setVoice(r: Float, p: Float) {
        mem.setVoice(r, p)
        tts?.setSpeechRate(mem.rate)
        tts?.setPitch(mem.pitch)
    }

    /* ---------- one conversation turn ---------- */
    private fun clean(t: String): String {
        val s = t.replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\*[^*]*\\*"), " ").replace(Regex("\\s+"), " ").trim()
        val low = s.lowercase(Locale.US).trim('.', '!', '?', ' ')
        val junk = setOf("you", "thank you", "thanks for watching", "bye", "okay", "ok", "uh", "um", "hmm", "the end")
        return if (s.length < 3 || low in junk) "" else s
    }

    private fun process(pcm: ByteArray) {
        val t0 = System.currentTimeMillis()
        val raw = try {
            Asr.transcribe(pcm)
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
        log("you: $cmd  [ears " + secs(System.currentTimeMillis() - t0) + "s]")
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
            low.contains("repeat that") || low.contains("say that again") || low == "repeat" -> {
                say(if (lastSaid.isEmpty()) "I have not said anything yet." else lastSaid); return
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
            (low.contains("slower") && (low.contains("speak") || low.contains("talk"))) -> {
                setVoice(mem.rate - 0.1f, mem.pitch); say("Is this better?"); return
            }
            (low.contains("faster") && (low.contains("speak") || low.contains("talk"))) -> {
                setVoice(mem.rate + 0.1f, mem.pitch); say("Is this better?"); return
            }
            low.contains("deeper") || low.contains("lower voice") -> {
                setVoice(mem.rate, mem.pitch - 0.1f); say("Is this better?"); return
            }
            low.contains("higher voice") -> {
                setVoice(mem.rate, mem.pitch + 0.1f); say("Is this better?"); return
            }
            low.contains("normal voice") -> {
                setVoice(0.95f, 0.9f); say("Back to my normal voice."); return
            }
            low.contains("camera") && (low.contains("restart") || low.contains("refresh")) -> {
                js("lumo.restartCam()"); say("Restarting the camera."); return
            }
            low.contains("camera") && (low.contains("turn on") || low.contains("switch on") || low.contains("start")) -> {
                js("lumo.cam(true)"); say("Camera on."); return
            }
            low.contains("camera") && (low.contains("turn off") || low.contains("switch off") || low.contains("stop")) -> {
                js("lumo.cam(false)"); say("Camera off."); return
            }
        }

        val rm = Regex("^remind me (?:in|after) (\\d+) (second|minute|hour)s? (?:to|that|about) (.+)$").find(low)
        if (rm != null) {
            val n = rm.groupValues[1].toLongOrNull() ?: 1L
            val ms = when (rm.groupValues[2]) {
                "second" -> n * 1000L
                "minute" -> n * 60000L
                else -> n * 3600000L
            }
            val what = rm.groupValues[3]
            main.postDelayed({ say("Reminder, ${mem.title}. $what") }, ms)
            say("Okay, I will remind you in $n ${rm.groupValues[2]}" + (if (n == 1L) "." else "s."))
            return
        }

        val learned = mem.learn(cmd)
        if (learned != null) { say(learned); return }
        val skill = skills.handle(cmd)
        if (skill != null) { say(skill); return }
        val opening = Regex("^(open|launch|start|go to|switch to|take me to)\\b").containsMatchIn(low)
        if (!opening) {
            if (Regex("\\b(calendar|schedule|agenda|meetings?|appointments?|events?)\\b").containsMatchIn(low)) {
                if (checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    runOnUiThread { requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 2) }
                    say("I need permission to read your calendar. Please allow it, then ask me again.")
                } else {
                    say(Cal(this).query(low, mem.title))
                }
                return
            }
            val honest = Honest.reply(low, mem.title)
            if (honest != null) { say(honest); return }
        }
        val local = hands.handle(cmd)
        if (local != null) { say(local); return }

        brainBusy = true
        js("lumo.setState('thinking')")
        var started = false
        val tBrain = System.currentTimeMillis()
        val reply = try {
            brain.ask(cmd,
                { s ->
                    if (!started) {
                        started = true
                        js("lumo.setState('speaking')")
                        log("brain first words " + secs(System.currentTimeMillis() - tBrain) + "s")
                    }
                    speak(s)
                },
                { t -> js("lumo.caption(${q(t)})") })
        } catch (ex: Exception) {
            brainBusy = false
            say("My brain is not responding.")
            return
        }
        lastSaid = reply
        brainBusy = false
        if (pending.get() <= 0) finishTurn()
    }

    /* ---------- voice out ---------- */
    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) { log("no voice engine"); return }
        tts?.language = Locale.US
        tts?.setPitch(mem.pitch)
        tts?.setSpeechRate(mem.rate)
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
        lastSaid = text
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

        @JavascriptInterface
        fun changeBrain() {
            runOnUiThread {
                if (ears == null) log("wait until Lumo is online")
                else pick(pickSwap, "Choose the new brain file, a .gguf file")
            }
        }
    }

    override fun onDestroy() {
        ears?.stop()
        eng.stopAll()
        tts?.shutdown()
        super.onDestroy()
    }
}
