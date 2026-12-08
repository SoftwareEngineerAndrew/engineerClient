package com.engineerclient.p3sim

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonClass.*
import com.engineerclient.EngineerClient
import com.google.gson.*
import com.mojang.authlib.GameProfile
import net.minecraft.client.Minecraft
import net.minecraft.core.*
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.*
import net.minecraft.tags.FluidTags
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.*
import net.minecraft.world.item.*
import net.minecraft.world.item.component.*
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.Blocks as McBlocks
import net.minecraft.world.phys.*
import java.io.*
import java.util.*
import java.util.zip.GZIPInputStream
import kotlin.collections.ArrayDeque
import kotlin.math.*
import kotlin.random.Random

object Party {
    val CLASSES by lazy { listOf(HEALER, BERSERK, ARCHER, TANK, MAGE) }
    private const val WALK = 0.85; private const val BLINK = 10.0; private const val DIG = 0.6; private const val CORE_N = 118.0
    private const val RELEASE_DELAY = 6; private const val IN_GRACE = 40; private const val HURRY = 4.0; private const val LEG_BLEND = 6.0; private const val TERMINAL_LEAD = 40; private const val MIN_LEAD = 12; private const val WALL = Double.MAX_VALUE

    class Bot(val clazz: DungeonClass, val slot: Int) {
        val name = Roles.label(clazz); var entity: Mannequin? = null; var pos: Vec3 = Vec3.ZERO; var yaw = 0f; var pitch = 0f; var face: Pair<Float, Float>? = null; var to: Vec3? = null; var goAt = 0; var due = -1
        var working: Station? = null; var inSection = 0; var hold = false; var vy = 0.0; var blinkReady = 0; var blinkAt = -100; var leaptAt = -100; var heldKey = ""; var ghost: GhostPlayer? = null; var lead = 0
        var route: Routes.Route? = null; var routeTo: Vec3? = null; var routeT = 0.0; var routeHeld: String? = null; var routeHeldUntil = -1; var dig: ArrayDeque<Vec3>? = null; var leadTo: Vec3? = null; var leadFrames: List<GhostRun.Frame>? = null; var legs: Legs? = null
    }
    class Piece(val type: String, val frames: List<GhostRun.Frame>, val id: String, val k: Int, val land: List<GhostRun.Frame> = emptyList())
    class Legs(val pieces: List<Piece>) { var i = 0; var t = 0.0; var from: Vec3? = null; var land = 0; val leaptOnto = HashSet<String>(); fun expectsLeap(c: String) = pieces.drop(i).any { it.type == "leap" && it.id == c } }
    class Ee(val into: Int, val label: String, val spot: Vec3, val yaw: Float, val pitch: Float, val owner: DungeonClass?) { val byYou get() = owner != null && Players.isPlayerClass(owner); val player get() = Players.playerOf(owner) }
    class Mate(val name: String, val clazz: DungeonClass, val player: ServerPlayer?, val bot: Bot?) { val pos: Vec3 get() = player?.position() ?: bot!!.pos; val yaw: Float get() = player?.yRot ?: bot!!.yaw; val pitch: Float get() = player?.xRot ?: bot!!.entity?.xRot ?: bot!!.pitch; val here: Boolean get() = player != null || bot?.entity != null; val profile: GameProfile get() = player?.gameProfile ?: profile(bot!!) }
    private class Job(val job: String, val bot: Bot, val timeSection: Int, var sec: Double) { var at = -1 }
    private class Leap(val bot: Bot, val at: Int, val youAt: Vec3? = null, val onto: () -> Target?)
    private class Target(val pos: Vec3, val name: String? = null, val yaw: Float? = null)
    private fun Bot.asTarget() = Target(pos, name, yaw); private fun ServerPlayer.asTarget() = Target(position(), gameProfile.name, yRot)

    private var botsFor: GoldorPhase? = null; private val ees = arrayOfNulls<Ee>(7); private val bots = ArrayList<Bot>()
    private var dbgN = 0; private var dbgS = 0; private var curPhase: GoldorPhase? = null; private var generation = 0; private var leadIn = false
    private val I4_STAND get() = STANDS.getValue("S4 Target"); private var i4Shot = 0; private val SS_START = Vec3(110.9, 121.5, 91.5); private var ssClick = 0
    private val EARLY_DEVICES = setOf("S3 Arrows", "S4 Target"); private val jobs = ArrayList<Job>(); private val leaps = ArrayList<Leap>(); private val ontoLeaps = ArrayList<Roles.Move>()
    private var planned = 0; private var lastLeap = 0; private var recoredN = -1; private var youInCoreN = -1; private var coreEeLeaps = false; private var coreIn = false
    private val youArrived = BooleanArray(6); private val eeArrived = BooleanArray(6); private val preleapAt = IntArray(6); private val eeSpotBy = IntArray(6); private val holdJob = arrayOfNulls<String>(6); private val waitsFor = arrayOfNulls<List<String>>(6)
    private val youOn = Array(6) { HashSet<DungeonClass>() }; private val holdNoted = BooleanArray(6); private val released = BooleanArray(6); private val readyAt = IntArray(6) { -1 }; private val sectionN = IntArray(6)
    private val eeArrivedN = IntArray(6) { -1 }; private val youArrivedN = IntArray(6) { -1 }; private val youLeftN = IntArray(6) { -1 }; private val allInAt = IntArray(7) { -1 }
    private val botsOn get() = P3Sim.bots && !Practice.active; private val planOn get() = !Practice.active; private var legsRead: Pair<String, Map<String, Pair<List<Piece>, List<GhostRun.Frame>>>>? = null

    fun mates(viewer: ServerPlayer?): List<Mate> {
        val classless = viewer != null && !Players.hasClass(viewer); val mine = viewer?.let { Players.classOf(it) } ?: P3Sim.ownClass; val all = bots()
        return (if (classless) CLASSES else P3Plan.orderFor(mine)).mapNotNull { c -> val pl = Players.playerOf(c)?.takeIf { it !== viewer }; if (pl != null) Mate(pl.gameProfile.name, c, pl, null) else all.firstOrNull { it.clazz == c }?.let { Mate(it.name, c, null, it) } }
    }
    fun rosterChanged() { bots(); (Fight.phase as? P1Maxor)?.botsChanged(); (Fight.phase as? P2Storm)?.botsChanged(); val ph = Fight.phase as? GoldorPhase ?: return; if (!planOn || botsFor !== ph) return; for (c in P3Plan.botOrder()) if (!Players.isPlayerClass(c) && botOf(c)?.entity == null) takeOver(ph, c, null, P3Plan.plan().jobsOf[c].orEmpty().toSet()); adoptOrphans(ph) }
    private fun jobDone(phase: GoldorPhase, job: String) = phase.stations.firstOrNull { it.id == job }?.done == true || (phase.stations.none { it.id == job } && job.startsWith("gate") && phase.gateIsDown(sectionOf(job)))
    private fun scheduleJob(phase: GoldorPhase, job: String, bot: Bot, from: Int, tsIn: Int, secIn: Double, immediate: Boolean = false): Job? {
        if (jobDone(phase, job)) return null; val s = phase.stations.firstOrNull { it.id == job }?.section ?: job.removePrefix("gate ").toIntOrNull() ?: return null; if (s < from) return null
        val ts = if (tsIn < from || (immediate && tsIn <= from)) from else tsIn; val sec = if (tsIn < from) 0.5 else if (immediate && tsIn <= from) 0.0 else secIn
        return Job(job, bot, ts, sec).also { if (immediate && tsIn <= from) it.at = phase.n + 20; jobs += it }
    }
    private fun adoptOrphans(phase: GoldorPhase) {
        val ghostJobs = bots.flatMap { it.ghost?.jobs.orEmpty() }.toSet(); val crew = bots.filter { it.ghost == null && it.entity != null && !it.hold }.ifEmpty { return }; val plan = P3Plan.plan()
        for (job in P3Plan.allJobs()) {
            if (Players.isPlayerJob(job) || job in ghostJobs || jobs.any { it.job == job }) continue; val s = phase.stations.firstOrNull { it.id == job }?.section ?: job.removePrefix("gate ").toIntOrNull() ?: continue
            val bot = P3Plan.doer(job)?.let { c -> crew.firstOrNull { it.clazz == c } } ?: plan.owners[job]?.firstNotNullOfOrNull { c -> crew.firstOrNull { it.clazz == c } } ?: crew.minByOrNull { b -> jobs.count { it.bot === b } } ?: continue
            val (ts, sec) = plan.times[job] ?: (s to 5.0); if (scheduleJob(phase, job, bot, phase.section, ts, sec, immediate = true) != null) { dbg("§e${bot.name}§7 picks up $job (nobody had it)"); walkOn(bot, phase.n) }
        }
    }
    private fun posOf(c: DungeonClass?) = Players.playerOf(c)?.position(); fun eeOf(into: Int): Ee? = ees.getOrNull(into)
    private fun resolveEes() {
        val plan = P3Plan.plan()
        for (into in 2..6) {
            val k = if (into == 6) 5 else into; val base = P3Plan.earlyEnters.firstOrNull { it.into == into }
            val owner = GhostPlayer.eeOwner(plan.ee[k]?.name, Players.playerClasses().map { it.name }.toSet(), bots.filter { it.ghost?.earlyEnters(k) == true }.map { it.clazz.name }, bots.filter { it.ghost != null }.map { it.clazz.name }.toSet())
            val c = CLASSES.firstOrNull { it.name == owner }; val f = if (into == 6) null else bots.firstOrNull { it.clazz == c }?.ghost?.eeSpot(k)
            val js = base?.let { e -> Players.playerOf(c)?.takeIf { !Sim.isHost(it) }?.let { Players.spotOf(it, e.key) } }; val spot = base?.let { P3Plan.eeSpot(it) }
            ees[into] = when { c == null -> null; f != null -> Ee(into, base?.label ?: "EE$into", Vec3(f.p.x, f.p.y, f.p.z), f.yaw, f.pitch, c); base != null && js != null -> Ee(into, base.label, Vec3(js.x, js.y, js.z), js.yaw, js.pitch, c); base != null && spot != null -> Ee(into, base.label, Vec3(spot.x, spot.y, spot.z), spot.yaw, spot.pitch, c); else -> null }
        }
    }
    private fun dbg(text: String) { val line = "§8[bots S$dbgS %.2f] §7$text".format((dbgN - sectionN[dbgS.coerceIn(0, 5)]) / 20.0); if (P3Sim.debugBots) Sim.chat(line) else Recorder.event(line) }
    fun record(o: JsonObject) {
        fun v(p: Vec3?) = p?.let { JsonArray().apply { add(Recorder.r(it.x)); add(Recorder.r(it.y)); add(Recorder.r(it.z)) } }
        o.add("bots", JsonArray().apply { for (b in bots) add(JsonObject().apply { addProperty("name", b.name); add("pos", v(b.pos)); b.to?.let { add("to", v(it)); addProperty("goAt", b.goAt); addProperty("due", b.due) }; addProperty("in", b.inSection); if (b.hold) addProperty("hold", true); b.working?.let { addProperty("working", it.id) }; add("jobs", JsonArray().apply { jobs.filter { it.bot === b }.forEach { add("${it.job}@${it.at}") } }) }) })
        o.addProperty("ee", "arrived=${eeArrived.toList()} youOn=${youOn.toList()} preleapAt=${preleapAt.toList()} spotBy=${eeSpotBy.toList()}"); if (leaps.isNotEmpty()) o.addProperty("leaps", leaps.joinToString { "${it.bot.name}@${it.at}" })
    }
    private fun Vec3.short() = "%.1f %.1f %.1f".format(x, y, z)
    private fun go(b: Bot, to: Vec3, at: Int, due: Int, why: String, face: Pair<Float, Float>? = null, lead: Int = 0) {
        if (b.legs != null) return; b.face = face; b.lead = lead; if (b.to != to) dbg("§e${b.name}§7 -> $why (${to.short()}, ${"%.0f".format(b.pos.distanceTo(to))} blocks${if (due >= 0) ", due in ${(due - dbgN) / 20.0}s" else ""}${if (at > dbgN) ", leaves in ${(at - dbgN) / 20.0}s" else ""})")
        b.to = to; b.goAt = at; b.due = due
    }
    fun bots(): List<Bot> {
        val order = P3Plan.botOrder(); val want = order.filter { !Players.isPlayerClass(it) }; if (bots.map { it.clazz } == want) return bots; val midP3 = botsFor != null && Fight.phase === botsFor
        if (bots.any { it.entity != null } || midP3) { val gone = bots.filter { it.clazz !in want }; for (b in gone) { b.entity?.discard(); b.entity = null; jobs.removeAll { it.bot === b }; leaps.removeAll { it.bot === b } }; bots.removeAll(gone.toSet()); if (bots.map { it.clazz }.toSet() == want.toSet() || bots.any { it.entity != null } || midP3) return bots }
        clear(); bots.clear(); want.forEach { bots += Bot(it, order.indexOf(it) + 1) }; return bots
    }
    fun takeOver(phase: GoldorPhase, c: DungeonClass, at: Vec3?, theirs: Set<String>) {
        if (!planOn || botsFor !== phase || Players.isPlayerClass(c)) return; val had = botOf(c); if (had?.entity != null) return; val order = P3Plan.botOrder()
        val b = had ?: Bot(c, order.indexOf(c) + 1).also { bots += it; bots.sortBy { x -> order.indexOf(x.clazz) } }; b.inSection = phase.section
        for (into in 2..5) if (eeOf(into)?.owner == c) { if (into <= phase.section || youArrived[into]) { eeArrived[into] = true; if (eeArrivedN[into] < 0) eeArrivedN[into] = phase.n }; if (into <= phase.section) released[into] = true }
        val plan = P3Plan.plan(); val others = Sim.players().filter { Players.classOf(it) != c }; val todo = theirs.filter { j -> others.none { j in Players.jobsOf(it) } && jobs.none { it.job == j } && !jobDone(phase, j) }
        put(b, at ?: todo.firstOrNull { (phase.stations.firstOrNull { s -> s.id == it }?.section ?: 0) == phase.section }?.let(::spotOf) ?: Sim.host?.position() ?: CORE_SPOT)
        for (job in todo) { val s = phase.stations.firstOrNull { it.id == job }?.section ?: job.removePrefix("gate ").toIntOrNull() ?: continue; val (ts, sec) = plan.times[job] ?: (s to 5.0); scheduleJob(phase, job, b, phase.section, ts, sec, immediate = true) }
        dbg("§e${b.name}§7 takes over the ${c.name}'s jobs: ${jobs.filter { it.bot === b }.joinToString { it.job }}"); if (coreIn) { b.inSection = 5; go(b, CORE_SPOT.add(0.0, 0.0, 2.0), phase.n, -1, "the core") } else walkOn(b, phase.n)
    }
    fun bot(slot: Int) = bots().getOrNull(slot - 1); private fun botOf(c: DungeonClass?) = bots.firstOrNull { it.clazz == c }
    fun clear() { generation++; jobs.clear(); leaps.clear(); bots.forEach { it.entity?.discard(); it.entity = null; it.to = null; it.due = -1; it.working = null; it.hold = false; it.inSection = 0; it.vy = 0.0; it.blinkReady = 0; it.blinkAt = -100; it.leaptAt = -100; it.heldKey = ""; it.ghost = null; it.route = null; it.routeTo = null; it.routeHeld = null; it.routeHeldUntil = -1; it.leadTo = null; it.leadFrames = null; it.legs = null }; leadIn = false }
    fun startLeadIn(ticks: Int) {
        if (!botsOn) return; leadIn = true; resolveEes(); val plan = P3Plan.plan()
        for (b in bots()) {
            val dev = earlyDevice(b, plan); if (dev != null) { b.pos = STANDS.getValue(dev); Spots.startLook(dev).let { b.yaw = it.first; b.pitch = it.second }; place(b); continue }
            if (P3Plan.ghostOn(b.clazz) && GhostStore.best(P3Plan.skillName(), b.clazz.name) != null) continue; val lead = if (P3Sim.realMoves) legLead(b.clazz.name) else null
            if (lead != null) { b.leadFrames = lead; b.leadTo = lead.last().p.vec(); leadFrame(b, 0); dbg("§e${b.name}§7 lead-in as yours: ${b.leadTo!!.short()}"); continue }
            val to = leadInTarget(b, plan) ?: continue; b.leadTo = to; go(b, to, 0, ticks, "where it starts P3 (lead-in)")
        }
    }
    private fun i4Bot(phase: GoldorPhase) {
        val n = phase.n; val target = phase.devices.target; val st = phase.stations.firstOrNull { it.id == "S4 Target" }; val b = jobs.firstOrNull { it.job == "S4 Target" }?.bot?.takeIf { it.entity != null && it.ghost == null && it.to == null && it.pos.distanceTo(I4_STAND) <= 1.0 }
        if (b == null || st == null || st.done || n < 0) { target.botOn = null; return }; target.botOn = b.name; b.routeHeld = "TERMINATOR"; b.routeHeldUntil = n + 5; val cell = target.shown
        val aim = (cell?.let { Vec3(it.x + 0.5, it.y + 0.5, it.z.toDouble()) } ?: Vec3(66.5 + Random.nextDouble(-2.5, 2.5), 128.5 + Random.nextDouble(-2.5, 2.5), 50.0)).add(0.0, 0.7, 0.0)
        lookAt(b, aim); if (n < i4Shot || (cell == null && Random.nextInt(10) != 0)) return; i4Shot = n + if (cell != null) 3 + Random.nextInt(4) else 8; val eye = b.pos.add(0.0, 1.62, 0.0); val v = aim.subtract(eye).normalize().scale(3.0)
        swing(b); Sim.sound(SoundEvents.ARROW_SHOOT, 1f, 1f / (Random.nextFloat() * 0.4f + 1.2f) + 0.5f, eye, SoundSource.PLAYERS); Bows.launch(eye, eye.add(v), v)
    }
    private fun ssBot(phase: GoldorPhase) {
        val n = phase.n; val st = phase.stations.firstOrNull { it.id == "S1 SS" }; val b = jobs.firstOrNull { it.job == "S1 SS" }?.bot?.takeIf { it.ghost == null && it.to == null && it.pos.distanceTo(STANDS.getValue("S1 SS")) <= 3.0 }
        if (b == null || st == null || st.done || n < 0 || n < ssClick) return; lookAt(b, if (n < 10) SS_START else Vec3(110.9, 120.5 + Random.nextInt(4), 92.5 + Random.nextInt(4))); swing(b)
        ssClick = n + if (n < 10) 4 else if (Random.nextInt(5) == 0) 15 + Random.nextInt(15) else 4 + Random.nextInt(6)
    }
    private fun lookAt(b: Bot, at: Vec3) { SimItems.yawPitchTo(b.pos.add(0.0, 1.62, 0.0), at).let { b.yaw = it.first; b.pitch = it.second }; place(b) }
    fun tickLeadIn(t: Int) { if (leadIn) for (b in bots) if (b.leadFrames != null) leadFrame(b, t) else { move(b, t); hold(b, t) } }
    private fun leadFrame(b: Bot, t: Int) { val f = b.leadFrames?.let { it[t.coerceIn(0, it.size - 1)] } ?: return; b.pos = f.p.vec(); b.yaw = f.yaw; b.pitch = f.pitch; b.to = null; b.vy = 0.0; setHeld(b, f.held.ifEmpty { "breaker" }); place(b) }
    private fun botJobs(c: DungeonClass, plan: Roles.Plan) = P3Plan.allJobs().filter { j -> !Players.isPlayerJob(j) && (P3Plan.doer(j)?.takeIf { !Players.isPlayerClass(it) } ?: plan.owners[j]?.firstOrNull()) == c }
    private fun earlyDevice(b: Bot, plan: Roles.Plan): String? {
        fun time(j: String) = plan.times[j] ?: (sectionOf(j) to 5.0)
        return botJobs(b.clazz, plan).minWithOrNull(compareBy({ time(it).first }, { time(it).second }))?.takeIf { it in EARLY_DEVICES && time(it).first == 1 }
    }
    private fun leadInTarget(b: Bot, plan: Roles.Plan): Vec3? {
        val c = b.clazz; if (P3Plan.ghostOn(c) && GhostStore.best(P3Plan.skillName(), c.name) != null) return null
        fun time(j: String) = plan.times[j] ?: (sectionOf(j) to 5.0)
        val mine = botJobs(c, plan)
        for (k in 2..4) { val ee = eeOf(k) ?: continue; if (ee.owner == c && !ee.byYou && mine.none { time(it).first < k }) return ee.spot }
        return mine.filter { time(it).first == 1 }.minWithOrNull(compareBy({ time(it).second }, { it }))?.takeIf { it !in EARLY_DEVICES }?.let(::spotOf)
    }
    fun allIn(box: AABB) = !botsOn || bots.all { it.entity == null || box.contains(it.pos) }; private fun put(b: Bot, at: Vec3) { if (P3Sim.bots) spawn(b, at) else { b.pos = at; b.entity = null } }

