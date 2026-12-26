@file:Suppress("unused")

package adm.ec.features.impl.dungeon.puzzlesolvers

import adm.ec.settings.Setting
import net.minecraft.world.entity.Entity

object PuzzleSolvers {
    val enabled: Boolean get() = adm.ec.features.puzzles.PuzzleSolvers.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.puzzles.PuzzleSolvers.settings
    fun shouldHideBlaze(entity: Entity): Boolean = adm.ec.features.puzzles.PuzzleSolvers.shouldHideBlaze(entity)
    fun insertSettings(after: String, block: () -> Unit) = block()
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.puzzles.PuzzleSolvers.registerSetting(setting)
    fun onPuzzleComplete(name: String = "") = adm.ec.features.puzzles.PuzzleSolvers.onPuzzleComplete(name)
}
