package com.engineerclient.mixin.core;

import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// ADM BlockUpdateEvent fires from LevelChunk.setBlockState; in SP (P3 Sim) also on integrated server thread -> every change
// twice, server copy early + off client thread (breaks Simon Says/arrows solvers). pass client's only; no-op on Hypixel
@Pseudo
@Mixin(targets = "com.adm.events.BlockUpdateEvent", remap = false)
public class BlockUpdateServerThreadMixin {
    @Inject(method = "postAndCatch()Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void ec$clientOnly(CallbackInfoReturnable<Boolean> cir) {
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null && server.isSameThread()) cir.setReturnValue(false);
    }
}