    fun startP3(phase: GoldorPhase) {
        val walked = if (leadIn && phase.arrived && phase.from == 1) bots.filter { it.leadTo != null }.associate { it.clazz to (it.pos to it.leadTo!!) } else emptyMap()
        clear(); youArrived.fill(false); eeArrived.fill(false); preleapAt.fill(-1); eeSpotBy.fill(-1); holdJob.fill(null); waitsFor.fill(null); youOn.forEach { it.clear() }
        holdNoted.fill(false); released.fill(false); readyAt.fill(-1); allInAt.fill(-1); eeArrivedN.fill(-1); youArrivedN.fill(-1); youLeftN.fill(-1); recoredN = -1; youInCoreN = -1
        coreEeLeaps = false; coreIn = false; i4Shot = 0; ssClick = 0; ontoLeaps.clear(); planned = 0; lastLeap = 0; if (planOn) { bots(); if (botsOn && phase.from == 1) startGhosts(phase) }
        botsFor = if (planOn) phase else null; resolveEes(); if (!planOn) return; if (P3Sim.realMoves) Routes.preload(); val from = phase.from.coerceIn(1, 5); for (i in 0..from) eeArrived[i] = true
        val plan = P3Plan.plan(); val ghostJobs = bots.flatMap { it.ghost?.jobs.orEmpty() }.toSet(); val crew = bots.filter { it.ghost == null }
        for (job in P3Plan.allJobs()) {
            if (Players.isPlayerJob(job) || job in ghostJobs || jobDone(phase, job)) continue; val s = phase.stations.firstOrNull { it.id == job }?.section ?: job.removePrefix("gate ").toIntOrNull() ?: continue
            var (ts, sec) = plan.times[job] ?: (s to 5.0); val bot = P3Plan.doer(job)?.let { botOf(it)?.takeIf { b -> b.ghost == null } } ?: plan.owners[job]?.firstNotNullOfOrNull { botOf(it)?.takeIf { b -> b.ghost == null } } ?: crew.minByOrNull { b -> jobs.count { it.bot === b && it.timeSection == ts } } ?: continue
            if (P3Plan.skill == P3Plan.RANDOM) sec = P3Plan.botMin + Random.nextDouble() * (P3Plan.botMax - P3Plan.botMin).coerceAtLeast(0.0); scheduleJob(phase, job, bot, from, ts, sec)
        }
        spread(plan)
        if (P3Plan.helper) {
            for (job in P3Plan.allJobs()) if (P3Plan.isMine(job) && P3Plan.isStacked(job)) { val bot = P3Plan.helperOf(job)?.let(::botOf)?.takeIf { it.ghost == null } ?: continue; val (ts, sec) = plan.times[job] ?: (sectionOf(job) to 5.0); scheduleJob(phase, job, bot, from, ts, sec)?.let { dbg("helper: §e${bot.name}§7 does your stacked $job too, by ${it.sec}s into S${it.timeSection}") } }
            for (pl in Sim.players()) if (!Sim.isHost(pl)) { val theirs = Players.jobsOf(pl); for ((job, c) in Players.profile(pl).stacks) if (job in theirs) { val bot = botOf(c)?.takeIf { it.ghost == null } ?: continue; val (ts, sec) = plan.times[job] ?: (sectionOf(job) to 5.0); scheduleJob(phase, job, bot, from, ts, sec)?.let { dbg("helper: §e${bot.name}§7 does ${pl.gameProfile.name}'s stacked $job too, by ${it.sec}s into S${it.timeSection}") } } }
            for (h in P3Plan.preset().helps) { if (h.section < from || Sim.players().none { pl -> Players.jobsOf(pl).let { js -> h.yours in js && h.jobs.all { it in js } } }) continue; val bot = P3Plan.doer(h.by)?.takeIf { !Players.isPlayerClass(it) }?.let(::botOf)?.takeIf { it.ghost == null } ?: continue; for (j in h.jobs) scheduleJob(phase, j, bot, from, h.section, h.at)?.let { dbg("helper: §e${bot.name}§7 gets $j by ${h.at}s into S${h.section}") } }
        }
        for (b in bots) {
            b.inSection = from; b.dig = null; val g = b.ghost; if (g != null) { val f = g.run.frame(0); b.yaw = f.yaw; b.pitch = f.pitch; spawn(b, f.p.vec()); g.tick(phase.n); place(b); continue }
            val lg = legsFor(b, from); val f = lg?.pieces?.firstOrNull { it.frames.isNotEmpty() }?.frames?.first(); if (lg != null && f != null) { b.legs = lg; b.yaw = f.yaw; b.pitch = f.pitch; put(b, walked[b.clazz]?.first?.takeIf { it.distanceTo(f.p.vec()) <= 3.0 } ?: f.p.vec()); place(b); continue }
            val core = eeOf(5)?.owner == b.clazz && from >= 3; if (core) { b.inSection = 5; eeArrived[5] = true; b.hold = from < 5; eeOf(5)?.let { b.yaw = it.yaw; b.pitch = it.pitch } }
            val first = next(b)?.takeIf { sectionOf(it.job) == from }
            val start = when { core -> CORE_EE; from == 1 && next(b)?.let { it.job in EARLY_DEVICES && it.timeSection == 1 } == true -> STANDS.getValue(next(b)!!.job); from == 1 && next(b)?.let { it.timeSection == 1 && it.sec <= 1.0 } == true -> spotOf(next(b)!!.job); from == 1 -> startPos(1); first != null -> spotOf(first.job); else -> eeOf(from)?.spot ?: startPos(from) }
            val w = walked[b.clazz]; if (w != null && !core && next(b)?.job !in EARLY_DEVICES) { put(b, w.first); if (w.first.distanceTo(w.second) > 0.5 && w.second == start) go(b, start, phase.n, phase.n, "where it starts P3 (still on its way)") } else put(b, start)
        }
    }
    private fun startGhosts(phase: GoldorPhase) { val names = ArrayList<String>(); for (b in bots) { if (!P3Plan.ghostOn(b.clazz)) continue; val run = GhostStore.best(P3Plan.skillName(), b.clazz.name) ?: continue; b.ghost = GhostPlayer(run, GhostWorld(b, phase), GhostBody(b, phase)); names += "§d${b.name}§7 (${"%.2f".format(Locale.ROOT, run.time / 20.0)}s)" }; if (names.isNotEmpty()) Sim.note("Your best runs play: ${names.joinToString(", ")}.") }
    private fun P.vec() = Vec3(x, y, z); private fun Vec3.p() = P(x, y, z)

