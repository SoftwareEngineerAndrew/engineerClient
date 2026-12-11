package com.adm.features.impl.m4

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawStyledBox
import com.adm.utils.renderBoundingBox
import com.engineerclient.thorn.HitDamage
import com.engineerclient.thorn.Thorn
import net.minecraft.world.entity.Entity

object M4Highlight : Module(
    name = "M4 Highlight",
    category = Category.M4,
    description = "Boxes around Thorn, the Spirit Bear and the spirits."
) {
    private val style by SelectorSetting("Highlight Style", BoxStyle.FILLED_OUTLINE, desc = "Style of the highlight boxes.")
    private val thorn by BooleanSetting("Highlight Thorn", false, desc = "Draws a box around Thorn.")
    private val thornColor by ColorSetting("Thorn Color", Colors.MINECRAFT_RED, true, desc = "Color of Thorn's box.").withDependency { thorn }
    private val bear by BooleanSetting("Highlight Spirit Bear", false, desc = "Draws a box around the Spirit Bear.")
    private val bearColor by ColorSetting("Spirit Bear Color", Colors.MINECRAFT_LIGHT_PURPLE, true, desc = "Color of the Spirit Bear's box.").withDependency { bear }
    private val animals by BooleanSetting("Highlight Animals", true, desc = "Draws a box around every spirit, one color per kind.")
    private val holdHighlight by BooleanSetting("Hold Color", true, desc = "Spirits turn one color while a bear spawns or lives: kills then count for nothing.").withDependency { animals }
    private val holdColor by ColorSetting("Hold Color Value", Color(0x80808080.toInt()), true, desc = "Color of spirits while holding.").withDependency { animals && holdHighlight }
    private val oneTap by BooleanSetting("One Tap Color", true, desc = "Spirits your held weapon kills in one hit, from their health tags. Your hit is learned from your own damage numbers; before your first hit it's guessed from the item's stats, which reads low.").withDependency { animals }
    private val oneTapColor by ColorSetting("One Tap Color Value", Colors.WHITE, true, desc = "Color of spirits you one tap.").withDependency { animals && oneTap }
    private val hideHighlighted by BooleanSetting("Hide Highlighted Mobs", false, desc = "Stops drawing the mobs that have a box: Thorn, the Spirit Bear and the spirits, each only while its highlight is on.")

    fun hidesAny() = enabled && hideHighlighted && (thorn || bear || animals)

    fun hides(entity: Entity): Boolean {
        if (!enabled || !hideHighlighted) return false
        val id = entity.id
        return thorn && id == M4.thornId || bear && entity === M4.bearEntity || animals && M4.isSpirit(id)
    }

    private fun RenderExtractEvent.box(e: Entity?, color: Color) {
        if (e == null || e.isRemoved || !e.isAlive) return
        drawStyledBox(e.renderBoundingBox, color, style, true)
    }

    init {
        on<RenderExtractEvent>(gate = com.adm.events.core.GateState.BOSS) { // gate: M4.active is only true between M4.enterBoss and clearEntities (SubscribeWhile on floor 4 && inBoss), no side effects before
            if (!M4.active) return@on
            if (thorn) box(M4.thornEntity, thornColor)
            if (bear) box(M4.bearEntity, bearColor)
            if (!animals) return@on
            val hold = holdHighlight && Thorn.voids
            val hit = if (oneTap) mc.player?.mainHandItem?.let(HitDamage::of) ?: Double.NaN else Double.NaN
            val spirits = M4.spirits
            for (i in spirits.indices) {
                val tap = !hit.isNaN() && M4.hp.getDouble(i) <= hit
                box(spirits[i], if (tap) oneTapColor else if (hold) holdColor else M4.COLORS[M4.kinds.getInt(i)])
            }
        }
    }
}
