package com.engineerclient.lcm

import com.engineerclient.EngineerClient
import com.engineerclient.pov.PoseShare
import com.engineerclient.terminals.TermDoneWarning
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.skyblock.dungeon.DungeonUtils
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

// rooms w/ chest found locked -> lock beside Prince crown. Only clicker gets the line, so relayed over link:
// frame = TermDoneWarning.KIND, LOCKED, room's last tile (x, z on 6x6 grid)
object LockedChests {
    const val LOCKED = 3
    private const val LINE = "That chest is locked!"

    private val rooms = ConcurrentHashMap.newKeySet<Int>()

    private fun key(x: Int, z: Int) = x * 8 + z

    private fun last(room: DungeonRoom) = room.tiles.maxByOrNull { it.x * 1000 + it.z }

    fun has(room: DungeonRoom): Boolean {
        if (rooms.isEmpty()) return false
        val t = last(room) ?: return false
        return key(t.x, t.z) in rooms
    }

    fun heard(b: ByteBuffer) {
        if (b.remaining() != 2) return
        val x = b.get().toInt()
        val z = b.get().toInt()
        if (x in 0..5 && z in 0..5) rooms.add(key(x, z))
    }

    fun install() {
        on<MessageEvent.Chat>(priority = 1000, ignoreCancelled = true, gate = com.adm.events.core.GateState.CLEAR, chat = com.adm.events.core.ChatKeys.exact(LINE)) {
            if (message != LINE || !DungeonUtils.inClear) return@on
            val t = DungeonUtils.currentRoom?.let(::last) ?: return@on
            if (t.x !in 0..5 || t.z !in 0..5 || !rooms.add(key(t.x, t.z))) return@on
            EngineerClient.safely("locked chest") {
                PoseShare.shareReliable(byteArrayOf(TermDoneWarning.KIND.toByte(), LOCKED.toByte(), t.x.toByte(), t.z.toByte()))
            }
        }
        on<LevelEvent.Load> { rooms.clear() }
        EventBus.subscribe(this)
    }
}
