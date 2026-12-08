package com.engineerclient.mappred

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class RoomNet(input: InputStream) {
    private val d: Int; private val layers: Int; private val heads: Int; private val ff: Int; private val feat: Int
    private val w = HashMap<String, FloatArray>()

    init {
        val s = DataInputStream(input.buffered())
        require(String(ByteArray(4).also { s.readFully(it) }) == "MPN1") { "not a room net" }
        val hb = ByteBuffer.wrap(ByteArray(20).also { s.readFully(it) }).order(ByteOrder.LITTLE_ENDIAN)
        d = hb.int; layers = hb.int; heads = hb.int; ff = hb.int; feat = hb.int
        fun read(name: String, n: Int) {
            val bb = ByteBuffer.wrap(ByteArray(n * 2).also { s.readFully(it) }).order(ByteOrder.LITTLE_ENDIAN)
            w[name] = FloatArray(n) { java.lang.Float.float16ToFloat(bb.short) }
        }
        fun lin(name: String, nIn: Int, nOut: Int) { read("$name.w", nIn * nOut); read("$name.b", nOut) }
        lin("inp", feat, d); read("pos", N * d)
        for (i in 0 until layers) {
            read("b$i.n1.w", d); read("b$i.n1.b", d); lin("b$i.qkv", d, 3 * d); lin("b$i.proj", d, d)
            read("b$i.n2.w", d); read("b$i.n2.b", d); lin("b$i.f1", d, ff); lin("b$i.f2", ff, d)
        }
        read("norm.w", d); read("norm.b", d)
        lin("tile", d, 9); lin("big", d, 12); lin("split", d, 11); lin("ea", d, 2 * d); lin("eb", d, 2 * d); lin("eout", d, 6)
    }

    @Synchronized fun predict(v: MapView): Prediction {
        val r = v.rules; val onMap = BooleanArray(N) { t -> (t % W < r.w || (r.puzzleColumn && t % W == r.w)) && t / W < r.h }
        val (tile, edge, big, behind) = run(features(v, onMap))
        val probs = arrayOfNulls<FloatArray>(N); val cell = BooleanArray(N)
        for (t in 0 until N) {
            if (v.roomAt[t] >= 0 || !onMap[t]) continue
            val main = t % W < r.w
            if (!main && v.roomAt[t - 1] >= 0 && !Edge.isDoor(v.edge(t - 1, t))) continue
            cell[t] = true
            val q = FloatArray(Cls.COUNT) { tile[t * 9 + it] }
            if (main) { val s = q.sum(); for (c in q.indices) q[c] /= s }
            probs[t] = q
        }
        val splits = buildList {
            for (t in 0 until N) if (cell[t]) for (n in v.neighbours(t)) if (v.roomAt[n] >= 0 && Edge.isDoor(v.edge(t, n))) {
                val b = t * 11; add(Split(t, v.edge(t, n), behind[b], behind[b + 1], FloatArray(Cls.COUNT) { behind[b + 2 + it] }, behind[b + 10])); break
            }
        }
        val bigRooms = buildList {
            for (a in 0 until N) for (k in 1 until 12) {
                val p = big[a * 12 + k]; if (p < 0.05f) continue
                val tiles = BIG_TILES[k].map { a + it }.toIntArray()
                if (tiles.none { it !in 0 until N || it % W < a % W || it % W >= r.w || it / W >= r.h || !cell[it] }) add(BigRoom(tiles, p))
            }
        }.sortedByDescending { it.chance }
        val doors = buildList {
            for (t in 0 until N) for (s in 0 until 2) {
                val n = if (s == 0) (if (t % W + 1 < W) t + 1 else -1) else (if (t + W < N) t + W else -1)
                if (n < 0 || !cell[t] || !cell[n]) continue
                val e = (t * 2 + s) * 6; val door = edge[e + 2] + edge[e + 3] + edge[e + 4]
                if (door >= 0.05f) add(PredictedDoor(t, n, door, edge[e + 3], edge[e + 4], 1f / (1f + exp(-edge[e + 5]))))
            }
        }.sortedByDescending { it.chance }
        return Prediction(W, W, probs, splits, bigRooms, emptyList(), doors)
    }

    private fun clsOf(k: Kind, s: Shape): Int = when (k) {
        Kind.NORMAL -> if (s == Shape.ONE) Cls.NORMAL else Cls.BIG; Kind.ENTRANCE -> 8; Kind.PUZZLE -> Cls.PUZZLE
        Kind.TRAP -> Cls.TRAP; Kind.YELLOW -> Cls.YELLOW; Kind.BLOOD -> Cls.BLOOD; Kind.FAIRY -> Cls.FAIRY; Kind.RARE -> Cls.RARE
    }

    private fun fairySide(v: MapView, a: Int, b: Int, depth: IntArray): Int {
        val fa = v.roomAt[a] >= 0 && v.kinds[v.roomAt[a]] == Kind.FAIRY
        val here = if (fa) a else b; val there = if (fa) b else a; val fairy = v.roomAt[here]; val other = v.roomAt[there]
        if (other >= 0 && depth[here] > depth[there]) return if (v.kinds[other] == Kind.ENTRANCE) DOOR else WITHER
        if (other >= 0) {
            if (v.kinds[other] == Kind.BLOOD) return WITHER
            for (t in v.roomTiles[other]) for (n in v.neighbours(t)) { val k = v.edge(t, n); if (v.roomAt[n] != fairy && (k == Edge.WITHER || k == Edge.BLOOD)) return WITHER }
            return DOOR
        }
        var out = 0; var onward = false
        for (t in v.roomTiles[fairy]) for (n in v.neighbours(t)) {
            val o = v.roomAt[n]; if (o == fairy || !Edge.isDoor(v.edge(t, n))) continue
            if (o < 0) out++ else if (depth[n] > depth[t] && fairySide(v, t, n, depth) == WITHER) onward = true
        }
        return if (!onward && out == 1) WITHER else DOOR
    }

    private fun features(v: MapView, onMap: BooleanArray): FloatArray {
        val ck = BooleanArray(N) { v.roomAt[it] >= 0 }
        val cls = IntArray(N) { t -> v.roomAt[t].let { if (it < 0) 0 else clsOf(v.kinds[it], v.shapes[it]) } }
        val door = Array(N) { t -> BooleanArray(4) { dd -> val n = NB[t][dd]; n >= 0 && ck[t] && ck[n] && (v.roomAt[t] == v.roomAt[n] || Edge.isDoor(v.edge(t, n))) } }
        val dist = IntArray(N) { if (ck[it] && cls[it] == 8) 0 else 99 }
        repeat(26) { for (t in 0 until N) if (ck[t]) for (dd in 0 until 4) if (door[t][dd]) dist[t] = min(dist[t], dist[NB[t][dd]] + 1) }
        val est = Array(N) { t -> IntArray(4) { dd ->
            val n = NB[t][dd]
            when {
                n < 0 || !onMap[t] || !onMap[n] -> E_OFF
                ck[t] && ck[n] && v.roomAt[t] == v.roomAt[n] -> E_SAME
                ck[t] || ck[n] -> when (v.edge(t, n)) { Edge.DOOR -> DOOR; Edge.WITHER -> WITHER; Edge.BLOOD -> BLOOD; Edge.FAIRY -> fairySide(v, t, n, dist); else -> WALL }
                else -> E_UNK
            }
        } }
        val rank = IntArray(N) { -1 }
        if (v.rules.floor == 7 && v.puzzleSlots.size == v.puzzles) v.puzzleSlots.forEachIndexed { i, name ->
            if (name != null) v.kinds.indices.firstOrNull { v.kinds[it] == Kind.PUZZLE && MapPredictor.isTabPuzzle(v.names[it], name) }?.let { j -> for (t in v.roomTiles[j]) rank[t] = i }
        }
        var secLo = -1; var secHi = -1
        if (v.secretTotals.isNotEmpty()) {
            val byName = MapStats.NAMES.associateBy { it.name }; var known = 0; var all = true
            for (i in v.kinds.indices) {
                val rn = (v.names[i] ?: when (v.kinds[i]) { Kind.ENTRANCE -> "Entrance"; Kind.BLOOD -> "Blood"; Kind.FAIRY -> "Fairy"; else -> null })?.let { byName[it] }
                if (rn == null) { all = false; break }; known += rn.secrets
            }
            val lo = v.secretTotals.min() - known; val hi = v.secretTotals.max() - known
            if (all && lo >= 0 && hi - lo <= 8) { secLo = lo; secHi = hi }
        }
        val glob = FloatArray(10); for (t in 0 until N) { if (!ck[t] && onMap[t]) glob[0] += 1f / N; if (ck[t]) glob[cls[t] + 1] += 1f / 8 }
        val col = if (v.rules.puzzleColumn) v.rules.w else -1
        return FloatArray(N * feat).also { x ->
            for (t in 0 until N) {
                val b = t * feat; x[b + if (ck[t]) cls[t] + 1 else 0] = 1f; var o = 10
                for (dd in 0 until 4) x[b + o + dd * 7 + est[t][dd]] = 1f; o += 28
                x[b + o + v.puzzles.coerceIn(2, 5) - 2] = 1f; o += 4
                x[b + o + if (ck[t] && dist[t] < 99) min(dist[t], DMAX - 1) else DMAX] = 1f; o += DMAX + 1
                if (ck[t]) x[b + o + SHAPE[v.shapes[v.roomAt[t]].ordinal]] = 1f; o += 6
                System.arraycopy(glob, 0, x, b + o, 10); o += 10
                if (!onMap[t]) x[b + o] = 1f; o += 1
                if (v.puzzles < 2) x[b + o + v.puzzles] = 1f; o += 2
                x[b + o + v.rules.floor - 1] = 1f; o += 7
                if (rank[t] >= 0 && cls[t] == Cls.PUZZLE) x[b + o + min(rank[t], 4)] = 1f; o += 5
                if (secLo >= 0) { x[b + o] = 1f; x[b + o + 1] = secLo / 50f; x[b + o + 2] = secHi / 50f }; o += 3
                if (t % W == col && onMap[t]) x[b + o] = 1f
            }
        }
    }

    private fun run(x: FloatArray): Array<FloatArray> {
        val h = linear(x, feat, "inp", d); val pos = w.getValue("pos"); for (i in h.indices) h[i] += pos[i]
        val dh = d / heads; val scale = 1f / sqrt(dh.toFloat()); val att = FloatArray(N * d); val sc = FloatArray(N); val s3 = 3 * d
        for (l in 0 until layers) {
            val qkv = linear(norm(h, "b$l.n1"), d, "b$l.qkv", s3); att.fill(0f)
            for (hd in 0 until heads) {
                val q0 = hd * dh; val k0 = d + hd * dh; val v0 = 2 * d + hd * dh
                for (t in 0 until N) {
                    var m = Float.NEGATIVE_INFINITY
                    for (u in 0 until N) { var s = 0f; for (j in 0 until dh) s += qkv[t * s3 + q0 + j] * qkv[u * s3 + k0 + j]; s *= scale; sc[u] = s; if (s > m) m = s }
                    var z = 0f; for (u in 0 until N) { sc[u] = exp(sc[u] - m); z += sc[u] }
                    for (u in 0 until N) { val p = sc[u] / z; for (j in 0 until dh) att[t * d + q0 + j] += p * qkv[u * s3 + v0 + j] }
                }
            }
            val pr = linear(att, d, "b$l.proj", d); for (i in h.indices) h[i] += pr[i]
            val f1 = linear(norm(h, "b$l.n2"), d, "b$l.f1", ff); for (i in f1.indices) f1[i] = gelu(f1[i])
            val f2 = linear(f1, ff, "b$l.f2", d); for (i in h.indices) h[i] += f2[i]
        }
        val hn = norm(h, "norm")
        val tile = linear(hn, d, "tile", 9).also { softmax(it, 9, 9) }
        val big = linear(hn, d, "big", 12).also { softmax(it, 12, 12) }
        val split = linear(hn, d, "split", 11).also { for (t in 0 until N) for (k in 0 until 11) it[t * 11 + k] *= SPLIT_SCALE[k] }
        val ea = linear(hn, d, "ea", 2 * d); val eb = linear(hn, d, "eb", 2 * d)
        val g = FloatArray(N * 2 * d)
        for (t in 0 until N) for (s in 0 until 2) {
            val n = max(NB[t][if (s == 0) 0 else 2], 0)
            for (j in 0 until d) g[(t * 2 + s) * d + j] = gelu(ea[t * 2 * d + s * d + j] + eb[n * 2 * d + s * d + j])
        }
        return arrayOf(tile, linear(g, d, "eout", 6).also { softmax(it, 6, 5) }, big, split)
    }

    private fun linear(x: FloatArray, nIn: Int, name: String, nOut: Int): FloatArray {
        val wt = w.getValue("$name.w"); val bias = w.getValue("$name.b"); val y = FloatArray((x.size / nIn) * nOut)
        for (r in 0 until x.size / nIn) {
            val yo = r * nOut; System.arraycopy(bias, 0, y, yo, nOut)
            for (i in 0 until nIn) { val a = x[r * nIn + i]; if (a != 0f) { val wo = i * nOut; for (j in 0 until nOut) y[yo + j] += a * wt[wo + j] } }
        }
        return y
    }

    private fun norm(x: FloatArray, name: String): FloatArray {
        val g = w.getValue("$name.w"); val b = w.getValue("$name.b"); val y = FloatArray(x.size)
        for (r in 0 until x.size / d) {
            var m = 0f; for (j in 0 until d) m += x[r * d + j]; m /= d
            var vv = 0f; for (j in 0 until d) { val e = x[r * d + j] - m; vv += e * e }
            val inv = 1f / sqrt(vv / d + 1e-5f)
            for (j in 0 until d) y[r * d + j] = (x[r * d + j] - m) * inv * g[j] + b[j]
        }
        return y
    }

    enum class Size(val file: String) { BEST("best"), BALANCED("balanced"), FAST("fast"), FASTEST("fastest") }

    companion object {
        private const val W = 6; private const val N = 36; private const val DMAX = 16
        private const val E_OFF = 0; private const val E_UNK = 1; private const val WALL = 2; private const val E_SAME = 3; private const val DOOR = 4; private const val WITHER = 5; private const val BLOOD = 6
        private val SHAPE = intArrayOf(1, 2, 4, 5, 3, 0)
        private val SPLIT_SCALE = floatArrayOf(10f, 20f, 4f, 4f, 4f, 4f, 4f, 4f, 4f, 4f, 30f)
        private val BIG_TILES = arrayOf(intArrayOf(), intArrayOf(0, 1), intArrayOf(0, 6), intArrayOf(0, 1, 2), intArrayOf(0, 6, 12), intArrayOf(0, 1, 2, 3), intArrayOf(0, 6, 12, 18), intArrayOf(0, 1, 6, 7), intArrayOf(1, 6, 7), intArrayOf(0, 6, 7), intArrayOf(0, 1, 7), intArrayOf(0, 1, 6))
        private val NB = Array(N) { t -> intArrayOf(if (t % W + 1 < W) t + 1 else -1, if (t % W > 0) t - 1 else -1, if (t + W < N) t + W else -1, if (t >= W) t - W else -1) }
        @Volatile private var loaded: Pair<Size, RoomNet>? = null
        fun of(size: Size): RoomNet {
            loaded?.let { if (it.first == size) return it.second }
            return RoomNet::class.java.getResourceAsStream("/assets/engineerclient/mappred/rooms-${size.file}.bin")!!.use(::RoomNet).also { loaded = size to it }
        }
        private fun softmax(a: FloatArray, stride: Int, k: Int) {
            for (r in 0 until a.size / stride) {
                var m = Float.NEGATIVE_INFINITY; for (j in 0 until k) m = max(m, a[r * stride + j])
                var z = 0f; for (j in 0 until k) { a[r * stride + j] = exp(a[r * stride + j] - m); z += a[r * stride + j] }
                for (j in 0 until k) a[r * stride + j] /= z
            }
        }
        private fun gelu(x: Float): Float = 0.5f * x * (1f + erf(x / 1.4142135f))
        private fun erf(x: Float): Float {
            val a = abs(x).toDouble(); val t = 1.0 / (1.0 + 0.5 * a)
            val y = 1.0 - t * exp(-a * a - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806 + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))))
            return (if (x < 0) -y else y).toFloat()
        }
    }
}
