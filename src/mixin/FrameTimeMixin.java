package adm.mixin;

import adm.features.performance.PerfMonitor;
import adm.features.performance.Performance;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class FrameTimeMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void adm$recordFrameTime(boolean renderLevel, CallbackInfo ci) {
        Performance.recordFrame();
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void adm$perfTickStart(CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_TICK);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void adm$perfTickEnd(CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_TICK);
    }

    @Inject(method = "renderFrame", at = @At("HEAD"))
    private void adm$perfRenderFrameStart(boolean renderLevel, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_RENDER_FRAME);
    }

    @Inject(method = "renderFrame", at = @At("RETURN"))
    private void adm$perfRenderFrameEnd(boolean renderLevel, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_RENDER_FRAME);
    }
}
