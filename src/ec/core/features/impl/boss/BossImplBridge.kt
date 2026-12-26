@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.boss

import adm.ec.features.Module
import adm.ec.settings.Setting

object DragonDamage {
    const val DAMAGE = 0L
    @JvmStatic fun heard(text: String): Boolean = false
}

object MelodyMessage {
    val enabled: Boolean get() = adm.ec.features.boss.MelodyMessage.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.boss.MelodyMessage.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.boss.MelodyMessage.registerSetting(setting)
    @JvmStatic fun socketMelody(): Boolean = false
}

object ExtraStats : Module("Extra Stats")
