package com.lumo.app

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.provider.AlarmClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random

class Skills(private val ctx: Context, private val mem: Memory) {
    private val rnd = Random()

    private fun pick(vararg o: String): String = o[rnd.nextInt(o.size)]

    private fun fmt(d: Double): String =
        if (d == Math.floor(d) && Math.abs(d) < 1e12) d.toLong().toString()
        else String.format(Locale.US, "%.2f", d).trimEnd('0').trimEnd('.')

    private val jokes = arrayOf(
        "Why don't scientists trust atoms? Because they make up everything.",
        "I told my phone I needed space. Now it keeps showing me storage warnings.",
        "Why did the computer go to the doctor? It caught a virus.",
        "Why was the math book sad? It had too many problems.",
        "What do you call a fake noodle? An impasta.",
        "Why did the scarecrow win an award? He was outstanding in his field.",
        "I asked my phone for advice. It said, have you tried turning yourself off and on again?",
        "What do you call a sleeping bull? A bulldozer.",
        "Why can't your nose be twelve inches long? Because then it would be a foot.",
        "I would tell you a joke about time, but it might take too long."
    )

    private val facts = arrayOf(
        "Honey never spoils. Archaeologists have found edible honey in ancient Egyptian tombs.",
        "Octopuses have three hearts and blue blood.",
        "A day on Venus is longer than a year on Venus.",
        "Bananas are berries, but strawberries are not.",
        "Lightning is several times hotter than the surface of the sun.",
        "Your heart beats about one hundred thousand times every day.",
        "Sound travels about four times faster in water than in air.",
        "The Eiffel Tower grows a few centimetres taller in summer, because metal expands in the heat.",
        "Wombats produce cube shaped droppings.",
        "Some turtles can breathe through their bottoms."
    )

