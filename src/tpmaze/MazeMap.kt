package com.engineerclient.tpmaze

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// Teleport Maze pads in room frame: ADM's pad order + relative coords (TPMazeSolver's list) -> pad numbers identical on all clients regardless of rotation. 28 pads = 7 cells × 4, then END pad 28, START pad 29. Pad drops you on middle of far corner of its 2x2 slab patch (its landing cell).
// Invariants seen in every maze (tools/tpmaze, a week of public ADR runs): pads are two-way pairs (A drops beside B and vice versa), never within one cell; start pairs w/ a cell pad; exactly one final pad leads to end and nothing drops you beside it;
// every landing faces middle of final pad's landing cell; no pad of the cell start leads into goes into final pad's cell. Otherwise random per run.
object MazePads {
    const val END = 28
    const val START = 29
    // Regions that aren't cells: start corridor, end room.
    const val START_AREA = 7
    const val END_AREA = 8

    val FRAMES: Array<IntArray> = arrayOf(
        intArrayOf(4, 12), intArrayOf(4, 6), intArrayOf(10, 12), intArrayOf(10, 6), intArrayOf(4, 20), intArrayOf(4, 14), intArrayOf(10, 20), intArrayOf(10, 14),
        intArrayOf(4, 28), intArrayOf(4, 22), intArrayOf(10, 28), intArrayOf(10, 22), intArrayOf(12, 28), intArrayOf(12, 22), intArrayOf(18, 28), intArrayOf(18, 22),
        intArrayOf(20, 28), intArrayOf(20, 22), intArrayOf(26, 28), intArrayOf(26, 22), intArrayOf(26, 20), intArrayOf(26, 14), intArrayOf(20, 20), intArrayOf(20, 14),
        intArrayOf(26, 12), intArrayOf(26, 6), intArrayOf(20, 12), intArrayOf(20, 6), intArrayOf(15, 14), intArrayOf(15, 12),
    )

    // Landing cell: one across + one along from frame, into its patch.
    val LAND: Array<IntArray> = Array(30) { i ->
        val (x, z) = FRAMES[i].let { it[0] to it[1] }
        intArrayOf(x + if (i == END || x % 8 == 4) 1 else -1, z + if (z % 8 == 6) 1 else -1)
    }

    private val CELL_X0 = intArrayOf(4, 4, 4, 12, 20, 20, 20)
    private val CELL_Z0 = intArrayOf(6, 14, 22, 22, 22, 14, 6)

    fun cell(p: Int): Int = when { p < 28 -> p / 4; p == START -> START_AREA; else -> END_AREA }

    fun padsOf(c: Int): IntRange = c * 4 until c * 4 + 4

    // "1NW".."7SE", "END", "START": cell 1-7 around the U from start's left; N = start's side, W = -x.
    fun label(p: Int): String = when (p) {
        END -> "END"
        START -> "START"
        else -> "${cell(p) + 1}${if (FRAMES[p][1] == CELL_Z0[cell(p)]) 'N' else 'S'}${if (FRAMES[p][0] == CELL_X0[cell(p)]) 'W' else 'E'}"
    }

    // Cell 0-6, START_AREA, END_AREA, or -1 (wall/outside).
    fun regionAt(x: Double, z: Double): Int {
        for (c in 0 until 7) if (x >= CELL_X0[c] && x < CELL_X0[c] + 7 && z >= CELL_Z0[c] && z < CELL_Z0[c] + 7) return c
        if (x >= 11 && x < 20 && z >= 4 && z < 13.5) return START_AREA
        if (x >= 11 && x < 20 && z >= 13.5 && z < 22) return END_AREA
        return -1
    }

    fun landingAt(x: Double, z: Double): Int {
        for (i in 0 until 30) if (abs(x - LAND[i][0] - 0.5) < 0.05 && abs(z - LAND[i][1] - 0.5) < 0.05) return i
        return -1
    }

    // Nearest frame of own cell (or corridor) within reach of its middle, or -1.
    fun padUnder(x: Double, z: Double, reach: Double = 1.5): Int {
        val pads = when (val r = regionAt(x, z)) { in 0 until 7 -> padsOf(r).toList(); START_AREA -> listOf(START); END_AREA -> listOf(END); else -> return -1 }
        return pads.minByOrNull { hypot(x - FRAMES[it][0] - 0.5, z - FRAMES[it][1] - 0.5) }?.takeIf { hypot(x - FRAMES[it][0] - 0.5, z - FRAMES[it][1] - 0.5) <= reach } ?: -1
    }

