package com.engineerclient.mixin.core;

import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// In singleplayer (P3 Sim) setBlockState also runs on the integrated server thread, so each change reached ADM twice,
// the server's copy early and off-thread (confusing the Simon Says and arrows solvers).
@Pseudo
@Mixin(targets = "com.adm.events.BlockUpdateEvent", remap = false)
public class BlockUpdateServerThreadMixin {
    @Inject(method = "postAndCatch()Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void ec$clientOnly(CallbackInfoReturnable<Boolean> cir) {
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null && server.isSameThread()) cir.setReturnValue(false);
    }
}
