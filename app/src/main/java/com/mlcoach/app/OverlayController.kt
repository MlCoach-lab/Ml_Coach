package com.mlcoach.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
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
                textSize = 14f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#0B57D0"))
                    setStroke(3, Color.parseColor("#80D8FF"))
                }
            }

            val density = context.resources.displayMetrics.density
            val bubbleSize = (44 * density).toInt()
            val bubbleParams = LinearLayout.LayoutParams(bubbleSize, bubbleSize)

            panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(14, 7, 14, 7)
                background = GradientDrawable().apply {
                    cornerRadius = 16f
                    setColor(Color.parseColor("#CC101418"))
                    setStroke(2, Color.parseColor("#33B5E5"))
                }
            }

            adviceView = TextView(context).apply {
                text = "ML Coach ready"
                textSize = 11.5f
                setTextColor(Color.WHITE)
                maxWidth = (175 * density).toInt()
            }

            statsView = TextView(context).apply {
                text = "Waiting for screen capture..."
                textSize = 10f
                setTextColor(Color.parseColor("#B0BEC5"))
            }

            panel?.addView(adviceView)
            panel?.addView(statsView)

            container.addView(bubble, bubbleParams)
            val panelParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 5 }
            container.addView(panel, panelParams)

            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            val isLandscape = dm.widthPixels > dm.heightPixels
            val startX = if (isLandscape) {
                (dm.widthPixels * 0.66f).toInt().coerceAtLeast(24)
            } else {
                (dm.widthPixels * 0.40f).toInt().coerceAtLeast(24)
            }
            val startY = (dm.heightPixels * 0.08f).toInt().coerceAtLeast(60)

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = startX
                y = startY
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
            if (frame == null) {
                statsView?.text = "Waiting for screen capture..."
                return@post
            }

            if (!frame.inMatch) {
                adviceView?.text = "🎮 Lobby / waiting for MLBB match..."
                statsView?.text = "⏱ --:-- | Capture active"
                return@post
            }

            val clockStr = frame.gameClockSec?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "--:--"
            val alive = if (frame.isLikelyDead) "DEAD" else "ALIVE"
            statsView?.text = "⏱ $clockStr | E:${frame.enemyIcons} A:${frame.allyIcons} | $alive | ${(frame.confidence * 100).toInt()}%"

            if (advice != null) {
                adviceView?.text = "🎯 ${advice.text}"
            } else {
                val cur = adviceView?.text?.toString() ?: ""
                if (cur.startsWith("🎮") || cur == "ML Coach ready") {
                    adviceView?.text = "In match — analyzing..."
                }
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
