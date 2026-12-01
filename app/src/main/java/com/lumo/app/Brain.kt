package com.lumo.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class Brain {
    private val history = ArrayList<Pair<String, String>>()
    private val system = "You are Lumo, a friendly voice assistant running offline on the user's phone. " +
        "Answer in one or two short spoken sentences. No lists, no markdown, no emojis."

    private fun sentenceEnd(s: StringBuilder): Int {
        for (i in 0 until s.length - 1) {
            val ch = s[i]
            if ((ch == '.' || ch == '!' || ch == '?') && (s[i + 1] == ' ' || s[i + 1] == '\n')) return i
        }
        return -1
    }

    fun ask(user: String, onSentence: (String) -> Unit, onText: (String) -> Unit): String {
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", system))
        for ((r, c) in history.takeLast(6)) msgs.put(JSONObject().put("role", r).put("content", c))
        msgs.put(JSONObject().put("role", "user").put("content", user))
        val body = JSONObject().put("messages", msgs).put("stream", true)
            .put("max_tokens", 120).put("temperature", 0.7)

        val c = URL("http://127.0.0.1:8080/v1/chat/completions").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 5000
        c.readTimeout = 300000
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }

        val full = StringBuilder()
        val pend = StringBuilder()
        val rd = c.inputStream.bufferedReader()
        while (true) {
            val line = rd.readLine() ?: break
            if (!line.startsWith("data:")) continue
            val d = line.substring(5).trim()
            if (d == "[DONE]") break
            val tok = JSONObject(d).optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("delta")?.optString("content", "") ?: ""
            if (tok.isEmpty()) continue
            full.append(tok)
            pend.append(tok)
            onText(full.toString())
            while (true) {
                val i = sentenceEnd(pend)
                if (i < 0) break
                val sent = pend.substring(0, i + 1).trim()
                pend.delete(0, i + 1)
                if (sent.isNotEmpty()) onSentence(sent)
            }
        }
        c.disconnect()
        val rest = pend.toString().trim()
        if (rest.isNotEmpty()) onSentence(rest)
        history.add(Pair("user", user))
        history.add(Pair("assistant", full.toString()))
        while (history.size > 12) history.removeAt(0)
        return full.toString()
    }
}
