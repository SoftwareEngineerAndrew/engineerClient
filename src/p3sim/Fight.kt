package com.engineerclient.p3sim

import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.devices.DevArrows
import com.engineerclient.splits.SplitTracker
import com.google.gson.*
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.*
import net.minecraft.resources.Identifier
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.*
import net.minecraft.world.*
import net.minecraft.world.effect.*
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.*
import net.minecraft.world.inventory.*
import net.minecraft.world.item.*
import net.minecraft.world.item.component.*
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks as B
import net.minecraft.world.phys.Vec3
import java.io.File
import java.math.BigInteger
import java.util.*
import java.util.concurrent.*
import kotlin.collections.ArrayDeque
import kotlin.random.Random

object Fight {
    abstract class Phase(val name: String) { var t = 0; open fun start() {}; open fun tick() {}; open fun stop() {}; abstract val restart: Start }
    enum class Start(val label: String) { P1("P1 Maxor"), P2("P2 Storm"), P3("P3 Goldor"), S1("S1"), S2("S2"), S3("S3"), S4("S4"), CORE("Core"), P4("P4 Necron") }

    var phase: Phase? = null; private set; var previous: Phase? = null; private set
    val forcedTerminal: Terminals.Type? get() = P3Sim.forcedTerminal; var refreshPhase = 18; private set; var serverTick = 0; private set
    private val PING_BASE = 698 + Random.nextInt(100); val pingTicks: Int get() = (P3Sim.ping.toInt() + 25) / 50

    private class Queued(val at: Long, val what: String, val epoch: Int, val run: () -> Unit) { val actor = Sim.acting; val all = Sim.toAll; fun go() = Sim.asPlayer(actor, all, run) }
    private var epoch = 0; private val later = ArrayList<Queued>(); private val timed = ArrayList<Queued>()
    fun later(ticks: Int, what: String = "later", run: () -> Unit) { later += Queued((serverTick + ticks.coerceAtLeast(0)).toLong(), what, epoch, run) }

    private val JITTER_Q = arrayOf(0.0 to 0.85, 0.10 to 0.91, 0.50 to 1.0, 0.90 to 1.9, 0.99 to 2.2, 0.998 to 3.5, 1.0 to 8.0)
    fun pingMs(): Double {
        val base = P3Sim.ping.toDouble(); if (base <= 0.0) return 0.0; if (!P3Sim.jitter) return base; val u = Random.nextDouble(); var f = JITTER_Q.last().second
        for (i in 1 until JITTER_Q.size) if (u <= JITTER_Q[i].first) { val (x0, y0) = JITTER_Q[i - 1]; val (x1, y1) = JITTER_Q[i]; f = y0 + (y1 - y0) * (u - x0) / (x1 - x0); break }
        return (base + (f - 1.0) * 33.0).coerceAtLeast(base * 0.5)
    }
    fun afterPing(what: String, run: () -> Unit) = afterMs(pingMs(), what, run)
    fun afterMs(ms: Double, what: String, run: () -> Unit) { val p = phase; if (ms <= 0.0) run() else timed += Queued(System.nanoTime() + (ms * 1e6).toLong(), what, epoch) { if (phase === p) run() } }

    var lastRot: Pair<Float, Float> by perPlayer { 0f to 0f }; private set
    @JvmStatic fun noteUseItem(p: ServerPlayer) { val s = p.level().server; if (s === SimServer.server && s.isSameThread) Sim.asPlayer(p) { lastRot = p.xRot to p.yRot } }
    private val posHistories = HashMap<UUID, ArrayDeque<Pair<Long, Vec3>>>()
    fun seenPos(p: ServerPlayer): Vec3 = Sim.asPlayer(p, Sim.toAll) {
        val live = p.position(); val ms = P3Sim.ping / 2.0; val h = posHistories[p.uuid]; if (ms <= 0.0 || h == null || h.isEmpty()) return@asPlayer live
        val target = System.nanoTime() - (ms * 1e6).toLong(); var prev: Pair<Long, Vec3>? = null
        for (e in h) { if (e.first >= target) { val a = prev ?: return@asPlayer e.second; return@asPlayer a.second.lerp(e.second, ((target - a.first).toDouble() / (e.first - a.first).coerceAtLeast(1)).coerceIn(0.0, 1.0)) }; prev = e }
        val a = prev ?: return@asPlayer live; a.second.lerp(live, ((target - a.first).toDouble() / (System.nanoTime() - a.first).coerceAtLeast(1)).coerceIn(0.0, 1.0))
    }

    fun reset(server: MinecraftServer) {
        PerPlayer.clearAll(); LagRuntime.reset(); serverTick = 0; epoch++; later.clear(); timed.clear(); posHistories.clear(); Practice.exit()
        Terminals.closeAll(); Sim.forEachPlayer { SimItems.reset() }; SimItems.resetShared(); Players.clear(); PartyServer.reset(); phase = null
        BossBar.hide(); Sim.clearEntities(); Sim.command("time set noon"); Sim.command("weather clear"); Blocks.restoreAll(); Devices.showIdle()
    }
    fun stop() {
        phase?.let { EngineerClient.safely("p3sim stop ${it.name}") { it.stop() } }; Sim.players().forEach { it.connection.send(ClientboundClearTitlesPacket(true)) }
        phase = null; epoch++; later.clear(); timed.clear(); Masks.stopped(); Recorder.finish(); Terminals.closeAll(); Sim.forEachPlayer { SimItems.reset() }; SimItems.resetShared(); BossBar.hide()
    }
    fun join(player: ServerPlayer) {
        EngineerClient.safely("ads no advancements") { player.advancements.clearTriggers() }
        val host = SimServer.player; if (host != null && host !== player) { Sim.asPlayer(player) { PartyServer.rosterDirty = true; setup(player); Sim.tp(player, host.x, host.y, host.z, host.yRot, host.xRot) }; return }
        setup(player); if (phase == null) { Sim.tp(player, Spots.LOBBY.x, Spots.LOBBY.y, Spots.LOBBY.z, Spots.LOBBY.yaw, Spots.LOBBY.pitch); later(20, "welcome") { Sim.note("Welcome to ADS, the Advanced Dungeon Simulator. §fRight click the Nether Star§7 (or /ads) for the menu."); if (P3Sim.autoStart) start(Start.P3) } }
    }
    fun leave(player: ServerPlayer) {
        Sim.asPlayer(player) { HotbarLayout.keep(player, save = true); HotbarLayout.forgetGiven() }; (phase as? P1Maxor)?.playerLeft(player); Masks.leftOne(player); Players.forgetFiles(player); posHistories.remove(player.uuid)
        val joiner = !Sim.isHost(player); val c = Players.classOf(player); val theirs = Players.jobsOf(player); val at = player.position(); Players.left(player)
        if (joiner) (phase as? GoldorPhase)?.let { Party.takeOver(it, c, at, theirs) }; PartyServer.left(player); Party.rosterChanged(); if (joiner) Sim.everyone { Sim.note("§e${player.gameProfile.name}§7 left the party.") }
    }
    fun setup(player: ServerPlayer, giveHotbar: Boolean = true) = Sim.asPlayer(player) {
        if (player.gameMode() != GameType.CREATIVE) player.setGameMode(GameType.SURVIVAL); Sim.guardBlocks(); applySpeed(player)
        player.getAttribute(Attributes.KNOCKBACK_RESISTANCE)?.baseValue = 1.0; player.getAttribute(Attributes.STEP_HEIGHT)?.baseValue = 0.6; player.isPermanentlyInvulnerable = true
        player.getAttribute(Attributes.MAX_HEALTH)?.baseValue = 40.0; player.health = 40f; player.getAttribute(Attributes.MAX_ABSORPTION)?.let { if (it.baseValue < 16.0) it.baseValue = 16.0 }; player.absorptionAmount = 16f
        player.removeEffect(MobEffects.SATURATION); player.addEffect(MobEffectInstance(MobEffects.NIGHT_VISION, -1, 1, true, true, false)); player.foodData.setFoodLevel(20); player.foodData.setSaturation(20f)
        if (giveHotbar) SimItems.giveHotbar(player, p3 = phase !is P1Maxor && phase !is P2Storm, start = true)
        if (player.gameMode() != GameType.CREATIVE) { player.removeEffect(MobEffects.INVISIBILITY); player.abilities.flying = false; player.abilities.mayfly = false; player.onUpdateAbilities() }; SimItems.miningEffects(player, force = true)
    }
    private fun resetI4Solver() = later(2, "i4 solver reset") { PartyClient.send("arrowsReset") }; fun resetArrowsDevice() = DevArrows.restart()
    fun speedStat(player: ServerPlayer): Int = Sim.asPlayer(player, Sim.toAll) { P3Sim.speed + (if (P3Sim.phoenix) 0 else 100) + (if (SimItems.idOf(player.getItemBySlot(EquipmentSlot.HEAD)) == "RACING_HELMET") 100 else 0) }
    fun applySpeed(player: ServerPlayer) { val speed = speedStat(player).coerceAtLeast(100); player.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue = speed / 1000.0; player.abilities.setWalkingSpeed(speed / 1000f); player.onUpdateAbilities() }

