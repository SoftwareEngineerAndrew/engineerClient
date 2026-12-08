package com.engineerclient.devices

import com.adm.clickgui.settings.impl.KeybindSetting.Companion.isDown
import com.adm.events.*
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.early.EarlyClick
import com.engineerclient.party.PartyChat
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.Items
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.AttachFace
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.VoxelShape
import java.util.Locale
import kotlin.math.min

private fun inF7Boss() = DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7
private fun inP3() = DungeonUtils.getF7Phase() == M7Phases.P3

object DevStartCountdown {
    private const val STORM_DEAD = "[BOSS] Storm: I should have known that I stood no chance."
    private const val SON = "[BOSS] Storm: At least my son died by your hands."
    private val spots = listOf(Vec3(110.5, 122.0, 91.5), Vec3(60.5, 134.0, 142.5), Vec3(-1.5, 122.0, 74.5))
    private var active = false
    private var ticksLeft = 0

    private fun start(ticks: Int) { if (DungeonUtils.inBoss) { active = true; ticksLeft = ticks } }

    fun install() {
        on<MessageEvent.Chat> { when (message) { STORM_DEAD -> start(60); SON -> start(18); F7Boss.GOLDOR_START -> active = false } }
        on<TickEvent.Server> { if (ticksLeft > 0) ticksLeft-- }
        on<RenderExtractEvent> {
            if (!active) return@on
            val ticks = ticksLeft - ServerUtils.lowestPingTicks
            val text = if (ticks <= 0) "§a§lGO!" else "§b${String.format(Locale.ROOT, "%.2f", ticks / 20.0)}s"
            for (p in spots) drawText(text, p, 1.2f, false)
        }
        SubscribeWhile.add(this, { active = false; ticksLeft = 0 }) { Devices.startCountdownOn && inF7Boss() }
    }
}

object DevSimonSays {
    private val startButton = BlockPos(110, 121, 91)
    const val BUTTONS_X = 110
    const val LAMPS_X = 111
    fun onBoard(pos: BlockPos, x: Int = BUTTONS_X) = pos.x == x && pos.y in 120..123 && pos.z in 92..95
    val clickInOrder = ArrayList<BlockPos>()
    var clickNeeded = 0
    private var startClickCounter = 0
    private var firstPhase = true
    private var stopped = true

    fun deviceStopped() { stopped = true }

    fun install() {
        on<LevelEvent.Load> { reset() }
        on<MessageEvent.Chat> { if (message == F7Boss.GOLDOR_START) { startClickCounter = 0; firstPhase = true; stopped = true } }
        on<BlockUpdateEvent> {
            if (!Devices.simonSaysOn || !Devices.blockWrongStart) return@on
            if (pos == startButton) { if (stopped && updated.block is ButtonBlock && updated.getValue(BlockStateProperties.POWERED)) { firstPhase = true; stopped = false } }
            else if (onBoard(pos) && updated.block is ButtonBlock && old.block !is ButtonBlock) { stopped = false; if (firstPhase) { firstPhase = false; startClickCounter = 0 } }
        }
        on<BlockInteractEvent> {
            if (!Devices.simonSaysOn || !inP3()) return@on
            val sneaking = mc.player?.isShiftKeyDown == true
            if (pos == startButton && Devices.blockWrongStart && firstPhase) {
                if (startClickCounter++ >= Devices.maxStartClicks && !sneaking) {
                    if (Devices.customClickSounds) playSoundSettings(Devices.wrongSound())
                    return@on cancel()
                } else if (Devices.customClickSounds) playSoundSettings(Devices.correctSound())
            }
            if (onBoard(pos)) {
                val correct = pos.east() == clickInOrder.getOrNull(clickNeeded)
                if (Devices.ssBlockWrong && !sneaking && !correct) {
                    if (Devices.customClickSounds) playSoundSettings(Devices.wrongSound())
                    return@on cancel()
                }
                if (Devices.customClickSounds) playSoundSettings(Devices.correctSound())
                if (Devices.announceProgress && correct && clickNeeded == clickInOrder.size - 1) PartyChat.say("SS ${clickInOrder.size}/4")
            }
        }
        on<RenderExtractEvent> {
            if (!Devices.simonSaysOn || !inP3() || clickNeeded >= clickInOrder.size) return@on
            for (i in clickNeeded until clickInOrder.size) with(clickInOrder[i]) {
                val c = when (i) { clickNeeded -> Devices.ssFirstColor; clickNeeded + 1 -> Devices.ssSecondColor; else -> Devices.ssThirdColor }
                drawStyledBox(AABB(x + 0.05, y + 0.37, z + 0.3, x - 0.15, y + 0.63, z + 0.7), c, Devices.ssStyle, true)
            }
        }
        SubscribeWhile.add(this, ::reset, {}) { Devices.simonSaysOn }
    }

