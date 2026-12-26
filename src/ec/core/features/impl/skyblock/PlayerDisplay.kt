package adm.ec.features.impl.skyblock

import adm.ec.settings.Setting

object PlayerDisplay {
    val enabled: Boolean get() = adm.ec.features.player.PlayerDisplay.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.player.PlayerDisplay.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.player.PlayerDisplay.registerSetting(setting)

    @JvmStatic
    fun vanillaHideMask(): Int = adm.ec.features.player.PlayerDisplay.vanillaHideMask()
}
