package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.*
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.misc.HighlightLook
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import java.util.IdentityHashMap

object Highlight : Module("Highlights", description = "ADM's mob highlight: starred mobs, tanks, minibosses, Fels, Shadow Assassins, bats and withers, plus teammates.") {
    private val hideNonNames by BooleanSetting("Hide non-starred names", true, desc = "Hides names of entities that are not starred.")
    private val teammateBox by BooleanSetting("Teammate Highlight", false, desc = "Outlines dungeon teammates in their class colour, through walls.")
    private val teammateName by BooleanSetting("Teammate Class Name", false, desc = "Shows each teammate's name and class letter above them, through walls.")

    private val clearMobNames = arrayOf("Lurker", "Dreadlord", "Souleater", "Zombie", "Skeleton", "Skeletor", "Sniper", "Super Archer", "Spider", "Fels", "Withermancer")
    private val starredTag = Regex("^.*✯ .*\\d{1,3}(?:,\\d{3})*(?:\\.\\d+)?.?❤$")
    private val plainMobTag = NameMemo({ name -> val s = name.string; clearMobNames.any { it in s } && !starredTag.matches(s) }, 1024)

    @JvmStatic fun hidesNonStarred() = enabled && hideNonNames
    @JvmStatic fun hidesTag(entity: Entity): Boolean {
        if (enabled && HighlightLook.hidesTag(entity)) return true
        if (!enabled || !hideNonNames || entity !is ArmorStand || !entity.isInvisible || !DungeonUtils.inClear) return false
        return entity.customName?.let { plainMobTag[entity, it] } ?: false
    }
    @JvmStatic fun hidesTeammateName(entity: Entity) =
        enabled && teammateName && entity is Player && DungeonUtils.inDungeons && entity !== mc.player &&
            entity.gameProfile.name.let { n -> DungeonUtils.dungeonTeammates.any { it.clazz != DungeonClass.EMPTY && it.name == n } }

    private class Label(val clazz: DungeonClass, val hex: String, val text: FormattedCharSequence)
    private val labels = IdentityHashMap<DungeonPlayer, Label>()
    private val outlines = BoxBatch()

    private fun labelOf(mate: DungeonPlayer): FormattedCharSequence {
        val c = mate.clazz; val hex = c.hexCode
        labels[mate]?.let { if (it.clazz == c && it.hex === hex) return it.text }
        if (labels.size > 32) labels.clear()
        return hexText("$hex${mate.name} §e[${c.name[0]}]").visualOrderText.also { labels[mate] = Label(c, hex, it) }
    }

    init {
        on<RenderExtractEvent> {
            if ((!teammateBox && !teammateName) || !DungeonUtils.inDungeons) return@on
            val level = mc.level ?: return@on; val self = mc.player?.gameProfile?.name ?: return@on
            val mates = DungeonUtils.dungeonTeammates; val eye = mc.gameRenderer.mainCamera().position()
            outlines.clear()
            for (i in mates.indices) {
                val m = mates[i]
                if (m.clazz == DungeonClass.EMPTY || m.name == self) continue
                val p = m.entity?.takeIf { !it.isRemoved } ?: level.players().firstOrNull { it.gameProfile.name == m.name } ?: continue
                if (teammateBox) outlines.outline(p.renderBoundingBox, m.clazz.color, depth = false)
                if (teammateName) {
                    val pos = p.renderPos
                    drawText(labelOf(m), pos.add(0.0, 2.75, 0.0), maxOf(2f, (eye.distanceTo(pos) * 0.12).toFloat()), false)
                }
            }
            drawBoxes(outlines)
        }
        on<LevelEvent.Load> { labels.clear(); plainMobTag.clear() }
    }
}
