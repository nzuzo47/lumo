package com.lumo.app

import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class Cal(private val ctx: Context) {
    fun query(low: String, title: String): String {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        var label = "today"
        var days = 1
        if (low.contains("tomorrow")) { c.add(Calendar.DAY_OF_YEAR, 1); label = "tomorrow" }
        else if (low.contains("week")) { days = 7; label = "this week" }
        val start = c.timeInMillis
        val end = start + days * 86400000L
        val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(b, start)
        ContentUris.appendId(b, end)
        val lines = ArrayList<String>()
        try {
            val cur = ctx.contentResolver.query(
                b.build(),
                arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
                null, null, "begin ASC"
            )
            if (cur != null) {
                cur.use {
                    val tf = SimpleDateFormat("EEEE h:mm a", Locale.US)
                    val tt = SimpleDateFormat("h:mm a", Locale.US)
                    while (it.moveToNext() && lines.size < 5) {
                        val name = it.getString(0) ?: "an event"
                        val begin = it.getLong(1)
                        val allDay = it.getInt(2) == 1
                        lines.add(
                            if (allDay) "All day, $name."
                            else (if (days > 1) tf.format(Date(begin)) else "At " + tt.format(Date(begin))) + ", $name."
                        )
                    }
                }
            }
        } catch (e: SecurityException) {
            return "I do not have permission to read your calendar, $title."
        } catch (e: Exception) {
            return "I could not read your calendar on this phone, $title."
        }
        if (lines.isEmpty()) return "Your calendar has nothing for $label, $title."
        return "You have " + lines.size + (if (lines.size == 1) " event " else " events ") + label + ". " + lines.joinToString(" ")
    }
}
