package adm.mixin;

import adm.features.performance.PerfMonitor;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
public class LevelExtractorPerfMixin {
    @Inject(method = "extract", at = @At("HEAD"))
    private void adm$perfExtWorldStart(DeltaTracker dt, Camera cam, float partial, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_EXT_WORLD);
    }

    @Inject(method = "extract", at = @At("RETURN"))
    private void adm$perfExtWorldEnd(DeltaTracker dt, Camera cam, float partial, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_EXT_WORLD);
    }

    @Inject(method = "extractVisibleEntities", at = @At("HEAD"))
    private void adm$perfExtEntStart(Camera cam, Frustum frustum, DeltaTracker dt, LevelRenderState state, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_EXT_ENT);
    }

    @Inject(method = "extractVisibleEntities", at = @At("RETURN"))
    private void adm$perfExtEntEnd(Camera cam, Frustum frustum, DeltaTracker dt, LevelRenderState state, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_EXT_ENT);
    }

    @Inject(method = "extractVisibleBlockEntities", at = @At("HEAD"))
    private void adm$perfExtBeStart(Camera cam, float partial, LevelRenderState state, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_EXT_BE);
    }

    @Inject(method = "extractVisibleBlockEntities", at = @At("RETURN"))
    private void adm$perfExtBeEnd(Camera cam, float partial, LevelRenderState state, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_EXT_BE);
    }
}
