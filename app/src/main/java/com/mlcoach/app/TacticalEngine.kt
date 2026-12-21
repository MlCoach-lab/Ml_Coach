package com.mlcoach.app

class TacticalEngine {
    private val history = ArrayDeque<VisionFrame>()
    private val lastRuleTime = mutableMapOf<String, Long>()
    private var matchStartMs: Long = 0L

    fun evaluate(frame: VisionFrame, nowMs: Long): TacticalAdvice? {
        if (!frame.inMatch) {
            matchStartMs = 0L
            return null
        }
        if (matchStartMs == 0L) matchStartMs = nowMs
        if (nowMs - matchStartMs < 2500L) return null

        history.addLast(frame)
        if (history.size > 8) history.removeFirst()

        val candidates = mutableListOf<TacticalAdvice>()

        fun add(rule: String, priority: Int, cooldownMs: Long, conf: Float, text: String) {
            val last = lastRuleTime[rule] ?: 0L
            if (nowMs - last >= cooldownMs) {
                candidates.add(TacticalAdvice(rule, priority, text, conf, nowMs))
            }
        }

        if (frame.isLikelyDead) {
            val text = if (frame.respawnSec != null) {
                "You are down. Respawn in ${frame.respawnSec} seconds. Watch minimap and wait for team."
            } else {
                "You are down. Watch minimap and wait for team before re-engaging."
            }
            add("DEAD", 100, 15_000, 0.9f, text)
        }

        val recentMaxEnemies = history.maxOfOrNull { it.enemyIcons } ?: 0
        if (recentMaxEnemies >= 3 && frame.enemyIcons <= 1 && frame.allyIcons >= 1) {
            add("MISSING", 85, 20_000, 0.75f, "Enemies are missing from minimap. Play safe and check bushes.")
        }

        frame.gameClockSec?.let { sec ->
            val untilTurtle = 120 - sec
            val untilLord = 480 - sec
            if (untilTurtle in 1..15) {
                add("OBJ_TURTLE", 80, 25_000, 0.8f, "Turtle spawns in $untilTurtle seconds. Secure river vision and group.")
            }
            if (untilLord in 1..20) {
                add("OBJ_LORD", 95, 25_000, 0.85f, "Lord spawns in $untilLord seconds. Rotate, clear lane, and take vision.")
            }
            if (sec in 120..135 && frame.enemyIcons >= 2) {
                add("TURTLE_LIVE", 78, 25_000, 0.75f, "Turtle window is open. Contest with team or trade opposite tower.")
            }
        }

        val riverEnemies = frame.enemiesByZone[MapZone.RIVER] ?: 0
        if (riverEnemies >= 2) {
            add("RIVER_GROUP", 82, 15_000, 0.75f, "Multiple enemies in river. Rotate with team or pressure the opposite lane.")
        }

        val topE = frame.enemiesByZone[MapZone.TOP] ?: 0
        val topA = frame.alliesByZone[MapZone.TOP] ?: 0
        val botE = frame.enemiesByZone[MapZone.BOT] ?: 0
        val botA = frame.alliesByZone[MapZone.BOT] ?: 0

        if (topE > topA && topE >= 2) {
            add("TOP_PRESSURE", 65, 18_000, 0.65f, "Enemy pressure top lane. Clear wave and rotate safely.")
        }
        if (botE > botA && botE >= 2) {
            add("BOT_PRESSURE", 65, 18_000, 0.65f, "Enemy pressure bottom lane. Watch flank and rotate.")
        }

        if (frame.allyIcons == 1 && frame.enemyIcons >= 2 && riverEnemies >= 1) {
            add("OUTNUMBERED", 75, 14_000, 0.65f, "You may be outnumbered near river. Retreat toward your tower.")
        }

        val best = candidates.maxByOrNull { it.priority } ?: return null
        if (best.confidence < 0.55f) return null
        lastRuleTime[best.ruleId] = nowMs
        return best
    }
}
