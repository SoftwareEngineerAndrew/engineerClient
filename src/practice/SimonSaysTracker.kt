package com.engineerclient.practice

import com.engineerclient.EngineerClient
import com.adm.events.BlockUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.events.core.onSend
import com.engineerclient.devices.DevSimonSays
import com.engineerclient.devices.Devices
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties

// SS solver behind DevSimonSays (draws/blocks/announces from SimonSaysSolver answer). fixes vs ADM: re-skip after fail
// (ADM keeps stray light; only checks after world load, start button never shows pressed), 2-light skip (ADM reverses),
// flash before show, lagging last light, lights counted as they light, skip whose last round still shows when buttons return
// (triple skips, delayed shows), buttons back mid-show (late lights reset it), lag-missed ticks read as skips
object SimonSaysTracker {

    @JvmStatic
    fun active(): Boolean = Devices.simonSaysOn

    private val solver = SimonSaysSolver<BlockPos>()

    // lights so far of showing/input round (0 between rounds)
    val shownRound: Int get() = solver.answer.size
    val pressedInRound: Int get() = solver.next
    @Volatile private var tick = 0L
    // own use on a lamp (clicking during the show): server re-sends that lamp (x2, both hands) until it acks the use's sequence;
    // a same-state re-send then reads as AGAIN/FLASH = fake chain start (seen: round 4 read as a single skip)
    private val echoUntil = java.util.concurrent.ConcurrentHashMap<BlockPos, Int>()

    fun install() {
        on<TickEvent.Server> { tick++ }
        on<LevelEvent.Load> { reset() }
        // device pkts whole and in arrival order (lamps + buttons): re-sends count (lamp sent lit while lit starts skip chain; ADM BlockUpdateEvent
        // drops it as no change), and 26.x applies pkts on own queue separate from handler tasks, so split lamp/button handling could reorder them
        onReceive<ClientboundBlockUpdatePacket> { devicePacket(this) }
        onReceive<ClientboundSectionBlocksUpdatePacket> { devicePacket(this) }
        onSend<ServerboundUseItemOnPacket> { hitResult.blockPos.let { if (it.x == 111 && onDevice(it)) echoUntil[it.immutable()] = sequence } }
        onReceive<ClientboundBlockChangedAckPacket> { val acked = sequence(); echoUntil.values.removeIf { it <= acked } }
        on<TickEvent.End> {
            if (!active() || SimonSaysPractice.practicing || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            // 1t behind: that tick's lamp pkts may still be in flight to this thread
            EngineerClient.safely("ss solver tick") { solver.serverTick(tick - 1); sync() }
        }
        // own click: client presses before server answers (others' presses never reach the client)
        on<BlockUpdateEvent>(gate = com.adm.events.core.GateState.F7) {
            if (!active() || SimonSaysPractice.practicing || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            if (pos.x != 110 || pos.y !in 120..123 || pos.z !in 92..95) return@on
            if (updated.block is ButtonBlock && old.block is ButtonBlock &&
                updated.getValue(BlockStateProperties.POWERED) && !old.getValue(BlockStateProperties.POWERED))
                EngineerClient.safely("ss solver") { solver.pressed(pos.east(), tick); sync() }
        }
        SubscribeWhile.add(this, ::reset, {}) { active() && com.engineerclient.terminals.P3Terminals.inF7Boss() }
    }

    private fun reset() { solver.reset(); echoUntil.clear() }

    private fun onDevice(pos: BlockPos) = (pos.x == 110 || pos.x == 111) && pos.y in 120..123 && pos.z in 92..95

    // read by boxes, Block Wrong Clicks, announcements
    private fun sync() {
        DevSimonSays.set(solver.answer, solver.next)
    }

    private fun devicePacket(packet: Packet<*>) {
        if (!active() || DungeonUtils.getF7Phase() != M7Phases.P3) return
        val changes = ArrayList<SimonSaysSolver.Change<BlockPos>>()
        fun add(pos: BlockPos, state: BlockState) {
            if (!onDevice(pos)) return
            changes += if (pos.x == 111) SimonSaysSolver.Change(pos.immutable(), true, state.block == Blocks.SEA_LANTERN, echoUntil.containsKey(pos))
            else SimonSaysSolver.Change(pos.east(), false, state.block is ButtonBlock)
        }
        when (packet) {
            is ClientboundBlockUpdatePacket -> add(packet.pos, packet.blockState)
            is ClientboundSectionBlocksUpdatePacket -> packet.runUpdates { pos, state -> add(pos, state) }
            else -> return
        }
        if (changes.isEmpty()) return
        val at = tick
        val handle = Runnable {
            if (!active() || SimonSaysPractice.practicing || DungeonUtils.getF7Phase() != M7Phases.P3) return@Runnable
            EngineerClient.safely("ss solver packet") {
                if (solver.packet(changes, at) && solver.answer.isEmpty()) DevSimonSays.deviceStopped()
                sync()
            }
        }
        if (EngineerClient.mc.isSameThread) handle.run() else EngineerClient.mc.execute(handle)
    }
}