    @Volatile var lastStart = Start.P3; private set
    fun start(what: Start, practice: Boolean = false) = Sim.asPlayer(null) {
        if (Sim.players().isEmpty()) return@asPlayer; if (!practice) Practice.exit(); lastStart = what; stop(); PartyClient.send("termStart", 0); later.clear(); Sim.clearEntities(); Party.clear()
        Blocks.restoreAll(); Blocks.prepare(what); if (what != Start.P4) Devices.showIdle(); resetI4Solver(); SimItems.rebreak()
        Sim.forEachPlayer { pl -> setup(pl); if (P3Sim.blackCatAtStart && P3Sim.phoenix) { P3Sim.setPhoenix(false); applySpeed(pl) }; Bows.start(); Lava.reset() }
        Masks.reset(); refreshPhase = if (Random.nextInt(36) < 21) 18 else 17; Stats.runStart = if (what == Start.P1) serverTick else -1; previous = null
        val (split, termsDone) = when (what) { Start.P1 -> SplitTracker.MAXOR to 0; Start.P2 -> SplitTracker.STORM to 0; Start.P3, Start.S1 -> SplitTracker.TERMS to 0; Start.S2 -> SplitTracker.TERMS to 1; Start.S3 -> SplitTracker.TERMS to 2; Start.S4 -> SplitTracker.TERMS to 3; Start.CORE -> SplitTracker.GOLDOR to 0; Start.P4 -> SplitTracker.NECRON to 0 }
        if (practice) PartyClient.send("splitsStop") else PartyClient.send("splitsStart", termsDone, split); Recorder.begin(what.label)
        begin(when (what) { Start.P1 -> P1Maxor(); Start.P2 -> P2Storm(); Start.P3 -> StormEnd(); Start.S1 -> if (practice) GoldorPhase(1) else StormEnd(); Start.S2 -> GoldorPhase(2); Start.S3 -> GoldorPhase(3); Start.S4 -> GoldorPhase(4); Start.CORE -> GoldorPhase(5); Start.P4 -> P4Necron() })
    }
    fun begin(p: Phase) { phase?.let { if (it !== p) EngineerClient.safely("p3sim stop ${it.name}") { it.stop() } }; previous = phase; phase = p; p.t = 0; p.start() }
    fun end() { Practice.exit(); stop(); Sim.clearEntities(); Blocks.restoreAll(); Devices.showIdle(); resetI4Solver(); Party.clear(); PartyClient.send("splitsStop"); PartyClient.send("termStart", 0) }

    private fun drainDue(list: ArrayList<Queued>, now: Long, sorted: Boolean) {
        if (list.isEmpty()) return; val due = list.filter { it.at <= now }.let { if (sorted) it.sortedBy { q -> q.at } else it }; if (due.isEmpty()) return
        list.removeAll(due.toSet()); due.forEach { if (it.epoch == epoch) EngineerClient.safely("p3sim ${it.what}") { it.go() } }
    }
    fun tick(server: MinecraftServer) {
        Sim.clearActor(); serverTick++
        for (p in server.playerList.players) { p.connection.send(ClientboundPingPacket(-(PING_BASE + serverTick))); if (p.foodData.foodLevel != 20) { p.foodData.setFoodLevel(20); p.foodData.setSaturation(5f) } }
        drainDue(later, serverTick.toLong(), false); drainDue(timed, System.nanoTime(), true)
        val now = System.nanoTime(); for (pl in Sim.players()) { val h = posHistories.getOrPut(pl.uuid) { ArrayDeque() }; h.addLast(now to pl.position()); while (h.size > 40) h.removeFirst() }
        EngineerClient.safely("p3sim party") { PartyServer.tick() }; EngineerClient.safely("p3sim blocks") { Blocks.tick() }; EngineerClient.safely("p3sim terminals") { Terminals.tick() }; EngineerClient.safely("p3sim items") { SimItems.tick() }
        Sim.forEachPlayer { EngineerClient.safely("p3sim bows") { Bows.tick() } }; Sim.forEachPlayer { pl -> if (P3Sim.lava) EngineerClient.safely("p3sim lava") { Lava.tick(pl) } }
        val p = phase ?: run { Recorder.finish(); SimItems.flushMotion(); return }; if (p is P4Necron) Recorder.finish()
        EngineerClient.safely("p3sim ${p.name}") { p.tick() }; p.t++; if (p !is P4Necron) EngineerClient.safely("p3sim recorder") { Recorder.tick(serverTick) }; SimItems.flushMotion()
    }
}

