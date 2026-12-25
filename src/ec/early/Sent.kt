package com.engineerclient.early

import adm.ec.events.LevelEvent
import adm.ec.events.core.listen
import adm.ec.events.core.on
import adm.ec.events.core.onSend
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.phys.Vec3

// server-side position = positions we sent
object Sent {
    private val log = SentPositions()
    private val out = DoubleArray(3)

    fun install() {
        onSend<ServerboundMovePlayerPacket> { if (hasPosition()) log.add(System.nanoTime(), getX(0.0), getY(0.0), getZ(0.0)) }
        on<LevelEvent.Load> { log.clear() }
    }

    // ns when sent feet first came within r of block corner; null if not lately
    fun arrived(x: Int, y: Int, z: Int, r: Int): Long? = log.firstWithin(x, y, z, r)

    fun at(ns: Long): Vec3? = if (log.at(ns, out)) Vec3(out[0], out[1], out[2]) else null
}
