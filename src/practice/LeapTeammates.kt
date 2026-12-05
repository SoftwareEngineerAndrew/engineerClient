package com.engineerclient.practice

import com.adm.utils.skyblock.dungeon.DungeonPlayer
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity

// Locates ADM Leap Menu teammates in world for leap highlights (Recore, EE Highlight); P3 sim bots = Mannequins by nametag.
internal object LeapTeammates {
    private val CONTROL_CODES = Regex("§.")

    fun entity(m: DungeonPlayer, level: ClientLevel): Entity? =
        m.entity?.takeIf { !it.isRemoved } ?: level.players().firstOrNull { it.gameProfile.name() == m.name } ?: simBot(level, m.name)

    private fun simBot(level: ClientLevel, name: String): Entity? {
        if (!com.engineerclient.p3sim.P3Sim.inSim) return null
        return level.entitiesForRendering().firstOrNull { it is net.minecraft.world.entity.decoration.Mannequin && !it.isRemoved && it.customName?.string?.replace(CONTROL_CODES, "") == name }
    }

    // Spirit Leap drags over several t (S2->S4 passes through core box): faster than this/t = in flight, not where shown. Running 0.3/t; etherwarp = one jump.
    private const val FLIGHT_PER_TICK = 2.0
    fun inFlight(p: Entity): Boolean {
        val dx = p.x - p.xOld; val dy = p.y - p.yOld; val dz = p.z - p.zOld
        return dx * dx + dy * dy + dz * dz > FLIGHT_PER_TICK * FLIGHT_PER_TICK
    }
}
