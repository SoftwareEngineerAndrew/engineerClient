package com.engineerclient.p3sim

import com.engineerclient.EngineerClient
import com.google.gson.*
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.world.level.block.state.BlockState
import java.io.*
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.*

data class P(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: P) = P(x + o.x, y + o.y, z + o.z); operator fun minus(o: P) = P(x - o.x, y - o.y, z - o.z); operator fun times(k: Double) = P(x * k, y * k, z * k)
    fun dist(o: P) = Math.sqrt((x - o.x) * (x - o.x) + (y - o.y) * (y - o.y) + (z - o.z) * (z - o.z))
}

class GhostRun(val clazz: String, val skill: String, val time: Int, val frames: List<Frame>, val events: List<Ev>, val sectionN: IntArray, val date: Long = 0) {
    data class Frame(val p: P, val yaw: Float, val pitch: Float, val held: String = ""); data class Ev(val n: Int, val type: String, val a: String = "", val k: Int = 0)
    fun frame(n: Int) = frames[n.coerceIn(0, frames.size - 1)]; val end get() = frames.size - 1
    val jobs get() = events.filter { it.type == "done" }.map { it.a } + events.filter { it.type == "gate" }.map { "gate ${it.k}" }
    fun toJson(): String = JsonObject().apply {
        addProperty("v", VERSION); addProperty("class", clazz); addProperty("skill", skill); addProperty("time", time); addProperty("date", date)
        add("sections", JsonArray().apply { sectionN.forEach(::add) }); val f = JsonArray(); val heldAt = JsonArray(); var held = ""
        frames.forEachIndexed { i, fr -> f.add(r(fr.p.x, 100.0)); f.add(r(fr.p.y, 100.0)); f.add(r(fr.p.z, 100.0)); f.add(r(fr.yaw.toDouble(), 10.0)); f.add(r(fr.pitch.toDouble(), 10.0)); if (fr.held != held) { held = fr.held; heldAt.add(JsonArray().apply { add(i); add(held) }) } }
        add("frames", f); add("held", heldAt); add("events", JsonArray().apply { events.forEach { e -> add(JsonArray().apply { add(e.n); add(e.type); add(e.a); add(e.k) }) } })
    }.toString()
    companion object {
        const val VERSION = 1; private fun r(d: Double, scale: Double) = Math.round(d * scale) / scale
        fun fromJson(text: String): GhostRun? = runCatching {
            val o = JsonParser.parseString(text).asJsonObject; if (o.get("v")?.asInt != VERSION) return null; val f = o.getAsJsonArray("frames"); if (f.size() == 0 || f.size() % 5 != 0) return null
            val heldAt = o.getAsJsonArray("held")?.map { it.asJsonArray.let { a -> a[0].asInt to a[1].asString } }.orEmpty(); var h = 0; var held = ""
            val frames = List(f.size() / 5) { i -> while (h < heldAt.size && heldAt[h].first <= i) held = heldAt[h++].second; Frame(P(f[i * 5].asDouble, f[i * 5 + 1].asDouble, f[i * 5 + 2].asDouble), f[i * 5 + 3].asFloat, f[i * 5 + 4].asFloat, held) }
            val events = o.getAsJsonArray("events").map { it.asJsonArray.let { a -> Ev(a[0].asInt, a[1].asString, a[2].asString, a[3].asInt) } }
            val sections = o.getAsJsonArray("sections").map { it.asInt }.toIntArray(); val time = o.get("time").asInt; if (sections.size != 6 || time !in frames.indices) return null
            GhostRun(o.get("class").asString, o.get("skill").asString, time, frames, events, sections, o.get("date")?.asLong ?: 0)
        }.getOrNull()
    }
}

class GhostRecording(val clazz: String, val skill: String) {
    val frames = ArrayList<GhostRun.Frame>(); val events = ArrayList<GhostRun.Ev>(); val sectionN = IntArray(6) { -1 }.also { it[1] = 0 }
    fun frame(n: Int, f: GhostRun.Frame) { if (n < 0) return; while (frames.size < n) frames += frames.lastOrNull() ?: f; if (frames.size == n) frames += f else frames[n] = f }
    fun event(n: Int, type: String, a: String = "", k: Int = 0) { if (n >= 0) events += GhostRun.Ev(n, type, a, k) }
    fun section(s: Int, n: Int) { if (s in 1..5 && sectionN[s] < 0) sectionN[s] = n }
    fun finish(date: Long = System.currentTimeMillis()): GhostRun? {
        val time = sectionN[5]; if (time !in frames.indices) return null; val end = frames.size - 1
        val evs = events.filter { it.n in 0..end }.map { e -> if (e.type != "leap") e else (maxOf(1, e.n)..minOf(e.n + 2, end)).maxByOrNull { frames[it].p.dist(frames[it - 1].p) }?.takeIf { frames[it].p.dist(frames[it - 1].p) > LEAP_JUMP }?.let { e.copy(n = it) } ?: e }.withIndex().sortedWith(compareBy({ it.value.n }, { it.index })).map { it.value }
        return GhostRun(clazz, skill, time, frames.toList(), evs, sectionN.copyOf(), date)
    }
    companion object { const val LEAP_JUMP = 4.0 }
}

