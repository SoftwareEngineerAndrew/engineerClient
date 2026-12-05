package com.devgineerclient.practice

import com.engineerclient.p3sim.Bows
import com.devgineerclient.practice.I4Geometry.Aim
import com.devgineerclient.practice.I4Geometry.Board
import com.devgineerclient.practice.I4Geometry.StanceGeometry
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

// i4 board state + NOW/NEXT aims, picked from current StanceGeometry's aims (never computes geometry). Client thread; cheap (9 cells, <=18 aims), reruns every event.
// Clock = board's (I4Aims): server ticks (1 unbundled ping each, Hypixel + P3 Sim) so lag/freeze stretch nothing; client ticks only while no ping.
// Board (Hypixel recordings, ~/Cluade/maxor-work/i4lag): hit counts the tick arrow lands; next target drawn then, uniform over uncounted; only its emerald
// waits for attempt's 10-server-tick grid (1-10t). Hit on not-yet-shown target counts too. Hit on shown -> blue 1t later. Strikes before attempt's
// first emerald don't count. Arrows tick in spawn order.
// Policy (sim vs recordings, ~/Cluade/maxor-work/i4sim: 4.1 s from first emerald vs 5.4 s): u = P(cell uncounted), pi = P(cell is target now).
// Arrow en route counts as landed when seen (strike: cell + impact from I4Arrows); strike on shown cell still lit ALLOW t after expected blue = miss, taken back.
// Pick: before first emerald -> middle row; shown target w/ no arrow en route -> its best aim, 1 volley (Terror: its row);
// else aim with max pi, +0.03 last NOW's row, +0.03 middle row. Terror (10 Hydra stacks = whole row/volley): row aims only (see candidates).
// NEXT = same pick after NOW's volley lands as aimed (shown target certain, others at ROW_Q): where to go during cooldown.
class I4Solver {
    private val u = DoubleArray(9) { 1.0 }
    private val pi = DoubleArray(9)
    var started = false; private set
    var lit = -1; private set
    // own "completed a device!" while at board: nothing to aim until a target lights again
    var complete = false; private set
    private var completedAt = 0
    private var marked = 0
    private var lastBoard = Int.MIN_VALUE / 2
    // stepped off plate in last few t (I4Aims): device drops attempt (lit cell -> blue uncounted, as P3 Sim models), so blue w/o our arrow = reset, not hit
    var offPlate = false

    // cell -1 = misses board; verify = shown cell it's on (counts as hit until deadline; still lit then = miss)
    class Strike(val key: Long, var cell: Int, var impact: Int, val seq: Int) {
        var verify = -1
        var deadline = 0
    }
    private val pending = ArrayList<Strike>()
    private var seq = 0

    // board with every pending strike landed (aims picked from this)
    private val vu = DoubleArray(9); private val vpi = DoubleArray(9)
    private var dirty = true
    private var lastNowRow = -1

    class Counts { var lights = 0; var blues = 0; var strikes = 0; var rollbacks = 0 }
    var counts = Counts(); private set
    var ended: Counts? = null

    fun reset() {
        u.fill(1.0); pi.fill(0.0); started = false; lit = -1; complete = false; marked = 0; lastBoard = Int.MIN_VALUE / 2
        pending.clear(); dirty = true; lastNowRow = -1; counts = Counts(); ended = null; planned = null
    }

    fun completed(now: Int) { complete = true; completedAt = now; dirty = true }

    fun emerald(i: Int, now: Int) {
        if (complete && !((marked shr i) and 1 == 1 && now - completedAt > CATCH_UP)) {
            // The board catching up after your completion line (its last light or blue can come after it).
            lit = i; lastBoard = now
            return
        }
        val view = view()
        val restart = !started || complete || (marked shr i) and 1 == 1 ||
            (view.first[i] <= 0.05 && pending.none { it.cell == i }) ||
            (lit < 0 && now - lastBoard > DARK)
        if (restart) {
            if (started) { ended = counts; counts = Counts() }
            started = true; complete = false; u.fill(1.0); marked = 0
            // Before the attempt's first emerald nothing counted.
            pending.removeAll { it.impact < now }
        } else {
            // hits landed before it showed count toward it; arrow due 1t earlier on this cell = still in flight (predictions run 1t early sometimes)
            commitWhere { it.impact < now && !(it.cell == i && it.impact >= now - 1) }
        }
        counts.lights++
        lit = i; lastBoard = now
        pi.fill(0.0); pi[i] = 1.0; u[i] = 1.0
        for (p in pending) if (p.cell == i) { p.verify = i; p.deadline = maxOf(p.deadline, deadline(maxOf(p.impact, now))) }
        dirty = true
    }

