package com.engineerclient.mappred

import kotlin.collections.ArrayDeque
import kotlin.math.roundToInt

enum class Kind { NORMAL, ENTRANCE, PUZZLE, TRAP, YELLOW, BLOOD, FAIRY, RARE }
enum class Shape(val size: Int) { TWO(2), THREE(3), FOUR(4), BOX(4), L(3), ONE(1) }

object Cls {
    const val BIG = 0; const val NORMAL = 1; const val PUZZLE = 2; const val TRAP = 3
    const val YELLOW = 4; const val BLOOD = 5; const val FAIRY = 6; const val RARE = 7; const val COUNT = 8
}

object Edge {
    const val UNKNOWN: Byte = 0; const val NONE: Byte = 1; const val DOOR: Byte = 2
    const val WITHER: Byte = 3; const val BLOOD: Byte = 4; const val SAME: Byte = 5; const val FAIRY: Byte = 6
    fun isDoor(k: Byte) = k == DOOR || k == WITHER || k == BLOOD || k == FAIRY
}

class MapView(val w: Int, val h: Int, val puzzles: Int, val rules: FloorRules = FloorRules.F7) {
    val roomAt = IntArray(w * h) { -1 }
    val kinds = ArrayList<Kind>(); val shapes = ArrayList<Shape>()
    val roomTiles = ArrayList<IntArray>(); val names = ArrayList<String?>()
    var secretTotals = IntArray(0); var puzzleSlots: List<String?> = emptyList()
    private val edges = ByteArray(w * h * 2)

    fun addRoom(kind: Kind, tiles: IntArray, name: String? = null): Int? {
        val shape = shapeOf(tiles, w) ?: return null
        if (tiles.any { it !in 0 until w * h || roomAt[it] >= 0 }) return null
        val id = kinds.size; kinds += kind; shapes += shape; roomTiles += tiles.copyOf(); names += name
        for (t in tiles) roomAt[t] = id; return id
    }
    private fun edgeId(a: Int, b: Int): Int = when (b - a) { 1 -> a * 2; w -> a * 2 + 1; -1 -> b * 2; else -> b * 2 + 1 }
    fun edge(a: Int, b: Int): Byte = edges[edgeId(a, b)]
    fun setEdge(a: Int, b: Int, k: Byte) { edges[edgeId(a, b)] = k }

    fun closeEdges(doorAt: (Int, Int) -> Byte?) {
        for (t in 0 until w * h) for (n in intArrayOf(if (t % w + 1 < w) t + 1 else -1, if (t / w + 1 < h) t + w else -1)) {
            if (n < 0) continue
            val a = roomAt[t]; val b = roomAt[n]
            setEdge(t, n, when { a < 0 && b < 0 -> Edge.UNKNOWN; a == b -> Edge.SAME; else -> doorAt(t, n) ?: Edge.NONE })
        }
    }

    fun connectedPart(): MapView {
        val ent = kinds.indexOf(Kind.ENTRANCE); if (ent < 0) return this
        val seen = BooleanArray(kinds.size).apply { set(ent, true) }; val queue = ArrayDeque(listOf(ent))
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            for (t in roomTiles[i]) for (nb in neighbours(t)) {
                val o = roomAt[nb]; if (o >= 0 && !seen[o] && Edge.isDoor(edge(t, nb))) { seen[o] = true; queue.addLast(o) }
            }
        }
        if (seen.all { it }) return this
        return MapView(w, h, puzzles, rules).apply {
            for (i in kinds.indices) if (seen[i]) addRoom(kinds[i], roomTiles[i], names[i])
            secretTotals = this@MapView.secretTotals; puzzleSlots = this@MapView.puzzleSlots
            closeEdges { a, b -> this@MapView.edge(a, b).takeIf { Edge.isDoor(it) } }
        }
    }

    internal fun neighbours(t: Int): IntArray {
        val x = t % w; val z = t / w
        return buildList(4) { if (x + 1 < w) add(t + 1); if (x > 0) add(t - 1); if (z + 1 < h) add(t + w); if (z > 0) add(t - w) }.toIntArray()
    }

    fun key(): String = buildString {
        append(w).append('x').append(h).append(':').append(rules.floor).append(':').append(puzzles).append(':')
        for (i in kinds.indices) append(kinds[i].ordinal).append(roomTiles[i].joinToString(",")).append(names[i] ?: "").append(';')
        append(secretTotals.joinToString(",")).append(':').append(puzzleSlots.joinToString(",") { it ?: "?" }).append(':').append(edges.joinToString(""))
    }

    companion object {
        fun shapeOf(tiles: IntArray, w: Int): Shape? {
            if (tiles.isEmpty() || tiles.toSet().size != tiles.size) return null
            val xs = tiles.map { it % w }; val zs = tiles.map { it / w }
            val bw = xs.max() - xs.min() + 1; val bh = zs.max() - zs.min() + 1
            return when (tiles.size) {
                1 -> Shape.ONE; 2 -> if (bw * bh == 2) Shape.TWO else null
                3 -> if (bw == 2 && bh == 2) Shape.L else if (bw * bh == 3) Shape.THREE else null
                4 -> if (bw == 2 && bh == 2) Shape.BOX else if (bw * bh == 4) Shape.FOUR else null; else -> null
            }
        }
    }
}

