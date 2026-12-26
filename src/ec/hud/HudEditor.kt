package com.engineerclient.hud

import net.minecraft.client.gui.screens.Screen

/**
 * Non-Compose stub for the legacy EngineerClient HudEditor screen.
 * Freshgineer provides its own HUD editor at `/adm hud` (`adm.kit.menu.HudEditor`).
 */
object HudEditor {
    @JvmStatic fun isOpen(): Boolean = adm.kit.HudEngine.editing
    @JvmStatic fun open() {}
    @JvmStatic fun close() {}
    @JvmStatic fun replace(screen: Screen?): Screen? = screen
}