    fun blue(i: Int, now: Int) {
        counts.blues++
        if (lit == i) lit = -1
        lastBoard = now
        if (!started) return
        if (offPlate && !complete && pending.none { it.cell == i }) {
            // attempt dropped: next emerald starts new one
            ended = counts; counts = Counts().also { it.blues = 1 }
            started = false; u.fill(1.0); pi.fill(0.0); marked = 0; pending.clear(); dirty = true
            return
        }
        marked = marked or (1 shl i)
        if (complete) return
        // first strike on it turned it blue; earlier ones (earlier t or seq) landed while target, count as they were
        val hit = pending.filter { it.cell == i }.minWithOrNull(ORDER)
        pending.removeAll { it.cell == i }
        if (hit != null) commitWhere { ORDER.compare(it, hit) < 0 } else commitWhere { it.verify < 0 && it.impact < now - 1 }
        u[i] = 0.0
        if (lit >= 0) {
            // next target's emerald came first (same t): it is the target regardless of draw
            normalize(u); pi.fill(0.0); pi[lit] = 1.0
        } else redraw(u, pi)
        if (marked == 0x1ff) marked = 0
        dirty = true
    }

    fun tick(now: Int) {
        if (pending.isEmpty()) return
        val it = pending.iterator()
        var changed = false
        val done = ArrayList<Strike>(0)
        while (it.hasNext()) {
            val p = it.next()
            if (p.verify >= 0) {
                if (lit == p.verify && now > p.deadline) { it.remove(); counts.rollbacks++; changed = true }
                else if (lit != p.verify && now > p.impact + 1) { it.remove(); done += p; changed = true }
            } else if (now > p.impact + 2) { it.remove(); done += p; changed = true }
        }
        for (p in done) commit(p)
        if (changed) dirty = true
    }

    // cell -1 = none; counts as landed now. same key replaces (better prediction from arrow's own packets)
    fun strike(key: Long, cell: Int, impact: Int) {
        val p = pending.firstOrNull { it.key == key } ?: Strike(key, cell, impact, seq++).also { pending += it; counts.strikes++ }
        p.cell = cell; p.impact = impact
        p.verify = if (started && !complete && lit >= 0 && cell == lit) lit else -1
        p.deadline = deadline(impact)
        pending.sortWith(ORDER)
        dirty = true
    }

    // hit -> blue 1t later; ALLOW t slack for packet bunching
    private fun deadline(impact: Int) = impact + 1 + ALLOW

    private inline fun commitWhere(cond: (Strike) -> Boolean) {
        val due = pending.filter(cond)
        pending.removeAll(due.toSet())
        for (p in due) commit(p)
    }

    private fun commit(p: Strike) { if (started && p.cell >= 0) strike(u, pi, p.cell, 1.0) }

    private fun view(): Pair<DoubleArray, DoubleArray> {
        if (dirty) {
            u.copyInto(vu); pi.copyInto(vpi)
            if (started) for (p in pending) if (p.cell >= 0) strike(vu, vpi, p.cell, 1.0)
            dirty = false
        }
        return vu to vpi
    }

    class Pick(val now: Aim?, val next: Aim?)

    // memo: same board+geometry+settings -> same plan
    private var planned: Pick? = null; private var plannedGeo: StanceGeometry? = null; private var plannedNext = false
    private var plannedLit = -2; private var plannedStarted = false
    private val plannedU = DoubleArray(9); private val plannedPi = DoubleArray(9)

    fun plan(geo: StanceGeometry?, showNext: Boolean): Pick {
        if (geo == null || complete) return Pick(null, null)
        val (vu, vpi) = view()
        val last = planned
        if (last != null && geo === plannedGeo && showNext == plannedNext && lit == plannedLit && started == plannedStarted &&
            vu.contentEquals(plannedU) && vpi.contentEquals(plannedPi)) return last
        val p = choose(geo, showNext, vu, vpi)
        planned = p; plannedGeo = geo; plannedNext = showNext; plannedLit = lit; plannedStarted = started
        vu.copyInto(plannedU); vpi.copyInto(plannedPi)
        return p
    }