    private class GhostWorld(val b: Bot, val phase: GoldorPhase) : GhostPlayer.World {
        override fun sectionStart(s: Int) = if (s <= phase.section) (if (s <= 1) 0 else sectionN[s]) else null
        override fun stationDone(id: String) = phase.stations.firstOrNull { it.id == id }?.done ?: true
        override fun canDo(id: String): Boolean { val st = phase.stations.firstOrNull { it.id == id } ?: return false; if (st.done || (st.section != phase.section && !(st.kind == Station.Kind.DEVICE && st.section > phase.section))) return false; return !(st.section == phase.section && holding(phase) && phase.stations.count { it.section == phase.section && !it.done } == 1) }
        override fun gateDown(s: Int) = phase.gateIsDown(s); override fun canGate(s: Int) = phase.section >= s
        override fun eeArrivedAt(into: Int, who: String) = eeOf(into)?.owner?.takeIf { it.name == who }?.let { (if (Players.isPlayerClass(it)) youArrivedN[into] else eeArrivedN[into]).takeIf { t -> t >= 0 } } ?: 0
        override fun eeReadyAt(into: Int) = if (eeOf(into)?.owner == b.clazz) readyAt[into].takeIf { it >= 0 } else 0
        override fun recoredAt(who: String) = eeOf(5)?.owner?.takeIf { it.name == who }?.let { (if (Players.isPlayerClass(it)) youInCoreN else recoredN).takeIf { t -> t >= 0 } } ?: 0
        override fun positionOf(who: String) = posOf(Players.classByName(who))?.p() ?: bots.firstOrNull { it.clazz.name == who }?.pos?.p()
    }
    private class GhostBody(val b: Bot, val phase: GoldorPhase) : GhostPlayer.Body {
        override fun move(p: P, yaw: Float, pitch: Float, held: String) { b.pos = p.vec(); b.yaw = yaw; b.pitch = pitch; b.to = null; setHeld(b, held) }
        override fun complete(id: String) { val st = phase.stations.firstOrNull { it.id == id } ?: return; if (st.kind == Station.Kind.LEVER) phase.pullLever(st, b.name) else st.complete(b.name); if (st.kind == Station.Kind.DEVICE) phase.devices.shownDone(st.label); dbg("§d${b.name}§7 (ghost) did $id") }
        override fun gate(s: Int) { if (phase.blowGate(s, b.name)) dbg("§d${b.name}§7 (ghost) blew gate $s") }
        override fun leap(who: String, at: P) { val onto = Players.classByName(who)?.let { Players.playerOf(it)?.asTarget() ?: botOf(it)?.asTarget() }; leapTo(b, Target(at.vec(), onto?.name, onto?.yaw), phase.n); dbg("§d${b.name}§7 (ghost) leaps onto $who") }
        override fun swing() = swing(b); override fun eeOn(into: Int) { if (eeOf(into)?.owner == b.clazz) { b.inSection = maxOf(b.inSection, into); b.hold = true; arrivedOnEe(b, into, phase.n) } }
        override fun eeLeft(into: Int) { if (eeOf(into)?.owner == b.clazz) { released[into] = true; b.hold = false; dbg("§d${b.name}§7 (ghost) moves on from EE$into") } }
        override fun recore() { if (eeOf(5)?.owner == b.clazz && recoredN < 0) { recoredN = phase.n; GhostCapture.event("recore", b.clazz.name) } }
        override fun working(id: String?) { b.working = id?.let { i -> phase.stations.firstOrNull { it.id == i } } }
        override fun giveUp(job: String) { val bot = bots.filter { it.ghost == null }.minByOrNull { o -> jobs.count { it.bot === o } } ?: return; jobs += Job(job, bot, phase.section, 0.0).also { it.at = phase.n }; dbg("§d${b.name}§7 (ghost) couldn't do $job: §e${bot.name}§7 does"); walkOn(bot, phase.n) }
    }

    private fun arrivedOnEe(b: Bot, into: Int, n: Int) {
        eeArrived[into] = true; if (eeArrivedN[into] < 0) eeArrivedN[into] = n; GhostCapture.event("ee", b.clazz.name, into); val ee = eeOf(into) ?: return
        if (P3Sim.debugBots) dbg("§a${b.name} is on its ${ee.label} spot§7, holding") else Sim.note("§e${b.name}§7 is on ${ee.label}.")
        P3Plan.preset().mines[if (into == 5) "core" else "ee$into"]?.forEach { pos -> if (!Sim.level.getBlockState(pos).isAir) { Sim.level.levelEvent(2001, pos, Block.getId(Sim.level.getBlockState(pos))); Blocks.set(pos, McBlocks.AIR.defaultBlockState()) } }
    }
    private fun trackYou(phase: GoldorPhase) {
        val n = phase.n
        for (into in 2..5) {
            val ee = eeOf(into)?.takeIf { it.byYou } ?: continue; val d = ee.player?.position()?.distanceTo(ee.spot) ?: continue
            if (youArrivedN[into] < 0) { if (phase.section < into && d <= 3.0) { youArrivedN[into] = n; GhostCapture.event("ee", ee.owner!!.name, into) } }
            else if (youLeftN[into] < 0 && d > 3.0) { youLeftN[into] = n; GhostCapture.event("left", ee.owner!!.name, into) }
            else if (youLeftN[into] >= 0 && d <= 3.0 && n - youLeftN[into] <= GhostPlayer.BACK) { youLeftN[into] = -1; GhostCapture.event("back", ee.owner!!.name, into) }
        }
        val inCore = Sim.players().firstOrNull { GoldorPhase.CORE_BOX.contains(it.position()) }; if (phase.section >= 5 && youInCoreN < 0 && inCore != null) { youInCoreN = n; GhostCapture.event("core"); Players.classOf(inCore).takeIf { eeOf(5)?.owner == it }?.let { GhostCapture.event("recore", it.name) } }
    }
    private fun spread(plan: Roles.Plan) {
        for (b in bots) for (ts in 1..5) { val role = plan.jobsOf[b.clazz].orEmpty(); val mine = jobs.filter { it.bot === b && it.timeSection == ts }.sortedWith(compareBy<Job> { it.sec }.thenBy { role.indexOf(it.job).let { i -> if (i < 0) 99 else i } }); var prev = 0.0; var i = 0; while (i < mine.size) { val t = mine[i].sec; val g = mine.drop(i).takeWhile { it.sec == t }; g.forEachIndexed { k, j -> j.sec = prev + (t - prev) * (k + 1) / g.size }; prev = t; i += g.size } }
    }
    fun tickP3(phase: GoldorPhase) {
        trackYou(phase); if (!planOn) return; val n = phase.n; val s = phase.section; dbgN = n; dbgS = s; curPhase = phase; if (P3Sim.debugBots && n % 40 == 0) dbgHolds()
        if (s != planned) { planned = s; sectionN[s.coerceIn(0, 5)] = n; dbg("§bsection $s starts"); if (s >= 5) for (b in bots) if (b.legs != null) { b.legs = null; b.to = null; if (b.hold && b === coreBot() && eeArrived[5] && !released[5]) { b.inSection = 5; continue }; b.hold = false; b.inSection = 4 }; sectionStarted(phase, s) }
        val beaten = HashSet<Bot>(); jobs.removeAll { j -> jobDone(phase, j.job).also { if (it) beaten += j.bot } }; beaten.filter { b -> leaps.none { it.bot === b } }.forEach { walkOn(it, n) }; youAtEarlyEnter(phase)
        leaps.filter { n >= it.at }.forEach { l -> if (l.youAt != null && Sim.players().none { it.position().distanceTo(l.youAt) <= 3.0 }) return@forEach; leaps.remove(l); if (l.bot.legs != null) return@forEach; l.onto()?.let { dbg("§e${l.bot.name}§7 leaps (${it.pos.short()})"); leapTo(l.bot, it, n); walkOn(l.bot, n) } }
        val held = holding(phase); val finished = ArrayList<Bot>()
        jobs.removeAll { j ->
            if (j.at < 0 || n < j.at) return@removeAll false; if (!inReach(j.bot, j.job) && j.bot.legs == null) { dbg("§e${j.bot.name}§7 wasn't at ${j.job} on time: put there"); j.bot.hold = false; j.bot.dig = null; arrive(j.bot, spotOf(j.job)) }
            val st = phase.stations.firstOrNull { it.id == j.job }
            if (st != null) { if (st.section == s && held && phase.stations.count { it.section == s && !it.done } == 1) return@removeAll false; if (st.kind != Station.Kind.TERMINAL) swing(j.bot); if (st.kind == Station.Kind.LEVER) phase.pullLever(st, j.bot.name) else st.complete(j.bot.name); if (st.kind == Station.Kind.DEVICE) phase.devices.shownDone(st.label); if (!st.done) return@removeAll false }
            else { val k = sectionOf(j.job); if (!phase.gateIsDown(k)) { swing(j.bot); if (!phase.blowGate(k, j.bot.name)) return@removeAll false } }
            dbg("§e${j.bot.name}§7 did ${j.job}"); j.bot.working = null; finished += j.bot; true
        }
        finished.forEach { walkOn(it, n) }; ghosts(phase); earlyEnterBots(phase); preleaps(phase); ontoLeapsTick(phase); releaseEarlyEnterers(phase); recoreAfterJobs(phase); intoCoreWhenRecored(phase)
        for (b in bots) when { b.legs != null -> legTick(b, phase); b.ghost == null -> move(b, n); else -> place(b) }; i4Bot(phase); ssBot(phase)
        for (b in bots) { if (b.ghost != null) continue; val was = b.working; b.working = next(b)?.takeIf { it.at >= 0 && it.at - n <= 40 && b.pos.distanceTo(spotOf(it.job)) <= 2.5 }?.let { j -> phase.stations.firstOrNull { it.id == j.job && it.kind == Station.Kind.TERMINAL } }; if (b.working != null && b.working !== was) swing(b); if (b.legs == null) hold(b, n) }
    }

