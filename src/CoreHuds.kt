package com.engineerclient

import com.engineerclient.misc.HealthMana
import com.engineerclient.splits.SplitsLook
import com.adm.clickgui.settings.impl.HUDSetting
import com.adm.clickgui.settings.impl.HudElement
import com.adm.clickgui.settings.impl.drawAtHud
import net.minecraft.client.gui.GuiGraphicsExtractor

// HudElementMixin wraps every ADM Module.HUD draw (Compose has no per-element hook): wrap(block) then made(setting), paired via pending.
// Gates (non-example only): HudPhases, Random Stuff Hide Health/Mana Above % (HealthMana), POV Previews Mod HUDs (PosePov),
// P3 Sim practice (PRACTICE_HIDDEN). ADM's 2 Splits HUDs -> SplitsLook.render. redraw: POV Previews redraws kept HUDs above views.
object CoreHuds {

    class Draw(private val block: (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int>) : (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int> {
        var hud: HudElement? = null
        var name = ""

        override fun invoke(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
            val h = hud ?: return block(g, example)
            if (!example && !com.engineerclient.hud.HudPhases.shows(h)) return ZERO
            if (!example && HealthMana.hidesCoreHud(h)) return ZERO
            if (!example && com.engineerclient.pov.PosePov.hidesHud(name)) return ZERO
            if (!example && name in PRACTICE_HIDDEN && com.engineerclient.p3sim.Practice.active && com.engineerclient.p3sim.P3Sim.inSim) return ZERO
            return SplitsLook.render(h, g, example) ?: block(g, example)
        }
    }

    // hidden HUD size, shared (no Pair per hidden HUD per frame)
    private val ZERO = 0 to 0

    // Tick Timers' Section Time not hidden: sim feeds it.
    private val PRACTICE_HIDDEN = setOf("Term Info")

    private val draws = HashMap<HUDSetting, Draw>()
    private val defaults = HashMap<HUDSetting, Triple<Int, Int, Float>>()
    private var pending: Draw? = null

    @JvmStatic
    fun wrap(block: (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int>): (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int> =
        Draw(block).also { pending = it }

    @JvmStatic
    fun made(setting: HUDSetting) {
        // the module's own default (design space), not the laid-out x/y: this runs during mod init, before any window exists
        defaults[setting] = Triple(setting.value.designX, setting.value.designY, setting.value.scale)
        val draw = pending ?: return
        pending = null
        draw.hud = setting.value
        draw.name = setting.name
        draws[setting] = draw
    }

    fun reset(setting: HUDSetting) {
        val (_, _, scale) = defaults[setting] ?: Triple(10, 10, 1f)
        setting.value.resetPlacement()
        setting.value.scale = scale
    }

    fun redraw(g: GuiGraphicsExtractor, setting: HUDSetting) {
        val draw = draws[setting] ?: return
        g.drawAtHud(setting.value) { draw(this, false) }
    }
}
