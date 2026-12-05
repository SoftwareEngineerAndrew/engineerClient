package com.engineerclient.p3sim

import net.minecraft.world.entity.EntityTypes
import com.mojang.authlib.GameProfile
import com.adm.utils.skyblock.dungeon.DungeonClass
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.Mannequin
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ResolvableProfile
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random

// Every job that isn't a player's is done at the preset's time exactly; a bot not there by then is put there.
// The bots are only the look of it.
object Party {
    val CLASSES by lazy { listOf(DungeonClass.HEALER, DungeonClass.BERSERK, DungeonClass.ARCHER, DungeonClass.TANK, DungeonClass.MAGE) }

    // Teammates' sustained ground speed in P3: 0.60 / 0.85 / 1.21 (p10 / median / p90 from recorded runs).
    private const val WALK = 0.85
    // Teammates' non-leap teleports in P3 are Hyperion blinks; a bot blinks only where it can't walk or is late.
    private const val BLINK = 10.0
    // A sprint with the Dungeonbreaker out.
    private const val DIG = 0.6
    // The core's S2 side; the core early enterer starts mining just north of it at x 54.5.
    private const val CORE_N = 118.0

    class Bot(val clazz: DungeonClass, val slot: Int) {
        val name = Roles.label(clazz)
        var entity: Mannequin? = null
        var pos: Vec3 = Vec3.ZERO
        var yaw = 0f
        var pitch = 0f
        var face: Pair<Float, Float>? = null
        var to: Vec3? = null
        var goAt = 0
        // -1: no hurry.
        var due = -1
        // Others see "already using".
        var working: Station? = null
        var inSection = 0
        var hold = false
        var vy = 0.0
        var blinkReady = 0
        var blinkAt = -100
        var leaptAt = -100
        // The stack is only replaced when this changes.
        var heldKey = ""
        var ghost: GhostPlayer? = null
        var lead = 0
        var route: Routes.Route? = null
        var routeTo: Vec3? = null
        var routeT = 0.0
        var routeHeld: String? = null
        var routeHeldUntil = -1
        var dig: ArrayDeque<Vec3>? = null
        var leadTo: Vec3? = null
        var leadFrames: List<GhostRun.Frame>? = null
        var legs: Legs? = null
    }

    // type: "move" (into anchor id), "job", "leap" (onto class id), "ee" (spot k) or "sec" (held till section k).
    // [land] plays how you came down after a move that ended in the air.
    class Piece(val type: String, val frames: List<GhostRun.Frame>, val id: String, val k: Int, val land: List<GhostRun.Frame> = emptyList())

    // The fastest of each of your recorded movements between anchors, standing still cut out.
    class Legs(val pieces: List<Piece>) {
        var i = 0
        var t = 0.0
        var from: Vec3? = null
        var land = 0
        val leaptOnto = HashSet<String>()
        fun expectsLeap(c: String) = pieces.drop(i).any { it.type == "leap" && it.id == c }
    }

    class Ee(val into: Int, val label: String, val spot: Vec3, val yaw: Float, val pitch: Float, val owner: DungeonClass?) {
        val byYou get() = owner != null && Players.isPlayerClass(owner)
        val player get() = Players.playerOf(owner)
    }

    class Mate(val name: String, val clazz: DungeonClass, val player: net.minecraft.server.level.ServerPlayer?, val bot: Bot?) {
        val pos: Vec3 get() = player?.position() ?: bot!!.pos
        val yaw: Float get() = player?.yRot ?: bot!!.yaw
        val pitch: Float get() = player?.xRot ?: bot!!.entity?.xRot ?: bot!!.pitch
        val here: Boolean get() = player != null || bot?.entity != null
        val profile: GameProfile get() = player?.gameProfile ?: profile(bot!!)
    }

    fun mates(viewer: net.minecraft.server.level.ServerPlayer?): List<Mate> {
        // Not yet in (no class until their hello): everyone, in class order.
        val classless = viewer != null && !Players.hasClass(viewer)
        val mine = viewer?.let { Players.classOf(it) } ?: P3Sim.ownClass
        val all = bots()
        return (if (classless) CLASSES else P3Plan.orderFor(mine)).mapNotNull { c ->
            val pl = Players.playerOf(c)?.takeIf { it !== viewer }
            if (pl != null) Mate(pl.gameProfile.name, c, pl, null)
            else all.firstOrNull { it.clazz == c }?.let { Mate(it.name, c, null, it) }
        }
    }

    fun rosterChanged() {
        bots()
        // P1's carriers and P2's pad roles: whoever's left takes over a removed bot's part.
        (Fight.phase as? P1Maxor)?.botsChanged()
        (Fight.phase as? P2Storm)?.botsChanged()
        val ph = Fight.phase as? GoldorPhase ?: return
        if (!planOn || botsFor !== ph) return
        // Mid-P3, a class nobody plays any more (a swap, someone leaving, the host's menu) has its bot back at once, on its
        // role's jobs; then whatever a removed bot had and no player does goes to the bots.
        for (c in P3Plan.botOrder()) if (!Players.isPlayerClass(c) && botOf(c)?.entity == null) takeOver(ph, c, null, P3Plan.plan().jobsOf[c].orEmpty().toSet())
        adoptOrphans(ph)
    }

    private var botsFor: GoldorPhase? = null

    private fun adoptOrphans(phase: GoldorPhase) {
        val ghostJobs = bots.flatMap { it.ghost?.jobs.orEmpty() }.toSet()
        // Not one holding on an early-enter spot (its jobs wait for the release, and might never come).
        val crew = bots.filter { it.ghost == null && it.entity != null && !it.hold }
        if (crew.isEmpty()) return
        val plan = P3Plan.plan()
        for (job in P3Plan.allJobs()) {
            if (Players.isPlayerJob(job) || job in ghostJobs || jobs.any { it.job == job }) continue
            val st = phase.stations.firstOrNull { it.id == job }
            if (st?.done == true) continue
            if (st == null && job.startsWith("gate") && phase.gateIsDown(job.removePrefix("gate ").toIntOrNull() ?: 0)) continue
            val s = st?.section ?: job.removePrefix("gate ").toIntOrNull() ?: continue
            if (s < phase.section) continue
            val bot = P3Plan.doer(job)?.let { c -> crew.firstOrNull { it.clazz == c } }
                ?: plan.owners[job]?.firstNotNullOfOrNull { c -> crew.firstOrNull { it.clazz == c } }
                ?: crew.minByOrNull { b -> jobs.count { it.bot === b } } ?: continue
            val (ts, sec) = plan.times[job] ?: (s to 5.0)
            if (ts <= phase.section) jobs += Job(job, bot, phase.section, 0.0).also { it.at = phase.n + 20 } else jobs += Job(job, bot, ts, sec)
            dbg("§e${bot.name}§7 picks up $job (nobody had it)")
            walkOn(bot, phase.n)
        }
    }

    private fun posOf(c: DungeonClass?): Vec3? = Players.playerOf(c)?.position()
    private val ees = arrayOfNulls<Ee>(7)

    fun eeOf(into: Int): Ee? = ees.getOrNull(into)

    // A ghost early-enters where its run did, not where the plan says.
    private fun resolveEes() {
        val plan = P3Plan.plan()
        for (into in 2..6) {
            val k = if (into == 6) 5 else into
            val base = P3Plan.earlyEnters.firstOrNull { it.into == into }
            val owner = GhostPlayer.eeOwner(plan.ee[k]?.name, Players.playerClasses().map { it.name }.toSet(),
                bots.filter { it.ghost?.earlyEnters(k) == true }.map { it.clazz.name }, bots.filter { it.ghost != null }.map { it.clazz.name }.toSet())
            val c = CLASSES.firstOrNull { it.name == owner }
            // The one set in Roles for this skill and class, else the preset's own, else the Early Enters tab's.
            val spot = base?.let { P3Plan.eeSpot(it) }
            val g = bots.firstOrNull { it.clazz == c }?.ghost
            // A ghost's spot is where it stood in its run (the recore: the plan's).
            val f = if (into == 6) null else g?.eeSpot(k)
            // A party player's: their own spot (their plan's).
            val js = base?.let { e -> Players.playerOf(c)?.takeIf { !Sim.isHost(it) }?.let { Players.spotOf(it, e.key) } }
            ees[into] = when {
                c == null -> null
                f != null -> Ee(into, base?.label ?: "EE$into", Vec3(f.p.x, f.p.y, f.p.z), f.yaw, f.pitch, c)
                base != null && js != null -> Ee(into, base.label, Vec3(js.x, js.y, js.z), js.yaw, js.pitch, c)
                base != null && spot != null -> Ee(into, base.label, Vec3(spot.x, spot.y, spot.z), spot.yaw, spot.pitch, c)
                else -> null
            }
        }
    }

    private val bots = ArrayList<Bot>()

    private var dbgN = 0
    private var dbgS = 0
    private var curPhase: GoldorPhase? = null

    private fun dbg(text: String) {
        val sec = (dbgN - sectionN[dbgS.coerceIn(0, 5)]) / 20.0
        val line = "§8[bots S$dbgS %.2f] §7$text".format(sec)
        if (P3Sim.debugBots) Sim.chat(line) else Recorder.event(line)
    }

    fun record(o: com.google.gson.JsonObject) {
        fun v(p: Vec3?) = p?.let { com.google.gson.JsonArray().apply { add(Recorder.r(it.x)); add(Recorder.r(it.y)); add(Recorder.r(it.z)) } }
        o.add("bots", com.google.gson.JsonArray().apply {
            for (b in bots) add(com.google.gson.JsonObject().apply {
                addProperty("name", b.name)
                add("pos", v(b.pos))
                b.to?.let { add("to", v(it)); addProperty("goAt", b.goAt); addProperty("due", b.due) }
                addProperty("in", b.inSection)
                if (b.hold) addProperty("hold", true)
                b.working?.let { addProperty("working", it.id) }
                add("jobs", com.google.gson.JsonArray().apply { jobs.filter { it.bot === b }.forEach { j -> add("${j.job}@${j.at}") } })
            })
        })
        o.addProperty("ee", "arrived=${eeArrived.toList()} youOn=${youOn.toList()} preleapAt=${preleapAt.toList()} spotBy=${eeSpotBy.toList()}")
        if (leaps.isNotEmpty()) o.addProperty("leaps", leaps.joinToString { "${it.bot.name}@${it.at}" })
    }

    private fun Vec3.short() = "%.1f %.1f %.1f".format(x, y, z)

    private fun go(b: Bot, to: Vec3, at: Int, due: Int, why: String, face: Pair<Float, Float>? = null, lead: Int = 0) {
        if (b.legs != null) return
        b.face = face
        b.lead = lead
        if (b.to != to) dbg("§e${b.name}§7 -> $why (${to.short()}, ${"%.0f".format(b.pos.distanceTo(to))} blocks${if (due >= 0) ", due in ${(due - dbgN) / 20.0}s" else ""}${if (at > dbgN) ", leaves in ${(at - dbgN) / 20.0}s" else ""})")
        b.to = to; b.goAt = at; b.due = due
    }

    // A player taking a class mid-fight takes its bot's place at once; a class a player left gets its bot back next start.
    fun bots(): List<Bot> {
        val order = P3Plan.botOrder()
        val want = order.filter { !Players.isPlayerClass(it) }
        if (bots.map { it.clazz } == want) return bots
        // Mid-P3 the bots' jobs and leaps are kept even when none has a body (Bots off: the plan still does their jobs).
        val midP3 = botsFor != null && Fight.phase === botsFor
        val live = bots.any { it.entity != null } || midP3
        if (live) {
            val gone = bots.filter { it.clazz !in want }
            for (b in gone) {
                b.entity?.discard(); b.entity = null
                jobs.removeAll { it.bot === b }; leaps.removeAll { it.bot === b }
            }
            bots.removeAll(gone.toSet())
            if (bots.map { it.clazz }.toSet() == want.toSet() || bots.any { it.entity != null } || midP3) return bots
        }
        clear(); bots.clear(); want.forEach { c -> bots += Bot(c, order.indexOf(c) + 1) }
        return bots
    }

