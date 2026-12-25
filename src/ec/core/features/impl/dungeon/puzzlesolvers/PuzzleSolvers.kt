@file:Suppress("unused")

package adm.ec.features.impl.dungeon.puzzlesolvers

import adm.ec.settings.Setting
import net.minecraft.world.entity.Entity

object PuzzleSolvers {
    val enabled: Boolean get() = adm.ec.features.puzzles.PuzzleSolvers.enabled
    val settings: MutableList<Setting<*>> = ArrayList()
    fun shouldHideBlaze(entity: Entity): Boolean = adm.ec.features.puzzles.PuzzleSolvers.shouldHideBlaze(entity)
    fun insertSettings(after: String, block: () -> Unit) = block()
    fun <S : Setting<*>> registerSetting(setting: S): S {
        if (settings.none { it === setting }) settings.add(setting)
        return setting
    }
    fun onPuzzleComplete(name: String = "") = adm.ec.features.puzzles.PuzzleSolvers.onPuzzleComplete(name)
}
