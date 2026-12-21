package com.mlcoach.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK && res.data != null) {
                val svcIntent = Intent(this, CoachService::class.java).apply {
                    action = CoachService.ACTION_START
                    putExtra(CoachService.EXTRA_RESULT_CODE, res.resultCode)
                    putExtra(CoachService.EXTRA_RESULT_DATA, res.data)
                }
                ContextCompat.startForegroundService(this, svcIntent)
            } else {
                statusView.text = "Screen capture permission denied."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }

        val title = TextView(this).apply {
            text = "ML Coach (Offline)"
            textSize = 24f
        }

        statusView = TextView(this).apply {
            text = "Ready"
            textSize = 15f
            setPadding(0, 24, 0, 32)
        }

        startBtn = Button(this).apply {
            text = "Start Coach"
            setOnClickListener { ensurePermissionsAndStart() }
        }

        stopBtn = Button(this).apply {
            text = "Stop Coach"
            setOnClickListener {
                val svcIntent = Intent(this@MainActivity, CoachService::class.java).apply {
                    action = CoachService.ACTION_STOP
                }
                startService(svcIntent)
            }
        }

        root.addView(title)
        root.addView(statusView)
        root.addView(startBtn)
        root.addView(stopBtn)
        setContentView(root)

        lifecycleScope.launch {
            CoachService.stateFlow.collect { s ->
                statusView.text = buildString {
                    append("Running: ").append(s.isRunning)
                    append("\nIn Match: ").append(s.inMatch)
                    append("\nClock: ").append(s.formattedClock)
                    append("\nGold: ").append(s.gold ?: "-")
                    append("\nDead: ").append(s.isDead)
                    if (s.respawnSeconds != null) append(" (").append(s.respawnSeconds).append("s)")
                    append("\nCall: ").append(s.tacticalCall)
                    if (s.lastOcrSummary.isNotBlank()) {
                        append("\nOCR: ").append(s.lastOcrSummary)
                    }
                }
            }
        }
    }

    private fun ensurePermissionsAndStart() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            androidx.core.app.ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }
}