object GhostStore {
    private val cache = HashMap<String, GhostRun?>(); var root: File? = null; private val dir get() = root ?: File(Minecraft.getInstance().gameDirectory, "config/engineerclient/p3sim-best")
    private fun file(skill: String, clazz: String) = File(File(dir, skill.replace(Regex("[^A-Za-z0-9 _-]"), "_")), "$clazz.json.gz")
    @Synchronized fun best(skill: String, clazz: String): GhostRun? = cache.getOrPut("$skill/$clazz") { runCatching { file(skill, clazz).takeIf { it.exists() }?.inputStream()?.use { raw -> GZIPInputStream(raw).use { GhostRun.fromJson(it.readBytes().decodeToString()) } } }.getOrNull() }
    fun better(new: GhostRun, old: GhostRun?) = old == null || new.time <= old.time
    @Synchronized fun offer(run: GhostRun): Pair<Boolean, GhostRun?> {
        val old = best(run.skill, run.clazz); if (!better(run, old)) return false to old; val f = file(run.skill, run.clazz).apply { parentFile.mkdirs() }; val tmp = File("${f.path}.tmp")
        GZIPOutputStream(tmp.outputStream()).use { it.write(run.toJson().encodeToByteArray()) }; if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }; cache["${run.skill}/${run.clazz}"] = run; return true to old
    }
    @Synchronized fun forget(skill: String, clazz: String) { file(skill, clazz).delete(); cache.remove("$skill/$clazz") }
}

object GhostCapture {
    private const val KEEP_IN_CORE = 40; private const val KEEP_MAX = 400; private var rec: GhostRecording? = null; private var phase: GoldorPhase? = null; private var wasSwinging = false; private var inCoreFor = 0
    fun start(p: GoldorPhase) { drop(); if (p.from != 1 || p.practice) return; val c = P3Sim.myClass ?: return; rec = GhostRecording(c.name, P3Plan.skillName()); phase = p; inCoreFor = 0; wasSwinging = false }
    fun drop() { rec = null; phase = null }; fun invalidate(why: String) { if (rec != null) { drop(); Sim.note("§7This run won't count as a best ($why).") } }
    fun stopped(p: GoldorPhase) { if (p === phase) if (p.section >= 5) keep() else drop() }; fun event(type: String, a: String = "", k: Int = 0) { phase?.let { rec?.event(it.n, type, a, k) } }
    fun tick(p: GoldorPhase) {
        val r = rec ?: return; if (p !== phase) return; val player = Sim.player ?: return; if (player.isCreative || player.isSpectator || player.abilities.flying) { invalidate("creative, spectator or flying"); return }
        val n = p.n; val pos = player.position(); r.section(p.section, n); r.frame(n, GhostRun.Frame(P(pos.x, pos.y, pos.z), player.yRot, player.xRot, heldKey(SimItems.idOf(player.mainHandItem))))
        if (player.isSwinging && !wasSwinging) r.event(n, "swing"); wasSwinging = player.isSwinging; if (p.section >= 5) { if (GoldorPhase.CORE_BOX.contains(pos)) inCoreFor++; if (inCoreFor >= KEEP_IN_CORE || n - r.sectionN[5] >= KEEP_MAX) keep() }
    }
    private fun keep() { val r = rec ?: return; drop(); val run = r.finish() ?: return; EngineerClient.safely("p3sim ghost save") { val (saved, old) = GhostStore.offer(run); val label = Roles.label(Party.CLASSES.first { it.name == run.clazz }); if (saved) Sim.note("§dNew best as $label§7 (${run.skill}): §f${secs(run.time)}§7${old?.let { " (was ${secs(it.time)})" } ?: ""}. The $label bot can play it (menu > Plan).") } }
    private fun secs(n: Int) = "%.2fs".format(Locale.ROOT, n / 20.0); fun heldKey(id: String?) = id?.takeIf { it != "SKYBLOCK_MENU" } ?: ""
}

