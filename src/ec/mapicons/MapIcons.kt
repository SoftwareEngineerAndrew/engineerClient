package com.engineerclient.mapicons

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.features.impl.dungeon.map.DungeonMap
import adm.ec.skyblock.MapCheckmark
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

// ADM Dungeon Map reads these before drawing checkmarks/"?"; LCM Style checkmarks + Room Prediction "?" are drawn here w/ same settings.
// Visual style credit: Checkmark and question-mark icon looks inspired by Odin by odtheking (github.com/odtheking/Odin) and dtMap (DTM / LCM Style) by rice.who (ricedotwho, github.com/ricedotwho/dtMap). Clean-room implementation.
object MapIcons {
    private val checkmarks = BooleanSetting("Show Checkmarks", true,
        desc = "The check marks on rooms (green, white, the red cross for a failed puzzle), in ADM's look and LCM Style. Added by engineerClient.")
    private val style = SelectorSetting("Checkmark Style", Style.ADM, desc = "ALT draws slightly larger checkmark icons.").withDependency { checkmarks.value }
    private val questionMarks = BooleanSetting("Show Question Marks", true,
        desc = "The \"?\" on guess tiles (ADM's path hints and Room Prediction's). Added by engineerClient.")

    private enum class Style(val size: Int, prefix: String) {
        ADM(10, ""), ALT(12, "alt_");

        val green = icon(prefix + "green_check")
        val white = icon(prefix + "white_check")
        val cross = icon(prefix + "cross")

        private fun icon(name: String) = Identifier.fromNamespaceAndPath("engineerclient", "map/$name.png")
    }

    val showQuestionMarks: Boolean get() = questionMarks.value

    fun drawCheckmark(g: GuiGraphicsExtractor, mark: MapCheckmark, x: Int, z: Int) {
        if (!checkmarks.value) return
        val look = style.value
        val icon = when (mark) {
            MapCheckmark.GREEN -> look.green
            MapCheckmark.WHITE -> look.white
            MapCheckmark.FAILED -> look.cross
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
            adm.ec.AdmMod.mc.textureManager.getTexture(s.green)
            adm.ec.AdmMod.mc.textureManager.getTexture(s.white)
            adm.ec.AdmMod.mc.textureManager.getTexture(s.cross)
        }
    }
}
