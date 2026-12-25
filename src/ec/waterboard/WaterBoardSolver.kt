package com.engineerclient.waterboard

import com.engineerclient.EngineerClient
import adm.ec.AdmMod.mc
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.events.LevelEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.UseItemOnPostEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.skyblock.DungeonRoom
import adm.ec.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import adm.ec.utils.Colors
import adm.ec.utils.ServerUtils
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.render.BoxBatch
import adm.ec.utils.render.drawText
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.Puzzle
import adm.ec.skyblock.PuzzleStatus
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.random.Random

// Water Board solver on ADM Puzzle Solvers, replans from actual board (late/early/wrong/extra/missed flips, freezes, pre-flowing water).
// Board from room blocks (Geometry); block packets keep a sim in step with server tick-for-tick (Tracker on WaterSim = Hypixel 1.8
// water); Planner searches human-spaced lever flips for soonest all-gates-open, in background, again on divergence. Solved once all
// gates open Planner.HOLD ticks (chest needs it). Flips drawn over levers, "CLICK ME!" when due, tracer to next + one after.
// Plan clock starts at first lever press: dry untouched board can't change before -> plan = offsets; held with first flip due
// (others at offsets, not counting) and starts on the tick that press returns.
object WaterBoardSolver {
    private val dropdown = DropdownSetting("Water Board", desc = "Shows settings for the water board puzzle solver.")
    private val on = BooleanSetting("Water Board Solver", true,
        desc = "Works the lever timings out from the board, and again whenever a flip goes differently or the server lags.").withDependency { dropdown.value }
    private val lead = NumberSetting("Reaction Time", 400, 150..1000, 50, desc = "How long you need from seeing a time to clicking: nothing is planned sooner than this.", unit = "ms").withDependency { dropdown.value && on.value }
    private val tracer = BooleanSetting("Water Tracer", true, desc = "A line to the next lever, and on from it to the one after.").withDependency { dropdown.value && on.value }
    private val firstColor = ColorSetting("Tracer Color First", Colors.MINECRAFT_GREEN, true,
        desc = "The line to the next lever.").withDependency { dropdown.value && on.value && tracer.value }
    private val secondColor = ColorSetting("Tracer Color Second", Colors.MINECRAFT_GOLD, true,
        desc = "The line from the next lever to the one after.").withDependency { dropdown.value && on.value && tracer.value }
    private val showSim = BooleanSetting("Show Simulated Water", false, desc = "Draws the water the solver thinks is on the board, and where the server disagreed lately. For checking it.").withDependency { dropdown.value && on.value }
    private val objective = SelectorSetting("Water Board Plan", Objective.SAFEST, Objective.entries,
        desc = "What the plan is chosen for. Fastest: the soonest solve if nothing goes off (it often does: the server's random water ticks and clicks a tick off break it about half the time). Safest: the soonest solve that still solves when those happen (about 97% first try). Easiest: few clicks and little walking. Balanced: Safest with fewer clicks and more room between them.").withDependency { dropdown.value && on.value }
    private val clickSound = BooleanSetting("Click Sound", true, desc = "A ding on the tick to click the next lever.").withDependency { dropdown.value && on.value }

    private const val ROOM = "Water Board"

    private class Ev(val ms: Double, val kind: Int, val a: Int, val b: Int)
    private const val CELL = 0; private const val LEVER = 1; private const val GATE = 2
    private val inbox = ConcurrentLinkedQueue<Ev>()
    @Volatile private var frame: RoomFrame? = null
    private val leverPowered = arrayOfNulls<Boolean>(7)