object Terminals {
    enum class Type(val rows: Int) { ORDER(4), PANES(5), RUBIX(5), STARTS(5), SELECT(6), MELODY(6) }
    fun randomType(): Type = lucky(10, { t: Type -> if (t == Type.MELODY) 1 else 0 }) { Type.entries.filter { it != Type.MELODY || !P3Sim.noMelodies }.random() }
    fun <T> weighted(w: List<Pair<T, Int>>): T { var r = Random.nextInt(w.sumOf { it.second }); for ((v, n) in w) { if (r < n) return v; r -= n }; return w.last().first }
    private fun chance(x: Double) = x.toInt() + if (Random.nextDouble() < x - x.toInt()) 1 else 0
    fun <T> lucky(most: Int, cost: (T) -> Int, draw: () -> T): T { val luck = P3Sim.termLuck; if (luck == 0.0) return draw(); val draws = List(chance(1 + (most - 1) * (Math.abs(luck) / 0.6).coerceAtMost(1.0)).coerceAtLeast(1)) { draw() }; return if (luck > 0) draws.minBy(cost) else draws.maxBy(cost) }
    fun beyond(clicks: Int, worst: Int): Int { val luck = P3Sim.termLuck; val f = ((Math.abs(luck) - 0.4) / 0.6).coerceIn(0.0, 1.0).let { it * it }; return if (f <= 0.0) clicks else chance(clicks + ((if (luck > 0) 1 else worst) - clicks) * f).coerceIn(minOf(1, clicks), maxOf(worst, clicks)) }
    fun named(item: Item, name: String, count: Int = 1, glint: Boolean = false, color: ChatFormatting? = null) = ItemStack(item, count).apply {
        set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle { st -> st.withItalic(false).let { if (color != null) it.withColor(color) else it } }); if (glint) set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
    }
    val FILLER: ItemStack get() = named(Items.STAINED_GLASS_PANE.black(), "").apply { set(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay(true, LinkedHashSet())) }
    private fun item(id: String): Item = BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(id))
    fun open(player: ServerPlayer, station: Station, type: Type? = null) {
        val keep = station.term?.type?.takeIf { Fight.forcedTerminal == null }; val term = Term.create(type ?: keep ?: station.nextType()).also { station.term = it }
        player.openMenu(SimpleMenuProvider({ id, inv, _ -> TerminalMenu(id, inv, term, station) }, Component.literal(term.title))); Sim.sound(SoundEvents.LEVER_CLICK, 0.5f, 1f, source = SoundSource.BLOCKS)
    }

    abstract class Term(val type: Type) {
        abstract val title: String; val size get() = type.rows * 9; val items = Array(type.rows * 9) { FILLER }; var done = false
        abstract fun click(slot: Int, button: Int, input: ContainerInput): Boolean; abstract fun solved(): Boolean; open fun tick(t: Int) {}
        companion object { fun create(t: Type): Term = when (t) { Type.ORDER -> Order(); Type.PANES -> Panes(); Type.RUBIX -> Rubix(); Type.STARTS -> Starts(); Type.SELECT -> Select(); Type.MELODY -> Melody() } }
    }
    class Order : Term(Type.ORDER) {
        override val title = "Click in order!"; private val slots = (11..15) + (20..24); private var next = 1
        init {
            val order = slots.shuffled().toMutableList(); val luck = P3Sim.termLuck
            fun walk() = order.zipWithNext().sumOf { (a, b) -> Math.abs(a % 9 - b % 9) + Math.abs(a / 9 - b / 9) }
            var cost = walk()
            repeat(chance(Math.pow(1500.0, Math.abs(luck)) - 1)) { val i = Random.nextInt(10); val j = Random.nextInt(10); Collections.swap(order, i, j); val c = walk(); if (if (luck > 0) c <= cost else c >= cost) cost = c else Collections.swap(order, i, j) }
            order.forEachIndexed { i, s -> items[s] = named(Items.STAINED_GLASS_PANE.red(), "${i + 1}", i + 1, color = ChatFormatting.GREEN) }
        }
        override fun click(slot: Int, button: Int, input: ContainerInput) = items[slot].let { if (it.item != Items.STAINED_GLASS_PANE.red() || it.count != next) false else { items[slot] = named(Items.STAINED_GLASS_PANE.lime(), "$next", next, color = ChatFormatting.GREEN); next++; true } }
        override fun solved() = next > 10
    }
    class Panes : Term(Type.PANES) {
        override val title = "Correct all the panes!"; private val slots = (11..15) + (20..24) + (29..33)
        init { val on = 15 - beyond(15 - lucky(10, { n: Int -> -n }) { weighted(listOf(0 to 8, 1 to 24, 2 to 36, 3 to 44, 4 to 40, 5 to 16, 6 to 5, 7 to 4, 8 to 3, 9 to 1)) }, 15); val lit = slots.shuffled().take(on).toSet(); slots.forEach { items[it] = pane(it in lit) } }
        private fun pane(on: Boolean) = if (on) named(Items.STAINED_GLASS_PANE.lime(), "On", color = ChatFormatting.GREEN) else named(Items.STAINED_GLASS_PANE.red(), "Off", color = ChatFormatting.RED)
        override fun click(slot: Int, button: Int, input: ContainerInput) = (slot in slots).also { if (it) items[slot] = pane(items[slot].item == Items.STAINED_GLASS_PANE.red()) }
        override fun solved() = slots.all { items[it].item == Items.STAINED_GLASS_PANE.lime() }
    }
    class Rubix : Term(Type.RUBIX) {
        override val title = "Change all to same color!"; private val slots = listOf(12, 13, 14, 21, 22, 23, 30, 31, 32)
        private val cycle = listOf(Items.STAINED_GLASS_PANE.red() to "Red", Items.STAINED_GLASS_PANE.orange() to "Orange", Items.STAINED_GLASS_PANE.yellow() to "Yellow", Items.STAINED_GLASS_PANE.green() to "Green", Items.STAINED_GLASS_PANE.blue() to "Blue"); private val colour = IntArray(45)
        init {
            val want = beyond(lucky(10, { n: Int -> n }) { weighted(listOf(4 to 3, 5 to 4, 6 to 4, 7 to 6, 8 to 7, 9 to 7, 10 to 2)) }, 10)
            if (want >= 4) do { slots.forEach { colour[it] = Random.nextInt(5) } } while (solved() || minClicks() != want)
            else do { val t = Random.nextInt(5); slots.forEach { colour[it] = t }; var left = want; for (s in slots.shuffled()) if (left > 0) { val d = if (left >= 2 && Random.nextBoolean()) 2 else 1; colour[s] = (t + if (Random.nextBoolean()) d else 5 - d) % 5; left -= d } } while (solved() || minClicks() != want)
            slots.forEach(::set)
        }
        private fun set(slot: Int) { val (i, n) = cycle[colour[slot]]; items[slot] = named(i, n, color = ChatFormatting.GREEN) }
        override fun click(slot: Int, button: Int, input: ContainerInput) = (slot in slots).also { if (it) { colour[slot] = (colour[slot] + if (button == 1 && input == ContainerInput.PICKUP) 4 else 1) % 5; set(slot) } }
        override fun solved() = slots.all { colour[it] == colour[slots[0]] }; fun minClicks() = (0 until 5).minOf { t -> slots.sumOf { val f = (t - colour[it] + 5) % 5; minOf(f, 5 - f) } }
    }
    abstract class PickTerm(type: Type, protected val slots: List<Int>) : Term(type) {
        protected val picked = HashSet<Int>(); protected abstract fun want(s: ItemStack): Boolean
        override fun click(slot: Int, button: Int, input: ContainerInput): Boolean { val s = items[slot]; if (slot !in slots || !want(s) || !picked.add(slot)) return false; items[slot] = s.copy().apply { set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true) }; return true }
        override fun solved() = slots.all { !want(items[it]) || it in picked }
    }
    class Starts : PickTerm(Type.STARTS, (10..16) + (19..25) + (28..34)) {
        private val letter = STARTS_POOL.random().second[0]; override val title = "What starts with: '$letter'?"
        init { val right = STARTS_POOL.filter { it.second[0] == letter }; val wrong = STARTS_POOL.filter { it.second[0] != letter }; val n = beyond(lucky(10, { n: Int -> n }) { weighted(listOf(2 to 1, 3 to 5, 4 to 14, 5 to 21, 6 to 32, 7 to 43, 8 to 27, 9 to 20, 10 to 16, 11 to 3, 12 to 4)) }, 16); val picks = (List(n) { right.random() } + List(slots.size - n) { wrong.random() }).shuffled(); slots.forEachIndexed { i, s -> items[s] = named(item(picks[i].first), picks[i].second, color = ChatFormatting.GREEN) } }
        override fun want(s: ItemStack) = s.hoverName.string.startsWith(letter)
    }
    class Select : PickTerm(Type.SELECT, (10..16) + (19..25) + (28..34) + (37..43)) {
        private val target = COLOURS.random(); override val title = "Select all the ${target.title} items!"; private val wanted = target.items.mapTo(HashSet()) { item(it.first) }
        init {
            val families = listOf(target) + (COLOURS - target).shuffled().take(4); val sixes = lucky(10, { s: Set<Colour> -> if (target in s) 1 else 0 }) { families.shuffled().take(3).toSet() }; val mine = beyond(if (target in sixes) 6 else 5, 12); val others = families - target
            val sizes = if (mine == (if (target in sixes) 6 else 5)) families.associateWith { if (it in sixes) 6 else 5 } else (others.mapIndexed { i, c -> c to (28 - mine) / 4 + if (i < (28 - mine) % 4) 1 else 0 } + (target to mine)).toMap()
            val picks = families.flatMap { c -> List(sizes.getValue(c)) { c.items.random() } }.shuffled(); slots.forEachIndexed { i, s -> items[s] = named(item(picks[i].first), picks[i].second, color = ChatFormatting.GREEN) }
        }
        override fun want(s: ItemStack) = s.item in wanted
    }
    class Melody : Term(Type.MELODY) {
        override val title = "Click the button on time!"; private var row = 0; private var lime = 1; private var dir = 1
        private var target = if (P3Sim.firstClickMelody) 1 else lucky(8, ::stepsTo) { Random.nextInt(1, 6) }; private var locked = false; private var lastStep = -1; private var frozen = 0
        init { draw() }
        private fun draw() {
            items.fill(FILLER); val bottom = (LANES + 1) * 9
            for (c in 1..5) { items[c] = named(Items.STAINED_GLASS_PANE.black(), ""); items[bottom + c] = named(Items.STAINED_GLASS_PANE.black(), "") }
            items[target] = named(Items.STAINED_GLASS_PANE.magenta(), ""); items[bottom + target] = named(Items.STAINED_GLASS_PANE.magenta(), "")
            for (r in 0 until LANES) {
                for (c in 1..5) items[(r + 1) * 9 + c] = named(when { r != row -> Items.STAINED_GLASS_PANE.white(); c == lime -> Items.STAINED_GLASS_PANE.lime(); else -> Items.STAINED_GLASS_PANE.red() }, "")
                items[(r + 1) * 9 + 7] = (if (r == row) named(Items.DYED_TERRACOTTA.lime(), "Lock In Slot", color = ChatFormatting.GREEN) else named(Items.DYED_TERRACOTTA.red(), "Row Not Active", color = ChatFormatting.RED)).apply { set(DataComponents.LORE, ItemLore(listOf("Click this button when the Green", "lines up with the Purple!").map { Component.literal(it).withStyle { st -> st.withItalic(false).withColor(ChatFormatting.GRAY) } })) }
            }
        }
        override fun tick(t: Int) { if (t <= 0) { lastStep = -1; return }; if (t % 10 != 0 || t == lastStep) return; lastStep = t; if (frozen > 0) frozen-- else { if (lime + dir !in 1..5) dir = -dir; lime += dir }; if (locked) { val last = target; locked = false; row++; target = lucky(8, ::stepsTo) { ((1..5) - last).random() } }; draw() }
        override fun click(slot: Int, button: Int, input: ContainerInput): Boolean { if (slot % 9 != 7 || slot / 9 !in 1..LANES) return false; if (slot != (row + 1) * 9 + 7 || locked || lime != target) { if (!(locked && slot == (row + 1) * 9 + 7)) frozen = 2; return false }; if (row == LANES - 1) row = LANES else locked = true; return true }
        override fun solved() = row >= LANES; private fun stepsTo(c: Int): Int { var l = lime; var d = dir; var k = 0; while (l != c && k < 10) { if (l + d !in 1..5) d = -d; l += d; k++ }; return k }; companion object { const val LANES = 3 }
    }
    class TerminalMenu(id: Int, inv: Inventory, val term: Term, val station: Station) : ChestMenu(when (term.type.rows) { 4 -> MenuType.GENERIC_9x4; 5 -> MenuType.GENERIC_9x5; else -> MenuType.GENERIC_9x6 }, id, inv, SimpleContainer(term.size), term.type.rows) {
        private val player = inv.player as ServerPlayer; private val opened = Fight.serverTick; private var answeredAt = -1; private val counted = ArrayDeque<Long>(); private var sync: ContainerSynchronizer? = null; private var refilled = false
        init { Terminals.open += this; for (i in 0 until term.size) container.setItem(i, term.items[i].copy()) }
        override fun setSynchronizer(s: ContainerSynchronizer) { sync = s; super.setSynchronizer(object : ContainerSynchronizer by s { override fun sendInitialData(menu: AbstractContainerMenu, items: List<ItemStack>, carried: ItemStack, data: IntArray) { items.forEachIndexed { i, it -> if (i < term.size || !it.isEmpty) s.sendSlotChange(menu, i, it) } } }) }
        fun tick() = Sim.asPlayer(player) {
            if (player.containerMenu !== this) { open -= this; return@asPlayer }; val age = Fight.serverTick - opened; term.tick(age)
            if (Fight.serverTick > answeredAt) { for (i in 0 until term.size) if (!ItemStack.matches(container.getItem(i), term.items[i])) container.setItem(i, term.items[i].copy()); broadcastChanges() }
            if (!refilled && age >= 5) { refilled = true; sync?.sendInitialData(this, slots.map { it.item }, carried, IntArray(0)); player.connection.send(ClientboundSetCursorItemPacket(ItemStack.EMPTY)) }
        }
        override fun clicked(slot: Int, button: Int, input: ContainerInput, p: Player) {
            if (term.done || slot !in 0 until term.size) return
            Fight.afterPing("terminal click") {
                if (player.containerMenu !== this || term.done) return@afterPing
                if (P3Sim.clickLimit) { val at = System.nanoTime(); while (counted.isNotEmpty() && counted.first() <= at - 500_000_000L) counted.removeFirst(); if (counted.size >= 5) return@afterPing; counted.addLast(at) }
                if (!term.click(slot, button, input)) return@afterPing; Sim.sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f, source = SoundSource.BLOCKS); answeredAt = Fight.serverTick
                if (term.solved()) { term.done = true; player.closeContainer(); station.complete(Sim.me); player.connection.send(ClientboundContainerClosePacket(0)) }
            }
        }
        override fun broadcastFullState() = broadcastChanges(); override fun quickMoveStack(p: Player, slot: Int) = ItemStack.EMPTY; override fun stillValid(p: Player) = !term.done; override fun removed(p: Player) { super.removed(p); open -= this }
    }
    private val open = ArrayList<TerminalMenu>(); fun tick() { open.toList().forEach { it.tick() } }
    fun closeAll() { Sim.players().forEach { if (it.containerMenu is TerminalMenu) it.closeContainer() }; open.clear() }
    fun closeFor(station: Station, except: ServerPlayer? = null) { for (p in Sim.players()) if (p !== except && (p.containerMenu as? TerminalMenu)?.station === station) p.closeContainer() }

    class Colour(val title: String, val items: List<Pair<String, String>>)
    val COLOURS = ("white|WHITE|White|bone_meal=Bone Meal|Wool;orange|ORANGE|Orange|orange_dye=Orange Dye;magenta|MAGENTA|Magenta|magenta_dye=Magenta Dye;light_blue|LIGHT BLUE|Light Blue|light_blue_dye=Light Blue Dye;yellow|YELLOW|Yellow|yellow_dye=Dandelion Yellow;lime|LIME|Lime|lime_dye=Lime Dye;pink|PINK|Pink|pink_dye=Pink Dye;gray|GRAY|Gray|gray_dye=Gray Dye;light_gray|SILVER|Silver|light_gray_dye=Light Gray Dye;cyan|CYAN|Cyan|cyan_dye=Cyan Dye;purple|PURPLE|Purple|purple_dye=Purple Dye;blue|BLUE|Blue|lapis_lazuli=Lapis Lazuli;brown|BROWN|Brown|cocoa_beans=Cocoa Bean;green|GREEN|Green|green_dye=Cactus Green;red|RED|Red|red_dye=Rose Red;black|BLACK|Black|ink_sac=Ink Sack").split(';').map { line ->
        val p = line.split('|'); val dye = p[3].split('='); Colour(p[1], listOf("${p[0]}_stained_glass" to "${p[2]} Stained Glass", "${p[0]}_terracotta" to "${p[2]} Stained Clay", "${p[0]}_wool" to p.getOrElse(4) { "${p[2]} Wool" }, dye[0] to dye[1]))
    }
    val STARTS_POOL: List<Pair<String, String>> = ("acacia_door=Acacia Door|apple=Apple|armor_stand=Armor Stand|arrow=Arrow|baked_potato=Baked Potato|beef=Raw Beef|birch_door=Birch Door|blaze_powder=Blaze Powder|blaze_rod=Blaze Rod|bone=Bone|book=Book|bow=Bow|bowl=Bowl|bread=Bread|brewing_stand=Brewing Stand|brick=Brick|bucket=Bucket|cake=Cake|carrot=Carrot|carrot_on_a_stick=Carrot on a Stick|cauldron=Cauldron|chainmail_boots=Chainmail Boots|chainmail_chestplate=Chainmail Chestplate|chainmail_helmet=Chainmail Helmet|chainmail_leggings=Chainmail Leggings|chest_minecart=Storage Minecart|chicken=Raw Chicken|clay_ball=Clay|clock=Watch|coal=Coal|cod=Raw Fish|command_block_minecart=Minecart with Command Block|comparator=Redstone Comparator|compass=Compass|cooked_beef=Steak|cooked_chicken=Roast Chicken|cooked_cod=Cooked Fish|cooked_mutton=Cooked Mutton|cooked_porkchop=Cooked Porkchop|cooked_rabbit=Cooked Rabbit|cookie=Cookie|dark_oak_door=Dark Oak Door|diamond=Diamond|diamond_axe=Diamond Axe|diamond_boots=Diamond Boots|diamond_chestplate=Diamond Chestplate|diamond_helmet=Diamond Helmet|diamond_hoe=Diamond Hoe|diamond_leggings=Diamond Leggings|diamond_pickaxe=Diamond Pickaxe|diamond_sword=Diamond Sword|diamond_horse_armor=Diamond Horse Armor|egg=Egg|emerald=Emerald|enchanted_book=Enchanted Book|ender_eye=Eye of Ender|ender_pearl=Ender Pearl|experience_bottle=Bottle o' Enchanting|feather=Feather|fermented_spider_eye=Fermented Spider Eye|filled_map=Map|fire_charge=Fire Charge|firework_rocket=Firework Rocket|firework_star=Firework Star|fishing_rod=Fishing Rod|flint=Flint|flint_and_steel=Flint and Steel|flower_pot=Flower Pot|furnace_minecart=Powered Minecart|ghast_tear=Ghast Tear|glass_bottle=Glass Bottle|glistering_melon_slice=Glistering Melon|glowstone_dust=Glowstone Dust|gold_ingot=Gold Ingot|gold_nugget=Gold Nugget|golden_apple=Golden Apple|golden_carrot=Golden Carrot|golden_axe=Gold Axe|golden_boots=Gold Boots|golden_chestplate=Gold Chestplate|golden_helmet=Gold Helmet|golden_hoe=Gold Hoe|golden_leggings=Gold Leggings|golden_pickaxe=Gold Pickaxe|golden_shovel=Gold Shovel|golden_sword=Gold Sword|golden_horse_armor=Gold Horse Armor|gunpowder=Gunpowder|hopper_minecart=Minecart with Hopper|ink_sac=Ink Sac|iron_axe=Iron Axe|iron_boots=Iron Boots|iron_chestplate=Iron Chestplate|iron_helmet=Iron Helmet|iron_hoe=Iron Hoe|iron_leggings=Iron Leggings|iron_pickaxe=Iron Pickaxe|iron_shovel=Iron Shovel|iron_sword=Iron Sword|iron_door=Iron Door|iron_horse_armor=Iron Horse Armor|iron_ingot=Iron Ingot|item_frame=Item Frame|jungle_door=Jungle Door|lava_bucket=Lava Bucket|lead=Lead|leather=Leather|leather_boots=Leather Boots|leather_chestplate=Leather Chestplate|leather_helmet=Leather Helmet|leather_leggings=Leather Leggings|magma_cream=Magma Cream|map=Empty Map|melon_seeds=Melon Seeds|melon_slice=Melon|milk_bucket=Milk Bucket|minecart=Minecart|mushroom_stew=Mushroom Stew|mutton=Raw Mutton|name_tag=Name Tag|nether_brick=Nether Brick|nether_star=Nether Star|nether_wart=Nether Wart|oak_boat=Boat|oak_door=Wooden Door|oak_sign=Oak Sign|painting=Painting|paper=Paper|poisonous_potato=Poisonous Potato|polar_bear_spawn_egg=Spawn Egg|porkchop=Raw Porkchop|potato=Potato|potion=Water Bottle|prismarine_crystals=Prismarine Crystals|prismarine_shard=Prismarine Shard|pumpkin_pie=Pumpkin Pie|pumpkin_seeds=Pumpkin Seeds|quartz=Nether Quartz|rabbit=Raw Rabbit|rabbit_foot=Rabbit Foot|rabbit_hide=Rabbit Hide|rabbit_stew=Rabbit Stew|red_bed=Bed|redstone=Redstone|repeater=Redstone Repeater|rotten_flesh=Rotten Flesh|saddle=Saddle|shears=Shears|skeleton_skull=Skull Item|slime_ball=Slime Ball|snowball=Snowball|spider_eye=Spider Eye|spruce_door=Spruce Door|stick=Stick|stone_axe=Stone Axe|stone_hoe=Stone Hoe|stone_pickaxe=Stone Pickaxe|stone_shovel=Stone Shovel|stone_sword=Stone Sword|string=String|sugar=Sugar|sugar_cane=Sugar Cane|tnt_minecart=Minecart with TNT|water_bucket=Water Bucket|wheat=Wheat|wheat_seeds=Seeds|wooden_axe=Wooden Axe|wooden_hoe=Wooden Hoe|wooden_pickaxe=Wooden Pickaxe|wooden_shovel=Wooden Shovel|wooden_sword=Wooden Sword|writable_book=Book and Quill|written_book=Written Book").split('|').map { it.substringBefore('=') to it.substringAfter('=') }
}

