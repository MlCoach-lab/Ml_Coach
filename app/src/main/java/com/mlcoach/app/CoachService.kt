package com.mlcoach.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager

class CoachService : Service() {
    companion object {
        const val ACTION_START = "com.mlcoach.app.START"
        const val ACTION_STOP = "com.mlcoach.app.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val NOTIF_ID = 1001
        private const val CHANNEL_ID = "ml_coach_channel"
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var currentRotation: Int = -1

    private lateinit var vision: VisionAnalyzer
    private lateinit var tactical: TacticalEngine
    private lateinit var speaker: CoachSpeaker
    private lateinit var overlay: OverlayController

    private var lastAnalyzeMs = 0L
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplayCreated = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        vision = VisionAnalyzer()
        tactical = TacticalEngine()
        speaker = CoachSpeaker(this)
        overlay = OverlayController(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat()
        overlay.show()
        CoachBus.updateRunning(true)
        startCapture(resultCode, data)

        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ML Coach",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Screen analysis foreground service"
            }
            nm.createNotificationChannel(channel)
        }

        val notif: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("ML Coach active")
            .setContentText("Advisory-only local screen analysis")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        mediaProjection = projection

        captureThread = HandlerThread("mlcoach-capture").also { it.start() }
        captureHandler = Handler(captureThread!!.looper)

        projectionCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }
        projection.registerCallback(projectionCallback!!, captureHandler)

        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val initialRotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        currentRotation = initialRotation

        // Create VirtualDisplay ONLY ONCE (Android 14+ rule)
        createInitialVirtualDisplay(projection, initialRotation)

        // On rotation, resize existing VirtualDisplay + swap ImageReader surface (NO second createVirtualDisplay)
        displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    val newRot = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
                    if (newRot != currentRotation) {
                        currentRotation = newRot
                        resizeVirtualDisplayForRotation(newRot)
                    }
                }
            }
        }
        displayManager?.registerDisplayListener(displayListener, captureHandler)
    }

    private fun metricsForRotation(rotation: Int): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)

        val longEdge = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val shortEdge = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val scale = 1280f / longEdge.toFloat()

        val isPortrait = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180
        val capW = ((if (isPortrait) shortEdge else longEdge) * scale).toInt().coerceAtLeast(360)
        val capH = ((if (isPortrait) longEdge else shortEdge) * scale).toInt().coerceAtLeast(360)
        return Triple(capW, capH, dm.densityDpi)
    }

    private fun createInitialVirtualDisplay(projection: MediaProjection, rotation: Int) {
        if (virtualDisplayCreated) return
        virtualDisplayCreated = true

        val (capW, capH, dpi) = metricsForRotation(rotation)
        val reader = createReader(capW, capH)
        imageReader = reader

        virtualDisplay = projection.createVirtualDisplay(
            "MLCoachCapture",
            capW,
            capH,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            captureHandler
        )
    }

    private fun resizeVirtualDisplayForRotation(rotation: Int) {
        val vd = virtualDisplay ?: return
        val (capW, capH, dpi) = metricsForRotation(rotation)

        val newReader = createReader(capW, capH)
        val oldReader = imageReader
        imageReader = newReader

        try {
            vd.resize(capW, capH, dpi)
            vd.surface = newReader.surface
        } catch (_: Throwable) {
        }

        try {
            oldReader?.close()
        } catch (_: Throwable) {}
    }

    private fun createReader(capW: Int, capH: Int): ImageReader {
        val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            val image: Image? = try {
                r.acquireLatestImage()
            } catch (_: Throwable) {
                null
            }
            if (image == null) return@setOnImageAvailableListener

            val now = System.currentTimeMillis()
            if (now - lastAnalyzeMs < 900L) {
                image.close()
                return@setOnImageAvailableListener
            }
            lastAnalyzeMs = now

            try {
                val bitmap = imageToBitmap(image)
                val frame = vision.analyze(bitmap, now)
                bitmap.recycle()
                CoachBus.emitFrame(frame)

                if (frame.inMatch) {
                    val advice = tactical.evaluate(frame, now)
                    if (advice != null) {
                        CoachBus.emitAdvice(advice)
                        overlay.update(advice, frame)
                        speaker.speak(advice.text)
                    } else {
                        overlay.update(null, frame)
                    }
                } else {
                    overlay.update(null, frame)
                }
            } catch (_: Throwable) {
            } finally {
                image.close()
            }
        }, captureHandler)
        return reader
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val bmpWidth = image.width + rowPadding / pixelStride
        val bmp = Bitmap.createBitmap(bmpWidth, image.height, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buffer)
        return if (bmpWidth != image.width) {
            val cropped = Bitmap.createBitmap(bmp, 0, 0, image.width, image.height)
            bmp.recycle()
            cropped
        } else bmp
    }

    override fun onDestroy() {
        CoachBus.updateRunning(false)
        try {
            displayListener?.let { displayManager?.unregisterDisplayListener(it) }
        } catch (_: Throwable) {}
        try { virtualDisplay?.release() } catch (_: Throwable) {}
        try { imageReader?.close() } catch (_: Throwable) {}
        try {
            projectionCallback?.let { mediaProjection?.unregisterCallback(it) }
            mediaProjection?.stop()
        } catch (_: Throwable) {}
        try { captureThread?.quitSafely() } catch (_: Throwable) {}
        overlay.hide()
        speaker.shutdown()
        vision.close()
        super.onDestroy()
    }
}
