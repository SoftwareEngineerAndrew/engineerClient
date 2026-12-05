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

/** Over the first button of Simon Says rounds 2-4: the time until the buttons show for you. Clicks Early holds clicks made before then. */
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
    /** When the buttons show for you; 0 for no countdown. */
    @Volatile private var shownAt = 0L
    /** When a click sent lands the tick after they're back. */
    @Volatile private var clickAt = 0L
    @Volatile private var button: BlockPos? = null
    /** The show took the buttons away and they haven't come back yet. */
    private var buttonsGone = false

    fun install() {
        on<LevelEvent.Load> { reset() }
        on<TickEvent.Server> { serverTick() }
        onReceive<ClientboundBlockUpdatePacket> { block(pos, blockState) }
        onReceive<ClientboundSectionBlocksUpdatePacket> { runUpdates { pos, state -> block(pos, state) } }
        on<RenderExtractEvent> {
            if (DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            if (!Devices.ssRoundCountdownOn) return@on
            val at = shownAt
            if (at == 0L) return@on
            val left = at - System.nanoTime()
            val lamp = DevSimonSays.clickInOrder.firstOrNull() ?: button ?: return@on
            if (left < -GO_NS || (left <= 0 && DevSimonSays.clickNeeded > 0)) return@on
            val ticks = (left + TICK_NS - 1) / TICK_NS
            val text = when {
                left <= 0 -> "§a§lGO!"
                Devices.ssCountdownSeconds -> "§b" + String.format(Locale.ROOT, "%.2f", ticks * 0.05)
                else -> "§b$ticks"
            }
            drawText(text, Vec3(lamp.x - 0.4, lamp.y + 0.75, lamp.z + 0.5), 0.8f, false)
        }
        // The gate is only checked again on boss entry and setting changes, so it can't wait for P3 itself.
        EarlyClick.add(early)
        SubscribeWhile.add(this, ::reset, {}) { (Devices.ssRoundCountdownOn || Devices.ssEarlyClicksOn) && DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7 }
    }

    @Synchronized private fun serverTick() {
        tick++
        arrivals.addLast(tick to System.nanoTime())
        while (arrivals.size > CLOCK_TICKS) arrivals.removeFirst()
        // No lamp 8 after the last: the show is over, so the buttons come back 18 after it whatever the round was.
        if (showStart >= 0 && tick > lastLamp + 8) expected = lamps
        update()
    }

    @Synchronized private fun block(pos: BlockPos, state: BlockState) {
        // A skip's overlapping shows bring the buttons back on the first one's timer: they're clickable now.
        if (DevSimonSays.onBoard(pos) && state.block is ButtonBlock) {
            if (buttonsGone && showStart >= 0 && tick > showStart) {
                buttonsGone = false
                if (shownAt != 0L) shownAt = minOf(shownAt, System.nanoTime())
            }
            return
        }
        if (!DevSimonSays.onBoard(pos, DevSimonSays.LAMPS_X) || state.block != Blocks.SEA_LANTERN || tick == lastLamp) return
        if (tick - lastLamp > 8) {
            // Rounds go up by one; after a fail it is round 1 again, which the end of the show corrects.
            expected = if (showStart >= 0 && lamps < 4) lamps + 1 else 1
            showStart = tick; lamps = 0; firstLamp = pos.immutable(); buttonsGone = true
        }
        lamps++
        lastLamp = tick
        update()
    }

    /**
     * The buttons come back 18 after the last lamp and show as that tick's ping arrives. A click has to land the tick after
     * (sent a round trip before the next tick's ping), and the lowest ping is taken so it is never early.
     */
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

    /**
     * When tick [at]'s ping should arrive. Ticks run at their measured length, never faster than 50 ms, from the newest few:
     * an old tick projected at 50 ms runs early whenever the server is behind.
     */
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