    private fun reset() { clickInOrder.clear(); clickNeeded = 0; startClickCounter = 0; firstPhase = true; stopped = true }
}

object DevSsRoundCountdown {
    private const val TICK_NS = 50_000_000L
    private const val GO_NS = 1_000_000_000L
    private var tick = 0L
    private val arrivals = ArrayDeque<Pair<Long, Long>>()
    private var showStart = -1L; private var lastLamp = -100L; private var lamps = 0; private var expected = 0
    private var firstLamp: BlockPos? = null
    @Volatile private var shownAt = 0L; @Volatile private var clickAt = 0L; @Volatile private var button: BlockPos? = null
    private var buttonsGone = false

    fun install() {
        on<LevelEvent.Load> { reset() }
        on<TickEvent.Server> { serverTick() }
        onReceive<ClientboundBlockUpdatePacket> { block(pos, blockState) }
        onReceive<ClientboundSectionBlocksUpdatePacket> { runUpdates { pos, state -> block(pos, state) } }
        on<RenderExtractEvent> {
            if (!inP3() || !Devices.ssRoundCountdownOn) return@on
            val at = shownAt.takeIf { it != 0L } ?: return@on
            val left = at - System.nanoTime()
            val lamp = DevSimonSays.clickInOrder.firstOrNull() ?: button ?: return@on
            if (left < -GO_NS || (left <= 0 && DevSimonSays.clickNeeded > 0)) return@on
            val ticks = (left + TICK_NS - 1) / TICK_NS
            val text = if (left <= 0) "§a§lGO!" else if (Devices.ssCountdownSeconds) "§b" + String.format(Locale.ROOT, "%.2f", ticks * 0.05) else "§b$ticks"
            drawText(text, Vec3(lamp.x - 0.4, lamp.y + 0.75, lamp.z + 0.5), 0.8f, false)
        }
        EarlyClick.add(early)
        SubscribeWhile.add(this, ::reset, {}) { (Devices.ssRoundCountdownOn || Devices.ssEarlyClicksOn) && inF7Boss() }
    }

    @Synchronized private fun serverTick() {
        tick++; arrivals.addLast(tick to System.nanoTime())
        while (arrivals.size > 20) arrivals.removeFirst()
        if (showStart >= 0 && tick > lastLamp + 8) expected = lamps
        update()
    }

    @Synchronized private fun block(pos: BlockPos, state: BlockState) {
        if (DevSimonSays.onBoard(pos) && state.block is ButtonBlock) {
            if (buttonsGone && showStart >= 0 && tick > showStart) { buttonsGone = false; if (shownAt != 0L) shownAt = minOf(shownAt, System.nanoTime()) }
            return
        }
        if (!DevSimonSays.onBoard(pos, DevSimonSays.LAMPS_X) || state.block != Blocks.SEA_LANTERN || tick == lastLamp) return
        if (tick - lastLamp > 8) { expected = if (showStart >= 0 && lamps < 4) lamps + 1 else 1; showStart = tick; lamps = 0; firstLamp = pos.immutable(); buttonsGone = true }
        lamps++; lastLamp = tick; update()
    }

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
            if (!Devices.ssEarlyClicksOn || !inP3() || !waiting()) return
            val level = mc.level ?: return
            for (y in 120..123) for (z in 92..95) {
                val pos = BlockPos(DevSimonSays.BUTTONS_X, y, z)
                if (level.getBlockState(pos).isAir && level.getBlockState(pos.east()).block != Blocks.SEA_LANTERN) out[pos] = BUTTON
            }
        }
        override fun sendAt(pos: BlockPos): Long? = if (!waiting()) 0L else clickAt.takeIf { it != 0L }
        override fun takes(pos: BlockPos, held: Int) =
            !Devices.ssBlockWrong || mc.player?.isShiftKeyDown == true || pos.east() == DevSimonSays.clickInOrder.getOrNull(DevSimonSays.clickNeeded + held)
    }

    @Synchronized private fun waiting() = buttonsGone && showStart >= 0

    private fun tickArrival(at: Long): Long? {
        val (newest, newestNs) = arrivals.lastOrNull() ?: return null
        val (oldest, oldestNs) = arrivals.first()
        val period = if (newest > oldest) maxOf(TICK_NS, (newestNs - oldestNs) / (newest - oldest)) else TICK_NS
        var anchor = newestNs
        for (i in maxOf(0, arrivals.size - 3) until arrivals.size) anchor = min(anchor, arrivals[i].second + (newest - arrivals[i].first) * period)
        return anchor + (at - newest) * period
    }

    @Synchronized private fun reset() {
        arrivals.clear(); showStart = -1L; lastLamp = -100L; lamps = 0; expected = 0
        firstLamp = null; button = null; shownAt = 0L; clickAt = 0L; buttonsGone = false
    }
}

