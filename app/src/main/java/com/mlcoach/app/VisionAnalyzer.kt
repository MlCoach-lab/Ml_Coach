package com.mlcoach.app

import android.graphics.Bitmap
import android.graphics.Color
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
    private var sessionStartMs: Long = 0L

    private data class OcrLine(val text: String, val cx: Float, val cy: Float)

    private data class Blob(val cx: Float, val cy: Float, val score: Int)

    fun analyze(bitmap: Bitmap, nowMs: Long): VisionFrame {
        if (sessionStartMs == 0L) sessionStartMs = nowMs
        val w = bitmap.width
        val h = bitmap.height
        val landscape = w >= h

        var clockSec: Int? = null
        var scoreBlue: Int? = null
        var scoreRed: Int? = null
        var respawnSec: Int? = null
        var hasDeathText = false
        var hasMatchHud = false

        if (landscape) {
            // 1. Top-center scoreboard & clock region
            val topLines = ocrRegion(bitmap, 0.32f, 0.00f, 0.68f, 0.14f, 2)
            val topText = topLines.joinToString(" ") { it.text }
            val topLower = topText.lowercase()

            val comboRegex = Regex("\\b([0-9]{1,2})\\s+([0-9]{1,2}):([0-5][0-9])\\s+([0-9]{1,2})\\b")
            val combo = comboRegex.find(topText)
            if (combo != null) {
                scoreBlue = combo.groupValues[1].toIntOrNull()
                val m = combo.groupValues[2].toIntOrNull() ?: 0
                val s = combo.groupValues[3].toIntOrNull() ?: 0
                val total = m * 60 + s
                if (total in 0..1800) clockSec = total
                scoreRed = combo.groupValues[4].toIntOrNull()
            }
            if (clockSec == null) {
                val clockRegex = Regex("\\b([0-9]{1,2}):([0-5][0-9])\\b")
                clockRegex.find(topText)?.let { m ->
                    val mins = m.groupValues[1].toIntOrNull() ?: 0
                    val secs = m.groupValues[2].toIntOrNull() ?: 0
                    val total = mins * 60 + secs
                    if (total in 0..1800) clockSec = total
                }
            }
            if (scoreBlue == null || scoreRed == null) {
                val scoreRegex = Regex("\\b([0-9]{1,2})\\s*[-:|]\\s*([0-9]{1,2})\\b")
                scoreRegex.find(topText)?.let {
                    scoreBlue = scoreBlue ?: it.groupValues[1].toIntOrNull()
                    scoreRed = scoreRed ?: it.groupValues[2].toIntOrNull()
                }
            }

            // 2. Top-right gold region
            val goldLines = ocrRegion(bitmap, 0.80f, 0.00f, 1.00f, 0.14f, 2)
            val goldText = goldLines.joinToString(" ") { it.text }.lowercase()
            if (Regex("\\$[0-9]{2,5}").containsMatchIn(goldText)) {
                hasMatchHud = true
            }

            // 3. Bottom-center skill bar (Recall / Regen / Flicker)
            val skillLines = ocrRegion(bitmap, 0.40f, 0.80f, 0.80f, 1.00f, 2)
            val skillText = skillLines.joinToString(" ") { it.text }.lowercase()
            if (skillText.contains("recall") ||
                skillText.contains("regen") ||
                skillText.contains("flicker") ||
                skillText.contains("retribution") ||
                skillText.contains("execute") ||
                skillText.contains("petrify") ||
                skillText.contains("inspire") ||
                skillText.contains("sprint")
            ) {
                hasMatchHud = true
            }

            // 4. Center death replay / respawn region (only check if dimmed or keywords)
            val centerLines = ocrRegion(bitmap, 0.25f, 0.42f, 0.75f, 0.88f, 2)
            val centerText = centerLines.joinToString(" ") { it.text }
            val centerLower = centerText.lowercase()
            val deathKeywords = listOf("death replay", "respawn", "revive", "waiting to respawn")
            if (deathKeywords.any { centerLower.contains(it) || topLower.contains(it) }) {
                hasDeathText = true
                val numInCenter = centerLines.firstOrNull { line ->
                    val t = line.text.trim()
                    Regex("^[0-9]{1,2}$").matches(t) &&
                        line.cx in (w * 0.35f)..(w * 0.65f) &&
                        line.cy in (h * 0.48f)..(h * 0.86f)
                }
                respawnSec = numInCenter?.text?.trim()?.toIntOrNull()?.takeIf { it in 1..60 }
                if (respawnSec == null) {
                    val respRegex = Regex("(?i)(?:death replay|respawn|revive)[^0-9]{0,15}([0-9]{1,2})")
                    respawnSec = respRegex.find("$centerText $topText")
                        ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..60 }
                }
            }

            val inMatch = clockSec != null || hasMatchHud || hasDeathText
            if (!inMatch) {
                return VisionFrame(
                    timestampMs = nowMs,
                    gameClockSec = null,
                    allyIcons = 0,
                    enemyIcons = 0,
                    enemiesByZone = emptyMap(),
                    alliesByZone = emptyMap(),
                    isLikelyDead = false,
                    respawnSec = null,
                    confidence = 0.15f,
                    inMatch = false
                )
            }

            if (clockSec != null) {
                baseClockSec = clockSec
                baseClockMs = nowMs
            } else if (baseClockSec != null) {
                val delta = ((nowMs - baseClockMs) / 1000L).toInt()
                clockSec = (baseClockSec!! + delta).coerceIn(0, 1800)
            } else {
                clockSec = ((nowMs - sessionStartMs) / 1000L).toInt().coerceIn(0, 1800)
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

            val isDead = hasDeathText || respawnSec != null
            val conf = when {
                clockSec != null && (enemyBlobs.isNotEmpty() || allyBlobs.isNotEmpty()) -> 0.92f
                clockSec != null -> 0.85f
                hasMatchHud -> 0.75f
                else -> 0.60f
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

        // Portrait frame: still not landscape MLBB yet
        return VisionFrame(
            timestampMs = nowMs,
            gameClockSec = null,
            allyIcons = 0,
            enemyIcons = 0,
            enemiesByZone = emptyMap(),
            alliesByZone = emptyMap(),
            isLikelyDead = false,
            respawnSec = null,
            confidence = 0.15f,
            inMatch = false
        )
    }

    private fun ocrRegion(
        bitmap: Bitmap,
        leftFrac: Float,
        topFrac: Float,
        rightFrac: Float,
        bottomFrac: Float,
        scale: Int
    ): List<OcrLine> {
        val w = bitmap.width
        val h = bitmap.height
        val x0 = (w * leftFrac).toInt().coerceIn(0, w - 1)
        val y0 = (h * topFrac).toInt().coerceIn(0, h - 1)
        val x1 = (w * rightFrac).toInt().coerceIn(x0 + 16, w)
        val y1 = (h * bottomFrac).toInt().coerceIn(y0 + 16, h)
        val cw = (x1 - x0).coerceAtLeast(16)
        val ch = (y1 - y0).coerceAtLeast(16)

        return try {
            val crop = Bitmap.createBitmap(bitmap, x0, y0, cw, ch)
            val scaled = Bitmap.createScaledBitmap(crop, cw * scale, ch * scale, true)
            crop.recycle()
            val input = InputImage.fromBitmap(scaled, 0)
            val result = Tasks.await(recognizer.process(input), 900, TimeUnit.MILLISECONDS)
            scaled.recycle()

            val out = mutableListOf<OcrLine>()
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    val r = line.boundingBox
                    val cx = r?.centerX()?.toFloat() ?: 0f
                    val cy = r?.centerY()?.toFloat() ?: 0f
                    out.add(OcrLine(line.text, cx, cy))
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun detectMinimapBlobs(bitmap: Bitmap, w: Int, h: Int): Pair<List<Blob>, List<Blob>> {
        val scanX0 = 0
        val scanX1 = (w * 0.33f).toInt().coerceAtLeast(1)
        val scanY0 = 0
        val scanY1 = (h * 0.49f).toInt().coerceAtLeast(1)

        val cell = 6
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

                val isRed = r > 135 && r > g + 35 && r > b + 30 && (maxC - minC) > 35
                val isAlly = (b > 125 && b > r + 25 && (g > 65 || maxC > 135)) ||
                    (g > 135 && b > 115 && r < 125 && (maxC - minC) > 30)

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

        return Pair(
            extractBlobs(redGrid, gw, gh, cell),
            extractBlobs(allyGrid, gw, gh, cell)
        )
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

                // Filter: avoid huge base glows and tiny turret dots
                if (sumSamples in 14..260 && bboxW in 8..36 && bboxH in 8..36) {
                    val cx = (sumX / sumSamples) * cell + cell / 2f
                    val cy = (sumY / sumSamples) * cell + cell / 2f
                    blobs.add(Blob(cx, cy, sumSamples))
                }
            }
        }

        blobs.sortByDescending { it.score }
        return blobs.take(5)
    }

    private fun zoneFor(cx: Float, cy: Float, w: Int, h: Int): MapZone {
        val nx = (cx / (w * 0.33f)).coerceIn(0f, 1f)
        val ny = (cy / (h * 0.49f)).coerceIn(0f, 1f)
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