    private var room: DungeonRoom? = null
    private var geo: Geometry? = null
    private var tracker: Tracker? = null
    private var todo: MutableList<Flip> = ArrayList()
    private var solveAt = WaterSim.NONE
    // Per planned flip: early/late slack (ticks) still solving ~as soon.
    private var windowOf: Map<Flip, IntRange> = emptyMap()
    // Lever packet count at job start; more since = stale base.
    private var jobArrivals = 0
    private var held = false
    private var jobUntouched = false
    private var lastGates = -1
    private var seenFlips = 0
    private var job: Future<Planned>? = null
    private var jobFirst: IntArray? = null
    // backup plans for todo[0] going wrong (solved while walking to it)
    private var backups: Backups? = null
    private var jobBase: WaterSim? = null
    private var jobCommitted: List<Flip> = emptyList()
    private var dirty = true
    private var lastPlanMs = 0.0
    // Consecutive no-solve searches; > 2 -> wait for lever/water source change.
    private var failedSearches = 0
    private var failedSource = false
    private var layout = -1
    private var planFor: Objective? = null
    private var dinged: Flip? = null
    // Ticks click -> lever packet back with a server tick's packets; measured on own clicks.
    private var clickTicks = -1.0
    private val clickMs = DoubleArray(7) { Double.NaN }
    private val spacing = Planner.Spacing()
    private val planner = Planner(spacing)
    private val coordinator = Executors.newSingleThreadExecutor { r -> Thread(r, "ec-waterboard").apply { isDaemon = true } }

    private class Planned(val plan: Plan, val rest: List<Flip>, val old: Plan?)

    fun install() {
        for (s in listOf(dropdown, on, lead, objective, clickSound, tracer, firstColor, secondColor, showSim)) PuzzleSolvers.registerSetting(s)
        on<LevelEvent.Load> { EngineerClient.safely("water board reset") { newWorld() } }
        onReceive<ClientboundBlockUpdatePacket> { val f = frame ?: return@onReceive; packet(f, pos, blockState) }
        onReceive<ClientboundSectionBlocksUpdatePacket> { val f = frame ?: return@onReceive; runUpdates { p, s -> packet(f, p, s) } }
        on<UseItemOnPostEvent> { EngineerClient.safely("water board click") { clicked(hitResult.blockPos) } }
        on<TickEvent.End> { EngineerClient.safely("water board tick") { tick() } }
        // gate: render() returns at once unless active() (includes inDungeons)
        on<RenderExtractEvent> { if (DungeonUtils.inDungeons) EngineerClient.safely("water board render") { render(this) } }
        // Puzzle Timers' water time also comes from this tick -> gated on Puzzle Solvers itself.
        // table read on first enable, ahead of any board; never with Puzzle Solvers off
        SubscribeWhile.add(this, onChange = {
            if (PuzzleSolvers.enabled) {
                coordinator.execute { PlanTable.load() }
                if (offIn.get() !== mc.level) newWorld()
            } else {
                reset()
                offIn = java.lang.ref.WeakReference(mc.level)
            }
        }) { PuzzleSolvers.enabled }
    }

    // World it was disabled in: missed world load since -> reset.
    private var offIn = java.lang.ref.WeakReference<Any?>(null)

    private fun newWorld() { reset(); timed = false }

    // ADM solver muted once this has a plan and from first flip (its table no longer fits; would show leftover flips).
    private fun active(): Boolean = on.value && PuzzleSolvers.enabled && DungeonUtils.inDungeons && !solved()

    private var timed = false
    private fun solved(): Boolean = DungeonUtils.puzzles.any { it.displayName.equals("Water Board", ignoreCase = true) && it.status == PuzzleStatus.Completed }

    private fun nowMs(): Double = System.nanoTime() / 1e6

    private fun reset() {
        frame = null; room = null; geo = null; tracker = null; todo = ArrayList(); solveAt = WaterSim.NONE; windowOf = emptyMap()
        seenFlips = 0; job?.cancel(true); job = null; jobBase = null; backups?.cancel(); backups = null; dirty = true; inbox.clear(); leverPowered.fill(null)
        failedSearches = 0
        clickMs.fill(Double.NaN); layout = -1; planFor = null; dinged = null; held = false; jobUntouched = false
    }

    private fun untouched(tr: Tracker): Boolean = tr.arrivals.isEmpty() && !tr.head.moving() && tr.head.cells.none { it >= 0 }

    private fun shift(d: Int) {
        if (d == 0 || todo.isEmpty()) return
        todo = todo.mapTo(ArrayList()) { Flip(it.tick + d, it.lever) }
        windowOf = windowOf.entries.associate { (f, w) -> Flip(f.tick + d, f.lever) to w }
        if (solveAt != WaterSim.NONE) solveAt += d
    }

    private fun startingAt(flips: List<Flip>, t: Int): List<Flip> =
        if (flips.isEmpty()) flips else flips.map { Flip(it.tick - flips[0].tick + t, it.lever) }

