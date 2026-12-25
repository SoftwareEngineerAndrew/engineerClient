package com.engineerclient.cleargallery

import adm.ec.settings.impl.ActionSetting
import adm.ec.features.Category
import adm.ec.features.Module

object ClearGallery : Module(
    name = "Clear Gallery",
    category = Category.DUNGEON,
    description = "Every clear you did with three players or fewer, as its map; click one to watch it in the ADR viewer. Solo clears open a heatmap of your time in each room first.",
    key = null,
) {
    private val open by ActionSetting("Open Gallery", desc = "Opens the gallery.") {
        mc.schedule { mc.gui.setScreen(ClearGalleryScreen(mc.gui.screen())) }
    }

    init { ClearCapture.install() }
}