object Practice {
    class Task(val id: String, val label: String) { @Volatile var at = -1 }
    @Volatile var mode: String? = null; private set; @Volatile var section = 0; private set; @Volatile var tasks: List<Task> = emptyList(); private set; @Volatile var ticks = 0; private set; @Volatile var endTicks = -1; private set; @Volatile var endMs = 0L; private set; val active get() = mode != null
    class Setup(val name: String, val section: Int, val start: Spots.Spot, val jobs: List<String>, val checkpoints: List<Spots.Spot> = emptyList(), val delay: Double? = null, val item: String? = null, val mines: List<BlockPos> = emptyList(), val restartMs: Long = 250)
    const val FIRST_BOW = "first bow"; private const val BREAKER = "DUNGEONBREAKER"; private const val BONZO = "STARRED_BONZO_STAFF"
    private val HEE3_MINES get() = listOf(15, 16).flatMap { x -> listOf(93, 94).map { BlockPos(x, 122, it) } }
    private fun coded(section: Int, name: String, code: String, item: String?, jobs: List<String>? = null, restartMs: Long = 250, start: Spots.Spot? = null): Setup? {
        val c = PracticeCode.decode(code) ?: return null.also { EngineerClient.logger.warn("[p3sim] practice preset {}: bad code {}", name, code) }
        return Setup(name, section, start ?: c.start ?: return null, jobs ?: P3Plan.allJobs().filter { it in c.jobs }, c.checkpoints, c.delay, item, restartMs = restartMs)
    }
    private var codedPresets: List<Setup>? = null
    private fun codedPresets(): List<Setup> = codedPresets ?: listOfNotNull(
        coded(1, "123", "\$b4RW/r\$6-sy!h8", BREAKER), coded(1, "43 bl", "Pu0y8Q2!sz]64YV!", BREAKER), coded(1, "i3 21", "yq&oxU6Wr3h49kw", BREAKER), coded(1, "i4", "1F?x8!EwzD)T=q", FIRST_BOW, restartMs = 700, start = p(63.07, 127.00, 35.08, -12.25f, -0.99f)),
        coded(2, "ee3", "4VT^EC9D6Qi+=DN9E5yAi", BONZO), coded(2, "cee3", "6tNQ?NDFPO??+/!(m8Y", BONZO, start = p(36.03, 131.00, 139.01, 92.64f, 3.45f)), coded(2, "i2 -> gbl 4", "2)n^DVlEAIg)].{gDhkKGT7", BREAKER), coded(2, "i2 -> 53", "c0Ogu/8N9bm\$+d", BREAKER), coded(2, "i2 -> 2", "AwwF19X[hNEXi4GvPpxJ", BONZO),
        coded(2, "ee2 -> 4 rl", "4VV3(]4y?RkzMM!0O2j8W", BREAKER), coded(2, "ee2 -> 53", "cVx+bCagN)P7c-", BONZO), coded(2, "ee2 -> 23", "cVx+bCagN)P7V}", BREAKER), coded(2, "ee2 -> 53 core", "4VV3(]4y?}3?tk}Z1vXtL", BONZO), coded(2, "ee2 -> 23 core", "4VV3(]4y?}3?s)SzW9E7R", BREAKER, jobs = listOf("S2 T2", "S2 T3")),
        coded(2, "3 -> core", "6qVDsKr0.Ni]JM)q5m4", BREAKER), coded(2, "2 -> core", "6t431)u?S&6POjy(s7/", BREAKER), coded(2, "2 -> 23", "cUIyVshnIF6L[7", BREAKER), coded(2, "5 -> 53", "c6Ecf4/uscbw2n", BREAKER),
        coded(4, "1", "A&XXR!e.OWkVS+.gHRxy", BREAKER), coded(4, "2", "1FiRWUShfWt!!}", BREAKER), coded(4, "3", "1FiRWUShfWt!\$F", BREAKER), coded(4, "4", "1FiRWUShfWt!\$V", BREAKER), coded(4, "bl", "cN^89NinzJlbXT", BREAKER), coded(4, "3 bl", "!4&OC5EOpIxz5%4", BREAKER), coded(4, "4 bl", "!4&OC5EOpIxz8YZ", BREAKER),
        coded(4, "1 -> 2", "1F30?WCBnGmO}}", BREAKER), coded(4, "3 -> 3 bl", "!V8vZu}h7d{Y0r.", BREAKER), coded(4, "3 -> bl", "!V8vZu}h7d{Y0r.", BONZO, jobs = listOf("S4 low lever", "S4 high lever")), coded(4, "4 -> 4 bl", "!gOrno7IArJ3^&j", BREAKER), coded(4, "4 -> bl", "cl7&FG8D3dpRat", BONZO),
    ).also { codedPresets = it }
    @Volatile private var setup: Setup? = null; private val checkpointsNow get() = setup?.checkpoints.orEmpty(); private fun p(x: Double, y: Double, z: Double, yaw: Float, pitch: Float) = Spots.Spot("Start", x, y, z, yaw, pitch)
    fun presets(): List<Setup> {
        val s1 = p(108.20, 120.00, 94.00, -90.41f, 2.79f); val s2 = p(59.47, 120.00, 125.98, -179.50f, 23.01f); val s3e = p(2.00, 109.00, 102.00, -175.24f, 5.83f); val s3c = p(18.70, 121.50, 91.30, 1.15f, -7.73f); val s3f = p(0.97, 109.00, 77.89, 96.99f, 19.23f)
        fun s3(n: String, st: Spots.Spot, item: String, vararg j: String, cps: List<Spots.Spot> = emptyList(), mines: List<BlockPos> = emptyList()) = Setup(n, 3, st, j.toList(), cps, 0.0, item, mines)
        return codedPresets().filter { it.section == 1 } + listOf(Setup("4 3", 1, s1, listOf("S1 T4", "S1 T3"), delay = 3.0), Setup("2 1", 1, s1, listOf("S1 T2", "S1 T1"), delay = 3.0), Setup("ee2", 1, s1, listOf("S1 west lever", "S1 east lever", "gate 1", "S2 Lights"), listOf(Spots.Spot("EE2", 60.53, 132.00, 138.98, 0f)), delay = 3.0)) +
            codedPresets().filter { it.section == 2 } + listOf(Setup("2 -> 1", 2, s2, listOf("S2 T1"), listOf(Spots.Spot("Checkpoint", 69.70, 109.00, 122.43, 0f)), delay = 0.0), Setup("2 -> 3", 2, s2, listOf("S2 T3"), delay = 0.0),
                s3("1 bl", s3e, BREAKER, "S3 T1", "S3 west lever", "S3 east lever"), s3("4 bl", s3e, BREAKER, "S3 T4", "S3 west lever", "S3 east lever", "gate 3"), s3("2 dev", s3e, BREAKER, "S3 T2", "S3 Arrows"), s3("3 dev", s3e, BONZO, "S3 T3", "S3 Arrows", cps = listOf(Spots.Spot("CEE3", 18.70, 121.50, 91.30, 0f))),
                s3("c -> 1", s3c, BREAKER, "S3 T1", mines = HEE3_MINES), s3("c -> 2", s3c, BONZO, "S3 T2", mines = HEE3_MINES), s3("c -> i3 4", s3c, BONZO, "S3 Arrows", "S3 T4", mines = HEE3_MINES), s3("c -> 3 bl", s3c, BREAKER, "S3 T3", "S3 west lever", "S3 east lever", mines = HEE3_MINES), s3("c -> i3 4 bl", s3c, BONZO, "S3 Arrows", "S3 T4", "S3 west lever", "S3 east lever", mines = HEE3_MINES),
                s3("4 -> 4 BL", s3f, BREAKER, "S3 T4", "S3 west lever", "S3 east lever"), s3("4 -> BL", s3f, BONZO, "S3 west lever", "S3 east lever")) + codedPresets().filter { it.section > 3 }
    }
    private val GROUPS = mapOf(
        1 to listOf("Terms" to listOf("123", "2 1", "4 3", "43 bl"), "Devs / EE" to listOf("i4", "i3 21", "ee2")),
        2 to listOf("EE2 ->" to listOf("ee2 -> 23", "ee2 -> 53", "ee2 -> 4 rl", "ee2 -> 23 core", "ee2 -> 53 core"), "i2 ->" to listOf("i2 -> 2", "i2 -> 53", "i2 -> gbl 4"), "To EE3" to listOf("ee3", "cee3"), "Term ->" to listOf("2 -> 1", "2 -> 3", "2 -> 23", "5 -> 53", "2 -> core", "3 -> core")),
        3 to listOf("EE3 ->" to listOf("1 bl", "4 bl", "2 dev", "3 dev"), "CEE3 ->" to listOf("c -> 1", "c -> 2", "c -> i3 4", "c -> 3 bl", "c -> i3 4 bl"), "4 ->" to listOf("4 -> 4 BL", "4 -> BL")),
        4 to listOf("Core ->" to listOf("1", "2", "3", "4"), "Core -> BL" to listOf("bl", "3 bl", "4 bl"), "Term ->" to listOf("1 -> 2", "3 -> 3 bl", "3 -> bl", "4 -> 4 bl", "4 -> bl")),
    )
    fun presetGroups(s: Int): List<Pair<String, List<Setup>>> { val all = presets().filter { it.section == s }; val byName = all.associateBy { it.name }; val groups = GROUPS[s].orEmpty().map { (h, names) -> h to names.mapNotNull { byName[it] } }.filter { it.second.isNotEmpty() }; val listed = groups.flatMapTo(HashSet()) { it.second }; val rest = all.filter { it !in listed }; return if (rest.isEmpty()) groups else groups + ("Other" to rest) }
    fun startPreset(name: String) { presets().firstOrNull { it.name == name }?.let { setup = it; launch(it.name, it.section) } }
    private var ee: P3Plan.EarlyEnter? = null; fun start(s: Int) { setup = null; launch("S$s", s) }
    fun startCustom() {
        val at = customStart; if (at == null || customSection !in 1..4) return Sim.note("Set the custom practice's §fStart Position§7 first (Practice tab).")
        val jobs = (1..4).flatMap { s -> P3Plan.jobsIn(s).filter { it in customJobs } }; Setup("Custom", (jobs.map { sectionOf(it) }.filter { it in 1..4 } + customSection).min(), at, jobs, checkpoints.toList()).let { setup = it; launch(it.name, it.section) }
    }
    private fun launch(m: String, s: Int) {
        mode = m; section = s; tasks = emptyList(); ticks = 0; endTicks = -1; com.engineerclient.practice.TermInfo.simClearTime(); startedMs = System.currentTimeMillis()
        Fight.start(listOf(Fight.Start.S1, Fight.Start.S2, Fight.Start.S3, Fight.Start.S4)[s - 1], practice = true); setup?.mines?.forEach { Blocks.set(it, B.AIR.defaultBlockState()) }; Fight.later(4, "practice blocks back") { SimItems.unbreakAll() }
    }
    @Volatile private var startedMs = 0L; fun noBreaking() = active && System.currentTimeMillis() - startedMs < 150L
    fun restart() { val set = setup; when { set?.name == "Custom" -> startCustom(); set != null -> { setup = set; launch(set.name, set.section) }; section in 1..4 -> start(section) } }
    fun clickRestarts() = active && endTicks >= 0 && System.currentTimeMillis() - endMs >= (setup?.restartMs ?: 250); fun exit() { mode = null; section = 0; setup = null; tasks = emptyList(); endTicks = -1 }
    fun jobs(s: Int) = P3Plan.plan().times.let { times -> P3Plan.allJobs().filter { P3Plan.isMine(it) && (times[it]?.first ?: sectionOf(it)) == s }.sortedBy { times[it]?.second ?: 99.0 } }
    fun practiceJobs(): List<String> = setup?.jobs ?: jobs(section); fun lastSection(): Int = (practiceJobs().map { sectionOf(it) }.filter { it in 1..4 } + section).max()
    fun sectionOf(job: String) = job.removePrefix("gate ").toIntOrNull() ?: job.removePrefix("S").substringBefore(' ').toIntOrNull() ?: 0
    fun startSpot(): Spots.Spot = setup?.start ?: when (val s = section) { 1 -> P3Plan.customSpot("spawn") ?: Spots.p3Start(1); else -> P3Plan.earlyEnters.firstOrNull { it.into == s && (s != 4 || it.on) }?.let { P3Plan.eeSpot(it) } ?: Spots.p3Start(s) }
    @Volatile var startDelay = 0.0; private set; val holdTicks get() = Math.round((setup?.delay ?: startDelay) * 20).toInt()
    fun setStartDelay(v: Double) { startDelay = v.coerceIn(0.0, 5.0); save() }; private var startT = 0
    fun hold(n: Int) { tasks = emptyList(); ticks = -n; endTicks = -1 }; fun holdTick(t: Int, n: Int) { ticks = t - n }
    fun begin(s: Int, t: Int) {
        startT = t; val list = practiceJobs().map { Task(it, if (it.startsWith("gate ")) "Gate" else it.substringAfter(' ').replaceFirstChar { c -> c.uppercase() }) }.toMutableList(); ee = null
        if (setup != null) checkpointsNow.forEachIndexed { i, c -> list += Task("cp $i", if (c.name.startsWith("Checkpoint") || c.name == "set") "Checkpoint ${i + 1}" else c.name) } else { ee = P3Plan.ee(if (s == 4) 5 else s + 1)?.takeIf { it.byYou }; ee?.let { list += Task("ee ${it.key}", it.label) } }
        tasks = list; ticks = 0; endTicks = -1; Sim.note(if (list.isEmpty()) "Practice §f$mode§7: nothing to do in it." else "Practice §f$mode§7: ${list.joinToString("§8, §7") { it.label }}.")
    }
    fun tick(phase: GoldorPhase) {
        if (endTicks >= 0 || tasks.isEmpty()) return; val now = phase.t - startT; ticks = now; val p = Sim.player
        for ((i, task) in tasks.withIndex()) {
            if (task.at >= 0) continue
            val done = when {
                task.id.startsWith("gate ") -> phase.gateIsDown(task.id.removePrefix("gate ").toInt()); task.id.startsWith("ee ") -> p != null && tasks.all { it === task || it.at >= 0 } && ee?.let { onSpot(P3Plan.eeSpot(it), 1.5, p.x, p.y, p.z) } == true
                task.id.startsWith("cp ") -> p != null && tasks.subList(0, i).none { it.id.startsWith("cp ") && it.at < 0 } && checkpointsNow.getOrNull(task.id.removePrefix("cp ").toInt())?.let { onSpot(it, 1.0, p.x, p.y, p.z) } == true; else -> phase.stations.firstOrNull { it.id == task.id }?.done == true
            }; if (done) task.at = now
        }
        if (tasks.all { it.at >= 0 }) { val end = tasks.maxOf { it.at }; ticks = end; endTicks = end; endMs = System.currentTimeMillis(); Sim.note("Practice §f${mode}§7 ${secs(end)}s${Stats.best("Practice $mode", end)}§7: " + tasks.joinToString("§8, §7") { "${it.label} §f${secs(it.at)}" }) }
    }
    private fun onSpot(s: Spots.Spot, r: Double, x: Double, y: Double, z: Double) = (x - s.x).let { it * it } + (z - s.z).let { it * it } <= r * r && Math.floor(y * 100 + 1e-6).toLong() == Math.floor(s.y * 100 + 1e-6).toLong()
    fun secs(ticks: Int) = String.format(Locale.ROOT, "%.2f", ticks / 20.0)
    private val LEAP_SPOTS by lazy {
        val cls = arrayOf(DungeonClass.ARCHER, DungeonClass.BERSERK, DungeonClass.MAGE, DungeonClass.TANK, DungeonClass.HEALER)
        listOf(doubleArrayOf(94.04, 112.0, 99.26, 60.01, -3.13, 93.56, 112.0, 93.29, 103.97, 15.53, 106.77, 122.0, 111.7, 8.3, -19.24, 110.7, 113.0, 75.34, -178.85, 22.77, 108.3, 120.0, 94.01, -90.08, -0.99),
            doubleArrayOf(39.12, 109.0, 139.87, -6.83, 33.13, 40.78, 109.0, 123.3, -176.88, 26.63, 59.46, 120.0, 125.78, -179.76, 22.2, 68.46, 109.0, 125.21, -179.43, 18.33, 24.95, 131.06, 138.57, 90.4, 18.91),
            doubleArrayOf(1.01, 109.0, 77.81, 95.0, 19.81, 15.67, 123.0, 93.65, -90.0, 19.4, 18.7, 121.5, 91.3, 0.58, -4.61, 1.35, 109.0, 112.32, 87.2, 18.41, 0.87, 119.0, 93.41, 89.42, 19.15),
            doubleArrayOf(44.45, 121.0, 31.81, -177.77, 30.98, 67.23, 109.0, 33.09, -178.02, 18.65, 54.53, 115.06, 50.51, -179.57, 2.38, 41.49, 109.0, 33.04, 179.43, 18.16, 72.46, 115.0, 45.79, 0.18, 27.2))
            .map { a -> cls.indices.associate { i -> cls[i] to Spots.Spot(Roles.label(cls[i]), a[i * 5], a[i * 5 + 1], a[i * 5 + 2], a[i * 5 + 3].toFloat(), a[i * 5 + 4].toFloat()) } }
    }
    fun leapSpot(c: DungeonClass) = LEAP_SPOTS[((Fight.phase as? GoldorPhase)?.section ?: section).coerceIn(1, 4) - 1][c]

