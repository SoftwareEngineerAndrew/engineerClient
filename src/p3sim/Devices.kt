package com.engineerclient.p3sim

import com.engineerclient.practice.SimonSaysDevice
import net.minecraft.world.entity.EntityTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.level.block.RedstoneLampBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import kotlin.random.Random
import net.minecraft.world.level.block.Blocks as B

// P3's 4 devices server-side as Hypixel runs them: SS (S1), Lights (S2), Arrow Align (S3), target i4 (S4). Each completes its Station; a bot doing one just marks it done (blocks show done, as after a teammate).
class Devices(val phase: GoldorPhase) {
    val ss = SimonSays()
    val lights = Lights()
    val arrows = Arrows()
    val target = Target()

    fun start() { ss.place(); lights.place(); arrows.place(); target.place() }
    fun stop() { arrows.remove() }
    fun tick() { ss.tick(); target.tick() }

    private fun station(label: String) = phase.stations.first { it.kind == Station.Kind.DEVICE && it.label == label }

    // Bot (or later start) did label: show it done.
    fun shownDone(label: String) = when (label) {
        "SS" -> ss.clear()
        "Lights" -> lights.solve()
        "Arrows" -> arrows.solve()
        "Target" -> target.clear()
        else -> Unit
    }

    // Right click on block: true if a device took it.
    fun use(pos: BlockPos): Boolean = ss.use(pos) || lights.use(pos)

    // SS (S1): SimonSaysDevice (start button = start/reset toggle, uncancellable round tasks, 4 rounds, ~50 ms limiter per player) drawn in arena blocks.
    // Press reaches it after presser's sim ping; stays down 3t; next round 6t after round's last press. Wrong press: buttons gone 3t later, new pattern 26-34t after.
    inner class SimonSays {
        private val START = BlockPos(110, 121, 91)
        private fun buttonAt(cell: Int) = BlockPos(110, 123 - cell / 4, 92 + cell % 4)
        private fun lampAt(cell: Int) = BlockPos(111, 123 - cell / 4, 92 + cell % 4)
        private val BUTTON: BlockState get() = B.STONE_BUTTON.defaultBlockState().setValue(ButtonBlock.FACE, net.minecraft.world.level.block.state.properties.AttachFace.WALL).setValue(ButtonBlock.FACING, Direction.WEST)

        private val pressers = HashMap<String, net.minecraft.server.level.ServerPlayer?>()

        private val device = SimonSaysDevice(object : SimonSaysDevice.Io {
            override fun newSequence() = this@SimonSays.newSequence().toIntArray()
            override fun lamp(cell: Int, on: Boolean) = light(cell, on)
            override fun button(cell: Int, up: Boolean, pressed: Boolean) =
                Blocks.set(buttonAt(cell), if (up) BUTTON.setValue(ButtonBlock.POWERED, pressed) else B.AIR.defaultBlockState())
            override fun completed(by: String) {
                Sim.asPlayer(pressers[by]) { station("SS").complete(by) }
            }
        })

        private val done get() = station("SS").done

        fun place() {
            Blocks.set(START, BUTTON)
            clear()
        }

        fun clear() {
            device.clear()
            pressers.clear()
            for (c in 0 until 16) { light(c, false); Blocks.set(buttonAt(c), B.AIR.defaultBlockState()) }
        }

        fun tick() = device.tick()

        private fun light(cell: Int, on: Boolean) = Blocks.set(lampAt(cell), if (on) B.SEA_LANTERN.defaultBlockState() else B.OBSIDIAN.defaultBlockState())

        fun use(pos: BlockPos): Boolean {
            if (pos == START) {
                // Limiter uses server arrival: sent now, arrives a ping later.
                val ping = Fight.pingMs()
                val at = System.nanoTime() / 1e6 + ping
                Fight.afterMs(ping, "ss start") { pressStart(at) }
                return true
            }
            val cell = (0 until 16).firstOrNull { buttonAt(it) == pos } ?: return false
            Fight.afterPing("ss press") { press(cell) }
            return true
        }

        private fun pressStart(ms: Double) {
            Blocks.set(START, BUTTON.setValue(ButtonBlock.POWERED, true))
            Fight.later(2, "ss start up") { if (phase === Fight.phase) Blocks.set(START, BUTTON) }
            if (done || phase.section != 1) return
            val who = Sim.me
            pressers[who] = Sim.acting
            // Hypixel sends no button click. Reset plays entity.enderman.teleport (vol 8, pitch 0) at presser; in examined runs exactly on reset presses (1 per burst).
            if (device.start(who, ms) == SimonSaysDevice.Start.RESET) Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 8f, 0f)
        }