    fun takeOver(phase: GoldorPhase, c: DungeonClass, at: Vec3?, theirs: Set<String>) {
        if (!planOn || botsFor !== phase || Players.isPlayerClass(c)) return
        // Its bot may be there already without a body (a full party's roster change makes one).
        val had = botOf(c)
        if (had?.entity != null) return
        val order = P3Plan.botOrder()
        val b = had ?: Bot(c, order.indexOf(c) + 1).also { bots += it; bots.sortBy { b -> order.indexOf(b.clazz) } }
        b.inSection = phase.section
        // A player's early enter it now owns: done if its section has begun (the player was on it), or there already if
        // the player stood on it, so the bot doesn't go back and hold for leaps that came long ago.
        for (into in 2..5) if (eeOf(into)?.owner == c) {
            if (into <= phase.section || youArrived[into]) {
                eeArrived[into] = true
                if (eeArrivedN[into] < 0) eeArrivedN[into] = phase.n
            }
            if (into <= phase.section) released[into] = true
        }
        val plan = P3Plan.plan()
        // The one leaving is still listed while they go: theirs count as nobody's.
        val others = Sim.players().filter { Players.classOf(it) != c }
        val todo = theirs.filter { j -> others.none { j in Players.jobsOf(it) } && jobs.none { it.job == j } && phase.stations.firstOrNull { it.id == j }?.done != true }
        put(b, at ?: todo.firstOrNull { (phase.stations.firstOrNull { s -> s.id == it }?.section ?: 0) == phase.section }?.let { spotOf(it) } ?: Sim.host?.position() ?: CORE_SPOT)
        for (job in todo) {
            val st = phase.stations.firstOrNull { it.id == job }
            if (st == null && job.startsWith("gate") && phase.gateIsDown(job.removePrefix("gate ").toIntOrNull() ?: 0)) continue
            val s = st?.section ?: job.removePrefix("gate ").toIntOrNull() ?: continue
            if (s < phase.section) continue
            val (ts, sec) = plan.times[job] ?: (s to 5.0)
            // Its time already begun: now (a second to react).
            if (ts <= phase.section) jobs += Job(job, b, phase.section, 0.0).also { it.at = phase.n + 20 }
            else jobs += Job(job, b, ts, sec)
        }
        dbg("§e${b.name}§7 takes over the ${c.name}'s jobs: ${jobs.filter { it.bot === b }.joinToString { it.job }}")
        // Into the core with the rest if they're in; else off to its first job.
        if (coreIn) { b.inSection = 5; go(b, CORE_SPOT.add(0.0, 0.0, 2.0), phase.n, -1, "the core") } else walkOn(b, phase.n)
    }

    fun bot(slot: Int) = bots().getOrNull(slot - 1)
    private fun botOf(c: DungeonClass?) = bots.firstOrNull { it.clazz == c }

    // Anything queued before a restart is dropped.
    private var generation = 0

    fun clear() {
        generation++
        jobs.clear(); leaps.clear()
        bots.forEach {
            it.entity?.discard(); it.entity = null; it.to = null; it.due = -1; it.working = null; it.hold = false; it.inSection = 0
            it.vy = 0.0; it.blinkReady = 0; it.blinkAt = -100; it.leaptAt = -100; it.heldKey = ""; it.ghost = null
            it.route = null; it.routeTo = null; it.routeHeld = null; it.routeHeldUntil = -1; it.leadTo = null; it.leadFrames = null; it.legs = null
        }
        leadIn = false
    }

    private var leadIn = false

    // A ghost and the i4 bot (on the S4 device from the start) stay as they were.
    fun startLeadIn(ticks: Int) {
        if (!botsOn) return
        leadIn = true
        resolveEes()
        val plan = P3Plan.plan()
        for (b in bots()) {
            // The i4 bot is on the S4 device's plate from the start (the i3 bot on the S3 device's).
            val dev = earlyDevice(b, plan)
            if (dev != null) { b.pos = STANDS.getValue(dev); Spots.startLook(dev).let { b.yaw = it.first; b.pitch = it.second }; place(b); continue }
            if (P3Plan.ghostOn(b.clazz) && GhostStore.best(P3Plan.skillName(), b.clazz.name) != null) continue
            val lead = if (P3Sim.realMoves) legLead(b.clazz.name) else null
            if (lead != null) {
                b.leadFrames = lead; b.leadTo = lead.last().p.vec()
                leadFrame(b, 0)
                dbg("§e${b.name}§7 lead-in as yours: ${"%.1f %.1f %.1f".format(java.util.Locale.ROOT, b.leadTo!!.x, b.leadTo!!.y, b.leadTo!!.z)}")
                continue
            }
            val to = leadInTarget(b, plan) ?: continue
            b.leadTo = to
            go(b, to, 0, ticks, "where it starts P3 (lead-in)")
        }
    }

    private val I4_STAND get() = STANDS.getValue("S4 Target")
    private var i4Shot = 0

    // Its job's time still finishes the device if the board hasn't by then.
    private fun i4Bot(phase: GoldorPhase) {
        val n = phase.n
        val target = phase.devices.target
        val st = phase.stations.firstOrNull { it.id == "S4 Target" }
        val b = jobs.firstOrNull { it.job == "S4 Target" }?.bot?.takeIf { it.entity != null && it.ghost == null && it.to == null && it.pos.distanceTo(I4_STAND) <= 1.0 }
        if (b == null || st == null || st.done || n < 0) { target.botOn = null; return }
        target.botOn = b.name
        b.routeHeld = "TERMINATOR"; b.routeHeldUntil = n + 5
        val cell = target.shown
        val aim = cell?.let { Vec3(it.x + 0.5, it.y + 0.5, it.z.toDouble()) }
            ?: Vec3(66.5 + Random.nextDouble(-2.5, 2.5), 128.5 + Random.nextDouble(-2.5, 2.5), 50.0)
        val eye = b.pos.add(0.0, 1.62, 0.0)
        // The arrow drops ~0.7 over the 15 blocks to the board: aimed that much higher.
        lookAt(b, aim.add(0.0, 0.7, 0.0))
        if (n < i4Shot) return
        // Shown: 3-6 ticks to react; nothing shown, an odd shot every ~half second.
        if (cell == null && Random.nextInt(10) != 0) return
        i4Shot = n + if (cell != null) 3 + Random.nextInt(4) else 8
        val v = aim.add(0.0, 0.7, 0.0).subtract(eye).normalize().scale(3.0)
        swing(b)
        Sim.sound(net.minecraft.sounds.SoundEvents.ARROW_SHOOT, 1f, 1f / (Random.nextFloat() * 0.4f + 1.2f) + 0.5f, eye, net.minecraft.sounds.SoundSource.PLAYERS)
        Bows.launch(eye, eye.add(v), v)
    }

    private val SS_START = Vec3(110.9, 121.5, 91.5)
    private var ssClick = 0

    // Only for show: the device is left alone.
    private fun ssBot(phase: GoldorPhase) {
        val n = phase.n
        val st = phase.stations.firstOrNull { it.id == "S1 SS" }
        val b = jobs.firstOrNull { it.job == "S1 SS" }?.bot?.takeIf { it.ghost == null && it.to == null && it.pos.distanceTo(STANDS.getValue("S1 SS")) <= 3.0 }
        if (b == null || st == null || st.done || n < 0 || n < ssClick) return
        val at = if (n < 10) SS_START else Vec3(110.9, 120.5 + Random.nextInt(4), 92.5 + Random.nextInt(4))
        lookAt(b, at)
        swing(b)
        // The start a couple of times, then a press every 4-9 ticks with the odd pause (watching the lights).
        ssClick = n + if (n < 10) 4 else if (Random.nextInt(5) == 0) 15 + Random.nextInt(15) else 4 + Random.nextInt(6)
    }

