package com.lumo.app

import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Calendar
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.Random

object Greeter {
    private val rnd = Random()
    private var lastOpener = ""

    private val jokes = arrayOf(
        "Why don't scientists trust atoms? Because they make up everything.",
        "What do you call a fake noodle? An impasta.",
        "Why was the math book sad? It had too many problems.",
        "I would tell you a joke about time, but it might take too long.",
        "Why did the scarecrow win an award? He was outstanding in his field."
    )
    private val facts = arrayOf(
        "Fun fact: octopuses have three hearts.",
        "Fun fact: honey never spoils.",
        "Fun fact: a day on Venus is longer than its year.",
        "Fun fact: bananas are berries, but strawberries are not.",
        "Fun fact: sound travels about four times faster in water than in air."
    )
    private val tips = arrayOf(
        "Try asking me for a joke.",
        "You can say, take a note, and I will keep it.",
        "Say, let's chat, and I will keep talking with you.",
        "Ask me to set a timer or an alarm.",
        "Ask me what is on your calendar.",
        "Say, tell me a fun fact."
    )
    private val closers = arrayOf(
        "How can I help?", "What shall we do?", "I am ready when you are.",
        "At your service.", "What would you like to do?"
    )

    private fun pick(a: Array<String>): String = a[rnd.nextInt(a.size)]

    fun greeting(title: String, battery: Int, charging: Boolean, notes: Int, knowsYou: Boolean): String {
        val now = Date()
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val openers = ArrayList<String>()
        if (h < 12) { openers.add("Good morning, $title."); openers.add("Morning, $title."); openers.add("Rise and shine, $title.") }
        else if (h < 18) { openers.add("Good afternoon, $title."); openers.add("Afternoon, $title.") }
        else { openers.add("Good evening, $title."); openers.add("Evening, $title.") }
        openers.add("Hello, $title."); openers.add("Welcome back, $title."); openers.add("Lumo here, $title."); openers.add("Hi there, $title.")
        var opener = openers[rnd.nextInt(openers.size)]
        var tries = 0
        while (opener == lastOpener && tries < 6) { opener = openers[rnd.nextInt(openers.size)]; tries++ }
        lastOpener = opener

        val parts = ArrayList<String>()
        parts.add("It is " + SimpleDateFormat("h:mm a", Locale.US).format(now) + ".")
        parts.add("Today is " + SimpleDateFormat("EEEE d MMMM", Locale.US).format(now) + ".")
        val low = !charging && battery <= 25
        if (!low) parts.add("Your battery is at $battery percent.")
        if (notes > 0) parts.add("You have $notes note" + (if (notes == 1) "" else "s") + ".")
        parts.add(pick(jokes)); parts.add(pick(facts)); parts.add(pick(tips))
        if (!knowsYou) parts.add("I do not know you yet. Tell me your name, or say, call me, and then a name.")
        Collections.shuffle(parts, rnd)
        val chosen = ArrayList<String>(parts.take(2 + rnd.nextInt(2)))
        if (low) chosen.add(0, "Your battery is low, at $battery percent.")
        return opener + " " + chosen.joinToString(" ") + " " + pick(closers)
    }
}
