package com.engineerclient.splits

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.ModuleManager
import com.adm.utils.Color
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.p3sim.*
import com.engineerclient.party.PartyChat
import com.engineerclient.practice.Recore
import com.engineerclient.storm.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.phys.Vec3

object DungeonSplits : Module(
    name = "Sub Splits",
    category = Category.custom("Engineer Client", 860, 10),
    description = "The blood rush sub splits, room by room; Storm's: his steps with the lightning, every pad read and how late each crush came (and his crush hitbox with Show Crush Info); and Goldor's: each leap into the core after S4 and Goldor starting to move. The splits themselves are in Splits; every other section's sub splits and the Scorecard are in Devgineer Client.",
    key = null,
) {
    private val tracker = SplitTracker(); private val subs = SubSplitTracker(); private val blood = BloodRunDetail()
    private val core = SplitRunCore(tracker, subs, blood)
    private val moments = BossMoments(); private val storm = StormDetail(); private val crushView = StormCrushView()
    private val goldorCore = GoldorCore(); private val watchedMobs = HashSet<Int>()
    private val serverTicks get() = F7Boss.ticks; private fun now() = Stamp(System.currentTimeMillis(), serverTicks)

    private var bestsF7 by StringSetting("Sub Split Bests F7", "", 2048, desc = "", placeholder = "").hide()
    private var bestsM7 by StringSetting("Sub Split Bests M7", "", 2048, desc = "", placeholder = "").hide()
    private var recentF7 by StringSetting("Recent Splits F7", "", 8192, desc = "", placeholder = "").hide()
    private var recentM7 by StringSetting("Recent Splits M7", "", 8192, desc = "", placeholder = "").hide()

    private val bloodHud: HUDSetting = registerSetting(HUD("BR Sub Split", "What happened inside Blood Rush, room by room.", true, 780, 229, 0.9f) { ex ->
        SplitTable.draw(mc, this, if (ex) listOf("§70.52s §8| \t§c1.73s \t§5Hallway: \t§62.31s", "\t§411.73s \t§dDino: \t§622.31s")
        else if (bloodHideInBoss.enabled && DungeonUtils.inBoss) emptyList() else blood.lines(bloodLevel.value, now(), totalRow.enabled))
    }.withStateHash { core.bloodHash(bloodHideInBoss.enabled) })
    private val bloodLevel: SelectorSetting<BloodRunDetail.Level> = registerSetting(SelectorSetting("Blood Rush Detail", BloodRunDetail.Level.COMPACT, desc = "How much the Blood Rush sub-split HUD shows. Debug adds every extra moment known about it.")).withDependency { bloodHud.value.enabled }
    private val totalRow: BooleanSetting = registerSetting(BooleanSetting("Blood Rush Total Row", true, desc = "The averages row at the bottom of the compact blood rush splits.")).withDependency { bloodHud.value.enabled && bloodLevel.value == BloodRunDetail.Level.COMPACT }
    private val bloodHideInBoss: BooleanSetting = registerSetting(BooleanSetting("Blood Rush Hide In Boss", false, desc = "Hides the blood rush sub splits once you are in the boss.")).withDependency { bloodHud.value.enabled }

    enum class StormLevel { COMPACT, DETAILED }
    private val stormDone = EngineerHudCache.linesHash { stormLines() }
    private val stormHud = registerSetting(HUD("Storm Sub Split", "Storm's phase: each step (Opening, Crush, Pin, Flight, Crush, Kill, Animation) graded, and under each what happened in it - Giga Lightning, his lightning line, leaving his spot, every pad read, each crush with the pillar and whether it came on the first check it could, breaking free, reaching Yellow. Shown until the run ends.", true, 330, 10, 0.9f) { ex ->
        SplitTable.draw(mc, this, if (ex) listOf("§bStorm §f41.30s", "§aOpening §732.40s", " §8· §eGiga Lightning §726.00s", " §8· §eLightning line §727.45s", " §8· §5Purple pad §7read 1 §729.95s", " §8· §bLeft his spot §8(4.95s after the line) §732.40s", "§6Crush §a0.55s", " §8· §6Crushed by §5Purple §8t660 §a(first check) §733.00s", "§cPin §a0.10s", "§bFlight §e4.50s", " §8· §eReached Yellow §737.60s", "§6Crush §a0.95s", "§cKill §a0.15s", "§aAnimation §73.10s") else stormLines())
    }.withStateHash { EngineerHudCache.countWhile(tracker.counting(SplitTracker.STORM) || subs.counting(SplitTracker.STORM), stormDone) })
    private val stormLevel = registerSetting(SelectorSetting("Storm Detail", StormLevel.DETAILED, desc = "Compact: the steps on one line. Detailed: a line per step, with what happened in it under each.")).withDependency { stormHud.value.enabled }
    private val showCrushInfo = registerSetting(BooleanSetting("Show Crush Info", false, desc = "Storm's crush hitbox: from his lightning on, at every 20-tick crush check with him within 5 blocks of a pillar, where the check had him - green if he was inside that pillar's crush zone, red if not, and by how much - and each check in the Storm sub split."))
    private val hitboxSeconds = registerSetting(NumberSetting("Hitbox Seconds", 5, 1..10, 1, desc = "How long each check's hitbox stays up.", unit = "s")).withDependency { showCrushInfo.enabled }
    private val hitboxMargins = registerSetting(BooleanSetting("Hitbox Margins", true, desc = "Over each hitbox, how far in or out of the zone sideways, and how far his head was above or below the pillar's bottom.")).withDependency { showCrushInfo.enabled }
    private val pillarOutline = registerSetting(BooleanSetting("Pillar Outline", true, desc = "The square the hitbox has to fit inside, at the height of the pillar's bottom, with each hitbox.")).withDependency { showCrushInfo.enabled }
    private val insideColor = registerSetting(ColorSetting("Inside Color", Color(85, 255, 85, 0.25f), true, desc = "Hitbox colour when the check had him inside the zone.")).withDependency { showCrushInfo.enabled }
    private val outsideColor = registerSetting(ColorSetting("Outside Color", Color(255, 85, 85, 0.25f), true, desc = "Hitbox colour when the check had him outside it.")).withDependency { showCrushInfo.enabled }

    private fun goldorLines() = if (goldorCore.startTick == null) emptyList() else goldorCore.lines(serverTicks, mc.player?.name?.string, goldorCore.counted(core.aliveNames(mc.player)))
    private val goldorHash = EngineerHudCache.linesHash { goldorLines() }
    private val goldorHud = registerSetting(HUD("Goldor Sub Split", "Watched from S4's start: when each player got into the core, timed from the core opening (teal and negative if they were in before it opened, grey with ~ if they weren't in view just before), and when Goldor started moving. Shown until the run ends.", true, 750, 10, 1f) { ex ->
        SplitTable.draw(mc, this, if (ex) listOf("§eCore", "§7Teammate §3-2.40s", "§fYou §a0.05s", "§7Another §8~0.50s", "§7Last §61.35s", "§eGoldor moved §f1.40s §8(+0.05s after the last in)") else goldorLines())
    }.withStateHash { goldorHash() })

    private val termsDone = EngineerHudCache.linesHash { termLines(termSections()) }
    private val termHud: HUDSetting = registerSetting(HUD("Terminal Sub Split", "How long each terminal section took.", true, 750, 80, 1f) { ex ->
        SplitTable.draw(mc, this, termLines(if (ex) listOf(8_700L to 174L, 7_700L to 154L, 9_100L to 182L, 10_350L to 207L) else termSections()))
    }.withStateHash { EngineerHudCache.countWhile(subs.counting(SplitTracker.TERMS), termsDone) })
    private val termShownSettings: List<BooleanSetting> = (1..4).map { n -> registerSetting(BooleanSetting("Show S$n", true, desc = "Terminal section $n.")).withDependency { termHud.value.enabled } }
    private fun termLines(times: List<Pair<Long, Long>>): List<String> = times.mapIndexedNotNull { i, (ms, ticks) -> if (!termShownSettings[i].value) null else "§6S${i + 1} §a${SplitFormat.seconds(ms)}" + if (com.adm.features.impl.skyblock.Splits.showTickTime) " §8(§7${SplitFormat.seconds(ticks * 50)}§8)" else "" }

    private fun resetRun() { saveTimes(); realRun = true; synchronized(lagSamples) { lagShown = false; lagSamples.clear() }; core.reset(); moments.reset(); goldorCore.reset(); storm.reset(); crushView.reset(); watchedMobs.clear(); coreGoldor = null }

    fun simStart(label: String, termsDone: Int = 0) {
        resetRun(); realRun = false
        val before = { l: String -> (SimSplits.coreName(l)?.let { SimSplits.target(it) } ?: SplitPace.ref(l)?.ms ?: 0L).let { SplitTracker.Clock(it, (it / 50).toInt()) } }
        val head = (1..termsDone).mapNotNull { SplitPace.subRef("terms.s$it") }; val headClock = SplitTracker.Clock(head.sumOf { it.ms }, head.sumOf { it.ticks }.toInt())
        if (label == SplitTracker.TERMS && termsDone == 0) SimSplits.coreName(SplitTracker.STORM)?.let { SimSplits.start(it, ((SimSplits.target(it).takeIf { w -> w > 0 } ?: 41_300L) - StormEnd.LEAD * 50L).coerceAtLeast(0L)) }
        else SimSplits.coreName(label)?.let { SimSplits.start(it, headClock.ms) }
        if (termsDone > 0) {
            val at = now(); tracker.startAt(label, before, at, headClock)
            if (head.size == termsDone) { val back = IntArray(termsDone + 1); for (s in termsDone downTo 1) back[s - 1] = back[s] + head[s - 1].ticks.toInt(); subs.startTerms(termsDone + 1, back.map { Stamp(at.realMs - it * 50L, at.tick - it) }) }
        } else tracker.startAt(label, before)
    }

    fun simStop() { resetRun(); SimSplits.stop() }
    fun install() {
        ClientTickEvents.END_CLIENT_TICK.register {
            val want = enabled || (Recore.enabled && Recore.pasteLast); val on = this in EventBus.activeSubscribers
            if (want && !on) EventBus.subscribe(this) else if (!want && on) EventBus.unsubscribe(this)
            if (keepsTimes && DungeonUtils.inDungeons) EngineerClient.safely("splits look bests") { SplitsLook.recordBests() }
        }
    }

    init {
        bloodHud.value.enabled = false; stormHud.value.enabled = false; goldorHud.value.enabled = false
        on<LevelEvent.Load> { resetRun() }
        on<TickEvent.Server> {
            val ticks = serverTicks; val at = now()
            EngineerClient.mc.execute {
                EngineerClient.safely("sub splits tick") { subs.onServerTick(); sampleLag(at) }
                EngineerClient.safely("storm detail") { storm.onServerTick(ticks); val t = storm.phase(ticks); if (enabled && showCrushInfo.enabled && storm.checking && t != null && StormCrush.isCheck(t)) crushView.check(ticks)?.let { (v, armed) -> storm.onCheck(ticks, v, armed) } }
            }
        }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive; val text = it.chatText; val at = now()
            EngineerClient.mc.execute {
                EngineerClient.safely("splits chat") {
                    if (!DungeonUtils.inDungeons || (P3Sim.inSim && Practice.active)) return@safely
                    if (text.endsWith(F7Boss.RUN_END)) saveTimes()
                    tracker.onChat(text, at); moments.onChat(text, at); subs.onChat(text, at); blood.onChat(text, at); storm.onChat(text, at.tick, DungeonUtils.floor?.name == "M7")
                    if (text == F7Boss.CORE_OPEN) goldorCore.onCoreOpen(at.tick) else if (text.startsWith("[BOSS] Necron: ")) goldorCore.onNecron()
                }
            }
        }
        on<BlockUpdateEvent> { core.onBlockUpdate(pos, old, updated, now()) }
        on<F7Boss.PillarStep> { if (storm.active) { storm.onPillarStep(pillar, tick); crushView.onStep(pillar, tick) } }
        on<TickEvent.End> {
            EngineerClient.safely("sim core splits") { SimSplits.tick() }; if (!DungeonUtils.inDungeons) return@on; val at = now()
            EngineerClient.safely("split bests") { core.recordSplitBests(keepsTimes) { fl, id, v, ms, t -> recordBest(fl, id, v, true); recordRecent(fl, id, SplitPace.Clocks(ms, t)) } }
            core.onTickEnd(level, mc.player, serverTicks, at, moments.watcherHandle?.tick, moments.waitingForWatcher, moments.waitingForCore,
                { x, y, z -> storm.onPosition(serverTicks, x, y, z) }, {}, { subs.onEveryoneInCore(at); moments.onEveryoneInCore(at) }, {},
                { moments.onEveryoneInCore(it); subs.onEveryoneInCore(it) }, { t, _ -> moments.onWatcherMoved(t); subs.onWatcherMoved(t) }, {})
            subs.s4Start?.let { goldorCore.onS4(it.tick) }; if (goldorCore.active) watchCore(level)
        }
        on<EntityEvent.Add> { core.onEntityAdd(entity, mc.level, mc.player, now(), {}, ::necronDead) { if (watchedMobs.add(it.id)) subs.onBloodMobSpawn(now()) } }
        on<RenderExtractEvent> { if (enabled && showCrushInfo.enabled) with(crushView) { render(hitboxSeconds.value, hitboxMargins.enabled, pillarOutline.enabled, insideColor.value, outsideColor.value) } }
        on<EntityEvent.Remove> { core.onEntityRemove(entity, mc.player, now(), ::necronDead) {}; watchedMobs.remove(entity.id) }
    }

    private var coreGoldor: Triple<Int, Vec3, Int>? = null
    private fun watchCore(level: ClientLevel) {
        if (goldorCore.look(serverTicks)) {
            val me = mc.player; val alive = core.aliveNames(me)
            if (me != null && me.name.string in alive) goldorCore.observe(me.name.string, F7Boss.inCore(me.x, me.y, me.z), serverTicks)
            for (m in DungeonUtils.dungeonTeammates) if (m.name in alive && m.name != me?.name?.string) {
                val at = (m.entity?.takeIf { !it.isRemoved } ?: level.players().firstOrNull { it.name.string == m.name })?.positionCodec?.base
                goldorCore.observe(m.name, at?.let { F7Boss.inCore(it.x, it.y, it.z) }, serverTicks)
            }
            for (m in DungeonUtils.dungeonTeammates) if (com.engineerclient.DeadPlayers.isDead(m)) goldorCore.onDeath(m.name, serverTicks)
            me?.name?.string?.let { if (com.engineerclient.DeadPlayers.isDead(it)) goldorCore.onDeath(it, serverTicks) }
            if (Recore.enabled && Recore.pasteLast && !goldorCore.pasted && !mc.hasSingleplayerServer() && !P3Sim.inSim && me != null) {
                val mates = DungeonUtils.dungeonTeammates.filter { it.name != me.name.string }; val ca = goldorCore.counted(alive)
                if (mates.size == 4 && mates.none { it.isDead } && goldorCore.lastIn(ca) != null && goldorCore.openTick != null) { goldorCore.pasted = true; goldorCore.pasteLine(ca)?.let { PartyChat.say(it) } }
            }
        }
        if (goldorCore.openTick == null || goldorCore.goldorMoved != null) return
        val g = coreGoldor ?: run { core.bossWither(level, "Goldor", mc.player)?.let { coreGoldor = Triple(it.id, it.positionCodec.base, serverTicks) }; return }
        val e = level.getEntity(g.first) ?: run { coreGoldor = null; return }
        val at = e.positionCodec.base; if (at == g.second) return
        if (Math.hypot(at.x - g.second.x, at.z - g.second.z).let { it < 8 && it / (serverTicks - g.third).coerceAtLeast(1) > SplitRunCore.GOLDOR_GO }) goldorCore.onGoldorMoved(g.third) else coreGoldor = Triple(e.id, at, serverTicks)
    }

    private fun necronDead(at: Stamp) { if (core.necronDiedAt == null) { core.necronDiedAt = at; if (DungeonUtils.floor?.name?.startsWith("M") == true) subs.onNecronDeath(at) } }

    private fun stormLines(): List<String> {
        val split = tracker.split(SplitTracker.STORM) ?: return emptyList()
        val now = now(); val floor = DungeonUtils.floor?.name; val bests = SubSplitGrades.bestsView(bestsText(floor))
        val steps = subs.forSplit(SplitTracker.STORM); val ids = subs.idsForSplit(SplitTracker.STORM)
        val graded = steps.mapIndexed { i, st ->
            val stop = st.stop ?: now; val ms = stop.realMs - st.start.realMs; val ticks = (stop.tick - st.start.tick).toLong()
            val id = ids.getOrElse(i) { "" }; val real = SubSplitGrades.clock(id) == SubSplitGrades.Clock.REAL
            val g = SubSplitGrades.colour(id, SubSplitGrades.value(id, ms, ticks, (stop.tick - split.start.tick).toLong()), st.stop != null, core.validBest(id, bests[id], floor), floor, st.label.take(2).replace('&', '§'))
            Triple(st, g + SplitFormat.seconds(if (real) ms else ticks * 50), SplitFormat.seconds(if (real) ticks * 50 else ms))
        }
        if (graded.isEmpty()) return emptyList()
        if (stormLevel.value == StormLevel.COMPACT) return listOf("§bStorm: " + graded.joinToString(" §8| ") { it.second })
        val out = mutableListOf("§bStorm §f" + SplitFormat.seconds(((split.stop ?: now).tick - split.start.tick) * 50L))
        val start = storm.start ?: (split.start.tick - 1); val moments = storm.moments()
        fun fmtM(m: StormDetail.Moment) = " §8· ${m.text} §7${StormDetail.secs(m.tick)}"
        for (m in moments) if (start + m.tick < graded[0].first.start.tick) out += fmtM(m)
        graded.forEachIndexed { i, (st, time, other) ->
            out += "${st.label.take(2).replace('&', '§')}${st.label.drop(2)} $time §8(§7$other§8)"
            val end = graded.getOrNull(i + 1)?.first?.start?.tick ?: Int.MAX_VALUE
            for (m in moments) if (start + m.tick in st.start.tick until end) out += fmtM(m)
        }
        return out
    }

    fun pace(now: Stamp = now()) = core.pace(now) { SplitsLook.paceTarget(it, false) }
    private var realRun = true; private val keepsTimes get() = realRun && !P3Sim.inSim && !mc.hasSingleplayerServer()
    private val lagSamples = ArrayDeque<Long>(); private var lagShown = false
    fun termSections() = now().let { n -> subs.forSplit(SplitTracker.TERMS).map { val e = it.stop ?: n; (e.realMs - it.start.realMs) to (e.tick - it.start.tick).toLong() } }
    fun lag(): Long? = synchronized(lagSamples) { lagSamples.minOrNull()?.takeIf { lagShown } }
    private fun sampleLag(at: Stamp) { val ms = core.lag(at) ?: return; synchronized(lagSamples) { lagSamples.addLast(ms); while (lagSamples.size > 20) lagSamples.removeFirst(); if ((lagSamples.minOrNull() ?: 0) >= 50) lagShown = true } }
    fun bestOf(floor: String, id: String) = core.validBest(id, SubSplitGrades.bestsView(bestsText(floor))[id], floor)
    fun recordBest(floor: String, id: String, value: Long, finished: Boolean) {
        if (!finished || !keepsTimes || !SubSplitGrades.canBeBest(id, value, floor) || value >= (bestOf(floor, id) ?: Long.MAX_VALUE)) return
        val bests = SubSplitGrades.parseBests(bestsText(floor)); bests[id] = value
        val text = SubSplitGrades.formatBests(bests); when (floor) { "F7" -> bestsF7 = text; "M7" -> bestsM7 = text; else -> return }; unsaved = true
    }

    private fun recentText(floor: String?) = when (floor) { "F7" -> recentF7; "M7" -> recentM7; else -> "" }
    private val recentParsed = HashMap<String, Pair<String, Map<String, List<SplitPace.Clocks>>>>()
    private fun recent(floor: String?) = recentText(floor).split(',').mapNotNull { e ->
        val (k, v) = e.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
        k.trim() to v.split('|').mapNotNull { c -> val (ms, t) = c.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null; SplitPace.Clocks(ms.toLongOrNull() ?: return@mapNotNull null, t.toLongOrNull() ?: return@mapNotNull null) }.toMutableList()
    }.toMap(HashMap())
    private fun recordRecent(floor: String, id: String, c: SplitPace.Clocks) {
        val all = recent(floor); val list = all.getOrPut(id) { mutableListOf() }; list += c; while (list.size > 20) list.removeAt(0)
        val text = all.entries.sortedBy { it.key }.joinToString(",") { (k, v) -> "$k=${v.joinToString("|") { "${it.ms}:${it.ticks}" }}" }
        when (floor) { "F7" -> recentF7 = text; "M7" -> recentM7 = text; else -> return }; unsaved = true
    }
    fun typical(floor: String, label: String): SplitPace.Clocks? {
        val id = SplitPace.SPLIT_IDS[label] ?: return null; val text = recentText(floor)
        val view = recentParsed[floor]?.takeIf { it.first === text }?.second ?: recent(floor).also { recentParsed[floor] = text to it }
        val cache = typicalCache.takeIf { it.first === view } ?: (view to HashMap<String, SplitPace.Clocks?>()).also { typicalCache = it }
        return cache.second.getOrPut(id) {
            val list = view[id]?.takeIf { it.size >= 5 } ?: return@getOrPut null
            fun med(v: List<Long>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
            SplitPace.Clocks(med(list.map { it.ms }), med(list.map { it.ticks }))
        }
    }
    private var typicalCache: Pair<Map<String, List<SplitPace.Clocks>>, HashMap<String, SplitPace.Clocks?>> = emptyMap<String, List<SplitPace.Clocks>>() to HashMap()
    private fun bestsText(floor: String?) = when (floor) { "F7" -> bestsF7; "M7" -> bestsM7; else -> "" }
    private var unsaved = false
    private fun saveTimes() { if (unsaved) { unsaved = false; ModuleManager.configs.firstOrNull { it.modules[name.lowercase()] === this }?.saveModule(this) } }
}
