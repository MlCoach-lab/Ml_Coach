package com.mlcoach.app

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class OverlayController(
    private val context: Context,
    private val onStopRequested: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var rootView: LinearLayout? = null
    private var timerText: TextView? = null
    private var callText: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var isRunning = false

    fun updateRunning(running: Boolean) {
        isRunning = running
        if (!running) {
            remove()
        }
    }

    fun show() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { show() }
            return
        }
        if (rootView != null) return

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#CC101826"))
            cornerRadius = 28f
            setStroke(2, Color.parseColor("#4DD0E1"))
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(24, 16, 24, 16)
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val timer = TextView(context).apply {
            text = "ML --:--"
            setTextColor(Color.parseColor("#80DEEA"))
            textSize = 13f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

        val closeBtn = TextView(context).apply {
            text = "  ×"
            setTextColor(Color.parseColor("#FF8A80"))
            textSize = 15f
            setOnClickListener { onStopRequested() }
        }

        headerRow.addView(timer)
        headerRow.addView(closeBtn)

        val call = TextView(context).apply {
            text = "Waiting..."
            setTextColor(Color.WHITE)
            textSize = 11f
            maxWidth = 340
            setPadding(0, 4, 0, 0)
        }

        container.addView(headerRow)
        container.addView(call)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 140
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        container.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = lp.x
                    initialY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    // For Gravity.TOP | Gravity.END, moving left increases x
                    lp.x = (initialX - (event.rawX - touchX).toInt()).coerceAtLeast(0)
                    lp.y = (initialY + (event.rawY - touchY).toInt()).coerceAtLeast(0)
                    try {
                        windowManager.updateViewLayout(v, lp)
                    } catch (_: Throwable) {
                    }
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(container, lp)
            rootView = container
            timerText = timer
            callText = call
            params = lp
        } catch (_: Throwable) {
        }
    }

    fun render(state: CoachState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { render(state) }
            return
        }
        if (!isRunning) return
        if (rootView == null) show()
        val clockLabel = if (state.inMatch) state.formattedClock else "--:--"
        timerText?.text = if (state.isDead && state.respawnSeconds != null) {
            "DEAD ${state.respawnSeconds}s"
        } else {
            "ML $clockLabel"
        }
        callText?.text = state.tacticalCall
    }

    fun remove() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { remove() }
            return
        }
        val view = rootView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Throwable) {
        }
        rootView = null
        timerText = null
        callText = null
        params = null
    }
}
