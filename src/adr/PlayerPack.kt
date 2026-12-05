package com.engineerclient.adr

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.util.TreeMap

// Thins "p" rows like MobPlan (UploadPacker; viewer's unfoldPlayers restores). Viewer lerps row->row up to MobPlan.LERP_GAP t apart (further: holds);
// keep row where lerp strays from true pos any tick, incl. standing still (row added where they stood until).
// Players: PLAYER_STEP grid, 5° ang step, tol PLAYER_TOL/PLAYER_ANG°, rest tol PLAYER_STEP (else ~1/3 of stops slid on, up to 0.35).
// NPCs (Hypixel's are players, uuid v2) coarser, yaw = walk dir (MobPlan.walkYaw). Row where held item/crouch (fields after pitch) changes always kept.
// Self: SELF far finer ("sthin" in meta; rest 0.02 else view drifted after stop); where cam frame in [t-CAM_BEFORE, t+CAM_AFTER]
// yaw/pitch = prev row's, viewer takes look from frames ("selfcam").
internal class PlayerPlan private constructor(private val rows: TreeMap<Int, JsonArray>) {
    private val kindRe = Regex("""^\{"k":"(\w+)","t":(\d+)""")

    // emits plan's "p" lines in place of recording's, injected ahead of each line
    fun put(line: String, out: (String) -> Unit) {
        val head = kindRe.find(line)
        val t = head?.groupValues?.get(2)?.toInt()
        if (t != null) inject(t - 1, out)
        if (head?.groupValues?.get(1) != "p") { out(line); return }
        inject(t!!, out)
    }

    fun end(out: (String) -> Unit) = inject(Int.MAX_VALUE, out)

    private fun inject(upTo: Int, out: (String) -> Unit) {
        while (rows.isNotEmpty() && rows.firstKey() <= upTo) {
            val (t, d) = rows.pollFirstEntry()
            out(JsonObject().apply { addProperty("k", "p"); addProperty("t", t); add("d", d) }.toString())
        }
    }

    private class Kind(val step: Double, val tol: Double, val ang: Double, val angStep: Double, val restTol: Double = tol)

