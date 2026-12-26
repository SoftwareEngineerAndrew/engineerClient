package adm.ec.features.dungeon

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.RoomType
import adm.ec.utils.Color
import adm.ec.utils.ServerUtils
import adm.ec.utils.noControlCodes
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.setTitle
import adm.ec.utils.toFixed
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Run
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.CopyOnWriteArrayList

object BloodCamp : Module(
    name = "Blood Camp",
    category = Category.DUNGEON,
    description = "Tracks Watcher spawns, timing predictions, move alerts, and hit countdowns for Blood camping.",
) {
    private val moveAlert = +BooleanSetting("Move alert", true, desc = "Displays a title when it is time to move during Blood camp.")
    private val moveSound = +BooleanSetting("Move Sound", true, desc = "Plays a sound cue when the move timer finishes.")
    private val mageOnly = +BooleanSetting("Mage Only", false, desc = "Only enables move alerts when playing Mage.")
    private val moveTimerPrefix = +StringSetting("Move Timer Prefix", "MOVE ", length = 32, desc = "Prefix displayed before the move countdown timer.")

    private val bloodAssistGroup = +DropdownSetting("Blood Assist", default = true, desc = "Visual helpers for Watcher mob spawn positions.")
    private val bloodCampAssist = +BooleanSetting("Blood Camp Assist", true, desc = "Highlights active and predicted Watcher mob spawn positions.").withDependency { bloodAssistGroup.value }
    private val spawnColor = +ColorSetting("Spawn Color", Color(255, 170, 0, 0.75f), allowAlpha = true, desc = "Color for initial mob spawn markers.").withDependency { bloodAssistGroup.value && bloodCampAssist.value }
    private val finalColor = +ColorSetting("Final Color", Color(85, 255, 85, 0.85f), allowAlpha = true, desc = "Color when a mob is about to become killable.").withDependency { bloodAssistGroup.value && bloodCampAssist.value }
    private val positionColor = +ColorSetting("Position Color", Color(85, 255, 255, 0.75f), allowAlpha = true, desc = "Color for the predicted standing position box.").withDependency { bloodAssistGroup.value && bloodCampAssist.value }
    private val boxSize = +NumberSetting("Box Size", 0.6f, 0.2..2.0, 0.05, desc = "Size of rendered spawn marker boxes.").withDependency { bloodAssistGroup.value && bloodCampAssist.value }
    private val line = +BooleanSetting("Line", true, desc = "Connects predicted spawn and final positions with a line.").withDependency { bloodAssistGroup.value && bloodCampAssist.value }

    private val advancedGroup = +DropdownSetting("Advanced", default = false, desc = "Fine-grained tick and timing offsets.")
    private val spawnTickOffset = +NumberSetting("Spawn Tick Offset", 0, -20..20, 1, desc = "Manual server-tick offset for spawn prediction.").withDependency { advancedGroup.value }
    private val pingOffset = +BooleanSetting("Ping Offset", true, desc = "Compensates countdown timing by half your current ping.").withDependency { advancedGroup.value }
    private val mobBoxOffset = +NumberSetting("Mob Box Offset", 0f, -1.0..2.0, 0.05, desc = "Vertical offset applied to mob highlight boxes.").withDependency { advancedGroup.value }
    private val hitSound = +BooleanSetting("Hit Sound", true, desc = "Plays a tick sound just before the spawn window opens.").withDependency { advancedGroup.value }
    private val hitSoundLead = +NumberSetting("Hit Sound Lead", 2, 0..10, 1, desc = "How many ticks early to play the hit sound.").withDependency { advancedGroup.value && hitSound.value }
    private val clickCountdown = +BooleanSetting("Click Countdown", true, desc = "Shows a numeric countdown label on the active spawn marker.").withDependency { advancedGroup.value }
    private val watcherBar = +BooleanSetting("Watcher Bar", true, desc = "Shows Watcher dialogue/spawn progress in the HUD.").withDependency { advancedGroup.value }
    private val hideOutsideBlood = +BooleanSetting("Hide Outside Blood", true, desc = "Hides the Blood camp HUD outside the Blood room.").withDependency { advancedGroup.value }

    private val moveSoundEvent by lazy { SoundEvent.createVariableRangeEvent(Identifier.parse("minecraft:block.note_block.pling")) }
    private val hitSoundEvent by lazy { SoundEvent.createVariableRangeEvent(Identifier.parse("minecraft:block.note_block.hat")) }

    private data class TrackedSpawn(
        val id: Int,
        val spawnPos: Vec3,
        var currentPos: Vec3,
        val firstSeenMs: Long,
        var soundPlayed: Boolean = false,
    )

    private val spawns = CopyOnWriteArrayList<TrackedSpawn>()
    private var bloodOpenMs: Long = 0L
    private var bloodReadyMs: Long = 0L
    private var moveAlertSent = false
    private var watcherProgress: Float = 0f
    private var watcherStatus: String = ""
    private var hudFeature = object : Feature("ec_blood_camp_hud", enabled) {}

    private const val DIALOGUE_WAIT_MS = 22_500L
    private const val SPAWN_WINDUP_MS = 3_000L

    init {
        onToggle { hudFeature.enabled = it }

        val hud = HudElement(
            feature = hudFeature,
            id = "blood_camp",
            label = "Blood Camp",
            phase = HudPhase.CLEAR,
            defaultX = 10,
            defaultY = 180,
            defaultScale = 1f,
            bossPhase = BossPhase.ALL,
            enabledWhen = { enabled },
            stateHash = { hudHash() },
            bake = { canvas, example ->
                val text = if (example) "${moveTimerPrefix.value}2.4s | Watcher 65%" else buildHudLine()
                if (text.isEmpty()) return@HudElement 0 to 0
                val w = canvas.width(text)
                val h = canvas.line + 2
                canvas.text(text, 0, 0, 0xFFFFAA00.toInt())
                if (watcherBar.value) {
                    val barW = maxOf(w, 90)
                    val p = if (example) 0.65f else watcherProgress.coerceIn(0f, 1f)
                    canvas.fill(0, h + 1, barW, h + 5, 0xAA222222.toInt())
                    canvas.fill(0, h + 1, (barW * p).toInt(), h + 5, 0xFFFF5555.toInt())
                    return@HudElement barW to (h + 6)
                }
                w to h
            },
        )
        runCatching { HudEngine.register(hud) }

        on<LevelEvent.Load> { reset() }
        on<LevelEvent.Unload> { reset() }

        on<MessageEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val clean = text.noControlCodes.trim()
            if (clean.isEmpty()) return@on
            when {
                clean == "The BLOOD DOOR has been opened!" ||
                    (clean.startsWith("[BOSS] The Watcher:") && bloodOpenMs == 0L) -> {
                    bloodOpenMs = System.currentTimeMillis()
                    bloodReadyMs = bloodOpenMs + DIALOGUE_WAIT_MS
                    moveAlertSent = false
                    watcherStatus = "Spawning"
                }
                clean.contains("Things feel a little more roomy now", ignoreCase = true) -> {
                    watcherStatus = "Final Wave"
                    watcherProgress = 0.85f
                }
                clean.contains("You have proven yourself. You may pass.", ignoreCase = true) -> {
                    watcherStatus = "Done"
                    watcherProgress = 1f
                    spawns.clear()
                }
            }
        }

        on<TickEvent.End> {
            if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return@on
            val now = System.currentTimeMillis()
            if (bloodOpenMs > 0L && bloodReadyMs > bloodOpenMs) {
                val elapsed = (now - bloodOpenMs).toFloat()
                watcherProgress = (elapsed / DIALOGUE_WAIT_MS.toFloat()).coerceIn(0f, 1f)
                val isAllowedClass = !mageOnly.value || DungeonUtils.currentDungeonPlayer.clazz == DungeonClass.MAGE
                if (!moveAlertSent && isAllowedClass && now >= bloodReadyMs) {
                    moveAlertSent = true
                    if (moveAlert.value) {
                        setTitle("§c${moveTimerPrefix.value.trim().ifEmpty { "MOVE" }}", "§eWatcher Ready!", fadeIn = 2, stay = 25, fadeOut = 6)
                    }
                    if (moveSound.value) {
                        playSoundAtPlayer(moveSoundEvent, 1f, 1.2f)
                    }
                }
            }
            if (bloodCampAssist.value && isInBloodRoom()) {
                updateTrackedSpawns(now)
            } else if (spawns.isNotEmpty() && !isInBloodRoom()) {
                spawns.clear()
            }
        }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inDungeons || DungeonUtils.inBoss || !bloodCampAssist.value) return@on
            if (hideOutsideBlood.value && !isInBloodRoom()) return@on
            val now = System.currentTimeMillis()
            val half = (boxSize.value / 2f).toDouble()
            val yOff = mobBoxOffset.value.toDouble()
            val offsetMs = spawnTickOffset.value * 50L + (if (pingOffset.value) (ServerUtils.currentPing / 2L) else 0L)

            for (s in spawns) {
                val age = now - s.firstSeenMs + offsetMs
                val remainingMs = (SPAWN_WINDUP_MS - age).coerceAtLeast(0L)
                val ready = remainingMs <= 200L
                val col = if (ready) finalColor.value else spawnColor.value

                val cur = s.currentPos
                val box = AABB(
                    cur.x - half, cur.y + yOff, cur.z - half,
                    cur.x + half, cur.y + yOff + boxSize.value.toDouble(), cur.z + half,
                )
                renderBoundingBox(box, col, BoxStyle.FILLED_OUTLINE, lineWidth = 2f, depth = false)

                if (line.value && s.spawnPos.distanceToSqr(cur) > 0.04) {
                    context.line(
                        s.spawnPos.x, s.spawnPos.y + yOff + half, s.spawnPos.z,
                        cur.x, cur.y + yOff + half, cur.z,
                        positionColor.value.rgba, lineWidth = 1.5f, depth = false,
                    )
                }

                if (clickCountdown.value) {
                    val label = if (ready) "§aHIT" else "§e${(remainingMs / 1000.0).toFixed(1)}s"
                    drawText(label, Vec3(cur.x, cur.y + yOff + boxSize.value + 0.35, cur.z), scale = 0.9f, depth = false)
                }
            }
        }
    }

    private fun updateTrackedSpawns(now: Long) {
        val level = mc.level ?: return
        val seenIds = HashSet<Int>()
        val leadMs = hitSoundLead.value * 50L
        val offsetMs = spawnTickOffset.value * 50L + (if (pingOffset.value) (ServerUtils.currentPing / 2L) else 0L)

        for (e in level.entitiesForRendering()) {
            if (!e.isAlive) continue
            if (e !is Player && e !is ArmorStand) continue
            val name = e.displayName?.string?.noControlCodes ?: continue
            if (!isWatcherMobName(name)) continue
            seenIds.add(e.id)
            val pos = e.position()
            val existing = spawns.firstOrNull { it.id == e.id }
            if (existing == null) {
                spawns.add(TrackedSpawn(e.id, pos, pos, now))
            } else {
                existing.currentPos = pos
                if (hitSound.value && !existing.soundPlayed) {
                    val remaining = SPAWN_WINDUP_MS - (now - existing.firstSeenMs + offsetMs)
                    if (remaining <= leadMs) {
                        existing.soundPlayed = true
                        playSoundAtPlayer(hitSoundEvent, 0.9f, 1.5f)
                    }
                }
            }
        }
        spawns.removeAll { it.id !in seenIds || now - it.firstSeenMs > 12_000L }
    }

    private fun isWatcherMobName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.contains("livid") || lower.contains("bonzo") || lower.contains("scarf") ||
            lower.contains("psycho") || lower.contains("reaper") || lower.contains("cannibal") ||
            lower.contains("mute") || lower.contains("ooze") || lower.contains("putrid") ||
            lower.contains("parasite") || lower.contains("vader") || lower.contains("frost") ||
            lower.contains("walker") || lower.contains("giant")
    }

    private fun isInBloodRoom(): Boolean =
        DungeonUtils.currentRoom?.type == RoomType.BLOOD

    private fun shouldShowHud(): Boolean {
        if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return false
        if (hideOutsideBlood.value && !isInBloodRoom()) return false
        return bloodOpenMs > 0L || watcherStatus.isNotEmpty()
    }

    private fun buildHudLine(): String {
        val now = System.currentTimeMillis()
        if (bloodOpenMs == 0L) return ""
        val rem = ((bloodReadyMs - now).coerceAtLeast(0L)) / 1000.0
        val prefix = moveTimerPrefix.value
        return if (rem > 0.0) {
            "$prefix${rem.toFixed(1)}s"
        } else {
            val status = watcherStatus.ifEmpty { "Ready" }
            "$prefix$status"
        }
    }

    private fun hudHash(): Long {
        if (!enabled || !shouldShowHud()) return 0L
        val line = buildHudLine()
        if (line.isEmpty()) return 0L
        var h = 17L
        h = h * 31L + line.hashCode()
        h = h * 31L + (watcherProgress * 100).toInt()
        h = h * 31L + (if (watcherBar.value) 1 else 0)
        return h
    }

    private fun reset() {
        spawns.clear()
        bloodOpenMs = 0L
        bloodReadyMs = 0L
        moveAlertSent = false
        watcherProgress = 0f
        watcherStatus = ""
    }

    override fun onDisable() {
        reset()
    }
}
