package adm.ec.features.dungeon

import adm.ec.events.LevelEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.skyblock.DungeonPlayer
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.NameMemo
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxBatch
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.renderBoundingBox
import com.engineerclient.render.overlay.OverlayDynamic
import com.engineerclient.render.overlay.OverlayOwner
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB

object Highlight : Module(
    name = "Highlight",
    category = Category.DUNGEON,
    description = "Highlights starred mobs, minibosses, bats, Shadow Assassins, Fels, Withers, teammates, and dungeon keys.",
    toggled = true,
) {
    val highlightKeys = +BooleanSetting("Highlight Keys", true, desc = "Highlights dropped Wither and Blood keys.")
    val keyColor = +ColorSetting("Key Color", Colors.MINECRAFT_AQUA, allowAlpha = true, desc = "Color for Wither/Blood key boxes.")
        .withDependency { highlightKeys.value }
    val highlightTeammates = +BooleanSetting("Teammate Highlight", true, desc = "Draws class-colored highlight boxes around dungeon teammates matching their Leap Menu colors.")
    val teammateThroughWalls = +BooleanSetting("Teammate Through Walls", false, desc = "Shows teammate highlight boxes through walls.")
        .withDependency { highlightTeammates.value }
    val teammateStyle = +SelectorSetting("Teammate Style", BoxStyle.OUTLINE, desc = "Style for teammate highlight boxes.")
        .withDependency { highlightTeammates.value }
    val teammateMatchLeapColor = +BooleanSetting("Match Leap Color", true, desc = "Matches each teammate's highlight color to their Leap Menu class color.")
        .withDependency { highlightTeammates.value }
    val teammateFallbackColor = +ColorSetting("Teammate Color", Colors.MINECRAFT_AQUA, allowAlpha = true, desc = "Color used when Match Leap Color is off.")
        .withDependency { highlightTeammates.value && !teammateMatchLeapColor.value }
    val hideNonStarred = +BooleanSetting("Hide Non-Starred Names", false, desc = "Hides nametags of non-starred dungeon clear mobs.")
    val hideTeammateNames = +BooleanSetting("Hide Teammate Nametags", false, desc = "Hides teammate nametags inside dungeons.")

    private val teammateDynamic = OverlayDynamic(OverlayOwner.TEAMMATE_BOX, "teammates")
    private val teammateBatch = BoxBatch()

    internal fun resolveTeammateColor(
        mate: DungeonPlayer,
        matchLeap: Boolean = teammateMatchLeapColor.value,
        fallback: Color = teammateFallbackColor.value,
    ): Color = if (matchLeap) LeapMenu.highlightColorFor(mate) else fallback

    private val CLEAR_MOB_NAMES = listOf(
        "Lurker", "Dreadlord", "Souleater", "Zombie", "Skeleton",
        "Skeletor", "Sniper", "Super Archer", "Spider", "Fels", "Withermancer",
    )

    internal fun isNonStarredClearMobName(raw: String): Boolean {
        val clean = raw.noControlCodes
        return '\u272f' !in clean && CLEAR_MOB_NAMES.any { it in clean }
    }

    private val nonStarredTag = NameMemo(1024) { isNonStarredClearMobName(it.string) }

    init {
        on<LevelEvent.Load> { nonStarredTag.clear() }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val level = mc.level ?: return@on
            if (highlightKeys.value) {
                val col = keyColor.value
                for (e in level.entitiesForRendering()) {
                    if (e !is ArmorStand) continue
                    val raw = e.customName?.string ?: continue
                    val name = raw.noControlCodes
                    if (name.contains("Wither Key") || name.contains("Blood Key")) {
                        val box = AABB(e.x - 0.5, e.y + 0.5, e.z - 0.5, e.x + 0.5, e.y + 1.8, e.z + 0.5)
                        renderBoundingBox(box, col, BoxStyle.OUTLINE, lineWidth = 3f, depth = false)
                    }
                }
            }
            if (highlightTeammates.value) {
                val pt = mc.deltaTracker.getGameTimeDeltaPartialTick(true).toDouble()
                val depth = !teammateThroughWalls.value
                val style = teammateStyle.value
                teammateBatch.clear()
                for (mate in DungeonUtils.dungeonTeammatesNoSelf) {
                    if (mate.isDead) continue
                    val ent = mate.entity?.takeIf { it.isAlive && !it.isRemoved } ?: continue
                    val dx = Mth.lerp(pt, ent.xo, ent.x) - ent.x
                    val dy = Mth.lerp(pt, ent.yo, ent.y) - ent.y
                    val dz = Mth.lerp(pt, ent.zo, ent.z) - ent.z
                    val box = ent.boundingBox.move(dx, dy, dz)
                    val col = resolveTeammateColor(mate)
                    teammateBatch.styled(box, col, style, depth)
                }
                if (teammateBatch.count > 0) {
                    teammateDynamic.draw(this, teammateBatch)
                }
            }
        }
    }

    fun hidesNonStarred(): Boolean = enabled && hideNonStarred.value

    fun hidesNonStarredTag(entity: Entity): Boolean {
        if (!enabled || !hideNonStarred.value || !DungeonUtils.inClear) return false
        if (entity !is ArmorStand || !entity.isInvisible) return false
        val name = entity.customName ?: return false
        return nonStarredTag[entity, name]
    }

    fun hidesTeammateName(entity: Entity): Boolean =
        enabled && hideTeammateNames.value && DungeonUtils.inDungeons && entity is Player && entity !== mc.player

    fun hidesTag(entity: Entity): Boolean =
        enabled && (com.engineerclient.misc.HighlightLook.hidesTag(entity) || hidesNonStarredTag(entity))
}
