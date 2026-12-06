package com.engineerclient.hud

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.HudElement

// Stored in the HUD's phase rule -> always matches the HUD editor's right click panel.
class PhaseSetting(name: String, private val hud: HudElement, private val limit: Int, default: Boolean, desc: String) :
    BooleanSetting(name, default, desc) {

    init {
        if (default) hud.phases = limit
    }

    override var value: Boolean
        get() = HudPhaseRules.within(hud.phases, limit)
        set(v) {
            if (v != value) hud.phases = if (v) limit else HudPhaseRules.ALWAYS
        }
}
