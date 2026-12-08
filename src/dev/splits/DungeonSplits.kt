package com.devgineerclient.splits

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.ModuleManager
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.devgineerclient.DevgineerClient
import com.engineerclient.devices.DevSimonSays
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.Witherborn
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.splits.*
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.*
import net.minecraft.world.BossEvent
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.Vec3
import java.util.UUID

object DungeonSplits : Module(
    name = "All Sub Splits",
    category = Category.custom("Devgineer Client", 860, 10),
    description = "A sub-split HUD per section of the run (Engineer Client keeps only the blood rush one), and the Scorecard, on the real and server-tick clocks. The splits themselves are Odin's Splits (Look: Engineer Splits).",
    key = null,
) {
    private val CONTROL_CODES = Regex("§.")
    private val tracker = SplitTracker(); private val subs = SubSplitTracker(trackSources = true, detailedBlood = false)
    private val detail = SplitDetail(); private val boss = BossDetail(detail); private val blood = BloodRunDetail(); private val necronCue = NecronHitCue()
    private val core = SplitRunCore(tracker, subs, blood, dev = true)
    private val serverTicks get() = F7Boss.ticks; private fun now() = Stamp(System.currentTimeMillis(), serverTicks)

    private class Section(val name: String, val window: String, val colour: String, val x: Int, val y: Int, val scale: Float, val level: BloodRunDetail.Level = BloodRunDetail.Level.COMPACT)
    private val SECTIONS = listOf(
        Section("Blood Rush", SplitTracker.OPEN, "§a", 780, 229, 0.9f), Section("Watcher", SplitTracker.BLOOD, "§c", 606, 249, 0.5f, BloodRunDetail.Level.DETAILED),
        Section("Portal", SplitTracker.PORTAL, "§d", 0, 13, 0.9f, BloodRunDetail.Level.DEBUG), Section("Maxor", SplitTracker.MAXOR, "§a", 0, 92, 1f, BloodRunDetail.Level.DEBUG),
        Section("Storm", SplitTracker.STORM, "§b", 546, 125, 0.9f, BloodRunDetail.Level.DEBUG), Section("Terminals", SplitTracker.TERMS, "§6", 754, 111, 0.5f),
        Section("Goldor", SplitTracker.GOLDOR, "§e", 750, 10, 0.5f), Section("Necron", SplitTracker.NECRON, "§c", 337, 434, 1f),
    )

    private val scorecardDone = EngineerHudCache.linesHash { scorecardRows() }
    private val scorecardHud by HUD("Scorecard Splits", "The whole run as a table: each split's total, then its sub splits.", true, 633, 110, 1f) { ex ->
        SplitTable.scorecard(mc, this, if (ex) listOf(
            "§a21.2\t§c3.5\t§c6.3\t§c2.2\t§c4.7\t§64.6", "§e50.85\t§e15.15\t§e35.70", "§d3.1\t§53.0\t§60.0", "§e25.85\t§29.75\t§20.55\t§210.15\t§e0.30\t§75.10",
            "§c46.40\t§734.35\t§20.60\t§c0.45\t§e4.60\t§e1.30\t§60.10\t§75.10", "§e47.20\t§e12.90\t§a9.40\t§c13.80\t§e8.90", "§e7.90\t§03.40\t§24.50",
            "§230.35\t§77.95\t§e0.70\t§77.85\t§e3.30\t§60.05\t§77.55\t§73.10", "§3Pace 4:58 §8(4:57)", "§8Lag §71.35s",
        ) else scorecardRows())
    }.withStateHash { EngineerHudCache.countWhile(tracker.running, scorecardDone) }

    private fun scorecardRows(): List<String> {
        val now = now(); val rows = card.rows(tracker.splits(), now, blood.roomTicks(), blood.over) { scorecardCells(it, now) }
        return if (rows.isEmpty()) emptyList() else rows + listOfNotNull(pace(now)?.let { "§3Pace ${SplitPace.mss(it.ms)} §8(${SplitPace.mss(it.ticks * 50)})" }, "§8Lag §7${SplitFormat.seconds(SplitPace.lag(tracker.splits(), now))}")
    }

    private var bestsF7 by StringSetting("Sub Split Bests F7", "", 2048, desc = "", placeholder = "").hide()
    private var bestsM7 by StringSetting("Sub Split Bests M7", "", 2048, desc = "", placeholder = "").hide()
    private val cardDebug by BooleanSetting("Scorecard Debug", false, desc = "Says in chat each moment the scorecard picks up, and what it read it from (portal, leaps, Goldor's first hit, Storm breaking free).")
    private val card = Scorecard().also { c -> c.onEvent = { if (cardDebug) DevgineerClient.msg("§8[scorecard] §7$it") } }

    private val levels = HashMap<Section, SelectorSetting<BloodRunDetail.Level>>(); private val huds = HashMap<Section, HUDSetting>()
    private lateinit var totalRow: BooleanSetting; private lateinit var bloodHideInBoss: BooleanSetting; private lateinit var hitCue: BooleanSetting
    private fun cueLines(s: Section) = if (s.window != SplitTracker.NECRON || !hitCue.enabled) emptyList() else listOfNotNull(necronCue.line(serverTicks))

    init {
        for (s in SECTIONS) {
            val done = EngineerHudCache.linesHash { subLines(s) + cueLines(s) }
            huds[s] = registerSetting(HUD("${s.name} Sub Splits", "What happened inside ${s.name}.", true, s.x, s.y, s.scale) { ex ->
                SplitTable.draw(mc, this, if (ex) {
                    if (s.window == SplitTracker.OPEN) listOf("§70.52s §8| \t§c1.73s \t§5Hallway: \t§62.31s", "\t§411.73s \t§dDino: \t§622.31s")
                    else listOf("${s.colour}${s.name}: §68.12s §8| §52.28s §8| §c11.52s") + (if (s.window == SplitTracker.NECRON && hitCue.enabled) listOf("§6§lHIT NOW §e20% §7· §f0.45s §7left") else emptyList())
                } else subLines(s) + cueLines(s))
            }.withStateHash {
                if (s.window == SplitTracker.OPEN) core.bloodHash(bloodHideInBoss.enabled)
                else EngineerHudCache.countWhile(tracker.counting(s.window) || subs.counting(s.window) || s.window == SplitTracker.NECRON && necronCue.active, done)
            })
            levels[s] = registerSetting(SelectorSetting("${s.name} Detail", s.level, desc = "How much the ${s.name} sub-split HUD shows. Debug adds every extra moment known about it.")).withDependency { huds[s]?.value?.enabled == true }
            if (s.window == SplitTracker.OPEN) {
                totalRow = registerSetting(BooleanSetting("Blood Rush Total Row", true, desc = "The averages row at the bottom of the compact blood rush splits.")).withDependency { huds[s]?.value?.enabled == true && levels[s]?.value == BloodRunDetail.Level.COMPACT }
                bloodHideInBoss = registerSetting(BooleanSetting("Blood Rush Hide In Boss", false, desc = "Hides the blood rush sub splits once you are in the boss.")).withDependency { huds[s]?.value?.enabled == true }
            }
            if (s.window == SplitTracker.NECRON) hitCue = registerSetting(BooleanSetting("Necron Hit Cue", true, desc = "A line under the Necron sub splits saying when to hit him: his 3 hits that matter (20%, 55%, 20%), each counted down, called while its window is open, and marked on time or late. Other hits don't change the time.")).withDependency { huds[s]?.value?.enabled == true }
        }
    }

    private val watchedMobs = HashMap<Int, Pair<String, Stamp>>()
    @Volatile private var goldorActive = false; @Volatile private var necronActive = false; @Volatile private var termsOrGoldorActive = false; @Volatile private var goldorBar: Pair<UUID, Float>? = null
    private var pinnedStorm: Pair<Int, Vec3>? = null; private var necronAt: Pair<Int, Vec3>? = null; private var maxorAt: Triple<Int, Vec3, Boolean>? = null; private var maxorCheck: Pair<Int, Boolean>? = null; private var maxorCheckLine = 0
    private var portalSeen = false; private var goldorHitNoted = false; private var coreUnseenNoted = false; private var watcherNotSeenNoted = false

    private fun refreshPhaseFlags() { val g = core.open(SplitTracker.GOLDOR); goldorActive = g; necronActive = core.open(SplitTracker.NECRON); termsOrGoldorActive = g || core.open(SplitTracker.TERMS) }
    private fun resetRun() {
        saveTimes(); core.reset(); detail.reset(); boss.reset(); card.reset(); necronCue.reset()
        pinnedStorm = null; necronAt = null; goldorBar = null; maxorAt = null; maxorCheck = null
        portalSeen = false; goldorHitNoted = false; coreUnseenNoted = false; watcherNotSeenNoted = false; watchedMobs.clear(); refreshPhaseFlags()
    }

    init {
        on<LevelEvent.Load> { resetRun() }
        on<TickEvent.Server> { subs.onServerTick() }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay || !DungeonUtils.inDungeons) return@onReceive
            val raw = content.string; val text = if ('§' in raw) raw.replace(CONTROL_CODES, "") else raw; val at = now()
            DevgineerClient.mc.execute {
                DevgineerClient.safely("splits chat") {
                    if (!DungeonUtils.inDungeons) return@safely; if (SplitTracker.EXTRA_STATS.matches(text)) saveTimes()
                    if (text in MAXOR_LASER) { maxorCheck = at.tick + 20 to false; maxorCheckLine = at.tick } else if (text == "⚠ Maxor is enraged! ⚠") { maxorCheck = at.tick + 20 to true; maxorCheckLine = at.tick }
                    tracker.onChat(text, at); refreshPhaseFlags(); card.onChat(text, at); subs.onChat(text, at); necronCue.onChat(text, at.tick); boss.onChat(text, at); blood.onChat(text, at)
                }
            }
        }
        on<BlockUpdateEvent> {
            val at = now()
            if (core.open(SplitTracker.PORTAL) && updated.block == Blocks.NETHER_PORTAL) { card.onPortal(at); if (!portalSeen) { portalSeen = true; boss.extra(SplitTracker.PORTAL, at, "§dportal appeared", "its blocks seen - out of render distance this is missing") } }
            core.onBlockUpdate(pos, old, updated, at)
            if (core.open(SplitTracker.TERMS) && pos.x == 110 && updated.block == Blocks.STONE_BUTTON && old.block == Blocks.STONE_BUTTON && updated.getValue(BlockStateProperties.POWERED) && (DevSimonSays.onBoard(pos) || (pos.y == 121 && pos.z == 91)))
                boss.onSimonPress(at, core.nearestTeammate(mc.level, mc.player, 110.5, pos.y + 0.5, pos.z + 0.5))
        }
        on<TickEvent.End> {
            if (!DungeonUtils.inDungeons) return@on; val at = now()
            DevgineerClient.safely("split bests") { core.recordSplitBests(keepsTimes) { fl, id, v, _, _ -> recordBest(fl, id, v, true) }; recordStepBests() }
            core.onTickEnd(level, mc.player, serverTicks, at, card.watcherHandle?.tick, card.waitingForWatcher, card.waitingForCore, { _, _, _ -> },
                { necronCue.onPosition(serverTicks, it) },
                {
                    if (subs.watchingCore || card.waitingForCore) boss.extra(SplitTracker.GOLDOR, at, "§5everyone in", "every teammate seen inside the core")
                    subs.onEveryoneInCore(at, "every teammate seen inside the core"); card.onEveryoneInCore(at, "players in the core box")
                },
                {
                    if (!coreUnseenNoted && (subs.watchingCore || card.waitingForCore)) {
                        coreUnseenNoted = true; boss.extra(SplitTracker.GOLDOR, at, "§8can't see everyone", "out of render distance: ${DungeonUtils.dungeonTeammates.filter { !it.isDead && (it.entity ?: level.players().firstOrNull { p -> p.name.string == it.name }) == null }.joinToString { it.name }} - waiting on Goldor moving instead")
                    }
                },
                { card.onEveryoneInCore(it, "Goldor moved, someone out of sight"); subs.onEveryoneInCore(it, "Goldor starting to move - someone was out of render distance, so the core box couldn't tell"); boss.extra(SplitTracker.GOLDOR, it, "§5everyone in", "Goldor started moving (usually 0-5 ticks after the last player is in)") },
                { t, d -> card.onWatcherMoved(t, "seen"); boss.extra(SplitTracker.BLOOD, t, "§5watcher moved", "seen, ${serverTicks - card.watcherHandle!!.tick} ticks after \"handle this\" - ${BossDetail.blocks(d)} away") },
                { if (!watcherNotSeenNoted) { watcherNotSeenNoted = true; boss.extra(SplitTracker.BLOOD, at, "§8watcher not in view", "his move can't be seen, so it stays blank") } })
            if (core.open(SplitTracker.NECRON) && card.necronWatch) watchNecron(level) else necronAt = null
            if (core.open(SplitTracker.MAXOR)) watchMaxor(level) else maxorAt = null
            if (core.open(SplitTracker.STORM) && card.stormPinned) watchStorm(level) else pinnedStorm = null
        }
        on<EntityEvent.Add> { val at = now(); core.onEntityAdd(entity, mc.level, mc.player, at, { boss.onCrystal(at, true, it) }, { necronDead(it, "the burst of TNT he dies in") }) { val n = it.name.string.trim(); if (watchedMobs.put(it.id, n to at) == null) boss.onMobSpawn(at, n, mc.player?.distanceTo(it)?.toDouble() ?: 0.0) } }
        on<EntityEvent.Remove> {
            val at = now(); val d = mc.player?.distanceTo(entity)?.toDouble() ?: 0.0
            core.onEntityRemove(entity, mc.player, at, { necronDead(it, "his wither going, 20 ticks after his death - its TNT burst wasn't seen") }) {
                card.onMaxorGone(at); boss.extra(SplitTracker.MAXOR, at, "§5wither gone", "${BossDetail.blocks(it)} away${if (it > 48) " - probably out of view, not his death" else " - his death, under 1 s before Storm speaks"}")
            }
            watchedMobs.remove(entity.id)?.let { (name, sp) -> boss.onMobGone(at, name, at.realMs - sp.realMs, d) }
        }
        onReceive<ClientboundDamageEventPacket> {
            if (!goldorActive && !necronActive) return@onReceive; val id = entityId()
            DevgineerClient.mc.execute {
                val e = DevgineerClient.mc.level?.getEntity(id) as? WitherBoss ?: return@execute; if (Witherborn.isMinion(e)) return@execute; val at = now()
                if (core.open(SplitTracker.GOLDOR)) { boss.onBossHit(SplitTracker.GOLDOR, at); goldorHit(at, "damage packet (he was in view)") } else if (core.open(SplitTracker.NECRON) && e.isAlive) boss.onBossHit(SplitTracker.NECRON, at)
            }
        }
        onReceive<ClientboundBossEventPacket> { if (termsOrGoldorActive) dispatch(goldorBarHandler) }
        onReceive<ClientboundSoundPacket> {
            if (!goldorActive || sound.value().location().path != "entity.wither.hurt") return@onReceive; val sx = x; val sy = y; val sz = z
            DevgineerClient.mc.execute { if (core.open(SplitTracker.GOLDOR) && !Witherborn.soundFromMinion(sx, sy, sz)) goldorHit(now(), "a wither hurt sound") }
        }
    }

    private val goldorBarHandler = object : ClientboundBossEventPacket.Handler {
        override fun add(id: UUID, name: Component, progress: Float, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay, darken: Boolean, music: Boolean, fog: Boolean) { if (name.string.contains("Goldor")) goldorBar = id to progress }
        override fun updateName(id: UUID, name: Component) { if (name.string.contains("Goldor") && goldorBar?.first != id) goldorBar = id to 1f }
        override fun updateProgress(id: UUID, progress: Float) { val bar = goldorBar ?: return; if (bar.first != id) return; val d = progress < bar.second - 0.0005f; goldorBar = id to progress; if (d) DevgineerClient.mc.execute { if (core.open(SplitTracker.GOLDOR)) goldorHit(now(), "his boss bar dropping") } }
    }

    private fun necronDead(at: Stamp, how: String) { if (core.necronDiedAt == null) { core.necronDiedAt = at; necronCue.onDeath(); boss.extra(SplitTracker.NECRON, at, "§cdead", how); if (DungeonUtils.floor?.name?.startsWith("M") == true) subs.onNecronDeath(at) } }
    private fun watchStorm(level: ClientLevel) { val p = pinnedStorm ?: run { core.bossWither(level, "Storm", mc.player)?.let { pinnedStorm = it.id to it.position() }; return }; val e = level.getEntity(p.first) ?: return; if (e.position().distanceToSqr(p.second) > 0.01) { card.onStormMoved(now()); pinnedStorm = null; boss.extra(SplitTracker.STORM, now(), "§bmoved off the crush", "his wither seen moving ${BossDetail.blocks(mc.player?.distanceTo(e)?.toDouble() ?: 0.0)} away") } }
    private fun watchNecron(level: ClientLevel) {
        val at = necronAt ?: run { core.bossWither(level, "Necron", mc.player)?.let { necronAt = it.id to it.position() }; return }; val e = level.getEntity(at.first) ?: return; val d = e.position().distanceTo(at.second)
        if (!card.necronOff && d > 0.5) { card.onNecronOffMid(now()); boss.extra(SplitTracker.NECRON, now(), "§cleft mid", "his wither seen moving ${BossDetail.blocks(mc.player?.distanceTo(e)?.toDouble() ?: 0.0)} away") }
        else if (card.necronOff && card.necronWatch && d < 0.2) { card.onNecronBackAtMid(now()); boss.extra(SplitTracker.NECRON, now(), "§cback at mid", "his wither seen back where he started") }
    }
    private fun watchMaxor(level: ClientLevel) {
        val prev = maxorAt; val e = (prev?.let { level.getEntity(it.first) } ?: core.bossWither(level, "Maxor", mc.player)) ?: run { maxorAt = null; return }
        val moving = prev != null && prev.first == e.id && e.position().distanceTo(prev.second) > 0.03; maxorAt = Triple(e.id, e.position(), moving); if (prev == null || prev.first != e.id) return
        val check = maxorCheck ?: return
        if (serverTicks > check.first) { boss.extra(SplitTracker.MAXOR, now(), "§8not seen ${if (check.second) "moving" else "freezing"}", "his wither out of view, or it didn't happen"); maxorCheck = null }
        else if (moving == check.second && moving != prev.third) { boss.extra(SplitTracker.MAXOR, now(), if (moving) "§5moving again" else "§5froze", "his wither seen, ${serverTicks - maxorCheckLine} ticks after the line"); maxorCheck = null }
    }

    private fun goldorHit(at: Stamp, how: String) { card.onGoldorHit(at, how); if (!goldorHitNoted) { goldorHitNoted = true; boss.extra(SplitTracker.GOLDOR, at, "§efirst hit", how) } }
    private class Row(val label: String, val at: Stamp, val ms: Long, val ticks: Long, val who: String = "", val note: String = "", val grade: String? = null, val real: Boolean = false)

    private fun subLines(s: Section): List<String> {
        val level = levels[s]?.value ?: BloodRunDetail.Level.COMPACT; val now = now()
        if (s.window == SplitTracker.OPEN) return if (bloodHideInBoss.enabled && DungeonUtils.inBoss) emptyList() else blood.lines(level, now, totalRow.enabled)
        val split = tracker.split(s.window) ?: return emptyList()
        fun since(at: Stamp, label: String, who: String = "", note: String = "") = Row(label, at, at.realMs - split.start.realMs, (at.tick - split.start.tick).toLong(), who, note)
        val steps = gradedSteps(s.window, split, now) + detail.lines(s.window).filter { it.step }.map { since(it.at, it.label, note = it.note) }
        if (level == BloodRunDetail.Level.COMPACT) return if (steps.isEmpty()) emptyList() else listOf("${s.colour}${s.name}: " + steps.joinToString(" §8| ") { if (it.grade != null) it.grade + SplitFormat.seconds(if (it.real) it.ms else it.ticks * 50) else it.label.take(2).replace('&', '§') + SplitFormat.seconds(it.ms) })
        val debug = level == BloodRunDetail.Level.DEBUG; val rows = if (debug) steps + detail.lines(s.window).filter { !it.step }.map { since(it.at, it.label, it.who, it.note) } else steps
        val out = rows.sortedBy { it.at.realMs }.mapTo(ArrayList(rows.size + 3)) { r ->
            (if (r.grade != null) "${r.label.take(2).replace('&', '§')}${r.label.drop(2)} §b> ${r.grade}${SplitFormat.seconds(if (r.real) r.ms else r.ticks * 50)} §8(§7${SplitFormat.seconds(if (r.real) r.ticks * 50 else r.ms)}§8)" else SplitFormat.line(r.label, r.ms, r.ticks)) + (if (r.who.isEmpty()) "" else " §7${r.who}") + (if (debug && r.note.isNotEmpty()) " §8· ${r.note}" else "")
        }
        if (debug) out += debugFooter(s, split, now); return out
    }

    private fun gradedSteps(window: String, split: Split, now: Stamp): List<Row> {
        val bossSteps = subs.forSplit(window); val ends = subs.endSources(window); val ids = subs.idsForSplit(window); val floor = DungeonUtils.floor?.name; val bests = readBests(floor)
        return bossSteps.mapIndexed { i, st ->
            val stop = st.stop ?: now; val ms = stop.realMs - st.start.realMs; val ticks = (stop.tick - st.start.tick).toLong(); val id = ids.getOrElse(i) { "" }; val end = ends.getOrElse(i) { "?" }
            val grade = SubSplitGrades.colour(id, SubSplitGrades.value(id, ms, ticks, (stop.tick - split.start.tick).toLong(), dev = true), st.stop != null && !end.contains("never seen"), core.validBest(id, bests[id], floor), floor, st.label.take(2).replace('&', '§'), dev = true)
            Row(st.label, st.start, ms, ticks, note = "ended by $end", grade = grade, real = SubSplitGrades.clock(id) == SubSplitGrades.Clock.REAL)
        }
    }

    private fun recordStepBests() {
        val floor = DungeonUtils.floor?.name ?: return; if (!keepsTimes) return; val ro = readBests(floor); var bests: MutableMap<String, Long>? = null
        for (split in tracker.splits()) if (split.label != SplitTracker.OPEN) {
            val ends = subs.endSources(split.label); val ids = subs.idsForSplit(split.label)
            subs.forSplit(split.label).forEachIndexed { i, st ->
                val stop = st.stop ?: return@forEachIndexed; if (ends.getOrElse(i) { "?" }.contains("never seen")) return@forEachIndexed; val id = ids.getOrElse(i) { "" }
                val value = SubSplitGrades.value(id, stop.realMs - st.start.realMs, (stop.tick - st.start.tick).toLong(), (stop.tick - split.start.tick).toLong(), dev = true)
                if (SubSplitGrades.canBeBest(id, value, floor, dev = true) && value < (core.validBest(id, (bests ?: ro)[id], floor) ?: Long.MAX_VALUE)) (bests ?: HashMap(ro).also { bests = it })[id] = value
            }
        }
        bests?.let { saveBests(floor, it) }
    }

    private val keepsTimes get() = !DevgineerClient.mc.hasSingleplayerServer() && !P3Sim.inSim
    private fun scorecardCells(split: Split, now: Stamp): List<String>? {
        val id = SCORECARD_SPLITS[split.label] ?: return null; val floor = DungeonUtils.floor?.name; val stop = split.stop ?: now
        val ms = stop.realMs - split.start.realMs; val ticks = (stop.tick - split.start.tick).toLong(); val real = SubSplitGrades.clock(id) == SubSplitGrades.Clock.REAL
        val total = SubSplitGrades.colour(id, SubSplitGrades.value(id, ms, ticks, dev = true), split.stop != null, core.validBest(id, readBests(floor)[id], floor), floor, split.label.take(2).replace('&', '§'), dev = true) + SplitFormat.seconds(if (real) ms else ticks * 50).removeSuffix("s")
        return listOf(total) + gradedSteps(split.label, split, now).map { it.grade + SplitFormat.seconds(if (it.real) it.ms else it.ticks * 50).removeSuffix("s") }
    }

    private val SCORECARD_SPLITS = mapOf(SplitTracker.BLOOD to "split.blood", SplitTracker.MAXOR to "split.maxor", SplitTracker.STORM to "split.storm", SplitTracker.TERMS to "split.terms", SplitTracker.GOLDOR to "split.goldor", SplitTracker.NECRON to "split.necron", SplitTracker.DRAGONS to "split.dragons")
    fun pace(now: Stamp = now()) = core.pace(now) { PaceTargets.paceTarget(it, false) }
    fun lag(now: Stamp = now()) = core.lag(now)
    fun bestOf(floor: String, id: String) = core.validBest(id, readBests(floor)[id], floor)
    fun recordBest(floor: String, id: String, value: Long, finished: Boolean) {
        if (!finished || !keepsTimes || !SubSplitGrades.canBeBest(id, value, floor, dev = true)) return
        val ro = readBests(floor); if (value < (core.validBest(id, ro[id], floor) ?: Long.MAX_VALUE)) saveBests(floor, HashMap(ro).apply { put(id, value) })
    }

    private fun ecBests(floor: String?) = ModuleManager.modules["sub splits"]?.settings?.get("Sub Split Bests $floor") as? StringSetting
    private fun readBests(floor: String?) = SubSplitGrades.bestsView(ecBests(floor)?.value ?: when (floor) { "F7" -> bestsF7; "M7" -> bestsM7; else -> "" })
    private fun saveBests(floor: String?, bests: Map<String, Long>) { val t = SubSplitGrades.formatBests(bests); ecBests(floor)?.let { it.value = t } ?: when (floor) { "F7" -> bestsF7 = t; "M7" -> bestsM7 = t; else -> return }; unsaved = true }
    private var unsaved = false; private fun saveTimes() { if (unsaved) { unsaved = false; ModuleManager.saveConfigurations() } }

    private fun debugFooter(s: Section, split: Split, now: Stamp): List<String> {
        val next = if (s.window == SplitTracker.NECRON && tracker.split(SplitTracker.DRAGONS) != null) SplitTracker.DRAGONS else NEXT_SPLIT[s.window]
        val end = split.stop ?: now; val lag = (end.realMs - split.start.realMs) - (end.tick - split.start.tick) * 50L
        return buildList {
            add("§8· split: from ${SPLIT_STARTS[s.window]} to ${if (split.stop == null) "now (running)" else SPLIT_STARTS[next] ?: "the next split"}")
            add(if (kotlin.math.abs(lag) < 100) "§8· lag: none to speak of" else "§8· lag: server ${SplitFormat.seconds(kotlin.math.abs(lag))} ${if (lag > 0) "behind" else "ahead of"} real time - the (bracketed) times are the server's")
            if (s.window in BOSS_SPLITS && subs.forSplit(s.window).isEmpty()) add("§8· no steps: the boss's first line wasn't seen")
        }
    }

    private val SPLIT_STARTS = mapOf(SplitTracker.BLOOD to "the Watcher's first line", SplitTracker.PORTAL to "\"You have proven yourself\"", SplitTracker.MAXOR to "Maxor's first line", SplitTracker.STORM to "Storm's first line", SplitTracker.TERMS to "Goldor's first line", SplitTracker.GOLDOR to "\"The Core entrance is opening!\"", SplitTracker.NECRON to "Necron's first line", SplitTracker.DRAGONS to "the Wither King's first line (every relic placed)", "end" to "the run's end (EXTRA STATS)")
    private val NEXT_SPLIT = mapOf(SplitTracker.BLOOD to SplitTracker.PORTAL, SplitTracker.PORTAL to SplitTracker.MAXOR, SplitTracker.MAXOR to SplitTracker.STORM, SplitTracker.STORM to SplitTracker.TERMS, SplitTracker.TERMS to SplitTracker.GOLDOR, SplitTracker.GOLDOR to SplitTracker.NECRON, SplitTracker.NECRON to "end")
    private val BOSS_SPLITS = setOf(SplitTracker.MAXOR, SplitTracker.STORM, SplitTracker.TERMS, SplitTracker.GOLDOR, SplitTracker.NECRON)
    private val MAXOR_LASER = setOf("[BOSS] Maxor: THAT BEAM! IT HURTS! IT HURTS!!", "[BOSS] Maxor: YOU TRICKED ME!")
}
