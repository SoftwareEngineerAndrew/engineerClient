package adm.ec.features.boss

import adm.ec.events.LevelEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import com.engineerclient.storm.StormCrush
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

object StormLastBreath : Module(
    name = "Storm Last Breath",
    category = Category.FLOOR7,
    description = "Last Breath release ding and aim marker for Storm purple pillar crush.",
) {
    // Exact 3 settings
    private val purpleReleaseDing by BooleanSetting("Purple Release Ding", true, desc = "Plays a ding when Last Breath reaches release charge for Storm.")
    private val purpleAimMarker by BooleanSetting("Purple Aim Marker", true, desc = "Renders an aim marker on the purple pillar crush zone.")
    private val purpleMarkerColor by ColorSetting(
        "Purple Marker Color",
        Colors.MINECRAFT_LIGHT_PURPLE,
        allowAlpha = true,
        desc = "Color for the purple pillar aim marker.",
    ).withDependency { purpleAimMarker }

    private const val RELEASE_TICKS = 18
    private var drawTicks = 0
    private var dinged = false

    private val purplePillar = StormCrush.PILLARS.first { it.name == "Purple" }
    private val aimPoint = Vec3(purplePillar.minX + 3.0, 174.0, purplePillar.minZ + 3.0)
    private val aimBox = AABB(
        aimPoint.x - 0.65, aimPoint.y - 0.65, aimPoint.z - 0.65,
        aimPoint.x + 0.65, aimPoint.y + 0.65, aimPoint.z + 0.65,
    )

    init {
        on<LevelEvent.Load> { resetState() }
        on<LevelEvent.Unload> { resetState() }

        on<TickEvent.End> {
            val inP2 = DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P2
            if (!inP2) {
                resetState()
                return@on
            }
            val player = mc.player ?: return@on
            val holdingLb = player.mainHandItem.itemId == "LAST_BREATH"
            if (player.isUsingItem && holdingLb) {
                drawTicks++
                if (purpleReleaseDing && !dinged && drawTicks >= RELEASE_TICKS) {
                    dinged = true
                    playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.7f)
                }
            } else {
                drawTicks = 0
                dinged = false
            }
        }

        on<RenderExtractEvent> {
            if (!purpleAimMarker) return@on
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P2) return@on
            renderBoundingBox(aimBox, purpleMarkerColor, BoxStyle.FILLED_OUTLINE, lineWidth = 2.5f, depth = false)
            val label = if (drawTicks >= RELEASE_TICKS) "§aRELEASE" else "§5LB Purple"
            drawText(label, aimPoint.add(0.0, 1.2, 0.0), scale = 1.2f, depth = false)
        }
    }

    private fun resetState() {
        drawTicks = 0
        dinged = false
    }
}
