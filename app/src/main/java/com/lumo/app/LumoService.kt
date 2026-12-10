package com.lumo.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class LumoService : Service(), TextToSpeech.OnInitListener {
    companion object {
        @Volatile var inst: LumoService? = null
    }

    private lateinit var eng: Engines
    private lateinit var hands: Hands
    private lateinit var mem: Memory
    private lateinit var brain: Brain
    private lateinit var skills: Skills
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = AtomicInteger(0)
    @Volatile private var brainBusy = false
    @Volatile private var swapping = false
    @Volatile private var booted = false
    @Volatile private var awakeUntil = 0L
    @Volatile private var chatUntil = 0L
    @Volatile private var openAccessAfter = false
    @Volatile private var accessNoted = false
    @Volatile private var lastSaid = ""
    @Volatile private var ears: Ears? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val guard = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var wl: PowerManager.WakeLock? = null
    private var failCount = 0
    private var warned20 = false
    private var warned10 = false
    private val prefs by lazy { getSharedPreferences("lumo", MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        inst = this
        eng = Engines(this) { s -> log(s) }
        hands = Hands(this)
        mem = Memory(this)
        brain = Brain(mem)
        skills = Skills(this, mem)
        tts = TextToSpeech(this, this)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lumo:ears")
        wl?.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (intent?.action == "stop") {
            shutdown()
            return START_NOT_STICKY
        }
        if (!booted && (intent == null || intent.action == "boot")) {
            booted = true
            worker.execute { boot() }
        }
        return START_STICKY
    }

    private fun goForeground() {
        val ch = "lumo"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(ch, "Lumo", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LumoService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, ch) else Notification.Builder(this)
        val n = b.setContentTitle("Lumo is listening")
            .setContentText("Say Lumo, then your command")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }
    }

    private fun q(s: String): String =
        "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ") + "'"

    private fun log(s: String) { Hud.js("lumo.log(${q(s.take(140))})") }

    private fun secs(ms: Long): String = String.format(Locale.US, "%.1f", ms / 1000.0)

    /* ---------- start ears and brain ---------- */
    private fun startEars(): Boolean {
        val base = arrayOf("-m", eng.whisperModel.path, "--host", "127.0.0.1", "--port", "8081", "-t", eng.threads.toString())
        val modes = listOf(Pair(true, true), Pair(true, false), Pair(false, false))
        for ((pinOn, fast) in modes) {
            if (!pinOn) eng.disablePin("whisper")
            if (fast) eng.start("whisper", "libwhisper_server.so", *base, "-ac", "512")
            else eng.start("whisper", "libwhisper_server.so", *base)
            val end = System.currentTimeMillis() + (if (fast) 25000L else 90000L)
            while (System.currentTimeMillis() < end) {
                if (eng.up("http://127.0.0.1:8081/")) return true
                if (!eng.alive("whisper")) break
                Thread.sleep(700)
            }
            log("ears retry")
        }
        log("ears failed: " + eng.tail("whisper"))
        return false
    }

    private fun startBrain(): Boolean {
        log("starting brain")
        for (attempt in 0..1) {
            eng.start("llama", "libllama_server.so", "-m", eng.llamaModel.path,
                "--host", "127.0.0.1", "--port", "8080", "-c", "1024", "-t", eng.threads.toString())
            val end = System.currentTimeMillis() + 300000
            while (System.currentTimeMillis() < end) {
                if (eng.up("http://127.0.0.1:8080/health")) {
                    log("brain ready")
                    return true
                }
                if (!eng.alive("llama")) break
                Thread.sleep(1000)
            }
            if (attempt == 0) {
                log("brain retry")
                eng.disablePin("llama")
            }
        }
        log("brain failed: " + eng.tail("llama"))
        return false
    }

    private fun boot() {
        try {
            if (!eng.llamaModel.exists() || !eng.whisperModel.exists()) {
                log("model files missing, open Lumo")
                booted = false
                return
            }
            Hud.js("lumo.setState('thinking');lumo.caption('Starting Lumo...')")
            log(if (eng.bigMask != null) "cores: fast only (" + eng.bigMask + ")" else "cores: not pinned")
            log("starting ears")
            if (!startEars()) { booted = false; return }
            log("ears ready")
            if (!startBrain()) { booted = false; return }
            Hud.brain = (prefs.getString("brain", null) ?: "Current brain").replace("'", "")
            Hud.js("lumo.brain('" + Hud.brain + "')")
            try { Asr.hint = hands.hintText() } catch (ex: Exception) { }
            val e = Ears(
                { on -> if (on) Hud.js("lumo.setState('listening')") else Hud.js("lumo.clear();lumo.setState('thinking')") },
                { v -> Hud.js("lumo.level($v)") },
                { pcm -> ears?.paused = true; worker.execute { process(pcm) } }
            )
            ears = e
            e.start()
            try { wl?.acquire() } catch (ex: Exception) { }
            Hud.js("lumo.clear();lumo.setState('idle')")
            greet()
            main.postDelayed({ watchBattery() }, 60000)
            main.postDelayed({ watchEngines() }, 30000)
        } catch (ex: Exception) {
            log("start failed: ${ex.message}")
            booted = false
        }
    }

    /** Restarts an engine that has quietly died (Android can kill background child processes). */
    private fun watchEngines() {
        guard.execute {
            try {
                val busy = brainBusy || swapping || ears?.paused == true
                if (!busy) {
                    val earsUp = eng.up("http://127.0.0.1:8081/")
                    val brainUp = eng.up("http://127.0.0.1:8080/health")
                    if (earsUp && brainUp) failCount = 0 else failCount++
                    if (failCount >= 3) {
                        failCount = 0
                        log("restarting engines")
                        if (!earsUp) startEars()
                        if (!brainUp) startBrain()
                    }
                }
            } catch (e: Exception) {
            }
        }
        main.postDelayed({ watchEngines() }, 30000)
    }

    /* ---------- change brain (file already copied by the app screen) ---------- */
    fun swapBrain(newName: String) {
        worker.execute {
            swapping = true
            ears?.paused = true
            Hud.js("lumo.setState('thinking');lumo.caption('Loading your new brain. Please wait...')")
            val fresh = File(filesDir, "llama.new")
            val old = File(filesDir, "llama.old")
            if (!fresh.exists()) { swapping = false; resume(); return@execute }
            eng.stop("llama")
            old.delete()
            eng.llamaModel.renameTo(old)
            fresh.renameTo(eng.llamaModel)
            if (startBrain()) {
                old.delete()
                prefs.edit().putString("brain", newName).apply()
                Hud.brain = newName.replace("'", "")
                Hud.js("lumo.brain('" + Hud.brain + "')")
                swapping = false
                say("My new brain is ready, ${mem.title}.")
            } else {
                eng.stop("llama")
                eng.llamaModel.delete()
                old.renameTo(eng.llamaModel)
                val ok = startBrain()
                swapping = false
                if (ok) say("The new brain would not load, so I went back to the old one.")
                else { log("old brain failed too"); resume() }
            }
        }
    }

    /** Swap the listening model (file already copied by the app screen), with automatic roll back. */
    fun swapEars() {
        worker.execute {
            swapping = true
            ears?.paused = true
            Hud.js("lumo.setState('thinking');lumo.caption('Loading the new listening model...')")
            val fresh = File(filesDir, "whisper.new")
            val old = File(filesDir, "whisper.old")
            if (!fresh.exists()) { swapping = false; resume(); return@execute }
            eng.stop("whisper")
            old.delete()
            eng.whisperModel.renameTo(old)
            fresh.renameTo(eng.whisperModel)
            if (startEars()) {
                old.delete()
                swapping = false
                say("My hearing has been updated, ${mem.title}.")
            } else {
                eng.stop("whisper")
                eng.whisperModel.delete()
                old.renameTo(eng.whisperModel)
                val ok = startEars()
                swapping = false
                if (ok) say("The new listening model would not load, so I went back to the old one.")
                else { log("old ears failed too"); resume() }
            }
        }
    }

    private fun chime() {
        try {
            android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 55)
                .startTone(android.media.ToneGenerator.TONE_PROP_ACK, 140)
        } catch (e: Exception) {
        }
    }

    fun wake() {
        awakeUntil = System.currentTimeMillis() + 60000
        Hud.js("lumo.wake()")
        Hud.js("lumo.setState('listening');lumo.caption('Listening...')")
    }

    fun accessReady() {
        if (!accessNoted && ears != null) {
            accessNoted = true
            say("Phone control is on, ${mem.title}. Try saying, Lumo, go home.")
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
            "tell the time, date and battery, read your calendar, set timers and alarms, take notes, do maths, " +
            "tell jokes, remember things about you, and chat. Try saying, tell me a joke, or, let's chat."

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

    private fun ed(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]
            d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + (if (a[i - 1] == b[j - 1]) 0 else 1))
                prev = tmp
            }
        }
        return d[b.length]
    }

    /** True for "Lumo" and the ways it tends to be misheard (Loma, Lomo, Luma, Limo...). */
    private fun isWake(w: String): Boolean {
        val x = w.lowercase(Locale.US).filter { it.isLetter() }
        if (x.length < 3 || x.length > 7 || x[0] != 'l') return false
        return x in setOf("lumo", "lumu", "luma", "limo", "loomo", "lemo", "lumos", "loma", "lomo", "lumi", "lamo", "lumoh") ||
            ed(x, "lumo") <= 1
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
        val words = text.split(Regex("\\s+")).toMutableList()
        var wakeAt = -1
        for (i in 0 until minOf(3, words.size)) if (isWake(words[i])) { wakeAt = i; break }
        if (wakeAt < 0 && words.size > 1 && isWake(words[words.size - 1])) wakeAt = words.size - 1
        if (wakeAt < 0 && now > awakeUntil && now > chatUntil) {
            log("(ignored) $text"); resume(); return
        }
        if (wakeAt >= 0) {
            words.removeAt(wakeAt)
            chime()
            Hud.js("lumo.wake()")
        }
        val cmd = words.joinToString(" ").trim(',', '.', '!', '?', ' ')
        awakeUntil = now + 60000
        if (chatUntil > now) chatUntil = now + 10 * 60000L
        if (cmd.isEmpty()) { say("Yes, ${mem.title}?"); return }
        log("you: $cmd  [ears " + secs(System.currentTimeMillis() - t0) + "s]")
        val low = cmd.lowercase(Locale.US).replace('\u2019', '\'').trim('.', '!', '?', ' ')

        when {
            low in setOf("stop", "be quiet", "quiet", "cancel", "shut up") -> {
                tts?.stop(); pending.set(0); finishTurn(); return
            }
            low == "shut down" || low == "quit" || low == "exit" || low.contains("shut yourself down") -> {
                say("Shutting down. Goodbye, ${mem.title}.")
                main.postDelayed({ shutdown() }, 3500)
                return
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
                Hud.js("lumo.restartCam()"); say("Restarting the camera."); return
            }
            low.contains("camera") && (low.contains("turn on") || low.contains("switch on") || low.contains("start")) -> {
                Hud.js("lumo.cam(true)"); say("Camera on."); return
            }
            low.contains("camera") && (low.contains("turn off") || low.contains("switch off") || low.contains("stop")) -> {
                Hud.js("lumo.cam(false)"); say("Camera off."); return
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
                    say("I need permission to read your calendar. Open the Lumo app and allow it, then ask me again.")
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
        Hud.js("lumo.setState('thinking')")
        var started = false
        val tBrain = System.currentTimeMillis()
        val reply = try {
            brain.ask(cmd,
                { s ->
                    if (!started) {
                        started = true
                        Hud.js("lumo.setState('speaking')")
                        log("brain first words " + secs(System.currentTimeMillis() - tBrain) + "s")
                    }
                    speak(s)
                },
                { t -> Hud.js("lumo.caption(${q(t)})") })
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
        Hud.js("lumo.setState('speaking');lumo.caption(${q(text)})")
        speak(text)
    }

    private fun finishTurn() {
        pending.set(0)
        Hud.js("lumo.clear();lumo.setState('idle')")
        main.postDelayed({ ears?.paused = false }, 500)
        if (openAccessAfter) {
            openAccessAfter = false
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
            }
        }
    }

    private fun resume() {
        Hud.js("lumo.clear();lumo.setState('idle')")
        main.postDelayed({ ears?.paused = false }, 300)
    }

    fun shutdown() {
        ears?.stop()
        ears = null
        eng.stopAll()
        try { wl?.release() } catch (e: Exception) { }
        booted = false
        Hud.js("lumo.setState('idle');lumo.caption('Lumo is off. Open the app to start him again.')")
        LumoAccess.inst?.setOrb(false)
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        inst = null
        ears?.stop()
        eng.stopAll()
        try { wl?.release() } catch (e: Exception) { }
        tts?.shutdown()
        super.onDestroy()
    }
}
