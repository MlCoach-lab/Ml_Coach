package com.mlcoach.app

data class CoachState(
    val isRunning: Boolean = false,
    val inMatch: Boolean = false,
    val matchSeconds: Int = -1,
    val formattedClock: String = "--:--",
    val gold: Int? = null,
    val isDead: Boolean = false,
    val respawnSeconds: Int? = null,
    val allyMinimapBlobs: Int = 0,
    val enemyMinimapBlobs: Int = 0,
    val tacticalCall: String = "Lobby / waiting for MLBB match...",
    val lastOcrSummary: String = "",
    val statusNote: String = "Idle"
)
