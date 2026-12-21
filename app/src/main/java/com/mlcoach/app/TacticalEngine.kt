package com.mlcoach.app

import android.content.Context
import org.json.JSONObject

class TacticalEngine(context: Context) {
    private val objectiveCalls = mutableListOf<Pair<Int, String>>()

    init {
        loadKnowledge(context)
    }

    private fun loadKnowledge(context: Context) {
        try {
            val jsonStr = context.assets.open("mlbb_knowledge.json").bufferedReader().use { it.readText() }
            val root = JSONObject(jsonStr)
            val arr = root.optJSONArray("objectives") ?: return
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val min = item.optInt("minute", -1)
                val call = item.optString("call", "")
                if (min >= 0 && call.isNotBlank()) {
                    objectiveCalls.add(min to call)
                }
            }
        } catch (_: Throwable) {
            objectiveCalls.addAll(
                listOf(
                    1 to "Contest Lithowanderer and clear first wave fast.",
                    2 to "Turtle spawns soon. Rotate to river.",
                    8 to "Lord spawns. Check vision before engaging."
                )
            )
        }
    }

    fun evaluate(
        inMatch: Boolean,
        matchSeconds: Int,
        isDead: Boolean,
        respawnSeconds: Int?,
        allyBlobs: Int,
        enemyBlobs: Int
    ): Pair<String, String?> {
        if (!inMatch) {
            return "Lobby / waiting for MLBB match..." to null
        }

        if (isDead) {
            val msg = if (respawnSeconds != null) {
                "Down for ${respawnSeconds}s. Check lanes and buy items."
            } else {
                "You are down. Check map and plan next rotation."
            }
            return msg to msg
        }

        if (enemyBlobs >= 3 && allyBlobs <= 1) {
            val call = "Enemy grouping on map. Fall back and clear safely."
            return call to call
        }

        if (matchSeconds >= 0) {
            val minute = matchSeconds / 60
            val matched = objectiveCalls.lastOrNull { minute >= it.first }
            if (matched != null && matchSeconds % 60 in 0..12) {
                return matched.second to matched.second
            }
        }

        return "Hold lane spacing and track enemy jungler." to null
    }
}
