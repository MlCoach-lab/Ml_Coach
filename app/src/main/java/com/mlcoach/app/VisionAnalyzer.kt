package com.mlcoach.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class VisionAnalyzer {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var baseClockSec: Int? = null
    private var baseClockMs: Long = 0L

    private data class OcrLine(val text: String, val cx: Float, val cy: Float, val rect: Rect?)
    private data class Blob(val cx: Float, val cy: Float, val score: Int)

    fun analyze(bitmap: Bitmap, nowMs: Long): VisionFrame {
        val w = bitmap.width
        val h = bitmap.height

        val fullLines = runOcr(bitmap)
        val fullText = fullLines.joinToString(" ") { it.text }

        var topText = ""
        if (!Regex("\\b[0-9]{1,2}:[0-5][0-9]\\b").containsMatchIn(fullText)) {
            val topH = (h * 0.20f).toInt().coerceAtLeast(1)
            val topCrop = Bitmap.createBitmap(bitmap, 0, 0, w, topH)
            val scaled = Bitmap.createScaledBitmap(topCrop, w * 2, topH * 2, true)
            val topLines = runOcr(scaled)
            topText = topLines.joinToString(" ") { it.text }
            topCrop.recycle()
            scaled.recycle()
        }

        val combinedText = "$fullText $topText"
        val lower = combinedText.lowercase()

        var clockSec: Int? = null
        var scoreBlue: Int? = null
        var scoreRed: Int? = null
        var respawnSec: Int? = null

        val comboRegex = Regex("\\b([0-9]{1,2})\\s+([0-9]{1,2}):([0-5][0-9])\\s+([0-9]{1,2})\\b")
        val comboMatch = comboRegex.find(combinedText)
        if (comboMatch != null) {
            scoreBlue = comboMatch.groupValues[1].toIntOrNull()
            val m = comboMatch.groupValues[2].toIntOrNull() ?: 0
            val s = comboMatch.groupValues[3].toIntOrNull() ?: 0
            val total = m * 60 + s
            if (total in 0..1800) clockSec = total
            scoreRed = comboMatch.groupValues[4].toIntOrNull()
        }

        if (clockSec == null) {
            val clockRegex = Regex("\\b([0-9]{1,2}):([0-5][0-9])\\b")
            clockRegex.find(combinedText)?.let { m ->
                val mins = m.groupValues[1].toIntOrNull() ?: 0
                val secs = m.groupValues[2].toIntOrNull() ?: 0
                val total = mins * 60 + secs
                if (total in 0..1800) clockSec = total
            }
        }

        if (scoreBlue == null || scoreRed == null) {
            val scoreRegex = Regex("\\b([0-9]{1,2})\\s*[-:|]\\s*([0-9]{1,2})\\b")
            scoreRegex.find(combinedText)?.let {
                scoreBlue = scoreBlue ?: it.groupValues[1].toIntOrNull()
                scoreRed = scoreRed ?: it.groupValues[2].toIntOrNull()
            }
        }

        val deathKeywords = listOf("death replay", "respawn", "revive")
        val hasDeathText = deathKeywords.any { lower.contains(it) }

        if (hasDeathText) {
            val deathLine = fullLines.firstOrNull { line ->
                val lt = line.text.lowercase()
                deathKeywords.any { lt.contains(it) }
            }
            if (deathLine != null) {
                val numLine = fullLines.firstOrNull { line ->
                    val t = line.text.trim()
                    Regex("^[0-9]{1,2}$").matches(t) &&
                        line.cy > deathLine.cy - h * 0.05f &&
                        line.cy < deathLine.cy + h * 0.28f &&
                        abs(line.cx - deathLine.cx) < w * 0.25f
                }
                respawnSec = numLine?.text?.trim()?.toIntOrNull()?.takeIf { it in 1..60 }
            }
            if (respawnSec == null) {
                val respRegex = Regex("(?i)(?:death replay|respawn|revive)[^0-9]{0,15}([0-9]{1,2})")
                respawnSec = respRegex.find(combinedText)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..60 }
            }
            if (respawnSec == null) {
                val centerNum = fullLines.firstOrNull { line ->
                    val t = line.text.trim()
                    Regex("^[0-9]{1,2}$").matches(t) &&
                        line.cx in (w * 0.35f)..(w * 0.65f) &&
                        line.cy in (h * 0.50f)..(h * 0.88f)
                }
                respawnSec = centerNum?.text?.trim()?.toIntOrNull()?.takeIf { it in 1..60 }
            }
        }

        val hasMatchKeyword = lower.contains("recall") ||
            lower.contains("regen") ||
            lower.contains("flicker") ||
            hasDeathText ||
            Regex("\\$[0-9]{2,5}").containsMatchIn(lower)

        val inMatch = clockSec != null || hasMatchKeyword

        if (!inMatch) {
            return VisionFrame(
                timestampMs = nowMs,
                gameClockSec = null,
                scoreBlue = null,
                scoreRed = null,
                allyIcons = 0,
                enemyIcons = 0,
                enemiesByZone = emptyMap(),
                alliesByZone = emptyMap(),
                isLikelyDead = false,
                respawnSec = null,
                avgBrightness = 0f,
                confidence = 0.1f,
                inMatch = false
            )
        }

        if (clockSec != null) {
            baseClockSec = clockSec
            baseClockMs = nowMs
        } else if (baseClockSec != null) {
            val delta = ((nowMs - baseClockMs) / 1000L).toInt()
            clockSec = (baseClockSec!! + delta).coerceIn(0, 1800)
        }

        val (enemyBlobs, allyBlobs) = detectMinimapBlobs(bitmap, w, h)

        val enemyZones = mutableMapOf<MapZone, Int>()
        val allyZones = mutableMapOf<MapZone, Int>()

        for (b in enemyBlobs) {
            val z = zoneFor(b.cx, b.cy, w, h)
            enemyZones[z] = (enemyZones[z] ?: 0) + 1
        }
        for (b in allyBlobs) {
            val z = zoneFor(b.cx, b.cy, w, h)
            allyZones[z] = (allyZones[z] ?: 0) + 1
        }

        val isDead = inMatch && (hasDeathText || respawnSec != null)

        val conf = when {
            clockSec != null && (enemyBlobs.isNotEmpty() || allyBlobs.isNotEmpty()) -> 0.90f
            clockSec != null -> 0.80f
            else -> 0.65f
        }

        return VisionFrame(
            timestampMs = nowMs,
            gameClockSec = clockSec,
            scoreBlue = scoreBlue,
            scoreRed = scoreRed,
            allyIcons = allyBlobs.size.coerceAtMost(5),
            enemyIcons = enemyBlobs.size.coerceAtMost(5),
            enemiesByZone = enemyZones,
            alliesByZone = allyZones,
            isLikelyDead = isDead,
            respawnSec = respawnSec,
            avgBrightness = 0f,
            confidence = conf,
            inMatch = true
        )
    }

    private fun runOcr(bitmap: Bitmap): List<OcrLine> {
        return try {
            val input = InputImage.fromBitmap(bitmap, 0)
            val result = Tasks.await(recognizer.process(input), 2500, TimeUnit.MILLISECONDS)
            val out = mutableListOf<OcrLine>()
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    val r = line.boundingBox
                    val cx = r?.centerX()?.toFloat() ?: 0f
                    val cy = r?.centerY()?.toFloat() ?: 0f
                    out.add(OcrLine(line.text, cx, cy, r))
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun detectMinimapBlobs(bitmap: Bitmap, w: Int, h: Int): Pair<List<Blob>, List<Blob>> {
        val scanX0 = 0
        val scanX1 = (w * 0.42f).toInt().coerceAtLeast(1)
        val scanY0 = 0
        val scanY1 = (h * 0.48f).toInt().coerceAtLeast(1)

        val cell = 8
        val gw = ((scanX1 - scanX0) / cell).coerceAtLeast(1)
        val gh = ((scanY1 - scanY0) / cell).coerceAtLeast(1)

        val redGrid = Array(gh) { IntArray(gw) }
        val allyGrid = Array(gh) { IntArray(gw) }

        var y = scanY0
        while (y < scanY1) {
            var x = scanX0
            while (x < scanX1) {
                val p = bitmap.getPixel(x, y)
                val r = Color.red(p)
                val g = Color.green(p)
                val b = Color.blue(p)
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)

                val isRed = r > 135 && r > g + 40 && r > b + 35 && (maxC - minC) > 40
                val isAlly = (b > 120 && b > r + 30 && (g > 65 || maxC > 140)) ||
                    (g > 135 && b > 115 && r < 130 && (maxC - minC) > 35)

                if (isRed || isAlly) {
                    val gx = ((x - scanX0) / cell).coerceIn(0, gw - 1)
                    val gy = ((y - scanY0) / cell).coerceIn(0, gh - 1)
                    if (isRed) redGrid[gy][gx]++
                    if (isAlly) allyGrid[gy][gx]++
                }
                x += 2
            }
            y += 2
        }

        val enemyBlobs = extractBlobs(redGrid, gw, gh, cell)
        val allyBlobs = extractBlobs(allyGrid, gw, gh, cell)
        return Pair(enemyBlobs, allyBlobs)
    }

    private fun extractBlobs(grid: Array<IntArray>, gw: Int, gh: Int, cell: Int): List<Blob> {
        val visited = Array(gh) { BooleanArray(gw) }
        val blobs = mutableListOf<Blob>()
        val queue = ArrayDeque<Pair<Int, Int>>()

        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                if (visited[gy][gx] || grid[gy][gx] < 2) continue
                visited[gy][gx] = true
                queue.clear()
                queue.add(Pair(gx, gy))

                var sumSamples = 0
                var sumX = 0f
                var sumY = 0f
                var cells = 0
                var minGx = gx
                var maxGx = gx
                var minGy = gy
                var maxGy = gy

                while (queue.isNotEmpty()) {
                    val (cx, cy) = queue.removeFirst()
                    val samples = grid[cy][cx]
                    sumSamples += samples
                    sumX += cx * samples
                    sumY += cy * samples
                    cells++
                    if (cx < minGx) minGx = cx
                    if (cx > maxGx) maxGx = cx
                    if (cy < minGy) minGy = cy
                    if (cy > maxGy) maxGy = cy

                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            val nx = cx + dx
                            val ny = cy + dy
                            if (nx in 0 until gw && ny in 0 until gh && !visited[ny][nx] && grid[ny][nx] >= 2) {
                                visited[ny][nx] = true
                                queue.add(Pair(nx, ny))
                            }
                        }
                    }
                }

                val bboxW = (maxGx - minGx + 1) * cell
                val bboxH = (maxGy - minGy + 1) * cell

                if (sumSamples in 7..320 && bboxW in 5..32 && bboxH in 5..32) {
                    val cx = if (sumSamples > 0) (sumX / sumSamples) * cell + cell / 2f else 0f
                    val cy = if (sumSamples > 0) (sumY / sumSamples) * cell + cell / 2f else 0f
                    blobs.add(Blob(cx, cy, sumSamples))
                }
            }
        }

        blobs.sortByDescending { it.score }
        return blobs.take(5)
    }

    private fun zoneFor(cx: Float, cy: Float, w: Int, h: Int): MapZone {
        val nx = (cx / (w * 0.42f)).coerceIn(0f, 1f)
        val ny = (cy / (h * 0.48f)).coerceIn(0f, 1f)
        return when {
            ny < 0.38f && nx > 0.35f -> MapZone.TOP
            ny > 0.62f && nx < 0.65f -> MapZone.BOT
            nx in 0.30f..0.70f && ny in 0.30f..0.70f ->
                if ((nx + ny) % 0.2f < 0.1f) MapZone.RIVER else MapZone.MID
            nx < 0.35f && ny < 0.40f -> MapZone.OWN_JUNGLE
            nx > 0.65f && ny > 0.60f -> MapZone.ENEMY_JUNGLE
            else -> MapZone.UNKNOWN
        }
    }

    fun close() {
        recognizer.close()
    }
}
