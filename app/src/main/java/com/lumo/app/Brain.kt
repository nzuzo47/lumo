package com.lumo.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Brain(private val mem: Memory) {

    private fun system(): String {
        val facts = mem.factsText()
        return "You are Lumo, a friendly male voice assistant living on the user's phone. You are a he. " +
            "Address the user as \"" + mem.title + "\". Talk naturally, in one to three short sentences. " +
            "Never use lists, markdown or emojis. " +
            "IMPORTANT: you cannot see the user's calendar, schedule, messages, contacts, location or the internet. " +
            "Never invent appointments, meetings, messages, people, events or facts about the user's life. " +
            "Never say you checked, looked up or saw anything. If you are not sure, say so briefly. " +
            "The only things you know about the user are these: " + (if (facts.isEmpty()) "nothing yet." else facts + ".")
    }

    private fun sentenceEnd(s: StringBuilder): Int {
        for (i in 0 until s.length - 1) {
            val ch = s[i]
            if ((ch == '.' || ch == '!' || ch == '?') && (s[i + 1] == ' ' || s[i + 1] == '\n')) return i
        }
        return -1
    }

    fun ask(user: String, onSentence: (String) -> Unit, onText: (String) -> Unit): String {
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", system()))
        for ((r, c) in mem.history()) msgs.put(JSONObject().put("role", r).put("content", c))
        val now = SimpleDateFormat("EEEE d MMMM yyyy, h:mm a", Locale.US).format(Date())
        msgs.put(JSONObject().put("role", "user").put("content", user + "\n[It is now " + now + ".]"))
        val body = JSONObject().put("messages", msgs).put("stream", true)
            .put("max_tokens", 80).put("temperature", 0.6)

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
            val delta = JSONObject(d).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
            if (delta.isNull("content")) continue
            val tok = delta.optString("content", "")
            if (tok.isEmpty() || tok == "null") continue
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
        mem.addTurn(user, full.toString())
        return full.toString()
    }
}