    @Volatile var customStart: Spots.Spot? = null; @Volatile var customItem: String? = null; private set; @Volatile var customSection = 0; private set
    val customJobs = LinkedHashSet<String>(); val checkpoints = ArrayList<Spots.Spot>(); val leapWaypoints = ArrayList<Spots.Spot>(); @Volatile var menuTab: String? = null; private set; @Volatile var menuSection = 1; private set
    fun sectionAt(x: Double, y: Double, z: Double) = Vec3(x, y, z).let { v -> GoldorPhase.dtZone(v).takeIf { it in 1..4 } ?: GoldorPhase.DT_ZONES.minBy { (_, box) -> box.distanceToSqr(v) }.first }
    fun customJobsIn(s: Int): Set<String> = P3Plan.jobsIn(s).filterTo(HashSet()) { it in customJobs }
    fun setStart(spot: Spots.Spot, item: String? = null) = sectionAt(spot.x, spot.y, spot.z).also { customSection = it; customStart = spot; customItem = item; save() }
    fun toggleJob(job: String) { if (!customJobs.remove(job)) customJobs += job; save() }; fun clearCustom() { customStart = null; customItem = null; customSection = 0; customJobs.clear(); checkpoints.clear(); leapWaypoints.clear(); startDelay = 0.0; save() }
    fun itemKey(s: ItemStack): String? = if (s.isEmpty) null else SimItems.idOf(s) ?: ("name:" + s.hoverName.string)
    fun holdStartItem(player: ServerPlayer) { val set = setup ?: return; val key = (if (set.name == "Custom") customItem else set.item) ?: return; val inv = player.inventory; val slot = (0..8).firstOrNull { val s = inv.getItem(it); if (key == FIRST_BOW) s.item is BowItem else itemKey(s) == key } ?: return; inv.selectedSlot = slot; player.connection.send(ClientboundSetHeldSlotPacket(slot)) }
    fun exportCode() = PracticeCode.encode(PracticeCode.Custom(customStart, customJobs.toSet(), checkpoints.toList(), leapWaypoints.toList(), startDelay))
    fun importCode(code: String): Boolean { val c = PracticeCode.decode(code) ?: return false; customStart = c.start; customItem = null; customSection = c.start?.let { sectionAt(it.x, it.y, it.z) } ?: 0; customJobs.clear(); customJobs += c.jobs; checkpoints.clear(); checkpoints += c.checkpoints; leapWaypoints.clear(); leapWaypoints += c.leaps; startDelay = c.delay; save(); return true }
    fun addLeapWaypoint(spot: Spots.Spot) = if (leapWaypoints.size >= 4) 0 else { leapWaypoints += spot; save(); leapWaypoints.size }; fun removeLeapWaypoint() { if (leapWaypoints.isNotEmpty()) leapWaypoints.removeLast(); save() }
    fun leapWaypoint(i: Int): Spots.Spot? = if (setup?.name == "Custom") leapWaypoints.getOrNull(i) else null; fun addCheckpoint(spot: Spots.Spot) { checkpoints += spot; save() }; fun removeCheckpoint() { if (checkpoints.isNotEmpty()) checkpoints.removeLast(); save() }
    fun saveMenu(tab: String?, section: Int) { if (tab != menuTab || section != menuSection) { menuTab = tab; menuSection = section; save() } }

