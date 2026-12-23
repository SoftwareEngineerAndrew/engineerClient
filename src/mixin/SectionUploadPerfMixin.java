package adm.mixin;

import adm.features.performance.PerfMonitor;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderDispatcher.class)
public class SectionUploadPerfMixin {
    @Inject(method = "uploadTerrainBuffersToGpu", at = @At("HEAD"))
    private void adm$perfChkUpStart(CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_CHK_UP);
    }

    @Inject(method = "uploadTerrainBuffersToGpu", at = @At("RETURN"))
    private void adm$perfChkUpEnd(CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_CHK_UP);
    }
}
