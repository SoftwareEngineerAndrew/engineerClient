package com.engineerclient.early

import com.adm.events.LevelEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.events.core.onSend
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.phys.Vec3

/** Where the server has you: the positions you sent. */
object Sent {
    private val log = SentPositions()
    private val out = DoubleArray(3)

    fun install() = listen {
        onSend<ServerboundMovePlayerPacket> { if (hasPosition()) log.add(System.nanoTime(), getX(0.0), getY(0.0), getZ(0.0)) }
        on<LevelEvent.Load> { log.clear() }
    }

    /** When your feet first came within [r] of the block corner [x], [y], [z] in what you sent; null: they haven't lately. */
    fun arrived(x: Int, y: Int, z: Int, r: Int): Long? = log.firstWithin(x, y, z, r)

    /** Your feet in the newest position sent by [ns]. */
    fun at(ns: Long): Vec3? = if (log.at(ns, out)) Vec3(out[0], out[1], out[2]) else null
}