    private class Saved(val start: List<Double>? = null, val section: Int? = null, val jobs: List<String>? = null, val checkpoints: List<List<Double>>? = null, val startDelay: Double? = null, val leaps: List<List<Double>>? = null, val item: String? = null, val menuTab: String? = null, val menuSection: Int? = null)
    private val gson = GsonBuilder().setPrettyPrinting().create(); private val file get() = File(Minecraft.getInstance().gameDirectory, "config/engineerclient/p3sim-practice.json")
    private fun list(p: Spots.Spot) = listOf(p.x, p.y, p.z, p.yaw.toDouble(), p.pitch.toDouble()); private fun spot(name: String, v: List<Double>) = Spots.Spot(name, v[0], v[1], v[2], v[3].toFloat(), v[4].toFloat())
    fun load() = EngineerClient.safely("p3sim practice load") {
        val f = file; if (!f.exists()) return@safely; val s = gson.fromJson(f.readText(), Saved::class.java) ?: return@safely
        customStart = s.start?.takeIf { it.size >= 5 }?.let { spot("Start", it) }; customSection = s.section ?: 0; customItem = s.item; customJobs.clear(); s.jobs?.let { customJobs += it }; startDelay = s.startDelay ?: 0.0
        checkpoints.clear(); s.checkpoints?.forEachIndexed { i, v -> if (v.size >= 5) checkpoints += spot("Checkpoint ${i + 1}", v) }; leapWaypoints.clear(); s.leaps?.forEachIndexed { i, v -> if (v.size >= 5 && i < 4) leapWaypoints += spot("Leap ${i + 1}", v) }
        menuTab = s.menuTab; menuSection = s.menuSection?.takeIf { it in 1..4 } ?: 1
    }
    private fun save() = EngineerClient.safely("p3sim practice save") { PlayerFiles.writeAtomic(file, gson.toJson(Saved(customStart?.let(::list), customSection, customJobs.toList(), checkpoints.map(::list), startDelay, leapWaypoints.map(::list), customItem, menuTab, menuSection))) }
}

