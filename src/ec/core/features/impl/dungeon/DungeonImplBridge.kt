@file:Suppress("unused")

package adm.ec.features.impl.dungeon

import adm.ec.settings.Setting
import net.minecraft.world.entity.Entity

object Mimic {
    val enabled: Boolean get() = adm.ec.features.dungeon.Mimic.enabled
    val chestHighlightOn: Boolean get() = adm.ec.features.dungeon.Mimic.enabled && adm.ec.features.dungeon.Mimic.mimicChestHighlight.value
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.Mimic.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.Mimic.registerSetting(setting)

    object Tw {
        @JvmField var events: Boolean = true
        @JvmField var shadow: Boolean = false
        @JvmField var scans: Long = 0L
        @JvmField var skipped: Long = 0L
        @JvmField var mismatches: Long = 0L
    }
}

object Highlight {
    val enabled: Boolean get() = adm.ec.features.dungeon.Highlight.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.Highlight.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.Highlight.registerSetting(setting)
    fun hidesNonStarred(): Boolean = adm.ec.features.dungeon.Highlight.hidesNonStarred()
    fun hidesTag(entity: Entity): Boolean = adm.ec.features.dungeon.Highlight.hidesTag(entity)
    @JvmStatic fun hidesTeammateName(entity: Entity): Boolean = adm.ec.features.dungeon.Highlight.hidesTeammateName(entity)
}

object DoorHighlight {
    val enabled: Boolean get() = adm.ec.features.dungeon.DoorHighlight.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.DoorHighlight.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.DoorHighlight.registerSetting(setting)
    @JvmField var sourceChanges: Long = 0L
}