    private fun choose(geo: StanceGeometry, showNext: Boolean, vu: DoubleArray, vpi: DoubleArray): Pick {
        val all = candidates(geo.aims, vu)
        if (all.isEmpty()) return Pick(null, null)
        if (!started) {
            val mid = all.maxWithOrNull(compareBy({ Math.round(1000 * it.bestChance * it.cells.count { c -> c / 3 == 1 }) }, { it.spots }))
            lastNowRow = mid?.row ?: -1
            return Pick(mid, null)
        }
        val shown = lit >= 0 && vpi[lit] > 0.5
        val now = if (shown) {
            val target = lit
            val rest = (0 until 9).filter { it != target && vu[it] > 0.5 }
            fun expected(cells: List<Int>): Double { var e = 0.0; for (k in cells.indices) if (rest.size - k > 0) e += 1.0 / (rest.size - k); return e }
            all.filter { it.has(target) }.maxWithOrNull(compareBy({ a ->
                Math.round(1000 * a.bestChance * (1 + expected(a.order.toList().dropWhile { c -> c != target }.drop(1).filter { c -> c in rest })))
            }, { it.spots }))
        } else guess(all, vpi, lastNowRow)
        if (now != null) lastNowRow = now.row
        if (now == null || !showNext) return Pick(now, null)
        // NEXT: NOW's volley lands as aimed: shown target hit, its other cells at ROW_Q
        val u2 = vu.copyOf(); val pi2 = vpi.copyOf()
        for (c in now.order) strike(u2, pi2, c, if (shown && c == lit) 1.0 else if (now.size == 3) ROW_Q[c % 3] else now.bestChance)
        val next = guess(candidates(geo.aims, u2), pi2, now.row)
        return Pick(now, next?.takeIf { it.mask != now.mask })
    }

    // Hydra Strike (whole row/volley): row aims only, unless every row has <=1 possibly-uncounted cell -> any aim
    private fun candidates(all: List<Aim>, u: DoubleArray): List<Aim> {
        val rows = all.filter { it.size == 3 && it.row >= 0 }
        if (rows.size < 3) return all
        val onePerRow = (0 until 3).all { r -> (0 until 3).count { c -> u[r * 3 + c] > 0.05 } <= 1 }
        return if (onePerRow) all else rows
    }

    private fun guess(all: List<Aim>, pi: DoubleArray, row: Int): Aim? =
        all.maxWithOrNull(compareBy({ a ->
            val r = a.row
            Math.round(1000 * (a.bestChance * a.cells.sumOf { pi[it] } + (if (r >= 0 && r == row) 0.03 else 0.0) + (if (r == 1) 0.03 else 0.0)))
        }, { it.spots }))?.takeIf { a -> a.cells.sumOf { pi[it] } > 1e-6 }

    fun describe(): String {
        val (vu, vpi) = view()
        return "lit=$lit pi=${vpi.joinToString(",") { "%.2f".format(it) }} u=${vu.joinToString(",") { "%.2f".format(it) }} pending=${pending.size}"
    }

    companion object {
        // row-volley per-cell hit rate by column R/C/L (x 64/66/68), from recordings; for volleys not yet airborne
        private val ROW_Q = doubleArrayOf(0.67, 0.73, 0.54)
        // next emerald always <=1 10t grid period after a count; dark longer (server t) = attempt reset
        private const val DARK = 20
        // t after expected blue before shown-cell strike is taken back
        private const val ALLOW = 4
        // after own completion line, board's last light/blue can still arrive (1-2t in recordings)
        private const val CATCH_UP = 20
        private val ORDER = compareBy<Strike>({ it.impact }, { it.seq })

        fun strike(u: DoubleArray, pi: DoubleArray, c: Int, q: Double) {
            val h = q * pi[c]
            if (h <= 0.0) return
            pi[c] -= h; u[c] -= h
            var rest = 0.0
            for (o in 0 until 9) if (o != c) rest += u[o]
            if (rest > 0) for (o in 0 until 9) if (o != c) pi[o] += h * u[o] / rest
            val sum = u.sum()
            if (sum in 1e-9..1.0) for (o in 0 until 9) u[o] /= sum
        }

        private fun normalize(u: DoubleArray) {
            val sum = u.sum()
            if (sum < 1.0 && sum > 1e-9) for (o in 0 until 9) u[o] /= sum
        }

        fun redraw(u: DoubleArray, pi: DoubleArray) {
            normalize(u)
            val s2 = u.sum()
            for (o in 0 until 9) pi[o] = if (s2 > 0) u[o] / s2 else 0.0
        }
    }
}