object PracticeCode {
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz!$%&()+-./=?[]^{}"; private val BASE = BigInteger.valueOf(ALPHABET.length.toLong())
    private const val VERSION = 0; private const val X0 = -8.0; private const val Y0 = 0.0; private const val Z0 = -8.0; private const val POS_BITS = 13; private const val YAW_BITS = 11; private const val PITCH_BITS = 10
    class Custom(val start: Spots.Spot?, val jobs: Set<String>, val checkpoints: List<Spots.Spot>, val leaps: List<Spots.Spot>, val delay: Double)
    fun encode(c: Custom): String {
        val w = Bits(); w.put(VERSION, 2); w.put(if (c.start != null) 1 else 0, 1); c.start?.let { w.spot(it, true) }; w.put(Math.round(c.delay * 10).toInt().coerceIn(0, 63), 6)
        val all = P3Plan.allJobs(); val idx = all.indices.filter { all[it] in c.jobs }; val width = bitsFor(all.size); val asList = Bits().apply { gamma(idx.size + 1); idx.forEach { put(it, width) } }
        if (asList.bits.size < all.size) { w.put(1, 1); w.bits += asList.bits } else { w.put(0, 1); all.forEach { w.put(if (it in c.jobs) 1 else 0, 1) } }
        w.gamma(c.checkpoints.size + 1); c.checkpoints.forEach { w.spot(it, false) }; w.put(c.leaps.size.coerceAtMost(4), 3); c.leaps.take(4).forEach { w.spot(it, true) }
        var n = BigInteger.ONE; for (b in w.bits) n = n.shiftLeft(1).or(if (b) BigInteger.ONE else BigInteger.ZERO)
        return StringBuilder().apply { while (n.signum() > 0) { val (q, r) = n.divideAndRemainder(BASE); append(ALPHABET[r.toInt()]); n = q } }.reverse().toString()
    }
    fun decode(code: String): Custom? = runCatching {
        var n = BigInteger.ZERO; for (ch in code.filterNot { it.isWhitespace() }) { val d = ALPHABET.indexOf(ch); require(d >= 0); n = n.multiply(BASE).add(BigInteger.valueOf(d.toLong())) }
        require(n.bitLength() >= 2); val r = Reader((n.bitLength() - 2 downTo 0).map { n.testBit(it) }); require(r.get(2) == VERSION)
        val start = if (r.get(1) == 1) r.spot("Start", true) else null; val delay = r.get(6) / 10.0; val all = P3Plan.allJobs()
        val jobs = if (r.get(1) == 1) List(r.count()) { all[r.get(bitsFor(all.size))] }.toSet() else all.filter { r.get(1) == 1 }.toSet()
        val cps = List(r.count().also { require(it <= 32) }) { r.spot("Checkpoint ${it + 1}", false) }; Custom(start, jobs, cps, List(r.get(3).coerceAtMost(4)) { r.spot("Leap ${it + 1}", true) }, delay.coerceIn(0.0, 5.0))
    }.getOrNull()
    private fun bitsFor(n: Int) = 32 - Integer.numberOfLeadingZeros((n - 1).coerceAtLeast(1))
    private class Bits {
        val bits = ArrayList<Boolean>(); fun put(v: Int, n: Int) { for (i in n - 1 downTo 0) bits += (v shr i) and 1 == 1 }; fun gamma(v: Int) { val n = 32 - Integer.numberOfLeadingZeros(v); put(0, n - 1); put(v, n) }
        fun spot(s: Spots.Spot, facing: Boolean) { listOf(s.x to X0, s.y to Y0, s.z to Z0).forEach { (v, o) -> put(Math.round((v - o) * 32).toInt().coerceIn(0, (1 shl POS_BITS) - 1), POS_BITS) }; if (facing) { put(Math.floorMod(Math.round(s.yaw * 4), 1440), YAW_BITS); put(Math.round((s.pitch.coerceIn(-90f, 90f) + 90f) * 4), PITCH_BITS) } }
    }
    private class Reader(val bits: List<Boolean>) {
        var i = 0; fun get(n: Int): Int { var v = 0; repeat(n) { v = (v shl 1) or (if (bits[i++]) 1 else 0) }; return v }; fun gamma(): Int { var z = 0; while (!bits[i]) { z++; i++ }; require(z < 31); return get(z + 1) }; fun count(): Int = (gamma() - 1).also { require(it <= bits.size - i) }
        fun spot(name: String, facing: Boolean): Spots.Spot { val x = get(POS_BITS) / 32.0 + X0; val y = get(POS_BITS) / 32.0 + Y0; val z = get(POS_BITS) / 32.0 + Z0; if (!facing) return Spots.Spot(name, x, y, z, 0f); val yaw = get(YAW_BITS) / 4f; return Spots.Spot(name, x, y, z, if (yaw > 180f) yaw - 360f else yaw, get(PITCH_BITS) / 4f - 90f) }
    }
}

object P3Plan {
    const val RANDOM = 3; val SKILLS = Roles.PRESETS.take(RANDOM).map { it.name } + "Random" + Roles.PRESETS.drop(RANDOM).map { it.name }
    val THEORETICAL = SKILLS.indexOf("Theoretical"); private val PROTOTYPE_1 = SKILLS.indexOf("Prototype 1"); val NEAR_OPTIMAL = SKILLS.indexOf("Near Optimal")
    class EarlyEnter(val key: String, val label: String, val into: Int, var spot: Vec3, var yaw: Float = 0f, var pitch: Float = 0f) { val owner: DungeonClass? get() = plan().ee[if (into == 6) 5 else into]; val on get() = owner != null; val byYou get() = owner != null && owner == P3Sim.ownClass }
    fun defaultEarlyEnters() = listOf(EarlyEnter("ee2", "EE2", 2, Vec3(60.6, 132.0, 139.0)), EarlyEnter("ee3", "EE3", 3, Vec3(1.9, 109.0, 104.6)), EarlyEnter("ee4", "EE4", 4, Vec3(54.5, 115.06, 50.5)), EarlyEnter("core", "Core", 5, Vec3(54.5, 115.06, 50.5)), EarlyEnter("recore", "Recore", 6, Vec3(54.4, 115.0, 57.6)))

    var skill = 1; private val mine = CopyOnWriteArraySet<String>(); private var mineFor = ""; var botMin = 1.0; var botMax = 9.0; val earlyEnters = defaultEarlyEnters(); var waitForYou = true; var helper = false; var leapGap = 0.5; var coreSort = true
    @Volatile var leapOrder: List<DungeonClass> = emptyList(); private set; private val leapLock = Any(); val ghosts = LinkedHashSet<String>()
    private var custom: ConcurrentHashMap<String, Spots.Spot>? = ConcurrentHashMap(); private fun spots() = custom ?: ConcurrentHashMap<String, Spots.Spot>().also { custom = it }
    private fun customKey(key: String) = "$skill/${P3Sim.ownClass?.name}/$key"
    fun customSpot(key: String): Spots.Spot? = spots()[customKey(key)] ?: defaultSpot(P3Sim.ownClass, key)
    fun hasCustomSpot(key: String) = spots().containsKey(customKey(key)); fun setCustomSpot(key: String, p: Spots.Spot?) { if (p == null) spots().remove(customKey(key)) else spots()[customKey(key)] = p; save() }
    fun defaultSpot(c: DungeonClass?, key: String): Spots.Spot? = preset().defaults["$key/${c?.name}"] ?: preset().defaults[key] ?: when (key) {
        "spawn" -> if (c == DungeonClass.BERSERK) Spots.Spot("Spawn", 63.5, 127.0, 35.5, -11.18f, 0.33f) else earlyDeviceSpawn(c) ?: Spots.Spot("Spawn", 108.3, 120.0, 94.0, 269.6f, 0.57f)
        "ee2" -> Spots.Spot("EE2", 60.5, 132.0, 139.0, 90.47f, 1.64f); "ee3" -> Spots.Spot("EE3", 2.0, 109.0, 102.0, -175.24f, 5.83f); "ee4" -> Spots.Spot("EE4", 54.5, 115.06, 50.5, 179.91f, 0.57f); "core" -> Spots.Spot("Core", 54.5, 115.06, 50.5, 179.91f, 0.57f); "recore" -> Spots.Spot("Recore", 52.5, 115.0, 57.6, -159.12f, 2.63f); else -> null
    }
    private fun earlyDeviceSpawn(c: DungeonClass?): Spots.Spot? { val p = plan(); val dev = listOf("S4 Target", "S3 Arrows").firstOrNull { j -> p.times[j]?.first == 1 && (if (c == P3Sim.ownClass) isMine(j) else p.owners[j]?.contains(c) == true) } ?: return null; val at = Party.STANDS[dev] ?: return null; val (yaw, pitch) = Spots.startLook(dev); return Spots.Spot("Spawn", at.x, at.y, at.z, yaw, pitch) }
    fun eeSpot(e: EarlyEnter): Spots.Spot = customSpot(e.key) ?: (preset().spots[e.key] ?: e.spot).let { Spots.Spot(e.label, it.x, it.y, it.z, e.yaw, e.pitch) }
    fun ghostOn(c: DungeonClass) = c.name in ghosts; fun toggleGhost(c: DungeonClass) { if (!ghosts.remove(c.name)) ghosts += c.name; save() }
    fun preset(): Roles.Preset = Roles.PRESETS[when { skill == RANDOM -> 1; skill > RANDOM -> (skill - 1).coerceAtMost(Roles.PRESETS.size - 1); else -> skill.coerceAtLeast(0) }]
    fun plan(): Roles.Plan = Roles.plan(preset()); fun skillName() = SKILLS[skill.coerceIn(0, SKILLS.size - 1)]
    @Synchronized fun mine(): Set<String> { val key = "$skill/${P3Sim.ownClass}"; if (mineFor != key) { mineFor = key; mine.clear(); mine += ownMine?.takeIf { key == ownMineFor } ?: plan().jobsOf[P3Sim.ownClass].orEmpty() }; return mine }
    fun isMine(job: String) = job in mine(); fun toggle(job: String) { mine(); if (!mine.remove(job)) mine += job; save() }
    fun resetMine() { synchronized(this) { mineFor = "$skill/${P3Sim.ownClass}"; mine.clear(); mine += plan().jobsOf[P3Sim.ownClass].orEmpty() }; val prefix = "$skill/${P3Sim.ownClass?.name}/"; pickMap().keys.removeIf { it.startsWith(prefix) }; stackSet().removeIf { it.startsWith(prefix) }; save() }
    fun chooseSkill(i: Int) { skill = i.coerceIn(0, SKILLS.size - 1); mine(); save() }
    fun ee(into: Int) = earlyEnters.firstOrNull { it.into == into && it.on }; fun isStack(job: String) = (plan().owners[job]?.size ?: 0) > 1
    fun doer(job: String): DungeonClass? = if (isMine(job)) P3Sim.ownClass else picked(job) ?: roleDoer(job)
    fun roleDoer(job: String): DungeonClass? = plan().owners[job]?.firstOrNull { it != P3Sim.ownClass }; fun roleDoerBot(job: String): DungeonClass? = plan().owners[job]?.firstOrNull { !Players.isPlayerClass(it) }

