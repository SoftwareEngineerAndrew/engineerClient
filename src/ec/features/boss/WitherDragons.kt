package adm.ec.features.boss

import adm.ec.events.BlockUpdateEvent
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSelectorSetting
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.ServerUtils
import adm.ec.utils.alert
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.WorldDrawState
import adm.ec.utils.render.drawBeaconBeam
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.render.textDim
import adm.ec.utils.sendCommand
import adm.ec.utils.toFixed
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.Items
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

object WitherDragons : Module(
    name = "Wither Dragons",
    category = Category.FLOOR7,
    description = "M7 Phase 5 dragon timers, arrow stack, Last Breath release, target priority, highlights, and alerts.",
    toggled = true,
) {
    // --- Dragon Timer group ---
    private val dragonTimerGroup by DropdownSetting("Dragon Timer Options", true, desc = "Dragon spawn timer display options.")
    private val dragonTimer by BooleanSetting("Dragon Timer", true, desc = "Shows dragon spawn countdown timers.").withDependency { dragonTimerGroup }
    private val displayStyle by StringSelectorSetting(
        "Display Style",
        "Both",
        listOf("Both", "HUD", "World"),
        desc = "Where dragon spawn timers are displayed.",
    ).withDependency { dragonTimerGroup && dragonTimer }
    private val timerStyle by StringSelectorSetting(
        "Timer Style",
        "Seconds",
        listOf("Seconds", "Milliseconds", "Ticks"),
        desc = "Unit format for dragon spawn timers.",
    ).withDependency { dragonTimerGroup && dragonTimer }
    private val timerSymbol by StringSelectorSetting(
        "Timer Symbol",
        "Short",
        listOf("Full", "Short", "None"),
        desc = "Label suffix style for dragon spawn timers.",
    ).withDependency { dragonTimerGroup && dragonTimer }

    // --- Dragons group ---
    private val dragonsGroup by DropdownSetting("Dragons", true, desc = "Dragon world rendering options.")
    private val dragonBoxes by BooleanSetting("Dragon Boxes", true, desc = "Draws bounding boxes at each dragon statue area.").withDependency { dragonsGroup }
    private val dragonTint by BooleanSetting("Dragon Tint", false, desc = "Applies a translucent fill tint to active dragon boxes.").withDependency { dragonsGroup }
    private val dragonHealth by BooleanSetting("Dragon Health", true, desc = "Displays remaining HP above active dragons.").withDependency { dragonsGroup }

    // --- Your Dragon group ---
    private val yourDragonGroup by DropdownSetting("Your Dragon", true, desc = "Priority and target selection options.")
    internal val split by BooleanSetting("Split", true, desc = "Splits dual-spawn dragons between early and later classes.").withDependency { yourDragonGroup }
    internal val laterDragonClasses by StringSelectorSetting(
        "Later Dragon Classes",
        "Healer & Tank",
        listOf("Healer & Tank", "Healer", "Tank", "Archer & Berserk", "None"),
        desc = "Classes assigned to the later/secondary dragon during splits.",
    ).withDependency { yourDragonGroup && split }
    private val targetTracer by BooleanSetting("Target Tracer", true, desc = "Draws a tracer line to your assigned dragon.").withDependency { yourDragonGroup }

    // --- Dragon Alerts group ---
    private val dragonAlertsGroup by DropdownSetting("Dragon Alerts", true, desc = "Chat and title alerts during P5.")
    private val dragonTitle by BooleanSetting("Dragon Title", true, desc = "Shows a title alert when your target dragon spawns.").withDependency { dragonAlertsGroup }
    private val sendDragonTimeAlive by BooleanSetting("Send Dragon Time Alive", true, desc = "Prints how long each dragon stayed alive.").withDependency { dragonAlertsGroup }
    private val sendDragonSpawned by BooleanSetting("Send Dragon Spawned", false, desc = "Announces spawned dragons in party chat.").withDependency { dragonAlertsGroup }
    private val sendIceSprayed by BooleanSetting("Send Ice Sprayed", true, desc = "Alerts when a dragon is hit with Ice Spray.").withDependency { dragonAlertsGroup }
    private val myArrowHits by BooleanSetting("My Arrow Hits", false, desc = "Tracks and prints your arrow hits per dragon.").withDependency { dragonAlertsGroup }
    private val dragonDamageLeaderboard by BooleanSetting("Dragon Damage Leaderboard", true, desc = "Displays player damage summary for P5 dragons.").withDependency { dragonAlertsGroup }

    // --- Last Breath group ---
    private val lastBreathGroup by DropdownSetting("Last Breath", true, desc = "Last Breath timing and aiming helpers.")
    private val lastBreathRelease by BooleanSetting("Last Breath Release", true, desc = "Tracks Last Breath draw duration and release timing in P5.").withDependency { lastBreathGroup }
    private val lastBreathDing by BooleanSetting("Last Breath Ding", true, desc = "Plays a ding when Last Breath reaches release charge.").withDependency { lastBreathGroup && lastBreathRelease }
    private val lastBreathAimMarker by BooleanSetting("Last Breath Aim Marker", true, desc = "Highlights recommended Last Breath aim points.").withDependency { lastBreathGroup }
    private val lastBreathMarkerColor by ColorSetting(
        "Last Breath Marker Color",
        Colors.MINECRAFT_GREEN,
        allowAlpha = true,
        desc = "Color for Last Breath aim ring.",
    ).withDependency { lastBreathGroup && lastBreathAimMarker }
    private val lbStandWaypoints by BooleanSetting("LB Stand Waypoints", true, desc = "Draws stand spot beacons for Last Breath positions.").withDependency { lastBreathGroup }
    private val lbStandBeamHeight by NumberSetting(
        "LB Stand Beam Height",
        17.0,
        1.0..64.0,
        1.0,
        unit = "m",
        desc = "Beacon height for Last Breath stand spots.",
    ).withDependency { lastBreathGroup && lbStandWaypoints }

    // --- Terminator group ---
    private val terminatorGroup by DropdownSetting("Terminator", true, desc = "Terminator aiming guides for P5 dragons.")
    private val terminatorAimTarget by BooleanSetting("Terminator Aim Target", true, desc = "Highlights Terminator aim point on spawning/active dragons.").withDependency { terminatorGroup }
    private val terminatorAimColor by ColorSetting(
        "Terminator Aim Color",
        Colors.MINECRAFT_LIGHT_PURPLE,
        allowAlpha = true,
        desc = "Color for Terminator aim ring.",
    ).withDependency { terminatorGroup && terminatorAimTarget }

    // --- Arrow Stack settings ---
    private val arrowStackTimer by BooleanSetting("Arrow Stack Timer", true, desc = "Counts down to when to start running at your dragon so arrows stack on spawn.")
    private val runDing by BooleanSetting("Run Ding", true, desc = "Plays a cue ding when to start running (and on solo Last Breath release).")
    private val soloLastBreath by BooleanSetting("Solo Last Breath", false, desc = "Adjusts Arrow Stack for solo: one Last Breath release first, then run with Terminator.")

    // --- M7 Dragon definitions (priority order: P > B > R > G > O) ---
    enum class Dragon(
        val displayName: String,
        val colorCode: String,
        val color: Color,
        val spawnPos: BlockPos,
        val statuePos: BlockPos,
        val lbStand: BlockPos,
        val box: AABB,
        val xRange: ClosedFloatingPointRange<Double>,
        val zRange: ClosedFloatingPointRange<Double>,
        val priority: Int,
    ) {
        PURPLE(
            "Purple", "§5", Colors.MINECRAFT_DARK_PURPLE,
            BlockPos(56, 14, 125),
            BlockPos(56, 22, 120),
            BlockPos(56, 0, 124),
            AABB(45.5, 13.0, 113.5, 68.5, 23.0, 136.5),
            53.0..59.0,
            122.0..128.0,
            priority = 1,
        ),
        BLUE(
            "Blue", "§b", Colors.MINECRAFT_AQUA,
            BlockPos(84, 14, 94),
            BlockPos(79, 23, 94),
            BlockPos(82, 0, 96),
            AABB(71.5, 13.0, 82.5, 96.5, 26.0, 107.5),
            82.0..88.0,
            91.0..97.0,
            priority = 2,
        ),
        RED(
            "Red", "§c", Colors.MINECRAFT_RED,
            BlockPos(27, 14, 59),
            BlockPos(32, 22, 59),
            BlockPos(27, 0, 56),
            AABB(14.5, 13.0, 45.5, 39.5, 28.0, 70.5),
            24.0..30.0,
            56.0..62.0,
            priority = 3,
        ),
        GREEN(
            "Green", "§a", Colors.MINECRAFT_GREEN,
            BlockPos(27, 14, 94),
            BlockPos(32, 23, 94),
            BlockPos(27, 0, 92),
            AABB(7.0, 8.0, 80.0, 37.0, 28.0, 110.0),
            23.0..29.0,
            91.0..97.0,
            priority = 4,
        ),
        ORANGE(
            "Orange", "§6", Colors.MINECRAFT_GOLD,
            BlockPos(85, 14, 56),
            BlockPos(80, 23, 56),
            BlockPos(82, 0, 56),
            AABB(72.0, 8.0, 47.0, 102.0, 28.0, 77.0),
            82.0..88.0,
            53.0..59.0,
            priority = 5,
        );

        val spawnCenter: Vec3 get() = Vec3(spawnPos.x + 0.5, spawnPos.y + 0.5, spawnPos.z + 0.5)

        fun spawnsAt(x: Double, y: Double, z: Double): Boolean =
            abs(x - spawnPos.x) <= 1.5 && abs(z - spawnPos.z) <= 1.5 && y >= spawnPos.y - 1 && y <= spawnPos.y + 16
    }

    internal enum class DragonState { IDLE, SPAWNING, ALIVE, DEAD }

    internal class DragonInfo(val dragon: Dragon) {
        @Volatile var state: DragonState = DragonState.IDLE
        @Volatile var spawnCountdownTicks: Int = 0
        @Volatile var spawnTimestampMs: Long = 0L
        @Volatile var isHighSpawn: Boolean = false
        @Volatile var aliveStartMs: Long = 0L
        @Volatile var entityId: Int = -1
        @Volatile var entityUuid: UUID? = null
        @Volatile var health: Float = 0f
        @Volatile var maxHealth: Float = 0f
        @Volatile var iceSprayed: Boolean = false
        @Volatile var myArrows: Int = 0
    }

    private const val SPAWN_TICKS = 100
    private const val NORMAL_FLAME_Y = 19.0
    private const val HIGH_FLAME_Y = 27.0
    private const val SYNCED_HP_THRESHOLD = 1024f

    private val infos = Dragon.entries.associateWith { DragonInfo(it) }
    private val spawnOrder = CopyOnWriteArrayList<Dragon>()
    private val damageBoard = ConcurrentHashMap<String, Double>()
    @Volatile private var currentTarget: Dragon? = null
    @Volatile private var wasInP5 = false
    @Volatile private var runOver = false
    @Volatile private var lastHitDragon: Dragon? = null

    // --- 4 default-enabled HUDs visible in the HUD Editor ---
    private val dragonTimerHud by HUD(
        name = "Dragon Timer HUD",
        desc = "On-screen countdown timers and assigned target dragon in M7 P5.",
        toggleable = true,
        x = 400,
        y = 180,
        scale = 1.8f,
    ) { example ->
        val lines = if (example) {
            listOf("§l» §5Purple §e2.45s", "§cRed §e4.10s")
        } else if (dragonTimer && (displayStyle == "Both" || displayStyle == "HUD") && isInP5()) {
            buildTimerHudLines()
        } else {
            emptyList()
        }
        if (lines.isEmpty()) return@HUD 0 to 0
        var maxW = 0
        var yOff = 0
        for (line in lines) {
            val (w, h) = textDim(line, 0, yOff, Colors.WHITE, shadow = true)
            if (w > maxW) maxW = w
            yOff += h + 1
        }
        maxW to (yOff - 1).coerceAtLeast(0)
    }.withActiveWhen { dragonTimer && (displayStyle == "Both" || displayStyle == "HUD") }
        .withStateHash { EngineerHudCache.serverTickWhile(isInP5() && (anySpawning() || currentTarget != null)) }
        .also { it.hud.enabled = true }

    private val arrowStackHud by HUD(
        name = "Arrow Stack Countdown",
        desc = "Seconds and ticks to start running at your dragon (and Solo Last Breath release), ping included.",
        toggleable = true,
        x = 400,
        y = 240,
        scale = 2.5f,
    ) { example ->
        val text = if (example) {
            "§eRUN 0.65 §713t"
        } else if (arrowStackTimer && isInP5()) {
            ArrowStack.countdownText() ?: ""
        } else {
            ""
        }
        if (text.isEmpty()) 0 to 0 else textDim(text, 0, 0, Colors.WHITE, shadow = true)
    }.withActiveWhen { arrowStackTimer }
        .withStateHash { EngineerHudCache.anyTickWhile(arrowStackTimer && ArrowStack.active) }
        .also { it.hud.enabled = true }

    private val lastBreathStatusHud by HUD(
        name = "Last Breath Status",
        desc = "Shows your dragon, ticks to first Last Breath shot, draw countdown, and arrows hitting the spawn box.",
        toggleable = true,
        x = 220,
        y = 120,
        scale = 1.0f,
    ) { example ->
        val text = if (example) {
            "§cRed §ffirst shot in §e25t"
        } else if (lastBreathRelease && isInP5()) {
            LastBreathRelease.hudText() ?: ""
        } else {
            ""
        }
        if (text.isEmpty()) 0 to 0 else textDim(text, 0, 0, Colors.WHITE, shadow = true)
    }.withActiveWhen { lastBreathRelease }
        .withStateHash { EngineerHudCache.anyTickWhile(lastBreathRelease && LastBreathRelease.aiming) }
        .also { it.hud.enabled = true }

    private val lastBreathCountdownHud by HUD(
        name = "Last Breath Countdown",
        desc = "Large tick count to first Last Breath shot and each full draw, ping included.",
        toggleable = true,
        x = 400,
        y = 210,
        scale = 2.5f,
    ) { example ->
        val text = if (example) {
            "§e25t"
        } else if (lastBreathRelease && isInP5()) {
            LastBreathRelease.countdownText() ?: ""
        } else {
            ""
        }
        if (text.isEmpty()) 0 to 0 else textDim(text, 0, 0, Colors.WHITE, shadow = true)
    }.withActiveWhen { lastBreathRelease }
        .withStateHash { EngineerHudCache.anyTickWhile(lastBreathRelease && LastBreathRelease.aiming) }
        .also { it.hud.enabled = true }

    private val DAMAGE_LINE_RE = Regex("""^\s*(?:\[[^]]+]\s*)?(\w{1,16})\s*(?::|-)\s*([\d.,]+)\s*([KMBkmb]?)\s*(?:damage|dmg)?\s*$""")
    private val SPAWN_CHAT_RE = Regex("""^The\s+(Red|Orange|Green|Blue|Purple)\s+Dragon\s+has\s+spawned!""", RegexOption.IGNORE_CASE)
    private val ICE_SPRAY_RE = Regex("""(?i)ice\s*sprayed""")
    private val DRAGON_KILLED_RE = Regex("""^The\s+(Red|Orange|Green|Blue|Purple)\s+Dragon\s+(?:was\s+slain|has\s+been\s+defeated)""", RegexOption.IGNORE_CASE)

    internal fun isInP5(): Boolean {
        if (DungeonUtils.getF7Phase() == M7Phases.P5 || F7Boss.phase == M7Phases.P5) return true
        val p = runCatching { mc.player }.getOrNull() ?: return false
        return DungeonUtils.inBoss && DungeonUtils.isFloor(7) && p.y < 48.0
    }

    internal fun myDragon(): Dragon? = currentTarget

    internal fun nextSpawningDragon(): Dragon? =
        spawnOrder.firstOrNull { infos[it]?.let { i -> i.state == DragonState.SPAWNING && i.spawnCountdownTicks > 0 } == true }
            ?: infos.values
                .filter { it.state == DragonState.SPAWNING && it.spawnCountdownTicks > 0 }
                .minByOrNull { it.spawnCountdownTicks }
                ?.dragon

    internal fun spawningTicks(d: Dragon): Int {
        val info = infos[d] ?: return 0
        return if (info.state == DragonState.SPAWNING) info.spawnCountdownTicks.coerceAtLeast(0) else 0
    }

    internal fun isSpawning(d: Dragon): Boolean = infos[d]?.state == DragonState.SPAWNING
    internal fun isAlive(d: Dragon): Boolean = infos[d]?.state == DragonState.ALIVE

    internal fun entityOf(d: Dragon): EnderDragon? {
        val info = infos[d] ?: return null
        val level = runCatching { mc.level }.getOrNull() ?: return null
        if (info.entityId != -1) {
            (level.getEntity(info.entityId) as? EnderDragon)?.let { return it }
        }
        val uuid = info.entityUuid ?: return null
        return level.getEntity(uuid) as? EnderDragon
    }

    private fun anySpawning(): Boolean = infos.values.any { it.state == DragonState.SPAWNING && it.spawnCountdownTicks > 0 }

    init {
        on<LevelEvent.Load> { resetState() }
        on<LevelEvent.Unload> { resetState() }

        on<TickEvent.ServerClient> {
            val inP5 = isInP5()
            if (!inP5) {
                if (wasInP5) resetState()
                wasInP5 = false
                return@on
            }
            if (!wasInP5) {
                wasInP5 = true
                if (runDing) {
                    playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.3f)
                }
            }

            for (info in infos.values) {
                if (info.state == DragonState.SPAWNING) {
                    info.spawnCountdownTicks--
                    if (info.spawnCountdownTicks <= 0) {
                        markDragonAlive(info, entity = null)
                    }
                }
            }

            updateTargetDragon()
            if (lastBreathRelease) LastBreathRelease.tick(lastBreathDing)
            if (arrowStackTimer || terminatorAimTarget) ArrowStack.tick(arrowStackTimer, runDing, soloLastBreath)
        }

        on<TickEvent.End> {
            if (!isInP5()) return@on
            val level = mc.level ?: return@on
            for (info in infos.values) {
                if (info.state == DragonState.ALIVE && info.entityId != -1) {
                    val ent = level.getEntity(info.entityId) as? EnderDragon
                    if (ent != null) {
                        if (ent.isDeadOrDying) {
                            markDragonDead(info, realTime = true)
                        } else if (ent.maxHealth > SYNCED_HP_THRESHOLD) {
                            info.maxHealth = maxOf(info.maxHealth, ent.maxHealth)
                        }
                    }
                }
            }
        }

        on<EntityEvent.SetData> {
            if (!isInP5()) return@on
            val ent = entity as? EnderDragon ?: return@on
            var hp = -1f
            for (v in synchedDataValues) {
                if (v.id == 9) {
                    hp = v.value as? Float ?: return@on
                    break
                }
            }
            if (hp < 0f) return@on
            val info = infos.values.firstOrNull { it.entityId == ent.id || (it.entityUuid != null && it.entityUuid == ent.uuid) }
                ?: return@on
            if (hp > SYNCED_HP_THRESHOLD) {
                info.health = hp
                info.maxHealth = maxOf(info.maxHealth, maxOf(ent.maxHealth.takeIf { it > SYNCED_HP_THRESHOLD } ?: 0f, hp))
            } else if (hp == 0f) {
                info.health = 0f
                if (info.state != DragonState.DEAD) markDragonDead(info, realTime = true)
            }
        }

        on<EntityEvent.SetItemSlot> {
            if (!sendIceSprayed || !isInP5()) return@on
            val stand = entity as? ArmorStand ?: return@on
            if (!stack.`is`(Items.PACKED_ICE)) return@on
            val level = mc.level ?: return@on
            for (info in infos.values) {
                if (info.state != DragonState.ALIVE || info.iceSprayed || info.entityId == -1) continue
                val dragon = level.getEntity(info.entityId) ?: continue
                if (stand.distanceToSqr(dragon) <= 64.0) {
                    info.iceSprayed = true
                    modMessage("${info.dragon.colorCode}${info.dragon.displayName} §bIce Sprayed!")
                    break
                }
            }
        }

        on<EntityEvent.Join> {
            if (!isInP5()) return@on
            val dragon = entity as? EnderDragon ?: return@on
            if (infos.values.any { it.entityUuid == dragon.uuid }) return@on
            val matched = Dragon.entries.firstOrNull { it.spawnsAt(dragon.x, dragon.y, dragon.z) }
                ?: nearestDragon(dragon.position())
                ?: return@on
            val info = infos[matched] ?: return@on
            markDragonAlive(info, entity = dragon)
        }

        on<BlockUpdateEvent> {
            if (!isInP5() || !updated.isAir) return@on
            val d = Dragon.entries.firstOrNull { it.statuePos == pos } ?: return@on
            val info = infos[d] ?: return@on
            if (info.state != DragonState.DEAD) {
                markDragonDead(info, realTime = false)
            }
        }

        on<MessageEvent.Chat> {
            if (!isInP5()) return@on
            val clean = text.noControlCodes.trim()
            if (clean.isEmpty()) return@on

            if (!runOver && clean.contains("☠ Defeated ")) {
                val idx = clean.indexOf("☠ Defeated ")
                if (idx in 0..8) {
                    runOver = true
                    for (info in infos.values) {
                        if (info.state == DragonState.SPAWNING) {
                            info.state = DragonState.DEAD
                            info.spawnCountdownTicks = 0
                            spawnOrder.remove(info.dragon)
                        }
                    }
                    updateTargetDragon()
                    return@on
                }
            }

            SPAWN_CHAT_RE.find(clean)?.let { m ->
                val colorName = m.groupValues[1]
                val d = Dragon.entries.firstOrNull { it.displayName.equals(colorName, ignoreCase = true) } ?: return@let
                val info = infos[d] ?: return@let
                if (info.state != DragonState.ALIVE) {
                    markDragonAlive(info, entity = null)
                }
            }

            DRAGON_KILLED_RE.find(clean)?.let { m ->
                val colorName = m.groupValues[1]
                val d = Dragon.entries.firstOrNull { it.displayName.equals(colorName, ignoreCase = true) } ?: return@let
                infos[d]?.let { markDragonDead(it, realTime = true) }
            }

            if (sendIceSprayed && ICE_SPRAY_RE.containsMatchIn(clean)) {
                val target = currentTarget ?: infos.values.firstOrNull { it.state == DragonState.ALIVE }?.dragon
                if (target != null) {
                    val info = infos[target]
                    if (info != null && !info.iceSprayed) {
                        info.iceSprayed = true
                        modMessage("${target.colorCode}${target.displayName} §bIce Sprayed!")
                    }
                }
            }

            if (dragonDamageLeaderboard) {
                DAMAGE_LINE_RE.matchEntire(clean)?.let { m ->
                    val name = m.groupValues[1]
                    val raw = m.groupValues[2].replace(",", "").toDoubleOrNull() ?: return@let
                    val mult = when (m.groupValues[3].uppercase()) {
                        "B" -> 1_000_000_000.0
                        "M" -> 1_000_000.0
                        "K" -> 1_000.0
                        else -> 1.0
                    }
                    damageBoard[name] = raw * mult
                }
            }
        }

        onReceive<ClientboundLevelParticlesPacket> {
            if (!isInP5()) return@onReceive
            handleSpawnParticle(this)
        }

        onReceive<ClientboundSoundPacket> {
            if (!isInP5()) return@onReceive
            if (myArrowHits && sound.value() == SoundEvents.ARROW_HIT_PLAYER) {
                mc.execute {
                    val target = currentTarget ?: lastHitDragon ?: infos.values.firstOrNull { it.state == DragonState.ALIVE }?.dragon
                    if (target != null) {
                        infos[target]?.let {
                            it.myArrows++
                            lastHitDragon = target
                        }
                    }
                }
            }
        }

        on<RenderExtractEvent> {
            if (!isInP5()) return@on
            val ctx = WorldDrawState.active ?: return@on
            val player = mc.player ?: return@on
            val showWorldTimer = dragonTimer && (displayStyle == "Both" || displayStyle == "World")
            val target = currentTarget

            for (info in infos.values) {
                val d = info.dragon
                if (dragonBoxes && info.state != DragonState.DEAD && info.state != DragonState.IDLE) {
                    val style = if (dragonTint && info.state == DragonState.ALIVE) BoxStyle.FILLED_OUTLINE else BoxStyle.OUTLINE
                    val boxColor = if (d == target) d.color else d.color.multiplyAlpha(0.75f)
                    renderBoundingBox(d.box, boxColor, style, lineWidth = if (d == target) 3f else 2f, depth = false)
                }

                if (showWorldTimer && info.state == DragonState.SPAWNING && info.spawnCountdownTicks > 0) {
                    val adj = (info.spawnCountdownTicks - ServerUtils.pingTicks).coerceAtLeast(0)
                    val mark = if (d == target) "§l» " else ""
                    drawText("$mark${d.colorCode}${formatCountdown(adj)}", d.spawnCenter.add(0.0, 5.5, 0.0), scale = 1.6f, depth = false)
                }

                if (dragonHealth && info.state == DragonState.ALIVE) {
                    val ent = entityOf(d)
                    if (ent != null && !ent.isRemoved) {
                        val hpStr = if (info.health > SYNCED_HP_THRESHOLD) {
                            healthText(info.health, info.maxHealth)
                        } else {
                            "§aFull"
                        }
                        drawText(hpStr, ent.position().add(0.0, 3.5, 0.0), scale = 1.4f, depth = false)
                    }
                }

                if (lbStandWaypoints && (info.state == DragonState.SPAWNING || info.state == DragonState.ALIVE)) {
                    drawBeaconBeam(d.lbStand, d.color, depth = false, height = lbStandBeamHeight)
                }
            }

            if (targetTracer && target != null) {
                val info = infos[target]
                if (info != null && (info.state == DragonState.SPAWNING || info.state == DragonState.ALIVE)) {
                    val ent = entityOf(target)
                    val dest = if (info.state == DragonState.ALIVE && ent != null) {
                        ent.position().add(0.0, 1.5, 0.0)
                    } else {
                        target.spawnCenter
                    }
                    val start = player.getEyePosition(delta)
                    ctx.line(start.x, start.y, start.z, dest.x, dest.y, dest.z, target.color.rgba, 2.5f, depth = false)
                }
            }

            if (lastBreathRelease && lastBreathAimMarker) {
                LastBreathRelease.render(this, lastBreathMarkerColor)
            }
            if (terminatorAimTarget && !(lastBreathRelease && LastBreathRelease.aiming)) {
                ArrowStack.render(this, terminatorAimColor)
            }
        }
    }

    internal fun handleSpawnParticle(
        packet: ClientboundLevelParticlesPacket,
        p5Override: Boolean = false,
    ): Dragon? {
        if (!p5Override && runOver) return null
        if (
            packet.particle.type != ParticleTypes.FLAME ||
            packet.count != 20 ||
            (packet.y != NORMAL_FLAME_Y && packet.y != HIGH_FLAME_Y) ||
            packet.xDist != 2f ||
            packet.yDist != 3f ||
            packet.zDist != 2f ||
            packet.xMaxSpeed != 0f ||
            packet.yMaxSpeed != 0f ||
            packet.zMaxSpeed != 0f ||
            packet.x % 1.0 != 0.0 ||
            packet.z % 1.0 != 0.0
        ) {
            return null
        }

        val d = Dragon.entries.firstOrNull {
            infos[it]!!.state != DragonState.SPAWNING && packet.x in it.xRange && packet.z in it.zRange
        } ?: return null

        val info = infos[d] ?: return null
        if (info.state == DragonState.ALIVE) {
            markDragonDead(info, realTime = false)
        }
        info.state = DragonState.SPAWNING
        info.spawnCountdownTicks = SPAWN_TICKS
        info.spawnTimestampMs = System.currentTimeMillis()
        info.isHighSpawn = packet.y == HIGH_FLAME_Y
        info.iceSprayed = false
        info.myArrows = 0
        if (d !in spawnOrder) spawnOrder.add(d)
        updateTargetDragon()

        if (dragonTitle && !p5Override) {
            val high = if (info.isHighSpawn) " §lHIGH" else ""
            val spawningCount = infos.values.count { it.state == DragonState.SPAWNING }
            val mine = currentTarget
            if (split && spawningCount >= 2 && mine != null) {
                alert("${mine.colorCode}${mine.displayName} is yours!$high", "§fShoot ${mine.colorCode}${mine.displayName}", playSound = true)
            } else {
                val sub = if (mine != null && mine != d) "§7Your target: ${mine.colorCode}${mine.displayName}" else ""
                alert("${d.colorCode}${d.displayName} is spawning!$high", sub, playSound = true)
            }
        }
        return d
    }

    private fun markDragonAlive(info: DragonInfo, entity: EnderDragon?) {
        if (entity != null) {
            info.entityId = entity.id
            info.entityUuid = entity.uuid
            if (entity.maxHealth > SYNCED_HP_THRESHOLD) {
                info.maxHealth = maxOf(info.maxHealth, entity.maxHealth)
            }
        }
        if (info.state == DragonState.ALIVE) return
        info.state = DragonState.ALIVE
        info.aliveStartMs = System.currentTimeMillis()
        info.spawnCountdownTicks = 0
        if (sendDragonSpawned) {
            sendCommand("pc ${info.dragon.displayName} Dragon spawned!")
        }
        updateTargetDragon()
    }

    private fun markDragonDead(info: DragonInfo, realTime: Boolean) {
        if (info.state == DragonState.DEAD) return
        info.state = DragonState.DEAD
        spawnOrder.remove(info.dragon)
        if (realTime) {
            val aliveSec = if (info.aliveStartMs > 0L) (System.currentTimeMillis() - info.aliveStartMs) / 1000.0 else 0.0
            if (sendDragonTimeAlive && aliveSec > 0.0) {
                modMessage("${info.dragon.colorCode}${info.dragon.displayName} §7lived §e${aliveSec.toFixed(2)}s§7.")
            }
            if (myArrowHits && info.myArrows > 0) {
                modMessage("${info.dragon.colorCode}${info.dragon.displayName} §7arrow hits: §b${info.myArrows}")
            }
            if (dragonDamageLeaderboard && damageBoard.isNotEmpty()) {
                val top = damageBoard.entries.sortedByDescending { it.value }.take(5)
                val summary = top.joinToString(" §8| ") { "§f${it.key} §e${(it.value / 1_000_000.0).toFixed(1)}M" }
                modMessage("§6P5 Damage: $summary")
            }
        }
        info.entityId = -1
        info.entityUuid = null
        info.health = 0f
        info.maxHealth = 0f
        info.spawnCountdownTicks = 0
        updateTargetDragon()
    }

    internal fun computeTargetDragon(
        selfClass: DungeonClass = runCatching { DungeonUtils.currentDungeonPlayer.clazz }.getOrDefault(DungeonClass.EMPTY),
    ): Dragon? {
        val spawning = infos.values
            .filter { it.state == DragonState.SPAWNING }
            .sortedWith(compareBy<DragonInfo> { it.spawnCountdownTicks }.thenBy { it.dragon.priority })
            .map { it.dragon }
        if (spawning.isNotEmpty()) {
            return if (split && spawning.size >= 2) {
                if (isLaterClass(selfClass)) spawning[1] else spawning[0]
            } else {
                spawning[0]
            }
        }
        val alive = infos.values
            .filter { it.state == DragonState.ALIVE }
            .sortedBy { it.dragon.priority }
            .map { it.dragon }
        if (alive.isNotEmpty()) {
            return if (split && alive.size >= 2) {
                if (isLaterClass(selfClass)) alive[1] else alive[0]
            } else {
                alive[0]
            }
        }
        return null
    }

    private fun updateTargetDragon() {
        currentTarget = computeTargetDragon()
    }

    private fun isLaterClass(clazz: DungeonClass): Boolean = when (laterDragonClasses) {
        "Healer & Tank" -> clazz == DungeonClass.HEALER || clazz == DungeonClass.TANK
        "Healer" -> clazz == DungeonClass.HEALER
        "Tank" -> clazz == DungeonClass.TANK
        "Archer & Berserk" -> clazz == DungeonClass.ARCHER || clazz == DungeonClass.BERSERK
        else -> false
    }

    private fun buildTimerHudLines(): List<String> {
        val spawning = infos.values
            .filter { it.state == DragonState.SPAWNING && it.spawnCountdownTicks > 0 }
            .sortedWith(compareBy<DragonInfo> { it.spawnCountdownTicks }.thenBy { it.dragon.priority })
        val out = ArrayList<String>(maxOf(1, spawning.size))
        if (spawning.isNotEmpty()) {
            for (info in spawning) {
                val adj = (info.spawnCountdownTicks - ServerUtils.pingTicks).coerceAtLeast(0)
                val mark = if (info.dragon == currentTarget) "§l» " else ""
                val high = if (info.isHighSpawn) " §fHIGH" else ""
                out += "$mark${info.dragon.colorCode}${info.dragon.displayName} §e${formatCountdown(adj)}$high"
            }
        } else {
            currentTarget?.let { t ->
                out += "§7Shoot: ${t.colorCode}${t.displayName}"
            }
        }
        return out
    }

    internal fun healthText(health: Float, max: Float): String {
        val part = if (max > 0f) health / max else 1f
        val colour = when {
            part >= 0.75f -> "§a"
            part >= 0.5f -> "§e"
            part >= 0.25f -> "§6"
            else -> "§c"
        }
        return when {
            health >= 1_000_000_000f -> "$colour${(health / 1_000_000_000f).toFixed(1)}b"
            health >= 1_000_000f -> "$colour${(health / 1_000_000f).toFixed(1)}m"
            health >= 1_000f -> "$colour${(health / 1_000f).toFixed(1)}k"
            else -> "$colour${health.toInt()}"
        }
    }

    private fun formatCountdown(ticks: Int): String {
        val value = when (timerStyle) {
            "Milliseconds" -> "${ticks * 50}"
            "Ticks" -> "$ticks"
            else -> (ticks / 20.0).toFixed(2)
        }
        val suffix = when (timerSymbol) {
            "Full" -> when (timerStyle) {
                "Milliseconds" -> " ms"
                "Ticks" -> " ticks"
                else -> " sec"
            }
            "Short" -> when (timerStyle) {
                "Milliseconds" -> "ms"
                "Ticks" -> "t"
                else -> "s"
            }
            else -> ""
        }
        return "$value$suffix"
    }

    private fun nearestDragon(pos: Vec3, maxDistSq: Double = 36.0 * 36.0): Dragon? {
        var best: Dragon? = null
        var bestSq = maxDistSq
        for (d in Dragon.entries) {
            val dx = pos.x - d.spawnPos.x
            val dy = pos.y - d.spawnPos.y
            val dz = pos.z - d.spawnPos.z
            val sq = dx * dx + dy * dy + dz * dz
            if (sq < bestSq) {
                bestSq = sq
                best = d
            }
        }
        return best
    }

    internal fun markDeadForTest(d: Dragon) {
        infos[d]?.let { markDragonDead(it, realTime = false) }
    }

    internal fun stateOfForTest(d: Dragon): DragonState = infos[d]?.state ?: DragonState.IDLE

    internal fun resetState() {
        for (info in infos.values) {
            info.state = DragonState.IDLE
            info.spawnCountdownTicks = 0
            info.spawnTimestampMs = 0L
            info.isHighSpawn = false
            info.aliveStartMs = 0L
            info.entityId = -1
            info.entityUuid = null
            info.health = 0f
            info.maxHealth = 0f
            info.iceSprayed = false
            info.myArrows = 0
        }
        spawnOrder.clear()
        damageBoard.clear()
        currentTarget = null
        wasInP5 = false
        runOver = false
        lastHitDragon = null
        ArrowStack.reset()
        LastBreathRelease.reset()
    }
}
