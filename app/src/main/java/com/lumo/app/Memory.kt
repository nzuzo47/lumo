package com.lumo.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Memory(ctx: Context) {
    private val file = File(ctx.filesDir, "memory.json")
    private val facts = ArrayList<String>()
    private val hist = ArrayList<Pair<String, String>>()
    var title = "sir"
        private set

    init { load() }

    private fun load() {
        try {
            if (!file.exists()) return
            val o = JSONObject(file.readText())
            title = o.optString("title", "sir")
            val f = o.optJSONArray("facts")
            if (f != null) for (i in 0 until f.length()) facts.add(f.getString(i))
            val h = o.optJSONArray("history")
            if (h != null) for (i in 0 until h.length()) {
                val e = h.getJSONArray(i)
                hist.add(Pair(e.getString(0), e.getString(1)))
            }
        } catch (e: Exception) {
        }
    }

    @Synchronized
    private fun save() {
        try {
            val o = JSONObject()
            o.put("title", title)
            o.put("facts", JSONArray(facts))
            val h = JSONArray()
            for ((r, c) in hist) h.put(JSONArray().put(r).put(c))
            o.put("history", h)
            file.writeText(o.toString())
        } catch (e: Exception) {
        }
    }

    private fun add(f: String) {
        if (facts.any { it.equals(f, ignoreCase = true) }) return
        facts.add(f)
        while (facts.size > 40) facts.removeAt(0)
        save()
    }

    fun history(): List<Pair<String, String>> = hist.takeLast(6)

    fun addTurn(user: String, bot: String) {
        hist.add(Pair("user", user))
        hist.add(Pair("assistant", bot))
        while (hist.size > 8) hist.removeAt(0)
        save()
    }

    fun factsText(): String = facts.takeLast(10).joinToString("; ")

    fun clear() {
        facts.clear()
        hist.clear()
        save()
    }

    fun forgetLast() {
        if (facts.isNotEmpty()) facts.removeAt(facts.size - 1)
        save()
    }

    private fun spoken(f: String): String = f
        .replace("The user's ", "Your ")
        .replace("The user likes ", "You like ")
        .replace("The user lives in ", "You live in ")
        .replace("The user works ", "You work ")
        .replace("Note: ", "")

    fun recall(): String {
        if (facts.isEmpty()) return "I do not know much about you yet. Tell me about yourself, or say remember, and then something."
        return "Here is what I remember. " + facts.takeLast(5).joinToString(". ") { spoken(it) } + "."
    }

    /** Returns a spoken reply for explicit memory commands, or null. Passive facts are saved silently. */
    fun learn(text: String): String? {
        val t = text.replace('\u2019', '\'').trim().trimEnd('.', '!', '?', ' ')
        val ic = RegexOption.IGNORE_CASE
        Regex("^call me (.+)$", ic).find(t)?.let {
            title = it.groupValues[1].trim()
            save()
            return "Alright, I will call you $title."
        }
        Regex("^(?:my name is|i(?: am|'m) called) (.+)$", ic).find(t)?.let {
            val n = it.groupValues[1].trim()
            add("The user's name is $n")
            return "Nice to meet you, $n."
        }
        Regex("^remember (?:that )?(.+)$", ic).find(t)?.let {
            add("Note: " + it.groupValues[1].trim())
            return "Got it. I will remember that."
        }
        Regex("^i (?:really |also )?(?:like|love|enjoy) (.+)$", ic).find(t)?.let {
            add("The user likes " + it.groupValues[1].trim())
        }
        Regex("^i live in (.+)$", ic).find(t)?.let { add("The user lives in " + it.groupValues[1].trim()) }
        Regex("^i(?: am|'m) from (.+)$", ic).find(t)?.let { add("The user lives in " + it.groupValues[1].trim()) }
        Regex("^i work (.+)$", ic).find(t)?.let { add("The user works " + it.groupValues[1].trim()) }
        Regex("^my birthday is (.+)$", ic).find(t)?.let { add("The user's birthday is " + it.groupValues[1].trim()) }
        Regex("^my favou?rite (.+?) is (.+)$", ic).find(t)?.let {
            add("The user's favorite " + it.groupValues[1].trim() + " is " + it.groupValues[2].trim())
        }
        return null
    }
}
