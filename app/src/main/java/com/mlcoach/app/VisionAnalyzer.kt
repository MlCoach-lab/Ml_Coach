package com.mlcoach.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.withTimeoutOrNull
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.regex.Pattern

data class VisionReading(
    val inMatch: Boolean,
    val parsedClockSeconds: Int?,
    val gold: Int?,
    val isDead: Boolean,
    val respawnSeconds: Int?,
    val allyBlobs: Int,
    val enemyBlobs: Int,
    val rawSummary: String
)

class VisionAnalyzer {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private val clockPattern = Pattern.compile("\\b([0-5]?\\d):([0-5]\\d)\\b")
    private val goldPattern = Pattern.compile("\\$?\\s*(\\d{1,5})(?:\\s*/\\s*\\d{1,5})?")
    private val respawnPattern = Pattern.compile("\\b(\\d{1,3})\\s*s?\\b")

    suspend fun analyze(frame: Bitmap): VisionReading {
        val w = frame.width
        val h = frame.height
        if (w < 64 || h < 64) {
            return VisionReading(
                inMatch = false,
                parsedClockSeconds = null,
                gold = null,
                isDead = false,
                respawnSeconds = null,
                allyBlobs = 0,
                enemyBlobs = 0,
                rawSummary = "tiny frame"
            )
        }

        // Crop 1: Top-center clock/score (e.g. "0 00:51 0")
        val clockCrop = safeCropUpscale(frame, (w * 0.34f).toInt(), 0, (w * 0.32f).toInt(), (h * 0.12f).toInt(), 2f)
        // Crop 2: Top-right gold (e.g. "$37/$444")
        val goldCrop = safeCropUpscale(frame, (w * 0.72f).toInt(), 0, (w * 0.28f).toInt(), (h * 0.13f).toInt(), 2f)
        // Crop 3: Bottom skills/HUD (Recall / Regen / Flicker)
        val hudCrop = safeCropUpscale(frame, (w * 0.45f).toInt(), (h * 0.72f).toInt(), (w * 0.55f).toInt(), (h * 0.28f).toInt(), 1.5f)
        // Crop 4: Center death replay / respawn timer
        val centerCrop = safeCropUpscale(frame, (w * 0.25f).toInt(), (h * 0.30f).toInt(), (w * 0.50f).toInt(), (h * 0.40f).toInt(), 2f)

        val clockText = ocrWithTimeout(clockCrop, 1500L)
        val goldText = ocrWithTimeout(goldCrop, 1400L)
        val hudText = ocrWithTimeout(hudCrop, 1300L)
        val centerText = ocrWithTimeout(centerCrop, 1600L)

        recycleSafely(clockCrop, goldCrop, hudCrop, centerCrop)

        val parsedClock = extractClockSeconds(clockText) ?: extractClockSeconds(goldText)
        val parsedGold = extractGold(goldText)
        val hudLower = hudText.lowercase()
        val centerLower = centerText.lowercase()

        val hasHudSignal = hudLower.contains("recall") ||
            hudLower.contains("regen") ||
            hudLower.contains("flicker") ||
            hudLower.contains("retribution") ||
            hudLower.contains("inspire") ||
            hudLower.contains("sprint") ||
            hudLower.contains("purify") ||
            hudLower.contains("aegis") ||
            hudLower.contains("execute") ||
            hudLower.contains("arrival") ||
            hudLower.contains("flameshot") ||
            hudLower.contains("vengeance") ||
            hudLower.contains("petrify")

        val hasDeathText = centerLower.contains("view death replay") ||
            centerLower.contains("death replay") ||
            centerLower.contains("respawn") ||
            centerLower.contains("revive")

        val respawnSec = if (hasDeathText) {
            extractRespawnSeconds(centerLower)
        } else {
            null
        }

        val (allyBlobs, enemyBlobs) = analyzeMinimapBlobs(frame)

        val inMatch = parsedClock != null ||
            parsedGold != null ||
            hasHudSignal ||
            hasDeathText ||
            (allyBlobs + enemyBlobs >= 2)

        val summary = buildString {
            append("clk=").append(clockText.replace('\n', ' ').take(18))
            append(" | gld=").append(goldText.replace('\n', ' ').take(14))
            if (hasDeathText) append(" | dead=").append(respawnSec ?: -1)
        }

        return VisionReading(
            inMatch = inMatch,
            parsedClockSeconds = parsedClock,
            gold = parsedGold,
            isDead = inMatch && hasDeathText,
            respawnSeconds = respawnSec,
            allyBlobs = allyBlobs,
            enemyBlobs = enemyBlobs,
            rawSummary = summary
        )
    }


    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result -> if (cont.isActive) cont.resume(result) }
        addOnFailureListener { err -> if (cont.isActive) cont.resumeWithException(err) }
        addOnCanceledListener { if (cont.isActive) cont.cancel() }
    }

    private suspend fun ocrWithTimeout(bitmap: Bitmap?, timeoutMs: Long): String {
        if (bitmap == null || bitmap.isRecycled) return ""
        return try {
            withTimeoutOrNull(timeoutMs) {
                val image = InputImage.fromBitmap(bitmap, 0)
                val result = recognizer.process(image).awaitTask()
                result.text ?: ""
            } ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun safeCropUpscale(
        src: Bitmap,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        scale: Float
    ): Bitmap? {
        val sx = x.coerceIn(0, (src.width - 1).coerceAtLeast(0))
        val sy = y.coerceIn(0, (src.height - 1).coerceAtLeast(0))
        val sw = w.coerceAtMost(src.width - sx)
        val sh = h.coerceAtMost(src.height - sy)
        if (sw < 8 || sh < 8) return null
        val cropped = Bitmap.createBitmap(src, sx, sy, sw, sh)
        val targetW = (sw * scale).toInt().coerceIn(sw, 1280)
        val targetH = (sh * scale).toInt().coerceIn(sh, 720)
        val scaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
        if (scaled != cropped) cropped.recycle()
        return scaled
    }

    private fun extractClockSeconds(text: String): Int? {
        if (text.isBlank()) return null
        val matcher = clockPattern.matcher(text)
        while (matcher.find()) {
            val mins = matcher.group(1)?.toIntOrNull() ?: continue
            val secs = matcher.group(2)?.toIntOrNull() ?: continue
            if (mins in 0..59 && secs in 0..59) {
                return mins * 60 + secs
            }
        }
        return null
    }

    private fun extractGold(text: String): Int? {
        if (text.isBlank()) return null
        val matcher = goldPattern.matcher(text)
        while (matcher.find()) {
            val raw = matcher.group(1)?.toIntOrNull() ?: continue
            if (raw in 0..99999) return raw
        }
        return null
    }

    private fun extractRespawnSeconds(text: String): Int? {
        val matcher = respawnPattern.matcher(text)
        while (matcher.find()) {
            val v = matcher.group(1)?.toIntOrNull() ?: continue
            if (v in 1..120) return v
        }
        return null
    }

    private fun analyzeMinimapBlobs(frame: Bitmap): Pair<Int, Int> {
        val w = frame.width
        val h = frame.height
        val mapSize = (minOf(w, h) * 0.24f).toInt().coerceIn(40, 260)
        val startX = 0
        val startY = (h - mapSize).coerceAtLeast(0)
        val step = 6

        var ally = 0
        var enemy = 0

        for (y in startY until (startY + mapSize) step step) {
            for (x in startX until (startX + mapSize) step step) {
                val c = frame.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                if (b - r > 55 && b > 120) {
                    ally++
                } else if (r - b > 65 && r > 140 && g < 110) {
                    enemy++
                }
            }
        }
        return Pair((ally / 6).coerceAtMost(5), (enemy / 6).coerceAtMost(5))
    }

    private fun recycleSafely(vararg bitmaps: Bitmap?) {
        for (bmp in bitmaps) {
            if (bmp != null && !bmp.isRecycled) bmp.recycle()
        }
    }

    fun close() {
        recognizer.close()
    }
}
