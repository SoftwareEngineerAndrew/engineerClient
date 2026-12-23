package adm.mixin;

import adm.features.performance.PerfMonitor;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public class GameRendererPerfMixin {
    @Inject(method = "extract", at = @At("HEAD"))
    private void adm$perfExtractStart(DeltaTracker dt, boolean renderLevel, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_EXT_ALL);
    }

    @Inject(method = "extract", at = @At("RETURN"))
    private void adm$perfExtractEnd(DeltaTracker dt, boolean renderLevel, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_EXT_ALL);
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void adm$perfRenderStart(CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_RND_ALL);
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void adm$perfRenderEnd(CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_RND_ALL);
    }

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void adm$perfRenderLevelStart(CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_RND_WORLD);
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void adm$perfRenderLevelEnd(CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_RND_WORLD);
    }
}
