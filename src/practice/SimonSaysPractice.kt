package com.engineerclient.practice

import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.mixin.MinecraftAccessor
import com.engineerclient.devices.DevSimonSays
import com.engineerclient.devices.Devices
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.BlockInteractEvent
import com.adm.events.BlockUpdateEvent
import com.adm.events.LevelEvent
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Colors
import com.adm.utils.playSoundSettings
import com.adm.utils.render.BoxStyle
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import com.adm.events.core.SubscribeWhile
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import java.util.Locale

// F7 Simon Says practice summoned by keybind. Purely visual: no world block set even client-side; blocks drawn (Placement.blocks), aim raycast in [afterPick], clicks cancelled before anything sent.
// Layout: 4x4 obsidian grid in black wool wall, start button on wool left of grid; placed relative to healer spot (108,120,94 facing +x), rotated to face you. ADM solver only works on real device -> [solver] redraws it.
// Plays via [SimonSaysDevice] (same as P3 Sim): start button via ~50ms limiter; lights 1/8t; buttons back 10t after last light tick (after skip: first show's timer);
// pressed button down 3t; next round 6t after last correct press; round 4 = done (Hypixel Oct 2026 removed r5). Wrong press -> instant restart w/ same start presses.
object SimonSaysPractice {

    // ADM SS click sounds; used here and on real device in P3.
    private val CORRECT_SOUND = Triple("entity.experience_orb.pickup", 1f, 1f)
    private val WRONG_SOUND = Triple("entity.blaze.hurt", 1f, 1f)

    // Healer feet spot on real device, facing +x.
    private const val AX = 108; private const val AY = 120; private const val AZ = 94
    private val START = BlockPos(110, 121, 91)
    // Inf mode button, below start.
    private val EXTRA get() = BlockPos(110, 120, 91)
    // Start-on-round n (3,4) buttons above start.
    private fun fromButton(n: Int) = BlockPos(110, 119 + n, 91)
    // Row from the top (y 123 down), column from z 92.
    private fun buttonAt(cell: Int) = BlockPos(110, 123 - cell / 4, 92 + cell % 4)
    private fun lampAt(cell: Int) = BlockPos(111, 123 - cell / 4, 92 + cell % 4)

    // (skip, r3, r4) clicking s: fastest healers' medians from ADR runs.
    private val TOP_ROUNDS = doubleArrayOf(1.10, 0.80, 1.05)

    private val FIRST = Colors.MINECRAFT_GREEN.withAlpha(0.5f)
    private val SECOND = Colors.MINECRAFT_GOLD.withAlpha(0.5f)
    private val THIRD = Colors.MINECRAFT_RED.withAlpha(0.5f)

