package com.engineerclient.adr

import com.google.gson.*
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import java.util.TreeMap

internal class MobPlan private constructor(
    val nothing: Set<Int>, val lives: Map<Int, List<Life>>, private val farHalf: Boolean,
    val players: Map<String, List<DoubleArray>>, val worn: Set<Int>, val pets: Set<Int>,
    val bridged: Set<Long>, private val bridgedGones: Set<Long>,
) {
    class Life(val id: Int, val index: Int, val spawn: Int, var gone: Int?, val type: String, val proj: Boolean) {
        val rows = ArrayList<DoubleArray>(); var at = DoubleArray(3); var folded = false; var named = false; var sameSpot = false; var spawnAt: DoubleArray? = null
    }
    private val tracks = players.values.map { it.sortedBy { r -> r[0] } }

    fun rows(dropped: (Life) -> Boolean): TreeMap<Int, JsonArray> {
        val out = TreeMap<Int, JsonArray>()
        for (list in lives.values) {
            var last: DoubleArray? = null
            for (life in list) {
                if (life.id in nothing || dropped(life)) { last = null; continue }
                val at = DoubleArray(3) { i -> val v = life.at[i]; if (life.proj) v else if (life.type == STAND && life.id in worn) hundredth(v).asDouble else tenth(v).asDouble }
                val l = last; life.sameSpot = !life.proj && l != null && (0..2).all { kotlin.math.abs(l[it] - life.at[it]) <= SAME_SPOT }
                life.spawnAt = if (life.sameSpot) l else at; last = life.spawnAt; if (life.rows.isEmpty()) continue
                val o = DoubleArray(3) { i -> fifthOf(life.spawnAt!![i]) }
                for (r in thin(life.rows, life.id in pets, walks(life.type))) {
                    val rel = DoubleArray(3) { i -> tenth(Math.round(r[i + 1] / ROW_STEP) * ROW_STEP - o[i]).asDouble }
                    last = DoubleArray(3) { i -> rel[i] + o[i] }
                    out.getOrPut(r[0].toInt()) { JsonArray() }.add(JsonArray().apply { add(life.id); for (i in 0..2) add(tenth(rel[i])); add(angle(r[4])); if (!r[5].isNaN() && angle(r[5]) != angle(r[4])) add(angle(r[5])) })
                }
            }
        }
        return out
    }
    fun isBridged(id: Int, t: Int) = key(id, t) in bridged
    fun isBridgedGone(id: Int, t: Int) = key(id, t) in bridgedGones
    fun lifeAt(id: Int, t: Int): Life? = lives[id]?.lastOrNull { it.spawn <= t }?.takeIf { it.gone == null || t <= it.gone!! }

    private fun thin(rows: List<DoubleArray>, rough: Boolean, walking: Boolean): List<DoubleArray> {
        val pts = ArrayList<DoubleArray>(rows.size * 2)
        for ((i, r) in rows.withIndex()) { if (i > 0) rows[i - 1].let { p -> val gap = (r[0] - p[0]).toInt(); if (gap >= 3 || (gap == 2 && !farHalf)) pts += p.copyOf().also { it[0] = r[0] - 1 } }; pts += r }
        val far = BooleanArray(pts.size) { rough || farFromPlayers(pts[it]) }
        val kept = AdrCodec.greedyThin(pts.size) { k, c -> fits(pts, k, c, far, walking) }
        return pts.indices.filter { kept[it] }.map { pts[it] }
    }
    private fun farFromPlayers(p: DoubleArray): Boolean {
        for (rows in tracks) {
            var lo = 0; var hi = rows.size - 1; if (hi < 0 || rows[0][0] > p[0]) continue
            while (lo < hi) { val mid = (lo + hi + 1) ushr 1; if (rows[mid][0] <= p[0]) lo = mid else hi = mid - 1 }
            val q = rows[lo]; val dx = q[1] - p[1]; val dy = q[2] - p[2]; val dz = q[3] - p[3]; if (dx * dx + dy * dy + dz * dz < FAR * FAR) return false
        }; return true
    }
    private fun fits(pts: List<DoubleArray>, a: Int, c: Int, far: BooleanArray, walking: Boolean): Boolean {
        val pa = pts[a]; val pc = pts[c]; val span = pc[0] - pa[0]
        for (j in a + 1 until c) {
            val pj = pts[j]; val pos = if (far[j]) FAR_POS_TOL else POS_TOL; val ang = if (far[j]) FAR_ANG_TOL else ANG_TOL
            val f = if (span > LERP_GAP) 0.0 else (pj[0] - pa[0]) / span
            for (i in 1..3) if (kotlin.math.abs(pa[i] + (pc[i] - pa[i]) * f - pj[i]) > pos) return false
            val walk = if (walking && span <= LERP_GAP) walkDir(pa, pc, span) else null
            for (i in 4..5) if (!pa[i].isNaN() && !pc[i].isNaN() && !pj[i].isNaN()) {
                val want = if (walk != null) walkYaw(pa[i], walk, pc[i], pj[0] - pa[0], span) else pa[i] + turn(pc[i] - pa[i]) * f
                if (kotlin.math.abs(turn(want - pj[i])) > (if (walking && !far[j]) WALK_ANG_TOL else ang)) return false
            }
        }; return true
    }

    companion object {
        const val POS_TOL = 1.5; const val ANG_TOL = 35.0; const val SAME_SPOT = 0.5; const val FAR = 20.0
        const val FAR_POS_TOL = 5.0; const val FAR_ANG_TOL = 180.0; const val LERP_GAP = 60
        const val STAND = "minecraft:armor_stand"; const val WALK_ANG_TOL = 45.0
        private const val WALK_TURN = 3.0; private const val INVISIBLE = 2; private const val ANG_STEP = 20.0; private const val ROW_STEP = 0.5
        private val HIDDEN = Regex("display|marker|interaction|area_effect")
        private val NOT_WALKING = Regex("armor_stand|item|tnt|end_crystal|minecart|falling_block|giant|boat|firework|experience|painting|leash|eye_of|arrow|skull|fireball|bobber|potion|snowball|egg|pearl|trident")
        private val NOT_LOOK = setOf("k", "t", "id", "x", "y", "z", "yaw", "headYaw", "name", "c")
        private val READ_KINDS = setOf("spawn", "gone", "e", "stand", "eq", "name", "p", "meta")
        fun walks(type: String) = type.isNotEmpty() && !NOT_WALKING.containsMatchIn(type)
        fun walkDir(a: DoubleArray, c: DoubleArray, n: Double): Double? { val dx = c[1] - a[1]; val dz = c[3] - a[3]; return if (Math.hypot(dx, dz) / n < 0.04) null else Math.toDegrees(Math.atan2(-dx, dz)) }
        fun walkYaw(from: Double, dir: Double, to: Double, k: Double, n: Double): Double { val y = from + turn(dir - from) * minOf(1.0, k / WALK_TURN); return if (n - k < WALK_TURN) y + turn(to - y) * (1 - (n - k) / WALK_TURN) else y }
        fun turn(d: Double) = AdrCodec.turn(d); fun tenth(v: Double) = AdrCodec.roundDec(v, 1); fun hundredth(v: Double) = AdrCodec.roundDec(v, 2)
        fun angle(v: Double) = JsonPrimitive((Math.round(turn(v) / ANG_STEP) * ANG_STEP).toInt().let { if (it == -180) 180 else it })
        fun fifthOf(v: Double) = Math.round(v * 5) / 5.0; private fun key(id: Int, t: Int) = (id.toLong() shl 32) or (t.toLong() and 0xffffffffL)

        fun read(lines: Sequence<String>, skip: (Int) -> Boolean): MobPlan {
            var farHalf = false; val players = HashMap<String, MutableList<DoubleArray>>(); val lives = HashMap<Int, MutableList<Life>>()
            val current = HashMap<Int, Life>(); val spawnTicks = HashMap<Int, IntOpenHashSet>(); val stands = HashMap<Int, Boolean>()
            val shows = IntOpenHashSet(); val wornIds = IntOpenHashSet(); val heldHead = IntOpenHashSet()
            val looks = HashMap<Int, String>(); val bridged = LongOpenHashSet(); val bridgedGones = LongOpenHashSet()
            for (line in lines) {
                val kind = AdrCodec.kindOf(line) ?: continue; if (kind !in READ_KINDS) continue
                val l = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull() ?: continue
                if (kind == "meta") { farHalf = (l["farHalf"]?.asInt ?: 0) > 0; continue }; val t = l["t"]?.asInt ?: continue
                when (kind) {
                    "p" -> for (d in l.getAsJsonArray("d") ?: continue) { val r = d.asJsonArray; if (r.size() >= 4 && r[1].isJsonPrimitive) players.getOrPut(r[0].asString) { ArrayList() } += doubleArrayOf(t.toDouble(), r[1].asDouble, r[2].asDouble, r[3].asDouble) }
                    "e" -> for (d in l.getAsJsonArray("d") ?: continue) { val r = d.asJsonArray; current[r[0].asInt]?.rows?.add(doubleArrayOf(t.toDouble(), r[1].asDouble, r[2].asDouble, r[3].asDouble, r[4].asDouble, if (r.size() > 5) r[5].asDouble else Double.NaN)) }
                    "spawn" -> {
                        val id = l["id"]?.asInt ?: continue; if (skip(id)) continue; current[id]?.let { if (it.gone == null) it.gone = t }
                        val list = lives.getOrPut(id) { ArrayList() }; val type = l["type"]?.asString ?: ""
                        val look = JsonObject().apply { for ((k, v) in l.entrySet()) if (k !in NOT_LOOK) add(k, v) }.toString()
                        val prev = list.lastOrNull(); val pg = prev?.gone; val hasName = !(l["name"]?.asString.isNullOrEmpty() && l["c"]?.asString.isNullOrEmpty())
                        if (prev != null && pg != null && pg < t && current[id] == null && !prev.proj && !l.has("v") && prev.type == type && looks[id] == look) {
                            bridged.add(key(id, t)); bridgedGones.add(key(id, pg)); prev.gone = null; current[id] = prev
                            prev.rows += doubleArrayOf(t.toDouble(), l["x"]?.asDouble ?: 0.0, l["y"]?.asDouble ?: 0.0, l["z"]?.asDouble ?: 0.0, l["yaw"]?.asDouble ?: 0.0, l["headYaw"]?.asDouble ?: Double.NaN)
                            if (hasName) { prev.named = true; if (type == STAND) shows.add(id) }; continue
                        }
                        looks[id] = look
                        val life = Life(id, list.size, t, null, type, l.has("v")).apply { at = doubleArrayOf(l["x"]?.asDouble ?: 0.0, l["y"]?.asDouble ?: 0.0, l["z"]?.asDouble ?: 0.0); if (hasName) { named = true; if (type == STAND) shows.add(id) } }
                        list += life; current[id] = life; spawnTicks.getOrPut(id) { IntOpenHashSet() }.add(t)
                    }
                    "gone" -> l["id"]?.asInt?.let { current.remove(it)?.gone = t }
                    "stand" -> l["id"]?.asInt?.let { stands[it] = (stands[it] ?: true) && ((l["f"]?.asInt ?: 0) and INVISIBLE) != 0 }
                    "eq" -> {
                        val id = l["id"]?.takeIf { !it.isJsonNull }?.asInt ?: continue; val eq = l.getAsJsonArray("eq")
                        if (eq?.any { it is JsonPrimitive && it.asString.isNotEmpty() } == true || !l["headTex"]?.takeIf { !it.isJsonNull }?.asString.isNullOrEmpty()) { shows.add(id); wornIds.add(id) }
                        if ((eq?.firstOrNull() as? JsonPrimitive)?.asString == "minecraft:player_head") heldHead.add(id)
                    }
                    "name" -> l["id"]?.asInt?.let { if (!(l["name"]?.asString.isNullOrEmpty() && l["c"]?.asString.isNullOrEmpty())) { shows.add(it); current[it]?.named = true } }
                }
            }
            val nothing = IntOpenHashSet(); val named = IntOpenHashSet()
            for ((id, list) in lives) {
                for (life in list) { life.gone?.let { g -> life.folded = !life.proj && spawnTicks[id]?.contains(g) != true }; if (life.named) named.add(id) }
                if (list.all { HIDDEN.containsMatchIn(it.type) } || (list.all { it.type == STAND } && stands[id] == true && id !in shows)) nothing.add(id)
            }
            val pets = IntOpenHashSet().apply { for (id in heldHead) if (id !in named && lives[id]?.all { it.type == STAND } == true) add(id) }
            return MobPlan(nothing, lives, farHalf, players, wornIds, pets, bridged, bridgedGones)
        }
    }
}

