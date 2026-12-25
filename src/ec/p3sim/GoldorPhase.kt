package com.engineerclient.p3sim

import net.minecraft.world.entity.EntityTypes
import net.minecraft.core.BlockPos
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.monster.Giant
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

// P3 Goldor, measured on Hypixel; n = server ticks since "Who dares trespass into my domain?".
// - 4 sections (7/8/7/7: terms+levers+device), chat-counted like Hypixel; later section's device done early counts later.
// - between sections: gate (Superboom/Dungeonbreaker, only once its section in progress; else auto 5s after section end) + door
//   opening at max(section's last completion, gate).
// - death ticks n=60k-1: hits anyone in a not-yet-started section's zone (S4 too while S1 in progress).
// - Goldor walks 0.06/t from (80,119,40); sprints 0.6 to section in progress if still in one whose door opened; after "The Core
//   entrance is opening!" flies 0.8 into core once all inside (>=4t after opening), dies. Frenzy every 10t at 2-14 blocks there.
// - lines FIFO, >=62t apart (intro, taunts, section line per door, arrival script, "....").
// - Necron 1st line NECRON_AFTER after death, then P4; "Necron, forgive me." FORGIVE_AFTER after "....". both 82 pre-update.
// from: 1-4 = start at that section (earlier done), 5 = core open.
class GoldorPhase(val from: Int, val arrived: Boolean = false) : Fight.Phase("P3") {
    override val restart get() = when (from) { 2 -> Fight.Start.S2; 3 -> Fight.Start.S3; 4 -> Fight.Start.S4; 5 -> Fight.Start.CORE; else -> Fight.Start.P3 }

    val stations = Station.all()
    val practice = Practice.section == from && from in 1..4
    var section = 1 // 1-4; 5 = core open
        private set
    val n get() = t + nOffset
    private var nOffset = 0
    private val sectionStart = IntArray(6)
    private val sectionEnd = IntArray(6) { -1 }
    private val gateDown = BooleanArray(5)
    private val gateAt = IntArray(5) { -1 }
    private val doorOpen = BooleanArray(5)
    private var autoGateAt = IntArray(5) { -1 }
    private var coreAt = -1
    private var everyoneInAt = -1
    private var deadAt = -1
    // consecutive Frenzy hits: 3rd kills on main, 2nd on alpha
    private var frenzyHits by perPlayer { 0 }
    private var arrivedAt = -1
    private var necronAt = -1
    private var p3endAt = -1
    private var handOff = false
    private var deaths = 0
    private var dtEarly = false // this 60t window's DT at 60k-2
    private val lines = ArrayDeque<String>()
    private var lastLine = -1000
    private var forgiveAt = -1
    private val tauntAt = HashMap<Int, String>()
    private var lastTaunt: String? = null

    // has Goldor been in section's segment: its zone turns lethal once he walks on out
    private val goldorReached = BooleanArray(6)
    private fun goldorSeg() = GoldorPhase.Goldor.segment(goldor.s) + 1

    val devices = Devices(this)
    private val arenaReplay = ArenaFixes.replay()
    val goldor = Goldor()

    fun station(section: Int, label: String) = stations.first { it.section == section && it.label == label }
    fun count(section: Int) = stations.count { it.section == section && it.done }

    private var holding = false
    val isHolding get() = holding
    private var holdFor = 0
    private var held = false

    override fun start() {
        holdFor = if (practice) Practice.holdTicks else 0
        if (holdFor > 0) {
            holding = true; held = true
            Sim.player?.let { player ->
                val spot = Practice.startSpot()
                Sim.tp(player, spot.x, spot.y, spot.z, spot.yaw, spot.pitch)
                SimItems.giveHotbar(player, p3 = true)
                Practice.holdStartItem(player)
            }
            Practice.hold(holdFor)
            return
        }
        begin()
    }