    private fun legsFor(b: Bot, from: Int): Legs? { if (!P3Sim.realMoves || !botsOn || from != 1) return null; val pieces = legPieces(b.clazz.name)?.takeIf { it.isNotEmpty() } ?: return null; dbg("§e${b.name}§7 moves as your legs: ${pieces.count { it.type == "move" && it.frames.isNotEmpty() }} pieces" + pieces.filter { it.type == "move" && it.frames.isEmpty() }.let { m -> if (m.isEmpty()) "" else " (§cnone recorded§7 into ${m.joinToString { it.id }})" }); return Legs(pieces) }
    private fun legPieces(clazz: String) = legsFile()?.get(clazz)?.first; private fun legLead(clazz: String) = legsFile()?.get(clazz)?.second?.takeIf { it.isNotEmpty() }
    private fun legsFile(): Map<String, Pair<List<Piece>, List<GhostRun.Frame>>>? {
        val f = File(Minecraft.getInstance().gameDirectory, "config/engineerclient/p3sim-legs/${P3Plan.skillName()}.json"); if (!f.exists()) return null; val key = "${f.path}@${f.lastModified()}"
        fun frames(arr: JsonArray?) = arr?.map { val a = it.asJsonArray; GhostRun.Frame(P(a[0].asDouble, a[1].asDouble, a[2].asDouble), a[3].asFloat, a[4].asFloat, if (a.size() > 5) a[5].asString else "") }.orEmpty()
        return (legsRead?.takeIf { it.first == key } ?: runCatching {
            val o = JsonParser.parseString(f.readText()).asJsonObject.getAsJsonObject("classes")
            key to o.entrySet().associate { (c, v) -> c to runCatching { val pieces = v.asJsonObject.getAsJsonArray("pieces")?.map { pe -> val p = pe.asJsonObject; val type = p.get("t").asString; val id = when (type) { "job" -> p.get("id").asString; "leap" -> p.get("onto").asString; "move" -> p.get("to")?.asString ?: ""; else -> "" }; Piece(type, frames(p.getAsJsonArray("f")), id, p.get("k")?.asInt ?: 0, frames(p.getAsJsonArray("land"))) }.orEmpty(); pieces to frames(v.asJsonObject.getAsJsonArray("lead")) }.onFailure { Sim.note("§cLegs file ${f.name}: $c left out (${it.message})") }.getOrNull() }.filterValues { it != null }.mapValues { it.value!! }
        }.onFailure { Sim.note("§cLegs file ${f.name} can't be read: ${it.message}") }.getOrElse { key to emptyMap() }.also { legsRead = it }).second
    }
    private fun legTick(b: Bot, phase: GoldorPhase) {
        val lg = b.legs ?: return; val n = phase.n; var steps = 0
        while (steps++ < 10) {
            val p = lg.pieces.getOrNull(lg.i) ?: break
            when (p.type) {
                "move" -> { if (p.frames.isEmpty()) { val nx = lg.pieces.getOrNull(lg.i + 1); if (nx?.type == "job") b.pos = spotOf(nx.id) else if (nx?.type == "ee") eeOf(nx.k)?.let { b.pos = it.spot }; lg.i++; continue }; if (lg.from == null) lg.from = b.pos; val last = (p.frames.size - 1).toDouble(); lg.t = minOf(last, lg.t + legSpeed(b, lg, n)); showFrame(b, lg, p, n); if (lg.t >= last) { lg.i++; lg.t = 0.0; lg.from = null; lg.land = 0 }; place(b); return }
                "job" -> { if (jobs.any { it.bot === b && it.job == p.id }) break; lg.i++ }; "sec" -> { if (phase.section < p.k) break; lg.i++ }
                "ee" -> { if (eeOf(p.k)?.owner != b.clazz) { lg.i++; continue }; b.inSection = maxOf(b.inSection, p.k); if (!eeArrived[p.k]) arrivedOnEe(b, p.k, n); if (released[p.k] || phase.section > p.k) { b.hold = false; lg.i++; continue }; b.hold = true; break }
                "leap" -> { val c = CLASSES.firstOrNull { it.name == p.id }; if (c == null || c == b.clazz) { lg.i++; continue }; val om = ontoLeaps.firstOrNull { whoFor(it.who, it.section + 1) == b.clazz && whoFor(it.args.firstOrNull() ?: "", it.section + 1) == c }; if (om != null) { if (ontoTarget(om) == null) break } else if (!leapReady(c, phase)) break; lg.i++; val to = Players.playerOf(c)?.position() ?: botOf(c)?.pos ?: continue; b.pos = to; b.to = null; b.vy = 0.0; b.leaptAt = n; lg.leaptOnto += c.name; setHeld(b, "leap"); Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 1f, 1f, to); val name = Players.playerOf(c)?.gameProfile?.name ?: Roles.label(c); if (name == Sim.hostName) GhostCapture.event("landed", b.clazz.name); val gen = generation; Fight.later(1, "leap announce") { if (gen == generation) Sim.chat(partyLine(b, "Leaped to $name!")) }; place(b); return }
                else -> lg.i++
            }
        }
        val f = lg.pieces.getOrNull(lg.i - 1)?.takeIf { it.type == "move" }?.land?.getOrNull(lg.land)
        if (f != null) { lg.land++; b.vy = f.p.y - b.pos.y; b.pos = f.p.vec(); b.yaw = f.yaw; b.pitch = f.pitch } else ground(b.pos.x, b.pos.z, b.pos.y)?.takeIf { it < b.pos.y - 0.01 }?.let { fall(b, b.pos.x, b.pos.z, it) } ?: run { b.vy = 0.0 }; place(b)
    }
    private fun leapReady(c: DungeonClass, phase: GoldorPhase): Boolean { val into = (phase.section..minOf(5, phase.section + 1)).firstOrNull { eeOf(it)?.owner == c && !released[it] } ?: return true; if (phase.section >= into) return true; val ee = eeOf(into) ?: return true; return if (Players.isPlayerClass(c)) ee.player?.position()?.let { it.distanceTo(ee.spot) <= 3.0 } == true else eeArrived[into] }
    private fun legSpeed(b: Bot, lg: Legs, n: Int): Double {
        var left = (lg.pieces[lg.i].frames.size - 1) - lg.t
        for (k in lg.i + 1 until lg.pieces.size) { val p = lg.pieces[k]; when (p.type) { "move" -> left += (p.frames.size - 1).coerceAtLeast(0); "leap" -> {}; "job" -> { val j = jobs.firstOrNull { it.bot === b && it.job == p.id } ?: return 2.0; if (j.at < 0) return 1.0; val t = j.at - n; return if (t <= 0) 3.0 else (left / t).coerceIn(1.0, HURRY) }; else -> return 1.0 } }; return 1.0
    }
    private fun showFrame(b: Bot, lg: Legs, p: Piece, n: Int) {
        val i = lg.t.toInt().coerceIn(0, p.frames.size - 1); val f0 = p.frames[i]; val f1 = p.frames[(i + 1).coerceAtMost(p.frames.size - 1)]; val k = lg.t - i
        var pos = if (f0.p.dist(f1.p) > GhostRecording.LEAP_JUMP) f0.p.vec() else Vec3(f0.p.x + (f1.p.x - f0.p.x) * k, f0.p.y + (f1.p.y - f0.p.y) * k, f0.p.z + (f1.p.z - f0.p.z) * k)
        val from = lg.from; val w = 1.0 - lg.t / LEG_BLEND; if (from != null && w > 0) { val s = p.frames[0].p; pos = pos.add((from.x - s.x) * w, (from.y - s.y) * w, (from.z - s.z) * w) }
        b.pos = pos; b.yaw = f0.yaw; b.pitch = f0.pitch; b.to = null; b.vy = 0.0; if (n - b.leaptAt > 15) setHeld(b, f0.held.ifEmpty { "breaker" })
    }
    private fun ghosts(phase: GoldorPhase) { val n = phase.n; for (b in bots) { val g = b.ghost ?: continue; g.tick(n); if (g.finished && phase.section >= 5 && !GoldorPhase.CORE_BOX.contains(b.pos)) { b.ghost = null; b.hold = false; b.inSection = 5; go(b, CORE_SPOT, n, -1, "the core (its run ended outside)") } }; if (phase.section >= 5 && !coreEeLeaps && !coreIn) coreBot()?.takeIf { it.ghost != null && eeArrived[5] && !released[5] }?.let { leapOntoCoreEe(it, n) } }
    private fun sectionStarted(phase: GoldorPhase, s: Int) {
        val n = phase.n; val plan = P3Plan.plan(); jobs.filter { it.timeSection == s }.forEach { it.at = n + (it.sec * 20).roundToInt() }
        for (m in plan.moves.filter { it.section == s }) {
            val at = m.at?.let { n + (it * 20).roundToInt() }
            when (m.kind) { "spot" -> into(m.who)?.let { if (at != null) eeSpotBy[it] = at }; "preleap" -> into(m.who)?.let { if (at != null) preleapAt[it] = at }; "hold" -> holdJob[s + 1] = "S${s + 1} T${m.who}"; "waits" -> into(m.who)?.let { waitsFor[it] = m.args }; "onto" -> ontoLeaps += m; "leaps" -> botOf(Roles.whoIs(plan, m.who))?.takeIf { it.ghost == null }?.let { b -> if (at != null) leaps += Leap(b, at) { bots.firstOrNull { it !== b && it.inSection == s && busy(it) }?.asTarget() ?: (Sim.players().firstOrNull { GoldorPhase.dtZone(it.position()) == s } ?: Sim.host)?.asTarget() } } }
        }
        if (s >= 5) { core(phase); return }; val ee = eeOf(s); val eeBot = ee?.takeIf { !it.byYou && s > phase.from }?.let { botOf(it.owner) }; if (eeBot != null && !eeArrived[s]) dbg("§e${eeBot.name}§7 isn't on its ${ee.label} spot yet: going on there, the others leap to it")
        val coreHold = if (s == 4 && ee == null) coreBot()?.takeIf { it.ghost == null && eeArrived[5] && it.hold } else null; val coreYou = s == 4 && ee == null && eeOf(5)?.let { it.byYou && it.player?.position()?.let { p -> p.distanceTo(it.spot) <= 3.0 } == true } == true
        val eeYou = ee?.takeIf { it.byYou && s > phase.from && it.player?.position()?.let { p -> p.distanceTo(it.spot) <= 3.0 } == true }; val onto = eeBot ?: coreHold; var i = 0
        for (b in bots) {
            if (b.ghost != null || b.legs != null) continue; if (b.hold && b.inSection > s && eeArrived[b.inSection.coerceAtMost(5)] && !released[b.inSection.coerceAtMost(5)]) continue; if (b !== onto && onWayToCore(b)) continue
            if (b.hold && b !== onto) dbg("§e${b.name}§7 stops holding (section $s started)"); b.hold = false; if (b === onto) { b.hold = eeArrived[s] && !released[s]; continue }; if (b.inSection >= s) { walkOn(b, n); continue }
            if (s == 3 && eeOf(4)?.let { !it.byYou && it.owner == b.clazz } == true && jobs.none { it.bot === b && sectionOf(it.job) <= 3 }) { b.inSection = s; continue }; if (ontoFor(b.clazz, s) != null) continue; b.inSection = s
            when { onto != null -> leaps += Leap(b, n + 2 + gapTicks() * i++) { onto.asTarget() }; eeYou != null -> leaps += Leap(b, n + 2 + gapTicks() * i++, eeYou.spot) { eeYou.player?.asTarget() }; coreYou -> leaps += Leap(b, n + 2 + gapTicks() * i++) { eeOf(5)?.player?.asTarget() }; else -> walkOn(b, n) }
        }
    }
    private fun lateForEe(b: Bot, s: Int) = s <= 4 && !eeArrived[s] && eeOf(s)?.let { !it.byYou && botOf(it.owner) === b && b.ghost == null } == true
    private fun before(j: Job, into: Int) = sectionOf(j.job) < into || j.timeSection < into; private fun into(token: String) = if (token == "core") 5 else token.removePrefix("ee").toIntOrNull()
    private fun onWayToCore(b: Bot) = eeOf(5)?.let { !it.byYou && it.owner == b.clazz } == true && b.inSection < 5 && jobs.none { it.bot === b && before(it, 4) }

    private fun earlyEnterBots(phase: GoldorPhase) {
        val s = phase.section; val sent = HashSet<Bot>()
        for (into in s..5) {
            if (into == s && (into > 4 || eeArrived[into])) continue; val ee = eeOf(into)?.takeIf { !it.byYou } ?: continue; val b = botOf(ee.owner)?.takeIf { sent.add(it) && it.ghost == null && it.legs == null } ?: continue
            if ((into > s && (b.inSection >= into || busy(b) || b.hold)) || jobs.any { it.bot === b && before(it, if (into == 5) 4 else into) }) continue
            if (b.pos.distanceTo(ee.spot) < 0.5) { b.inSection = into; b.hold = true; b.yaw = ee.yaw; b.pitch = ee.pitch; arrivedOnEe(b, into, phase.n); continue }
            if (into == 5 && digCore(b, ee, phase)) continue; if (b.to != ee.spot) go(b, ee.spot, phase.n, if (P3Sim.realMoves) eeSpotBy[into] else phase.n, "its ${ee.label} spot", ee.yaw to ee.pitch)
        }
    }
    private fun digCore(b: Bot, ee: Ee, phase: GoldorPhase): Boolean {
        if (b.dig != null) return true; val zone = GoldorPhase.dtZone(b.pos); if (!(zone == 1 || zone == 2 || (zone == -1 && b.pos.z > CORE_N))) return false
        val wall = Vec3(54.5, ground(54.5, CORE_N + 3.0, 125.0)?.takeIf { it != WALL } ?: 120.0, CORE_N + 3.0); val way = listOf(Vec3(54.5, 115.0, CORE_N - 1.0), Vec3(54.5, 115.0, 56.0), ee.spot)
        if (b.pos.distanceTo(wall) > 0.6) { val mining = ((wall.distanceTo(way[0]) + way[0].distanceTo(way[1]) + way[1].distanceTo(way[2])) / DIG).toInt(); val due = if (!P3Sim.realMoves) phase.n else eeSpotBy[5].takeIf { it >= 0 }?.let { it - mining } ?: -1; if (b.to != wall) go(b, wall, phase.n, due, "the core's S2 wall (mining in to ${ee.label})"); return true }
        b.to = null; b.face = null; b.dig = ArrayDeque(way); dbg("§e${b.name}§7 mines into the core from S2, through it and out of its door to its ${ee.label} spot"); return true
    }
    private fun digOn(b: Bot, way: ArrayDeque<Vec3>, n: Int) {
        var left = DIG * (if (b.due in 0..n) 2.0 else 1.0)
        while (left > 1e-6 && way.isNotEmpty()) { val d = way.first().subtract(b.pos); val len = d.length(); if (hypot(d.x, d.z) > 0.01) { b.yaw = Math.toDegrees(atan2(-d.x, d.z)).toFloat(); b.pitch = 10f }; if (len <= left) { b.pos = way.removeFirst(); left -= len } else { b.pos = b.pos.add(d.scale(left / len)); left = 0.0 } }
        b.vy = 0.0; var broke = false; val level = Sim.level
        for (bx in floor(b.pos.x - 0.3).toInt()..floor(b.pos.x + 0.3).toInt()) for (by in floor(b.pos.y).toInt()..floor(b.pos.y + 1.79).toInt()) for (bz in floor(b.pos.z - 0.3).toInt()..floor(b.pos.z + 0.3).toInt()) {
            val pos = BlockPos(bx, by, bz); val s = level.getBlockState(pos); if (s.isAir || s.getDestroySpeed(level, pos) < 0 || s.`is`(McBlocks.BARRIER) || s.`is`(McBlocks.BEDROCK) || s.block is CommandBlock) continue
            level.levelEvent(2001, pos, Block.getId(s)); Blocks.set(pos, McBlocks.AIR.defaultBlockState()); broke = true; Fight.later(Math.round(P3Sim.breakerRegen * 20).toInt(), "bot dig regen") { if (level.getBlockState(pos).isAir && (Fight.phase as? GoldorPhase)?.let { it.section < 5 } == true) Blocks.set(pos, s) }
        }
        if (broke) swing(b); if (way.isEmpty()) { b.dig = null; b.face?.let { b.yaw = it.first; b.pitch = it.second } }
    }
    private fun preleaps(phase: GoldorPhase) {
        val n = phase.n; val into = phase.section + 1; if (into > 5) return; val ee = eeOf(into) ?: return; val eeBot = if (ee.byYou) null else botOf(ee.owner)
        val open = if (ee.byYou) youArrived[into] else eeBot != null && eeArrived[into] && eeBot.dig == null && (into < 5 || eeBot.hold) && n >= preleapAt[into].coerceAtLeast(0); if (!open) return
        val target: () -> Target? = if (eeBot != null) ({ eeBot.asTarget() }) else ({ ee.player?.asTarget() })
        for (b in bots) { if (b === eeBot || b.ghost != null || b.inSection >= into || busy(b) || onWayToCore(b) || ontoFor(b.clazz, into) != null) continue; b.inSection = into; lastLeap = maxOf(n + 1, lastLeap + if (eeBot != null) 2 else gapTicks()); if (holdJob[into] != null && jobs.any { it.bot === b && it.job == holdJob[into] }) b.hold = true; leaps += Leap(b, lastLeap, if (ee.byYou) ee.spot else null, target) }
    }
    private fun ontoFor(c: DungeonClass, into: Int) = ontoLeaps.firstOrNull { it.section + 1 == into && whoFor(it.who, into) == c }
    private fun ontoTarget(m: Roles.Move): Target? { val into = m.section + 1; val t = m.args.firstOrNull() ?: return null; val c = whoFor(t, into) ?: return null; val stand = spotOf("S$into T$t"); return Players.playerOf(c)?.takeIf { it.position().distanceTo(stand) <= 3.0 }?.asTarget() ?: botOf(c)?.takeIf { it.pos.distanceTo(stand) <= 3.0 }?.asTarget() }
    private fun ontoLeapsTick(phase: GoldorPhase) { for (m in ontoLeaps) { val into = m.section + 1; val b = botOf(whoFor(m.who, into))?.takeIf { it.ghost == null && it.legs == null && it.inSection < into } ?: continue; if (leaps.any { it.bot === b } || jobs.any { it.bot === b && sectionOf(it.job) < into }) continue; val t = ontoTarget(m) ?: continue; b.inSection = into; b.hold = false; leaps += Leap(b, phase.n + 1) { ontoTarget(m) ?: t }; dbg("§e${b.name}§7 leaps onto ${t.name} at S$into T${m.args.first()}") } }
    private fun releaseEarlyEnterers(phase: GoldorPhase) {
        val n = phase.n; val s = phase.section
        for (into in s..minOf(5, s + 1)) { val b = eeOf(into)?.takeIf { !it.byYou }?.let { botOf(it.owner) } ?: continue; if (!b.hold || !eeArrived[into] || released[into]) continue; for (pl in Sim.players()) Players.classOf(pl).let { c -> if (c !in youOn[into] && pl.position().distanceTo(b.pos) < 3.0) { youOn[into] += c; dbg("§a${pl.gameProfile.name} is on ${b.name}§7 (EE$into)") } }; if (into == 5 && s == 4) for (o in bots) if (o !== b && o.ghost == null && o.legs == null && o.clazz !in youOn[5] && o.pos.distanceTo(b.pos) < 3.0) { youOn[5] += o.clazz; dbg("§a${o.name} is on ${b.name}§7 (EE5)") } }
        for (into in s..minOf(5, s + 1)) {
            val ee = eeOf(into)?.takeIf { !it.byYou } ?: continue; val b = botOf(ee.owner)?.takeIf { !released[into] && it.hold && eeArrived[into] && it.inSection >= into } ?: continue
            val waits = waitsFor[into]; val players = Players.playerClasses().filter { it != b.clazz }; val needed = if (waits == null) players else waits.mapNotNull { whoFor(it, into) }.filter { it in players }; fun there(c: DungeonClass?) = leapt(c, b, into) || (into == s && inSectionNow(c, into))
            val ok = when { into == s && n - sectionN[s] >= 600 -> true; needed.any { !there(it) } -> { allInAt[into] = -1; false }; needed.any { !leapt(it, b, into) } -> { if (allInAt[into] < 0) { allInAt[into] = n; dbg("§e${b.name}§7: everyone's in S$into, not all by EE$into: moving on in ${IN_GRACE / 20.0}s") }; n - allInAt[into] >= IN_GRACE }; into == s && n - sectionN[s] >= 200 -> true; waits != null -> waits.all { there(whoFor(it, into)) }; else -> (into == s || n >= preleapAt[into].coerceAtLeast(0)) && bots.all { it === b || there(it.clazz) } && players.all { there(it) } }
            if (!ok) { readyAt[into] = -1; continue }; if (readyAt[into] < 0) { readyAt[into] = n; dbg("§e${b.name}§7: everyone's on EE$into${if (b.ghost == null) ", moving in ${RELEASE_DELAY / 20.0}s" else ""}") }; if (b.ghost != null || n - readyAt[into] < RELEASE_DELAY) continue; released[into] = true
            dbg("§c${b.name} moves on from EE$into§7: ${waitStatus(b, into)}${if (into == s) ", ${(n - sectionN[s]) / 20.0}s into S$s" else ""}")
            val recore = if (into == 5) eeOf(6) else null; if (recore != null && jobs.none { it.bot === b }) toRecore(b, recore, s, n) else { b.hold = false; walkOn(b, n) }
        }
    }
    private fun toRecore(b: Bot, recore: Ee, s: Int, n: Int) { b.hold = true; if (s >= 5) { go(b, recore.spot, n, -1, "the recore (in the core)", recore.yaw to recore.pitch); return }; b.to = null; b.due = -1; b.face = recore.yaw to recore.pitch; b.dig = ArrayDeque(listOf(Vec3(54.5, 115.0, 56.0), recore.spot)); dbg("§e${b.name}§7 mines back into the core to the recore (${recore.spot.short()})") }
    private fun recoreAfterJobs(phase: GoldorPhase) { if (coreIn || phase.section < 4) return; val b = coreBot()?.takeIf { it.ghost == null && it.legs == null && eeArrived[5] && !it.hold && it.to == null && it.dig == null } ?: return; if (jobs.any { it.bot === b } || leaps.any { it.bot === b }) return; val recore = eeOf(6) ?: return; released[5] = true; toRecore(b, recore, phase.section, phase.n) }
    private fun inSectionNow(c: DungeonClass?, into: Int): Boolean { val p = posOf(c) ?: botOf(c)?.takeIf { it.entity != null }?.pos ?: return false; return if (into >= 5) GoldorPhase.CORE_BOX.contains(p) else GoldorPhase.dtZone(p) >= into }
    private fun waitStatus(b: Bot, into: Int): String { val waits = waitsFor[into]; val who = (waits?.mapNotNull { whoFor(it, into) } ?: bots.filter { it !== b }.map { it.clazz }) + Players.playerClasses(); return who.distinct().filter { it != b.clazz }.joinToString(" ") { c -> val name = Players.playerOf(c)?.gameProfile?.name ?: Roles.label(c); if (leapt(c, b, into)) "§a+$name§7" else "§c-$name§7" } + if (waits != null) " (list: ${waits.joinToString(" ")})" else " (everyone)" }
    private fun dbgHolds() { for (b in bots) { val ee = (1..5).firstOrNull { eeOf(it)?.owner == b.clazz }; val state = when { b.ghost != null -> "§dghost§7: ${b.ghost!!.status}"; b.hold -> "§6holding§7 (EE$ee: ${ee?.let { waitStatus(b, it) } ?: "?"})"; b.to != null -> "moving to ${b.to!!.short()}"; else -> "standing" }; dbg("§e${b.name}§7 in S${b.inSection}: $state; next ${next(b)?.job ?: "none"}") } }
    private fun whoFor(token: String, into: Int): DungeonClass? = if (token.all { it.isDigit() }) "S$into T$token".let { j -> Players.playerDoing(j)?.let(Players::classOf) ?: P3Plan.doer(j)?.takeIf { !Players.isPlayerClass(it) } ?: P3Plan.roleDoerBot(j) } else eeOf(into(token) ?: return null)?.owner
    private fun leapt(c: DungeonClass?, onto: Bot, into: Int): Boolean = when {
        c == null || c == onto.clazz || Players.isPlayerClass(c) && c in youOn[into] || c in youOn[into] -> true; Players.isPlayerClass(c) -> false
        botOf(c)?.legs != null -> botOf(c)!!.legs!!.let { onto.clazz.name in it.leaptOnto || !it.expectsLeap(onto.clazz.name) }
        else -> botOf(c)?.let { o -> o.ghost?.let { o.pos.distanceTo(onto.pos) < 3.0 || it.leaptOnto(onto.clazz.name, eeArrivedN[into].coerceAtLeast(0)) || !it.expectsLeap(onto.clazz.name, into) } ?: (o.inSection >= into && leaps.none { l -> l.bot === o }) } ?: true
    }
    private fun youAtEarlyEnter(phase: GoldorPhase) { val into = phase.section + 1; if (into > 4) return; val ee = eeOf(into)?.takeIf { it.byYou } ?: return; if (youArrived[into]) return; val p = ee.player?.takeIf { it.position().distanceTo(ee.spot) <= 3.0 } ?: return; youArrived[into] = true; Sim.asPlayer(p) { Sim.note("§aAt your ${ee.label}§7: the party leaps to you.") } }
    private fun holding(phase: GoldorPhase): Boolean {
        if (!P3Plan.waitForYou) return false; val ee = eeOf(phase.section + 1)?.takeIf { it.byYou && it.into <= 4 } ?: return false; if (youArrived[ee.into]) return false
        if (!holdNoted[ee.into] && phase.stations.count { it.section == phase.section && !it.done } == 1) { holdNoted[ee.into] = true; Sim.asPlayer(ee.player) { Sim.note("§7The party holds S${phase.section}'s last job until you're at your §e${ee.label}§7 spot (Wait for you, in the menu's Early Enters).") } }; return true
    }
    private fun coreBot() = eeOf(5)?.takeIf { !it.byYou }?.let { botOf(it.owner) }
    private fun core(phase: GoldorPhase) { coreIn = false; val cb = coreBot(); if (cb != null && eeArrived[5] && !released[5] && (cb.hold || cb.ghost != null)) { leapOntoCoreEe(cb, phase.n); return }; if (cb?.ghost != null) { if (recoredN >= 0) leapIntoCore(phase); return }; if (cb == null || !eeArrived[5] || recored(cb)) leapIntoCore(phase) }
    private fun leapOntoCoreEe(cb: Bot, n: Int) { coreEeLeaps = true; var i = 0; for (b in bots) if (b !== cb && b.ghost == null) { b.hold = false; if (b.inSection < 5) { b.inSection = 5; leaps += Leap(b, n + 2 + gapTicks() * i++) { cb.asTarget() } } }; dbg("core open: everyone leaps onto §e${cb.name}§7 by the core first, then it recores") }
    private fun intoCoreWhenRecored(phase: GoldorPhase) { if (coreIn || phase.section < 5) return; val cb = coreBot() ?: return; if (cb.ghost != null) { if (recoredN >= 0 || phase.n - sectionN[5] >= 400) leapIntoCore(phase); return }; if (released[5] && recored(cb)) { if (recoredN < 0) { recoredN = phase.n; GhostCapture.event("recore", cb.clazz.name) }; leapIntoCore(phase) } }
    private fun recored(cb: Bot) = cb.hold && cb.to == null && cb.dig == null
    private fun leapIntoCore(phase: GoldorPhase) {
        coreIn = true; val n = phase.n; dbg("everyone leaps into the core"); val ee = eeOf(5); val onto: (() -> Target?)? = when { ee == null -> null; ee.byYou -> ee.player?.takeIf { GoldorPhase.CORE_BOX.inflate(4.0).contains(it.position()) }?.let { p -> { p.asTarget() } }; else -> botOf(ee.owner)?.let { b -> { b.asTarget() } } }
        bots.forEachIndexed { i, b -> if (b.ghost != null) return@forEachIndexed; b.hold = false; b.inSection = 5; val spot = CORE_SPOT.add((i - 1.5) * 1.5, 0.0, 2.0 + Random.nextDouble()); if (onto != null && botOf(ee?.owner) !== b) leaps += Leap(b, n + 1 + i * 2) { onto() }; val gen = generation; Fight.later(if (onto != null) 12 + i * 2 else 0, "bots into core") { if (gen == generation) go(b, spot, 0, -1, "the core") } }
    }
    private fun gapTicks() = (P3Plan.leapGap * 20).toInt().coerceAtLeast(1); private fun next(b: Bot, of: (Job) -> Boolean = { true }) = jobs.filter { it.bot === b && of(it) }.minWithOrNull(compareBy<Job> { it.timeSection }.thenBy { it.sec }); private fun busy(b: Bot) = jobs.any { it.bot === b && it.at >= 0 }
    private fun walkOn(b: Bot, n: Int) {
        if (b.ghost != null || b.hold) return; val j = (if (lateForEe(b, planned)) next(b) { before(it, planned) } else next(b)) ?: return; if (j.job.startsWith("gate") && inReach(b, j.job)) return
        if (j.at >= 0 || sectionOf(j.job) <= b.inSection) go(b, spotOf(j.job), n, j.at, "${j.job}${if (j.at < 0) " (its section not started)" else ""}", P3Plan.preset().defaults["stand/${j.job}"]?.let { it.yaw to it.pitch }, lead = if (j.job.length == 5 && j.job.startsWith("S") && j.job[3] == 'T') TERMINAL_LEAD else 2)
    }
    private fun inReach(b: Bot, job: String) = job.removePrefix("gate ").toIntOrNull()?.let { g -> GoldorPhase.GATE_BOXES.getOrNull(g)?.let { it.distanceToSqr(b.pos) <= 100.0 } ?: false } ?: (b.pos.distanceTo(spotOf(job)) <= 2.5)
    private fun sectionOf(job: String) = job.removePrefix("gate ").toIntOrNull() ?: job.substring(1, 2).toInt()
    private fun spotOf(job: String): Vec3 = P3Plan.preset().defaults["stand/$job"]?.let { Vec3(it.x, it.y, it.z) } ?: STANDS[job] ?: job.removePrefix("gate ").toIntOrNull()?.let { GATES.getOrNull(it) } ?: CORE_SPOT
    private fun move(b: Bot, n: Int) {
        b.dig?.let { way -> digOn(b, way, n); place(b); return }; val to = b.to; if (to != null && n >= b.goAt && follow(b, to, n)) { place(b); return }
        if (to != null && n >= b.goAt) {
            val d = to.subtract(b.pos); val len = d.length(); val flat = hypot(d.x, d.z); if (flat > 0.01) { b.yaw = Math.toDegrees(atan2(-d.x, d.z)).toFloat(); b.pitch = 0f }; val late = b.due >= 0 && (b.due <= n || len / (b.due - n) > WALK * 1.15)
            if (len <= WALK && abs(d.y) <= 1.25) arrive(b, to) else {
                val step = if (flat > 0.01) d.multiply(1.0, 0.0, 1.0).scale(minOf(WALK, flat) / flat) else Vec3.ZERO; val next = b.pos.add(step); val g = ground(next.x, next.z, b.pos.y)
                val walkable = g != null && !(to.y - b.pos.y > 1.25 && flat < 2.0) && !(g < b.pos.y - 4 && to.y > g + 3) && (flat > 0.01 || g < b.pos.y - 0.01)
                when { (late || !walkable) && n >= b.blinkReady -> blink(b, to, n, if (b.due in 0..n) 2 else if (late) 4 else 8); walkable -> fall(b, next.x, next.z, g!!); else -> ground(b.pos.x, b.pos.z, b.pos.y)?.let { fall(b, b.pos.x, b.pos.z, it) } }
            }
        } else if (to == null && !b.hold) ground(b.pos.x, b.pos.z, b.pos.y)?.takeIf { it < b.pos.y - 0.01 }?.let { fall(b, b.pos.x, b.pos.z, it) }; place(b)
    }
    private val ROUTE_ITEMS = setOf("STARRED_BONZO_STAFF", "BONZO_STAFF", "JERRY_STAFF", "SUPERBOOM_TNT", "HYPERION", "ASPECT_OF_THE_VOID", "ENDER_PEARL")
    private fun follow(b: Bot, to: Vec3, n: Int): Boolean {
        if (!P3Sim.realMoves) return false; if (b.routeTo != to) { b.routeTo = to; b.routeT = 0.0; val r = Routes.find(b.pos, to, ::closed); b.route = r; if (r == null) dbg("§e${b.name}§7: no real route to ${to.short()}, walking") else dbg("§e${b.name}§7: route ${"%.1f".format(r.ticks / 20)}s at a player's pace" + if (b.due >= 0) ", ${"%.1f".format((b.due - b.lead - n) / 20.0)}s to be there" else "") }
        val r = b.route ?: return false; b.routeT += pace(b, r.ticks - b.routeT, n); if (b.routeT >= r.ticks) { arrive(b, to); return true }; val p = r.pos(b.routeT); val i = r.frameAt(b.routeT); val ry = r.yaw[i]
        if (!ry.isNaN()) { b.yaw += Mth.wrapDegrees(ry - b.yaw).coerceIn(-40f, 40f); b.pitch += (r.pitch[i] - b.pitch).coerceIn(-30f, 30f) } else if (hypot(p.x - b.pos.x, p.z - b.pos.z) > 0.05) b.yaw = Math.toDegrees(atan2(-(p.x - b.pos.x), p.z - b.pos.z)).toFloat()
        val rise = p.y - b.pos.y; r.held[i]?.takeIf { it in ROUTE_ITEMS }?.let { h -> b.routeHeld = h; b.routeHeldUntil = n + 8; if (rise > 1.0 && b.vy <= 0.5 && h != "HYPERION") swing(b) }; b.vy = rise; b.pos = p; return true
    }
    private fun pace(b: Bot, left: Double, n: Int): Double { if (b.due < 0 || left <= 0) return 1.0; val target = b.due - minOf(b.lead, MIN_LEAD); if (n + left <= target) return 1.0; val by = target - n; return if (by <= 0) HURRY else (left / by).coerceIn(1.0, HURRY) }
    private fun closed(id: Int) = leadIn || (curPhase?.let { ph -> when (id) { in 1..3 -> !ph.gateIsDown(id); Routes.CORE_DOOR -> ph.section < 5; else -> ph.section <= id - 4 } } == true)
    private fun fall(b: Bot, x: Double, z: Double, g: Double) { if (g >= b.pos.y - 0.01) { b.pos = Vec3(x, g, z); b.vy = 0.0; return }; b.vy = (b.vy - 0.08) * 0.98; b.pos = Vec3(x, maxOf(g, b.pos.y + b.vy), z); if (b.pos.y <= g) b.vy = 0.0 }
    private fun arrive(b: Bot, to: Vec3) { b.pos = to; b.to = null; b.vy = 0.0; b.route = null; b.routeTo = null; b.face?.let { b.yaw = it.first; b.pitch = it.second } }
    private fun blink(b: Bot, to: Vec3, n: Int, gap: Int) { b.blinkReady = n + gap; b.blinkAt = n; b.vy = 0.0; val d = to.subtract(b.pos); if (d.length() <= BLINK) { arrive(b, to); return }; val q = b.pos.add(d.normalize().scale(BLINK)); val g = ground(q.x, q.z, q.y); b.pos = if (g != null && g >= q.y - 3) Vec3(q.x, g, q.z) else q }
    private fun ground(x: Double, z: Double, y: Double): Double? { var best: Double? = null; for (cx in setOf(floor(x - 0.29).toInt(), floor(x + 0.29).toInt())) for (cz in setOf(floor(z - 0.29).toInt(), floor(z + 0.29).toInt())) { val g = column(cx, cz, y); if (g == WALL) return null; if (g != null && (best == null || g > best)) best = g }; return best }
    private fun column(bx: Int, bz: Int, y: Double): Double? {
        val level = Sim.level; var cy = floor(y + 1.25).toInt(); val bottom = cy - 40
        while (cy > bottom) {
            val pos = BlockPos(bx, cy, bz); val state = level.getBlockState(pos); if (state.fluidState.`is`(FluidTags.LAVA)) return WALL; val shape = state.getCollisionShape(level, pos)
            if (!shape.isEmpty) { val top = cy + shape.max(Direction.Axis.Y); if (top > y + 1.25) return WALL; for (hy in floor(top + 0.01).toInt()..floor(top + 1.79).toInt()) if (hy != cy) { val hp = BlockPos(bx, hy, bz); val hs = level.getBlockState(hp).getCollisionShape(level, hp); if (!hs.isEmpty && hy + hs.min(Direction.Axis.Y) < top + 1.8) return WALL }; return top }
            cy--
        }; return null
    }
    private fun leapTo(b: Bot, to: Target, n: Int) { val at = to.pos; b.pos = at; b.to = null; b.vy = 0.0; b.leaptAt = n; b.route = null; b.routeTo = null; to.yaw?.let { b.yaw = it }; Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 1f, 1f, at); val name = to.name ?: return; if (name == Sim.hostName) GhostCapture.event("landed", b.clazz.name); val gen = generation; Fight.later(1, "leap announce") { if (gen == generation) Sim.chat(partyLine(b, "Leaped to $name!")) } }
    fun partyLine(b: Bot, text: String) = "§9Party §8> §b[MVP§c+§b] ${b.name}§f: $text"; private fun swing(b: Bot) { b.entity?.let { it.swing(InteractionHand.MAIN_HAND, it.mainHandItem.interactAnimation, false) } }
    private fun hold(b: Bot, n: Int) = setHeld(b, when { leaps.any { it.bot === b && it.at - n in 0..10 } || n - b.leaptAt < 20 -> "leap"; n < b.routeHeldUntil -> b.routeHeld ?: "breaker"; n - b.blinkAt < 15 -> "hyperion"; else -> "breaker" })
    private fun setHeld(b: Bot, key: String) {
        val e = b.entity ?: return; if (b.heldKey == key) return; b.heldKey = key
        e.setItemSlot(EquipmentSlot.MAINHAND, when (key) { "leap", "INFINITE_SPIRIT_LEAP" -> SimItems.LEAP; "hyperion", "HYPERION" -> SimItems.HYPERION; "terminator", "TERMINATOR" -> SimItems.TERMINATOR; "SUPERBOOM_TNT" -> SimItems.SUPERBOOM; "ASPECT_OF_THE_VOID" -> SimItems.AOTV; "STARRED_BONZO_STAFF", "BONZO_STAFF" -> SimItems.BONZO; "JERRY_STAFF" -> SimItems.JERRY; "ITEM_SPIRIT_BOW" -> SimItems.SPIRIT_BOW; "MOSQUITO_BOW" -> SimItems.MOSQUITO; "ENDER_PEARL" -> SimItems.PEARLS; "WITHER_CLOAK" -> SimItems.CLOAK; "PET_ROD" -> SimItems.PET_ROD; else -> SimItems.DUNGEONBREAKER })
    }
    private fun restingItem(c: DungeonClass) = when { c == HEALER -> "breaker"; c == ARCHER && Fight.phase !is P4Necron -> "terminator"; else -> "hyperion" }
    fun standAt(spots: List<Vec3>) { clear(); if (botsOn) bots().forEachIndexed { i, b -> spawn(b, spots[i % spots.size]); place(b) } }
    fun startP4(fromP3: Boolean) {
        if (!botsOn) return; leaps.clear(); jobs.clear(); bots.forEach { it.ghost = null }; val gen = generation
        bots().forEachIndexed { i, b -> val spot = P4_SPOTS.getValue(b.clazz); val land = { if (gen == generation) { if (b.entity == null || b.entity!!.isRemoved) spawn(b, spot); b.pos = spot; b.to = null; b.hold = false; b.yaw = 180f; b.pitch = 0f; b.heldKey = ""; setHeld(b, restingItem(b.clazz)); place(b) } }; if (fromP3 && b.entity?.isRemoved == false) Fight.later(40 + 6 * i, "bot into P4") { land() } else land() }
    }
    private val P4_SPOTS = mapOf(MAGE to Vec3(54.5, 64.0, 101.5), HEALER to Vec3(59.5, 64.0, 111.5), BERSERK to Vec3(50.5, 64.0, 110.5), ARCHER to Vec3(47.5, 64.0, 107.5), TANK to Vec3(61.5, 64.0, 117.5))
    private fun spawn(b: Bot, at: Vec3) {
        val m = Mannequin(EntityTypes.MANNEQUIN, Sim.level).apply { setComponent(DataComponents.PROFILE, ResolvableProfile.createResolved(profile(b))); setCustomName(Component.literal("§a${b.name}")); isCustomNameVisible = true; isPermanentlyInvulnerable = true; setNoGravity(true); dress(this, b.clazz); runCatching { hideMethod.invoke(this, true) }; snapTo(at.x, at.y, at.z, 0f, 0f) }
        b.pos = at; b.entity = Sim.spawn(m); b.heldKey = ""; setHeld(b, if (Fight.phase is GoldorPhase || Fight.phase is StormEnd) "breaker" else restingItem(b.clazz))
    }
    private val DRESS = mapOf(HEALER to Triple(0x1793c4, 0x17a8c4, 0x8969c8), MAGE to Triple(0x1793c4, 0x17a8c4, 0x1cd4e4), TANK to Triple(-1, 0x5d2fb9, 0x8969c8), ARCHER to Triple(0xe7413c, 0xe75c3c, 0x8969c8))
    private fun dress(m: Mannequin, c: DungeonClass) {
        m.setItemSlot(EquipmentSlot.HEAD, if (c == BERSERK) Masks.BONZO_MASK else Masks.SPIRIT_MASK); val (chest, legs, boots) = DRESS[c] ?: Triple(0x3e05af, 0x5d23d1, 0x7c44ec)
        fun dyed(item: Item, rgb: Int) = if (rgb < 0) ItemStack(Items.CHAINMAIL_CHESTPLATE) else ItemStack(item).apply { set(DataComponents.DYED_COLOR, DyedItemColor(rgb)) }
        m.setItemSlot(EquipmentSlot.CHEST, dyed(Items.LEATHER_CHESTPLATE, chest)); m.setItemSlot(EquipmentSlot.LEGS, dyed(Items.LEATHER_LEGGINGS, legs)); m.setItemSlot(EquipmentSlot.FEET, dyed(Items.LEATHER_BOOTS, boots))
    }
    fun profile(b: Bot) = GameProfile(UUID.nameUUIDFromBytes("p3sim:${b.name}".toByteArray()), b.name); private val hideMethod by lazy { Mannequin::class.java.getDeclaredMethod("setHideDescription", Boolean::class.javaPrimitiveType).apply { isAccessible = true } }
    private fun place(b: Bot) { b.entity?.let { it.snapTo(b.pos.x, b.pos.y, b.pos.z, b.yaw, b.pitch); it.yHeadRot = b.yaw; it.yBodyRot = b.yaw } }
    private fun startPos(from: Int) = when (from) { 1 -> STANDS.getValue("S1 SS").add(Random.nextDouble(-1.5, 0.0), 0.0, Random.nextDouble(-1.5, 1.5)); 2 -> GoldorPhase.GATE_CENTRES[1].add(Random.nextDouble(-2.0, 2.0), -3.0, 3.0); 3 -> GoldorPhase.GATE_CENTRES[2].add(-3.0, -3.0, Random.nextDouble(-2.0, 2.0)); else -> STRIP.add(Random.nextDouble(-4.0, 4.0), 0.0, 0.0) }
    val STANDS: Map<String, Vec3> = mapOf(
        "S1 T1" to Vec3(110.56, 113.0, 75.07), "S1 T2" to Vec3(108.91, 119.0, 79.53), "S1 T3" to Vec3(92.45, 112.0, 92.74), "S1 T4" to Vec3(92.99, 122.0, 100.87), "S1 east lever" to Vec3(106.74, 122.0, 111.7), "S1 west lever" to Vec3(94.46, 122.0, 111.43), "S1 SS" to Vec3(108.3, 120.0, 94.0),
        "S2 T1" to Vec3(69.69, 109.0, 122.4), "S2 T2" to Vec3(59.57, 120.0, 125.24), "S2 T3" to Vec3(45.86, 109.0, 122.43), "S2 T4" to Vec3(39.5, 109.0, 140.53), "S2 T5" to Vec3(39.69, 124.0, 125.53), "S2 low lever" to Vec3(27.33, 124.0, 127.68), "S2 high lever" to Vec3(23.3, 132.0, 138.47), "S2 Lights" to Vec3(60.6, 132.0, 139.0),
        "S3 T1" to Vec3(0.89, 109.0, 112.44), "S3 T2" to Vec3(1.0, 119.0, 93.6), "S3 T3" to Vec3(18.7, 121.5, 91.3), "S3 T4" to Vec3(0.45, 109.0, 78.24), "S3 west lever" to Vec3(2.44, 122.0, 55.68), "S3 east lever" to Vec3(14.67, 122.0, 55.44), "S3 Arrows" to Vec3(1.40, 120.0, 77.39),
        "S4 T1" to Vec3(41.12, 109.0, 32.96), "S4 T2" to Vec3(43.96, 121.0, 31.14), "S4 T3" to Vec3(66.85, 109.0, 32.04), "S4 T4" to Vec3(72.78, 115.0, 45.45), "S4 low lever" to Vec3(83.48, 120.0625, 35.81), "S4 high lever" to Vec3(85.15, 126.0, 44.7), "S4 Target" to Vec3(63.5, 127.0, 35.5),
    )
    val GATES = arrayOf(Vec3.ZERO, Vec3(95.8, 123.9, 121.0), Vec3(19.3, 123.6, 127.9), Vec3(12.4, 116.8, 52.7)); val STRIP = Vec3(54.6, 115.0, 51.5); val CORE_SPOT = Vec3(54.5, 115.0, 58.0); private val CORE_EE get() = eeOf(5)?.spot ?: STRIP
}

