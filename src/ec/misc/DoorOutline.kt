package com.engineerclient.misc

import adm.ec.settings.impl.BooleanSetting
import adm.ec.features.impl.dungeon.DoorHighlight
import adm.ec.utils.render.BoxStyle

object DoorOutline {

    private val outlineOnly = BooleanSetting("Outline Only", false, desc = "Doors are drawn as an outline with no fill. Added by ADM.")

    @JvmStatic
    fun style(original: BoxStyle): BoxStyle = if (outlineOnly.value) BoxStyle.OUTLINE else original

    fun install() {
        // Note: adm.ec.features.impl.dungeon.DoorHighlight is an object, not a Module (no registerSetting).
    }
}
