package com.engineerclient.mapicons

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.features.impl.dungeon.map.DungeonMap
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

// ADM Dungeon Map reads these before drawing checkmarks/"?"; LCM Style checkmarks + Room Prediction "?" are drawn here w/ same settings.
object MapIcons {
    private val checkmarks = BooleanSetting("Show Checkmarks", true,
        desc = "The check marks on rooms (green, white, the red cross for a failed puzzle), in ADM's look and LCM Style. Added by engineerClient.")
    private val style = SelectorSetting("Checkmark Style", Style.ADM, desc = "DTM draws dtMap's own, a little bigger.").withDependency { checkmarks.value }
    private val questionMarks = BooleanSetting("Show Question Marks", true,
        desc = "The \"?\" on guess tiles (ADM's path hints and Room Prediction's). Added by engineerClient.")

    private enum class Style(val size: Int, prefix: String) {
        ADM(10, ""), DTM(12, "dtm_");

        val green = icon(prefix + "green_check")
        val white = icon(prefix + "white_check")
        val cross = icon(prefix + "cross")

        private fun icon(name: String) = Identifier.fromNamespaceAndPath("engineerclient", "dtmap/$name.png")
    }

    val showQuestionMarks: Boolean get() = questionMarks.value

    fun drawCheckmark(g: GuiGraphicsExtractor, mark: MapCheckmark, x: Int, z: Int) {
        if (!checkmarks.value) return
        val look = style.value
        val icon = when (mark) {
            MapCheckmark.GREEN -> look.green
            MapCheckmark.WHITE -> look.white
            MapCheckmark.RED -> look.cross
            else -> return
        }
        val size = look.size
        g.blit(RenderPipelines.GUI_TEXTURED, icon, x - size / 2, z - size / 2, 0f, 0f, size, size, size, size)
    }

    fun install() {
        DungeonMap.registerSetting(checkmarks)
        DungeonMap.registerSetting(style)
        DungeonMap.registerSetting(questionMarks)
    }

    fun warmTextures() {
        for (s in Style.entries) {
            com.adm.AdmMod.mc.textureManager.getTexture(s.green)
            com.adm.AdmMod.mc.textureManager.getTexture(s.white)
            com.adm.AdmMod.mc.textureManager.getTexture(s.cross)
        }
    }
}