// Arrows en route to board from packets (client thread) -> strikes for I4Solver as soon as known; board clock.
// Own: main arrow's spawn data = shooter entity id (Hypixel's other volley arrows carry own id, P3 Sim's 0); whole volley rebuilt as server flies it (p3sim.ShotPlan).
// Hypixel spawn packet = arrow after 1st tick, pos floored to 1/32 (+1/64 recentres), vel v0; next move k*v0 (k = 1 + 0.01*Hydra stacks).
// Hydra Strike's 2 arrows: that move turned ±8° from same point. Terminator side arrows: 0.5 below, look ±5.5°, same speed, one gravity step given back.
// Each flown per tick onto board boxes (I4Geometry.landing). P3 Sim spawn packets carry exact start + next move.
// Refine from own packets (only source for teammates' arrows, which count too): Hypixel's 1st motion after spawn = vel after 1st move m -> move = (m+g)/0.99.
// Volley's other arrows spawn at its point in its tick (<=1t later); Duplex copies come 3-5t later as separate arrows.
class I4Arrows(private val solver: I4Solver) {
    private class Tracked(val id: Int, val x: Double, val y: Double, val z: Double, val vx: Double, val vy: Double, val vz: Double, val tick: Int,
                          val volley: Volley?) {
        var known = false
    }

    private class Volley(val mainId: Int, val x: Double, val y: Double, val z: Double, val tick: Int) {
        val keys = ArrayList<Long>(); val crossX = ArrayList<Double>(); val crossY = ArrayList<Double>(); val refined = ArrayList<Boolean>()
    }

    private val arrows = HashMap<Int, Tracked>()
    private val volleys = ArrayList<Volley>()

    var lastVolley: String? = null

    fun clear() { arrows.clear(); volleys.clear() }

    fun added(id: Int, x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, data: Int, me: Int, now: Int,
              board: Board, bow: String, stacks: Int, sim: Boolean) {
        if (!watched(x, y, z)) return
        // Hypixel positions floored to 1/32
        val q = if (sim) 0.0 else 1.0 / 64
        val px = x + q; val py = y + q; val pz = z + q
        arrows.entries.removeIf { now - it.value.tick > 40 }
        volleys.removeIf { now - it.tick > 40 }
        if (data == me) {
            val k = 1 + 0.01 * stacks
            // next move: P3 Sim spawn packet has it; Hypixel's = arrow after 1st tick
            val mx = if (sim) vx else k * vx; val my = if (sim) vy else k * vy; val mz = if (sim) vz else k * vz
            val v = Volley(id, px, py, pz, now)
            volleys += v
            arrows[id] = Tracked(id, px, py, pz, vx, vy, vz, now, v).also { it.known = true }
            val parts = ArrayList<String>()
            fun slot(name: String, fx: Double, fy: Double, fz: Double, ax: Double, ay: Double, az: Double) {
                val key = id.toLong() * 16 + v.keys.size
                val f = I4Geometry.fly(Vec3(fx, fy, fz), Vec3(fx, fy, fz), Vec3(ax, ay, az))
                val (cell, ticks) = land(board, f)
                v.keys += key; v.crossX += f?.crossing?.x ?: Double.NaN; v.crossY += f?.crossing?.y ?: Double.NaN; v.refined += false
                solver.strike(key, cell, now + ticks)
                parts += "$name:$cell@+$ticks"
            }
            slot("main", px, py, pz, mx, my, mz)
            if (stacks >= 10) for ((name, deg) in listOf("h+x" to -8.0, "h-x" to 8.0)) {
                val c = cos(Math.toRadians(deg)); val s = sin(Math.toRadians(deg))
                slot(name, px, py, pz, mx * c - mz * s, my, mx * s + mz * c)
            }
            if (bow == Bows.TERMINATOR) {
                // look from this move: u = (move/k + g)/0.99. side arrows lack noise (~0.1 block off), own packets correct 1t later
                val ux = mx / k / 0.99; val uy = (my / k + 0.05) / 0.99; val uz = mz / k / 0.99
                val ul = sqrt(ux * ux + uy * uy + uz * uz); val ml = sqrt(mx * mx + my * my + mz * mz)
                for ((name, deg) in listOf("t-x" to 5.5, "t+x" to -5.5)) {
                    val c = cos(Math.toRadians(deg)); val s = sin(Math.toRadians(deg))
                    val dx = ux / ul * ml; val dy = uy / ul * ml; val dz = uz / ul * ml
                    slot(name, px, py - 0.5, pz, dx * c - dz * s, dy + 0.05, dx * s + dz * c)
                }
            }
            lastVolley = "id=$id t=$now ${parts.joinToString(" ")}"
            return
        }
        // own volley's other arrow: same/next tick, at its point or 0.5 below
        val mine = volleys.lastOrNull { now - it.tick in 0..1 && id > it.mainId && Math.abs(px - it.x) < 0.3 && Math.abs(pz - it.z) < 0.3 && py - it.y in -0.8..0.3 }
        val t = Tracked(id, px, py, pz, vx, vy, vz, now, mine)
        arrows[id] = t
        if (sim && (vx != 0.0 || vy != 0.0 || vz != 0.0)) known(t, px, py, pz, vx, vy, vz, now, board)
    }

