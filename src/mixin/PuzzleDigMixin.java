package com.engineerclient.mixin;

import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleArrows;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Every dig start goes through here: a click (Minecraft.startAttack) and a held attack moving onto a new block
// (continueAttack -> continueDestroyBlock), which PuzzleInputMixin's startAttack hook never sees. Returning false sends no packet.
@Mixin(MultiPlayerGameMode.class)
public class PuzzleDigMixin {
    @Inject(method = "startDestroyBlock", at = @At("HEAD"), cancellable = true)
    private void ec$puzzleDig(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        if (PuzzleArrows.blocksDig(pos)) cir.setReturnValue(false);
    }
}
