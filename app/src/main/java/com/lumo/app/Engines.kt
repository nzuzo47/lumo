package com.lumo.app

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections

class Engines(private val ctx: Context, private val log: (String) -> Unit) {
    private val lib = ctx.applicationInfo.nativeLibraryDir
    val llamaModel = File(ctx.filesDir, "llama.gguf")
    val whisperModel = File(ctx.filesDir, "whisper.bin")
    private val named = HashMap<String, Process>()
    private val tails = HashMap<String, MutableList<String>>()
    private val pinOff = HashSet<String>()

    /** Hex mask of the fastest CPU cores (here cpu4 to cpu7 gives f0), or null if all cores are equal or unreadable. */
    val bigMask: String? by lazy { computeBigMask() }

    /** How many threads the engines should use: one per fast core. */
    val threads: Int by lazy { bigMask?.let { Integer.bitCount(Integer.parseInt(it, 16)) } ?: 4 }

    private fun computeBigMask(): String? {
        try {
            val f = IntArray(16)
            var n = 0
            while (n < 16) {
                val p = File("/sys/devices/system/cpu/cpu$n/cpufreq/cpuinfo_max_freq")
                if (!p.exists()) break
                f[n] = p.readText().trim().toInt()
                n++
            }
            if (n < 4) return null
            var mx = 0
            for (i in 0 until n) if (f[i] > mx) mx = f[i]
            var mask = 0
            var big = 0
            for (i in 0 until n) if (f[i] == mx) { mask = mask or (1 shl i); big++ }
            if (big == n) return null
            return Integer.toHexString(mask)
        } catch (e: Exception) {
            return null
        }
    }

    fun disablePin(name: String) { pinOff.add(name) }

    /** Rejects the wrong file being picked in a slot. */
    fun valid(f: File, llama: Boolean): Boolean {
        if (!f.exists()) return false
        val head = ByteArray(4)
        val n = f.inputStream().use { it.read(head) }
        if (n < 4) return false
        val isGguf = String(head) == "GGUF"
        return if (llama) {
            isGguf && f.length() > 100L * 1024 * 1024
        } else {
            !isGguf && f.length() < 1000L * 1024 * 1024
        }
    }

    fun copy(uri: Uri, dest: File) {
        val tmp = File(dest.path + ".part")
        val input = ctx.contentResolver.openInputStream(uri) ?: throw Exception("cannot open file")
        input.use { src ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                var total = 0L
                var next = 128L shl 20
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                    if (total >= next) {
                        log("copied ${total shr 20} MB")
                        next += 128L shl 20
                    }
                }
            }
        }
        dest.delete()
        tmp.renameTo(dest)
    }

    /** Kills an engine left running by an earlier session, using its saved process id. */
    fun killStale(name: String) {
        val f = File(ctx.filesDir, "$name.pid")
        try {
            val pid = f.readText().trim().toInt()
            if (pid != android.os.Process.myPid()) {
                val cmd = File("/proc/$pid/cmdline").readText()
                if (cmd.contains("_server.so")) android.os.Process.killProcess(pid)
            }
        } catch (e: Exception) {
        }
        f.delete()
    }

    fun start(name: String, exe: String, vararg args: String) {
        killStale(name)
        named.remove(name)?.destroy()
        Thread.sleep(400)
        val pidFile = File(ctx.filesDir, "$name.pid")
        val sb = StringBuilder()
        val pin = if (bigMask != null && !pinOff.contains(name) && File("/system/bin/taskset").exists())
            "/system/bin/taskset " + bigMask + " " else ""
        sb.append("echo \$\$ > '").append(pidFile.path).append("'; exec ").append(pin).append("'").append(lib).append("/").append(exe).append("'")
        for (a in args) sb.append(" '").append(a).append("'")
        val p = ProcessBuilder("/system/bin/sh", "-c", sb.toString()).redirectErrorStream(true).start()
        named[name] = p
        val tail = Collections.synchronizedList(ArrayList<String>())
        tails[name] = tail
        Thread {
            try {
                p.inputStream.bufferedReader().forEachLine {
                    tail.add(it)
                    if (tail.size > 12) tail.removeAt(0)
                }
            } catch (e: Exception) {
            }
        }.start()
    }

    fun alive(name: String): Boolean {
        val p = named[name] ?: return false
        return try {
            p.exitValue()
            false
        } catch (e: IllegalThreadStateException) {
            true
        }
    }

    fun stop(name: String) {
        killStale(name)
        named.remove(name)?.destroy()
    }

    fun tail(name: String): String {
        val t = tails[name] ?: return ""
        return synchronized(t) { t.takeLast(3).joinToString(" | ") }
    }

    fun up(url: String): Boolean = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 800
        c.readTimeout = 800
        val ok = c.responseCode == 200
        c.disconnect()
        ok
    } catch (e: Exception) {
        false
    }

    fun waitReady(url: String, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (up(url)) return true
            Thread.sleep(1000)
        }
        return false
    }

    fun stopAll() {
        stop("llama")
        stop("whisper")
    }
}
