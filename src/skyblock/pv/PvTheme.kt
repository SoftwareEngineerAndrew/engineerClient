package com.engineerclient.skyblock.pv

import com.adm.clickgui.GuiTheme
import com.adm.utils.Colors
import com.adm.utils.render.Corners

object PvTheme {
    const val SIDE: Int = 0xFF141414.toInt()
    val bg: Int = (Colors.gray26.rgba and 0x00FFFFFF) or (0xF0 shl 24)
    val surface: Int = Colors.gray38.rgba or (0xFF shl 24)
    const val LABEL: Int = 0xFF9A9A9A.toInt()
    const val RADIUS: Float = GuiTheme.RADIUS
    val CORNERS = Corners(RADIUS)
    val BAR_CORNERS = Corners(1.5f)
    val SLOT_CORNERS = Corners(2f)
    const val TRACK: Int = 0x30FFFFFF
}
