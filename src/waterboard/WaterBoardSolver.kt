package com.engineerclient.waterboard

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.random.Random

private object PlanTable {
    class Entry(private val flips: List<Flip>, private val solvedAt: Int, private val window: List<IntRange>) {
        fun at(start: Int): Plan { val d = start - flips[0].tick; return Plan(flips.map { Flip(it.tick + d, it.lever) }, solvedAt + d, 0.0, window) }
    }
    private class Table(val layouts: List<List<String>>, val plans: Map<Int, Entry>)
    private val ROTS = listOf("NORTH", "EAST", "SOUTH", "WEST")
    private val table: Table? by lazy { runCatching { read() }.getOrNull() }
    private fun key(layout: Int, rot: String, closed: Int, obj: Objective) = ((layout * 4 + ROTS.indexOf(rot)) * 32 + closed) * Objective.entries.size + obj.ordinal

    private fun read(): Table {
        val text = PlanTable::class.java.getResourceAsStream("/assets/engineerclient/waterboard/plans.json")!!.bufferedReader().readText()
        val root = JsonParser.parseString(text).asJsonObject
        val layouts = root["layouts"].asJsonArray.sortedBy { it.asJsonObject["id"].asInt }.map { l -> l.asJsonObject["rows"].asJsonArray.map { it.asString } }
        val plans = HashMap<Int, Entry>()
        for (e in root["plans"].asJsonArray) {
            val o = e.asJsonObject
            val obj = runCatching { Objective.valueOf(o["objective"].asString) }.getOrNull() ?: continue
            val flips = o["flips"].asJsonArray.map { val a = it.asJsonArray; Flip(a[0].asInt, a[1].asInt) }
            val window = o["window"].asJsonArray.map { val a = it.asJsonArray; a[0].asInt..a[1].asInt }
            if (flips.isNotEmpty() && window.size == flips.size) plans[key(o["layout"].asInt, o["rotation"].asString, o["closed"].asInt, obj)] = Entry(flips, o["solvedAt"].asInt, window)
        }
        return Table(layouts, plans)
    }

    fun load() { table }
    fun layoutOf(rows: List<String>) = table?.layouts?.indexOfFirst { it == rows } ?: -1
    fun lookup(layout: Int, rot: String, closed: Int, obj: Objective) = if (layout < 0) null else table?.plans?.get(key(layout, rot, closed, obj))
}

object WaterBoardSolver {
    private val dropdown = DropdownSetting("Water Board", desc = "Shows settings for the water board puzzle solver.")
    private val on = BooleanSetting("Water Board Solver", true, desc = "Works the lever timings out from the board, and again whenever a flip goes differently or the server lags.").withDependency { dropdown.value }
    private val lead = NumberSetting("Reaction Time", 400, 150..1000, 50, desc = "How long you need from seeing a time to clicking: nothing is planned sooner than this.", unit = "ms").withDependency { dropdown.value && on.value }
    private val tracer = BooleanSetting("Water Tracer", true, desc = "A line to the next lever, and on from it to the one after.").withDependency { dropdown.value && on.value }
    private val firstColor = ColorSetting("Tracer Color First", Colors.MINECRAFT_GREEN, true, desc = "The line to the next lever.").withDependency { dropdown.value && on.value && tracer.value }
    private val secondColor = ColorSetting("Tracer Color Second", Colors.MINECRAFT_GOLD, true, desc = "The line from the next lever to the one after.").withDependency { dropdown.value && on.value && tracer.value }
    private val showSim = BooleanSetting("Show Simulated Water", false, desc = "Draws the water the solver thinks is on the board, and where the server disagreed lately. For checking it.").withDependency { dropdown.value && on.value }
    private val objective = SelectorSetting("Water Board Plan", Objective.SAFEST, desc = "What the plan is chosen for. Fastest: the soonest solve if nothing goes off (it often does: the server's random water ticks and clicks a tick off break it about half the time). Safest: the soonest solve that still solves when those happen (about 97% first try). Easiest: few clicks and little walking. Balanced: Safest with fewer clicks and more room between them.", Objective.entries).withDependency { dropdown.value && on.value }
    private val clickSound = BooleanSetting("Click Sound", true, desc = "A ding on the tick to click the next lever.").withDependency { dropdown.value && on.value }

