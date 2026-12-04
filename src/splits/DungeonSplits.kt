package com.engineerclient.splits

import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.EngineerClient
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.misc.Witherborn
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.BlockUpdateEvent
import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.NameMemo
import com.engineerclient.storm.StormCrush
import com.engineerclient.storm.StormCrushView
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.texture
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks

/**
 * The BR (blood rush) and Goldor sub-split HUDs, plus the run tracking behind the Engineer Splits look (the splits
 * themselves are drawn by ADM's Splits module, see [SplitsLook]): bests, Pace and lag.
 *
 * [SplitTracker] times the splits, [SubSplitTracker] the boss steps (Pace's targets) and
 * [BloodRunDetail] the rush room by room; this module feeds them chat, the two clocks (real time
 * and server ticks) and what it sees in the world.
 *
 * The HUD's detail levels: Compact (one row per room), Detailed (labelled, one per line) and Debug
 * (Detailed plus every extra moment known).
 */
object DungeonSplits : Module(
    name = "Sub Splits",
    category = Category.custom("Engineer Client", 860, 10),
    description = "The blood rush sub splits, room by room; Storm's: his steps with the lightning, every pad read and how late each crush came (and his crush hitbox with Show Crush Info); and Goldor's: each leap into the core after S4 and Goldor starting to move. The splits themselves are in Splits; every other section's sub splits and the Scorecard are in Devgineer Client.",
    key = null,
) {

    private val tracker = SplitTracker()
    private val subs = SubSplitTracker()
    private val blood = BloodRunDetail()

    private val serverTicks get() = F7Boss.ticks
    private fun now() = Stamp(System.currentTimeMillis(), serverTicks)

    private fun bloodHash(): Long =
        if (bloodHideInBoss.enabled && DungeonUtils.inBoss) 0L
        else EngineerHudCache.countWhile(blood.active) { if (blood.over) 1L else 0L }

    /** Each boss sub split's best time, per floor (SubSplitGrades: ticks, or ms for the real-time ones). */
    private var bestsF7 by StringSetting("Sub Split Bests F7", "", 2048, desc = "", placeholder = "").hide()
    private var bestsM7 by StringSetting("Sub Split Bests M7", "", 2048, desc = "", placeholder = "").hide()

    /**
     * Each split's last [RECENT] whole times, per floor, oldest first, on both clocks:
     * `split.open=ms:ticks|ms:ticks,split.blood=...`. Pace From Recent Runs projects from their median.
     */
    private var recentF7 by StringSetting("Recent Splits F7", "", 8192, desc = "", placeholder = "").hide()
    private var recentM7 by StringSetting("Recent Splits M7", "", 8192, desc = "", placeholder = "").hide()
    private const val RECENT = 20
    /** Fewer kept than this and a split has no typical time yet (Pace falls back to its target). */
    private const val RECENT_MIN = 5

    /** Tracks the in-boss moments (the Watcher's dialog, everyone in the core) the watchers below key off. */
    private val moments = BossMoments()

    /**
     * The blood rush HUD's settings together, in the order they show in the ClickGUI: the HUD with
     * its own on/off toggle, then under it its detail level, the Total row toggle and Hide In Boss.
     * The HUD is made up front because a HUD has to exist before the run that fills it.
     */
    private val bloodHud = registerSetting(
        HUD("BR Sub Split", "What happened inside Blood Rush, room by room.", true, 780, 229, 0.9f) { example ->
            if (example) return@HUD draw(this, listOf(
                "§70.52s §8| \t§c1.73s \t§5Hallway: \t§62.31s",
                "\t§411.73s \t§dDino: \t§622.31s",
            ))
            draw(this, bloodLines())
        }.withStateHash { bloodHash() }
    )

    /** The HUD is on: its detail settings only show then. */
    private fun hudOn() = bloodHud.value.enabled

    private val bloodLevel = registerSetting(SelectorSetting("Blood Rush Detail", BloodRunDetail.Level.COMPACT, desc = "How much the Blood Rush sub-split HUD shows. Debug adds every extra moment known about it."))
        .withDependency { hudOn() }
    private val totalRow = registerSetting(
        BooleanSetting("Blood Rush Total Row", true, desc = "The averages row at the bottom of the compact blood rush splits.")
    ).withDependency { hudOn() && bloodLevel.value == BloodRunDetail.Level.COMPACT }
    private val bloodHideInBoss = registerSetting(
        BooleanSetting("Blood Rush Hide In Boss", false, desc = "Hides the blood rush sub splits once you are in the boss.")
    ).withDependency { hudOn() }

    /** The Storm sub split: his steps, graded, with everything else seen in his phase under each ([StormDetail]). */
    private val storm = StormDetail()
    private val crushView = StormCrushView()
    enum class StormLevel { COMPACT, DETAILED }
    private val stormHud = registerSetting(
        HUD("Storm Sub Split", "Storm's phase: each step (Opening, Crush, Pin, Flight, Crush, Kill, Animation) graded, and under each what happened in it - Giga Lightning, his lightning line, leaving his spot, every pad read, each crush with the pillar and whether it came on the first check it could, breaking free, reaching Yellow. Shown until the run ends.", true, 330, 10, 0.9f) { example ->
            if (example) return@HUD draw(this, listOf(
                "§bStorm §f41.30s",
                "§aOpening §732.40s",
                " §8· §eGiga Lightning §726.00s", " §8· §eLightning line §727.45s", " §8· §5Purple pad §7read 1 §729.95s", " §8· §bLeft his spot §8(4.95s after the line) §732.40s",
                "§6Crush §a0.55s", " §8· §6Crushed by §5Purple §8t660 §a(first check) §733.00s",
                "§cPin §a0.10s", "§bFlight §e4.50s", " §8· §eReached Yellow §737.60s",
                "§6Crush §a0.95s", "§cKill §a0.15s", "§aAnimation §73.10s",
            ))
            draw(this, stormLines())
        }.withStateHash { EngineerHudCache.countWhile(tracker.counting(SplitTracker.STORM) || subs.counting(SplitTracker.STORM), stormDone) }
    )
    private val stormDone = EngineerHudCache.linesHash { stormLines() }
    private fun stormOn() = stormHud.value.enabled
    private val stormLevel = registerSetting(SelectorSetting("Storm Detail", StormLevel.DETAILED, desc = "Compact: the steps on one line. Detailed: a line per step, with what happened in it under each."))
        .withDependency { stormOn() }
    private val showCrushInfo = registerSetting(
        BooleanSetting("Show Crush Info", false, desc = "Storm's crush hitbox: from his lightning on, at every 20-tick crush check with him within 5 blocks of a pillar, where the check had him - green if he was inside that pillar's crush zone, red if not, and by how much - and each check in the Storm sub split.")
    )
    private val hitboxSeconds = registerSetting(NumberSetting("Hitbox Seconds", 5, 1..10, 1, desc = "How long each check's hitbox stays up.", unit = "s"))
        .withDependency { showCrushInfo.enabled }
    private val hitboxMargins = registerSetting(BooleanSetting("Hitbox Margins", true, desc = "Over each hitbox, how far in or out of the zone sideways, and how far his head was above or below the pillar's bottom."))
        .withDependency { showCrushInfo.enabled }
    private val pillarOutline = registerSetting(BooleanSetting("Pillar Outline", true, desc = "The square the hitbox has to fit inside, at the height of the pillar's bottom, with each hitbox."))
        .withDependency { showCrushInfo.enabled }
    private val insideColor = registerSetting(ColorSetting("Inside Color", Color(85, 255, 85, 0.25f), true, desc = "Hitbox colour when the check had him inside the zone."))
        .withDependency { showCrushInfo.enabled }
    private val outsideColor = registerSetting(ColorSetting("Outside Color", Color(255, 85, 85, 0.25f), true, desc = "Hitbox colour when the check had him outside it."))
        .withDependency { showCrushInfo.enabled }

    /** The Goldor sub split: each leap into the core after S4 and Goldor starting to move ([GoldorCore]). */
    private val core = GoldorCore()
    private val goldorHud = registerSetting(
        HUD("Goldor Sub Split", "Watched from S4's start: when each player got into the core, timed from the core opening (teal and negative if they were in before it opened, grey with ~ if they weren't in view just before), and when Goldor started moving. Shown until the run ends.", true, 750, 10, 1f) { example ->
            if (example) return@HUD draw(this, listOf("§eCore", "§7Teammate §3-2.40s", "§fYou §a0.05s", "§7Another §8~0.50s", "§7Last §61.35s", "§eGoldor moved §f1.40s §8(+0.05s after the last in)"))
            draw(this, goldorLines())
        }.withStateHash { goldorHash() }
    )

    private fun goldorLines() = if (core.startTick == null) emptyList() else core.lines(serverTicks, mc.player?.name?.string, core.counted(aliveNames()))
    private val goldorHash = EngineerHudCache.linesHash { goldorLines() }

    /** The terminal sections (S1-S4), each timed from the one before. */
    private val termHud = registerSetting(
        HUD("Terminal Sub Split", "How long each terminal section took.", true, 750, 80, 1f) { example ->
            draw(this, termLines(if (example) listOf(8_700L to 174L, 7_700L to 154L, 9_100L to 182L, 10_350L to 207L) else termSections()))
        }.withStateHash { EngineerHudCache.countWhile(subs.counting(SplitTracker.TERMS), termsDone) }
    )
    private fun termLines(times: List<Pair<Long, Long>>) = times.mapIndexedNotNull { i, (ms, ticks) ->
        if (!termShown.getOrElse(i) { true }) return@mapIndexedNotNull null
        "§6S${i + 1} §a${SplitFormat.seconds(ms)}" + if (com.adm.features.impl.skyblock.Splits.showTickTime) " §8(§7${SplitFormat.seconds(ticks * 50)}§8)" else ""
    }
    private val termsDone = EngineerHudCache.linesHash { termLines(termSections()) }
    private val termShownSettings: List<BooleanSetting> = (1..4).map { n ->
        registerSetting(BooleanSetting("Show S$n", true, desc = "Terminal section $n.")).withDependency { termHud.value.enabled }
    }
    private val termShown: List<Boolean> get() = termShownSettings.map { it.value }

    /** Goldor, where the server last put him and on which tick, for his setting off after the core opens. */
    private var coreGoldor: Triple<Int, net.minecraft.world.phys.Vec3, Int>? = null

    // What the world shows, watched only while it can matter.
    private val barriers = mutableListOf<Pair<Int, Int>>()
    private val cleared = mutableListOf<Pair<Int, Int>>()
    private val keysSeen = HashSet<Int>()
    private val crystalsSeen = HashSet<Int>()
    /** The Watcher's mobs in view, so one is counted once however many times it is added. */
    private val watchedMobs = HashSet<Int>()

    /** Forgets the run (world load, or a P3 Sim restart). */
    private fun resetRun() {
        saveTimes()
        bestsChecked.clear(); realRun = true
        synchronized(lagSamples) { lagShown = false; lagSamples.clear() }
        tracker.reset(); subs.reset(); blood.reset(); moments.reset()
        core.reset(); coreGoldor = null
        storm.reset(); crushView.reset()
        goldorAt = null; goldorMoved = false; necronId = null; necronDiedAt = null; watcherAt = null
        barriers.clear(); cleared.clear(); keysSeen.clear(); crystalsSeen.clear(); watchedMobs.clear(); necronTnt.clear()
        stormTag.clear(); necronTag.clear(); goldorTag.clear(); keyName.clear()
    }

    /**
     * The P3 Sim starting a fight at [label]'s phase (client thread, before its lines arrive): a
     * fresh run, in ADM's Splits ([SimSplits]) and here, whose earlier phases are taken as their
     * Pace targets. [termsDone]: sections already done when starting partway through the terminals,
     * where no Goldor line comes to start the split.
     */
    fun simStart(label: String, termsDone: Int = 0) {
        resetRun()
        realRun = false
        val before = { l: String ->
            val ms = SimSplits.coreName(l)?.let { SimSplits.target(it) } ?: SplitPace.ref(l)?.ms ?: 0L
            SplitTracker.Clock(ms, (ms / 50).toInt())
        }
        val head = (1..termsDone).mapNotNull { SplitPace.subRef("terms.s$it") }
        val headClock = SplitTracker.Clock(head.sumOf { it.ms }, head.sumOf { it.ticks }.toInt())
        // A P3 / S1 start plays Storm's end first (StormEnd.LEAD, 3 s, to Goldor's "Who dares"
        // line; the game's is 3.1 s since Hypixel's boss update), and on Hypixel ADM's Storm row
        // runs through it: start ADM that far into Storm (the Storm Pace target, or its dark green
        // time of 41.3 s, less the lead-in) so "Storm took" reads a real time.
        if (label == SplitTracker.TERMS && termsDone == 0) {
            val storm = SimSplits.coreName(SplitTracker.STORM)
            if (storm != null) {
                val whole = SimSplits.target(storm).takeIf { it > 0 } ?: SplitPace.ref(SplitTracker.STORM)?.ms ?: 41_300L
                SimSplits.start(storm, (whole - com.engineerclient.p3sim.StormEnd.LEAD * 50L).coerceAtLeast(0L))
            }
        } else SimSplits.coreName(label)?.let { SimSplits.start(it, headClock.ms) }
        if (termsDone > 0) {
            val at = now()
            tracker.startAt(label, before, at, headClock)
            // The sections before, at their Pace times, so the section steps run too.
            if (head.size == termsDone) {
                val back = IntArray(termsDone + 1)
                for (s in termsDone downTo 1) back[s - 1] = back[s] + head[s - 1].ticks.toInt()
                subs.startTerms(termsDone + 1, back.map { at.minus(it) })
            }
        } else tracker.startAt(label, before)
    }

    /** The P3 Sim's Stop (client thread): this run and ADM's both gone, as a world load leaves them. */
    fun simStop() {
        resetRun()
        SimSplits.stop()
    }

    /**
     * Recore's Paste Last In Core is timed by the Goldor tracking here, so with it on the tracking
     * runs with Sub Splits off too: subscribed while either wants it, with nothing drawn.
     */
    fun install() {
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register {
            val want = enabled || com.engineerclient.practice.Recore.let { it.enabled && it.pasteLast }
            val on = this in EventBus.activeSubscribers
            if (want && !on) EventBus.subscribe(this) else if (!want && on) EventBus.unsubscribe(this)
            // ADM's splits are graded whether or not this module or its HUD is on.
            if (keepsTimes && DungeonUtils.inDungeons) EngineerClient.safely("splits look bests") { SplitsLook.recordBests() }
        }
    }

    private fun Stamp.minus(ticks: Int) = Stamp(realMs - ticks * 50L, tick - ticks)

    init {
        // The three HUDs are off until switched on; ADM's HUD flag would also take their toggle away.
        bloodHud.value.enabled = false; stormHud.value.enabled = false; goldorHud.value.enabled = false
        on<LevelEvent.Load> { resetRun() }

        // ADM's server tick: the server's own clock, which falls behind when it lags.
        on<TickEvent.Server> {
            val now = serverTicks
            val at = now()
            EngineerClient.mc.execute {
                EngineerClient.safely("sub splits tick") { subs.onServerTick(); sampleLag(at) }
                EngineerClient.safely("storm detail") {
                    storm.onServerTick(now)
                    // Show Crush Info: each 20-tick crush check from his lightning until he dies.
                    val t = storm.phase(now)
                    if (enabled && showCrushInfo.enabled && storm.checking && t != null && StormCrush.isCheck(t))
                        crushView.check(now)?.let { (v, armed) -> storm.onCheck(now, v, armed) }
                }
            }
        }

        // Chat straight off the network, before any mod can hide it — chat cleaners drop exactly
        // the terminal and gate lines the splits are timed from.
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive
            val text = it.chatText
            val at = now()
            EngineerClient.mc.execute {
                EngineerClient.safely("splits chat") {
                    if (!DungeonUtils.inDungeons) return@safely
                    // A P3 Sim practice: no splits (its own timer counts); its boss and terminal lines would start them again.
                    if (com.engineerclient.p3sim.P3Sim.inSim && com.engineerclient.p3sim.Practice.active) return@safely
                    if (text.endsWith(F7Boss.RUN_END)) saveTimes()
                    tracker.onChat(text, at)
                    moments.onChat(text, at)
                    subs.onChat(text, at)
                    blood.onChat(text, at)
                    storm.onChat(text, at.tick, DungeonUtils.floor?.name == "M7")
                    if (text == F7Boss.CORE_OPEN) core.onCoreOpen(at.tick)
                    else if (text.startsWith(NECRON_LINE)) core.onNecron()
                }
            }
        }

        // A door falling: its 36 blocks turn to barrier as it starts, and those barriers to air
        // when it is down. Nothing else in the rush does either 36 at a time.
        on<BlockUpdateEvent> {
            if (blood.active) {
                if (updated.block == Blocks.BARRIER && old.block != Blocks.BARRIER) barriers += pos.x to pos.z
                else if (old.block == Blocks.BARRIER && updated.isAir) cleared += pos.x to pos.z
            }
            // A terminal section's door: its ~228 barriers turn to air in the tick the section ends
            // (its last completion and its gate both in). Seen whatever chat cleaners hide.
            if (old.block == Blocks.BARRIER && updated.isAir && open(SplitTracker.TERMS)) {
                val section = SECTION_DOORS.indexOfFirst { (x, z) -> pos.x in x && pos.z in z }
                if (section >= 0) sectionDoor[section]++
            }
            // Maxor's beacon turning to bedrock is his kill.
            if (updated.block == Blocks.BEDROCK && pos.x == 73 && pos.y == 221 && pos.z == 73 && open(SplitTracker.MAXOR)) {
                subs.onMaxorKilled(now())
            }
        }

        // A Storm pillar stepping down: a pad read.
        on<F7Boss.PillarStep> {
            if (storm.active) { storm.onPillarStep(pillar, tick); crushView.onStep(pillar, tick) }
        }

        on<TickEvent.End> {
            EngineerClient.safely("sim core splits") { SimSplits.tick() }
            if (!DungeonUtils.inDungeons) return@on
            EngineerClient.safely("split bests") { recordSplitBests() }
            if (barriers.size >= DoorBlocks.DOOR_BLOCKS) door(barriers) { at, a, b -> blood.onDoorStart(at, a, b) }
            if (cleared.size >= DoorBlocks.DOOR_BLOCKS) door(cleared) { at, a, b -> blood.onDoorDown(at, a, b) }
            barriers.clear(); cleared.clear()
            for (i in sectionDoor.indices) {
                if (sectionDoor[i] >= SECTION_DOOR_BLOCKS) {
                    subs.onSectionDoor(now(), i + 1)
                }
                sectionDoor[i] = 0
            }

            // Storm and Necron where the server last put them (not where they are drawn, 3 ticks behind).
            if (open(SplitTracker.STORM)) bossWither(level, "Storm")?.positionCodec?.base?.let {
                subs.onStormPosition(now(), it.x, it.y, it.z)
                storm.onPosition(serverTicks, it.x, it.y, it.z)
            }
            if (open(SplitTracker.NECRON)) bossWither(level, "Necron")?.let { necron ->
                necronId = necron.id
                subs.onNecronPosition(now(), necron.positionCodec.base.distanceTo(NECRON_MID))
            }

            // The key is an armor stand named "Wither Key"; it appears where the last mob died.
            if (blood.active) for (e in level.entitiesForRendering()) {
                if (e !is ArmorStand || e.id in keysSeen) continue
                val name = e.customName ?: continue
                if (keyName[e, name]) {
                    keysSeen += e.id
                    blood.onKeySpawned(now(), distanceTo(e))
                }
            }

            // Goldor's leap ends when the last teammate is inside the core.
            val inCore = if (subs.watchingCore || open(SplitTracker.GOLDOR)) everyoneInCore(level) else false
            if (inCore == true) {
                subs.onEveryoneInCore(now())
                moments.onEveryoneInCore(now())
            }
            // The backup, only when the box can't tell (someone out of render distance): Goldor
            // starting to move, which he does once everyone is in.
            if (open(SplitTracker.GOLDOR) && moments.waitingForCore) watchGoldor(level, trusted = inCore == null) else goldorAt = null

            // The Goldor sub split: watched from S4's start (or the core opening).
            subs.s4Start?.let { core.onS4(it.tick) }
            if (core.active) watchCore(level)

            // The Watcher moving off his starting spot, once his first spawns are out.
            if (open(SplitTracker.BLOOD) && moments.waitingForWatcher) watchWatcher(level)
        }

        on<EntityEvent.Add> {
            val e = entity
            when {
                // Fresh crystals sit on the upper platforms (y 238), placed ones on the lower (y 224).
                // Back on top 41 ticks after a laser hit: a hit an ability kept quiet.
                e is EndCrystal && open(SplitTracker.MAXOR) && crystalsSeen.add(e.id) -> if (e.y >= 231) subs.onTopCrystal(now())
                // Necron's death: the burst of TNT he dies in.
                e is PrimedTnt && open(SplitTracker.NECRON) -> onNecronTnt(now())
                // The Watcher's mobs are player entities that are not on the team.
                e is Player && open(SplitTracker.BLOOD) && e.name.string !in teamNames() -> {
                    if (watchedMobs.add(e.id)) subs.onBloodMobSpawn(now())
                }
            }
        }
        on<RenderExtractEvent> {
            if (enabled && showCrushInfo.enabled) with(crushView) { render(hitboxSeconds.value, hitboxMargins.enabled, pillarOutline.enabled, insideColor.value, outsideColor.value) }
        }

        on<EntityEvent.Remove> {
            // Necron's wither going, close by: the backup for his death when the TNT wasn't seen.
            if (entity is WitherBoss && open(SplitTracker.NECRON) && entity.id == necronId && distanceTo(entity) <= 48) {
                necronDead(now().minus(NECRON_GONE))
            }
            // A Witherborn wither (full Storm armor) going is not Maxor's death; one far off is
            // probably out of view, not his death.
            if (Witherborn.isBoss(entity) && open(SplitTracker.MAXOR) && distanceTo(entity) <= 48) subs.onMaxorDead(now())
            watchedMobs.remove(entity.id)
        }
    }

    /**
     * Every living teammate inside the core — the main way everyone-in is found: true, false (a
     * teammate you can see is outside), or null when someone is out of render distance and
     * everyone you can see is in, which the box can't decide.
     */
    private fun everyoneInCore(level: net.minecraft.client.multiplayer.ClientLevel): Boolean? {
        // The dead count as in: a ghost can be anywhere (DeadPlayers has them before the tab list does).
        val alive = DungeonUtils.dungeonTeammates.filter { !com.engineerclient.DeadPlayers.isDead(it) }
        if (alive.isEmpty()) return false
        var unseen = false
        for (mate in alive) {
            val p = mate.entity ?: level.players().firstOrNull { it.name.string == mate.name }
            if (p == null) { unseen = true; continue }
            if (!F7Boss.inCore(p.x, p.y, p.z)) return false
        }
        // Everyone you can see is in, but not everyone can be seen: the box can't say.
        return if (unseen) null else true
    }

    /**
     * The Goldor sub split each tick while it is open: every teammate inside the core box, and
     * Goldor setting off for the core. Both where the server last put them (not where they are
     * drawn, a few ticks behind); you where you are. He creeps along his track at ~0.05 blocks a
     * tick until everyone is in, then goes at ~0.65: setting off is the first step faster than
     * [GOLDOR_GO] a tick, timed from the step's start. A jump of blocks at once is him coming into
     * view, not moving.
     */
    private fun watchCore(level: net.minecraft.client.multiplayer.ClientLevel) {
        if (core.look(serverTicks)) {
            val me = mc.player
            val alive = aliveNames()
            if (me != null && me.name.string in alive) core.observe(me.name.string, inCoreBox(me.x, me.y, me.z), serverTicks)
            for (mate in DungeonUtils.dungeonTeammates) {
                if (mate.name !in alive || mate.name == me?.name?.string) continue
                val p = mate.entity?.takeIf { !it.isRemoved } ?: level.players().firstOrNull { it.name.string == mate.name }
                val at = p?.positionCodec?.base
                core.observe(mate.name, at?.let { inCoreBox(it.x, it.y, it.z) }, serverTicks)
            }
            // Dying after S4's start counts as getting in, at the death (DeadPlayers has it before the tab list).
            for (mate in DungeonUtils.dungeonTeammates) if (com.engineerclient.DeadPlayers.isDead(mate)) core.onDeath(mate.name, serverTicks)
            me?.name?.string?.let { if (com.engineerclient.DeadPlayers.isDead(it)) core.onDeath(it, serverTicks) }
            pasteLastIn()
        }
        if (core.openTick == null || core.goldorMoved != null) return
        val g = coreGoldor
        if (g == null) { bossWither(level, "Goldor")?.let { coreGoldor = Triple(it.id, it.positionCodec.base, serverTicks) }; return }
        val e = level.getEntity(g.first) ?: run { coreGoldor = null; return }
        val at = e.positionCodec.base
        if (at == g.second) return
        val dx = at.x - g.second.x; val dz = at.z - g.second.z
        val d = Math.sqrt(dx * dx + dz * dz)
        val ticks = (serverTicks - g.third).coerceAtLeast(1)
        if (d < 8 && d / ticks > GOLDOR_GO) core.onGoldorMoved(g.third)
        else coreGoldor = Triple(e.id, at, serverTicks)
    }

    /**
     * Paste Last In Core: once all five are in, the last one and their time in party chat, once -
     * only with four teammates all alive and every time exact ([GoldorCore.pasteLine]). Not in
     * singleplayer (the P3 Sim).
     */
    private fun pasteLastIn() {
        if (!com.engineerclient.practice.Recore.let { it.enabled && it.pasteLast } || core.pasted || mc.hasSingleplayerServer() || com.engineerclient.p3sim.P3Sim.inSim) return
        val me = mc.player?.name?.string ?: return
        val mates = DungeonUtils.dungeonTeammates.filter { it.name != me }
        if (mates.size != 4 || mates.any { it.isDead }) return
        val alive = core.counted(aliveNames())
        // Everyone can be in before the core opens: wait for it, or there is no time to paste.
        if (core.lastIn(alive) == null || core.openTick == null) return
        core.pasted = true
        core.pasteLine(alive)?.let { PartyChat.say(it) }
    }

    /** You and your teammates still alive: a dead one is no longer waited for. */
    private fun aliveNames(): List<String> {
        val me = mc.player?.name?.string
        val mates = DungeonUtils.dungeonTeammates
        val out = mates.filter { !it.isDead }.mapTo(ArrayList()) { it.name }
        if (me != null && mates.none { it.name == me }) out += me
        return out.distinct()
    }

    // From S4's start nobody leaves it (Hypixel snaps you back): in 79 recorded F7 runs no one was seen out of it again before the core opened.
    private fun inCoreBox(x: Double, y: Double, z: Double) = F7Boss.inCore(x, y, z)

    /** The TNT seen in the last 2 server ticks of Necron's fight, for his death's burst. */
    private val necronTnt = ArrayDeque<Stamp>()

    /**
     * A TNT appearing during Necron's fight. He dies in a burst of them, 3 or more within 2 server
     * ticks (sometimes split 9 + 1 across two ticks), which since Hypixel's boss update (5 Oct 2026)
     * is the clearest sign of his death: "All this, for nothing..." is no longer said. On F7, EXTRA
     * STATS follows 38-50 ticks later. The single TNT seen earlier in his fight never come 3 at a
     * time.
     */
    private fun onNecronTnt(at: Stamp) {
        necronTnt.addLast(at)
        while (necronTnt.first().tick < at.tick - (DEATH_BURST_TICKS - 1)) necronTnt.removeFirst()
        if (necronTnt.size < DEATH_BURST_TNT) return
        val first = necronTnt.first()
        necronTnt.clear()
        necronDead(first)
    }

    /**
     * Necron dead at [at]. On F7 that is all: his split runs on to the run's end, there being no
     * end animation since Hypixel's boss update. On M7 his kill ends here and the relics begin; his
     * split (and ADM's) runs on to the Wither King's first line, which starts the Dragons. Once a
     * run: his wither going ~20 ticks after the burst calls this again.
     */
    private fun necronDead(at: Stamp) {
        if (necronDiedAt != null) return
        necronDiedAt = at
        if (DungeonUtils.floor?.name?.startsWith("M") == true) subs.onNecronDeath(at)
    }

    /** Necron's wither, as last found, for the backup when his burst is missed. */
    private var necronId: Int? = null
    /** Necron's death this run (his kill's end; on M7 the relics' start). */
    private var necronDiedAt: Stamp? = null

    private val DEATH_BURST_TNT = 3
    private val DEATH_BURST_TICKS = 2
    /**
     * His wither is removed 20-21 server ticks after the burst, in every recorded run where it was
     * seen go.
     */
    private val NECRON_GONE = 20

    private val bossWithers = ArrayList<WitherBoss>()

    /** A boss's wither: the one nearest the name tag carrying [name], or nearest you without one. */
    private fun bossWither(level: net.minecraft.client.multiplayer.ClientLevel, name: String): WitherBoss? {
        val memo = when (name) { "Storm" -> stormTag; "Necron" -> necronTag; else -> goldorTag }
        var tag: net.minecraft.world.entity.Entity? = null
        val withers = bossWithers
        withers.clear()
        for (e in level.entitiesForRendering()) {
            if (e is WitherBoss) { if (Witherborn.isBoss(e)) withers += e; continue }
            if (tag != null || e !is ArmorStand) continue
            val n = e.customName ?: continue
            if (memo[e, n]) tag = e
        }
        val anchor = tag ?: mc.player ?: return null.also { withers.clear() }
        var best: WitherBoss? = null
        var bestD = 0.0
        for (e in withers) {
            val d = e.distanceToSqr(anchor)
            if (best == null || d < bestD) { best = e; bestD = d }
        }
        withers.clear()
        return best
    }

    private val stormTag = NameMemo({ it.string.contains("Storm") })
    private val necronTag = NameMemo({ it.string.contains("Necron") })
    private val goldorTag = NameMemo({ it.string.contains("Goldor") })
    private val keyName = NameMemo({ it.string.contains("Wither Key") || it.string.contains("Blood Key") })

    /** Goldor and where he waits once the core opens. */
    private var goldorAt: Pair<Int, net.minecraft.world.phys.Vec3>? = null
    private var goldorMoved = false

    /**
     * Everyone in the core, read off Goldor — the backup to the player box, used only when [trusted]
     * (someone is out of render distance, so the box can't tell). Once the core opens he holds still
     * until the last player is in, then starts for the core: within 0-5 ticks of it in every
     * recorded run. Only his first move counts. A jump of blocks at once is him coming into view,
     * not moving, and starts the watch again.
     */
    private fun watchGoldor(level: net.minecraft.client.multiplayer.ClientLevel, trusted: Boolean) {
        if (goldorMoved) return
        val at = goldorAt
        if (at == null) { bossWither(level, "Goldor")?.let { goldorAt = it.id to it.position() }; return }
        val e = level.getEntity(at.first) ?: run { goldorAt = null; return }
        val d = e.position().distanceTo(at.second)
        if (d > 8) goldorAt = e.id to e.position()
        else if (d > 0.1) {
            if (trusted) {
                moments.onEveryoneInCore(now())
                subs.onEveryoneInCore(now())
            }
            goldorMoved = true
        }
    }

    private fun open(label: String) = tracker.split(label)?.let { it.stop == null } == true

    private fun teamNames(): Set<String> =
        DungeonUtils.dungeonTeammates.mapTo(HashSet()) { it.name }.also { set -> mc.player?.let { set += it.name.string } }

    /** Each door among [blocks] ([DoorBlocks]), handed to [sink] with the rooms either side of it. */
    private fun door(blocks: List<Pair<Int, Int>>, sink: (Stamp, BloodRunDetail.MapRoom?, BloodRunDetail.MapRoom?) -> Unit) {
        for (d in DoorBlocks.doors(blocks)) {
            val a = room(d.a.first, d.a.second); val b = room(d.b.first, d.b.second)
            sink(now(), a, b)
        }
    }

    private fun room(x: Int, z: Int): BloodRunDetail.MapRoom? {
        if (x !in 0..5 || z !in 0..5) return null
        val r = DungeonScan.tiles[x + z * 6].room ?: return null
        return BloodRunDetail.MapRoom(
            id = System.identityHashCode(r).toString(),
            name = r.name ?: return null,
            fairy = r.type == RoomType.FAIRY,
            entrance = r.type == RoomType.ENTRANCE,
        )
    }

    private const val LINE_HEIGHT = 10

    /** The S1/S2, S2/S3 and S3/S4 doors (x, z), each where its gate stands on Goldor's track. */
    private val SECTION_DOORS = listOf(92..108 to 120..125, 15..20 to 124..140, 0..16 to 47..52)
    /** A door is ~228 barriers going at once; nothing else in P3 clears this many there. */
    private const val SECTION_DOOR_BLOCKS = 100
    private val sectionDoor = IntArray(3)
    private val NECRON_MID = net.minecraft.world.phys.Vec3(54.0, 66.0, 76.0)
    /** Blocks a tick: faster is Goldor setting off for the core (he creeps at ~0.05, goes at ~0.65). */
    private const val GOLDOR_GO = 0.25
    private const val NECRON_LINE = "[BOSS] Necron: "

    /** The Watcher: his id and where he was last tick. */
    private var watcherAt: Pair<Int, net.minecraft.world.phys.Vec3>? = null

    /**
     * The Watcher's move, the way ADM times it: once his dialog is over ("Let's see how you
     * can handle this."), the first tick he moves at least 45 server ticks after that line - the
     * wait skips his settling right as he says it. 55-148 ticks after the line in the recorded runs,
     * depending on the camp, so there is nothing to count it from: without him in view it stays
     * blank. He is the zombie in one of his skins (ADM's Blood Camp list).
     */
    private fun watchWatcher(level: net.minecraft.client.multiplayer.ClientLevel) {
        val handle = moments.watcherHandle ?: return
        val prev = watcherAt
        val e = (prev?.let { level.getEntity(it.first) }
            ?: level.entitiesForRendering().firstOrNull { it is net.minecraft.world.entity.monster.zombie.Zombie && isWatcherHead(it) })
        if (e == null) { watcherAt = null; return }
        watcherAt = e.id to e.position()
        if (prev == null || prev.first != e.id || serverTicks - handle.tick < 45) return
        if (e.position().distanceTo(prev.second) > 0.001) {
            moments.onWatcherMoved(now())
            subs.onWatcherMoved(now())
        }
    }

    private val WATCHER_SKINS = listOf("5662b6fb4b8b", "2739d7f4e66a", "bf6e1e7ed365", "4cec40008e1c", "b37dd18b5983", "f5f0d78fe38d", "51967db5e319", "9fd61e8055f6", "e5c1dc47a04c")

    private fun isWatcherHead(e: net.minecraft.world.entity.Entity): Boolean {
        val head = (e as? net.minecraft.world.entity.LivingEntity)?.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD) ?: return false
        val tex = head.texture ?: return false
        val decoded = runCatching { String(java.util.Base64.getDecoder().decode(tex)) }.getOrNull() ?: return false
        return WATCHER_SKINS.any { it in decoded }
    }

    private fun distanceTo(e: net.minecraft.world.entity.Entity): Double = mc.player?.distanceTo(e)?.toDouble() ?: 0.0

    /** The blood rush HUD's lines, at its detail level; none in the boss with Hide In Boss on. */
    private fun bloodLines(): List<String> {
        if (bloodHideInBoss.enabled && DungeonUtils.inBoss) return emptyList()
        return blood.lines(bloodLevel.value, now(), totalRow.enabled)
    }

    /**
     * The Storm sub split's lines: each step graded on its own clock ([SubSplitGrades]: bands on
     * F7, gold for a best, gray for a step that never varies), its other clock in brackets, and in
     * Detailed what happened during it, timed from his phase's start.
     */
    private fun stormLines(): List<String> {
        val split = tracker.split(SplitTracker.STORM) ?: return emptyList()
        val now = now()
        val floor = DungeonUtils.floor?.name
        val bests = bests(floor)
        val steps = subs.forSplit(SplitTracker.STORM)
        val ids = subs.idsForSplit(SplitTracker.STORM)
        val graded = steps.mapIndexed { i, st ->
            val stop = st.stop ?: now
            val ms = stop.realMs - st.start.realMs
            val ticks = (stop.tick - st.start.tick).toLong()
            val id = ids.getOrElse(i) { "" }
            val value = SubSplitGrades.value(id, ms, ticks, (stop.tick - split.start.tick).toLong())
            val own = st.label.take(2).replace('&', '§')
            val grade = SubSplitGrades.colour(id, value, st.stop != null, validBest(id, bests[id], floor), floor, own)
            val real = SubSplitGrades.clock(id) == SubSplitGrades.Clock.REAL
            Triple(st, grade + SplitFormat.seconds(if (real) ms else ticks * 50), SplitFormat.seconds(if (real) ticks * 50 else ms))
        }
        if (graded.isEmpty()) return emptyList()
        if (stormLevel.value == StormLevel.COMPACT) return listOf("§bStorm: " + graded.joinToString(" §8| ") { it.second })

        val stop = split.stop ?: now
        val out = mutableListOf("§bStorm §f" + SplitFormat.seconds((stop.tick - split.start.tick) * 50L))
        val start = storm.start
        val moments = storm.moments()
        // Moments are in phase ticks: the phase starts a tick before his first line, the split on it.
        fun at(m: StormDetail.Moment) = (start ?: (split.start.tick - 1)) + m.tick
        moments.filter { at(it) < graded.first().first.start.tick }.forEach { out += moment(it) }
        graded.forEachIndexed { i, (st, time, other) ->
            out += st.label.take(2).replace('&', '§') + st.label.drop(2) + " " + time + " §8(§7" + other + "§8)"
            val end = graded.getOrNull(i + 1)?.first?.start?.tick ?: Int.MAX_VALUE
            moments.filter { at(it) >= st.start.tick && at(it) < end }.forEach { out += moment(it) }
        }
        return out
    }

    private fun moment(m: StormDetail.Moment) = " §8· " + m.text + " §7" + StormDetail.secs(m.tick)

    /**
     * The run's pace ([SplitPace]) against the Pace targets - each split's setting, else the PB, else
     * its dark green time - on F7 once the run has started; null otherwise (no dark green times off F7).
     */
    fun pace(now: Stamp = now()): SplitPace.Clocks? {
        if (DungeonUtils.floor?.name != "F7") return null
        val splits = tracker.splits()
        if (splits.isEmpty()) return null
        return SplitPace.pace(splits, { label -> subs.forSplit(label).zip(subs.idsForSplit(label)) { s, id -> SplitPace.Sub(id, s) } }, now,
            { label -> SplitsLook.paceTarget(label, false) })
    }

    /** Splits whose best this run has already been looked at. */
    private val bestsChecked = HashSet<String>()

    /** False for a P3 Sim run: the phases before its start are Pace targets, not times. */
    private var realRun = true

    /**
     * Times this run can be kept as bests and recents. Not in the P3 Sim, also checked directly:
     * a world load there (a respawn) resets [realRun] while its back-filled times are still up.
     */
    private val keepsTimes get() = realRun && !com.engineerclient.p3sim.P3Sim.inSim && !mc.hasSingleplayerServer()

    /**
     * Each split as it ends, as a best for its floor (F7, M7) when it is one - every split, the
     * portal too, whatever the splits HUD shows: Pace's targets are these. Only a split that ran
     * from its own line to the next split's (none missed in between) is a time. On M7 Necron's ends
     * at the Wither King's first line (the Dragons' start): none if that wasn't seen.
     */
    private fun recordSplitBests() {
        val floor = DungeonUtils.floor?.name?.takeIf { it == "F7" || it == "M7" } ?: return
        if (!keepsTimes) return
        val splits = tracker.splits()
        splits.forEachIndexed { i, split ->
            val stop = split.stop ?: return@forEachIndexed
            val next = splits.getOrNull(i + 1)
            // M7: Necron's split without the Dragons after it ran on to the run's end.
            if (floor == "M7" && split.label == SplitTracker.NECRON && next?.label != SplitTracker.DRAGONS) return@forEachIndexed
            if (!bestsChecked.add(split.label)) return@forEachIndexed
            val order = SplitPace.ALL.indexOf(split.label)
            // The last split: Necron on F7, the Dragons on M7.
            val whole = if (next != null) SplitPace.ALL.indexOf(next.label) == order + 1
                else split.label == SplitTracker.DRAGONS || (floor == "F7" && split.label == SplitTracker.NECRON)
            val id = SplitPace.SPLIT_IDS[split.label] ?: return@forEachIndexed
            if (!whole) return@forEachIndexed
            recordBest(floor, id, SubSplitGrades.value(id, stop.realMs - split.start.realMs, (stop.tick - split.start.tick).toLong()), true)
            recordRecent(floor, id, SplitPace.Clocks(stop.realMs - split.start.realMs, (stop.tick - split.start.tick).toLong()))
        }
    }

    /** Lag as of each of the last second's server ticks, newest last (server ticks come on the network thread). */
    private val lagSamples = ArrayDeque<Long>()
    /** Lag has reached a tick (50 ms) this run: it stays up from then on. */
    private var lagShown = false

    /**
     * Time lost to lag so far on the tick-timed splits, or null while it isn't shown (before the
     * run starts, and until it first reaches a tick). Taken as each server tick comes, not as of
     * now - between ticks it climbed by up to 50 ms and fell back on each, flickering on and off -
     * and the lowest of the last second's, since a tick arriving late over the network isn't lag.
     */
    /** The terminal sections so far (Sub Splits' S1-S4), each as ms and ticks; empty unless Sub Splits is on. */
    fun termSections(): List<Pair<Long, Long>> {
        val n = now()
        return subs.forSplit(SplitTracker.TERMS).map { s ->
            val end = s.stop ?: n
            (end.realMs - s.start.realMs) to (end.tick - s.start.tick).toLong()
        }
    }

    fun lag(): Long? = synchronized(lagSamples) { lagSamples.minOrNull()?.takeIf { lagShown } }

    private fun sampleLag(at: Stamp) {
        val splits = tracker.splits().takeIf { it.isNotEmpty() } ?: return
        val ms = SplitPace.lag(splits, at)
        synchronized(lagSamples) {
            lagSamples.addLast(ms)
            while (lagSamples.size > 20) lagSamples.removeFirst()
            if ((lagSamples.minOrNull() ?: 0) >= 50) lagShown = true
        }
    }

    /** A best kept here, for ADM's own splits too ([SplitsLook]). */
    fun bestOf(floor: String, id: String): Long? = validBest(id, SubSplitGrades.bestsView(bestsText(floor))[id], floor)

    /**
     * Records a finished [value] of [id] as the best on [floor] when it is one. Never in a P3 Sim
     * run, whose earlier rows (ADM's too, via [SimSplits]) are Pace targets, not times.
     */
    fun recordBest(floor: String, id: String, value: Long, finished: Boolean) {
        if (!finished || !keepsTimes || !SubSplitGrades.canBeBest(id, value, floor)) return
        if (value >= (bestOf(floor, id) ?: Long.MAX_VALUE)) return
        val bests = bests(floor)
        bests[id] = value
        saveBests(floor, bests)
    }

    /** A kept best, unless it is under its step's floor (kept before the floor was raised): then none. */
    private fun validBest(id: String, best: Long?, floor: String?): Long? = best?.takeIf { SubSplitGrades.canBeBest(id, it, floor) }

    private fun recentText(floor: String?) = when (floor) { "F7" -> recentF7; "M7" -> recentM7; else -> "" }

    /**
     * [recent], parsed once per saved text: [typical] asks every frame (the splits HUD and pace), and parsing the
     * setting each time was ~11% of the render thread. Read only; [recordRecent] parses its own copy.
     */
    private val recentParsed = HashMap<String, Pair<String, Map<String, List<SplitPace.Clocks>>>>()
    private fun recentView(floor: String): Map<String, List<SplitPace.Clocks>> {
        val text = recentText(floor)
        recentParsed[floor]?.let { (t, m) -> if (t === text) return m }
        return recent(floor).also { recentParsed[floor] = text to it }
    }

    private fun recent(floor: String?): MutableMap<String, MutableList<SplitPace.Clocks>> =
        recentText(floor).split(',').mapNotNull { e ->
            val (k, v) = e.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            k.trim() to v.split('|').mapNotNull { c ->
                val (ms, ticks) = c.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
                SplitPace.Clocks(ms.toLongOrNull() ?: return@mapNotNull null, ticks.toLongOrNull() ?: return@mapNotNull null)
            }.toMutableList()
        }.toMap(HashMap())

    private fun recordRecent(floor: String, id: String, c: SplitPace.Clocks) {
        val all = recent(floor)
        val list = all.getOrPut(id) { mutableListOf() }
        list += c
        while (list.size > RECENT) list.removeAt(0)
        val text = all.entries.sortedBy { it.key }.joinToString(",") { (k, v) -> k + "=" + v.joinToString("|") { "${it.ms}:${it.ticks}" } }
        when (floor) { "F7" -> recentF7 = text; "M7" -> recentM7 = text; else -> return }
        unsaved = true
    }

    /**
     * [label]'s (SplitTracker's) typical time on [floor]: the median of its last [RECENT] whole times,
     * each clock on its own; null with fewer than [RECENT_MIN] kept.
     */
    fun typical(floor: String, label: String): SplitPace.Clocks? {
        val id = SplitPace.SPLIT_IDS[label] ?: return null
        val view = recentView(floor)
        // Per parsed view (a new one each time the saved text changes), so the medians are sorted once, not every frame.
        val cache = typicalCache.takeIf { it.first === view } ?: (view to HashMap<String, SplitPace.Clocks?>()).also { typicalCache = it }
        return cache.second.getOrPut(id) {
            val list = view[id]?.takeIf { it.size >= RECENT_MIN } ?: return@getOrPut null
            fun median(v: List<Long>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
            SplitPace.Clocks(median(list.map { it.ms }), median(list.map { it.ticks }))
        }
    }
    private var typicalCache: Pair<Map<String, List<SplitPace.Clocks>>, HashMap<String, SplitPace.Clocks?>> = emptyMap<String, List<SplitPace.Clocks>>() to HashMap()

    private fun bestsText(floor: String?) = when (floor) { "F7" -> bestsF7; "M7" -> bestsM7; else -> "" }
    private fun bests(floor: String?): MutableMap<String, Long> = SubSplitGrades.parseBests(bestsText(floor))

    private fun saveBests(floor: String?, bests: Map<String, Long>) {
        val text = SubSplitGrades.formatBests(bests)
        when (floor) { "F7" -> bestsF7 = text; "M7" -> bestsM7 = text; else -> return }
        unsaved = true
    }

    private var unsaved = false

    private fun saveTimes() {
        if (!unsaved) return
        unsaved = false
        com.adm.features.ModuleManager.configs.firstOrNull { it.modules[name.lowercase()] === this }?.saveModule(this)
    }

    private fun draw(gfx: GuiGraphicsExtractor, lines: List<String>): Pair<Int, Int> {
        if (lines.isEmpty()) return 0 to 0
        // The compact blood rush: door | key, name, total - the times right-aligned so they line
        // up, the name left-aligned; the cells carry their own spacing and the door its bar.
        if (lines.any { '\t' in it }) return table(gfx, lines, right = setOf(0, 1, 3))
        lines.forEachIndexed { i, line -> gfx.text(line, 0, i * LINE_HEIGHT, Colors.WHITE, shadow = true) }
        return lines.maxOf { mc.font.width(it) } to lines.size * LINE_HEIGHT
    }

    /**
     * Tab-separated rows drawn as a table: every column as wide as its widest cell, left-aligned
     * except the columns in [right]. Text padded with spaces cannot do this — a digit and a space
     * are different widths.
     */
    private fun table(gfx: GuiGraphicsExtractor, lines: List<String>, right: Set<Int>): Pair<Int, Int> {
        val rows = lines.map { it.split('\t') }
        val cols = rows.maxOf { it.size }
        val widths = IntArray(cols) { c -> rows.maxOf { r -> r.getOrNull(c)?.let(mc.font::width) ?: 0 } }
        // Where each column starts.
        val starts = IntArray(cols)
        for (c in 1 until cols) starts[c] = starts[c - 1] + widths[c - 1]
        rows.forEachIndexed { i, row ->
            val y = i * LINE_HEIGHT
            row.forEachIndexed { c, cell ->
                if (cell.isEmpty()) return@forEachIndexed
                val x = if (c in right) starts[c] + widths[c] - mc.font.width(cell) else starts[c]
                gfx.text(cell, x, y, Colors.WHITE, shadow = true)
            }
        }
        return starts[cols - 1] + widths[cols - 1] to lines.size * LINE_HEIGHT
    }
}