    private fun begin() {
        stations.forEach { it.spawnStands() }
        devices.start()
        Stats.reset(from, practice)
        val startN = when (from) { 2 -> 252; 3 -> 433; 4 -> 629; 5 -> 797; else -> 0 }
        // n = startN now; start timer ticks don't count
        nOffset = startN - t
        arenaReplay?.begin(startN)
        // earlier sections done, gates/doors open. practice: gate blocks never go; counts blown
        for (s in 1 until from.coerceAtMost(5)) {
            stations.filter { it.section == s }.forEach { doneAlready(it) }
            gateDown[s] = true; doorOpen[s] = true
            if (s <= 3) {
                if (!practice) Blocks.finish("gate${s}${s + 1}")
                Blocks.finish("door$s", exclude = if (practice) gateBlocks(s) else emptySet())
            }
            sectionEnd[s] = startN
        }
        if (from >= 2) Blocks.finish("p3start")
        // practice: party's jobs done through practice's last section; non-own gates count blown, blocks stay
        if (practice) {
            val jobs = Practice.practiceJobs()
            for (s in from..Practice.lastSection().coerceIn(from, 4)) {
                stations.filter { it.section == s && it.id !in jobs }.forEach { doneAlready(it) }
                if (s <= 3 && "gate $s" !in jobs) gateDown[s] = true
            }
        }
        section = from.coerceAtMost(5)
        sectionStart[section] = startN
        goldor.spawn(startN, bar = !(from == 1 && arrived))
        Party.startP3(this)
        GhostCapture.start(this)
        Sim.forEachPlayer { player ->
            if (!arrived) {
                if (!held || !Sim.isHost(player)) {
                    val spot = if (practice && Sim.isHost(player)) Practice.startSpot() else Spots.p3Start(from)
                    Sim.tp(player, spot.x, spot.y, spot.z, spot.yaw, spot.pitch)
                    SimItems.giveHotbar(player, p3 = true)
                    if (practice && Sim.isHost(player)) Practice.holdStartItem(player)
                }
            } else {
                // from Storm: Superboom swaps onto Hyperion's slot (saved layout: slot 1 differs; after StormEnd P3 bar given)
                val inv = player.inventory
                val hype = (0..8).firstOrNull { SimItems.idOf(inv.getItem(it)) == "HYPERION" }
                val boom = (9 until inv.containerSize).firstOrNull { SimItems.idOf(inv.getItem(it)) == "SUPERBOOM_TNT" }
                if (hype != null && boom != null) {
                    val h = inv.getItem(hype); inv.setItem(hype, inv.getItem(boom)); inv.setItem(boom, h)
                    player.inventoryMenu.broadcastChanges()
                }
            }
        }
        // from StormEnd phase starts LEAD_IN before line; S1 levers live then (first credit can be 1-2t early). Fight.later(LEAD_IN)
        // fires before phase tick with t=LEAD_IN-1 -> offset puts "Who dares" at n=0 (phase n=-2,-1,0..): DT at line+59 as main (sometimes 58)
        if (from == 1 && arrived) nOffset = -(LEAD_IN - 1)
        if (from == 1) {
          val opening = {
            // bar becomes Goldor's with this line, not at his earlier spawn
            if (arrived) BossBar.show("§c§lGoldor", 1f)
            say("Who dares trespass into my domain?")
            // intro, then queued taunts (almost always from 248)
            lines += listOf("Little ants, plotting and scheming, thinking they are invincible...",
                "I won't let you break the factory core, I gave my life to my Master.", "No one matches me in close quarters.")
            val k = kotlin.random.Random.nextInt(100).let { if (it < 2) 0 else if (it < 43) 1 else if (it < 93) 2 else 3 }
            repeat(k) { tauntAt[20 + kotlin.random.Random.nextInt(220)] = taunt() }
            // red pad drop-hole frames 24-30t after this line
            Blocks.play("p3start")
          }
          if (arrived) Fight.later(LEAD_IN, "who dares") { if (Fight.phase === this) opening() } else opening()
        } else if (from == 5) {
            PartyClient.send("termStart", 5)
            openCore()
        } else {
            PartyClient.send("termStart", from)
            maybeTaunt()
            if (!practice) Sim.note("Starting at §fS$from§7 (n = $startN, the median fast run's).")
        }
        if (practice) {
            Practice.begin(from, t)
            if (count(from) >= Station.total(from)) sectionDone(from)
        }
    }

    // done before start by party: no chat, no swing
    private fun doneAlready(st: Station) {
        st.done = true; st.doneBy = "-"; st.refreshStands()
        if (st.kind == Station.Kind.DEVICE) devices.shownDone(st.label)
        st.lever?.let { l -> Blocks.get(l)?.takeIf { b -> b.hasProperty(LeverBlock.POWERED) }?.let { b -> Blocks.set(l, b.setValue(LeverBlock.POWERED, true)) } }
    }

    override fun stop() {
        GhostCapture.stopped(this)
        Terminals.closeAll()
        devices.stop()
        // body stays until Necron's removed (same tick post-update; ~280t after Necron 1st line before). Necron t=0 = tick after hand-off -> +1
        val g = goldor
        if (necronAt >= 0) Fight.later(P4Necron.GONE + 1, "goldor body") { g.remove() } else g.remove()
    }

    override fun tick() {
        if (holding) {
            if (t < holdFor) { Practice.holdTick(t, holdFor); return }
            holding = false
            begin()
        }
        val n = n
        if (n == -1) goldor.tick(this) // moves from n=-1
        if (n < 0) return
        devices.tick()
        Sim.forEachPlayer { innerChamber(it) }
        tauntAt.remove(n)?.let { if (section <= 4) say(it) }
        dialogue()
        // stand names on 20t grid: renames 1-2t before each multiple of 20, phase per run in Fight.begin (set 18/sent 19 a bit more
        // often than 17/18). lever stands rename 1-3t after pull (pullLever)
        if (n % 20 == Fight.refreshPhase) stations.forEach { if (it.kind != Station.Kind.LEVER) it.refreshStands() }
        for (s in 1..3) if (autoGateAt[s] >= 0 && n >= autoGateAt[s] && !gateDown[s]) blowGate(s, null)
        // DT: main lands n=60k-1, 60k-2 ~25%
        if (section <= 4) {
            if (n % 60 == 58) dtEarly = kotlin.random.Random.nextInt(98) < 26
            if ((n % 60 == 58 && dtEarly) || (n % 60 == 59 && !dtEarly)) deathTick()
        }
        goldor.tick(this)
        // main resends bar (name, style, progress) 1/s all P3
        if (n > 0 && n % 20 == 0) BossBar.resend()
        // start stretch (S4 line, first lap) != reaching S4: fast run starts S4 while he's on it -> would make S4 lethal throughout
        if (section in 1..4 && goldorSeg() == section && !(section == 4 && goldor.firstLap)) goldorReached[section] = true
        // breaks no blocks. TNT cubes (one 27-block cube per 200t slot, ~half of runs), granite, lantern burst, S4 plate = one recorded run
        arenaReplay?.tick(n)
        if (section == 5) coreTick()
        Party.tickP3(this)
        if (practice) Practice.tick(this)
        GhostCapture.tick(this)
        if (handOff) { handOff = false; handDialogueOver(); Fight.begin(P4Necron(fromP3 = true)) }
    }