class GhostPlayer(val run: GhostRun, private val world: World, private val body: Body) {
    interface World { fun sectionStart(s: Int): Int?; fun stationDone(id: String): Boolean; fun canDo(id: String): Boolean; fun gateDown(s: Int): Boolean; fun canGate(s: Int): Boolean; fun eeArrivedAt(into: Int, who: String): Int?; fun eeReadyAt(into: Int): Int?; fun recoredAt(who: String): Int?; fun positionOf(who: String): P? }
    interface Body { fun move(p: P, yaw: Float, pitch: Float, held: String); fun complete(id: String); fun gate(s: Int); fun leap(who: String, at: P); fun swing(); fun eeOn(into: Int); fun eeLeft(into: Int); fun recore(); fun working(id: String?); fun giveUp(job: String) }
    enum class Kind { DONE, GATE, LEAP, EE_ON, EE_LEAVE, RECORE, ENTER, GO }
    sealed class Anchor(val rec: Int) { class Section(val s: Int, rec: Int) : Anchor(rec); class EeOn(val into: Int, val who: String, rec: Int) : Anchor(rec); class Ready(val into: Int, rec: Int) : Anchor(rec); class Recore(val who: String, rec: Int) : Anchor(rec); override fun toString() = "${javaClass.simpleName}@$rec" }
    class Action(val kind: Kind, val rec: Int, val settle: Int, val arg: String, val k: Int, val anchors: List<Anchor>) {
        val waitedFor = maxOf(settle, anchors.maxOfOrNull { it.rec } ?: settle); val work = (rec - waitedFor).coerceAtLeast(0); val job get() = if (kind == Kind.GATE) "gate $k" else arg
        override fun toString() = "$kind(${if (kind == Kind.DONE || kind == Kind.LEAP) arg else "$k"} @$rec settle $settle work $work $anchors)"
    }
    val actions: List<Action> = build(run); var shift = 0; private set; var next = 0; private set; var shown = -1; private set; private var waitingSince = -1
    private var offset = ZERO; private var blendFrom = 0; private var blendEnd = -1; private val leapt = ArrayList<Pair<String, Int>>(); private var workingOn: String? = null
    val finished get() = next >= actions.size && shown >= run.end; var status = ""; private set; val jobs get() = actions.filter { it.kind == Kind.DONE || it.kind == Kind.GATE }.map { it.job }
    fun leaptOnto(who: String, since: Int) = leapt.any { it.first == who && it.second >= since }
    fun expectsLeap(who: String, into: Int) = actions.drop(next).any { it.kind == Kind.LEAP && it.arg == who && it.anchors.any { an -> an is Anchor.EeOn && an.into == into } }
    fun earlyEnters(into: Int) = actions.any { it.kind == Kind.EE_ON && it.k == into }; fun eeSpot(into: Int) = actions.firstOrNull { it.kind == Kind.EE_ON && it.k == into }?.let { run.frame(it.rec) }