object DevArrows {
    fun reset() { markedPositions.fill(false); targetPosition = -1; optimalAimPositions = 0 }
    fun restart() { reset(); isDeviceComplete = false }

    private val deviceCompleteRegex = Regex("^(.{1,16}) completed a device! \\((\\d)/(\\d)\\)$")
    private val roomBoundingBox = AABB(20.0, 100.0, 30.0, 89.0, 151.0, 51.0)
    // Dev recorder reads these four by name.
    private val markedPositions = BooleanArray(9)
    private var targetPosition = -1
    private var isDeviceComplete = false
    private var optimalAimPositions = 0

    private val targetBox = Array(9) { AABB(BlockPos(68 - it % 3 * 2, 130 - it / 3 * 2, 50)) }
    private fun pairLeft(p: Int) = p / 2 * 3 + p % 2
    private val pairMid = Array(6) { Vec3(68 - pairLeft(it) % 3 * 2 - 1 + 0.5, 130 - pairLeft(it) / 3 * 2 + 0.5, 50.5) }
    private val pairCube = Array(6) { AABB.unitCubeFromLowerCorner(pairMid[it].add(-0.5, -0.5, -0.1)) }
    private val aims = IntArray(3)
    private val boxes = BoxBatch()
    var aimsReplaced: () -> Boolean = { false }
    private val showAims get() = Devices.showAimPositions && !aimsReplaced()
    private val active get() = Devices.arrowsOn && inP3()
    private val isPlayerInRoom get() = mc.player?.let { roomBoundingBox.contains(it.position()) } == true

    fun install() {
        on<BlockUpdateEvent> {
            val i = targetAt(pos).takeIf { it >= 0 && active } ?: return@on
            val blue = Blocks.DYED_TERRACOTTA.pick(DyeColor.BLUE)
            if (old.block == Blocks.EMERALD_BLOCK && updated.block == blue) {
                markedPositions[i] = true; if (targetPosition == i) targetPosition = -1; if (showAims) planAims(i)
            } else if (old.block == blue && updated.block == Blocks.EMERALD_BLOCK) {
                markedPositions[i] = false; targetPosition = i; if (showAims) planAims(i)
            }
        }
        on<RenderExtractEvent> {
            if (!active) return@on
            boxes.clear(); val depth = Devices.depthCheck
            for (i in 0 until 9) if (markedPositions[i]) boxes.filled(targetBox[i], Devices.markedColor, depth)
            if (targetPosition >= 0) boxes.filled(targetBox[targetPosition], Devices.targetColor, depth)
            if (showAims) for (k in 0 until optimalAimPositions) {
                boxes.filled(pairCube[aims[k]], when (k) { 0 -> Devices.firstAimColor; 1 -> Devices.secondAimColor; else -> Devices.thirdAimColor }, true)
            }
            drawBoxes(boxes)
        }
        on<LevelEvent.Load> { restart() }
        on<MessageEvent.Chat> {
            if (!isDeviceComplete && message.contains(" completed a device! (") && active && isPlayerInRoom &&
                deviceCompleteRegex.find(message)?.groupValues?.get(1) == mc.player?.name?.string) onComplete("Chat")
        }
        on<EntityEvent.SetData> {
            val stand = entity as? ArmorStand ?: return@on
            if (!isDeviceComplete && active && isPlayerInRoom && stand.customName?.string == "Active") onComplete("Entity")
        }
    }

