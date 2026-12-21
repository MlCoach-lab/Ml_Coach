package com.mlcoach.app

enum class MapZone { TOP, MID, BOT, RIVER, ENEMY_JUNGLE, OWN_JUNGLE, UNKNOWN }

data class VisionFrame(
    val timestampMs: Long,
    val gameClockSec: Int?,
    val scoreBlue: Int? = null,
    val scoreRed: Int? = null,
    val allyIcons: Int = 0,
    val enemyIcons: Int = 0,
    val enemiesByZone: Map<MapZone, Int> = emptyMap(),
    val alliesByZone: Map<MapZone, Int> = emptyMap(),
    val isLikelyDead: Boolean = false,
    val respawnSec: Int? = null,
    val avgBrightness: Float = 0f,
    val confidence: Float = 0.5f,
    val inMatch: Boolean = false
)

data class TacticalAdvice(
    val ruleId: String,
    val priority: Int,
    val text: String,
    val confidence: Float,
    val timestampMs: Long
)

object CoachBus {
    @Volatile var lastFrame: VisionFrame? = null
    @Volatile var lastAdvice: TacticalAdvice? = null
    @Volatile var isRunning: Boolean = false

    private val listeners = mutableSetOf<(VisionFrame?, TacticalAdvice?, Boolean) -> Unit>()

    fun addListener(l: (VisionFrame?, TacticalAdvice?, Boolean) -> Unit) {
        synchronized(listeners) { listeners.add(l) }
        l(lastFrame, lastAdvice, isRunning)
    }

    fun removeListener(l: (VisionFrame?, TacticalAdvice?, Boolean) -> Unit) {
        synchronized(listeners) { listeners.remove(l) }
    }

    fun emitFrame(f: VisionFrame) {
        lastFrame = f
        notifyBus()
    }

    fun emitAdvice(a: TacticalAdvice) {
        lastAdvice = a
        notifyBus()
    }

    fun updateRunning(r: Boolean) {
        isRunning = r
        notifyBus()
    }

    private fun notifyBus() {
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { it(lastFrame, lastAdvice, isRunning) }
    }
}