    fun tick(n: Int) {
        var guard = 0
        while (guard++ < 32) {
            val a = actions.getOrNull(next) ?: run { show(n - shift); status = if (finished) "finished" else "playing out"; return }; val at = n - shift
            if (at < a.settle) { show(at); status = "on its way to $a"; return }; if (waitingSince < 0) waitingSince = n; if (alreadyDone(a)) { fire(a, n); continue }
            val ready = readyAt(a); if (ready == null || n < ready) { if (ready == null && gaveUp(a, n)) { fire(a, n); continue }; show(minOf(at, hold(a))); status = if (ready == null) "waiting: ${a.anchors.joinToString()}" else "${a.kind} in ${ready - n}"; return }
            if (!fire(a, n)) { show(minOf(at, hold(a))); status = "blocked: $a"; return }
        }
    }
    private fun gaveUp(a: Action, n: Int) = waitingSince >= 0 && n - waitingSince >= MAX_WAIT + a.rec - a.settle
    private fun alreadyDone(a: Action) = (a.kind == Kind.DONE && world.stationDone(a.arg)) || (a.kind == Kind.GATE && world.gateDown(a.k))
    private fun hold(a: Action) = if (a.kind in HOLD_AT_REC) a.rec else maxOf(a.rec - 1, a.settle)
    fun readyAt(a: Action): Int? { var g = a.settle + shift; for (an in a.anchors) g = maxOf(g, when (an) { is Anchor.Section -> world.sectionStart(an.s); is Anchor.EeOn -> world.eeArrivedAt(an.into, an.who); is Anchor.Ready -> world.eeReadyAt(an.into); is Anchor.Recore -> world.recoredAt(an.who) } ?: return null); return g + a.work }
    private fun fire(a: Action, n: Int): Boolean {
        when (a.kind) {
            Kind.DONE -> if (!world.stationDone(a.arg)) { if (world.canDo(a.arg)) body.complete(a.arg) else if (!gaveUp(a, n)) return false else body.giveUp(a.arg) }
            Kind.GATE -> if (!world.gateDown(a.k)) { if (world.canGate(a.k)) body.gate(a.k) else if (!gaveUp(a, n)) return false else body.giveUp(a.job) }
            Kind.LEAP -> world.positionOf(a.arg)?.let { to -> body.leap(a.arg, to); leapt += a.arg to n; offset = to - run.frame(a.rec).p; blendFrom = a.rec; blendEnd = actions.getOrNull(next + 1)?.settle?.coerceAtLeast(a.rec) ?: a.rec }
            Kind.EE_ON -> body.eeOn(a.k); Kind.EE_LEAVE -> body.eeLeft(a.k); Kind.RECORE -> body.recore(); Kind.ENTER, Kind.GO -> {}
        }
        waitingSince = -1; shift = n - a.rec; next++; show(a.rec); return true
    }
    private fun show(at: Int) {
        val t = at.coerceIn(0, run.end); if (t > shown) { val from = shown; shown = t; var swings = 0; for (e in run.events) if (e.type == "swing" && e.n in (from + 1)..t && swings++ < 3) body.swing(); val f = run.frame(t); body.move(f.p + blend(t), f.yaw, f.pitch, f.held) }
        val id = actions.getOrNull(next)?.takeIf { it.kind == Kind.DONE && shown >= it.settle && isTerminal(it.arg) && !world.stationDone(it.arg) }?.arg; if (id != workingOn) { workingOn = id; body.working(id) }
    }
    fun blend(t: Int) = when { blendEnd < 0 || t < blendFrom || t > blendEnd -> ZERO; blendEnd == blendFrom -> if (t == blendFrom) offset else ZERO; else -> offset * ((blendEnd - t).toDouble() / (blendEnd - blendFrom)) }
    companion object {
        const val SETTLE = 3.0; const val BACK = 40; const val MAX_WAIT = 600; const val STAND = 1.5; const val MIN_STAND = 5; private val ZERO = P(0.0, 0.0, 0.0); private val HOLD_AT_REC = setOf(Kind.DONE, Kind.GATE, Kind.EE_ON, Kind.RECORE); private val TERMINAL_ID = Regex("S\\d T\\d")
        fun eeOwner(planned: String?, players: Set<String>, ghostsThere: List<String>, ghosts: Set<String>) = when { planned != null && planned in players -> planned; ghostsThere.isNotEmpty() -> ghostsThere.first(); planned == null || planned in ghosts -> null; else -> planned }
        fun sectionOf(job: String) = job.removePrefix("gate ").toIntOrNull() ?: job.substring(1, 2).toInt()
        fun isDevice(id: String) = id.endsWith(" SS") || id.endsWith(" Lights") || id.endsWith(" Arrows") || id.endsWith(" Target"); fun isTerminal(id: String) = TERMINAL_ID.matches(id)
        fun settle(run: GhostRun, from: Int, at: Int): Int { val p = run.frame(at).p; var m = at; while (m - 1 >= from && m - 1 >= 0 && run.frame(m - 1).p.dist(p) <= SETTLE) m--; return m }
        fun build(run: GhostRun): List<Action> {
            val me = run.clazz; val ev = run.events.withIndex().sortedWith(compareBy({ it.value.n }, { it.index })).map { it.value }; fun sec(s: Int) = run.sectionN.getOrNull(s)?.takeIf { it >= 0 && s >= 2 }?.let { Anchor.Section(s, it) }
            class Raw(val n: Int, val order: Int, val make: (Int) -> Action); val raw = ArrayList<Raw>()
            ev.forEachIndexed { i, e ->
                when (e.type) {
                    "done" -> raw += Raw(e.n, i) { prev -> Action(Kind.DONE, e.n, settle(run, prev, e.n), e.a, 0, if (isDevice(e.a)) emptyList() else listOfNotNull(sec(sectionOf(e.a)))) }
                    "gate" -> raw += Raw(e.n, i) { prev -> Action(Kind.GATE, e.n, settle(run, prev, e.n), "", e.k, listOfNotNull(sec(e.k))) }
                    "leap" -> raw += Raw(e.n, i) { prev -> val s = settle(run, prev, (e.n - 1).coerceAtLeast(prev)); Action(Kind.LEAP, e.n, s, e.a, 0, listOfNotNull(ev.lastOrNull { it.type == "ee" && it.a == e.a && it.n <= e.n }?.let { Anchor.EeOn(it.k, e.a, it.n) }, ev.lastOrNull { it.type == "recore" && it.a == e.a && it.n <= e.n }?.let { Anchor.Recore(e.a, it.n) }, startedDuring(run, s, e.n))) }
                    "recore" -> if (e.a == me) raw += Raw(e.n, i) { _ -> Action(Kind.RECORE, e.n, e.n, "", 0, emptyList()) }
                    "core" -> if (ev.indexOfFirst { it.type == "core" } == i) raw += Raw(e.n, i) { prev -> Action(Kind.ENTER, e.n, settle(run, prev, (e.n - 1).coerceAtLeast(prev)), "", 5, listOfNotNull(sec(5))) }
                    "ee" -> if (e.a == me && ev.indexOfFirst { it.type == "ee" && it.a == me && it.k == e.k } == i) { val into = e.k; raw += Raw(e.n, i) { _ -> Action(Kind.EE_ON, e.n, e.n, "", into, emptyList()) }; val j = ev.indices.firstOrNull { x -> val l = ev[x]; l.type == "left" && l.a == me && l.k == into && l.n >= e.n && ev.none { it.type == "back" && it.k == into && it.n in l.n..l.n + BACK } } ?: -1; if (j >= 0) raw += Raw(ev[j].n, j) { _ -> Action(Kind.EE_LEAVE, ev[j].n, e.n, "", into, listOfNotNull(ev.lastOrNull { it.type == "landed" && it.n in e.n..ev[j].n }?.let { Anchor.Ready(into, it.n) }, startedDuring(run, e.n, ev[j].n))) } }
                }
            }
            val out = ArrayList<Action>(); var prev = 0; for (r in raw.sortedWith(compareBy<Raw> { it.n }.thenBy { it.order })) { val a = r.make(prev); out += if (a.settle < prev) Action(a.kind, a.rec, prev.coerceAtMost(a.rec), a.arg, a.k, a.anchors) else a; prev = a.rec }
            return (out + departures(run, out)).withIndex().sortedWith(compareBy({ it.value.rec }, { if (it.value.kind == Kind.GO) 0 else 1 }, { it.index })).map { it.value }
        }
        private fun startedDuring(run: GhostRun, from: Int, to: Int) = (2..5).filter { run.sectionN[it] in (from + 1)..to }.maxByOrNull { run.sectionN[it] }?.let { Anchor.Section(it, run.sectionN[it]) }
        fun departures(run: GhostRun, actions: List<Action>): List<Action> {
            val out = ArrayList<Action>(); var from = 0; for (i in 0..actions.size) { val until = if (i < actions.size) actions[i].settle else run.end; var m = from; while (m < until) { val p = run.frame(m).p; var e = m; while (e + 1 <= until && run.frame(e + 1).p.dist(p) <= STAND) e++; if (e - m >= MIN_STAND && e + 1 <= until) startedDuring(run, m, e + 1)?.let { out += Action(Kind.GO, e + 1, m, "", it.s, listOf(it)) }; m = e + 1 }; if (i < actions.size) from = maxOf(from, actions[i].rec) }; return out
        }
    }
}

