package com.lumo.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.webkit.WebView

class LumoAccess : AccessibilityService() {
    companion object {
        @Volatile var inst: LumoAccess? = null
    }

    private var orb: WebView? = null
    private val ui = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        inst = this
        showOrb()
        LumoService.inst?.accessReady()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        inst = null
        removeOrb()
        return super.onUnbind(intent)
    }

    /** The floating orb that stays on top of other apps. Drag it; tap to wake; hold to open Lumo. */
    private fun showOrb() {
        if (orb != null) return
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val d = resources.displayMetrics.density
            val size = (92 * d).toInt()
            val w = WebView(this)
            w.settings.javaScriptEnabled = true
            w.setBackgroundColor(Color.TRANSPARENT)
            w.webViewClient = Hud.client(this)
            val p = WindowManager.LayoutParams(
                size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            )
            p.gravity = Gravity.TOP or Gravity.START
            p.x = (12 * d).toInt()
            p.y = (220 * d).toInt()
            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            var moved = false
            var downT = 0L
            w.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y
                        moved = false; downT = System.currentTimeMillis()
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - downX).toInt()
                        val dy = (e.rawY - downY).toInt()
                        if (Math.abs(dx) > 12 || Math.abs(dy) > 12) moved = true
                        if (moved) {
                            p.x = startX + dx
                            p.y = startY + dy
                            try { wm.updateViewLayout(w, p) } catch (ex: Exception) { }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            if (System.currentTimeMillis() - downT > 600) openLumo() else LumoService.inst?.wake()
                        }
                    }
                }
                true
            }
            wm.addView(w, p)
            w.loadUrl("https://appassets.androidplatform.net/assets/orb.html")
            Hud.attach(w)
            orb = w
        } catch (e: Exception) {
            Hud.js("lumo.log('orb unavailable')")
        }
    }

    private fun removeOrb() {
        val w = orb ?: return
        try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(w) } catch (e: Exception) { }
        Hud.detach(w)
        orb = null
    }

    fun setOrb(visible: Boolean) {
        ui.post {
            val show = visible && LumoService.inst != null
            orb?.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    private fun openLumo() {
        try {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (e: Exception) {
        }
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        val p = Path()
        p.moveTo(x1, y1)
        p.lineTo(x2, y2)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 300))
            .build()
        dispatchGesture(g, null, null)
    }
}