internal class MobWriter(private val plan: MobPlan, private val dropped: (MobPlan.Life) -> Boolean) {
    private val rows = plan.rows(dropped); private val spawned = HashMap<Int, Int>()
    private class State(var spawn: JsonObject, var eq: String? = null, var stand: String? = null, var name: String? = null)
    private val now = HashMap<Int, State>(); private val left = HashMap<Int, State>(); private var pending: JsonObject? = null

    fun put(line: String, out: (String) -> Unit) {
        val head = AdrCodec.HEAD_RE.find(line); val kind = head?.groupValues?.get(1); val t = head?.groupValues?.get(2)?.toInt()
        if (t != null) inject(t - 1, out)
        when (kind) { "e" -> { flush(out); return }; "spawn", "gone", "stand", "eq", "name", "tag", "frame" -> {}; else -> { flush(out); out(line); return } }
        val l = JsonParser.parseString(line).asJsonObject; val id = l["id"]?.takeIf { !it.isJsonNull }?.asInt ?: run { flush(out); out(line); return }
        if (id in plan.nothing) return
        if (kind == "spawn" && l.has("v")) { flush(out); spawned.merge(id, 1, Int::plus); out(line); return }
        if (kind == "spawn" && plan.isBridged(id, t!!)) {
            flush(out); val life = plan.lifeAt(id, t); if (life == null || dropped(life)) return
            val c = l.strOrNull("c"); val name = l.strOrNull("name") ?: ""; val key = "$name\u0000${c ?: ""}"
            val st = now[id]; if (st == null || st.name == key) return; st.name = key
            out(AdrCodec.jObj("k" to "name", "t" to t, "id" to id, "name" to name, "c" to c).apply { plainName(this) }.toString()); return
        }
        if (kind == "spawn") {
            flush(out); val n = spawned.merge(id, 1, Int::plus)!! - 1; val life = plan.lives[id]?.getOrNull(n) ?: run { out(line); return }
            if (dropped(life)) { now.remove(id); left.remove(id); return }; pending = spawn(l, life, id); return
        }
        if (kind == "gone" && plan.isBridgedGone(id, t!!)) return
        val life = plan.lifeAt(id, t!!); if (life == null || dropped(life)) return; val st = now[id]
        when (kind) {
            "gone" -> { flush(out); now.remove(id)?.let { left[id] = it }; if (!life.folded) out(line) }
            "stand" -> {
                val key = AdrCodec.jArr(l["f"] ?: JsonNull.INSTANCE, l["pose"] ?: JsonNull.INSTANCE).toString()
                if (st != null && st.stand == key) return; st?.stand = key
                val p = pending; if (p != null && p["id"].asInt == id && p["t"].asInt == t) { l["f"]?.let { p.add("f", it) }; l["pose"]?.let { p.add("pose", it) }; return }
                flush(out); out(line)
            }
            "eq" -> { flush(out); val key = AdrCodec.jArr(l["eq"] ?: JsonNull.INSTANCE, l["headTex"] ?: JsonNull.INSTANCE).toString(); if (st != null && st.eq == key) return; st?.eq = key; out(line) }
            "name" -> { flush(out); val key = "${l.strOrNull("name") ?: ""}\u0000${l.strOrNull("c") ?: ""}"; if (st != null && st.name == key) return; st?.name = key; plainName(l); out(l.toString()) }
            else -> { flush(out); out(line) }
        }
    }
    fun end(out: (String) -> Unit) { flush(out); inject(Int.MAX_VALUE, out) }
    private fun inject(upTo: Int, out: (String) -> Unit) { while (rows.isNotEmpty() && rows.firstKey() <= upTo) { flush(out); val (t, d) = rows.pollFirstEntry(); out(AdrCodec.jObj("k" to "e", "t" to t, "d" to d).toString()) } }
    private fun flush(out: (String) -> Unit) { pending?.let { out(it.toString()) }; pending = null }
    private fun JsonObject.strOrNull(k: String) = get(k)?.takeIf { !it.isJsonNull }?.asString
    private fun spawn(l: JsonObject, life: MobPlan.Life, id: Int): JsonObject {
        val fields = JsonObject().apply { for ((k, v) in l.entrySet()) if (k !in PLACE && k != "name" && k != "c") add(k, v) }
        val name = l.strOrNull("name") ?: ""; val c = l.strOrNull("c"); val before = left.remove(id)
        val key = "$name\u0000${c ?: ""}"; val back = before != null && before.spawn == fields && before.name == key
        val o = JsonObject().apply {
            add("k", l["k"]); add("t", l["t"]); add("id", l["id"]); if (back) addProperty("b", 1) else for ((k, v) in l.entrySet()) if (k !in PLACE) add(k, v)
            val fine = life.type == MobPlan.STAND && id in plan.worn
            if (!life.sameSpot) for (k in COORDS) l[k]?.takeIf { it.isJsonPrimitive }?.let { add(k, if (fine) MobPlan.hundredth(it.asDouble) else MobPlan.tenth(it.asDouble)) }
            val yaw = l["yaw"]?.takeIf { it.isJsonPrimitive }?.asDouble; val head = l["headYaw"]?.takeIf { it.isJsonPrimitive }?.asDouble; remove("yaw"); remove("headYaw")
            if (yaw != null) add("yaw", MobPlan.angle(yaw)); if (head != null && (yaw == null || MobPlan.angle(head) != MobPlan.angle(yaw))) add("headYaw", MobPlan.angle(head))
            if (life.folded) addProperty("life", life.gone!! - life.spawn + 1); if (!back) plainName(this)
        }
        now[id] = if (back) State(fields, before!!.eq, before.stand, key) else State(fields, name = key); return o
    }
    companion object {
        private val PLACE = setOf("k", "t", "id", "x", "y", "z", "yaw", "headYaw"); private val COORDS = listOf("x", "y", "z")
        fun plainName(o: JsonObject) { val c = o["c"]?.takeIf { !it.isJsonNull }?.asString ?: return; if (o["name"]?.takeIf { !it.isJsonNull }?.asString == c.replace(AdrCodec.FORMAT_CODES, "")) o.remove("name") }
    }
}

