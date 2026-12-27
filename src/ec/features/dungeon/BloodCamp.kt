package adm.ec.features.dungeon

import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.EventBus
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.RoomType
import adm.ec.utils.Colors
import adm.ec.utils.FormatCache
import adm.ec.utils.ServerUtils
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.render.BoxBatch
import adm.ec.utils.render.drawBoxes
import adm.ec.utils.render.drawText
import adm.ec.utils.setTitle
import adm.ec.utils.texture
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.BossEvent
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.zombie.Zombie
import net.minecraft.world.item.Items
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

object BloodCamp : Module(
    name = "Blood Camp",
    category = Category.DUNGEON,
    description = "Features for Blood Camping.",
) {
    private val sendMoveTime = +BooleanSetting("Move alert", true, desc = "Sends a message & title indicating when the watcher will move.")
    private val moveSound = +BooleanSetting("Move Sound", true, desc = "Plays a sound with the move alert.").withDependency { sendMoveTime.value }
    private val mageOnly = +BooleanSetting("Mage Only", false, desc = "Alert and HUDs only as Mage or in blood; sounds only as Mage.")
    private val moveTimerPrefix = +BooleanSetting("Move Timer Prefix", true, desc = "\"Move Timer:\" in front of the move HUD's time.")
    private val assistDropdown = +DropdownSetting("Blood Assist", default = true, desc = "Shows settings for rendering boxes on mobs spawning in the blood room.")
    private val bloodAssist = +BooleanSetting("Blood Camp Assist", true, desc = "Draws predicted landing boxes for spawning mobs in the blood room.").withDependency { assistDropdown.value }
    internal val showPositionBox = +BooleanSetting("Show Position Box", false, desc = "Also draws a second box at the moving skull's current position.").withDependency { assistDropdown.value && bloodAssist.value }

    private val pboxColor = +ColorSetting("Spawn Color", Colors.MINECRAFT_RED, true, desc = "Color for predicted landing box. Set alpha to 0 to disable.").withDependency { assistDropdown.value && bloodAssist.value }
    private val fboxColor = +ColorSetting("Final Color", Colors.MINECRAFT_DARK_AQUA, true, desc = "Color when a mob is ready to hit. Set alpha to 0 to disable.").withDependency { assistDropdown.value && bloodAssist.value }
    private val mboxColor = +ColorSetting("Position Color", Colors.MINECRAFT_GREEN, true, desc = "Color for current position box when Show Position Box is enabled. Set alpha to 0 to disable.").withDependency { assistDropdown.value && bloodAssist.value && showPositionBox.value }
    private val boxSize = +NumberSetting("Box Size", 1.0, 0.1..1.0, 0.1, desc = "The size of the boxes. Lower values may seem less accurate.").withDependency { assistDropdown.value && bloodAssist.value }
    private val drawLine = +BooleanSetting("Line", true, desc = "Line between the flying skull and its predicted landing box.").withDependency { assistDropdown.value && bloodAssist.value }
    private val advanced = +DropdownSetting("Advanced", default = false, desc = "Shows advanced timing settings for the blood camp assist.").withDependency { assistDropdown.value && bloodAssist.value }
    private val offset = +NumberSetting("Offset", 40, -100..100, 1, desc = "Tick offset to adjust between ticks.").withDependency { advanced.value && assistDropdown.value && bloodAssist.value }
    private val tick = +NumberSetting("Tick", 38, 35..41, 1, desc = "Tick to assume spawn. Adjust offset to offset this value to the ms.").withDependency { advanced.value && assistDropdown.value && bloodAssist.value }
    private val pingOffset = +BooleanSetting("Ping Offset", true, desc = "Offsets the spawn timing by your ping.").withDependency { advanced.value && assistDropdown.value && bloodAssist.value }
    private val manualOffset = +NumberSetting("Mob Box Offset", 0.0, 0.0..300.0, 1.0, desc = "Manually offsets the spawn timing in ms.").withDependency { advanced.value && assistDropdown.value && bloodAssist.value && !pingOffset.value }
    private val hitSound = +BooleanSetting("Hit Sound", false, desc = "Plays a sound when a mob can be hit, early by your ping.").withDependency { assistDropdown.value && bloodAssist.value }
    private val hitLead = +NumberSetting("Hit Sound Lead", 65, 0..500, 5, desc = "Extra time in ms the hit sound plays early.").withDependency { assistDropdown.value && bloodAssist.value && hitSound.value }
    private val clickCountdown = +BooleanSetting("Click Countdown", true, desc = "Above the next mob, time until a click sent now lands as it can be hit.").withDependency { assistDropdown.value && bloodAssist.value }
    private val watcherBar = +BooleanSetting("Watcher Bar", true, desc = "Shows the watcher's progress.")
    private val hideOutsideBlood = +BooleanSetting("Hide Outside Blood", false, desc = "Hides the Watcher's bar when you are not in the blood room.").withDependency { watcherBar.value }

    private const val WATCHER = "[BOSS] The Watcher: "
    private val openLines = listOf(
        "Congratulations, you made it through the Entrance.",
        "Ah, you've finally arrived.",
        "Ah, we meet again...",
        "So you made it this far... interesting.",
        "You've managed to scratch and claw your way here, eh?",
        "I'm starting to get tired of seeing you around here...",
        "Oh.. hello?",
        "Things feel a little more roomy now, eh?",
        "Ah, we meet again. As I foresaw...",
    ).mapTo(HashSet()) { WATCHER + it }
    private const val SECOND_WAVE_LINE = WATCHER + "Let's see how you can handle this."
    internal const val MOVE_TICKS = 410
    private const val FIRST_WAVE_REACH = 16.1
    private const val LATER_WAVE_REACH = 11.9
    private const val STEP_MS = 150L
    private const val START_SAMPLES = 5
    private val SPAWN_Y = doubleArrayOf(71.75, 75.75, 79.75)

    // Each spawning mob is a head on an armor stand that slides from its wall spawn toward where it lands.
    private class Spawn(val start: Vec3, var startedMs: Long, val firstWave: Boolean, var step: Int) {
        var samples = 1
        var startSum = startedMs
        var last: Vec3 = start
        var sumX = 0.0
        var sumY = 0.0
        var sumZ = 0.0
        var seen = false
        var at: Vec3 = start
        var landing: Vec3 = start
        var prevLanding: Vec3 = start
        var landingMs = startedMs
        var velX = 0.0
        var velY = 0.0
        var velZ = 0.0
        var hitPlayed = false
    }

    private val spawns = HashMap<ArmorStand, Spawn>()
    private var watcher: Zombie? = null
    private var firstWave = true
    @Volatile private var serverMs = 0L
    @Volatile private var moveTicks = 0
    @Volatile private var moveForMe = true
    private val boxes = BoxBatch()

    private var moveTextTicks = -1
    private var moveTextValue = ""
    private var moveTextPrefix = true

    private val clickText = FormatCache(8) { t -> if (t <= 0) "§a§lGO!" else "§b${t.toInt()}t" }

    @Volatile private var clickMs = Long.MIN_VALUE
    @Volatile private var clickDue = 0
    private var hudMs = Long.MIN_VALUE
    private var hudDue = -1
    private var hudText = ""
    private var clickPos: Vec3 = Vec3.ZERO

    private var hudFeature = object : Feature("ec_blood_camp_hud", enabled) {}

    init {
        onToggle { hudFeature.enabled = it }

        val moveHud = HudElement(
            feature = hudFeature,
            id = "blood_camp",
            label = "Blood Camp",
            phase = HudPhase.CLEAR,
            defaultX = 10,
            defaultY = 180,
            defaultScale = 1f,
            bossPhase = BossPhase.ALL,
            enabledWhen = { enabled },
            stateHash = {
                val t = moveTicks
                if (!enabled || !DungeonUtils.inClear || t <= 0 || !moveForMe) 0L
                else {
                    var h = 17L
                    h = h * 31L + t
                    h = h * 31L + (if (moveTimerPrefix.value) 1 else 0)
                    h
                }
            },
            bake = { canvas, example ->
                val t = if (example) 10 else moveTicks
                if (t <= 0 || (!example && (!DungeonUtils.inClear || !moveForMe))) return@HudElement 0 to 0
                val txt = moveText(t)
                canvas.text(txt, 0, 0, Colors.MINECRAFT_RED.rgba, shadow = true)
                canvas.width(txt) to canvas.line
            },
        )
        runCatching { HudEngine.register(moveHud) }

        val clickHud = HudElement(
            feature = hudFeature,
            id = "click_countdown",
            label = "Blood Click Countdown",
            phase = HudPhase.CLEAR,
            defaultX = 10,
            defaultY = 194,
            defaultScale = 1f,
            bossPhase = BossPhase.ALL,
            enabledWhen = { enabled && bloodAssist.value && clickCountdown.value },
            stateHash = {
                val ms = clickMs
                if (!enabled || !bloodAssist.value || !clickCountdown.value || !DungeonUtils.inClear || ms == Long.MIN_VALUE || !isMoveForMe()) 0L
                else {
                    var h = 31L
                    h = h * 31L + ticksLeft(ms)
                    h = h * 31L + clickDue
                    h
                }
            },
            bake = { canvas, example ->
                val ms = if (example) 450L else clickMs
                val due = if (example) 2 else clickDue
                if (!example && (!bloodAssist.value || !DungeonUtils.inClear || ms == Long.MIN_VALUE || !isMoveForMe())) {
                    return@HudElement 0 to 0
                }
                val txt = clickHudText(ms, due)
                canvas.text(txt, 0, 0, Colors.WHITE.rgba, shadow = true)
                canvas.width(txt) to canvas.line
            },
        )
        runCatching { HudEngine.register(clickHud) }

        on<MessageEvent.Chat> {
            val clean = text.noControlCodes.trim()
            if (!clean.startsWith(WATCHER) || !DungeonUtils.inClear) return@on
            if (clean in openLines) {
                moveTicks = MOVE_TICKS
                moveForMe = isMoveForMe()
                if (sendMoveTime.value && moveForMe) modMessage("Watcher will move in 20.50s.")
            } else if (clean == SECOND_WAVE_LINE) {
                firstWave = false
            }
        }

        on<EntityEvent.SetItemSlot> {
            if (watcher != null || slot != EquipmentSlot.HEAD || !bloodAssist.value || stack.isEmpty || !DungeonUtils.inClear) return@on
            if (stack.texture in watcherHeads) watcher = entity as? Zombie
            if (watcher != null) EventBus.subscribe(Spawns)
        }

        on<EntityEvent.Remove> {
            if (spawns.isNotEmpty() && entity is ArmorStand) spawns.remove(entity)
            val boss = watcher ?: return@on
            if (entity.id == boss.id) {
                watcher = null
                EventBus.unsubscribe(Spawns)
            }
        }

        on<TickEvent.End> {
            if (moveTicks > 0) moveForMe = isMoveForMe()
        }

        on<TickEvent.Server> {
            serverMs += 50L
            if (moveTicks > 0 && --moveTicks == 0) {
                mc.execute {
                    if (sendMoveTime.value && moveForMe) {
                        setTitle("§cKill Mobs", "§eWatcher Moving!")
                        if (moveSound.value && soundForMe()) {
                            playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.2f)
                        }
                    }
                }
            }
        }

        on<LevelEvent.Load> { reset() }
        on<LevelEvent.Unload> { reset() }

        on<RenderExtractEvent> {
            clickMs = Long.MIN_VALUE
            if (spawns.isEmpty() || !bloodAssist.value || !DungeonUtils.inClear) return@on
            val size = boxSize.value
            val half = size / -2.0
            val lead = if (pingOffset.value) ServerUtils.averagePing else manualOffset.value.toFloat()
            val hitAt = if (hitSound.value && soundForMe()) ServerUtils.averagePing + hitLead.value else Float.NEGATIVE_INFINITY
            val now = serverMs
            val ping = ServerUtils.averagePing.toLong()
            var nextUntil = Long.MAX_VALUE
            var nextX = 0.0
            var nextY = 0.0
            var nextZ = 0.0
            var due = 0
            boxes.clear()
            for ((stand, spawn) in spawns) {
                if (!stand.isAlive) continue
                val blend = min(now - spawn.landingMs, 100L) / 100.0
                val from = spawn.prevLanding
                val to = spawn.landing
                val landX = from.x + (to.x - from.x) * blend
                val landY = from.y + (to.y - from.y) * blend
                val landZ = from.z + (to.z - from.z) * blend
                val untilSpawn = msUntilSpawn(spawn)
                if (untilSpawn <= hitAt && !spawn.hitPlayed) {
                    spawn.hitPlayed = true
                    playSoundAtPlayer(SoundEvents.NOTE_BLOCK_BELL.value(), 1f, 1f)
                }

                val landBox = cube(landX, landY, landZ, half, size)
                if (lead < untilSpawn) {
                    boxes.outline(landBox, pboxColor.value, depth = true)
                    if (showPositionBox.value) {
                        boxes.outline(
                            cube(stand.x + spawn.velX * lead, stand.y + spawn.velY * lead, stand.z + spawn.velZ * lead, half, size),
                            mboxColor.value,
                            depth = true,
                        )
                    }
                } else {
                    boxes.outline(landBox, fboxColor.value, depth = true)
                }

                val label = Vec3(landX, landY + 2.0, landZ)
                if (drawLine.value) {
                    boxes.segment(spawn.at.add(0.0, 2.0, 0.0), label, pboxColor.value, pboxColor.value, 2f, depth = true)
                }
                if (untilSpawn > 0) {
                    if (untilSpawn - ping <= 1000L) due++
                    if (untilSpawn < nextUntil) {
                        nextUntil = untilSpawn
                        nextX = landX
                        nextY = landY
                        nextZ = landZ
                    }
                }
            }
            drawBoxes(boxes)
            if (nextUntil == Long.MAX_VALUE) return@on
            clickMs = nextUntil - ping
            clickDue = due
            if (clickCountdown.value) {
                drawText(clickText(ticksLeft(clickMs).toDouble()), clickPosAt(nextX, nextY + 2.0, nextZ), 1.2f, true)
            }
        }
    }

    // Only on the bus while the Watcher is known: every other entity move returns immediately otherwise.
    private object Spawns {
        init {
            on<EntityEvent.Move> {
                val boss = watcher ?: return@on
                val stand = entity as? ArmorStand ?: return@on
                if (newPos == Vec3.ZERO || newPos == stand.position() || !DungeonUtils.inClear) return@on
                if (boss.distanceTo(stand) > 20f) return@on
                val head = stand.getItemBySlot(EquipmentSlot.HEAD)
                if (head.item != Items.PLAYER_HEAD || head.texture !in bloodMobHeads) return@on

                val now = serverMs
                val known = spawns[stand]
                val spawn = known ?: newSpawn(stand.position(), newPos, now).also { spawns[stand] = it }
                val dx = newPos.x - spawn.last.x
                val dy = newPos.y - spawn.last.y
                val dz = newPos.z - spawn.last.z
                spawn.last = newPos
                if (dx * dx + dy * dy + dz * dz > 0.0) {
                    spawn.sumX += dx
                    spawn.sumY += dy
                    spawn.sumZ += dz
                    if (known != null && spawn.samples < START_SAMPLES) {
                        spawn.step++
                        spawn.startSum += now - spawn.step * STEP_MS
                        spawn.startedMs = spawn.startSum / ++spawn.samples
                    }
                }

                val heading = if (spawn.sumX * spawn.sumX + spawn.sumY * spawn.sumY + spawn.sumZ * spawn.sumZ > 0.0) {
                    Vec3(spawn.sumX, spawn.sumY, spawn.sumZ).normalize()
                } else {
                    Vec3.ZERO
                }
                val elapsed = now - spawn.startedMs
                val landing = spawn.start.add(heading.scale(if (spawn.firstWave) FIRST_WAVE_REACH else LATER_WAVE_REACH))
                spawn.prevLanding = if (spawn.seen) spawn.landing else landing
                spawn.landing = landing
                spawn.seen = true
                spawn.landingMs = now
                if (elapsed > 0L) {
                    spawn.velX = (newPos.x - spawn.start.x) / elapsed
                    spawn.velY = (newPos.y - spawn.start.y) / elapsed
                    spawn.velZ = (newPos.z - spawn.start.z) / elapsed
                }
                spawn.at = newPos
            }
        }
    }

    override fun onEnable() {
        super.onEnable()
        if (watcher != null) EventBus.subscribe(Spawns)
    }

    override fun onDisable() {
        EventBus.unsubscribe(Spawns)
        reset()
        super.onDisable()
    }

    private fun reset() {
        watcher = null
        EventBus.unsubscribe(Spawns)
        spawns.clear()
        serverMs = 0L
        firstWave = true
        moveTicks = 0
        clickMs = Long.MIN_VALUE
        clickDue = 0
    }

    private fun moveText(ticks: Int): String {
        val prefix = moveTimerPrefix.value
        if (ticks != moveTextTicks || prefix != moveTextPrefix) {
            moveTextTicks = ticks
            moveTextPrefix = prefix
            moveTextValue = "${if (prefix) "Move Timer: " else ""}${ticks / 20}.${((ticks % 20) * 5).toString().padStart(2, '0')}s"
        }
        return moveTextValue
    }

    private fun ticksLeft(ms: Long) = Math.floorDiv(ms + 49L, 50L)

    private fun clickHudText(ms: Long, due: Int): String {
        val t = ticksLeft(ms)
        if (t != hudMs || due != hudDue) {
            hudMs = t
            hudDue = due
            val text = clickText(t.toDouble())
            hudText = if (due > 1) "$text §7($due)" else text
        }
        return hudText
    }

    private fun clickPosAt(x: Double, y: Double, z: Double): Vec3 {
        val p = clickPos
        if (p.x != x || p.y != y || p.z != z) clickPos = Vec3(x, y, z)
        return clickPos
    }

    private fun msUntilSpawn(spawn: Spawn): Long =
        (if (spawn.firstWave) 2000L else 0L) + (tick.value * 50L) - (serverMs - spawn.startedMs) + offset.value

    private fun cube(x: Double, y: Double, z: Double, half: Double, size: Double): AABB {
        val minX = half + x
        val minY = 1.5 + y
        val minZ = half + z
        return AABB(minX, minY, minZ, size + minX, size + minY, size + minZ)
    }

    // A head first seen mid-flight: walk its last step back to a wall spawn to find when it left.
    private fun newSpawn(prev: Vec3, next: Vec3, now: Long): Spawn {
        val dx = next.x - prev.x
        val dy = next.y - prev.y
        val dz = next.z - prev.z
        val steps = if (atSpawn(prev) || abs(dy) < 1e-4) 0 else stepsFromSpawn(prev, dx, dy, dz)
        if (steps <= 0) return Spawn(next, now, firstWave, 0)
        val back = (steps - 1).toDouble()
        return Spawn(Vec3(prev.x - back * dx, prev.y - back * dy, prev.z - back * dz), now - steps * STEP_MS, firstWave, steps)
    }

    private fun stepsFromSpawn(prev: Vec3, dx: Double, dy: Double, dz: Double): Int {
        for (y in SPAWN_Y) {
            val n = (prev.y - y) / dy
            val steps = n.roundToInt()
            if (steps < 1 || abs(n - steps) > 0.05) continue
            if (isCentre(prev.x - steps * dx) && isCentre(prev.z - steps * dz)) return steps
        }
        return 0
    }

    private fun atSpawn(pos: Vec3) = isCentre(pos.x) && isCentre(pos.z) && SPAWN_Y.any { abs(pos.y - it) < 0.01 }

    private fun isCentre(v: Double) = abs(v - floor(v) - 0.5) < 0.02

    private fun isMoveForMe(): Boolean =
        !mageOnly.value || DungeonUtils.currentDungeonPlayer.clazz == DungeonClass.MAGE || DungeonUtils.currentRoom?.type == RoomType.BLOOD

    private fun soundForMe(): Boolean = !mageOnly.value || DungeonUtils.currentDungeonPlayer.clazz == DungeonClass.MAGE

    @JvmStatic
    fun hidesWatcherBarActive(): Boolean =
        enabled && watcherBar.value && hideOutsideBlood.value && DungeonUtils.inClear &&
            DungeonUtils.currentRoom?.type != RoomType.BLOOD

    @JvmStatic
    fun hidesWatcherBar(event: BossEvent): Boolean =
        hidesWatcherBarActive() && event.name.string.noControlCodes.contains("The Watcher")

    internal fun currentMoveTicks(): Int = moveTicks
    internal fun resetForTest() = reset()

    private val watcherHeads = setOf(
        "ewogICJ0aW1lc3RhbXAiIDogMTY5NzMwOTQxNzI1NiwKICAicHJvZmlsZUlkIiA6ICJjYjYxY2U5ODc4ZWI0NDljODA5MzliNWYxNTkwMzE1MiIsCiAgInByb2ZpbGVOYW1lIiA6ICJWb2lkZWRUcmFzaDUxODUiLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvNTY2MmI2ZmI0YjhiNTg2ZGM0Y2RmODAzYjA0NDRkOWI0MWQyNDVjZGY2NjhkYWIzOGZhNmMwNjRhZmU4ZTQ2MSIsCiAgICAgICJtZXRhZGF0YSIgOiB7CiAgICAgICAgIm1vZGVsIiA6ICJzbGltIgogICAgICB9CiAgICB9CiAgfQp9",
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTYwNjM1MjMyMiwKICAicHJvZmlsZUlkIiA6ICI3MmY5MTdjNWQyNDU0OTk0YjlmYzQ1YjVhM2YyMjIzMCIsCiAgInByb2ZpbGVOYW1lIiA6ICJUaGF0X0d1eV9Jc19NZSIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS8yNzM5ZDdmNGU2NmE3ZGIyZWE2Y2Q0MTRlNGM0YmE0MWRmN2E5MjQ1NWM5ZmM0MmNhYWIwMTQ2NjVjMzY3YWQ1IiwKICAgICAgIm1ldGFkYXRhIiA6IHsKICAgICAgICAibW9kZWwiIDogInNsaW0iCiAgICAgIH0KICAgIH0KICB9Cn0=",
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTYwNjI5MjgzNiwKICAicHJvZmlsZUlkIiA6ICIzZDIxZTYyMTk2NzQ0Y2QwYjM3NjNkNTU3MWNlNGJlZSIsCiAgInByb2ZpbGVOYW1lIiA6ICJTcl83MUJsYWNrYmlyZCIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9iZjZlMWU3ZWQzNjU4NmMyZDk4MDU3MDAyYmMxYWRjOTgxZTI4ODlmN2JkN2I1YjM4NTJiYzU1Y2M3ODAyMjA0IiwKICAgICAgIm1ldGFkYXRhIiA6IHsKICAgICAgICAibW9kZWwiIDogInNsaW0iCiAgICAgIH0KICAgIH0KICB9Cn0=",
        "ewogICJ0aW1lc3RhbXAiIDogMTY5NzIzODQ0NjgxMiwKICAicHJvZmlsZUlkIiA6ICJmMjc0YzRkNjI1MDQ0ZTQxOGVmYmYwNmM3NWIyMDIxMyIsCiAgInByb2ZpbGVOYW1lIiA6ICJIeXBpZ3NlbCIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS80Y2VjNDAwMDhlMWMzMWMxOTg0ZjRkNjUwYWJiMzQxMGYyMDM3MTE5ZmQ2MjRhZmM5NTM1NjNiNzM1MTVhMDc3IiwKICAgICAgIm1ldGFkYXRhIiA6IHsKICAgICAgICAibW9kZWwiIDogInNsaW0iCiAgICAgIH0KICAgIH0KICB9Cn0=",
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTYwNjAwOTg2NywKICAicHJvZmlsZUlkIiA6ICJiMGQ0YjI4YmMxZDc0ODg5YWYwZTg2NjFjZWU5NmFhYiIsCiAgInByb2ZpbGVOYW1lIiA6ICJNaW5lU2tpbl9vcmciLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvYjM3ZGQxOGI1OTgzYTc2N2U1NTZkYzY0NDI0YWY0YjlhYmRiNzVkNGM5ZThiMDk3ODE4YWZiYzQzMWJmMGUwOSIsCiAgICAgICJtZXRhZGF0YSIgOiB7CiAgICAgICAgIm1vZGVsIiA6ICJzbGltIgogICAgICB9CiAgICB9CiAgfQp9",
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTYwNTkyNDIwNSwKICAicHJvZmlsZUlkIiA6ICIzZDIxZTYyMTk2NzQ0Y2QwYjM3NjNkNTU3MWNlNGJlZSIsCiAgInByb2ZpbGVOYW1lIiA6ICJTcl83MUJsYWNrYmlyZCIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9mNWYwZDc4ZmUzOGQxZDdmNzVmMDhjZGNmMmExODU1ZDZkYTAzMzdlMTE0YTNjNjNlM2JmM2M2MThiYzczMmIwIiwKICAgICAgIm1ldGFkYXRhIiA6IHsKICAgICAgICAibW9kZWwiIDogInNsaW0iCiAgICAgIH0KICAgIH0KICB9Cn0=",
        "ewogICJ0aW1lc3RhbXAiIDogMTU4OTU1MDkyNjM2MSwKICAicHJvZmlsZUlkIiA6ICI0ZDcwNDg2ZjUwOTI0ZDMzODZiYmZjOWMxMmJhYjRhZSIsCiAgInByb2ZpbGVOYW1lIiA6ICJzaXJGYWJpb3pzY2hlIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzUxOTY3ZGI1ZTMxOTk5MTYyNTIwMjE5MDNjZjRlOTk1MmVmN2NlYzIyMGZhYWNhMWJhNzliYWZlNTkzOGJkODAiCiAgICB9CiAgfQp9",
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTYwNjIxMjc1NSwKICAicHJvZmlsZUlkIiA6ICI2NGRiNmMwNTliOTk0OTM2YTY0M2QwODEwODE0ZmJkMyIsCiAgInByb2ZpbGVOYW1lIiA6ICJUaGVTaWx2ZXJEcmVhbXMiLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvOWZkNjFlODA1NWY2ZWU5N2FiNWI2MTk2YThkN2VjOTgwNzhhYzM3ZTAwMzc2MTU3YjZiNTIwZWFhYTJmOTNhZiIsCiAgICAgICJtZXRhZGF0YSIgOiB7CiAgICAgICAgIm1vZGVsIiA6ICJzbGltIgogICAgICB9CiAgICB9CiAgfQp9",
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTYwNjIzOTU4NiwKICAicHJvZmlsZUlkIiA6ICJhYWZmMDUwYTExOTk0NzM1YjEyNDVlNDk0MGFlZjY4NCIsCiAgInByb2ZpbGVOYW1lIiA6ICJMYXN0SW1tb3J0YWwiLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZTVjMWRjNDdhMDRjZTU3MDAxYThiNzI2ZjAxOGNkZWY0MGI3ZWE5ZDdiZDZkODM1Y2E0OTVhMGVmMTY5Zjg5MyIsCiAgICAgICJtZXRhZGF0YSIgOiB7CiAgICAgICAgIm1vZGVsIiA6ICJzbGltIgogICAgICB9CiAgICB9CiAgfQp9",
    )

    private val bloodMobHeads = setOf(
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDEwNjQwNTAsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzVhNzk4NjBhY2E3OTk0MDdjMGZhYTEwYjFiYmNmNDI5OThmYWQ0ZWJjZjMxZDdhMjE0MTgwODI2YjRhYzk0ZTEifX19",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDExODY2MzYsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzQ3NzQ4NzExOTBjODc4YzlhMmM0NDk2YzFlMTAyNTdjNmM0ZWExMzgwN2Q3MmMxNWQ3YWM2YWIzYTdhOWE4ZGMifX19",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDAyMDM1NzMsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlL2Y0NjI0YTlhOGM2OWNhMjA0NTA0YWJiMDQzZDQ3NDU2Y2Q5YjA5NzQ5YTM2MzU3NDYyMzAzZjI3NmEyMjlkNCJ9fX0=",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDExNDUyMjIsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlL2M5MTllNWI4ZDU2ZjA2MmEyMWQyMjRkZTE0YWY3NzFlMmY1NWQwOWI1OWU3YjA5OWQwOWRhYTU3NTQwYjc5Y2YiLCJtZXRhZGF0YSI6eyJtb2RlbCI6InNsaW0ifX19fQ==",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDA1MzgzODIsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlL2E4OWY2MzAzYWY4NTg3NzYxMDkxMmRjMDRiOGIxZTg5NzI0NzUyZjBhN2VlYTA1YWI2NTQ3ZTIyODE3OWMwNmYiLCJtZXRhZGF0YSI6eyJtb2RlbCI6InNsaW0ifX19fQ==",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDA5ODk1NTgsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzY3MjM3ZWRkYWViZGJiZGFhY2ZhOTEyODg1NTYwY2NkYzY1ZGE5M2I0YzNkNTEzNTMyODY4ZWMyM2JiNWI0NDgifX19",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDA0OTUwMjgsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlL2ZmMTg0YzE5ZTcyNTYyM2QzMjgyOGEwYTRlNzQxZTg2ZjEzNWFjNjNkYmM4MjhmZjNjODQ2ODMzOGYzNjgzYiJ9fX0=",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDEwMzA3NjUsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzVjY2NkNTNmNTE5MWMyOWE5ZGM4ZjAxNzBmYmRjNGU1OWU2NjQ3NmFhZTMzZGUyN2I0NjhmMWRlMWI3Y2YzYjIifX19",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDA5MTc4NzYsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlL2I1YmE3NmUwMmNhYjcyZmE3ZDhhYzU0Y2VlYzg0OTk3NmFiMGIwMGEwMTA2OGQ2OGMyNjY3NjZiZjcwYzM5OTcifX19",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDA3Njk2MTQsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlL2FhMjNjOGNkZTI5NDNjODQyNDlkZTgzNTFiYzM1NDBiZTVmOGFmYWFiYThiMmNiMDMyZmM1YWNhZDc4YTI2OWIifX19",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDA4MTg4MDMsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzkxNzFmMzViOGY1MDgxNDJiZDhjNjU0MTdkMGYzMjQxNTNhYjkxNDc3MzllZTRkMTBkZWE3MzNjYzgwZWFhMjAifX19",
        "eyJ0aW1lc3RhbXAiOjE1ODYwNDA5NTY0MjIsInByb2ZpbGVJZCI6ImRhNDk4YWM0ZTkzNzRlNWNiNjEyN2IzODA4NTU3OTgzIiwicHJvZmlsZU5hbWUiOiJOaXRyb2hvbGljXzIiLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzdkMTJiMmFkZTQxM2E2Y2Q3Y2NhM2M5NWU5NjFiYTlmMGFlNzE2NWZhNDFmYzdiNWQ1ZjA5NGEwMTI0MGM2MDkifX19",
        "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvOTZjM2UzMWNmYzY2NzMzMjc1YzQyZmNmYjVkOWE0NDM0MmQ2NDNiNTVjZDE0YzljNzdkMjczYTIzNTIifX19",
        "ewogICJ0aW1lc3RhbXAiIDogMTU4OTkyMzE2OTIxMSwKICAicHJvZmlsZUlkIiA6ICJhMmY4MzQ1OTVjODk0YTI3YWRkMzA0OTcxNmNhOTEwYyIsCiAgInByb2ZpbGVOYW1lIiA6ICJiUHVuY2giLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvODQyMWJhNWI4ZTM1NzNlZjk3YmViNWI0MGUxNWQxNWIyMGYzMDYzMWM0YzUzMzBjM2RlZGEzMDQ3ZGYwZTkyIgogICAgfQogIH0KfQ==",
        "ewogICJ0aW1lc3RhbXAiIDogMTU4OTkyMzExMjUwMCwKICAicHJvZmlsZUlkIiA6ICJhMmY4MzQ1OTVjODk0YTI3YWRkMzA0OTcxNmNhOTEwYyIsCiAgInByb2ZpbGVOYW1lIiA6ICJiUHVuY2giLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvYWQyMjc3MmY3NjkwNDVmZGM1YmU4MTlhZDY4YjAxYTk3YWMwNGM2MDg4NmQyY2E3YWZlZTM5YjI4MmY3YTM4MyIKICAgIH0KICB9Cn0=",
        "ewogICJ0aW1lc3RhbXAiIDogMTU4OTkyMzM4Njc5NCwKICAicHJvZmlsZUlkIiA6ICJhMmY4MzQ1OTVjODk0YTI3YWRkMzA0OTcxNmNhOTEwYyIsCiAgInByb2ZpbGVOYW1lIiA6ICJiUHVuY2giLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvYWQ2N2Y5N2Q3ZjgyMTcyOWJlYjM0YTgyYzNmMTM1OTJiNDA0MzlmZTUyNDhlNzI1NzZmZGU3YWExODBiZjc3IgogICAgfQogIH0KfQ==",
        "ewogICJ0aW1lc3RhbXAiIDogMTU4OTkyMzIxNTkwNSwKICAicHJvZmlsZUlkIiA6ICJhMmY4MzQ1OTVjODk0YTI3YWRkMzA0OTcxNmNhOTEwYyIsCiAgInByb2ZpbGVOYW1lIiA6ICJiUHVuY2giLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZmIzOTczYTc1MmIyNGEyZjNhYmIwMDM0MjdmNmRiZTZjYTNhNjFkYjBhMWJjZjM1MWM2ZWFiMjdlYzI3ZTUwIgogICAgfQogIH0KfQ==",
        "eyJ0aW1lc3RhbXAiOjE1NzQ0MTkzMTAxNjQsInByb2ZpbGVJZCI6Ijc1MTQ0NDgxOTFlNjQ1NDY4Yzk3MzlhNmUzOTU3YmViIiwicHJvZmlsZU5hbWUiOiJUaGFua3NNb2phbmciLCJzaWduYXR1cmVSZXF1aXJlZCI6dHJ1ZSwidGV4dHVyZXMiOnsiU0tJTiI6eyJ1cmwiOiJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzEyNzE2ZWNiZjViOGRhMDBiMDVmMzE2ZWM2YWY2MWU4YmQwMjgwNWIyMWViOGU0NDAxNTE0NjhkYzY1NjU0OWMifX19",
        "ewogICJ0aW1lc3RhbXAiIDogMTU4OTkyMzAyODAxNSwKICAicHJvZmlsZUlkIiA6ICJhMmY4MzQ1OTVjODk0YTI3YWRkMzA0OTcxNmNhOTEwYyIsCiAgInByb2ZpbGVOYW1lIiA6ICJiUHVuY2giLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvMzI2MDMyNTE3MWE3YmE4NDYwODMwYzBlZWE1MTVjNzU3YTY2NWU1YjE2YTE0MjA3YmExYTMxODI3NTJiZWU4NyIKICAgIH0KICB9Cn0=",
        "ewogICJ0aW1lc3RhbXAiIDogMTU5NTQyODIyMDAyMCwKICAicHJvZmlsZUlkIiA6ICJkYTQ5OGFjNGU5Mzc0ZTVjYjYxMjdiMzgwODU1Nzk4MyIsCiAgInByb2ZpbGVOYW1lIiA6ICJOaXRyb2hvbGljXzIiLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvNjJkOGZkM2FhNTYxN2IxZGFjMGFhZTljODFmNmRkNzBhZDkzYTU5OTQyZjQ2MGQyN2U0ZDU1YTVjYjg5MThlOCIKICAgIH0KICB9Cn0=",
        "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvNTZmYzg1NGJiODRjZjRiNzY5NzI5Nzk3M2UwMmI3OWJjMTA2OTg0NjBiNTFhNjM5YzYwZTVlNDE3NzM0ZTExIn19fQ==",
        "ewogICJ0aW1lc3RhbXAiIDogMTU4OTc5MzA2ODgzOSwKICAicHJvZmlsZUlkIiA6ICIyYzEwNjRmY2Q5MTc0MjgyODRlM2JmN2ZhYTdlM2UxYSIsCiAgInByb2ZpbGVOYW1lIiA6ICJOYWVtZSIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS83ZGU3YmJiZGYyMmJmZTE3OTgwZDRlMjA2ODdlMzg2ZjExZDU5ZWUxZGI2ZjhiNDc2MjM5MWI3OWE1YWM1MzJkIgogICAgfQogIH0KfQ==",
        "ewogICJ0aW1lc3RhbXAiIDogMTU5ODk3NzI1OTM1NywKICAicHJvZmlsZUlkIiA6ICJlNzkzYjJjYTdhMmY0MTI2YTA5ODA5MmQ3Yzk5NDE3YiIsCiAgInByb2ZpbGVOYW1lIiA6ICJUaGVfSG9zdGVyX01hbiIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9jMTAwN2M1YjcxMTRhYmVjNzM0MjA2ZDRmYzYxM2RhNGYzYTBlOTlmNzFmZjk0OWNlZGFkYzk5MDc5MTM1YTBiIgogICAgfQogIH0KfQ==",
    )
}
