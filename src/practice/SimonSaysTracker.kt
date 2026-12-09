package com.engineerclient.practice

import com.engineerclient.EngineerClient
import com.adm.events.BlockUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.engineerclient.devices.DevSimonSays
import com.engineerclient.devices.Devices
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties

// SS solver behind DevSimonSays (draws/blocks/announces from SimonSaysSolver answer). fixes vs ADM: re-skip after fail
// (ADM keeps stray light; only checks after world load, start button never shows pressed), 2-light skip (ADM reverses),
// flash before show, lagging last light, lights counted as they light, skip whose last round still shows when buttons return
// (triple skips, delayed shows)
object SimonSaysTracker {

    @JvmStatic
    fun active(): Boolean = Devices.simonSaysOn

    private val solver = SimonSaysSolver<BlockPos>()

    // lights so far of showing/input round (0 between rounds)
    val shownRound: Int get() = solver.answer.size
    val pressedInRound: Int get() = solver.next
    @Volatile private var tick = 0L
    // lamp state per packets, arrival order. 26.x applies pkts on own queue (PacketProcessor) separate from handler tasks ->
    // world may already have new state when handler runs (every light would look like re-send) -> prev state only from pkts
    private val lampLit = java.util.concurrent.ConcurrentHashMap<BlockPos, Boolean>()
    // server tick of each button's last pkt arrival; its block event fires on apply
    private val buttonTick = java.util.concurrent.ConcurrentHashMap<BlockPos, Long>()

    private val GRID = (120..123).flatMap { y -> (92..95).map { z -> BlockPos(110, y, z) } }

    fun install() {
        on<TickEvent.Server> { tick++ }
        on<LevelEvent.Load> { reset() }
        // re-sends count: lamp sent lit while lit (cleared+relit same tick) starts skip chain; ADM BlockUpdateEvent drops it as
        // no change. stamped w/ server tick on arrival, prev state from pkts, handled on client thread
        onReceive<ClientboundBlockUpdatePacket> { lampPacket(this) }
        onReceive<ClientboundSectionBlocksUpdatePacket> { lampPacket(this) }
        on<TickEvent.End> {
            if (!active() || SimonSaysPractice.practicing || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            // 1t behind: that tick's lamp pkts may still be in flight to this thread
            EngineerClient.safely("ss solver tick") { solver.serverTick(tick - 1); sync() }
        }
        on<BlockUpdateEvent>(gate = com.adm.events.core.GateState.F7) {
            if (!active() || SimonSaysPractice.practicing || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            if (pos.x != 110 || pos.y !in 120..123 || pos.z !in 92..95) return@on
            EngineerClient.safely("ss solver") {
                val level = EngineerClient.mc.level ?: return@safely
                // ADM event fires pre-apply: grid as it was
                val packetTick = buttonTick[pos] ?: tick
                when {
                    updated.block is ButtonBlock && old.block !is ButtonBlock ->
                        if (GRID.count { level.getBlockState(it).block is ButtonBlock } >= 8) solver.buttonsUp(packetTick)
                    updated.isAir && !old.isAir ->
                        if (GRID.count { level.getBlockState(it).isAir } > 8) {
                            solver.buttonsGone(packetTick)
                            if (solver.answer.isEmpty()) com.engineerclient.devices.DevSimonSays.deviceStopped()
                        }
                    updated.block is ButtonBlock && old.block is ButtonBlock &&
                        updated.getValue(BlockStateProperties.POWERED) && !old.getValue(BlockStateProperties.POWERED) ->
                        solver.pressed(pos.east(), tick) // own click: client presses before server answers
                    else -> return@safely
                }
                sync()
            }
        }
        SubscribeWhile.add(this, ::reset, {}) { active() && com.engineerclient.terminals.P3Terminals.inF7Boss() }
    }

    private fun reset() { solver.reset(); lampLit.clear(); buttonTick.clear() }

    private fun onDevice(pos: BlockPos) = (pos.x == 110 || pos.x == 111) && pos.y in 120..123 && pos.z in 92..95

    // read by boxes, Block Wrong Clicks, announcements
    private fun sync() {
        DevSimonSays.clickInOrder.clear(); DevSimonSays.clickInOrder.addAll(solver.answer)
        DevSimonSays.clickNeeded = solver.next
    }

    private fun lampPacket(packet: Packet<*>) {
        if (!active() || DungeonUtils.getF7Phase() != M7Phases.P3) return
        val changes = when (val p = packet) {
            is ClientboundBlockUpdatePacket -> if (onDevice(p.pos)) listOf(p.pos.immutable() to p.blockState) else return
            is ClientboundSectionBlocksUpdatePacket -> ArrayList<Pair<BlockPos, BlockState>>().also { l ->
                p.runUpdates { pos, state -> if (onDevice(pos)) l += pos.immutable() to state }
            }.ifEmpty { return }
            else -> return
        }
        val at = tick
        // lamp unseen since load = change (pkts only for changes, re-sends aside)
        val lamps = changes.filter { it.first.x == 111 }.map { (pos, state) ->
            val lit = state.block == Blocks.SEA_LANTERN
            Triple(pos, lit, lampLit.put(pos, lit) ?: !lit)
        }
        for ((pos, _) in changes) if (pos.x == 110) buttonTick[pos] = at
        if (lamps.isEmpty()) return
        val handle = Runnable {
            if (!active() || SimonSaysPractice.practicing || DungeonUtils.getF7Phase() != M7Phases.P3) return@Runnable
            EngineerClient.safely("ss solver lamps") {
                for ((pos, lit, was) in lamps) solver.lamp(pos, lit, was, at)
                sync()
            }
        }
        if (EngineerClient.mc.isSameThread) handle.run() else EngineerClient.mc.execute(handle)
    }
}
