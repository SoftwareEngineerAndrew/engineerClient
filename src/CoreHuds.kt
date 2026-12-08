package com.engineerclient

import com.adm.clickgui.settings.impl.*
import com.engineerclient.hud.HudPhases
import com.engineerclient.misc.HealthMana
import com.engineerclient.p3sim.*
import com.engineerclient.pov.PosePov
import com.engineerclient.splits.SplitsLook
import net.minecraft.client.gui.GuiGraphicsExtractor

object CoreHuds {
    class Draw(private val block: (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int>) : (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int> {
        var hud: HudElement? = null
        var name = ""
        override fun invoke(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
            val h = hud ?: return block(g, example)
            if (!example && (!HudPhases.shows(h) || HealthMana.hidesCoreHud(h) || PosePov.hidesHud(name) ||
                    (name == "Term Info" && Practice.active && P3Sim.inSim))) return 0 to 0
            return SplitsLook.render(h, g, example) ?: block(g, example)
        }
    }

    private val draws = HashMap<HUDSetting, Draw>()
    private val defaults = HashMap<HUDSetting, Triple<Int, Int, Float>>()
    private var pending: Draw? = null

    @JvmStatic fun wrap(block: (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int>): (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int> = Draw(block).also { pending = it }
    @JvmStatic fun made(setting: HUDSetting) {
        defaults[setting] = Triple(setting.value.x, setting.value.y, setting.value.scale)
        val draw = pending ?: return; pending = null
        draw.hud = setting.value; draw.name = setting.name; draws[setting] = draw
    }
    fun reset(setting: HUDSetting) {
        val (x, y, s) = defaults[setting] ?: Triple(10, 10, 1f)
        setting.value.apply { this.x = x; this.y = y; scale = s }
    }
    fun redraw(g: GuiGraphicsExtractor, setting: HUDSetting) {
        draws[setting]?.let { d -> g.drawAtHud(setting.value) { d(this, false) } }
    }
}
