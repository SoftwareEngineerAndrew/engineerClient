@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.dungeon.dungeonwaypoints

import adm.ec.settings.Setting

object DungeonWaypoints {
    val enabled: Boolean get() = adm.ec.features.dungeon.DungeonWaypoints.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.DungeonWaypoints.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.DungeonWaypoints.registerSetting(setting)
}