    // MC yaw (0 -> +z, 90 -> -x) from (x,z) to pad p's landing cell middle.
    fun yawTo(x: Double, z: Double, p: Int): Double = Math.toDegrees(atan2(-(LAND[p][0] + 0.5 - x), LAND[p][1] + 0.5 - z))

    // Cell pads whose landing cells lie on line of sight from land's cell at yaw (±tol°, ahead) = where final pad can be. Empty: looks at no pad -> wasn't a pad teleport.
    fun aim(land: Int, yaw: Double, tol: Double = 0.5): List<Int> {
        val lx = LAND[land][0] + 0.5; val lz = LAND[land][1] + 0.5
        val dx = -sin(Math.toRadians(yaw)); val dz = cos(Math.toRadians(yaw))
        return (0 until 28).filter { p ->
            if (p == land) return@filter false
            val tx = LAND[p][0] + 0.5 - lx; val tz = LAND[p][1] + 0.5 - lz
            if (tx * dx + tz * dz <= 0) return@filter false
            abs(((yawTo(lx, lz, p) - yaw) % 360 + 540) % 360 - 180) <= tol
        }
    }
}

// Party knowledge of one maze: used pairs, final pad, every landing's look (pins final pad). Pad numbers -> any client's knowledge merges as is. Client thread only.
class MazeMap {
    private val partner = IntArray(30) { -1 }
    // Read off a player's own client; else seen from outside (replaced by exact read).
    private val sure = BooleanArray(30)
    private var exitPad = -1
    // Final pad candidates: on every look's line so far, no partner, never landed beside.
    private val candidate = BooleanArray(28) { true }
    private val looks = LinkedHashMap<Int, Double>()

    fun partnerOf(p: Int): Int? = partner[p].takeIf { it >= 0 }

    fun known(p: Int): Boolean = partner[p] >= 0 || p == exitPad

    // Each pair once (smaller first); sureOnly = read off player's own client.
    fun links(sureOnly: Boolean = false): List<IntArray> = (0 until 30).filter { partner[it] > it && (!sureOnly || sure[it]) }.map { intArrayOf(it, partner[it]) }

    // landing pad -> yaw (room frame).
    fun looks(): Map<Int, Double> = looks

    // Stood on from, landed beside to -> pair (or from = final pad, for END). true if new. exact = own client read; outside view (teammate tp packet) is a guess exact replaces. One partner per pad: a different later one is a misread, first stays.
    fun link(from: Int, to: Int, exact: Boolean = true): Boolean {
        if (from == to || from !in 0 until 30 || to !in 0 until 30 || from == MazePads.END) return false
        if (to == MazePads.END) {
            if (from >= 28 || exitPad == from || partner[from] >= 0) return false
            exitPad = from
            return true
        }
        if (from == exitPad || to == exitPad) return false
        if (partner[from] == to) { if (exact && !sure[from]) { sure[from] = true; sure[to] = true; return true }; return false }
        val clash = intArrayOf(from, to).filter { partner[it] >= 0 }
        if (clash.any { !exact || sure[it] }) return false
        for (p in clash) { val q = partner[p]; if (q >= 0) { partner[q] = -1; sure[q] = false; partner[p] = -1 } }
        partner[from] = to; partner[to] = from
        sure[from] = exact; sure[to] = exact
        if (from < 28) candidate[from] = false
        if (to < 28) candidate[to] = false
        return true
    }

