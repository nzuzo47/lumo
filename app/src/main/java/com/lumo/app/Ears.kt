package com.lumo.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque

class Ears(
    private val onSpeech: (Boolean) -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onUtterance: (ByteArray) -> Unit
) {
    @Volatile var paused = false
    @Volatile private var running = false

    fun start() {
        running = true
        Thread { loop() }.start()
    }

    fun stop() { running = false }

    private fun bytes(s: ShortArray, n: Int): ByteArray {
        val b = ByteArray(n * 2)
        for (i in 0 until n) {
            b[i * 2] = (s[i].toInt() and 0xFF).toByte()
            b[i * 2 + 1] = (s[i].toInt() shr 8).toByte()
        }
        return b
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val rate = 16000
        val frame = 512
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, frame * 8)
        )
        rec.startRecording()
        val buf = ShortArray(frame)
        val pre = ArrayDeque<ByteArray>()
        val cur = ByteArrayOutputStream()
        var floor = 300.0
        var speaking = false
        var loud = 0
        var quiet = 0
        var frames = 0
        var tick = 0
        while (running) {
            val n = rec.read(buf, 0, frame)
            if (n <= 0) continue
            if (paused) {
                if (speaking) { speaking = false; cur.reset() }
                loud = 0
                pre.clear()
                continue
            }
            var sum = 0.0
            for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
            val rms = Math.sqrt(sum / n)
            val thr = maxOf(floor * 3.0, 600.0)
            tick++
            if (tick % 3 == 0) onLevel((rms / 4000.0).coerceIn(0.0, 1.0).toFloat())
            val chunk = bytes(buf, n)
            if (!speaking) {
                floor = minOf(floor * 0.98 + rms * 0.02, 2000.0)
                pre.add(chunk)
                if (pre.size > 8) pre.removeFirst()
                if (rms > thr) loud++ else loud = 0
                if (loud >= 3) {
                    speaking = true
                    quiet = 0
                    frames = 0
                    cur.reset()
                    for (p in pre) cur.write(p)
                    pre.clear()
                    onSpeech(true)
                }
            } else {
                cur.write(chunk)
                frames++
                if (rms > thr * 0.7) quiet = 0 else quiet++
                if (quiet > 36 || frames > 470) {
                    speaking = false
                    loud = 0
                    val voiced = frames - quiet
                    onSpeech(false)
                    if (voiced > 12) onUtterance(cur.toByteArray())
                    cur.reset()
                }
            }
        }
        rec.stop()
        rec.release()
    }

    companion object {
        private fun wav(pcm: ByteArray): ByteArray {
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
            h.putInt(16000); h.putInt(32000); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(pcm.size)
            return h.array() + pcm
        }

        fun transcribe(pcm: ByteArray): String {
            val boundary = "----lumo" + System.currentTimeMillis()
            val c = URL("http://127.0.0.1:8081/inference").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 5000
            c.readTimeout = 180000
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            val o = c.outputStream
            o.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
            o.write(wav(pcm))
            o.write("\r\n--$boundary\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n".toByteArray())
            o.write("--$boundary\r\nContent-Disposition: form-data; name=\"temperature\"\r\n\r\n0.0\r\n".toByteArray())
            o.write("--$boundary--\r\n".toByteArray())
            o.close()
            val txt = c.inputStream.bufferedReader().readText()
            c.disconnect()
            return JSONObject(txt).optString("text", "").trim()
        }
    }
}
