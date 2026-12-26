@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.render

import adm.ec.settings.Setting

object ClickGUIModule {
    @JvmField var hypixelApiUrl: String = ""
    @JvmField var timerPrefixes: Boolean = true
    @JvmField var devMode: Boolean = false
    val favoriteColors: Array<adm.ec.utils.Color?> = arrayOfNulls(4)
}

object Etherwarp {
    val enabled: Boolean get() = adm.ec.features.player.Etherwarp.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.player.Etherwarp.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.player.Etherwarp.registerSetting(setting)
    @JvmField var enabledOverlay: Boolean = false
}