    private fun packet(f: RoomFrame, pos: BlockPos, state: BlockState) {
        val x = f.roomX(pos); val y = pos.y; val z = f.roomZ(pos)
        if (z == Geometry.PLANE_Z && x in Geometry.BX0..Geometry.BX1 && y in Geometry.BY0..82) {
            inbox.add(Ev(nowMs(), CELL, f.cell(x, y), view(state)))
            return
        }
        if (state.block == Blocks.LEVER) for (i in Geometry.LEVER_POS.indices) {
            val p = Geometry.LEVER_POS[i]
            if (x == p[0] && y == p[1] && z == p[2]) {
                val pw = state.getValue(LeverBlock.POWERED)
                if (leverPowered[i] != null && leverPowered[i] != pw) inbox.add(Ev(nowMs(), LEVER, i, 0))
                leverPowered[i] = pw
                return
            }
        }
        if (x == 15 && y == 56) {
            val o = Geometry.GATE_Z.indexOf(z)
            if (o >= 0) inbox.add(Ev(nowMs(), GATE, o, if (state.isAir) 0 else 1))
        }
    }

    private fun view(s: BlockState): Int = when {
        s.block == Blocks.WATER -> s.getValue(LiquidBlock.LEVEL)
        s.isAir -> WaterSim.AIR
        else -> WaterSim.SOLID
    }

    private fun tick() {
        // chest block event doesn't always reach puzzle timer; tab-list tick does
        if (!timed && DungeonUtils.inDungeons && solved()) { timed = true; PuzzleSolvers.onPuzzleComplete(ROOM) }
        if (!active()) { if (tracker != null) reset(); return }
        // current room or followed one (packets continue in its corridor)
        val r = DungeonUtils.currentRoom?.takeIf { it.data?.name == ROOM }
        if (r != null && r !== room) { reset(); room = r }
        val rm = room ?: return
        if (frame == null) frame = RoomFrame.of(rm)
        val f = frame ?: return
        val level = mc.level ?: return
        if (tracker == null) {
            for (i in Geometry.LEVER_POS.indices) {
                val st = level.getBlockState(f.toWorld(Geometry.LEVER_POS[i]))
                leverPowered[i] = if (st.block == Blocks.LEVER) st.getValue(LeverBlock.POWERED) else null
            }
            val read = readBoard(f) ?: return
            geo = read.first
            tracker = Tracker(read.first, read.second, nowMs())
            inbox.clear(); dirty = true
            EngineerClient.logger.info("[ec] water board: board $layout, ${read.first.slotCell.size} lever blocks, gates closed ${Integer.toBinaryString(read.second.closed)}, ${if (read.second.cells.any { it >= 0 }) "water on it" else "dry"}")
        }
        val tr = tracker!!
        while (true) {
            val e = inbox.poll() ?: break
            when (e.kind) {
                CELL -> tr.cell(e.ms, e.a, e.b)
                LEVER -> { leverPacket(tr, e); dirty = true }
                GATE -> { /* gate wool: applied below from world after piston moves */ }
            }
        }
        val now = nowMs()
        tr.advance(now)
        val gates = readGates(f)
        if (gates != lastGates) {
            lastGates = gates; dirty = true
            // pre-press: plan for old gates invalid for these (table has one)
            if (held) { todo = ArrayList(); solveAt = WaterSim.NONE; windowOf = emptyMap(); held = false }
        }
        tr.gates(now, gates, untouched(tr))
        // objective changed: replan (from table while nothing flipped)
        if (planFor != null && planFor != objective.value) { backups?.cancel(); backups = null; todo = ArrayList(); solveAt = WaterSim.NONE; windowOf = emptyMap(); job?.cancel(true); job = null; dirty = true }
        managePlan(tr, now, f)
        ding(tr)
    }

