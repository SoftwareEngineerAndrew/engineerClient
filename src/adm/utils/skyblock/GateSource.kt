package com.adm.utils.skyblock

import com.adm.AdmMod.mc
import com.adm.events.core.GateState
import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases

// Game-side predicates behind GateState bits. Setter-driven inputs (LocationUtils.currentArea/isInSkyblock,
// DungeonListener.inBoss/floor) call GateState.refresh() from their setters; nothing else feeds these bits.
object GateSource {

    fun install() {
        GateState.islandNames = { Island.entries.getOrNull(it)?.name ?: "I$it" }
        GateState.install(::setterBits, ::positionalBits)
    }

    // Mirrors DungeonUtils.inDungeons / inClear / inBoss / LocationUtils.isCurrentArea exactly (singleplayer = every area).
    fun setterBits(): Long {
        var m = 0L
        if (LocationUtils.isInSkyblock) m = m or GateState.SKYBLOCK
        val area = LocationUtils.currentArea
        val sp = area == Island.SinglePlayer
        val inDungeons = sp || area == Island.Dungeon
        val inBoss = DungeonListener.inBoss
        if (inDungeons) m = m or GateState.DUNGEON
        if (inDungeons && !inBoss) m = m or GateState.CLEAR
        if (inBoss) m = m or GateState.BOSS
        if ((DungeonListener.floor?.floorNumber == 7 && inBoss) || sp) m = m or GateState.F7
        for (i in Island.entries) if (sp || area == i) m = m or GateState.island(i.ordinal)
        return m
    }

    // = DungeonUtils.getF7Phase(): player Y bands. Client thread only (tick/frame start).
    fun positionalBits(): Long {
        if (mc.player == null) return 0L
        return when (DungeonUtils.getF7Phase()) {
            M7Phases.P1 -> GateState.F7_P1
            M7Phases.P2 -> GateState.F7_P2
            M7Phases.P3 -> GateState.F7_P3
            M7Phases.P4 -> GateState.F7_P4
            M7Phases.P5 -> GateState.F7_P5
            else -> 0L
        }
    }

    // Gate changes delivered on the client thread (GateState calls listeners on whichever thread changed an input).
    fun onChangeMain(l: (old: Long, new: Long) -> Unit) {
        GateState.onChange { old, new -> if (mc.isSameThread) l(old, new) else mc.execute { l(old, new) } }
    }

    @JvmStatic fun island(i: Island): Long = GateState.island(i.ordinal)
}
