@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.render

import adm.ec.features.Module

object ClickGUIModule : Module("ClickGUI") {
    @JvmField var hypixelApiUrl: String = ""
    @JvmField var timerPrefixes: Boolean = true
    @JvmField var devMode: Boolean = false
    val favoriteColors: Array<adm.ec.utils.Color?> = arrayOfNulls(4)
}

object Etherwarp : Module("Etherwarp") {
    @JvmField var enabledOverlay: Boolean = false
}
