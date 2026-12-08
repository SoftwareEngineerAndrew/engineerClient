package com.engineerclient.cleargallery

import com.adm.utils.skyblock.dungeon.DungeonUtils

data class RunFacts(
    val floor: Int, val master: Boolean, val required: Float, val totalSecrets: Int, val secrets: Int,
    val totalRooms: Int, val roomsDone: Int, val bloodDone: Boolean, val deaths: Int, val crypts: Int,
    val mimic: Boolean, val prince: Boolean, val paul: Boolean, val puzzlesLeft: List<String>, val trapLeft: Boolean,
    val reachedBoss: Boolean, val players: Int, val wholeRun: Boolean,
)

object ClearRules {
    private fun hasMimic(f: RunFacts) = f.floor in 6..7
    fun score(f: RunFacts, secrets: Int): Int {
        if (f.totalSecrets <= 0 || f.totalRooms <= 0) return 0
        val done = (f.roomsDone + (if (f.bloodDone) 0 else 1) + 1 + f.puzzlesLeft.size + (if (f.trapLeft) 1 else 0)).coerceAtMost(f.totalRooms)
        val bonus = 6 + (if (hasMimic(f)) 2 else 0) + (if (f.paul) 10 else 0)
        return DungeonUtils.calcScore(secrets, f.totalSecrets, f.required, done, f.totalRooms, 0, f.deaths, bonus)
    }
    fun needed(f: RunFacts): Int? = (0..f.totalSecrets).firstOrNull { score(f, it) >= 300 }
    fun isClear(f: RunFacts): Boolean =
        !f.reachedBoss && f.players in 1..3 && f.wholeRun && f.totalSecrets > 0 && f.totalRooms > 0 && (needed(f)?.let { f.secrets >= it - 3 } == true)
    fun skipped(f: RunFacts): List<String> = ArrayList<String>(f.puzzlesLeft).apply {
        if (f.trapLeft) add("Trap"); if (f.crypts < 5) add("Crypts")
        if (hasMimic(f) && !f.mimic) add("Mimic"); if (!f.prince) add("Prince")
        val short = (needed(f) ?: return@apply) - f.secrets
        if (short > 0) add(if (short == 1) "1 secret" else "$short secrets")
    }
}
