package com.engineerclient.mixin;

import com.engineerclient.culling.CullHealth;
import com.engineerclient.culling.CullState;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Culling's frame clock (CullHealth, CullState frame counters): LevelExtractor.extract runs once per rendered frame and holds
// every mask reader, whichever renderer culls. Once per frame, so the CallbackInfo is negligible.
@Mixin(LevelExtractor.class)
public class CullFrameClockMixin {
    @Inject(method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V", at = @At("HEAD"), require = 1)
    private void ec$cullFrameBegin(DeltaTracker deltaTracker, Camera camera, float worldPartialTicks, CallbackInfo ci) {
        CullHealth.beginExtract();
        CullState.newFrame();
    }

    @Inject(method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V", at = @At("RETURN"), require = 1)
    private void ec$cullFrameEnd(DeltaTracker deltaTracker, Camera camera, float worldPartialTicks, CallbackInfo ci) {
        CullHealth.endExtract(camera.getCapturedFrustum() != null);
    }
}
