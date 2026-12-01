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

    fun handle(text: String): String? {
        val s = text.lowercase(Locale.US).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        val m = Regex("^(open|launch|start) (.+)$").find(s)
        if (m != null) return openApp(m.groupValues[2])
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

    private fun openApp(name: String): String {
        val pm = ctx.packageManager
        val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val t = name.trim()
        var best: Pair<String, String>? = null
        for (ri in list) {
            val label = ri.loadLabel(pm).toString()
            val l = label.lowercase(Locale.US).replace(Regex("[^a-z0-9 ]"), "")
            val ok = l == t || l.contains(t) || (l.length > 2 && t.contains(l))
            if (ok && (best == null || l == t)) best = Pair(label, ri.activityInfo.packageName)
        }
        val b = best ?: return "I could not find an app called $name."
        val i = pm.getLaunchIntentForPackage(b.second) ?: return "I could not open ${b.first}."
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return "Opening ${b.first}."
    }
}
