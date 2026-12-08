package com.lumo.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Hands(private val ctx: Context) {

    private fun norm(s: String): String = s.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")

    private fun launchables() =
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)

    /** Short list of app names, given to the listening engine so it recognises them. */
    fun hintText(): String {
        val pm = ctx.packageManager
        val names = launchables().map { it.loadLabel(pm).toString() }
            .filter { it.length in 3..14 }.distinct().sorted()
        val sb = StringBuilder()
        for (n in names) {
            if (sb.length + n.length > 170) break
            if (sb.isNotEmpty()) sb.append(", ")
            sb.append(n)
        }
        return sb.toString()
    }

    fun handle(text: String): String? {
        val s = text.lowercase(Locale.US).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        val m = Regex("^(open|launch|start|go to|switch to|take me to)(?: the)? (.+)$").find(s)
        if (m != null) {
            val target = m.groupValues[2]
            if (target == "home" || target == "home screen") return global(AccessibilityService.GLOBAL_ACTION_HOME, "Going home.")
            if (target == "back") return global(AccessibilityService.GLOBAL_ACTION_BACK, "Going back.")
            return openApp(target)
        }
        return when {
            s == "go home" || s == "home" || s == "home screen" ->
                global(AccessibilityService.GLOBAL_ACTION_HOME, "Going home.")
            s == "go back" || s == "back" ->
                global(AccessibilityService.GLOBAL_ACTION_BACK, "Going back.")
            s.contains("recent apps") || s == "recents" ->
                global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Here are your recent apps.")
            s.contains("notification") ->
                global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Opening notifications.")
            s.contains("lock") && s.contains("screen") ->
                if (Build.VERSION.SDK_INT >= 28) global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, "Locking the screen.")
                else "Locking needs a newer Android."
            s.contains("screenshot") ->
                if (Build.VERSION.SDK_INT >= 28) global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, "Taking a screenshot.")
                else "Screenshots need a newer Android."
            s.contains("scroll down") -> swipe(0.5f, 0.7f, 0.5f, 0.3f, "Scrolling down.")
            s.contains("scroll up") -> swipe(0.5f, 0.3f, 0.5f, 0.7f, "Scrolling up.")
            s.contains("swipe left") -> swipe(0.8f, 0.5f, 0.2f, 0.5f, "Swiping left.")
            s.contains("swipe right") -> swipe(0.2f, 0.5f, 0.8f, 0.5f, "Swiping right.")
            s.contains("volume up") || s.contains("louder") -> volume(true)
            s.contains("volume down") || s.contains("quieter") -> volume(false)
            s.contains("flashlight") || s.contains("torch") -> light(!s.contains("off"))
            s.contains("battery") -> {
                val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                "Battery is at " + bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) + " percent."
            }
            s.contains("what time") || s == "time" ->
                "It is " + SimpleDateFormat("h:mm a", Locale.US).format(Date())
            s.contains("what day") || s.contains("the date") || s.contains("today's date") ->
                "Today is " + SimpleDateFormat("EEEE d MMMM", Locale.US).format(Date())
            else -> null
        }
    }

    private fun needAccess(): String {
        ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Phone control is off. Turn on Lumo in Accessibility settings, then ask again."
    }

    private fun global(action: Int, ok: String): String {
        val a = LumoAccess.inst ?: return needAccess()
        a.performGlobalAction(action)
        return ok
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ok: String): String {
        val a = LumoAccess.inst ?: return needAccess()
        val dm = ctx.resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        a.swipe(x1 * w, y1 * h, x2 * w, y2 * h)
        return ok
    }

    private fun volume(up: Boolean): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI
        )
        return if (up) "Volume up." else "Volume down."
    }

    private fun light(on: Boolean): String = try {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        cm.setTorchMode(cm.cameraIdList[0], on)
        if (on) "Flashlight on." else "Flashlight off."
    } catch (e: Exception) {
        "I could not use the flashlight."
    }

    private fun skel(s: String): String = s.replace(Regex("[aeiou]"), "")

    private fun dist(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]
            d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + (if (a[i - 1] == b[j - 1]) 0 else 1))
                prev = tmp
            }
        }
        return d[b.length]
    }

    private fun openApp(name: String): String {
        val pm = ctx.packageManager
        val t = norm(name)
        if (t.isEmpty()) return "Which app should I open?"
        var bestLabel: String? = null
        var bestPkg: String? = null
        var bestScore = Int.MAX_VALUE
        for (ri in launchables()) {
            val label = ri.loadLabel(pm).toString()
            val l = norm(label)
            if (l.isEmpty()) continue
            val score = when {
                l == t -> 0
                l.contains(t) -> 1 + (l.length - t.length)
                t.length > 3 && l.length > 2 && t.contains(l) -> 2 + (t.length - l.length)
                t.length >= 4 && l.length >= 4 && l.startsWith(t.take(4)) -> 50 + Math.abs(l.length - t.length)
                else -> {
                    val d = dist(l, t)
                    val sk = dist(skel(l), skel(t))
                    if (d <= maxOf(1, t.length / 4)) 100 + d
                    else if (skel(t).length >= 3 && sk <= 1) 150 + sk
                    else Int.MAX_VALUE
                }
            }
            if (score < bestScore) {
                bestScore = score
                bestLabel = label
                bestPkg = ri.activityInfo.packageName
            }
        }
        val pkg = bestPkg ?: return "I could not find an app called $name."
        val i = pm.getLaunchIntentForPackage(pkg) ?: return "I could not open $bestLabel."
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        (LumoAccess.inst ?: ctx).startActivity(i)
        return "Opening $bestLabel."
    }
}