object GhostGuard {
    private const val EVERY = 15; private const val R = 5; private const val Y_MIN = -3; private const val Y_MAX = 4; private const val TOTAL = (Y_MAX - Y_MIN + 1) * (R * 2 + 1) * (R * 2 + 1)
    private var ticks = 0; private var suspects: HashMap<BlockPos, BlockState>? = null
    private inline fun forBox(cx: Int, cy: Int, cz: Int, fn: (BlockPos.MutableBlockPos) -> Unit) { val pos = BlockPos.MutableBlockPos(); for (y in Y_MIN..Y_MAX) for (z in -R..R) for (x in -R..R) fn(pos.set(cx + x, cy + y, cz + z)) }
    fun clientTick() { if (!P3Sim.inSim || SimServer.level == null || ++ticks % EVERY != 0) return; val mc = Minecraft.getInstance(); val c = mc.player?.blockPosition() ?: return; val level = mc.level ?: return; val snap = arrayOfNulls<BlockState>(TOTAL); var i = 0; forBox(c.x, c.y, c.z) { snap[i++] = level.getBlockState(it) }; SimServer.run("ghost check") { compare(c.x, c.y, c.z, snap) } }
    private fun compare(cx: Int, cy: Int, cz: Int, snap: Array<BlockState?>) {
        val level = SimServer.level ?: return; val player = SimServer.player ?: return; val last = suspects; var next: HashMap<BlockPos, BlockState>? = null; var ghosts: ArrayList<Pair<BlockPos, BlockState>>? = null; var i = 0
        forBox(cx, cy, cz) { pos -> val s = snap[i++] ?: return@forBox; if (level.getBlockState(pos).block !== s.block) { val imm = pos.immutable(); if (last != null && last[imm] == s) (ghosts ?: ArrayList<Pair<BlockPos, BlockState>>().also { ghosts = it }).add(imm to s) else (next ?: HashMap<BlockPos, BlockState>().also { next = it })[imm] = s } }
        suspects = next; val found = ghosts ?: return; found.forEach { (p, _) -> player.connection.send(ClientboundBlockUpdatePacket(level, p)) }
        val desc = found.take(8).joinToString("; ") { (p, s) -> "${p.x},${p.y},${p.z} game ${s.block.descriptionId.substringAfterLast('.')} server ${level.getBlockState(p).block.descriptionId.substringAfterLast('.')}" }
        EngineerClient.logger.info("[p3sim] ghost blocks fixed ({}): {} | phase {} practice {} n {}", found.size, desc, Fight.phase?.javaClass?.simpleName, Practice.active, Fight.serverTick)
    }
}

