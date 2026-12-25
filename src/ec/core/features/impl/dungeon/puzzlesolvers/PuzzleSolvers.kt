@file:Suppress("unused")

package adm.ec.features.impl.dungeon.puzzlesolvers

import adm.ec.settings.Setting
import net.minecraft.world.entity.Entity

object PuzzleSolvers {
    @JvmField var enabled: Boolean = false
    val settings: MutableList<Setting<*>> = ArrayList()
    fun shouldHideBlaze(entity: Entity): Boolean = false
    fun insertSettings(after: String, block: () -> Unit) = block()
    fun <S : Setting<*>> registerSetting(setting: S): S {
        if (settings.none { it === setting }) settings.add(setting)
        return setting
    }
    fun onPuzzleComplete(name: String = "") {}
}