    // Hypixel: 1st new motion after spawn = velocity after 1st move
    fun motion(id: Int, vx: Double, vy: Double, vz: Double, now: Int, board: Board, sim: Boolean) {
        val t = arrows[id] ?: return
        if (sim || t.known) {
            // own main arrow: 1st new motion gives move exactly (k incl.)
            if (!sim && t.volley?.mainId == id && t.volley.refined.isNotEmpty() && !t.volley.refined[0] && !same(vx, vy, vz, t.vx, t.vy, t.vz))
                refine(t.volley, 0, t.x, t.y, t.z, (vx) / 0.99, (vy + 0.05) / 0.99, (vz) / 0.99, now, board)
            return
        }
        if (same(vx, vy, vz, t.vx, t.vy, t.vz) || (vx == 0.0 && vy == 0.0 && vz == 0.0)) return
        known(t, t.x, t.y, t.z, vx / 0.99, (vy + 0.05) / 0.99, vz / 0.99, now, board)
    }

    private fun same(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double) =
        Math.abs(ax - bx) < 1e-6 && Math.abs(ay - by) < 1e-6 && Math.abs(az - bz) < 1e-6

    private fun known(t: Tracked, x: Double, y: Double, z: Double, mx: Double, my: Double, mz: Double, now: Int, board: Board) {
        t.known = true
        val f = I4Geometry.fly(Vec3(x, y, z), Vec3(x, y, z), Vec3(mx, my, mz))
        val v = t.volley
        if (v != null && f != null) {
            // slot = predicted crossing nearest (Terminator side arrows come twice, identical); never main slot (known by id)
            var best = -1; var dist = 0.6
            for (s in 1 until v.keys.size) {
                if (v.refined[s]) continue
                val d = Math.hypot(v.crossX[s] - f.crossing.x, v.crossY[s] - f.crossing.y)
                if (d < dist) { dist = d; best = s }
            }
            if (best >= 0) { refine(v, best, x, y, z, mx, my, mz, now, board); return }
        }
        val (cell, ticks) = land(board, f)
        solver.strike(t.id.toLong() * 16 + 15, cell, t.tick + ticks)
    }

    private fun refine(v: Volley, s: Int, x: Double, y: Double, z: Double, mx: Double, my: Double, mz: Double, now: Int, board: Board) {
        val f = I4Geometry.fly(Vec3(x, y, z), Vec3(x, y, z), Vec3(mx, my, mz))
        val (cell, ticks) = land(board, f)
        v.refined[s] = true
        if (f != null) { v.crossX[s] = f.crossing.x; v.crossY[s] = f.crossing.y }
        solver.strike(v.keys[s], cell, v.tick + ticks)
    }

    private fun land(board: Board, f: I4Geometry.Flight?): Pair<Int, Int> {
        if (f == null) return -1 to 20
        val l = I4Geometry.landing(board, f.crossing)
        return l.cell to f.ticksTo(if (l.depth.isNaN()) 0.5 else l.depth)
    }

    companion object {
        // arrows able to reach board: in front of it, plate room or floor below (teammates shoot up from y 116-118);
        // excludes dispensers behind plate (block centres z 30.1875, 31.1875: their hits on lit cell never counted)
        fun watched(x: Double, y: Double, z: Double): Boolean =
            x in 50.0..80.0 && y in 110.0..142.0 && z in 28.0..49.5 && !(z < 34 && x - floor(x) == 0.5 && y - floor(y) == 0.5)
    }
}