        // 4 cells, no repeats, new each time. SS Luck: best of 3000^|luck| draws (1 at 0, ~55 at 50%) by shortest lamp-to-lamp path (4 in a line at 100%); bad luck = longest (corner-to-corner at -100%).
        // Avg path 6.4 blocks at 0, 4.7 at 20%, 3.5 at 50%.
        private fun newSequence(): List<Int> {
            val luck = P3Sim.ssLuck
            val x = Math.pow(3000.0, Math.abs(luck))
            val n = (x.toInt() + if (Random.nextDouble() < x - x.toInt()) 1 else 0).coerceAtLeast(1)
            val draws = List(n) { (0 until 16).shuffled().take(4) }
            return if (luck > 0) draws.minBy { path(it) } else draws.maxBy { path(it) }
        }

        private fun path(s: List<Int>) = s.zipWithNext().sumOf { (a, b) -> Math.hypot((a % 4 - b % 4).toDouble(), (a / 4 - b / 4).toDouble()) }

        private fun press(cell: Int) {
            val who = Sim.me
            pressers[who] = Sim.acting
            val r = device.press(cell, who)
            if (r == SimonSaysDevice.Press.NONE) return
            // Each press: note_block.pling (vol 8, pitch 4.05 as sent) at presser; never a button click.
            Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f)
            if (r != SimonSaysDevice.Press.WRONG) return
            // New show 26t after buttons vanish (plain [a,b]), or 34t w/ stray lamp 4-8t (median 6) before [a,b] (round-1 show then round-2 w/ new pattern, as a skip shows).
            // Old buttons return stale 1-4t into each show (pressable, count nothing); a lamp lighting takes its own. SS Luck: quick one more often (always at 100%), bad luck the slow one.
            val plain = Random.nextDouble() < 0.5 + 0.5 * P3Sim.ssLuck
            val stale = { device.after(1 + Random.nextInt(4)) { device.buttonsBack() } }
            if (plain) device.after(3 + 26) { device.showRound(2); stale() }
            else {
                val gap = listOf(4, 5, 5, 6, 6, 6, 6, 7, 7, 8).random()
                device.after(3 + 34 - gap) { device.showRound(1); stale() }
                device.after(3 + 34) { device.showRound(2); stale() }
            }
        }
    }

    // Lights (S2): 20 levers x58-62 y133-136 z142 over lamps z143, all off at start. Lamp lit while any lever in its plus is on (OR, not toggle).
    // Levers flick any time (pre-done in Maxor); a click in S2 with all 20 lit completes it, even one turning a lever off. right = ADM's 6-lever solution from all off.
    inner class Lights {
        private val right = setOf(58 to 133, 58 to 136, 60 to 134, 60 to 135, 62 to 133, 62 to 136)
        private val levers = (58..62).flatMap { x -> (133..136).map { y -> x to y } }
        private val on = HashSet<Pair<Int, Int>>()

        // Pre-done (as in Maxor): all lit; one click in S2 finishes.
        fun place() { on.clear(); on += right; draw() }

        fun solve() { on.clear(); on += right; draw() }

        private fun lamp(x: Int, y: Int) = (x to y) in on || (x - 1 to y) in on || (x + 1 to y) in on || (x to y - 1) in on || (x to y + 1) in on
        private fun allLit() = levers.all { (x, y) -> lamp(x, y) }

        private fun draw(lampOffDelay: Int = 0) = levers.forEach { (x, y) ->
            val lever = BlockPos(x, y, 142)
            val st = Blocks.get(lever)
            if (st != null && st.hasProperty(LeverBlock.POWERED)) Blocks.set(lever, st.setValue(LeverBlock.POWERED, (x to y) in on))
            val lampPos = BlockPos(x, y, 143)
            val lit = lamp(x, y)
            // Lamp lights in lever's tick, goes dark 3 (usually) or 4t after.
            if (lit || lampOffDelay <= 0) Blocks.set(lampPos, B.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, lit))
            else Fight.later(lampOffDelay, "lamp off") {
                if (phase === Fight.phase && !lamp(x, y)) Blocks.set(lampPos, B.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, false))
            }
        }

        fun isLever(pos: BlockPos) = pos.z == 142 && (pos.x to pos.y) in levers

        // Lever changes 1t after click, credit line 2t after. LEFT click toggles nothing but completes the same way.
        fun use(pos: BlockPos, left: Boolean = false): Boolean {
            if (!isLever(pos)) return false
            Fight.afterPing("lights lever") {
                val st = station("Lights")
                if (st.done) return@afterPing
                var credit = false
                Fight.later(1, "lights lever") {
                    if (phase !== Fight.phase || st.done) return@later
                    // checked before toggle: completing click that turns a lever off still counts (lamp lags)
                    val wasLit = allLit()
                    val k = pos.x to pos.y
                    if (!left) {
                        if (!on.remove(k)) on += k
                        draw(if (Random.nextInt(6) == 0) 4 else 3)
                        Sim.sound(SoundEvents.LEVER_CLICK, 0.3f, if (k in on) 0.5873016f else 0.4920635f, Vec3.atCenterOf(pos), net.minecraft.sounds.SoundSource.BLOCKS)
                    }
                    // in S2, or pre-done from S1 (bots do)
                    credit = phase.section in 1..2 && (wasLit || (!left && allLit()))
                }
                // Hypixel processes left click twice: completion line twice in one tick, counted once.
                Fight.later(2, "lights credit") { if (credit && phase === Fight.phase && !st.done) st.complete(Sim.me, twice = left) }
            }
            return true
        }
    }

    // LEFT click on lever (SimItems.clientHitBlock): true if a P3 lever.
    fun leftClick(pos: BlockPos): Boolean {
        phase.leverAt(pos)?.let { st -> Fight.afterPing("lever") { phase.pullLever(st, Sim.me, left = true) }; return true }
        return lights.use(pos, left = true)
    }
    // Arrow Align (S3): frames at x=-2 y120-124 z75-79 (index (y-120)+(z-75)*5), only on one of ADM's 9 layouts' arrow cells + its extra non-arrow frames.
    // Starts solved except arrow nearest bottom-left; click = +1 rotation. Frames turn any time (pre-dev); device line comes in solving click's tick, even before S3.
    // even before S3.
    inner class Arrows {
        private val frames = HashMap<Int, ItemFrame>()
        private var solution = SOLUTIONS[0]

        fun place() {
            remove()
            val b = idleBoard?.takeIf { it.frames.values.none { f -> f.isRemoved } } ?: newBoard()
            idleBoard = null
            solution = SOLUTIONS[b.layout]
            frames.putAll(b.frames)
        }

        fun remove() { frames.values.forEach { it.discard() }; frames.clear() }

        private fun lightWall() {
            for (i in frames.keys) Blocks.set(-3, 120 + i % 5, 75 + i / 5, B.SEA_LANTERN.defaultBlockState())
        }

        // Teammate's clicks: one frame per tick, not all at once.
        fun solve() {
            lightWall()
            var delay = 0
            for ((i, f) in frames.entries.sortedBy { it.key }.map { it.key to it.value }) {
                if (solution[i] < 0 || f.rotation == solution[i]) continue
                Fight.later(delay++, "arrows solve") {
                    if (phase !== Fight.phase || !frames.containsValue(f)) return@later
                    f.setRotation(solution[i])
                    Sim.sound(SoundEvents.ITEM_FRAME_ROTATE_ITEM, 1f, 1f, f.position(), net.minecraft.sounds.SoundSource.PLAYERS)
                }
            }
        }

        fun use(frame: ItemFrame): Boolean {
            val i = frames.entries.firstOrNull { it.value === frame }?.key ?: return false
            Fight.afterPing("arrow") {
                val st = station("Arrows")
                if (st.done) return@afterPing
                // extra (Start/End) frame turns too; never counts toward solution
                if (solution[i] < 0) {
                    frame.setRotation((frame.rotation + 1) % 8)
                    Sim.sound(SoundEvents.ITEM_FRAME_ROTATE_ITEM, 1f, 1f, frame.position(), net.minecraft.sounds.SoundSource.PLAYERS)
                    return@afterPing
                }
                frame.setRotation((frame.rotation + 1) % 8)
                Sim.sound(SoundEvents.ITEM_FRAME_ROTATE_ITEM, 1f, 1f, frame.position(), net.minecraft.sounds.SoundSource.PLAYERS)
                if (phase.section in 1..3 && frames.all { (j, f) -> solution[j] < 0 || f.rotation == solution[j] }) { lightWall(); st.complete(Sim.me) }
            }
            return true
        }

        fun owns(e: net.minecraft.world.entity.Entity) = frames.values.any { it === e }
    }

    // Target i4: stand on PLATE, shoot target of 3x3 at x64-68 y126-130 z50. Live from P3 start (early finish counts in S4 via GoldorPhase.complete). Random order of 9 cells per run. As Hypixel main:
    // next cell is target the instant last is hit (later arrow same tick can hit it; arrows tick in spawn order), but shows (emerald) only on per-attempt 10t grid while someone on plate, 1-10t after. Hit on shown -> blue at once.
    // Hit before shown counts, changes no block -> board (and ADM's block-only solver) never lights it: 7-8 lights for 9 hits usual. Off plate on grid: lit -> blue, progress reset.
    // Done: board stays all blue terracotta (all emerald would read as 9 new targets to ADM).
    inner class Target {
        val PLATE = BlockPos(63, 127, 35)
        private val blocks = (0 until 9).map { BlockPos(64 + (it % 3) * 2, 126 + (it / 3) * 2, 50) }
        // cell showing emerald, -1 none
        private var lit = -1
        private var hits = 0
        private var order = (0 until 9).shuffled()
        // Lights land on server t ≡ grid (mod 10), new phase each attempt (Hypixel recordings: 98% of lights on phase; 5/8 back-to-back attempts on a different one).
        private var grid = Random.nextInt(10)
        // Before first emerald, strike on hidden first target doesn't count (Hypixel: 4/22 early-struck first targets stayed unlit; 4.0 expected if ignored).
        private var shownOnce = false

        fun place() { reset(); blocks.forEach { Blocks.set(it, B.DYED_TERRACOTTA.blue().defaultBlockState()) } }
        fun clear() { lit = -1; blocks.forEach { Blocks.set(it, B.DYED_TERRACOTTA.blue().defaultBlockState()) } }

        private fun reset() { lit = -1; hits = 0; order = (0 until 9).shuffled(); grid = Random.nextInt(10); shownOnce = false }

        private val current get() = if (hits < 9) order[hits] else -1

        private var held = false
        private var offAt = -1

        // Plate releases 1-10t after stepping off (measured 0-10).
        fun onPlate(): Boolean {
            if (rawOnPlate()) { held = true; offAt = -1 }
            else if (held) {
                if (offAt < 0) offAt = phase.t + 1 + Random.nextInt(10)
                if (phase.t >= offAt) { held = false; offAt = -1 }
            }
            return held
        }

        // Last on plate: device credited to them.
        private var plateBy: String? = null

        // i4 bot on plate (name): board runs for it as for a player. Set by Party each tick.
        var botOn: String? = null

        val shown: BlockPos? get() = if (lit >= 0) blocks[lit] else null

        private fun rawOnPlate(): Boolean {
            botOn?.let { plateBy = it; return true }
            // pressed while someone's box overlaps block (feet within lower quarter)
            val p = Sim.players().firstOrNull { pl ->
                val b = pl.boundingBox
                b.maxX > PLATE.x && b.minX < PLATE.x + 1 && b.maxZ > PLATE.z && b.minZ < PLATE.z + 1 && b.minY >= PLATE.y - 0.01 && b.minY < PLATE.y + 0.25
            } ?: return false
            plateBy = p.gameProfile.name
            return true
        }

        // End of tick, for next: Hypixel lights before arrows move -> target drawn by a hit shows 1-10t later, never in hit's tick (hit on grid tick waits full 10). Device never late: hit counts on current target shown or not; shown one -> blue at once.
        fun tick() {
            val st = station("Target")
            onPlate()
            if (st.done || phase.section > 4 || (phase.t + 1 - grid).mod(10) != 0) return
            if (onPlate()) {
                if (current >= 0 && lit != current) light()
            } else if (lit >= 0 || hits > 0) {
                if (lit >= 0) Blocks.set(blocks[lit], B.DYED_TERRACOTTA.blue().defaultBlockState())
                reset()
            }
        }

        private fun light() {
            lit = current
            shownOnce = true
            Blocks.set(blocks[lit], B.EMERALD_BLOCK.defaultBlockState())
        }

        // Arrow/bow hit at pos: counts if current target (shown or not) once first emerald shown; only shown one reverts to blue. Only sound = arrow's vanilla entity.arrow.hit.
        fun hit(pos: BlockPos) {
            val st = station("Target")
            if (st.done || current < 0 || pos != blocks[current]) return
            // nothing counts before attempt's first emerald
            if (!shownOnce) return
            // board runs while someone on plate (or target up/pending)
            if (lit < 0 && hits == 0 && !onPlate()) return
            if (lit == current) { Blocks.set(pos, B.DYED_TERRACOTTA.blue().defaultBlockState()); lit = -1 }
            hits++
            if (hits >= 9) { clear(); st.complete(plateBy ?: Sim.me) }
        }

        val targets get() = blocks
    }

    companion object {
        // frames by index (y-120)+(z-75)*5
        class Board(val layout: Int, val frames: Map<Int, ItemFrame>)

        // Board shown pre-terms (showIdle); next P3's Arrow Align takes it over.
        private var idleBoard: Board? = null

        // Devices 2+3 as runs have them before terms (Lights pre-done, Arrow Align up but one arrow) at every Stop and start; not blank until Goldor's line (some do them right as terms start).
        fun showIdle() {
            idleBoard?.frames?.values?.forEach { it.discard() }
            idleBoard = null
            val right = setOf(58 to 133, 58 to 136, 60 to 134, 60 to 135, 62 to 133, 62 to 136)
            for (x in 58..62) for (y in 133..136) {
                val lever = BlockPos(x, y, 142)
                val st = Blocks.get(lever)
                if (st != null && st.hasProperty(LeverBlock.POWERED)) Blocks.set(lever, st.setValue(LeverBlock.POWERED, (x to y) in right))
                val lit = listOf(x to y, x - 1 to y, x + 1 to y, x to y - 1, x to y + 1).any { it in right }
                Blocks.set(BlockPos(x, y, 143), B.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, lit))
            }
            idleBoard = newBoard()
        }

        // New board: frames only on layout's arrow cells + extras, all solved but arrow nearest bottom-left. Back wall x=-3 (board's y/z): sea lantern on layout frame cells, blue terracotta elsewhere.
        // Start: every wool cell lit, arrow cell ~1/8 (in practice one already right), nothing else; doesn't follow clicks. Completion: all frame cells (6-15) -> lantern in one tick.
        private fun newBoard(): Board {
            // Layouts 1-8 ~equally often; ADM layout 0 never seen on Hypixel.
            val layout = (1 until SOLUTIONS.size).random()
            val solution = SOLUTIONS[layout]
            val frames = HashMap<Int, ItemFrame>()
            for (i in 0 until 25) {
                val wool = EXTRAS[layout][i]
                if (solution[i] < 0 && wool == null) continue
                val pos = BlockPos(-2, 120 + i % 5, 75 + i / 5)
                val f = ItemFrame(EntityTypes.ITEM_FRAME, Sim.level, pos, Direction.EAST)
                f.isPermanentlyInvulnerable = true
                if (solution[i] >= 0) {
                    f.setItem(ItemStack(Items.ARROW), false)
                    f.setRotation(solution[i])
                } else f.setItem(
                    // Hypixel names: "Start" (green) on lime wool, "End" (red) on red; non-italic.
                    if (wool == true) Terminals.named(Items.WOOL.lime(), "Start", color = net.minecraft.ChatFormatting.GREEN)
                    else Terminals.named(Items.WOOL.red(), "End", color = net.minecraft.ChatFormatting.RED), false)
                frames[i] = Sim.spawn(f)
            }
            for (i in 0 until 25) {
                val lit = i in frames && (solution[i] < 0 || Random.nextInt(8) == 0)
                Blocks.set(-3, 120 + i % 5, 75 + i / 5, (if (lit) B.SEA_LANTERN else B.DYED_TERRACOTTA.blue()).defaultBlockState())
            }
            // All solved but arrow nearest bottom-left as faced (y 120, z 79), one click off.
            frames.entries.filter { solution[it.key] >= 0 }.minByOrNull { (j, _) -> val dy = j % 5; val dz = 4 - j / 5; dy * dy + dz * dz }
                ?.let { (j, f) -> f.setRotation((solution[j] + 7) % 8) }
            return Board(layout, frames)
        }

        // ADM Arrow Align layouts: rotation per frame index, -1 = no arrow.
        val SOLUTIONS = listOf(
            listOf(7, 7, -1, -1, -1, 1, -1, -1, -1, -1, 1, 3, 3, 3, 3, -1, -1, -1, -1, 1, -1, -1, -1, 7, 1),
            listOf(-1, -1, 7, 7, 5, -1, 7, 1, -1, 5, -1, -1, -1, -1, -1, -1, 7, 5, -1, 1, -1, -1, 7, 7, 1),
            listOf(7, 7, -1, -1, -1, 1, -1, -1, -1, -1, 1, 3, -1, 7, 5, -1, -1, -1, -1, 5, -1, -1, -1, 3, 3),
            listOf(5, 3, 3, 3, -1, 5, -1, -1, -1, -1, 7, 7, -1, -1, -1, 1, -1, -1, -1, -1, 1, 3, 3, 3, -1),
            listOf(5, 3, 3, 3, 3, 5, -1, -1, -1, 1, 7, 7, -1, -1, 1, -1, -1, -1, -1, 1, -1, 7, 7, 7, 1),
            listOf(7, 7, 7, 7, -1, 1, -1, -1, -1, -1, 1, 3, 3, 3, 3, -1, -1, -1, -1, 1, -1, 7, 7, 7, 1),
            listOf(-1, -1, -1, -1, -1, 1, -1, 1, -1, 1, 1, -1, 1, -1, 1, 1, -1, 1, -1, 1, -1, -1, -1, -1, -1),
            listOf(-1, -1, -1, -1, -1, 1, 3, 3, 3, 3, -1, -1, -1, -1, 1, 7, 7, 7, 7, 1, -1, -1, -1, -1, -1),
            listOf(-1, -1, -1, -1, -1, -1, 1, -1, 1, -1, 7, 1, 7, 1, 3, 1, -1, 1, -1, 1, -1, -1, -1, -1, -1),
        )

        // Extra (non-arrow) frames per layout: ADM index -> true lime wool (path start) / false red wool (end); identical every run of a layout. Layout 0 unseen on Hypixel: uses layout 2's (same shape).
        val EXTRAS: List<Map<Int, Boolean>> = listOf(
            mapOf(2 to false, 22 to false),
            mapOf(5 to true, 15 to true, 14 to false),
            mapOf(12 to true, 2 to false, 22 to false),
            mapOf(4 to true, 24 to true, 12 to false),
            mapOf(20 to true, 12 to false),
            mapOf(20 to true, 4 to false),
            mapOf(20 to true, 22 to true, 24 to true, 0 to false, 2 to false, 4 to false),
            mapOf(20 to true, 0 to false),
            mapOf(20 to true, 22 to true, 24 to true, 1 to false, 3 to false),
        )
    }
}
