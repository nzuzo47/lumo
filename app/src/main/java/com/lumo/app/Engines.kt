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
    private val procs = ArrayList<Process>()
    private val tails = HashMap<String, MutableList<String>>()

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
        tmp.renameTo(dest)
    }

    fun start(name: String, exe: String, vararg args: String) {
        val cmd = ArrayList<String>()
        cmd.add("$lib/$exe")
        cmd.addAll(args)
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        procs.add(p)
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
        for (p in procs) p.destroy()
    }
}
