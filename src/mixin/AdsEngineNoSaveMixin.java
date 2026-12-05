package com.engineerclient.mixin;

import com.engineerclient.p3sim.SimServer;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// ADS world deleted+rebuilt every open (SimWorld) -> skip chunk saves (pause autosave + leave); other worlds save normally
@Mixin(MinecraftServer.class)
public class AdsEngineNoSaveMixin {
    @Inject(method = "saveAllChunks(ZZZ)Z", at = @At("HEAD"), cancellable = true)
    private void ec$adsNoChunkSave(boolean silent, boolean flush, boolean force, CallbackInfoReturnable<Boolean> cir) {
        if (SimServer.INSTANCE.getServer() == (Object) this) cir.setReturnValue(true);
    }

    @Inject(method = "saveEverything(ZZZ)Z", at = @At("HEAD"), cancellable = true)
    private void ec$adsNoSave(boolean silent, boolean flush, boolean force, CallbackInfoReturnable<Boolean> cir) {
        if (SimServer.INSTANCE.getServer() == (Object) this) cir.setReturnValue(true);
    }
}
