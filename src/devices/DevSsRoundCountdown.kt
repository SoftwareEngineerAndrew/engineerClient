package com.engineerclient.devices

import com.adm.events.LevelEvent
import com.engineerclient.EngineerClient.mc
import com.engineerclient.early.EarlyClick
import net.minecraft.core.Direction
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.state.properties.AttachFace
import net.minecraft.world.phys.shapes.VoxelShape
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.utils.ServerUtils
import com.adm.utils.render.drawText
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import java.util.Locale
import kotlin.math.min

// over 1st button of SS rounds 2-4: time until buttons show for you. Clicks Early holds clicks made before then.
object DevSsRoundCountdown {
    private const val TICK_NS = 50_000_000L
    private const val GO_NS = 1_000_000_000L
    private const val CLOCK_TICKS = 20
    private const val ANCHOR_TICKS = 3

    private var tick = 0L
    private val arrivals = ArrayDeque<Pair<Long, Long>>()
    private var showStart = -1L
    private var lastLamp = -100L
    private var lamps = 0
    private var expected = 0
    private var firstLamp: BlockPos? = null
    // shownAt: 0 = no countdown. clickAt: click sent now lands tick after buttons back. buttonsGone: show removed them, not back yet
    @Volatile private var shownAt = 0L
    @Volatile private var clickAt = 0L
    @Volatile private var button: BlockPos? = null
    private var buttonsGone = false
    // last drawn text and anchor (recomputed only when they change)
    private var shownTicks = Long.MIN_VALUE
    private var shownSeconds = false
    private var shown = ""
    private var shownLamp: BlockPos? = null
    private var anchor = Vec3.ZERO