internal object ProjPack {
    private const val VIA_TOL = 1.0; private const val MAX_VIAS = 4; private const val FLIGHT_MAX = 600
    fun line(p: UploadPacker.Proj): JsonObject {
        val s = p.spawn; val type = s["type"]?.asString ?: "minecraft:arrow"; val arrow = !(s.has("i") || s.has("a"))
        val x0 = s["x"].asDouble; val y0 = s["y"].asDouble; val z0 = s["z"].asDouble
        val seen = ArrayList<DoubleArray>().apply { add(doubleArrayOf(0.0, x0, y0, z0)) }
        var last = doubleArrayOf(0.0, x0, y0, z0) + (s.getAsJsonArray("v")?.map { it.asDouble }?.toDoubleArray() ?: doubleArrayOf(0.0, 0.0, 0.0))
        for (a in p.arcs) { val arc = a.asJsonArray; if (arc.size() < 7) continue; val f = DoubleArray(7) { arc[it].asDouble }; if (f[0] > seen.last()[0]) seen += f.copyOf(4); last = f }
        val stuck = p.stuck
        val end = if (stuck != null && stuck.size() >= 4) doubleArrayOf(stuck[0].asDouble, stuck[1].asDouble, stuck[2].asDouble, stuck[3].asDouble) else fly(last, ((p.gone ?: (p.t0 + 100)) - p.t0).toDouble(), s["a"]?.asDouble, s["i"]?.asDouble)
        val path = ArrayList<DoubleArray>().apply { add(seen[0]); if (end[0] > 0) add(end) }
        for (n in 0 until MAX_VIAS) {
            if (path.size < 2) break; var worst: DoubleArray? = null; var wd = VIA_TOL
            for (q in seen) { if (q[0] <= 0 || q[0] >= path.last()[0]) continue; val d = off(path, q, arrow); if (d > wd) { wd = d; worst = q } }
            if (worst == null) break; path += worst; path.sortBy { it[0] }
        }
        if (path.size > 1) for (m in p.moves) {
            val a = m.asJsonArray; if (a.size() < 4) continue; val q = doubleArrayOf(a[0].asDouble, a[1].asDouble, a[2].asDouble, a[3].asDouble); val prev = path.last()
            if (q[0] > prev[0] && (1..3).any { kotlin.math.abs(Math.round((q[it] - path[0][it]) * 10) - Math.round((prev[it] - path[0][it]) * 10)) > 1 }) path += q
        }
        return AdrCodec.jObj(
            "k" to "pj", "t" to s["t"], "id" to s["id"], "type" to type.takeIf { it != "minecraft:arrow" }, "x" to MobPlan.tenth(x0), "y" to MobPlan.tenth(y0), "z" to MobPlan.tenth(z0),
            "p" to if (path.size > 1) JsonArray().apply { for (q in path.drop(1)) { add(q[0].toInt()); for (i in 1..3) add(Math.round((q[i] - path[0][i]) * 10).toInt()) } } else null,
            "pw" to if (!arrow) 1 else null, "s" to if (stuck != null) 1 else null, "g" to p.gone?.let { it - p.t0 },
        )
    }
    private fun off(path: List<DoubleArray>, q: DoubleArray, arrow: Boolean): Double {
        var best = Double.MAX_VALUE
        for (k in 0 until path.size - 1) { val a = path[k]; val b = path[k + 1]; for (i in 0..40) { val p = at(a, b, a[0] + (b[0] - a[0]) * i / 40, arrow); best = minOf(best, Math.hypot(Math.hypot(p[0] - q[1], p[1] - q[2]), p[2] - q[3])) } }
        return best
    }
    fun at(a: DoubleArray, b: DoubleArray, tt: Double, arrow: Boolean): DoubleArray {
        val span = (b[0] - a[0]).takeIf { it > 0 } ?: 1.0; val f = (tt - a[0]) / span; val g = if (arrow) 0.025 * (tt - a[0]) * (b[0] - tt) else 0.0
        return doubleArrayOf(a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f + g, a[3] + (b[3] - a[3]) * f)
    }
    private fun fly(f: DoubleArray, until: Double, accel: Double?, inertia: Double?): DoubleArray {
        var x = f[1]; var y = f[2]; var z = f[3]; var vx = f[4]; var vy = f[5]; var vz = f[6]
        val n = minOf(maxOf(0, (until - f[0]).toInt()), FLIGHT_MAX)
        for (k in 0 until n) {
            if (inertia != null) { val len = Math.sqrt(vx * vx + vy * vy + vz * vz); val a = accel ?: 0.0; if (len > 1e-9) { vx += vx / len * a; vy += vy / len * a; vz += vz / len * a }; vx *= inertia; vy *= inertia; vz *= inertia }
            x += vx; y += vy; z += vz; if (inertia == null) { vx *= 0.99; vy = vy * 0.99 - 0.05; vz *= 0.99 }
        }; return doubleArrayOf(f[0] + n, x, y, z)
    }
}

