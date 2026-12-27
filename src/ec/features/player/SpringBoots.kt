package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxStyle
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.kit.WorldRender
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.world.entity.EquipmentSlot
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tracks Spring Boots jump height from Hypixel note-block pitch steps,
 * renders a movable/scalable HUD readout, and draws the landing height box.
 */
object SpringBoots : Module(
    name = "SpringBoots",
    category = Category.RENDER,
    description = "Shows the predicted jump height HUD and landing box while charging Spring Boots.",
) {
    val showHud by BooleanSetting("Spring Boots HUD", true, desc = "Displays the predicted jump height HUD on screen while charging Spring Boots.")
    val boxColor by ColorSetting("Box Color", Colors.MINECRAFT_RED, allowAlpha = true, desc = "Color for the predicted landing height box.")
    val boxStyle by SelectorSetting("Box Style", BoxStyle.OUTLINE, desc = "Geometry style for the landing height box.")
    val throughWalls by BooleanSetting("Through Walls", true, desc = "Render the target box without depth testing.")
    val showPercent by BooleanSetting("Show Percent", false, desc = "Display jump charge as a percentage instead of block height.")

    private const val LOW_PITCH = 0.6984127f
    private val HIGH_PITCHES = floatArrayOf(
        0.82539684f, 0.8888889f, 0.93650794f, 1.0476191f, 1.1746032f, 1.3174603f, 1.7777778f,
    )
    private val LAUNCH_PITCHES = floatArrayOf(0.0952381f, 1.6984127f)
    private val HEIGHTS = floatArrayOf(
        0.0f, 3.0f, 6.5f, 9.0f, 11.5f, 13.5f, 16.0f, 18.0f, 19.0f, 20.5f,
        22.5f, 25.0f, 26.5f, 28.0f, 29.0f, 30.0f, 31.0f, 33.0f, 34.0f, 35.5f,
        37.0f, 38.0f, 39.5f, 40.0f, 41.0f, 42.5f, 43.5f, 44.0f, 45.0f, 46.0f,
        47.0f, 48.0f, 49.0f, 50.0f, 51.0f, 52.0f, 53.0f, 54.0f, 55.0f, 56.0f,
        57.0f, 58.0f, 59.0f, 60.0f, 61.0f,
    )

    @Volatile private var lowSteps = 0
    @Volatile private var highSteps = 0
    @Volatile private var bounceHeight = 0.0f

    private val hudFeature = object : Feature("ec_springboots_hud", enabled) {}

    init {
        onToggle { hudFeature.enabled = it }

        val hud = HudElement(
            feature = hudFeature,
            id = "spring_boots",
            label = "Spring Boots",
            phase = HudPhase.BOTH,
            defaultX = 10,
            defaultY = 100,
            defaultScale = 1f,
            bossPhase = BossPhase.ALL,
            enabledWhen = { enabled && showHud },
            stateHash = {
                if (!enabled || !showHud || bounceHeight <= 0f) 0L
                else HudEngine.mix(bounceHeight.toRawBits().toLong(), if (showPercent) 1L else 0L)
            },
            bake = { c, example ->
                val blocks = if (example) 45.0f else bounceHeight
                if (!example && blocks <= 0f) return@HudElement 0 to 0
                val prefix = "Height: "
                val valText = if (showPercent) {
                    "${(blocks * 100f / HEIGHTS.last()).roundToInt()}%"
                } else {
                    "$blocks"
                }
                val prefixW = c.width(prefix)
                c.text(prefix, 0, 0, 0xFFFF55FF.toInt(), shadow = true)
                c.text(valText, prefixW, 0, tierColorArgb(blocks), shadow = true)
                (prefixW + c.width(valText)) to c.line
            },
        )
        runCatching { HudEngine.register(hud) }

        onReceive<ClientboundSoundPacket> {
            val path = sound.value().location().path
            val p = pitch
            when (path) {
                "block.note_block.pling" -> {
                    if (matchesPitch(p, LOW_PITCH) || HIGH_PITCHES.any { matchesPitch(p, it) }) {
                        mc.execute {
                            val player = mc.player ?: return@execute
                            if (player.isShiftKeyDown && player.onGround() && wearingSpringBoots(player)) {
                                recordPling(p)
                            }
                        }
                    }
                }
                "entity.firework_rocket.launch" -> {
                    if (LAUNCH_PITCHES.any { matchesPitch(p, it) }) {
                        mc.execute { recordLaunch(p) }
                    }
                }
            }
        }

        on<TickEvent.End> {
            if (bounceHeight > 0f || lowSteps > 0 || highSteps > 0) {
                val player = mc.player
                if (player == null || !player.isShiftKeyDown || !wearingSpringBoots(player)) {
                    resetCharge()
                }
            }
        }

        on<LevelEvent.Load> {
            resetCharge()
        }
        on<LevelEvent.Unload> {
            resetCharge()
        }

        WorldRender.register(bridgeFeature) { ctx ->
            val height = bounceHeight
            if (height <= 0f) return@register
            val player = mc.player ?: return@register
            if (!wearingSpringBoots(player)) return@register

            val depth = !throughWalls
            val minY = player.y + height
            val maxY = minY + 1.0
            val half = 0.5
            val minX = player.x - half
            val minZ = player.z - half
            val maxX = player.x + half
            val maxZ = player.z + half

            val fillArgb = boxColor.withAlpha((boxColor.alphaFloat * 0.35f).coerceIn(0f, 1f)).rgba
            val outlineArgb = boxColor.rgba

            if (boxStyle == BoxStyle.FILLED || boxStyle == BoxStyle.FILLED_OUTLINE) {
                ctx.filledBox(minX, minY, minZ, maxX, maxY, maxZ, fillArgb, depth)
            }
            if (boxStyle == BoxStyle.OUTLINE || boxStyle == BoxStyle.FILLED_OUTLINE) {
                ctx.outlineBox(minX, minY, minZ, maxX, maxY, maxZ, outlineArgb, 2f, depth)
            }
        }
    }

    override fun onDisable() {
        resetCharge()
    }

    private fun matchesPitch(pitch: Float, target: Float): Boolean = abs(pitch - target) < 1e-4f

    internal fun recordPling(pitch: Float): Boolean {
        when {
            matchesPitch(pitch, LOW_PITCH) -> {
                if (lowSteps < 2) lowSteps++
            }
            HIGH_PITCHES.any { matchesPitch(pitch, it) } -> {
                highSteps++
            }
            else -> return false
        }
        bounceHeight = HEIGHTS[(lowSteps + highSteps).coerceIn(0, HEIGHTS.lastIndex)]
        return true
    }

    internal fun recordLaunch(pitch: Float): Boolean {
        if (LAUNCH_PITCHES.none { matchesPitch(pitch, it) }) return false
        resetCharge()
        return true
    }

    internal fun resetCharge() {
        lowSteps = 0
        highSteps = 0
        bounceHeight = 0.0f
    }

    internal fun currentHeight(): Float = bounceHeight

    internal fun tierColorArgb(blocks: Float): Int = when {
        blocks <= 13.5f -> 0xFFFF5555.toInt()
        blocks <= 22.5f -> 0xFFFFFF55.toInt()
        blocks <= 33.0f -> 0xFFFFAA00.toInt()
        blocks <= 43.5f -> 0xFF55FF55.toInt()
        else -> 0xFF55FFFF.toInt()
    }

    private fun wearingSpringBoots(player: LocalPlayer): Boolean {
        val boots = player.getItemBySlot(EquipmentSlot.FEET)
        if (boots.isEmpty) return false
        if (boots.itemId == "SPRING_BOOTS") return true
        return boots.hoverName.string.noControlCodes.contains("Spring Boots", ignoreCase = true)
    }
}
