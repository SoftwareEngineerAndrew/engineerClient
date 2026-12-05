package com.engineerclient.misc

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.features.impl.dungeon.InvincibilityTimer

object MasksUsed {

    private val onlyUsed = BooleanSetting("Only Used", false, desc = "Only show the masks and Phoenix that have saved you this run. Added by engineerClient.")
        .withDependency { (InvincibilityTimer.settings["Displayed Items"] as? DropdownSetting)?.value ?: true }

    private val used = BooleanArray(3)

    @JvmStatic
    fun shows(index: Int, setting: Boolean): Boolean = setting && (!onlyUsed.value || used[index]) &&
        !(com.engineerclient.p3sim.P3Sim.inSim && com.engineerclient.p3sim.PartyClient.phase.isEmpty())

    // Client thread.
    fun resetTimers() {
        used.fill(false)
        InvincibilityTimer.resetTimers()
    }

    fun markUsed(index: Int) { used[index] = true }

    fun clearUsed() = used.fill(false)

    // Before SplitsLook.install, which re-reads ADM's config for both.
    fun install() {
        InvincibilityTimer.registerSetting(onlyUsed)
    }
}
