package com.mlcoach.app

import android.graphics.Bitmap
import android.graphics.Color
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

class VisionAnalyzer {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var fallbackClockBaseSec: Int? = null
    private var fallbackClockBaseMs: Long = 0L

    fun analyze(bitmap: Bitmap, nowMs: Long): VisionFrame {
        val w = bitmap.width
        val h = bitmap.height

        val mmW = (w * 0.30f).toInt().coerceAtLeast(1)
        val mmH = (h * 0.46f).toInt().coerceAtLeast(1)

        val cols = 4
        val rows = 4
        val allyCell = Array(rows) { IntArray(cols) }
        val enemyCell = Array(rows) { IntArray(cols) }

        val step = 4
        var y = 0
        while (y < mmH) {
            var x = 0
            while (x < mmW) {
                val p = bitmap.getPixel(x, y)
                val r = Color.red(p)
                val g = Color.green(p)
                val b = Color.blue(p)
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                if (maxC > 140 && (maxC - minC) > 55) {
                    if (b > r + 35 && b > 120 && g > 60) {
                        val c = (x * cols / mmW).coerceIn(0, cols - 1)
                        val rw = (y * rows / mmH).coerceIn(0, rows - 1)
                        allyCell[rw][c]++
                    } else if (r > b + 35 && r > 140) {
                        val c = (x * cols / mmW).coerceIn(0, cols - 1)
                        val rw = (y * rows / mmH).coerceIn(0, rows - 1)
                        enemyCell[rw][c]++
                    }
                }
                x += step
            }
            y += step
        }

        var allyCount = 0
        var enemyCount = 0
        val allyZones = mutableMapOf<MapZone, Int>()
        val enemyZones = mutableMapOf<MapZone, Int>()

        for (rw in 0 until rows) {
            for (c in 0 until cols) {
                val zone = cellToZone(rw, c)
                if (allyCell[rw][c] >= 8) {
                    allyCount++
                    allyZones[zone] = (allyZones[zone] ?: 0) + 1
                }
                if (enemyCell[rw][c] >= 8) {
                    enemyCount++
                    enemyZones[zone] = (enemyZones[zone] ?: 0) + 1
                }
            }
        }

        val cx0 = (w * 0.30f).toInt()
        val cx1 = (w * 0.70f).toInt()
        val cy0 = (h * 0.30f).toInt()
        val cy1 = (h * 0.70f).toInt()
        var lumaSum = 0L
        var lumaSamples = 0
        var cy = cy0
        while (cy < cy1) {
            var cx = cx0
            while (cx < cx1) {
                val p = bitmap.getPixel(cx, cy)
                lumaSum += (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
                lumaSamples++
                cx += 16
            }
            cy += 16
        }
        val avgLuma = if (lumaSamples > 0) lumaSum.toFloat() / lumaSamples else 128f

        var clockSec: Int? = null
        var scoreBlue: Int? = null
        var scoreRed: Int? = null
        var respawnSec: Int? = null

        try {
            val input = InputImage.fromBitmap(bitmap, 0)
            val result = Tasks.await(recognizer.process(input), 800, TimeUnit.MILLISECONDS)
            val text = result.text

            val clockRegex = Regex("\\b([0-9]{1,2}):([0-5][0-9])\\b")
            val clockMatch = clockRegex.find(text)
            if (clockMatch != null) {
                val m = clockMatch.groupValues[1].toIntOrNull() ?: 0
                val s = clockMatch.groupValues[2].toIntOrNull() ?: 0
                val total = m * 60 + s
                if (total in 0..1800) clockSec = total
            }

            val scoreRegex = Regex("\\b([0-9]{1,2})\\s*[-:|]\\s*([0-9]{1,2})\\b")
            val scoreMatch = scoreRegex.find(text)
            if (scoreMatch != null) {
                scoreBlue = scoreMatch.groupValues[1].toIntOrNull()
                scoreRed = scoreMatch.groupValues[2].toIntOrNull()
            }

            val respawnRegex = Regex("(?i)(respawn|revive|back in)\\s*([0-9]{1,2})")
            respawnSec = respawnRegex.find(text)?.groupValues?.get(2)?.toIntOrNull()
        } catch (_: Throwable) {
        }

        if (clockSec != null) {
            fallbackClockBaseSec = clockSec
            fallbackClockBaseMs = nowMs
        } else if (fallbackClockBaseSec != null) {
            val delta = ((nowMs - fallbackClockBaseMs) / 1000L).toInt()
            clockSec = (fallbackClockBaseSec!! + delta).coerceIn(0, 1800)
        }

        val dead = respawnSec != null || (avgLuma < 35f && enemyCount == 0 && allyCount == 0)

        val conf = when {
            clockSec != null && enemyCount > 0 -> 0.85f
            clockSec != null -> 0.70f
            enemyCount > 0 -> 0.60f
            else -> 0.40f
        }

        return VisionFrame(
            timestampMs = nowMs,
            gameClockSec = clockSec,
            scoreBlue = scoreBlue,
            scoreRed = scoreRed,
            allyIcons = allyCount.coerceAtMost(5),
            enemyIcons = enemyCount.coerceAtMost(5),
            enemiesByZone = enemyZones,
            alliesByZone = allyZones,
            isLikelyDead = dead,
            respawnSec = respawnSec,
            avgBrightness = avgLuma,
            confidence = conf
        )
    }

    private fun cellToZone(row: Int, col: Int): MapZone {
        if (row <= 1 && col >= 2) return MapZone.TOP
        if (row >= 2 && col <= 1) return MapZone.BOT
        if (row in 1..2 && col in 1..2) {
            return if ((row + col) % 2 == 0) MapZone.RIVER else MapZone.MID
        }
        if (row <= 1 && col <= 1) return MapZone.OWN_JUNGLE
        if (row >= 2 && col >= 2) return MapZone.ENEMY_JUNGLE
        return MapZone.UNKNOWN
    }

    fun close() {
        recognizer.close()
    }
}