    fun install() {
        on<LevelEvent.Load> { reset() }
        on<TickEvent.Server> { serverTick() }
        onReceive<ClientboundBlockUpdatePacket> { block(pos, blockState) }
        onReceive<ClientboundSectionBlocksUpdatePacket> { runUpdates { pos, state -> block(pos, state) } }
        on<RenderExtractEvent>(gate = com.adm.events.core.GateState.F7_P3) { // gate: returns at once unless getF7Phase() == P3
            if (DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            if (!Devices.ssRoundCountdownOn) return@on
            val at = shownAt
            if (at == 0L) return@on
            val left = at - System.nanoTime()
            val lamp = DevSimonSays.clickInOrder.firstOrNull() ?: button ?: return@on
            if (left < -GO_NS || (left <= 0 && DevSimonSays.clickNeeded > 0)) return@on
            val ticks = if (left <= 0) -1L else (left + TICK_NS - 1) / TICK_NS
            val seconds = Devices.ssCountdownSeconds
            if (ticks != shownTicks || seconds != shownSeconds) {
                shownTicks = ticks; shownSeconds = seconds
                shown = when {
                    ticks < 0 -> "§a§lGO!"
                    seconds -> "§b" + String.format(Locale.ROOT, "%.2f", ticks * 0.05)
                    else -> "§b$ticks"
                }
            }
            if (lamp != shownLamp) { shownLamp = lamp; anchor = Vec3(lamp.x - 0.4, lamp.y + 0.75, lamp.z + 0.5) }
            drawText(shown, anchor, 0.8f, false)
        }
        // gate rechecked only on boss entry/setting change -> can't gate on P3 itself
        EarlyClick.add(early)
        SubscribeWhile.add(this, ::reset, {}) { (Devices.ssRoundCountdownOn || Devices.ssEarlyClicksOn) && DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7 }
    }

    @Synchronized private fun serverTick() {
        tick++
        arrivals.addLast(tick to System.nanoTime())
        while (arrivals.size > CLOCK_TICKS) arrivals.removeFirst()
        // no lamp 8t after last: show over -> buttons back 18t after it regardless of round
        if (showStart >= 0 && tick > lastLamp + 8) expected = lamps
        update()
    }

    @Synchronized private fun block(pos: BlockPos, state: BlockState) {
        // skip's overlapping shows return buttons on first show's timer: clickable now
        if (DevSimonSays.onBoard(pos) && state.block is ButtonBlock) {
            if (buttonsGone && showStart >= 0 && tick > showStart) {
                buttonsGone = false
                if (shownAt != 0L) shownAt = minOf(shownAt, System.nanoTime())
            }
            return
        }
        if (!DevSimonSays.onBoard(pos, DevSimonSays.LAMPS_X) || state.block != Blocks.SEA_LANTERN || tick == lastLamp) return
        if (tick - lastLamp > 8) {
            // rounds +1; after fail it's round 1 again, corrected at show end
            expected = if (showStart >= 0 && lamps < 4) lamps + 1 else 1
            showStart = tick; lamps = 0; firstLamp = pos.immutable(); buttonsGone = true
        }
        lamps++
        lastLamp = tick
        update()
    }

    // buttons back 18t after last lamp, visible when that tick's ping arrives. click must land tick after (sent 1 RTT before next tick's ping);
    // lowest ping used so never early
    private fun update() {
        if (!buttonsGone && showStart >= 0) return
        if (showStart < 0) { shownAt = 0L; clickAt = 0L; return }
        val backAt = maxOf(lastLamp, showStart + 8L * (maxOf(expected, lamps) - 1)) + 18
        val shown = tickArrival(backAt) ?: return
        clickAt = (tickArrival(backAt + 1) ?: return) - ServerUtils.lowestPing * 1_000_000L
        shownAt = if (maxOf(lamps, expected) < 2) 0L else shown
        button = firstLamp
    }

    private val BUTTON: VoxelShape by lazy {
        Blocks.STONE_BUTTON.defaultBlockState().setValue(ButtonBlock.FACE, AttachFace.WALL).setValue(ButtonBlock.FACING, Direction.WEST)
            .getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
    }

    private val early = object : EarlyClick.Spots {
        override fun spots(out: MutableMap<BlockPos, VoxelShape>) {
            if (!Devices.ssEarlyClicksOn || DungeonUtils.getF7Phase() != M7Phases.P3 || !waiting()) return
            val level = mc.level ?: return
            for (y in 120..123) for (z in 92..95) {
                val pos = BlockPos(DevSimonSays.BUTTONS_X, y, z)
                if (level.getBlockState(pos).isAir && level.getBlockState(pos.east()).block != Blocks.SEA_LANTERN) out[pos] = BUTTON
            }
        }

        override fun sendAt(pos: BlockPos): Long? = if (!waiting()) 0L else clickAt.takeIf { it != 0L }

        override fun takes(pos: BlockPos, held: Int): Boolean =
            !Devices.ssBlockWrong || mc.player?.isShiftKeyDown == true || pos.east() == DevSimonSays.clickInOrder.getOrNull(DevSimonSays.clickNeeded + held)
    }

    @Synchronized private fun waiting() = buttonsGone && showStart >= 0

    // Ticks run at their measured length, never under 50 ms: an old tick projected at 50 ms runs early when the server is behind.
    private fun tickArrival(at: Long): Long? {
        val (newest, newestNs) = arrivals.lastOrNull() ?: return null
        val (oldest, oldestNs) = arrivals.first()
        val period = if (newest > oldest) maxOf(TICK_NS, (newestNs - oldestNs) / (newest - oldest)) else TICK_NS
        var anchor = newestNs
        for (i in maxOf(0, arrivals.size - ANCHOR_TICKS) until arrivals.size) {
            val (t, ns) = arrivals[i]
            anchor = min(anchor, ns + (newest - t) * period)
        }
        return anchor + (at - newest) * period
    }

    @Synchronized private fun reset() {
        arrivals.clear(); showStart = -1L; lastLamp = -100L; lamps = 0; expected = 0
        firstLamp = null; button = null; shownAt = 0L; clickAt = 0L; buttonsGone = false
    }
}
