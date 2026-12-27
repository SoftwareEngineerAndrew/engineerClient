package adm.ec.features.boss

import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.PacketEvent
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
import adm.ec.settings.impl.drawAtHud
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.alert
import adm.ec.utils.render.drawCustomBeacon
import adm.ec.utils.render.drawText
import adm.ec.utils.itemId
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.WorldDrawState
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.render.textDim
import adm.ec.utils.sendCommand
import adm.ec.utils.toFixed
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

object WitherDragons : Module(
    name = "Wither Dragons",
    category = Category.FLOOR7,
    description = "M7 Phase 5 dragon timers, highlights, alerts, Last Breath, and Terminator helpers.",
) {
    // --- Dragon Timer group (5 settings) ---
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

    // --- Dragons group (4 settings) ---
    private val dragonsGroup by DropdownSetting("Dragons", true, desc = "Dragon world rendering options.")
    private val dragonBoxes by BooleanSetting("Dragon Boxes", true, desc = "Draws bounding boxes at each dragon statue area.").withDependency { dragonsGroup }
    private val dragonTint by BooleanSetting("Dragon Tint", false, desc = "Applies a translucent fill tint to active dragon boxes.").withDependency { dragonsGroup }
    private val dragonHealth by BooleanSetting("Dragon Health", true, desc = "Displays remaining HP above active dragons.").withDependency { dragonsGroup }

    // --- Your Dragon group (4 settings) ---
    private val yourDragonGroup by DropdownSetting("Your Dragon", true, desc = "Priority and target selection options.")
    private val split by BooleanSetting("Split", true, desc = "Splits dual-spawn dragons between early and later classes.").withDependency { yourDragonGroup }
    private val laterDragonClasses by StringSelectorSetting(
        "Later Dragon Classes",
        "Healer & Tank",
        listOf("Healer & Tank", "Healer", "Tank", "Archer & Berserk", "None"),
        desc = "Classes assigned to the later/secondary dragon during splits.",
    ).withDependency { yourDragonGroup && split }
    private val targetTracer by BooleanSetting("Target Tracer", true, desc = "Draws a tracer line to your assigned dragon.").withDependency { yourDragonGroup }

    // --- Dragon Alerts group (7 settings) ---
    private val dragonAlertsGroup by DropdownSetting("Dragon Alerts", true, desc = "Chat and title alerts during P5.")
    private val dragonTitle by BooleanSetting("Dragon Title", true, desc = "Shows a title alert when your target dragon spawns.").withDependency { dragonAlertsGroup }
    private val sendDragonTimeAlive by BooleanSetting("Send Dragon Time Alive", true, desc = "Prints how long each dragon stayed alive.").withDependency { dragonAlertsGroup }
    private val sendDragonSpawned by BooleanSetting("Send Dragon Spawned", false, desc = "Announces spawned dragons in party chat.").withDependency { dragonAlertsGroup }
    private val sendIceSprayed by BooleanSetting("Send Ice Sprayed", true, desc = "Alerts when a dragon is hit with Ice Spray.").withDependency { dragonAlertsGroup }
    private val myArrowHits by BooleanSetting("My Arrow Hits", false, desc = "Tracks and prints your arrow hits per dragon.").withDependency { dragonAlertsGroup }
    private val dragonDamageLeaderboard by BooleanSetting("Dragon Damage Leaderboard", true, desc = "Displays player damage summary for P5 dragons.").withDependency { dragonAlertsGroup }

    // --- Last Breath group (7 settings) ---
    private val lastBreathGroup by DropdownSetting("Last Breath", true, desc = "Last Breath timing and aiming helpers.")
    private val lastBreathRelease by BooleanSetting("Last Breath Release", true, desc = "Tracks Last Breath draw duration in P5.").withDependency { lastBreathGroup }
    private val lastBreathDing by BooleanSetting("Last Breath Ding", true, desc = "Plays a ding when Last Breath reaches release charge.").withDependency { lastBreathGroup && lastBreathRelease }
    private val lastBreathAimMarker by BooleanSetting("Last Breath Aim Marker", true, desc = "Highlights recommended Last Breath aim points.").withDependency { lastBreathGroup }
    private val lastBreathMarkerColor by ColorSetting(
        "Last Breath Marker Color",
        Colors.MINECRAFT_LIGHT_PURPLE,
        allowAlpha = true,
        desc = "Color for Last Breath aim markers.",
    ).withDependency { lastBreathGroup && lastBreathAimMarker }
    private val lbStandWaypoints by BooleanSetting("LB Stand Waypoints", true, desc = "Draws stand spot beacons for Last Breath positions.").withDependency { lastBreathGroup }
    private val lbStandBeamHeight by NumberSetting(
        "LB Stand Beam Height",
        12.0,
        1.0..64.0,
        1.0,
        unit = "m",
        desc = "Beacon height for Last Breath stand spots.",
    ).withDependency { lastBreathGroup && lbStandWaypoints }

    // --- Terminator group (3 settings) ---
    private val terminatorGroup by DropdownSetting("Terminator", true, desc = "Terminator aiming guides for P5 dragons.")
    private val terminatorAimTarget by BooleanSetting("Terminator Aim Target", true, desc = "Highlights Terminator aim point on active dragons.").withDependency { terminatorGroup }
    private val terminatorAimColor by ColorSetting(
        "Terminator Aim Color",
        Colors.MINECRAFT_AQUA,
        allowAlpha = true,
        desc = "Color for Terminator aim target markers.",
    ).withDependency { terminatorGroup && terminatorAimTarget }

    // --- Top-level settings (4 settings, total = 34) ---
    private val arrowStackTimer by BooleanSetting("Arrow Stack Timer", true, desc = "Tracks bow stack / release timing before dragon spawn.")
    private val runDing by BooleanSetting("Run Ding", true, desc = "Plays a cue ding when dragon phase transitions begin.")
    private val soloLastBreath by BooleanSetting("Solo Last Breath", false, desc = "Adjusts Last Breath release cue for solo debuff timing.")
    private val arrowStackLabel = hudElement(
        name = "Arrow Stack Label",
        x = 220,
        y = 120,
        scale = 1f,
        toggleable = true,
        desc = "Displays dragon timers and arrow stack countdown.",
    ) { g, example ->
        val lines = if (example) {
            listOf("§5Purple §e3.2s", "§cRed §e4.6s", "§bStack: §a0.8s")
        } else {
            buildHudLines()
        }
        if (lines.isEmpty()) return@hudElement 0 to 0
        var maxW = 0
        var yOff = 0
        g.drawAtHud(this) {
            for (line in lines) {
                val (w, h) = g.textDim(line, 0, yOff, Colors.WHITE, shadow = true)
                if (w > maxW) maxW = w
                yOff += h + 1
            }
        }
        maxW to yOff
    }

    // --- Clean-room M7 dragon definitions ---
    enum class Dragon(
        val displayName: String,
        val colorCode: String,
        val color: Color,
        val spawnPos: Vec3,
        val box: AABB,
        val lbStandPos: Vec3,
        val lbAimPos: Vec3,
        val priority: Int,
        val isEarlySplit: Boolean,
    ) {
        PURPLE(
            "Purple", "§5", Colors.MINECRAFT_LIGHT_PURPLE,
            Vec3(56.0, 14.0, 125.0),
            AABB(45.5, 13.0, 113.5, 68.5, 28.0, 136.5),
            Vec3(56.5, 19.0, 121.5),
            Vec3(56.5, 14.5, 125.5),
            priority = 1,
            isEarlySplit = false,
        ),
        BLUE(
            "Blue", "§b", Colors.MINECRAFT_AQUA,
            Vec3(84.0, 14.0, 94.0),
            AABB(71.5, 13.0, 82.5, 96.5, 28.0, 107.5),
            Vec3(74.5, 19.0, 94.5),
            Vec3(84.5, 14.5, 94.5),
            priority = 2,
            isEarlySplit = true,
        ),
        RED(
            "Red", "§c", Colors.MINECRAFT_RED,
            Vec3(27.0, 14.0, 59.0),
            AABB(14.5, 13.0, 45.5, 39.5, 28.0, 70.5),
            Vec3(36.5, 19.0, 59.5),
            Vec3(27.5, 14.5, 59.5),
            priority = 3,
            isEarlySplit = true,
        ),
        GREEN(
            "Green", "§a", Colors.MINECRAFT_GREEN,
            Vec3(27.0, 14.0, 94.0),
            AABB(7.0, 8.0, 80.0, 37.0, 28.0, 110.0),
            Vec3(35.5, 19.0, 94.5),
            Vec3(27.5, 14.5, 94.5),
            priority = 4,
            isEarlySplit = false,
        ),
        ORANGE(
            "Orange", "§6", Colors.MINECRAFT_GOLD,
            Vec3(85.0, 14.0, 56.0),
            AABB(72.0, 8.0, 47.0, 102.0, 28.0, 77.0),
            Vec3(76.5, 19.0, 56.5),
            Vec3(85.5, 14.5, 56.5),
            priority = 5,
            isEarlySplit = true,
        ),
    }

    private enum class DragonState { IDLE, SPAWNING, ALIVE, DEAD }

    private class DragonInfo(val dragon: Dragon) {
        @Volatile var state: DragonState = DragonState.IDLE
        @Volatile var spawnCountdownTicks: Int = 0
        @Volatile var spawnTimestampMs: Long = 0L
        @Volatile var aliveStartMs: Long = 0L
        @Volatile var entityId: Int = -1
        @Volatile var health: Float = 0f
        @Volatile var maxHealth: Float = 0f
        @Volatile var iceSprayed: Boolean = false
        @Volatile var myArrows: Int = 0
    }

    private const val SPAWN_TICKS = 100
    private const val LB_CHARGE_TICKS = 18
    private const val LB_SOLO_TICKS = 22
    private const val STACK_WINDOW_TICKS = 30

    private val infos = Dragon.entries.associateWith { DragonInfo(it) }
    private val damageBoard = ConcurrentHashMap<String, Double>()
    private var currentTarget: Dragon? = null
    private var lbDrawTicks = 0
    private var lbDinged = false
    private var wasInP5 = false
    @Volatile private var lastHitDragon: Dragon? = null

    private val dragonTimerHud by HUD("Dragon Timer", desc = "On-screen countdown timer for spawning Wither Dragons in M7 P5.", toggleable = true, x = 400, y = 180, scale = 1.8f) { example ->
        val showHud = dragonTimer && (displayStyle == "Both" || displayStyle == "HUD")
        val text = if (example) {
            "§cRed §e2.45s"
        } else if (showHud && DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P5) {
            val spawning = infos.values.filter { it.state == DragonState.SPAWNING && it.spawnCountdownTicks > 0 }
                .sortedBy { it.dragon.ordinal }
            val chosen = currentTarget?.let { t -> spawning.firstOrNull { it.dragon == t } } ?: spawning.firstOrNull()
            if (chosen != null) {
                val adj = (chosen.spawnCountdownTicks - adm.ec.utils.ServerUtils.pingTicks).coerceAtLeast(0)
                "${chosen.dragon.colorCode}${chosen.dragon.displayName} §f${(adj / 20.0).toFixed(2)}s"
            } else {
                ""
            }
        } else {
            ""
        }
        if (text.isEmpty()) 0 to 0 else adm.ec.utils.render.textDim(text, 0, 0, Colors.WHITE)
    }

    private val DAMAGE_LINE_RE = Regex("""^\s*(?:\[[^]]+]\s*)?(\w{1,16})\s*(?::|-)\s*([\d.,]+)\s*([KMBkmb]?)\s*(?:damage|dmg)?\s*$""")
    private val SPAWN_CHAT_RE = Regex("""^The\s+(Red|Orange|Green|Blue|Purple)\s+Dragon\s+has\s+spawned!""", RegexOption.IGNORE_CASE)
    private val ICE_SPRAY_RE = Regex("""(?i)ice\s*sprayed""")
    private val DRAGON_KILLED_RE = Regex("""^The\s+(Red|Orange|Green|Blue|Purple)\s+Dragon\s+(?:was\s+slain|has\s+been\s+defeated)""", RegexOption.IGNORE_CASE)

    init {
        on<LevelEvent.Load> { resetState() }
        on<LevelEvent.Unload> { resetState() }

        on<TickEvent.Server> {
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            for (info in infos.values) {
                if (info.state == DragonState.SPAWNING) {
                    info.spawnCountdownTicks--
                    if (info.spawnCountdownTicks <= -40) {
                        info.state = DragonState.IDLE
                        info.spawnCountdownTicks = 0
                        info.spawnTimestampMs = 0L
                    }
                }
            }
        }

        on<TickEvent.End> {
            val inP5 = DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P5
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

            val level = mc.level
            for (info in infos.values) {
                if (info.state == DragonState.ALIVE && level != null && info.entityId != -1) {
                    val ent = level.getEntity(info.entityId) as? EnderDragon
                    if (ent != null) {
                        info.health = ent.health
                        info.maxHealth = ent.maxHealth
                        if (ent.isDeadOrDying || ent.health <= 0f) {
                            markDragonDead(info)
                        }
                    }
                }
            }

            updateTargetDragon()
            updateLastBreathDraw()
        }

        on<EntityEvent.SetItemSlot> {
            if (!sendIceSprayed || !DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            val stand = entity as? net.minecraft.world.entity.decoration.ArmorStand ?: return@on
            if (!stack.`is`(net.minecraft.world.item.Items.PACKED_ICE)) return@on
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
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            val dragon = entity as? EnderDragon ?: return@on
            val matched = nearestDragon(dragon.position()) ?: return@on
            val info = infos[matched] ?: return@on
            info.entityId = dragon.id
            info.health = dragon.health
            info.maxHealth = dragon.maxHealth
            if (info.state != DragonState.ALIVE) {
                info.state = DragonState.ALIVE
                info.aliveStartMs = System.currentTimeMillis()
                info.spawnCountdownTicks = 0
                if (dragonTitle && currentTarget == matched) {
                    alert("${matched.colorCode}${matched.displayName} Dragon!", "Spawned!", playSound = true)
                }
                if (sendDragonSpawned) {
                    sendCommand("pc ${matched.displayName} Dragon spawned!")
                }
            }
        }

        on<MessageEvent.Chat> {
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            val clean = text.noControlCodes.trim()
            if (clean.isEmpty()) return@on

            SPAWN_CHAT_RE.find(clean)?.let { m ->
                val colorName = m.groupValues[1]
                val d = Dragon.entries.firstOrNull { it.displayName.equals(colorName, ignoreCase = true) } ?: return@let
                val info = infos[d] ?: return@let
                if (info.state != DragonState.ALIVE) {
                    info.state = DragonState.ALIVE
                    info.aliveStartMs = System.currentTimeMillis()
                    info.spawnCountdownTicks = 0
                    if (dragonTitle && currentTarget == d) {
                        alert("${d.colorCode}${d.displayName} Dragon!", "Attack now!", playSound = true)
                    }
                }
            }

            DRAGON_KILLED_RE.find(clean)?.let { m ->
                val colorName = m.groupValues[1]
                val d = Dragon.entries.firstOrNull { it.displayName.equals(colorName, ignoreCase = true) } ?: return@let
                infos[d]?.let { markDragonDead(it) }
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
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P5) return@onReceive
            if (particle.type != ParticleTypes.FLAME) return@onReceive
            if (count < 18 || y !in 16.0..23.0) return@onReceive
            val px = x
            val py = y
            val pz = z
            mc.execute {
                val pos = Vec3(px, py, pz)
                val d = nearestDragon(pos, maxDistSq = 28.0 * 28.0) ?: return@execute
                val info = infos[d] ?: return@execute
                // Per-dragon state guard allows simultaneous dual-dragon split spawns without blocking the second dragon.
                if (info.state == DragonState.IDLE) {
                    info.state = DragonState.SPAWNING
                    info.spawnCountdownTicks = SPAWN_TICKS
                    info.spawnTimestampMs = System.currentTimeMillis()
                    info.iceSprayed = false
                    info.myArrows = 0
                    updateTargetDragon()
                }
            }
        }

        onReceive<ClientboundSoundPacket> {
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P5) return@onReceive
            val path = sound.value().location().path
            if (myArrowHits && path.contains("arrow.hit_player")) {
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
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            val ctx = WorldDrawState.active ?: return@on
            val player = mc.player ?: return@on
            val showWorldTimer = dragonTimer && (displayStyle == "Both" || displayStyle == "World")

            for (info in infos.values) {
                val d = info.dragon
                if (dragonBoxes && info.state != DragonState.DEAD) {
                    val style = if (dragonTint && info.state == DragonState.ALIVE) BoxStyle.FILLED_OUTLINE else BoxStyle.OUTLINE
                    val boxColor = if (d == currentTarget) d.color else d.color.multiplyAlpha(0.75f)
                    renderBoundingBox(d.box, boxColor, style, lineWidth = if (d == currentTarget) 3f else 2f, depth = false)
                }

                if (showWorldTimer && info.state == DragonState.SPAWNING && info.spawnCountdownTicks > 0) {
                    drawText("${d.colorCode}${formatCountdown(info.spawnCountdownTicks)}", d.spawnPos.add(0.0, 6.0, 0.0), scale = 1.6f, depth = false)
                }

                if (dragonHealth && info.state == DragonState.ALIVE && info.maxHealth > 0f) {
                    val hpStr = "${d.colorCode}${info.health.toInt()} HP"
                    val ent = mc.level?.getEntity(info.entityId)
                    val labelPos = ent?.position()?.add(0.0, 3.5, 0.0) ?: d.spawnPos.add(0.0, 8.0, 0.0)
                    drawText(hpStr, labelPos, scale = 1.4f, depth = false)
                }

                if (lbStandWaypoints && (info.state == DragonState.SPAWNING || info.state == DragonState.ALIVE)) {
                    drawCustomBeacon("${d.colorCode}LB", d.lbStandPos, d.color, depth = false, height = lbStandBeamHeight)
                }

                if (lastBreathAimMarker && (info.state == DragonState.SPAWNING || info.state == DragonState.ALIVE) && d == currentTarget) {
                    val box = AABB(
                        d.lbAimPos.x - 0.6, d.lbAimPos.y - 0.6, d.lbAimPos.z - 0.6,
                        d.lbAimPos.x + 0.6, d.lbAimPos.y + 0.6, d.lbAimPos.z + 0.6,
                    )
                    renderBoundingBox(box, lastBreathMarkerColor, BoxStyle.FILLED_OUTLINE, lineWidth = 2.5f, depth = false)
                }

                if (terminatorAimTarget && info.state == DragonState.ALIVE && d == currentTarget) {
                    val ent = mc.level?.getEntity(info.entityId)
                    val aim = ent?.position()?.add(0.0, 1.5, 0.0) ?: d.spawnPos.add(0.0, 2.0, 0.0)
                    val box = AABB(aim.x - 0.8, aim.y - 0.8, aim.z - 0.8, aim.x + 0.8, aim.y + 0.8, aim.z + 0.8)
                    renderBoundingBox(box, terminatorAimColor, BoxStyle.OUTLINE, lineWidth = 2.5f, depth = false)
                }
            }

            if (targetTracer) {
                val target = currentTarget
                if (target != null) {
                    val info = infos[target]
                    if (info != null && info.state != DragonState.DEAD) {
                        val ent = mc.level?.getEntity(info.entityId)
                        val dest = ent?.position()?.add(0.0, 1.5, 0.0) ?: target.spawnPos.add(0.0, 4.0, 0.0)
                        val start = player.getEyePosition(delta)
                        ctx.line(start.x, start.y, start.z, dest.x, dest.y, dest.z, target.color.rgba, 2.5f, depth = false)
                    }
                }
            }
        }
    }

    private fun markDragonDead(info: DragonInfo) {
        if (info.state == DragonState.DEAD) return
        info.state = DragonState.DEAD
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
        info.entityId = -1
        info.health = 0f
        updateTargetDragon()
    }

    private fun updateTargetDragon() {
        val candidates = infos.values
            .filter { it.state == DragonState.SPAWNING || it.state == DragonState.ALIVE }
            .map { it.dragon }
        if (candidates.isEmpty()) {
            currentTarget = null
            return
        }
        if (split && candidates.size >= 2) {
            val selfClass = DungeonUtils.currentDungeonPlayer.clazz
            val takeLater = isLaterClass(selfClass)
            val filtered = candidates.filter { it.isEarlySplit == !takeLater }
            currentTarget = (filtered.ifEmpty { candidates }).minByOrNull { it.priority }
        } else {
            currentTarget = candidates.minByOrNull { it.priority }
        }
    }

    private fun isLaterClass(clazz: DungeonClass): Boolean = when (laterDragonClasses) {
        "Healer & Tank" -> clazz == DungeonClass.HEALER || clazz == DungeonClass.TANK
        "Healer" -> clazz == DungeonClass.HEALER
        "Tank" -> clazz == DungeonClass.TANK
        "Archer & Berserk" -> clazz == DungeonClass.ARCHER || clazz == DungeonClass.BERSERK
        else -> false
    }

    private fun updateLastBreathDraw() {
        if (!lastBreathRelease) {
            lbDrawTicks = 0
            lbDinged = false
            return
        }
        val player = mc.player ?: return
        val holdingLb = player.mainHandItem.itemId == "LAST_BREATH"
        if (player.isUsingItem && holdingLb) {
            lbDrawTicks++
            val targetTicks = if (soloLastBreath) LB_SOLO_TICKS else LB_CHARGE_TICKS
            if (lastBreathDing && !lbDinged && lbDrawTicks >= targetTicks) {
                lbDinged = true
                playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.8f)
            }
        } else {
            lbDrawTicks = 0
            lbDinged = false
        }
    }

    private fun buildHudLines(): List<String> {
        val out = ArrayList<String>(4)
        val showHudTimer = dragonTimer && (displayStyle == "Both" || displayStyle == "HUD")
        if (showHudTimer) {
            for (info in infos.values.sortedBy { it.dragon.priority }) {
                if (info.state == DragonState.SPAWNING && info.spawnCountdownTicks > 0) {
                    val mark = if (info.dragon == currentTarget) "§l> " else ""
                    out += "$mark${info.dragon.colorCode}${info.dragon.displayName} §e${formatCountdown(info.spawnCountdownTicks)}"
                }
            }
        }
        if (arrowStackTimer) {
            val soonest = infos.values
                .filter { it.state == DragonState.SPAWNING && it.spawnCountdownTicks in 1..STACK_WINDOW_TICKS }
                .minByOrNull { it.spawnCountdownTicks }
            if (soonest != null) {
                out += "§bStack: ${soonest.dragon.colorCode}${formatCountdown(soonest.spawnCountdownTicks)}"
            }
        }
        if (lastBreathRelease && lbDrawTicks > 0) {
            val targetTicks = if (soloLastBreath) LB_SOLO_TICKS else LB_CHARGE_TICKS
            val readyColor = if (lbDrawTicks >= targetTicks) "§a" else "§e"
            out += "§dLB: $readyColor${lbDrawTicks}/${targetTicks}t"
        }
        return out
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

    private fun resetState() {
        for (info in infos.values) {
            info.state = DragonState.IDLE
            info.spawnCountdownTicks = 0
            info.spawnTimestampMs = 0L
            info.aliveStartMs = 0L
            info.entityId = -1
            info.health = 0f
            info.maxHealth = 0f
            info.iceSprayed = false
            info.myArrows = 0
        }
        damageBoard.clear()
        currentTarget = null
        lbDrawTicks = 0
        lbDinged = false
        wasInP5 = false
        lastHitDragon = null
    }
}