object Roles {
    class Preset(val name: String, val roles: Map<DungeonClass, String>, val times: List<String>, val moves: List<String>, val helps: List<Help> = emptyList(), val spots: Map<String, Vec3> = emptyMap(), val defaults: Map<String, Spots.Spot> = emptyMap(), val mines: Map<String, List<BlockPos>> = emptyMap())
    class Help(val section: Int, val yours: String, val by: String, val jobs: List<String>, val at: Double); class Move(val section: Int, val kind: String, val who: String, val at: Double?, val args: List<String> = emptyList())
    class Plan(val owners: Map<String, List<DungeonClass>>, val jobsOf: Map<DungeonClass, List<String>>, val ee: Map<Int, DungeonClass>, val times: Map<String, Pair<Int, Double>>, val moves: List<Move>)
    private val EE3_MINES = mapOf("ee3" to listOf(15, 16).flatMap { x -> listOf(93, 94).map { BlockPos(x, 122, it) } })
    val PF = Preset("PF", linkedMapOf(MAGE to "bl ee2 / dev 2 / core / recore", ARCHER to "43 / 4 rl / 4 bl / 2", HEALER to "ss / ll ee3 / 2 dev / 4 bl", TANK to "21 / 13 / 1 bl / 1", BERSERK to "i4 / 53 / 3 / 3 bl"), listOf("ll 0.35 | rl 2.15 | gate 2.85 | i4 5.1 | lights 7.1 | terms 9.0 | ss 9.6", "ll 2.8 | 1 4 5 3.0 | gate 3.4 | 2 3 rl 7.0", "1 4 3.0 | 2 3 5.0 | levers gate 8.0 | dev 9.0", "1 2 4.0 | 3 4 6.0 | levers 8.0"), listOf("i4 leaps 5.8 | ee2 spot 7.8 | leap ee2 9.4", "ee3 spot 5.0 | ee3 waits 1 2 3 4", "", ""))
    val QUALITY_PF = Preset("Quality PF", linkedMapOf(MAGE to "bl ee2 / dev 2 3 / core / recore", ARCHER to "43 / 4 rl / 4 bl / 2", HEALER to "ss / (leap to 2nd term) 1 / 2 dev / 4 bl", TANK to "21 / ll ee3 / 1 bl / 1", BERSERK to "i4 / 53 / 3 dev / 3 bl"), listOf("ll 0.15 | rl 1.75 | gate 2.05 | i4 3.4 | lights 5.1 | terms 6.0 | ss 8.2", "ll 0.8 | gate 1.0 | 1 4 5 2.1 | 2 3 rl 5.0", "1 3 4 2.1 | 2 4.0 | levers gate 6.0 | dev 6.5", "1 3 4 2.1 | 2 4.0 | levers 5.2"), listOf("i4 leaps 4.0 | ee2 spot 5.8 | leap ee2 6.3 | ee2 waits ee3 4 5", "ee3 spot 3.2 | ee3 waits 1 2 3 4", "", ""), listOf(Help(3, "S3 T4", "S3 T1", listOf("S3 east lever"), 4.8), Help(3, "S3 T1", "S3 T4", listOf("S3 west lever", "gate 3"), 4.8), Help(4, "S4 T3", "S4 T4", listOf("S4 high lever"), 4.2), Help(4, "S4 T4", "S4 T3", listOf("S4 low lever"), 4.2)))
    val ADVANCED_PF = Preset("Advanced PF", linkedMapOf(MAGE to "bl ee2 / dev 53 / core / recore", ARCHER to "43 / 2 / 4 bl / 2", HEALER to "ss / 1 / 2 dev / 4 bl", TANK to "21 / ll ee3 / 1 bl / 1", BERSERK to "i4 / 4 rl / 3 dev / 3 bl"), listOf("ll 0.15 | rl 1.75 | gate 2.05 | i4 3.4 | lights 5.1 | terms 6.0 | ss 8.2", "ll 0.8 | gate 1.0 | 1 2 4 5 2.1 | 3 3.8 | rl 4.0", "1 2 3 4 2.1 | levers gate 4.2 | dev 5.0", "1 2 3 4 2.1 | levers 4.0"), listOf("i4 leaps 4.0 | ee2 spot 5.8 | leap ee2 6.3 | ee2 waits ee3 2 4", "ee3 spot 3.6 | ee3 waits 1 2 3 4", "", ""))
    val NEAR_OPTIMAL = Preset("Near Optimal", linkedMapOf(MAGE to "bl ee2 / dev 53 / core / 4 recore", ARCHER to "43 / 2 / i3 4 bl / 2 recore", HEALER to "ss / 1 / 1 / 1 recore", TANK to "21 / hee3 / 3 bl / bl", BERSERK to "i4 / bl 4 / 2 / 3 recore"), listOf("ll 0.15 | 2 1.3 | rl 1.5 | gate 1.8 | 4 2.95 | 1 3.0 | i4 3.0 | lights 4.6 | 3 5.0 | ss 7.8", "ll 0.25 | rl 1.05 | gate 1.25 | 2 1.25 | 5 1.6 | 1 2.9 | 3 2.95 | 4 4.0 | arrows 4.3", "3 1.25 | 4 2.0 | 1 2.95 | 2 3.35 | ll 3.6 | gate 3.8 | rl 4.4", "2 1.9 | 4 1.9 | 1 2.0 | 3 2.1 | ll 2.4 | rl 3.2"), listOf("i4 leaps 3.4 | ee2 spot 5.0 | leap ee2 5.6 | ee2 waits 2 4", "ee3 spot 2.5 | ee3 waits 1 2", "", ""), defaults = mapOf("ee3" to Spots.Spot("EE3", 18.70, 121.50, 91.30, 0.82f, -8.64f)), mines = EE3_MINES)
    val PROTOTYPE_1 = Preset("Prototype 1", linkedMapOf(HEALER to "ss (leap archer) / 1 (leap bers) / 1 (leap mage) / 1 recore", MAGE to "bl 43 / 53 / / 4 recore", BERSERK to "i4 / ee3 / 3 bl / bl", ARCHER to "21 / 2 / dev 4 (leap healer) / 2 recore", TANK to "ee2 / dev bl 4 / 2 / 3 recore"), listOf("ll 0.1 | lights 0.1 | rl 0.45 | gate 0.6 | 2 2.75 | i4 3.05 | 4 3.35 | 1 4.85 | 3 5.45 | ss 8.1", "ll 0.1 | rl 0.8 | gate 1.0 | 5 2 2.1 | 1 3.0 | arrows 3.6 | 3 4.3 | 4 4.4", "4 2.1 | 3 2.15 | 1 2.45 | 2 2.95 | ll 4.0 | gate 4.2 | rl 4.4", "ll 1.1 | rl 1.75 | terms 2.1"), listOf("ee2 waits 2 5 ee3", "ee3 waits 1 2 4", "", ""), spots = mapOf("ee2" to Vec3(34.05, 131.0, 139.05), "ee3" to Vec3(16.5, 123.0, 93.7)))
    val THEORETICAL = Preset("Theoretical", linkedMapOf(HEALER to "ss / 1 / 1 / 1", BERSERK to "i4 / ee3 / 3 bl / bl", TANK to "21 / 2 / i3 4 / 2", MAGE to "i2 gate ee2 / bl 4 / 2 / 3", ARCHER to "bl 43 / 53 / ee4 / 4"), listOf("ll 0.05 | lights gate 0.2 | rl 0.7 | 2 1.3 | i4 2.05 | 4 2.95 | 1 3.0 | 3 5.05 | ss 7.8", "gate 0.05 | ll 0.25 | rl 1.05 | 2 1.25 | 5 1.6 | 1 2.9 | 3 2.95 | 4 4.15 | arrows 4.5", "3 1.25 | 4 2.75 | 1 2.95 | 2 3.35 | gate 3.4 | ll 3.85 | rl 4.5", "3 1.7 | 2 1.85 | 1 2.0 | 4 2.6 | ll 2.2 | rl 3.0"), listOf("ee2 spot 1.85 | leap ee2 3.5 | ee2 waits ee3 2 5", "ee3 waits 1 2 4", "ee4 spot 2.95 | ee4 waits 1 3 | 2 onto 1", ""), defaults = mapOf("ee2" to Spots.Spot("i2", 35.99, 131.0, 138.96, 92.20f, 3.86f), "ee3" to Spots.Spot("EE3", 18.70, 121.50, 91.30, 0.82f, -8.64f), "spawn/MAGE" to Spots.Spot("Spawn", 60.5, 132.0, 139.0, 90.47f, 1.64f), "spawn/ARCHER" to Spots.Spot("Spawn", 107.53, 123.06, 112.45, 47.59f, 19.81f), "stand/S2 T2" to Spots.Spot("S2 T2", 59.50, 120.00, 125.20, -179.66f, 23.96f)), mines = EE3_MINES)

