@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.clickgui

import adm.ec.features.Module
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

class ClickGUI : Screen(Component.empty()) {
    companion object {
        @JvmField var enabled: Boolean = false
        @JvmStatic fun open() {}
        @JvmStatic fun open(module: Module?) {}
    }
}