object Recorder {
    private const val IN_A_ROW = 50; private var inRow = 0; private var out: BufferedWriter? = null; private var file: File? = null; private val events = ArrayList<String>()
    val dir: File get() = File(Minecraft.getInstance().gameDirectory, "config/engineerclient/p3sim-runs")
    fun begin(what: String) {
        finish(); if (!P3Sim.record) { inRow = 0; return }; if (inRow >= IN_A_ROW) { P3Sim.recordS.value = false; inRow = 0; return Sim.note("§cRecord Runs is off: $IN_A_ROW runs recorded in a row (config/engineerclient/p3sim-runs). Turn it back on for $IN_A_ROW more.") }
        inRow++; runCatching { dir.mkdirs(); val f = File(dir, "run-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS"))}.jsonl"); file = f; out = f.bufferedWriter(); line(JsonObject().apply { addProperty("start", what); addProperty("class", P3Sim.myClass.name); addProperty("skill", P3Plan.preset().name); add("mine", JsonArray().apply { P3Plan.mine().forEach(::add) }); addProperty("ping", P3Sim.ping); addProperty("speed", P3Sim.speed) }) }
    }
    fun event(text: String) { if (out != null) events += text }
    fun tick(serverTick: Int) {
        val w = out ?: return; runCatching { val o = JsonObject().apply { addProperty("t", serverTick); val phase = Fight.phase; addProperty("phase", phase?.name); addProperty("pt", phase?.t); Sim.player?.let { p -> add("you", JsonArray().apply { add(r(p.x)); add(r(p.y)); add(r(p.z)); add(r(p.yRot.toDouble())); add(r(p.xRot.toDouble())) }); if (p.containerMenu !== p.inventoryMenu) addProperty("window", p.containerMenu.javaClass.simpleName); SimItems.idOf(p.mainHandItem)?.let { addProperty("held", it) } }; if (phase is GoldorPhase) { addProperty("n", phase.n); addProperty("section", phase.section); add("left", JsonArray().apply { phase.stations.filter { it.section == phase.section && !it.done }.forEach { add(it.id) } }); Party.record(this) }; if (events.isNotEmpty()) { add("ev", JsonArray().apply { events.forEach(::add) }); events.clear() } }; w.write(o.toString()); w.newLine() }
    }
    fun finish() { val w = out ?: return; out = null; events.clear(); runCatching { w.close() }; file?.let { Sim.note("§7Run recorded: §f${it.name}") } }
    private fun line(o: JsonObject) { out?.apply { write(o.toString()); newLine() } }; fun r(d: Double) = Math.round(d * 100) / 100.0
}