package com.engineerclient.lcm

import com.engineerclient.dungeon.ClearInfo

// Clear Info "Paul Score" (+10 bonus). ADM 0.3.6+ uses mayor only, no override; Auto keeps that, On/Off force via PaulScoreMixin at DungeonListener.getPaul (all Paul checks: score, needed secrets, Map Info).
object PaulScore {

    enum class Mode(private val label: String) {
        AUTO("Auto"), ON("On"), OFF("Off");
        override fun toString() = label
    }

    // for recorder
    @JvmStatic
    fun label(): String = ClearInfo.paulScore.toString()

    @JvmStatic
    fun real(): Boolean = adm.line.DungeonScore.paulBonus

    @JvmStatic
    fun forced(): Boolean? = when (ClearInfo.paulScore) {
        Mode.ON -> true
        Mode.OFF -> false
        else -> null
    }
}