    private fun launch(i: Intent): Boolean = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        (LumoAccess.inst ?: ctx).startActivity(i)
        true
    } catch (e: Exception) {
        false
    }

    private fun battery(): Int {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    fun handle(text: String): String? {
        val s = text.lowercase(Locale.US).replace('\u2019', '\'')
            .replace(Regex("[^a-z0-9 '.+*/%:-]"), " ").replace(Regex("\\s+"), " ").trim().trimEnd('.')
        val t = s.replace(".", "")
        val title = mem.title

        /* small talk */
        if (Regex("^(hello|hi|hey|hey there|hi there|hello there)$").matches(s))
            return pick("Hello, $title. Good to hear from you.", "Hi there, $title. What shall we do?", "Hello, $title. I am all ears.")
        if (s.contains("how are you"))
            return pick("I am doing very well, $title, thank you for asking. How are you?", "Running smoothly and happy to chat. How is your day going?")
        if (Regex("^(thanks|thank you|thanks a lot|thank you very much|cheers)$").matches(s))
            return pick("You are welcome, $title.", "Any time, $title.", "My pleasure.")
        if (s == "good morning" || s == "good afternoon" || s == "good evening")
            return s.replaceFirstChar { it.uppercase() } + ", $title. How can I help?"
        if (s.contains("who are you") || s.contains("your name") || s.contains("what are you"))
            return "I am Lumo, your personal assistant. I live on your phone and I work completely offline."
        if (s.contains("i'm bored") || s.contains("i am bored"))
            return "Shall I tell you a joke, a fun fact, or flip a coin? Just say which."
        if (s.contains("i love you")) return "That is very kind of you, $title. I am glad to be of service."
        if (s.contains("are you there") || s.contains("can you hear me")) return "Yes, $title, I am here and listening."

        /* fun */
        if (s.contains("joke")) return jokes[rnd.nextInt(jokes.size)]
        if (s.contains("fun fact") || s.contains("random fact") || s.contains("interesting fact") || s == "tell me a fact")
            return facts[rnd.nextInt(facts.size)]
        if (s.contains("flip a coin") || s.contains("toss a coin") || s.contains("heads or tails"))
            return "It is " + (if (rnd.nextBoolean()) "heads." else "tails.")
        if (s.contains("roll a die") || s.contains("roll a dice") || s.contains("roll the dice"))
            return "You rolled a " + (rnd.nextInt(6) + 1) + "."
        val rn = Regex("(?:number|random) between (\\d+) and (\\d+)").find(s)
        if (rn != null) {
            val lo = rn.groupValues[1].toIntOrNull()
            val hi = rn.groupValues[2].toIntOrNull()
            if (lo != null && hi != null && hi >= lo) return "Your number is " + (lo + rnd.nextInt(hi - lo + 1)) + "."
        }

        /* maths */
        val mathy = s.startsWith("what is ") || s.startsWith("what's ") || s.startsWith("whats ") ||
            s.startsWith("calculate ") || s.startsWith("how much is ") || s.startsWith("work out ")
        if (mathy) {
            val pc = Regex("(\\d+(?:\\.\\d+)?) ?(?:%|percent) of (\\d+(?:\\.\\d+)?)").find(s)
            if (pc != null) return "That is " + fmt(pc.groupValues[1].toDouble() / 100.0 * pc.groupValues[2].toDouble()) + "."
            val sq = Regex("square root of (\\d+(?:\\.\\d+)?)").find(s)
            if (sq != null) return "The square root is " + fmt(Math.sqrt(sq.groupValues[1].toDouble())) + "."
            val op = Regex("(-?\\d+(?:\\.\\d+)?) ?(plus|\\+|minus|-|times|multiplied by|x|\\*|divided by|over|/) ?(-?\\d+(?:\\.\\d+)?)").find(s)
            if (op != null) {
                val a = op.groupValues[1].toDouble()
                val b = op.groupValues[3].toDouble()
                val r: Double? = when (op.groupValues[2]) {
                    "plus", "+" -> a + b
                    "minus", "-" -> a - b
                    "times", "multiplied by", "x", "*" -> a * b
                    else -> if (b == 0.0) null else a / b
                }
                return if (r == null) "I cannot divide by zero, $title." else "That is " + fmt(r) + "."
            }
        }

        /* timers and alarms */
        val tm = Regex("timer (?:for )?(\\d+) ?(second|sec|minute|min|hour)").find(s)
        if (tm != null) {
            val n = tm.groupValues[1].toIntOrNull()
            if (n != null && n in 1..100000) {
                val u = tm.groupValues[2]
                val secs = if (u.startsWith("sec")) n else if (u.startsWith("min")) n * 60 else n * 3600
                val word = if (u.startsWith("sec")) "second" else if (u.startsWith("min")) "minute" else "hour"
                val i = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, secs)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, "Lumo")
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                return if (launch(i)) "Timer set for $n $word" + (if (n == 1) "." else "s.") else "I could not set a timer on this phone."
            }
        }
        val al = Regex("alarm (?:for |at )?(\\d{1,2})(?::(\\d{2}))? ?(am|pm)?").find(t)
        if (al != null) {
            var h = al.groupValues[1].toInt()
            val m = al.groupValues[2].toIntOrNull() ?: 0
            val ap = al.groupValues[3]
            if (ap == "pm" && h < 12) h += 12
            if (ap == "am" && h == 12) h = 0
            if (h in 0..23 && m in 0..59) {
                val i = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, h)
                    .putExtra(AlarmClock.EXTRA_MINUTES, m)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, "Lumo")
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                val h12 = if (h % 12 == 0) 12 else h % 12
                val label = h12.toString() + ":" + String.format(Locale.US, "%02d", m) + (if (h < 12) " AM" else " PM")
                return if (launch(i)) "Alarm set for $label." else "I could not set an alarm on this phone."
            }
        }

        /* notes and lists */
        val nt = Regex("^(?:take a note|make a note|add a note|note that|note)(?: that)? (.+)$").find(s)
        if (nt != null) { mem.addNote(nt.groupValues[1]); return "Noted." }
        val ad = Regex("^add (.+) to (?:my )?(?:to do list|todo list|shopping list|list|notes)$").find(s)
        if (ad != null) { mem.addNote(ad.groupValues[1]); return "Added to your list." }
        if (s.contains("read my notes") || s.contains("read my list") || s.contains("what are my notes") ||
            s.contains("what's on my list") || s.contains("what is on my list")) return mem.notesText()
        if (s.contains("clear my notes") || s.contains("clear my list") || s.contains("delete my notes")) {
            mem.clearNotes()
            return "Your notes are cleared."
        }

        /* briefing and status */
        if (s.contains("brief me") || s.contains("daily briefing") || s.contains("morning briefing") || s.contains("my briefing")) {
            val now = Date()
            return "Here is your briefing, $title. It is " + SimpleDateFormat("h:mm a", Locale.US).format(now) +
                " on " + SimpleDateFormat("EEEE d MMMM", Locale.US).format(now) +
                ". Your battery is at " + battery() + " percent. " + mem.notesText()
        }
        if (s.contains("status report") || s.contains("system status") || s.contains("how are you running"))
            return "All systems are running, $title. Battery is at " + battery() + " percent. I remember " +
                mem.factCount() + " things about you, and you have " + mem.noteCount() + " notes."

        return null
    }
}