    val PRESETS = listOf(PF, QUALITY_PF, ADVANCED_PF, PROTOTYPE_1, THEORETICAL, NEAR_OPTIMAL)
    val LEFT = mapOf(1 to "S1 east lever", 2 to "S2 high lever", 3 to "S3 west lever", 4 to "S4 low lever"); val RIGHT = mapOf(1 to "S1 west lever", 2 to "S2 low lever", 3 to "S3 east lever", 4 to "S4 high lever")
    private val ALIAS = mapOf("ss" to "S1 SS", "i4" to "S4 Target", "i2" to "S2 Lights", "i3" to "S3 Arrows", "lights" to "S2 Lights", "arrows" to "S3 Arrows"); private val DEV = arrayOf("", "S1 SS", "S2 Lights", "S3 Arrows", "S4 Target"); private val cache = HashMap<Preset, Plan>()
    fun plan(p: Preset): Plan = cache.getOrPut(p) { parse(p) }; private fun terms(s: Int) = (1..(if (s == 2) 5 else 4)).map { "S$s T$it" }
    private fun jobs(token: String, s: Int): List<String> = ALIAS[token]?.let(::listOf) ?: when { token.all { it.isDigit() } -> token.map { "S$s T$it" }.filter { it in terms(s) }; token == "dev" -> listOf(DEV[s]); token == "ll" -> listOf(LEFT.getValue(s)); token == "rl" -> listOf(RIGHT.getValue(s)); token == "bl" || token == "levers" -> listOf(LEFT.getValue(s), RIGHT.getValue(s)); token == "terms" -> terms(s); token == "gate" && s <= 3 -> listOf("gate $s"); else -> emptyList() }
    private fun tokens(line: String) = line.replace(Regex("\\([^)]*\\)"), " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.lowercase() }
    private fun parse(p: Preset): Plan {
        val owners = LinkedHashMap<String, MutableList<DungeonClass>>(); val jobsOf = LinkedHashMap<DungeonClass, MutableList<String>>(); val ee = HashMap<Int, DungeonClass>(); val lf = HashMap<Int, MutableList<DungeonClass>>(); val lr = HashMap<Int, MutableList<DungeonClass>>()
        for ((c, line) in p.roles) { val mine = jobsOf.getOrPut(c) { ArrayList() }; line.split('/').forEachIndexed { i, part -> val s = i + 1; if (s > 4) return@forEachIndexed; for (t in tokens(part)) { when { t.startsWith("ee") -> t.drop(2).toIntOrNull()?.let { ee[it] = c }; t.startsWith("hee") -> t.drop(3).toIntOrNull()?.let { ee[it] = c }; t == "core" -> ee[5] = c }; if (t == "ll" || t == "bl") lf.getOrPut(s) { ArrayList() } += c; if (t == "rl") lr.getOrPut(s) { ArrayList() } += c; for (j in jobs(t, s)) { if (j !in mine) mine += j; owners.getOrPut(j) { ArrayList() }.let { if (c !in it) it += c } } } } }
        for (s in 1..3) if ("gate $s" !in owners) (lf[s] ?: lr[s])?.distinct()?.forEach { c -> jobsOf.getValue(c) += "gate $s"; owners.getOrPut("gate $s") { ArrayList() } += c }
        val times = HashMap<String, Pair<Int, Double>>(); p.times.forEachIndexed { i, line -> val s = i + 1; for (g in line.split('|')) { val ts = tokens(g); val at = ts.lastOrNull()?.toDoubleOrNull() ?: continue; ts.dropLast(1).flatMap { jobs(it, s) }.forEach { times[it] = s to at } } }
        val moves = ArrayList<Move>(); p.moves.forEachIndexed { i, line -> val s = i + 1; for (g in line.split('|')) { val ts = tokens(g); if (ts.size < 2) continue; moves += when (ts[0]) { "leap" -> Move(s, "preleap", ts[1], ts.getOrNull(2)?.toDoubleOrNull()); "hold" -> Move(s, "hold", ts[1], null); else -> Move(s, ts[1], ts[0], ts.getOrNull(2)?.toDoubleOrNull(), ts.drop(2)) } } }
        return Plan(owners, jobsOf, ee, times, moves)
    }
    fun whoIs(plan: Plan, token: String): DungeonClass? = when { token.startsWith("ee") -> token.drop(2).toIntOrNull()?.let { plan.ee[it] }; token == "core" -> plan.ee[5]; else -> jobs(token, 1).firstOrNull()?.let { plan.owners[it]?.firstOrNull() } }
    fun label(c: DungeonClass) = c.name.lowercase().replaceFirstChar { it.uppercase() }
}

object Routes {
    fun gate(s: Int) = s; fun door(s: Int) = s + 4; const val CORE_DOOR = 4; private const val JOIN_SPEED = 0.9; private const val CLIP_COST = 2.0; private const val ATTACH = 2.0; private const val ATTACH_FAR = 5.0; private const val CELL = 4
    private class Graph(val x: FloatArray, val y: FloatArray, val z: FloatArray, val yaw: FloatArray, val pitch: FloatArray, val held: Array<String?>, val flags: IntArray, val off: IntArray, val to: IntArray, val ticks: FloatArray, val cells: Map<Long, IntArray>) { val n get() = x.size; fun grounded(i: Int) = flags[i] and 1 != 0; fun opening(i: Int) = (flags[i] shr 1) and 7; fun clip(i: Int) = flags[i] and 16 != 0 }
    @Volatile private var loaded: Graph? = null; @Volatile private var failed = false; private val graph: Graph? get() = loaded ?: if (failed) null else synchronized(this) { loaded ?: runCatching { read() }.onFailure { failed = true; EngineerClient.logger.warn("[p3sim] routes.bin: {}", it.toString()) }.getOrNull().also { loaded = it } }
    private fun read(): Graph {
        val stream = Routes::class.java.getResourceAsStream("/assets/engineerclient/p3sim/routes.bin") ?: error("missing from the jar")
        DataInputStream(GZIPInputStream(stream.buffered(), 65536).buffered()).use { inp ->
            require(String(ByteArray(4).also { inp.readFully(it) }) == "P3R1") { "bad magic" }; val n = inp.readInt()
            val x = FloatArray(n); val y = FloatArray(n); val z = FloatArray(n); val yaw = FloatArray(n); val pitch = FloatArray(n); val heldIx = IntArray(n); val flags = IntArray(n)
            for (i in 0 until n) { x[i] = inp.readFloat(); y[i] = inp.readFloat(); z[i] = inp.readFloat(); yaw[i] = inp.readUnsignedByte() * 360f / 256f; pitch[i] = inp.readUnsignedByte() - 90f; heldIx[i] = inp.readUnsignedByte(); flags[i] = inp.readUnsignedByte() }
            val names = Array(inp.readInt()) { ByteArray(inp.readUnsignedShort()).also { b -> inp.readFully(b) }.toString(Charsets.UTF_8) }; val held = Array(n) { names.getOrNull(heldIx[it]) }; val off = IntArray(n + 1) { inp.readInt() }; val m = off[n]
            val to = IntArray(m); val ticks = FloatArray(m); for (e in 0 until m) { to[e] = inp.readInt(); ticks[e] = inp.readUnsignedShort() / 64f }
            val cells = HashMap<Long, MutableList<Int>>(); for (i in 0 until n) cells.getOrPut(cell(x[i].toDouble(), z[i].toDouble())) { ArrayList() } += i; return Graph(x, y, z, yaw, pitch, held, flags, off, to, ticks, cells.mapValues { it.value.toIntArray() })
        }
    }
    private fun key(cx: Int, cz: Int) = (cx.toLong() shl 32) or (cz.toLong() and 0xffffffffL); private fun cell(x: Double, z: Double) = key(Math.floorDiv(Math.floor(x).toInt(), CELL), Math.floorDiv(Math.floor(z).toInt(), CELL)); fun preload() { graph }
    class Route(val x: DoubleArray, val y: DoubleArray, val z: DoubleArray, val t: DoubleArray, val yaw: FloatArray, val pitch: FloatArray, val held: Array<String?>) {
        val ticks get() = t[t.size - 1]; val size get() = t.size
        fun frameAt(time: Double): Int { var lo = 0; var hi = t.size - 1; while (lo < hi) { val m = (lo + hi + 1) / 2; if (t[m] <= time) lo = m else hi = m - 1 }; return lo }
        fun pos(time: Double): Vec3 { val i = frameAt(time); if (i >= t.size - 1) return Vec3(x[i], y[i], z[i]); val span = t[i + 1] - t[i]; val f = if (span <= 1e-6) 1.0 else ((time - t[i]) / span).coerceIn(0.0, 1.0); return Vec3(x[i] + (x[i + 1] - x[i]) * f, y[i] + (y[i + 1] - y[i]) * f, z[i] + (z[i + 1] - z[i]) * f) }
    }
    private class Near(val node: Int, val d: Double)
    private fun near(g: Graph, p: Vec3, closed: (Int) -> Boolean): List<Near> {
        for (r in doubleArrayOf(ATTACH, ATTACH_FAR)) { val found = ArrayList<Near>(); val c = (r / CELL).toInt() + 1; val cx = Math.floorDiv(Math.floor(p.x).toInt(), CELL); val cz = Math.floorDiv(Math.floor(p.z).toInt(), CELL); for (dx in -c..c) for (dz in -c..c) for (i in g.cells[key(cx + dx, cz + dz)] ?: continue) { if (!g.grounded(i) || g.clip(i) || g.opening(i).let { it != 0 && closed(it) }) continue; val d = dist3(p, g.x[i].toDouble(), g.y[i].toDouble(), g.z[i].toDouble()); if (d <= r) found += Near(i, d) }; if (found.isNotEmpty()) return found.sortedBy { it.d }.take(12) }; return emptyList()
    }
    fun find(from: Vec3, to: Vec3, closed: (Int) -> Boolean): Route? {
        val g = graph ?: return null; val starts = near(g, from, closed); val ends = near(g, to, closed); if (starts.isEmpty() || ends.isEmpty()) return null
        val endCost = HashMap<Int, Double>(ends.size * 2).apply { ends.forEach { put(it.node, it.d / JOIN_SPEED) } }; val dist = DoubleArray(g.n) { Double.POSITIVE_INFINITY }; val prev = IntArray(g.n) { -1 }; val done = BooleanArray(g.n)
        val pq = PriorityQueue<Pair<Double, Int>>(compareBy { it.first }); for (s in starts) (s.d / JOIN_SPEED).let { c -> if (c < dist[s.node]) { dist[s.node] = c; pq += c to s.node } }; var best = Double.POSITIVE_INFINITY; var bestNode = -1
        while (pq.isNotEmpty()) { val (c, i) = pq.poll(); if (done[i]) continue; if (c > best) break; done[i] = true; endCost[i]?.let { if (c + it < best) { best = c + it; bestNode = i } }; for (e in g.off[i] until g.off[i + 1]) { val j = g.to[e]; if (done[j]) continue; val o = g.opening(j); if (o != 0 && closed(o)) continue; val nc = c + g.ticks[e] + if (g.clip(j)) CLIP_COST else 0.0; if (nc < dist[j]) { dist[j] = nc; prev[j] = i; pq += nc to j } } }
        if (bestNode < 0) return null; val path = ArrayList<Int>(); var cur = bestNode; while (cur >= 0) { path += cur; cur = prev[cur] }; path.reverse()
        val k = path.size + 2; val x = DoubleArray(k); val y = DoubleArray(k); val z = DoubleArray(k); val t = DoubleArray(k); val yaw = FloatArray(k) { Float.NaN }; val pitch = FloatArray(k) { Float.NaN }; val held = arrayOfNulls<String>(k); x[0] = from.x; y[0] = from.y; z[0] = from.z
        path.forEachIndexed { f, node -> val q = f + 1; x[q] = g.x[node].toDouble(); y[q] = g.y[node].toDouble(); z[q] = g.z[node].toDouble(); yaw[q] = g.yaw[node]; pitch[q] = g.pitch[node]; held[q] = g.held[node]; t[q] = if (f == 0) dist3(from, x[q], y[q], z[q]) / JOIN_SPEED else t[q - 1] + ((g.off[path[f - 1]] until g.off[path[f - 1] + 1]).firstOrNull { g.to[it] == node }?.let { g.ticks[it].toDouble() } ?: 1.0) }
        x[k - 1] = to.x; y[k - 1] = to.y; z[k - 1] = to.z; t[k - 1] = t[k - 2] + dist3(to, x[k - 2], y[k - 2], z[k - 2]) / JOIN_SPEED; return Route(x, y, z, t, yaw, pitch, held)
    }
    private fun dist3(p: Vec3, x: Double, y: Double, z: Double) = Math.sqrt((p.x - x) * (p.x - x) + (p.y - y) * (p.y - y) + (p.z - z) * (p.z - z))
}

class Station(val kind: Kind, val section: Int, val at: Vec3, val label: String, val lever: BlockPos? = null) {
    enum class Kind { TERMINAL, LEVER, DEVICE }; var done = false; var doneBy: String? = null; var doneAt = -1; var term: Terminals.Term? = null; var top: ArmorStand? = null; var bottom: ArmorStand? = null
    val id: String get() = "S$section $label"; fun nextType(): Terminals.Type = Fight.forcedTerminal ?: Terminals.randomType(); fun complete(by: String, twice: Boolean = false) { (Fight.phase as? GoldorPhase)?.complete(this, by, twice) }
    fun spawnStands() { when (kind) { Kind.TERMINAL -> { top = Sim.stand(at.add(0.0, TOP_DY, 0.0), INACTIVE, false); bottom = Sim.stand(at.add(0.0, BOTTOM_DY, 0.0), CLICK_HERE, false) }; Kind.DEVICE -> { top = Sim.stand(at, "§cInactive", false); bottom = Sim.stand(at.add(0.0, -0.375, 0.0), "§cDevice", false) }; Kind.LEVER -> top = Sim.stand(at, "§cNot Activated", marker = true, leverFlags = true) }; refreshStands() }
    fun refreshStands() {
        fun name(s: ArmorStand?, n: String) { s ?: return; val c = if (n.isEmpty()) null else Sim.legacy(n); if (s.customName?.string != c?.string || (s.customName == null) != (c == null)) { s.setCustomName(c); s.isCustomNameVisible = c != null } }
        if (kind == Kind.TERMINAL) top?.let { val y = at.y + if (done) BOTTOM_DY else TOP_DY; if (abs(it.y - y) > 1e-3) it.snapTo(at.x, y, at.z, 0f, 0f) }
        val ps = Sim.players(); if (kind != Kind.LEVER && ps.isNotEmpty() && ps.none { it.position().distanceTo(at) < 25.0 }) { name(top, ""); name(bottom, ""); return }
        when (kind) { Kind.TERMINAL -> if (done) { name(top, "§aTerminal Active"); name(bottom, "") } else { name(top, INACTIVE); name(bottom, CLICK_HERE) }; Kind.DEVICE -> if (done) { name(top, "§aDevice"); name(bottom, "§aActive") } else { name(top, "§cInactive"); name(bottom, "§cDevice") }; Kind.LEVER -> name(top, if (done) "§aActivated" else "§cNot Activated") }
    }
    fun owns(e: Entity) = e === top || e === bottom
    companion object {
        const val TOP_DY = 0.02; const val BOTTOM_DY = -0.355; const val INACTIVE = "§cInactive Terminal"; const val CLICK_HERE = "§e§lCLICK HERE"
        private val markerMethod by lazy { ArmorStand::class.java.getDeclaredMethod("setMarker", Boolean::class.javaPrimitiveType).apply { isAccessible = true } }
        fun setMarker(s: ArmorStand) { runCatching { markerMethod.invoke(s, true) } }; fun setLeverFlags(s: ArmorStand) { runCatching { s.entityData.set(ArmorStand.DATA_CLIENT_FLAGS, 18.toByte()) } }
        private fun t(s: Int, n: Int, x: Double, y: Double, z: Double) = Station(Kind.TERMINAL, s, Vec3(x, y, z), "T$n"); private fun l(s: Int, lbl: String, x: Int, y: Int, z: Int) = Station(Kind.LEVER, s, Vec3(x + 0.5, y + 0.688, z + 0.5), lbl, BlockPos(x, y, z)); private fun d(s: Int, lbl: String, x: Double, y: Double, z: Double) = Station(Kind.DEVICE, s, Vec3(x, y, z), lbl)
        fun all(): List<Station> = listOf(t(1, 1, 110.5, 112.0, 73.5), t(1, 2, 110.5, 118.0, 79.5), t(1, 3, 90.5, 111.0, 92.5), t(1, 4, 90.5, 121.0, 101.5), l(1, "east lever", 106, 124, 113), l(1, "west lever", 94, 124, 113), d(1, "SS", 110.5, 119.0, 91.5), t(2, 1, 68.5, 108.0, 122.5), t(2, 2, 59.5, 119.0, 123.5), t(2, 3, 47.5, 108.0, 122.5), t(2, 4, 39.5, 107.0, 142.5), t(2, 5, 40.5, 123.0, 123.5), l(2, "low lever", 27, 124, 127), l(2, "high lever", 23, 132, 138), d(2, "Lights", 60.5, 131.0, 142.5), t(3, 1, -1.5, 108.0, 112.5), t(3, 2, -1.5, 118.0, 93.5), t(3, 3, 18.5, 122.0, 93.5), t(3, 4, -1.5, 108.0, 77.5), l(3, "west lever", 2, 122, 55), l(3, "east lever", 14, 122, 55), d(3, "Arrows", -1.5, 119.0, 74.5), t(4, 1, 41.5, 108.0, 30.5), t(4, 2, 44.5, 120.0, 30.5), t(4, 3, 67.5, 108.0, 30.5), t(4, 4, 72.5, 114.0, 47.5), l(4, "low lever", 84, 121, 34), l(4, "high lever", 86, 128, 46), d(4, "Target", 63.5, 126.0, 34.5))
        fun total(section: Int) = if (section == 2) 8 else 7
    }
}
open class SimStand(level: Level) : ArmorStand(EntityTypes.ARMOR_STAND, level) { override fun travel(travelVector: Vec3) {} }
object Corpse {
    fun spawn(p: ServerPlayer, ticks: Int) {
        val made = ArrayList<Entity>(4); EngineerClient.safely("p3sim corpse") {
            made += Sim.spawn(Mannequin(EntityTypes.MANNEQUIN, Sim.level).apply { setComponent(DataComponents.PROFILE, ResolvableProfile.createResolved(p.gameProfile)); isPermanentlyInvulnerable = true; setNoGravity(true); isSilent = true; pose = Pose.SLEEPING; for (slot in listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)) setItemSlot(slot, p.getItemBySlot(slot).copy()); snapTo(p.x, p.y, p.z, p.yRot, 0f) })
            made += Sim.stand(Vec3(p.x, p.y - 1.28, p.z), "§a${p.gameProfile.name}"); made += Sim.stand(Vec3(p.x, p.y - 1.66, p.z), "§c§lDEAD"); made += Sim.stand(Vec3(p.x - 1.0, p.y, p.z), invisible = false).apply { setItemSlot(EquipmentSlot.HEAD, ItemStack(Items.PLAYER_HEAD)) }
        }; Fight.later(ticks, "corpse gone") { made.forEach { it.discard() } }
    }
}
object Spots {
    class Spot(val name: String, val x: Double, val y: Double, val z: Double, val yaw: Float, val pitch: Float = 0f)
    val LOBBY = Spot("Red pad (P3 drop)", 100.5, 169.0, 40.5, 0f); val P1 = Spot("P1 start", 73.5, 221.0, 14.5, 0f); val P2 = Spot("P2 (Storm floor)", 73.5, 165.0, 40.5, 0f); val P3_DROP = LOBBY; val S1 = Spot("S1 start", 100.5, 116.0625, 40.5, 0f)
    val SS = Spot("Simon Says", 108.5, 120.0, 94.0, -90f); val S2 = Spot("S2 start", 100.5, 115.0625, 128.5, 90f); val S3 = Spot("S3 start", 12.5, 115.0625, 131.5, 135f); val S4 = Spot("S4 start", 8.5, 115.0625, 44.5, -90f)
    val CORE = Spot("Core (in front)", 54.5, 115.0, 51.5, 0f); val P4 = Spot("P4 (Necron)", 54.5, 64.0, 108.5, 180f); val PURPLE_PAD = Spot("Purple pad", 114.5, 170.0, 94.5, 90f); val YELLOW_PAD = Spot("Yellow pad", 32.5, 170.0, 94.5, -90f)
    val GREEN_PAD = Spot("Green pad", 32.5, 170.0, 12.5, -90f); val RED_PAD = Spot("Red pad", 114.5, 170.0, 12.5, 90f); val LIGHTS = Spot("Lights device", 60.5, 132.0, 140.0, 0f)
    fun p3Start(from: Int): Spot = when (from) { 2 -> S2; 3 -> S3; 4 -> S4; 5 -> CORE; else -> Sim.acting?.takeIf { !Sim.isHost(it) }?.let { Players.spotOf(it, "spawn") } ?: P3Plan.customSpot("spawn") ?: run { val first = if (P3Plan.isMine("S4 Target")) "S4 Target" else if (P3Plan.isMine("S3 Arrows") && P3Plan.plan().times["S3 Arrows"]?.first == 1) "S3 Arrows" else P3Plan.mine().firstOrNull { it.startsWith("S1 T") } ?: P3Plan.jobsIn(1).firstOrNull { P3Plan.isMine(it) }; first?.let { j -> Party.STANDS[j]?.let { p -> startLook(j).let { (yaw, pitch) -> Spot(j, p.x, p.y, p.z, yaw, pitch) } } } ?: SS } }
    fun startLook(job: String): Pair<Float, Float> = when (job) { "S1 east lever", "S1 west lever" -> 10f to -19f; "S4 Target" -> 283f to 19f; "S3 Arrows" -> 89.7f to 3.2f; "S1 T4" -> 40f to 1f; "S1 T2" -> 179f to 48f; "S1 SS" -> -131f to 1.4f; else -> 180f to 0f }
    val teleportGroups = listOf("P3" to listOf(P3_DROP, S1, SS, S2, LIGHTS, S3, S4, CORE), "Pads" to listOf(PURPLE_PAD, YELLOW_PAD, GREEN_PAD, RED_PAD), "Phases" to listOf(P1, P2, P4)); val teleports = teleportGroups.flatMap { it.second }
}