@file:Suppress("unused")

package adm.ec.clickgui

import adm.ec.utils.Color
import adm.ec.utils.Colors

object GuiTheme {
    val background: Color = Colors.gray26
    val surface: Color = Colors.gray38
    val border: Color = Colors.DARK_GRAY
    val text: Color = Colors.WHITE
    val muted: Color = Colors.LIGHT_GRAY
    val accent: Color
        get() = Color(adm.kit.menu.MenuHost.theme.accent or (0xFF shl 24))
    val danger: Color = Colors.MINECRAFT_RED
    val success: Color = Colors.MINECRAFT_GREEN
}
