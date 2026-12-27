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
    @JvmStatic fun reset() { adm.ec.features.puzzles.IceFillPuzzle.reset() }
    @JvmStatic fun blocksEtherwarp(): Boolean = adm.ec.features.puzzles.PuzzleSolvers.blocksEtherwarp()
}

object PuzzleArrows {
    @JvmStatic fun reset() { adm.ec.features.puzzles.PuzzleSolvers.resetAll() }
    @JvmStatic fun blocksDig(pos: net.minecraft.core.BlockPos): Boolean =
        adm.ec.features.puzzles.PuzzleSolvers.blocksDig(pos)
    @JvmStatic fun blocksUse(): Boolean =
        adm.ec.features.puzzles.PuzzleSolvers.blocksArrowUse()
    @JvmStatic fun blocksAttack(): Boolean =
        adm.ec.features.puzzles.PuzzleSolvers.blocksArrowAttack()
    @JvmStatic fun blocksRelease(): Boolean =
        adm.ec.features.puzzles.PuzzleSolvers.blocksArrowRelease()
}