    companion object {
        const val PLAYER_STEP = 0.1
        const val PLAYER_TOL = 0.35
        const val PLAYER_ANG = 15.0
        private val PLAYER = Kind(PLAYER_STEP, PLAYER_TOL, PLAYER_ANG, 5.0, PLAYER_STEP)
        private val NPC = Kind(0.2, 1.5, MobPlan.WALK_ANG_TOL, 20.0)
        private val SELF = Kind(0.05, 0.1, 2.0, 0.1, 0.02)
        const val CAM_BEFORE = 2.0
        const val CAM_AFTER = 1.0
        private const val NPC_VERSION = 2

        fun read(lines: Sequence<String>, self: String, camTimes: DoubleArray): PlayerPlan {
            val open = HashMap<String, MutableList<Pair<Int, JsonArray>>>()
            val stretches = ArrayList<List<Pair<Int, JsonArray>>>()
            val selfRows = TreeMap<Int, JsonArray>()
            val kindRe = Regex("""^\{"k":"(\w+)","t":(\d+)""")
            for (line in lines) {
                val kind = kindRe.find(line)?.groupValues?.get(1) ?: continue
                if (kind != "p" && kind != "pgone") continue
                val l = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull() ?: continue
                val t = l["t"]?.asInt ?: continue
                if (kind == "pgone") { val name = l["name"]?.asString ?: continue; open.remove(name)?.let { stretches += it }; continue }
                for (d in l.getAsJsonArray("d") ?: continue) {
                    val r = d as? JsonArray ?: continue
                    val name = r[0].asString
                    if (name == self || r.size() < 6 || (1..5).any { !r[it].isJsonPrimitive || !r[it].asJsonPrimitive.isNumber }) { selfRows.getOrPut(t) { JsonArray() }.add(r); continue }
                    open.getOrPut(name) { ArrayList() } += t to r
                }
            }
            stretches += open.values
            // cam frames have look: repeat prev row's yaw/pitch (no change sent)
            var look: Pair<com.google.gson.JsonElement, com.google.gson.JsonElement>? = null
            for ((t, d) in selfRows) for (e in d) {
                val r = e.asJsonArray
                if (r.size() < 6 || r[0].asString != self) continue
                if (look != null && camNear(camTimes, t)) { r.set(4, look.first); r.set(5, look.second) }
                look = r[4] to r[5]
            }
            val out = TreeMap<Int, JsonArray>()
            val mine = ArrayList<Pair<Int, JsonArray>>()
            for ((t, d) in selfRows) for (e in d) {
                val r = e.asJsonArray
                if (r[0].asString == self && r.size() >= 6 && (1..5).all { r[it].isJsonPrimitive && r[it].asJsonPrimitive.isNumber }) mine += t to r
                else out.getOrPut(t) { JsonArray() }.add(r)
            }
            if (mine.isNotEmpty()) stretches += mine
            for (list in stretches) for ((t, r) in thin(list, if (list === mine) SELF else null)) out.getOrPut(t) { JsonArray() }.add(r)
            return PlayerPlan(out)
        }

        private fun thin(list: List<Pair<Int, JsonArray>>, kind: Kind? = null): List<Pair<Int, JsonArray>> {
            val first = list.first().second
            val k = kind ?: if (first.size() > 7 && runCatching { first[7].asInt }.getOrNull() == NPC_VERSION) NPC else PLAYER
            class Pt(val t: Int, val v: DoubleArray, val row: JsonArray, val must: Boolean) { var rest = false }
            val pts = ArrayList<Pt>(list.size * 2)
            var extra: String? = null
            for ((i, tr) in list.withIndex()) {
                val (t, r) = tr
                val v = DoubleArray(5) { r[it + 1].asDouble }
                if (i > 0) {
                    val p = pts.last()
                    if (t - p.t >= 2) pts += Pt(t - 1, p.v, p.row, false)
                }
                val e = JsonArray().apply { for (j in 6 until r.size()) add(r[j]) }.toString()
                pts += Pt(t, v, r, i == 0 || e != extra)
                extra = e
            }
            // standing still: last-move->next-move lerp passes up to tol off; without this a stopped player kept sliding
            fun same(p: Pt, q: Pt) = p.v[0] == q.v[0] && p.v[1] == q.v[1] && p.v[2] == q.v[2]
            for ((i, p) in pts.withIndex()) p.rest = (i > 0 && same(p, pts[i - 1])) || (i + 1 < pts.size && same(p, pts[i + 1]))
            fun fits(a: Int, c: Int): Boolean {
                val pa = pts[a]; val pc = pts[c]
                val span = (pc.t - pa.t).toDouble()
                for (j in a + 1 until c) {
                    val pj = pts[j]
                    if (pj.must) return false
                    val f = if (span > MobPlan.LERP_GAP) 0.0 else (pj.t - pa.t) / span
                    val tol = if (pj.rest) k.restTol else k.tol
                    for (i in 0..2) if (Math.abs(pa.v[i] + (pc.v[i] - pa.v[i]) * f - pj.v[i]) > tol) return false
                    // NPCs face walk dir between rows (viewer "walkyaw")
                    val walk = if (k === NPC && span <= MobPlan.LERP_GAP) walkDir(pa.v, pc.v, span) else null
                    val yaw = if (walk != null) MobPlan.walkYaw(pa.v[3], walk, pc.v[3], (pj.t - pa.t).toDouble(), span) else pa.v[3] + MobPlan.turn(pc.v[3] - pa.v[3]) * f
                    if (Math.abs(MobPlan.turn(yaw - pj.v[3])) > k.ang) return false
                    if (Math.abs(MobPlan.turn(pa.v[4] + MobPlan.turn(pc.v[4] - pa.v[4]) * f - pj.v[4])) > k.ang) return false
                }
                return true
            }
            val keep = ArrayList<Pt>()
            var a = 0
            keep += pts[0]
            while (a < pts.size - 1) {
                var m = a + 1
                while (m + 1 < pts.size && fits(a, m + 1)) m++
                keep += pts[m]; a = m
            }
            return keep.map { p ->
                val r = JsonArray()
                r.add(p.row[0])
                for (i in 0..2) r.add(round(p.v[i], k.step))
                for (i in 3..4) (Math.round(MobPlan.turn(p.v[i]) / k.angStep) * k.angStep).let { r.add(if (k.angStep < 1) MobPlan.tenth(it) else JsonPrimitive(it.toInt())) }
                for (j in 6 until p.row.size()) r.add(p.row[j])
                p.t to r
            }
        }

        private fun walkDir(a: DoubleArray, c: DoubleArray, n: Double): Double? =
            MobPlan.walkDir(doubleArrayOf(0.0, a[0], a[1], a[2]), doubleArrayOf(0.0, c[0], c[1], c[2]), n)

        private fun camNear(times: DoubleArray, t: Int): Boolean {
            var i = java.util.Arrays.binarySearch(times, t - CAM_BEFORE)
            if (i < 0) i = -i - 1
            return i < times.size && times[i] <= t + CAM_AFTER
        }

        private fun round(v: Double, step: Double): JsonPrimitive = MobPlan.hundredth(Math.round(v / step) * step)
    }
}
