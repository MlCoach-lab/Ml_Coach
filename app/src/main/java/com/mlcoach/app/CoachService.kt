package com.mlcoach.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class CoachService : Service() {

    companion object {
        const val ACTION_START = "com.mlcoach.app.ACTION_START"
        const val ACTION_STOP = "com.mlcoach.app.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val CHANNEL_ID = "ml_coach_channel"
        private const val NOTIF_ID = 1001

        private val _stateFlow = MutableStateFlow(CoachState())
        val stateFlow: StateFlow<CoachState> = _stateFlow
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loopJob: Job? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var projectionInitialized = false

    private lateinit var visionAnalyzer: VisionAnalyzer
    private lateinit var tacticalEngine: TacticalEngine
    private lateinit var speaker: CoachSpeaker
    private lateinit var overlay: OverlayController

    private var lastAnchorClockSec: Int? = null
    private var lastAnchorElapsedMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        visionAnalyzer = VisionAnalyzer()
        tacticalEngine = TacticalEngine(this)
        speaker = CoachSpeaker(this)
        overlay = OverlayController(this) { stopCoach() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCoach()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, buildNotification("ML Coach running"), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                } else {
                    startForeground(NOTIF_ID, buildNotification("ML Coach running"))
                }
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (!projectionInitialized && resultCode == Activity.RESULT_OK && resultData != null) {
                    initMediaProjectionOnce(resultCode, resultData)
                }
                startLoopIfNeeded()
            }
        }
        return START_STICKY
    }

    private fun initMediaProjectionOnce(resultCode: Int, resultData: Intent) {
        if (projectionInitialized) return
        projectionInitialized = true

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, resultData)
        mediaProjection = projection

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopCoach()
            }
        }, Handler(Looper.getMainLooper()))

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)

        val width = (metrics.widthPixels / 2).coerceAtLeast(360)
        val height = (metrics.heightPixels / 2).coerceAtLeast(640)
        val density = metrics.densityDpi

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        // Create VirtualDisplay ONLY ONCE. Never recreate on rotation.
        virtualDisplay = projection.createVirtualDisplay(
            "MLCoachDisplay",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            null
        )
    }

    private fun startLoopIfNeeded() {
        if (loopJob?.isActive == true) return
        overlay.updateRunning(true)
        overlay.show()

        loopJob = serviceScope.launch {
            while (isActive) {
                val frame = acquireLatestFrame()
                val nowMs = System.currentTimeMillis()

                val reading = if (frame != null) {
                    try {
                        visionAnalyzer.analyze(frame)
                    } finally {
                        frame.recycle()
                    }
                } else {
                    null
                }

                val inMatch = reading?.inMatch ?: _stateFlow.value.inMatch
                val parsedClock = reading?.parsedClockSeconds

                if (!inMatch) {
                    lastAnchorClockSec = null
                    lastAnchorElapsedMs = 0L
                } else if (parsedClock != null) {
                    lastAnchorClockSec = parsedClock
                    lastAnchorElapsedMs = nowMs
                }

                val effectiveSeconds: Int = if (inMatch && lastAnchorClockSec != null) {
                    val deltaSec = ((nowMs - lastAnchorElapsedMs) / 1000L).toInt().coerceAtLeast(0)
                    lastAnchorClockSec!! + deltaSec
                } else {
                    -1
                }

                val formattedClock = if (effectiveSeconds >= 0) {
                    String.format(Locale.US, "%02d:%02d", effectiveSeconds / 60, effectiveSeconds % 60)
                } else {
                    "--:--"
                }

                val isDead = inMatch && (reading?.isDead == true)
                val respawnSec = if (isDead) reading?.respawnSeconds else null
                val allyBlobs = reading?.allyBlobs ?: 0
                val enemyBlobs = reading?.enemyBlobs ?: 0

                val (call, ttsLine) = tacticalEngine.evaluate(
                    inMatch = inMatch,
                    matchSeconds = effectiveSeconds,
                    isDead = isDead,
                    respawnSeconds = respawnSec,
                    allyBlobs = allyBlobs,
                    enemyBlobs = enemyBlobs
                )

                val newState = CoachState(
                    isRunning = true,
                    inMatch = inMatch,
                    matchSeconds = effectiveSeconds,
                    formattedClock = formattedClock,
                    gold = reading?.gold ?: _stateFlow.value.gold,
                    isDead = isDead,
                    respawnSeconds = respawnSec,
                    allyMinimapBlobs = allyBlobs,
                    enemyMinimapBlobs = enemyBlobs,
                    tacticalCall = call,
                    lastOcrSummary = reading?.rawSummary ?: _stateFlow.value.lastOcrSummary,
                    statusNote = if (inMatch) "Active match" else "Lobby / waiting"
                )

                _stateFlow.value = newState
                overlay.render(newState)

                if (inMatch && ttsLine != null) {
                    speaker.speakInMatch(ttsLine)
                }

                delay(1100L)
            }
        }
    }

    private fun acquireLatestFrame(): Bitmap? {
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return null

        return try {
            val plane = image.planes.firstOrNull() ?: return null
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val bmp = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            buffer.rewind()
            bmp.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(bmp, 0, 0, image.width, image.height)
            if (cropped != bmp) bmp.recycle()
            cropped
        } catch (_: Throwable) {
            null
        } finally {
            image.close()
        }
    }

    private fun stopCoach() {
        loopJob?.cancel()
        loopJob = null
        overlay.updateRunning(false)
        overlay.remove()

        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null

        try {
            mediaProjection?.stop()
        } catch (_: Throwable) {
        }
        mediaProjection = null
        projectionInitialized = false
        lastAnchorClockSec = null
        lastAnchorElapsedMs = 0L

        _stateFlow.value = CoachState(isRunning = false, statusNote = "Stopped")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("ML Coach")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "ML Coach Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        stopCoach()
        visionAnalyzer.close()
        speaker.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
