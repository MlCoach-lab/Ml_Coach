package com.mlcoach.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var statusView: TextView
    private lateinit var adviceView: TextView

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, CoachService::class.java).apply {
                action = CoachService.ACTION_START
                putExtra(CoachService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(CoachService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
        } else {
            statusView.text = "Screen capture permission denied."
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val busListener: (VisionFrame?, TacticalAdvice?, Boolean) -> Unit = { _, advice, running ->
        runOnUiThread {
            statusView.text = if (running) "ML Coach is running (screen analysis active)" else "ML Coach is stopped"
            if (advice != null) {
                adviceView.text = "🎯 ${advice.text}\nConfidence: ${(advice.confidence * 100).toInt()}%"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        scroll.addView(root)

        val title = TextView(this).apply {
            text = "ML Coach"
            textSize = 30f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0B57D0"))
            gravity = Gravity.CENTER
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = "Offline MLBB Tactical Companion (Advisory Only)"
            textSize = 14f
            setTextColor(Color.DKGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 32)
        }
        root.addView(subtitle)

        statusView = TextView(this).apply {
            text = "ML Coach is stopped"
            textSize = 16f
            setTextColor(Color.BLACK)
            setPadding(0, 12, 0, 12)
            gravity = Gravity.CENTER
        }
        root.addView(statusView)

        val overlayBtn = Button(this).apply {
            text = "1. Grant Overlay Permission"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                } else {
                    statusView.text = "Overlay permission already granted."
                }
            }
        }
        root.addView(overlayBtn)

        val startBtn = Button(this).apply {
            text = "2. Start ML Coach"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    statusView.text = "Please grant overlay permission first."
                    return@setOnClickListener
                }
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }
        root.addView(startBtn)

        val stopBtn = Button(this).apply {
            text = "3. Stop Coach"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
            setOnClickListener {
                val intent = Intent(this@MainActivity, CoachService::class.java).apply {
                    action = CoachService.ACTION_STOP
                }
                startService(intent)
                stopService(intent)
            }
        }
        root.addView(stopBtn)

        adviceView = TextView(this).apply {
            text = "No advice yet."
            textSize = 15f
            setTextColor(Color.parseColor("#1B5E20"))
            setPadding(0, 32, 0, 16)
            gravity = Gravity.CENTER
        }
        root.addView(adviceView)

        val info = TextView(this).apply {
            text = "How to use:\n1) Grant overlay permission\n2) Tap Start and approve Android screen sharing\n3) Open MLBB — the floating ML bubble shows live local advice.\n\nPrivacy & Fair-Play: no internet permission, no memory reading, no input automation. Advisory-only pixels from your own screen."
            textSize = 12f
            setTextColor(Color.GRAY)
            setPadding(0, 24, 0, 0)
        }
        root.addView(info)

        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        CoachBus.addListener(busListener)
    }

    override fun onStop() {
        super.onStop()
        CoachBus.removeListener(busListener)
    }
}