class Split(val tile: Int, val door: Byte, val rooms: Float, val tiles: Float, val expect: FloatArray, val secrets: Float = 0f)
class BigRoom(val tiles: IntArray, val chance: Float)
class PredictedDoor(val a: Int, val b: Int, val chance: Float, val wither: Float, val blood: Float, val fairy: Float)
class NamedRoom(val tiles: IntArray, val name: RoomName, val chance: Float)
class Prediction(val w: Int, val h: Int, val probs: Array<FloatArray?>, val splits: List<Split>, val bigRooms: List<BigRoom> = emptyList(), val namedRooms: List<NamedRoom> = emptyList(), val doors: List<PredictedDoor> = emptyList(), val raw: Array<FloatArray?> = probs)

class MapPredictor @JvmOverloads constructor(private val view: MapView, private val nameFactor: (RoomName) -> Double = { 1.0 }) {
    private val w = view.w; private val h = view.h; private val n = w * h; private val rules = view.rules
    private val cells: IntArray; private var bad = false; private var secrets: SecretNames? = null

    init {
        val all = ArrayList<Int>(); val entered = ArrayList<Int>(); var unknown = 0
        for (t in 0 until n) {
            val x = t % w; val z = t / w; if (view.roomAt[t] >= 0 || z >= rules.h) continue
            if (x < rules.w) { all += t; entered += t; unknown++ }
            else if (rules.puzzleColumn && x == rules.w) when { view.roomAt[t - 1] < 0 -> all += t; Edge.isDoor(view.edge(t - 1, t)) -> { all += t; entered += t } }
        }
        cells = all.toIntArray()
        var entries = 0
        for (t in entered) {
            val doors = view.neighbours(t).count { view.roomAt[it] >= 0 && Edge.isDoor(view.edge(t, it)) }
            if (doors > 1) bad = true; if (doors > 0) entries++
        }
        if (entries == 0 && unknown > 0) bad = true
        setUpSecrets()
    }

    private fun setUpSecrets() {
        if (view.secretTotals.isEmpty() || n > 64) return
        val byName = MapStats.NAMES.associateBy { it.name }; val used = HashSet<String>(); var known = 0
        for (i in view.kinds.indices) {
            val name = view.names[i] ?: fixedName(view.kinds[i]) ?: continue
            val rn = byName[name] ?: return; if (!used.add(name)) return; known += rn.secrets
        }
        val targets = view.secretTotals.map { it - known }.filter { it >= 0 }.toIntArray()
        if (targets.isNotEmpty()) secrets = SecretNames(used, targets, rules.missingNames, nameFactor)
    }

    fun certainNames(p: Prediction?): List<NamedRoom>? {
        val sn = secrets ?: return null; if (bad || n > 64) return null
        val rooms = ArrayList<IntArray>(); val pools = ArrayList<Int>(); val open = ArrayList<Int>(); val openChances = ArrayList<FloatArray>()
        for (i in view.kinds.indices) if (view.names[i] == null && fixedName(view.kinds[i]) == null) { rooms += view.roomTiles[i]; pools += poolOfKnown(view, i) }
        if (cells.isNotEmpty()) {
            val raw = (p ?: return null).raw; val big = HashMap<Int, IntArray>()
            for (b in p.bigRooms) if (b.chance >= CERTAIN) for (t in b.tiles) big[t] = b.tiles
            val taken = HashSet<Int>()
            for (t in cells) {
                val q = raw[t] ?: continue; val room = q.sum()
                if (room <= 1 - CERTAIN) continue; if (room < CERTAIN) return null
                if (q[Cls.BIG] >= CERTAIN) { val b = big[t] ?: return null; if (taken.add(b.min())) { rooms += b; pools += (MapView.shapeOf(b, w) ?: return null).ordinal }; continue }
                val c = (0 until Cls.COUNT).maxBy { q[it] }
                if (c != Cls.BIG && q[c] >= CERTAIN) { rooms += intArrayOf(t); pools += poolOfCls(c, Shape.ONE); continue }
                if (DEAD_ENDS.sumOf { q[it].toDouble() } < CERTAIN) return null
                open += rooms.size; openChances += FloatArray(Cls.COUNT) { if (it in DEAD_ENDS) q[it] / room else 0f }
                rooms += intArrayOf(t); pools += -1
            }
        }
        if (rooms.isEmpty()) return null
        val want = IntArray(Cls.COUNT) { c -> openChances.sumOf { it[c].toDouble() }.roundToInt() }
        val options = openChances.map { ch -> DEAD_ENDS.filter { ch[it] >= 0.001f } }
        if (options.fold(1.0) { a, o -> a * o.size } > MAX_TYPINGS) return null
        val chance = HashMap<Long, Double>(); var total = 0.0; val pick = IntArray(open.size); val counts = IntArray(Cls.COUNT)
        fun typing(j: Int, prior: Double) {
            if (j == open.size) {
                if ((0 until Cls.COUNT).any { counts[it] != want[it] }) return
                val ps = pools.toIntArray(); for ((k, r) in open.withIndex()) ps[r] = poolOfCls(pick[k], Shape.ONE)
                val res = sn.solve(ps) ?: return; val wgt = prior * res.likelihood; if (!(wgt > 0)) return
                total += wgt
                for (r in rooms.indices) res.byPool[ps[r]]?.forEachIndexed { k, share -> if (share > 0) chance.merge(r * 256L + MapStats.NAMES.indexOf(sn.avail[ps[r]][k]), wgt * share, Double::plus) }
                return
            }
            for (c in options[j]) { pick[j] = c; counts[c]++; typing(j + 1, prior * openChances[j][c]); counts[c]-- }
        }
        typing(0, 1.0); if (!(total > 0)) return null
        return chance.entries.mapNotNull { (key, wgt) -> (wgt / total).takeIf { it >= 0.001 }?.let { NamedRoom(rooms[(key / 256).toInt()], MapStats.NAMES[(key % 256).toInt()], it.toFloat()) } }
    }

