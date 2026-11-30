package com.engineerclient.cleargallery

import kotlin.math.floor

data class RunFacts(
    val floor: Int, val master: Boolean, val required: Float,
    val totalSecrets: Int, val secrets: Int,
    val totalRooms: Int, val roomsDone: Int, val bloodDone: Boolean,
    val deaths: Int, val crypts: Int, val mimic: Boolean, val prince: Boolean, val paul: Boolean,
    val puzzlesLeft: List<String>, val trapLeft: Boolean,
    val reachedBoss: Boolean, val players: Int, val wholeRun: Boolean,
)

/** Hypixel's score, as the run would have it at the boss door with every bonus taken; skipped puzzles and trap cost nothing. */
object ClearRules {
    private fun hasMimic(f: RunFacts) = f.floor in 6..7

    fun score(f: RunFacts, secrets: Int): Int {
        if (f.totalSecrets <= 0 || f.totalRooms <= 0) return 0
        // roomsDone is the tab's count; blood and the boss room are added as Hypixel scores them at the boss door.
        val done = (f.roomsDone + (if (f.bloodDone) 0 else 1) + 1 + f.puzzlesLeft.size + (if (f.trapLeft) 1 else 0)).coerceAtMost(f.totalRooms)
        val rooms = done.toDouble() / f.totalRooms
        val secretScore = floor(secrets / (f.totalSecrets * f.required.toDouble()) * 40).toInt().coerceIn(0, 40)
        val exploration = secretScore + floor(rooms * 60).toInt().coerceIn(0, 60)
        val skill = (20 + floor(rooms * 80).toInt().coerceIn(0, 80) - (f.deaths * 2 - 1).coerceAtLeast(0)).coerceIn(20, 100)
        val bonus = 5 + 1 + (if (hasMimic(f)) 2 else 0) + (if (f.paul) 10 else 0)
        return exploration + skill + bonus + 100
    }

    fun needed(f: RunFacts): Int? = (0..f.totalSecrets).firstOrNull { score(f, it) >= 300 }

    fun isClear(f: RunFacts): Boolean {
        if (f.reachedBoss || f.players !in 1..3 || !f.wholeRun || f.totalSecrets <= 0 || f.totalRooms <= 0) return false
        val need = needed(f) ?: return false
        return f.secrets >= need - 3
    }

    fun skipped(f: RunFacts): List<String> {
        val out = ArrayList<String>(f.puzzlesLeft)
        if (f.trapLeft) out += "Trap"
        if (f.crypts < 5) out += "Crypts"
        if (hasMimic(f) && !f.mimic) out += "Mimic"
        if (!f.prince) out += "Prince"
        val short = (needed(f) ?: return out) - f.secrets
        if (short > 0) out += if (short == 1) "1 secret" else "$short secrets"
        return out
    }
}
