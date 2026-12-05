package com.engineerclient.p3sim

import com.engineerclient.EngineerClient
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.level.GameType
import kotlin.random.Random

// Phase, server tick, delayed actions, player setup. Server thread only; SimServer calls in only for the sim's own server.
object Fight {
    abstract class Phase(val name: String) {
        var t = 0
        open fun start() {}
        open fun tick() {}
        open fun stop() {}
        abstract val restart: Start
    }

    enum class Start(val label: String) {
        P1("P1 Maxor"), P2("P2 Storm"), P3("P3 Goldor"), S1("S1"), S2("S2"), S3("S3"), S4("S4"), CORE("Core"), P4("P4 Necron"),
    }

    var phase: Phase? = null
        private set

    // Phase that handed over automatically (P1 -> P2 ...); null after a menu start.
    var previous: Phase? = null
        private set

    // Menu "Terminals: ..."; null = random.
    val forcedTerminal: Terminals.Type? get() = P3Sim.forcedTerminal

    // Stand-name refresh tick: n%20 = 18 (sent on 19, slightly more common) or 17 (sent on 18); per run.
    var refreshPhase = 18
        private set

    // Server ticks since sim start = ping ids ADM counts as server ticks.
    var serverTick = 0
        private set

    // Ping ids count down from here (recorded ~-700, varies per login).
    private val PING_BASE = 698 + kotlin.random.Random.nextInt(100)

    // Queued action + owner (Sim.asPlayer): a party player's click stays theirs when it lands.
    private class Later(val at: Int, val what: String, val epoch: Int, val run: () -> Unit) {
        val actor = Sim.acting
        val all = Sim.toAll
        fun go() = Sim.asPlayer(actor, all, run)
    }
    // Bumped per stop: actions queued before never run after.
    private var epoch = 0
    private val later = ArrayList<Later>()

    // ticks=0: later this tick. Cleared when a phase starts.
    fun later(ticks: Int, what: String = "later", run: () -> Unit) {
        later += Later(serverTick + ticks.coerceAtLeast(0), what, epoch, run)
    }

    // Player ping in server ticks: delay before server acts on clicks/items.
    val pingTicks: Int get() = (P3Sim.ping.toInt() + 25) / 50

    private class Timed(val dueNs: Long, val what: String, val epoch: Int, val run: () -> Unit) {
        val actor = Sim.acting
        val all = Sim.toAll
        fun go() = Sim.asPlayer(actor, all, run)
    }
    private val timed = ArrayList<Timed>()

    // One sim delay in real ms, sub-tick: setting + Ping Jitter = Hypixel recorded RTT spread (p10 30 / median 33 / p90 63 / p99 73 ms, rare 150+ spikes) as offset from 33 ms median (not scaled by setting). 0 w/o ping.
    fun pingMs(): Double {
        val base = P3Sim.ping.toDouble()
        if (base <= 0.0) return 0.0
        if (!P3Sim.jitter) return base
        val u = Random.nextDouble()
        // quantile table of RTT/median: (cumulative p, factor)
        val q = JITTER_Q
        var f = q.last()[1]
        for (i in 1 until q.size) if (u <= q[i][0]) { val a = q[i - 1]; val b = q[i]; f = a[1] + (b[1] - a[1]) * (u - a[0]) / (b[0] - a[0]); break }
        return (base + (f - 1.0) * 33.0).coerceAtLeast(base * 0.5)
    }
    private val JITTER_Q = arrayOf(
        doubleArrayOf(0.0, 0.85), doubleArrayOf(0.10, 0.91), doubleArrayOf(0.50, 1.0), doubleArrayOf(0.90, 1.9),
        doubleArrayOf(0.99, 2.2), doubleArrayOf(0.998, 3.5), doubleArrayOf(1.0, 8.0),
    )

    fun afterPing(what: String, run: () -> Unit) = afterMs(pingMs(), what, run)

    // Runs at first server tick at/after ms (0 = at once).
    fun afterMs(ms: Double, what: String, run: () -> Unit) {
        val p = phase
        if (ms <= 0.0) run()
        else timed += Timed(System.nanoTime() + (ms * 1e6).toLong(), what, epoch) { if (phase === p) run() }
    }

