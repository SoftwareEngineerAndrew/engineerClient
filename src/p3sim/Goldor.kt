package com.engineerclient.p3sim

import com.engineerclient.practice.SimonSaysDevice
import net.minecraft.ChatFormatting
import net.minecraft.core.*
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.*
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.*
import net.minecraft.world.effect.*
import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.entity.monster.Giant
import net.minecraft.world.item.*
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.Blocks as B
import net.minecraft.world.level.block.state.properties.AttachFace
import net.minecraft.world.phys.*
import kotlin.collections.ArrayDeque
import kotlin.random.Random

class GoldorPhase(val from: Int, val arrived: Boolean = false) : Fight.Phase("P3") {
    override val restart get() = when (from) { 2 -> Fight.Start.S2; 3 -> Fight.Start.S3; 4 -> Fight.Start.S4; 5 -> Fight.Start.CORE; else -> Fight.Start.P3 }
    val stations = Station.all(); val practice = Practice.section == from && from in 1..4; var section = 1; private set; val n get() = t + nOffset; private var nOffset = 0
    private val sectionStart = IntArray(6); private val sectionEnd = IntArray(6) { -1 }; private val gateDown = BooleanArray(5); private val gateAt = IntArray(5) { -1 }
    private val doorOpen = BooleanArray(5); private val autoGateAt = IntArray(5) { -1 }; private var coreAt = -1; private var everyoneInAt = -1; private var deadAt = -1; private var frenzyHits by perPlayer { 0 }
    private var arrivedAt = -1; private var necronAt = -1; private var p3endAt = -1; private var handOff = false; private var deaths = 0; private var dtEarly = false
    private val lines = ArrayDeque<String>(); private var lastLine = -1000; private var forgiveAt = -1; private val tauntAt = HashMap<Int, String>(); private var lastTaunt: String? = null
    private val goldorReached = BooleanArray(6); private fun goldorSeg() = Goldor.segment(goldor.s) + 1; val devices = Devices(this); private val arenaReplay = ArenaFixes.replay(); val goldor = Goldor()
    fun station(section: Int, label: String) = stations.first { it.section == section && it.label == label }; fun count(section: Int) = stations.count { it.section == section && it.done }
    private var holding = false; val isHolding get() = holding; private var holdFor = 0; private var held = false