    private fun lookAt(b: Bot, at: Vec3) {
        val d = at.subtract(b.pos.add(0.0, 1.62, 0.0))
        b.yaw = Math.toDegrees(Math.atan2(-d.x, d.z)).toFloat()
        b.pitch = (-Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)))).toFloat()
        place(b)
    }

    fun tickLeadIn(t: Int) { if (leadIn) for (b in bots) { if (b.leadFrames != null) leadFrame(b, t) else { move(b, t); hold(b, t) } } }

    private fun leadFrame(b: Bot, t: Int) {
        val fr = b.leadFrames ?: return
        val f = fr[t.coerceIn(0, fr.size - 1)]
        b.pos = f.p.vec(); b.yaw = f.yaw; b.pitch = f.pitch; b.to = null; b.vy = 0.0
        setHeld(b, f.held.ifEmpty { "breaker" })
        place(b)
    }

    private val EARLY_DEVICES get() = setOf("S3 Arrows", "S4 Target")

    private fun earlyDevice(b: Bot, plan: Roles.Plan): String? {
        fun time(j: String) = plan.times[j] ?: (sectionOf(j) to 5.0)
        val mine = P3Plan.allJobs().filter { j -> !Players.isPlayerJob(j) &&
            (P3Plan.doer(j)?.takeIf { !Players.isPlayerClass(it) } ?: plan.owners[j]?.firstOrNull()) == b.clazz }
        return mine.minWithOrNull(compareBy({ time(it).first }, { time(it).second }))?.takeIf { it in EARLY_DEVICES && time(it).first == 1 }
    }

    private fun leadInTarget(b: Bot, plan: Roles.Plan): Vec3? {
        val c = b.clazz
        if (P3Plan.ghostOn(c) && GhostStore.best(P3Plan.skillName(), c.name) != null) return null
        fun time(j: String) = plan.times[j] ?: (sectionOf(j) to 5.0)
        val mine = P3Plan.allJobs().filter { j -> !Players.isPlayerJob(j) &&
            (P3Plan.doer(j)?.takeIf { !Players.isPlayerClass(it) } ?: plan.owners[j]?.firstOrNull()) == c }
        // Its early enter first (nothing of its own timed before it). Not the core: that's from S2, through the core ([digCore]).
        for (k in 2..4) {
            val ee = eeOf(k) ?: continue
            if (ee.owner == c && !ee.byYou && mine.none { time(it).first < k }) return ee.spot
        }
        val first = mine.filter { time(it).first == 1 }.minWithOrNull(compareBy({ time(it).second }, { it })) ?: return null
        if (first in EARLY_DEVICES) return null
        return spotOf(first)
    }

    fun allIn(box: AABB) = !botsOn || bots.all { it.entity == null || box.contains(it.pos) }

    private class Job(val job: String, val bot: Bot, val timeSection: Int, var sec: Double) { var at = -1 }

    private val jobs = ArrayList<Job>()
    // A leap onto you at your early-enter spot waits while you're not on it.
    private class Leap(val bot: Bot, val at: Int, val youAt: Vec3? = null, val onto: () -> Target?)
    // By who it is, not who stands there: leapers land on the same spot.
    private class Target(val pos: Vec3, val name: String? = null, val yaw: Float? = null)
    private fun Bot.asTarget() = Target(pos, name, yaw)
    private fun net.minecraft.server.level.ServerPlayer.asTarget() = Target(position(), gameProfile.name, yRot)
    private val leaps = ArrayList<Leap>()
    private val ontoLeaps = ArrayList<Roles.Move>()
    private var planned = 0
    private val youArrived = BooleanArray(6)
    private val eeArrived = BooleanArray(6)
    private val preleapAt = IntArray(6)
    private val eeSpotBy = IntArray(6)
    private val holdJob = arrayOfNulls<String>(6)
    private val waitsFor = arrayOfNulls<List<String>>(6)
    private val youOn = Array(6) { HashSet<DungeonClass>() }
    private val holdNoted = BooleanArray(6)
    private val released = BooleanArray(6)
    private val readyAt = IntArray(6) { -1 }
    // 0.3 s, as a player reacts.
    private const val RELEASE_DELAY = 6
    // Everyone is in the section but not all by leaping onto it: it moves on after this long anyway.
    private const val IN_GRACE = 40
    private var lastLeap = 0
    private val sectionN = IntArray(6)
    private val eeArrivedN = IntArray(6) { -1 }
    private val youArrivedN = IntArray(6) { -1 }
    private val youLeftN = IntArray(6) { -1 }
    private var recoredN = -1
    private var youInCoreN = -1
    private var coreEeLeaps = false

    // Never in practice: only your part is left there.
    private val botsOn get() = P3Sim.bots && !Practice.active
    private val planOn get() = !Practice.active

    private fun put(b: Bot, at: Vec3) { if (P3Sim.bots) spawn(b, at) else { b.pos = at; b.entity = null } }

    fun startP3(phase: GoldorPhase) {
        val walked = if (leadIn && phase.arrived && phase.from == 1) bots.filter { it.leadTo != null }.associate { it.clazz to (it.pos to it.leadTo!!) } else emptyMap()
        clear()
        youArrived.fill(false); eeArrived.fill(false); preleapAt.fill(-1); eeSpotBy.fill(-1); holdJob.fill(null); waitsFor.fill(null); youOn.forEach { it.clear() }; holdNoted.fill(false); released.fill(false); readyAt.fill(-1); coreIn = false
        allInAt.fill(-1)
        eeArrivedN.fill(-1); youArrivedN.fill(-1); youLeftN.fill(-1); recoredN = -1; youInCoreN = -1; coreEeLeaps = false; i4Shot = 0; ssClick = 0
        ontoLeaps.clear()
        planned = 0
        lastLeap = 0
        if (planOn) { bots(); if (botsOn && phase.from == 1) startGhosts(phase) }
        botsFor = if (planOn) phase else null
        resolveEes()
        if (!planOn) return
        if (P3Sim.realMoves) Routes.preload()
        val from = phase.from.coerceIn(1, 5)
        // No early enter into the section you start in (or before).
        for (i in 0..from) eeArrived[i] = true
        val plan = P3Plan.plan()
        // A ghost does its run's jobs; the bots everything else that isn't yours.
        val ghostJobs = bots.flatMap { it.ghost?.jobs.orEmpty() }.toSet()
        val crew = bots.filter { it.ghost == null }
        // Every job that isn't yours: its role's bot (a stack: the first listed), or the least busy one.
        for (job in P3Plan.allJobs()) {
            if (Players.isPlayerJob(job) || job in ghostJobs) continue
            val st = phase.stations.firstOrNull { it.id == job }
            if (st?.done == true) continue
            if (st == null && job.startsWith("gate") && phase.gateIsDown(job.removePrefix("gate ").toIntOrNull() ?: 0)) continue
            val s = st?.section ?: job.removePrefix("gate ").toIntOrNull() ?: continue
            if (s < from) continue
            var (ts, sec) = plan.times[job] ?: (s to 5.0)
            // The bot picked for it in the menu (right click), else its role's.
            val bot = P3Plan.doer(job)?.let { c -> botOf(c)?.takeIf { it.ghost == null } }
                ?: plan.owners[job]?.firstNotNullOfOrNull { c -> botOf(c)?.takeIf { it.ghost == null } }
                ?: crew.minByOrNull { b -> jobs.count { it.bot === b && it.timeSection == ts } } ?: continue
            if (P3Plan.skill == P3Plan.RANDOM) sec = P3Plan.botMin + Random.nextDouble() * (P3Plan.botMax - P3Plan.botMin).coerceAtLeast(0.0)
            if (ts < from) { ts = from; sec = 0.5 }
            jobs += Job(job, bot, ts, sec)
        }
        spread(plan)
        // Helper: your jobs you made stacks (right click) are done by their bot too, at the plan's time (whoever's first).
        if (P3Plan.helper) for (job in P3Plan.allJobs()) {
            if (!P3Plan.isMine(job) || !P3Plan.isStacked(job)) continue
            val st = phase.stations.firstOrNull { it.id == job }
            if (st?.done == true) continue
            val s = st?.section ?: job.removePrefix("gate ").toIntOrNull() ?: continue
            if (s < from) continue
            val bot = P3Plan.helperOf(job)?.let { botOf(it) }?.takeIf { it.ghost == null } ?: continue
            var (ts, sec) = plan.times[job] ?: (s to 5.0)
            if (ts < from) { ts = from; sec = 0.5 }
            jobs += Job(job, bot, ts, sec)
            dbg("helper: §e${bot.name}§7 does your stacked $job too, by ${sec}s into S$ts")
        }
        // The same for a joiner's stacks, as their game sent them.
        if (P3Plan.helper) for (pl in Sim.players()) {
            if (Sim.isHost(pl)) continue
            val theirs = Players.jobsOf(pl)
            for ((job, c) in Players.profile(pl).stacks) {
                if (job !in theirs) continue
                val st = phase.stations.firstOrNull { it.id == job }
                if (st?.done == true) continue
                val s = st?.section ?: job.removePrefix("gate ").toIntOrNull() ?: continue
                if (s < from) continue
                val bot = botOf(c)?.takeIf { it.ghost == null } ?: continue
                var (ts, sec) = plan.times[job] ?: (s to 5.0)
                if (ts < from) { ts = from; sec = 0.5 }
                jobs += Job(job, bot, ts, sec)
                dbg("helper: §e${bot.name}§7 does ${pl.gameProfile.name}'s stacked $job too, by ${sec}s into S$ts")
            }
        }
        // Helper: bots help on your stacks (both try; whoever's first).
        if (P3Plan.helper) for (h in P3Plan.preset().helps) {
            if (h.section < from || Sim.players().none { pl -> Players.jobsOf(pl).let { js -> h.yours in js && h.jobs.all { it in js } } }) continue
            val c = P3Plan.doer(h.by)?.takeIf { !Players.isPlayerClass(it) } ?: continue
            val bot = botOf(c)?.takeIf { it.ghost == null } ?: continue
            for (j in h.jobs) if (phase.stations.firstOrNull { it.id == j }?.done != true) {
                jobs += Job(j, bot, h.section, h.at)
                dbg("helper: §e${bot.name}§7 gets $j by ${h.at}s into S${h.section}")
            }
        }
        for (b in bots) {
            b.inSection = from
            b.dig = null
            // A ghost: where you stood at Goldor's first line.
            val g = b.ghost
            if (g != null) { val f = g.run.frame(0); b.yaw = f.yaw; b.pitch = f.pitch; spawn(b, f.p.vec()); g.tick(phase.n); place(b); continue }
            val lg = legsFor(b, from)
            val f = lg?.pieces?.firstOrNull { it.frames.isNotEmpty() }?.frames?.first()
            // Its lead-in ended near there: on from where it got to (blended onto your route).
            if (lg != null && f != null) { b.legs = lg; b.yaw = f.yaw; b.pitch = f.pitch; put(b, walked[b.clazz]?.first?.takeIf { it.distanceTo(f.p.vec()) <= 3.0 } ?: f.p.vec()); place(b); continue }
            val core = eeOf(5)?.owner == b.clazz && from >= 3
            // Starting from S3/S4: the core early enterer is already on its spot (by the core), holding.
            if (core) { b.inSection = 5; eeArrived[5] = true; b.hold = from < 5; eeOf(5)?.let { b.yaw = it.yaw; b.pitch = it.pitch } }
            val first = next(b)?.takeIf { sectionOf(it.job) == from }
            val start = when {
                core -> CORE_EE
                // The i4 bot starts on the S4 device, as an i4 player does (nobody walks there from S1); the i3 bot on S3's.
                from == 1 && next(b)?.let { it.job in EARLY_DEVICES && it.timeSection == 1 } == true -> STANDS.getValue(next(b)!!.job)
                // A job due in the first second (a lever at 0.35 s): it starts on it, as its player does.
                from == 1 && next(b)?.let { it.timeSection == 1 && it.sec <= 1.0 } == true -> spotOf(next(b)!!.job)
                from == 1 -> startPos(1)
                first != null -> spotOf(first.job)
                else -> eeOf(from)?.spot ?: startPos(from)
            }
            // Walked there in the lead-in: where it got to; not there yet, it goes on (its job's due now; an early
            // enter's spot: earlyEnterBots sends it).
            val w = walked[b.clazz]
            if (w != null && !core && next(b)?.job !in EARLY_DEVICES) {
                put(b, w.first)
                if (w.first.distanceTo(w.second) > 0.5 && w.second == start) go(b, start, phase.n, phase.n, "where it starts P3 (still on its way)")
            } else put(b, start)
        }
    }

    private fun startGhosts(phase: GoldorPhase) {
        val names = ArrayList<String>()
        for (b in bots) {
            if (!P3Plan.ghostOn(b.clazz)) continue
            val run = GhostStore.best(P3Plan.skillName(), b.clazz.name) ?: continue
            b.ghost = GhostPlayer(run, GhostWorld(b, phase), GhostBody(b, phase))
            names += "§d${b.name}§7 (${"%.2f".format(java.util.Locale.ROOT, run.time / 20.0)}s)"
        }
        if (names.isNotEmpty()) Sim.note("Your best runs play: ${names.joinToString(", ")}.")
    }

    private fun P.vec() = Vec3(x, y, z)
    private fun Vec3.p() = P(x, y, z)

    private class GhostWorld(val b: Bot, val phase: GoldorPhase) : GhostPlayer.World {
        override fun sectionStart(s: Int) = if (s <= phase.section) (if (s <= 1) 0 else sectionN[s]) else null
        override fun stationDone(id: String) = phase.stations.firstOrNull { it.id == id }?.done ?: true
        override fun canDo(id: String): Boolean {
            val st = phase.stations.firstOrNull { it.id == id } ?: return false
            if (st.done) return false
            if (st.section != phase.section && !(st.kind == Station.Kind.DEVICE && st.section > phase.section)) return false
            // A section's last job held for you on your way to your early enter (as the bots hold it).
            return !(st.section == phase.section && holding(phase) && phase.stations.count { it.section == phase.section && !it.done } == 1)
        }
        override fun gateDown(s: Int) = phase.gateIsDown(s)
        override fun canGate(s: Int) = phase.section >= s
        override fun eeArrivedAt(into: Int, who: String): Int? {
            val owner = eeOf(into)?.owner ?: return 0
            if (owner.name != who) return 0
            return (if (Players.isPlayerClass(owner)) youArrivedN[into] else eeArrivedN[into]).takeIf { it >= 0 }
        }
        override fun eeReadyAt(into: Int) = if (eeOf(into)?.owner == b.clazz) readyAt[into].takeIf { it >= 0 } else 0
        override fun recoredAt(who: String): Int? {
            val owner = eeOf(5)?.owner ?: return 0
            if (owner.name != who) return 0
            return (if (Players.isPlayerClass(owner)) youInCoreN else recoredN).takeIf { it >= 0 }
        }
        override fun positionOf(who: String): P? =
            posOf(Players.classByName(who))?.p() ?: bots.firstOrNull { it.clazz.name == who }?.pos?.p()
    }

    private class GhostBody(val b: Bot, val phase: GoldorPhase) : GhostPlayer.Body {
        override fun move(p: P, yaw: Float, pitch: Float, held: String) {
            b.pos = p.vec(); b.yaw = yaw; b.pitch = pitch; b.to = null
            setHeld(b, held)
        }
        override fun complete(id: String) {
            val st = phase.stations.firstOrNull { it.id == id } ?: return
            if (st.kind == Station.Kind.LEVER) phase.pullLever(st, b.name) else st.complete(b.name)
            if (st.kind == Station.Kind.DEVICE) phase.devices.shownDone(st.label)
            dbg("§d${b.name}§7 (ghost) did $id")
        }
        override fun gate(s: Int) { if (phase.blowGate(s, b.name)) dbg("§d${b.name}§7 (ghost) blew gate $s") }
        override fun leap(who: String, at: P) {
            val c = Players.classByName(who)
            val onto = Players.playerOf(c)?.asTarget() ?: botOf(c)?.asTarget()
            leapTo(b, Target(at.vec(), onto?.name, onto?.yaw), phase.n)
            dbg("§d${b.name}§7 (ghost) leaps onto $who")
        }
        override fun swing() = swing(b)
        override fun eeOn(into: Int) {
            if (eeOf(into)?.owner != b.clazz) return
            b.inSection = maxOf(b.inSection, into); b.hold = true
            arrivedOnEe(b, into, phase.n)
        }
        override fun eeLeft(into: Int) {
            if (eeOf(into)?.owner != b.clazz) return
            released[into] = true; b.hold = false
            dbg("§d${b.name}§7 (ghost) moves on from EE$into")
        }
        override fun recore() {
            if (eeOf(5)?.owner != b.clazz || recoredN >= 0) return
            recoredN = phase.n
            GhostCapture.event("recore", b.clazz.name)
        }
        override fun working(id: String?) { b.working = id?.let { i -> phase.stations.firstOrNull { it.id == i } } }
        override fun giveUp(job: String) {
            // The rest of the party takes it, now.
            val bot = bots.filter { it.ghost == null }.minByOrNull { o -> jobs.count { it.bot === o } } ?: return
            jobs += Job(job, bot, phase.section, 0.0).also { it.at = phase.n }
            dbg("§d${b.name}§7 (ghost) couldn't do $job: §e${bot.name}§7 does")
            walkOn(bot, phase.n)
        }
    }

    private fun arrivedOnEe(b: Bot, into: Int, n: Int) {
        eeArrived[into] = true
        if (eeArrivedN[into] < 0) eeArrivedN[into] = n
        GhostCapture.event("ee", b.clazz.name, into)
        val ee = eeOf(into) ?: return
        if (P3Sim.debugBots) dbg("§a${b.name} is on its ${ee.label} spot§7, holding") else Sim.note("§e${b.name}§7 is on ${ee.label}.")
        // The preset's blocks this early enterer mines there (Theoretical: the bers, S3's 3rd term ledge).
        P3Plan.preset().mines[if (into == 5) "core" else "ee$into"]?.let { blocks ->
            for (pos in blocks) if (!Sim.level.getBlockState(pos).isAir) {
                Sim.level.levelEvent(2001, pos, net.minecraft.world.level.block.Block.getId(Sim.level.getBlockState(pos)))
                Blocks.set(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState())
            }
        }
    }

    private fun trackYou(phase: GoldorPhase) {
        val n = phase.n
        for (into in 2..5) {
            val ee = eeOf(into)?.takeIf { it.byYou } ?: continue
            val p = ee.player?.position() ?: continue
            val d = p.distanceTo(ee.spot)
            if (youArrivedN[into] < 0) {
                if (phase.section < into && d <= 3.0) { youArrivedN[into] = n; GhostCapture.event("ee", ee.owner!!.name, into) }
            } else if (youLeftN[into] < 0 && d > 3.0) { youLeftN[into] = n; GhostCapture.event("left", ee.owner!!.name, into) }
            // Off and straight back on (a step, a blink the wrong way): still on it.
            else if (youLeftN[into] >= 0 && d <= 3.0 && n - youLeftN[into] <= GhostPlayer.BACK) { youLeftN[into] = -1; GhostCapture.event("back", ee.owner!!.name, into) }
        }
        val inCore = Sim.players().firstOrNull { GoldorPhase.CORE_BOX.contains(it.position()) }
        if (phase.section >= 5 && youInCoreN < 0 && inCore != null) {
            youInCoreN = n
            GhostCapture.event("core")
            Players.classOf(inCore).takeIf { eeOf(5)?.owner == it }?.let { GhostCapture.event("recore", it.name) }
        }
    }

    private fun spread(plan: Roles.Plan) {
        for (b in bots) for (ts in 1..5) {
            val role = plan.jobsOf[b.clazz].orEmpty()
            val mine = jobs.filter { it.bot === b && it.timeSection == ts }
                .sortedWith(compareBy<Job> { it.sec }.thenBy { role.indexOf(it.job).let { i -> if (i < 0) 99 else i } })
            var prev = 0.0
            var i = 0
            while (i < mine.size) {
                val t = mine[i].sec
                val group = mine.drop(i).takeWhile { it.sec == t }
                group.forEachIndexed { k, j -> j.sec = prev + (t - prev) * (k + 1) / group.size }
                prev = t
                i += group.size
            }
        }
    }

    fun tickP3(phase: GoldorPhase) {
        trackYou(phase)
        if (!planOn) return
        val n = phase.n
        val s = phase.section
        dbgN = n; dbgS = s; curPhase = phase
        if (P3Sim.debugBots && n % 40 == 0) dbgHolds(phase)
        if (s != planned) {
            planned = s; sectionN[s.coerceIn(0, 5)] = n; dbg("§bsection $s starts")
            // The core's open: the bots playing your runs go in with the rest (everyone leaps in).
            if (s >= 5) for (b in bots) if (b.legs != null) {
                b.legs = null; b.to = null
                // The core early enterer holding by the core keeps holding: everyone leaps onto it, then it recores
                // ([releaseEarlyEnterers] needs it held, else nobody is ever released into the core).
                if (b.hold && b === coreBot() && eeArrived[5] && !released[5]) { b.inSection = 5; continue }
                b.hold = false; b.inSection = 4
            }
            sectionStarted(phase, s)
        }
        // Jobs someone else (you, on a stack) already did: their bots go on to their next instead
        // (one about to leap: once it lands, not walking off ahead of its leap).
        val beaten = HashSet<Bot>()
        jobs.removeAll { j ->
            (phase.stations.firstOrNull { it.id == j.job }?.done == true || (j.job.startsWith("gate") && phase.gateIsDown(sectionOf(j.job)))).also { if (it) beaten += j.bot }
        }
        beaten.filter { b -> leaps.none { it.bot === b } }.forEach { walkOn(it, n) }
        youAtEarlyEnter(phase)
        leaps.filter { n >= it.at }.forEach { l ->
            // Onto you at your early enter: only while you're in position.
            if (l.youAt != null && Sim.players().none { it.position().distanceTo(l.youAt) <= 3.0 }) return@forEach
            leaps.remove(l)
            // Playing your run: it leaps where you did.
            if (l.bot.legs != null) return@forEach
            l.onto()?.let { dbg("§e${l.bot.name}§7 leaps (${it.pos.short()})"); leapTo(l.bot, it, n); walkOn(l.bot, n) }
        }
        // Jobs that are due (a section's last held while you're on your way to your early enter).
        val held = holding(phase)
        val finished = ArrayList<Bot>()
        jobs.removeAll { j ->
            if (j.at < 0 || n < j.at) return@removeAll false
            // The plan's time is the time: a bot that isn't there yet (holding on an early enter, on its way, late) is put there.
            if (!inReach(j.bot, j.job) && j.bot.legs == null) {
                dbg("§e${j.bot.name}§7 wasn't at ${j.job} on time: put there")
                j.bot.hold = false; j.bot.dig = null
                arrive(j.bot, spotOf(j.job))
            }
            val st = phase.stations.firstOrNull { it.id == j.job }
            if (st != null) {
                if (st.section == s && held && phase.stations.count { it.section == s && !it.done } == 1) return@removeAll false
                // A lever's line comes on the swing that pulls it (1 tick); a device's last click swings too.
                if (st.kind != Station.Kind.TERMINAL) swing(j.bot)
                if (st.kind == Station.Kind.LEVER) phase.pullLever(st, j.bot.name) else st.complete(j.bot.name)
                if (st.kind == Station.Kind.DEVICE) phase.devices.shownDone(st.label)
                if (!st.done) return@removeAll false
            } else {
                val k = sectionOf(j.job)
                if (!phase.gateIsDown(k)) { swing(j.bot); if (!phase.blowGate(k, j.bot.name)) return@removeAll false }
            }
            dbg("§e${j.bot.name}§7 did ${j.job}")
            j.bot.working = null
            finished += j.bot
            true
        }
        finished.forEach { walkOn(it, n) }
        ghosts(phase)
        earlyEnterBots(phase)
        preleaps(phase)
        ontoLeapsTick(phase)
        releaseEarlyEnterers(phase)
        recoreAfterJobs(phase)
        intoCoreWhenRecored(phase)
        for (b in bots) when { b.legs != null -> legTick(b, phase); b.ghost == null -> move(b, n); else -> place(b) }
        i4Bot(phase)
        ssBot(phase)
        // Working: at its terminal for the last 2 s before it's done (opening it swings: a right click on its stand).
        for (b in bots) {
            if (b.ghost != null) continue
            val was = b.working
            b.working = next(b)?.takeIf { it.at >= 0 && it.at - n <= 40 && b.pos.distanceTo(spotOf(it.job)) <= 2.5 }?.let { j -> phase.stations.firstOrNull { it.id == j.job && it.kind == Station.Kind.TERMINAL } }
            if (b.working != null && b.working !== was) swing(b)
            if (b.legs == null) hold(b, n)
        }
    }

    private fun legsFor(b: Bot, from: Int): Legs? {
        if (!P3Sim.realMoves || !botsOn || from != 1) return null
        val pieces = legPieces(b.clazz.name)?.takeIf { it.isNotEmpty() } ?: return null
        dbg("§e${b.name}§7 moves as your legs: ${pieces.count { it.type == "move" && it.frames.isNotEmpty() }} pieces" +
            pieces.filter { it.type == "move" && it.frames.isEmpty() }.let { m -> if (m.isEmpty()) "" else " (§cnone recorded§7 into ${m.joinToString { it.id }})" })
        return Legs(pieces)
    }

    private var legsRead: Pair<String, Map<String, Pair<List<Piece>, List<GhostRun.Frame>>>>? = null

    // config/engineerclient/p3sim-legs/<skill>.json, built from recorded runs outside the game:
    // {"classes": {"MAGE": {"pieces": [...], "lead": [...]}}}
    private fun legPieces(clazz: String): List<Piece>? = legsFile()?.get(clazz)?.first

    private fun legLead(clazz: String): List<GhostRun.Frame>? = legsFile()?.get(clazz)?.second?.takeIf { it.isNotEmpty() }

    private fun legsFile(): Map<String, Pair<List<Piece>, List<GhostRun.Frame>>>? {
        val f = java.io.File(net.minecraft.client.Minecraft.getInstance().gameDirectory, "config/engineerclient/p3sim-legs/${P3Plan.skillName()}.json")
        if (!f.exists()) return null
        val key = "${f.path}@${f.lastModified()}"
        fun frames(arr: com.google.gson.JsonArray?) = arr?.map { fe ->
            val a = fe.asJsonArray
            GhostRun.Frame(P(a[0].asDouble, a[1].asDouble, a[2].asDouble), a[3].asFloat, a[4].asFloat, if (a.size() > 5) a[5].asString else "")
        }.orEmpty()
        val read = legsRead?.takeIf { it.first == key } ?: runCatching {
            val o = com.google.gson.JsonParser.parseString(f.readText()).asJsonObject.getAsJsonObject("classes")
            key to o.entrySet().associate { (c, v) ->
                // A broken class is left out (its bot plays its role), not the whole file.
                c to runCatching {
                    val pieces = v.asJsonObject.getAsJsonArray("pieces")?.map { pe ->
                        val p = pe.asJsonObject
                        val type = p.get("t").asString
                        val id = when (type) { "job" -> p.get("id").asString; "leap" -> p.get("onto").asString; "move" -> p.get("to")?.asString ?: ""; else -> "" }
                        Piece(type, frames(p.getAsJsonArray("f")), id, p.get("k")?.asInt ?: 0, frames(p.getAsJsonArray("land")))
                    }.orEmpty()
                    pieces to frames(v.asJsonObject.getAsJsonArray("lead"))
                }.onFailure { Sim.note("§cLegs file ${f.name}: ${c} left out (${it.message})") }.getOrNull()
            }.filterValues { it != null }.mapValues { it.value!! }
        }.onFailure { Sim.note("§cLegs file ${f.name} can't be read: ${it.message}") }
            // A broken file is read once per change (not again on every call), as no legs.
            .getOrElse { key to emptyMap() }.also { legsRead = it }
        return read?.second
    }

    // A leap landing elsewhere blends onto the piece's recorded start over these ticks.
    private const val LEG_BLEND = 6.0

    private fun legTick(b: Bot, phase: GoldorPhase) {
        val lg = b.legs ?: return
        val n = phase.n
        var steps = 0
        while (steps++ < 10) {
            val p = lg.pieces.getOrNull(lg.i) ?: break
            when (p.type) {
                "move" -> {
                    if (p.frames.isEmpty()) {
                        // Never recorded: straight onto where it's going (its job's stand, its early-enter spot).
                        when (val nx = lg.pieces.getOrNull(lg.i + 1)) {
                            null -> {}
                            else -> when (nx.type) {
                                "job" -> b.pos = spotOf(nx.id)
                                "ee" -> eeOf(nx.k)?.let { b.pos = it.spot }
                            }
                        }
                        lg.i++; continue
                    }
                    if (lg.from == null) lg.from = b.pos
                    val last = (p.frames.size - 1).toDouble()
                    lg.t = minOf(last, lg.t + legSpeed(b, lg, n))
                    showFrame(b, lg, p, n)
                    if (lg.t >= last) { lg.i++; lg.t = 0.0; lg.from = null; lg.land = 0 }
                    place(b)
                    return
                }
                "job" -> { if (jobs.any { it.bot === b && it.job == p.id }) break; lg.i++ }
                "sec" -> { if (phase.section < p.k) break; lg.i++ }
                "ee" -> {
                    if (eeOf(p.k)?.owner != b.clazz) { lg.i++; continue }
                    b.inSection = maxOf(b.inSection, p.k)
                    if (!eeArrived[p.k]) arrivedOnEe(b, p.k, n)
                    if (released[p.k] || phase.section > p.k) { b.hold = false; lg.i++; continue }
                    b.hold = true
                    break
                }
                "leap" -> {
                    val c = CLASSES.firstOrNull { it.name == p.id }
                    if (c == null || c == b.clazz) { lg.i++; continue }
                    // Onto someone at their terminal (the plan's "2 onto 1"): once they're there; else onto an early enterer on its spot.
                    val om = ontoLeaps.firstOrNull { whoFor(it.who, it.section + 1) == b.clazz && whoFor(it.args.firstOrNull() ?: "", it.section + 1) == c }
                    if (om != null) { if (ontoTarget(om) == null) break } else if (!leapReady(c, phase)) break
                    lg.i++
                    val to = Players.playerOf(c)?.position() ?: botOf(c)?.pos ?: continue
                    b.pos = to; b.to = null; b.vy = 0.0; b.leaptAt = n
                    lg.leaptOnto += c.name
                    setHeld(b, "leap")
                    Sim.sound(net.minecraft.sounds.SoundEvents.ENDERMAN_TELEPORT, 1f, 1f, to)
                    val name = Players.playerOf(c)?.gameProfile?.name ?: Roles.label(c)
                    if (name == Sim.hostName) GhostCapture.event("landed", b.clazz.name)
                    val gen = generation
                    Fight.later(1, "leap announce") { if (gen == generation) Sim.chat(partyLine(b, "Leaped to $name!")) }
                    place(b)
                    return
                }
                else -> lg.i++
            }
        }
        settle(b, lg)
        place(b)
    }

    // Never held in mid-air: your landing plays out first, then it falls at vanilla gravity.
    private fun settle(b: Bot, lg: Legs) {
        val f = lg.pieces.getOrNull(lg.i - 1)?.takeIf { it.type == "move" }?.land?.getOrNull(lg.land)
        if (f != null) { lg.land++; b.vy = f.p.y - b.pos.y; b.pos = f.p.vec(); b.yaw = f.yaw; b.pitch = f.pitch; return }
        val g = ground(b.pos.x, b.pos.z, b.pos.y)
        if (g != null && g < b.pos.y - 0.01) fall(b, b.pos.x, b.pos.z, g) else b.vy = 0.0
    }

    private fun leapReady(c: DungeonClass, phase: GoldorPhase): Boolean {
        // Only the next section's (onto the core early enterer in S2: onto them where they are, not held till the core).
        val into = (phase.section..minOf(5, phase.section + 1)).firstOrNull { eeOf(it)?.owner == c && !released[it] } ?: return true
        if (phase.section >= into) return true
        val ee = eeOf(into) ?: return true
        return if (Players.isPlayerClass(c)) ee.player?.position()?.let { it.distanceTo(ee.spot) <= 3.0 } == true else eeArrived[into]
    }

    private fun legSpeed(b: Bot, lg: Legs, n: Int): Double {
        var left = (lg.pieces[lg.i].frames.size - 1) - lg.t
        for (k in lg.i + 1 until lg.pieces.size) {
            val p = lg.pieces[k]
            when (p.type) {
                "move" -> left += (p.frames.size - 1).coerceAtLeast(0)
                "leap" -> {}
                "job" -> {
                    val j = jobs.firstOrNull { it.bot === b && it.job == p.id } ?: return 2.0
                    if (j.at < 0) return 1.0
                    val ticks = j.at - n
                    return if (ticks <= 0) 3.0 else (left.toDouble() / ticks).coerceIn(1.0, HURRY)
                }
                else -> return 1.0
            }
        }
        return 1.0
    }

    private fun showFrame(b: Bot, lg: Legs, p: Piece, n: Int) {
        val i = lg.t.toInt().coerceIn(0, p.frames.size - 1)
        val f0 = p.frames[i]
        val f1 = p.frames[(i + 1).coerceAtMost(p.frames.size - 1)]
        val k = lg.t - i
        var pos = if (f0.p.dist(f1.p) > GhostRecording.LEAP_JUMP) f0.p.vec() else Vec3(f0.p.x + (f1.p.x - f0.p.x) * k, f0.p.y + (f1.p.y - f0.p.y) * k, f0.p.z + (f1.p.z - f0.p.z) * k)
        val from = lg.from
        val w = 1.0 - lg.t / LEG_BLEND
        if (from != null && w > 0) { val s = p.frames[0].p; pos = pos.add((from.x - s.x) * w, (from.y - s.y) * w, (from.z - s.z) * w) }
        b.pos = pos; b.yaw = f0.yaw; b.pitch = f0.pitch; b.to = null; b.vy = 0.0
        // Its item as you held it (the leap a moment after landing).
        if (n - b.leaptAt > 15) setHeld(b, f0.held.ifEmpty { "breaker" })
    }

    // A run shouldn't end outside the core (they're kept once you're in); one that does walks in as a bot would.
    private fun ghosts(phase: GoldorPhase) {
        val n = phase.n
        for (b in bots) {
            val g = b.ghost ?: continue
            g.tick(n)
            if (g.finished && phase.section >= 5 && !GoldorPhase.CORE_BOX.contains(b.pos)) {
                b.ghost = null; b.hold = false; b.inSection = 5
                go(b, CORE_SPOT, n, -1, "the core (its run ended outside)")
            }
        }
        if (phase.section >= 5 && !coreEeLeaps && !coreIn) coreBot()?.takeIf { it.ghost != null && eeArrived[5] && !released[5] }?.let { leapOntoCoreEe(it, n) }
    }

    private fun sectionStarted(phase: GoldorPhase, s: Int) {
        val n = phase.n
        val plan = P3Plan.plan()
        jobs.filter { it.timeSection == s }.forEach { it.at = n + (it.sec * 20).roundToInt() }
        for (m in plan.moves.filter { it.section == s }) {
            val at = m.at?.let { n + (it * 20).roundToInt() }
            when (m.kind) {
                "spot" -> into(m.who)?.let { if (at != null) eeSpotBy[it] = at }
                "preleap" -> into(m.who)?.let { if (at != null) preleapAt[it] = at }
                "hold" -> holdJob[s + 1] = "S${s + 1} T${m.who}"
                "waits" -> into(m.who)?.let { waitsFor[it] = m.args }
                "onto" -> ontoLeaps += m
                "leaps" -> botOf(Roles.whoIs(plan, m.who))?.takeIf { it.ghost == null }?.let { b ->
                    if (at != null) leaps += Leap(b, at) {
                        // Back into the section: onto someone still working in it (else you).
                        bots.firstOrNull { it !== b && it.inSection == s && busy(it) }?.asTarget()
                            ?: (Sim.players().firstOrNull { GoldorPhase.dtZone(it.position()) == s } ?: Sim.host)?.asTarget()
                    }
                }
            }
        }
        if (s >= 5) { core(phase); return }
        val ee = eeOf(s)
        val eeBot = ee?.takeIf { !it.byYou && s > phase.from }?.let { botOf(it.owner) }
        if (eeBot != null && !eeArrived[s]) dbg("§e${eeBot.name}§7 isn't on its ${ee.label} spot yet: going on there, the others leap to it")
        // Nobody early-enters S4 (there's no EE4): everyone leaps onto the core early enterer holding by the core, and walks on from there.
        val coreHold = if (s == 4 && ee == null) coreBot()?.takeIf { it.ghost == null && eeArrived[5] && it.hold } else null
        val coreYou = s == 4 && ee == null && eeOf(5)?.let { it.byYou && it.player?.position()?.let { p -> p.distanceTo(it.spot) <= 3.0 } == true } == true
        // Your early enter into it: the ones still out (busy till the section before ended) leap onto you there, as onto a bot's.
        val eeYou = ee?.takeIf { it.byYou && s > phase.from && it.player?.position()?.let { p -> p.distanceTo(it.spot) <= 3.0 } == true }
        val onto = eeBot ?: coreHold
        var i = 0
        for (b in bots) {
            // A ghost goes as you went; a bot playing your legs, as its legs go.
            if (b.ghost != null || b.legs != null) continue
            // Holding for a later early enter (the core bot by the core through S4): it keeps holding.
            if (b.hold && b.inSection > s && eeArrived[b.inSection.coerceAtMost(5)] && !released[b.inSection.coerceAtMost(5)]) continue
            // The core early enterer with nothing left before the core: it goes (or keeps going) through the core, no leap into this section.
            if (b !== onto && onWayToCore(b)) continue
            if (b.hold && b !== onto) dbg("§e${b.name}§7 stops holding (section $s started)")
            b.hold = false
            // Holding (or on its way) unless it already moved on in the section before.
            if (b === onto) { b.hold = eeArrived[s] && !released[s]; continue }
            if (b.inSection >= s) { walkOn(b, n); continue }
            // The EE4 bot with nothing left in S3 goes straight to its spot from where it is (Theoretical's archer: S2's
            // 3rd term to the core), no leap into S3.
            if (s == 3 && eeOf(4)?.let { !it.byYou && it.owner == b.clazz } == true && jobs.none { it.bot === b && sectionOf(it.job) <= 3 }) { b.inSection = s; continue }
            // Leaping onto someone at their terminal: once they're there ([ontoLeapsTick]).
            if (ontoFor(b.clazz, s) != null) continue
            b.inSection = s
            if (onto != null) leaps += Leap(b, n + 2 + gapTicks() * i++) { onto.asTarget() }
            else if (eeYou != null) leaps += Leap(b, n + 2 + gapTicks() * i++, eeYou.spot) { eeYou.player?.asTarget() }
            else if (coreYou) leaps += Leap(b, n + 2 + gapTicks() * i++) { eeOf(5)?.player?.asTarget() }
            else walkOn(b, n)
        }
    }

    private fun lateForEe(b: Bot, s: Int): Boolean {
        if (s > 4 || eeArrived[s]) return false
        val ee = eeOf(s)?.takeIf { !it.byYou } ?: return false
        return botOf(ee.owner) === b && b.ghost == null
    }

    private fun before(j: Job, into: Int) = sectionOf(j.job) < into || j.timeSection < into

    private fun into(token: String) = if (token == "core") 5 else token.removePrefix("ee").toIntOrNull()

    private fun earlyEnterBots(phase: GoldorPhase) {
        val s = phase.section
        // Each bot to its earliest early enter only (the mage's EE2 before its core); different bots go at once (the core
        // bot doesn't wait for the EE3 bot to get to its spot).
        val sent = HashSet<Bot>()
        // The section in progress too: an early enterer that didn't make it before its section started still goes and waits.
        for (into in s..5) {
            if (into == s && (into > 4 || eeArrived[into])) continue
            val ee = eeOf(into) ?: continue
            if (ee.byYou) continue
            val b = botOf(ee.owner)?.takeIf { it !in sent } ?: continue
            sent += b
            // A ghost, or a bot playing your run: gets there as you did.
            if (b.ghost != null || b.legs != null) continue
            if (into > s && (b.inSection >= into || busy(b) || b.hold)) continue
            // Not before its jobs in the sections before (the EE3 bot does its S2 ones first, not straight from S1); the core's
            // own S4 ones come after the leaps onto it as S4 starts.
            if (jobs.any { it.bot === b && before(it, if (into == 5) 4 else into) }) continue
            if (b.pos.distanceTo(ee.spot) < 0.5) {
                b.inSection = into; b.hold = true
                b.yaw = ee.yaw; b.pitch = ee.pitch
                arrivedOnEe(b, into, phase.n)
                continue
            }
            if (into == 5 && digCore(b, ee, phase)) continue
            // Straight there once free: by the preset's spot time if it has one, else etherwarp pace.
            if (b.to != ee.spot) go(b, ee.spot, phase.n, if (P3Sim.realMoves) eeSpotBy[into] else phase.n, "its ${ee.label} spot", ee.yaw to ee.pitch)
        }
    }

    private fun onWayToCore(b: Bot) = eeOf(5)?.let { !it.byYou && it.owner == b.clazz } == true && b.inSection < 5 && jobs.none { it.bot === b && before(it, 4) }

    // Goes in from S2, never by S3: mines straight through the core and out its door to its S4 spot.
    private fun digCore(b: Bot, ee: Ee, phase: GoldorPhase): Boolean {
        if (b.dig != null) return true
        val zone = GoldorPhase.dtZone(b.pos)
        if (!(zone == 1 || zone == 2 || (zone == -1 && b.pos.z > CORE_N))) return false
        val wall = Vec3(54.5, ground(54.5, CORE_N + 3.0, 125.0)?.takeIf { it != WALL } ?: 120.0, CORE_N + 3.0)
        val way = listOf(Vec3(54.5, 115.0, CORE_N - 1.0), Vec3(54.5, 115.0, 56.0), ee.spot)
        if (b.pos.distanceTo(wall) > 0.6) {
            // There by the preset's spot time less the mining (else a player's pace).
            val mining = ((wall.distanceTo(way[0]) + way[0].distanceTo(way[1]) + way[1].distanceTo(way[2])) / DIG).toInt()
            val due = if (!P3Sim.realMoves) phase.n else eeSpotBy[5].takeIf { it >= 0 }?.let { it - mining } ?: -1
            if (b.to != wall) go(b, wall, phase.n, due, "the core's S2 wall (mining in to ${ee.label})")
            return true
        }
        b.to = null; b.face = null
        b.dig = ArrayDeque(way)
        dbg("§e${b.name}§7 mines into the core from S2, through it and out of its door to its ${ee.label} spot")
        return true
    }

    private fun digOn(b: Bot, way: ArrayDeque<Vec3>, n: Int) {
        var left = DIG * (if (b.due in 0..n) 2.0 else 1.0)
        while (left > 1e-6 && way.isNotEmpty()) {
            val d = way.first().subtract(b.pos)
            val len = d.length()
            if (Math.hypot(d.x, d.z) > 0.01) { b.yaw = Math.toDegrees(Math.atan2(-d.x, d.z)).toFloat(); b.pitch = 10f }
            if (len <= left) { b.pos = way.removeFirst(); left -= len } else { b.pos = b.pos.add(d.scale(left / len)); left = 0.0 }
        }
        b.vy = 0.0
        var broke = false
        val level = Sim.level
        for (bx in Math.floor(b.pos.x - 0.3).toInt()..Math.floor(b.pos.x + 0.3).toInt())
            for (by in Math.floor(b.pos.y).toInt()..Math.floor(b.pos.y + 1.79).toInt())
                for (bz in Math.floor(b.pos.z - 0.3).toInt()..Math.floor(b.pos.z + 0.3).toInt()) {
                    val pos = net.minecraft.core.BlockPos(bx, by, bz)
                    val s = level.getBlockState(pos)
                    // What the Dungeonbreaker can't break it just goes through.
                    if (s.isAir || s.getDestroySpeed(level, pos) < 0 || s.`is`(net.minecraft.world.level.block.Blocks.BARRIER) ||
                        s.`is`(net.minecraft.world.level.block.Blocks.BEDROCK) || s.block is net.minecraft.world.level.block.CommandBlock) continue
                    level.levelEvent(2001, pos, net.minecraft.world.level.block.Block.getId(s))
                    Blocks.set(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState())
                    broke = true
                    // Back after the regen, as the Dungeonbreaker's are; not once the core's open (its door would come back).
                    Fight.later(Math.round(P3Sim.breakerRegen * 20).toInt(), "bot dig regen") {
                        if (level.getBlockState(pos).isAir && (Fight.phase as? GoldorPhase)?.let { it.section < 5 } == true) Blocks.set(pos, s)
                    }
                }
        if (broke) swing(b)
        if (way.isEmpty()) { b.dig = null; b.face?.let { b.yaw = it.first; b.pitch = it.second } }
    }

    private fun preleaps(phase: GoldorPhase) {
        val n = phase.n
        val into = phase.section + 1
        if (into > 5) return
        val ee = eeOf(into) ?: return
        val eeBot = if (ee.byYou) null else botOf(ee.owner)
        // Not onto the core early enterer while it mines back in (to the recore) or does its S4 jobs: once it's there.
        val open = if (ee.byYou) youArrived[into] else eeBot != null && eeArrived[into] && eeBot.dig == null && (into < 5 || eeBot.hold) &&
            n >= (if (preleapAt[into] >= 0) preleapAt[into] else 0)
        if (!open) return
        val target: () -> Target? = if (eeBot != null) ({ eeBot.asTarget() }) else ({ ee.player?.asTarget() })
        for (b in bots) {
            // The core early enterer goes from S2 through the core, never onto the next section's early enterer.
            if (b === eeBot || b.ghost != null || b.inSection >= into || busy(b) || onWayToCore(b) || ontoFor(b.clazz, into) != null) continue
            b.inSection = into
            lastLeap = maxOf(n + 1, lastLeap + if (eeBot != null) 2 else gapTicks())
            if (holdJob[into] != null && jobs.any { it.bot === b && it.job == holdJob[into] }) b.hold = true
            leaps += Leap(b, lastLeap, if (ee.byYou) ee.spot else null, target)
        }
    }

    private fun ontoFor(c: DungeonClass, into: Int) = ontoLeaps.firstOrNull { it.section + 1 == into && whoFor(it.who, into) == c }

    private fun ontoTarget(m: Roles.Move): Target? {
        val into = m.section + 1
        val t = m.args.firstOrNull() ?: return null
        val c = whoFor(t, into) ?: return null
        val stand = spotOf("S$into T$t")
        Players.playerOf(c)?.let { return if (it.position().distanceTo(stand) <= 3.0) it.asTarget() else null }
        return botOf(c)?.takeIf { it.pos.distanceTo(stand) <= 3.0 }?.asTarget()
    }

    private fun ontoLeapsTick(phase: GoldorPhase) {
        for (m in ontoLeaps) {
            val into = m.section + 1
            val b = botOf(whoFor(m.who, into))?.takeIf { it.ghost == null && it.legs == null && it.inSection < into } ?: continue
            if (leaps.any { it.bot === b } || jobs.any { it.bot === b && sectionOf(it.job) < into }) continue
            val t = ontoTarget(m) ?: continue
            b.inSection = into
            b.hold = false
            leaps += Leap(b, phase.n + 1) { ontoTarget(m) ?: t }
            dbg("§e${b.name}§7 leaps onto ${t.name} at S$into T${m.args.first()}")
        }
    }

    // Moves on once everyone it waits for has leapt on, at the latest 10 s into the section.
    private fun releaseEarlyEnterers(phase: GoldorPhase) {
        val n = phase.n
        val s = phase.section
        // You're on an early enterer once you're within 3 blocks of it (by position: a leap lands
        // you on it) while it holds on its spot; on it before it got there doesn't count.
        for (into in s..(s + 1).coerceAtMost(5)) {
            val b = eeOf(into)?.takeIf { !it.byYou }?.let { botOf(it.owner) } ?: continue
            if (!b.hold || !eeArrived[into] || released[into]) continue
            for (pl in Sim.players()) {
                val c = Players.classOf(pl)
                if (c !in youOn[into] && pl.position().distanceTo(b.pos) < 3.0) { youOn[into] += c; dbg("§a${pl.gameProfile.name} is on ${b.name}§7 (EE$into)") }
            }
            // S4 (nobody early-enters it): the bots that leapt onto the core early enterer as it started are on it too, by
            // where they landed, so it recores once all four are, not after S4.
            if (into == 5 && s == 4) for (o in bots) {
                if (o === b || o.ghost != null || o.legs != null || o.clazz in youOn[5] || o.pos.distanceTo(b.pos) >= 3.0) continue
                youOn[5] += o.clazz; dbg("§a${o.name} is on ${b.name}§7 (EE5)")
            }
        }
        for (into in s..(s + 1).coerceAtMost(5)) {
            val ee = eeOf(into)?.takeIf { !it.byYou } ?: continue
            val b = botOf(ee.owner) ?: continue
            if (released[into] || !b.hold || !eeArrived[into] || b.inSection < into) continue
            val waits = waitsFor[into]
            // You're waited for if you're one who leaps onto it (on SS you leap to the 2nd term instead).
            val players = Players.playerClasses().filter { it != b.clazz }
            val needed = if (waits == null) players else waits.mapNotNull { whoFor(it, into) }.filter { it in players }
            // In once its section's begun: leapt onto it, or in the section anyway (leapt onto someone else, walked in).
            fun there(c: DungeonClass?) = leapt(c, b, into) || into == s && inSectionNow(c, into)
            val ok = when {
                // Never without you (a safety net at 30 s); the bots get 10 s.
                into == s && n - sectionN[s] >= 600 -> true
                needed.any { !there(it) } -> { allInAt[into] = -1; false }
                // Everyone's in the section, not all through this early enterer (someone leapt wrong): a short wait, then on.
                needed.any { !leapt(it, b, into) } -> {
                    if (allInAt[into] < 0) { allInAt[into] = n; dbg("§e${b.name}§7: everyone's in S$into, not all by EE$into: moving on in ${IN_GRACE / 20.0}s") }
                    n - allInAt[into] >= IN_GRACE
                }
                into == s && n - sectionN[s] >= 200 -> true
                waits != null -> waits.all { t -> there(whoFor(t, into)) }
                // No list: everyone - every bot (busy ones too, once they're done and leapt) and you.
                else -> (into == s || preleapOpen(into, n)) &&
                    bots.all { it === b || there(it.clazz) } && players.all { there(it) }
            }
            // Everyone's on: it moves 0.3 s later (as a player reacts).
            if (!ok) { readyAt[into] = -1; continue }
            if (readyAt[into] < 0) { readyAt[into] = n; dbg("§e${b.name}§7: everyone's on EE$into${if (b.ghost == null) ", moving in ${RELEASE_DELAY / 20.0}s" else ""}") }
            // A ghost moves on when you did after the last leap onto you ([GhostPlayer]: its eeLeft).
            if (b.ghost != null) continue
            if (n - readyAt[into] < RELEASE_DELAY) continue
            released[into] = true
            dbg("§c${b.name} moves on from EE$into§7: ${waitStatus(b, into)}${if (into == s) ", ${(n - sectionN[s]) / 20.0}s into S$s" else ""}")
            // The core early enterer goes into the core (recore) and waits there: everyone leaps onto it in. With S4 jobs of
            // its own (Near Optimal's mage) those first ([recoreAfterJobs]).
            val recore = if (into == 5) eeOf(6) else null
            if (recore != null && jobs.none { it.bot === b }) toRecore(b, recore, s, n)
            else { b.hold = false; walkOn(b, n) }
        }
    }

    private fun toRecore(b: Bot, recore: Ee, s: Int, n: Int) {
        b.hold = true
        if (s >= 5) { go(b, recore.spot, n, -1, "the recore (in the core)", recore.yaw to recore.pitch); return }
        b.to = null; b.due = -1; b.face = recore.yaw to recore.pitch
        b.dig = ArrayDeque(listOf(Vec3(54.5, 115.0, 56.0), recore.spot))
        dbg("§e${b.name}§7 mines back into the core to the recore (${recore.spot.short()})")
    }

    private fun recoreAfterJobs(phase: GoldorPhase) {
        if (coreIn || phase.section < 4) return
        val b = coreBot()?.takeIf { it.ghost == null && it.legs == null && eeArrived[5] && !it.hold && it.to == null && it.dig == null } ?: return
        if (jobs.any { it.bot === b } || leaps.any { it.bot === b }) return
        val recore = eeOf(6) ?: return
        released[5] = true
        toRecore(b, recore, phase.section, phase.n)
    }

    private val allInAt = IntArray(7) { -1 }

    private fun inSectionNow(c: DungeonClass?, into: Int): Boolean {
        val p = posOf(c) ?: botOf(c)?.takeIf { it.entity != null }?.pos ?: return false
        if (into >= 5) return GoldorPhase.CORE_BOX.contains(p)
        return GoldorPhase.dtZone(p) >= into
    }

    private fun waitStatus(b: Bot, into: Int): String {
        val waits = waitsFor[into]
        val who = (waits?.mapNotNull { whoFor(it, into) } ?: bots.filter { it !== b }.map { it.clazz }) + Players.playerClasses()
        return who.distinct().filter { it != b.clazz }.joinToString(" ") { c ->
            val name = Players.playerOf(c)?.gameProfile?.name ?: Roles.label(c)
            if (leapt(c, b, into)) "§a+$name§7" else "§c-$name§7"
        } + if (waits != null) " (list: ${waits.joinToString(" ")})" else " (everyone)"
    }

    private fun dbgHolds(phase: GoldorPhase) {
        for (b in bots) {
            val ee = (1..5).firstOrNull { eeOf(it)?.owner == b.clazz }
            val state = when {
                b.ghost != null -> "§dghost§7: ${b.ghost!!.status}"
                b.hold -> "§6holding§7 (EE$ee: ${ee?.let { waitStatus(b, it) } ?: "?"})"
                b.to != null -> "moving to ${b.to!!.short()}"
                else -> "standing"
            }
            dbg("§e${b.name}§7 in S${b.inSection}: $state; next ${next(b)?.job ?: "none"}")
        }
    }

    private fun whoFor(token: String, into: Int): DungeonClass? =
        if (token.all { it.isDigit() }) "S$into T$token".let { j -> Players.playerDoing(j)?.let(Players::classOf) ?: P3Plan.doer(j)?.takeIf { !Players.isPlayerClass(it) } ?: P3Plan.roleDoerBot(j) }
        else eeOf(into(token) ?: return null)?.owner

    private fun leapt(c: DungeonClass?, onto: Bot, into: Int): Boolean = when {
        c == null || c == onto.clazz -> true
        Players.isPlayerClass(c) -> c in youOn[into]
        // A bot seen landing on it (the core early enterer in S4).
        c in youOn[into] -> true
        // Playing its legs: it leapt onto it, or its legs have no leap onto it to come.
        botOf(c)?.legs != null -> botOf(c)!!.legs!!.let { onto.clazz.name in it.leaptOnto || !it.expectsLeap(onto.clazz.name) }
        else -> botOf(c)?.let { o ->
            val g = o.ghost
            if (g != null) o.pos.distanceTo(onto.pos) < 3.0 || g.leaptOnto(onto.clazz.name, eeArrivedN[into].coerceAtLeast(0)) || !g.expectsLeap(onto.clazz.name, into)
            else o.inSection >= into && leaps.none { l -> l.bot === o }
        } ?: true
    }

    private fun preleapOpen(into: Int, n: Int) = n >= (if (preleapAt[into] >= 0) preleapAt[into] else 0)

    private fun youAtEarlyEnter(phase: GoldorPhase) {
        val into = phase.section + 1
        if (into > 4) return
        val ee = eeOf(into)?.takeIf { it.byYou } ?: return
        if (youArrived[into]) return
        val p = ee.player ?: return
        if (p.position().distanceTo(ee.spot) > 3.0) return
        youArrived[into] = true
        Sim.asPlayer(p) { Sim.note("§aAt your ${ee.label}§7: the party leaps to you.") }
    }

    private fun holding(phase: GoldorPhase): Boolean {
        if (!P3Plan.waitForYou) return false
        val ee = eeOf(phase.section + 1)?.takeIf { it.byYou && it.into <= 4 } ?: return false
        if (youArrived[ee.into]) return false
        if (!holdNoted[ee.into] && phase.stations.count { it.section == phase.section && !it.done } == 1) {
            holdNoted[ee.into] = true
            Sim.asPlayer(ee.player) { Sim.note("§7The party holds S${phase.section}'s last job until you're at your §e${ee.label}§7 spot (Wait for you, in the menu's Early Enters).") }
        }
        return true
    }

    private var coreIn = false

    private fun coreBot() = eeOf(5)?.takeIf { !it.byYou }?.let { botOf(it.owner) }

    private fun core(phase: GoldorPhase) {
        val n = phase.n
        coreIn = false
        val cb = coreBot()
        if (cb != null && eeArrived[5] && !released[5] && (cb.hold || cb.ghost != null)) { leapOntoCoreEe(cb, n); return }
        if (cb?.ghost != null) { if (recoredN >= 0) leapIntoCore(phase); return }
        // Not on its spot yet (straight in onto it), or already in (on the recore): in now; walking in, or doing its S4 jobs
        // first: once it's there.
        if (cb == null || !eeArrived[5] || recored(cb)) leapIntoCore(phase)
    }

    private fun leapOntoCoreEe(cb: Bot, n: Int) {
        coreEeLeaps = true
        var i = 0
        for (b in bots) {
            if (b === cb || b.ghost != null) continue
            b.hold = false
            if (b.inSection < 5) { b.inSection = 5; leaps += Leap(b, n + 2 + gapTicks() * i++) { cb.asTarget() } }
        }
        dbg("core open: everyone leaps onto §e${cb.name}§7 by the core first, then it recores")
    }

    // 20 s on, in anyway.
    private fun intoCoreWhenRecored(phase: GoldorPhase) {
        if (coreIn || phase.section < 5) return
        val cb = coreBot() ?: return
        if (cb.ghost != null) { if (recoredN >= 0 || phase.n - sectionN[5] >= 400) leapIntoCore(phase); return }
        if (released[5] && recored(cb)) {
            if (recoredN < 0) { recoredN = phase.n; GhostCapture.event("recore", cb.clazz.name) }
            leapIntoCore(phase)
        }
    }

    private fun recored(cb: Bot) = cb.hold && cb.to == null && cb.dig == null

    private fun leapIntoCore(phase: GoldorPhase) {
        coreIn = true
        val n = phase.n
        dbg("everyone leaps into the core")
        val ee = eeOf(5)
        val onto: (() -> Target?)? = when {
            ee == null -> null
            ee.byYou -> ee.player?.takeIf { GoldorPhase.CORE_BOX.inflate(4.0).contains(it.position()) }?.let { p -> { p.asTarget() } }
            else -> botOf(ee.owner)?.let { b -> { b.asTarget() } }
        }
        bots.forEachIndexed { i, b ->
            if (b.ghost != null) return@forEachIndexed
            b.hold = false
            b.inSection = 5
            val spot = CORE_SPOT.add((i - 1.5) * 1.5, 0.0, 2.0 + Random.nextDouble())
            if (onto != null && botOf(ee?.owner) !== b) leaps += Leap(b, n + 1 + i * 2) { onto() }
            val gen = generation
            Fight.later(if (onto != null) 12 + i * 2 else 0, "bots into core") { if (gen == generation) go(b, spot, 0, -1, "the core") }
        }
    }

    private fun gapTicks() = (P3Plan.leapGap * 20).toInt().coerceAtLeast(1)

    private fun next(b: Bot, of: (Job) -> Boolean = { true }) = jobs.filter { it.bot === b && of(it) }.minWithOrNull(compareBy<Job> { it.timeSection }.thenBy { it.sec })

    private fun busy(b: Bot) = jobs.any { it.bot === b && it.at >= 0 }

    private fun walkOn(b: Bot, n: Int) {
        if (b.ghost != null || b.hold) return
        // Late for its early enter: only to a job from before that keeps it from going there (then earlyEnterBots sends it).
        val j = (if (lateForEe(b, planned)) next(b) { before(it, planned) } else next(b)) ?: return
        // A gate it can throw at from here: it stays.
        if (j.job.startsWith("gate") && inReach(b, j.job)) return
        if (j.at >= 0 || sectionOf(j.job) <= b.inSection) go(b, spotOf(j.job), n, j.at, "${j.job}${if (j.at < 0) " (its section not started)" else ""}", presetStand(j.job)?.let { it.yaw to it.pitch }, lead = leadOf(j.job))
    }

    // Players reach a terminal a median 46 ticks before its line (p25 35); levers and devices 2-4 ticks.
    private fun leadOf(job: String) = if (job.length == 5 && job.startsWith("S") && job[3] == 'T') TERMINAL_LEAD else 2
    private const val TERMINAL_LEAD = 40
    private const val MIN_LEAD = 12

    // A gate counts within 10 blocks of its wall (a Superboom's throw).
    private fun inReach(b: Bot, job: String): Boolean {
        val g = job.removePrefix("gate ").toIntOrNull()
        return if (g != null) GoldorPhase.GATE_BOXES.getOrNull(g)?.let { it.distanceToSqr(b.pos) <= 100.0 } ?: false
        else b.pos.distanceTo(spotOf(job)) <= 2.5
    }

    private fun sectionOf(job: String) = job.removePrefix("gate ").toIntOrNull() ?: job.substring(1, 2).toInt()

    private fun spotOf(job: String): Vec3 = presetStand(job)?.let { Vec3(it.x, it.y, it.z) } ?: STANDS[job] ?: job.removePrefix("gate ").toIntOrNull()?.let { GATES.getOrNull(it) } ?: CORE_SPOT

    private fun presetStand(job: String): Spots.Spot? = P3Plan.preset().defaults["stand/$job"]

    // P3's floors are islands over lava crossed with jumps and boosts; blinks stand in for those, as most job spots have
    // no walking path in the sim. A blink every 8 ticks, 4 when late, 2 (Hyperion's limit) once due.
    private fun move(b: Bot, n: Int) {
        b.dig?.let { way -> digOn(b, way, n); place(b); return }
        val to = b.to
        if (to != null && n >= b.goAt && follow(b, to, n)) { place(b); return }
        if (to != null && n >= b.goAt) {
            val d = to.subtract(b.pos)
            val len = d.length()
            val flat = Math.hypot(d.x, d.z)
            if (flat > 0.01) { b.yaw = Math.toDegrees(Math.atan2(-d.x, d.z)).toFloat(); b.pitch = 0f }
            val late = b.due >= 0 && (b.due <= n || len / (b.due - n) > WALK * 1.15)
            if (len <= WALK && Math.abs(d.y) <= 1.25) arrive(b, to)
            else {
                // The walk this tick: where it'd stand (null: it can't - a wall, or no floor it should drop to).
                val step = if (flat > 0.01) d.multiply(1.0, 0.0, 1.0).scale(minOf(WALK, flat) / flat) else Vec3.ZERO
                val next = b.pos.add(step)
                val g = ground(next.x, next.z, b.pos.y)
                // Not: into a wall, under somewhere higher, off a drop it would have to climb back, or nowhere nearer.
                val walkable = g != null && !(to.y - b.pos.y > 1.25 && flat < 2.0) && !(g < b.pos.y - 4 && to.y > g + 3) &&
                    (flat > 0.01 || g < b.pos.y - 0.01)
                when {
                    (late || !walkable) && n >= b.blinkReady -> blink(b, to, n, if (b.due in 0..n) 2 else if (late) 4 else 8)
                    walkable -> fall(b, next.x, next.z, g!!)
                    else -> ground(b.pos.x, b.pos.z, b.pos.y)?.let { fall(b, b.pos.x, b.pos.z, it) }
                }
            }
        } else if (to == null && !b.hold) {
            // Standing in the air (leapt onto someone mid-jump): it drops, as anyone does.
            ground(b.pos.x, b.pos.z, b.pos.y)?.takeIf { it < b.pos.y - 0.01 }?.let { fall(b, b.pos.x, b.pos.z, it) }
        }
        place(b)
    }

    private const val HURRY = 4.0
    private val ROUTE_ITEMS = setOf("STARRED_BONZO_STAFF", "BONZO_STAFF", "JERRY_STAFF", "SUPERBOOM_TNT", "HYPERION", "ASPECT_OF_THE_VOID", "ENDER_PEARL")

    private fun follow(b: Bot, to: Vec3, n: Int): Boolean {
        if (!P3Sim.realMoves) return false
        if (b.routeTo != to) {
            b.routeTo = to; b.routeT = 0.0
            val r = Routes.find(b.pos, to, ::closed)
            b.route = r
            if (r == null) dbg("§e${b.name}§7: no real route to ${to.short()}, walking")
            else dbg("§e${b.name}§7: route ${"%.1f".format(r.ticks / 20)}s at a player's pace" +
                if (b.due >= 0) ", ${"%.1f".format((b.due - b.lead - n) / 20.0)}s to be there" else "")
        }
        val r = b.route ?: return false
        b.routeT += pace(b, r.ticks - b.routeT, n)
        if (b.routeT >= r.ticks) { arrive(b, to); return true }
        val p = r.pos(b.routeT)
        val i = r.frameAt(b.routeT)
        // Looking where the player looked there (turning at most 40° a tick), else the way it goes.
        val ry = r.yaw[i]
        if (!ry.isNaN()) {
            b.yaw += net.minecraft.util.Mth.wrapDegrees(ry - b.yaw).coerceIn(-40f, 40f)
            b.pitch += (r.pitch[i] - b.pitch).coerceIn(-30f, 30f)
        } else if (Math.hypot(p.x - b.pos.x, p.z - b.pos.z) > 0.05) b.yaw = Math.toDegrees(Math.atan2(-(p.x - b.pos.x), p.z - b.pos.z)).toFloat()
        // The item the player had out; a boost (rising a block or more in a tick) starts with its click.
        val rise = p.y - b.pos.y
        r.held[i]?.takeIf { it in ROUTE_ITEMS }?.let { h ->
            b.routeHeld = h; b.routeHeldUntil = n + 8
            if (rise > 1.0 && b.vy <= 0.5 && h != "HYPERION") swing(b)
        }
        b.vy = rise
        b.pos = p
        return true
    }

    private fun pace(b: Bot, left: Double, n: Int): Double {
        if (b.due < 0 || left <= 0) return 1.0
        val min = minOf(b.lead, MIN_LEAD)
        if (n + left <= b.due - min) return 1.0
        val by = b.due - min - n
        return if (by <= 0) HURRY else (left / by).coerceIn(1.0, HURRY)
    }

    private fun closed(id: Int): Boolean {
        // The lead-in: every gate, door and the core still shut.
        if (leadIn) return true
        val ph = curPhase ?: return false
        return when (id) {
            in 1..3 -> !ph.gateIsDown(id)
            Routes.CORE_DOOR -> ph.section < 5
            else -> ph.section <= id - 4
        }
    }

    private fun fall(b: Bot, x: Double, z: Double, g: Double) {
        if (g >= b.pos.y - 0.01) { b.pos = Vec3(x, g, z); b.vy = 0.0; return }
        b.vy = (b.vy - 0.08) * 0.98
        b.pos = Vec3(x, maxOf(g, b.pos.y + b.vy), z)
        if (b.pos.y <= g) b.vy = 0.0
    }

    private fun arrive(b: Bot, to: Vec3) {
        b.pos = to; b.to = null; b.vy = 0.0; b.route = null; b.routeTo = null
        b.face?.let { b.yaw = it.first; b.pitch = it.second }
    }

    private fun blink(b: Bot, to: Vec3, n: Int, gap: Int) {
        b.blinkReady = n + gap
        b.blinkAt = n
        b.vy = 0.0
        val d = to.subtract(b.pos)
        if (d.length() <= BLINK) { arrive(b, to); return }
        val q = b.pos.add(d.normalize().scale(BLINK))
        val g = ground(q.x, q.z, q.y)
        b.pos = if (g != null && g >= q.y - 3) Vec3(q.x, g, q.z) else q
    }

    // Steps up 1.25 (a jump), needs 1.8 of room, under any part of its 0.6-wide feet (terminal spots are on stair edges).
    private fun ground(x: Double, z: Double, y: Double): Double? {
        var best: Double? = null
        for (cx in setOf(Math.floor(x - 0.29).toInt(), Math.floor(x + 0.29).toInt()))
            for (cz in setOf(Math.floor(z - 0.29).toInt(), Math.floor(z + 0.29).toInt())) {
                val g = column(cx, cz, y)
                if (g == WALL) return null
                if (g != null && (best == null || g > best)) best = g
            }
        return best
    }

    private const val WALL = Double.MAX_VALUE

    private fun column(bx: Int, bz: Int, y: Double): Double? {
        val level = Sim.level
        var cy = Math.floor(y + 1.25).toInt()
        val bottom = cy - 40
        while (cy > bottom) {
            val pos = net.minecraft.core.BlockPos(bx, cy, bz)
            val state = level.getBlockState(pos)
            // Nobody walks into the lava under P3's floors: it's a blink across.
            if (state.fluidState.`is`(net.minecraft.tags.FluidTags.LAVA)) return WALL
            val shape = state.getCollisionShape(level, pos)
            if (!shape.isEmpty) {
                val top = cy + shape.max(net.minecraft.core.Direction.Axis.Y)
                if (top > y + 1.25) return WALL
                for (hy in Math.floor(top + 0.01).toInt()..Math.floor(top + 1.79).toInt()) {
                    if (hy == cy) continue
                    val hp = net.minecraft.core.BlockPos(bx, hy, bz)
                    val hs = level.getBlockState(hp).getCollisionShape(level, hp)
                    if (!hs.isEmpty && hy + hs.min(net.minecraft.core.Direction.Axis.Y) < top + 1.8) return WALL
                }
                return top
            }
            cy--
        }
        return null
    }

    private fun leapTo(b: Bot, to: Target, n: Int) {
        val at = to.pos
        b.pos = at; b.to = null; b.vy = 0.0; b.leaptAt = n; b.route = null; b.routeTo = null
        to.yaw?.let { b.yaw = it }
        Sim.sound(net.minecraft.sounds.SoundEvents.ENDERMAN_TELEPORT, 1f, 1f, at)
        // Most teammates' leaps are announced, usually 1 tick after the tp.
        val name = to.name ?: return
        // On you: what an early enterer (you, recording) waits for.
        if (name == Sim.hostName) GhostCapture.event("landed", b.clazz.name)
        val gen = generation
        Fight.later(1, "leap announce") { if (gen == generation) Sim.chat(partyLine(b, "Leaped to $name!")) }
    }

    // The bots are MVP+, as the leap lines colour them.
    fun partyLine(b: Bot, text: String) = "§9Party §8> §b[MVP§c+§b] ${b.name}§f: $text"

    private fun swing(b: Bot) { b.entity?.let { it.swing(net.minecraft.world.InteractionHand.MAIN_HAND, it.mainHandItem.interactAnimation, false) } }

    // Measured: the Dungeonbreaker is the rest slot (37-67% of P3 by class); the Infinileap comes out a median 8-19 ticks
    // before a leap.
    private fun hold(b: Bot, n: Int) {
        val key = when {
            leaps.any { it.bot === b && it.at - n in 0..10 } || n - b.leaptAt < 20 -> "leap"
            n < b.routeHeldUntil -> b.routeHeld ?: "breaker"
            n - b.blinkAt < 15 -> "hyperion"
            else -> "breaker"
        }
        setHeld(b, key)
    }

    private fun setHeld(b: Bot, key: String) {
        val e = b.entity ?: return
        if (b.heldKey == key) return
        b.heldKey = key
        // The bots' keys, or a ghost's: what you held (the sim item's id).
        e.setItemSlot(EquipmentSlot.MAINHAND, when (key) {
            "leap", "INFINITE_SPIRIT_LEAP" -> SimItems.LEAP
            "hyperion", "HYPERION" -> SimItems.HYPERION
            "terminator", "TERMINATOR" -> SimItems.TERMINATOR
            "SUPERBOOM_TNT" -> SimItems.SUPERBOOM
            "ASPECT_OF_THE_VOID" -> SimItems.AOTV
            "STARRED_BONZO_STAFF", "BONZO_STAFF" -> SimItems.BONZO
            "JERRY_STAFF" -> SimItems.JERRY
            "ITEM_SPIRIT_BOW" -> SimItems.SPIRIT_BOW
            "MOSQUITO_BOW" -> SimItems.MOSQUITO
            "ENDER_PEARL" -> SimItems.PEARLS
            "WITHER_CLOAK" -> SimItems.CLOAK
            "PET_ROD" -> SimItems.PET_ROD
            else -> SimItems.DUNGEONBREAKER
        })
    }

    // Measured from recorded runs.
    private fun restingItem(c: DungeonClass): String = when {
        c == DungeonClass.HEALER -> "breaker"
        c == DungeonClass.ARCHER && Fight.phase !is P4Necron -> "terminator"
        else -> "hyperion"
    }

    fun standAt(spots: List<Vec3>) {
        clear()
        if (!botsOn) return
        bots().forEachIndexed { i, b -> spawn(b, spots[i % spots.size]); place(b) }
    }

    // Measured 10 s in: on the floor at y 64 around (45-62, 104-120). From P3 they drop in from the core over ~3 s.
    fun startP4(fromP3: Boolean) {
        if (!botsOn) return
        leaps.clear(); jobs.clear(); bots.forEach { it.ghost = null }
        val gen = generation
        bots().forEachIndexed { i, b ->
            val spot = P4_SPOTS.getValue(b.clazz)
            val land = {
                if (gen == generation) {
                    if (b.entity == null || b.entity!!.isRemoved) spawn(b, spot)
                    b.pos = spot; b.to = null; b.hold = false; b.yaw = 180f; b.pitch = 0f
                    b.heldKey = ""; setHeld(b, restingItem(b.clazz))
                    place(b)
                }
            }
            if (fromP3 && b.entity?.isRemoved == false) Fight.later(40 + 6 * i, "bot into P4") { land() } else land()
        }
    }

    private val P4_SPOTS = mapOf(
        DungeonClass.MAGE to Vec3(54.5, 64.0, 101.5), DungeonClass.HEALER to Vec3(59.5, 64.0, 111.5),
        DungeonClass.BERSERK to Vec3(50.5, 64.0, 110.5), DungeonClass.ARCHER to Vec3(47.5, 64.0, 107.5),
        DungeonClass.TANK to Vec3(61.5, 64.0, 117.5),
    )

    private fun spawn(b: Bot, at: Vec3) {
        val m = Mannequin(EntityTypes.MANNEQUIN, Sim.level)
        m.setComponent(DataComponents.PROFILE, ResolvableProfile.createResolved(profile(b)))
        m.setCustomName(Component.literal("§a${b.name}"))
        m.isCustomNameVisible = true
        m.isPermanentlyInvulnerable = true
        m.setNoGravity(true)
        dress(m, b.clazz)
        hideDescription(m)
        b.pos = at
        m.snapTo(at.x, at.y, at.z, 0f, 0f)
        b.entity = Sim.spawn(m)
        b.heldKey = ""
        setHeld(b, if (Fight.phase is GoldorPhase || Fight.phase is StormEnd) "breaker" else restingItem(b.clazz))
    }

    // Measured from recorded runs: each class wears one set seen on that class.
    private fun dress(m: Mannequin, c: DungeonClass) {
        m.setItemSlot(EquipmentSlot.HEAD, if (c == DungeonClass.BERSERK) Masks.BONZO_MASK else Masks.SPIRIT_MASK)
        val (chest, legs, boots) = when (c) {
            DungeonClass.HEALER -> Triple(0x1793c4, 0x17a8c4, 0x8969c8)
            DungeonClass.MAGE -> Triple(0x1793c4, 0x17a8c4, 0x1cd4e4)
            DungeonClass.TANK -> Triple(-1, 0x5d2fb9, 0x8969c8)
            DungeonClass.ARCHER -> Triple(0xe7413c, 0xe75c3c, 0x8969c8)
            else -> Triple(0x3e05af, 0x5d23d1, 0x7c44ec)
        }
        fun dyed(item: net.minecraft.world.item.Item, rgb: Int) =
            if (rgb < 0) ItemStack(Items.CHAINMAIL_CHESTPLATE) else ItemStack(item).also { it.set(DataComponents.DYED_COLOR, net.minecraft.world.item.component.DyedItemColor(rgb)) }
        m.setItemSlot(EquipmentSlot.CHEST, dyed(Items.LEATHER_CHESTPLATE, chest))
        m.setItemSlot(EquipmentSlot.LEGS, dyed(Items.LEATHER_LEGGINGS, legs))
        m.setItemSlot(EquipmentSlot.FEET, dyed(Items.LEATHER_BOOTS, boots))
    }

    fun profile(b: Bot) = GameProfile(UUID.nameUUIDFromBytes("p3sim:${b.name}".toByteArray()), b.name)

    private val hideMethod by lazy { Mannequin::class.java.getDeclaredMethod("setHideDescription", Boolean::class.javaPrimitiveType).apply { isAccessible = true } }
    private fun hideDescription(m: Mannequin) { runCatching { hideMethod.invoke(m, true) } }

    private fun place(b: Bot) {
        val e = b.entity ?: return
        e.snapTo(b.pos.x, b.pos.y, b.pos.z, b.yaw, b.pitch)
        e.yHeadRot = b.yaw; e.yBodyRot = b.yaw
    }

    private fun startPos(from: Int): Vec3 = when (from) {
        1 -> STANDS.getValue("S1 SS").add(Random.nextDouble(-1.5, 0.0), 0.0, Random.nextDouble(-1.5, 1.5))
        2 -> GoldorPhase.GATE_CENTRES[1].add(Random.nextDouble(-2.0, 2.0), -3.0, 3.0)
        3 -> GoldorPhase.GATE_CENTRES[2].add(-3.0, -3.0, Random.nextDouble(-2.0, 2.0))
        else -> STRIP.add(Random.nextDouble(-4.0, 4.0), 0.0, 0.0)
    }

    // The most central spot players stood on when the job's line came (ADR runs). Levers: the most-used floor spot
    // within 4 of the lever.
    val STANDS: Map<String, Vec3> = mapOf(
        "S1 T1" to Vec3(110.56, 113.0, 75.07), "S1 T2" to Vec3(108.91, 119.0, 79.53), "S1 T3" to Vec3(92.45, 112.0, 92.74), "S1 T4" to Vec3(92.99, 122.0, 100.87),
        "S1 east lever" to Vec3(106.74, 122.0, 111.7), "S1 west lever" to Vec3(94.46, 122.0, 111.43), "S1 SS" to Vec3(108.3, 120.0, 94.0),
        "S2 T1" to Vec3(69.69, 109.0, 122.4), "S2 T2" to Vec3(59.57, 120.0, 125.24), "S2 T3" to Vec3(45.86, 109.0, 122.43), "S2 T4" to Vec3(39.5, 109.0, 140.53), "S2 T5" to Vec3(39.69, 124.0, 125.53),
        "S2 low lever" to Vec3(27.33, 124.0, 127.68), "S2 high lever" to Vec3(23.3, 132.0, 138.47), "S2 Lights" to Vec3(60.6, 132.0, 139.0),
        "S3 T1" to Vec3(0.89, 109.0, 112.44), "S3 T2" to Vec3(1.0, 119.0, 93.6), "S3 T3" to Vec3(18.7, 121.5, 91.3), "S3 T4" to Vec3(0.45, 109.0, 78.24),
        "S3 west lever" to Vec3(2.44, 122.0, 55.68), "S3 east lever" to Vec3(14.67, 122.0, 55.44), "S3 Arrows" to Vec3(1.40, 120.0, 77.39),
        "S4 T1" to Vec3(41.12, 109.0, 32.96), "S4 T2" to Vec3(43.96, 121.0, 31.14), "S4 T3" to Vec3(66.85, 109.0, 32.04), "S4 T4" to Vec3(72.78, 115.0, 45.45),
        "S4 low lever" to Vec3(83.48, 120.0625, 35.81), "S4 high lever" to Vec3(85.15, 126.0, 44.7), "S4 Target" to Vec3(63.5, 127.0, 35.5),
    )
    val GATES = arrayOf(Vec3.ZERO, Vec3(95.8, 123.9, 121.0), Vec3(19.3, 123.6, 127.9), Vec3(12.4, 116.8, 52.7))
    val STRIP = Vec3(54.6, 115.0, 51.5)
    val CORE_SPOT = Vec3(54.5, 115.0, 58.0)
    private val CORE_EE get() = eeOf(5)?.spot ?: STRIP
}