    // Player at room (ox,oz) put on land's cell looking yaw. true if map changed. Pad tp starts in maze and no pad leads into own cell -> landing where you were = setback/resync, not a pad; setback elsewhere keeps own yaw (looks at no pad).
    // Corridor exception: its one pad is the only way out -> leaving it onto a landing cell = that pad, regardless of read position/yaw (5% of recorded start-pad tps keep own look).
    fun teleport(ox: Double, oz: Double, land: Int, yaw: Double, exact: Boolean, reach: Double = 1.2): Boolean {
        val origin = MazePads.regionAt(ox, oz)
        if (origin < 0 || hypot(ox - MazePads.LAND[land][0] - 0.5, oz - MazePads.LAND[land][1] - 0.5) < 1.5 || origin == MazePads.cell(land)) return false
        val fromCorridor = origin == MazePads.START_AREA
        val from = if (fromCorridor) MazePads.START else MazePads.padUnder(ox, oz, reach)
        if (land == MazePads.END) return from in 0 until 28 && link(from, MazePads.END, exact)
        val aimed = MazePads.aim(land, yaw).isNotEmpty()
        if (!aimed && !fromCorridor) return false
        var changed = aimed && look(land, yaw)
        if (from >= 0) changed = link(from, land, exact) or changed
        return changed
    }

    // false if looks at no pad, or none still possible.
    fun look(land: Int, yaw: Double): Boolean {
        if (land !in 0 until 28 && land != MazePads.START) return false
        val on = MazePads.aim(land, yaw).toSet()
        if (on.none { candidate[it] }) return false
        if (looks.containsKey(land)) return false
        looks[land] = yaw
        for (p in 0 until 28) if (p !in on) candidate[p] = false
        if (land < 28) candidate[land] = false
        return true
    }

    val final: Int?
        get() = exitPad.takeIf { it >= 0 } ?: candidates().singleOrNull()

    fun candidates(): List<Int> = if (exitPad >= 0) listOf(exitPad) else if (looks.isEmpty()) emptyList() else (0 until 28).filter { candidate[it] && partner[it] < 0 }

    // Empty until someone has landed.
    fun finalCells(): Set<Int> = candidates().mapTo(HashSet()) { MazePads.cell(it) }

    // Teammate's exact pairs, final pad, looks; true if anything new.
    fun merge(links: List<IntArray>, exit: Int?, looks: Map<Int, Double>): Boolean {
        var changed = false
        for (l in links) if (l.size == 2) changed = link(l[0], l[1]) or changed
        if (exit != null) changed = link(exit, MazePads.END) or changed
        for ((land, yaw) in looks) changed = look(land, yaw) or changed
        return changed
    }

    val exit: Int? get() = exitPad.takeIf { it >= 0 }
}

// Next pad per player, identical on all clients w/ same knowledge: players in a cell split its unused pads by name (no agreement needed); look-allowed pads first, then known route to them; nothing left in cell -> known pads to nearest cell that has some.
object MazePlan {
    enum class Kind {
        FINAL, // step on final pad
        ROUTE, // known pads lead to final pad's cell: take first
        EXPLORE, // unused pad, destination unknown
        DETOUR, // nothing unused here: known pads to a cell with some
        START, // in corridor: start pad
    }

    class Advice(val pad: Int, val kind: Kind, val steps: Int)

    // where: name -> MazePads.regionAt; players outside maze omitted.
    fun plan(map: MazeMap, where: Map<String, Int>): Map<String, Advice> {
        val out = HashMap<String, Advice>()
        val fin = map.final
        val finCells = map.finalCells()
        val claimed = HashSet<Int>()
        val maybe = map.candidates().toSet()
        // first: fixed answers (corridor, final pad)
        val open = ArrayList<Pair<String, Int>>()
        for ((name, r) in where) {
            when {
                r == MazePads.START_AREA -> out[name] = Advice(MazePads.START, Kind.START, 1)
                r !in 0 until 7 -> {}
                fin != null && MazePads.cell(fin) == r -> out[name] = Advice(fin, Kind.FINAL, 1)
                else -> open += name to r
            }
        }
        // then per cell by name: look-allowed pads, known route to their cells, untried pads
        val needDetour = ArrayList<Pair<String, Int>>()
        for ((cell, names) in open.groupBy({ it.second }, { it.first }).toSortedMap()) {
            val here = MazePads.padsOf(cell).filter { it in maybe }.toMutableList()
            val route = if (finCells.any { it != cell }) route(map, cell) { it in finCells } else null
            val fresh = MazePads.padsOf(cell).filter { !map.known(it) && it !in maybe }.toMutableList()
            for (name in names.sorted()) {
                when {
                    here.isNotEmpty() -> here.removeAt(0).let { out[name] = Advice(it, Kind.EXPLORE, 1); claimed += it }
                    route != null -> out[name] = Advice(route.pad, Kind.ROUTE, route.steps + 1)
                    fresh.isNotEmpty() -> fresh.removeAt(0).let { out[name] = Advice(it, Kind.EXPLORE, 1); claimed += it }
                    else -> needDetour += name to cell
                }
            }
        }
        // leftovers: known pads to nearest cell w/ an unused pad nobody's taking
        val sent = HashMap<Int, Int>()
        for ((name, cell) in needDetour.sortedBy { it.first }) {
            val way = route(map, cell) { c -> c != cell && MazePads.padsOf(c).count { !map.known(it) && it !in claimed } > (sent[c] ?: 0) }
            if (way != null) sent.merge(way.cell, 1, Int::plus)
            out[name] = when {
                way != null -> Advice(way.pad, Kind.DETOUR, way.steps)
                else -> {
                    // nothing better: another unused pad here, else any pad not leading back to corridor
                    val fresh = MazePads.padsOf(cell).filter { !map.known(it) }
                    val any = fresh.firstOrNull() ?: MazePads.padsOf(cell).firstOrNull { map.partnerOf(it) != MazePads.START } ?: MazePads.padsOf(cell).first()
                    Advice(any, if (any in fresh) Kind.EXPLORE else Kind.DETOUR, 1)
                }
            }
        }
        return out
    }