    // Rotation at HEAD of last handleUseItem, before snap to packet's = last movement packet's rotation; Hypixel aims use_item Jerry-chine with it. Set by UseItemRotSimMixin.
    var lastRot: Pair<Float, Float> by perPlayer { 0f to 0f }
        private set

    @JvmStatic
    fun noteUseItem(p: ServerPlayer) {
        val s = p.level().server
        if (s !== SimServer.server || !s.isSameThread) return
        Sim.asPlayer(p) { lastRot = p.xRot to p.yRot }
    }
    private val posHistories = HashMap<java.util.UUID, java.util.ArrayDeque<Pair<Long, net.minecraft.world.phys.Vec3>>>()

    // Where server sees p: position ~ping/2 ago (checks run on arrived position packets). Live w/o ping.
    fun seenPos(p: ServerPlayer): net.minecraft.world.phys.Vec3 = Sim.asPlayer(p, Sim.toAll) {
        val live = p.position()
        val ms = P3Sim.ping / 2.0
        val posHistory = posHistories[p.uuid]
        if (ms <= 0.0 || posHistory == null || posHistory.isEmpty()) return@asPlayer live
        val target = System.nanoTime() - (ms * 1e6).toLong()
        var prev: Pair<Long, net.minecraft.world.phys.Vec3>? = null
        for (e in posHistory) {
            if (e.first >= target) {
                val a = prev ?: return@asPlayer e.second
                val t = (target - a.first).toDouble() / (e.first - a.first).coerceAtLeast(1)
                return@asPlayer a.second.lerp(e.second, t.coerceIn(0.0, 1.0))
            }
            prev = e
        }
        val a = prev ?: return@asPlayer live
        val t = (target - a.first).toDouble() / (System.nanoTime() - a.first).coerceAtLeast(1)
        a.second.lerp(live, t.coerceIn(0.0, 1.0))
    }

    fun reset(server: MinecraftServer) {
        // new sim: drop last one's timers (they'd sit far ahead of this one's ticks)
        PerPlayer.clearAll()
        LagRuntime.reset()
        serverTick = 0
        epoch++
        later.clear()
        timed.clear(); posHistories.clear()
        // no practice left on from last world (restart would relaunch it; its bots/plan stay off)
        Practice.exit()
        Terminals.closeAll()
        Sim.forEachPlayer { SimItems.reset() }
        SimItems.resetShared()
        Players.clear()
        PartyServer.reset()
        phase = null
        BossBar.hide()
        Sim.clearEntities()
        Sim.command("time set noon")
        Sim.command("weather clear")
        Blocks.restoreAll()
        Devices.showIdle()
    }

    fun stop() {
        phase?.let { EngineerClient.safely("p3sim stop ${it.name}") { it.stop() } }
        // run's leftover title ("The gate will open in 5 seconds!"...) cleared
        Sim.players().forEach { it.connection.send(net.minecraft.network.protocol.game.ClientboundClearTitlesPacket(true)) }
        phase = null
        epoch++
        later.clear()
        timed.clear()
        // revive went w/ queue: ghost back to normal now, not until next start
        Masks.stopped()
        // run file closed w/ fight (stopping server never ticks again)
        Recorder.finish()
        Terminals.closeAll()
        // Dungeonbreaker-broken blocks would regrow into next start's world (gate a later start has open); cooldowns fresh, as masks'.
        Sim.forEachPlayer { SimItems.reset() }
        SimItems.resetShared()
        BossBar.hide()
    }

    fun join(player: ServerPlayer) {
        // Hypixel has no advancements: blaze rod in hotbar would pop "Into Fire" at first tick.
        EngineerClient.safely("ads no advancements") { player.advancements.clearTriggers() }
        // Party joiner (P3Party): own class (its bot removed), set up like host, placed next to them; fight continues (next start includes them).
        val host = SimServer.player
        if (host != null && host !== player) {
            // no class until their game's hello (PartyServer.hello) names one: a stand-in would steal a bot or someone's pick
            Sim.asPlayer(player) {
                PartyServer.rosterDirty = true
                setup(player)
                Sim.tp(player, host.x, host.y, host.z, host.yRot, host.xRot)
            }
            return
        }
        lobby(player)
    }