    private fun onComplete(method: String) {
        isDeviceComplete = true
        if (Devices.completeAlert) { modMessage("§aSharp shooter device complete §7($method)"); alert("§aDevice Complete") }
        reset()
    }

    private fun targetAt(pos: BlockPos): Int {
        val dx = 68 - pos.x; val dy = 130 - pos.y
        return if (pos.z != 50 || dx !in 0..4 || dy !in 0..4 || dx % 2 != 0 || dy % 2 != 0) -1 else dy / 2 * 3 + dx / 2
    }

    private fun open(p: Int) = pairLeft(p).let { l -> (if (markedPositions[l]) 0 else 1 shl l) or (if (markedPositions[l + 1]) 0 else 1 shl (l + 1)) }
    private fun touches(p: Int, target: Int) = pairLeft(p) == target || pairLeft(p) + 1 == target

    private fun planAims(target: Int) {
        optimalAimPositions = 0
        val first = (0 until 6).filter { touches(it, target) && open(it) != 0 }.maxByOrNull { Integer.bitCount(open(it)) } ?: return
        aims[0] = first; optimalAimPositions = 1
        var covered = open(first)
        repeat(2) {
            val last = pairMid[aims[optimalAimPositions - 1]]
            var best = -1; var bestNew = 0; var bestAll = 0; var bestDist = 0.0
            for (p in 0 until 6) {
                if (touches(p, target) || (0 until optimalAimPositions).any { aims[it] == p }) continue
                val bits = open(p).takeIf { it != 0 } ?: continue
                val new = Integer.bitCount(bits and covered.inv()); val all = Integer.bitCount(bits); val dist = last.distanceTo(pairMid[p])
                if (best < 0 || new > bestNew || new == bestNew && (all > bestAll || all == bestAll && dist < bestDist)) {
                    best = p; bestNew = new; bestAll = all; bestDist = dist
                }
            }
            if (best < 0) return
            aims[optimalAimPositions++] = best; covered = covered or open(best)
        }
    }
}

object DevArrowAlign {
    private const val FRAMES = 25
    // Dev recorder reads these 4 by name.
    private val recentClickTimestamps = LongArray(FRAMES)
    private val clicksRemaining = IntArray(FRAMES)
    private var currentFrameRotations: IntArray? = null
    private var targetSolution: IntArray? = null

    private val rotations = IntArray(FRAMES)
    private val serverRot = IntArray(FRAMES) { -1 }
    private val pending = IntArray(FRAMES)
    private val frames = arrayOfNulls<ItemFrame>(FRAMES)
    private var cached = false
    private var framesToClick = 0
    private val deviceCenter = BlockPos(0, 120, 77)
    private val grid = AABB(-3.0, 120.0, 75.0, 0.0, 125.0, 80.0)
    private val labelAt = Array(FRAMES) { Vec3.atCenterOf(BlockPos(-2, 120 + it % 5, 75 + it / 5)).add(-0.3, 0.1, 0.0) }
    private val label = Array(8) { n -> "§" + (if (n < 3) 'a' else if (n < 5) '6' else 'c') + n }
    private val active get() = Devices.arrowAlignOn && inP3()
    private val refresh = Runnable { if (active) refresh() }

    fun install() {
        on<TickEvent.Server> { if (active) mc.execute(refresh) }
        on<EntityEvent.SetData> {
            val frame = entity as? ItemFrame ?: return@on
            if (!cached || !active) return@on
            val i = slot(frame.blockPosition()).takeIf { it >= 0 } ?: return@on
            frames[i] = frame
            val now = if (frame.item.item == Items.ARROW) frame.rotation else -1
            val was = serverRot[i]
            pending[i] = if (was >= 0 && now >= 0) maxOf(0, pending[i] - (now - was + 8) % 8) else 0
            serverRot[i] = now; solve()
        }
        on<EntityInteractEvent> {
            val frame = entity as? ItemFrame ?: return@on
            if (frame.item.item != Items.ARROW || !inP3()) return@on
            val i = slot(frame.blockPosition()).takeIf { it >= 0 } ?: return@on
            val rot = currentFrameRotations
            if (rot != null && rot[i] == -1) return@on
            if (targetSolution != null && clicksRemaining[i] == 0 && Devices.alignBlockWrong && !(Devices.preventKey.isDown() xor Devices.invertKey)) return@on cancel()
            recentClickTimestamps[i] = System.currentTimeMillis()
            if (rot != null) { pending[i]++; solve() }
        }
        on<RenderExtractEvent> {
            if (framesToClick == 0 || !active) return@on
            for (i in 0 until FRAMES) clicksRemaining[i].let { if (it != 0) drawText(label[it], labelAt[i], 1f, false) }
        }
    }

