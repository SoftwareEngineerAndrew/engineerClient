package adm.ec.features.m4

import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.StringSelectorSetting
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.drawCustomBeacon
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

object M4Waypoints : Module(
    name = "M4 Waypoints",
    category = Category.BOSS,
    description = "Draws key positioning waypoints inside the F4/M4 Thorn arena.",
) {
    // Exact 9 settings
    private val waypointStyle by StringSelectorSetting(
        "Waypoint Style",
        "Filled Outline",
        listOf("Filled Outline", "Outline", "Filled", "Beacon"),
        desc = "Rendering style for M4 arena waypoints.",
    )
    private val bearSpot by BooleanSetting("Bear Spot", true, desc = "Shows the Spirit Bear spawn/camp spot.")
    private val bearSpotOnlyOnMage by BooleanSetting("Bear Spot Only On Mage", false, desc = "Only shows Bear Spot when playing Mage.").withDependency { bearSpot }
    private val bowSpot by BooleanSetting("Bow Spot", true, desc = "Shows the Spirit Bow shot spot.")
    private val bowSpotOnlyOnTank by BooleanSetting("Bow Spot Only On Tank", false, desc = "Only shows Bow Spot when playing Tank.").withDependency { bowSpot }
    private val leaf by BooleanSetting("Leaf", true, desc = "Shows the Leaf safespot waypoint.")
    private val decoySpot by BooleanSetting("Decoy Spot", true, desc = "Shows the Decoy placement waypoint.")
    private val caveSpot by BooleanSetting("Cave Spot", false, desc = "Shows the Cave spot waypoint.")
    private val spawnSpots by BooleanSetting("Spawn Spots", false, desc = "Shows spirit animal spawn zone waypoints.")

    private data class Waypoint(val label: String, val pos: Vec3, val color: Color)

    // Clean-room F4/M4 arena reference positions relative to center (5.5, 69, 5.5).
    private val BEAR_WP = Waypoint("§bBear", Vec3(5.5, 69.0, 5.5), Colors.MINECRAFT_AQUA)
    private val BOW_WP = Waypoint("§aBow", Vec3(5.5, 76.0, 32.5), Colors.MINECRAFT_GREEN)
    private val LEAF_WP = Waypoint("§2Leaf", Vec3(-14.5, 77.0, 22.5), Colors.MINECRAFT_DARK_GREEN)
    private val DECOY_WP = Waypoint("§eDecoy", Vec3(5.5, 77.0, -21.5), Colors.MINECRAFT_YELLOW)
    private val CAVE_WP = Waypoint("§7Cave", Vec3(24.5, 70.0, 5.5), Colors.MINECRAFT_GRAY)

    private val SPAWN_WPS = listOf(
        Waypoint("§fSpawn", Vec3(-12.5, 69.0, 5.5), Colors.WHITE),
        Waypoint("§fSpawn", Vec3(23.5, 69.0, 5.5), Colors.WHITE),
        Waypoint("§fSpawn", Vec3(5.5, 69.0, -12.5), Colors.WHITE),
        Waypoint("§fSpawn", Vec3(5.5, 69.0, 23.5), Colors.WHITE),
    )

    init {
        M4State.ensureInstalled()

        on<RenderExtractEvent> {
            if (!M4State.inF4Boss) return@on
            val clazz = DungeonUtils.currentDungeonPlayer.clazz

            if (bearSpot && (!bearSpotOnlyOnMage || clazz == DungeonClass.MAGE)) {
                drawWaypoint(BEAR_WP)
            }
            if (bowSpot && (!bowSpotOnlyOnTank || clazz == DungeonClass.TANK)) {
                drawWaypoint(BOW_WP)
            }
            if (leaf) drawWaypoint(LEAF_WP)
            if (decoySpot) drawWaypoint(DECOY_WP)
            if (caveSpot) drawWaypoint(CAVE_WP)
            if (spawnSpots) {
                for (wp in SPAWN_WPS) drawWaypoint(wp)
            }
        }
    }

    private fun drawWaypoint(wp: Waypoint) {
        if (waypointStyle == "Beacon") {
            drawCustomBeacon(wp.label, wp.pos, wp.color, depth = false, height = 18.0)
            return
        }
        val style = when (waypointStyle) {
            "Outline" -> BoxStyle.OUTLINE
            "Filled" -> BoxStyle.FILLED
            else -> BoxStyle.FILLED_OUTLINE
        }
        val box = AABB(wp.pos.x - 0.5, wp.pos.y, wp.pos.z - 0.5, wp.pos.x + 0.5, wp.pos.y + 1.0, wp.pos.z + 0.5)
        renderBoundingBox(box, wp.color, style, lineWidth = 2.0f, depth = false)
        drawText(wp.label, wp.pos.add(0.0, 1.4, 0.0), scale = 1.2f, depth = false)
    }
}
