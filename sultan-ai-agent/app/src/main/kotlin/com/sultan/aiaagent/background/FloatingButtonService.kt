package com.sultan.aiaagent.background

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import com.sultan.aiaagent.MainActivity
import com.sultan.aiaagent.R
import com.sultan.aiaagent.data.tr
import kotlin.math.abs

/** A draggable button over other apps that opens the voice screen. It only opens the app; it never listens by itself. */
class FloatingButtonService : Service() {
    private var button: ImageView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        if (button == null) show()
        return START_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show() {
        val wm = getSystemService(WindowManager::class.java)
        val d = resources.displayMetrics.density
        val view = ImageView(this).apply {
            setImageResource(R.drawable.ic_agent)
            setColorFilter(0xFFFFFFFF.toInt())
            val p = (14 * d).toInt(); setPadding(p, p, p, p)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE60F766E.toInt()) }
            contentDescription = tr("Open Sultan AI Agent", "Sultan AI Agent খুলুন")
            setOnClickListener {
                startActivity(Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "voice").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        val size = (56 * d).toInt()
        val lp = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = (resources.displayMetrics.heightPixels * 0.6).toInt() }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx; val dy = e.rawY - ty
                    if (moved || abs(dx) > slop || abs(dy) > slop) { moved = true; lp.x = sx + dx.toInt(); lp.y = sy + dy.toInt(); wm.updateViewLayout(v, lp) }
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick()
            }
            true
        }
        runCatching { wm.addView(view, lp) }.onSuccess { button = view }.onFailure { stopSelf() }
    }

    override fun onDestroy() {
        button?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        button = null
        super.onDestroy()
    }

    companion object {
        /** Started from the visible app, so an ordinary service is enough. */
        fun sync(c: Context, enabled: Boolean) {
            val i = Intent(c, FloatingButtonService::class.java)
            if (enabled && Settings.canDrawOverlays(c)) runCatching { c.startService(i) } else c.stopService(i)
        }
    }
}
