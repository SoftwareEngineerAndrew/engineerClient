package adm.mixin;

import adm.features.performance.PerfMonitor;
import net.minecraft.client.gui.render.GuiRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiRenderer.class)
public class GuiRendererPerfMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void adm$perfGuiStart(CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_RND_GUI);
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void adm$perfGuiEnd(CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_RND_GUI);
    }
}
