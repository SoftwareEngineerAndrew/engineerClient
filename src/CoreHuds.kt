package com.engineerclient

import com.engineerclient.misc.HealthMana
import com.engineerclient.splits.SplitsLook
import com.adm.clickgui.settings.impl.HUDSetting
import com.adm.clickgui.settings.impl.HudElement
import com.adm.clickgui.settings.impl.drawAtHud
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * Every HUD made through ADM's `Module.HUD`, by its setting. ADM draws HUDs through Compose and
 * has no per-element draw call to hook, so `HudElementMixin` wraps each HUD's draw
 * function as it is made ([Draw]). The wrapper is where two things step in, for ADM's own modules
 * without touching them:
 *  - Random Stuff's Hide Health/Mana Above %: ADM's Health HUD and Mana HUD draw nothing while the
 *    stat is above the threshold. The HUD editor (example = true) always draws them.
 *  - The ADM look: for ADM's two Splits HUDs [SplitsLook.render] draws instead.
 *  - P3 Sim practice: the P3 tick timers and Terminals Status' Term Info draw nothing ([PRACTICE_HIDDEN]).
 *  - HUD Phases: a HUD with phases set draws nothing outside them ([com.engineerclient.hud.HudPhases]).
 *  - POV Previews' Mod HUDs: the Dungeon Map isn't drawn over the views.
 * It is also what POV Previews calls to draw a kept HUD a second time, above the previews.
 */
object CoreHuds {

    class Draw(private val block: (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int>) : (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int> {
        var hud: HudElement? = null
        var name = ""

        override fun invoke(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
            val h = hud ?: return block(g, example)
            if (!example && !com.engineerclient.hud.HudPhases.shows(h)) return 0 to 0
            if (!example && HealthMana.hidesCoreHud(h)) return 0 to 0
            if (!example && com.engineerclient.pov.PosePov.hidesHud(name)) return 0 to 0
            if (!example && name in PRACTICE_HIDDEN && com.engineerclient.p3sim.Practice.active && com.engineerclient.p3sim.P3Sim.inSim) return 0 to 0
            return SplitsLook.render(h, g, example) ?: block(g, example)
        }
    }

    /** Hidden in P3 Sim practice: Term Info (Tick Timers' Section Time stays: the sim feeds it). */
    private val PRACTICE_HIDDEN = setOf("Term Info")

    private val draws = HashMap<HUDSetting, Draw>()
    private val defaults = HashMap<HUDSetting, Triple<Int, Int, Float>>()
    private var pending: Draw? = null

    /** `Module.HUD` is making a HUD from [block]: what it is given instead. */
    @JvmStatic
    fun wrap(block: (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int>): (GuiGraphicsExtractor, Boolean) -> Pair<Int, Int> =
        Draw(block).also { pending = it }

    /** ...and the setting it made from it. */
    @JvmStatic
    fun made(setting: HUDSetting) {
        defaults[setting] = Triple(setting.value.x, setting.value.y, setting.value.scale)
        val draw = pending ?: return
        pending = null
        draw.hud = setting.value
        draw.name = setting.name
        draws[setting] = draw
    }

    fun reset(setting: HUDSetting) {
        val (x, y, scale) = defaults[setting] ?: Triple(10, 10, 1f)
        setting.value.x = x
        setting.value.y = y
        setting.value.scale = scale
    }

    /** Draws [setting]'s HUD again where ADM puts it (not the editor's example). */
    fun redraw(g: GuiGraphicsExtractor, setting: HUDSetting) {
        val draw = draws[setting] ?: return
        g.drawAtHud(setting.value) { draw(this, false) }
    }
}
