package com.engineerclient.splits

import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.EngineerClient
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.misc.Witherborn
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.events.BlockUpdateEvent
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.LocationChangeEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.EventBus
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.utils.NameMemo
import com.engineerclient.storm.StormCrush
import com.engineerclient.storm.StormCrushView
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.RoomType
import adm.ec.utils.Colors
import adm.ec.utils.render.text
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.Island
import adm.ec.utils.texture
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks

// BR + Goldor sub-split HUDs + run tracking behind Engineer Splits look (splits drawn by ADM Splits, see SplitsLook): bests,
// Pace, lag. SplitTracker=splits, SubSplitTracker=boss steps (Pace targets), BloodRunDetail=rush; fed chat, real+server clocks,
// world. Detail: Compact (row per room), Detailed (labelled lines), Debug (+extra moments).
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

    private fun inDungeonOrSim() = DungeonUtils.inDungeons || com.engineerclient.p3sim.P3Sim.inSim

    private fun bloodHash(): Long =
        if (!inDungeonOrSim() || (bloodHideInBoss.enabled && DungeonUtils.inBoss)) 0L
        else EngineerHudCache.countWhile(blood.active) { if (blood.over) 1L else 0L }

    // Boss sub-split bests per floor; SubSplitGrades units: ticks, ms for real-time steps.
    private var bestsF7 by StringSetting("Sub Split Bests F7", "", 2048, desc = "", placeholder = "").hide()
    private var bestsM7 by StringSetting("Sub Split Bests M7", "", 2048, desc = "", placeholder = "").hide()

    // Last RECENT whole times per floor, both clocks, oldest first: `split.open=ms:ticks|ms:ticks,split.blood=...`; Pace From Recent Runs uses median.
    private var recentF7 by StringSetting("Recent Splits F7", "", 8192, desc = "", placeholder = "").hide()
    private var recentM7 by StringSetting("Recent Splits M7", "", 8192, desc = "", placeholder = "").hide()
    private const val RECENT = 20
    // Fewer kept -> no typical; Pace uses target.
    private const val RECENT_MIN = 5

    private val moments = BossMoments()

    // ClickGUI order: HUD toggle, detail, Total, Hide In Boss. Made up front: HUD must exist before the run.
    private val bloodHud = registerSetting(
        HUD("BR Sub Split", "What happened inside Blood Rush, room by room.", true, 780, 229, 0.9f) { example ->
            if (example) return@HUD draw(this, listOf(
                "§70.52s §8| \t§c1.73s \t§5Hallway: \t§62.31s",
                "\t§411.73s \t§dDino: \t§622.31s",
            ))
            draw(this, bloodLines())
        }.withStateHash { bloodHash() }
    )

    private fun hudOn() = bloodHud.value.enabled

    private val bloodLevel = registerSetting(SelectorSetting("Blood Rush Detail", BloodRunDetail.Level.COMPACT, desc = "How much the Blood Rush sub-split HUD shows. Debug adds every extra moment known about it."))
        .withDependency { hudOn() }
    private val totalRow = registerSetting(
        BooleanSetting("Blood Rush Total Row", true, desc = "The averages row at the bottom of the compact blood rush splits.")
    ).withDependency { hudOn() && bloodLevel.value == BloodRunDetail.Level.COMPACT }
    private val bloodHideInBoss = registerSetting(
        BooleanSetting("Blood Rush Hide In Boss", false, desc = "Hides the blood rush sub splits once you are in the boss.")
    ).withDependency { hudOn() }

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
        }.withStateHash {
            if (!inDungeonOrSim()) 0L
            else EngineerHudCache.countWhile(tracker.counting(SplitTracker.STORM) || subs.counting(SplitTracker.STORM), stormDone)
        }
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

    private val core = GoldorCore()
    private val goldorHud = registerSetting(
        HUD("Goldor Sub Split", "Watched from S4's start: when each player got into the core, timed from the core opening (teal and negative if they were in before it opened, grey with ~ if they weren't in view just before), and when Goldor started moving. Shown until the run ends.", true, 750, 10, 1f) { example ->
            if (example) return@HUD draw(this, listOf("§eCore", "§7Teammate §3-2.40s", "§fYou §a0.05s", "§7Another §8~0.50s", "§7Last §61.35s", "§eGoldor moved §f1.40s §8(+0.05s after the last in)"))
            draw(this, goldorLines())
        }.withStateHash { goldorHash() }
    )

    private fun goldorLines() = if (!inDungeonOrSim() || core.startTick == null) emptyList() else core.lines(serverTicks, mc.player?.name?.string, core.counted(aliveNames()))
    private val goldorHash = EngineerHudCache.linesHash { goldorLines() }

    private val termHud = registerSetting(
        HUD("Terminal Sub Split", "How long each terminal section took.", true, 750, 80, 1f) { example ->
            draw(this, termLines(if (example) listOf(8_700L to 174L, 7_700L to 154L, 9_100L to 182L, 10_350L to 207L) else termSections()))
        }.withStateHash {
            if (!inDungeonOrSim()) 0L
            else EngineerHudCache.countWhile(subs.counting(SplitTracker.TERMS), termsDone)
        }
    )
    private fun termLines(times: List<Pair<Long, Long>>) = times.mapIndexedNotNull { i, (ms, ticks) ->
        if (!termShown.getOrElse(i) { true }) return@mapIndexedNotNull null
        "§6S${i + 1} §a${SplitFormat.seconds(ms)}" + if (adm.ec.features.impl.skyblock.Splits.showTickTime) " §8(§7${SplitFormat.seconds(ticks * 50)}§8)" else ""
    }
    private val termsDone = EngineerHudCache.linesHash { termLines(termSections()) }
    private val termShownSettings: List<BooleanSetting> = (1..4).map { n ->
        registerSetting(BooleanSetting("Show S$n", true, desc = "Terminal section $n.")).withDependency { termHud.value.enabled }
    }
    private val termShown: List<Boolean> get() = termShownSettings.map { it.value }

    private var coreGoldor: Triple<Int, net.minecraft.world.phys.Vec3, Int>? = null

    // World watchers, only while relevant.
    private val barriers = mutableListOf<Pair<Int, Int>>()
    private val cleared = mutableListOf<Pair<Int, Int>>()
    private val keysSeen = HashSet<Int>()
    private val crystalsSeen = HashSet<Int>()
    // Watcher mobs in view; dedupe re-adds.
    private val watchedMobs = HashSet<Int>()

    private fun resetRun() {
        saveTimes()
        bestsChecked.clear(); realRun = true
        synchronized(lagSamples) { lagShown = false; lagSamples.clear(); lagMs = -1L }
        tracker.reset(); subs.reset(); blood.reset(); moments.reset()
        core.reset(); coreGoldor = null
        storm.reset(); crushView.reset()
        goldorAt = null; goldorMoved = false; necronId = null; necronDiedAt = null; watcherAt = null
        barriers.clear(); cleared.clear(); keysSeen.clear(); crystalsSeen.clear(); watchedMobs.clear(); necronTnt.clear()
        keyName.clear(); ents.off()
        syncWatches()
    }

    // P3 Sim start at label's phase (client thread, before its lines): fresh run here + ADM (SimSplits); earlier phases = Pace targets.
    // termsDone: sections done when starting mid-terminals (no Goldor line to start split).
    fun simStart(label: String, termsDone: Int = 0) {
        resetRun()
        realRun = false
        val before = { l: String ->
            val ms = SimSplits.coreName(l)?.let { SimSplits.target(it) } ?: SplitPace.ref(l)?.ms ?: 0L
            SplitTracker.Clock(ms, (ms / 50).toInt())
        }
        val head = (1..termsDone).mapNotNull { SplitPace.subRef("terms.s$it") }
        val headClock = SplitTracker.Clock(head.sumOf { it.ms }, head.sumOf { it.ticks }.toInt())
        // P3/S1 start plays Storm's end first (StormEnd.LEAD 3s; game's 3.1s since boss update) and ADM's Storm row spans it ->
        // ADM starts that far into Storm (Storm Pace target or dark green 41.3s, minus lead) so "Storm took" is real.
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
            // Prior sections at Pace times so section steps run.
            if (head.size == termsDone) {
                val back = IntArray(termsDone + 1)
                for (s in termsDone downTo 1) back[s - 1] = back[s] + head[s - 1].ticks.toInt()
                subs.startTerms(termsDone + 1, back.map { at.minus(it) })
            }
        } else tracker.startAt(label, before)
        syncWatches()
    }

    fun simStop() {
        resetRun()
        SimSplits.stop()
    }

    // Block changes matter only in blood rush, Terms and Maxor: subscribed just then (mixin skips posting with no listener).
    // Synced right after each chat line / reset, so updates later in the same tick are seen as before.
    private object BlockWatch {
        init {
            // Door: 36 blocks -> barrier on start, -> air when down; nothing else in rush changes 36 at once.
            on<BlockUpdateEvent> {
                if (blood.active) {
                    if (updated.block == Blocks.BARRIER && old.block != Blocks.BARRIER) barriers += pos.x to pos.z
                    else if (old.block == Blocks.BARRIER && updated.isAir) cleared += pos.x to pos.z
                }
                // Section door: ~228 barriers -> air on the tick section ends (last completion + gate). Immune to chat cleaners.
                if (old.block == Blocks.BARRIER && updated.isAir && open(SplitTracker.TERMS)) {
                    val section = SECTION_DOORS.indexOfFirst { (x, z) -> pos.x in x && pos.z in z }
                    if (section >= 0) sectionDoor[section]++
                }
                // Maxor beacon (73,221,73) -> bedrock = kill.
                if (updated.block == Blocks.BEDROCK && pos.x == 73 && pos.y == 221 && pos.z == 73 && open(SplitTracker.MAXOR)) {
                    subs.onMaxorKilled(now())
                }
            }
        }
    }

    private object EntityWatch {
        init {
            on<EntityEvent.Add> { ents.add(entity) }
            on<EntityEvent.Remove> { ents.remove(entity) }
            on<EntityEvent.SetData> { ents.data(entity) }
        }
    }

    private val ents = LoadedEntities(listOf("Storm", "Necron", "Goldor")) { if (it) EventBus.subscribe(EntityWatch) else EventBus.unsubscribe(EntityWatch) }

    private fun syncWatches() {
        val on = this in EventBus.activeSubscribers
        val blocks = on && (blood.active || open(SplitTracker.TERMS) || open(SplitTracker.MAXOR))
        if (blocks != (BlockWatch in EventBus.activeSubscribers)) if (blocks) EventBus.subscribe(BlockWatch) else EventBus.unsubscribe(BlockWatch)
        if (!on) ents.off()
    }

    // Tick wave: bus subscription follows its inputs via SubscribeWhile (module toggles and BooleanSetting changes call
    // SubscribeWhile.changed()) instead of a per-tick check (A/B: Tick Engine > Polls > Splits Bus Gate; shadow counts ticks
    // where the subscription disagreed with the wish).
    object Tw {
        @JvmField @Volatile var gate = true
        @JvmField @Volatile var shadow = false
        @JvmField var mismatches = 0L
        @JvmField var tickToggles = 0L
    }

    // Recore's Paste Last In Core uses Goldor tracking here -> subscribed if either wants it (nothing drawn).
    private fun wantsBus() = enabled || com.engineerclient.practice.Recore.let { it.enabled && it.pasteLast }

    fun install() {
        adm.ec.events.core.SubscribeWhile.add(this) { Tw.gate && wantsBus() || !Tw.gate && this in EventBus.activeSubscribers }
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register {
            EngineerClient.safely("sub splits tick gate") {
                if (!Tw.gate || Tw.shadow) {
                    val want = wantsBus()
                    val on = this in EventBus.activeSubscribers
                    if (!Tw.gate) {
                        if (want && !on) { EventBus.subscribe(this); Tw.tickToggles++ } else if (!want && on) { EventBus.unsubscribe(this); Tw.tickToggles++ }
                    } else if (want != on) {
                        Tw.mismatches++
                        if (Tw.mismatches <= 20) EngineerClient.logger.warn("[TickWave][SplitsGateShadow] want={} subscribed={} module={} recore={}", want, on, enabled, com.engineerclient.practice.Recore.enabled)
                    }
                }
                syncWatches()
                // ADM splits graded regardless of this module/HUD.
                if (keepsTimes && DungeonUtils.inDungeons) EngineerClient.safely("splits look bests") { SplitsLook.recordBestsIfChanged() } else SplitsLook.forgetBests()
            }
        }
    }

    private fun Stamp.minus(ticks: Int) = Stamp(realMs - ticks * 50L, tick - ticks)

    init {
        // 3 HUDs default off; ADM's HUD flag would also remove their toggle.
        bloodHud.value.enabled = false; stormHud.value.enabled = false; goldorHud.value.enabled = false
        on<LevelEvent.Load> { resetRun() }
        on<LevelEvent.Unload> { resetRun() }
        on<LocationChangeEvent> { if (current != Island.Dungeon) resetRun() }

        // ADM server tick: lags behind real time.
        on<TickEvent.ServerClient>(gate = adm.ec.events.core.GateState.DUNGEON) {
            // all of it is run state, empty outside dungeons (reset on world load; P3 Sim sets the dungeon area)
            if (!DungeonUtils.inDungeons) return@on
            val now = adm.ec.utils.ServerUtils.serverTick.toInt()
            EngineerClient.safely("sub splits tick") { subs.onServerTick(); sampleLag(Stamp(adm.ec.utils.ServerUtils.arrivedMs, now)) }
            EngineerClient.safely("storm detail") {
                storm.onServerTick(now)
                // Show Crush Info: each 20t crush check, lightning -> death.
                val t = storm.phase(now)
                if (enabled && showCrushInfo.enabled && storm.checking && t != null && StormCrush.isCheck(t))
                    crushView.check(now)?.let { (v, armed) -> storm.onCheck(now, v, armed) }
            }
        }

        // Raw off network: chat cleaners drop the terminal/gate lines splits use.
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay || !DungeonUtils.inDungeons) return@onReceive
            val text = it.chatText
            val at = now()
            EngineerClient.mc.execute {
                EngineerClient.safely("splits chat") {
                    if (!DungeonUtils.inDungeons) return@safely
                    // P3 Sim practice: no splits (own timer); its lines would restart them.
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
                syncWatches()
            }
        }

        // Storm pillar steps down = pad read.
        on<F7Boss.PillarStep> {
            if (storm.active) { storm.onPillarStep(pillar, tick); crushView.onStep(pillar, tick) }
        }

        on<TickEvent.End> {
            EngineerClient.safely("sim core splits") { SimSplits.tick() }
            ents.tick()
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

            // Storm/Necron at server pos (drawn pos lags 3t).
            if (open(SplitTracker.STORM)) bossWither(level, "Storm")?.positionCodec?.base?.let {
                subs.onStormPosition(now(), it.x, it.y, it.z)
                storm.onPosition(serverTicks, it.x, it.y, it.z)
            }
            if (open(SplitTracker.NECRON)) bossWither(level, "Necron")?.let { necron ->
                necronId = necron.id
                subs.onNecronPosition(now(), necron.positionCodec.base.distanceTo(NECRON_MID))
            }

            // Key = armor stand "Wither Key", spawns where last mob died.
            if (blood.active) for (e in ents.newStands(level)) {
                if (e.id in keysSeen) continue
                val name = e.customName ?: continue
                if (keyName[e, name]) {
                    keysSeen += e.id
                    blood.onKeySpawned(now(), distanceTo(e))
                }
            }

            // Goldor leap ends when last teammate is in core.
            val inCore = if (subs.watchingCore || open(SplitTracker.GOLDOR)) everyoneInCore(level) else false
            if (inCore == true) {
                subs.onEveryoneInCore(now())
                moments.onEveryoneInCore(now())
            }
            // Backup when box can't tell (someone out of render): Goldor moves once all in.
            if (open(SplitTracker.GOLDOR) && moments.waitingForCore) watchGoldor(level, trusted = inCore == null) else goldorAt = null

            subs.s4Start?.let { core.onS4(it.tick) }
            if (core.active) watchCore(level)

            // Watcher leaves start spot after first spawns.
            if (open(SplitTracker.BLOOD) && moments.waitingForWatcher) watchWatcher(level)
        }

        on<EntityEvent.Add> {
            val e = entity
            when {
                // Fresh crystals y238 (upper), placed y224 (lower).
                // Back on top 41t after laser hit: catches hits whose stun line was suppressed.
                e is EndCrystal && open(SplitTracker.MAXOR) && crystalsSeen.add(e.id) -> if (e.y >= 231) subs.onTopCrystal(now())
                // Necron death = TNT burst.
                e is PrimedTnt && open(SplitTracker.NECRON) -> onNecronTnt(now())
                // Watcher mobs = player entities not on team.
                e is Player && open(SplitTracker.BLOOD) && e.name.string !in teamNames() -> {
                    if (watchedMobs.add(e.id)) subs.onBloodMobSpawn(now())
                }
            }
        }
        on<RenderExtractEvent> {
            if (enabled && showCrushInfo.enabled) with(crushView) { render(hitboxSeconds.value, hitboxMargins.enabled, pillarOutline.enabled, insideColor.value, outsideColor.value) }
        }

        on<EntityEvent.Remove> {
            // Necron wither removed nearby: backup death signal if TNT missed.
            if (entity is WitherBoss && open(SplitTracker.NECRON) && entity.id == necronId && distanceTo(entity) <= 48) {
                necronDead(now().minus(NECRON_GONE))
            }
            // Witherborn (full Storm armor) removal != Maxor death; far-off removal = likely left view.
            if (Witherborn.isBoss(entity) && open(SplitTracker.MAXOR) && distanceTo(entity) <= 48) subs.onMaxorDead(now())
            watchedMobs.remove(entity.id)
        }
    }

    // All living teammates in core box (primary): true/false (visible one outside)/null (someone out of render, all visible in).
    private fun everyoneInCore(level: net.minecraft.client.multiplayer.ClientLevel): Boolean? {
        // Dead count as in: ghost anywhere (DeadPlayers knows before tab).
        val alive = DungeonUtils.dungeonTeammates.filter { !com.engineerclient.DeadPlayers.isDead(it.name) }
        if (alive.isEmpty()) return false
        var unseen = false
        for (mate in alive) {
            val p = mate.entity ?: level.players().firstOrNull { it.name.string == mate.name }
            if (p == null) { unseen = true; continue }
            if (!F7Boss.inCore(p.x, p.y, p.z)) return false
        }
        return if (unseen) null else true
    }

    // Each tick while open: teammates in core box + Goldor setting off. Server positions (drawn lags few ticks); self = actual.
    // Goldor creeps ~0.05 b/t until all in, then ~0.65: set-off = first step > GOLDOR_GO, timed from step start. Multi-block jump = entering view.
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
            // Death after S4 start = got in at death time (DeadPlayers before tab).
            for (mate in DungeonUtils.dungeonTeammates) if (com.engineerclient.DeadPlayers.isDead(mate.name)) core.onDeath(mate.name, serverTicks)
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

    // Once all 5 in: last one + time to party chat, once. Only 4 teammates alive + all times exact (GoldorCore.pasteLine); not singleplayer.
    private fun pasteLastIn() {
        if (!com.engineerclient.practice.Recore.let { it.enabled && it.pasteLast } || core.pasted || mc.hasSingleplayerServer() || com.engineerclient.p3sim.P3Sim.inSim) return
        val me = mc.player?.name?.string ?: return
        val mates = DungeonUtils.dungeonTeammates.filter { it.name != me }
        if (mates.size != 4 || mates.any { it.isDead }) return
        val alive = core.counted(aliveNames())
        // All may be in before core opens: wait for open, else no time to paste.
        if (core.lastIn(alive) == null || core.openTick == null) return
        core.pasted = true
        core.pasteLine(alive)?.let { PartyChat.say(it) }
    }

    // Alive only: dead not waited for.
    private fun aliveNames(): List<String> {
        val me = mc.player?.name?.string
        val mates = DungeonUtils.dungeonTeammates
        val out = mates.filter { !it.isDead }.mapTo(ArrayList()) { it.name }
        if (me != null && mates.none { it.name == me }) out += me
        return out.distinct()
    }

    // From S4 start nobody leaves (Hypixel snaps back): 79 recorded F7 runs, none seen out before core open.
    private fun inCoreBox(x: Double, y: Double, z: Double) = F7Boss.inCore(x, y, z)

    private val necronTnt = ArrayDeque<Stamp>()

    // Necron death = 3+ TNT within 2 server ticks (sometimes 9+1 split). Since 5 Oct 2026 boss update no "All this, for nothing...".
    // F7: EXTRA STATS 38-50t later. Earlier single TNTs never 3 at once.
    private fun onNecronTnt(at: Stamp) {
        necronTnt.addLast(at)
        while (necronTnt.first().tick < at.tick - (DEATH_BURST_TICKS - 1)) necronTnt.removeFirst()
        if (necronTnt.size < DEATH_BURST_TNT) return
        val first = necronTnt.first()
        necronTnt.clear()
        necronDead(first)
    }

    // F7: no end animation -> split runs to run end. M7: kill ends, relics begin; split (+ADM's) runs to Wither King's first line
    // (Dragons start). Once/run; wither removal ~20t later recalls.
    private fun necronDead(at: Stamp) {
        if (necronDiedAt != null) return
        necronDiedAt = at
        if (DungeonUtils.floor?.name?.startsWith("M") == true) subs.onNecronDeath(at)
    }

    private var necronId: Int? = null
    private var necronDiedAt: Stamp? = null

    private val DEATH_BURST_TNT = 3
    private val DEATH_BURST_TICKS = 2
    // Wither removed 20-21 server ticks after burst in every recorded run -> backup.
    private val NECRON_GONE = 20

    private fun bossWither(level: net.minecraft.client.multiplayer.ClientLevel, name: String): WitherBoss? = ents.wither(level, name, mc.player)

    private val keyName = NameMemo(compute = { it.string.contains("Wither Key") || it.string.contains("Blood Key") })

    private var goldorAt: Pair<Int, net.minecraft.world.phys.Vec3>? = null
    private var goldorMoved = false

    // Backup to player box, only when trusted (box can't tell). After core opens Goldor static until last player in, then
    // moves within 0-5t (every recorded run). First move only. Multi-block jump = entering view -> restart watch.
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

    private fun open(label: String) = tracker.open(label)

    private fun teamNames(): Set<String> =
        DungeonUtils.dungeonTeammates.mapTo(HashSet()) { it.name }.also { set -> mc.player?.let { set += it.name.string } }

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

    private val SECTION_DOORS = listOf(92..108 to 120..125, 15..20 to 124..140, 0..16 to 47..52)
    // Door = ~228 barriers at once; nothing else in P3 clears this many.
    private const val SECTION_DOOR_BLOCKS = 100
    private val sectionDoor = IntArray(3)
    private val NECRON_MID = net.minecraft.world.phys.Vec3(54.0, 66.0, 76.0)
    private const val GOLDOR_GO = 0.25
    private const val NECRON_LINE = "[BOSS] Necron: "

    private var watcherAt: Pair<Int, net.minecraft.world.phys.Vec3>? = null

    // ADM timing: first move >=45 server ticks after "Let's see how you can handle this." (skips settling).
    // 55-148t after line by camp (recorded) -> no fallback; blank if not in view. He = zombie with skin from ADM Blood Camp list.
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

    private fun bloodLines(): List<String> {
        if (bloodHideInBoss.enabled && DungeonUtils.inBoss) return emptyList()
        return blood.lines(bloodLevel.value, now(), totalRow.enabled)
    }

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
        // Moments in phase ticks: phase starts 1t before his first line, split on it.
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

    // SplitPace vs targets: split setting > PB > dark green. F7 after run start only (no dark-green times elsewhere).
    fun pace(now: Stamp = now()): SplitPace.Clocks? {
        if (DungeonUtils.floor?.name != "F7") return null
        val splits = tracker.splits()
        if (splits.isEmpty()) return null
        return SplitPace.pace(splits, { label -> subs.forSplit(label).zip(subs.idsForSplit(label)) { s, id -> SplitPace.Sub(id, s) } }, now,
            { label -> SplitsLook.paceTarget(label, false) })
    }

    private val bestsChecked = HashSet<String>()

    private var realRun = true

    // Can save bests/recents. Not P3 Sim; checked directly too: sim respawn resets realRun while back-filled times remain.
    private val keepsTimes get() = realRun && !com.engineerclient.p3sim.P3Sim.inSim && !mc.hasSingleplayerServer()

    // Bests per floor (F7/M7) for every split incl. portal = Pace targets. Only split from own line to next split's line counts.
    // M7 Necron ends at Wither King's first line (Dragons start); none if unseen.
    private fun recordSplitBests() {
        val floor = DungeonUtils.floor?.name?.takeIf { it == "F7" || it == "M7" } ?: return
        if (!keepsTimes) return
        val splits = tracker.splits()
        splits.forEachIndexed { i, split ->
            val stop = split.stop ?: return@forEachIndexed
            val next = splits.getOrNull(i + 1)
            // M7 Necron without Dragons ran to run end.
            if (floor == "M7" && split.label == SplitTracker.NECRON && next?.label != SplitTracker.DRAGONS) return@forEachIndexed
            if (!bestsChecked.add(split.label)) return@forEachIndexed
            val order = SplitPace.ALL.indexOf(split.label)
            // Last split: F7 Necron, M7 Dragons.
            val whole = if (next != null) SplitPace.ALL.indexOf(next.label) == order + 1
                else split.label == SplitTracker.DRAGONS || (floor == "F7" && split.label == SplitTracker.NECRON)
            val id = SplitPace.SPLIT_IDS[split.label] ?: return@forEachIndexed
            if (!whole) return@forEachIndexed
            recordBest(floor, id, SubSplitGrades.value(id, stop.realMs - split.start.realMs, (stop.tick - split.start.tick).toLong()), true)
            recordRecent(floor, id, SplitPace.Clocks(stop.realMs - split.start.realMs, (stop.tick - split.start.tick).toLong()))
        }
    }

    // Lag at each of last second's server ticks, newest last; ticks arrive on network thread.
    private val lagSamples = ArrayDeque<Long>()
    private var lagShown = false

    fun termSections(): List<Pair<Long, Long>> {
        val n = now()
        return subs.forSplit(SplitTracker.TERMS).map { s ->
            val end = s.stop ?: n
            (end.realMs - s.start.realMs) to (end.tick - s.start.tick).toLong()
        }
    }

    // Lag on tick-timed splits; null before run start / until >= 1 tick (50ms), then sticky. Sampled per server tick (live value
    // flickered up to 50ms), min over last second (late network tick != lag).
    // shown lag in ms, -1 = none; published by the writer so per-frame readers take no lock and box nothing
    @Volatile
    private var lagMs = -1L

    fun lagMs(): Long = lagMs

    fun lag(): Long? = lagMs.takeIf { it >= 0L }

    private fun sampleLag(at: Stamp) {
        val splits = tracker.splits().takeIf { it.isNotEmpty() } ?: return
        val ms = SplitPace.lag(splits, at)
        synchronized(lagSamples) {
            lagSamples.addLast(ms)
            while (lagSamples.size > 20) lagSamples.removeFirst()
            val min = lagSamples.minOrNull() ?: 0
            if (min >= 50) lagShown = true
            lagMs = if (lagShown) min else -1L
        }
    }

    // changes whenever that floor's saved bests do
    fun bestsStamp(floor: String): Int = bestsText(floor).hashCode()

    fun bestOf(floor: String, id: String): Long? = validBest(id, SubSplitGrades.bestsView(bestsText(floor))[id], floor)

    // Never in P3 Sim: earlier rows (ADM's too via SimSplits) are Pace targets.
    @JvmField var bestSaves = 0L

    fun recordBest(floor: String, id: String, value: Long, finished: Boolean) {
        if (!finished || !keepsTimes || !SubSplitGrades.canBeBest(id, value, floor)) return
        if (value >= (bestOf(floor, id) ?: Long.MAX_VALUE)) return
        val bests = bests(floor)
        bests[id] = value
        saveBests(floor, bests)
        bestSaves++
    }

    // Best below step's floor (kept before floor raised) -> ignored.
    private fun validBest(id: String, best: Long?, floor: String?): Long? = best?.takeIf { SubSplitGrades.canBeBest(id, it, floor) }

    private fun recentText(floor: String?) = when (floor) { "F7" -> recentF7; "M7" -> recentM7; else -> "" }

    // recent parsed once per saved text: typical() runs per frame; reparsing was ~11% of render thread. Read-only; recordRecent parses own copy.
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

    fun typical(floor: String, label: String): SplitPace.Clocks? {
        val id = SplitPace.SPLIT_IDS[label] ?: return null
        val view = recentView(floor)
        // Per parsed view (new per text change) -> medians sorted once.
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
        adm.ec.features.ModuleManager.saveConfig()
    }

    private fun draw(gfx: GuiGraphicsExtractor, lines: List<String>): Pair<Int, Int> {
        if (lines.isEmpty()) return 0 to 0
        // Compact blood rush: door | key, name, total; times right-aligned, cells carry spacing, door carries bar.
        if (lines.any { '\t' in it }) return table(gfx, lines, right = setOf(0, 1, 3))
        lines.forEachIndexed { i, line -> gfx.text(line, 0, i * LINE_HEIGHT, Colors.WHITE, shadow = true) }
        return lines.maxOf { mc.font.width(it) } to lines.size * LINE_HEIGHT
    }

    // Tab-separated rows -> table at measured x, left-aligned except `right` cols; space padding can't align (digit != space width).
    private fun table(gfx: GuiGraphicsExtractor, lines: List<String>, right: Set<Int>): Pair<Int, Int> {
        val rows = lines.map { it.split('\t') }
        val cols = rows.maxOf { it.size }
        val widths = IntArray(cols) { c -> rows.maxOf { r -> r.getOrNull(c)?.let(mc.font::width) ?: 0 } }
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
