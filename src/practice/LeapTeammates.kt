package com.engineerclient.practice

import com.adm.utils.skyblock.dungeon.DungeonPlayer
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity

internal object LeapTeammates {
    private val CONTROL_CODES = Regex("§.")

    fun entity(m: DungeonPlayer, level: ClientLevel): Entity? =
        m.entity?.takeIf { !it.isRemoved } ?: level.players().firstOrNull { it.gameProfile.name() == m.name } ?: simBot(level, m.name)

    private fun simBot(level: ClientLevel, name: String): Entity? {
        if (!com.engineerclient.p3sim.P3Sim.inSim) return null
        return level.entitiesForRendering().firstOrNull { it is net.minecraft.world.entity.decoration.Mannequin && !it.isRemoved && it.customName?.string?.replace(CONTROL_CODES, "") == name }
    }

    // A Spirit Leap drags you over several ticks (S2 to S4 goes through the core box): faster than this per tick is in flight. Running is 0.3.
    private const val FLIGHT_PER_TICK = 2.0
    fun inFlight(p: Entity): Boolean {
        val dx = p.x - p.xOld; val dy = p.y - p.yOld; val dz = p.z - p.zOld
        return dx * dx + dy * dy + dz * dz > FLIGHT_PER_TICK * FLIGHT_PER_TICK
    }
}
