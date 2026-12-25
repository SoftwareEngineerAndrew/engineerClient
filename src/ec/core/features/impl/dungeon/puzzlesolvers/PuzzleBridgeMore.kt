@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.dungeon.puzzlesolvers

object BeamsSolver {
    @JvmStatic fun onSound(sound: Any?) {
        if (sound is net.minecraft.network.protocol.game.ClientboundSoundPacket) {
            adm.ec.features.puzzles.CreeperBeamsPuzzle.onSound(sound)
        }
    }
}

object IceFillSolver {
    @JvmStatic fun reset() {}
    @JvmStatic fun blocksEtherwarp(): Boolean = adm.ec.features.puzzles.PuzzleSolvers.blocksEtherwarp()
}

object PuzzleArrows {
    @JvmStatic fun reset() {}
    @JvmStatic fun blocksDig(pos: net.minecraft.core.BlockPos): Boolean = false
    @JvmStatic fun blocksUse(): Boolean = false
    @JvmStatic fun blocksAttack(): Boolean = false
    @JvmStatic fun blocksRelease(): Boolean = false
}

fun PuzzleSolvers.registerSetting(setting: adm.ec.settings.Setting<*>): adm.ec.settings.Setting<*> = setting
fun PuzzleSolvers.onPuzzleComplete(name: String = "") = adm.ec.features.puzzles.PuzzleSolvers.onPuzzleComplete(name)