    private fun fixedName(k: Kind): String? = when (k) { Kind.ENTRANCE -> "Entrance"; Kind.BLOOD -> "Blood"; Kind.FAIRY -> "Fairy"; else -> null }

    companion object {
        const val CERTAIN = 0.999f; private val DEAD_ENDS = intArrayOf(Cls.PUZZLE, Cls.TRAP, Cls.YELLOW, Cls.RARE); private const val MAX_TYPINGS = 4096.0

        fun certainShapes(p: Prediction, at: Float = CERTAIN): List<IntArray> {
            fun sureBig(t: Int) = maxOf(p.probs.getOrNull(t)?.get(Cls.BIG) ?: 0f, p.raw.getOrNull(t)?.get(Cls.BIG) ?: 0f) >= at
            fun sure1x1(q: FloatArray?) = q != null && q.sum() >= at && q[Cls.BIG] <= 1 - at
            val out = ArrayList<IntArray>(); val inBig = HashSet<Int>()
            for (b in p.bigRooms) if (b.chance >= at && b.tiles.none { it in inBig || !sureBig(it) }) { inBig += b.tiles.toList(); out += b.tiles }
            for (t in p.raw.indices) if (t !in inBig && (sure1x1(p.probs.getOrNull(t)) || sure1x1(p.raw[t]))) out += intArrayOf(t)
            return out
        }

        fun isTabPuzzle(room: String?, tab: String): Boolean = room != null && (room == tab || tab == "Higher Or Lower" && room.endsWith(" Blaze"))

        internal fun poolOfKnown(view: MapView, i: Int): Int = when (view.kinds[i]) {
            Kind.NORMAL, Kind.RARE -> if (view.shapes[i] != Shape.ONE) view.shapes[i].ordinal else {
                val t = view.roomTiles[i][0]
                if (view.kinds[i] == Kind.RARE || view.neighbours(t).count { Edge.isDoor(view.edge(t, it)) } == 1) MapStats.POOL_RARE else MapStats.POOL_1X1
            }
            Kind.PUZZLE -> MapStats.POOL_PUZZLE; Kind.TRAP -> MapStats.POOL_TRAP; Kind.YELLOW -> MapStats.POOL_YELLOW
            Kind.BLOOD -> MapStats.POOL_BLOOD; Kind.FAIRY -> MapStats.POOL_FAIRY; Kind.ENTRANCE -> MapStats.POOL_ENTRANCE
        }

        fun splitSecrets(view: MapView, splits: List<Split>): FloatArray {
            val avg = FloatArray(splits.size) { splits[it].secrets }; val sum = avg.sum()
            if (view.secretTotals.isEmpty() || sum <= 0f) return avg
            val byName = MapStats.NAMES.associateBy { it.name }
            val mean = MapStats.meanSecrets(view.names.filterNotNull().toSet() + view.rules.missingNames)
            var known = 0.0
            for (i in view.kinds.indices) known += view.names[i]?.let { (byName[it] ?: return avg).secrets.toDouble() } ?: mean[poolOfKnown(view, i)]
            val left = view.secretTotals.average() - known
            return if (left <= 0) avg else (left / sum).toFloat().let { k -> FloatArray(avg.size) { avg[it] * k } }
        }

        internal fun poolOfCls(c: Int, shape: Shape): Int = when (c) {
            Cls.BIG -> shape.ordinal; Cls.NORMAL -> MapStats.POOL_1X1; Cls.PUZZLE -> MapStats.POOL_PUZZLE; Cls.TRAP -> MapStats.POOL_TRAP
            Cls.YELLOW -> MapStats.POOL_YELLOW; Cls.BLOOD -> MapStats.POOL_BLOOD; Cls.FAIRY -> MapStats.POOL_FAIRY; else -> MapStats.POOL_RARE
        }
    }
}