    // Click sound once per flip, on the tick a click must be made to land on its tick.
    private fun ding(tr: Tracker) {
        // first press = whenever you arrive: untimed
        if (!clickSound.value || held) return
        val next = todo.firstOrNull() ?: return
        if (next == dinged) return
        if (next.tick - clickTick(tr) <= 0) { dinged = next; playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f) }
    }

    private fun leverPacket(tr: Tracker, e: Ev) {
        tr.lever(e.ms, e.a)
        val c = clickMs[e.a]
        if (!c.isNaN() && e.ms - c in 0.0..1500.0) {
            val d = tr.now(e.ms) - tr.now(c).toDouble()
            clickTicks = if (clickTicks < 0) d else 0.7 * clickTicks + 0.3 * d
            clickMs[e.a] = Double.NaN
        }
    }

    private fun clicked(pos: BlockPos) {
        val f = frame ?: return
        val r = f.toRoom(pos)
        for (i in Geometry.LEVER_POS.indices) if (Geometry.LEVER_POS[i].contentEquals(r)) clickMs[i] = nowMs()
    }

    private fun latencyTicks(): Double = if (clickTicks >= 0) clickTicks else ServerUtils.averagePing / 50.0 + 1.0

    // Server tick a click now lands on = tracker tick (water clock; stops on server freeze) + click latency (whole ticks). Countdown steps 1t.
    private fun clickTick(tr: Tracker): Int = tr.now(nowMs()) + Math.round(latencyTicks()).toInt()

    private fun seconds(ticks: Int): String { val c = ticks * 5; return "${c / 100}.${c / 10 % 10}${c % 10}" }

    private fun fromTable(tr: Tracker, now: Double) {
        val obj = objective.value
        val p = PlanTable.lookup(layout, tr.geo.rotation, tr.head.closed, obj)?.at(clickTick(tr)) ?: return
        todo = p.flips.toMutableList(); solveAt = p.solvedAt; windowOf = p.flips.zip(p.window).toMap()
        planFor = obj; dirty = false; lastPlanMs = now
    }

    private fun managePlan(tr: Tracker, now: Double, f: RoomFrame) {
        // happened flips: matching ones done; else replan
        val arr = tr.arrivals
        if (arr.size != seenFlips) {
            // first press: held plan starts on its tick, flips at planned offsets
            if (seenFlips == 0 && held && todo.isNotEmpty()) shift(arr[0].first - todo[0].tick)
            held = false
            var instant = false
            for (i in seenFlips until arr.size) {
                val (t, lv) = arr[i]
                val k = todo.indexOfFirst { it.lever == lv && kotlin.math.abs(it.tick - t) <= 40 }
                val b = backups
                // next flip landed outside its window: its backup (if board matches) instead of a live replan
                val w = b?.let { windowOf[it.next] }
                val off = k >= 0 && b != null && w != null && todo[k] == b.next && b.plan == todo && t - b.next.tick !in w
                if (k >= 0) todo.removeAt(k)
                instant = off && adoptBackup(tr, b!!.byTick[t])
            }
            seenFlips = arr.size; dirty = !instant; failedSearches = 0
        }
        if (failedSearches > 0 && tr.head.sourceOn != failedSource) failedSearches = 0
        val j = job
        if (j != null && j.isDone) {
            job = null
            val p = runCatching { j.get() }.getOrNull()
            val base = jobBase
            // lever moved during planning: stale board (new plan already due)
            if (p != null && base != null && jobArrivals == arr.size) {
                adopt(p, base)
                if (solveAt == WaterSim.NONE) { failedSearches++; failedSource = base.sourceOn } else failedSearches = 0
            }
        }
        val untouched = untouched(tr)
        if (untouched && todo.isEmpty() && job == null) fromTable(tr, now)
        held = untouched && todo.isNotEmpty()
        if (held) shift(clickTick(tr) - todo[0].tick)
        val tNow = tr.now(now)
        // overdue flips (packet would be in by now): missed -> replan
        val gone = todo.filter { it.tick + (windowOf[it]?.last ?: 0) + 6 < tNow }
        if (gone.isNotEmpty()) {
            val b = backups
            val missed = b != null && b.plan == todo && gone == listOf(b.next)
            todo.removeAll(gone.toSet())
            if (!(missed && adoptBackup(tr, b!!.byTick[Backups.MISSED]))) dirty = true
        }
        // keep replanning while nothing solves
        if (solveAt == WaterSim.NONE && (todo.isNotEmpty() || tr.head.sourceOn || arr.isNotEmpty())) dirty = true
        if (failedSearches >= 2) dirty = false
        // all gates open + static: solved or gates not yet closed. Open but water moving: keep planning (fixes a gate about to
        // reclose; staying open plans nothing)
        if (tr.head.closed == 0 && !tr.head.moving()) { todo.clear(); return }
        // held solving plan: board can't change before press
        if (job == null && (dirty || (failedSearches < 2 && !(held && solveAt != WaterSim.NONE) && now - lastPlanMs > 3000))) {
            val refresh = !dirty && solveAt != WaterSim.NONE
            val budget = if (untouched) 2500L else if (solveAt == WaterSim.NONE) 1000L else 350L
            val leadTicks = leadTicks()
            val ahead = Replan.ahead(leadTicks, budget, untouched)
            // from server board at now+ahead, earlier planned flips assumed done; pre-press nothing done/due (offsets only)
            val target = tNow + ahead
            val committed = if (untouched) emptyList() else todo.filter { it.tick <= target }
            val base = tr.head.copy()
            val bits = HashMap<Int, Int>()
            for (fl in committed) if (fl.tick > base.time) bits.merge(fl.tick, 1 shl fl.lever) { a, b -> a xor b }
            while (base.time < target) base.step(bits[base.time + 1] ?: 0)
            val rest = if (untouched) todo else todo.filter { it.tick > target }
            val seeds = if (untouched) listOf(startingAt(rest, base.time + 1)) else listOf(rest, rest.map { Flip(maxOf(it.tick, target + 1), it.lever) })
            jobCommitted = committed
            jobUntouched = untouched
            jobArrivals = arr.size
            jobBase = base; dirty = false; lastPlanMs = now
            // no lever before you can walk to it; pre-press walk not counted
            val first = if (untouched) null else Replan.reach(spacing, base.time + 1, committed.maxByOrNull { it.tick },
                mc.player?.let { pl -> val r = f.toRoom(pl.blockPosition()); IntArray(7) { lv -> spacing.from(r[0] + 0.5, r[2] + 0.5, lv) } })
            jobFirst = first
            val obj = objective.value
            planFor = obj
            val kept = if (untouched) seeds[0] else rest
            job = coordinator.submit<Planned> {
                val p = planner.plan(base, seeds, budget, Random.Default, first, threads = if (refresh) 1 else Planner.THREADS, objective = obj, iterations = Planner.iterations(budget, obj))
                Planned(p, kept, if (kept.isEmpty()) null else planner.score(base, kept, objective = obj))
            }
        }
        // plan settled: solve backups for its next flip while you walk there
        val nx = todo.firstOrNull()
        if (nx != null && job == null && !dirty && !held && solveAt != WaterSim.NONE && backups?.plan != todo) {
            backups?.cancel()
            backups = Backups(todo.toList(), nx, leadTicks(), objective.value).also { it.start(planner, spacing, tr.head.copy(), windowOf[nx] ?: 0..0) }
        }
    }

    private fun leadTicks(): Int = maxOf(Tracker.AHEAD, Math.ceil(lead.value.toDouble() / 50.0 + latencyTicks()).toInt())

    // Swap to a backup if the live board reached its base (no random water tick / other flip since it was solved).
    private fun adoptBackup(tr: Tracker, b: Backup?): Boolean {
        if (b == null) return false
        val cur = tr.head.copy()
        if (cur.time > b.base.time) return false
        val bits = HashMap<Int, Int>()
        for (fl in b.committed) if (fl.tick > cur.time) bits.merge(fl.tick, 1 shl fl.lever) { x, y -> x xor y }
        while (cur.time < b.base.time) cur.step(bits[cur.time + 1] ?: 0)
        if (!cur.sameAs(b.base)) return false
        val keep = b.committed.filter { c -> todo.contains(c) }
        todo = (keep + b.plan.flips).sortedBy { it.tick }.toMutableList()
        solveAt = b.plan.solvedAt
        windowOf = keep.associateWith { -2..2 } + b.plan.flips.zip(b.plan.window).toMap()
        job?.cancel(true); job = null
        return true
    }

    private fun adopt(planned: Planned, base: WaterSim) {
        val p = planned.plan
        // flips due before plan start stay; ones done since removed from todo
        val committed = jobCommitted.filter { c -> todo.any { it == c } }
        // held plan = offsets from press: compare from same start
        val rest = if (jobUntouched) startingAt(todo, base.time + 1) else todo.filter { it.tick > base.time }
        val obj = planFor ?: Objective.FASTEST
        val old = if (rest.isEmpty()) null else if (rest == planned.rest) planned.old else planner.score(base, rest, objective = obj)
        val pick = Replan.pick(old, p, planner.reachable(p.flips, base.time + 1, jobFirst))
        todo = (committed + pick.flips).sortedBy { it.tick }.toMutableList()
        solveAt = pick.solvedAt
        windowOf = committed.associateWith { -2..2 } + pick.flips.zip(pick.window).toMap()
    }

    // Board rows (null while piston moving / room unloaded), lever blocks, water.
    private fun readBoard(f: RoomFrame): Pair<Geometry, WaterSim>? {
        val level = mc.level ?: return null
        fun st(x: Int, y: Int, z: Int) = level.getBlockState(f.toWorld(intArrayOf(x, y, z)))
        val rows = ArrayList<String>()
        for (y in Geometry.BY1 downTo Geometry.BY0) {
            val sb = StringBuilder()
            for (x in Geometry.BX0..Geometry.BX1) {
                val a = st(x, y, 26); val b = st(x, y, 27); val pist = st(x, y, 28).block == Blocks.STICKY_PISTON
                if (pist && (a.block == Blocks.MOVING_PISTON || b.block == Blocks.MOVING_PISTON)) return null
                val ta = slotChar(a.block); val tb = slotChar(b.block)
                sb.append(when {
                    pist && ta != null -> ta
                    pist && tb != null && (a.isAir || a.block == Blocks.WATER) -> tb.lowercaseChar()
                    a.isAir || a.block == Blocks.WATER -> '.'
                    else -> '#'
                })
            }
            rows += sb.toString()
        }
        if (rows.sumOf { r -> r.count { it.uppercaseChar() in Geometry.SLOT_CHARS } } < 10) return null
        layout = PlanTable.layoutOf(rows)
        val (g, inn) = Geometry.parse(rows, f.rotation)
        val water = IntArray(g.w * g.h) { -1 }
        for (c in water.indices) {
            val x = g.x(c); val y = g.y(c)
            if (x !in Geometry.BX0..Geometry.BX1 || y !in Geometry.BY0..82) continue
            val s = st(x, y, 26)
            if (s.block == Blocks.WATER) water[c] = s.getValue(LiquidBlock.LEVEL)
        }
        val closed = readGates(f)
        val src = water[g.source] >= 0
        val sim = if (water.none { it >= 0 }) WaterSim.fresh(g, inn, closed)
            else {
                var wet = 0
                for (o in g.outletCell.indices) if (water[g.outletCell[o]] >= 0) wet = wet or (1 shl o)
                WaterSim.observed(g, inn, closed, water, src, wet, 0)
            }
        return g to sim
    }

    private fun slotChar(b: Block): Char? = when (b) {
        Blocks.QUARTZ_BLOCK -> 'Q'; Blocks.GOLD_BLOCK -> 'G'; Blocks.COAL_BLOCK -> 'C'
        Blocks.DIAMOND_BLOCK -> 'D'; Blocks.EMERALD_BLOCK -> 'E'; Blocks.TERRACOTTA -> 'T'
        else -> null
    }

    // Closed gates from wool; ADM check: anything mid-corridor at y=56.
    private fun readGates(f: RoomFrame): Int {
        val level = mc.level ?: return 0
        var c = 0
        for (o in Geometry.GATE_Z.indices) if (!level.getBlockState(f.toWorld(intArrayOf(15, 56, Geometry.GATE_Z[o]))).isAir) c = c or (1 shl o)
        return c
    }

    // retained (World Overlays): sim water boxes + lever-to-lever line content-keyed (the sim moves per tick at most), tracer keyed by its lever
    private val boardLayer = OverlayLayer(OverlayOwner.WATER_BOARD, "board")
    private val tracerLayer = OverlayTracer(OverlayOwner.WATER_BOARD, "tracer")

    private fun render(event: RenderExtractEvent) {
        if (!active() || DungeonUtils.currentRoom?.name != ROOM) return
        val f = frame ?: return
        val tr = tracker ?: return
        val now = clickTick(tr)
        fun center(lever: Int): Vec3 { val p = f.toWorld(Geometry.LEVER_POS[lever]); return Vec3(p.x + 0.5, p.y + 0.5, p.z + 0.5) }
        boardLayer.drawContent(event) { batch ->
            if (showSim.value) drawSim(batch, f, tr)
            // as ADM: line from the next lever to the one after if different lever
            if (tracer.value && todo.size > 1 && todo[1].lever != todo[0].lever) batch.segment(center(todo[0].lever), center(todo[1].lever), secondColor.value, depth = false)
        }
        if (todo.isEmpty()) return
        // as ADM: tracer to next lever
        if (tracer.value) tracerLayer.draw(event, center(todo[0].lever), firstColor.value, false)
        // per lever upcoming flips, soonest lowest: server ticks as s (0.05 steps), "CLICK ME!" when due. Pre-press: offsets after it (static).
        val from = if (held) todo[0].tick else now
        val stacked = IntArray(7)
        for (fl in todo) {
            val p = f.toWorld(Geometry.LEVER_POS[fl.lever])
            val ticks = fl.tick - from
            val text = if (ticks <= 0) "§a§lCLICK ME!" else "§e${seconds(ticks)}s"
            drawText(text, Vec3(p.x + 0.5, p.y + 1.5 + 0.5 * stacked[fl.lever]++, p.z + 0.5), 1f, true)
        }
        if (solveAt != WaterSim.NONE) {
            val c = f.toWorld(intArrayOf(15, 80, 25))
            val left = if (held) solveAt - todo[0].tick else solveAt - tr.now(nowMs())
            drawText("§bsolved in ${seconds(maxOf(0, left))}s", Vec3(c.x + 0.5, c.y + 0.5, c.z + 0.5), 1.2f, false)
        }
    }

    private fun drawSim(batch: BoxBatch, f: RoomFrame, tr: Tracker) {
        val s = tr.head
        val g = tr.geo
        for (c in s.cells.indices) {
            val v = s.cells[c]
            if (v < 0) continue
            val p = f.toWorld(intArrayOf(g.x(c), g.y(c), 26))
            val h = if (v and 15 >= 8 || v and 15 == 0) 0.9 else 0.9 * (8 - (v and 15)) / 8.0
            batch.outline(p.x + 0.2, p.y + 0.0, p.z + 0.2, p.x + 0.8, p.y + h, p.z + 0.8, Colors.MINECRAFT_AQUA.rgba, 1f, false)
        }
    }

    // Room coords (ADM frame: rotated about room's clay block) <-> world.
    private class RoomFrame(val rotation: String, private val cx: Int, private val cz: Int) {
        fun toWorld(r: IntArray): BlockPos {
            val (x, y, z) = Triple(r[0], r[1], r[2])
            return when (rotation) {
                "NORTH" -> BlockPos(-x + cx, y, -z + cz)
                "WEST" -> BlockPos(-z + cx, y, x + cz)
                "SOUTH" -> BlockPos(x + cx, y, z + cz)
                else -> BlockPos(z + cx, y, -x + cz)
            }
        }
        private val turn = when (rotation) { "NORTH" -> 0; "WEST" -> 1; "SOUTH" -> 2; else -> 3 }
        fun roomX(p: BlockPos): Int = when (turn) { 0 -> cx - p.x; 1 -> p.z - cz; 2 -> p.x - cx; else -> cz - p.z }
        fun roomZ(p: BlockPos): Int = when (turn) { 0 -> cz - p.z; 1 -> cx - p.x; 2 -> p.z - cz; else -> p.x - cx }
        fun toRoom(p: BlockPos): IntArray = intArrayOf(roomX(p), p.y, roomZ(p))
        fun cell(x: Int, y: Int) = (y - Geometry.Y0) * (Geometry.X1 - Geometry.X0 + 1) + (x - Geometry.X0)

        companion object {
            fun of(room: DungeonRoom): RoomFrame? {
                val rot = room.rotation?.name ?: return null
                val clay = room.clayPos ?: return null
                val f = RoomFrame(rot, clay.x, clay.z)
                // must match ADM transform, else distrust
                val probe = room.getRealCoords(BlockPos(15, 60, 5))
                if (probe == BlockPos.ZERO || probe != f.toWorld(intArrayOf(15, 60, 5))) return null
                return f
            }
        }
    }
}