    fun forget() {
        cached = false; frames.fill(null); serverRot.fill(-1); pending.fill(0); clicksRemaining.fill(0)
        framesToClick = 0; currentFrameRotations = null; targetSolution = null
    }

    private fun refresh() {
        val player = mc.player ?: return
        if (player.blockPosition().distSqr(deviceCenter) > 200) { if (cached || currentFrameRotations != null) forget(); return }
        if (cached && frames.none { it != null && it.isRemoved }) return
        frames.fill(null); serverRot.fill(-1); pending.fill(0)
        mc.level?.getEntitiesOfClass(ItemFrame::class.java, grid)?.forEach { e ->
            val i = slot(e.blockPosition())
            if (i >= 0 && frames[i] == null) { frames[i] = e; if (e.item.item == Items.ARROW) serverRot[i] = e.rotation }
        }
        cached = frames.any { it != null }; solve()
    }

    private fun solve() {
        clicksRemaining.fill(0); framesToClick = 0
        val anyArrow = serverRot.any { it >= 0 }
        for (i in 0 until FRAMES) rotations[i] = if (!anyArrow || serverRot[i] < 0) -1 else (serverRot[i] + pending[i]) % 8
        currentFrameRotations = rotations; targetSolution = null
        for (sol in SOLUTIONS) {
            if ((0 until FRAMES).any { (sol[it] == -1 || rotations[it] == -1) && sol[it] != rotations[it] }) continue
            targetSolution = sol
            for (i in 0 until FRAMES) ((8 - rotations[i] + sol[i]) % 8).takeIf { it != 0 }?.let { framesToClick++; clicksRemaining[i] = it }
            break
        }
    }

    private fun slot(p: BlockPos): Int {
        val row = p.y - 120; val col = p.z - 75
        return if (p.x != -2 || row !in 0..4 || col !in 0..4) -1 else row + col * 5
    }

    private val SOLUTIONS = arrayOf(
        intArrayOf(7, 7, -1, -1, -1, 1, -1, -1, -1, -1, 1, 3, 3, 3, 3, -1, -1, -1, -1, 1, -1, -1, -1, 7, 1),
        intArrayOf(-1, -1, 7, 7, 5, -1, 7, 1, -1, 5, -1, -1, -1, -1, -1, -1, 7, 5, -1, 1, -1, -1, 7, 7, 1),
        intArrayOf(7, 7, -1, -1, -1, 1, -1, -1, -1, -1, 1, 3, -1, 7, 5, -1, -1, -1, -1, 5, -1, -1, -1, 3, 3),
        intArrayOf(5, 3, 3, 3, -1, 5, -1, -1, -1, -1, 7, 7, -1, -1, -1, 1, -1, -1, -1, -1, 1, 3, 3, 3, -1),
        intArrayOf(5, 3, 3, 3, 3, 5, -1, -1, -1, 1, 7, 7, -1, -1, 1, -1, -1, -1, -1, 1, -1, 7, 7, 7, 1),
        intArrayOf(7, 7, 7, 7, -1, 1, -1, -1, -1, -1, 1, 3, 3, 3, 3, -1, -1, -1, -1, 1, -1, 7, 7, 7, 1),
        intArrayOf(-1, -1, -1, -1, -1, 1, -1, 1, -1, 1, 1, -1, 1, -1, 1, 1, -1, 1, -1, 1, -1, -1, -1, -1, -1),
        intArrayOf(-1, -1, -1, -1, -1, 1, 3, 3, 3, 3, -1, -1, -1, -1, 1, 7, 7, 7, 7, 1, -1, -1, -1, -1, -1),
        intArrayOf(-1, -1, -1, -1, -1, -1, 1, -1, 1, -1, 7, 1, 7, 1, 3, 1, -1, 1, -1, 1, -1, -1, -1, -1, -1),
    )
}
