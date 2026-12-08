package com.lumo.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Asr {
    @Volatile var hint = ""

    private fun wav(pcm: ByteArray): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
        h.putInt(16000); h.putInt(32000); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(pcm.size)
        return h.array() + pcm
    }

    private fun field(b: String, name: String, value: String): ByteArray =
        ("--" + b + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n").toByteArray()

    fun transcribe(pcm: ByteArray): String {
        val b = "----lumo" + System.currentTimeMillis()
        val c = URL("http://127.0.0.1:8081/inference").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 5000
        c.readTimeout = 180000
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
        val prompt = "Lumo is a voice assistant. " + (if (hint.isEmpty()) "" else "Apps: $hint. ") +
            "Commands: open, go to, go home, what time is it, let's chat, remember that."
        val o = c.outputStream
        o.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\nContent-Type: audio/wav\r\n\r\n").toByteArray())
        o.write(wav(pcm))
        o.write("\r\n".toByteArray())
        o.write(field(b, "response_format", "json"))
        o.write(field(b, "temperature", "0.0"))
        o.write(field(b, "temperature_inc", "0.0"))
        o.write(field(b, "language", "en"))
        o.write(field(b, "no_timestamps", "true"))
        o.write(field(b, "prompt", prompt))
        o.write(("--" + b + "--\r\n").toByteArray())
        o.close()
        val txt = c.inputStream.bufferedReader().readText()
        c.disconnect()
        return JSONObject(txt).optString("text", "").trim()
    }
}