    private fun lobby(player: ServerPlayer) {
        setup(player)
        if (phase == null) {
            Sim.tp(player, Spots.LOBBY.x, Spots.LOBBY.y, Spots.LOBBY.z, Spots.LOBBY.yaw, Spots.LOBBY.pitch)
            later(20, "welcome") {
                Sim.note("Welcome to ADS, the Advanced Dungeon Simulator. §fRight click the Nether Star§7 (or /ads) for the menu.")
                if (P3Sim.autoStart) start(Start.P3)
            }
        }
    }

    // Party player left: their window + class slot freed (its bot returns next start).
    fun leave(player: ServerPlayer) {
        // their items saved as their hotbar for next arrival (before ghost state + files go)
        Sim.asPlayer(player) { HotbarLayout.keep(player, save = true); HotbarLayout.forgetGiven() }
        // carried crystal back on its stand (else Maxor's side waits forever)
        (phase as? P1Maxor)?.playerLeft(player)
        // ghost state cleared (pending revive too) -> rejoin starts clean
        Masks.leftOne(player)
        Players.forgetFiles(player)
        posHistories.remove(player.uuid)
        val joiner = !Sim.isHost(player)
        val c = Players.classOf(player)
        val theirs = Players.jobsOf(player)
        val at = player.position()
        Players.left(player)
        // their bot back mid-P3 at their spot doing what they left (before roster's own, which would assign role's)
        if (joiner) (phase as? GoldorPhase)?.let { Party.takeOver(it, c, at, theirs) }
        PartyServer.left(player)
        Party.rosterChanged()
        if (!Sim.isHost(player)) Sim.everyone { Sim.note("§e${player.gameProfile.name}§7 left the party.") }
    }

    // Game mode, Hypixel speed, no knockback/hunger, boss hotbar. giveHotbar=false keeps inventory (full run enters boss w/ clear gear; hotbar from run start, ARCHITECTURE 14).
    fun setup(player: ServerPlayer, giveHotbar: Boolean = true) = Sim.asPlayer(player) {
        // Hypixel: SURVIVAL. Blocks kept whole via Sim.guardBlocks + DungeonbreakerSimMixin.
        if (player.gameMode() != GameType.CREATIVE) player.setGameMode(GameType.SURVIVAL)
        Sim.guardBlocks()
        applySpeed(player)
        player.getAttribute(Attributes.KNOCKBACK_RESISTANCE)?.baseValue = 1.0
        player.getAttribute(Attributes.STEP_HEIGHT)?.baseValue = 0.6
        player.isPermanentlyInvulnerable = true
        // Hypixel main: 40 hp + 16 absorption.
        player.getAttribute(Attributes.MAX_HEALTH)?.baseValue = 40.0
        player.health = 40f
        // 26.1.2 clamps absorption to MAX_ABSORPTION (base 0): raise first or 16 -> 0.
        player.getAttribute(Attributes.MAX_ABSORPTION)?.let { if (it.baseValue < 16.0) it.baseValue = 16.0 }
        player.absorptionAmount = 16f
        player.removeEffect(MobEffects.SATURATION)
        // Invulnerable -> never hungry/hurt. Effects as sent on main: night vision amp 1, ambient+visible, no icon (all 88 recorded runs); haste 0 + mining fatigue 255 flags 3 (no icon).
        player.addEffect(MobEffectInstance(MobEffects.NIGHT_VISION, -1, 1, true, true, false))
        player.foodData.setFoodLevel(20); player.foodData.setSaturation(20f)
        // P1/P2 hotbar mid-run there (joiner arriving), else P3's.
        if (giveHotbar) SimItems.giveHotbar(player, p3 = phase !is P1Maxor && phase !is P2Storm, start = true)
        // clear ghost remnants (rejoin keeps saved effects + flight)
        if (player.gameMode() != GameType.CREATIVE) {
            player.removeEffect(MobEffects.INVISIBILITY)
            player.abilities.flying = false; player.abilities.mayfly = false; player.onUpdateAbilities()
        }
        // Haste 0 + Fatigue 255 unless Dungeonbreaker held (main toggles them w/ held slot).
        SimItems.miningEffects(player, force = true)
    }

