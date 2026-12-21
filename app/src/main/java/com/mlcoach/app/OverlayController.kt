package com.mlcoach.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class OverlayController(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: LinearLayout? = null
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var adviceView: TextView? = null
    private var statsView: TextView? = null
    private var expanded = true

    fun show() {
        main.post {
            if (!Settings.canDrawOverlays(context) || root != null) return@post

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }

            bubble = TextView(context).apply {
                text = "ML"
                textSize = 15f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#0B57D0"))
                    setStroke(3, Color.parseColor("#80D8FF"))
                }
            }

            val bubbleSize = (52 * context.resources.displayMetrics.density).toInt()
            val bubbleParams = LinearLayout.LayoutParams(bubbleSize, bubbleSize)

            panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(18, 10, 18, 10)
                background = GradientDrawable().apply {
                    cornerRadius = 20f
                    setColor(Color.parseColor("#CC101418"))
                    setStroke(2, Color.parseColor("#33B5E5"))
                }
            }

            adviceView = TextView(context).apply {
                text = "ML Coach ready"
                textSize = 13f
                setTextColor(Color.WHITE)
                maxWidth = (210 * context.resources.displayMetrics.density).toInt()
            }

            statsView = TextView(context).apply {
                text = "Waiting for screen capture..."
                textSize = 11f
                setTextColor(Color.parseColor("#B0BEC5"))
            }

            panel?.addView(adviceView)
            panel?.addView(statsView)

            container.addView(bubble, bubbleParams)
            val panelParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8 }
            container.addView(panel, panelParams)

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 24
                y = 120
            }

            attachDrag(bubble!!, lp)
            bubble?.setOnClickListener {
                expanded = !expanded
                panel?.visibility = if (expanded) View.VISIBLE else View.GONE
            }

            wm.addView(container, lp)
            root = container
        }
    }

    private fun attachDrag(view: View, lp: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = lp.x
                    initialY = lp.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) {
                        lp.x = initialX + dx
                        lp.y = initialY + dy
                        root?.let { wm.updateViewLayout(it, lp) }
                        true
                    } else false
                }
                else -> false
            }
        }
    }

    fun update(advice: TacticalAdvice?, frame: VisionFrame?) {
        main.post {
            if (frame != null) {
                val clockStr = frame.gameClockSec?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "--:--"
                val alive = if (frame.isLikelyDead) "DEAD" else "ALIVE"
                statsView?.text = "⏱ $clockStr | E:${frame.enemyIcons} A:${frame.allyIcons} | $alive | ${(frame.confidence * 100).toInt()}%"
            }
            if (advice != null) {
                adviceView?.text = "🎯 ${advice.text}"
            }
        }
    }

    fun hide() {
        main.post {
            root?.let {
                try { wm.removeView(it) } catch (_: Throwable) {}
            }
            root = null
        }
    }
}
