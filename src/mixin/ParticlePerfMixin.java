package adm.mixin;

import adm.features.performance.PerfMonitor;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
public class ParticlePerfMixin {
    @Inject(method = "extract", at = @At("HEAD"))
    private void adm$perfPartStart(ParticlesRenderState state, Frustum frustum, Camera cam, float partial, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_EXT_PART);
    }

    @Inject(method = "extract", at = @At("RETURN"))
    private void adm$perfPartEnd(ParticlesRenderState state, Frustum frustum, Camera cam, float partial, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_EXT_PART);
    }
}