    private const val ROOM = "Water Board"
    private class Ev(val ms: Double, val kind: Int, val a: Int, val b: Int)
    private class Planned(val plan: Plan, val rest: List<Flip>, val old: Plan?)
    private val inbox = ConcurrentLinkedQueue<Ev>()
    @Volatile private var frame: RoomFrame? = null
    private val leverPowered = arrayOfNulls<Boolean>(7)
    private var room: DungeonRoom? = null; private var tracker: Tracker? = null
    private var todo: MutableList<Flip> = ArrayList(); private var solveAt = WaterSim.NONE
    private var windowOf: Map<Flip, IntRange> = emptyMap()
    private var jobArrivals = 0; private var held = false; private var jobUntouched = false; private var lastGates = -1
    private var seenFlips = 0; private var job: Future<Planned>? = null; private var jobFirst: IntArray? = null
    private var backups: Backups? = null; private var jobBase: WaterSim? = null
    private var jobCommitted: List<Flip> = emptyList(); private var dirty = true; private var lastPlanMs = 0.0
    private var failedSearches = 0; private var failedSource = false; private var layout = -1
    private var planFor: Objective? = null; private var dinged: Flip? = null; private var timed = false
    private var clickTicks = -1.0; private val clickMs = DoubleArray(7) { Double.NaN }
    private val spacing = Planner.Spacing(); private val planner = Planner(spacing)
    private val coordinator = Executors.newSingleThreadExecutor { r -> Thread(r, "ec-waterboard").apply { isDaemon = true } }
    private var offIn = java.lang.ref.WeakReference<Any?>(null)

    fun install() {
        listOf(dropdown, on, lead, objective, clickSound, tracer, firstColor, secondColor, showSim).forEach(PuzzleSolvers::registerSetting)
        coordinator.execute { PlanTable.load() }
        on<LevelEvent.Load> { EngineerClient.safely("water board reset") { reset(); timed = false } }
        onReceive<ClientboundBlockUpdatePacket> { frame?.let { packet(it, pos, blockState) } }
        onReceive<ClientboundSectionBlocksUpdatePacket> { val f = frame ?: return@onReceive; runUpdates { p, s -> packet(f, p, s) } }
        on<UseItemOnPostEvent> { EngineerClient.safely("water board click") {
            val f = frame ?: return@safely; val p = hitResult.blockPos; val rx = f.roomX(p); val rz = f.roomZ(p)
            for (i in Geometry.LEVER_POS.indices) Geometry.LEVER_POS[i].let { if (it[0] == rx && it[1] == p.y && it[2] == rz) clickMs[i] = nowMs() }
        } }
        on<TickEvent.End> { EngineerClient.safely("water board tick") { tick() } }
        on<RenderExtractEvent> { EngineerClient.safely("water board render") { render(this) } }
        SubscribeWhile.add(this, { if (offIn.get() !== mc.level) { reset(); timed = false } }, { reset(); offIn = java.lang.ref.WeakReference(mc.level) }) { PuzzleSolvers.enabled }
    }

    private fun solved() = Puzzle.WATER_BOARD.status == PuzzleStatus.Completed
    private fun active() = on.value && PuzzleSolvers.enabled && DungeonUtils.inDungeons && !solved()
    private fun nowMs() = System.nanoTime() / 1e6
    private fun reset() {
        frame = null; room = null; tracker = null; todo = ArrayList(); solveAt = WaterSim.NONE; windowOf = emptyMap()
        seenFlips = 0; job?.cancel(true); job = null; jobBase = null; backups?.cancel(); backups = null; dirty = true; inbox.clear(); leverPowered.fill(null)
        failedSearches = 0; clickMs.fill(Double.NaN); layout = -1; planFor = null; dinged = null; held = false; jobUntouched = false
    }
    private fun untouched(tr: Tracker) = tr.arrivals.isEmpty() && !tr.head.moving() && tr.head.cells.none { it >= 0 }
    private fun shift(d: Int) {
        if (d == 0 || todo.isEmpty()) return
        todo = todo.mapTo(ArrayList()) { Flip(it.tick + d, it.lever) }
        windowOf = windowOf.entries.associate { (f, w) -> Flip(f.tick + d, f.lever) to w }
        if (solveAt != WaterSim.NONE) solveAt += d
    }
    private fun startingAt(flips: List<Flip>, t: Int) = if (flips.isEmpty()) flips else flips.map { Flip(it.tick - flips[0].tick + t, it.lever) }

