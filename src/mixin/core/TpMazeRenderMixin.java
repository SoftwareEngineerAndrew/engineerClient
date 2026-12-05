package com.engineerclient.mixin.core;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// ADM TP Maze solver fully off (no room scan, tp tracking, drawing); TeamTpMaze replaces it, its settings in old spot in Puzzle Solvers.
@Pseudo
@Mixin(targets = "com.adm.features.impl.dungeon.puzzlesolvers.TPMazeSolver", remap = false)
public class TpMazeRenderMixin {

    @Inject(method = "onRoomEnter", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void ec$noRoom(CallbackInfo ci) { ci.cancel(); }

    @Inject(method = "tpPacket", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void ec$noPacket(CallbackInfo ci) { ci.cancel(); }

    @Inject(method = "onRenderWorld", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void ec$noRender(CallbackInfo ci) { ci.cancel(); }
}