    override fun start() {
        holdFor = if (practice) Practice.holdTicks else 0
        if (holdFor > 0) { holding = true; held = true; Sim.player?.let { p -> val s = Practice.startSpot(); Sim.tp(p, s.x, s.y, s.z, s.yaw, s.pitch); SimItems.giveHotbar(p, p3 = true); Practice.holdStartItem(p) }; Practice.hold(holdFor); return }; begin()
    }
    private fun begin() {
        stations.forEach { it.spawnStands() }; devices.start(); Stats.reset(from, practice)
        val startN = when (from) { 2 -> 252; 3 -> 433; 4 -> 629; 5 -> 797; else -> 0 }; nOffset = startN - t; arenaReplay?.begin(startN)
        for (s in 1 until from.coerceAtMost(5)) { stations.filter { it.section == s }.forEach(::doneAlready); gateDown[s] = true; doorOpen[s] = true; sectionEnd[s] = startN; if (s <= 3) { if (!practice) Blocks.finish("gate${s}${s + 1}"); Blocks.finish("door$s", exclude = if (practice) gateBlocks(s) else emptySet()) } }
        if (from >= 2) Blocks.finish("p3start")
        if (practice) { val jobs = Practice.practiceJobs(); for (s in from..Practice.lastSection().coerceIn(from, 4)) { stations.filter { it.section == s && it.id !in jobs }.forEach(::doneAlready); if (s <= 3 && "gate $s" !in jobs) gateDown[s] = true } }
        section = from.coerceAtMost(5); sectionStart[section] = startN; goldor.spawn(startN, bar = !(from == 1 && arrived)); Party.startP3(this); GhostCapture.start(this)
        Sim.forEachPlayer { p ->
            if (!arrived) { if (!held || !Sim.isHost(p)) { val s = if (practice && Sim.isHost(p)) Practice.startSpot() else Spots.p3Start(from); Sim.tp(p, s.x, s.y, s.z, s.yaw, s.pitch); SimItems.giveHotbar(p, p3 = true); if (practice && Sim.isHost(p)) Practice.holdStartItem(p) } }
            else { val inv = p.inventory; val hype = (0..8).firstOrNull { SimItems.idOf(inv.getItem(it)) == "HYPERION" }; val boom = (9 until inv.containerSize).firstOrNull { SimItems.idOf(inv.getItem(it)) == "SUPERBOOM_TNT" }; if (hype != null && boom != null) { val h = inv.getItem(hype); inv.setItem(hype, inv.getItem(boom)); inv.setItem(boom, h); p.inventoryMenu.broadcastChanges() } }
        }
        if (from == 1 && arrived) nOffset = -(LEAD_IN - 1)
        if (from == 1) {
            val opening = { if (arrived) BossBar.show("§c§lGoldor", 1f); say("Who dares trespass into my domain?"); lines += listOf("Little ants, plotting and scheming, thinking they are invincible...", "I won't let you break the factory core, I gave my life to my Master.", "No one matches me in close quarters."); repeat(Random.nextInt(100).let { if (it < 2) 0 else if (it < 43) 1 else if (it < 93) 2 else 3 }) { tauntAt[20 + Random.nextInt(220)] = taunt() }; Blocks.play("p3start") }
            if (arrived) Fight.later(LEAD_IN, "who dares") { if (Fight.phase === this) opening() } else opening()
        } else if (from == 5) { PartyClient.send("termStart", 5); openCore() } else { PartyClient.send("termStart", from); maybeTaunt(); if (!practice) Sim.note("Starting at §fS$from§7 (n = $startN, the median fast run's).") }
        if (practice) { Practice.begin(from, t); if (count(from) >= Station.total(from)) sectionDone(from) }
    }
    private fun doneAlready(st: Station) { st.done = true; st.doneBy = "-"; st.refreshStands(); if (st.kind == Station.Kind.DEVICE) devices.shownDone(st.label); st.lever?.let { l -> Blocks.get(l)?.takeIf { it.hasProperty(LeverBlock.POWERED) }?.let { Blocks.set(l, it.setValue(LeverBlock.POWERED, true)) } } }
    override fun stop() { GhostCapture.stopped(this); Terminals.closeAll(); devices.stop(); val g = goldor; if (necronAt >= 0) Fight.later(P4Necron.GONE + 1, "goldor body") { g.remove() } else g.remove() }
    override fun tick() {
        if (holding) { if (t < holdFor) { Practice.holdTick(t, holdFor); return }; holding = false; begin() }
        val n = n; if (n == -1) goldor.tick(this); if (n < 0) return; devices.tick(); Sim.forEachPlayer(::innerChamber)
        tauntAt.remove(n)?.let { if (section <= 4) say(it) }; dialogue(); if (n % 20 == Fight.refreshPhase) stations.forEach { if (it.kind != Station.Kind.LEVER) it.refreshStands() }
        for (s in 1..3) if (autoGateAt[s] in 0..n && !gateDown[s]) blowGate(s, null)
        if (section <= 4) { if (n % 60 == 58) dtEarly = Random.nextInt(98) < 26; if ((n % 60 == 58 && dtEarly) || (n % 60 == 59 && !dtEarly)) Sim.forEachPlayer(::deathTick) }
        goldor.tick(this); if (n > 0 && n % 20 == 0) BossBar.resend(); if (section in 1..4 && goldorSeg() == section && !(section == 4 && goldor.firstLap)) goldorReached[section] = true
        arenaReplay?.tick(n); if (section == 5) coreTick(); Party.tickP3(this); if (practice) Practice.tick(this); GhostCapture.tick(this); if (handOff) { handOff = false; handDialogueOver(); Fight.begin(P4Necron(fromP3 = true)) }
    }
    private var lastIn: Vec3? by perPlayer { null }; private var innerAt by perPlayer { -100 }
    private fun innerChamber(p: ServerPlayer) { val was = lastIn; val now = p.position(); lastIn = now; if (section < 4 || everyoneInAt >= 0 || goldor.flying || was == null || !CORE_BOX.contains(was) || CORE_BOX.contains(now)) return; Sim.tp(p, 54.5, 115.0, 58.3); lastIn = Vec3(54.5, 115.0, 58.3); if (n - innerAt < 20) return; innerAt = n; Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 8f, 0f, lastIn, SoundSource.HOSTILE); Sim.chat("§cA mystical force prevents you from leaving the inner chamber!") }
    private fun say(line: String) { if (lines.isEmpty() && n >= lastLine + 62) speak(line) else lines += line }; private fun gsay(line: String, stand: Boolean = true) = Sim.boss("Goldor", line, goldor.position, stand)
    private fun speak(line: String) { gsay(line); lastLine = n; if (line == "....") forgiveAt = n + FORGIVE_AFTER }
    private fun dialogue() { if (lines.isNotEmpty() && n >= lastLine + 62) speak(lines.removeFirst()); if (forgiveAt in 0..n) { forgiveAt = -1; gsay("Necron, forgive me."); Fight.later(12, "goldor rearm") { goldor.reArmour() } } }
    private fun handDialogueOver() {
        var at = lastLine; for (line in lines) { at = maxOf(at + 62, n); Fight.later(at - n, "goldor line") { gsay(line) }; if (line == "....") forgiveAt = at + FORGIVE_AFTER }; lines.clear()
        if (forgiveAt >= 0) { val dt = forgiveAt - n; forgiveAt = -1; Fight.later(dt, "goldor forgive") { gsay("Necron, forgive me."); Fight.later(12, "goldor rearm") { goldor.reArmour() } } }
    }
    private fun taunt() = TAUNT_POOL.filter { it != lastTaunt }.random().also { lastTaunt = it }; private fun maybeTaunt() { if (section in 2..4 && Random.nextDouble() < 0.13) tauntAt[n + 20 + Random.nextInt(180)] = taunt() }

    fun complete(st: Station, by: String, twice: Boolean = false) {
        if (st.done || holding) return; val inProgress = st.section == section; if (!inProgress && !(st.kind == Station.Kind.DEVICE && st.section > section)) return; st.done = true; st.doneBy = by; st.doneAt = n
        val what = when (st.kind) { Station.Kind.TERMINAL -> "activated a terminal!"; Station.Kind.LEVER -> "activated a lever!"; Station.Kind.DEVICE -> "completed a device!" }
        val shown = section.coerceAtMost(4); val line = "§b$by§r§a $what (§r§c${count(shown)}§r§a/${Station.total(shown)})"
        if (st.kind == Station.Kind.TERMINAL) Terminals.closeFor(st, except = Sim.players().firstOrNull { it.gameProfile.name == by })
        if (Sim.isPlayerName(by)) Stats.done(by); if (by == Sim.hostName) GhostCapture.event("done", st.id)
        Sim.everyone { val sub = line.replace("§r", ""); repeat(if (twice) 2 else 1) { Sim.alert(line, sub, styled = true) }; if (inProgress && count(section) >= Station.total(section)) sectionDone(section) }
    }
    private fun sectionDone(s: Int): Unit = Sim.everyone {
        sectionEnd[s] = n; if (s == 4) return@everyone openCore(); if (gateDown[s]) return@everyone openDoor(s)
        if (!practice) Sim.alert("§aThe gate will open in 5 seconds!") else Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f, source = SoundSource.BLOCKS); if (practice) return@everyone; autoGateAt[s] = n + 100
        Fight.later(1, "door top") { if (Fight.phase === this && !doorOpen[s]) Blocks.anim("door$s")?.frames?.forEach { f -> if (f.dt == 0 && f.pos.y >= 118) Blocks.get(f.pos)?.block?.let { b -> if (b == B.IRON_BLOCK || b is StairBlock) Blocks.set(f.pos, f.state) } } }
    }
    private fun openDoor(s: Int): Unit = Sim.everyone {
        if (doorOpen[s]) return@everyone; doorOpen[s] = true; if (!practice || s < Practice.lastSection()) { Blocks.play("door$s", exclude = if (!practice || s > 3) emptySet() else gateBlocks(s), delay = 1); if (s == 1) Blocks.play("ss_s1done", delay = 1) }
        say(SECTION_LINES.random()); section = s + 1; sectionStart[section] = n; if (section in 2..4 && !goldor.firstLap && goldorSeg() > section) goldorReached[section] = true
        maybeTaunt(); Stats.section(s, sectionEnd[s].coerceAtLeast(gateAt[s]) - sectionStart[s]); goldor.sectionEnded(s, n); if (count(section) >= Station.total(section)) sectionDone(section)
    }
    private fun gateBlocks(s: Int): Set<BlockPos> = (Blocks.anim("gate$s${s + 1}")?.frames?.map { it.pos }.orEmpty() + BlockPos.betweenClosedStream(GATE_BOXES[s].inflate(0.5)).map { it.immutable() }.toList()).toSet()
    fun blowGate(s: Int, by: String?): Boolean = Sim.everyone {
        if (s !in 1..3 || gateDown[s] || holding || (by != null && section < s)) return@everyone false; gateDown[s] = true; gateAt[s] = n; if (by == Sim.hostName) GhostCapture.event("gate", k = s)
        Sim.alert("§aThe gate has been destroyed!", pling = false); Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f); SimItems.gatePuffs(GATE_CENTRES[s], GATE_BOXES[s]); if (!practice) Blocks.play("gate$s${s + 1}", delay = 1); if (sectionEnd[s] >= 0) openDoor(s); true
    }
    fun gateNear(p: Vec3, r: Double): Int { for (s in 1..3) if (GATE_BOXES[s].inflate(r).contains(p)) return s; return 0 }
    private fun deathTick(p: ServerPlayer) {
        if (p.isSpectator || p.isCreative || Masks.ghost) return; val seen = Fight.seenPos(p); if (CORE_BOX.contains(seen) || STRIP.contains(seen)) return
        val at = dtZone(seen); if (at < section || (at == section && !(goldorReached[section] && goldorSeg() != section)) || P3Sim.deathTicks == 0) return
        deaths++; Stats.deathTick(p.gameProfile.name); val line = { Sim.chat("§4[BOSS] Goldor§r§c: What do you think you are doing there!"); Sim.sound(SoundEvents.WITHER_AMBIENT, 1f, 1f, null, SoundSource.HOSTILE) }
        if (P3Sim.deathTicks == 1) { line(); Sim.title("", "§cDeath tick §7(S$at during S$section)", 0, 25, 5) } else Masks.hit(p, null, line)
    }
    private fun openCore(): Unit = Sim.everyone { section = 5; coreAt = n; Sim.alert("§aThe Core entrance is opening!"); if (from != 5) Stats.section(4, n - sectionStart[4]); if (P3Sim.termsOnly && !practice && from != 5) Fight.later(1, "stop after terms") { Sim.note("Terms done: stopped §7(Stop After Terms)."); Fight.end() }; if (!practice) Blocks.play("core", delay = 1); Stats.p3(n) }
    private fun everyoneIn() = Sim.players().let { ps -> ps.isNotEmpty() && ps.all { Sim.asPlayer(it) { Masks.ghost } || CORE_BOX.contains(Fight.seenPos(it)) } && Party.allIn(CORE_BOX) }
    private fun coreTick() {
        if (everyoneInAt < 0 && n >= coreAt + 4 && everyoneIn()) { everyoneInAt = n; goldor.fly(n) }
        if (deadAt < 0 && goldor.flying) { if (goldor.arrived && arrivedAt < 0) { arrivedAt = n; say("You have done it, you destroyed the factory..."); say("But you have nowhere to hide anymore!"); say("YOU ARE FACE TO FACE WITH GOLDOR!") }; if (n >= goldor.killAt) { deadAt = n; say("...."); goldor.die() } }
        goldor.barTick(n)
        if (deadAt < 0 && n % 10 == 7) Sim.forEachPlayer { p ->
            if (Masks.ghost || p.isSpectator || p.isCreative || p.position().distanceTo(goldor.position) !in 2.0..14.0) frenzyHits = 0
            else { val hit = ++frenzyHits; if (hit >= 3) { Masks.hit(p, "Goldor"); frenzyHits = 0 }; var dmg = when (hit) { 1 -> 2_000.0 + Random.nextDouble(11_000.0); 2 -> 44_000.0 + Random.nextDouble(4_000.0); else -> 52_000.0 + Random.nextDouble(8_000.0) }; dmg = if (Random.nextInt(100) < 40) Math.floor(dmg) else Math.round(dmg * 10) / 10.0; Sim.chat("§cGoldor's§r§7 Frenzy hit you for §r§c${StormFx.dmg(dmg)}§r§7 damage."); Sim.sound(SoundEvents.GENERIC_EXPLODE, 0.5f, 0.49f); Sim.sound(SoundEvents.PLAYER_HURT, 1f, 1f) }
        }
        if (deadAt >= 0 && p3endAt < 0 && n >= deadAt + NECRON_AFTER - 2 && !P3Sim.p3Only) { p3endAt = n; Blocks.play("p3end") }
        if (deadAt >= 0 && necronAt < 0 && n >= deadAt + NECRON_AFTER) { necronAt = n; if (P3Sim.p3Only) { Fight.later(1, "stop after goldor") { Sim.note("Goldor done: stopped §7(Stop After Goldor)."); Fight.end() }; return }; handOff = true }
    }
    companion object {
        const val LEAD_IN = 3; const val NECRON_AFTER = 62; const val FORGIVE_AFTER = 52
        private val TAUNT_POOL = listOf("Do you really think we won't repair everything? Your impact will be minuscule!", "Come closer!", "You are breaking precious materials, unforgivable.", "CLOSER!", "There is no stopping me down there!", "I am the death zone, you are smart to flee.", "You can't damage me, you can barely slow me down!", "Slowing me down only prolongs your pain!", "Closer to me!", "Stop touching those terminals!")
        private val SECTION_LINES = listOf("The little ants have a brain it seems.", "I will replace that gate with a stronger one!", "YOUR END IS NEAR!!")
        val DT_ZONES: List<Pair<Int, AABB>> = listOf(1 to AABB(90.0, 106.0, 26.0, 114.0, 146.0, 121.0), 2 to AABB(20.0, 106.0, 122.0, 114.0, 146.0, 146.0), 3 to AABB(-6.0, 106.0, 51.0, 18.0, 146.0, 146.0), 4 to AABB(-6.0, 106.0, 26.0, 90.0, 146.0, 50.0))
        fun dtZone(v: Vec3): Int = DT_ZONES.firstOrNull { it.second.contains(v) }?.first ?: -1; val CORE_BOX = AABB(39.0, 0.0, 54.0, 71.0, 155.5, 118.0); val STRIP = AABB(45.0, 100.0, 50.0, 65.0, 160.0, 54.5)
        val GATE_BOXES = arrayOf(AABB.ofSize(Vec3.ZERO, 0.0, 0.0, 0.0), AABB(93.0, 113.0, 121.0, 108.0, 138.0, 125.0), AABB(16.0, 113.0, 125.0, 20.0, 138.0, 140.0), AABB(1.0, 113.0, 48.0, 16.0, 138.0, 52.0))
        val GATE_CENTRES = arrayOf(Vec3.ZERO, Vec3(100.0, 118.0, 122.5), Vec3(17.5, 118.0, 132.0), Vec3(8.0, 118.0, 49.5))
    }

    class Goldor {
        private var boss: BossWither? = null; private val giants = ArrayList<Giant>(); var s = START_S; var firstLap = true; private var speed = WALK; private var sprintTo = -1.0; private var sprintFrom = -1; private var sprintSec = 0
        var flying = false; private set; var arrived = false; private set; private var dead = false; private var flyAt = 0; private var nextHurt = 0; private var pos = Vec3.ZERO; private val armouredRun = Random.nextInt(36) < 23
        private val armourAt = 1 + Random.nextInt(7); private var armourOffAt = Int.MAX_VALUE; private var spawnedN = 0; private val giantsAt = 11 + Random.nextInt(9); private var giantAngle = 0.0; var killAt = Int.MAX_VALUE; private set; val position: Vec3 get() = pos; private var barZeroed = false
        fun spawn(n: Int, bar: Boolean = true) { firstLap = START_S + walkDist(n) < LOOP; s = (START_S + walkDist(n)) % LOOP; pos = trackPos(s); spawnedN = n; boss = BossWither("Goldor", pos, inv = 0, armoured = false); if (bar) BossBar.show("§c§lGoldor", 1f) }
        private fun giantPos(i: Int) = Math.toRadians(giantAngle + 90.0 * i).let { a -> Vec3(pos.x + 2.4 + 3.0 * Math.cos(a), pos.y - 8.0, pos.z - 3.5 + 3.0 * Math.sin(a)) }
        fun reArmour() { if (armouredRun) boss?.armour(true) }; fun remove() { boss?.remove(); boss = null; giants.forEach { it.discard() }; giants.clear() }
        fun sectionEnded(sec: Int, doorN: Int) { if (!flying && sec in 1..3 && (if (sec == 1) s >= S1_ENTRY || s < BOUNDS[1] else segment(s) == sec - 1) && sprintFrom < 0) { sprintFrom = doorN + SPRINT_LAG_MIN + Random.nextInt(SPRINT_LAG_SPREAD); sprintSec = sec } }
        fun fly(n: Int) { if (!flying) { flying = true; flyAt = n; killAt = n + P3Sim.goldorKill; armourOffAt = killAt - 4 - Random.nextInt(11) } }; fun die() { dead = true }
        fun barTick(n: Int) { if (!flying || killAt == Int.MAX_VALUE || n < killAt - 3) return; if (n >= killAt + 9) { if (!barZeroed) { barZeroed = true; BossBar.progress(0f) }; return }; if ((n - (killAt - 3)) % 4 == 0) BossBar.progress(0.35f * (killAt + 9 - n) / 12f) }
        fun tick(phase: GoldorPhase) {
            val boss = boss ?: return; val n = phase.n; if (dead) return
            repeat(if (Random.nextDouble() < 0.34) 2 else 1) { val a = Random.nextDouble() * Math.PI * 2; val r = 3.0 + Random.nextDouble() * 3.0; Sim.level.sendParticles(ParticleTypes.ANGRY_VILLAGER, pos.x + Math.cos(a) * r, pos.y + 0.5, pos.z + Math.sin(a) * r, 1, 0.0, 0.0, 0.0, 1.0) }
            if (armouredRun && n == spawnedN + armourAt) boss.armour(true); if (n >= armourOffAt) { armourOffAt = Int.MAX_VALUE; boss.armour(false) }
            if (n >= giantsAt && giants.isEmpty()) for (i in 0 until 4) giants += Sim.spawn(SimGiant(Sim.level).apply { setNoAi(true); isSilent = true; isPermanentlyInvulnerable = true; setNoGravity(true); isInvisible = true; addEffect(MobEffectInstance(MobEffects.INVISIBILITY, -1, 0, false, false)); setItemSlot(EquipmentSlot.MAINHAND, ItemStack(Items.GOLDEN_SWORD)); val g = giantPos(i); snapTo(g.x, g.y, g.z, 0f, 0f) })
            if (flying) {
                if (n >= nextHurt) { nextHurt = n + 2 + Random.nextInt(11); Sim.players().forEach { it.connection.send(ClientboundHurtAnimationPacket(boss.e)) } }
                if (!arrived) { val to = CORE_POINT.subtract(pos); val d = to.horizontalDistance(); val step = minOf(FLY, d); pos = Vec3(pos.x + to.x / d.coerceAtLeast(1e-6) * step, maxOf(CORE_POINT.y, pos.y - 0.03), pos.z + to.z / d.coerceAtLeast(1e-6) * step); if (d <= FLY) arrived = true }
                else pos = Vec3(pos.x + (CORE_IN_X - pos.x).coerceIn(-0.1, 0.1), maxOf(116.75, pos.y - 0.006), pos.z + if (pos.z < CORE_IN_Z) 0.4 else 0.07)
            } else {
                if (sprintFrom in 0..n && sprintTo < 0) { if (if (sprintSec == 1) s >= S1_ENTRY || s < BOUNDS[1] else segment(s) == sprintSec - 1) { sprintTo = SPRINT_TO[sprintSec - 1]; speed = SPRINT }; sprintFrom = -1 }
                if (sprintTo >= 0) { val left = ((sprintTo - s) % LOOP + LOOP) % LOOP; if (left <= SPRINT) { s = sprintTo; sprintTo = -1.0; speed = WALK } else s += SPRINT } else s += walkStep(n); if (s >= LOOP) firstLap = false; s %= LOOP; pos = trackPos(s)
            }
            val yaw = when { arrived -> 0f; flying -> Math.toDegrees(Math.atan2(-(CORE_POINT.x - pos.x), CORE_POINT.z - pos.z)).toFloat(); else -> segment(s).let { if (it == 3) -90f else it * 90f } }
            boss.moveTo(pos, pos.add(-Math.sin(Math.toRadians(yaw.toDouble())), 0.0, Math.cos(Math.toRadians(yaw.toDouble()))))
            if (giants.isNotEmpty()) { giantAngle += 6.0; giants.forEachIndexed { i, e -> val g = giantPos(i); e.snapTo(g.x, g.y, g.z, (giantAngle + 90.0 * i).toFloat(), 0f) } }
        }
        companion object {
            const val WALK = 0.06; const val SLOW_WALK = 0.048; const val SLOW_TICKS = 194; fun walkStep(age: Int) = if (age < SLOW_TICKS) SLOW_WALK else WALK
            fun walkDist(age: Int) = if (age <= SLOW_TICKS) SLOW_WALK * age else SLOW_WALK * SLOW_TICKS + WALK * (age - SLOW_TICKS)
            const val SPRINT_LAG_MIN = 48; const val SPRINT_LAG_SPREAD = 12; const val SPRINT = 0.60; const val FLY = 0.80
            private val CORNERS = listOf(Vec3(99.55, 119.0, 40.0), Vec3(99.55, 119.0, 131.7), Vec3(8.4, 118.5, 131.7), Vec3(8.4, 118.0, 40.0))
            private val Y_FROM = doubleArrayOf(119.0, 118.5, 118.0, 118.1); private val Y_TO = doubleArrayOf(119.0, 118.5, 118.0, 119.0); val BOUNDS = doubleArrayOf(0.0, 90.7, 182.1, 272.8, 364.2)
            const val LOOP = 364.2; const val START_S = 344.7; const val S1_ENTRY = 361.5; val SPRINT_TO = doubleArrayOf(91.2, 182.3, 272.8); val CORE_POINT = Vec3(53.6, 117.0, 40.0); const val CORE_IN_X = 53.6; const val CORE_IN_Z = 56.0
            fun segment(s: Double): Int { var i = 0; while (i < 3 && s >= BOUNDS[i + 1]) i++; return i }
            fun trackPos(s: Double): Vec3 { val i = segment(s); val f = ((s - BOUNDS[i]) / (BOUNDS[i + 1] - BOUNDS[i])).coerceIn(0.0, 1.0); val a = CORNERS[i]; val b = CORNERS[(i + 1) % 4]; return Vec3(a.x + (b.x - a.x) * f, Y_FROM[i] + (Y_TO[i] - Y_FROM[i]) * f, a.z + (b.z - a.z) * f) }
        }
    }
    class SimGiant(level: Level) : Giant(EntityTypes.GIANT, level) { override fun checkDespawn() {} }
    fun leverAt(pos: BlockPos): Station? = stations.firstOrNull { it.lever == pos }
    fun pullLever(st: Station, by: String, left: Boolean = false) {
        val lever = st.lever ?: return; if (holding) return; if (st.done) { if (by == Sim.me) refuseLever(lever, left); return }
        if (st.section != section) { if (by == Sim.me && !left) SimItems.vanillaLeverToggle(lever); return }
        val nowOn = !(Blocks.get(lever)?.takeIf { it.hasProperty(LeverBlock.POWERED) }?.getValue(LeverBlock.POWERED) ?: false); if (!left) Blocks.get(lever)?.takeIf { it.hasProperty(LeverBlock.POWERED) }?.let { Blocks.set(lever, it.setValue(LeverBlock.POWERED, nowOn)) }
        complete(st, by); if (!left) Sim.sound(SoundEvents.LEVER_CLICK, 0.3f, if (nowOn) 0.5873016f else 0.4920635f, Vec3.atCenterOf(lever), SoundSource.BLOCKS)
        if (left && st.done && by == Sim.me) refuseLever(lever, true); if (st.done) Fight.later(1, "lever stand") { if (Fight.phase === this) st.refreshStands() }
    }
    private fun refuseLever(lever: BlockPos, left: Boolean) { Sim.chat("§cSomeone has already activated this lever!"); Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 8f, 0f, source = SoundSource.HOSTILE); if (left) Sim.player?.connection?.send(ClientboundBlockUpdatePacket(Sim.level, lever)) }
    fun useTerminal(st: Station) {
        val p = Sim.player ?: return; if (holding || st.section != section) { Fight.later(1, "term refusal") { Sim.chatStyled("§cThis Terminal doesn't seem to be responsive at the moment.") }; return }
        if (st.done) { Fight.later(1, "term refusal") { Sim.chatStyled("§cThis Terminal has already been completed!") }; return }; Fight.later(1, "term open") { if (!st.done && st.section == section && !holding) Terminals.open(p, st) }
    }
    fun status() = when { necronAt >= 0 -> "P3 done"; deadAt >= 0 -> "Goldor dead"; section == 5 -> "Core open" + if (everyoneInAt >= 0) ", Goldor flying" else ""; else -> "S$section ${count(section)}/${Station.total(section)}" + if (section <= 3 && !gateDown[section]) ", gate up" else "" }
    fun gateIsDown(s: Int) = gateDown.getOrElse(s) { true }
}