    // north out of core via mined door hole -> back to ~(54.5,115,58.3) + enderman.teleport (vol 8, pitch 0) + chat, every 20t
    private var lastIn: Vec3? by perPlayer { null }
    private var innerAt by perPlayer { -100 }
    private fun innerChamber(p: net.minecraft.server.level.ServerPlayer) {
        val was = lastIn; val now = p.position(); lastIn = now
        // S4 start -> Goldor takeoff (not core opening): any move inside->outside CORE_BOX (step/leap/tp) snaps back; entering free
        if (section < 4 || everyoneInAt >= 0 || goldor.flying || was == null || !CORE_BOX.contains(was) || CORE_BOX.contains(now)) return
        Sim.tp(p, 54.5, 115.0, 58.3)
        lastIn = Vec3(54.5, 115.0, 58.3)
        if (n - innerAt < 20) return
        innerAt = n
        Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 8f, 0f, Vec3(54.5, 115.0, 58.3), net.minecraft.sounds.SoundSource.HOSTILE)
        Sim.chat("§cA mystical force prevents you from leaving the inner chamber!")
    }

    // >=62t between lines (usually exactly; longer waits for trigger), FIFO -> section line queues behind taunts (S1's median 79t
    // after door, S2/S3 1t). DT line not queued
    private fun say(line: String) {
        if (lines.isEmpty() && n >= lastLine + 62) speak(line) else lines += line
    }

    private fun gsay(line: String, stand: Boolean = true) = Sim.boss("Goldor", line, goldor.position, stand)

    private fun speak(line: String) {
        gsay(line)
        lastLine = n
        if (line == "....") forgiveAt = n + FORGIVE_AFTER
    }

    private fun dialogue() {
        if (lines.isNotEmpty() && n >= lastLine + 62) speak(lines.removeFirst())
        if (forgiveAt in 0..n) { forgiveAt = -1; gsay("Necron, forgive me."); Fight.later(12, "goldor rearm") { goldor.reArmour() } }
    }

    // P4 start: Goldor's queued lines continue through Necron intro at their original times
    private fun handDialogueOver() {
        var at = lastLine
        for (line in lines) {
            at = maxOf(at + 62, n)
            val dt = at - n
            Fight.later(dt, "goldor line") { gsay(line) }
            if (line == "....") forgiveAt = at + FORGIVE_AFTER
        }
        lines.clear()
        if (forgiveAt >= 0) { val dt = forgiveAt - n; forgiveAt = -1; Fight.later(dt, "goldor forgive") { gsay("Necron, forgive me."); Fight.later(12, "goldor rearm") { goldor.reArmour() } } }
    }

    // no repeat twice in a row; 10 ~equally likely
    private fun taunt(): String = TAUNT_POOL.filter { it != lastTaunt }.random().also { lastTaunt = it }

    // S2-S4 later taunt: 13%/section, ~34% of runs
    private fun maybeTaunt() {
        if (section in 2..4 && kotlin.random.Random.nextDouble() < 0.13) tauntAt[n + 20 + kotlin.random.Random.nextInt(180)] = taunt()
    }

    fun complete(st: Station, by: String, twice: Boolean = false) {
        if (st.done || holding) return
        val inProgress = st.section == section
        val early = st.kind == Station.Kind.DEVICE && st.section > section
        if (!inProgress && !early) return
        st.done = true
        st.doneBy = by
        st.doneAt = n
        val what = when (st.kind) { Station.Kind.TERMINAL -> "activated a terminal!"; Station.Kind.LEVER -> "activated a lever!"; Station.Kind.DEVICE -> "completed a device!" }
        val shown = section.coerceAtMost(4)
        val k = count(shown)
        val line = progressLine(by, what, k, Station.total(shown))
        // other finishing your terminal: your window closes first, same tick
        if (st.kind == Station.Kind.TERMINAL) Terminals.closeFor(st, except = Sim.players().firstOrNull { it.gameProfile.name == by })
        if (Sim.isPlayerName(by)) Stats.done(by!!)
        if (by == Sim.hostName) GhostCapture.event("done", st.id)
        // twice: Hypixel processes Lights left click twice -> announcement repeated same tick (counted once)
        Sim.everyone {
            repeat(if (twice) 2 else 1) { announce(line) }
            if (inProgress && count(section) >= Station.total(section)) sectionDone(section)
        }
    }

    // Hypixel order: chat, title/subtitle, pling
    private fun announce(line: String) {
        // styled component (name, green text, red count), not § string
        Sim.chatStyled(line)
        // subtitle 0/40/0, legacy string w/o §r ("§bPlayer1§a activated a terminal! (§c3§a/8)"); ADM Terminal Titles replaces it
        Sim.title("", line.replace("§r", ""), 0, 40, 0)
        // pling vol 8 at own pos, every progress line; pitch 4.05 as sent (client clamps 2); ADM Terminal Sounds keys on raw 4.047619
        Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f, source = net.minecraft.sounds.SoundSource.BLOCKS)
    }

    // `§b<P>§r§a activated a terminal! (§r§c4§r§a/7)`; you + bots are MVP+ -> names §b
    private fun progressLine(by: String, what: String, k: Int, total: Int): String =
        "§b$by§r§a $what (§r§c$k§r§a/$total)"

    // 1-3 queue in S1 (mostly 1-2) -> after intro at 248, 310...; 0-3 more later in ~1/3 runs. no observable trigger
    private val TAUNT_POOL = listOf(
        "Do you really think we won't repair everything? Your impact will be minuscule!", "Come closer!",
        "You are breaking precious materials, unforgivable.", "CLOSER!", "There is no stopping me down there!",
        "I am the death zone, you are smart to flee.", "You can't damage me, you can barely slow me down!",
        "Slowing me down only prolongs your pain!", "Closer to me!", "Stop touching those terminals!",
    )
    private val SECTION_LINES = listOf("The little ants have a brain it seems.", "I will replace that gate with a stronger one!", "YOUR END IS NEAR!!")

    private fun sectionDone(s: Int): Unit = Sim.everyone {
        sectionEnd[s] = n
        if (s == 4) { openCore(); return@everyone }
        if (gateDown[s]) openDoor(s)
        else {
            // practice: gate never auto-opens -> no "5 seconds" (pling only); gate yours to blow
            if (!practice) {
                Sim.chat("§aThe gate will open in 5 seconds!")
                Sim.title("", "§aThe gate will open in 5 seconds!", 0, 40, 0)
            }
            Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f, source = net.minecraft.sounds.SoundSource.BLOCKS)
            if (!practice) autoGateAt[s] = n + 100
            // door stairs/iron (y118+) 1t later; barriers + portcullis wait for gate. practice: arena unchanged at section end
            if (!practice) Fight.later(1, "door top") {
                if (Fight.phase !== this || doorOpen[s]) return@later
                Blocks.anim("door$s")?.frames?.forEach { f ->
                    if (f.dt != 0 || f.pos.y < 118) return@forEach
                    val b = Blocks.get(f.pos)?.block
                    if (b == net.minecraft.world.level.block.Blocks.IRON_BLOCK || b is net.minecraft.world.level.block.StairBlock) Blocks.set(f.pos, f.state)
                }
            }
        }
    }

    private fun openDoor(s: Int): Unit = Sim.everyone {
        if (doorOpen[s]) return@everyone
        doorOpen[s] = true
        // blocks 1t after chat (gates, doors, core). practice: only door on the way (before last section), gate blocks stay
        if (!practice || s < Practice.lastSection()) {
            Blocks.play("door$s", exclude = if (!practice || s > 3) emptySet() else gateBlocks(s), delay = 1)
            if (s == 1) Blocks.play("ss_s1done", delay = 1)
        }
        // section line queued with door = max(last completion, gate)
        say(SECTION_LINES.random())
        section = s + 1
        sectionStart[section] = n
        // slow section: Goldor may have passed next segment -> counts reached + left
        if (section in 2..4 && !goldor.firstLap && goldorSeg() > section) goldorReached[section] = true
        maybeTaunt()
        Stats.section(s, sectionEnd[s].coerceAtLeast(gateAt[s]) - sectionStart[s])
        goldor.sectionEnded(s, n)
        if (count(section) >= Station.total(section)) sectionDone(section)
    }

    private fun gateBlocks(s: Int): Set<BlockPos> =
        (Blocks.anim("gate$s${s + 1}")?.frames?.map { it.pos }.orEmpty() +
            BlockPos.betweenClosedStream(GATE_BOXES[s].inflate(0.5)).map { it.immutable() }.toList()).toSet()

    // gate s = between S[s] and S[s+1]; by null = auto. practice: blocks stay even when blown
    fun blowGate(s: Int, by: String?): Boolean = Sim.everyone {
        if (s !in 1..3 || gateDown[s] || holding) return@everyone false
        if (by != null && section < s) return@everyone false
        gateDown[s] = true
        gateAt[s] = n
        if (by == Sim.hostName) GhostCapture.event("gate", k = s)
        Sim.chat("§aThe gate has been destroyed!")
        // Hypixel: empty title + subtitle same tick
        Sim.title("", "§aThe gate has been destroyed!", 0, 40, 0)
        Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f)
        SimItems.gatePuffs(GATE_CENTRES[s], GATE_BOXES[s])
        if (!practice) Blocks.play("gate$s${s + 1}", delay = 1)
        if (sectionEnd[s] >= 0) openDoor(s)
        true
    }

    fun gateNear(p: Vec3, r: Double): Int {
        for (s in 1..3) if (GATE_BOXES[s].inflate(r).contains(p)) return s
        return 0
    }

    private fun deathTick() = Sim.forEachPlayer { deathTick(it) }

    private fun deathTick(p: net.minecraft.server.level.ServerPlayer) {
        if (p.isSpectator || p.isCreative || Masks.ghost) return   // Creeper Veil doesn't stop DT
        // server view of you: ~one-way latency late
        val seen = Fight.seenPos(p)
        if (inSafeSpot(seen)) return
        // lethal: zones of unstarted sections + in-progress one once Goldor walked out of its segment (Hypixel: S1 all round hit
        // while S1 in progress, inside S1 only after he left). behind him (start stretch, pre-sprint) safe. feet pos
        val at = dtZone(seen)
        if (at < 0) return
        if (at < section) return
        if (at == section && !(goldorReached[section] && goldorSeg() != section)) return
        if (P3Sim.deathTicks == 0) return
        deaths++
        Stats.deathTick(p.gameProfile.name)
        // no stand line; quiet wither.ambient 1/1 HOSTILE at you (not boss sound), after death chat/sounds
        val line = {
            Sim.chat("§4[BOSS] Goldor§r§c: What do you think you are doing there!")
            Sim.sound(SoundEvents.WITHER_AMBIENT, 1f, 1f, null, net.minecraft.sounds.SoundSource.HOSTILE)
        }
        when (P3Sim.deathTicks) {
            1 -> { line(); Sim.title("", "§cDeath tick §7(S$at during S$section)", 0, 25, 5) }
            else -> Masks.hit(p, null, line) // plain "You died and became a ghost."
        }
    }

    private fun inSafeSpot(v: Vec3) = CORE_BOX.contains(v) || STRIP.contains(v)

    private fun openCore(): Unit = Sim.everyone {
        section = 5
        coreAt = n
        Sim.chat("§aThe Core entrance is opening!")
        Sim.title("", "§aThe Core entrance is opening!", 0, 40, 0)
        Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f, source = net.minecraft.sounds.SoundSource.BLOCKS)
        if (from != 5) Stats.section(4, n - sectionStart[4])
        if (P3Sim.termsOnly && !practice && from != 5) Fight.later(1, "stop after terms") { Sim.note("Terms done: stopped §7(Stop After Terms)."); Fight.end() }
        if (!practice) Blocks.play("core", delay = 1)
        Stats.p3(n)
    }

    private fun everyoneIn(): Boolean {
        val ps = Sim.players()
        if (ps.isEmpty() || ps.any { !Sim.asPlayer(it) { Masks.ghost } && !CORE_BOX.contains(Fight.seenPos(it)) }) return false
        return Party.allIn(CORE_BOX)
    }

    private fun coreTick() {
        // departs on last entry, >=4t after opening; ghosts not waited for
        if (everyoneInAt < 0 && n >= coreAt + 4 && everyoneIn()) {
            everyoneInAt = n
            goldor.fly(n)
        }
        if (deadAt < 0 && goldor.flying) {
            if (goldor.arrived && arrivedAt < 0) {
                arrivedAt = n
                // reached core alive (uncommon): script queued at once -> runs 62 apart past death + Necron start; "...." behind it
                say("You have done it, you destroyed the factory...")
                say("But you have nowhere to hide anymore!")
                say("YOU ARE FACE TO FACE WITH GOLDOR!")
            }
            if (n >= goldor.killAt) die()
        }
        goldor.barTick(n)
        // Frenzy: n%10==7 (main), 2-14 blocks from him
        if (deadAt < 0 && n % 10 == 7) Sim.forEachPlayer { p ->
            val d = p.position().distanceTo(goldor.position)
            if (Masks.ghost || p.isSpectator || p.isCreative || d !in 2.0..14.0) frenzyHits = 0
            else {
                // kill's death line (killer Goldor) before that tick's Frenzy line; mask can save
                val hit = ++frenzyHits
                if (hit >= 3) { Masks.hit(p, "Goldor"); frenzyHits = 0 }
                // ramps over consecutive hits (2,849 -> 44,323.9 -> 54,925.9 main; small then 44k-60k). format: commas, 1dp, none if whole
                val r = kotlin.random.Random
                var dmg = when (hit) { 1 -> 2_000.0 + r.nextDouble(11_000.0); 2 -> 44_000.0 + r.nextDouble(4_000.0); else -> 52_000.0 + r.nextDouble(8_000.0) }
                dmg = if (r.nextInt(100) < 40) Math.floor(dmg) else Math.round(dmg * 10) / 10.0
                Sim.chat("§cGoldor's§r§7 Frenzy hit you for §r§c${StormFx.dmg(dmg)}§r§7 damage.")
                Sim.sound(SoundEvents.GENERIC_EXPLODE, 0.5f, 0.49f)
                Sim.sound(SoundEvents.PLAYER_HURT, 1f, 1f)
            }
        }
        // core floor goes 2t before Necron 1st line (anims-p3.json p3end, dt -2)
        if (deadAt >= 0 && p3endAt < 0 && n >= deadAt + NECRON_AFTER - 2 && !P3Sim.p3Only) { p3endAt = n; Blocks.play("p3end") }
        if (deadAt >= 0 && necronAt < 0 && n >= deadAt + NECRON_AFTER) {
            necronAt = n
            // Stop After Goldor: ends run like menu Stop; ends recording too, else grows until next start
            if (P3Sim.p3Only) { Fight.later(1, "stop after goldor") { Sim.note("Goldor done: stopped §7(Stop After Goldor)."); Fight.end() }; return }
            handOff = true
        }
    }

    private fun die() {
        deadAt = n
        say("....")
        goldor.die()
    }

    companion object {
        const val LEAD_IN = 3 // phase ticks before "Who dares" after Storm death (S1 levers live)

        // death -> Necron 1st line 62 (p10-p90 62-67, 153 post-update in-flight kills); "...." -> forgive 52 (all 182). both 82 pre-update
        const val NECRON_AFTER = 62
        const val FORGIVE_AFTER = 52

        // feet, y106-146, 1-block gaps at gates. samples: S1 z121.5 never hit, x89.3/114.3 safe (takes east strip + S4/S1 corner);
        // S2 hit z122.30, safe 146.3; S3 x17.7 hit, 18.45/-6.7 safe (north strip W of gate 2/3 is S3); S4 hit z49.70/26.3, safe 50.33;
        // y145 hit, 146 + 105.9 never
        val DT_ZONES: List<Pair<Int, AABB>> = listOf(
            1 to AABB(90.0, 106.0, 26.0, 114.0, 146.0, 121.0),
            2 to AABB(20.0, 106.0, 122.0, 114.0, 146.0, 146.0),
            3 to AABB(-6.0, 106.0, 51.0, 18.0, 146.0, 146.0),
            4 to AABB(-6.0, 106.0, 26.0, 90.0, 146.0, 50.0),
        )

        fun dtZone(v: Vec3): Int = DT_ZONES.firstOrNull { it.second.contains(v) }?.first ?: -1

        // core entered (DungeonSplits.everyoneInCore)
        val CORE_BOX = AABB(39.0, 0.0, 54.0, 71.0, 155.5, 118.0)
        // in front of core door: never DT
        val STRIP = AABB(45.0, 100.0, 50.0, 65.0, 160.0, 54.5)
        val GATE_BOXES = arrayOf(AABB.ofSize(Vec3.ZERO, 0.0, 0.0, 0.0), AABB(93.0, 113.0, 121.0, 108.0, 138.0, 125.0), AABB(16.0, 113.0, 125.0, 20.0, 138.0, 140.0), AABB(1.0, 113.0, 48.0, 16.0, 138.0, 52.0))
        val GATE_CENTRES = arrayOf(Vec3.ZERO, Vec3(100.0, 118.0, 122.5), Vec3(17.5, 118.0, 132.0), Vec3(8.0, 118.0, 49.5))
    }

    // plain wither, unarmoured all phase (hp 1000/300000). floating greatswords = invisible golden-sword giants at S4/S1 corner
    class Goldor {
        private var boss: BossWither? = null
        private val giants = ArrayList<Giant>()
        // track distance from S4/S1 corner
        var s = START_S
        // still on S4 line from start: counts as S1 for DT
        var firstLap = true
        private var speed = WALK
        private var sprintTo = -1.0
        private var sprintFrom = -1
        private var sprintSec = 0
        var flying = false
            private set
        var arrived = false
            private set
        private var dead = false
        private var flyAt = 0
        private var nextHurt = 0
        private var pos = Vec3.ZERO
        // armoured (hp 1) on track ~2/3 runs, from 1-7t after spawn
        private val armouredRun = kotlin.random.Random.nextInt(36) < 23
        private val armourAt = 1 + kotlin.random.Random.nextInt(7)
        private var armourOffAt = Int.MAX_VALUE
        private var spawnedN = 0
        // giants appear n 11-19, then orbit
        private val giantsAt = 11 + kotlin.random.Random.nextInt(9)
        private var giantAngle = 0.0
        var killAt = Int.MAX_VALUE
            private set
        val position: Vec3 get() = pos

        fun spawn(n: Int, bar: Boolean = true) {
            firstLap = START_S + walkDist(n) < LOOP
            s = (START_S + walkDist(n)) % LOOP
            pos = trackPos(s)
            spawnedN = n
            boss = BossWither("Goldor", pos, inv = 0, armoured = false)
            if (bar) BossBar.show("§c§lGoldor", 1f)
        }

        private fun spawnGiants() {
            for (i in 0 until 4) {
                val e = SimGiant(Sim.level)
                e.setNoAi(true); e.isSilent = true; e.isPermanentlyInvulnerable = true; e.setNoGravity(true); e.isInvisible = true
                // vanilla clears mob invisible flag w/o effect -> effect keeps it (no particles)
                e.addEffect(net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.INVISIBILITY, -1, 0, false, false))
                e.setItemSlot(EquipmentSlot.MAINHAND, ItemStack(Items.GOLDEN_SWORD))
                val g = giantPos(i)
                e.snapTo(g.x, g.y, g.z, 0f, 0f)
                giants += Sim.spawn(e)
            }
        }

        // 4 giants 90deg apart, r=3 round Goldor+(2.4,-8,-3.5), ~6deg/t
        private fun giantPos(i: Int): Vec3 {
            val a = Math.toRadians(giantAngle + 90.0 * i)
            return Vec3(pos.x + 2.4 + 3.0 * Math.cos(a), pos.y - 8.0, pos.z - 3.5 + 3.0 * Math.sin(a))
        }

        private fun orbitGiants() {
            giantAngle += 6.0
            giants.forEachIndexed { i, e -> val g = giantPos(i); e.snapTo(g.x, g.y, g.z, (giantAngle + 90.0 * i).toFloat(), 0f) }
        }

        fun reArmour() { if (armouredRun) boss?.armour(true) }

        fun remove() { boss?.remove(); boss = null; giants.forEach { it.discard() }; giants.clear() }

        fun sectionEnded(sec: Int, doorN: Int) {
            if (flying || sec !in 1..3) return
            val inIt = if (sec == 1) s >= S1_ENTRY || s < BOUNDS[1] else segment(s) == sec - 1
            // catch-up sprint 48-59t (median ~55) after door
            if (inIt && sprintFrom < 0) { sprintFrom = doorN + SPRINT_LAG_MIN + kotlin.random.Random.nextInt(SPRINT_LAG_SPREAD); sprintSec = sec }
        }

        fun fly(n: Int) {
            if (flying) return
            flying = true
            flyAt = n
            // killed P3Sim.goldorKill after leaving; measured flight start -> "...." median 43, range 17-74
            killAt = n + P3Sim.goldorKill.toInt()
            // armour off 4-14t before "...."
            armourOffAt = killAt - 4 - kotlin.random.Random.nextInt(11)
        }

        // main aura all P3: ~1.34 angry_villager/t, 1-2 singles (count 1, speed 1.0, no offset), 3-6 blocks off in x/z, y feet+0.5 (~119.5)
        private fun aura() {
            val k = if (kotlin.random.Random.nextDouble() < 0.34) 2 else 1
            repeat(k) {
                val a = kotlin.random.Random.nextDouble() * Math.PI * 2
                val r = 3.0 + kotlin.random.Random.nextDouble() * 3.0
                Sim.level.sendParticles(net.minecraft.core.particles.ParticleTypes.ANGRY_VILLAGER, pos.x + Math.cos(a) * r, pos.y + 0.5, pos.z + Math.sin(a) * r, 1, 0.0, 0.0, 0.0, 1.0)
            }
        }

        // killed: stops in place, no death anim; stays well into P4
        fun die() { dead = true }

        // 1.0 until he leaves, down as party hits, 0 at kill. resent ~1/s -> 20t steps (e.g. 1.0, .86, .29, .25, .21, 0)
        fun barTick(n: Int) {
            // full until ~3t before "...." (-17..+12), 0 ~9t after (0..17)
            if (!flying || killAt == Int.MAX_VALUE) return
            val dropAt = killAt - 3
            val zeroAt = killAt + 9
            if (n < dropAt) return
            if (n >= zeroAt) { if (!barZeroed) { barZeroed = true; BossBar.progress(0f) }; return }
            if ((n - dropAt) % 4 == 0) BossBar.progress(0.35f * (zeroAt - n) / (zeroAt - dropAt))
        }
        private var barZeroed = false

        fun tick(phase: GoldorPhase) {
            val boss = boss ?: return
            val n = phase.n
            if (dead) return
            aura()
            if (armouredRun && n == spawnedN + armourAt) boss.armour(true)
            if (n >= armourOffAt) { armourOffAt = Int.MAX_VALUE; boss.armour(false) }
            if (n >= giantsAt && giants.isEmpty()) spawnGiants()
            if (flying) {
                if (n >= nextHurt) {
                    nextHurt = n + 2 + kotlin.random.Random.nextInt(11)
                    Sim.players().forEach { it.connection.send(net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket(boss.e)) }
                }
                if (!arrived) {
                    val to = CORE_POINT.subtract(pos)
                    val d = to.horizontalDistance()
                    val step = minOf(FLY, d)
                    pos = Vec3(pos.x + to.x / d.coerceAtLeast(1e-6) * step, maxOf(CORE_POINT.y, pos.y - 0.03), pos.z + to.z / d.coerceAtLeast(1e-6) * step)
                    if (d <= FLY) arrived = true
                } else {
                    // into core: 0.4/t to just inside door, then 0.07 walk
                    val v = if (pos.z < CORE_IN_Z) 0.4 else 0.07
                    pos = Vec3(pos.x + (CORE_IN_X - pos.x).coerceIn(-0.1, 0.1), maxOf(116.75, pos.y - 0.006), pos.z + v)
                }
            } else {
                if (sprintFrom in 0..n && sprintTo < 0) {
                    // only if still in segment: may have walked on during lag
                    val sec = sprintSec
                    val inIt = if (sec == 1) s >= S1_ENTRY || s < BOUNDS[1] else segment(s) == sec - 1
                    if (inIt) { sprintTo = SPRINT_TO[sec - 1]; speed = SPRINT }
                    sprintFrom = -1
                }
                if (sprintTo >= 0) {
                    // distance across loop seam (sprint S4 line -> S1)
                    val left = ((sprintTo - s) % LOOP + LOOP) % LOOP
                    if (left <= SPRINT) { s = sprintTo; sprintTo = -1.0; speed = WALK } else s += SPRINT
                } else s += walkStep(n) // age = phase n as spawn placed him
                if (s >= LOOP) firstLap = false
                s %= LOOP
                pos = trackPos(s)
            }
            val yaw = when {
                arrived -> 0f
                flying -> Math.toDegrees(Math.atan2(-(CORE_POINT.x - pos.x), CORE_POINT.z - pos.z)).toFloat()
                else -> yaw()
            }
            boss.moveTo(pos, pos.add(-Math.sin(Math.toRadians(yaw.toDouble())), 0.0, Math.cos(Math.toRadians(yaw.toDouble()))))
            if (giants.isNotEmpty()) orbitGiants()
        }

        private fun yaw(): Float {
            return when (segment(s)) { 0 -> 0f; 1 -> 90f; 2 -> 180f; else -> -90f }
        }

        companion object {
            const val WALK = 0.06
            // first ~194t: 0.048 (measured 0.034-0.061), then 0.06
            const val SLOW_WALK = 0.048
            const val SLOW_TICKS = 194
            fun walkStep(age: Int) = if (age < SLOW_TICKS) SLOW_WALK else WALK
            fun walkDist(age: Int) = if (age <= SLOW_TICKS) SLOW_WALK * age else SLOW_WALK * SLOW_TICKS + WALK * (age - SLOW_TICKS)
            const val SPRINT_LAG_MIN = 48
            const val SPRINT_LAG_SPREAD = 12
            const val SPRINT = 0.60
            const val FLY = 0.80
            private val CORNERS = listOf(Vec3(99.55, 119.0, 40.0), Vec3(99.55, 119.0, 131.7), Vec3(8.4, 118.5, 131.7), Vec3(8.4, 118.0, 40.0))
            // measured y: S1 119, S2 118.1-118.9, S3 118, S4 rising 118.1 -> 119
            private val Y_FROM = doubleArrayOf(119.0, 118.5, 118.0, 118.1)
            private val Y_TO = doubleArrayOf(119.0, 118.5, 118.0, 119.0)
            val BOUNDS = doubleArrayOf(0.0, 90.7, 182.1, 272.8, 364.2)
            const val LOOP = 364.2
            // (80,119,40) at "Who dares", 19.5 before S1 corner
            const val START_S = 344.7
            const val S1_ENTRY = 361.5 // catch-up S1 start, measured between x95.5 (s360.2) and 98 (362.7)
            // sprint end at corner; last sprint samples S2 s90.1-91.4, S3 181.8-182.0 (+<=0.6), S4 few (273.5-276.5)
            val SPRINT_TO = doubleArrayOf(91.2, 182.3, 272.8)
            // alive at core point -> in along x ~53.4-53.8, fast until z ~55.8-56.4
            val CORE_POINT = Vec3(53.6, 117.0, 40.0)
            const val CORE_IN_X = 53.6
            const val CORE_IN_Z = 56.0

            fun segment(s: Double): Int { var i = 0; while (i < 3 && s >= BOUNDS[i + 1]) i++; return i }

            fun trackPos(s: Double): Vec3 {
                val i = segment(s)
                val f = ((s - BOUNDS[i]) / (BOUNDS[i + 1] - BOUNDS[i])).coerceIn(0.0, 1.0)
                val a = CORNERS[i]; val b = CORNERS[(i + 1) % 4]
                return Vec3(a.x + (b.x - a.x) * f, Y_FROM[i] + (Y_TO[i] - Y_FROM[i]) * f, a.z + (b.z - a.z) * f)
            }
        }
    }

    // vanilla deletes monsters in peaceful sim world (as with SimWither)
    class SimGiant(level: net.minecraft.world.level.Level) : Giant(EntityTypes.GIANT, level) {
        override fun checkDespawn() {}
    }

    // own lever blocks: click handled by us, no redstone
    fun leverAt(pos: BlockPos): Station? = stations.firstOrNull { it.lever == pos }

    // left: credits w/o moving lever or click sound. Hypixel processes left click twice: credit, lever block, then already-done refusal
    fun pullLever(st: Station, by: String, left: Boolean = false) {
        val lever = st.lever ?: return
        if (holding) return
        if (st.done) { if (by == Sim.me) refuseLever(lever, left); return }
        if (st.section != section) { if (by == Sim.me && !left) SimItems.vanillaLeverToggle(lever); return }
        val nowOn = !(Blocks.get(lever)?.takeIf { it.hasProperty(LeverBlock.POWERED) }?.getValue(LeverBlock.POWERED) ?: false)
        if (!left) Blocks.get(lever)?.takeIf { it.hasProperty(LeverBlock.POWERED) }?.let { Blocks.set(lever, it.setValue(LeverBlock.POWERED, nowOn)) }
        complete(st, by)
        if (!left) Sim.sound(SoundEvents.LEVER_CLICK, 0.3f, if (nowOn) 0.5873016f else 0.4920635f, Vec3.atCenterOf(lever), net.minecraft.sounds.SoundSource.BLOCKS)
        if (left && st.done && by == Sim.me) refuseLever(lever, true)
        // stand renames 1-3t after pull, off 20t grid
        if (st.done) Fight.later(1, "lever stand") { if (Fight.phase === this) st.refreshStands() }
    }

    // "Someone has already activated this lever!" + enderman.teleport (hostile, vol 8, pitch 0). left click never hits use_item_on
    // (which resends block) -> resend lever block
    private fun refuseLever(lever: net.minecraft.core.BlockPos, left: Boolean) {
        Sim.chat("§cSomeone has already activated this lever!")
        Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 8f, 0f, source = net.minecraft.sounds.SoundSource.HOSTILE)
        if (left) sendBlock(lever)
    }

    private fun sendBlock(pos: net.minecraft.core.BlockPos) {
        Sim.player?.connection?.send(net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket(Sim.level, pos))
    }

    fun useTerminal(st: Station) {
        val p = Sim.player ?: return
        // red components 1t after click; no "already using" lock on Hypixel
        if (holding) { Fight.later(1, "term refusal") { Sim.chatStyled("§cThis Terminal doesn't seem to be responsive at the moment.") }; return }
        if (st.done) { Fight.later(1, "term refusal") { Sim.chatStyled("§cThis Terminal has already been completed!") }; return }
        if (st.section != section) { Fight.later(1, "term refusal") { Sim.chatStyled("§cThis Terminal doesn't seem to be responsive at the moment.") }; return }
        // window opens ~always 1t after click on Hypixel, + ping
        Fight.later(1, "term open") { if (!st.done && st.section == section && !holding) Terminals.open(p, st) }
    }

    fun status(): String = when {
        necronAt >= 0 -> "P3 done"
        deadAt >= 0 -> "Goldor dead"
        section == 5 -> "Core open" + if (everyoneInAt >= 0) ", Goldor flying" else ""
        else -> "S$section ${count(section)}/${Station.total(section)}" + (if (!gateDown[section.coerceAtMost(3)] && section <= 3) ", gate up" else "")
    }

    fun gateIsDown(s: Int) = gateDown.getOrElse(s) { true }
}