    private fun packet(f: RoomFrame, pos: BlockPos, state: BlockState) {
        val x = f.roomX(pos); val y = pos.y; val z = f.roomZ(pos)
        if (z == Geometry.PLANE_Z && x in Geometry.BX0..Geometry.BX1 && y in Geometry.BY0..82) {
            inbox.add(Ev(nowMs(), 0, (y - Geometry.Y0) * 23 + (x - Geometry.X0), when { state.block == Blocks.WATER -> state.getValue(LiquidBlock.LEVEL); state.isAir -> WaterSim.AIR; else -> WaterSim.SOLID }))
            return
        }
        if (state.block == Blocks.LEVER) for (i in Geometry.LEVER_POS.indices) {
            val p = Geometry.LEVER_POS[i]
            if (x == p[0] && y == p[1] && z == p[2]) {
                val pw = state.getValue(LeverBlock.POWERED)
                if (leverPowered[i] != null && leverPowered[i] != pw) inbox.add(Ev(nowMs(), 1, i, 0))
                leverPowered[i] = pw; return
            }
        }
    }

    private fun tick() {
        if (!timed && DungeonUtils.inDungeons && solved()) { timed = true; PuzzleSolvers.onPuzzleComplete(ROOM) }
        if (!active()) { if (tracker != null) reset(); return }
        val r = DungeonUtils.currentRoom?.takeIf { it.data?.name == ROOM }
        if (r != null && r !== room) { reset(); room = r }
        val rm = room ?: return
        val f = frame ?: RoomFrame.of(rm)?.also { frame = it } ?: return
        val level = mc.level ?: return
        if (tracker == null) {
            for (i in Geometry.LEVER_POS.indices) {
                val st = level.getBlockState(f.toWorld(Geometry.LEVER_POS[i]))
                leverPowered[i] = if (st.block == Blocks.LEVER) st.getValue(LeverBlock.POWERED) else null
            }
            val read = readBoard(f) ?: return
            tracker = Tracker(read.first, read.second, nowMs()); inbox.clear(); dirty = true
            EngineerClient.logger.info("[ec] water board: board $layout, ${read.first.slotCell.size} lever blocks, gates closed ${Integer.toBinaryString(read.second.closed)}, ${if (read.second.cells.any { it >= 0 }) "water on it" else "dry"}")
        }
        val tr = tracker!!
        while (true) {
            val e = inbox.poll() ?: break
            if (e.kind == 0) tr.cell(e.ms, e.a, e.b)
            else {
                tr.lever(e.ms, e.a); dirty = true
                val c = clickMs[e.a]
                if (!c.isNaN() && e.ms - c in 0.0..1500.0) {
                    val d = tr.now(e.ms) - tr.now(c).toDouble()
                    clickTicks = if (clickTicks < 0) d else 0.7 * clickTicks + 0.3 * d; clickMs[e.a] = Double.NaN
                }
            }
        }
        val now = nowMs(); tr.advance(now)
        val gates = readGates(f)
        if (gates != lastGates) { lastGates = gates; dirty = true; if (held) { todo = ArrayList(); solveAt = WaterSim.NONE; windowOf = emptyMap(); held = false } }
        tr.gates(now, gates, untouched(tr))
        if (planFor != null && planFor != objective.value) { backups?.cancel(); backups = null; todo = ArrayList(); solveAt = WaterSim.NONE; windowOf = emptyMap(); job?.cancel(true); job = null; dirty = true }
        managePlan(tr, now, f)
        if (clickSound.value && !held) {
            val next = todo.firstOrNull()
            if (next != null && next != dinged && next.tick - clickTick(tr) <= 0) { dinged = next; playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f) }
        }
    }

    private fun latencyTicks() = if (clickTicks >= 0) clickTicks else ServerUtils.averagePing / 50.0 + 1.0
    private fun clickTick(tr: Tracker) = tr.now(nowMs()) + latencyTicks().roundToInt()
    private fun seconds(ticks: Int): String { val c = ticks * 5; return "${c / 100}.${c / 10 % 10}${c % 10}" }

    private fun managePlan(tr: Tracker, now: Double, f: RoomFrame) {
        val arr = tr.arrivals
        if (arr.size != seenFlips) {
            if (seenFlips == 0 && held && todo.isNotEmpty()) shift(arr[0].first - todo[0].tick)
            held = false
            var instant = false
            for (i in seenFlips until arr.size) {
                val (t, lv) = arr[i]; val k = todo.indexOfFirst { it.lever == lv && abs(it.tick - t) <= 40 }
                val b = backups; val w = b?.let { windowOf[it.next] }
                val off = k >= 0 && b != null && w != null && todo[k] == b.next && b.plan == todo && t - b.next.tick !in w
                if (k >= 0) todo.removeAt(k)
                instant = off && adoptBackup(tr, b!!.byTick[t])
            }
            seenFlips = arr.size; dirty = !instant; failedSearches = 0
        }
        if (failedSearches > 0 && tr.head.sourceOn != failedSource) failedSearches = 0
        job?.takeIf { it.isDone }?.let { j ->
            job = null; val p = runCatching { j.get() }.getOrNull(); val base = jobBase
            if (p != null && base != null && jobArrivals == arr.size) {
                val committed = jobCommitted.filter { c -> todo.any { it == c } }
                val rest = if (jobUntouched) startingAt(todo, base.time + 1) else todo.filter { it.tick > base.time }
                val obj = planFor ?: Objective.FASTEST
                val old = if (rest.isEmpty()) null else if (rest == p.rest) p.old else planner.score(base, rest, objective = obj)
                val pick = Replan.pick(old, p.plan, planner.reachable(p.plan.flips, base.time + 1, jobFirst))
                todo = (committed + pick.flips).sortedBy { it.tick }.toMutableList(); solveAt = pick.solvedAt
                windowOf = committed.associateWith { -2..2 } + pick.flips.zip(pick.window).toMap()
                if (solveAt == WaterSim.NONE) { failedSearches++; failedSource = base.sourceOn } else failedSearches = 0
            }
        }
        val untouched = untouched(tr)
        if (untouched && todo.isEmpty() && job == null) {
            val obj = objective.value
            PlanTable.lookup(layout, tr.geo.rotation, tr.head.closed, obj)?.at(clickTick(tr))?.let { p ->
                todo = p.flips.toMutableList(); solveAt = p.solvedAt; windowOf = p.flips.zip(p.window).toMap(); planFor = obj; dirty = false; lastPlanMs = now
            }
        }
        held = untouched && todo.isNotEmpty()
        if (held) shift(clickTick(tr) - todo[0].tick)
        val tNow = tr.now(now)
        val gone = todo.filter { it.tick + (windowOf[it]?.last ?: 0) + 6 < tNow }
        if (gone.isNotEmpty()) {
            val b = backups; val missed = b != null && b.plan == todo && gone == listOf(b.next)
            todo.removeAll(gone.toSet())
            if (!(missed && adoptBackup(tr, b!!.byTick[Backups.MISSED]))) dirty = true
        }
        if (solveAt == WaterSim.NONE && (todo.isNotEmpty() || tr.head.sourceOn || arr.isNotEmpty())) dirty = true
        if (failedSearches >= 2) dirty = false
        if (tr.head.closed == 0 && !tr.head.moving()) { todo.clear(); return }
        if (job == null && (dirty || (failedSearches < 2 && !(held && solveAt != WaterSim.NONE) && now - lastPlanMs > 3000))) {
            val refresh = !dirty && solveAt != WaterSim.NONE
            val budget = if (untouched) 2500L else if (solveAt == WaterSim.NONE) 1000L else 350L
            val leadTicks = leadTicks(); val ahead = Replan.ahead(leadTicks, budget, untouched)
            val target = tNow + ahead; val committed = if (untouched) emptyList() else todo.filter { it.tick <= target }
            val base = tr.head.copy(); val bits = HashMap<Int, Int>()
            for (fl in committed) if (fl.tick > base.time) bits.merge(fl.tick, 1 shl fl.lever) { a, b -> a xor b }
            while (base.time < target) base.step(bits[base.time + 1] ?: 0)
            val rest = if (untouched) todo else todo.filter { it.tick > target }
            val seeds = if (untouched) listOf(startingAt(rest, base.time + 1)) else listOf(rest, rest.map { Flip(maxOf(it.tick, target + 1), it.lever) })
            jobCommitted = committed; jobUntouched = untouched; jobArrivals = arr.size
            jobBase = base; dirty = false; lastPlanMs = now
            val first = if (untouched) null else Replan.reach(spacing, base.time + 1, committed.maxByOrNull { it.tick },
                mc.player?.let { pl -> val rx = f.roomX(pl.blockPosition()); val rz = f.roomZ(pl.blockPosition()); IntArray(7) { lv -> spacing.from(rx + 0.5, rz + 0.5, lv) } })
            jobFirst = first
            val obj = objective.value; planFor = obj; val kept = if (untouched) seeds[0] else rest
            job = coordinator.submit<Planned> {
                Planned(planner.plan(base, seeds, budget, Random.Default, first, threads = if (refresh) 1 else Planner.THREADS, objective = obj, iterations = Planner.iterations(budget, obj)),
                    kept, if (kept.isEmpty()) null else planner.score(base, kept, objective = obj))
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

    private fun readBoard(f: RoomFrame): Pair<Geometry, WaterSim>? {
        val level = mc.level ?: return null
        fun st(x: Int, y: Int, z: Int) = level.getBlockState(f.toWorld(x, y, z))
        val rows = ArrayList<String>()
        for (y in Geometry.BY1 downTo Geometry.BY0) {
            val sb = StringBuilder()
            for (x in Geometry.BX0..Geometry.BX1) {
                val a = st(x, y, 26); val b = st(x, y, 27); val pist = st(x, y, 28).block == Blocks.STICKY_PISTON
                if (pist && (a.block == Blocks.MOVING_PISTON || b.block == Blocks.MOVING_PISTON)) return null
                val ta = slotChar(a.block); val tb = slotChar(b.block)
                sb.append(when { pist && ta != null -> ta; pist && tb != null && (a.isAir || a.block == Blocks.WATER) -> tb.lowercaseChar(); a.isAir || a.block == Blocks.WATER -> '.'; else -> '#' })
            }
            rows += sb.toString()
        }
        if (rows.sumOf { r -> r.count { it.uppercaseChar() in Geometry.SLOT_CHARS } } < 10) return null
        layout = PlanTable.layoutOf(rows)
        val (g, inn) = Geometry.parse(rows, f.rotation)
        val water = IntArray(g.w * g.h) { -1 }
        for (c in water.indices) {
            val x = g.x(c); val y = g.y(c)
            if (x in Geometry.BX0..Geometry.BX1 && y in Geometry.BY0..82) st(x, y, 26).takeIf { it.block == Blocks.WATER }?.let { water[c] = it.getValue(LiquidBlock.LEVEL) }
        }
        val closed = readGates(f)
        val sim = if (water.none { it >= 0 }) WaterSim.fresh(g, inn, closed) else {
            var wet = 0; for (o in g.outletCell.indices) if (water[g.outletCell[o]] >= 0) wet = wet or (1 shl o)
            WaterSim.observed(g, inn, closed, water, water[g.source] >= 0, wet, 0)
        }
        return g to sim
    }

    private fun slotChar(b: Block) = when (b) {
        Blocks.QUARTZ_BLOCK -> 'Q'; Blocks.GOLD_BLOCK -> 'G'; Blocks.COAL_BLOCK -> 'C'
        Blocks.DIAMOND_BLOCK -> 'D'; Blocks.EMERALD_BLOCK -> 'E'; Blocks.TERRACOTTA -> 'T'; else -> null
    }

    private fun readGates(f: RoomFrame): Int {
        val level = mc.level ?: return 0; var c = 0
        for (o in Geometry.GATE_Z.indices) if (!level.getBlockState(f.toWorld(15, 56, Geometry.GATE_Z[o])).isAir) c = c or (1 shl o)
        return c
    }

    private fun render(event: RenderExtractEvent) {
        if (!active() || DungeonUtils.currentRoomName != ROOM) return
        val f = frame ?: return; val tr = tracker ?: return; val now = clickTick(tr)
        if (showSim.value) {
            val s = tr.head; val g = tr.geo
            for (c in s.cells.indices) {
                val v = s.cells[c]; if (v < 0) continue
                val p = f.toWorld(g.x(c), g.y(c), 26)
                val h = if (v and 15 >= 8 || v and 15 == 0) 0.9 else 0.9 * (8 - (v and 15)) / 8.0
                event.drawWireFrameBox(AABB(p.x + 0.2, p.y + 0.0, p.z + 0.2, p.x + 0.8, p.y + h, p.z + 0.8), Colors.MINECRAFT_AQUA, 1f, false)
            }
        }
        if (todo.isEmpty()) return
        if (tracer.value) {
            val first = todo[0].lever
            event.drawTracer(f.leverCenters[first], firstColor.value, false)
            if (todo.size > 1 && todo[1].lever != first) event.drawLine(listOf(f.leverCenters[first], f.leverCenters[todo[1].lever]), secondColor.value, false)
        }
        val from = if (held) todo[0].tick else now; val stacked = IntArray(7)
        for (fl in todo) {
            val c = f.leverCenters[fl.lever]; val ticks = fl.tick - from
            event.drawText(if (ticks <= 0) "§a§lCLICK ME!" else "§e${seconds(ticks)}s", Vec3(c.x, c.y + 1.0 + 0.5 * stacked[fl.lever]++, c.z), 1f, true)
        }
        if (solveAt != WaterSim.NONE) {
            val left = if (held) solveAt - todo[0].tick else solveAt - tr.now(nowMs())
            event.drawText("§bsolved in ${seconds(maxOf(0, left))}s", f.solvePos, 1.2f, false)
        }
    }

    private class RoomFrame(val rotation: String, private val cx: Int, private val cz: Int) {
        val leverCenters = Array(7) { val p = toWorld(Geometry.LEVER_POS[it]); Vec3(p.x + 0.5, p.y + 0.5, p.z + 0.5) }
        val solvePos = toWorld(15, 80, 25).let { Vec3(it.x + 0.5, it.y + 0.5, it.z + 0.5) }
        fun toWorld(r: IntArray) = toWorld(r[0], r[1], r[2])
        fun toWorld(x: Int, y: Int, z: Int) = when (rotation) {
            "NORTH" -> BlockPos(-x + cx, y, -z + cz); "WEST" -> BlockPos(-z + cx, y, x + cz)
            "SOUTH" -> BlockPos(x + cx, y, z + cz); else -> BlockPos(z + cx, y, -x + cz)
        }
        private val turn = when (rotation) { "NORTH" -> 0; "WEST" -> 1; "SOUTH" -> 2; else -> 3 }
        fun roomX(p: BlockPos) = when (turn) { 0 -> cx - p.x; 1 -> p.z - cz; 2 -> p.x - cx; else -> cz - p.z }
        fun roomZ(p: BlockPos) = when (turn) { 0 -> cz - p.z; 1 -> cx - p.x; 2 -> p.z - cz; else -> p.x - cx }
        companion object {
            fun of(room: DungeonRoom): RoomFrame? {
                val rot = room.rotation?.name ?: return null; val clay = room.clayPos ?: return null
                val f = RoomFrame(rot, clay.x, clay.z); val probe = room.getRealCoords(BlockPos(15, 60, 5))
                return if (probe == BlockPos.ZERO || probe != f.toWorld(15, 60, 5)) null else f
            }
        }
    }
}