class Devices(val phase: GoldorPhase) {
    val ss = SimonSays(); val lights = Lights(); val arrows = Arrows(); val target = Target()
    fun start() { ss.place(); lights.place(); arrows.place(); target.place() }; fun stop() { arrows.remove() }; fun tick() { ss.tick(); target.tick() }
    private fun station(label: String) = phase.stations.first { it.kind == Station.Kind.DEVICE && it.label == label }
    fun shownDone(label: String) = when (label) { "SS" -> ss.clear(); "Lights" -> lights.solve(); "Arrows" -> arrows.solve(); "Target" -> target.clear(); else -> Unit }
    fun use(pos: BlockPos) = ss.use(pos) || lights.use(pos); fun leftClick(pos: BlockPos) = phase.leverAt(pos)?.let { st -> Fight.afterPing("lever") { phase.pullLever(st, Sim.me, left = true) }; true } ?: lights.use(pos, left = true)

    inner class SimonSays {
        private val START = BlockPos(110, 121, 91); private fun buttonAt(c: Int) = BlockPos(110, 123 - c / 4, 92 + c % 4); private fun lampAt(c: Int) = BlockPos(111, 123 - c / 4, 92 + c % 4)
        private val BUTTON get() = B.STONE_BUTTON.defaultBlockState().setValue(ButtonBlock.FACE, AttachFace.WALL).setValue(ButtonBlock.FACING, Direction.WEST); private val pressers = HashMap<String, ServerPlayer?>()
        private val device = SimonSaysDevice(object : SimonSaysDevice.Io {
            override fun newSequence() = this@SimonSays.newSequence().toIntArray(); override fun lamp(cell: Int, on: Boolean) = light(cell, on)
            override fun button(cell: Int, up: Boolean, pressed: Boolean) = Blocks.set(buttonAt(cell), if (up) BUTTON.setValue(ButtonBlock.POWERED, pressed) else B.AIR.defaultBlockState()); override fun completed(by: String) { Sim.asPlayer(pressers[by]) { station("SS").complete(by) } }
        })
        fun place() { Blocks.set(START, BUTTON); clear() }; fun clear() { device.clear(); pressers.clear(); for (c in 0 until 16) { light(c, false); Blocks.set(buttonAt(c), B.AIR.defaultBlockState()) } }
        fun tick() = device.tick(); private fun light(cell: Int, on: Boolean) = Blocks.set(lampAt(cell), (if (on) B.SEA_LANTERN else B.OBSIDIAN).defaultBlockState())
        fun use(pos: BlockPos): Boolean {
            if (pos == START) {
                val ping = Fight.pingMs(); val at = System.nanoTime() / 1e6 + ping
                Fight.afterMs(ping, "ss start") { Blocks.set(START, BUTTON.setValue(ButtonBlock.POWERED, true)); Fight.later(2, "ss start up") { if (phase === Fight.phase) Blocks.set(START, BUTTON) }; if (station("SS").done || phase.section != 1) return@afterMs; val who = Sim.me; pressers[who] = Sim.acting; if (device.start(who, at) == SimonSaysDevice.Start.RESET) Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 8f, 0f) }; return true
            }
            val cell = (0 until 16).firstOrNull { buttonAt(it) == pos } ?: return false; Fight.afterPing("ss press") { press(cell) }; return true
        }
        private fun newSequence(): List<Int> {
            val luck = P3Sim.ssLuck; val x = Math.pow(3000.0, Math.abs(luck)); val n = (x.toInt() + if (Random.nextDouble() < x - x.toInt()) 1 else 0).coerceAtLeast(1)
            val draws = List(n) { (0 until 16).shuffled().take(4) }
            fun path(s: List<Int>) = s.zipWithNext().sumOf { (a, b) -> Math.hypot((a % 4 - b % 4).toDouble(), (a / 4 - b / 4).toDouble()) }
            return if (luck > 0) draws.minBy(::path) else draws.maxBy(::path)
        }
        private fun press(cell: Int) {
            val who = Sim.me; pressers[who] = Sim.acting; val r = device.press(cell, who); if (r == SimonSaysDevice.Press.NONE) return; Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f); if (r != SimonSaysDevice.Press.WRONG) return
            val stale = { device.after(1 + Random.nextInt(4)) { device.buttonsBack() } }; if (Random.nextDouble() < 0.5 + 0.5 * P3Sim.ssLuck) device.after(29) { device.showRound(2); stale() }
            else { val gap = listOf(4, 5, 5, 6, 6, 6, 6, 7, 7, 8).random(); device.after(37 - gap) { device.showRound(1); stale() }; device.after(37) { device.showRound(2); stale() } }
        }
    }

    inner class Lights {
        private val on = HashSet<Pair<Int, Int>>(); fun place() = solve(); fun solve() { on.clear(); on += LIGHTS_RIGHT; draw() }; private fun allLit() = LIGHTS_CELLS.all { (x, y) -> lampLit(on, x, y) }
        private fun draw(lampOffDelay: Int = 0) = drawLightsBoard(on) { x, y, lp -> if (lampOffDelay <= 0) false else { Fight.later(lampOffDelay, "lamp off") { if (phase === Fight.phase && !lampLit(on, x, y)) Blocks.set(lp, B.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, false)) }; true } }
        fun isLever(pos: BlockPos) = pos.z == 142 && pos.x in 58..62 && pos.y in 133..136
        fun use(pos: BlockPos, left: Boolean = false): Boolean {
            if (!isLever(pos)) return false
            Fight.afterPing("lights lever") {
                val st = station("Lights"); if (st.done) return@afterPing; var credit = false
                Fight.later(1, "lights lever") { if (phase !== Fight.phase || st.done) return@later; val wasLit = allLit(); val k = pos.x to pos.y; if (!left) { if (!on.remove(k)) on += k; draw(if (Random.nextInt(6) == 0) 4 else 3); Sim.sound(SoundEvents.LEVER_CLICK, 0.3f, if (k in on) 0.5873016f else 0.4920635f, Vec3.atCenterOf(pos), SoundSource.BLOCKS) }; credit = phase.section in 1..2 && (wasLit || (!left && allLit())) }
                Fight.later(2, "lights credit") { if (credit && phase === Fight.phase && !st.done) st.complete(Sim.me, twice = left) }
            }; return true
        }
    }

    inner class Arrows {
        private val frames = HashMap<Int, ItemFrame>(); private var solution = SOLUTIONS[0]
        fun place() { remove(); val b = idleBoard?.takeIf { it.frames.values.none { f -> f.isRemoved } } ?: newBoard(); idleBoard = null; solution = SOLUTIONS[b.layout]; frames.putAll(b.frames) }
        fun remove() { frames.values.forEach { it.discard() }; frames.clear() }; private fun lightWall() { for (i in frames.keys) Blocks.set(-3, 120 + i % 5, 75 + i / 5, B.SEA_LANTERN.defaultBlockState()) }
        fun solve() { lightWall(); var delay = 0; for ((i, f) in frames.entries.sortedBy { it.key }) if (solution[i] >= 0 && f.rotation != solution[i]) Fight.later(delay++, "arrows solve") { if (phase === Fight.phase && frames.containsValue(f)) { f.setRotation(solution[i]); Sim.sound(SoundEvents.ITEM_FRAME_ROTATE_ITEM, 1f, 1f, f.position(), SoundSource.PLAYERS) } } }
        fun use(frame: ItemFrame): Boolean {
            val i = frames.entries.firstOrNull { it.value === frame }?.key ?: return false
            Fight.afterPing("arrow") { val st = station("Arrows"); if (st.done) return@afterPing; frame.setRotation((frame.rotation + 1) % 8); Sim.sound(SoundEvents.ITEM_FRAME_ROTATE_ITEM, 1f, 1f, frame.position(), SoundSource.PLAYERS); if (solution[i] >= 0 && phase.section in 1..3 && frames.all { (j, f) -> solution[j] < 0 || f.rotation == solution[j] }) { lightWall(); st.complete(Sim.me) } }; return true
        }
        fun owns(e: Entity) = frames.values.any { it === e }
    }

    inner class Target {
        val PLATE = BlockPos(63, 127, 35); private val blocks = (0 until 9).map { BlockPos(64 + (it % 3) * 2, 126 + (it / 3) * 2, 50) }
        private var lit = -1; private var hits = 0; private var order = (0 until 9).shuffled(); private var grid = Random.nextInt(10); private var shownOnce = false; private var held = false; private var offAt = -1; private var plateBy: String? = null
        var botOn: String? = null; val shown: BlockPos? get() = if (lit >= 0) blocks[lit] else null; val targets get() = blocks
        fun place() { reset(); clear() }; fun clear() { lit = -1; val blue = B.DYED_TERRACOTTA.blue().defaultBlockState(); blocks.forEach { Blocks.set(it, blue) } }
        private fun reset() { lit = -1; hits = 0; order = (0 until 9).shuffled(); grid = Random.nextInt(10); shownOnce = false }; private val current get() = if (hits < 9) order[hits] else -1
        fun onPlate(): Boolean { if (rawOnPlate()) { held = true; offAt = -1 } else if (held) { if (offAt < 0) offAt = phase.t + 1 + Random.nextInt(10); if (phase.t >= offAt) { held = false; offAt = -1 } }; return held }
        private fun rawOnPlate(): Boolean { botOn?.let { plateBy = it; return true }; for (pl in Sim.players()) pl.boundingBox.let { b -> if (b.maxX > PLATE.x && b.minX < PLATE.x + 1 && b.maxZ > PLATE.z && b.minZ < PLATE.z + 1 && b.minY >= PLATE.y - 0.01 && b.minY < PLATE.y + 0.25) { plateBy = pl.gameProfile.name; return true } }; return false }
        fun tick() { val st = station("Target"); onPlate(); if (st.done || phase.section > 4 || (phase.t + 1 - grid).mod(10) != 0) return; if (onPlate()) { if (current >= 0 && lit != current) { lit = current; shownOnce = true; Blocks.set(blocks[lit], B.EMERALD_BLOCK.defaultBlockState()) } } else if (lit >= 0 || hits > 0) { if (lit >= 0) Blocks.set(blocks[lit], B.DYED_TERRACOTTA.blue().defaultBlockState()); reset() } }
        fun hit(pos: BlockPos) { val st = station("Target"); if (st.done || current < 0 || pos != blocks[current] || !shownOnce || (lit < 0 && hits == 0 && !onPlate())) return; if (lit == current) { Blocks.set(pos, B.DYED_TERRACOTTA.blue().defaultBlockState()); lit = -1 }; if (++hits >= 9) { clear(); st.complete(plateBy ?: Sim.me) } }
    }

    companion object {
        class Board(val layout: Int, val frames: Map<Int, ItemFrame>); private var idleBoard: Board? = null
        private val LIGHTS_RIGHT = setOf(58 to 133, 58 to 136, 60 to 134, 60 to 135, 62 to 133, 62 to 136); private val LIGHTS_CELLS = (58..62).flatMap { x -> (133..136).map { y -> x to y } }
        private fun lampLit(on: Set<Pair<Int, Int>>, x: Int, y: Int) = (x to y) in on || (x - 1 to y) in on || (x + 1 to y) in on || (x to y - 1) in on || (x to y + 1) in on
        private fun drawLightsBoard(on: Set<Pair<Int, Int>>, deferOff: (Int, Int, BlockPos) -> Boolean = { _, _, _ -> false }) { for ((x, y) in LIGHTS_CELLS) { val lever = BlockPos(x, y, 142); Blocks.get(lever)?.takeIf { it.hasProperty(LeverBlock.POWERED) }?.let { Blocks.set(lever, it.setValue(LeverBlock.POWERED, (x to y) in on)) }; val lp = BlockPos(x, y, 143); val lit = lampLit(on, x, y); if (lit || !deferOff(x, y, lp)) Blocks.set(lp, B.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, lit)) } }
        fun showIdle() { idleBoard?.frames?.values?.forEach { it.discard() }; idleBoard = null; drawLightsBoard(LIGHTS_RIGHT); idleBoard = newBoard() }
        private fun newBoard(): Board {
            val layout = (1 until SOLUTIONS.size).random(); val solution = SOLUTIONS[layout]; val frames = HashMap<Int, ItemFrame>()
            for (i in 0 until 25) { val wool = EXTRAS[layout][i]; if (solution[i] < 0 && wool == null) continue; frames[i] = Sim.spawn(ItemFrame(EntityTypes.ITEM_FRAME, Sim.level, BlockPos(-2, 120 + i % 5, 75 + i / 5), Direction.EAST).apply { isPermanentlyInvulnerable = true; if (solution[i] >= 0) { setItem(ItemStack(Items.ARROW), false); setRotation(solution[i]) } else setItem(if (wool == true) Terminals.named(Items.WOOL.lime(), "Start", color = ChatFormatting.GREEN) else Terminals.named(Items.WOOL.red(), "End", color = ChatFormatting.RED), false) }) }
            for (i in 0 until 25) Blocks.set(-3, 120 + i % 5, 75 + i / 5, (if (i in frames && (solution[i] < 0 || Random.nextInt(8) == 0)) B.SEA_LANTERN else B.DYED_TERRACOTTA.blue()).defaultBlockState())
            frames.entries.filter { solution[it.key] >= 0 }.minByOrNull { (j, _) -> (j % 5).let { it * it } + (4 - j / 5).let { it * it } }?.let { (j, f) -> f.setRotation((solution[j] + 7) % 8) }; return Board(layout, frames)
        }
        val SOLUTIONS: List<List<Int>> = listOf("77...1....13333....1...71", "..775.71.5......75.1..771", "77...1....13.75....5...33", "5333.5....77...1....1333.", "533335...177..1....1.7771", "7777.1....13333....1.7771", ".....1.1.11.1.11.1.1.....", ".....13333....177771.....", "......1.1.717131.1.1.....").map { s -> s.map { if (it == '.') -1 else it - '0' } }
        val EXTRAS: List<Map<Int, Boolean>> = listOf(mapOf(2 to false, 22 to false), mapOf(5 to true, 15 to true, 14 to false), mapOf(12 to true, 2 to false, 22 to false), mapOf(4 to true, 24 to true, 12 to false), mapOf(20 to true, 12 to false), mapOf(20 to true, 4 to false), mapOf(20 to true, 22 to true, 24 to true, 0 to false, 2 to false, 4 to false), mapOf(20 to true, 0 to false), mapOf(20 to true, 22 to true, 24 to true, 1 to false, 3 to false))
    }
}