package adm.mixin;

import adm.features.performance.FramePacer;
import adm.features.performance.PerfMonitor;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelLightEngine.class)
public class LightEnginePerfMixin {
    @Inject(method = "runLightUpdates", at = @At("HEAD"), cancellable = true)
    private void adm$perfLightStart(CallbackInfoReturnable<Integer> cir) {
        if (FramePacer.lightBypassOn() && Thread.currentThread() == PerfMonitor.renderThread) {
            cir.setReturnValue(0);
            return;
        }
        PerfMonitor.beginStage(PerfMonitor.RAW_LIGHT);
    }

    @Inject(method = "runLightUpdates", at = @At("RETURN"))
    private void adm$perfLightEnd(CallbackInfoReturnable<Integer> cir) {
        PerfMonitor.endStage(PerfMonitor.RAW_LIGHT);
    }
}