    private val BUTTON: BlockState by lazy { BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, "minecraft:stone_button[face=wall,facing=west,powered=false]", false).blockState() }

    private class Placement(val level: ClientLevel, val origin: BlockPos, val forward: Direction, val eye: Vec3) {
        val right: Direction = forward.clockWise
        // The real device faces -x; turned to face you.
        val rotation: Rotation = when (forward) {
            Direction.SOUTH -> Rotation.CLOCKWISE_90
            Direction.WEST -> Rotation.CLOCKWISE_180
            Direction.NORTH -> Rotation.COUNTERCLOCKWISE_90
            else -> Rotation.NONE
        }
        fun at(dx: Int, dy: Int, dz: Int): BlockPos =
            origin.offset(forward.stepX * dx + right.stepX * dz, dy, forward.stepZ * dx + right.stepZ * dz)
        fun at(real: BlockPos) = at(real.x - AX, real.y - AY, real.z - AZ)
        val blocks = LinkedHashMap<BlockPos, BlockState>()
        // In no world's list: only for drawing them.
        val signs = LinkedHashMap<BlockPos, net.minecraft.world.level.block.entity.SignBlockEntity>()
        val lightPos: BlockPos = origin.above()
        val biome: net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> = level.getBiome(origin)
        val mesh = DeviceMesh()
        // Bumped on any block change: the mesh is rebuilt from it.
        var version = 0
        // For a cheap miss before raycasting each one.
        var bounds: AABB? = null
        fun setWorld(pos: BlockPos, state: BlockState) {
            version++
            if (state.isAir) { blocks.remove(pos); return }
            blocks[pos.immutable()] = state.rotate(rotation)
            val b = AABB(pos)
            bounds = bounds?.minmax(b) ?: b
        }
        fun set(real: BlockPos, state: BlockState) = setWorld(at(real), state)
        fun box(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): AABB {
            fun wx(x: Double, z: Double) = origin.x + 0.5 + forward.stepX * (x - AX - 0.5) + right.stepX * (z - AZ - 0.5)
            fun wz(x: Double, z: Double) = origin.z + 0.5 + forward.stepZ * (x - AX - 0.5) + right.stepZ * (z - AZ - 0.5)
            val y = origin.y - AY
            return AABB(wx(x0, z0), y0 + y, wz(x0, z0), wx(x1, z1), y1 + y, wz(x1, z1))
        }
    }

    private var placed: Placement? = null

    val practicing: Boolean get() = placed != null

    private fun summonOrRemove() {
        if (placed != null) { remove(); EngineerClient.msg("§7SS Practice: removed."); return }
        val player = mc.player ?: return
        val level = mc.level ?: return
        val p = Placement(level, player.blockPosition(), player.direction, player.getEyePosition(1f))
        EngineerClient.safely("ss practice summon") {
            // Grid x111 y120-123 z92-95 in black wool ring.
            for (y in 119..124) for (z in 91..96) {
                val grid = y in 120..123 && z in 92..95
                p.set(BlockPos(111, y, z), if (grid) Blocks.OBSIDIAN.defaultBlockState() else Blocks.WOOL.black().defaultBlockState())
            }
            p.set(START, BUTTON)
            p.set(EXTRA, BUTTON)
            for (n in 3..4) p.set(fromButton(n), BUTTON)
            sign(p, EXTRA, "Inf", "")
            sign(p, START, "Start", "3x for the skip")
            for (n in 3..4) sign(p, fromButton(n), "Start on r$n", "on repeat")
            for (level in -1..2) {
                p.set(rngButton(level), BUTTON)
                val (a, b) = when (level) { -1 -> "Harder" to "spread out"; 0 -> "Normal RNG" to "random"; 1 -> "Easier" to "tighter"; else -> "Easiest" to "tightest" }
                sign(p, rngButton(level), a, b, Direction.SOUTH)
            }        }
        placed = p
        turned = 0
        gridCells = (0 until 16).map { p.at(buttonAt(it)) }.toSet()
        reset()
        markMode(0)
        markRng()
        EngineerClient.msg("§7SS Practice: summoned. Press the start button §8(left of the grid)§7 to begin, 3 times for the skip. The others are signed. The keybind again takes it away.")
    }

    private const val STORM_DEAD = "[BOSS] Storm: I should have known that I stood no chance."
    private const val GOLDOR_START = "[BOSS] Goldor: Who dares trespass into my domain?"

    private fun remove() {
        placed ?: return
        placed = null
        hit = null
        reset()
    }

    private class Job(val at: Long, val gen: Int, val run: () -> Unit)

    private var tick = 0L
    private var gen = 0
    private val jobs = ArrayList<Job>()
    private fun after(ticks: Int, run: () -> Unit) { jobs += Job(tick + ticks, gen, run) }

    private val device = SimonSaysDevice(object : SimonSaysDevice.Io {
        override fun newSequence() = drawSequence()
        override fun lamp(cell: Int, on: Boolean) {
            light(cell, on)
            if (on && firstLight == 0L) firstLight = tick
        }
        override fun button(cell: Int, up: Boolean, pressed: Boolean) = setButton(cell, up, pressed)
        override fun lampTick(j: Int) = showTick(j)
        override fun opened(round: Int) {
            roundUp = tick
            roundClicks.clear(); lastClickMs = System.currentTimeMillis()
            if (accepted.isNotEmpty()) lastStart = accepted.toList()
        }
        override fun completed(by: String) = onDone()
    })
    private const val YOU = "you"

    // Show Speed: lamp j at 8j/speed rounded from show start (not per gap) so avg pace right; buttons still 10t after last lamp.
    private fun showTick(j: Int) = if (Devices.instantShow) 0 else Math.round(8 * j / Devices.showSpeed).toInt()

    private val rng = java.util.Random()
    private val buttonUp = BooleanArray(16)
    private val downUntil = LongArray(16)
    private var firstLight = 0L
    private var roundUp = 0L
    private val rounds = ArrayList<Double>()
    private val splits = ArrayList<List<Double>>()
    private val roundClicks = ArrayList<Double>()
    private var lastClickMs = 0L
    // Ticks Show Speed saved; added back so times read as 1x.
    private var shownFaster = 0L
    private var fails = 0

    private var running = false
    private var runStart = 0L
    private val accepted = ArrayList<Long>()

    private fun reset() {
        stopInf()
        fromRound = 0
        gen++
        jobs.clear()
        device.clear()
        running = false
        placed?.let { p -> for (c in 0 until 16) { p.set(lampAt(c), Blocks.OBSIDIAN.defaultBlockState()); setButton(c, false) } }
    }

    private fun beginRun() {
        running = true; runStart = tick
        accepted.clear()
        firstLight = 0L; shownFaster = 0L; rounds.clear(); splits.clear(); fails = 0
    }

    private fun setButton(cell: Int, up: Boolean, pressed: Boolean = false) {
        val p = placed ?: return
        buttonUp[cell] = up
        p.set(buttonAt(cell), if (up) BUTTON.setValue(ButtonBlock.POWERED, pressed) else Blocks.AIR.defaultBlockState())
    }

    private fun light(cell: Int, on: Boolean) {
        placed?.set(lampAt(cell), if (on) Blocks.SEA_LANTERN.defaultBlockState() else Blocks.OBSIDIAN.defaultBlockState())
    }

    // FINAL_ROUND distinct cells. Normal: any order; else weight by cell distance from previous: Easier e^-d, Easiest e^-2d, Harder e^d.
    private fun drawSequence(): IntArray {
        if (rngLevel == 0) {
            val cells = (0 until 16).shuffled(rng)
            return IntArray(FINAL_ROUND) { cells[it] }
        }
        val k = when (rngLevel) { -1 -> -1.0; 1 -> 1.0; else -> 2.0 }
        val out = ArrayList<Int>()
        out += rng.nextInt(16)
        while (out.size < FINAL_ROUND) {
            val last = out.last()
            val left = (0 until 16).filter { it !in out }
            val w = left.map { c -> Math.exp(-k * Math.hypot((c / 4 - last / 4).toDouble(), (c % 4 - last % 4).toDouble())) }
            var r = rng.nextDouble() * w.sum()
            var pick = left.last()
            for (i in left.indices) { r -= w[i]; if (r <= 0) { pick = left[i]; break } }
            out += pick
        }
        return out.toIntArray()
    }

    // -1 Harder, 0 Normal, 1 Easier, 2 Easiest; persists across runs.
    private var rngLevel = 0

    private fun rngButton(level: Int) = BlockPos(110, 121 + level, 96)

    private val fullBlock: Boolean get() = Devices.fullBlockHitboxes
    private var gridCells: Set<BlockPos> = emptySet()

    // Hypixel's Oct 2026 update removed round 5.
    private const val FINAL_ROUND = SimonSaysDevice.MAX_ROUNDS

    private fun solverBox(p: Placement, lamp: BlockPos): AABB =
        if (fullBlock) p.box(lamp.x - 0.15, lamp.y + 0.0, lamp.z + 0.0, lamp.x + 0.05, lamp.y + 1.0, lamp.z + 1.0)
        else p.box(lamp.x - 0.15, lamp.y + 0.37, lamp.z + 0.3, lamp.x + 0.05, lamp.y + 0.63, lamp.z + 0.7)

    // With Full Block a grid button's hitbox is the whole face (16x16) at a button's depth (2 px, 1 pressed).
    private fun shapeOf(pos: BlockPos, state: BlockState): net.minecraft.world.phys.shapes.VoxelShape =
        fullBlockShape(state, pos) ?: state.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, pos)

    private fun fullBlockShape(state: BlockState, pos: BlockPos): net.minecraft.world.phys.shapes.VoxelShape? {
        if (!fullBlock || state.block !is ButtonBlock || pos !in gridCells) return null
        val d = if (state.getValue(ButtonBlock.POWERED)) 1.0 else 2.0
        return when (state.getValue(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction.WEST -> Block.box(16 - d, 0.0, 0.0, 16.0, 16.0, 16.0)
            Direction.EAST -> Block.box(0.0, 0.0, 0.0, d, 16.0, 16.0)
            Direction.NORTH -> Block.box(0.0, 0.0, 16 - d, 16.0, 16.0, 16.0)
            else -> Block.box(0.0, 0.0, 0.0, 16.0, 16.0, d)
        }
    }

    private fun markRng() {
        val p = placed ?: return
        for (level in -1..2) p.set(rngButton(level).east(), if (level == rngLevel) Blocks.WOOL.lightGray().defaultBlockState() else Blocks.WOOL.black().defaultBlockState())
    }

    private fun pressRng(level: Int) {
        val p = placed ?: return
        rngLevel = level
        markRng()
        click(p.at(rngButton(level)))
        playSoundSettings(CORRECT_SOUND)
        p.set(rngButton(level), BUTTON.setValue(ButtonBlock.POWERED, true))
        after(2) { placed?.set(rngButton(level), BUTTON) }
    }

    // Start presses (t from first) replayed on restart (grid left click / wrong press): last run's accepted, initially 3.
    private var lastStart: List<Long> = listOf(0L, 2L, 4L)

    private fun restart(sound: Boolean = true) {
        if (placed == null) return
        if (Inf.on) { startInf(); return }
        if (fromRound > 0) { startFrom(fromRound, sound); return }
        val presses = lastStart
        reset()
        beginRun()
        if (sound) playSoundSettings(CORRECT_SOUND)
        // As they got through last time: no limiter.
        for (t in presses) after(t.toInt()) {
            accepted += t
            device.start(YOU, 0.0, limit = false)
        }
    }

    // Inf mode: all buttons up, no lights, always 3 targets (green/gold/red like solver). Bags of all 16 (each once before repeats); new bag starts with FRESH non-highlighted. Object -> lazy init.
    private object Inf {
        const val SHOWN = 3
        const val FRESH = 6
        var on = false
        val queue = ArrayList<Int>()
        val bag = ArrayDeque<Int>()
        var lastPressed = -1
        var lastMs = 0L
        val gaps = ArrayList<Long>()
    }

    private fun startInf() {
        placed ?: return
        reset()
        markMode(1)
        Inf.on = true
        Inf.queue.clear(); Inf.bag.clear(); Inf.gaps.clear(); Inf.lastPressed = -1; Inf.lastMs = 0L
        while (Inf.queue.size < Inf.SHOWN) Inf.queue += infPick()
        for (c in 0 until 16) setButton(c, true)
        playSoundSettings(CORRECT_SOUND)
    }

    private fun stopInf() {
        if (!Inf.on) return
        Inf.on = false
        if (Inf.gaps.isEmpty()) return
        val avg = Inf.gaps.average() / 1000.0
        EngineerClient.msg("§7Inf SS: §f${Inf.gaps.size + 1}§7 presses §8· §f${String.format(Locale.ROOT, "%.3f", avg)}s§7 between")
    }

    private fun infPick(): Int {
        if (Inf.bag.isEmpty()) {
            val fresh = (0 until 16).filter { it !in Inf.queue && it != Inf.lastPressed }.shuffled(rng).take(Inf.FRESH)
            Inf.bag += fresh
            Inf.bag += (0 until 16).filter { it !in fresh }.shuffled(rng)
        }
        return Inf.bag.removeFirst()
    }

    private fun infPress(cell: Int) {
        if (cell != Inf.queue.firstOrNull()) { playSoundSettings(WRONG_SOUND); return }
        playSoundSettings(CORRECT_SOUND)
        val now = System.currentTimeMillis()
        if (Inf.lastMs != 0L) Inf.gaps += now - Inf.lastMs
        Inf.lastMs = now
        Inf.lastPressed = cell
        Inf.queue.removeAt(0)
        Inf.queue += infPick()
    }

    private fun markMode(mode: Int) {
        val p = placed ?: return
        val grey = Blocks.WOOL.lightGray().defaultBlockState(); val black = Blocks.WOOL.black().defaultBlockState()
        p.set(START.east(), if (mode == 0) grey else black)
        p.set(EXTRA.east(), if (mode == 1) grey else black)
        for (n in 3..4) p.set(fromButton(n).east(), if (mode == n) grey else black)
    }

    private fun sign(p: Placement, button: BlockPos, line1: String, line2: String, side: Direction = Direction.NORTH) {
        val real = button.east().relative(side)
        p.set(real, Blocks.OAK_WALL_SIGN.defaultBlockState().setValue(net.minecraft.world.level.block.WallSignBlock.FACING, side))
        val pos = p.at(real)
        val be = net.minecraft.world.level.block.entity.SignBlockEntity(pos, p.blocks[pos] ?: return)
        // The renderer skips a block entity without a level, but it isn't added to it.
        be.setLevel(p.level)
        p.signs[pos] = be
        be.setText(net.minecraft.world.level.block.entity.SignText.EMPTY.asMutable()
            .setLine(1, net.minecraft.network.chat.Component.literal(line1))
            .setLine(2, net.minecraft.network.chat.Component.literal(line2)).asImmutable(), net.minecraft.world.level.block.entity.SignTextSlot.FRONT)
    }

    // Start-on-round mode: rounds fromRound..4 repeated, new sequence each; round n shows first n lights; next run 6t after last press (wrong: instant). 0 = off.
    private var fromRound = 0

    private fun startFrom(n: Int, sound: Boolean = true) {
        reset()
        fromRound = n
        markMode(n)
        if (sound) playSoundSettings(CORRECT_SOUND)
        after(6) { fromRun() }
    }

    private fun fromRun() {
        device.clear()
        firstLight = 0L; shownFaster = 0L; rounds.clear(); splits.clear(); fails = 0
        device.showRound(fromRound)
    }

    private fun fromDone() {
        for (i in rounds.indices) {
            val r = fromRound + i
            val t = rounds[i]
            val top = topFor(r) ?: continue
            val c = if (t <= top) "§a" else if (t <= top + 0.3) "§e" else "§c"
            val presses = splits.getOrNull(i).orEmpty()
            EngineerClient.msg("§8 r$r   $c${fmt(t)}§8/${fmt(top)} §8| " + presses.withIndex().joinToString(" §8› ") { (j, x) -> pressColour(false, j, x) + fmt(x) })
        }
        if (rounds.size > 1) EngineerClient.msg("§7 r$fromRound-r$FINAL_ROUND clicking: §f${fmt(rounds.sum())}s")
    }

    private fun pressFrom(n: Int) {
        val p = placed ?: return
        startFrom(n)
        // After the reset in startFrom, so it doesn't cancel the button coming back up.
        click(p.at(fromButton(n)))
        p.set(fromButton(n), BUTTON.setValue(ButtonBlock.POWERED, true))
        after(2) { placed?.set(fromButton(n), BUTTON) }
    }

    private fun pressExtra() {
        val p = placed ?: return
        startInf()
        // After the reset in startInf, so it doesn't cancel the button coming back up.
        click(p.at(EXTRA))
        p.set(EXTRA, BUTTON.setValue(ButtonBlock.POWERED, true))
        after(2) { placed?.set(EXTRA, BUTTON) }
    }

    private fun pressStart() {
        val p = placed ?: return
        if (Inf.on || fromRound > 0 || device.done) reset()
        if (!running) beginRun()
        val r = device.start(YOU, System.nanoTime() / 1e6)
        if (r == SimonSaysDevice.Start.STARTED || r == SimonSaysDevice.Start.RESET) accepted += tick - runStart
        // After the reset above, so it doesn't cancel the button coming back up.
        markMode(0)
        click(p.at(START))
        playSoundSettings(CORRECT_SOUND)
        p.set(START, BUTTON.setValue(ButtonBlock.POWERED, true))
        after(2) { placed?.set(START, BUTTON) }
    }

    private fun trigger() {
        val p = placed ?: return
        if (mc.gui.screen() != null) return
        val pos = target() ?: return
        val cell = (0 until 16).firstOrNull { p.at(buttonAt(it)) == pos } ?: return
        if (Inf.on) {
            if (!buttonUp[cell] || downUntil[cell] > tick || cell != Inf.queue.firstOrNull()) return
        } else if (!device.pressable(cell) || cell != device.due()) return
        press(cell)
        mc.player?.let { it.swing(InteractionHand.MAIN_HAND, it.mainHandItem.interactAnimation, false) }
    }

    private fun press(cell: Int) {
        val p = placed ?: return
        if (Inf.on) {
            if (!buttonUp[cell] || downUntil[cell] > tick) return
            click(p.at(buttonAt(cell)))
            setButton(cell, true, pressed = true)
            downUntil[cell] = tick + 3
            after(3) { if (buttonUp[cell]) setButton(cell, true) }
            infPress(cell)
            return
        }
        val r = device.press(cell, YOU)
        if (r == SimonSaysDevice.Press.NONE) return
        click(p.at(buttonAt(cell)))
        when (r) {
            SimonSaysDevice.Press.RIGHT, SimonSaysDevice.Press.ROUND -> {
                playSoundSettings(CORRECT_SOUND)
                val now = System.currentTimeMillis()
                roundClicks += (now - lastClickMs) / 1000.0; lastClickMs = now
                if (r == SimonSaysDevice.Press.RIGHT) return
                val n = device.round
                rounds += (tick + 6 - roundUp) / 20.0
                splits += roundClicks.toList()
                shownFaster += 8 * n - showTick(n)
            }
            SimonSaysDevice.Press.WRONG -> {
                playSoundSettings(WRONG_SOUND)
                fails++
                val f = fails
                restart(sound = false)
                fails = f
            }
            else -> {}
        }
    }

    private fun onDone() {
        if (fromRound > 0) {
            fromDone()
            fromRun()
            return
        }
        running = false
        if (firstLight == 0L) return
        val total = (tick + shownFaster - firstLight) / 20.0
        val speed = if (Devices.instantShow) " §8(instant, as at 1x)" else if (Devices.showSpeed != 1.0) " §8(${fmt(Devices.showSpeed).trimEnd('0').trimEnd('.')}x, as at 1x)" else ""
        report(total, rounds, splits, (if (fails > 0) " §c$fails wrong" else "") + speed)
    }

    private fun topFor(n: Int): Double? = TOP_ROUNDS.getOrNull(n - 2)

    private fun report(total: Double, rounds: List<Double>, splits: List<List<Double>>, suffix: String) {
        // First light -> done: green, dark green (< 12s death tick), yellow, red, dark red.
        val colour = when {
            total <= 11.6 -> "§a"
            total <= 11.95 -> "§2"
            total <= 12.6 -> "§e"
            total <= 13.5 -> "§c"
            else -> "§4"
        }
        EngineerClient.msg("§7SS took: $colour${fmt(total)}s$suffix")
        // Per round: clicking time vs top median, then presses (first from buttons up, rest from previous). First round past r1 came from a skip.
        for (i in rounds.indices) {
            val presses = splits.getOrNull(i).orEmpty()
            val skip = i == 0 && presses.size >= 2
            val name = if (skip) "skip" else "r${presses.size}"
            val top = topFor(presses.size)
            val c = if (top == null) "§f" else if (rounds[i] <= top) "§a" else if (rounds[i] <= top + 0.3) "§e" else "§c"
            val vs = if (top == null) "" else "§8/${fmt(top)}"
            EngineerClient.msg("§8 ${name.padEnd(4)} $c${fmt(rounds[i])}$vs §8| " + presses.withIndex().joinToString(" §8› ") { (j, t) -> pressColour(skip, j, t) + fmt(t) })
        }
    }

    // The skip round's presses stay grey: when its buttons come up is too random.
    private fun pressColour(skip: Boolean, index: Int, t: Double) = when {
        skip -> "§7"
        index == 0 -> if (t <= 0.10) "§a" else if (t <= 0.20) "§e" else "§c"
        else -> if (t <= 0.25) "§2" else if (t <= 0.35) "§e" else "§c"
    }

    private fun fmt(v: Double) = String.format(Locale.ROOT, "%.2f", v)

    private fun click(pos: BlockPos) {
        val p = placed
        val w = if (p == null) Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) else view(p, 1f).toWorld(Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5))
        mc.level?.playLocalSound(w.x, w.y, w.z, SoundEvents.STONE_BUTTON_CLICK_ON, SoundSource.BLOCKS, 0.3f, 0.6f, false)
    }

    // Kept as summoned; drawn s x about eye, k quarter turns CW, moved to [eye] (Follow You: current eye, k=2 once turned around). Looks same from eye at any size.
    private class View(val p: Placement, val eye: Vec3, val k: Int, val s: Double) {
        private fun turn(x: Double, z: Double, steps: Int): Pair<Double, Double> {
            var a = x; var b = z
            repeat(steps) { val t = a; a = -b; b = t }
            return a to b
        }
        fun toWorld(v: Vec3): Vec3 {
            val (x, z) = turn(v.x - p.eye.x, v.z - p.eye.z, k)
            return Vec3(eye.x + x * s, eye.y + (v.y - p.eye.y) * s, eye.z + z * s)
        }
        fun toDevice(v: Vec3): Vec3 {
            val (x, z) = turn(v.x - eye.x, v.z - eye.z, (4 - k) % 4)
            return Vec3(p.eye.x + x / s, p.eye.y + (v.y - eye.y) / s, p.eye.z + z / s)
        }
        fun dirToDevice(v: Vec3): Vec3 { val (x, z) = turn(v.x, v.z, (4 - k) % 4); return Vec3(x, v.y, z) }
        fun box(b: AABB) = AABB(toWorld(Vec3(b.minX, b.minY, b.minZ)), toWorld(Vec3(b.maxX, b.maxY, b.maxZ)))
        val lightPos: BlockPos get() = BlockPos.containing(eye)
    }

    // First person passes camera as eye (exact draw origin, sneak incl.).
    private fun view(p: Placement, partialTicks: Float, eye: Vec3? = null): View {
        val player = mc.player
        if (!Devices.followYou || player == null) return View(p, p.eye, 0, Devices.practiceSize)
        // Only flips behind you past TURN_AROUND (>90) so looking along its side doesn't flap.
        val facing = Direction.from2DDataValue(p.forward.get2DDataValue() + turned)
        if (Math.abs(net.minecraft.util.Mth.wrapDegrees(player.yRot - facing.toYRot())) > TURN_AROUND) turned = (turned + 2) % 4
        return View(p, eye ?: player.getEyePosition(partialTicks), turned, Devices.practiceSize)
    }

    private var turned = 0
    private val solverLayer = OverlayLayer(OverlayOwner.SS_PRACTICE, "solver")
    private const val TURN_AROUND = 100.0

    // Lit from where it was summoned, so one summoned into a wall or the ground isn't drawn dark.
    private class DeviceBlock : net.minecraft.client.renderer.block.MovingBlockRenderState() {
        var lightPos: BlockPos = BlockPos.ZERO
        override fun getBrightness(layer: net.minecraft.world.level.LightLayer, pos: BlockPos): Int =
            lightEngine.getLayerListener(layer).getLightValue(lightPos)
        override fun getRawBrightness(pos: BlockPos, darkening: Int): Int = lightEngine.getRawBrightness(lightPos, darkening)
    }

    // One layer's quads in device space around the summon eye; written out under one pose per frame.
    private class Part(val type: net.minecraft.client.renderer.rendertype.RenderType) : net.minecraft.client.renderer.SubmitNodeCollector.CustomGeometryRenderer {
        // x y z u v per vertex
        val floats = it.unimi.dsi.fastutil.floats.FloatArrayList()
        // colour, light, overlay, face per vertex
        val ints = it.unimi.dsi.fastutil.ints.IntArrayList()
        private val normals = Array(6) { org.joml.Vector3f() }
        private val at = org.joml.Vector3f()
        fun clear() { floats.clear(); ints.clear() }
        override fun render(pose: com.mojang.blaze3d.vertex.PoseStack.Pose, buffer: com.mojang.blaze3d.vertex.VertexConsumer) {
            for (d in FACES) pose.transformNormal(d.unitVec3f, normals[d.ordinal])
            val m = pose.pose(); val f = floats.elements(); val i = ints.elements()
            for (v in 0 until ints.size / 4) {
                val a = v * 5; val b = v * 4
                m.transformPosition(f[a], f[a + 1], f[a + 2], at)
                val n = normals[i[b + 3]]
                buffer.addVertex(at.x, at.y, at.z, i[b], f[a + 3], f[a + 4], i[b + 2], i[b + 1], n.x, n.y, n.z)
            }
        }
    }

    // Built on a block change, a light change at the light spot, AO toggle or resource reload; a frame only submits it.
    private class DeviceMesh {
        val parts = net.minecraft.client.renderer.chunk.ChunkSectionLayer.entries.map {
            Part(when (it) {
                net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT -> net.minecraft.client.renderer.rendertype.RenderTypes.cutoutMovingBlock()
                net.minecraft.client.renderer.chunk.ChunkSectionLayer.TRANSLUCENT -> net.minecraft.client.renderer.rendertype.RenderTypes.translucentMovingBlock()
                else -> net.minecraft.client.renderer.rendertype.RenderTypes.solidMovingBlock()
            })
        }
        val signs = ArrayList<Pair<BlockPos, net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState>>()
        val lit = DeviceBlock()
        var version = -1
        var light = -1L
        var ao = false
        var models: Any? = null
        var cardinal: Any? = null
        var sampledTick = -1L
        var sampledAt: BlockPos? = null
        var sampled = 0L
    }

    private val FACES = Direction.entries.toTypedArray()

    // Sky, block and sign light at the light spot, sampled once a tick (or when it moves to another block).
    private fun lightKey(p: Placement, pos: BlockPos): Long {
        val m = p.mesh
        if (m.sampledTick == tick && m.sampledAt == pos) return m.sampled
        val e = p.level.lightEngine
        val sky = e.getLayerListener(net.minecraft.world.level.LightLayer.SKY).getLightValue(pos)
        val block = e.getLayerListener(net.minecraft.world.level.LightLayer.BLOCK).getLightValue(pos)
        val signs = net.minecraft.util.LightCoordsUtil.getLightCoords(p.level, pos)
        m.sampledTick = tick; m.sampledAt = pos.immutable()
        m.sampled = (signs.toLong() shl 8) or (sky.toLong() shl 4) or block.toLong()
        return m.sampled
    }

    private fun ensureMesh(p: Placement, lightPos: BlockPos) {
        val m = p.mesh
        val light = lightKey(p, lightPos)
        val ao = mc.options.ambientOcclusion().get()
        val models = mc.modelManager.blockStateModelSet
        val cardinal = p.level.cardinalLighting()
        if (m.version == p.version && m.light == light && m.ao == ao && m.models === models && m.cardinal === cardinal) return
        m.version = p.version; m.light = light; m.ao = ao; m.models = models; m.cardinal = cardinal
        for (part in m.parts) part.clear()
        val s = m.lit
        s.lightPos = lightPos.immutable(); s.biome = p.biome; s.cardinalLighting = cardinal; s.lightEngine = p.level.lightEngine
        val renderer = net.minecraft.client.renderer.block.ModelBlockRenderer(ao, false, mc.blockColors)
        val out = net.minecraft.client.renderer.block.BlockQuadOutput { x, y, z, quad, q ->
            val part = m.parts[quad.materialInfo().layer().ordinal]
            val emission = quad.materialInfo().lightEmission()
            for (i in 0 until 4) {
                val v = quad.position(i); val uv = quad.packedUV(i)
                part.floats.add(v.x() + x); part.floats.add(v.y() + y); part.floats.add(v.z() + z)
                part.floats.add(net.minecraft.client.model.geom.builders.UVPair.unpackU(uv)); part.floats.add(net.minecraft.client.model.geom.builders.UVPair.unpackV(uv))
                part.ints.add(q.getColor(i)); part.ints.add(q.getLightCoordsWithEmission(i, emission)); part.ints.add(q.overlayCoords()); part.ints.add(quad.direction().ordinal)
            }
        }
        for ((pos, state) in p.blocks) {
            if (pos in p.signs) continue
            s.blockState = state; s.blockPos = pos; s.randomSeedPos = pos
            renderer.tesselateBlock(out, (pos.x - p.eye.x).toFloat(), (pos.y - p.eye.y).toFloat(), (pos.z - p.eye.z).toFloat(),
                s, pos, state, models.get(state), state.getSeed(pos))
        }
        m.signs.clear()
        val dispatcher = mc.blockEntityRenderDispatcher
        for ((pos, be) in p.signs) {
            val st = dispatcher.tryExtractRenderState<net.minecraft.world.level.block.entity.SignBlockEntity, net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState>(be, 0f, null, false) ?: continue
            st.lightCoords = (light shr 8).toInt()
            m.signs += pos to st
        }
    }

    private fun draw(p: Placement, v: View, context: net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext) {
        val pose = context.poseStack()
        val out = context.submitNodeCollector()
        val cam = mc.gameRenderer.mainCamera().position()
        ensureMesh(p, if (Devices.followYou) v.lightPos else p.lightPos)
        push(pose, v, p.eye.x, p.eye.y, p.eye.z, cam)
        for (part in p.mesh.parts) if (part.ints.size > 0) out.submitCustomGeometry(pose, part.type, part)
        pose.popPose()
        val camera = context.levelState().cameraRenderState
        for ((pos, s) in p.mesh.signs) {
            push(pose, v, pos, cam)
            mc.blockEntityRenderDispatcher.submit(s, pose, out, camera)
            pose.popPose()
        }
        val target = target() ?: return
        val state = p.blocks[target] ?: return
        val width = mc.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth
        push(pose, v, target, cam)
        out.submitShapeOutline(pose, shapeOf(target, state), net.minecraft.client.renderer.rendertype.RenderTypes.linesTranslucent(), net.minecraft.util.ARGB.black(102), width, false)
        pose.popPose()
    }

    private val TURNS = Array(4) { org.joml.Matrix4f().rotateY(Math.toRadians(-90.0 * it).toFloat()) }

    private fun push(pose: com.mojang.blaze3d.vertex.PoseStack, v: View, pos: BlockPos, cam: Vec3) = push(pose, v, pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(), cam)

    // Device-space point (x, y, z) to its drawn place, turned and scaled with the view.
    private fun push(pose: com.mojang.blaze3d.vertex.PoseStack, v: View, x: Double, y: Double, z: Double, cam: Vec3) {
        var a = x - v.p.eye.x; var b = z - v.p.eye.z
        repeat(v.k) { val t = a; a = -b; b = t }
        pose.pushPose()
        pose.translate(v.eye.x + a * v.s - cam.x, v.eye.y + (y - v.p.eye.y) * v.s - cam.y, v.eye.z + b * v.s - cam.z)
        if (v.k != 0) pose.mulPose(TURNS[v.k])
        if (v.s != 1.0) pose.scale(v.s.toFloat(), v.s.toFloat(), v.s.toFloat())
    }

    private var hit: BlockHitResult? = null

    private fun target(): BlockPos? {
        val p = placed ?: return null
        return hit?.blockPos?.takeIf { it in p.blocks }
    }

    // After game pick (each frame+tick): raycast device within block reach. Hit beats world blocks + players, not nearer other entities; game pick then -> miss w/ no entity so nothing behind is outlined/acted on.
    @JvmStatic
    fun afterPick(partialTicks: Float) {
        hit = null
        val p = placed ?: return
        if (p.level !== mc.level) return
        val player = mc.player ?: return
        if (mc.cameraEntity !== player) return
        EngineerClient.safely("ss practice pick") {
            // As long as your reach in the device's frame, so it reaches as at 1x.
            val v = view(p, partialTicks)
            val worldEye = player.getEyePosition(partialTicks)
            val eye = v.toDevice(worldEye)
            val end = eye.add(v.dirToDevice(player.getViewVector(partialTicks)).scale(player.blockInteractionRange()))
            val bounds = p.bounds ?: return@safely
            if (!bounds.contains(eye) && bounds.clip(eye, end).isEmpty) return@safely
            var best: BlockHitResult? = null
            var bestD = Double.MAX_VALUE
            for ((pos, state) in p.blocks) {
                val r = shapeOf(pos, state).clip(eye, end, pos) ?: continue
                val d = r.location.distanceToSqr(eye)
                if (d < bestD) { bestD = d; best = r }
            }
            val b = best ?: return@safely
            val at = v.toWorld(b.location)
            val game = mc.hitResult
            if (game is net.minecraft.world.phys.EntityHitResult && game.entity !is net.minecraft.world.entity.player.Player && game.location.distanceToSqr(worldEye) < at.distanceToSqr(worldEye)) return@safely
            hit = b
            mc.hitResult = BlockHitResult.miss(at, b.direction, b.blockPos)
            mc.crosshairPickEntity = null
        }
    }

    // Real P3 SS right click: correct sound for start + solution's next button, wrong otherwise or if Block Wrong Clicks stopped it (never reached device -> untimed). Devices' Custom Click Sounds off to avoid double. Feeds [Real] timing.
    private fun realClick(pos: BlockPos, blocked: Boolean) {
        if (placed != null) return
        if (DungeonUtils.getF7Phase() != M7Phases.P3) return
        val isStart = pos == START
        if (!isStart && (pos.x != 110 || pos.y !in 120..123 || pos.z !in 92..95)) return
        val state = mc.level?.getBlockState(pos) ?: return
        if (state.block !is ButtonBlock || state.getValue(BlockStateProperties.POWERED)) return
        (Devices.settings["Custom Click Sounds"] as? BooleanSetting)?.let { if (it.value) it.value = false }
        if (blocked) { playSoundSettings(WRONG_SOUND); return }
        if (isStart) { playSoundSettings(CORRECT_SOUND); return }

        val order = DevSimonSays.clickInOrder
        val i = DevSimonSays.clickNeeded
        val right = order.getOrNull(i) == pos.east()
        playSoundSettings(if (right) CORRECT_SOUND else WRONG_SOUND)
        Real.press(right, last = right && i == order.size - 1, System.currentTimeMillis())
    }

    // Your presses are timed when you click; the device's lights and buttons when their block changes arrive.
    private object Real {
        var firstLight = 0L
        var roundUp = 0L
        var buttonsUp = false
        var lastPress = 0L
        var fails = 0
        val rounds = ArrayList<Double>()
        val splits = ArrayList<List<Double>>()
        val presses = ArrayList<Double>()

        fun reset() {
            firstLight = 0L; roundUp = 0L; buttonsUp = false; lastPress = 0L; fails = 0
            rounds.clear(); splits.clear(); presses.clear()
        }

        fun block(pos: BlockPos, old: BlockState, new: BlockState) {
            if (pos.y !in 120..123 || pos.z !in 92..95) return
            val now = System.currentTimeMillis()
            when (pos.x) {
                // One left over from over 30 s ago starts a new run.
                111 -> if (new.block == Blocks.SEA_LANTERN && old.block != Blocks.SEA_LANTERN && (firstLight == 0L || now - firstLight > 30_000)) { reset(); firstLight = now }
                110 -> when {
                    // Round buttons up: first press timed from here.
                    new.block is ButtonBlock && old.block !is ButtonBlock && !buttonsUp -> {
                        buttonsUp = true; roundUp = now; lastPress = now; presses.clear()
                    }
                    new.isAir && old.block is ButtonBlock -> buttonsUp = false
                }
            }
        }

        fun press(right: Boolean, last: Boolean, now: Long) {
            if (firstLight == 0L || roundUp == 0L) return
            if (!right) {
                fails++; rounds.clear(); splits.clear(); presses.clear()
                return
            }
            presses += (now - lastPress) / 1000.0; lastPress = now
            if (!last) return
            // A round's clicking ends 6 ticks after its last press, when the next one starts.
            rounds += (now - roundUp) / 1000.0 + 0.3
            splits += presses.toList()
            if (presses.size == FINAL_ROUND) {
                report((now + 300 - firstLight) / 1000.0, rounds, splits, suffix = (if (fails > 0) " §c$fails wrong" else "") + " §8(real)")
                reset()
            }
            presses.clear()
        }
    }

    @JvmStatic
    fun onUse(): Boolean {
        val pos = target() ?: return false
        val p = placed ?: return false
        val button = p.blocks[pos]?.block is ButtonBlock
        EngineerClient.safely("ss practice use") {
            val from = (3..4).firstOrNull { pos == p.at(fromButton(it)) }
            val rngPick = (-1..2).firstOrNull { pos == p.at(rngButton(it)) }
            if (pos == p.at(START)) pressStart()
            else if (rngPick != null) pressRng(rngPick)
            else if (pos == p.at(EXTRA)) pressExtra()
            else if (from != null) pressFrom(from)
            else (0 until 16).firstOrNull { p.at(buttonAt(it)) == pos }?.let { press(it) }
        }
        // Arm swings for buttons only (as game); nothing sent.
        if (button) mc.player?.let { it.swing(InteractionHand.MAIN_HAND, it.mainHandItem.interactAnimation, false) }
        (mc as MinecraftAccessor).`ec$setRightClickDelay`(4) // holding right click repeats like the game's own
        return true
    }

    @JvmStatic
    fun onAttack(): Boolean {
        val pos = target() ?: return false
        val p = placed ?: return false
        // Grid left click restarts w/ last run's start presses.
        if ((0 until 16).any { p.at(lampAt(it)) == pos || p.at(buttonAt(it)) == pos }) EngineerClient.safely("ss practice restart") { restart() }
        mc.player?.let { it.swing(InteractionHand.MAIN_HAND, it.mainHandItem.attackAnimation, false) }
        return true
    }

    @JvmStatic
    fun blocksContinueAttack(): Boolean = target() != null

    private var wasOn = false

    fun summonKey() {
        if (!Devices.ssPracticeOn) return
        if (!LeapNumbersSim.open()) summonOrRemove()
    }

    fun install() {
        on<TickEvent.End> {
            val on = Devices.ssPracticeOn
            if (wasOn && !on) remove()
            wasOn = on
            if (!on) return@on
            if (Devices.triggerBot) EngineerClient.safely("ss trigger bot") { trigger() }
            tick++
            if (jobs.isNotEmpty()) {
                val due = jobs.filter { it.at <= tick }
                jobs.removeAll(due.toSet())
                for (j in due) if (j.gen == gen) EngineerClient.safely("ss practice") { j.run() }
            }
            // After this tick's presses (yours between ticks, restart's above).
            EngineerClient.safely("ss practice device") { device.tick() }
        }
        on<RenderExtractEvent> {
            val p = placed ?: return@on
            if (p.level !== mc.level) return@on
            val v = view(p, mc.deltaTracker.getGameTimeDeltaPartialTick(false),
                mc.gameRenderer.mainCamera().position().takeIf { mc.options.cameraType.isFirstPerson })
            EngineerClient.safely("ss practice draw") { draw(p, v, context) }
            if (!Devices.simonSaysOn) return@on
            // retained solver boxes (World Overlays): content-keyed; with Follow You the device moves with the camera every frame, which
            // the volatile-streak rule draws on the per-frame path instead of re-uploading
            solverLayer.drawContent(this) { batch ->
                if (Inf.on) {
                    for ((i, cell) in Inf.queue.withIndex()) {
                        val lamp = lampAt(cell)
                        batch.styled(v.box(solverBox(p, lamp)), when (i) { 0 -> FIRST; 1 -> SECOND; else -> THIRD }, BoxStyle.FILLED_OUTLINE, true)
                    }
                } else {
                    val shown = device.shown
                    val next = device.next
                    for (i in next until shown.size) {
                        val colour = when (i) { next -> FIRST; next + 1 -> SECOND; else -> THIRD }
                        // ADM's box: grid face where button sits, real device frame.
                        val lamp = lampAt(shown[i])
                        batch.styled(v.box(solverBox(p, lamp)), colour, BoxStyle.FILLED_OUTLINE, true)
                    }
                }
            }
        }
        // priority -1 = after ADM's listener; also receives cancelled presses (this bus: ignoreCancelled=true would skip them) so Block Wrong Clicks presses still sound wrong.
        on<BlockInteractEvent>(priority = -1) { if (Devices.ssPracticeOn) EngineerClient.safely("ss real sounds") { realClick(pos, isCancelled) } }
        on<BlockUpdateEvent> {
            if (!Devices.ssPracticeOn || placed != null || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            EngineerClient.safely("ss real times") { Real.block(pos, old, updated) }
        }
        on<LevelEvent.Load> { Real.reset() }
        // Terminals countdown (Storm death; Goldor first line if missed) removes practice device.
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive
            val msg = it.chatText
            if (msg != STORM_DEAD && msg != GOLDOR_START) return@onReceive
            mc.execute { if (placed != null) EngineerClient.safely("ss practice countdown") { remove(); EngineerClient.msg("§7SS Practice: removed (terminals starting).") } }
        }
        on<LevelEvent.Unload> { placed = null; hit = null; gen++; jobs.clear(); device.clear(); running = false }
        SubscribeWhile.add(this, { Real.reset() }, { remove(); wasOn = false }) { Devices.ssPracticeOn }
    }
}
