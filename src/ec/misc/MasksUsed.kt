package com.engineerclient.misc

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.features.impl.dungeon.InvincibilityTimer

object MasksUsed {

    private val onlyUsed = BooleanSetting("Only Used", false, desc = "Only show the masks and Phoenix that have saved you this run. Added by engineerClient.")
        .withDependency { (InvincibilityTimer.settings.firstOrNull { it.name == "Displayed Items" } as? DropdownSetting)?.value ?: true }

    // 0 Spirit, 1 Bonzo, 2 Phoenix; stays once used (cooldown over or not) since world join
    private val used = BooleanArray(3)

    // ADM InvincibilityTimer HUD calls this where it reads Show Spirit/Bonzo/Phoenix; hidden in P3 Sim while stopped
    @JvmStatic
    fun shows(index: Int, setting: Boolean): Boolean = setting && (!onlyUsed.value || used[index]) &&
        !(com.engineerclient.p3sim.P3Sim.inSim && com.engineerclient.p3sim.PartyClient.phase.isEmpty())

    // P3 Sim Masks.reset (every start): ADM timers back to ready, nothing used. client thread
    fun resetTimers() {
        used.fill(false)
        // Note: InvincibilityTimer.resetTimers() is not exposed in DungeonMoreImplBridge.kt.
    }

    fun markUsed(index: Int) { used[index] = true }

    fun clearUsed() = used.fill(false)

    // call before SplitsLook.install (re-reads ADM config for both)
    fun install() {
        InvincibilityTimer.registerSetting(onlyUsed)
    }
}