    // DevArrows (ADM Arrows Device solver) keeps hits/target/complete until world load; sim restart = new P3 -> reset. Also after restore lands: lit emerald -> blue terracotta reads to it as a hit.
    private fun resetI4Solver() = later(2, "i4 solver reset") { PartyClient.send("arrowsReset") }

    fun resetArrowsDevice() = com.engineerclient.devices.DevArrows.restart()

    // Setting excludes Black Cat: +100 (and +100 cap); Phoenix out adds nothing; Racing Helmet +100.
    fun speedStat(player: ServerPlayer): Int = Sim.asPlayer(player, Sim.toAll) {
        val racing = SimItems.idOf(player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD)) == "RACING_HELMET"
        P3Sim.speed + (if (P3Sim.phoenix) 0 else 100) + (if (racing) 100 else 0)
    }

    fun applySpeed(player: ServerPlayer) {
        val speed = speedStat(player)
        player.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue = speed.coerceAtLeast(100).toDouble() / 1000.0
        // abilities packet walk speed (FOV) follows, as Hypixel's
        player.abilities.setWalkingSpeed(speed.coerceAtLeast(100) / 1000f)
        player.onUpdateAbilities()
    }

    // Restart keybind replays this.
    @Volatile var lastStart = Start.P3
        private set

    // From beginning, stopping current. practice = section practice start (Practice); any other start ends practice mode.
    fun start(what: Start, practice: Boolean = false) = Sim.asPlayer(null) { startAll(what, practice) }

    private fun startAll(what: Start, practice: Boolean) {
        if (Sim.players().isEmpty()) return
        if (!practice) Practice.exit()
        lastStart = what
        stop()
        // every game's Term Info from scratch (joiner's only reads chat): phase start says where from
        PartyClient.send("termStart", 0)
        later.clear()
        Sim.clearEntities()
        // bots too: start spawning none (P2, P4 w/ Party Bots off) must not see last run's
        Party.clear()
        Blocks.restoreAll()
        // world as earlier phases leave it; devices 2+3 as pre-terms (not blank till Goldor's line)
        Blocks.prepare(what)
        if (what != Start.P4) Devices.showIdle()
        resetI4Solver()
        SimItems.rebreak()
        Sim.forEachPlayer { pl ->
            setup(pl)
            // Black Cat At Start: every (re)start w/ Black Cat out, else your pet; Pet Rod or Phoenix proc swaps it.
            if (P3Sim.blackCatAtStart && P3Sim.phoenix) { P3Sim.setPhoenix(false); applySpeed(pl) }
            Bows.start()
            Lava.reset()
        }
        Masks.reset()
        refreshPhase = if (kotlin.random.Random.nextInt(36) < 21) 18 else 17
        Stats.runStart = if (what == Start.P1) serverTick else -1
        previous = null
        // Our splits: fresh run from this phase, earlier ones at Pace times. Queued on client before any fight line can arrive (also starts ADM's run).
        val (split, termsDone) = when (what) {
            Start.P1 -> com.engineerclient.splits.SplitTracker.MAXOR to 0
            Start.P2 -> com.engineerclient.splits.SplitTracker.STORM to 0
            Start.P3, Start.S1 -> com.engineerclient.splits.SplitTracker.TERMS to 0
            Start.S2 -> com.engineerclient.splits.SplitTracker.TERMS to 1
            Start.S3 -> com.engineerclient.splits.SplitTracker.TERMS to 2
            Start.S4 -> com.engineerclient.splits.SplitTracker.TERMS to 3
            Start.CORE -> com.engineerclient.splits.SplitTracker.GOLDOR to 0
            Start.P4 -> com.engineerclient.splits.SplitTracker.NECRON to 0
        }
        // practice: no splits (own timer counts); last run's cleared
        if (practice) PartyClient.send("splitsStop") else PartyClient.send("splitsStart", termsDone, split)
        Recorder.begin(what.label)
        // no "Starting in 1 second." (Hypixel has none in P3): SimSplits starts ADM run directly
        val p: Phase = when (what) {
            Start.P1 -> P1Maxor()
            Start.P2 -> P2Storm()
            // from Storm's death: 3.1 s to Goldor's line (post boss update)
            Start.P3 -> StormEnd()
            // S1 practice starts at Goldor's line, you on spawn
            Start.S1 -> if (practice) GoldorPhase(1) else StormEnd()
            Start.S2 -> GoldorPhase(2)
            Start.S3 -> GoldorPhase(3)
            Start.S4 -> GoldorPhase(4)
            Start.CORE -> GoldorPhase(5)
            Start.P4 -> P4Necron()
        }
        begin(p)
    }

    // Next phase taking over automatically (P1 -> P2 -> ...).
    fun begin(p: Phase) {
        phase?.let { if (it !== p) EngineerClient.safely("p3sim stop ${it.name}") { it.stop() } }
        previous = phase
        phase = p
        p.t = 0
        p.start()
    }

    // Menu Stop: everything back to as built.
    fun end() {
        Practice.exit()
        stop()
        Sim.clearEntities()
        Blocks.restoreAll()
        Devices.showIdle()
        resetI4Solver()
        Party.clear()
        // Splits stop too: ours + ADM's cleared as world load would, not left counting. Queued on client like start's to keep order.
        PartyClient.send("splitsStop")
        PartyClient.send("termStart", 0)
    }

    fun tick(server: MinecraftServer) {
        Sim.clearActor()
        serverTick++
        // Hypixel pings every client each server tick; ADM (+ this mod) count those as server ticks (SS, terminal first-click protection, splits). Ids count down from ~-700, never 0 (ADM ignores 0).
        server.playerList.players.forEach { it.connection.send(ClientboundPingPacket(-(PING_BASE + serverTick))) }
        // Food kept full (world on normal difficulty; vanilla hunger stops sprint at 6; Hypixel always 20).
        server.playerList.players.forEach { p -> if (p.foodData.foodLevel != 20) { p.foodData.setFoodLevel(20); p.foodData.setSaturation(5f) } }
        if (later.isNotEmpty()) {
            val due = later.filter { it.at <= serverTick }
            later.removeAll(due.toSet())
            due.forEach { if (it.epoch == epoch) EngineerClient.safely("p3sim ${it.what}") { it.go() } }
        }
        if (timed.isNotEmpty()) {
            val nowNs = System.nanoTime()
            val due = timed.filter { it.dueNs <= nowNs }.sortedBy { it.dueNs }
            timed.removeAll(due.toSet())
            due.forEach { if (it.epoch == epoch) EngineerClient.safely("p3sim ${it.what}") { it.go() } }
        }
        val now = System.nanoTime()
        for (pl in Sim.players()) {
            val h = posHistories.getOrPut(pl.uuid) { java.util.ArrayDeque() }
            h.addLast(now to pl.position())
            while (h.size > 40) h.removeFirst()
        }
        EngineerClient.safely("p3sim party") { PartyServer.tick() }
        // each isolated: one throw must not freeze the phase tick
        EngineerClient.safely("p3sim blocks") { Blocks.tick() }
        EngineerClient.safely("p3sim terminals") { Terminals.tick() }
        EngineerClient.safely("p3sim items") { SimItems.tick() }
        Sim.forEachPlayer { EngineerClient.safely("p3sim bows") { Bows.tick() } }
        Sim.forEachPlayer { pl -> if (P3Sim.lava) EngineerClient.safely("p3sim lava") { Lava.tick(pl) } }
        val p = phase
        if (p == null) { Recorder.finish(); SimItems.flushMotion(); return }
        // run recorder covers P1-P3, stops at Necron; his phase still ticks
        if (p is P4Necron) Recorder.finish()
        EngineerClient.safely("p3sim ${p.name}") { p.tick() }
        p.t++
        if (p !is P4Necron) EngineerClient.safely("p3sim recorder") { Recorder.tick(serverTick) }
        // this tick's knockback straight to player in burst's own tick (SimItems.push)
        SimItems.flushMotion()
    }
}
