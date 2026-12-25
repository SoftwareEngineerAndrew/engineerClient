package com.engineerclient.pov

import adm.ec.settings.RenderableSetting
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.features.impl.dungeon.LeapMenu

// POV Previews as Leap Menu section: switch + settings live there; module itself hidden from GUI
object PovInLeapMenu {
    private val dropdown = DropdownSetting("POV Previews", desc = "Shows settings for the teammate views in the leap menu.")
    private val on = BooleanSetting("Show POV Previews", false, desc = "Teammates' live views in the leap menu.").withDependency { dropdown.value }

    fun install() {
        LeapMenu.registerSetting(dropdown)
        LeapMenu.registerSetting(on)
        for (s in PosePov.settings.toList()) {
            if (s is KeybindSetting) continue
            PosePov.settings.remove(s)
            if (s is RenderableSetting<*>) {
                val old = s.dependency
                s.withDependency { dropdown.value && on.value && old?.invoke() != false }
            }
            LeapMenu.registerSetting(s)
        }
        on.value = PosePov.enabled
        on<TickEvent.End> { if (on.value != PosePov.enabled) PosePov.toggle() }
        SubscribeWhile.add(this) { on.value != PosePov.enabled }
    }
}
