package com.devgineerclient.splits

import com.devgineerclient.DevgineerClient
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.Witherborn
import com.engineerclient.splits.LoadedEntities
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.clickgui.settings.impl.HUDSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.BlockUpdateEvent
import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.texture
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.protocol.game.ClientboundBossEventPacket
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.properties.BlockStateProperties

// Sub-split HUD per section (splits themselves = Odin's Splits, Engineer Splits look). Detail: Compact `Name: 1.52s | 0.21s`,
// Detailed `Move > 8.12s (8.00s)`, Debug = +extra moments. SplitTracker=splits, SubSplitTracker=boss steps,
// BloodRunDetail=rush, BossDetail=rest; this feeds chat, both clocks, world observations.
object DungeonSplits : Module(
    name = "All Sub Splits",
    category = Category.custom("Devgineer Client", 860, 10),
    description = "A sub-split HUD per section of the run (Engineer Client keeps only the blood rush one), and the Scorecard, on the real and server-tick clocks. The splits themselves are Odin's Splits (Look: Engineer Splits).",
    key = null,
) {

    private val CONTROL_CODES = Regex("§.")
    private val tracker = SplitTracker()
    private val subs = SubSplitTracker()
    private val detail = SplitDetail()
    private val boss = BossDetail(detail)
    private val blood = BloodRunDetail()
    private val necronCue = NecronHitCue()

    private val serverTicks get() = F7Boss.ticks
    private fun now() = Stamp(System.currentTimeMillis(), serverTicks)

    private fun bloodHash(): Long =
        if (bloodHideInBoss.enabled && DungeonUtils.inBoss) 0L
        else EngineerHudCache.countWhile(blood.active) { if (blood.over) 1L else 0L }

    private class Section(val name: String, val window: String, val colour: String, val x: Int, val y: Int, val scale: Float,
                          val level: BloodRunDetail.Level = BloodRunDetail.Level.COMPACT)

    private val SECTIONS = listOf(
        Section("Blood Rush", SplitTracker.OPEN, "§a", 780, 229, 0.9f),
        Section("Watcher", SplitTracker.BLOOD, "§c", 606, 249, 0.5f, BloodRunDetail.Level.DETAILED),
        Section("Portal", SplitTracker.PORTAL, "§d", 0, 13, 0.9f, BloodRunDetail.Level.DEBUG),
        Section("Maxor", SplitTracker.MAXOR, "§a", 0, 92, 1f, BloodRunDetail.Level.DEBUG),
        Section("Storm", SplitTracker.STORM, "§b", 546, 125, 0.9f, BloodRunDetail.Level.DEBUG),
        Section("Terminals", SplitTracker.TERMS, "§6", 754, 111, 0.5f),
        Section("Goldor", SplitTracker.GOLDOR, "§e", 750, 10, 0.5f),
        Section("Necron", SplitTracker.NECRON, "§c", 337, 434, 1f),
    )

    private val scorecardHud by HUD("Scorecard Splits", "The whole run as a table: each split's total, then its sub splits.", true, 633, 110, 1f) { example ->
        if (example) return@HUD scorecard(this, listOf(
            "§a21.2\t§c3.5\t§c6.3\t§c2.2\t§c4.7\t§64.6", "§e50.85\t§e15.15\t§e35.70", "§d3.1\t§53.0\t§60.0",
            "§e25.85\t§29.75\t§20.55\t§210.15\t§e0.30\t§75.10", "§c46.40\t§734.35\t§20.60\t§c0.45\t§e4.60\t§e1.30\t§60.10\t§75.10",
            "§e47.20\t§e12.90\t§a9.40\t§c13.80\t§e8.90", "§e7.90\t§03.40\t§24.50",
            "§230.35\t§77.95\t§e0.70\t§77.85\t§e3.30\t§60.05\t§77.55\t§73.10",
            "§3Pace 4:58 §8(4:57)", "§8Lag §71.35s",
        ))
        scorecard(this, scorecardRows())
    }.withStateHash { EngineerHudCache.countWhile(tracker.running, scorecardDone) }

    private fun scorecardRows(): List<String> {
        val now = now()
        val rows = card.rows(tracker.splits(), now, blood.roomTicks(), blood.over) { scorecardCells(it, now) }
        val extra = if (rows.isEmpty()) emptyList() else listOfNotNull(
            pace(now)?.let { "§3Pace " + SplitPace.mss(it.ms) + " §8(" + SplitPace.mss(it.ticks * 50) + ")" },
            "§8Lag §7" + SplitFormat.seconds(SplitPace.lag(tracker.splits(), now)),
        )
        return rows + extra
    }
    private val scorecardDone = EngineerHudCache.linesHash { scorecardRows() }

    // Per floor; SubSplitGrades units: ticks, ms for real-time steps.
    private var bestsF7 by StringSetting("Sub Split Bests F7", "", 2048, desc = "", placeholder = "").hide()
    private var bestsM7 by StringSetting("Sub Split Bests M7", "", 2048, desc = "", placeholder = "").hide()

    private val cardDebug by BooleanSetting("Scorecard Debug", false, desc = "Says in chat each moment the scorecard picks up, and what it read it from (portal, leaps, Goldor's first hit, Storm breaking free).")
    private val card = Scorecard().also { c -> c.onEvent = { what -> if (cardDebug) DevgineerClient.msg("§8[scorecard] §7$what") } }

    // ClickGUI order: HUD toggle, then detail (+Total for blood rush). Made up front: HUD must exist before the run.
    private val levels = HashMap<Section, SelectorSetting<BloodRunDetail.Level>>()
    private val huds = HashMap<Section, HUDSetting>()
    private lateinit var totalRow: BooleanSetting
    private lateinit var bloodHideInBoss: BooleanSetting
    private lateinit var hitCue: BooleanSetting

    private fun cueLines(s: Section): List<String> =
        if (s.window != SplitTracker.NECRON || !hitCue.enabled) emptyList() else listOfNotNull(necronCue.line(serverTicks))

    private fun hudOn(s: Section) = huds[s]?.value?.enabled == true

    init {
        for (s in SECTIONS) {
            val done = EngineerHudCache.linesHash { subLines(s) + cueLines(s) }
            huds[s] = registerSetting(
                HUD("${s.name} Sub Splits", "What happened inside ${s.name}.", true, s.x, s.y, s.scale) { example ->
                    if (example) return@HUD draw(this, if (s.window == SplitTracker.OPEN) listOf(
                        "§70.52s §8| \t§c1.73s \t§5Hallway: \t§62.31s",
                        "\t§411.73s \t§dDino: \t§622.31s",
                    ) else listOf("${s.colour}${s.name}: §68.12s §8| §52.28s §8| §c11.52s") +
                        (if (s.window == SplitTracker.NECRON && hitCue.enabled) listOf("§6§lHIT NOW §e20% §7· §f0.45s §7left") else emptyList()))
                    draw(this, subLines(s) + cueLines(s))
                }.withStateHash {
                    if (s.window == SplitTracker.OPEN) bloodHash()
                    else EngineerHudCache.countWhile(tracker.counting(s.window) || subs.counting(s.window) || s.window == SplitTracker.NECRON && necronCue.active, done)
                }
            )
            levels[s] = registerSetting(SelectorSetting("${s.name} Detail", s.level, desc = "How much the ${s.name} sub-split HUD shows. Debug adds every extra moment known about it."))
                .withDependency { hudOn(s) }
            if (s.window == SplitTracker.OPEN) totalRow = registerSetting(
                BooleanSetting("Blood Rush Total Row", true, desc = "The averages row at the bottom of the compact blood rush splits.")
            ).withDependency { hudOn(s) && level(s) == BloodRunDetail.Level.COMPACT }
            if (s.window == SplitTracker.NECRON) hitCue = registerSetting(
                BooleanSetting("Necron Hit Cue", true, desc = "A line under the Necron sub splits saying when to hit him: his 3 hits that matter (20%, 55%, 20%), each counted down, called while its window is open, and marked on time or late. Other hits don't change the time.")
            ).withDependency { hudOn(s) }
            if (s.window == SplitTracker.OPEN) bloodHideInBoss = registerSetting(
                BooleanSetting("Blood Rush Hide In Boss", false, desc = "Hides the blood rush sub splits once you are in the boss.")
            ).withDependency { hudOn(s) }
        }
    }

    private fun level(s: Section) = levels[s]?.value ?: BloodRunDetail.Level.COMPACT

    // World watchers, only while relevant.
    private val barriers = mutableListOf<Pair<Int, Int>>()
    private val cleared = mutableListOf<Pair<Int, Int>>()
    private val keysSeen = HashSet<Int>()
    // Stand name at last key check; skip re-flattening unchanged.
    private val standNames = HashMap<Int, net.minecraft.network.chat.Component>()
    private val bossTags = HashMap<String, Int>()
    private val crystalsSeen = HashSet<Int>()
    private val watchedMobs = HashMap<Int, Pair<String, Stamp>>()

    private fun resetRun() {
        saveTimes()
        bestsChecked.clear()
        tracker.reset(); subs.reset(); detail.reset(); boss.reset(); blood.reset(); card.reset(); necronCue.reset(); pinnedStorm = null
        goldorAt = null; goldorMoved = false; necronAt = null; necronId = null; necronDiedAt = null; goldorBar = null
        portalSeen = false; goldorHitNoted = false; coreUnseenNoted = false; watcherAt = null; watcherNotSeenNoted = false
        maxorAt = null; maxorCheck = null
        barriers.clear(); cleared.clear(); keysSeen.clear(); standNames.clear(); bossTags.clear(); crystalsSeen.clear(); watchedMobs.clear(); necronTnt.clear()
        ents.off()
        syncWatches()
    }

    private fun Stamp.minus(ticks: Int) = Stamp(realMs - ticks * 50L, tick - ticks)

    // Block changes matter only in Portal, blood rush, Terms and Maxor: subscribed just then (mixin skips posting with no listener).
    // Synced right after each chat line / reset / toggle, so updates later in the same tick are seen as before.
    private object BlockWatch {
        init {
            // Door: 36 blocks -> barrier on start, -> air when down; nothing else in rush changes 36 at once.
            on<BlockUpdateEvent> {
                // Blood room exit portal opens a few s after Watcher releases.
                if (open(SplitTracker.PORTAL) && updated.block == Blocks.NETHER_PORTAL) {
                    card.onPortal(now())
                    if (!portalSeen) {
                        portalSeen = true
                        boss.extra(SplitTracker.PORTAL, now(), "§dportal appeared", "its blocks seen - out of render distance this is missing")
                    }
                }
                if (blood.active) {
                    if (updated.block == Blocks.BARRIER && old.block != Blocks.BARRIER) barriers += pos.x to pos.z
                    else if (old.block == Blocks.BARRIER && updated.isAir) cleared += pos.x to pos.z
                }
                // Section door: ~228 barriers -> air on the tick section ends (last completion + gate). Immune to chat cleaners.
                if (open(SplitTracker.TERMS) && old.block == Blocks.BARRIER && updated.isAir) {
                    val section = SECTION_DOORS.indexOfFirst { (x, z) -> pos.x in x && pos.z in z }
                    if (section >= 0) sectionDoor[section]++
                }
                // Maxor beacon -> bedrock = kill.
                if (open(SplitTracker.MAXOR) && pos.x == 73 && pos.y == 221 && pos.z == 73 && updated.block == Blocks.BEDROCK) {
                    subs.onMaxorKilled(now())
                }
                // Simon Says face or start button pressed.
                if (open(SplitTracker.TERMS) && pos.x == 110 && updated.block == Blocks.STONE_BUTTON &&
                    old.block == Blocks.STONE_BUTTON && updated.getValue(BlockStateProperties.POWERED)
                ) {
                    val face = com.engineerclient.devices.DevSimonSays.onBoard(pos)
                    if (face || (pos.y == 121 && pos.z == 91)) {
                        val who = nearestTeammate(110.5, pos.y + 0.5, pos.z + 0.5)
                        boss.onSimonPress(now(), who)
                    }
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

    private val ents = LoadedEntities(listOf("Storm", "Necron", "Goldor", "Maxor")) { if (it) EventBus.subscribe(EntityWatch) else EventBus.unsubscribe(EntityWatch) }

    private fun syncWatches() {
        val on = this in EventBus.activeSubscribers
        val blocks = on && (blood.active || open(SplitTracker.PORTAL) || open(SplitTracker.TERMS) || open(SplitTracker.MAXOR))
        if (blocks != (BlockWatch in EventBus.activeSubscribers)) if (blocks) EventBus.subscribe(BlockWatch) else EventBus.unsubscribe(BlockWatch)
        if (!on) ents.off()
    }

    override fun onEnable() {
        super.onEnable()
        syncWatches()
    }

    override fun onDisable() {
        super.onDisable()
        syncWatches()
    }

    init {
        on<LevelEvent.Load> { resetRun() }

        // Odin server tick: lags behind real time.
        on<TickEvent.Server> { subs.onServerTick() }

        // Raw off network: chat cleaners drop the terminal/gate lines splits use.
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            // area read off-thread: out of dungeons nothing below would run
            if (overlay || !DungeonUtils.inDungeons) return@onReceive
            val text = content.string.replace(CONTROL_CODES, "")
            val at = now()
            DevgineerClient.mc.execute {
                DevgineerClient.safely("splits chat") {
                    if (!DungeonUtils.inDungeons) return@safely
                    if (SplitTracker.EXTRA_STATS.matches(text)) saveTimes()
                    if (text in MAXOR_LASER) { maxorCheck = at.tick + 20 to false; maxorCheckLine = at.tick }
                    else if (text == MAXOR_ENRAGED) { maxorCheck = at.tick + 20 to true; maxorCheckLine = at.tick }
                    tracker.onChat(text, at)
                    card.onChat(text, at)
                    subs.onChat(text, at)
                    necronCue.onChat(text, at.tick)
                    boss.onChat(text, at)
                    blood.onChat(text, at)
                }
                syncWatches()
            }
        }

        on<TickEvent.End> {
            ents.tick()
            if (!DungeonUtils.inDungeons) return@on
            DevgineerClient.safely("split bests") { recordSplitBests(); recordStepBests() }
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
            }
            if (open(SplitTracker.NECRON)) bossWither(level, "Necron")?.let { necron ->
                necronId = necron.id
                necron.positionCodec.base.let {
                    subs.onNecronPosition(now(), it.distanceTo(NECRON_MID))
                    necronCue.onPosition(serverTicks, it.distanceTo(NECRON_MID))
                }
            }

            // Key = armor stand "Wither Key", spawns where last mob died.
            if (blood.active) for (e in ents.newStands(level)) {
                if (e.id in keysSeen) continue
                val c = e.customName ?: continue
                if (standNames.put(e.id, c) === c) continue
                if (KEY.containsMatchIn(c.string)) {
                    keysSeen += e.id
                    blood.onKeySpawned(now(), distanceTo(e))
                }
            }

            // Goldor leap ends when last teammate is in core.
            val inCore = if (subs.watchingCore || open(SplitTracker.GOLDOR)) everyoneInCore(level) else false
            if (inCore == true) {
                if (subs.watchingCore || card.waitingForCore) boss.extra(SplitTracker.GOLDOR, now(), "§5everyone in", "every teammate seen inside the core")
                subs.onEveryoneInCore(now(), "every teammate seen inside the core")
                card.onEveryoneInCore(now(), "players in the core box")
            } else if (inCore == null && !coreUnseenNoted && (subs.watchingCore || card.waitingForCore)) {
                coreUnseenNoted = true
                boss.extra(SplitTracker.GOLDOR, now(), "§8can't see everyone", "out of render distance: " + unseenTeammates(level).joinToString() + " - waiting on Goldor moving instead")
            }
            // Backup when box can't tell (someone out of render): Goldor moves once all in.
            if (open(SplitTracker.GOLDOR) && card.waitingForCore) watchGoldor(level, trusted = inCore == null) else goldorAt = null
            if (open(SplitTracker.NECRON) && card.necronWatch) watchNecron(level) else necronAt = null

            // Maxor wither moving ends Move; after laser/enrage line Debug notes freeze/resume.
            if (open(SplitTracker.MAXOR)) watchMaxor(level) else maxorAt = null

            // Watcher leaves start spot after first spawns.
            if (open(SplitTracker.BLOOD) && card.waitingForWatcher) watchWatcher(level)

            // Storm crushed: DPS window ends when he moves.
            if (open(SplitTracker.STORM) && card.stormPinned) watchStorm(level) else pinnedStorm = null
        }

        on<EntityEvent.Add> {
            val e = entity
            when {
                e is EndCrystal && open(SplitTracker.MAXOR) && crystalsSeen.add(e.id) -> {
                    // Fresh crystals y238 (upper), placed y224 (lower).
                    val placed = e.y < 231
                    boss.onCrystal(now(), placed, if (placed) nearestTeammate(e.x, e.y, e.z) else null)
                    // Back on top 41t after laser hit: catches hits whose stun line was suppressed.
                    if (!placed) subs.onTopCrystal(now())
                }
                // Necron death = TNT burst.
                e is PrimedTnt && open(SplitTracker.NECRON) -> onNecronTnt(now())
                // Watcher mobs = player entities not on team.
                e is Player && open(SplitTracker.BLOOD) && e.name.string !in teamNames() -> {
                    val name = e.name.string.trim()
                    val at = now()
                    if (watchedMobs.put(e.id, name to at) == null) {
                        boss.onMobSpawn(at, name, distanceTo(e))
                    }
                }
            }
        }
        on<EntityEvent.Remove> {
            // Necron wither removed nearby: backup death signal if TNT missed.
            if (entity is WitherBoss && open(SplitTracker.NECRON) && entity.id == necronId && distanceTo(entity) <= 48) {
                necronDead(now().minus(NECRON_GONE), "his wither going, $NECRON_GONE ticks after his death - its TNT burst wasn't seen")
            }
            // Witherborn wither (full Storm armor) removal != Maxor death.
            if (Witherborn.isBoss(entity) && open(SplitTracker.MAXOR)) {
                card.onMaxorGone(now())
                val d = distanceTo(entity)
                if (d <= 48) subs.onMaxorDead(now())
                boss.extra(SplitTracker.MAXOR, now(), "§5wither gone", BossDetail.blocks(d) + " away" +
                    if (d > 48) " - probably out of view, not his death" else " - his death, under 1 s before Storm speaks")
            }
            val (name, spawned) = watchedMobs.remove(entity.id) ?: return@on
            val at = now()
            boss.onMobGone(at, name, at.realMs - spawned.realMs, distanceTo(entity))
        }

        // Wither hurt: Goldor hits, Necron first hit. No attacker in packet -> uncredited.
        onReceive<ClientboundDamageEventPacket> {
            if (!DungeonUtils.inDungeons) return@onReceive
            val id = entityId()
            DevgineerClient.mc.execute {
                val e = DevgineerClient.mc.level?.getEntity(id) as? WitherBoss ?: return@execute
                if (Witherborn.isMinion(e)) return@execute
                val at = now()
                if (open(SplitTracker.GOLDOR)) { boss.onBossHit(SplitTracker.GOLDOR, at); goldorHit(at, "damage packet (he was in view)") }
                else if (open(SplitTracker.NECRON) && e.isAlive) boss.onBossHit(SplitTracker.NECRON, at)
            }
        }

        // Goldor boss bar first drop after core opens = first hit.
        onReceive<ClientboundBossEventPacket> {
            dispatch(object : ClientboundBossEventPacket.Handler {
                override fun add(id: java.util.UUID, name: net.minecraft.network.chat.Component, progress: Float, color: net.minecraft.world.BossEvent.BossBarColor,
                                 overlay: net.minecraft.world.BossEvent.BossBarOverlay, darken: Boolean, music: Boolean, fog: Boolean) {
                    if (name.string.contains("Goldor")) goldorBar = id to progress
                }
                override fun updateName(id: java.util.UUID, name: net.minecraft.network.chat.Component) {
                    if (name.string.contains("Goldor") && goldorBar?.first != id) goldorBar = id to 1f
                }
                override fun updateProgress(id: java.util.UUID, progress: Float) {
                    val bar = goldorBar ?: return
                    if (bar.first != id) return
                    val dropped = progress < bar.second - 0.0005f
                    goldorBar = id to progress
                    if (dropped) DevgineerClient.mc.execute { if (open(SplitTracker.GOLDOR)) goldorHit(now(), "his boss bar dropping") }
                }
            })
        }

        // Wither hurt sound during Goldor: alt first-hit signal.
        onReceive<ClientboundSoundPacket> {
            val id = sound.value().location().path
            if (id != "entity.wither.hurt") return@onReceive
            val sx = x; val sy = y; val sz = z
            DevgineerClient.mc.execute {
                // Witherborn (full Storm armor), not Goldor.
                if (open(SplitTracker.GOLDOR) && !Witherborn.soundFromMinion(sx, sy, sz)) goldorHit(now(), "a wither hurt sound")
            }
        }
    }

    // All living teammates in core box: true/false (visible one outside)/null (someone out of render, all visible in).
    private fun everyoneInCore(level: net.minecraft.client.multiplayer.ClientLevel): Boolean? {
        // Dead count as in: ghost anywhere (DeadPlayers knows before tab).
        val alive = DungeonUtils.dungeonTeammates.filter { !com.engineerclient.DeadPlayers.isDead(it) }
        if (alive.isEmpty()) return false
        var unseen = false
        for (mate in alive) {
            val p = mate.entity ?: level.players().firstOrNull { it.name.string == mate.name }
            if (p == null) { unseen = true; continue }
            if (!F7Boss.inCore(p.x, p.y, p.z)) return false
        }
        return if (unseen) null else true
    }

    @Volatile private var goldorBar: Pair<java.util.UUID, Float>? = null

    private val necronTnt = ArrayDeque<Stamp>()

    // Necron death = 3+ TNT within 2 server ticks (sometimes 9+1 split). Since Oct 2026 boss update no "All this, for nothing...".
    // F7: EXTRA STATS 38-50t later. Earlier single TNTs (~236, ~309t in) never 3 at once.
    private fun onNecronTnt(at: Stamp) {
        necronTnt.addLast(at)
        while (necronTnt.first().tick < at.tick - (DEATH_BURST_TICKS - 1)) necronTnt.removeFirst()
        if (necronTnt.size < DEATH_BURST_TNT) return
        val first = necronTnt.first()
        necronTnt.clear()
        necronDead(first, "the burst of TNT he dies in")
    }

    // F7: no end animation -> his split runs to run end. M7: his steps end here (Wither King next). Once/run; wither removal ~20t later recalls.
    private fun necronDead(at: Stamp, how: String) {
        if (necronDiedAt != null) return
        necronDiedAt = at
        necronCue.onDeath()
        boss.extra(SplitTracker.NECRON, at, "§cdead", how)
        if (DungeonUtils.floor?.name?.startsWith("M") == true) subs.onNecronDeath(at)
    }

    private var necronId: Int? = null
    private var necronDiedAt: Stamp? = null

    private val DEATH_BURST_TNT = 3
    private val DEATH_BURST_TICKS = 2
    // Wither removed 20-21 server ticks after burst -> backup for missed burst.
    private val NECRON_GONE = 20

    private var pinnedStorm: Pair<Int, net.minecraft.world.phys.Vec3>? = null

    private fun watchStorm(level: net.minecraft.client.multiplayer.ClientLevel) {
        val pinned = pinnedStorm
        if (pinned == null) {
            val storm = bossWither(level, "Storm") ?: return
            pinnedStorm = storm.id to storm.position()
            return
        }
        val e = level.getEntity(pinned.first) ?: return
        val dx = e.x - pinned.second.x; val dz = e.z - pinned.second.z
        val dy = e.y - pinned.second.y
        // Static while DPSed; any move = window over. Crush pos -> moves 1.5 blocks = end.
        if (dx * dx + dy * dy + dz * dz > 0.1 * 0.1) {
            card.onStormMoved(now()); pinnedStorm = null
            boss.extra(SplitTracker.STORM, now(), "§bmoved off the crush", "his wither seen moving " + BossDetail.blocks(distanceTo(e)) + " away")
        }
    }

    private fun bossWither(level: net.minecraft.client.multiplayer.ClientLevel, name: String): WitherBoss? {
        fun isTag(e: net.minecraft.world.entity.Entity?) = e is ArmorStand && e.customName?.string?.contains(name) == true
        val tag = bossTags[name]?.let { level.getEntity(it) }?.takeIf { isTag(it) }
            ?: ents.tag(level, name)?.also { bossTags[name] = it.id }
        val anchor = tag ?: mc.player ?: return null
        return ents.nearestBoss(level, anchor)
    }

    private var goldorAt: Pair<Int, net.minecraft.world.phys.Vec3>? = null
    private var goldorMoved = false

    // Backup to player box, only when trusted (box can't tell). After core opens Goldor static until last player in, then
    // moves within 0-5t. First move only. Multi-block jump = entering view, not moving -> restart watch.
    private fun watchGoldor(level: net.minecraft.client.multiplayer.ClientLevel, trusted: Boolean) {
        if (goldorMoved) return
        val at = goldorAt
        if (at == null) { bossWither(level, "Goldor")?.let { goldorAt = it.id to it.position() }; return }
        val e = level.getEntity(at.first) ?: run { goldorAt = null; return }
        val d = e.position().distanceTo(at.second)
        if (d > 8) goldorAt = e.id to e.position()
        else if (d > 0.1) {
            if (trusted) {
                card.onEveryoneInCore(now(), "Goldor moved, someone out of sight")
                subs.onEveryoneInCore(now(), "Goldor starting to move - someone was out of render distance, so the core box couldn't tell")
                boss.extra(SplitTracker.GOLDOR, now(), "§5everyone in", "Goldor started moving (usually 0-5 ticks after the last player is in)")
            }
            goldorMoved = true
        }
    }

    private var necronAt: Pair<Int, net.minecraft.world.phys.Vec3>? = null

    // Leaves mid at fight start (81-84t in since boss update); first DPS ends when back on mid.
    private fun watchNecron(level: net.minecraft.client.multiplayer.ClientLevel) {
        val at = necronAt
        if (at == null) { bossWither(level, "Necron")?.let { necronAt = it.id to it.position() }; return }
        val e = level.getEntity(at.first) ?: return
        val d = e.position().distanceTo(at.second)
        if (!card.necronOff && d > 0.5) {
            card.onNecronOffMid(now())
            boss.extra(SplitTracker.NECRON, now(), "§cleft mid", "his wither seen moving " + BossDetail.blocks(distanceTo(e)) + " away")
        } else if (card.necronOff && card.necronWatch && d < 0.2) {
            card.onNecronBackAtMid(now())
            boss.extra(SplitTracker.NECRON, now(), "§cback at mid", "his wither seen back where he started")
        }
    }

    private fun open(label: String) = tracker.split(label)?.stop == null && tracker.split(label) != null

    private fun teamNames(): Set<String> =
        DungeonUtils.dungeonTeammates.mapTo(HashSet()) { it.name }.also { set -> mc.player?.let { set += it.name.string } }

    private fun nearestTeammate(x: Double, y: Double, z: Double): String? {
        val team = teamNames()
        return mc.level?.players()?.filter { it.name.string in team }?.minByOrNull { it.distanceToSqr(x, y, z) }?.name?.string
    }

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
    private val KEY = Regex("""(?:Wither|Blood) Key""")

    private class Row(val label: String, val at: Stamp, val ms: Long, val ticks: Long, val who: String = "", val note: String = "",
                      val grade: String? = null, val real: Boolean = false)

    private var maxorAt: Triple<Int, net.minecraft.world.phys.Vec3, Boolean>? = null
    private var maxorCheck: Pair<Int, Boolean>? = null
    private var maxorCheckLine = 0

    // Maxor moves 46t after "DON'T DISAPPOINT ME" (ends Move); laser line -> freeze +4t; enrage -> moves +1-3t.
    // Chat lines are the timestamps; these only confirm in Debug.
    private fun watchMaxor(level: net.minecraft.client.multiplayer.ClientLevel) {
        val prev = maxorAt
        val e = (prev?.let { level.getEntity(it.first) } ?: bossWither(level, "Maxor")) ?: run { maxorAt = null; return }
        val moving = prev != null && prev.first == e.id && e.position().distanceTo(prev.second) > 0.03
        maxorAt = Triple(e.id, e.position(), moving)
        if (prev == null || prev.first != e.id) return
        val check = maxorCheck ?: return
        if (serverTicks > check.first) {
            boss.extra(SplitTracker.MAXOR, now(), "§8not seen " + (if (check.second) "moving" else "freezing"), "his wither out of view, or it didn't happen")
            maxorCheck = null
        } else if (moving == check.second && moving != prev.third) {
            boss.extra(SplitTracker.MAXOR, now(), if (moving) "§5moving again" else "§5froze",
                "his wither seen, " + (serverTicks - maxorCheckLine) + " ticks after the line")
            maxorCheck = null
        }
    }

    private var watcherAt: Pair<Int, net.minecraft.world.phys.Vec3>? = null
    private var watcherNotSeenNoted = false

    // Devonian timing: first move >=45 server ticks after "Let's see how you can handle this." (skips settling).
    // ~55-150t after line by camp -> no fallback count; blank if not in view. He = zombie with a skin from Odin's Blood Camp list.
    private fun watchWatcher(level: net.minecraft.client.multiplayer.ClientLevel) {
        val handle = card.watcherHandle ?: return
        val prev = watcherAt
        val e = (prev?.let { level.getEntity(it.first) }
            ?: level.entitiesForRendering().firstOrNull { it is net.minecraft.world.entity.monster.zombie.Zombie && isWatcherHead(it) })
        if (e == null) {
            watcherAt = null
            if (!watcherNotSeenNoted && serverTicks - handle.tick >= 200) {
                watcherNotSeenNoted = true
                boss.extra(SplitTracker.BLOOD, now(), "§8watcher not in view", "his move can't be seen, so it stays blank")
            }
            return
        }
        watcherAt = e.id to e.position()
        if (prev == null || prev.first != e.id || serverTicks - handle.tick < 45) return
        if (e.position().distanceTo(prev.second) > 0.001) {
            card.onWatcherMoved(now(), "seen")
            boss.extra(SplitTracker.BLOOD, now(), "§5watcher moved", "seen, " + (serverTicks - handle.tick) + " ticks after \"handle this\" - " + BossDetail.blocks(distanceTo(e)) + " away")
        }
    }

    private val WATCHER_SKINS = listOf("5662b6fb4b8b", "2739d7f4e66a", "bf6e1e7ed365", "4cec40008e1c", "b37dd18b5983", "f5f0d78fe38d", "51967db5e319", "9fd61e8055f6", "e5c1dc47a04c")

    private fun isWatcherHead(e: net.minecraft.world.entity.Entity): Boolean {
        val head = (e as? net.minecraft.world.entity.LivingEntity)?.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD) ?: return false
        val tex = head.texture ?: return false
        val decoded = runCatching { String(java.util.Base64.getDecoder().decode(tex)) }.getOrNull() ?: return false
        return WATCHER_SKINS.any { it in decoded }
    }

    private val MAXOR_LASER = setOf("[BOSS] Maxor: THAT BEAM! IT HURTS! IT HURTS!!", "[BOSS] Maxor: YOU TRICKED ME!")
    private const val MAXOR_ENRAGED = "⚠ Maxor is enraged! ⚠"

    private var portalSeen = false
    private var goldorHitNoted = false
    private var coreUnseenNoted = false

    private fun goldorHit(at: Stamp, how: String) {
        card.onGoldorHit(at, how)
        if (!goldorHitNoted) { goldorHitNoted = true; boss.extra(SplitTracker.GOLDOR, at, "§efirst hit", how) }
    }

    private fun distanceTo(e: net.minecraft.world.entity.Entity): Double = mc.player?.distanceTo(e)?.toDouble() ?: 0.0

    private fun unseenTeammates(level: net.minecraft.client.multiplayer.ClientLevel): List<String> =
        DungeonUtils.dungeonTeammates.filter { !it.isDead && (it.entity ?: level.players().firstOrNull { p -> p.name.string == it.name }) == null }.map { it.name }

    private fun subLines(s: Section): List<String> {
        val level = level(s)
        val now = now()
        if (s.window == SplitTracker.OPEN) {
            if (bloodHideInBoss.enabled && DungeonUtils.inBoss) return emptyList()
            return blood.lines(level, now, totalRow.enabled)
        }

        val split = tracker.split(s.window) ?: return emptyList()
        val since = { at: Stamp -> Row("", at, at.realMs - split.start.realMs, (at.tick - split.start.tick).toLong()) }

        // Boss steps run until next; Watcher/Portal entries are moments timed from split start.
        val steps = gradedSteps(s.window, split, now) +
            detail.lines(s.window).filter { it.step }.map { e -> since(e.at).let { Row(e.label, e.at, it.ms, it.ticks, note = e.note) } }

        if (level == BloodRunDetail.Level.COMPACT) {
            if (steps.isEmpty()) return emptyList()
            return listOf(s.colour + s.name + ": " + steps.joinToString(" §8| ") {
                if (it.grade != null) it.grade + SplitFormat.seconds(if (it.real) it.ms else it.ticks * 50)
                else it.label.take(2).replace('&', '§') + SplitFormat.seconds(it.ms)
            })
        }

        val debug = level == BloodRunDetail.Level.DEBUG
        var rows = steps
        if (debug) {
            rows = rows + detail.lines(s.window).filter { !it.step }.map { e -> since(e.at).let { Row(e.label, e.at, it.ms, it.ticks, e.who, e.note) } }
        }
        val out = rows.sortedBy { it.at.realMs }.map { r ->
            (if (r.grade != null) graded(r) else SplitFormat.line(r.label, r.ms, r.ticks)) + (if (r.who.isEmpty()) "" else " §7" + r.who) +
                (if (debug && r.note.isNotEmpty()) " §8· " + r.note else "")
        }.toMutableList()
        if (debug) out += debugFooter(s, split, now)
        return out
    }

    // Graded per own clock (SubSplitGrades): bands from typical F7, gold=best, gray=invariant. Debug: what ended each step.
    private fun gradedSteps(window: String, split: Split, now: Stamp): List<Row> {
        val boss = subs.forSplit(window)
        val ends = subs.endSources(window)
        val ids = subs.idsForSplit(window)
        val floor = DungeonUtils.floor?.name
        val bests = bests(floor)
        return boss.mapIndexed { i, st ->
            val stop = st.stop ?: now
            val ms = stop.realMs - st.start.realMs
            val ticks = (stop.tick - st.start.tick).toLong()
            val id = ids.getOrElse(i) { "" }
            val end = ends.getOrElse(i) { "?" }
            val value = SubSplitGrades.value(id, ms, ticks, (stop.tick - split.start.tick).toLong())
            // Ended by a later moment (intermediates unseen) -> not a real time.
            val finished = st.stop != null && !end.contains("never seen")
            val grade = SubSplitGrades.colour(id, value, finished, validBest(id, bests[id], floor), floor, st.label.take(2).replace('&', '§'))
            Row(st.label, st.start, ms, ticks, note = "ended by $end", grade = grade, real = SubSplitGrades.clock(id) == SubSplitGrades.Clock.REAL)
        }
    }

    // On tick, not HUD: bests count even when HUD hidden.
    private fun recordStepBests() {
        val floor = DungeonUtils.floor?.name ?: return
        if (!keepsTimes) return
        val bests = bests(floor)
        var changed = false
        for (split in tracker.splits()) {
            if (split.label == SplitTracker.OPEN) continue
            val ends = subs.endSources(split.label)
            val ids = subs.idsForSplit(split.label)
            subs.forSplit(split.label).forEachIndexed { i, st ->
                val stop = st.stop ?: return@forEachIndexed
                if (ends.getOrElse(i) { "?" }.contains("never seen")) return@forEachIndexed
                val id = ids.getOrElse(i) { "" }
                val value = SubSplitGrades.value(id, stop.realMs - st.start.realMs, (stop.tick - st.start.tick).toLong(), (stop.tick - split.start.tick).toLong())
                if (SubSplitGrades.canBeBest(id, value, floor) && value < (validBest(id, bests[id], floor) ?: Long.MAX_VALUE)) {
                    bests[id] = value; changed = true
                }
            }
        }
        if (changed) saveBests(floor, bests)
    }

    // Not P3 Sim / singleplayer (ADS sets floor F7): earlier phases are targets, not times.
    private val keepsTimes get() = !DevgineerClient.mc.hasSingleplayerServer() && !com.engineerclient.p3sim.P3Sim.inSim

    // Total graded like Odin's split (best read-only here), then subs to 2dp. Null for rows scorecard draws itself (blood rush, portal).
    private fun scorecardCells(split: Split, now: Stamp): List<String>? {
        val id = SCORECARD_SPLITS[split.label] ?: return null
        val floor = DungeonUtils.floor?.name
        val stop = split.stop ?: now
        val ms = stop.realMs - split.start.realMs
        val ticks = (stop.tick - split.start.tick).toLong()
        val value = SubSplitGrades.value(id, ms, ticks)
        val real = SubSplitGrades.clock(id) == SubSplitGrades.Clock.REAL
        val total = SubSplitGrades.colour(id, value, split.stop != null, validBest(id, bests(floor)[id], floor), floor, split.label.take(2).replace('&', '§')) +
            SplitFormat.seconds(if (real) ms else ticks * 50).removeSuffix("s")
        return listOf(total) + gradedSteps(split.label, split, now).map {
            it.grade + SplitFormat.seconds(if (it.real) it.ms else it.ticks * 50).removeSuffix("s")
        }
    }

    private val SCORECARD_SPLITS = mapOf(
        SplitTracker.BLOOD to "split.blood", SplitTracker.MAXOR to "split.maxor", SplitTracker.STORM to "split.storm",
        SplitTracker.TERMS to "split.terms", SplitTracker.GOLDOR to "split.goldor", SplitTracker.NECRON to "split.necron", SplitTracker.DRAGONS to "split.dragons",
    )

    private fun graded(r: Row): String {
        val name = r.label.take(2).replace('&', '§') + r.label.drop(2)
        val main = if (r.real) r.ms else r.ticks * 50
        val other = if (r.real) r.ticks * 50 else r.ms
        return "$name §b> ${r.grade}${SplitFormat.seconds(main)} §8(§7${SplitFormat.seconds(other)}§8)"
    }

    // SplitPace vs targets: split's box > PB > dark green. F7 after run start only (no dark-green times elsewhere).
    fun pace(now: Stamp = now()): SplitPace.Clocks? {
        if (DungeonUtils.floor?.name != "F7") return null
        val splits = tracker.splits()
        if (splits.isEmpty()) return null
        return SplitPace.pace(splits, { label -> subs.forSplit(label).zip(subs.idsForSplit(label)) { s, id -> SplitPace.Sub(id, s) } }, now,
            { label -> PaceTargets.paceTarget(label, false) })
    }

    private val bestsChecked = HashSet<String>()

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
        }
    }

    fun lag(now: Stamp = now()): Long? = tracker.splits().takeIf { it.isNotEmpty() }?.let { SplitPace.lag(it, now) }

    // Shared with Engineer Client's bests when installed.
    fun bestOf(floor: String, id: String): Long? = validBest(id, bests(floor)[id], floor)

    fun recordBest(floor: String, id: String, value: Long, finished: Boolean) {
        if (!finished || !keepsTimes || !SubSplitGrades.canBeBest(id, value, floor)) return
        val bests = bests(floor)
        if (value < (validBest(id, bests[id], floor) ?: Long.MAX_VALUE)) { bests[id] = value; saveBests(floor, bests) }
    }

    // Best below step's floor (saved before floor raised) -> ignored.
    private fun validBest(id: String, best: Long?, floor: String?): Long? = best?.takeIf { SubSplitGrades.canBeBest(id, it, floor) }

    private fun ecBests(floor: String?): StringSetting? =
        com.adm.features.ModuleManager.modules["sub splits"]?.settings?.get("Sub Split Bests $floor") as? StringSetting

    @Volatile private var bestsParsed: Pair<String, Map<String, Long>> = "" to emptyMap()

    private fun bests(floor: String?): MutableMap<String, Long> {
        val text = ecBests(floor)?.value ?: when (floor) { "F7" -> bestsF7; "M7" -> bestsM7; else -> "" }
        val cached = bestsParsed.takeIf { it.first == text } ?: (text to SubSplitGrades.parseBests(text)).also { bestsParsed = it }
        return HashMap(cached.second)
    }

    private fun saveBests(floor: String?, bests: Map<String, Long>) {
        val text = SubSplitGrades.formatBests(bests)
        ecBests(floor)?.let { it.value = text } ?: when (floor) { "F7" -> bestsF7 = text; "M7" -> bestsM7 = text; else -> return }
        unsaved = true
    }

    private var unsaved = false

    // Run end + world load only, never per frame.
    private fun saveTimes() {
        if (!unsaved) return
        unsaved = false
        com.adm.features.ModuleManager.saveConfigurations()
    }

    private fun debugFooter(s: Section, split: Split, now: Stamp): List<String> {
        // M7 Necron -> Dragons; F7 -> run end.
        val next = if (s.window == SplitTracker.NECRON && tracker.split(SplitTracker.DRAGONS) != null) SplitTracker.DRAGONS else NEXT_SPLIT[s.window]
        val out = mutableListOf("§8· split: from ${SPLIT_STARTS[s.window]} to " +
            (if (split.stop == null) "now (running)" else SPLIT_STARTS[next] ?: "the next split"))
        val end = split.stop ?: now
        val lag = (end.realMs - split.start.realMs) - (end.tick - split.start.tick) * 50L
        out += if (kotlin.math.abs(lag) < 100) "§8· lag: none to speak of" else
            "§8· lag: server " + SplitFormat.seconds(kotlin.math.abs(lag)) + (if (lag > 0) " behind" else " ahead of") + " real time - the (bracketed) times are the server's"
        if (s.window in BOSS_SPLITS && subs.forSplit(s.window).isEmpty()) out += "§8· no steps: the boss's first line wasn't seen"
        return out
    }

    private val SPLIT_STARTS = mapOf(
        SplitTracker.BLOOD to "the Watcher's first line",
        SplitTracker.PORTAL to "\"You have proven yourself\"",
        SplitTracker.MAXOR to "Maxor's first line",
        SplitTracker.STORM to "Storm's first line",
        SplitTracker.TERMS to "Goldor's first line",
        SplitTracker.GOLDOR to "\"The Core entrance is opening!\"",
        SplitTracker.NECRON to "Necron's first line",
        SplitTracker.DRAGONS to "the Wither King's first line (every relic placed)",
        RUN_END to "the run's end (EXTRA STATS)",
    )
    private const val RUN_END = "end"
    private val NEXT_SPLIT = mapOf(
        SplitTracker.BLOOD to SplitTracker.PORTAL, SplitTracker.PORTAL to SplitTracker.MAXOR, SplitTracker.MAXOR to SplitTracker.STORM,
        SplitTracker.STORM to SplitTracker.TERMS, SplitTracker.TERMS to SplitTracker.GOLDOR, SplitTracker.GOLDOR to SplitTracker.NECRON,
        SplitTracker.NECRON to RUN_END,
    )
    private val BOSS_SPLITS = setOf(SplitTracker.MAXOR, SplitTracker.STORM, SplitTracker.TERMS, SplitTracker.GOLDOR, SplitTracker.NECRON)

    private fun draw(gfx: GuiGraphicsExtractor, lines: List<String>): Pair<Int, Int> {
        if (lines.isEmpty()) return 0 to 0
        // Compact blood rush: door | key, name, total; times right-aligned, cells carry spacing, door carries bar.
        if (lines.any { '\t' in it }) return table(gfx, lines, right = setOf(0, 1, 3), barsFrom = Int.MAX_VALUE)
        lines.forEachIndexed { i, line -> gfx.text(line, 0, i * LINE_HEIGHT, Colors.WHITE, shadow = true) }
        return lines.maxOf { mc.font.width(it) } to lines.size * LINE_HEIGHT
    }

    private fun scorecard(gfx: GuiGraphicsExtractor, lines: List<String>): Pair<Int, Int> =
        if (lines.isEmpty()) 0 to 0
        else table(gfx, lines.map { if ('\t' in it) it else it + "\t" }, rightFirst = true, barsFrom = 1, bar = "§7|", firstBarAlways = true)

    // Tab-separated rows -> table at measured x; space padding can't align (digit != space width).
    private fun table(gfx: GuiGraphicsExtractor, lines: List<String>, rightFirst: Boolean = false, barsFrom: Int = 2, bar: String = "§8|", firstBarAlways: Boolean = false, right: Set<Int> = emptySet()): Pair<Int, Int> {
        val rows = lines.map { it.split('\t') }
        val cols = rows.maxOf { it.size }
        val widths = IntArray(cols) { c -> rows.maxOf { r -> r.getOrNull(c)?.let(mc.font::width) ?: 0 } }
        val space = mc.font.width(" ")
        val barW = mc.font.width("|")
        val starts = IntArray(cols)
        for (c in 1 until cols) starts[c] = starts[c - 1] + widths[c - 1] + if (c < barsFrom) 0 else space * 2 + barW
        rows.forEachIndexed { i, row ->
            val y = i * LINE_HEIGHT
            if (firstBarAlways && cols > barsFrom) gfx.text(bar, starts[barsFrom] - space - barW, y, Colors.WHITE, shadow = true)
            row.forEachIndexed { c, cell ->
                if (cell.isEmpty()) return@forEachIndexed
                val x = if ((c == 0 && rightFirst) || c in right) starts[c] + widths[c] - mc.font.width(cell) else starts[c]
                gfx.text(cell, x, y, Colors.WHITE, shadow = true)
                if (c >= barsFrom && !(firstBarAlways && c == barsFrom)) gfx.text(bar, starts[c] - space - barW, y, Colors.WHITE, shadow = true)
            }
        }
        return maxOf(starts[cols - 1] + widths[cols - 1], if (firstBarAlways && cols > barsFrom) starts[barsFrom] else 0) to lines.size * LINE_HEIGHT
    }
}