    private var picks: ConcurrentHashMap<String, String>? = ConcurrentHashMap(); private var stacked: MutableSet<String>? = ConcurrentHashMap.newKeySet()
    private fun pickMap() = picks ?: ConcurrentHashMap<String, String>().also { picks = it }; private fun stackSet() = stacked ?: ConcurrentHashMap.newKeySet<String>().also { stacked = it }
    private fun jobKey(job: String) = "$skill/${P3Sim.ownClass?.name}/$job"; private fun picked(job: String): DungeonClass? = pickMap()[jobKey(job)]?.let { n -> Party.CLASSES.firstOrNull { it.name == n && it != P3Sim.ownClass } }
    fun cycleDoer(job: String) { val bots = Party.CLASSES.filter { it != P3Sim.ownClass }; val next = bots[(bots.indexOf(doer(job)) + 1) % bots.size]; if (next == roleDoer(job)) pickMap().remove(jobKey(job)) else pickMap()[jobKey(job)] = next.name; save() }
    fun isStacked(job: String) = if (isStack(job)) "!${jobKey(job)}" !in stackSet() else jobKey(job) in stackSet()
    fun toggleStacked(job: String) { val k = if (isStack(job)) "!${jobKey(job)}" else jobKey(job); if (!stackSet().remove(k)) stackSet() += k; save() }
    fun helperOf(job: String): DungeonClass? = picked(job) ?: roleDoer(job) ?: Party.CLASSES.firstOrNull { it != P3Sim.ownClass }
    fun allJobs(): List<String> = (1..4).flatMap(::jobsIn); fun jobsIn(s: Int): List<String> = Station.all().filter { it.section == s }.map { it.id } + if (s <= 3) listOf("gate $s") else emptyList()
    fun short(job: String) = when { job.startsWith("gate") -> "G"; job in Roles.LEFT.values -> "L"; job in Roles.RIGHT.values -> "R"; else -> job.substringAfter(' ').let { if (it.length > 1 && it[0] == 'T' && it.drop(1).all(Char::isDigit)) it.drop(1) else "D" } }

    fun botOrder(): List<DungeonClass> { val mineClass = P3Sim.ownClass; val order = synchronized(leapLock) { val cur = leapOrder; (cur + Party.CLASSES).distinct().filter { it != mineClass }.also { if (it != cur) leapOrder = it } }; return if (coreSort) coreOrder(order) ?: order else order }
    fun orderFor(c: DungeonClass): List<DungeonClass> { if (c == P3Sim.ownClass) return botOrder(); val o = Party.CLASSES.filter { it != c }; Players.playerOf(c)?.takeIf { !Sim.isHost(it) }?.let { Players.profile(it).order }?.takeIf { it.size == o.size && it.toSet() == o.toSet() }?.let { return it }; return coreOrder(o) ?: o }
    private fun coreOrder(classes: List<DungeonClass>): List<DungeonClass>? = runCatching { com.adm.features.impl.dungeon.LeapMenu.coreSorting(classes.map { DungeonPlayer(Roles.label(it), it, 50, null) }.sortedBy { it.clazz.priority }).toList().map { it.clazz }.filter { it in classes } }.getOrNull()?.takeIf { it.size == classes.size && it.toSet() == classes.toSet() }
    fun cycleSlot(slot: Int, back: Boolean = false) { synchronized(leapLock) { val order = botOrder().toMutableList(); coreSort = false; val i = slot - 1; val j = (i + if (back) order.size - 1 else 1) % order.size; val t = order[i]; order[i] = order[j]; order[j] = t; leapOrder = order.toList() }; save() }

    private class Saved(val skill: Int? = null, val mine: List<String>? = null, val mineFor: String? = null, val botMin: Double? = null, val botMax: Double? = null, val waitForYou: Boolean? = null, val leapGap: Double? = null, val leapOrder: List<String>? = null, val coreSort: Boolean? = null, val spots: Map<String, List<Double>>? = null, val helper: Boolean? = null, val ghosts: List<String>? = null, val custom: Map<String, List<Double>>? = null, val picks: Map<String, String>? = null, val stacked: List<String>? = null)
    private val gson = GsonBuilder().setPrettyPrinting().create(); private val file get() = File(Minecraft.getInstance().gameDirectory, "config/engineerclient/p3sim-plan.json"); private var loaded = false; private var backedUp = false
    fun load() {
        if (loaded) return; loaded = true
        EngineerClient.safely("p3sim plan load") {
            val f = file; if (!f.exists()) return@safely; val s = runCatching { gson.fromJson(f.readText(), Saved::class.java) }.onFailure { PlayerFiles.setAside(f) }.getOrThrow() ?: return@safely
            s.skill?.let { skill = (if (it == PROTOTYPE_1) THEORETICAL else it).coerceIn(0, SKILLS.size - 1) }; if (s.mine != null && s.mineFor != null && s.skill != PROTOTYPE_1) { mine.clear(); mine += s.mine; mineFor = s.mineFor }
            s.botMin?.let { botMin = it }; s.botMax?.let { botMax = it }; s.waitForYou?.let { waitForYou = it }; s.helper?.let { helper = it }; s.leapGap?.let { leapGap = it }; s.coreSort?.let { coreSort = it }
            s.ghosts?.let { ghosts.clear(); ghosts += it }; s.custom?.forEach { (k, v) -> if (v.size >= 5) spots()[k] = Spots.Spot(k, v[0], v[1], v[2], v[3].toFloat(), v[4].toFloat()) }
            s.picks?.let { pickMap().clear(); pickMap() += it }; s.stacked?.let { stackSet().clear(); stackSet() += it }; s.leapOrder?.let { names -> synchronized(leapLock) { leapOrder = names.mapNotNull { n -> Party.CLASSES.firstOrNull { it.name == n } } } }
            s.spots?.forEach { (k, v) -> earlyEnters.firstOrNull { it.key == k }?.let { if (v.size >= 3 && !(k == "ee2" && v == listOf(69.0, 109.0, 124.7))) it.spot = Vec3(v[0], v[1], v[2]); if (v.size >= 5) { it.yaw = v[3].toFloat(); it.pitch = v[4].toFloat() } } }
        }
    }
    fun sharedJson() = JsonObject().apply { addProperty("skill", skill); addProperty("botMin", botMin); addProperty("botMax", botMax); addProperty("waitForYou", waitForYou); addProperty("helper", helper); addProperty("leapGap", leapGap) }
    fun applyShared(o: JsonObject, save: Boolean) { o["skill"]?.let { skill = it.asInt.coerceIn(0, SKILLS.size - 1) }; o["botMin"]?.let { botMin = it.asDouble }; o["botMax"]?.let { botMax = it.asDouble }; o["waitForYou"]?.let { waitForYou = it.asBoolean }; o["helper"]?.let { helper = it.asBoolean }; o["leapGap"]?.let { leapGap = it.asDouble }; if (save) save() }
    private var ownShared: JsonObject? = null; private var partyShared: String? = null; private var ownMine: List<String>? = null; private var ownMineFor: String? = null
    fun receiveShared(o: JsonObject) { if (ownShared == null) { ownShared = sharedJson(); ownMine = mine().toList(); ownMineFor = mineFor }; applyShared(o, false); partyShared = sharedJson().toString() }
    fun leaveParty() { ownShared?.let { applyShared(it, false) }; val om = ownMine; val omf = ownMineFor; if (om != null && omf != null && omf != mineFor) { mine.clear(); mine += om; mineFor = omf }; ownShared = null; partyShared = null; ownMine = null; ownMineFor = null }
    fun partyJson() = JsonObject().apply {
        val m = mine(); add("mine", JsonArray().apply { m.forEach(::add) }); addProperty("mineFor", mineFor); add("order", JsonArray().apply { botOrder().forEach { add(it.name) } })
        add("stacks", JsonObject().apply { m.filter(::isStacked).forEach { j -> helperOf(j)?.let { addProperty(j, it.name) } } }); add("spots", JsonObject().apply { spots().forEach { (k, p) -> add(k, JsonArray().apply { add(p.x); add(p.y); add(p.z); add(p.yaw); add(p.pitch) }) } })
        sharedJson().let { if (partyShared != null && it.toString() != partyShared) add("shared", it) }
    }
    fun save() = EngineerClient.safely("p3sim plan save") {
        val own = ownShared; val keepOwn = own != null && ownMineFor != null && ownMineFor != mineFor
        val s = Saved(own?.get("skill")?.asInt ?: skill, if (keepOwn) ownMine.orEmpty() else mine.toList(), if (keepOwn) ownMineFor else mineFor, own?.get("botMin")?.asDouble ?: botMin, own?.get("botMax")?.asDouble ?: botMax, own?.get("waitForYou")?.asBoolean ?: waitForYou, own?.get("leapGap")?.asDouble ?: leapGap, botOrder().let { leapOrder.map { it.name } }, coreSort, earlyEnters.associate { it.key to listOf(it.spot.x, it.spot.y, it.spot.z, it.yaw.toDouble(), it.pitch.toDouble()) }, own?.get("helper")?.asBoolean ?: helper, ghosts.toList(), spots().mapValues { (_, p) -> listOf(p.x, p.y, p.z, p.yaw.toDouble(), p.pitch.toDouble()) }, HashMap(pickMap()), stackSet().toList())
        file.parentFile.mkdirs(); if (!backedUp && file.exists()) { backedUp = true; file.copyTo(File(file.path + ".bak"), overwrite = true) }; PlayerFiles.writeAtomic(file, gson.toJson(s))
    }
}