    // First pad, teleport count, end cell.
    class Way(val pad: Int, val steps: Int, val cell: Int)

    // Fewest-teleport route by known pairs to a cell matching goal; null if none. Corridor counts as a stop: pad back to it also costs the start pad.
    fun route(map: MazeMap, from: Int, goal: (Int) -> Boolean): Way? {
        val dist = HashMap<Int, Int>(); val first = HashMap<Int, Int>()
        val queue = ArrayDeque<Int>()
        dist[from] = 0; queue += from
        while (queue.isNotEmpty()) {
            val c = queue.removeFirst()
            if (c != from && c in 0 until 7 && goal(c)) return Way(first[c]!!, dist[c]!!, c)
            val moves = if (c == MazePads.START_AREA) listOfNotNull(map.partnerOf(MazePads.START)?.let { MazePads.START to MazePads.cell(it) })
            else MazePads.padsOf(c).mapNotNull { p -> map.partnerOf(p)?.let { p to MazePads.cell(it) } }
            for ((pad, next) in moves) {
                if (next in dist) continue
                dist[next] = dist[c]!! + 1
                first[next] = if (c == from) pad else first[c]!!
                queue += next
            }
        }
        return null
    }
}

// Room frame vs world from ADM's placement of room blocks (0,0), (1,0), (0,1): ox,oz = world block of (0,0); (axX,axZ)/(azX,azZ) = world step per room x/z. Block middle -> block middle.
class RoomFrame(private val ox: Int, private val oz: Int, private val axX: Int, private val axZ: Int, private val azX: Int, private val azZ: Int) {
    fun toRoom(x: Double, z: Double): DoubleArray {
        val dx = x - ox - 0.5; val dz = z - oz - 0.5
        return doubleArrayOf(dx * axX + dz * axZ + 0.5, dx * azX + dz * azZ + 0.5)
    }

    fun toWorld(x: Double, z: Double): DoubleArray =
        doubleArrayOf(ox + 0.5 + axX * (x - 0.5) + azX * (z - 0.5), oz + 0.5 + axZ * (x - 0.5) + azZ * (z - 0.5))

    // MC yaw (0 -> +z, 90 -> -x), world -> room.
    fun yawToRoom(yaw: Double): Double {
        val dx = -sin(Math.toRadians(yaw)); val dz = cos(Math.toRadians(yaw))
        return Math.toDegrees(atan2(-(dx * axX + dz * axZ), dx * azX + dz * azZ))
    }

    // Same corner + turn found by ADM.
    fun sameAs(o: RoomFrame) = ox == o.ox && oz == o.oz && axX == o.axX && axZ == o.axZ && azX == o.azX && azZ == o.azZ

    // Room (0,0) in world; teammates' messages checked against it.
    val anchor: IntArray get() = intArrayOf(ox, oz)
}
