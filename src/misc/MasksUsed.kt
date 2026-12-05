package com.engineerclient.misc

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.features.impl.dungeon.InvincibilityTimer

object MasksUsed {

    private val onlyUsed = BooleanSetting("Only Used", false, desc = "Only show the masks and Phoenix that have saved you this run. Added by engineerClient.")
        .withDependency { (InvincibilityTimer.settings["Displayed Items"] as? DropdownSetting)?.value ?: true }

    // 0 Spirit, 1 Bonzo, 2 Phoenix; stays once used (cooldown over or not) since world join
    private val used = BooleanArray(3)

    // ADM InvincibilityTimer HUD calls this where it reads Show Spirit/Bonzo/Phoenix; hidden in P3 Sim while stopped
    @JvmStatic
    fun shows(index: Int, setting: Boolean): Boolean = setting && (!onlyUsed.value || used[index]) &&
        !(com.engineerclient.p3sim.P3Sim.inSim && com.engineerclient.p3sim.PartyClient.phase.isEmpty())

    // P3 Sim Masks.reset (every start): ADM timers back to ready, nothing used. client thread
    fun resetTimers() {
        used.fill(false)
        InvincibilityTimer.resetTimers()
    }

    fun markUsed(index: Int) { used[index] = true }

    fun clearUsed() = used.fill(false)

    // call before SplitsLook.install (re-reads ADM config for both)
    fun install() {
        InvincibilityTimer.registerSetting(onlyUsed)
    }
}
