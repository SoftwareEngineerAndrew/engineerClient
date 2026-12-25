package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import net.minecraft.world.entity.EquipmentSlot
import kotlin.math.roundToInt

/**
 * Predicts Spring Boots jump height while charging on the ground and renders a marker box.
 */
object SpringBoots : Module(
    name = "SpringBoots",
    category = Category.RENDER,
    description = "Highlights the estimated landing height while charging Spring Boots.",
) {
    val boxColor by ColorSetting("Box Color", Colors.MINECRAFT_AQUA, allowAlpha = true, desc = "Color for the predicted jump height box.")
    val boxStyle by SelectorSetting("Box Style", BoxStyle.FILLED_OUTLINE, desc = "Geometry style for the height indicator.")
    val throughWalls by BooleanSetting("Through Walls", true, desc = "Render the target box without depth testing.")
    val showPercent by BooleanSetting("Show Percent", true, desc = "Display the current charge percentage above the predicted height.")

    private const val MAX_CHARGE_TICKS = 45

    private var chargeTicks = 0
    private var maxHeightReached = 0.0

    // Approximate vertical displacement curve matching Skyblock Spring Boots charge tiers (in blocks).
    private val heightCurve = doubleArrayOf(
        0.0, 1.25, 2.5, 3.8, 5.2, 6.7, 8.2, 9.8, 11.4, 13.0,
        14.7, 16.4, 18.1, 19.8, 21.6, 23.4, 25.2, 27.0, 28.8, 30.6,
        32.4, 34.2, 36.0, 37.8, 39.6, 41.4, 43.2, 45.0, 46.8, 48.6,
        50.4, 52.2, 54.0, 55.8, 57.6, 59.4, 61.2, 63.0, 64.5, 65.8,
        66.9, 67.8, 68.5, 69.0, 69.4, 69.7,
    )

    init {
        on<TickEvent.End> {
            val player = mc.player ?: run {
                resetCharge()
                return@on
            }
            if (!wearingSpringBoots(player) || !player.isShiftKeyDown || !player.onGround()) {
                resetCharge()
                return@on
            }
            chargeTicks = (chargeTicks + 1).coerceAtMost(MAX_CHARGE_TICKS)
            maxHeightReached = heightCurve[chargeTicks.coerceIn(0, heightCurve.lastIndex)]
        }

        on<LevelEvent.Load> {
            resetCharge()
        }
        on<LevelEvent.Unload> {
            resetCharge()
        }

        WorldRender.register(bridgeFeature) { ctx ->
            if (chargeTicks <= 0) return@register
            val player = mc.player ?: return@register
            if (!wearingSpringBoots(player)) return@register

            val depth = !throughWalls
            val targetY = player.y + maxHeightReached
            val half = 0.5
            val minX = player.x - half
            val minZ = player.z - half
            val maxX = player.x + half
            val maxZ = player.z + half

            val fillArgb = boxColor.withAlpha((boxColor.alphaFloat * 0.35f).coerceIn(0f, 1f)).rgba
            val outlineArgb = boxColor.rgba

            if (boxStyle == BoxStyle.FILLED || boxStyle == BoxStyle.FILLED_OUTLINE) {
                ctx.filledBox(minX, targetY, minZ, maxX, targetY + 0.15, maxZ, fillArgb, depth)
            }
            if (boxStyle == BoxStyle.OUTLINE || boxStyle == BoxStyle.FILLED_OUTLINE) {
                ctx.outlineBox(minX, targetY, minZ, maxX, targetY + 0.15, maxZ, outlineArgb, 2f, depth)
            }

            if (showPercent) {
                val pct = ((chargeTicks.toDouble() / MAX_CHARGE_TICKS) * 100.0).roundToInt().coerceIn(0, 100)
                val colorCode = when {
                    pct >= 90 -> "§a"
                    pct >= 50 -> "§e"
                    else -> "§c"
                }
                ctx.label(player.x, targetY + 0.75, player.z, "$colorCode$pct%")
            }
        }
    }

    private fun resetCharge() {
        chargeTicks = 0
        maxHeightReached = 0.0
    }

    private fun wearingSpringBoots(player: net.minecraft.client.player.LocalPlayer): Boolean {
        val boots = player.getItemBySlot(EquipmentSlot.FEET)
        if (boots.isEmpty) return false
        if (boots.itemId == "SPRING_BOOTS") return true
        return boots.hoverName.string.noControlCodes.contains("Spring Boots", ignoreCase = true)
    }
}