internal class PlayerPlan private constructor(private val rows: TreeMap<Int, JsonArray>) {
    fun put(line: String, out: (String) -> Unit) {
        val head = AdrCodec.HEAD_RE.find(line); val t = head?.groupValues?.get(2)?.toInt()
        if (t != null) inject(t - 1, out); if (head?.groupValues?.get(1) != "p") { out(line); return }; inject(t!!, out)
    }
    fun end(out: (String) -> Unit) = inject(Int.MAX_VALUE, out)
    private fun inject(upTo: Int, out: (String) -> Unit) { while (rows.isNotEmpty() && rows.firstKey() <= upTo) { val (t, d) = rows.pollFirstEntry(); out(AdrCodec.jObj("k" to "p", "t" to t, "d" to d).toString()) } }
    private class Kind(val step: Double, val tol: Double, val ang: Double, val angStep: Double, val restTol: Double = tol)
    companion object {
        const val PLAYER_STEP = 0.1; const val PLAYER_TOL = 0.35; const val PLAYER_ANG = 15.0; const val CAM_BEFORE = 2.0; const val CAM_AFTER = 1.0; private const val NPC_VERSION = 2
        private val PLAYER = Kind(PLAYER_STEP, PLAYER_TOL, PLAYER_ANG, 5.0, PLAYER_STEP)
        private val NPC = Kind(0.2, 1.5, MobPlan.WALK_ANG_TOL, 20.0); private val SELF = Kind(0.05, 0.1, 2.0, 0.1, 0.02)
        fun read(lines: Sequence<String>, self: String, camTimes: DoubleArray): PlayerPlan {
            val open = HashMap<String, MutableList<Pair<Int, JsonArray>>>(); val stretches = ArrayList<List<Pair<Int, JsonArray>>>(); val selfRows = TreeMap<Int, JsonArray>()
            for (line in lines) {
                val head = AdrCodec.HEAD_RE.find(line) ?: continue; val kind = head.groupValues[1]; val t = head.groupValues[2].toInt()
                if (kind != "p" && kind != "pgone") continue; val l = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull() ?: continue
                if (kind == "pgone") { open.remove(l["name"]?.asString ?: continue)?.let { stretches += it }; continue }
                for (d in l.getAsJsonArray("d") ?: continue) {
                    val r = d as? JsonArray ?: continue; val name = r[0].asString
                    if (name == self || r.size() < 6 || (1..5).any { !r[it].isJsonPrimitive || !r[it].asJsonPrimitive.isNumber }) selfRows.getOrPut(t) { JsonArray() }.add(r)
                    else open.getOrPut(name) { ArrayList() } += t to r
                }
            }
            stretches += open.values; var look: Pair<JsonElement, JsonElement>? = null
            for ((t, d) in selfRows) for (e in d) { val r = e.asJsonArray; if (r.size() < 6 || r[0].asString != self) continue; if (look != null && camNear(camTimes, t)) { r.set(4, look.first); r.set(5, look.second) }; look = r[4] to r[5] }
            val out = TreeMap<Int, JsonArray>(); val mine = ArrayList<Pair<Int, JsonArray>>()
            for ((t, d) in selfRows) for (e in d) { val r = e.asJsonArray; if (r[0].asString == self && r.size() >= 6 && (1..5).all { r[it].isJsonPrimitive && r[it].asJsonPrimitive.isNumber }) mine += t to r else out.getOrPut(t) { JsonArray() }.add(r) }
            if (mine.isNotEmpty()) stretches += mine
            for (list in stretches) for ((t, r) in thin(list, if (list === mine) SELF else null)) out.getOrPut(t) { JsonArray() }.add(r)
            return PlayerPlan(out)
        }
        private fun thin(list: List<Pair<Int, JsonArray>>, kind: Kind? = null): List<Pair<Int, JsonArray>> {
            val first = list.first().second; val k = kind ?: if (first.size() > 7 && runCatching { first[7].asInt }.getOrNull() == NPC_VERSION) NPC else PLAYER
            class Pt(val t: Int, val v: DoubleArray, val row: JsonArray, val must: Boolean) { var rest = false }
            val pts = ArrayList<Pt>(list.size * 2); var extra: String? = null
            for ((i, tr) in list.withIndex()) {
                val (t, r) = tr; val v = DoubleArray(5) { r[it + 1].asDouble }
                if (i > 0) pts.last().let { p -> if (t - p.t >= 2) pts += Pt(t - 1, p.v, p.row, false) }
                val e = JsonArray().apply { for (j in 6 until r.size()) add(r[j]) }.toString(); pts += Pt(t, v, r, i == 0 || e != extra); extra = e
            }
            fun same(p: Pt, q: Pt) = p.v[0] == q.v[0] && p.v[1] == q.v[1] && p.v[2] == q.v[2]
            for ((i, p) in pts.withIndex()) p.rest = (i > 0 && same(p, pts[i - 1])) || (i + 1 < pts.size && same(p, pts[i + 1]))
            val kept = AdrCodec.greedyThin(pts.size) { a, c ->
                val pa = pts[a]; val pc = pts[c]; val span = (pc.t - pa.t).toDouble()
                for (j in a + 1 until c) {
                    val pj = pts[j]; if (pj.must) return@greedyThin false
                    val f = if (span > MobPlan.LERP_GAP) 0.0 else (pj.t - pa.t) / span; val tol = if (pj.rest) k.restTol else k.tol
                    for (i in 0..2) if (kotlin.math.abs(pa.v[i] + (pc.v[i] - pa.v[i]) * f - pj.v[i]) > tol) return@greedyThin false
                    val walk = if (k === NPC && span <= MobPlan.LERP_GAP) MobPlan.walkDir(doubleArrayOf(0.0, pa.v[0], pa.v[1], pa.v[2]), doubleArrayOf(0.0, pc.v[0], pc.v[1], pc.v[2]), span) else null
                    val yaw = if (walk != null) MobPlan.walkYaw(pa.v[3], walk, pc.v[3], (pj.t - pa.t).toDouble(), span) else pa.v[3] + MobPlan.turn(pc.v[3] - pa.v[3]) * f
                    if (kotlin.math.abs(MobPlan.turn(yaw - pj.v[3])) > k.ang || kotlin.math.abs(MobPlan.turn(pa.v[4] + MobPlan.turn(pc.v[4] - pa.v[4]) * f - pj.v[4])) > k.ang) return@greedyThin false
                }; true
            }
            return pts.indices.filter { kept[it] }.map { idx ->
                val p = pts[idx]
                p.t to JsonArray().apply {
                    add(p.row[0]); for (i in 0..2) add(MobPlan.hundredth(Math.round(p.v[i] / k.step) * k.step))
                    for (i in 3..4) (Math.round(MobPlan.turn(p.v[i]) / k.angStep) * k.angStep).let { add(if (k.angStep < 1) MobPlan.tenth(it) else JsonPrimitive(it.toInt())) }
                    for (j in 6 until p.row.size()) add(p.row[j])
                }
            }
        }
        private fun camNear(times: DoubleArray, t: Int): Boolean { var i = java.util.Arrays.binarySearch(times, t - CAM_BEFORE); if (i < 0) i = -i - 1; return i < times.size && times[i] <= t + CAM_AFTER }
    }
}
